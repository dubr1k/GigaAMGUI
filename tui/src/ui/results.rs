use super::processing::fit_middle;
use crate::{
    app::App,
    commands::short_name,
    i18n::t,
    results::{format_time_ms, utf16_to_byte_span},
    ui::{Action, AreaId},
};
use ratatui::{
    layout::{Constraint, Layout, Rect},
    style::{Modifier, Style},
    text::{Line, Span},
    widgets::{Block, Cell, Clear, Paragraph, Row, Table, TableState, Wrap},
};

pub(crate) fn draw(frame: &mut ratatui::Frame, area: Rect, app: &mut App) {
    let p = *app.palette();
    let rect = Rect::new(
        area.x + 2,
        area.y + 2,
        area.width.saturating_sub(4),
        area.height.saturating_sub(4),
    );
    let files = app.saved_results();
    app.result_cursor = app.result_cursor.min(files.len().saturating_sub(1));
    let block = Block::bordered()
        .title(format!(
            " {} ({}) ",
            t(app.lang, "results.title"),
            files.len()
        ))
        .border_style(Style::default().fg(p.accent));
    let inner = block.inner(rect);
    frame.render_widget(Clear, rect);
    frame.render_widget(block, rect);
    app.hits.clear();
    let [list, detail, notice, buttons] = Layout::vertical([
        Constraint::Min(2),
        Constraint::Length((inner.height / 3).max(3)),
        Constraint::Length(2),
        Constraint::Length(1),
    ])
    .areas(inner);
    if files.is_empty() {
        frame.render_widget(
            Paragraph::new(t(app.lang, "results.empty")).wrap(Wrap { trim: false }),
            list,
        );
    } else {
        let rows = files.iter().enumerate().map(|(i, path)| {
            let name = short_name(path);
            let parent = std::path::Path::new(path)
                .parent()
                .unwrap_or_else(|| std::path::Path::new(""))
                .to_string_lossy();
            Row::new(vec![
                Cell::from(format!("{}", i + 1)),
                Cell::from(vec![
                    Line::from(fit_middle(&name, list.width.saturating_sub(6) as usize)),
                    Line::styled(
                        fit_middle(&parent, list.width.saturating_sub(6) as usize),
                        Style::default().fg(p.muted),
                    ),
                ]),
            ])
            .height(2)
        });
        let mut state = TableState::default().with_selected(Some(app.result_cursor));
        let table = Table::new(rows, [Constraint::Length(4), Constraint::Min(1)])
            .row_highlight_style(p.emphasis());
        frame.render_stateful_widget(table, list, &mut state);
        app.hits.add(list, Action::Scroll(AreaId::Results, 0));
        for row in 0..usize::from(list.height / 2).min(files.len().saturating_sub(state.offset())) {
            app.hits.add(
                Rect::new(list.x, list.y + row as u16 * 2, list.width, 2),
                Action::SelectResult(state.offset() + row),
            );
        }
    }
    let path = files.get(app.result_cursor).map_or("", String::as_str);
    let paragraph = Paragraph::new(path)
        .wrap(Wrap { trim: false })
        .block(Block::bordered().title(t(app.lang, "results.path")));
    let offset = app.scroll.entry(AreaId::ResultPath).or_default();
    let max_scroll = paragraph
        .line_count(detail.width.saturating_sub(2))
        .saturating_sub(detail.height.saturating_sub(2) as usize)
        .min(u16::MAX as usize) as u16;
    *offset = (*offset).min(max_scroll);
    frame.render_widget(paragraph.scroll((*offset, 0)), detail);
    app.hits.add(detail, Action::Scroll(AreaId::ResultPath, 0));
    frame.render_widget(
        Paragraph::new(app.result_notice.as_str())
            .wrap(Wrap { trim: false })
            .style(Style::default().fg(p.muted)),
        notice,
    );
    let mut x = buttons.x;
    for (key, action) in [
        ("results.read", Action::OpenReader),
        ("results.open", Action::OpenResult(false)),
        ("results.folder", Action::OpenResult(true)),
        ("results.close", Action::ShowResults(false)),
    ] {
        let label = format!("[{}]", t(app.lang, key));
        let width =
            (Line::from(label.as_str()).width() as u16).min(buttons.right().saturating_sub(x));
        if width == 0 {
            break;
        }
        let rect = Rect::new(x, buttons.y, width, buttons.height);
        frame.render_widget(
            Paragraph::new(label).style(Style::default().fg(p.accent)),
            rect,
        );
        app.hits.add(rect, action);
        x = x.saturating_add(width + 1);
    }
}

/// Full-screen transcript reader with a single-row control bar, word cursor,
/// active playback highlight, line wrapping, and terminal font-size hint.
pub(crate) fn draw_reader(frame: &mut ratatui::Frame, area: Rect, app: &mut App) {
    let Some(reader) = app.reader.clone() else {
        return;
    };
    let p = *app.palette();
    frame.render_widget(Clear, area);
    app.hits.clear();

    let [top, body, bottom] = Layout::vertical([
        Constraint::Length(1),
        Constraint::Min(3),
        Constraint::Length(1),
    ])
    .areas(area);

    // Single-row top bar: filename, playback indicator, mode badge, clickable actions.
    let status_icon = if reader.playback.playing {
        "▶"
    } else if reader.playback.paused {
        "⏸"
    } else {
        "■"
    };
    let time_ms = if reader.playback.playing || reader.playback.paused {
        reader.playback.position_ms
    } else {
        reader.selected_start_ms().unwrap_or(0)
    };
    let play_label = format!("[{status_icon} {}]", format_time_ms(time_ms));
    let close_label = format!("[{}]", t(app.lang, "reader.close_short"));
    let seg_badge = if !reader.segments.is_empty() && !reader.has_word_timestamps() {
        format!(" · {}", t(app.lang, "reader.by_segments"))
    } else {
        String::new()
    };
    let reserved = Line::from(play_label.as_str()).width()
        + Line::from(close_label.as_str()).width()
        + Line::from(seg_badge.as_str()).width()
        + 5;
    let name_budget = (top.width as usize).saturating_sub(reserved).max(8);
    let title = fit_middle(&short_name(&reader.path), name_budget);

    let mut top_spans = vec![
        Span::styled(format!(" {title}"), p.title()),
        Span::styled(" ", Style::default()),
        Span::styled(
            play_label.clone(),
            Style::default().fg(p.accent).add_modifier(Modifier::BOLD),
        ),
    ];
    if !seg_badge.is_empty() {
        top_spans.push(Span::styled(
            seg_badge.clone(),
            Style::default().fg(p.muted),
        ));
    }
    top_spans.push(Span::raw(" "));
    top_spans.push(Span::styled(
        close_label.clone(),
        Style::default().fg(p.accent),
    ));
    frame.render_widget(Paragraph::new(Line::from(top_spans)), top);

    let play_x = top
        .x
        .saturating_add(1 + Line::from(title.as_str()).width() as u16 + 1);
    let play_w = Line::from(play_label.as_str()).width() as u16;
    if play_x < top.right() && play_w > 0 {
        app.hits.add(
            Rect::new(
                play_x,
                top.y,
                play_w.min(top.right().saturating_sub(play_x)),
                1,
            ),
            Action::ReaderTogglePause,
        );
    }
    let close_x = play_x
        .saturating_add(play_w)
        .saturating_add(Line::from(seg_badge.as_str()).width() as u16)
        .saturating_add(1);
    let close_w = Line::from(close_label.as_str()).width() as u16;
    if close_x < top.right() && close_w > 0 {
        app.hits.add(
            Rect::new(
                close_x,
                top.y,
                close_w.min(top.right().saturating_sub(close_x)),
                1,
            ),
            Action::CloseReader,
        );
    }

    // Body: wrapped transcript lines with cursor and playback highlights.
    let active = if reader.playback.playing || reader.playback.paused {
        reader.active_at(reader.playback.position_ms)
    } else {
        None
    };

    let lines: Vec<Line> = if reader.loading {
        vec![Line::styled(
            t(app.lang, "reader.loading"),
            Style::default().fg(p.muted),
        )]
    } else if !reader.segments.is_empty() {
        let mut out = Vec::new();
        for (seg_idx, seg) in reader.segments.iter().enumerate() {
            let mut spans: Vec<Span> = Vec::new();
            if let Some(speaker) = &seg.speaker {
                spans.push(Span::styled(
                    format!("{speaker}: "),
                    Style::default().fg(p.muted).add_modifier(Modifier::BOLD),
                ));
            }
            let seg_is_cursor = seg_idx == reader.cursor_seg && reader.cursor_word.is_none();
            let seg_is_active = active == Some((seg_idx, None));
            if seg.words.is_empty() {
                let style = if seg_is_cursor {
                    p.emphasis()
                } else if seg_is_active {
                    Style::default()
                        .fg(p.accent)
                        .add_modifier(Modifier::UNDERLINED)
                } else {
                    Style::default()
                };
                spans.push(Span::styled(seg.text.clone(), style));
            } else {
                let mut byte_pos = 0usize;
                for (w_idx, word) in seg.words.iter().enumerate() {
                    if let Some((start_b, end_b)) =
                        utf16_to_byte_span(&seg.text, word.from_utf16, word.to_utf16)
                    {
                        if start_b > byte_pos && start_b <= seg.text.len() {
                            spans.push(Span::raw(seg.text[byte_pos..start_b].to_owned()));
                        }
                        let is_cursor =
                            seg_idx == reader.cursor_seg && reader.cursor_word == Some(w_idx);
                        let is_active = active == Some((seg_idx, Some(w_idx)));
                        let style = if is_cursor {
                            p.emphasis()
                        } else if is_active {
                            Style::default()
                                .fg(p.accent)
                                .add_modifier(Modifier::UNDERLINED | Modifier::BOLD)
                        } else {
                            Style::default()
                        };
                        spans.push(Span::styled(seg.text[start_b..end_b].to_owned(), style));
                        byte_pos = end_b;
                    }
                }
                if byte_pos < seg.text.len() {
                    spans.push(Span::raw(seg.text[byte_pos..].to_owned()));
                }
            }
            out.push(Line::from(spans));
        }
        out
    } else if !reader.plain_fallback.is_empty() {
        reader
            .plain_fallback
            .lines()
            .map(|line| Line::from(line.to_owned()))
            .collect()
    } else {
        vec![Line::styled(
            t(app.lang, "reader.empty"),
            Style::default().fg(p.muted),
        )]
    };

    let content_area = Rect::new(
        body.x.saturating_add(1),
        body.y,
        body.width.saturating_sub(2).max(1),
        body.height,
    );
    let paragraph = Paragraph::new(lines).wrap(Wrap { trim: false });
    let max_scroll = paragraph
        .line_count(content_area.width)
        .saturating_sub(content_area.height as usize)
        .min(u16::MAX as usize) as u16;
    let scroll_offset = {
        let offset = app.scroll.entry(AreaId::Reader).or_default();
        *offset = (*offset).min(max_scroll);
        *offset
    };
    frame.render_widget(paragraph.scroll((scroll_offset, 0)), content_area);
    app.hits.add(body, Action::Scroll(AreaId::Reader, 0));
    // Register clickable segment rows (and word spans on single-line segments) when mouse is active.
    if !reader.loading && !reader.segments.is_empty() {
        let mut row_cursor: usize = 0;
        let width = content_area.width.max(1) as usize;
        for (seg_idx, seg) in reader.segments.iter().enumerate() {
            let prefix_w = seg
                .speaker
                .as_ref()
                .map_or(0, |s| Line::from(format!("{s}: ")).width());
            let full_w = prefix_w + Line::from(seg.text.as_str()).width();
            let seg_lines = full_w.div_ceil(width).max(1);
            if row_cursor >= usize::from(scroll_offset) {
                let screen_y = content_area
                    .y
                    .saturating_add((row_cursor - usize::from(scroll_offset)) as u16);
                if screen_y >= content_area.bottom() {
                    break;
                }
                if seg_lines == 1 && !seg.words.is_empty() {
                    for (w_idx, word) in seg.words.iter().enumerate() {
                        if let Some((sb, eb)) =
                            utf16_to_byte_span(&seg.text, word.from_utf16, word.to_utf16)
                        {
                            let x_off = prefix_w + Line::from(&seg.text[..sb]).width();
                            let w_len = Line::from(&seg.text[sb..eb]).width().max(1);
                            let wx = content_area.x.saturating_add(x_off as u16);
                            if wx < content_area.right() {
                                let clamped_w =
                                    (w_len as u16).min(content_area.right().saturating_sub(wx));
                                app.hits.add(
                                    Rect::new(wx, screen_y, clamped_w, 1),
                                    Action::ReaderSelect {
                                        seg_idx,
                                        word_idx: Some(w_idx),
                                    },
                                );
                            }
                        }
                    }
                } else {
                    app.hits.add(
                        Rect::new(content_area.x, screen_y, content_area.width, 1),
                        Action::ReaderSelect {
                            seg_idx,
                            word_idx: (!seg.words.is_empty()).then_some(0),
                        },
                    );
                }
            }
            row_cursor += seg_lines;
        }
    }

    // Bottom single-row bar: notice (if any) or concise keys + terminal font-size hint.
    let footer_text = if !reader.notice.is_empty() {
        format!(
            " {}",
            fit_middle(&reader.notice, bottom.width.saturating_sub(2) as usize)
        )
    } else {
        format!(
            " {} · {}",
            t(app.lang, "reader.keys_short"),
            t(app.lang, "reader.font_hint")
        )
    };
    frame.render_widget(
        Paragraph::new(footer_text).style(Style::default().fg(p.muted)),
        bottom,
    );
}

/// Full-screen local Live transcription view (`/live`).
pub(crate) fn draw_live(frame: &mut ratatui::Frame, area: Rect, app: &mut App) {
    let p = *app.palette();
    frame.render_widget(Clear, area);
    app.hits.clear();

    let [top, body, bottom] = Layout::vertical([
        Constraint::Length(1),
        Constraint::Min(3),
        Constraint::Length(1),
    ])
    .areas(area);

    let state_label = match app.live.state.as_str() {
        "recording" => t(app.lang, "live.recording"),
        "loading" => t(app.lang, "live.loading"),
        "stopping" => t(app.lang, "live.stopping"),
        "stopped" => t(app.lang, "live.stopped"),
        "failed" => t(app.lang, "live.failed"),
        _ => t(app.lang, "live.starting"),
    };
    let close_key = if app.live_running() {
        t(app.lang, "live.stop_btn")
    } else {
        t(app.lang, "reader.close_short")
    };
    let top_line = Line::from(vec![
        Span::styled(format!(" ● Live · {state_label} "), p.title()),
        Span::styled(format!("[{close_key}]"), Style::default().fg(p.accent)),
    ]);
    frame.render_widget(Paragraph::new(top_line), top);
    app.hits.add(top, Action::CloseLive);

    let mut lines: Vec<Line> = Vec::new();
    for (_, text, speaker) in &app.live.finals {
        if let Some(spk) = speaker {
            lines.push(Line::from(vec![
                Span::styled(
                    format!("{spk}: "),
                    Style::default().fg(p.muted).add_modifier(Modifier::BOLD),
                ),
                Span::raw(text.clone()),
            ]));
        } else {
            lines.push(Line::from(text.clone()));
        }
    }
    if let Some((_, _, draft)) = &app.live.partial {
        if !draft.is_empty() {
            lines.push(Line::styled(
                format!("… {draft}"),
                Style::default().fg(p.accent).add_modifier(Modifier::ITALIC),
            ));
        }
    }
    if lines.is_empty() {
        lines.push(Line::styled(
            if app.live.notice.is_empty() {
                t(app.lang, "live.waiting")
            } else {
                app.live.notice.as_str()
            },
            Style::default().fg(p.muted),
        ));
    }

    let content_area = Rect::new(
        body.x.saturating_add(1),
        body.y,
        body.width.saturating_sub(2).max(1),
        body.height,
    );
    let paragraph = Paragraph::new(lines).wrap(Wrap { trim: false });
    let max_scroll = paragraph
        .line_count(content_area.width)
        .saturating_sub(content_area.height as usize)
        .min(u16::MAX as usize) as u16;
    let offset = app.scroll.entry(AreaId::Live).or_default();
    *offset = (*offset).min(max_scroll);
    frame.render_widget(paragraph.scroll((*offset, 0)), content_area);
    app.hits.add(body, Action::Scroll(AreaId::Live, 0));

    let bottom_text = format!(
        " {} · {}",
        t(app.lang, "live.keys_short"),
        t(app.lang, "reader.font_hint")
    );
    frame.render_widget(
        Paragraph::new(bottom_text).style(Style::default().fg(p.muted)),
        bottom,
    );
}

#[cfg(test)]
mod tests {
    use crate::{
        app::dispatch,
        i18n::Lang,
        ui::{self, Action},
    };

    #[test]
    fn result_picker_renders_and_scrolls_at_supported_sizes_in_both_languages() {
        for (width, height) in [(80, 24), (100, 30), (160, 40)] {
            for lang in [Lang::Ru, Lang::En] {
                for pet in [false, true] {
                    let mut app = crate::test_support::ready_app();
                    app.lang = lang;
                    app.pet.enabled = pet;
                    app.result_files = (0..40)
                        .map(|i| format!("/meetings/папка {i}/запись {i}.txt"))
                        .collect();
                    dispatch(&mut app, Action::ShowResults(true));
                    dispatch(&mut app, Action::SelectResult(39));
                    let mut terminal =
                        ratatui::Terminal::new(ratatui::backend::TestBackend::new(width, height))
                            .unwrap();
                    terminal.draw(|f| ui::draw(f, &mut app)).unwrap();
                    let text = terminal.backend().to_string();
                    assert!(
                        text.contains(if lang == Lang::Ru {
                            "Результаты"
                        } else {
                            "Results"
                        }),
                        "{text}"
                    );
                    assert!(text.contains("/meetings/папка 39/запись 39.txt"), "{text}");
                    assert!(!text.contains("запись 0.txt"), "{text}");
                    assert!(text.contains("Esc"), "{text}");
                    assert!(app
                        .hits
                        .items()
                        .iter()
                        .any(|(_, a)| *a == Action::SelectResult(39)));
                    assert!(!app
                        .hits
                        .items()
                        .iter()
                        .any(|(_, a)| matches!(a, Action::RemoveFile(_) | Action::Tab(_))));
                }
            }
        }
    }
}
