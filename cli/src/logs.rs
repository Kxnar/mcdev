//! Reads the game's log and newest crash report from disk, so it also works after a crash.

use crate::link::Error;
use crate::os;
use crate::request::{Level, State};
use crate::run::Run;
use serde_json::{Value, json};
use std::collections::VecDeque;
use std::fs::{self, File};
use std::io::{self, BufRead, BufReader, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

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
fn parse(line: &str) -> Option<(&str, &str, Level, &str)> {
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
    Some((time, thread, level, text))
}

#[derive(Default)]
struct Page {
    entries: VecDeque<Entry>,
    earlier: usize,
    bytes: u64,
}

/// Count all matches, keeping just the last few. A message may match only in its stack trace.
fn entries(mut log: impl BufRead, args: &State) -> io::Result<Page> {
    let least = args.level.unwrap_or(Level::Info);
    let wanted = args.contains.as_deref().unwrap_or_default().to_lowercase();
    let limit = args.limit.unwrap_or(100) as usize;
    let mut page = Page::default();
    let mut keep = |entry: Entry| {
        if !wanted.is_empty() && !entry.text.to_lowercase().contains(&wanted) {
            return;
        }
        page.entries.push_back(entry);
        if page.entries.len() > limit {
            page.entries.pop_front();
            page.earlier += 1;
        }
    };
    let mut current: Option<Entry> = None;
    let mut bytes = Vec::new();
    loop {
        bytes.clear();
        let n = log.read_until(b'\n', &mut bytes)?;
        // The game may still be writing this line. Leave it for the next call.
        let Some(line) = bytes.strip_suffix(b"\n") else { break };
        page.bytes += n as u64;
        let line = String::from_utf8_lossy(line.strip_suffix(b"\r").unwrap_or(line));
        if let Some((time, thread, level, text)) = parse(&line) {
            if let Some(entry) = current.take() {
                keep(entry);
            }
            if level >= least {
                current = Some(Entry { time: time.into(), thread: thread.into(), level, text: text.into() });
            }
        } else if let Some(entry) = &mut current {
            entry.text.push('\n');
            entry.text.push_str(&line);
        }
    }
    if let Some(entry) = current {
        keep(entry);
    }
    Ok(page)
}

fn shorten(text: &str) -> String {
    if text.len() <= TEXT_LIMIT {
        return text.into();
    }
    let end = (0..=TEXT_LIMIT).rev().find(|n| text.is_char_boundary(*n)).unwrap_or(0);
    format!("{}\n… {} more characters", &text[..end], text.len() - end)
}

fn modified(path: &Path) -> Option<SystemTime> {
    path.metadata().and_then(|m| m.modified()).ok()
}

/// The directory of whichever side ran last.
fn game(run: &Run) -> Option<PathBuf> {
    ["client", "server"].into_iter().map(|side| run.dir.join(side)).filter(|dir| dir.join("logs/latest.log").is_file()).max_by_key(|dir| modified(&dir.join("logs/latest.log")))
}

/// Same cursor as a log read, without parsing old messages before every test file.
pub fn cursor(run: &Run) -> Option<String> {
    let mut file = File::open(game(run)?.join("logs/latest.log")).ok()?;
    let id = os::file_id(&file).ok()?;
    let end = file.metadata().ok()?.len();
    let offset = last_line_end(&mut file, end).ok()?;
    Some(format!("{id}:{offset}"))
}

fn last_line_end(log: &mut (impl Read + Seek), mut end: u64) -> io::Result<u64> {
    let start = end.saturating_sub(READ_LIMIT);
    let mut block = [0; 4096];
    while end > start {
        let n = (end - start).min(block.len() as u64) as usize;
        end -= n as u64;
        log.seek(SeekFrom::Start(end))?;
        log.read_exact(&mut block[..n])?;
        if let Some(i) = block[..n].iter().rposition(|&b| b == b'\n') {
            return Ok(end + i as u64 + 1);
        }
    }
    Ok(start)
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
    let newest = fs::read_dir(game.join("crash-reports")).ok()?.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|e| e == "txt")).max_by_key(|p| modified(p))?;
    if modified(&newest)? < started {
        return None;
    }
    let text = fs::read_to_string(&newest).ok()?;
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
    let page = entries(BufReader::new(file.by_ref().take(READ_LIMIT)), args).map_err(failed)?;
    let shown: Vec<Value> = page.entries.iter().map(|e| json!({"time": e.time, "level": e.level, "thread": e.thread, "text": shorten(&e.text)})).collect();
    let mut out = json!({"file": path, "entries": shown, "cursor": format!("{id}:{}", start + page.bytes)});
    if page.earlier > 0 {
        out["earlier"] = json!(page.earlier);
    }
    if start > from {
        out["unread_bytes"] = json!(start - from);
    }
    if let Some(crash) = crash(&game, &file) {
        out["crash_report"] = crash;
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stack_traces_stay_with_their_message() {
        let log = "tail of an older entry\n[12:00:01] [Render thread/INFO] (Minecraft) hello\n[12:00:02] [Server thread/ERROR] (mod) broke\njava.lang.Error: x\n\tat a.B.c(B.java:1)\n[12:00:03] [main/WARN]: old style\n";
        let found = entries(log.as_bytes(), &State::default()).unwrap().entries;
        assert_eq!(found.len(), 3);
        assert_eq!((found[1].thread.as_str(), found[1].level), ("Server thread", Level::Error));
        assert!(found[1].text.ends_with("(B.java:1)") && found[1].text.starts_with("(mod) broke"));
        assert_eq!(found[2].text, "old style");
        assert!(Level::Error > Level::Info);
    }

    #[test]
    fn search_includes_continuations_but_skips_the_whole_entry_below_the_level() {
        let log = "[1] [a/WARN] déjà vu\r\n[2] [b/INFO] ignored\r\ndéjà vu\r\n[3] [c/WARN] other\r\n[4] [d/ERROR] failed\r\n  Déjà vu\r\n";
        let args = State { level: Some(Level::Warn), contains: Some("DÉJÀ VU".into()), limit: Some(1), ..Default::default() };
        let page = entries(BufReader::with_capacity(3, log.as_bytes()), &args).unwrap();
        assert_eq!(page.bytes, log.len() as u64);
        assert_eq!((page.earlier, page.entries.len()), (1, 1));
        assert_eq!(page.entries[0].text, "failed\n  Déjà vu");
    }

    #[test]
    fn a_skipped_header_also_ends_the_previous_stack_trace() {
        let log = b"[1] [a/WARN] first\n[2] [b/DEBUG] second\ncontinuation\n[3] [c/WARN] third\n";
        for limit in [0, 1, 2, u32::MAX] {
            let args = State { limit: Some(limit), ..Default::default() };
            let page = entries(&log[..], &args).unwrap();
            let first = 2 - limit.min(2) as usize;
            assert_eq!(page.earlier, first);
            assert_eq!(page.entries.iter().map(|e| e.text.as_str()).collect::<Vec<_>>(), ["first", "third"][first..]);
        }
    }

    #[test]
    fn the_cursor_counts_bytes_and_leaves_the_unfinished_line_for_next_time() {
        let log = b"[1] [a/WARN] \xff\r\n[2] [b/ERROR] new\n";
        let partial = &log[..log.len() - 1];
        let page = entries(partial, &State::default()).unwrap();
        assert_eq!(page.entries[0].text, "�");
        assert_eq!(page.entries.len(), 1);
        assert_eq!(page.bytes, last_line_end(&mut io::Cursor::new(partial), partial.len() as u64).unwrap());
        let next = entries(&log[page.bytes as usize..], &State::default()).unwrap();
        assert_eq!(next.entries[0].text, "new");
        assert_eq!(page.bytes + next.bytes, log.len() as u64);
    }

    #[test]
    fn a_test_starts_after_the_last_complete_line_in_the_read_window() {
        let end = |log: &[u8]| last_line_end(&mut io::Cursor::new(log), log.len() as u64).unwrap();
        assert_eq!(end(b""), 0);
        assert_eq!(end(b"partial"), 0);
        for n in [0, 1, 4095, 4096, 4097, 8193] {
            let mut log = b"one\ntwo\n".to_vec();
            log.resize(log.len() + n, b'x');
            assert_eq!(end(&log), 8);
        }
        let mut log = vec![b'x'; READ_LIMIT as usize + 20];
        log[3] = b'\n';
        assert_eq!(end(&log), 20);
        log[20] = b'\n';
        assert_eq!(end(&log), 21);
    }

    #[test]
    fn tests_pick_up_only_new_messages_even_if_the_log_is_replaced() {
        use std::io::Write;

        let dir = std::env::temp_dir().join(format!("mcdev-logs-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let run = Run { root: dir.clone(), name: "test".into(), dir };
        let log = run.dir.join("client/logs/latest.log");
        fs::create_dir_all(log.parent().unwrap()).unwrap();
        assert!(cursor(&run).is_none());
        fs::write(&log, "[1] [a/WARN] old\n[2] [a/WARN] par").unwrap();
        let after = cursor(&run);
        assert_eq!(read(&run, &State::default()).unwrap()["cursor"], json!(after));
        File::options().append(true).open(&log).unwrap().write_all(b"tial\n[3] [a/INFO] skipped\n").unwrap();
        let args = State { after, level: Some(Level::Warn), ..Default::default() };
        let page = read(&run, &args).unwrap();
        assert_eq!(page["entries"], json!([{"time":"2","thread":"a","level":"warn","text":"partial"}]));
        fs::rename(&log, log.with_extension("old")).unwrap();
        fs::write(&log, "[4] [a/ERROR] new file longer than the previous offset\n").unwrap();
        let page = read(&run, &args).unwrap();
        assert_eq!(page["entries"][0]["text"], "new file longer than the previous offset");
        fs::remove_dir_all(&run.dir).unwrap();
    }
}
