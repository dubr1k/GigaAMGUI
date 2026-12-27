// Неизменённые lib/marked.esm.js и LICENSE из https://registry.npmjs.org/marked/-/marked-18.4.4.tgz.
// Берём только токены. HTML из каталога или браузерного кэша никогда не разбирается как DOM.
import { lexer } from "./marked.esm.js?v=18.4.4";

function httpsLink(href) {
  if (!/^https:\/\/[^/]/i.test(href) || /[\s\\]/.test(href)) return null;
  try {
    const url = new URL(href);
    return url.protocol === "https:" && !url.username && !url.password ? url.href : null;
  } catch (error) {
    if (!(error instanceof TypeError)) throw error;
    return null;
  }
}

function fragment(href) {
  try {
    return decodeURIComponent(href.slice(1)).toLowerCase();
  } catch (error) {
    if (!(error instanceof URIError)) throw error;
    return null;
  }
}

function render(root, source, { browserLinks, copyLink }) {
  const headings = new Map();
  const jumps = [];

  function add(parent, tag) {
    const node = root.ownerDocument.createElement(tag);
    parent.append(node);
    return node;
  }

  function link(parent, href) {
    if (href.startsWith("#")) {
      const button = add(parent, "button");
      button.type = "button";
      jumps.push([button, fragment(href)]);
      return button;
    }
    const url = httpsLink(href);
    if (!url) return parent;
    if (browserLinks) {
      const anchor = add(parent, "a");
      anchor.href = url;
      anchor.target = "_blank";
      anchor.rel = "noopener noreferrer";
      return anchor;
    }
    // В Tauri, как и для лицензий, только копирование — никакой навигации WebView.
    if (!copyLink) return parent;
    const button = add(parent, "button");
    button.type = "button";
    button.title = url;
    button.className = "notes-copy";
    button.addEventListener("click", () => copyLink(url));
    return button;
  }

  function row(group, cells, tag) {
    const tr = add(group, "tr");
    for (const cell of cells) {
      const node = add(tr, tag);
      if (tag === "th") node.scope = "col";
      tokens(node, cell.tokens);
    }
  }

  function tokens(parent, items) {
    for (const token of items) {
      switch (token.type) {
        case "space": case "def": break;
        case "heading": {
          const heading = add(parent, `h${token.depth}`);
          tokens(heading, token.tokens);
          const key = heading.textContent.trim().toLowerCase().replace(/[^\p{L}\p{M}\p{N}\s_-]/gu, "").replace(/\s+/g, "-");
          if (key && !headings.has(key)) headings.set(key, heading);
          break;
        }
        case "list": {
          const list = add(parent, token.ordered ? "ol" : "ul");
          if (token.ordered) list.start = token.start;
          for (const item of token.items) tokens(add(list, "li"), item.tokens);
          break;
        }
        case "table": {
          const wrap = add(parent, "div");
          wrap.className = "notes-table";
          const table = add(wrap, "table");
          row(add(table, "thead"), token.header, "th");
          const body = add(table, "tbody");
          for (const cells of token.rows) row(body, cells, "td");
          break;
        }
        case "paragraph": tokens(add(parent, "p"), token.tokens); break;
        case "blockquote": case "strong": case "em": case "del":
          tokens(add(parent, token.type), token.tokens);
          break;
        case "hr": case "br": add(parent, token.type); break;
        case "code": add(add(parent, "pre"), "code").textContent = token.text; break;
        case "codespan": add(parent, "code").textContent = token.text; break;
        case "link": tokens(link(parent, token.href), token.tokens); break;
        case "text":
          if (token.tokens) tokens(parent, token.tokens);
          else parent.append(token.text);
          break;
        case "html": (token.block ? add(parent, "p") : parent).append(token.text); break;
        default: parent.append(token.text || token.raw); // Включая alt картинок, без загрузки файлов.
      }
    }
  }

  tokens(root, lexer(source));
  // Ссылки могут предшествовать заголовкам. Не используем их как id, селектор или URL страницы.
  for (const [button, key] of jumps) {
    const heading = headings.get(key);
    if (!heading) {
      button.disabled = true;
      continue;
    }
    heading.tabIndex = -1;
    button.addEventListener("click", () => {
      root.scrollTop = heading.offsetTop - 12;
      heading.focus({ preventScroll: true });
    });
  }
}

export function setupReleaseNotes(details, root, options = {}) {
  let previous = "";
  return (notes) => {
    const source = typeof notes === "string" && /\S/.test(notes) ? notes : "";
    details.hidden = !source;
    if (source === previous) return; // Статус загрузки не сбрасывает выделение и прокрутку.
    previous = source;
    root.replaceChildren();
    root.scrollTop = 0;
    if (!source) return;
    try {
      render(root, source, options);
    } catch (error) {
      // Слишком глубокая вложенность не должна блокировать кнопки обновления.
      if (!(error instanceof RangeError)) throw error;
      root.replaceChildren();
    }
    if (!root.childNodes.length) root.textContent = source;
  };
}
