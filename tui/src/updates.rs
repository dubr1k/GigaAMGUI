//! Общая с CLI проверка подписи. Интерактивная команда не меняет текущий бинарник.
use crate::{
    app::App,
    i18n::{t, tf, Lang},
    worker::maintenance_command,
};
use serde::Deserialize;
use std::{io, thread::JoinHandle};

mod notes;
pub(crate) use notes::Notes;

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
    #[serde(default)]
    notes: String,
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

fn summary(lang: Lang, result: Option<&Report>) -> String {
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
                let message = summary(app.lang, result.as_ref());
                if !app.running() {
                    app.status.clone_from(&message);
                }
                app.log(message);
            }
        }
        if self.manual.as_ref().is_some_and(JoinHandle::is_finished) {
            let result = self.manual.take().and_then(|job| job.join().ok()).flatten();
            show_manual_result(app, result);
        }
    }
}

fn show_manual_result(app: &mut App, result: Option<Report>) {
    let message = summary(app.lang, result.as_ref());
    if !app.running() {
        app.status.clone_from(&message);
        // Пока GitHub отвечал, пользователь мог перейти к другой задаче.
        if let Some(report) = result.filter(|r| r.available && !r.notes.trim().is_empty()) {
            if app.input.mode == crate::input::InputMode::Hidden
                && app.command_menu.is_none()
                && app.rerun_confirmation.is_none()
                && !app.stop_confirmation
                && !app.show_path
                && !app.help_open
                && !app.results_open
                && app.reader.is_none()
                && !app.live.open
            {
                app.scroll.remove(&crate::action::AreaId::Notes);
                app.update_notes = Some(Notes::new(&report.notes, app.palette()));
            }
        }
    }
    app.log(message);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{keys::handle_key, test_support::ready_app, ui};
    use crossterm::event::{KeyCode, KeyEvent, KeyModifiers};
    use ratatui::{backend::TestBackend, Terminal};

    fn available(notes: &str) -> Report {
        Report {
            available: true,
            current: "1.0.0".into(),
            latest: "2.0.0".into(),
            notes: notes.into(),
        }
    }

    fn screen(app: &mut App, width: u16, height: u16) -> String {
        let mut terminal = Terminal::new(TestBackend::new(width, height)).unwrap();
        terminal.draw(|frame| ui::draw(frame, app)).unwrap();
        terminal.backend().to_string()
    }

    fn press(app: &mut App, code: KeyCode) {
        handle_key(app, KeyEvent::new(code, KeyModifiers::NONE));
    }

    #[test]
    fn distinguishes_errors_from_up_to_date() {
        let current = Report {
            available: false,
            current: "3.4.0".into(),
            latest: "3.3.0".into(),
            notes: String::new(),
        };
        assert!(summary(Lang::Ru, Some(&current)).contains("3.4.0"));
        assert!(summary(Lang::En, None).contains("failed"));
    }

    #[test]
    fn late_or_legacy_update_never_interrupts_the_current_task() {
        let mut app = ready_app();
        let legacy =
            serde_json::from_str(r#"{"current":"1.0.0","latest":"2.0.0","available":true}"#)
                .unwrap();
        show_manual_result(&mut app, Some(legacy));
        assert!(app.status.contains("2.0.0"));
        assert!(app.update_notes.is_none());
        app.input
            .open(crate::input::InputMode::Command, "/settings".into());
        show_manual_result(&mut app, Some(available("## Notes")));
        assert!(app.update_notes.is_none());
        assert_eq!(app.input.text(), "/settings");
        app.input.close();
        app.activity.start(crate::lifecycle::JobKind::Asr);
        let status = app.status.clone();
        show_manual_result(&mut app, Some(available("## Notes")));
        assert_eq!(app.status, status);
        assert!(app.update_notes.is_none());
        assert!(app.running());
    }

    #[test]
    fn manual_notes_are_modal_scrollable_and_keep_both_languages() {
        let mut app = ready_app();
        let body = format!(
            "# Release\n\n## Русский\n\n1. **Запись**\n2. `MP4`\n\n{}\n\n## English\n\n{}\n\nLast paragraph",
            "длинное имя файла ".repeat(48),
            "long English paragraph ".repeat(28),
        );
        show_manual_result(&mut app, Some(available(&body)));
        let top = screen(&mut app, 60, 16);
        assert!(top.contains("1. Запись") && top.contains("2. MP4"), "{top}");
        assert!(!app.logs.iter().any(|entry| entry.contains("Запись")));
        press(&mut app, KeyCode::Char('2'));
        let english = screen(&mut app, 60, 16);
        assert!(english.contains("long English") && !english.contains("Запись"));
        assert!(screen(&mut app, 38, 13).contains("long English"));
        press(&mut app, KeyCode::End);
        assert!(screen(&mut app, 38, 13).contains("Last paragraph"));
        press(&mut app, KeyCode::Char('1'));
        assert!(screen(&mut app, 38, 13).contains("Запись"));
        crate::commands::paste_input(&mut app, "/exit");
        assert!(app.input.is_empty());
        press(&mut app, KeyCode::Esc);
        assert!(app.update_notes.is_none());
        assert!(!app.exit_requested);
    }

    #[test]
    fn light_notes_do_not_inherit_white_terminal_text() {
        let mut app = ready_app();
        app.theme = crate::theme::Theme::by_name("light-catppuccin").unwrap();
        show_manual_result(&mut app, Some(available("**Журнал**")));
        let mut terminal = Terminal::new(TestBackend::new(72, 12)).unwrap();
        terminal.draw(|frame| ui::draw(frame, &mut app)).unwrap();
        let text = terminal
            .backend()
            .buffer()
            .content()
            .iter()
            .find(|cell| cell.symbol() == "Ж")
            .unwrap();
        assert_eq!(text.fg, ratatui::style::Color::Black);
        assert!(text.modifier.contains(ratatui::style::Modifier::BOLD));
    }

    #[test]
    fn notes_show_safe_destinations_and_full_package_names() {
        let mut app = ready_app();
        let body = concat!(
            "> **Warning**\n\n",
            "| OS | File |\n|---|---|\n| Linux | `very-long-name-with-offline-models-and-no-truncation.zip` |\n\n",
            "[read](https://example.org/r) ![alt](https://example.org/image)\n\n",
            "[bad](file:///private) [other](javascript:bad)\n\n",
            "```sh\necho *literal*\n```\n\n",
            "\x1b]52;c;secret\x07\x1b[31mRelease\u{9b}0m"
        );
        show_manual_result(&mut app, Some(available(body)));
        let text = screen(&mut app, 44, 32);
        let compact = text.replace(['│', '"', ' ', '\n'], "");
        assert!(
            compact.contains("very-long-name-with-offline-models-and-no-truncation.zip"),
            "{text}"
        );
        for expected in [
            "Warning",
            "https://example.org/r",
            "echo *literal*",
            "Release",
        ] {
            assert!(text.contains(expected), "{text}");
        }
        for hidden in [
            "file://",
            "javascript:",
            "example.org/image",
            "secret",
            "\x1b",
            "\u{9b}",
        ] {
            assert!(!text.contains(hidden), "{text}");
        }
    }
}
