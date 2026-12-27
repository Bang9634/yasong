import DOMPurify, { type DOMPurify as DOMPurifyInstance } from 'dompurify';

/**
 * Notice body rendering.
 *
 * Notice content is stored as plain text with a small Markdown subset:
 *   - `![alt](url)`             -> image
 *   - `[text](url)`             -> link (opens in a new tab)
 *   - `[![alt](img)](url)`      -> image wrapped in a link
 *   - newline                   -> line break
 *
 * The converted markup is always passed through an HTML allowlist before it is
 * handed to `dangerouslySetInnerHTML`. Only `<a href>`, `<img src alt>` and
 * `<br>` survive; every other tag is unwrapped to its text and every other
 * attribute is dropped. `href`/`src` values must pass `isAllowedContentUrl`,
 * whether they came from Markdown or from HTML typed into the content.
 * Presentation attributes (class, target, rel) are added by this module after
 * sanitizing, never taken from the stored content.
 */

const ALLOWED_TAGS = ['a', 'img', 'br'];
const ALLOWED_ATTR = ['href', 'src', 'alt'];
const ALLOWED_ATTR_BY_TAG: Record<string, readonly string[]> = {
  a: ['href'],
  img: ['src', 'alt'],
  br: [],
};

// http(s), mailto, or a scheme-less (relative) reference.
// Same shape as DOMPurify's default pattern, with the scheme list narrowed.
const ALLOWED_URI_REGEXP = /^(?:(?:https?|mailto):|[^a-z]|[a-z+.-]+(?:[^a-z+.\-:]|$))/i;

const LINK_CLASS = 'text-[#C84630] hover:underline';
const IMAGE_CLASS = 'max-w-full h-auto max-h-[800px] object-contain rounded-lg my-4';

const MARKDOWN_IMAGE = /!\[([^\]]*)\]\(([^)]+)\)/g;
const MARKDOWN_LINK = /\[([^\]]+)\]\(([^)]+)\)/g;
// Placeholder for already-converted images. It contains none of the Markdown
// delimiters, so the link pass cannot match inside an image's alt or URL.
const PLACEHOLDER_MARK = '\u0000';
const PLACEHOLDER = /\u0000(\d+)\u0000/g;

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

/**
 * Decodes HTML character references once (e.g. `&amp;` -> `&`) the way a browser
 * reads a double-quoted attribute value, matching how these values were read when
 * they were inserted into attributes as-is. Attribute rules matter for URLs: a
 * legacy reference without `;` followed by `=` or an alphanumeric (as in
 * `?a=1&copy=2`) stays literal. The DOMParser document is inert (no scripts,
 * no resource loading); `"` is escaped so the value cannot leave the attribute.
 */
export function decodeCharacterReferences(value: string): string {
  if (!value.includes('&')) return value;
  const doc = new window.DOMParser().parseFromString(
    `<!doctype html><body><span title="${value.replace(/"/g, '&quot;')}"></span>`,
    'text/html'
  );
  return doc.querySelector('span')?.getAttribute('title') ?? '';
}

/** Converts the stored Markdown subset to (unsanitized) HTML. */
export function convertNoticeMarkdown(text: string): string {
  const fragments: string[] = [];
  const hold = (html: string) => `${PLACEHOLDER_MARK}${fragments.push(html) - 1}${PLACEHOLDER_MARK}`;

  // NUL is never meaningful content; removing it keeps placeholders unambiguous.
  let html = text.replace(/\u0000/g, '');

  // 1) Images first, so an image can be the label of a link.
  html = html.replace(MARKDOWN_IMAGE, (_match, rawAlt: string, rawUrl: string) => {
    const alt = escapeHtmlAttribute(decodeCharacterReferences(rawAlt));
    const url = decodeCharacterReferences(rawUrl.trim());
    if (!isAllowedContentUrl(url, 'image')) return hold(alt);
    return hold(`<img src="${escapeHtmlAttribute(url)}" alt="${alt}" />`);
  });

  // 2) Links. The label may contain image placeholders.
  html = html.replace(MARKDOWN_LINK, (_match, label: string, rawUrl: string) => {
    const url = decodeCharacterReferences(rawUrl.trim());
    if (!isAllowedContentUrl(url, 'link')) return label;
    return `<a href="${escapeHtmlAttribute(url)}">${label}</a>`;
  });

  // 3) Restore images, then line breaks.
  html = html.replace(PLACEHOLDER, (_match, index: string) => fragments[Number(index)] ?? '');
  return html.replace(/\r?\n/g, '<br />');
}

let purifier: DOMPurifyInstance | null = null;

function getPurifier(): DOMPurifyInstance {
  if (purifier) return purifier;
  // Dedicated instance so these hooks do not affect other DOMPurify users.
  const instance = DOMPurify(window);

  // Per-tag attribute allowlist and URL check, applied to every element
  // regardless of whether it came from Markdown or from raw HTML.
  // (DOMPurify keeps data: URIs on <img> by default; this check rejects them.)
  instance.addHook('uponSanitizeAttribute', (node, event) => {
    const tag = node.nodeName.toLowerCase();
    const allowed = ALLOWED_ATTR_BY_TAG[tag] ?? [];
    if (!allowed.includes(event.attrName)) {
      event.keepAttr = false;
      return;
    }
    if (event.attrName === 'href' || event.attrName === 'src') {
      const kind: UrlKind = event.attrName === 'src' ? 'image' : 'link';
      if (!isAllowedContentUrl(event.attrValue, kind)) event.keepAttr = false;
    }
  });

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
  const fragment = getPurifier().sanitize(html, {
    ALLOWED_TAGS,
    ALLOWED_ATTR,
    ALLOWED_URI_REGEXP,
    ALLOW_DATA_ATTR: false,
    ALLOW_ARIA_ATTR: false,
    RETURN_DOM_FRAGMENT: true,
  });

  // Images without a usable src are dropped; links without a usable href
  // are replaced by their content.
  fragment.querySelectorAll('img:not([src])').forEach((img) => img.remove());
  fragment.querySelectorAll('a:not([href])').forEach((a) => a.replaceWith(...Array.from(a.childNodes)));

  // Serialize inside DOMPurify's inert document rather than the live one.
  const container = (fragment.ownerDocument ?? window.document).createElement('div');
  container.appendChild(fragment);
  return container.innerHTML;
}

/** Converts stored notice content to HTML that is safe to inject. */
export function renderNoticeContent(text: string): string {
  return sanitizeNoticeHtml(convertNoticeMarkdown(text ?? ''));
}
