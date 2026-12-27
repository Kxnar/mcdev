//! Reads the game's log and newest crash report from disk, so it also works after a crash.

use crate::link::Error;
use crate::lifecycle;
use crate::os;
use crate::request::{Level, State};
use crate::run::Run;
use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::thread::sleep;
use std::time::{Duration, Instant, SystemTime};

/// Enough for any single reload or crash. Older text is behind it in the file.
const READ_LIMIT: u64 = 8 << 20;
const TEXT_LIMIT: usize = 4000;

struct Entry {
    time: String,
    thread: String,
    level: Level,
    text: String,
}

/// `[12:34:56] [Render thread/INFO] (Minecraft) text`. Anything else continues the entry before it.
fn parse(line: &str) -> Option<Entry> {
    let rest = line.strip_prefix('[')?;
    let (time, rest) = rest.split_once("] [")?;
    if !time.starts_with(|c: char| c.is_ascii_digit()) {
        return None;
    }
    let (origin, text) = rest.split_once(']')?;
    let (thread, level) = origin.rsplit_once('/')?;
    let level = match level {
        "TRACE" | "DEBUG" => Level::Debug,
        "INFO" => Level::Info,
        "WARN" => Level::Warn,
        "ERROR" | "FATAL" => Level::Error,
        _ => return None,
    };
    let text = text.strip_prefix(':').unwrap_or(text).trim_start();
    Some(Entry { time: time.into(), thread: thread.into(), level, text: text.into() })
}

fn entries(text: &str) -> Vec<Entry> {
    let mut out: Vec<Entry> = vec![];
    for line in text.lines() {
        match (parse(line), out.last_mut()) {
            (Some(entry), _) => out.push(entry),
            (None, Some(last)) => {
                last.text.push('\n');
                last.text.push_str(line);
            }
            // The rest of an entry that began before the cursor.
            (None, None) => {}
        }
    }
    out
}

fn shorten(text: &str) -> String {
    if text.len() <= TEXT_LIMIT {
        return text.into();
    }
    let end = (0..=TEXT_LIMIT).rev().find(|n| text.is_char_boundary(*n)).unwrap_or(0);
    format!("{}\n… {} more characters", &text[..end], text.len() - end)
}

fn describe(entry: &Entry) -> Value {
    let mut out = json!({"time": entry.time, "level": entry.level, "thread": entry.thread, "text": shorten(&entry.text)});
    // A long stack trace is cut before the part that matters most.
    if let Some(cause) = cause(&entry.text) {
        out["cause"] = json!(cause);
    }
    out
}

fn modified(path: &Path) -> Option<SystemTime> {
    path.metadata().and_then(|m| m.modified()).ok()
}

/// The directory of whichever side ran last.
fn game(run: &Run) -> Option<PathBuf> {
    ["client", "server"].into_iter().map(|side| run.dir.join(side)).filter(|dir| dir.join("logs/latest.log").is_file()).max_by_key(|dir| modified(&dir.join("logs/latest.log")))
}

/// When the game that wrote this log was started. dev.gradle lists the resources just before that, unless
/// it is another start that has no log yet. Windows gives a new log the creation time of the one it replaces.
fn started(game: &Path, log: &File) -> Option<SystemTime> {
    let log = log.metadata().ok()?;
    let (created, written) = (log.created().ok()?, log.modified().ok()?);
    let launched = game.parent().and_then(|run| modified(&run.join("resources"))).filter(|time| *time <= written);
    Some(launched.map_or(created, |time| time.max(created)))
}

/// A crash report no older than the log, which is about the run the log describes.
fn crash(game: &Path, log: &File) -> Option<Value> {
    let started = started(game, log)?;
    let files = |dir: PathBuf| fs::read_dir(dir).into_iter().flatten().flatten().map(|e| e.path());
    let reports = files(game.join("crash-reports")).filter(|p| p.extension().is_some_and(|e| e == "txt"));
    // What Java leaves when it crashes itself.
    let fatal = files(game.to_path_buf()).filter(|p| p.file_name().is_some_and(|n| n.to_string_lossy().starts_with("hs_err_pid")));
    let newest = reports.chain(fatal).max_by_key(|p| modified(p))?;
    if modified(&newest)? < started {
        return None;
    }
    let text = String::from_utf8_lossy(&fs::read(&newest).ok()?).into_owned();
    // The part up to the first section holds the description and the stack trace.
    let head = text.split("\n\nA detailed walkthrough").next().unwrap_or(&text);
    Some(json!({"file": newest, "text": shorten(head)}))
}

pub fn read(run: &Run, args: &State) -> Result<Value, Error> {
    let failed = |e: std::io::Error| Error::new("unavailable", format!("the log cannot be read: {e}"));
    let game = game(run).ok_or_else(|| Error::new("no_log", format!("run {} has no log yet ({})", run.name, run.dir.display())))?;
    let path = game.join("logs/latest.log");
    let mut file = File::open(&path).map_err(failed)?;
    let meta = file.metadata().map_err(failed)?;
    let id = os::file_id(&file).map_err(failed)?;
    let from = match &args.after {
        None => 0,
        Some(cursor) => {
            let bad = || Error::new("bad_request", format!("{cursor} is not a cursor from logs"));
            let (known, offset) = cursor.split_once(':').ok_or_else(bad)?;
            let (known, offset): (u64, u64) = (known.parse().map_err(|_| bad())?, offset.parse().map_err(|_| bad())?);
            // A new game starts a new file, and all of it is news.
            if known == id && offset <= meta.len() { offset } else { 0 }
        }
    };
    let start = from.max(meta.len().saturating_sub(READ_LIMIT));
    file.seek(SeekFrom::Start(start)).map_err(failed)?;
    let mut bytes = vec![];
    file.by_ref().take(READ_LIMIT).read_to_end(&mut bytes).map_err(failed)?;
    // The game may be in the middle of a line.
    let whole = bytes.iter().rposition(|b| *b == b'\n').map_or(0, |n| n + 1);
    let text = String::from_utf8_lossy(&bytes[..whole]);

    let least = args.level.unwrap_or(Level::Info);
    let wanted = args.contains.as_deref().unwrap_or_default().to_lowercase();
    let found: Vec<Entry> = entries(&text).into_iter().filter(|e| e.level >= least && e.text.to_lowercase().contains(&wanted)).collect();
    let limit = args.limit.unwrap_or(100) as usize;
    let skipped = found.len().saturating_sub(limit);
    let shown: Vec<Value> = found[skipped..].iter().map(describe).collect();
    let mut out = json!({"file": path, "entries": shown, "cursor": format!("{id}:{}", start + whole as u64)});
    if skipped > 0 {
        out["earlier"] = json!(skipped);
    }
    if start > from {
        out["unread_bytes"] = json!(start - from);
    }
    if let Some(crash) = crash(&game, &file) {
        out["crash_report"] = crash;
    }
    Ok(out)
}

/// The root cause in a stack trace: what the last exception says.
fn cause(text: &str) -> Option<&str> {
    text.lines().filter_map(|line| line.trim_start().strip_prefix("Caused by: ")).last().or_else(|| {
        // Without one, the exception is on the line above its first frame.
        let lines: Vec<&str> = text.lines().collect();
        lines.iter().position(|line| line.trim_start().starts_with("at ")).and_then(|n| n.checked_sub(1)).map(|n| lines[n])
    })
}

/// What the bridge logs after a Java reload.
const RELOADED: &str = "Java reload replaced ";

/// The exception in a crash report, or what Java says about its own crash.
fn exception(report: &str) -> Option<&str> {
    let mut lines = report.lines();
    if report.starts_with('#') {
        return report.lines().map(|l| l.trim_start_matches('#').trim()).find(|l| ["SIG", "EXCEPTION_", "Error"].iter().any(|sign| l.contains(sign)));
    }
    lines.by_ref().find(|l| l.starts_with("Description: "))?;
    lines.find(|l| !l.trim().is_empty()).map(str::trim)
}

/// Seconds of the day in a log entry's time.
fn seconds(time: &str) -> Option<i64> {
    time.split([':', '.']).take(3).try_fold(0, |sum, part| Some(sum * 60 + part.parse::<i64>().ok()?))
}

/// A crash that explains why the game does not answer, unless someone has started another since.
fn crashed(run: &Run, error: &Error) -> Option<Error> {
    let gone = || !os::locked(&run.dir.join("lock"));
    let mut patience = Instant::now() + Duration::from_secs(if error.code == "connection_lost" { 5 } else { 0 });
    let (report, log) = loop {
        let args = State { limit: Some(u32::MAX), ..State::default() };
        let mut log = read(run, &args).ok()?;
        if let Some(report) = log.get_mut("crash_report") {
            break (report.take(), log);
        }
        if gone() {
            // The report is written before the process ends.
            patience = patience.min(Instant::now() + Duration::from_millis(500));
        }
        if Instant::now() >= patience {
            return None;
        }
        sleep(Duration::from_millis(100));
    };
    let file = PathBuf::from(report["file"].as_str()?);
    let time = modified(&file)?;
    let next = lifecycle::last(run).and_then(|l| l["begun"].as_u64()).map(|ms| SystemTime::UNIX_EPOCH + Duration::from_millis(ms));
    if gone() && (next.is_some_and(|begun| begun > time) || lifecycle::building(run, Some(time))) {
        return None;
    }
    let text = report["text"].as_str()?;
    let exception = exception(text).unwrap_or("see the report");
    let mut message = format!("the game crashed: {exception}");
    let mut detail = json!({"crash_report": file, "exception": exception});
    let entries = log["entries"].as_array()?;
    if let Some(reload) = entries.iter().rfind(|e| e["text"].as_str().is_some_and(|t| t.contains(RELOADED))) {
        let what = reload["text"].as_str().and_then(|t| t.split_once(RELOADED)).map(|(_, names)| names).unwrap_or_default();
        let last = entries.last().and_then(|e| seconds(e["time"].as_str()?));
        let ago = last.zip(reload["time"].as_str().and_then(seconds)).map(|(end, then)| (end - then).rem_euclid(86_400));
        detail["last_java_reload"] = json!({"replaced": what, "seconds_before": ago});
        message += ". Java was reloaded before that. Objects made earlier keep the state the old code gave them, so check whether it also crashes after a fresh start";
    }
    Some(Error { code: "crashed".into(), message, detail: Some(detail) })
}

/// Adds what only the files on disk tell: that the game crashed, or why a world did not load.
pub fn explain(run: &Run, mut error: Error) -> Error {
    if ["not_running", "connection_lost", "not_ready", "world_closed", "startup_failed"].contains(&error.code.as_str()) {
        if let Some(crash) = crashed(run, &error) {
            if error.code != "startup_failed" {
                return crash;
            }
            // The launch says more, and keeps its own code.
            error.message += &format!(", because {}", crash.message);
            error.detail.get_or_insert(json!({}))["crash_report"] = crash.detail.unwrap_or_default()["crash_report"].take();
        } else if error.code == "not_running" && (lifecycle::launching(run) || lifecycle::building(run, None)) {
            error.message = "the game is still being built or started. `mcdev wait ready` waits for it and says if that fails".into();
        }
        return error;
    }
    if error.code != "world_failed" {
        return error;
    }
    let args = State { level: Some(Level::Warn), limit: Some(u32::MAX), ..State::default() };
    let entries = read(run, &args).ok().and_then(|mut log| log["entries"].as_array_mut().map(std::mem::take)).unwrap_or_default();
    let text = |entry: &Value| entry["text"].as_str().unwrap_or_default().to_string();
    // Minecraft's own words in every version. Other complaints, such as about Realms, are not about this.
    match entries.iter().rfind(|e| text(e).contains("can't proceed with server load")) {
        Some(found) => {
            if let Some(cause) = found["cause"].as_str() {
                error.message = format!("{}: {cause}", error.message);
            }
            error.message += ". Fix that and start the game again";
            error.detail.get_or_insert(json!({}))["log"] = json!([found]);
        }
        None => {
            error.message += ". The log may say why";
            error.detail.get_or_insert(json!({}))["log"] = json!(entries[entries.len().saturating_sub(5)..]);
        }
    }
    error
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stack_traces_stay_with_their_message() {
        let log = "tail of an older entry\n[12:00:01] [Render thread/INFO] (Minecraft) hello\n[12:00:02] [Server thread/ERROR] (mod) broke\njava.lang.Error: x\n\tat a.B.c(B.java:1)\n[12:00:03] [main/WARN]: old style\n";
        let found = entries(log);
        assert_eq!(found.len(), 3);
        assert_eq!((found[1].thread.as_str(), found[1].level), ("Server thread", Level::Error));
        assert!(found[1].text.ends_with("(B.java:1)") && found[1].text.starts_with("(mod) broke"));
        assert_eq!(found[2].text, "old style");
        assert!(Level::Error > Level::Info);
    }

    #[test]
    fn a_crash_report_names_its_exception() {
        assert_eq!(exception("---- Minecraft Crash Report ----\n// Oops\n\nTime: now\nDescription: Ticking entity\n\njava.lang.Error: x\n\tat a.B"), Some("java.lang.Error: x"));
        assert_eq!(exception("#\n# A fatal error has been detected by the Java Runtime Environment:\n#\n#  SIGSEGV (0xb) at pc=0x1\n"), Some("SIGSEGV (0xb) at pc=0x1"));
        assert_eq!(exception("#\r\n# A fatal error has been detected by the Java Runtime Environment:\r\n#\r\n#  EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x1\r\n"), Some("EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x1"));
        assert_eq!((seconds("23:59:58"), seconds("00:00:03")), (Some(86_398), Some(3)));
    }

    #[test]
    fn a_stack_trace_has_a_cause() {
        assert_eq!(cause("(mod) broke\na.Outer: x\n\tat a.B.c(B.java:1)\nCaused by: a.Middle: y\n\tat a.B\nCaused by: a.Root: z\n\t... 3 more"), Some("a.Root: z"));
        assert_eq!(cause("(mod) broke\njava.lang.Error: x\n\tat a.B.c(B.java:1)"), Some("java.lang.Error: x"));
        assert_eq!(cause("(mod) only words"), None);
    }
}
