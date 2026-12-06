import { access, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { expect, test, type BrowserContext, type Page, type TestInfo } from '@playwright/test';
import sourceTitle from './fixtures/hero-source-title.json';
import captionExcerpt from './fixtures/hero-caption-excerpt.json';
import existingFallback from './fixtures/hero-existing-fallback.json';

const fixtures = [sourceTitle, captionExcerpt, existingFallback];
const sourceLabel = 'Instagram 원본 게시물 열기';
const origin = 'http://127.0.0.1:34141';
const nativeScreenshotDir = process.env.PINPOP_HERO_NATIVE_SCREENSHOT_DIR;

async function attachNativeScreenshot(info: TestInfo, name: string) {
  expect(nativeScreenshotDir, 'PINPOP_HERO_NATIVE_SCREENSHOT_DIR is required for REAL_ZOOM evidence').toBeTruthy();
  const screenshotPath = resolve(nativeScreenshotDir!, name);
  await access(screenshotPath);
  await info.attach(name.replace(/\.png$/, ''), { path: screenshotPath, contentType: 'image/png' });
}

async function denyExternal(context: BrowserContext) {
  // Includes image loads, popup first navigation and future pages, before dispatch.
  await context.route('**/*', async route => {
    const request = route.request();
    if (new URL(request.url()).origin === origin) return route.continue();
    if (request.url() === sourceTitle.document.previewImageUrl) {
      return route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="1" height="1"><path fill="#346" d="M0 0h1v1H0z"/></svg>' });
    }
    if (fixtures.some(fixture => fixture.input.normalizedUrl === request.url())) {
      return route.fulfill({ contentType: 'text/html', body: '<title>Synthetic source intent</title>' });
    }
    return route.abort('blockedbyclient');
  });
}

async function submit(page: Page, fixture: (typeof fixtures)[number]) {
  await page.goto('/');
  await page.getByRole('button', { name: '정보 추출', exact: true }).click();
  await page.getByRole('textbox', { name: 'Instagram URL' }).fill(fixture.input.normalizedUrl);
  const request = page.waitForRequest(request => request.url() === `${origin}/api/v2/place-candidate-resolutions`);
  await page.getByRole('button', { name: '추출하기', exact: true }).click();
  expect((await request).postData()).toBe(JSON.stringify({ url: fixture.input.normalizedUrl }));
  await expect(page).toHaveURL('/place-candidate-selection');
  await expect(page.getByRole('region', { name: '원본 요약' })).toBeVisible();
}

async function assertHero(page: Page, fixture: (typeof fixtures)[number], width: number, info: TestInfo) {
  const hero = page.getByRole('region', { name: '원본 요약' });
  const title = hero.getByRole('heading');
  const expected = fixture.requestId === 'hero-source-title' ? sourceTitle.sourcePresentation.title
    : fixture.requestId === 'hero-caption-excerpt' ? '가👩‍🔬e\u0301'.repeat(39) + '가👩‍🔬…' : '장소 · 장소 0곳';
  await expect(title).toHaveText(expected!);
  await expect(hero.getByRole('group', { name: '출처 유형, 인스타 게시물' })).toBeVisible();
  await page.evaluate(() => document.fonts.ready);
  const link = hero.getByRole('link', { name: sourceLabel });
  await link.scrollIntoViewIfNeeded();
  const geometry = await hero.evaluate(section => {
    const frame = section.firstElementChild!;
    const title = section.querySelector('h2')!;
    const badge = section.querySelector('[role="group"]')!;
    const link = section.querySelector('a')!;
    const box = (element: Element) => {
      const r = element.getBoundingClientRect();
      return { x: r.x, y: r.y, right: r.right, bottom: r.bottom, width: r.width, height: r.height };
    };
    const range = document.createRange(); range.selectNodeContents(title);
    const f = box(frame);
    return { viewport: window.innerWidth, scrollWidth: document.documentElement.scrollWidth,
      frame: f, link: box(link), title: box(title), badge: box(badge),
      linesContained: [...range.getClientRects()].every(r => r.left >= f.x && r.right <= f.right + 1 && r.top >= f.y && r.bottom <= f.bottom),
      dpr: window.devicePixelRatio, visualScale: window.visualViewport?.scale,
    };
  });
  expect(geometry.viewport).toBe(width);
  expect(geometry.scrollWidth).toBeLessThanOrEqual(width);
  expect(geometry.linesContained).toBe(true);
  expect(geometry.link).toEqual(geometry.frame);
  expect(geometry.link.width).toBeGreaterThanOrEqual(44);
  expect(geometry.link.height).toBeGreaterThanOrEqual(196);
  if (fixture.requestId === 'hero-source-title') expect(geometry.frame.height).toBeGreaterThan(196);
  for (const box of [geometry.title, geometry.badge]) {
    expect(box.x).toBeGreaterThanOrEqual(geometry.frame.x);
    expect(box.right).toBeLessThanOrEqual(geometry.frame.right);
    expect(box.bottom).toBeLessThanOrEqual(geometry.frame.bottom);
  }
  // Check both ends separately: real zoom can make the hero taller than the visible
  // scrollport, so normal scrolling must not be mistaken for a missing hit target.
  const hits: boolean[] = [];
  for (const offset of [20, geometry.link.height - 20]) {
    const point = await link.evaluate((element, requestedOffset) => {
      let box = element.getBoundingClientRect();
      const confirmationBar = document.querySelector('[data-testid="place-selection-confirmation-bar"]');
      const unobscuredBottom = confirmationBar?.getBoundingClientRect().top ?? window.innerHeight;
      const targetY = box.y + requestedOffset;
      const safeTop = 1;
      const safeBottom = Math.max(safeTop, unobscuredBottom - 20);
      const scrollDelta = targetY > safeBottom
        ? targetY - safeBottom
        : targetY < safeTop ? targetY - safeTop : 0;
      if (scrollDelta !== 0) window.scrollBy(0, scrollDelta);
      box = element.getBoundingClientRect();
      return { x: box.x + 20, y: box.y + requestedOffset };
    }, offset);
    await page.mouse.move(point.x, point.y);
    hits.push(await link.evaluate((element, target) =>
      document.elementFromPoint(target.x, target.y) === element, point));
  }
  expect(hits).toEqual([true, true]);
  // Use keyboard traversal, not programmatic focus, to exercise :focus-visible.
  await page.getByRole('heading', { level: 1 }).focus();
  for (let index = 0; index < 12 && !(await link.evaluate(el => el === document.activeElement)); index++) await page.keyboard.press('Tab');
  await expect(link).toBeFocused();
  const focus = await link.evaluate(element => {
    const css = getComputedStyle(element), r = element.getBoundingClientRect();
    const outset = parseFloat(css.outlineWidth) + parseFloat(css.outlineOffset);
    let unclipped = r.left >= outset && r.right + outset <= window.innerWidth;
    for (let parent = element.parentElement; parent; parent = parent.parentElement) {
      const style = getComputedStyle(parent), p = parent.getBoundingClientRect();
      if (/(hidden|clip|auto|scroll)/.test(style.overflowX + style.overflowY))
        unclipped &&= r.left - outset >= p.left && r.right + outset <= p.right && r.top - outset >= p.top && r.bottom + outset <= p.bottom;
    }
    return { outline: css.outlineStyle, width: parseFloat(css.outlineWidth), unclipped };
  });
  expect(focus.outline).not.toBe('none'); expect(focus.width).toBeGreaterThanOrEqual(2); expect(focus.unclipped).toBe(true);
  if (fixture.places.length) {
    const tags = hero.getByRole('list'); await tags.scrollIntoViewIfNeeded();
    expect(await tags.evaluate(el => { const r = el.getBoundingClientRect(); return document.elementFromPoint(r.x + 12, r.y + 12)?.closest('a') === null; })).toBe(true);
    const row = page.getByRole('button', { name: '성수 테스트 카페 후보 선택 해제', exact: true });
    await row.scrollIntoViewIfNeeded(); await row.click();
    await expect(page.getByRole('button', { name: '성수 테스트 카페 후보 선택', exact: true })).toHaveAttribute('aria-pressed', 'false');
  }
  const popupPromise = page.waitForEvent('popup'); await link.click(); const popup = await popupPromise;
  await expect(popup).toHaveURL(fixture.input.normalizedUrl); await popup.close();
  const geometryPath = info.outputPath(`${fixture.requestId}-${width}-geometry.json`);
  await writeFile(geometryPath, JSON.stringify({ browser: page.context().browser()?.version(), geometry, hits, focus, assertions: 'title/badge/overflow/clipping/focus/hit area/overlay/source intent passed' }, null, 2));
  await info.attach(`${fixture.requestId}-${width}-geometry`, { path: geometryPath, contentType: 'application/json' });
}

for (const width of [320, 390, 480]) {
  test(`real Chrome menu 200% at ${width}px layout viewport`, async ({ page, context }, info) => {
    test.skip(info.project.metadata.pinpopHeroVerification !== 'REAL_ZOOM', 'Dedicated REAL_ZOOM config required before UI entry or pause');
    expect(page.viewportSize()).toBeNull();
    await denyExternal(context);
    // This resizes the real OS window, with viewport emulation disabled. Zoom itself
    // remains exclusively controlled and verified through Chrome's own menu.
    const session = await context.newCDPSession(page);
    const { windowId } = await session.send('Browser.getWindowForTarget');
    await session.send('Browser.setWindowBounds', { windowId, bounds: { width: width * 2, height: 1200, left: 0, top: 30 } });
    await session.detach();
    await submit(page, sourceTitle);
    // Operator: set/inspect Chrome's own menu at 200%, resize the real window until
    // window.innerWidth equals the case width, retain menu screenshot, then Resume.
    // Neither DPR nor visualViewport.scale is proof of browser menu zoom.
    console.log(`MENU CHECK REQUIRED: 200%, window.innerWidth=${width}; retain the Chrome menu screenshot before Resume`);
    await page.pause();
    await attachNativeScreenshot(info, `${width}-menu-200.png`);
    await assertHero(page, sourceTitle, width, info);
    for (const fixture of [captionExcerpt, existingFallback]) {
      await submit(page, fixture);
      await assertHero(page, fixture, width, info);
    }
    console.log('Restore this test browser to Chrome menu 100%, then Resume to finish the case.');
    await page.pause();
    await attachNativeScreenshot(info, `${width}-focus-200.png`);
  });
}
