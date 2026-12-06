import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test, type Route } from '@playwright/test';

const cardId = '10000000-0000-4000-8000-000000000149';
const maxMenuCardId = '20000000-0000-4000-8000-000000000149';
const preparingCardId = '30000000-0000-4000-8000-000000000149';
const policy = {
  termsVersion: 'terms-v1',
  privacyVersion: 'privacy-v1',
  termsPath: '/legal/terms/terms-v1',
  privacyPath: '/legal/privacy/privacy-v1',
};
const detailBody = readFileSync(
  resolve(process.cwd(), 'e2e/saved-place-card-detail/detail-fixture.json'),
  'utf8',
);
const maxMenuDetailBody = readFileSync(
  resolve(process.cwd(), 'e2e/saved-place-card-detail/detail-menu-max-fixture.json'),
  'utf8',
);
const preparingDetail = JSON.parse(detailBody) as {
  card: { id: string };
  placeEnrichment: unknown;
};
preparingDetail.card.id = preparingCardId;
preparingDetail.placeEnrichment = {
  status: 'PREPARING',
  researchedAt: null,
  facts: [],
  citations: [],
  summaryItems: [],
  keywords: [],
  businessHours: { status: 'NOT_READY' },
};
const preparingDetailBody = JSON.stringify(preparingDetail);

async function json(route: Route, status: number, body: unknown, problem = false) {
  await route.fulfill({
    status,
    contentType: problem ? 'application/problem+json' : 'application/json',
    headers:
      new URL(route.request().url()).pathname === '/api/v2/saved-place-library'
        ? {
            'Cache-Control': 'private, no-store, max-age=0',
            Pragma: 'no-cache',
            'X-Content-Type-Options': 'nosniff',
          }
        : undefined,
    body: JSON.stringify(body),
  });
}

async function emulateTwoHundredPercentText(page: import('@playwright/test').Page) {
  await page.evaluate(() => {
    const snapshots = Array.from(document.querySelectorAll<HTMLElement>('body *'))
      .filter((element) => !(element instanceof SVGElement))
      .map((element) => {
        const style = getComputedStyle(element);
        return {
          element,
          fontSize: Number.parseFloat(style.fontSize),
          lineHeight: Number.parseFloat(style.lineHeight),
        };
      });
    for (const { element, fontSize, lineHeight } of snapshots) {
      if (Number.isFinite(fontSize) && fontSize > 0) {
        element.style.fontSize = `${fontSize * 2}px`;
      }
      if (Number.isFinite(lineHeight) && lineHeight > 0) {
        element.style.lineHeight = `${lineHeight * 2}px`;
      }
    }
  });
}

test.beforeEach(async ({ page }) => {
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      return json(route, 200, {
        schemaVersion: '1',
        provider: 'kakao',
        enabled: true,
        policy,
        channelReady: true,
      });
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(
        route,
        401,
        {
          type: 'https://pinpop.example/problems/auth',
          title: 'Authentication request failed',
          status: 401,
          code: 'AUTH_SIGNUP_CONTINUATION_INVALID',
          retryable: false,
        },
        true,
      );
    }
    if (pathname.endsWith('/me')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      });
    }
    return route.abort();
  });
  await page.route(`**/api/v2/saved-place-cards/${cardId}`, (route) =>
    json(route, 200, JSON.parse(detailBody)),
  );
  await page.route(`**/api/v2/saved-place-cards/${maxMenuCardId}`, (route) =>
    json(route, 200, JSON.parse(maxMenuDetailBody)),
  );
  await page.route(`**/api/v2/saved-place-cards/${preparingCardId}`, (route) =>
    json(route, 200, JSON.parse(preparingDetailBody)),
  );
  const image = readFileSync(
    resolve(process.cwd(), 'src/features/place-candidate-selection/assets/cafe.png'),
  );
  await page.route('https://scontent.cdninstagram.com/preview.jpg', (route) =>
    route.fulfill({ status: 200, contentType: 'image/png', body: image }),
  );
});

test('preserves the current standalone hierarchy and modal disclosures after map integration', async ({
  page,
}, testInfo) => {
  await page.setViewportSize({ width: 390, height: 1161 });
  await page.goto(`/archive/${cardId}`);
  await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
  await expect(page.getByText('한정 굿즈를 판매해요.')).toBeVisible();
  await expect(page.getByRole('link', { name: '웹 출처 1' })).toHaveCount(0);
  await page.screenshot({ path: testInfo.outputPath('ready-390.png') });

  const grid = page.getByRole('region', { name: '장소 상세 정보' });
  const before = await grid.boundingBox();
  const hours = page.getByRole('button', { name: '영업시간 전체 보기' });
  await hours.click();
  await expect(page.getByRole('dialog', { name: '운영시간', exact: true })).toBeVisible();
  expect((await grid.boundingBox())?.height).toBe(before?.height);
  await page.screenshot({ path: testInfo.outputPath('hours-390.png') });

  await page.keyboard.press('Escape');
  await expect(hours).toBeFocused();
  await page.getByRole('button', { name: '메뉴 정보 펼치기' }).click();
  await expect(hours).toHaveAttribute('aria-expanded', 'false');
  const menu = page.getByRole('dialog', { name: '대표 메뉴', exact: true });
  await expect(menu).toBeVisible();
  await menu.evaluate((element) => {
    element.scrollTop = element.scrollHeight;
  });
  await expect(page.getByText('바닐라 크림 콜드브루', { exact: true }).last()).toBeVisible();
  expect((await grid.boundingBox())?.height).toBe(before?.height);
  await page.screenshot({ path: testInfo.outputPath('menu-390.png') });
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: /출처 \d+개 보기/ })).toHaveCount(0);
  await expect(page.getByRole('dialog', { name: '웹 정보 출처', exact: true })).toHaveCount(0);
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
    ),
  ).toBe(true);
});

test('keeps all eight maximum menu rows reachable inside the standalone sheet', async ({
  page,
}) => {
  await page.setViewportSize({ width: 320, height: 400 });
  await page.goto(`/archive/${maxMenuCardId}`);
  const toggle = page.getByRole('button', { name: '메뉴 정보 펼치기' });
  await toggle.click();
  const menu = page.getByRole('dialog', { name: '대표 메뉴', exact: true });
  await expect(menu).toBeVisible();
  await menu.evaluate((element) => {
    element.scrollTop = element.scrollHeight;
  });
  await expect(page.getByText('아메리카노', { exact: true }).last()).toBeVisible();
  expect(await menu.evaluate((element) => element.scrollTop > 0)).toBe(true);
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
    ),
  ).toBe(true);
});

test('preserves current PREPARING feedback and disables its animation for reduced motion', async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await page.goto(`/archive/${preparingCardId}`);
  const loading = page.getByLabel('웹 정보 확인 중');
  await expect(loading).toBeVisible();
  const indicators = loading.locator(':scope > div');
  await expect(indicators).toHaveCount(3);
  expect(
    await indicators.evaluateAll((elements) =>
      elements.every((element) => getComputedStyle(element).animationName !== 'none'),
    ),
  ).toBe(true);
  await page.emulateMedia({ reducedMotion: 'reduce' });
  expect(
    await indicators.evaluateAll((elements) =>
      elements.every((element) => getComputedStyle(element).animationName === 'none'),
    ),
  ).toBe(true);
});

test('opens an Archive card with one real document request and no prefetch', async ({ page }) => {
  const detailRequests: Array<{ resourceType: string; url: string }> = [];
  page.on('request', (request) => {
    if (request.url().includes(`/archive/${cardId}`)) {
      detailRequests.push({ resourceType: request.resourceType(), url: request.url() });
    }
  });
  await page.route('**/api/v2/saved-place-library*', (route) =>
    json(route, 200, {
      schemaVersion: 'pinpop-saved-place-library.v1',
      query: {
        category: 'ALL',
        favoriteOnly: false,
        execution: 'ALL',
        sort: 'RECENT',
        timeZone: 'Asia/Seoul',
        weekStart: '2026-09-07',
        weekEndExclusive: '2026-09-14',
      },
      library: { activeTotal: 1 },
      counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
      items: [
        {
          cardId,
          displayName: 'XYZ 팝업스토어',
          region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
          address: {
            displayLabel: '서울 성동구 연무장길 20',
            road: '서울 성동구 연무장길 20',
            lot: '서울 성동구 성수동2가 1',
          },
          category: {
            displayLabel: '카페',
            name: '음식점 > 카페',
            groupCode: 'CE7',
            groupName: '카페',
          },
          lastSavedAt: '2024-05-13T03:04:05.123456Z',
          thumbnail: null,
          libraryCategory: 'CAFE',
          displayCategoryLabel: '카페',
          displayKeywords: [],
          executionStatus: 'PENDING',
          visitCount: 0,
          lastVisitedAt: null,
          nextPlannedForDate: null,
          favorite: false,
          keywordCount: 0,
          hasAdditionalKeywords: false,
          revision: 1,
        },
      ],
      page: { limit: 20, nextCursor: null },
    }),
  );
  await page.goto('/archive');
  const card = page.getByRole('link', {
    name: 'XYZ 팝업스토어, 서울 성동구 연무장길 20 상세 보기',
  });
  await expect(card).toBeVisible();
  await page.waitForTimeout(100);
  expect(detailRequests).toEqual([]);
  await card.click();
  await expect(page).toHaveURL(`/archive/${cardId}`);
  await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
  expect(detailRequests).toHaveLength(1);
  expect(detailRequests[0]?.resourceType).toBe('document');
  await page.getByRole('button', { name: '뒤로', exact: true }).click();
  await expect(page).toHaveURL('/archive');
  await expect(card).toBeVisible();
});

test('keeps maximum content reachable at 320, 390 and 480px under 100% and 200% text', async ({
  page,
}) => {
  for (const width of [320, 390, 480]) {
    for (const scale of [1, 2]) {
      await page.setViewportSize({ width, height: 900 });
      await page.goto(`/archive/${maxMenuCardId}`);
      const title = page.getByRole('heading', { name: 'XYZ 메뉴 테스트' });
      const titleFontSize = await title.evaluate((element) =>
        Number.parseFloat(getComputedStyle(element).fontSize),
      );
      if (scale === 2) {
        await emulateTwoHundredPercentText(page);
        expect(
          await title.evaluate((element) => Number.parseFloat(getComputedStyle(element).fontSize)),
        ).toBe(titleFontSize * 2);
      }
      await expect(title).toHaveCSS('white-space', 'pre-wrap');
      const webUnits = page.getByTestId('saved-place-detail-web-unit');
      const sourceBlocks = page.getByTestId('saved-place-detail-source-information');
      const webParagraphs = webUnits.first().locator('..').locator(':scope > p');
      expect(await webUnits.count()).toBeGreaterThan(0);
      expect(await sourceBlocks.count()).toBeGreaterThan(0);
      for (const locator of [webParagraphs, sourceBlocks]) {
        for (let index = 0; index < (await locator.count()); index += 1) {
          const bounds = await locator.nth(index).evaluate((element) => ({
            clientWidth: element.clientWidth,
            scrollWidth: element.scrollWidth,
          }));
          expect(bounds.clientWidth).toBeGreaterThan(0);
          expect(bounds.scrollWidth).toBeLessThanOrEqual(bounds.clientWidth);
        }
      }
      for (let index = 0; index < (await webUnits.count()); index += 1) {
        await expect(webUnits.nth(index).getByRole('link')).toHaveCount(0);
        expect(await webUnits.nth(index).evaluate(element=>element.scrollWidth<=element.clientWidth)).toBe(true);
      }
      const header = page.locator('header').first();
      await expect(page.locator('main#main-content')).toBeAttached();
      const controls = ['뒤로', '공유', '더보기'].map((name) =>
        page.getByRole('button', { name, exact: true }),
      );
      const headerBox = (await header.boundingBox())!;
      const boxes = await Promise.all(controls.map((control) => control.boundingBox()));
      for (const box of boxes) {
        expect(box!.width).toBeGreaterThanOrEqual(44);
        expect(box!.height).toBeGreaterThanOrEqual(44);
        expect(box!.x).toBeGreaterThanOrEqual(headerBox.x);
        expect(box!.x + box!.width).toBeLessThanOrEqual(headerBox.x + headerBox.width);
      }
      expect(boxes[0]!.x + boxes[0]!.width).toBeLessThanOrEqual(boxes[1]!.x);
      expect(boxes[1]!.x + boxes[1]!.width).toBeLessThanOrEqual(boxes[2]!.x);
      const appBarTitle = page.getByRole('heading', { name: '장소 상세', exact: true });
      await expect
        .poll(() =>
          appBarTitle.evaluate((heading) => {
            const range = document.createRange();
            range.selectNodeContents(heading);
            const title = range.getBoundingClientRect();
            const bar = heading.closest('header')!.getBoundingClientRect();
            return (
              title.left >= bar.left &&
              title.right <= bar.right &&
              title.top >= bar.top &&
              title.bottom <= bar.bottom &&
              [...heading.closest('header')!.querySelectorAll('button')].every((button) => {
                const control = button.getBoundingClientRect();
                return (
                  title.right <= control.left ||
                  title.left >= control.right ||
                  title.bottom <= control.top ||
                  title.top >= control.bottom
                );
              })
            );
          }),
        )
        .toBe(true);
      const grid = page.getByRole('region', { name: '장소 상세 정보' });
      const before = await grid.boundingBox();
      await page.getByRole('button', { name: '메뉴 정보 펼치기' }).click();
      const menu = page.getByRole('dialog', { name: '대표 메뉴', exact: true });
      await expect(menu).toBeVisible();
      await menu.evaluate((element) => {
        element.scrollTop = element.scrollHeight;
      });
      await expect(page.getByText('아메리카노', { exact: true }).last()).toBeVisible();
      expect((await grid.boundingBox())?.height).toBe(before?.height);
      await page.keyboard.press('Escape');
      await expect(menu).toBeHidden();
      await expect(page.getByRole('button', { name: '메뉴 정보 펼치기' })).toBeFocused();
      await page.getByRole('button', { name: '영업시간 전체 보기' }).click();
      const hours = page.getByRole('dialog', { name: '운영시간', exact: true });
      await expect(hours).toBeVisible();
      await hours.evaluate((element) => {
        element.scrollTop = element.scrollHeight;
      });
      await expect(
        page
          .getByText('매월 마지막 수요일 9999-12-31~9999-12-31 휴무', {
            exact: true,
          })
          .last(),
      ).toBeVisible();
      expect((await grid.boundingBox())?.height).toBe(before?.height);
      await page.keyboard.press('Escape');
      await expect(page.getByRole('button', { name: /출처 \d+개 보기/ })).toHaveCount(0);
      await expect(page.getByRole('dialog', { name: '웹 정보 출처', exact: true })).toHaveCount(0);
      expect(
        await page.evaluate(() => {
          const main = document.querySelector('main');
          return (
            document.documentElement.scrollWidth <= document.documentElement.clientWidth &&
            main !== null &&
            main.scrollWidth <= main.clientWidth
          );
        }),
      ).toBe(true);
    }
  }
});


for (const width of [320, 390, 480]) {
  for (const textScale of [1, 2]) {
    test(`keeps synchronized confirmation dots and stopped copy readable at ${width}px and ${textScale * 100}% text size`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1161 });
      await page.clock.install({ time: new Date('2026-10-08T00:00:00Z') });
      const raw = JSON.parse(preparingDetailBody);
      raw.sourceContexts.forEach((context: { businessHours: unknown[] }) => { context.businessHours = []; });
      let requests = 0;
      let sixth: Route | undefined;
      await page.route(`**/api/v2/saved-place-cards/${preparingCardId}`, async route => {
        requests++;
        if (requests === 6) { sixth = route; return; }
        await json(route, 200, raw);
      });
      await page.goto(`/archive/${preparingCardId}`);
      const timers = page.getByTestId('saved-place-detail-confirmation');
      await expect(timers).toHaveCount(4);
      await expect(timers).toHaveText(Array(4).fill('확인중.'));
      await page.clock.pauseAt(await page.evaluate(() => Date.now() + 10));
      if (textScale === 2) await emulateTwoHundredPercentText(page);
      await timers.first().evaluate(element => element.scrollIntoView({ block: 'center' }));
      await page.getByRole('button', { name: '뒤로', exact: true }).focus();
      const scrollBefore = await page.locator('main').evaluate(element => element.scrollTop);
      const firstNode = await timers.first().elementHandle();
      const status = page.getByRole('status').filter({ hasText: 'AI가 장소 정보를 확인하고 있어요' });
      const statusCopy = await status.textContent();
      if (width === 390 && textScale === 1) {
        await page.screenshot({ path: testInfo.outputPath('confirmation-one-dot-390.png') });
      }
      await page.clock.runFor(1_000);
      await expect(timers).toHaveText(Array(4).fill('확인중..'));
      await expect(timers.first()).toMatchAriaSnapshot('- text: 확인중');
      expect(requests).toBe(1);
      for (let seconds = 2; seconds <= 9; seconds++) {
        await page.clock.runFor(1_000);
        await expect(timers).toHaveText(Array(4).fill(`확인중${'.'.repeat(seconds % 3 + 1)}`));
        if (width === 390 && textScale === 1 && seconds === 2) {
          await page.screenshot({ path: testInfo.outputPath('confirmation-three-dots-390.png') });
        }
        if (seconds % 2 === 0) await expect.poll(() => requests).toBe(1 + seconds / 2);
      }
      const before = await timers.evaluateAll(elements => elements.map(element => {
        const bounds = element.parentElement!.getBoundingClientRect();
        return { height: bounds.height, top: bounds.top };
      }));
      await page.clock.runFor(1_000);
      await expect(timers).toHaveText(Array(4).fill('확인중..'));
      expect(requests).toBe(6);
      const after = await timers.evaluateAll(elements => elements.map(element => {
        const bounds = element.parentElement!.getBoundingClientRect();
        return { height: bounds.height, top: bounds.top };
      }));
      expect(after).toEqual(before);
      expect(await firstNode!.evaluate(node => node.isConnected)).toBe(true);
      await expect(page.getByRole('button', { name: '뒤로', exact: true })).toBeFocused();
      expect(await page.locator('main').evaluate(element => element.scrollTop)).toBe(scrollBefore);
      expect(await status.textContent()).toBe(statusCopy);
      expect(await timers.evaluateAll(elements => elements.every(element =>
        element.getAttribute('aria-live') === 'off' && element.closest('[role="status"],[aria-live="polite"],[aria-live="assertive"]') === null,
      ))).toBe(true);
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
      expect(await timers.evaluateAll(elements => elements.every(element => element.scrollWidth <= element.clientWidth))).toBe(true);
      await page.screenshot({ path: testInfo.outputPath(`confirmation-running-${width}-${textScale}.png`) });
      await page.clock.runFor(400);
      expect(sixth).toBeDefined();
      await json(sixth!, 200, raw);
      await expect(timers).toHaveText(Array(4).fill('확인 지연'));
      await expect(timers.first()).toMatchAriaSnapshot('- text: 확인 지연');
      await page.clock.runFor(10_000);
      await expect(timers).toHaveText(Array(4).fill('확인 지연'));
      expect(requests).toBe(6);
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
      expect(await timers.evaluateAll(elements => elements.every(element => element.scrollWidth <= element.clientWidth))).toBe(true);
      await page.screenshot({ path: testInfo.outputPath(`confirmation-stopped-${width}-${textScale}.png`) });
    });
  }
}

test('settles throttled Web time at 12 seconds while retaining known Caption hours and an open disclosure', async ({ page }) => {
  await page.clock.install({ time: new Date('2026-10-08T00:00:00Z') });
  const raw = JSON.parse(preparingDetailBody);
  raw.sourceContexts[0].businessHours = [
    { text: '평일 10:00 - 20:00', provenance: 'CAPTION_MENTION' },
    { text: '토요일 11:00 - 18:00', provenance: 'CAPTION_MENTION' },
  ];
  let requests = 0;
  await page.route(`**/api/v2/saved-place-cards/${preparingCardId}`, route => {
    requests++;
    if (requests > 1) return;
    return json(route, 200, raw);
  });
  await page.goto(`/archive/${preparingCardId}`);
  await expect(page.getByTestId('saved-place-detail-confirmation')).toHaveCount(3);
  await page.clock.pauseAt(await page.evaluate(() => Date.now() + 10));
  await page.getByRole('button', { name: '영업시간 전체 보기' }).focus();
  await page.getByRole('button', { name: '영업시간 전체 보기' }).press('Enter');
  const dialog = page.getByRole('dialog', { name: '운영시간', exact: true });
  await expect(dialog).toBeVisible();
  const saturday = dialog.locator('p').filter({ hasText: '토요일' });
  await expect(saturday).toBeVisible();
  await expect(saturday).toContainText('11:00 - 18:00');
  await page.clock.runFor(1_000);
  await expect(page.getByTestId('saved-place-detail-confirmation')).toHaveText(Array(3).fill('확인중..'));
  await expect(dialog).toBeVisible();
  await page.clock.fastForward(15_000);
  await expect(page.getByTestId('saved-place-detail-confirmation')).toHaveText(Array(3).fill('확인 지연'));
  expect(requests).toBe(1);
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: '영업시간 전체 보기' })).toBeFocused();
});
