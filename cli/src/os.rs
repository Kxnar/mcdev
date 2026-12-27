//! What differs between operating systems: who may enter a directory, who holds a lock, and which
//! processes belong to a launch. Both files offer the same functions.

#[cfg_attr(unix, path = "os/unix.rs")]
#[cfg_attr(windows, path = "os/windows.rs")]
mod here;
// Linux has signals, but the tests run there too.
#[cfg(any(windows, test))]
mod stop_file;

pub use here::*;

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::{self, File};

    #[test]
    fn a_private_directory_is_ours_alone() {
        let dir = std::env::temp_dir().join(format!("mcdev-private-{}", std::process::id()));
        create_private(&dir).unwrap();
        assert!(is_private(&dir).unwrap());
        // Whatever is made inside is as private.
        fs::create_dir(dir.join("inner")).unwrap();
        #[cfg(windows)]
        assert!(is_private(&dir.join("inner")).unwrap());
        assert_eq!(create_private(&dir).unwrap_err().kind(), std::io::ErrorKind::AlreadyExists);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_new_file_of_the_same_name_is_another() {
        let path = std::env::temp_dir().join(format!("mcdev-file-{}", std::process::id()));
        let first = File::create(&path).unwrap();
        fs::rename(&path, path.with_extension("old")).unwrap();
        let second = File::create(&path).unwrap();
        assert_ne!(file_id(&first).unwrap(), file_id(&second).unwrap());
        assert_eq!(file_id(&second).unwrap(), file_id(&File::open(&path).unwrap()).unwrap());
        fs::remove_file(path.with_extension("old")).unwrap();
        fs::remove_file(path).unwrap();
    }
}
