import assert from 'node:assert/strict';
import { test } from 'vitest';
import { EMPTY_LINK_PLACEHOLDER, normalizeExternalUrl, toFooterLinkValue } from './externalUrl';

test('keeps http and https URLs and trims surrounding spaces', () => {
  assert.equal(normalizeExternalUrl('https://example.com/a?b=1'), 'https://example.com/a?b=1');
  assert.equal(normalizeExternalUrl('  http://example.com  '), 'http://example.com');
  assert.equal(normalizeExternalUrl('HTTPS://example.com'), 'HTTPS://example.com');
});

test('adds a protocol when it is missing', () => {
  assert.equal(normalizeExternalUrl('example.com/contest'), 'https://example.com/contest');
  assert.equal(normalizeExternalUrl('localhost:5173/x'), 'http://localhost:5173/x');
  assert.equal(normalizeExternalUrl('127.0.0.1:8080'), 'http://127.0.0.1:8080');
});

test('leaves an empty value empty', () => {
  assert.equal(normalizeExternalUrl('   '), '');
});

test('footer link values use the placeholder for empty input', () => {
  assert.equal(toFooterLinkValue(''), EMPTY_LINK_PLACEHOLDER);
  assert.equal(toFooterLinkValue('  '), EMPTY_LINK_PLACEHOLDER);
  assert.equal(toFooterLinkValue('-'), EMPTY_LINK_PLACEHOLDER);
  assert.equal(toFooterLinkValue('instagram.com/museum'), 'https://instagram.com/museum');
  assert.equal(toFooterLinkValue(' https://youtube.com/@museum '), 'https://youtube.com/@museum');
});
