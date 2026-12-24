//! Starts and stops the project's own Loom client for an MCP host.
//!
//! Each launch has a small worker process that owns Gradle and, through it, the game. The server only holds
//! a pipe to the worker. When the pipe closes, because the server was asked to stop the game or because it is
//! gone in whatever way, the worker saves and stops the game. Games started by anyone else are never touched.

use crate::link::{self, Cancel, Error};
use crate::request::*;
use crate::run::{Run, lock_holder};
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::env;
use std::fs::{self, DirBuilder, File};
use std::io::{self, BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::os::fd::AsRawFd;
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::os::unix::net::UnixStream;
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::thread::{self, sleep};
use std::time::{Duration, Instant};

/// Everything Gradle is told. Nothing from a request ever becomes part of it. A daemon of its own ends with
/// the launch, and without the configuration cache the game always gets this launch's environment.
const GRADLE: [&str; 3] = ["--no-daemon", "--no-configuration-cache", "--console=plain"];
/// In the environment of Gradle and its children, so that the worker recognises its own processes.
const MARK: &str = "MCDEV_LAUNCH";
const POLL: Duration = Duration::from_millis(100);
/// For saving the world and shutting Minecraft down.
const POLITE: Duration = Duration::from_secs(60);
/// For Gradle and its daemon to end by themselves.
const LINGER: Duration = Duration::from_secs(15);
const STOP_TIMEOUT: Duration = Duration::from_secs(120);
const TAIL_BYTES: u64 = 16 << 10;
const TAIL_LINES: usize = 40;

fn failed(e: io::Error) -> Error {
    Error::new("launch_failed", e.to_string())
}

fn launch_lock(run: &Run) -> PathBuf {
    run.dir.join("launch.lock")
}

fn log_file(run: &Run) -> PathBuf {
    run.dir.join("launch.log")
}

// The server's side.

struct Launch {
    begun: Instant,
    /// Closing it asks the worker to stop.
    pipe: Mutex<Option<ChildStdin>>,
    /// What the worker said last.
    report: Arc<Mutex<Value>>,
}

impl Launch {
    fn report(&self) -> Value {
        self.report.lock().unwrap().clone()
    }

    fn ended(&self) -> bool {
        matches!(self.report()["state"].as_str(), Some("failed" | "exited" | "stopped"))
    }

    fn stopping(&self) -> bool {
        self.pipe.lock().unwrap().is_none()
    }
}

/// The launches of one MCP server, and the run its other tools talk to.
#[derive(Default)]
pub struct Launches {
    selected: Mutex<Option<String>>,
    all: Mutex<BTreeMap<String, Arc<Launch>>>,
}

impl Launches {
    /// The run that calls go to: the last one started or selected here, or else MCDEV_RUN.
    pub fn run(&self) -> Result<Run, Error> {
        Run::named(self.selected.lock().unwrap().as_deref())
    }

    fn own(&self, run: &Run) -> Option<Arc<Launch>> {
        self.all.lock().unwrap().get(&run.name).cloned()
    }

    pub fn handle(&self, args: Value, cancel: &Cancel) -> Result<Value, Error> {
        let args: Launching = serde_json::from_value(args).map_err(|e| Error::new("bad_request", e.to_string()))?;
        let action = args.action.ok_or_else(|| Error::new("bad_request", "action is required: start, status, stop or select"))?;
        let run = match &args.name {
            Some(name) => Run::named(Some(name))?,
            None => self.run()?,
        };
        match action {
            LaunchAction::Start => self.start(&run),
            LaunchAction::Status => self.status(&run),
            LaunchAction::Select => {
                self.select(&run);
                self.status(&run)
            }
            LaunchAction::Stop => {
                let timeout = args.timeout_ms.map_or(STOP_TIMEOUT, Duration::from_millis);
                self.stop(&run, timeout, cancel)
            }
        }
    }

    fn select(&self, run: &Run) {
        *self.selected.lock().unwrap() = Some(run.name.clone());
    }

    fn start(&self, run: &Run) -> Result<Value, Error> {
        // Held until the worker has answered, so that two calls cannot both launch.
        let mut all = self.all.lock().unwrap();
        let existing = all.get(&run.name).filter(|l| !l.ended()).cloned();
        let started = existing.is_none();
        if let Some(launch) = existing {
            if launch.stopping() {
                return Err(Error::new("stopping", format!("run {} is still stopping. Wait for mc_run stop, then start it again", run.name)));
            }
        } else {
            all.insert(run.name.clone(), Arc::new(spawn(run)?));
        }
        drop(all);
        self.select(run);
        let mut status = self.status(run)?;
        status["started"] = json!(started);
        Ok(status)
    }

    fn status(&self, run: &Run) -> Result<Value, Error> {
        let mut out = json!({"run": run.name, "project": run.root, "dir": run.dir});
        let launch = self.own(run);
        let live = launch.as_ref().filter(|l| !l.ended());
        run.check()?;
        let game = lock_holder(&run.dir.join("lock"));
        let owner = if live.is_some() {
            "this_server"
        } else if lock_holder(&launch_lock(run)).is_some() {
            "another_server"
        } else if game.is_some() {
            "external"
        } else {
            "none"
        };
        out["owner"] = json!(owner);
        if let Some(launch) = &launch
            && (live.is_some() || owner == "none")
        {
            for (key, value) in launch.report().as_object().into_iter().flatten() {
                out[key] = value.clone();
            }
            if live.is_some() {
                out["elapsed_s"] = json!(launch.begun.elapsed().as_secs());
            }
            out["log"] = json!(log_file(run));
            if out["state"] == "failed" {
                out["output"] = json!(tail(&log_file(run)));
            }
        }
        if live.is_some_and(|l| l.stopping()) {
            out["state"] = json!("stopping");
        } else if owner != "none" {
            out["state"] = json!(if game.is_some() { readiness(run) } else { "building" });
        } else if launch.is_none() {
            out["state"] = json!("not_running");
        }
        let others: Vec<Value> =
            self.all.lock().unwrap().iter().filter(|(name, l)| **name != run.name && !l.ended()).map(|(name, _)| json!(name)).collect();
        if !others.is_empty() {
            out["also_started"] = json!(others);
        }
        Ok(out)
    }

    fn stop(&self, run: &Run, timeout: Duration, cancel: &Cancel) -> Result<Value, Error> {
        let Some(launch) = self.own(run).filter(|l| !l.ended()) else {
            let status = self.status(run)?;
            if status["owner"] == "none" {
                return Err(run.not_running());
            }
            return Err(Error {
                code: "not_owner".into(),
                message: format!(
                    "run {} was not started by this server, so it is left running. If the user wants it ended, use mc_world {{\"action\":\"stop\"}}",
                    run.name
                ),
                detail: Some(status),
            });
        };
        drop(launch.pipe.lock().unwrap().take());
        let deadline = Instant::now() + timeout;
        while !launch.ended() {
            if cancel.is_cancelled() {
                return Err(Error::new("cancelled", "cancelled. The game is still being stopped"));
            }
            if Instant::now() >= deadline {
                return Err(Error { code: "timeout".into(), message: "the game is still being stopped, call stop again to wait for it".into(), detail: Some(self.status(run)?) });
            }
            sleep(POLL);
        }
        self.status(run)
    }

    /// Like waiting for any game, but a launch of ours that failed is reported at once.
    pub fn wait_ready(&self, run: &Run, request: &Request, cancel: &Cancel) -> Result<Value, Error> {
        let Some(launch) = self.own(run) else { return link::send(run, request, cancel).map(|r| r.0) };
        let deadline = Instant::now() + link::timeout(request)?;
        let over = || -> Result<Error, Error> {
            let detail = self.status(run)?;
            let state = detail["state"].as_str().unwrap_or("ended").to_string();
            Ok(Error { code: "startup_failed".into(), message: format!("the launch {state} before the game was ready"), detail: Some(detail) })
        };
        loop {
            if launch.ended() {
                // Someone else may have started a game under this name since.
                if lock_holder(&run.dir.join("lock")).is_some() {
                    return link::send(run, request, cancel).map(|r| r.0);
                }
                return Err(over()?);
            }
            if cancel.is_cancelled() {
                return Err(Error::new("cancelled", "cancelled"));
            }
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Err(Error { code: "timeout".into(), message: "the game is not ready yet and still starting. Wait again".into(), detail: Some(self.status(run)?) });
            }
            if run.check()? && UnixStream::connect(run.socket()).is_ok() {
                let mut request = request.clone();
                request.set_timeout(Some((left.as_millis() as u64).max(1)));
                let result = link::send(run, &request, cancel);
                if result.as_ref().is_err_and(|e| matches!(e.code.as_str(), "connection_lost" | "not_running" | "stopping")) {
                    // The game went away. Its worker is about to say why.
                    let patience = Instant::now() + LINGER;
                    while !launch.ended() && Instant::now() < patience {
                        sleep(POLL);
                    }
                    if launch.ended() {
                        return Err(over()?);
                    }
                }
                return result.map(|r| r.0);
            }
            sleep(POLL);
        }
    }
}

fn readiness(run: &Run) -> &'static str {
    let summary = Request::State(State { timeout_ms: Some(2000), ..State::default() });
    match link::send(run, &summary, &Cancel::default()) {
        Ok((state, _)) if state["client"]["ready"] == true || (state["kind"] == "server" && state["server"]["ready"] == true) => "ready",
        Err(e) if e.code == "stopping" => "stopping",
        _ => "starting",
    }
}

/// The end of Gradle's output, which includes the game's.
fn tail(path: &Path) -> Vec<String> {
    let read = || -> io::Result<Vec<u8>> {
        let mut file = File::open(path)?;
        let start = file.metadata()?.len().saturating_sub(TAIL_BYTES);
        file.seek(SeekFrom::Start(start))?;
        let mut bytes = vec![];
        file.take(TAIL_BYTES).read_to_end(&mut bytes)?;
        Ok(bytes)
    };
    let text = String::from_utf8_lossy(&read().unwrap_or_default()).into_owned();
    let lines: Vec<&str> = text.lines().filter(|l| !l.trim().is_empty()).collect();
    lines[lines.len().saturating_sub(TAIL_LINES)..].iter().map(|l| l.to_string()).collect()
}

fn private(dir: &Path) -> io::Result<()> {
    match DirBuilder::new().mode(0o700).create(dir) {
        Err(e) if e.kind() != io::ErrorKind::AlreadyExists => Err(e),
        _ => Ok(()),
    }
}

/// dev.gradle lies next to bin/ in a built toolkit.
fn toolkit() -> Result<PathBuf, Error> {
    let home = match env::var_os("MCDEV_HOME").filter(|h| !h.is_empty()) {
        Some(home) => PathBuf::from(home),
        None => env::current_exe().ok().and_then(|e| Some(e.ancestors().nth(2)?.to_path_buf())).unwrap_or_default(),
    };
    let script = home.join("dev.gradle");
    script.canonicalize().map_err(|_| Error::new("launch_failed", format!("{} is missing. Set MCDEV_HOME to the built mcdev directory", script.display())))
}

fn spawn(run: &Run) -> Result<Launch, Error> {
    let gradlew = run.root.join("gradlew");
    if !gradlew.is_file() {
        return Err(Error::new("launch_failed", format!("{} is missing. mc_run only starts projects with a Gradle wrapper", gradlew.display())));
    }
    let script = toolkit()?;
    let runs = run.dir.parent().unwrap();
    fs::create_dir_all(run.base().parent().unwrap_or(Path::new("/"))).map_err(failed)?;
    for dir in [run.base(), runs, &run.dir] {
        private(dir).map_err(|e| Error::new("launch_failed", format!("{}: {e}", dir.display())))?;
    }
    run.check()?;
    let mut command = Command::new(env::current_exe().map_err(failed)?);
    command
        .arg("launch-worker")
        .arg(script)
        .current_dir(&run.root)
        .env("MCDEV_PROJECT", &run.root)
        .env("MCDEV_RUN", &run.name)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    // Hosts end a server together with its process group. The worker still has a game to save then.
    unsafe {
        command.pre_exec(|| if libc::setsid() < 0 { Err(io::Error::last_os_error()) } else { Ok(()) });
    }
    let mut worker = command.spawn().map_err(failed)?;
    let pipe = worker.stdin.take();
    let mut lines = BufReader::new(worker.stdout.take().expect("stdout is a pipe")).lines();
    let mut next = move || serde_json::from_str::<Value>(&lines.next()?.ok()?).ok();
    let first = next().unwrap_or(json!({"error": {"code": "launch_failed", "message": "the launch worker ended at once"}}));
    if let Some(error) = first.get("error") {
        let _ = worker.wait();
        let text = |key: &str| error[key].as_str().unwrap_or("unknown").to_string();
        return Err(Error::new(&text("code"), text("message")));
    }
    let report = Arc::new(Mutex::new(first));
    let latest = report.clone();
    thread::spawn(move || {
        let last = next();
        let _ = worker.wait();
        *latest.lock().unwrap() = last.unwrap_or(json!({"state": "failed", "reason": "the launch worker was killed"}));
    });
    Ok(Launch { begun: Instant::now(), pipe: Mutex::new(pipe), report })
}

// The worker's side.

fn say(value: &Value) {
    // The server may be gone.
    let mut out = io::stdout().lock();
    let _ = writeln!(out, "{value}").and_then(|()| out.flush());
}

/// Takes the lock that keeps other servers out while Gradle has not started the game yet.
fn claim(run: &Run) -> Result<File, Error> {
    let file = File::options().create(true).truncate(false).write(true).mode(0o600).open(launch_lock(run)).map_err(failed)?;
    let mut lock: libc::flock = unsafe { std::mem::zeroed() };
    lock.l_type = libc::F_WRLCK as _;
    lock.l_whence = libc::SEEK_SET as _;
    if unsafe { libc::fcntl(file.as_raw_fd(), libc::F_SETLK, &lock) } != 0 {
        return Err(Error::new("already_running", format!("another MCP server is running a game as {}. Use another name", run.name)));
    }
    if lock_holder(&run.dir.join("lock")).is_some() {
        return Err(Error::new(
            "already_running",
            format!("a game that mc_run did not start is running as {0}. Use it with mc_run {{\"action\":\"select\",\"name\":\"{0}\"}}, or start another name", run.name),
        ));
    }
    Ok(file)
}

fn gradle(run: &Run, script: &Path, token: &str) -> io::Result<Child> {
    let log = File::options().create(true).append(true).mode(0o600).open(log_file(run))?;
    log.set_len(0)?;
    let mut command = Command::new(run.root.join("gradlew"));
    command
        .args(GRADLE)
        .arg("-I")
        .arg(script)
        .arg("runClient")
        .current_dir(&run.root)
        .env(MARK, token)
        .env("MCDEV_RUN", &run.name)
        .env("MCDEV_DIR", run.base())
        .env("MCDEV_HEADLESS", "1")
        .env_remove("MCDEV_HIDDEN")
        // Nothing can appear on a desktop that the game does not know.
        .env_remove("DISPLAY")
        .env_remove("WAYLAND_DISPLAY")
        .stdin(Stdio::null())
        .stdout(log.try_clone()?)
        .stderr(log)
        .process_group(0);
    // If even the worker is killed, Gradle goes too, and takes the game with it.
    unsafe {
        command.pre_exec(|| if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM) != 0 { Err(io::Error::last_os_error()) } else { Ok(()) });
    }
    command.spawn()
}

fn marked(pid: i32, token: &str) -> bool {
    let wanted = format!("{MARK}={token}");
    fs::read(format!("/proc/{pid}/environ")).is_ok_and(|e| e.split(|b| *b == 0).any(|v| v == wanted.as_bytes()))
}

/// Gradle, its daemon and the game, wherever they moved to.
fn family(token: &str) -> Vec<i32> {
    let entries = fs::read_dir("/proc").into_iter().flatten().flatten();
    entries.filter_map(|e| e.file_name().to_str()?.parse().ok()).filter(|pid| marked(*pid, token)).collect()
}

/// Whether the server closed its end. Waits a moment for that.
fn abandoned() -> bool {
    let mut poll = libc::pollfd { fd: 0, events: libc::POLLIN, revents: 0 };
    let ready = unsafe { libc::poll(&mut poll, 1, POLL.as_millis() as i32) };
    ready > 0 && !matches!(io::stdin().read(&mut [0; 16]), Ok(1..))
}

fn until(limit: Duration, mut done: impl FnMut() -> bool) -> bool {
    let deadline = Instant::now() + limit;
    while !done() {
        if Instant::now() >= deadline {
            return false;
        }
        sleep(POLL);
    }
    true
}

/// Saves and stops our game if there is one, then ends Gradle and whatever else is left.
fn wind_down(run: &Run, gradle: &mut Child, token: &str, report: &mut Value) {
    let ours = || lock_holder(&run.dir.join("lock")).is_some_and(|pid| marked(pid, token));
    if ours() && UnixStream::connect(run.socket()).is_ok() {
        let request = Request::World(World { action: Some(WorldAction::Stop), timeout_ms: Some(POLITE.as_millis() as u64), ..World::default() });
        match link::send(run, &request, &Cancel::default()) {
            Ok((game, _)) => report["game"] = game,
            // Someone else asked first, or it was just leaving.
            Err(e) if matches!(e.code.as_str(), "stopping" | "not_running") => drop(until(POLITE, || !ours())),
            Err(e) => report["stop_error"] = json!(e),
        }
        // Gradle ends by itself once the game has.
        if report.get("stop_error").is_none() {
            until(LINGER, || matches!(gradle.try_wait(), Ok(Some(_))));
        }
    }
    if matches!(gradle.try_wait(), Ok(None)) {
        // Its daemon then cancels the build, or the game.
        unsafe { libc::kill(-(gradle.id() as i32), libc::SIGTERM) };
    }
    let gone = |gradle: &mut Child| {
        let _ = gradle.try_wait();
        family(token).is_empty()
    };
    if until(LINGER, || gone(gradle)) {
        return;
    }
    report["forced"] = json!(true);
    for signal in [libc::SIGTERM, libc::SIGKILL] {
        for pid in family(token) {
            unsafe { libc::kill(pid, signal) };
        }
        if until(Duration::from_secs(5), || gone(gradle)) {
            return;
        }
    }
    report["left_running"] = json!(family(token));
}

/// The hidden command behind `mc_run start`. It lives as long as the launch.
pub fn work(run: &Run, script: &Path) -> Result<(), Error> {
    let begin = || -> Result<(File, Child, String), Error> {
        let lock = claim(run)?;
        let mut random = [0; 16];
        File::open("/dev/urandom").and_then(|mut f| f.read_exact(&mut random)).map_err(failed)?;
        let token: String = random.iter().map(|b| format!("{b:02x}")).collect();
        let child = gradle(run, script, &token).map_err(|e| Error::new("launch_failed", format!("{}: {e}", run.root.join("gradlew").display())))?;
        Ok((lock, child, token))
    };
    let (lock, mut child, token) = match begin() {
        Ok(begun) => begun,
        Err(error) => {
            say(&json!({"error": error}));
            return Ok(());
        }
    };
    say(&json!({"state": "building"}));
    let mut report = json!({});
    let ended = loop {
        if let Ok(Some(status)) = child.try_wait() {
            break Some(status);
        }
        if abandoned() {
            break None;
        }
    };
    wind_down(run, &mut child, &token, &mut report);
    report["state"] = json!(match ended {
        None => "stopped",
        Some(status) if status.success() => "exited",
        Some(_) => "failed",
    });
    if let Ok(Some(status)) = child.try_wait() {
        match status.code() {
            Some(code) => report["exit_code"] = json!(code),
            None => report["signal"] = json!(status.signal()),
        }
    }
    // Free the run before anyone hears that it is.
    drop(lock);
    say(&report);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_marked_processes_are_ours() {
        let mut child = Command::new("sleep").arg("30").env(MARK, "one").spawn().unwrap();
        let pid = child.id() as i32;
        assert!(until(Duration::from_secs(5), || marked(pid, "one")));
        assert!(!marked(pid, "on") && !marked(pid, "two") && !marked(std::process::id() as i32, "one"));
        assert!(family("one").contains(&pid));
        child.kill().unwrap();
        child.wait().unwrap();
        assert!(!family("one").contains(&pid));
    }

    #[test]
    fn requests_cannot_add_arguments() {
        for extra in ["args", "jvm_args", "task", "command", "env"] {
            let refused = Launches::default().handle(json!({"action": "start", extra: ["x"]}), &Cancel::default()).unwrap_err();
            assert_eq!(refused.code, "bad_request");
        }
        for name in ["../x", "a b", "-I;x/", ""] {
            let refused = Launches::default().handle(json!({"action": "start", "name": name}), &Cancel::default()).unwrap_err();
            assert_eq!(refused.code, "bad_run", "{name}");
        }
    }
}
