import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, join, sep } from 'node:path';
import { JSDOM } from 'jsdom';

// Resolve links under a project prefix, just as on GitHub Pages.
const root = new URL('https://example.org/project/');
const references = [
  ['a[href], a[download], use[href], link[rel~="stylesheet"], link[rel~="alternate"]', 'href'],
  ['script[src], img[src]', 'src'],
  ['img[data-dark]', 'data-dark'],
];

function localPath(url) {
  const path = decodeURIComponent(url.pathname.slice(root.pathname.length));
  return path === '' || path.endsWith('/') ? path + 'index.html' : path;
}

function footerContent(page) {
  const footers = page.querySelectorAll('body > footer');
  assert.equal(footers.length, 1, `${page.URL}: expected one footer`);
  const [footer] = footers;
  const logo = footer.querySelector('.footer-brand a img');
  assert(footer.matches('.site-footer') && logo, `${page.URL}: missing site footer`);
  const links = Array.from(footer.querySelectorAll('a'));
  for (const link of links) assert(link.textContent.trim() || link.getAttribute('aria-label'), `${page.URL}: empty footer link`);
  // Only "Back to top" stays on the current page. Resolve the rest under the project prefix.
  assert.equal(links.pop()?.getAttribute('href'), '#top', `${page.URL}: back to top`);
  const targets = links.map(link => {
    const url = new URL(link.href);
    if (url.href.startsWith(root.href)) url.pathname = root.pathname + localPath(url);
    return [link.textContent, url.href];
  });
  return { text: footer.textContent, logo: logo.src, targets };
}

function checkHome(page, docs, otherHome) {
  const file = localPath(new URL(page.URL));
  const english = file === 'en/index.html';
  assert.equal(page.documentElement.lang, english ? 'en-US' : 'zh-CN', file);
  assert(!page.documentElement.outerHTML.includes('{{'), `${file}: unresolved template field`);
  for (const control of ['.locale', 'button.theme']) {
    assert.equal(page.querySelectorAll(control).length, 1, `${file}: ${control}`);
    assert(page.querySelector('.site-header .nav-end ' + control), `${file}: misplaced ${control}`);
  }
  for (const selector of ['a.locale', 'link[rel="alternate"]']) {
    const link = page.querySelector(selector);
    assert.equal(link?.hreflang, otherHome.documentElement.lang, `${file}: ${selector}`);
    assert.equal(localPath(new URL(link.href)), localPath(new URL(otherHome.URL)), `${file}: ${selector}`);
  }
  const links = Array.from(page.querySelectorAll('a[href]')).filter(a => a.href.startsWith(root.href + 'docs/'));
  assert(links.length, `${file}: missing docs link`);
  for (const link of links) assert.equal(link.href, new URL(docs, root).href, `${file}: ${link.href}`);

  if (english) {
    const html = page.documentElement.cloneNode(true);
    html.querySelectorAll('style, script, .locale').forEach(el => el.remove());
    const check = value => {
      const leftover = value.match(/.{0,20}\p{Script=Han}.{0,20}/u);
      assert(!leftover, `${file}: untranslated text "${leftover?.[0]}"`);
    };
    check(html.textContent);
    for (const el of html.querySelectorAll('*')) {
      for (const attr of el.attributes) {
        if (/^(?:title|alt|placeholder|content|value|aria-.+|data-.+)$/.test(attr.name)) check(attr.value);
      }
    }
  }
  const star = page.querySelector('[data-star-updated]');
  assert(star && /^\d+$/.test(star.dataset.starUpdated), `${file}: missing star snapshot`);
  const commands = Array.from(page.querySelectorAll('[data-copy-target]'), button => {
    const id = button.dataset.copyTarget;
    const code = page.getElementById(id)?.cloneNode(true);
    assert(code, `${file}: missing copy target #${id}`);
    // Only the natural-language argument to a Qoder skill is translated.
    const args = code.querySelectorAll('.command-argument');
    for (const arg of args) {
      assert(arg.textContent.trim(), `${file}: empty argument in #${id}`);
      arg.remove();
    }
    assert(code.textContent.trim(), `${file}: empty command #${id}`);
    return [id, code.textContent.trim(), args.length];
  });
  const videos = Array.from(page.querySelectorAll('#video-open, #video-library a[href]'), a => a.href);
  assert(commands.length && videos.length, `${file}: missing copy commands or videos`);
  const sections = Array.from(page.querySelectorAll('section[id]'), el => el.id);
  return { sections, videos, commands, docsLinks: links.length, stars: [star.dataset.starUpdated, star.textContent] };
}

export function checkPages(siteDir, aliases, release) {
  const files = readdirSync(join(siteDir, 'docs'), { recursive: true })
    .filter(name => name.endsWith('.html')).map(name => 'docs/' + name.replaceAll(sep, '/')).sort();
  const pages = new Map(['index.html', 'en/index.html', ...files].map(file => {
    const html = readFileSync(join(siteDir, file), 'utf8');
    return [file, new JSDOM(html, { url: new URL(file, root).href }).window.document];
  }));

  // Redirects must resolve in the same language and stay out of navigation and search.
  for (const prefix of ['docs/', 'docs/en/']) {
    const legacy = prefix + 'product-design.html';
    const design = pages.get(prefix + 'prototype-design.html');
    assert(design, `${prefix}prototype-design.html: missing design guide`);
    assert.equal(pages.get(legacy)?.querySelector('link[rel="canonical"]')?.href, design.URL, legacy);
    for (const id of ['agents', 'designer', 'clarifier', 'frontend', 'usage', 'principles']) {
      assert(design.querySelector(`#${id} > #prototype-design-${id}`), `${design.URL}: missing alias for #${id}`);
    }
    pages.delete(legacy);
  }

  for (const [file, page] of pages) {
    if (file.startsWith('docs/')) {
      const home = new URL(file.startsWith('docs/en/') ? 'en/' : './', root);
      assert.equal(page.querySelector('.bar .site')?.href, home.href, `${file}: home language`);
      for (const link of page.querySelectorAll('article a[href]')) {
        assert.notEqual(link.href, 'https://aliyun.github.io/alibabacloud-autowonder/', `${file}: absolute home link`);
        if ([root.href, new URL('en/', root).href].includes(link.href)) {
          assert.equal(link.href, home.href, `${file}: article home language`);
        }
      }
    }
    const ids = new Set();
    for (const { id } of page.querySelectorAll('[id]')) {
      assert(!ids.has(id), `${file}: duplicate id #${id}`);
      ids.add(id);
    }
    for (const [selector, attribute] of references) {
      for (const el of page.querySelectorAll(selector)) {
        const raw = el.getAttribute(attribute)?.trim();
        if (!raw && el.closest('dialog')) continue;
        if (el.localName === 'img' && raw?.startsWith('data:image/')) continue;
        const context = `${file}: ${attribute}="${raw}"`;
        assert(raw, context);
        if (/^(?:https?:)?\/\/|^(?:mailto|tel):/i.test(raw)) continue;
        const url = new URL(raw, page.URL);
        assert(!raw.startsWith('/') && url.href.startsWith(root.href), context);
        const target = localPath(url);
        assert(statSync(join(siteDir, target), { throwIfNoEntry: false })?.isFile(), context);
        if (url.hash) assert(pages.get(target)?.getElementById(decodeURIComponent(url.hash.slice(1))), context);
        if (el.localName === 'a') assert.equal(el.hasAttribute('download'), target.endsWith('.zip'), context);
      }
    }
    for (const img of page.querySelectorAll('.zoom img, article img[data-dark]')) {
      const src = img.getAttribute('src');
      const locale = file.startsWith('docs/en/') ? 'en-US' : 'zh-CN';
      const dark = img.dataset.dark;
      assert(dark?.endsWith(`-${locale}-dark.png`), `${file}: invalid dark image ${dark}`);
      const light = basename(dark).replace(/-dark\.png$/, '-light.png');
      assert.equal(basename(src), aliases.get(light) ?? light, `${file}: invalid light image for ${dark}`);
    }
  }

  const zh = pages.get('index.html');
  const en = pages.get('en/index.html');
  for (const page of [zh, en]) {
    const version = page.querySelector('#community .version-snapshot');
    assert.equal(version?.querySelector('.chip')?.textContent, 'Community ' + release.version, page.URL);
    assert.equal(version.querySelector('time')?.dateTime, release.date, page.URL);
    assert.equal(version.querySelector('time')?.textContent, release.displayDate, page.URL);
  }
  assert.deepEqual(checkHome(zh, 'docs/', en), checkHome(en, 'docs/en/', zh), 'Home pages must match');

  function chapters(prefix) {
    const index = pages.get(prefix + 'index.html');
    assert(index, `Missing ${prefix}index.html`);
    const articles = [...pages.keys()].filter(file => file.startsWith(prefix) && !file.slice(prefix.length).includes('/')
      && file !== prefix + 'index.html');
    const hrefs = (page, selector) => Array.from(page.querySelectorAll(selector), a => a.getAttribute('href'));
    const links = hrefs(index, '.guide h3 a');
    const resolveLink = href => localPath(new URL(href, index.URL));
    assert.deepEqual(links.map(resolveLink).sort(), articles, `${prefix}index.html: chapter links`);
    const navigation = ['./', ...links];
    const home = prefix === 'docs/en/' ? en : zh;
    const footer = footerContent(home);
    for (const href of navigation) {
      const file = resolveLink(href);
      const page = pages.get(file);
      assert.deepEqual(footerContent(page), footer, `${file}: footer must match the localized home page`);
      assert.equal(localPath(new URL(page.querySelector('a.site').href)), localPath(new URL(home.URL)), `${file}: home`);
      assert.deepEqual(hrefs(page, '.chapters nav a'), navigation, `${file}: chapter navigation order`);
      assert.deepEqual(hrefs(page, '.chapters a[aria-current="page"]'), [href], `${file}: current chapter`);
    }
    const entries = JSON.parse(readFileSync(join(siteDir, prefix, 'search.json'), 'utf8'));
    const indexed = new Set();
    for (const entry of entries) {
      const url = new URL(entry.href, index.URL);
      const file = localPath(url);
      assert(entry.title && articles.includes(file), `Invalid search result: ${entry.href}`);
      if (url.hash) assert(pages.get(file).getElementById(url.hash.slice(1)), entry.href);
      indexed.add(file);
    }
    assert.deepEqual([...indexed].sort(), articles, `${prefix}search.json: missing chapters`);
    return articles.map(file => {
      const page = pages.get(file);
      const article = page.querySelector('article');
      assert(article, `${file}: missing article`);
      const headings = Array.from(article.querySelectorAll('h2, h3, h4'), h => [h.tagName, h.id]);
      const outline = hrefs(page, '.outline nav a[href^="#"]');
      assert.deepEqual(outline, headings.map(([, id]) => '#' + id), `${file}: outline order`);
      if (file === prefix + 'qca.html') {
        assert(article.querySelector('p#software > strong')?.textContent.includes('QCA'), `${file}: missing software introduction`);
      }
      if (!headings.length) assert(!page.querySelector('.outline'), `${file}: empty outline`);
      const images = Array.from(article.querySelectorAll('img[data-dark]'), img =>
        basename(img.dataset.dark).replace(/-(?:zh-CN|en-US)-dark\.png$/, ''));
      return [file.slice(prefix.length), headings, images];
    });
  }
  assert.deepEqual(chapters('docs/'), chapters('docs/en/'), 'Translated chapters, heading IDs and images must match');
}
