// @vitest-environment jsdom
import assert from 'node:assert/strict';
import { test } from 'vitest';
import { renderNoticeContent } from './noticeContent';

// Parse the rendered HTML like the browser would and inspect the resulting DOM.
const parse = (html: string): HTMLElement => {
  const el = document.createElement('div');
  el.innerHTML = html;
  return el;
};
const allAttrs = (root: Element): string[] =>
  [...root.querySelectorAll('*')].flatMap((n) => [...n.attributes].map((a) => `${n.tagName.toLowerCase()}[${a.name}]`));

const check = (name: string, input: string, fn: (out: string, root: HTMLElement) => void) => {
  test(name, () => {
    const out = renderNoticeContent(input);
    fn(out, parse(out));
  });
};

check('normal image (relative upload)', '![photo.webp](/uploads/notices/content/a.webp)', (out, root) => {
  const img = root.querySelector('img');
  assert.equal(img.getAttribute('src'), '/uploads/notices/content/a.webp');
  assert.equal(img.getAttribute('alt'), 'photo.webp');
  assert.match(img.getAttribute('class'), /max-h-\[800px\]/);
});

check('normal image (absolute https)', '![a b.png](https://api.example.org/uploads/x.webp)', (out, root) => {
  assert.equal(root.querySelector('img').getAttribute('src'), 'https://api.example.org/uploads/x.webp');
});

check('normal link with query string', '[site](https://example.org/?a=1&b=2)', (out, root) => {
  const a = root.querySelector('a');
  assert.equal(a.getAttribute('href'), 'https://example.org/?a=1&b=2');
  assert.equal(a.getAttribute('target'), '_blank');
  assert.equal(a.getAttribute('rel'), 'noopener noreferrer');
  assert.equal(a.textContent, 'site');
});

check('mailto link', '[mail](mailto:info@example.org)', (out, root) => {
  assert.equal(root.querySelector('a').getAttribute('href'), 'mailto:info@example.org');
});

check('newlines', 'line1\nline2\r\nline3\n\n![i](/uploads/i.webp)\n', (out, root) => {
  assert.equal(root.querySelectorAll('br').length, 5);
  assert.ok(out.startsWith('line1<br>line2<br>line3<br><br><img'));
});

check('plain text unchanged', '관람 시간: 10:00 ~ 18:00 (월요일 휴관)', (out) => {
  assert.equal(out, '관람 시간: 10:00 ~ 18:00 (월요일 휴관)');
});

check('raw tag with event attribute', 'hi <img src=x onerror="alert(1)"> <div onclick="x()">t</div><script>alert(2)</script>', (out, root) => {
  assert.ok(!/onerror|onclick|script|alert\(2\)/i.test(out));
  assert.equal(root.querySelector('div'), null);
  assert.deepEqual(allAttrs(root).filter((a) => !/^img\[(src|alt|class)\]$/.test(a)), []);
});

check('raw svg/iframe/style', '<svg onload=alert(1)><a href="javascript:alert(1)">x</a></svg><iframe src="https://e.org"></iframe><style>body{}</style>', (out, root) => {
  assert.equal(root.querySelector('svg,iframe,style'), null);
  assert.ok(!/javascript:/i.test(out));
});

check('markdown link with script scheme', '[click](javascript:alert(1))', (out, root) => {
  assert.equal(root.querySelector('a'), null);
  assert.ok(!/javascript:/i.test(out));
});

check('markdown link with mixed-case/encoded scheme', '[a](JaVaScRiPt:alert(1)) [b](javascript&colon;alert(1)) [c](data:text/html,<b>x</b>) [d](vbscript:x)', (out, root) => {
  for (const a of root.querySelectorAll('a')) {
    const href = a.getAttribute('href');
    assert.ok(!/^(javascript|data|vbscript):/i.test(new dom.window.URL(href, 'https://site.test/').href.replace(/^https:\/\/site\.test\//, '')), href);
  }
  assert.ok(!/href="(javascript|data|vbscript):/i.test(out));
});

check('markdown image with script/data scheme', '![x](javascript:alert(1)) ![y](data:image/svg+xml,abc)', (out, root) => {
  assert.equal(root.querySelector('img'), null);
});

check('quote in image URL', '![a](/uploads/a.webp"onerror="alert(1))', (out, root) => {
  assert.ok(!/onerror=/i.test(out.replace(/&quot;/g, '')) || root.querySelector('[onerror]') === null);
  assert.equal(root.querySelector('[onerror]'), null);
  assert.deepEqual(allAttrs(root).filter((a) => !/^img\[(src|alt|class)\]$/.test(a)), []);
});

check('quote in link URL', `[a](https://e.org/" onmouseover="alert(1)) [b](https://e.org/'onfocus='x)`, (out, root) => {
  assert.equal(root.querySelector('[onmouseover],[onfocus]'), null);
  assert.deepEqual(allAttrs(root).filter((a) => !/^a\[(href|target|rel|class)\]$/.test(a)), []);
});

check('quote/markup in image alt', '![a" onerror="alert(1)<b>](/uploads/a.webp)', (out, root) => {
  const img = root.querySelector('img');
  assert.equal(img.getAttribute('alt'), 'a" onerror="alert(1)<b>');
  assert.equal(root.querySelector('[onerror]'), null);
});

check('raw anchor gets forced target/rel and filtered href', '<a href="https://e.org" target="_self" rel="opener" style="position:fixed">x</a><a href="javascript:alert(1)">y</a>', (out, root) => {
  const [a1, a2] = root.querySelectorAll('a');
  assert.equal(a2, undefined); // link without usable href is reduced to its text
  assert.ok(out.endsWith('</a>y'));
  assert.equal(a1.getAttribute('target'), '_blank');
  assert.equal(a1.getAttribute('rel'), 'noopener noreferrer');
  assert.equal(a1.getAttribute('style'), null);
});

check('empty link text left as literal', '[](https://e.org)', (out) => {
  assert.equal(out, '[](https://e.org)');
});

// --- review follow-up scenarios ---
check('raw img with data: src is removed', 'a<img src="data:image/svg+xml;base64,PHN2Zz4=" alt="d">b<img src="mailto:x@e.org">c', (out, root) => {
  assert.equal(root.querySelector('img'), null);
  assert.equal(out, 'abc');
});

check('tag-mismatched attributes dropped', '<br alt="x" href="/a" src="/b"><a src="/x" alt="y" href="/ok">t</a><img href="/h" src="/uploads/i.webp" alt="i">', (out, root) => {
  assert.deepEqual([...root.querySelector('br').attributes].map((a) => a.name), []);
  const a = root.querySelector('a');
  assert.equal(a.getAttribute('src'), null); assert.equal(a.getAttribute('alt'), null);
  assert.equal(a.getAttribute('href'), '/ok');
  const img = root.querySelector('img');
  assert.equal(img.getAttribute('href'), null);
  assert.equal(img.getAttribute('src'), '/uploads/i.webp');
});

check('raw a without usable href becomes text', 'x<a href="vbscript:x">t</a>y<a>z</a>', (out, root) => {
  assert.equal(root.querySelector('a'), null);
  assert.equal(out, 'xtyz');
});

check('image wrapped in link', '[![포스터](/uploads/poster.webp)](/notice/2)', (out, root) => {
  const a = root.querySelector('a');
  assert.equal(a.getAttribute('href'), '/notice/2');
  assert.equal(a.getAttribute('target'), '_blank');
  const img = a.querySelector('img');
  assert.equal(img.getAttribute('src'), '/uploads/poster.webp');
  assert.equal(img.getAttribute('alt'), '포스터');
  assert.equal(root.childNodes.length, 1);
});

check('brackets in image URL/alt are not re-matched by the link pass', '![t (1) [x](/uploads/a[b](c) end) ![[y](javascript:alert(1))](/uploads/q.webp)', (out, root) => {
  // main produced <img src="/uploads/a<a href=...>..."> here because the link pass matched inside the attribute.
  const imgs = root.querySelectorAll('img');
  assert.equal(imgs.length, 1);
  assert.equal(imgs[0].getAttribute('src'), '/uploads/a[b](c');
  assert.equal(imgs[0].getAttribute('alt'), 't (1) [x');
  assert.equal(root.querySelector('a'), null);
  assert.ok(!/javascript/.test(out.replace(/>[^<]*</g, '><')) || !/href|src="javascript/.test(out));
  assert.ok(!/href=/.test(out));
});

check('image in link with unsafe link URL keeps image only', '[![p](/uploads/p.webp)](javascript:alert(1))', (out, root) => {
  assert.equal(root.querySelector('a'), null);
  assert.equal(root.querySelector('img').getAttribute('src'), '/uploads/p.webp');
});

check('character references in URL decoded once', '[행사](/events?year=2026&amp;month=12) ![i](/uploads/i.webp?a=1&amp;b=2)', (out, root) => {
  assert.equal(root.querySelector('a').getAttribute('href'), '/events?year=2026&month=12');
  assert.equal(root.querySelector('img').getAttribute('src'), '/uploads/i.webp?a=1&b=2');
  assert.ok(!/amp;amp;/.test(out));
});

check('decoded scheme is still checked', '[a](javascript&colon;alert(1)) [b](&#106;avascript:alert(1)) [c](&#x6A;&#x61;vascript&#58;x) ![d](data&colon;image/png,x) [e](java&Tab;script:x)', (out, root) => {
  assert.equal(root.querySelector('a,img'), null);
  assert.ok(!/href|src/.test(out));
});

check('markup in URL is not interpreted while decoding', '![x](</textarea><img src=q onerror=alert`1`>&amp;)', (out, root) => {
  assert.equal(root.querySelector('[onerror]'), null);
  assert.equal(root.querySelector('img'), null);
});

check('character reference in alt decoded once', '![A &amp; B](/uploads/i.webp)', (out, root) => {
  assert.equal(root.querySelector('img').getAttribute('alt'), 'A & B');
});

check('legacy references without semicolon stay literal in URLs (attribute rules)', '[q](https://e.org/s?a=1&copy=2&not=3&lt=4) ![i](/uploads/i.webp?x=1&reg=2&amp=3)', (out, root) => {
  assert.equal(root.querySelector('a').getAttribute('href'), 'https://e.org/s?a=1&copy=2&not=3&lt=4');
  assert.equal(root.querySelector('img').getAttribute('src'), '/uploads/i.webp?x=1&reg=2&amp=3');
});

check('quote produced by a reference is still rejected', '[a](https://e.org/&quot;onmouseover=x) ![b](/uploads/&#34;x)', (out, root) => {
  assert.equal(root.querySelector('a,img'), null);
  assert.equal(root.querySelector('[onmouseover]'), null);
});
