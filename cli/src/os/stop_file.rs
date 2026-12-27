//! Asks the holder of a lock to end, where there are no signals. The request is a file next to the lock.
//!
//! It says nothing about whom it is for, so it must never outlive its holder unnoticed. A second lock, the gate,
//! is held while someone claims the lock and removes what was meant for an earlier holder, and while someone looks
//! whether there is a holder and asks it. A request therefore is always for the holder at that moment.

use std::fs::{self, File};
use std::io;
use std::path::{Path, PathBuf};
use std::thread::sleep;
use std::time::{Duration, Instant};

/// Everyone holds the gate only for a few file operations.
const PATIENCE: Duration = Duration::from_secs(10);

fn request(lock: &Path) -> PathBuf {
    lock.with_extension("stop")
}

/// Open until the file is closed, or its process ended.
fn gate(lock: &Path) -> io::Result<File> {
    let file = File::options().create(true).truncate(false).write(true).open(lock.with_extension("gate"))?;
    let deadline = Instant::now() + PATIENCE;
    loop {
        match file.try_lock() {
            Ok(()) => return Ok(file),
            Err(fs::TryLockError::WouldBlock) if Instant::now() < deadline => sleep(Duration::from_millis(5)),
            Err(e) => return Err(e.into()),
        }
    }
}

/// Takes the lock with `take`, which tells whether it could. From then on `asked` only knows new requests.
pub fn claim(lock: &Path, take: impl FnOnce() -> bool) -> io::Result<bool> {
    let _gate = gate(lock)?;
    if !take() {
        // A request that is there is for the holder.
        return Ok(false);
    }
    match fs::remove_file(request(lock)) {
        Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
        _ => Ok(true),
    }
}

/// Asks whoever holds the lock now. Without a holder there is nobody to ask.
pub fn ask(lock: &Path, held: impl FnOnce() -> bool) -> io::Result<()> {
    let _gate = gate(lock)?;
    if held() { fs::write(request(lock), "") } else { Ok(()) }
}

/// Whether the holder, which is us, was asked.
pub fn asked(lock: &Path) -> bool {
    request(lock).exists()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc::channel;
    use std::thread;

    /// A lock of its own for each test, and what a holder and others do with it.
    struct Lock(PathBuf);

    impl Lock {
        fn new(name: &str) -> Lock {
            let dir = std::env::temp_dir().join(format!("mcdev-stop-{name}-{}", std::process::id()));
            fs::create_dir(&dir).unwrap();
            Lock(dir.join("launch.lock"))
        }

        fn open(&self) -> File {
            File::options().create(true).truncate(false).write(true).open(&self.0).unwrap()
        }

        fn claim(&self) -> Option<File> {
            let file = self.open();
            claim(&self.0, || file.try_lock().is_ok()).unwrap().then_some(file)
        }

        fn ask(&self) {
            ask(&self.0, || self.open().try_lock().is_err()).unwrap();
        }
    }

    impl Drop for Lock {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(self.0.parent().unwrap());
        }
    }

    #[test]
    fn a_request_during_the_claim_is_heeded() {
        let lock = Lock::new("claim");
        // Someone asked an earlier holder, so there is something to remove.
        fs::write(request(&lock.0), "").unwrap();
        let file = lock.open();
        thread::scope(|scope| {
            let (asking, begun) = channel();
            let claimed = claim(&lock.0, || {
                let taken = file.try_lock().is_ok();
                let lock = &lock;
                scope.spawn(move || {
                    // The lock is taken already, so whoever looks finds a holder.
                    assert!(lock.open().try_lock().is_err());
                    asking.send(()).unwrap();
                    lock.ask();
                });
                begun.recv().unwrap();
                // Long enough to ask, if nothing held that back.
                sleep(Duration::from_millis(200));
                taken
            });
            assert!(claimed.unwrap());
        });
        assert!(asked(&lock.0));
    }

    #[test]
    fn a_request_does_not_reach_a_later_holder() {
        let lock = Lock::new("later");
        let first = lock.claim().unwrap();
        assert!(!asked(&lock.0));
        lock.ask();
        assert!(asked(&lock.0));
        drop(first);
        let second = lock.claim().unwrap();
        assert!(!asked(&lock.0));
        drop(second);
        // It ended before it could be asked.
        lock.ask();
        assert!(!asked(&lock.0));
    }

    #[test]
    fn a_refused_claim_leaves_the_request_to_the_holder() {
        let lock = Lock::new("refused");
        let _holder = lock.claim().unwrap();
        lock.ask();
        assert!(lock.claim().is_none());
        assert!(asked(&lock.0));
    }
}
