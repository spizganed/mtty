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
    /// The rest of a line that a stall cut: the agent has its first half, so the next write to the same pipe ends it first.
    tail: Vec<u8>,
    /// Counts the opens: a write that began in one pipe must not go on in the pipe of a new run.
    opens: u64,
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
                Ok(f) => {
                    self.fd = Some(f);
                    self.tail.clear();
                    self.opens += 1;
                }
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
        self.fd(sf)?;
        let run = self.opens;
        let old = self.tail.len();
        let buf = [self.tail.as_slice(), data].concat();
        let mut at = 0;
        let mut last = Instant::now();
        while at < buf.len() {
            self.fd(sf)?;
            if self.opens != run {
                bail!("The agent started again while the message went in. Send it again.");
            }
            let r = self.fd(sf)?.write(&buf[at..]);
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
                Err(_) => {
                    // What the agent still needs for a whole line. A message that did not begin is not in it.
                    self.tail = if at <= old { buf[at..old].to_vec() } else { buf[at..].to_vec() };
                    return Err(anyhow!("The agent does not read its input. Close the chat and resume it from History."));
                }
            }
        }
        self.tail.clear();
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
        // A stall cuts a line: the next write ends it first, so each line stays whole.
        let big = [vec![b'a'; 200_000], b"\n".to_vec()].concat();
        assert!(pipe.write(&sf, &big, Duration::from_millis(50)).await.is_err());
        let r2 = reader.try_clone().unwrap();
        let read = tokio::task::spawn_blocking(move || {
            let (mut all, mut b) = (vec![], [0u8; 65536]);
            while !all.ends_with(b"next\n") {
                match std::io::Read::read(&mut &r2, &mut b) {
                    Ok(n) => all.extend_from_slice(&b[..n]),
                    Err(_) => std::thread::sleep(Duration::from_millis(5)),
                }
            }
            all
        });
        pipe.write(&sf, b"next\n", Duration::from_secs(5)).await.unwrap();
        assert!(read.await.unwrap() == [big, b"next\n".to_vec()].concat());
        drop(reader);
        assert_eq!(pipe.write(&sf, b"x\n", Duration::from_secs(1)).await.unwrap_err().to_string(), GONE);
        let _ = std::fs::remove_dir_all(d);
    }
}
