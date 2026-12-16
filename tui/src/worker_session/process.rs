use std::{
    io,
    process::{Child, Command},
    thread,
    time::{Duration, Instant},
};

#[cfg(windows)]
mod windows;

pub(super) struct ProcessTree {
    #[cfg(unix)]
    pgid: i32,
    #[cfg(windows)]
    job: windows::Job,
}

impl ProcessTree {
    pub fn spawn(command: &mut Command) -> io::Result<(Child, Self)> {
        #[cfg(unix)]
        {
            use std::os::unix::process::CommandExt;
            let child = command.process_group(0).spawn()?;
            let tree = Self {
                pgid: child.id() as i32,
            };
            Ok((child, tree))
        }
        #[cfg(windows)]
        {
            let (child, job) = windows::Job::spawn(command)?;
            Ok((child, Self { job }))
        }
    }

    pub fn terminate(&self, child: &mut Child) -> io::Result<()> {
        #[cfg(unix)]
        {
            // На Darwin EOF может прийти раньше, чем процесс станет доступен
            // для waitpid. До этого момента killpg временно возвращает EPERM.
            // Проверяем только группу, созданную при запуске этого воркера.
            let grace = Instant::now() + Duration::from_millis(120);
            loop {
                if unsafe { libc::killpg(self.pgid, libc::SIGKILL) } == 0 {
                    break;
                }
                let error = io::Error::last_os_error();
                match error.raw_os_error() {
                    Some(libc::ESRCH) => break,
                    Some(libc::EPERM) if cfg!(target_os = "macos") && Instant::now() < grace => {
                        child.try_wait()?;
                        thread::sleep(Duration::from_millis(5));
                    }
                    _ => return Err(error),
                }
            }
        }
        #[cfg(windows)]
        self.job.terminate()?;
        let deadline = Instant::now() + Duration::from_secs(3);
        loop {
            if child.try_wait()?.is_some() {
                child.wait()?; // try_wait has reaped it; wait returns the stored status.
                #[cfg(windows)]
                self.job.wait_empty(deadline)?;
                return Ok(());
            }
            if Instant::now() >= deadline {
                return Err(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "worker did not terminate",
                ));
            }
            thread::sleep(Duration::from_millis(20));
        }
    }
}
