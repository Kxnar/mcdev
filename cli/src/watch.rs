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
/// How many files the game takes in one reload.
const MOST: usize = 500;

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

/// `assets/example/lang/en_us.json` is the client file example:lang/en_us.json. A mod can also bundle whole packs
/// under `resourcepacks/`, whose names may have slashes.
fn resource(relative: &Path) -> Option<(ReloadAction, Option<String>, String)> {
    // Windows separates directories in another way than Minecraft.
    let whole = relative.iter().map(|part| part.to_str()).collect::<Option<Vec<_>>>()?.join("/");
    let mut path = whole.as_str();
    let mut pack = None;
    if let Some(rest) = path.strip_prefix("resourcepacks/") {
        let end = ["/assets/", "/data/"].iter().filter_map(|kind| rest.find(kind)).min()?;
        pack = Some(rest[..end].to_string());
        path = &rest[end + 1..];
    }
    let mut parts = path.splitn(3, '/');
    let action = match parts.next()? {
        "assets" => ReloadAction::Assets,
        "data" => ReloadAction::Data,
        _ => return None,
    };
    Some((action, pack, format!("{}:{}", parts.next()?, parts.next()?)))
}

/// One reload for all files of the same kind and pack, however many changed.
fn batches(files: impl Iterator<Item = (ReloadAction, Option<String>, String)>) -> Vec<Reload> {
    let mut groups: Vec<(ReloadAction, Option<String>, Vec<String>)> = vec![];
    for (action, pack, id) in files {
        match groups.iter_mut().find(|g| g.0 == action && g.1 == pack) {
            Some(group) => group.2.push(id),
            None => groups.push((action, pack, vec![id])),
        }
    }
    groups
        .into_iter()
        .flat_map(|(action, pack, mut ids)| {
            ids.sort();
            ids.chunks(MOST).map(|ids| Reload::files(action, ids.to_vec(), pack.clone())).collect::<Vec<_>>()
        })
        .collect()
}

fn apply(run: &Run, request: Reload) -> Result<Vec<Value>, Error> {
    let mut line = json!({"reload": request.action});
    for (key, value) in [("id", json!(request.id)), ("ids", json!(request.ids)), ("pack", json!(request.pack))] {
        if !value.is_null() {
            line[key] = value;
        }
    }
    match link::send(run, &Request::Reload(request.clone()), &Cancel::default()) {
        Ok((result, _)) => line["result"] = result,
        Err(error) if error.code == "not_running" || error.code == "connection_lost" => return Err(error),
        Err(error) => {
            // One file that cannot be reloaded must not hold up the others.
            if let (Some(action), Some(ids)) = (request.action, request.ids) {
                let alone = ids.into_iter().map(|id| apply(run, Reload::files(action, vec![id], request.pack.clone())));
                return Ok(alone.collect::<Result<Vec<_>, _>>()?.concat());
            }
            line["error"] = json!(error);
        }
    }
    Ok(vec![line])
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
        let mut requests = batches(changed.iter().filter_map(|path| resources.iter().find_map(|root| path.strip_prefix(root).ok()).and_then(resource)));
        if changed.iter().any(|path| path.extension().is_some_and(|e| e == "java") && java.iter().any(|root| path.starts_with(root))) {
            requests.push(Reload { action: Some(ReloadAction::Java), ..Reload::default() });
        }
        for request in requests {
            for line in apply(run, request)? {
                if report(&line).is_err() {
                    return Ok(());
                }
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
        assert_eq!(resource(Path::new("assets/example/lang/en_us.json")), Some((ReloadAction::Assets, None, "example:lang/en_us.json".into())));
        assert_eq!(resource(Path::new("data/example/recipe/a/b.json")), Some((ReloadAction::Data, None, "example:recipe/a/b.json".into())));
        assert_eq!(resource(Path::new("resourcepacks/lamp/assets/minecraft/textures/a.png")), Some((ReloadAction::Assets, Some("lamp".into()), "minecraft:textures/a.png".into())));
        assert_eq!(resource(Path::new("resourcepacks/a/b/data/c/recipe/d.json")), Some((ReloadAction::Data, Some("a/b".into()), "c:recipe/d.json".into())));
        assert_eq!(resource(Path::new("resourcepacks/lamp/pack.mcmeta")), None);
        assert_eq!(resource(Path::new("fabric.mod.json")), None);
    }

    #[test]
    fn files_saved_together_reload_together() {
        let file = |action, pack: Option<&str>, id: &str| (action, pack.map(String::from), id.to_string());
        let found = batches([
            file(ReloadAction::Assets, None, "a:2"),
            file(ReloadAction::Data, None, "a:3"),
            file(ReloadAction::Assets, Some("lamp"), "a:1"),
            file(ReloadAction::Assets, None, "a:1"),
        ].into_iter());
        assert_eq!(json!(found), json!([
            {"action": "assets", "ids": ["a:1", "a:2"]},
            {"action": "data", "id": "a:3"},
            {"action": "assets", "id": "a:1", "pack": "lamp"},
        ]));
    }
}
