//! Windows 10 1809 or later, for its Unix sockets.

use super::stop_file;
use crate::run::Run;
use serde_json::{Value, json};
use socket2::{Domain, SockAddr, Socket, Type};
use std::ffi::{OsStr, OsString};
use std::fs::{File, OpenOptions};
use std::io::{self, Read};
use std::os::windows::ffi::{OsStrExt, OsStringExt};
use std::os::windows::io::{AsRawHandle, AsRawSocket, FromRawHandle, OwnedHandle};
use std::os::windows::process::CommandExt;
use std::path::{Component, Path, PathBuf, Prefix};
use std::process::{Child, Command, ExitStatus, Stdio};
use std::ptr::{null, null_mut};
use std::time::{Duration, SystemTime};
use windows_sys::Win32::Foundation::{ERROR_ACCESS_DENIED, HANDLE, HANDLE_FLAG_INHERIT, LocalFree, SetHandleInformation, WAIT_OBJECT_0};
use windows_sys::Win32::Networking::WinSock::{SOCKET, WSAGetLastError, WSAIoctl};
use windows_sys::Win32::Security::Authorization::{ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW, GetNamedSecurityInfoW, SDDL_REVISION_1, SE_FILE_OBJECT};
use windows_sys::Win32::Security::{
    ACCESS_ALLOWED_ACE, ACE_HEADER, ACL, DACL_SECURITY_INFORMATION, EqualSid, GetAce, GetTokenInformation, IsWellKnownSid, OWNER_SECURITY_INFORMATION, PSECURITY_DESCRIPTOR, PSID, SECURITY_ATTRIBUTES, TOKEN_QUERY,
    TOKEN_USER, TokenUser, WinBuiltinAdministratorsSid, WinCreatorOwnerRightsSid, WinLocalSystemSid,
};
use windows_sys::Win32::Storage::FileSystem::{BY_HANDLE_FILE_INFORMATION, CreateDirectoryW, GetFileInformationByHandle};
use windows_sys::Win32::System::Console::{CTRL_C_EVENT, GenerateConsoleCtrlEvent, GetStdHandle, STD_ERROR_HANDLE, STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, SetConsoleCtrlHandler};
use windows_sys::Win32::System::JobObjects::{
    AssignProcessToJobObject, CreateJobObjectW, IsProcessInJob, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, JOBOBJECT_EXTENDED_LIMIT_INFORMATION, JobObjectBasicProcessIdList, JobObjectExtendedLimitInformation, QueryInformationJobObject,
    SetInformationJobObject,
};
use windows_sys::Win32::System::Threading::{
    CREATE_BREAKAWAY_FROM_JOB, CREATE_NO_WINDOW, GetCurrentProcess, OpenProcess, OpenProcessToken, PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE, PROCESS_TERMINATE, QueryFullProcessImageNameW, TerminateProcess,
    WaitForSingleObject,
};

pub type UnixStream = Socket;

pub const GRADLEW: &str = "gradlew.bat";

fn check(ok: i32) -> io::Result<()> {
    if ok == 0 { Err(io::Error::last_os_error()) } else { Ok(()) }
}

fn wide(text: &OsStr) -> Vec<u16> {
    text.encode_wide().chain([0]).collect()
}

/// Called before anything else. Every child would otherwise inherit our own pipes, and whoever reads them
/// would wait for a game or a recording to end instead of for us.
pub fn prepare() {
    for which in [STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, STD_ERROR_HANDLE] {
        unsafe { SetHandleInformation(GetStdHandle(which), HANDLE_FLAG_INHERIT, 0) };
    }
}

pub fn connect(socket: &Path) -> io::Result<UnixStream> {
    let stream = Socket::new(Domain::UNIX, Type::STREAM, None)?;
    stream.connect(&SockAddr::unix(socket)?)?;
    Ok(stream)
}

/// Like Java's `toRealPath`. The `\\?\` form that Rust gives is one that batch files and Java do not take.
pub fn canonical(path: &Path) -> io::Result<PathBuf> {
    let full = path.canonicalize()?;
    let mut parts = full.components();
    let Some(Component::Prefix(prefix)) = parts.next() else { return Ok(full) };
    let mut plain = match prefix.kind() {
        Prefix::VerbatimDisk(letter) => OsString::from(format!("{}:", char::from(letter))),
        Prefix::VerbatimUNC(server, share) => {
            let mut start = OsString::from(r"\\");
            start.push(server);
            start.push(r"\");
            start.push(share);
            start
        }
        _ => return Ok(full),
    };
    plain.push(parts.as_path());
    Ok(plain.into())
}

/// Java's `user.home`, which does not follow HOME either.
pub fn home() -> Option<OsString> {
    std::env::home_dir().map(PathBuf::into_os_string)
}

/// The path as Java encodes it.
pub fn path_bytes(path: &Path) -> Vec<u8> {
    path.to_string_lossy().into_owned().into_bytes()
}

/// Memory that Windows allocated for us.
struct Local(*mut core::ffi::c_void);

impl Drop for Local {
    fn drop(&mut self) {
        unsafe { LocalFree(self.0) };
    }
}

/// Runs `body` with the security ID of our user.
fn with_me<T>(body: impl FnOnce(PSID) -> io::Result<T>) -> io::Result<T> {
    unsafe {
        let mut token = null_mut();
        check(OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token))?;
        let token = OwnedHandle::from_raw_handle(token);
        // Aligned for the structure at its start, and larger than any security ID after it.
        let mut buffer = [0u64; 32];
        let mut size = 0;
        check(GetTokenInformation(token.as_raw_handle(), TokenUser, buffer.as_mut_ptr().cast(), size_of_val(&buffer) as u32, &mut size))?;
        body((*buffer.as_ptr().cast::<TOKEN_USER>()).User.Sid)
    }
}

/// Lets nobody but us in, whatever the directory around it allows, and passes that on to what is made inside.
pub fn create_private(dir: &Path) -> io::Result<()> {
    let me = with_me(|sid| unsafe {
        let mut text = null_mut();
        check(ConvertSidToStringSidW(sid, &mut text))?;
        let _free = Local(text.cast());
        let length = (0..).take_while(|n| *text.add(*n) != 0).count();
        Ok(OsString::from_wide(std::slice::from_raw_parts(text, length)).to_string_lossy().into_owned())
    })?;
    let rules = wide(OsStr::new(&format!("O:{me}D:P(A;OICI;FA;;;{me})")));
    unsafe {
        let mut descriptor: PSECURITY_DESCRIPTOR = null_mut();
        check(ConvertStringSecurityDescriptorToSecurityDescriptorW(rules.as_ptr(), SDDL_REVISION_1, &mut descriptor, null_mut()))?;
        let _free = Local(descriptor);
        let attributes = SECURITY_ATTRIBUTES { nLength: size_of::<SECURITY_ATTRIBUTES>() as u32, lpSecurityDescriptor: descriptor, bInheritHandle: 0 };
        check(CreateDirectoryW(wide(dir.as_os_str()).as_ptr(), &attributes))
    }
}

/// Whether this is a real directory of ours that nobody else can enter. The system and administrators
/// can get into anything, so they do not count.
pub fn is_private(dir: &Path) -> io::Result<bool> {
    // A link or junction is not a directory here.
    if !dir.symlink_metadata()?.is_dir() {
        return Ok(false);
    }
    with_me(|me| unsafe {
        let (mut owner, mut rules, mut descriptor): (PSID, *mut ACL, PSECURITY_DESCRIPTOR) = (null_mut(), null_mut(), null_mut());
        let name = wide(dir.as_os_str());
        let error = GetNamedSecurityInfoW(name.as_ptr(), SE_FILE_OBJECT, OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION, &mut owner, null_mut(), &mut rules, null_mut(), &mut descriptor);
        if error != 0 {
            return Err(io::Error::from_raw_os_error(error as i32));
        }
        let _free = Local(descriptor);
        let trusted = |sid: PSID| EqualSid(sid, me) != 0 || [WinLocalSystemSid, WinBuiltinAdministratorsSid].iter().any(|kind| IsWellKnownSid(sid, *kind) != 0);
        // Without rules everyone may do everything.
        if rules.is_null() || !trusted(owner) {
            return Ok(false);
        }
        for index in 0..u32::from((*rules).AceCount) {
            let mut entry = null_mut();
            check(GetAce(rules, index, &mut entry))?;
            match (*entry.cast::<ACE_HEADER>()).AceType {
                0 => {
                    let sid: PSID = (&raw mut (*entry.cast::<ACCESS_ALLOWED_ACE>()).SidStart).cast();
                    if !trusted(sid) && IsWellKnownSid(sid, WinCreatorOwnerRightsSid) == 0 {
                        return Ok(false);
                    }
                }
                // Takes access away.
                1 => {}
                _ => return Ok(false),
            }
        }
        Ok(true)
    })
}

/// They get their rules from the private directory they are in.
pub fn private_file(options: &mut OpenOptions) -> &mut OpenOptions {
    options
}

/// Tells a file from a later one of the same name. The time of creation does not: Windows gives a new file
/// that of one that had its name a moment ago.
pub fn file_id(file: &File) -> io::Result<u64> {
    let mut about: BY_HANDLE_FILE_INFORMATION = unsafe { std::mem::zeroed() };
    check(unsafe { GetFileInformationByHandle(file.as_raw_handle(), &mut about) })?;
    Ok(u64::from(about.nFileIndexHigh) << 32 | u64::from(about.nFileIndexLow))
}

/// Whether another process, such as a game, locks this file. Trying the lock could keep a game that starts
/// at this moment from getting it. Reading does not, and Windows refuses that too, even if there is nothing to read.
pub fn locked(path: &Path) -> bool {
    let Ok(mut file) = File::options().read(true).write(true).open(path) else { return false };
    // If it cannot be known, nobody should take the run for free.
    file.read(&mut [0]).is_err()
}

/// Locks a file until it is closed. False if another process has it.
pub fn lock(file: &File) -> bool {
    file.try_lock().is_ok()
}

/// Starts a process that outlives this one, with an invisible console of its own.
pub fn spawn_detached(command: &mut Command) -> io::Result<Child> {
    match command.creation_flags(CREATE_NO_WINDOW | CREATE_BREAKAWAY_FROM_JOB).spawn() {
        // The host keeps its processes together. The new one then ends with them.
        Err(e) if e.raw_os_error() == Some(ERROR_ACCESS_DENIED as i32) => command.creation_flags(CREATE_NO_WINDOW).spawn(),
        started => started,
    }
}

/// Hosts end a server with everything that descends from it, which goes by the parent of each process. The
/// worker still has a game to save then, so the first one starts another in its place and leaves.
pub fn leave_parent() -> io::Result<bool> {
    const LEFT: &str = "MCDEV_WORKER_LEFT";
    if std::env::var_os(LEFT).is_some() {
        return Ok(false);
    }
    let mut command = Command::new(std::env::current_exe()?);
    command.args(std::env::args_os().skip(1)).env(LEFT, "1").stdin(Stdio::inherit()).stdout(Stdio::inherit()).stderr(Stdio::null());
    spawn_detached(&mut command).map(|_| true)
}

/// Takes the lock of a launch for as long as the file is open. False if another process has it. From then on we
/// notice when we are asked to end. Windows has no signal for a process without a window, so a file is one.
pub fn claim(lock: &Path, file: &File) -> io::Result<bool> {
    stop_file::claim(lock, || self::lock(file))
}

pub fn asked_to_end(lock: &Path) -> bool {
    stop_file::asked(lock)
}

/// Asks whoever holds this lock to end.
pub fn ask_to_end(lock: &Path) -> io::Result<()> {
    stop_file::ask(lock, || locked(lock))
}

/// How long Gradle may take from its start until dev.gradle marks the run.
pub const GRADLE_STARTS: Duration = Duration::from_secs(5);

/// Whether this project's Gradle runs that has not come as far as marking the run. Windows does not tell what
/// others do without reading their memory, so there it only is noticed once it has.
pub fn gradle_works_in(_root: &Path, _since: Option<SystemTime>) -> bool {
    false
}

fn open(pid: u32, access: u32) -> io::Result<OwnedHandle> {
    let handle = unsafe { OpenProcess(access, 0, pid) };
    if handle.is_null() { Err(io::Error::last_os_error()) } else { Ok(unsafe { OwnedHandle::from_raw_handle(handle) }) }
}

/// Whether this is a process of `record start`, and not another one that got its ID.
pub fn is_recorder(pid: u32) -> bool {
    let Ok(process) = open(pid, PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_SYNCHRONIZE) else { return false };
    let mut name = [0; 1024];
    let mut length = name.len() as u32;
    let named = unsafe { QueryFullProcessImageNameW(process.as_raw_handle(), 0, name.as_mut_ptr(), &mut length) } != 0;
    let program = PathBuf::from(OsString::from_wide(&name[..length as usize]));
    named && !ended(&process, Duration::ZERO) && std::env::current_exe().is_ok_and(|me| me.file_name() == program.file_name())
}

fn ended(process: &OwnedHandle, limit: Duration) -> bool {
    unsafe { WaitForSingleObject(process.as_raw_handle(), limit.as_millis() as u32) == WAIT_OBJECT_0 }
}

/// How a process ended, for a report.
pub fn ending(status: ExitStatus) -> (&'static str, Value) {
    ("exit_code", json!(status.code()))
}

fn peer(stream: &UnixStream) -> io::Result<u32> {
    // SIO_AF_UNIX_GETPEERPID, which the bindings leave out.
    const PEER_ID: u32 = 0x5800_0100;
    let (mut pid, mut size) = (0u32, 0);
    let failed = unsafe { WSAIoctl(stream.as_raw_socket() as SOCKET, PEER_ID, null(), 0, (&raw mut pid).cast(), 4, &mut size, null_mut(), None) };
    if failed != 0 { Err(io::Error::from_raw_os_error(unsafe { WSAGetLastError() })) } else { Ok(pid) }
}

/// The game process, held by a handle so that a reused process ID cannot be mistaken for it.
pub struct Process(OwnedHandle);

impl Process {
    pub fn behind(stream: &UnixStream) -> io::Result<Process> {
        open(peer(stream)?, PROCESS_SYNCHRONIZE).map(Process)
    }

    /// Whether it ended in time.
    pub fn wait(&self, limit: Duration) -> bool {
        ended(&self.0, limit)
    }
}

unsafe extern "system" fn stay(_event: u32) -> i32 {
    1
}

/// Gradle, its daemon and the game: a job object that this process is in too, so nothing it starts can be
/// outside. The job is never closed by hand, because that ends everyone in it. That happens when this
/// process ends, in whatever way, and takes along what is left.
pub struct Family {
    job: HANDLE,
}

impl Family {
    pub fn new() -> io::Result<Family> {
        unsafe {
            let job = CreateJobObjectW(null(), null());
            if job.is_null() {
                return Err(io::Error::last_os_error());
            }
            let mut limits: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
            limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            check(SetInformationJobObject(job, JobObjectExtendedLimitInformation, (&raw const limits).cast(), size_of_val(&limits) as u32))?;
            check(AssignProcessToJobObject(job, GetCurrentProcess()))?;
            Ok(Family { job })
        }
    }

    pub fn spawn(&self, command: &mut Command) -> io::Result<Child> {
        // The host may have started us deaf to Ctrl+C, and children inherit that.
        unsafe { SetConsoleCtrlHandler(None, 0) };
        command.spawn()
    }

    /// Whether the run's game is one of these.
    pub fn owns_game(&self, run: &Run) -> bool {
        let ours = |pid| -> io::Result<bool> {
            let mut inside = 0;
            check(unsafe { IsProcessInJob(open(pid, PROCESS_QUERY_LIMITED_INFORMATION)?.as_raw_handle(), self.job, &mut inside) })?;
            Ok(inside != 0)
        };
        locked(&run.dir.join("lock")) && connect(&run.socket()).and_then(|s| ours(peer(&s)?)).unwrap_or(false)
    }

    pub fn left(&self) -> Vec<u32> {
        // Two counts of 32 bits, then the IDs.
        let mut list = [0usize; 1024];
        let known = unsafe { QueryInformationJobObject(self.job, JobObjectBasicProcessIdList, list.as_mut_ptr().cast(), size_of_val(&list) as u32, null_mut()) } != 0;
        let count = if known { list[0] >> 32 } else { 0 };
        list[1..].iter().take(count).map(|pid| *pid as u32).filter(|pid| *pid != std::process::id()).collect()
    }

    /// Asks Gradle to end, with the Ctrl+C that someone at its console would press. Its daemon then cancels
    /// the build, or the game.
    pub fn interrupt(&self, _gradle: &Child) {
        unsafe {
            SetConsoleCtrlHandler(Some(stay), 1);
            GenerateConsoleCtrlEvent(CTRL_C_EVENT, 0);
        }
    }

    /// Ends whatever is left. Windows has no polite way to do that to a process without a window.
    pub fn kill(&self, _politely: bool) {
        for pid in self.left() {
            if let Ok(process) = open(pid, PROCESS_TERMINATE) {
                unsafe { TerminateProcess(process.as_raw_handle(), 1) };
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_paths_are_plain() {
        let here = canonical(Path::new(".")).unwrap();
        assert!(!here.to_str().unwrap().starts_with(r"\\?\"), "{here:?}");
        assert_eq!(here.canonicalize().unwrap(), Path::new(".").canonicalize().unwrap());
        assert_eq!(canonical(Path::new(r"C:\")).unwrap(), Path::new(r"C:\"));
    }

    #[test]
    fn directories_others_can_enter_are_not_private() {
        assert!(!is_private(Path::new(r"C:\Users\Public")).unwrap());
        assert!(!is_private(Path::new(r"C:\Windows")).unwrap());
    }

    #[test]
    fn a_launch_is_asked_only_while_it_runs() {
        let path = std::env::temp_dir().join(format!("mcdev-launch-{}.lock", std::process::id()));
        let open = || File::options().create(true).truncate(false).write(true).open(&path).unwrap();
        let first = open();
        assert!(claim(&path, &first).unwrap() && !asked_to_end(&path));
        ask_to_end(&path).unwrap();
        assert!(!claim(&path, &open()).unwrap() && asked_to_end(&path));
        drop(first);
        let second = open();
        assert!(claim(&path, &second).unwrap() && !asked_to_end(&path));
        drop(second);
        ask_to_end(&path).unwrap();
        assert!(!asked_to_end(&path));
        for name in ["lock", "gate"] {
            std::fs::remove_file(path.with_extension(name)).unwrap();
        }
    }

    #[test]
    fn locks_are_seen_without_taking_them() {
        let path = std::env::temp_dir().join(format!("mcdev-lock-{}", std::process::id()));
        let file = File::create(&path).unwrap();
        assert!(!locked(&path));
        assert!(lock(&file) && locked(&path));
        assert!(!lock(&File::options().write(true).open(&path).unwrap()));
        drop(file);
        assert!(!locked(&path) && !locked(&path.with_extension("missing")));
        std::fs::remove_file(path).unwrap();
    }
}
