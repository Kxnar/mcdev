//! Recordings. The game sends raw frames and ffmpeg encodes them, in a process of its own so that a
//! recording can start with one command and end with another.

use crate::link::{self, Cancel, Error, Part};
use crate::os;
use crate::request::{Record, RecordAction, Request, Stage};
use crate::run::Run;
use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{self, BufWriter, Write};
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

/// Samples a second, each two channels of 16 bits.
const RATE: u64 = 48_000;

/// The sound of a recording, which joins the video when both are complete.
struct Sound {
    path: PathBuf,
    file: BufWriter<File>,
    samples: u64,
    peak: u32,
    squares: f64,
}

impl Sound {
    fn new(out: &Path) -> io::Result<Sound> {
        let path = beside(out, "pcm");
        Ok(Sound { file: BufWriter::new(File::create(&path)?), path, samples: 0, peak: 0, squares: 0.0 })
    }

    fn put(&mut self, pcm: &[u8]) -> io::Result<()> {
        for sample in pcm.chunks_exact(2) {
            let value = i16::from_le_bytes([sample[0], sample[1]]);
            self.peak = self.peak.max(u32::from(value.unsigned_abs()));
            self.squares += f64::from(value) * f64::from(value);
        }
        self.samples += pcm.len() as u64 / 4;
        self.file.write_all(pcm)
    }

    /// How loud it is, in decibels below the loudest a file can hold.
    fn levels(&self) -> Value {
        // OpenAL adds the faintest noise to silence.
        if self.peak <= 2 {
            return json!({"silent": true});
        }
        let decibels = |level: f64| (200.0 * (level / 32768.0).log10()).round() / 10.0;
        let mut out = json!({"peak_db": decibels(f64::from(self.peak)), "mean_db": decibels((self.squares / (self.samples * 2) as f64).sqrt())});
        if self.peak >= 32767 {
            out["clipped"] = json!(true);
        }
        out
    }

    /// Joins it to the finished video, exactly as long as that is.
    fn join(mut self, video: &Path, seconds: f64) -> Result<Value, Error> {
        let failed = |text: String| Error::new("encode_failed", format!("the sound could not be added: {}", text.trim()));
        self.file.flush().map_err(|e| failed(e.to_string()))?;
        let extension = video.extension().unwrap_or_default().to_string_lossy().into_owned();
        let joined = beside(video, &extension);
        let codec = if extension == "webm" { "libopus" } else { "aac" };
        let mut command = ffmpeg();
        command.arg("-i").arg(video).args(["-f", "s16le", "-ar", &RATE.to_string(), "-ac", "2", "-i"]).arg(&self.path);
        command.args(["-map", "0:v", "-map", "1:a", "-c:v", "copy", "-c:a", codec, "-b:a", "192k", "-af", "apad", "-t", &format!("{seconds:.6}")]);
        if extension == "mp4" {
            command.args(["-movflags", "+faststart"]);
        }
        let done = command.arg(&joined).output().map_err(no_ffmpeg)?;
        if !done.status.success() {
            let _ = fs::remove_file(&joined);
            return Err(failed(String::from_utf8_lossy(&done.stderr).into()));
        }
        fs::rename(&joined, video).map_err(|e| failed(e.to_string()))?;
        Ok(self.levels())
    }
}

impl Drop for Sound {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.path);
    }
}

/// A hidden name for something temporary next to a file.
fn beside(out: &Path, extension: &str) -> PathBuf {
    out.with_file_name(format!(".{}.{}.{extension}", out.file_name().unwrap_or_default().to_string_lossy(), std::process::id()))
}

/// Runs one recording from start to end.
fn run_recording(run: &Run, record: &Record, out: &Path, mut begun: impl FnMut()) -> Result<Value, Error> {
    let game = Record { action: Some(RecordAction::Record), ..record.clone() };
    let mut encoder: Option<Encoder> = None;
    let alpha = record.stage == Some(Stage::Ui);
    let mut sound: Option<Sound> = None;
    let mut fps = 60.0;
    let result = link::stream(run, &Request::Record(game), &Cancel::default(), |part| match part {
        Part::Raw(about, index, pixels) => {
            if encoder.is_none() {
                encoder = Some(Encoder::start(out, about, alpha)?);
                fps = about["fps"].as_f64().unwrap_or(fps);
                begun();
            }
            encoder.as_mut().unwrap().put(index, pixels)
        }
        Part::Sound(pcm) => {
            if sound.is_none() {
                sound = Some(Sound::new(out)?);
            }
            sound.as_mut().unwrap().put(&pcm)
        }
        Part::Png(..) => Err(io::Error::other("unexpected image")),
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
    if let Some(sound) = sound {
        result["sound"] = sound.join(out, frames as f64 / fps)?;
    }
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
    let ended = outcome(run, pid, deadline, "recording", || !alive(pid));
    // Each result is told once, a failure too.
    if !matches!(&ended, Err(e) if e.code == "timeout" && alive(pid)) {
        let _ = fs::remove_file(status_file(run));
    }
    Ok(ended?["result"].clone())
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

/// `sheet INPUT OUT` for a video or directory, `sheet PICTURE... --out OUT` for pictures. The last of several
/// pictures is never taken for the output, because that would overwrite it.
pub fn sheet(files: &[PathBuf], out: Option<&Path>, tiles: Option<(u32, u32)>, width: u32) -> Result<Value, Error> {
    let still = |path: &PathBuf| !path.is_dir() && path.extension().is_some_and(|e| ["png", "jpg", "jpeg"].iter().any(|x| e.eq_ignore_ascii_case(x)));
    match (files, out) {
        ([input], Some(out)) if !still(input) => frames(input, out, tiles, width),
        ([input, out], None) if !still(input) => frames(input, out, tiles, width),
        (_, None) => Err(Error::new("bad_request", "name the picture to write: mcdev sheet a.png b.png --out sheet.png")),
        (pictures, Some(out)) => {
            if let Some(other) = pictures.iter().find(|p| !still(p)) {
                return Err(Error::new("bad_request", format!("{} is not a PNG or JPEG. Give either pictures, or one video or directory", other.display())));
            }
            stills(pictures, out, tiles, width)
        }
    }
}

/// Runs ffmpeg for one picture, with the files in `fed` as its standard input.
fn write_picture(command: &mut Command, fed: &[&Path], out: &Path) -> Result<(), Error> {
    command.args(["-frames:v", "1", "-update", "1"]).arg(out);
    command.stdin(if fed.is_empty() { Stdio::null() } else { Stdio::piped() }).stdout(Stdio::null()).stderr(Stdio::piped());
    let mut child = command.spawn().map_err(no_ffmpeg)?;
    if let Some(mut pipe) = child.stdin.take() {
        for picture in fed {
            let bytes = fs::read(picture).map_err(|e| Error::new("bad_request", format!("{}: {e}", picture.display())))?;
            // If ffmpeg has ended, it says why.
            if pipe.write_all(&bytes).is_err() {
                break;
            }
        }
    }
    let done = child.wait_with_output().map_err(no_ffmpeg)?;
    if done.status.success() { Ok(()) } else { Err(Error::new("encode_failed", format!("ffmpeg failed: {}", String::from_utf8_lossy(&done.stderr).trim()))) }
}

fn ffmpeg() -> Command {
    let mut command = Command::new("ffmpeg");
    command.args(["-nostdin", "-loglevel", "error", "-y"]);
    command
}

/// Near a square, wider than high.
fn fitting(count: u32) -> (u32, u32) {
    let columns = (1..).find(|n| n * n >= count).unwrap_or(1);
    (columns, count.div_ceil(columns))
}

/// Pictures in the order given, each fitted into a tile of the first one's shape.
fn stills(pictures: &[PathBuf], out: &Path, tiles: Option<(u32, u32)>, width: u32) -> Result<Value, Error> {
    let bad = |text: String| Error::new("bad_request", text);
    let count = pictures.len() as u32;
    let (columns, rows) = tiles.unwrap_or_else(|| fitting(count));
    if columns * rows < count {
        return Err(bad(format!("{count} pictures do not fit into {columns}x{rows} tiles")));
    }
    if let Some(missing) = pictures.iter().find(|p| !p.is_file()) {
        return Err(bad(format!("{} does not exist", missing.display())));
    }
    if let (Ok(target), Some(same)) = (out.canonicalize(), pictures.iter().find(|p| p.canonicalize().ok() == out.canonicalize().ok())) {
        return Err(bad(format!("{} is also one of the pictures, given as {}", target.display(), same.display())));
    }
    let probe = Command::new("ffprobe").args(["-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0"]).arg(&pictures[0]).output().map_err(no_ffmpeg)?;
    let text = String::from_utf8_lossy(&probe.stdout).into_owned();
    let size: Vec<u64> = text.trim().split(',').filter_map(|n| n.parse().ok()).collect();
    let &[wide, high] = &size[..] else { return Err(bad(format!("{} cannot be read as a picture", pictures[0].display()))) };
    let height = (u64::from(width) * high / wide.max(1)).max(1);
    let mut command = ffmpeg();
    let mut filter = String::new();
    for (n, picture) in pictures.iter().enumerate() {
        command.arg("-i").arg(picture);
        filter += &format!("[{n}:v]scale={width}:{height}:force_original_aspect_ratio=decrease,pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,setsar=1,format=rgb24[p{n}];");
    }
    filter += &(0..count).map(|n| format!("[p{n}]")).collect::<String>();
    filter += &format!("concat=n={count}:v=1,tile={columns}x{rows}:padding=4");
    write_picture(command.args(["-filter_complex", &filter]), &[], out)?;
    Ok(json!({"file": out, "pictures": count, "tiles": [columns, rows]}))
}

/// Evenly spaced frames of a video or a capture directory in one picture.
fn frames(input: &Path, out: &Path, tiles: Option<(u32, u32)>, width: u32) -> Result<Value, Error> {
    let (columns, rows) = tiles.unwrap_or((4, 3));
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
    let mut command = ffmpeg();
    let mut fed = vec![];
    if pictures.is_empty() {
        let choice = picked.iter().map(|n| format!("eq(n,{n})")).collect::<Vec<_>>().join("+");
        filter = format!("select='{choice}',{filter}");
        command.arg("-i").arg(input);
    } else {
        // Not every ffmpeg can look for files by itself.
        command.args(["-f", "image2pipe", "-c:v", "png", "-i", "-"]);
        fed.extend(picked.iter().map(|n| pictures[*n as usize].as_path()));
    }
    write_picture(command.args(["-vf", &filter, "-fps_mode", "vfr"]), &fed, out)?;
    Ok(json!({"file": out, "frames": picked, "of": frames}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loudness_is_measured() {
        let mut sound = Sound::new(&std::env::temp_dir().join(format!("mcdev-loudness-{}.mp4", std::process::id()))).unwrap();
        assert_eq!(sound.levels(), json!({"silent": true}));
        sound.put(&[0x00, 0x40, 0x00, 0xc0].repeat(100)).unwrap();
        assert_eq!(sound.levels(), json!({"peak_db": -6.0, "mean_db": -6.0}));
        sound.put(&[0xff, 0x7f, 0, 0]).unwrap();
        assert_eq!(sound.levels()["clipped"], true);
    }

    #[test]
    fn pictures_need_a_named_output() {
        let files = |names: &[&str]| names.iter().map(PathBuf::from).collect::<Vec<_>>();
        for names in [&["a.png"][..], &["a.png", "b.png"], &["a.png", "b.png", "c.png"], &["a.mp4"]] {
            assert_eq!(sheet(&files(names), None, None, 480).unwrap_err().code, "bad_request", "{names:?}");
        }
        assert_eq!(sheet(&files(&["a.png", "b.mp4"]), Some(Path::new("out.png")), None, 480).unwrap_err().code, "bad_request");
    }

    #[test]
    fn tiles_fit_the_pictures() {
        assert_eq!([1, 2, 3, 4, 5, 7, 10].map(fitting), [(1, 1), (2, 1), (2, 2), (2, 2), (3, 2), (3, 3), (4, 3)]);
    }
}
