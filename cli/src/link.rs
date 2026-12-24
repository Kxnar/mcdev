//! One request per connection to the running game.

use crate::request::{ActAction, RecordAction, Request, ShotAction, WaitFor};
use crate::run::Run;
use serde::Serialize;
use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::sleep;
use std::time::{Duration, Instant};

/// Larger than any framebuffer PNG or world reply.
const MESSAGE_LIMIT: usize = 512 << 20;
/// The game answers its own deadline. This is only for a game that hangs.
const GRACE: Duration = Duration::from_secs(5);

#[derive(Debug, Serialize)]
pub struct Error {
    pub code: String,
    pub message: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub detail: Option<Value>,
}

impl Error {
    pub fn new(code: &str, message: impl Into<String>) -> Error {
        Error { code: code.into(), message: message.into(), detail: None }
    }
}

/// Lets another thread abandon a request. The game releases held input when the connection closes.
#[derive(Clone, Default)]
pub struct Cancel {
    cancelled: Arc<AtomicBool>,
    stream: Arc<Mutex<Option<UnixStream>>>,
}

impl Cancel {
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        if let Some(stream) = &*self.stream.lock().unwrap() {
            let _ = stream.shutdown(std::net::Shutdown::Both);
        }
    }

    fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::SeqCst)
    }

    fn attach(&self, stream: &UnixStream) -> io::Result<()> {
        *self.stream.lock().unwrap() = Some(stream.try_clone()?);
        if self.is_cancelled() {
            stream.shutdown(std::net::Shutdown::Both)?;
        }
        Ok(())
    }
}

const MAX_TIMEOUT: Duration = Duration::from_secs(3600);

fn default_timeout(request: &Request) -> Duration {
    let ticks = |n: Option<u32>| Duration::from_millis(50 * u64::from(n.unwrap_or(0)));
    let seconds = Duration::from_secs;
    let timeout = match request {
        Request::State(_) | Request::Tree(_) => seconds(10),
        Request::Act(a) if a.action == Some(ActAction::Follow) => seconds(20) + ticks(a.ticks.or(Some(200))),
        Request::Act(a) => seconds(30) + ticks(a.ticks),
        Request::World(_) => seconds(60),
        Request::Wait(w) if w.condition == Some(WaitFor::Ready) => seconds(180),
        Request::Wait(w) => seconds(30) + ticks(w.ticks),
        Request::Shot(s) if s.action == Some(ShotAction::Capture) => seconds(if s.fixed == Some(true) { 600 } else { 60 }),
        Request::Shot(_) => seconds(15),
        Request::Record(r) if r.action == Some(RecordAction::Stop) => seconds(15),
        Request::Record(r) if r.fixed == Some(true) => MAX_TIMEOUT,
        Request::Record(r) => r.seconds.map_or(MAX_TIMEOUT, |s| seconds(30) + Duration::from_secs_f32(s.clamp(0.0, 3600.0))),
        Request::Trace(_) => seconds(60),
        Request::Reload(_) => seconds(120),
    };
    timeout.min(MAX_TIMEOUT)
}

/// What the game sends before its result.
enum Part<'a> {
    /// A PNG and the frame it shows.
    Png(Value, Vec<u8>),
    /// A video frame: the format, its place in the video and four bytes a pixel.
    Raw(&'a Value, u64, Vec<u8>),
}

/// What a request returned besides its JSON result.
pub enum Images {
    None,
    One(Vec<u8>),
}

fn read_exact(stream: &mut UnixStream, size: usize) -> io::Result<Vec<u8>> {
    let mut body = vec![0; size];
    stream.read_exact(&mut body)?;
    Ok(body)
}

fn read_message(stream: &mut UnixStream) -> io::Result<(u8, Vec<u8>)> {
    let head = read_exact(stream, 5)?;
    let size = u32::from_be_bytes([head[0], head[1], head[2], head[3]]) as usize;
    if size > MESSAGE_LIMIT {
        return Err(io::Error::other("oversized reply"));
    }
    Ok((head[4], read_exact(stream, size)?))
}

fn exchange(stream: &mut UnixStream, request: &Request, timeout: Duration, mut part: impl FnMut(Part) -> io::Result<()>) -> io::Result<Value> {
    let (tool, args) = request.wire();
    let millis = (timeout.as_millis() as u64).max(1);
    let body = serde_json::to_vec(&json!({"tool": tool, "args": args, "timeout_ms": millis}))?;
    stream.set_read_timeout(Some(timeout + GRACE))?;
    stream.write_all(&(body.len() as u32).to_be_bytes())?;
    stream.write_all(&body)?;
    let mut about = None;
    loop {
        match read_message(stream)? {
            (b'J', body) => {
                let message: Value = serde_json::from_slice(&body)?;
                if message.get("result").is_some() || message.get("error").is_some() {
                    return Ok(message);
                }
                about = Some(message);
            }
            (b'P', png) => part(Part::Png(about.take().unwrap_or(Value::Null), png))?,
            (b'R', mut body) if body.len() >= 8 => {
                let pixels = body.split_off(8);
                let index = u64::from_be_bytes(body.try_into().expect("eight bytes are left"));
                part(Part::Raw(about.as_ref().unwrap_or(&Value::Null), index, pixels))?;
            }
            _ => return Err(io::Error::other("unexpected reply")),
        }
    }
}

fn finish(message: Value) -> Result<Value, Error> {
    if let Some(error) = message.get("error") {
        let text = |key: &str| error[key].as_str().unwrap_or("unknown").to_string();
        return Err(Error { code: text("code"), message: text("message"), detail: error.get("detail").cloned() });
    }
    Ok(message["result"].clone())
}

/// Frames go to a fresh directory because a sequence is too big to return.
struct Captures {
    dir: PathBuf,
    frames: Vec<Value>,
}

impl Captures {
    fn new(run: &Run) -> io::Result<Captures> {
        let base = run.dir.join("captures");
        fs::create_dir_all(&base)?;
        for n in 1.. {
            let dir = base.join(format!("{n:04}"));
            match fs::create_dir(&dir) {
                Ok(()) => return Ok(Captures { dir, frames: vec![] }),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(e) => return Err(e),
            }
        }
        unreachable!()
    }

    fn add(&mut self, mut about: Value, png: &[u8]) -> io::Result<()> {
        let name = format!("{:05}.png", self.frames.len() + 1);
        fs::write(self.dir.join(&name), png)?;
        about["file"] = json!(name);
        self.frames.push(about);
        Ok(())
    }
}

/// Sends a request that is answered with video frames.
pub fn stream(run: &Run, request: &Request, cancel: &Cancel, mut frame: impl FnMut(&Value, u64, Vec<u8>) -> io::Result<()>) -> Result<Value, Error> {
    transact(run, request, cancel, |part| match part {
        Part::Raw(about, index, pixels) => frame(about, index, pixels),
        Part::Png(..) => Err(io::Error::other("unexpected image")),
    })
}

pub fn send(run: &Run, request: &Request, cancel: &Cancel) -> Result<(Value, Images), Error> {
    let mut captures = match request {
        Request::Shot(s) if s.action == Some(ShotAction::Capture) && run.check()? => Some(Captures::new(run).map_err(|e| Error::new("write_failed", e.to_string()))?),
        _ => None,
    };
    let mut images = Images::None;
    let sent = transact(run, request, cancel, |part| match (part, &mut captures) {
        (Part::Png(about, png), Some(captures)) => captures.add(about, &png),
        (Part::Png(_, png), None) => {
            images = Images::One(png);
            Ok(())
        }
        (Part::Raw(..), _) => Err(io::Error::other("unexpected video")),
    });
    if let (Err(_), Some(captures)) = (&sent, &captures) {
        // Leaves nothing behind if the request failed at once.
        let _ = fs::remove_dir(&captures.dir);
    }
    let mut result = sent?;
    if let Some(captures) = captures {
        result["dir"] = json!(captures.dir);
        result["frames"] = json!(captures.frames);
    }
    Ok((result, images))
}

fn transact(run: &Run, request: &Request, cancel: &Cancel, part: impl FnMut(Part) -> io::Result<()>) -> Result<Value, Error> {
    let timeout = request.timeout_ms().map_or_else(|| default_timeout(request), Duration::from_millis);
    if timeout.is_zero() || timeout > MAX_TIMEOUT {
        return Err(Error::new("bad_request", "the timeout must be between 1 ms and 1 hour"));
    }
    let deadline = Instant::now() + timeout;
    let mut stream = loop {
        let attempt = if run.check()? { UnixStream::connect(run.socket()) } else { Err(io::ErrorKind::NotFound.into()) };
        match attempt {
            Ok(stream) => break stream,
            // Only waiting for the game may outlast its startup. Anything else says so at once.
            Err(_) if request.is_wait_ready() && Instant::now() < deadline => {
                if cancel.is_cancelled() {
                    return Err(Error::new("cancelled", "cancelled"));
                }
                sleep(Duration::from_millis(200));
            }
            Err(e) if matches!(e.kind(), io::ErrorKind::NotFound | io::ErrorKind::ConnectionRefused) => return Err(run.not_running()),
            Err(e) => return Err(Error::new("connection_failed", format!("{}: {e}", run.socket().display()))),
        }
    };
    let lost = |e: io::Error| {
        if cancel.is_cancelled() {
            return Error::new("cancelled", "cancelled");
        }
        let read_only = matches!(request, Request::State(_) | Request::Tree(_));
        let known = if read_only { "" } else { ". It may already have acted on the request" };
        Error::new("connection_lost", format!("the game stopped responding ({e}){known}"))
    };
    let process = if request.is_stop() { Some(Process::behind(&stream).map_err(lost)?) } else { None };
    cancel.attach(&stream).map_err(lost)?;

    let remaining = deadline.saturating_duration_since(Instant::now());
    let message = exchange(&mut stream, request, remaining, part).map_err(lost)?;
    let mut result = finish(message)?;
    if let Some(process) = process {
        drop(stream);
        process.wait_gone(run, deadline, &mut result)?;
    }
    Ok(result)
}

/// The game process, held by a descriptor so that a reused process ID cannot be mistaken for it.
struct Process(OwnedFd);

impl Process {
    fn behind(stream: &UnixStream) -> io::Result<Process> {
        let mut peer = libc::ucred { pid: 0, uid: 0, gid: 0 };
        let mut size = size_of::<libc::ucred>() as libc::socklen_t;
        unsafe {
            if libc::getsockopt(stream.as_raw_fd(), libc::SOL_SOCKET, libc::SO_PEERCRED, (&raw mut peer).cast(), &mut size) != 0 {
                return Err(io::Error::last_os_error());
            }
            let fd = libc::syscall(libc::SYS_pidfd_open, peer.pid, 0);
            if fd < 0 {
                return Err(io::Error::last_os_error());
            }
            Ok(Process(OwnedFd::from_raw_fd(fd as i32)))
        }
    }

    /// The world is saved. Success also means that the process ended and the run is free again.
    fn wait_gone(&self, run: &Run, deadline: Instant, result: &mut Value) -> Result<(), Error> {
        let unfinished = |what: &str, result: &Value| Error {
            code: "timeout".into(),
            message: format!("shutdown was confirmed but {what}"),
            detail: Some(result.clone()),
        };
        let left = deadline.saturating_duration_since(Instant::now()).as_millis() as i32;
        let mut poll = libc::pollfd { fd: self.0.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        if unsafe { libc::poll(&mut poll, 1, left) } != 1 {
            return Err(unfinished("the game process is still running", result));
        }
        result["exited"] = json!(true);
        while !lock_is_free(run) {
            if Instant::now() > deadline {
                return Err(unfinished("another process holds the run lock", result));
            }
            sleep(Duration::from_millis(20));
        }
        result["lock_released"] = json!(true);
        Ok(())
    }
}

fn lock_is_free(run: &Run) -> bool {
    let Ok(file) = File::options().read(true).write(true).open(run.dir.join("lock")) else { return true };
    let mut lock: libc::flock = unsafe { std::mem::zeroed() };
    lock.l_type = libc::F_WRLCK as i16;
    lock.l_whence = libc::SEEK_SET as i16;
    (unsafe { libc::fcntl(file.as_raw_fd(), libc::F_GETLK, &mut lock) }) == 0 && lock.l_type == libc::F_UNLCK as i16
}
