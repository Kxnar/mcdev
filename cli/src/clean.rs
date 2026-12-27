//! Finds and removes what using mcdev left in a project.

use crate::link::Error;
use crate::os;
use crate::run::Run;
use serde_json::{Value, json};
use std::fs;
use std::io;
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

/// Output of tools, not the project's own files.
const SKIPPED: [&str; 7] = [".git", ".gradle", ".idea", "build", "node_modules", "run", "target"];
const LARGEST: u64 = 2 << 20;

struct Edit {
    file: PathBuf,
    text: String,
    entrypoints: Vec<String>,
}

#[derive(Default)]
struct Plan {
    edits: Vec<Edit>,
    remove: Vec<PathBuf>,
    kept: Vec<Value>,
    mentions: Vec<PathBuf>,
}

fn failed(path: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |e| Error::new("clean_failed", format!("{}: {e}", path.display()))
}

/// Every ordinary file, without following links.
fn walk(dir: &Path, files: &mut Vec<PathBuf>) -> Result<(), Error> {
    for entry in fs::read_dir(dir).map_err(failed(dir))? {
        let entry = entry.map_err(failed(dir))?;
        let kind = entry.file_type().map_err(failed(dir))?;
        if kind.is_dir() && !SKIPPED.iter().any(|s| entry.file_name() == *s) {
            walk(&entry.path(), files)?;
        } else if kind.is_file() {
            files.push(entry.path());
        }
    }
    Ok(())
}

fn string_end(text: &[u8], mut at: usize) -> usize {
    at += 1;
    while text[at] != b'"' {
        at += if text[at] == b'\\' { 2 } else { 1 };
    }
    at + 1
}

/// The members of the object that opens at `open`: key, and where key and value are. The text must be valid JSON.
fn members(text: &str, open: usize) -> Vec<(String, Range<usize>, usize)> {
    let bytes = text.as_bytes();
    let mut out = vec![];
    let mut at = open + 1;
    loop {
        while bytes[at].is_ascii_whitespace() || bytes[at] == b',' {
            at += 1;
        }
        if bytes[at] == b'}' {
            return out;
        }
        let start = at;
        at = string_end(bytes, at);
        let key = serde_json::from_str(&text[start..at]).unwrap_or_default();
        while bytes[at].is_ascii_whitespace() || bytes[at] == b':' {
            at += 1;
        }
        let value = at;
        let mut depth = 0;
        loop {
            match bytes[at] {
                b'"' => {
                    at = string_end(bytes, at);
                    continue;
                }
                b'{' | b'[' => depth += 1,
                b'}' | b']' | b',' if depth == 0 => break,
                b'}' | b']' => depth -= 1,
                _ => {}
            }
            at += 1;
        }
        let end = value + text[value..at].trim_end().len();
        out.push((key, start..end, value));
    }
}

/// Takes the mcdev entrypoints out of a fabric.mod.json and leaves the rest as it was written.
/// Gives the new text, the entrypoints' names and the classes they listed.
fn without_entrypoints(text: &str) -> Option<(String, Vec<String>, Vec<String>)> {
    let mut json: Value = serde_json::from_str(text).ok()?;
    let points = json.get_mut("entrypoints")?.as_object_mut()?;
    let names: Vec<String> = points.keys().filter(|k| k.starts_with("mcdev:")).cloned().collect();
    if names.is_empty() {
        return None;
    }
    let mut classes = vec![];
    for name in &names {
        for class in points.remove(name)?.as_array().into_iter().flatten() {
            classes.extend(class.as_str().or_else(|| class["value"].as_str()).map(String::from));
        }
    }
    let (_, _, open) = members(text, text.find('{')?).into_iter().find(|m| m.0 == "entrypoints")?;
    let all = members(text, open);
    let ours = |i: usize| names.contains(&all[i].0);
    let last = all.len() - 1;
    let mut cuts = vec![];
    let kept = (0..all.len()).rev().find(|&i| !ours(i));
    if kept != Some(last) {
        cuts.push(kept.map_or(open + 1, |i| all[i].1.end)..all[last].1.end);
    }
    cuts.extend((0..kept.unwrap_or(0)).rev().filter(|&i| ours(i)).map(|i| all[i].1.start..all[i + 1].1.start));
    let mut out = text.to_string();
    for cut in cuts {
        out.replace_range(cut, "");
    }
    // The cuts are made in text, so make sure they mean what they should.
    (serde_json::from_str::<Value>(&out).ok()? == json).then_some((out, names, classes))
}

fn names_word(text: &str, word: &str) -> bool {
    let part = |c: char| c.is_alphanumeric() || c == '_';
    text.match_indices(word).any(|(at, _)| !text[..at].ends_with(part) && !text[at + word.len()..].starts_with(part))
}

/// Java or Kotlin without its comments, so that only code counts as using a class.
fn code(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    while let Some(c) = rest.chars().next() {
        let length = if rest.starts_with("//") {
            rest.find('\n').unwrap_or(rest.len())
        } else if rest.starts_with("/*") {
            out.push(' ');
            rest[2..].find("*/").map_or(rest.len(), |i| i + 4)
        } else {
            // A quoted text may hold what looks like a comment.
            let length = if rest.starts_with("\"\"\"") {
                rest[3..].find("\"\"\"").map_or(rest.len(), |i| i + 6)
            } else if c == '"' || c == '\'' {
                let mut escaped = false;
                let end = rest[1..].find(|n| {
                    let ends = !escaped && (n == c || n == '\n');
                    escaped = !escaped && n == '\\';
                    ends
                });
                end.map_or(rest.len(), |i| i + 2)
            } else {
                c.len_utf8()
            };
            out.push_str(&rest[..length]);
            length
        };
        rest = &rest[length..];
    }
    out
}

fn plan(root: &Path) -> Result<Plan, Error> {
    let mut files = vec![];
    walk(root, &mut files)?;
    files.sort();
    let has = |file: &Path, extensions: &[&str]| file.extension().and_then(|e| e.to_str()).is_some_and(|e| extensions.contains(&e));
    let mut plan = Plan::default();
    let mut texts: Vec<(PathBuf, String)> = vec![];
    let mut classes = vec![];
    for file in files {
        if has(&file, &["mcdev"]) || (file.parent() == Some(&root.join("snapshots")) && has(&file, &["png"])) {
            plan.remove.push(file);
            continue;
        }
        if file.metadata().map_err(failed(&file))?.len() > LARGEST {
            continue;
        }
        let Ok(mut text) = String::from_utf8(fs::read(&file).map_err(failed(&file))?) else { continue };
        if file.file_name().is_some_and(|n| n == "fabric.mod.json")
            && let Some((after, entrypoints, listed)) = without_entrypoints(&text)
        {
            text = after.clone();
            classes.extend(listed);
            plan.edits.push(Edit { file: file.clone(), text: after, entrypoints });
        }
        texts.push((file, text));
    }
    classes.sort();
    classes.dedup();
    let mut removed: Vec<String> = vec![];
    for class in classes {
        let path = class.replace('.', "/");
        let simple = class.rsplit('.').next().unwrap_or(&class);
        let sources: Vec<&PathBuf> = texts.iter().map(|(f, _)| f).filter(|f| has(f, &["java", "kt"]) && f.with_extension("").ends_with(&path)).collect();
        let [source] = sources[..] else {
            plan.kept.push(json!({"class": class, "reason": if sources.is_empty() { "no source file of its own" } else { "more than one source file" }}));
            continue;
        };
        let uses = |file: &Path, text: &str| {
            names_word(text, simple) && if has(file, &["java", "kt"]) { names_word(&code(text), simple) } else { has(file, &["json", "gradle", "kts"]) }
        };
        let user = texts.iter().find(|(f, text)| f != source && uses(f, text));
        match user {
            Some((user, _)) => plan.kept.push(json!({"class": class, "file": source, "reason": format!("{} also names {simple}", user.display())})),
            None => {
                plan.remove.push(source.clone());
                removed.push(simple.to_string());
            }
        }
    }
    let mentions = |text: &str| text.to_ascii_lowercase().contains("mcdev") || removed.iter().any(|class| names_word(text, class));
    plan.mentions = texts.into_iter().filter(|(f, text)| !plan.remove.contains(f) && mentions(text)).map(|(f, _)| f).collect();
    Ok(plan)
}

/// Whether a game holds the run's lock, or Gradle or mc_run is about to start one.
fn in_use(dir: &Path) -> Result<bool, Error> {
    for name in ["lock", "launch.lock", "build.lock"] {
        let path = dir.join(name);
        // An unreadable lock must not pass for a free one.
        match fs::OpenOptions::new().read(true).write(true).open(&path) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(failed(&path)(e)),
            Ok(_) if os::locked(&path) => return Ok(true),
            Ok(_) => {}
        }
    }
    Ok(false)
}

fn apply(root: &Path, base: &Path, plan: &Plan) -> Result<Option<PathBuf>, Error> {
    let touched: Vec<&PathBuf> = plan.edits.iter().map(|e| &e.file).chain(&plan.remove).collect();
    if touched.is_empty() {
        return Ok(None);
    }
    let time = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_millis();
    let project = root.file_name().unwrap_or_default().to_string_lossy();
    let backup = base.join("removed").join(format!("{project}-{time}"));
    // The copies may hold what only the project's own directory protects.
    let around = base.parent().unwrap_or(base);
    fs::create_dir_all(around).map_err(failed(around))?;
    for dir in [base, backup.parent().unwrap(), &backup] {
        match os::create_private(dir) {
            Err(e) if e.kind() != io::ErrorKind::AlreadyExists => return Err(failed(dir)(e)),
            _ => {}
        }
    }
    // Everything is copied before anything changes.
    for file in &touched {
        let copy = backup.join(file.strip_prefix(root).unwrap_or(file));
        let parent = copy.parent().unwrap();
        fs::create_dir_all(parent).map_err(failed(parent))?;
        fs::copy(file, &copy).map_err(failed(&copy))?;
    }
    for edit in &plan.edits {
        fs::write(&edit.file, &edit.text).map_err(failed(&edit.file))?;
    }
    for file in &plan.remove {
        fs::remove_file(file).map_err(failed(file))?;
        // Only goes if that was the last file in it.
        let _ = fs::remove_dir(file.parent().unwrap());
    }
    Ok(Some(backup))
}

pub fn clean(run: &Run, really: bool, with_runs: bool) -> Result<Value, Error> {
    let plan = plan(&run.root)?;
    let runs = if with_runs { run.all() } else { vec![] };
    if really {
        for dir in &runs {
            if in_use(dir)? {
                return Err(Error::new("busy", format!("a game is using {}. Stop it first. Nothing was removed", dir.display())));
            }
        }
    }
    let backup = if really { apply(&run.root, run.base(), &plan)? } else { None };
    if really {
        for dir in &runs {
            fs::remove_dir_all(dir).map_err(failed(dir))?;
        }
    }
    let edits: Vec<Value> = plan.edits.iter().map(|e| json!({"file": e.file, "entrypoints": e.entrypoints})).collect();
    let mut out = json!({"applied": really, "entrypoints": edits, "files": plan.remove, "kept": plan.kept, "mentions": plan.mentions});
    if with_runs {
        out["runs"] = json!(runs);
    }
    if let Some(backup) = backup {
        out["backup"] = json!(backup);
        out["next"] = json!("./gradlew clean build, for a JAR without them");
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_our_entrypoints_go() {
        let wrap = |inner: &str| format!("{{\n\t\"id\": \"a}}\\\"\",\n\t\"entrypoints\": {{{inner}}},\n\t\"version\": \"${{version}}\"\n}}\n");
        let (main, tweaks, tree) = (r#""main": ["a.A"]"#, r#""mcdev:tweaks": ["a.T"]"#, r#""mcdev:tree": [ {"adapter": "kotlin", "value": "a.P"} ]"#);
        for (before, after) in [
            (format!("\n\t\t{main},\n\t\t{tweaks},\n\t\t{tree}\n\t"), format!("\n\t\t{main}\n\t")),
            (format!("\n\t\t{tweaks},\n\t\t{main},\n\t\t{tree}\n\t"), format!("\n\t\t{main}\n\t")),
            (format!("{tweaks}, {tree}, {main}"), main.to_string()),
            (format!("{tweaks},{tree}"), String::new()),
        ] {
            let (text, names, mut classes) = without_entrypoints(&wrap(&before)).unwrap();
            classes.sort();
            assert_eq!(text, wrap(&after));
            assert_eq!(names.len(), 2);
            assert_eq!(classes, ["a.P", "a.T"]);
        }
        assert!(without_entrypoints(&wrap(main)).is_none());
    }

    #[test]
    fn comments_are_not_code() {
        assert_eq!(code("a // T\nb /* T\n */ c"), "a \nb   c");
        for kept in [r#"x("http://T", '"', "\\") + T"#, "\"\"\"\n // \" T\"\"\"", "é / T"] {
            assert_eq!(code(kept), kept);
        }
    }

    #[test]
    fn cleans_a_project_but_not_what_it_still_uses() {
        let top = std::env::temp_dir().join(format!("mcdev-clean-{}", std::process::id()));
        let root = top.join("project");
        let put = |path: &str, text: &str| {
            let file = root.join(path);
            fs::create_dir_all(file.parent().unwrap()).unwrap();
            fs::write(file, text).unwrap();
        };
        let mod_json = r#"{"entrypoints": {"main": ["a.Main"], "mcdev:tweaks": ["a.Tweaks", "a.Used"]}}"#;
        put("src/main/resources/fabric.mod.json", mod_json);
        put("src/main/java/a/Main.java", "/** See {@link Tweaks}. */ class Main { Used used; TweaksOther other; }");
        put("src/main/java/a/Tweaks.java", "class Tweaks {}");
        put("src/main/java/a/Used.java", "class Used {}");
        put("checks/one.mcdev", "tree");
        put("snapshots/a.png", "");
        put("art/a.png", "");
        put(".mcp.json", r#"{"mcpServers": {"mcdev": {}}}"#);

        let plan = plan(&root).unwrap();
        assert!(root.join("checks/one.mcdev").exists());
        assert_eq!(plan.kept.len(), 1);
        assert_eq!(plan.mentions, [root.join(".mcp.json"), root.join("src/main/java/a/Main.java")]);
        let backup = apply(&root, &top.join("base"), &plan).unwrap().unwrap();

        for gone in ["src/main/java/a/Tweaks.java", "checks", "snapshots"] {
            assert!(!root.join(gone).exists(), "{gone}");
        }
        for stays in ["src/main/java/a/Used.java", "art/a.png", ".mcp.json"] {
            assert!(root.join(stays).exists(), "{stays}");
        }
        assert_eq!(fs::read_to_string(root.join("src/main/resources/fabric.mod.json")).unwrap(), r#"{"entrypoints": {"main": ["a.Main"]}}"#);
        assert_eq!(fs::read_to_string(backup.join("src/main/resources/fabric.mod.json")).unwrap(), mod_json);
        assert!(backup.join("checks/one.mcdev").exists());
        fs::remove_dir_all(top).unwrap();
    }
}
