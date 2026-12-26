import DOMPurify, { type DOMPurify as DOMPurifyInstance } from 'dompurify';

/**
 * Notice body rendering.
 *
 * Notice content is stored as plain text with a small Markdown subset:
 *   - `![alt](url)` -> image
 *   - `[text](url)` -> link (opens in a new tab)
 *   - newline       -> line break
 *
 * The converted markup is always passed through an HTML allowlist before it is
 * handed to `dangerouslySetInnerHTML`. Only `<a href>`, `<img src alt>` and
 * `<br>` survive; every other tag is unwrapped to its text and every other
 * attribute is dropped. Presentation attributes (class, target, rel) are added
 * by this module after sanitizing, never taken from the stored content.
 */

const ALLOWED_TAGS = ['a', 'img', 'br'];
const ALLOWED_ATTR = ['href', 'src', 'alt'];

// http(s), mailto, or a scheme-less (relative) reference.
// Same shape as DOMPurify's default pattern, with the scheme list narrowed.
const ALLOWED_URI_REGEXP = /^(?:(?:https?|mailto):|[^a-z]|[a-z+.-]+(?:[^a-z+.\-:]|$))/i;

const LINK_CLASS = 'text-[#C84630] hover:underline';
const IMAGE_CLASS = 'max-w-full h-auto max-h-[800px] object-contain rounded-lg my-4';

const MARKDOWN_LINK_OR_IMAGE = /(!?)\[([^\]]*)\]\(([^)]+)\)/g;
const URL_SCHEME = /^([a-z][a-z0-9+.-]*):/i;
// Whitespace, control characters, quotes, angle brackets, backticks and backslashes
// never appear in the URLs the editor produces.
const DISALLOWED_URL_CHARS = /[\s\u0000-\u001f\u007f"'<>`\\]/;

type UrlKind = 'link' | 'image';

export function isAllowedContentUrl(url: string, kind: UrlKind): boolean {
  if (!url || DISALLOWED_URL_CHARS.test(url)) return false;
  const scheme = URL_SCHEME.exec(url)?.[1]?.toLowerCase();
  if (!scheme) return true; // relative path, e.g. /uploads/...
  if (scheme === 'http' || scheme === 'https') return true;
  return kind === 'link' && scheme === 'mailto';
}

export function escapeHtmlAttribute(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

/** Converts the stored Markdown subset to (unsanitized) HTML. */
export function convertNoticeMarkdown(text: string): string {
  const html = text.replace(
    MARKDOWN_LINK_OR_IMAGE,
    (match, bang: string, label: string, rawUrl: string) => {
      const isImage = bang === '!';
      // `[](url)` was never treated as a link; keep it as literal text.
      if (!isImage && label.length === 0) return match;

      const url = rawUrl.trim();
      if (isImage) {
        if (!isAllowedContentUrl(url, 'image')) return escapeHtmlAttribute(label);
        return `<img src="${escapeHtmlAttribute(url)}" alt="${escapeHtmlAttribute(label)}" />`;
      }
      if (!isAllowedContentUrl(url, 'link')) return label;
      return `<a href="${escapeHtmlAttribute(url)}">${label}</a>`;
    }
  );
  return html.replace(/\r?\n/g, '<br />');
}

let purifier: DOMPurifyInstance | null = null;

function getPurifier(): DOMPurifyInstance {
  if (purifier) return purifier;
  // Dedicated instance so these hooks do not affect other DOMPurify users.
  const instance = DOMPurify(window);
  instance.addHook('afterSanitizeAttributes', (node) => {
    if (node.nodeName === 'A') {
      node.setAttribute('target', '_blank');
      node.setAttribute('rel', 'noopener noreferrer');
      node.setAttribute('class', LINK_CLASS);
    } else if (node.nodeName === 'IMG') {
      node.setAttribute('class', IMAGE_CLASS);
    }
  });
  purifier = instance;
  return instance;
}

/** Restricts arbitrary HTML to the notice body allowlist. */
export function sanitizeNoticeHtml(html: string): string {
  return getPurifier().sanitize(html, {
    ALLOWED_TAGS,
    ALLOWED_ATTR,
    ALLOWED_URI_REGEXP,
    ALLOW_DATA_ATTR: false,
    ALLOW_ARIA_ATTR: false,
  });
}

/** Converts stored notice content to HTML that is safe to inject. */
export function renderNoticeContent(text: string): string {
  return sanitizeNoticeHtml(convertNoticeMarkdown(text ?? ''));
}
