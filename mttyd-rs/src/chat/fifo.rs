//! The input pipe of a chat-only run (`<sf>.in`, a FIFO that the agent reads). mttyd writes JSON lines into it.
//! Rules (Linux fifo(7)): a write-only, non-blocking open fails with ENXIO when no process reads the FIFO, and a write with
//! no reader fails with EPIPE (Rust ignores SIGPIPE). So a message never goes into a pipe that nothing reads. A restart of
//! the window removes the FIFO and makes a new one: the inode of the path then differs from the open fd, and the writer
//! opens again. Port of fifo.js.

use anyhow::{Result, anyhow, bail};
use std::fs::File;
use std::io::{ErrorKind, Write};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

pub const GONE: &str = "The agent is not running. Close the chat and resume it from History.";

/// The write end of the pipe of one run. The writes of one run go in order: the caller holds its lock while it writes.
#[derive(Default)]
pub struct Pipe {
    fd: Option<File>,
}

impl Pipe {
    /// The open write end, opened again when the FIFO at the path is a new one. Fails with GONE when nothing reads it.
    fn fd(&mut self, sf: &Path) -> Result<&mut File> {
        let path = PathBuf::from(format!("{}.in", sf.display()));
        if let Some(f) = &self.fd {
            let same = match (f.metadata(), std::fs::metadata(&path)) {
                (Ok(a), Ok(b)) => a.ino() == b.ino() && a.dev() == b.dev(),
                _ => false,
            };
            if !same {
                self.fd = None;
            }
        }
        if self.fd.is_none() {
            match std::fs::OpenOptions::new().write(true).custom_flags(libc::O_NONBLOCK).open(&path) {
                Ok(f) => self.fd = Some(f),
                Err(e) if e.raw_os_error() == Some(libc::ENXIO) || e.kind() == ErrorKind::NotFound => bail!(GONE),
                Err(e) => return Err(e.into()),
            }
        }
        Ok(self.fd.as_mut().unwrap())
    }

    pub fn close(&mut self) {
        self.fd = None;
    }

    /// Writes `data` into the pipe. Returns when all bytes are in the pipe. A message with pictures is larger than the pipe
    /// buffer (64 KiB), and the agent reads its input only after its start: the write goes on while the agent reads. It
    /// fails only after `stall` with no progress. A reader that went away fails with GONE.
    pub async fn write(&mut self, sf: &Path, data: &[u8], stall: Duration) -> Result<()> {
        let mut at = 0;
        let mut last = Instant::now();
        while at < data.len() {
            let r = self.fd(sf)?.write(&data[at..]);
            match r {
                // A write of a pipe never takes 0 bytes of a non-empty buffer: if it does, it is a fault, not progress.
                Ok(0) => return Err(anyhow!("The input pipe of the agent took no bytes.")),
                Ok(n) => {
                    at += n;
                    last = Instant::now();
                }
                Err(e) if e.kind() == ErrorKind::BrokenPipe => {
                    self.close();
                    bail!(GONE);
                }
                Err(e) if e.kind() == ErrorKind::WouldBlock && last.elapsed() <= stall => tokio::time::sleep(Duration::from_millis(20)).await,
                Err(_) => return Err(anyhow!("The agent does not read its input. Close the chat and resume it from History.")),
            }
        }
        Ok(())
    }

    /// True when the pipe has a reader now.
    pub fn ready(&mut self, sf: &Path) -> bool {
        self.fd(sf).is_ok()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn a_pipe_with_no_reader_is_gone_and_one_with_a_reader_takes_the_line() {
        let d = std::env::temp_dir().join(format!("fifo-{}-{}", std::process::id(), rand::random::<u32>()));
        std::fs::create_dir_all(&d).unwrap();
        let sf = d.join("s.claude.json");
        let p = d.join("s.claude.json.in");
        let mut pipe = Pipe::default();
        assert_eq!(pipe.write(&sf, b"x\n", Duration::from_secs(1)).await.unwrap_err().to_string(), GONE);
        let c = std::ffi::CString::new(p.to_str().unwrap()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o600) }, 0);
        assert!(!pipe.ready(&sf));
        let reader = std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(&p).unwrap();
        pipe.write(&sf, b"hello\n", Duration::from_secs(1)).await.unwrap();
        let mut buf = [0u8; 16];
        let n = std::io::Read::read(&mut &reader, &mut buf).unwrap();
        assert_eq!(&buf[..n], b"hello\n");
        drop(reader);
        assert_eq!(pipe.write(&sf, b"x\n", Duration::from_secs(1)).await.unwrap_err().to_string(), GONE);
        let _ = std::fs::remove_dir_all(d);
    }
}
