//! Recordings. The game sends raw frames and ffmpeg encodes them, in a process of its own so that a
//! recording can start with one command and end with another.

use crate::link::{self, Cancel, Error};
use crate::os;
use crate::request::{Record, RecordAction, Request, Stage};
use crate::run::Run;
use serde_json::{Value, json};
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::thread::sleep;
use std::time::{Duration, Instant};

fn status_file(run: &Run) -> PathBuf {
    run.dir.join("recording.json")
}

fn note(run: &Run, status: &Value) -> io::Result<()> {
    let next = run.dir.join("recording.json.new");
    fs::write(&next, status.to_string())?;
    fs::rename(next, status_file(run))
}

fn status(run: &Run) -> Option<Value> {
    serde_json::from_slice(&fs::read(status_file(run)).ok()?).ok()
}

fn no_ffmpeg(e: io::Error) -> Error {
    Error::new("no_ffmpeg", format!("ffmpeg cannot be started: {e}"))
}

/// Holds each frame until the next one, because the game may draw fewer than the video has.
pub struct Encoder {
    child: Child,
    last: Vec<u8>,
    written: u64,
}

impl Encoder {
    fn start(out: &Path, about: &Value, alpha: bool) -> io::Result<Encoder> {
        let size = format!("{}x{}", about["width"], about["height"]);
        let webm = out.extension().is_some_and(|e| e == "webm");
        let mut command = Command::new("ffmpeg");
        command.args(["-nostdin", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", &size, "-framerate", &about["fps"].to_string(), "-i", "-"]);
        // Video formats with shared colour need even sides.
        command.args(["-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2:color=black@0"]);
        if webm {
            command.args(["-c:v", "libvpx-vp9", "-crf", "24", "-b:v", "0", "-deadline", "realtime", "-cpu-used", "6", "-row-mt", "1", "-pix_fmt", if alpha { "yuva420p" } else { "yuv420p" }]);
        } else {
            command.args(["-c:v", "libx264", "-preset", "veryfast", "-crf", "18", "-pix_fmt", "yuv420p", "-movflags", "+faststart"]);
        }
        let child = command.arg(out).stdin(Stdio::piped()).stdout(Stdio::null()).stderr(Stdio::piped()).spawn()?;
        Ok(Encoder { child, last: vec![], written: 0 })
    }

    /// Repeats the last frame until the video has this many.
    fn hold(&mut self, frames: u64) -> io::Result<()> {
        let pipe = self.child.stdin.as_mut().ok_or(io::ErrorKind::BrokenPipe)?;
        while self.written < frames && !self.last.is_empty() {
            pipe.write_all(&self.last)?;
            self.written += 1;
        }
        Ok(())
    }

    fn put(&mut self, index: u64, pixels: Vec<u8>) -> io::Result<()> {
        self.hold(index)?;
        self.child.stdin.as_mut().ok_or(io::ErrorKind::BrokenPipe)?.write_all(&pixels)?;
        self.written = index + 1;
        self.last = pixels;
        Ok(())
    }

    fn finish(mut self) -> Result<u64, Error> {
        drop(self.child.stdin.take());
        let failed = |text: String| Error::new("encode_failed", format!("ffmpeg failed: {}", text.trim()));
        let done = self.child.wait_with_output().map_err(|e| failed(e.to_string()))?;
        if !done.status.success() {
            return Err(failed(String::from_utf8_lossy(&done.stderr).into()));
        }
        Ok(self.written)
    }
}

/// Runs one recording from start to end.
fn run_recording(run: &Run, record: &Record, out: &Path, mut begun: impl FnMut()) -> Result<Value, Error> {
    let game = Record { action: Some(RecordAction::Record), ..record.clone() };
    let mut encoder: Option<Encoder> = None;
    let alpha = record.stage == Some(Stage::Ui);
    let result = link::stream(run, &Request::Record(game), &Cancel::default(), |about, index, pixels| {
        if encoder.is_none() {
            encoder = Some(Encoder::start(out, about, alpha)?);
            begun();
        }
        encoder.as_mut().unwrap().put(index, pixels)
    });
    if let (Some(encoder), Ok(result)) = (&mut encoder, &result) {
        // If this fails, ffmpeg has ended and finishing says why.
        let _ = encoder.hold(result["frames"].as_u64().unwrap_or(0));
    }
    // ffmpeg's own words explain a broken pipe best, so it goes first.
    let encoded = encoder.map(Encoder::finish).transpose()?;
    let mut result = result?;
    let frames = encoded.ok_or_else(|| Error::new("no_frames", "the game drew no frame to record"))?;
    result["file"] = json!(out);
    result["frames"] = json!(frames);
    Ok(result)
}

fn target(run: &Run, record: &Record) -> Result<PathBuf, Error> {
    let failed = |e: io::Error| Error::new("write_failed", e.to_string());
    Command::new("ffmpeg").arg("-version").stdout(Stdio::null()).stderr(Stdio::null()).status().map_err(no_ffmpeg)?;
    let path = match &record.out {
        Some(out) => std::path::absolute(out).map_err(failed)?,
        None => {
            let dir = run.dir.join("recordings");
            fs::create_dir_all(&dir).map_err(failed)?;
            let kind = if record.stage == Some(Stage::Ui) { "webm" } else { "mp4" };
            (1..).map(|n| dir.join(format!("{n:04}.{kind}"))).find(|p| !p.exists()).unwrap()
        }
    };
    if !path.extension().is_some_and(|e| e == "mp4" || e == "webm") {
        return Err(Error::new("bad_request", "a recording must end in .mp4 or .webm"));
    }
    if record.stage == Some(Stage::Ui) && path.extension().is_some_and(|e| e == "mp4") {
        return Err(Error::new("bad_request", "mp4 cannot hold the transparency of the ui stage, use .webm"));
    }
    Ok(path)
}

/// The hidden command behind `record start`. Its result waits in the run directory for `record stop`.
pub fn work(run: &Run, record: &str) -> Result<(), Error> {
    let record: Record = serde_json::from_str(record).map_err(|e| Error::new("bad_request", e.to_string()))?;
    let out = PathBuf::from(record.out.clone().unwrap_or_default());
    let pid = std::process::id();
    let status = match run_recording(run, &record, &out, || {
        let _ = note(run, &json!({"state": "recording", "pid": pid, "file": out}));
    }) {
        Ok(result) => json!({"state": "done", "pid": pid, "result": result}),
        Err(error) => json!({"state": "failed", "pid": pid, "error": error}),
    };
    note(run, &status).map_err(|e| Error::new("write_failed", e.to_string()))
}

/// Waits until the worker has got as far as `past`.
fn outcome(run: &Run, pid: u64, deadline: Instant, past: &str, mut gone: impl FnMut() -> bool) -> Result<Value, Error> {
    loop {
        let ended = gone();
        if let Some(status) = status(run).filter(|s| s["pid"] == pid && s["state"] != past) {
            if status["state"] == "failed" {
                let error = &status["error"];
                let text = |key: &str| error[key].as_str().unwrap_or("unknown").to_string();
                return Err(Error { code: text("code"), message: text("message"), detail: error.get("detail").cloned() });
            }
            return Ok(status);
        }
        if ended {
            return Err(Error::new("record_failed", "the recording ended without a result"));
        }
        if Instant::now() > deadline {
            return Err(Error::new("timeout", "the recording has not finished in time"));
        }
        sleep(Duration::from_millis(30));
    }
}

fn alive(pid: u64) -> bool {
    u32::try_from(pid).is_ok_and(os::is_recorder)
}

fn start(run: &Run, record: &Record) -> Result<Value, Error> {
    if status(run).is_some_and(|s| s["state"] == "recording" && alive(s["pid"].as_u64().unwrap_or(0))) {
        return Err(Error::new("busy", "a recording is already running, stop it first"));
    }
    if !run.check()? {
        return Err(run.not_running());
    }
    let out = target(run, record)?;
    let record = Record { out: Some(out.to_string_lossy().into()), ..record.clone() };
    let failed = |e: io::Error| Error::new("record_failed", e.to_string());
    let mut command = Command::new(std::env::current_exe().map_err(failed)?);
    command
        .args(["record-worker", &json!(record).to_string()])
        .current_dir(&run.root)
        .env("MCDEV_PROJECT", &run.root)
        .env("MCDEV_RUN", &run.name)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    // The recording must outlive the shell this command runs in.
    let mut child = os::spawn_detached(&mut command).map_err(failed)?;
    let pid = u64::from(child.id());
    let status = outcome(run, pid, Instant::now() + Duration::from_secs(30), "", || matches!(child.try_wait(), Ok(Some(_))))?;
    Ok(status.get("result").cloned().unwrap_or(json!({"recording": true, "file": out})))
}

fn stop(run: &Run, record: &Record) -> Result<Value, Error> {
    let Some(status) = status(run) else { return Err(Error::new("not_recording", "no recording was started")) };
    let pid = status["pid"].as_u64().unwrap_or(0);
    if status["state"] == "recording" {
        match link::send(run, &Request::Record(Record { action: Some(RecordAction::Stop), ..Record::default() }), &Cancel::default()) {
            // It may just have ended by itself.
            Err(e) if e.code != "not_recording" && e.code != "not_running" => return Err(e),
            _ => {}
        }
    }
    let deadline = Instant::now() + Duration::from_millis(record.timeout_ms.unwrap_or(60_000));
    let status = outcome(run, pid, deadline, "recording", || !alive(pid))?;
    // Each result is told once.
    let _ = fs::remove_file(status_file(run));
    Ok(status["result"].clone())
}

pub fn record(run: &Run, record: &Record) -> Result<Value, Error> {
    match record.action.unwrap_or(RecordAction::Record) {
        RecordAction::Start => start(run, record),
        RecordAction::Stop => stop(run, record),
        RecordAction::Record => {
            if record.seconds.is_none() {
                return Err(Error::new("bad_request", "give seconds, or use start and stop"));
            }
            let out = target(run, record)?;
            run_recording(run, record, &out, || {})
        }
    }
}

/// Evenly spaced frames of a video or a capture directory in one picture.
pub fn sheet(input: &Path, out: &Path, columns: u32, rows: u32, width: u32) -> Result<Value, Error> {
    let tiles = columns * rows;
    let mut pictures: Vec<PathBuf> = vec![];
    let frames: u64 = if input.is_dir() {
        let entries = fs::read_dir(input).map_err(|e| Error::new("bad_request", e.to_string()))?.flatten();
        pictures.extend(entries.map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "png")));
        pictures.sort();
        pictures.len() as u64
    } else {
        let probe = Command::new("ffprobe").args(["-v", "error", "-select_streams", "v:0", "-count_packets", "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0"]).arg(input).output().map_err(no_ffmpeg)?;
        String::from_utf8_lossy(&probe.stdout).trim().trim_end_matches(',').parse().unwrap_or(0)
    };
    if frames == 0 {
        return Err(Error::new("bad_request", format!("{} holds no frames", input.display())));
    }
    let shown = frames.min(u64::from(tiles));
    let picked: Vec<u64> = (0..shown).map(|i| if shown == 1 { 0 } else { i * (frames - 1) / (shown - 1) }).collect();
    let mut filter = format!("scale={width}:-1,tile={columns}x{rows}:padding=4");
    let mut command = Command::new("ffmpeg");
    command.args(["-nostdin", "-loglevel", "error", "-y"]);
    if pictures.is_empty() {
        let choice = picked.iter().map(|n| format!("eq(n,{n})")).collect::<Vec<_>>().join("+");
        filter = format!("select='{choice}',{filter}");
        command.arg("-i").arg(input).stdin(Stdio::null());
    } else {
        // Not every ffmpeg can look for files by itself.
        command.args(["-f", "image2pipe", "-c:v", "png", "-i", "-"]).stdin(Stdio::piped());
    }
    let mut child = command.args(["-vf", &filter, "-fps_mode", "vfr", "-frames:v", "1", "-update", "1"]).arg(out).stdout(Stdio::null()).stderr(Stdio::piped()).spawn().map_err(no_ffmpeg)?;
    if let Some(mut pipe) = child.stdin.take() {
        for n in &picked {
            let picture = &pictures[*n as usize];
            let bytes = fs::read(picture).map_err(|e| Error::new("bad_request", format!("{}: {e}", picture.display())))?;
            // If ffmpeg has ended, it says why.
            if pipe.write_all(&bytes).is_err() {
                break;
            }
        }
    }
    let done = child.wait_with_output().map_err(no_ffmpeg)?;
    if !done.status.success() {
        return Err(Error::new("encode_failed", format!("ffmpeg failed: {}", String::from_utf8_lossy(&done.stderr).trim())));
    }
    Ok(json!({"file": out, "frames": picked, "of": frames}))
}
