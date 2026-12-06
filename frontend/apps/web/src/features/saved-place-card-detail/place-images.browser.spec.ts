import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test, type Route } from '@playwright/test';
import { imageTestId, imageTestPhotos, imageTestValue } from '../auth/place-images-test-fixtures';

// Runs against the real flag-enabled static export. HTTP/Auth/photo bodies are synthetic.
const cardId = '10000000-0000-4000-8000-000000000149';
const detail = JSON.parse(
  readFileSync(resolve(process.cwd(), 'e2e/saved-place-card-detail/detail-fixture.json'), 'utf8'),
);
const policy = {
  termsVersion: 'terms-v1',
  privacyVersion: 'privacy-v1',
  termsPath: '/legal/terms/terms-v1',
  privacyPath: '/legal/privacy/privacy-v1',
};
const webpPath = process.env.PINPOP_PLACE_IMAGES_TEST_WEBP;
if (!webpPath) throw new Error('Provide the synthetic production-codec WebP fixture path');
const bytes = readFileSync(webpPath);
const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({
    status,
    contentType: status >= 400 ? 'application/problem+json' : 'application/json',
    headers: {
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
    },
    body: JSON.stringify(body),
  });
test.beforeEach(async ({ page }) => {
  // The loopback host cannot install a Secure __Host cookie; this getter is test-only.
  await page.addInitScript(() =>
    Object.defineProperty(document, 'cookie', {
      configurable: true,
      get: () => '__Host-pinpop_csrf=cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA',
    }),
  );
  await page.route('**/api/v1/auth/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/bootstrap'))
      return json(route, {
        schemaVersion: '1',
        provider: 'kakao',
        enabled: true,
        policy,
        channelReady: true,
      });
    if (path.endsWith('/signup-continuations/current'))
      return json(
        route,
        {
          type: 'https://pinpop.example/problems/auth',
          title: 'Authentication request failed',
          status: 401,
          code: 'AUTH_SIGNUP_CONTINUATION_INVALID',
          retryable: false,
        },
        401,
      );
    if (path.endsWith('/me'))
      return json(route, {
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      });
    return route.abort();
  });
  await page.route(`**/api/v2/saved-place-cards/${cardId}`, (route) => json(route, detail));
  await page.route('https://images.pinpop.test/place-images/v1/*.webp', (route) =>
    route.fulfill({ status: 200, contentType: 'image/webp', body: bytes }),
  );
});
for (const count of [0, 1, 2, 3])
  test(`real static detail: ${count} photos, keyboard and stable layout`, async ({
    page,
  }, info) => {
    const requests: unknown[] = [];
    await page.route('**/api/v2/saved-place-card-images/query', (route) => {
      requests.push(route.request().postDataJSON());
      return json(route, imageTestValue([cardId], count ? 'READY' : 'EMPTY', count));
    });
    await page.setViewportSize({ width: 320, height: 900 });
    await page.goto(`/archive/${cardId}`);
    await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
    const gallery = page.getByRole('group', { name: '장소 사진' });
    await expect(gallery).toBeVisible();
    if (count === 0) await expect(gallery.getByAltText('장소 기본 이미지')).toBeVisible();
    else {
      const image = gallery.getByRole('img');
      await expect(image).toHaveAttribute('src', imageTestPhotos()[0]!.url);
      await expect
        .poll(() => image.evaluate((element) => (element as HTMLImageElement).naturalWidth))
        .toBe(48);
      await expect(image).toHaveAttribute('loading', 'lazy');
    }
    await expect(gallery.getByRole('button')).toHaveCount(count > 1 ? 2 : 0);
    if (count > 1) {
      await gallery.focus();
      await page.keyboard.press('ArrowRight');
      await expect(gallery.getByRole('img')).toHaveAttribute(
        'alt',
        `장소 사진 2, 총 ${count}장 중 2번째`,
      );
      await page.keyboard.press('ArrowLeft');
      await expect(gallery.getByRole('img')).toHaveAttribute('src', imageTestPhotos()[0]!.url);
      expect(
        (await gallery.getByRole('button', { name: '다음 장소 사진' }).boundingBox())!.width,
      ).toBeGreaterThanOrEqual(44);
    }
    expect(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
      ),
    ).toBe(true);
    expect(requests).toEqual([{ cardIds: [cardId] }]);
    await page.screenshot({ path: info.outputPath(`detail-${count}.png`) });
  });
test('failure stays in the photo frame and pending uses the short existing poll budget', async ({
  page,
}) => {
  let queries = 0;
  await page.route('**/api/v2/saved-place-card-images/query', (route) =>
    json(
      route,
      imageTestValue([cardId], ++queries === 1 ? 'PENDING' : 'READY', queries === 1 ? 0 : 1),
    ),
  );
  await page.route('https://images.pinpop.test/place-images/v1/*.webp', (route) =>
    route.fulfill({ status: 403, body: '' }),
  );
  await page.goto(`/archive/${cardId}`);
  const gallery = page.getByRole('group', { name: '장소 사진' });
  await expect(gallery.getByAltText('장소 기본 이미지')).toBeVisible();
  const before = await gallery.boundingBox();
  await expect.poll(() => queries).toBe(2);
  await expect(gallery.getByAltText('장소 기본 이미지')).toBeVisible();
  expect((await gallery.boundingBox())!.height).toBe(before!.height);
  await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
  await expect(page.getByRole('button', { name: '뒤로', exact: true })).toBeEnabled();
});
test('real archive batches three cards once and displays only the first photo before detail and Back', async ({
  page,
}, info) => {
  const ids = [cardId, imageTestId(2), imageTestId(3)],
    requests: unknown[] = [];
  await page.route('**/api/v2/saved-place-card-images/query', (route) => {
    const body = route.request().postDataJSON();
    requests.push(body);
    return json(route, imageTestValue(body.cardIds));
  });
  await page.route('**/api/v2/saved-place-library*', (route) =>
    json(route, {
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
      library: { activeTotal: 3 },
      counts: { total: 3, pending: 3, thisWeek: 0, visited: 0 },
      items: ids.map((id, index) => ({
        cardId: id,
        displayName: index === 0 ? 'XYZ 팝업스토어' : `합성 장소 ${index + 1}`,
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
        lastSavedAt: `2024-05-13T03:04:0${5 - index}.123456Z`,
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
      })),
      page: { limit: 20, nextCursor: null },
    }),
  );
  await page.setViewportSize({ width: 390, height: 1000 });
  await page.goto('/archive');
  const cards = page.getByRole('region', { name: '저장한 장소' }).locator('article');
  await expect(cards).toHaveCount(3);
  for (let i = 0; i < 3; i++)
    await expect(cards.nth(i).locator('img[loading="lazy"]')).toHaveAttribute(
      'src',
      imageTestPhotos()[0]!.url,
    );
  expect(requests).toEqual([{ cardIds: ids }]);
  await page.screenshot({ path: info.outputPath('archive-photos.png') });
  await cards.first().getByRole('link').click();
  await expect(page).toHaveURL(`/archive/${cardId}`);
  await expect(page.getByRole('button', { name: '다음 장소 사진' })).toBeVisible();
  expect(requests).toEqual([{ cardIds: ids }, { cardIds: [cardId] }]);
  await page.getByRole('button', { name: '뒤로', exact: true }).click();
  await expect(page).toHaveURL('/archive');
  await expect(cards).toHaveCount(3);
});
