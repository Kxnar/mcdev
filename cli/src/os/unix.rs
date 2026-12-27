//! Linux.

use crate::run::Run;
use serde_json::{Value, json};
use std::ffi::OsString;
use std::fs::{self, DirBuilder, File, OpenOptions};
use std::io::{self, Read};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, ExitStatus};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime};

pub use std::os::unix::net::UnixStream;

pub const GRADLEW: &str = "gradlew";

/// Called before anything else.
pub fn prepare() {}

pub fn connect(socket: &Path) -> io::Result<UnixStream> {
    UnixStream::connect(socket)
}

pub fn canonical(path: &Path) -> io::Result<PathBuf> {
    path.canonicalize()
}

pub fn home() -> Option<OsString> {
    std::env::var_os("HOME")
}

/// The path as Java encodes it.
pub fn path_bytes(path: &Path) -> Vec<u8> {
    path.as_os_str().as_bytes().to_vec()
}

pub fn create_private(dir: &Path) -> io::Result<()> {
    DirBuilder::new().mode(0o700).create(dir)
}

/// Whether this is a real directory of ours that nobody else can enter.
pub fn is_private(dir: &Path) -> io::Result<bool> {
    let meta = dir.symlink_metadata()?;
    Ok(meta.is_dir() && meta.uid() == unsafe { libc::geteuid() } && meta.mode() & 0o077 == 0)
}

/// For files that only we should read.
pub fn private_file(options: &mut OpenOptions) -> &mut OpenOptions {
    options.mode(0o600)
}

/// Tells a file from a later one of the same name.
pub fn file_id(file: &File) -> io::Result<u64> {
    Ok(file.metadata()?.ino())
}

fn whole_file() -> libc::flock {
    let mut lock: libc::flock = unsafe { std::mem::zeroed() };
    lock.l_type = libc::F_WRLCK as _;
    lock.l_whence = libc::SEEK_SET as _;
    lock
}

/// The process that locks this file, if another one does. Java locks with fcntl, which flock would not notice.
fn lock_holder(path: &Path) -> Option<i32> {
    let file = File::options().read(true).write(true).open(path).ok()?;
    let mut lock = whole_file();
    // If it cannot be known, nobody should take the run for free.
    let known = unsafe { libc::fcntl(file.as_raw_fd(), libc::F_GETLK, &mut lock) } == 0;
    (!known || lock.l_type != libc::F_UNLCK as libc::c_short).then_some(lock.l_pid)
}

/// Whether another process, such as a game, locks this file.
pub fn locked(path: &Path) -> bool {
    lock_holder(path).is_some()
}

/// Locks a file until it is closed. False if another process has it.
pub fn lock(file: &File) -> bool {
    unsafe { libc::fcntl(file.as_raw_fd(), libc::F_SETLK, &whole_file()) == 0 }
}

/// Starts a process that outlives this one and whatever ends this one's process group.
pub fn spawn_detached(command: &mut Command) -> io::Result<Child> {
    unsafe {
        command.pre_exec(|| if libc::setsid() < 0 { Err(io::Error::last_os_error()) } else { Ok(()) });
    }
    command.spawn()
}

/// Whether the caller still has to start the worker anew. A session of its own is enough here.
pub fn leave_parent() -> io::Result<bool> {
    Ok(false)
}

static ASKED: AtomicBool = AtomicBool::new(false);

extern "C" fn asked(_: libc::c_int) {
    ASKED.store(true, Ordering::Relaxed);
}

/// Takes the lock of a launch for as long as the file is open. False if another process has it. From then on we
/// notice when we are asked to end. A signal before that ends us at once, and nothing has been started yet.
pub fn claim(_lock: &Path, file: &File) -> io::Result<bool> {
    if !lock(file) {
        return Ok(false);
    }
    unsafe { libc::signal(libc::SIGTERM, asked as extern "C" fn(libc::c_int) as libc::sighandler_t) };
    Ok(true)
}

pub fn asked_to_end(_lock: &Path) -> bool {
    ASKED.load(Ordering::Relaxed)
}

/// Asks whoever holds this lock to end.
pub fn ask_to_end(lock: &Path) -> io::Result<()> {
    // Without a holder it has ended already.
    if let Some(pid) = lock_holder(lock).filter(|pid| *pid > 0) {
        unsafe { libc::kill(pid, libc::SIGTERM) };
    }
    Ok(())
}

/// When a process began.
fn began(pid: &str) -> Option<SystemTime> {
    let stat = fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    let ticks: f64 = stat.rsplit_once(')')?.1.split_whitespace().nth(19)?.parse().ok()?;
    let up: f64 = fs::read_to_string("/proc/uptime").ok()?.split_whitespace().next()?.parse().ok()?;
    let age = up - ticks / unsafe { libc::sysconf(libc::_SC_CLK_TCK) } as f64;
    SystemTime::now().checked_sub(Duration::from_secs_f64(age.max(0.0)))
}

/// How long someone who starts Gradle may take until it shows up.
pub const GRADLE_STARTS: Duration = Duration::from_secs(1);

/// Whether this project's Gradle runs, since a time if one is given, also if it has not come as far as marking the
/// run. An idle daemon does not count.
pub fn gradle_works_in(root: &Path, since: Option<SystemTime>) -> bool {
    let wanted = |line: &str| ["GradleWrapperMain", "gradle-wrapper.jar", "GradleMain", "gradlew"].iter().any(|name| line.contains(name));
    let entries = fs::read_dir("/proc").into_iter().flatten().flatten();
    entries.filter(|e| e.file_name().as_encoded_bytes().iter().all(u8::is_ascii_digit)).any(|e| {
        let dir = e.path();
        fs::read_link(dir.join("cwd")).is_ok_and(|cwd| cwd.starts_with(root))
            && fs::read(dir.join("cmdline")).is_ok_and(|line| wanted(&String::from_utf8_lossy(&line)))
            && since.is_none_or(|since| e.file_name().to_str().and_then(began).is_some_and(|begun| begun > since))
    })
}

/// Whether this is a process of `record start`, and not another one that got its ID.
pub fn is_recorder(pid: u32) -> bool {
    fs::read(format!("/proc/{pid}/cmdline")).is_ok_and(|c| c.windows(13).any(|w| w == b"record-worker"))
}

/// How a process ended, for a report.
pub fn ending(status: ExitStatus) -> (&'static str, Value) {
    match status.code() {
        Some(code) => ("exit_code", json!(code)),
        None => ("signal", json!(status.signal())),
    }
}

/// The game process, held by a descriptor so that a reused process ID cannot be mistaken for it.
pub struct Process(OwnedFd);

impl Process {
    pub fn behind(stream: &UnixStream) -> io::Result<Process> {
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

    /// Whether it ended in time.
    pub fn wait(&self, limit: Duration) -> bool {
        let mut poll = libc::pollfd { fd: self.0.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        unsafe { libc::poll(&mut poll, 1, limit.as_millis() as i32) == 1 }
    }
}

/// In the environment of Gradle and its children, so that the worker recognises its own processes.
const MARK: &str = "MCDEV_LAUNCH";

fn marked(pid: i32, token: &str) -> bool {
    let wanted = format!("{MARK}={token}");
    fs::read(format!("/proc/{pid}/environ")).is_ok_and(|e| e.split(|b| *b == 0).any(|v| v == wanted.as_bytes()))
}

/// Gradle, its daemon and the game, wherever they moved to.
pub struct Family {
    token: String,
}

impl Family {
    pub fn new() -> io::Result<Family> {
        let mut random = [0; 16];
        File::open("/dev/urandom")?.read_exact(&mut random)?;
        Ok(Family { token: random.iter().map(|b| format!("{b:02x}")).collect() })
    }

    pub fn spawn(&self, command: &mut Command) -> io::Result<Child> {
        command.env(MARK, &self.token).process_group(0);
        // If even the worker is killed, Gradle goes too, and takes the game with it.
        unsafe {
            command.pre_exec(|| if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM) != 0 { Err(io::Error::last_os_error()) } else { Ok(()) });
        }
        command.spawn()
    }

    /// Whether the run's game is one of these.
    pub fn owns_game(&self, run: &Run) -> bool {
        lock_holder(&run.dir.join("lock")).is_some_and(|pid| marked(pid, &self.token))
    }

    pub fn left(&self) -> Vec<i32> {
        let entries = fs::read_dir("/proc").into_iter().flatten().flatten();
        entries.filter_map(|e| e.file_name().to_str()?.parse().ok()).filter(|pid| marked(*pid, &self.token)).collect()
    }

    /// Asks Gradle to end. Its daemon then cancels the build, or the game.
    pub fn interrupt(&self, gradle: &Child) {
        unsafe { libc::kill(-(gradle.id() as i32), libc::SIGTERM) };
    }

    /// Ends whatever is left, first politely.
    pub fn kill(&self, politely: bool) {
        for pid in self.left() {
            unsafe { libc::kill(pid, if politely { libc::SIGTERM } else { libc::SIGKILL }) };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    #[test]
    fn gradle_run_by_hand_is_noticed() {
        let root = std::env::temp_dir().canonicalize().unwrap().join(format!("mcdev-building-{}", std::process::id()));
        fs::create_dir_all(root.join("sub")).unwrap();
        assert!(!gradle_works_in(&root, None));
        // Something harmless with the name of a wrapper in its command line.
        let mut child = Command::new("sh").args(["-c", "sleep 30; : gradlew"]).current_dir(root.join("sub")).process_group(0).spawn().unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        while !gradle_works_in(&root, None) {
            assert!(Instant::now() < deadline);
            std::thread::sleep(Duration::from_millis(20));
        }
        let at = |seconds: i64| {
            let distance = Duration::from_secs(seconds.unsigned_abs());
            Some(if seconds < 0 { SystemTime::now() - distance } else { SystemTime::now() + distance })
        };
        let found = (gradle_works_in(&root, at(-20)), gradle_works_in(&root, at(20)), gradle_works_in(&root.join("other"), None));
        unsafe { libc::kill(-(child.id() as i32), libc::SIGKILL) };
        child.wait().unwrap();
        assert_eq!(found, (true, false, false));
        assert!(!gradle_works_in(&root, None));
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn only_marked_processes_are_ours() {
        let mut child = Command::new("sleep").arg("30").env(MARK, "one").spawn().unwrap();
        let pid = child.id() as i32;
        let deadline = Instant::now() + Duration::from_secs(5);
        while !marked(pid, "one") {
            assert!(Instant::now() < deadline);
            std::thread::sleep(Duration::from_millis(20));
        }
        let family = Family { token: "one".into() };
        assert!(!marked(pid, "on") && !marked(pid, "two") && !marked(std::process::id() as i32, "one"));
        assert!(family.left().contains(&pid));
        child.kill().unwrap();
        child.wait().unwrap();
        assert!(!family.left().contains(&pid));
    }
}
