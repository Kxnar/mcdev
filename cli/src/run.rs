//! Finds the run that belongs to the current checkout. dev.gradle derives the same paths.

use crate::link::Error;
use sha2::{Digest, Sha256};
use std::env;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};

pub struct Run {
    pub root: PathBuf,
    pub name: String,
    pub dir: PathBuf,
}

fn bad(message: String) -> Error {
    Error::new("bad_run", message)
}

fn project_root() -> Result<PathBuf, Error> {
    if let Some(root) = env::var_os("MCDEV_PROJECT").filter(|r| !r.is_empty()) {
        return Path::new(&root)
            .canonicalize()
            .map_err(|e| bad(format!("MCDEV_PROJECT {}: {e}", Path::new(&root).display())));
    }
    let here = env::current_dir()
        .and_then(|d| d.canonicalize())
        .map_err(|e| bad(format!("current directory: {e}")))?;
    let find = |names: &[&str]| {
        here.ancestors()
            .find(|d| names.iter().any(|n| d.join(n).is_file()))
            .map(Path::to_path_buf)
    };
    find(&["settings.gradle", "settings.gradle.kts"])
        .or_else(|| find(&["gradlew"]))
        .ok_or_else(|| bad(format!("no Gradle project at or above {}. Run mcdev in the checkout or set MCDEV_PROJECT", here.display())))
}

impl Run {
    pub fn find() -> Result<Run, Error> {
        let root = project_root()?;
        let name = env::var("MCDEV_RUN").ok().filter(|n| !n.is_empty()).unwrap_or("dev".into());
        let short = name.len() <= 24 && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
        if !short {
            return Err(bad(format!("MCDEV_RUN {name:?} must be 1 to 24 letters, digits, - or _")));
        }
        let base = match env::var_os("MCDEV_DIR").filter(|d| !d.is_empty()) {
            Some(dir) => PathBuf::from(dir),
            None => PathBuf::from(env::var_os("HOME").ok_or_else(|| bad("neither MCDEV_DIR nor HOME is set".into()))?).join(".cache/mcdev"),
        };
        if !base.is_absolute() {
            return Err(bad(format!("MCDEV_DIR {} must be an absolute path", base.display())));
        }
        let mut hash = Sha256::new();
        hash.update(root.as_os_str().as_bytes());
        hash.update([0]);
        hash.update(name.as_bytes());
        let id: String = hash.finalize().iter().take(6).map(|b| format!("{b:02x}")).collect();
        let dir = base.join("runs").join(format!("{name}-{id}"));
        Ok(Run { root, name, dir })
    }

    pub fn socket(&self) -> PathBuf {
        self.dir.join("sock")
    }

    /// The socket is only trusted inside a directory nobody else can enter. False if there is no run yet.
    pub fn check(&self) -> Result<bool, Error> {
        let Ok(meta) = self.dir.symlink_metadata() else { return Ok(false) };
        let mine = meta.uid() == unsafe { libc::geteuid() };
        if !meta.is_dir() || !mine || meta.mode() & 0o077 != 0 {
            return Err(bad(format!("{} must be a directory only you can access", self.dir.display())));
        }
        if self.socket().as_os_str().len() > 107 {
            return Err(bad(format!("{} is too long for a socket, set a shorter MCDEV_DIR", self.socket().display())));
        }
        Ok(true)
    }

    pub fn not_running(&self) -> Error {
        Error::new(
            "not_running",
            format!("no game is running for {} (run {}, {})", self.root.display(), self.name, self.dir.display()),
        )
    }
}
