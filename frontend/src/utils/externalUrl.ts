/**
 * Helpers for external links entered in admin forms.
 *
 * The backend accepts only absolute http(s) URLs (up to 1000 characters) for
 * these fields, so values are trimmed and a missing protocol is added before
 * they are sent.
 */

/** Value stored by the footer settings form for a link left without an address. */
export const EMPTY_LINK_PLACEHOLDER = '-';

/**
 * Trims the value and adds a protocol when it is missing:
 * `http://` for localhost addresses, `https://` otherwise.
 * An empty value stays empty.
 */
export function normalizeExternalUrl(value: string): string {
  const trimmed = value.trim();
  if (!trimmed || /^https?:\/\//i.test(trimmed)) {
    return trimmed;
  }
  if (trimmed.startsWith('localhost') || trimmed.startsWith('127.0.0.1')) {
    return `http://${trimmed}`;
  }
  return `https://${trimmed}`;
}

/** Value sent for a footer link setting: the normalized URL, or the placeholder when empty. */
export function toFooterLinkValue(value: string): string {
  const trimmed = value.trim();
  if (!trimmed || trimmed === EMPTY_LINK_PLACEHOLDER) {
    return EMPTY_LINK_PLACEHOLDER;
  }
  return normalizeExternalUrl(trimmed);
}
