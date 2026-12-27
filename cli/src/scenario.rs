//! Runs files of mcdev commands with expectations, one step a line.

use crate::link::{Cancel, Error};
use crate::run::Run;
use crate::{Output, logs, request, usage};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::Instant;

/// Splits a line like a shell does, without anything a shell would expand. A backslash takes a space, quote, # or
/// another backslash after it as it is, between double quotes only a quote or backslash, and between single quotes
/// nothing. Before anything else it stays, as in the paths of Windows.
fn words(line: &str) -> Result<Vec<String>, Error> {
    let mut out = vec![];
    let mut word: Option<String> = None;
    let mut quote = None;
    let mut chars = line.chars().peekable();
    while let Some(c) = chars.next() {
        match (quote, c) {
            (Some('"'), '\\') if chars.peek().is_some_and(|next| ['"', '\\'].contains(next)) => word.get_or_insert_default().extend(chars.next()),
            (None, '\\') => match chars.peek() {
                None => return Err(usage("nothing follows the last backslash")),
                Some(next) if next.is_whitespace() || ['"', '\'', '#', '\\'].contains(next) => word.get_or_insert_default().extend(chars.next()),
                Some(_) => word.get_or_insert_default().push(c),
            },
            (Some(q), _) if c == q => quote = None,
            (Some(_), _) => word.get_or_insert_default().push(c),
            (None, '"' | '\'') => {
                quote = Some(c);
                word.get_or_insert_default();
            }
            (None, '#') if word.is_none() => break,
            (None, _) if c.is_whitespace() => out.extend(word.take()),
            (None, _) => word.get_or_insert_default().push(c),
        }
    }
    if quote.is_some() {
        return Err(usage("a quote is not closed"));
    }
    out.extend(word);
    Ok(out)
}

/// `items.0.id` in a result.
fn find<'a>(value: &'a Value, path: &str) -> Option<&'a Value> {
    path.split('.').try_fold(value, |value, key| match value {
        Value::Array(list) => list.get(key.parse::<usize>().ok()?),
        _ => value.get(key),
    })
}

fn plain(value: &Value) -> String {
    value.as_str().map_or_else(|| value.to_string(), String::from)
}

#[derive(Default)]
struct Memory {
    last: Value,
    names: HashMap<String, Value>,
}

impl Memory {
    fn get(&self, path: &str) -> Option<&Value> {
        self.names.get(path).or_else(|| find(&self.last, path))
    }

    /// `{name}` stands for a remembered value or one from the last result.
    fn fill(&self, word: &str) -> Result<String, Error> {
        let mut out = String::new();
        let mut rest = word;
        while let Some(start) = rest.find('{') {
            let Some(length) = rest[start..].find('}') else { break };
            let name = &rest[start + 1..start + length];
            out.push_str(&rest[..start]);
            // Braces also belong to Minecraft's own syntax, as in {NoAI:1b}.
            if name.is_empty() || !name.chars().all(|c| c.is_ascii_alphanumeric() || "_.".contains(c)) {
                out.push_str(&rest[start..=start + length]);
            } else {
                out.push_str(&plain(self.get(name).ok_or_else(|| usage(format!("nothing is known as {name}")))?));
            }
            rest = &rest[start + length + 1..];
        }
        Ok(out + rest)
    }

    fn learn(&mut self, result: Value) {
        // Reads and input move the revision on, and the next screen action wants the newest.
        if let Some(revision) = result.get("revision") {
            self.names.insert("revision".into(), revision.clone());
        }
        self.last = result;
    }

    fn expect(&self, words: &[String]) -> Result<(), Error> {
        let form = || usage("expected: expect PATH, expect no PATH, or expect PATH ==|!=|<|<=|>|>=|contains VALUE");
        let failed = |found: Option<&Value>| Error { code: "expectation_failed".into(), message: format!("expected {}", words.join(" ")), detail: Some(json!({"found": found})) };
        let found = |path: &String| self.get(path);
        let holds = match words {
            [no, path] if no == "no" => return if found(path).is_none_or(Value::is_null) { Ok(()) } else { Err(failed(found(path))) },
            [path] => found(path).is_some_and(|v| !v.is_null()),
            [path, operator, wanted @ ..] if !wanted.is_empty() => {
                let wanted = wanted.join(" ");
                let Some(value) = found(path) else { return Err(failed(None)) };
                let same = plain(value) == wanted || value.as_f64().zip(wanted.parse().ok()).is_some_and(|(a, b): (f64, f64)| a == b);
                let compare = |test: fn(f64, f64) -> bool| value.as_f64().zip(wanted.parse().ok()).is_some_and(|(a, b)| test(a, b));
                match operator.as_str() {
                    "==" => same,
                    "!=" => !same,
                    "<" => compare(|a, b| a < b),
                    "<=" => compare(|a, b| a <= b),
                    ">" => compare(|a, b| a > b),
                    ">=" => compare(|a, b| a >= b),
                    "contains" => plain(value).contains(&wanted),
                    _ => return Err(form()),
                }
            }
            _ => return Err(form()),
        };
        if holds { Ok(()) } else { Err(failed(words.first().and_then(found))) }
    }
}

/// What a line did besides succeeding.
enum Done {
    /// An empty line, an expectation or a name.
    Nothing,
    Result(Value),
    /// The error that `try` let pass.
    Ignored(Error),
}

fn step(run: &Run, memory: &mut Memory, line: &str, cancel: &Cancel) -> Result<Done, Error> {
    let raw = words(line)?;
    match raw.first().map(String::as_str) {
        None => return Ok(Done::Nothing),
        Some("expect") => {
            let mut filled = raw[1..].to_vec();
            for word in filled.iter_mut() {
                *word = memory.fill(word)?;
            }
            return memory.expect(&filled).map(|()| Done::Nothing);
        }
        Some("let") => {
            let [_, name, equals, path] = &raw[..] else { return Err(usage("expected: let NAME = PATH")) };
            if equals != "=" {
                return Err(usage("expected: let NAME = PATH"));
            }
            let value = memory.get(path).cloned().ok_or_else(|| usage(format!("the last result has no {path}")))?;
            memory.names.insert(name.clone(), value);
            return Ok(Done::Nothing);
        }
        _ => {}
    }
    let filled = raw.iter().map(|word| memory.fill(word)).collect::<Result<Vec<_>, _>>()?;
    let (refusal, optional, command) = match &filled[..] {
        [fails, code, rest @ ..] if fails == "fails" => (Some(code), false, rest),
        [first, rest @ ..] if first == "try" => (None, true, rest),
        all => (None, false, all),
    };
    let result = crate::parse(command).and_then(|cli| crate::run_verb(run, cli.within()?, cancel)).and_then(|output| match output {
        Output::Json(value) => Ok(value),
        Output::Png(_) => Err(usage("in a file, shot needs --out FILE")),
        Output::None => Ok(Value::Null),
    });
    match (refusal, result) {
        (None, Ok(value)) => {
            memory.learn(value.clone());
            Ok(Done::Result(value))
        }
        // Only what the game answered may be ignored. A typo or a dead game still counts.
        (None, Err(error)) if optional && !["bad_request", "not_running", "connection_lost", "crashed", "startup_failed"].contains(&error.code.as_str()) => {
            memory.learn(json!({"error": error}));
            Ok(Done::Ignored(error))
        }
        (None, Err(error)) => Err(error),
        (Some(code), Err(error)) if error.code == *code => {
            let value = json!({"error": error});
            memory.learn(value.clone());
            Ok(Done::Result(value))
        }
        (Some(code), Err(error)) => Err(Error { code: "expectation_failed".into(), message: format!("expected {code}, got {}: {}", error.code, error.message), detail: error.detail }),
        (Some(code), Ok(value)) => Err(Error { code: "expectation_failed".into(), message: format!("expected {code}, but it worked"), detail: Some(value) }),
    }
}

fn reset(run: &Run, cancel: &Cancel) -> Result<(), Error> {
    let request = request::Request::World(request::World { action: Some(request::WorldAction::Reset), ..Default::default() });
    crate::dispatch(run, &request, cancel).map(|_| ())
}

/// Runs lines one after the other and reports each one's result. Returns how many failed.
pub fn batch(run: &Run, lines: &[String], fresh: bool, keep_going: bool, cancel: &Cancel, mut report: impl FnMut(Value)) -> Result<usize, Error> {
    if fresh {
        reset(run, cancel)?;
    }
    let mut memory = Memory::default();
    let mut failures = 0;
    for line in lines {
        let (key, value) = match step(run, &mut memory, line, cancel) {
            Ok(Done::Nothing) if words(line).is_ok_and(|w| w.is_empty()) => continue,
            Ok(Done::Nothing) => ("ok", json!(true)),
            Ok(Done::Result(value)) => ("result", value),
            Ok(Done::Ignored(error)) => ("ignored", json!(error)),
            Err(error) => {
                failures += 1;
                ("error", json!(error))
            }
        };
        report(json!({"step": line.trim(), key: value}));
        if key == "error" && !keep_going || cancel.is_cancelled() {
            break;
        }
    }
    Ok(failures)
}

/// What the game looked like when a step failed.
fn evidence(run: &Run, file: &Path, since: Option<String>) -> Value {
    let mut out = json!({});
    let shot = request::Request::Shot(request::Shot { action: Some(request::ShotAction::Shot), ..Default::default() });
    if let Ok((_, crate::link::Images::One(png))) = crate::link::send(run, &shot, &Default::default()) {
        let dir = run.dir.join("failures");
        let name = file.file_stem().unwrap_or_default().to_string_lossy().into_owned() + ".png";
        if fs::create_dir_all(&dir).and_then(|()| fs::write(dir.join(&name), png)).is_ok() {
            out["screenshot"] = json!(dir.join(name));
        }
    }
    let args = request::State { after: since, limit: Some(20), level: Some(request::Level::Warn), ..Default::default() };
    if let Ok(log) = logs::read(run, &args) {
        out["log"] = log["entries"].clone();
        if let Some(crash) = log.get("crash_report") {
            out["crash_report"] = crash.clone();
        }
    }
    out
}

/// Runs each file to its first failure, with `fresh` in a new world. Returns how many failed.
pub fn test(run: &Run, files: &[PathBuf], fresh: bool, cancel: &Cancel, mut report: impl FnMut(&Value)) -> Result<usize, Error> {
    let mut failures = 0;
    for file in files {
        let text = fs::read_to_string(file).map_err(|e| usage(format!("{}: {e}", file.display())))?;
        // Some editors on Windows put this mark first.
        let text = text.trim_start_matches('\u{feff}');
        let since = logs::read(run, &request::State { limit: Some(0), ..Default::default() }).ok().and_then(|l| l["cursor"].as_str().map(String::from));
        let begun = Instant::now();
        let mut memory = Memory::default();
        let mut steps = 0;
        let mut failure = None;
        let mut ignored = vec![];
        if fresh {
            reset(run, cancel)?;
        }
        for (number, line) in text.lines().enumerate() {
            let done = step(run, &mut memory, line, cancel);
            if let Ok(Done::Ignored(error)) = &done {
                ignored.push(json!({"line": number + 1, "step": line.trim(), "error": error}));
            }
            match done {
                Ok(_) => steps += usize::from(!line.trim().is_empty() && !line.trim().starts_with('#')),
                Err(error) => {
                    failure = Some(json!({"line": number + 1, "step": line.trim(), "error": error}));
                    break;
                }
            }
        }
        let mut result = json!({"file": file, "passed": failure.is_none(), "steps": steps, "elapsed_ms": begun.elapsed().as_millis() as u64});
        if !ignored.is_empty() {
            result["ignored"] = json!(ignored);
        }
        if let Some(mut failure) = failure {
            failures += 1;
            if let (Value::Object(into), Value::Object(from)) = (&mut failure, evidence(run, file, since)) {
                into.extend(from);
            }
            result["failure"] = failure;
        }
        report(&result);
    }
    Ok(failures)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_split_like_a_shell() {
        assert_eq!(words("type \"two words\" 'a \"b\"' # note").unwrap(), ["type", "two words", "a \"b\""]);
        assert_eq!(words("command give @s stone#1").unwrap(), ["command", "give", "@s", "stone#1"]);
        assert!(words("  # only a comment").unwrap().is_empty());
        assert!(words("type 'open").is_err());
        assert_eq!(words(r#"command "tellraw @s {\"text\":\"a \\\\ b\"}""#).unwrap(), ["command", r#"tellraw @s {"text":"a \\ b"}"#]);
        assert_eq!(words(r#"type "C:\dir" 'a\"b' two\ words \#1"#).unwrap(), ["type", r"C:\dir", r#"a\"b"#, "two words", "#1"]);
        assert!(words(r"type \").is_err());
        assert_eq!(words(r"shot --out C:\dir\new\a.png").unwrap(), ["shot", "--out", r"C:\dir\new\a.png"]);
    }

    #[test]
    fn values_come_from_results() {
        let mut memory = Memory::default();
        memory.learn(json!({"revision": 7, "slots": [{"id": 3, "item": {"id": "minecraft:stick"}}]}));
        memory.learn(json!({"count": 2.0, "none": null}));
        assert_eq!(memory.fill("--revision={revision}").unwrap(), "--revision=7");
        assert_eq!(memory.fill("pig{NoAI:1b}").unwrap(), "pig{NoAI:1b}");
        assert!(memory.fill("{missing}").is_err());
        let expect = |line: &str| memory.expect(&words(line).unwrap());
        for good in ["count == 2", "count > 1", "count", "no none", "no missing", "revision != 8"] {
            assert!(expect(good).is_ok(), "{good}");
        }
        for bad in ["count == 3", "none", "missing == 1", "count ~ 2", "no count"] {
            assert!(expect(bad).is_err(), "{bad}");
        }
        memory.learn(json!({"slots": [{"id": 3, "item": {"id": "minecraft:stick"}}]}));
        assert!(memory.expect(&words("slots.0.item.id contains stick").unwrap()).is_ok());
    }
}
