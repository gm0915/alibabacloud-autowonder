// Run with node scripts/check-help-center.mjs from frontend/. The mobile
// fixture supplies an isolated session and the real router and public help files.
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { createServer } from 'vite';

const root = fileURLToPath(new URL('../', import.meta.url));
const server = await createServer({
  root,
  server: { host: '127.0.0.1', port: Number(process.env.AW_HELP_TEST_PORT || 3137), strictPort: true, hmr: false, watch: null },
  optimizeDeps: { entries: ['browser-tests/mobile-adaptation.html'] },
});

let browser;
try {
  await server.listen();
  const origin = server.resolvedUrls.local[0];
  browser = await chromium.launch({
    headless: true,
    ...(process.env.AW_E2E_BROWSER_EXECUTABLE ? { executablePath: process.env.AW_E2E_BROWSER_EXECUTABLE } : { channel: 'chrome' }),
  });
  for (const [device, width, locale, chapter, section] of [
    ['desktop', 390, 'zh-CN', 'im-integration', 'im-integration-troubleshooting'],
    ['desktop', 1360, 'en-US', 'prototype-design', 'handoff'],
    ['mobile', 390, 'zh-CN', 'prototype-design', 'frontend'],
  ]) {
    const mobile = device === 'mobile';
    const page = await browser.newPage({ viewport: { width, height: 850 }, isMobile: mobile, hasTouch: mobile, locale });
    const images = Promise.withResolvers();
    await page.route('**/*', async route => {
      const url = new URL(route.request().url());
      if (url.origin !== new URL(origin).origin || url.pathname.startsWith('/api/')) return route.abort();
      if (url.pathname.startsWith('/help/assets/')) await images.promise;
      await route.continue();
    });
    const path = '/help?chapter=' + chapter + '#' + section;
    const query = new URLSearchParams({ device, locale, path });
    try {
      await page.goto(origin + 'browser-tests/mobile-adaptation.html?' + query, { waitUntil: 'domcontentloaded' });
      const active = page.locator('.help-outline a[aria-current="location"]');
      await page.locator(`.help-outline a[href="${path}"][aria-current]`).waitFor();
      const heading = page.locator('#' + section);
      const before = await heading.boundingBox();
      assert.ok(before.width > width * 0.5 && before.y >= 0 && before.y + before.height < 850, 'section must be readable');
      images.resolve();
      await page.locator('.help-article img').evaluateAll(async nodes => {
        if (!nodes.length) throw new Error('Expected illustrated chapter');
        await Promise.all(nodes.map(img => img.decode()));
        await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      });
      const after = await heading.boundingBox();
      assert.ok(Math.abs(before.y - after.y) <= 1, 'loading images moved the linked section');
      assert.equal(await active.getAttribute('href'), path);
      assert.ok(await page.locator('.help-article').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
      if (mobile) {
        const back = page.locator('.ms-back button');
        assert.ok((await back.boundingBox()).y >= 0, 'back button must remain visible while reading');
        await back.click();
      }
      const last = page.locator(mobile ? '.help-mobile-index .ms-list a' : '.help-chapter-links a').last();
      const label = await last.innerText();
      await last.click();
      await page.locator('.help-faq').first().waitFor();
      assert.equal(await page.locator('.help-article h1').innerText(), label);
      assert.deepEqual(await page.evaluate(() => window.__mobileFixture.snapshot().unmatched), []);
      console.log('PASS', device, width, locale, path);
    } finally {
      images.resolve();
      await page.close();
    }
  }
} finally {
  await browser?.close();
  await server.close();
}
