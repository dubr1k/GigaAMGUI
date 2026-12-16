//! Общая с CLI проверка подписи. Интерактивная команда не меняет текущий бинарник.
use crate::{
    app::App,
    i18n::{t, tf, Lang},
    worker::maintenance_command,
};
use serde::Deserialize;
use std::{io, thread::JoinHandle};

pub(crate) fn is_command(flag: &str) -> bool {
    matches!(
        flag,
        "--check-update"
            | "--download-update"
            | "--update"
            | "--update-mode"
            | "--models"
            | "--model-dir"
            | "--download-model"
    )
}

pub(crate) fn run(mut args: Vec<String>) -> io::Result<i32> {
    if args[0] == "--model-dir" && args.len() > 1 {
        args[1] = std::env::current_dir()?
            .join(&args[1])
            .to_string_lossy()
            .into_owned();
    }
    Ok(maintenance_command()
        .args(args)
        .status()?
        .code()
        .unwrap_or(1))
}

#[derive(Deserialize)]
struct Report {
    available: bool,
    current: String,
    latest: String,
}

fn check() -> Option<Report> {
    let output = maintenance_command()
        .args(["--check-update", "--json"])
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    serde_json::from_slice(&output.stdout).ok()
}

fn summary(lang: Lang, result: Option<Report>) -> String {
    let Some(report) = result else {
        return t(lang, "status.update_error").into();
    };
    if report.available {
        let command = match std::env::var("GIGAAM_SOURCE_MANAGER").as_deref() {
            Ok("brew") => "brew upgrade --fetch-HEAD gigaam-tui",
            Ok("shell" | "npm") => "gigaam --update",
            _ => "gigaam --download-update",
        };
        tf(
            lang,
            "status.update_available",
            &[("latest", &report.latest), ("command", command)],
        )
    } else {
        tf(
            lang,
            "status.update_current",
            &[("current", &report.current)],
        )
    }
}

#[derive(Default)]
pub(crate) struct Checker {
    manual: Option<JoinHandle<Option<Report>>>,
    notification: Option<JoinHandle<Option<Report>>>,
}

impl Checker {
    pub(crate) fn on_launch() -> Self {
        let notification = std::env::var_os("GIGAAM_SOURCE_MANAGER").map(|_| {
            std::thread::spawn(|| {
                let output = maintenance_command()
                    .args(["--startup", "--startup-mode", "notify", "--json"])
                    .output()
                    .ok()?;
                serde_json::from_slice(&output.stdout).ok()
            })
        });
        Self {
            notification,
            manual: None,
        }
    }

    pub(crate) fn tick(&mut self, app: &mut App) {
        if std::mem::take(&mut app.update_requested) && self.manual.is_none() {
            self.manual = Some(std::thread::spawn(check));
        }
        if self
            .notification
            .as_ref()
            .is_some_and(JoinHandle::is_finished)
        {
            let result = self
                .notification
                .take()
                .and_then(|job| job.join().ok())
                .flatten();
            if result.as_ref().is_some_and(|row| row.available) && self.manual.is_none() {
                let message = summary(app.lang, result);
                if !app.running() {
                    app.status.clone_from(&message);
                }
                app.log(message);
            }
        }
        if self.manual.as_ref().is_some_and(JoinHandle::is_finished) {
            let result = self.manual.take().and_then(|job| job.join().ok()).flatten();
            let message = summary(app.lang, result);
            if !app.running() {
                app.status.clone_from(&message);
            }
            app.log(message);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn distinguishes_errors_from_up_to_date() {
        let current = Report {
            available: false,
            current: "3.4.0".into(),
            latest: "3.3.0".into(),
        };
        assert!(summary(Lang::Ru, Some(current)).contains("3.4.0"));
        assert!(summary(Lang::En, None).contains("failed"));
    }
}
