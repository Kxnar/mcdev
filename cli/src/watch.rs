//! Reloads what changes in the project's sources.

use crate::link::{self, Cancel, Error};
use crate::request::{Reload, ReloadAction, Request};
use crate::run::Run;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::thread::sleep;
use std::time::{Duration, SystemTime};

const POLL: Duration = Duration::from_millis(250);

fn scan(dir: &Path, found: &mut HashMap<PathBuf, SystemTime>) {
    for entry in fs::read_dir(dir).into_iter().flatten().flatten() {
        let path = entry.path();
        match entry.metadata() {
            Ok(meta) if meta.is_dir() => scan(&path, found),
            Ok(meta) => {
                if let Ok(time) = meta.modified() {
                    found.insert(path, time);
                }
            }
            Err(_) => {}
        }
    }
}

/// `assets/example/lang/en_us.json` is the client file example:lang/en_us.json.
fn resource(relative: &Path) -> Option<(ReloadAction, String)> {
    // Windows separates directories in another way than Minecraft.
    let path = relative.iter().map(|part| part.to_str()).collect::<Option<Vec<_>>>()?.join("/");
    let mut parts = path.splitn(3, '/');
    let action = match parts.next()? {
        "assets" => ReloadAction::Assets,
        "data" => ReloadAction::Data,
        _ => return None,
    };
    Some((action, format!("{}:{}", parts.next()?, parts.next()?)))
}

pub fn watch(run: &Run, report: impl Fn(&Value) -> std::io::Result<()>) -> Result<(), Error> {
    if !run.check()? {
        return Err(run.not_running());
    }
    let missing = |e: std::io::Error| Error::new("unavailable", format!("the run does not list its sources: {e}"));
    let resources: Vec<PathBuf> = fs::read_to_string(run.dir.join("resources")).map_err(missing)?.lines().filter_map(|l| l.split('\t').next()).map(PathBuf::from).collect();
    let sets: Value = serde_json::from_slice(&fs::read(run.dir.join("java.json")).map_err(missing)?).unwrap_or_default();
    let java: Vec<PathBuf> = sets.as_array().into_iter().flatten().flat_map(|s| s["sources"].as_array().into_iter().flatten()).filter_map(Value::as_str).map(PathBuf::from).collect();
    let look = || {
        let mut found = HashMap::new();
        resources.iter().chain(&java).for_each(|dir| scan(dir, &mut found));
        found
    };
    let mut known = look();
    let watching: Vec<&PathBuf> = resources.iter().chain(&java).filter(|d| d.is_dir()).collect();
    if report(&json!({"watching": watching})).is_err() {
        return Ok(());
    }
    loop {
        sleep(POLL);
        let mut now = look();
        if now == known {
            continue;
        }
        // An editor may still be writing, or saving several files.
        loop {
            sleep(POLL);
            let next = look();
            if next == now {
                break;
            }
            now = next;
        }
        let changed: Vec<&PathBuf> = now.iter().filter(|(path, time)| known.get(*path) != Some(*time)).map(|(path, _)| path).collect();
        let mut requests: Vec<Reload> = changed
            .iter()
            .filter_map(|path| resources.iter().find_map(|root| path.strip_prefix(root).ok()).and_then(resource))
            .map(|(action, id)| Reload { action: Some(action), id: Some(id), ..Reload::default() })
            .collect();
        if changed.iter().any(|path| path.extension().is_some_and(|e| e == "java") && java.iter().any(|root| path.starts_with(root))) {
            requests.push(Reload { action: Some(ReloadAction::Java), ..Reload::default() });
        }
        for request in requests {
            let what = json!({"reload": request.action, "id": request.id});
            let line = match link::send(run, &Request::Reload(request), &Cancel::default()) {
                Ok((result, _)) => json!({"reload": what["reload"], "id": what["id"], "result": result}),
                Err(error) if error.code == "not_running" || error.code == "connection_lost" => return Err(error),
                Err(error) => json!({"reload": what["reload"], "id": what["id"], "error": error}),
            };
            if report(&line).is_err() {
                return Ok(());
            }
        }
        known = now;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paths_become_ids() {
        assert_eq!(resource(Path::new("assets/example/lang/en_us.json")), Some((ReloadAction::Assets, "example:lang/en_us.json".into())));
        assert_eq!(resource(Path::new("data/example/recipe/a/b.json")), Some((ReloadAction::Data, "example:recipe/a/b.json".into())));
        assert_eq!(resource(Path::new("fabric.mod.json")), None);
    }
}
