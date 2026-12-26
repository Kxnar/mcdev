//! Starts and stops the project's own Loom client.
//!
//! Each launch has a small worker process that owns Gradle and, through it, the game. An MCP server only holds
//! a pipe to the worker. When the pipe closes, because the server was asked to stop the game or because it is
//! gone in whatever way, the worker saves and stops the game. One from `mcdev start` lives until the game ends or
//! `mcdev stop`. Each writes to `launch.json` how far it is, so that waiting for the game notices when it failed.

use crate::link::{self, Cancel, Error};
use crate::request::*;
use crate::run::{Run, lock_holder};
use serde::{Deserialize, Serialize};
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
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, sleep};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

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
/// How long waiting for a game goes on while nothing is starting one.
const IDLE: Duration = Duration::from_secs(30);
/// For a Gradle that someone is starting right now to show up.
const HESITATE: Duration = Duration::from_secs(1);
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

/// How to start a game. Everything else is in the project.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Options {
    /// Not tied to the process that started it.
    pub detached: bool,
    pub window: bool,
    pub server: bool,
    pub size: Option<String>,
    pub terrain: Option<Ground>,
    pub seed: Option<i64>,
    pub fresh: bool,
}

impl Options {
    /// What dev.gradle reads. Nothing that was not asked for is there.
    fn environment(&self) -> Vec<(&'static str, String)> {
        let mut out = vec![];
        out.extend(self.size.clone().map(|s| ("MCDEV_SIZE", s)));
        let terrain = self.terrain.or(self.seed.map(|_| Ground::Normal));
        out.extend(terrain.map(|t| ("MCDEV_TERRAIN", if t == Ground::Normal { format!("normal {}", self.seed.unwrap_or(0)) } else { "flat 0".into() })));
        out.extend(self.fresh.then(|| ("MCDEV_FRESH", "1".into())));
        out
    }

    fn check(&self) -> Result<(), Error> {
        if let Some(size) = &self.size {
            crate::pixels(size).map_err(|e| Error::new("bad_request", e))?;
            if self.server {
                return Err(Error::new("bad_request", "a dedicated server has no window to give a size"));
            }
        }
        if self.seed.is_some() && self.terrain == Some(Ground::Flat) {
            return Err(Error::new("bad_request", "flat terrain is the same for every seed. Use normal terrain"));
        }
        Ok(())
    }
}

// What a launch left in the run directory.

fn milliseconds() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}

fn note(run: &Run, status: &Value) -> io::Result<()> {
    let next = run.dir.join("launch.json.new");
    fs::write(&next, status.to_string())?;
    fs::rename(next, run.dir.join("launch.json"))
}

/// The last launch of this run and what became of it. None if there was none.
pub fn last(run: &Run) -> Option<Value> {
    let live = lock_holder(&launch_lock(run)).is_some();
    let mut status: Value = serde_json::from_slice(&fs::read(run.dir.join("launch.json")).ok()?).ok()?;
    if !live && status.get("ended").is_none() {
        status["state"] = json!("failed");
        status["reason"] = json!("the launch worker was killed");
    }
    Some(status)
}

/// Whether a launch is running Gradle or the game.
pub fn launching(run: &Run) -> bool {
    lock_holder(&launch_lock(run)).is_some()
}

/// When a process began.
fn began(pid: &str) -> Option<SystemTime> {
    let stat = fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    let ticks: f64 = stat.rsplit_once(')')?.1.split_whitespace().nth(19)?.parse().ok()?;
    let up: f64 = fs::read_to_string("/proc/uptime").ok()?.split_whitespace().next()?.parse().ok()?;
    let age = up - ticks / unsafe { libc::sysconf(libc::_SC_CLK_TCK) } as f64;
    SystemTime::now().checked_sub(Duration::from_secs_f64(age.max(0.0)))
}

/// Whether someone runs this project's Gradle by hand, since a time if one is given. An idle daemon does not count.
pub fn building(run: &Run, since: Option<SystemTime>) -> bool {
    let entries = fs::read_dir("/proc").into_iter().flatten().flatten();
    entries.filter(|e| e.file_name().as_encoded_bytes().iter().all(u8::is_ascii_digit)).any(|e| {
        let dir = e.path();
        fs::read_link(dir.join("cwd")).is_ok_and(|cwd| cwd.starts_with(&run.root))
            && fs::read(dir.join("cmdline")).is_ok_and(|c| {
                let line = String::from_utf8_lossy(&c);
                ["GradleWrapperMain", "gradle-wrapper.jar", "GradleMain", "gradlew"].iter().any(|name| line.contains(name))
            })
            && since.is_none_or(|since| e.file_name().to_str().and_then(began).is_some_and(|begun| begun > since))
    })
}

/// Waits for a game that is running, starting or about to be started. A launch that fails ends the wait at once.
pub fn wait_ready(run: &Run, request: &Request, cancel: &Cancel) -> Result<Value, Error> {
    let deadline = Instant::now() + link::timeout(request)?;
    let begun = milliseconds();
    let mut idle: Option<Instant> = None;
    let failed = |launch: Value| {
        let state = launch["state"].as_str().unwrap_or("ended").to_string();
        let mut detail = json!({"run": run.name, "log": log_file(run), "output": tail(&log_file(run))});
        for (key, value) in launch.as_object().into_iter().flatten().filter(|(k, _)| !["pid", "begun", "ended", "detached"].contains(&k.as_str())) {
            detail[key] = value.clone();
        }
        Error { code: "startup_failed".into(), message: format!("the launch {state} before the game was ready"), detail: Some(detail) }
    };
    let ended = || last(run).filter(|l| l["state"] != "building");
    loop {
        if cancel.is_cancelled() {
            return Err(Error::new("cancelled", "cancelled"));
        }
        let left = deadline.saturating_duration_since(Instant::now());
        let game = run.check()? && lock_holder(&run.dir.join("lock")).is_some();
        let live = launching(run);
        if left.is_zero() {
            if game || live || building(run, None) {
                let detail = json!({"run": run.name, "state": if game { "starting" } else { "building" }, "log": log_file(run)});
                return Err(Error { code: "timeout".into(), message: "the game is not ready yet and still starting. Wait again".into(), detail: Some(detail) });
            }
            return Err(run.not_running());
        }
        if game && UnixStream::connect(run.socket()).is_ok() {
            let mut request = request.clone();
            request.set_timeout(Some((left.as_millis() as u64).max(1)));
            let result = link::send(run, &request, cancel);
            if live && result.as_ref().is_err_and(|e| matches!(e.code.as_str(), "connection_lost" | "not_running" | "stopping")) {
                // The game went away. Its worker is about to say why.
                until(LINGER, || !launching(run));
                if let Some(launch) = ended() {
                    return Err(failed(launch));
                }
            }
            return result.map(|r| r.0);
        }
        if game || live {
            idle = None;
        } else {
            let quiet = idle.get_or_insert_with(Instant::now).elapsed();
            let launch = ended();
            if let Some(launch) = launch.clone().filter(|l| l["ended"].as_u64().is_some_and(|ended| ended >= begun)) {
                return Err(failed(launch));
            }
            let over = launch.filter(|l| l["state"] == "failed" && quiet > HESITATE);
            // Someone who names a deadline may know of a game that is only started later.
            let nothing = quiet > IDLE && request.timeout_ms().is_none();
            if over.is_some() || nothing {
                if building(run, None) {
                    idle = None;
                } else if let Some(launch) = over {
                    return Err(failed(launch));
                } else {
                    return Err(run.not_running());
                }
            }
        }
        sleep(POLL);
    }
}

/// Saves and ends the game, and a launch that has not got that far.
pub fn stop(run: &Run, request: &Request, cancel: &Cancel) -> Result<Value, Error> {
    match link::send(run, request, cancel) {
        Ok((result, _)) => {
            // Gradle ends right after the game. A new launch would find it in the way until then.
            until(LINGER, || !launching(run));
            Ok(result)
        }
        Err(error) if error.code == "not_running" => {
            let Some(worker) = lock_holder(&launch_lock(run)) else { return Err(error) };
            unsafe { libc::kill(worker, libc::SIGTERM) };
            let patience = request.timeout_ms().map_or(STOP_TIMEOUT, Duration::from_millis);
            if !until(patience, || !launching(run)) {
                return Err(Error::new("timeout", "the launch is still being stopped"));
            }
            Ok(json!({"stopped": "the launch, before its game was up"}))
        }
        Err(error) => Err(error),
    }
}

/// `mcdev start`. Returns once Gradle runs.
pub fn start(run: &Run, options: &Options) -> Result<Value, Error> {
    options.check()?;
    let mut out = json!({"run": run.name, "dir": run.dir});
    let game = run.check()? && lock_holder(&run.dir.join("lock")).is_some();
    let started = !game && !launching(run);
    if started {
        spawn(run, options)?;
    } else if (Options { detached: true, ..Options::default() }) != *options {
        out["warning"] = json!("the options were ignored, because the game was already there");
    }
    out["started"] = json!(started);
    out["state"] = json!(if game { readiness(run) } else { "building" });
    if launching(run) {
        out["log"] = json!(log_file(run));
    }
    Ok(out)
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
            LaunchAction::Start => {
                let on = |flag: Option<bool>| flag == Some(true);
                self.start(&run, &Options { server: on(args.server), size: args.size, terrain: args.terrain, seed: args.seed, fresh: on(args.fresh), ..Options::default() })
            }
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

    fn start(&self, run: &Run, options: &Options) -> Result<Value, Error> {
        options.check()?;
        // Held until the worker has answered, so that two calls cannot both launch.
        let mut all = self.all.lock().unwrap();
        let existing = all.get(&run.name).filter(|l| !l.ended()).cloned();
        let started = existing.is_none();
        if let Some(launch) = existing {
            if launch.stopping() {
                return Err(Error::new("stopping", format!("run {} is still stopping. Wait for mc_run stop, then start it again", run.name)));
            }
        } else {
            all.insert(run.name.clone(), Arc::new(spawn(run, options)?));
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
        } else if launching(run) && last(run).is_none_or(|l| l["detached"] != true) {
            "another_server"
        } else if game.is_some() || launching(run) {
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

fn spawn(run: &Run, options: &Options) -> Result<Launch, Error> {
    let gradlew = run.root.join("gradlew");
    if !gradlew.is_file() {
        return Err(Error::new("launch_failed", format!("{} is missing. Only projects with a Gradle wrapper can be started", gradlew.display())));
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
        .arg(json!(options).to_string())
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
        return Err(Error::new("already_running", format!("another launch is running a game as {}. Use another name", run.name)));
    }
    if lock_holder(&run.dir.join("lock")).is_some() {
        return Err(Error::new(
            "already_running",
            format!("a game that mc_run did not start is running as {0}. Use it with mc_run {{\"action\":\"select\",\"name\":\"{0}\"}}, or start another name", run.name),
        ));
    }
    Ok(file)
}

fn gradle(run: &Run, script: &Path, options: &Options, token: &str) -> io::Result<Child> {
    let log = File::options().create(true).append(true).mode(0o600).open(log_file(run))?;
    log.set_len(0)?;
    let mut command = Command::new(run.root.join("gradlew"));
    command
        .args(GRADLE)
        .arg("-I")
        .arg(script)
        .arg(if options.server { "runServer" } else { "runClient" })
        .current_dir(&run.root)
        .env(MARK, token)
        .env("MCDEV_RUN", &run.name)
        .env("MCDEV_DIR", run.base())
        .env("MCDEV_HEADLESS", if options.window { "0" } else { "1" })
        .env_remove("MCDEV_HIDDEN")
        .envs(options.environment())
        .stdin(Stdio::null())
        .stdout(log.try_clone()?)
        .stderr(log)
        .process_group(0);
    if !options.window {
        // Nothing can appear on a desktop that the game does not know.
        command.env_remove("DISPLAY").env_remove("WAYLAND_DISPLAY");
    }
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

static ASKED: AtomicBool = AtomicBool::new(false);

extern "C" fn asked(_: libc::c_int) {
    ASKED.store(true, Ordering::Relaxed);
}

/// Whether the launch should end: `mcdev stop` asked, or the server closed its end. Waits a moment for that.
fn abandoned(detached: bool) -> bool {
    if ASKED.load(Ordering::Relaxed) {
        return true;
    }
    if detached {
        sleep(POLL);
        return false;
    }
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

/// The hidden command behind `mc_run start` and `mcdev start`. It lives as long as the launch.
pub fn work(run: &Run, script: &Path, options: &str) -> Result<(), Error> {
    let options: Options = serde_json::from_str(options).map_err(|e| Error::new("bad_request", e.to_string()))?;
    unsafe { libc::signal(libc::SIGTERM, asked as extern "C" fn(libc::c_int) as libc::sighandler_t) };
    let begin = || -> Result<(File, Child, String), Error> {
        let lock = claim(run)?;
        let mut random = [0; 16];
        File::open("/dev/urandom").and_then(|mut f| f.read_exact(&mut random)).map_err(failed)?;
        let token: String = random.iter().map(|b| format!("{b:02x}")).collect();
        let child = gradle(run, script, &options, &token).map_err(|e| Error::new("launch_failed", format!("{}: {e}", run.root.join("gradlew").display())))?;
        Ok((lock, child, token))
    };
    let (lock, mut child, token) = match begin() {
        Ok(begun) => begun,
        Err(error) => {
            say(&json!({"error": error}));
            return Ok(());
        }
    };
    let about = json!({"state": "building", "pid": std::process::id(), "begun": milliseconds(), "detached": options.detached});
    let _ = note(run, &about);
    say(&json!({"state": "building"}));
    let mut report = json!({});
    let ended = loop {
        if let Ok(Some(status)) = child.try_wait() {
            break Some(status);
        }
        if abandoned(options.detached) {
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
    let mut last = about;
    for (key, value) in report.as_object().into_iter().flatten() {
        last[key] = value.clone();
    }
    last["ended"] = json!(milliseconds());
    let _ = note(run, &last);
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
    fn only_what_was_asked_for_reaches_gradle() {
        let environment = |o: Options| o.environment();
        assert!(environment(Options::default()).is_empty());
        assert_eq!(environment(Options { seed: Some(-3), ..Options::default() }), [("MCDEV_TERRAIN", "normal -3".to_string())]);
        assert_eq!(environment(Options { terrain: Some(Ground::Flat), fresh: true, ..Options::default() }), [("MCDEV_TERRAIN", "flat 0".into()), ("MCDEV_FRESH", "1".to_string())]);
        assert!(Options { size: Some("1280x720 --demo".into()), ..Options::default() }.check().is_err());
        assert!(Options { terrain: Some(Ground::Flat), seed: Some(1), ..Options::default() }.check().is_err());
    }

    #[test]
    fn requests_cannot_add_arguments() {
        for extra in ["window", "args", "jvm_args", "task", "command", "env"] {
            let refused = Launches::default().handle(json!({"action": "start", extra: ["x"]}), &Cancel::default()).unwrap_err();
            assert_eq!(refused.code, "bad_request");
        }
        for name in ["../x", "a b", "-I;x/", ""] {
            let refused = Launches::default().handle(json!({"action": "start", "name": name}), &Cancel::default()).unwrap_err();
            assert_eq!(refused.code, "bad_run", "{name}");
        }
    }
}
