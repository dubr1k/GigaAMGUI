//! Разбираем Markdown один раз при ручной проверке, без HTML-рендера и OSC-ссылок.
use crate::{i18n::Lang, theme::Palette, worker_session::sanitize};
use pulldown_cmark::{Event, HeadingLevel, LinkType, Options, Parser, Tag, TagEnd};
use ratatui::{
    style::{Color, Modifier, Style},
    text::{Line, Span},
    widgets::{Block, Borders, Padding, Paragraph, Wrap},
};

pub(crate) struct Notes {
    pub(crate) palette: Palette,
    pub(crate) rows: Vec<Paragraph<'static>>,
    pub(crate) starts: Vec<u16>,
    pub(crate) page: i32,
    headings: Vec<(Lang, usize)>,
    width: u16,
}

impl Notes {
    pub(crate) fn new(source: &str, p: &Palette) -> Self {
        // У некоторых тем задан фон, но текст наследует цвет терминала.
        // На тёмном терминале это даёт белое на белом в светлой теме и наоборот.
        let mut p = *p;
        if let (Color::Reset, Color::Rgb(r, g, b)) = (p.text, p.status_bg) {
            let luma = 3 * u16::from(r) + 6 * u16::from(g) + u16::from(b);
            p.text = if luma > 1280 {
                Color::Black
            } else {
                Color::White
            };
        }
        // ESC и его параметры могут попасть в разные токены Markdown.
        let stripped;
        let escapes = ['\x1b', '\u{90}', '\u{9b}', '\u{9d}', '\u{9e}', '\u{9f}'];
        let source = if source.contains(escapes) {
            stripped = source.lines().map(sanitize).collect::<Vec<_>>().join("\n");
            &stripped
        } else {
            source
        };
        let mut rows = Vec::new();
        let mut line = Line::default();
        let mut headings = Vec::new();
        let mut lists = Vec::new();
        let mut styles = Vec::new();
        let mut style = Style::new().fg(p.text);
        let mut url = None;
        let mut column = 0;
        let mut table_head = false;
        let accent = Style::new().fg(p.accent).add_modifier(Modifier::BOLD);
        let code = Style::new().fg(p.text).bg(p.selected_bg);
        let options = Options::ENABLE_TABLES | Options::ENABLE_STRIKETHROUGH;
        for event in Parser::new_ext(source, options) {
            match event {
                Event::Start(tag) => {
                    styles.push(style);
                    match tag {
                        Tag::Heading { level, .. } => {
                            style = match level {
                                HeadingLevel::H1 => accent.add_modifier(Modifier::UNDERLINED),
                                HeadingLevel::H2 => accent,
                                _ => p.title(),
                            };
                        }
                        Tag::Strong => style = style.add_modifier(Modifier::BOLD),
                        Tag::Emphasis => style = style.add_modifier(Modifier::ITALIC),
                        Tag::Strikethrough => style = style.add_modifier(Modifier::CROSSED_OUT),
                        Tag::CodeBlock(_) => style = code,
                        Tag::BlockQuote(_) => {
                            line.push_span(Span::styled("│ ", accent));
                            style = style.add_modifier(Modifier::ITALIC);
                        }
                        Tag::List(start) => {
                            finish(&mut rows, &mut line);
                            lists.push(start);
                        }
                        Tag::Item => {
                            let mark = match lists.last_mut() {
                                Some(Some(n)) => {
                                    let mark = format!("{n}. ");
                                    *n += 1;
                                    mark
                                }
                                _ => "• ".into(),
                            };
                            line.push_span(Span::styled(mark, accent));
                        }
                        Tag::TableHead => {
                            table_head = true;
                            column = 0;
                            style = accent;
                        }
                        Tag::TableRow => column = 0,
                        Tag::TableCell => {
                            if table_head {
                                if column > 0 {
                                    line.push_span(Span::styled("  │  ", accent));
                                }
                            } else if column == 0 {
                                style = p.title();
                            }
                            column += 1;
                        }
                        Tag::Link {
                            dest_url,
                            link_type,
                            ..
                        } if dest_url.starts_with("https://") => {
                            style = style.add_modifier(Modifier::UNDERLINED);
                            if link_type != LinkType::Autolink {
                                url = Some(dest_url);
                            }
                        }
                        _ => {}
                    }
                }
                Event::End(tag) => {
                    style = styles.pop().unwrap_or_default();
                    if let TagEnd::Heading(_) = tag {
                        let lang = match line.to_string().trim().to_lowercase().as_str() {
                            "русский" => Some(Lang::Ru),
                            "english" => Some(Lang::En),
                            _ => None,
                        };
                        if let Some(lang) = lang {
                            headings.push((lang, rows.len()));
                        }
                    }
                    match tag {
                        TagEnd::Link => {
                            if let Some(url) = url.take() {
                                line.push_span(Span::styled(
                                    format!(" ({})", clean(&url)),
                                    Style::new().fg(p.accent),
                                ));
                            }
                        }
                        TagEnd::TableCell if !table_head && column > 1 => {
                            let stripe = Block::default()
                                .borders(Borders::LEFT)
                                .border_style(Style::new().fg(p.accent))
                                .padding(Padding::left(1));
                            rows.push(paragraph(std::mem::take(&mut line)).block(stripe));
                        }
                        TagEnd::Item | TagEnd::TableCell if !table_head => {
                            finish(&mut rows, &mut line)
                        }
                        TagEnd::List(_) => {
                            lists.pop();
                            if lists.is_empty() {
                                rows.push(paragraph(Line::default()));
                            }
                        }
                        TagEnd::Paragraph
                        | TagEnd::Heading(_)
                        | TagEnd::CodeBlock
                        | TagEnd::HtmlBlock
                        | TagEnd::TableRow
                        | TagEnd::TableHead => {
                            table_head = false;
                            finish(&mut rows, &mut line);
                            rows.push(paragraph(Line::default()));
                        }
                        _ => {}
                    }
                }
                Event::Text(text) | Event::Html(text) | Event::InlineHtml(text) => {
                    for part in text.split_inclusive('\n') {
                        line.push_span(Span::styled(clean(part), style));
                        if part.ends_with('\n') {
                            rows.push(paragraph(std::mem::take(&mut line)));
                        }
                    }
                }
                Event::Code(text) => line.push_span(Span::styled(clean(&text), code)),
                Event::SoftBreak => line.push_span(" "),
                Event::HardBreak => finish(&mut rows, &mut line),
                Event::Rule => rows.push(paragraph(Line::styled("──────────", accent))),
                _ => {}
            }
        }
        finish(&mut rows, &mut line);
        Self {
            palette: p,
            rows,
            starts: Vec::new(),
            page: 1,
            headings,
            width: 0,
        }
    }

    /// Начала строк и переходы по языкам зависят от ширины после переноса.
    pub(crate) fn reflow(&mut self, width: u16, height: u16, offset: &mut u16) {
        self.page = (i32::from(height) - 1).max(1);
        if self.width != width {
            let top = self.starts.partition_point(|start| *start <= *offset);
            let within = top.checked_sub(1).map(|i| *offset - self.starts[i]);
            self.width = width;
            self.starts.clear();
            self.starts.push(0);
            let mut end = 0u16;
            for row in &self.rows {
                end = end.saturating_add(row.line_count(width) as u16);
                self.starts.push(end);
            }
            if let Some(skip) = within.filter(|_| top <= self.rows.len()) {
                *offset = (self.starts[top - 1] + skip).min(self.starts[top].saturating_sub(1));
            }
        }
        let total = self.starts.last().copied().unwrap_or_default();
        *offset = (*offset).min(total.saturating_sub(height));
    }

    pub(crate) fn offset(&self, lang: Lang) -> Option<u16> {
        let (_, i) = self
            .headings
            .iter()
            .find(|(language, _)| *language == lang)?;
        self.starts.get(*i).copied()
    }
}

fn clean(text: &str) -> String {
    let mut result = sanitize(text);
    result.retain(|c| !matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'));
    result
}

fn paragraph(line: Line<'static>) -> Paragraph<'static> {
    Paragraph::new(line).wrap(Wrap { trim: false })
}

fn finish(rows: &mut Vec<Paragraph<'static>>, line: &mut Line<'static>) {
    if !line.spans.is_empty() {
        rows.push(paragraph(std::mem::take(line)));
    }
}
