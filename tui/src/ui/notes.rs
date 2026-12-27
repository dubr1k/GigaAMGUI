//! Полноэкранное чтение с постоянной подсказкой об установке и возврате.
use super::{Action, AreaId};
use crate::{
    app::App,
    i18n::{t, Lang},
};
use ratatui::{
    layout::Rect,
    style::Style,
    text::Span,
    widgets::{Block, Padding, Paragraph, Wrap},
};

pub(super) fn draw(frame: &mut ratatui::Frame, area: Rect, app: &mut App) {
    let Some(notes) = &mut app.update_notes else {
        return;
    };
    let p = notes.palette;
    let mut block = Block::bordered()
        .title(Span::styled(
            format!(" {} ", t(app.lang, "update.notes")),
            p.title(),
        ))
        .style(Style::new().bg(p.status_bg).fg(p.text))
        .border_style(p.border_focus(true))
        .padding(Padding::horizontal(1));
    let mut body = block.inner(area);
    if body.is_empty() {
        return;
    }
    let summary = Paragraph::new(app.status.as_str())
        .style(p.title())
        .wrap(Wrap { trim: true });
    let height = (summary.line_count(body.width) as u16).min(body.height.saturating_sub(2));
    let header = Rect { height, ..body };
    if height > 0 {
        body.y += height + 1;
        body.height -= height + 1;
    }
    let offset = app.scroll.entry(AreaId::Notes).or_default();
    notes.reflow(body.width, body.height, offset);
    let mut hint = format!(" {} ", t(app.lang, "update.close"));
    app.hits.add(area, Action::Scroll(AreaId::Notes, 0));
    let footer = area.bottom() - 1;
    app.hits.add(
        Rect::new(area.x + 1, footer, hint.chars().count() as u16, 1),
        Action::CloseNotes,
    );
    hint.push_str("· ↑↓ ");
    if notes.offset(Lang::Ru).is_some() && notes.offset(Lang::En).is_some() {
        hint.push_str("· ");
        let x = area.x + 1 + hint.chars().count() as u16;
        app.hits
            .add(Rect::new(x, footer, 4, 1), Action::NotesLanguage(Lang::Ru));
        app.hits.add(
            Rect::new(x + 5, footer, 4, 1),
            Action::NotesLanguage(Lang::En),
        );
        hint.push_str("1 RU 2 EN ");
    }
    if body.width >= 42 {
        hint.push_str("· PgUp/PgDn ");
    }
    block = block.title_bottom(Span::styled(hint, Style::new().fg(p.muted)));
    frame.render_widget(block, area);
    frame.render_widget(summary, header);

    // Не копируем весь документ на каждом тике — рисуем только видимые абзацы.
    let first = notes
        .starts
        .partition_point(|start| start <= offset)
        .saturating_sub(1);
    for (i, row) in notes.rows.iter_mut().enumerate().skip(first) {
        let y = body
            .y
            .saturating_add(notes.starts[i].saturating_sub(*offset));
        if y >= body.bottom() {
            break;
        }
        let skip = offset.saturating_sub(notes.starts[i]);
        let height = (notes.starts[i + 1] - notes.starts[i] - skip).min(body.bottom() - y);
        *row = std::mem::take(row).scroll((skip, 0));
        frame.render_widget(&*row, Rect::new(body.x, y, body.width, height));
    }
}
