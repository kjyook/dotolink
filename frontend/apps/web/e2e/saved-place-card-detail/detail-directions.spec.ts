import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test, type Page, type Route } from '@playwright/test';
const cardId = '10000000-0000-4000-8000-000000000149';
const otherId = '10000000-0000-4000-8000-000000000150';
const detail = JSON.parse(
  readFileSync(resolve(process.cwd(), 'e2e/saved-place-card-detail/detail-fixture.json'), 'utf8'),
);
const marker = 'pinpop.saved-place-walking-route.disclosure-version';
const markerVersion = 'pinpop-saved-place-walking-route-disclosure.v2';
const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({
    status,
    contentType: status === 200 ? 'application/json' : 'application/problem+json',
    body: JSON.stringify(body),
  });
const place = {
  cardId,
  displayName: 'XYZ 팝업스토어',
  longitude: '126.978400000000000',
  latitude: '37.566500000000000',
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: ['합성 장소'],
};
const mapResponse = (items: unknown[]) => ({
  schemaVersion: 'pinpop-saved-place-map-preview.v1',
  items,
  page: { limit: 100, nextCursor: null },
});
const routeResponse = {
  schemaVersion: 'pinpop-saved-place-walking-route.v2',
  route: {
    mode: 'WALK',
    distanceMeters: 1450,
    durationSeconds: 1020,
    geometry: {
      type: 'LineString',
      coordinates: [
        [126.978, 37.5665],
        [126.989, 37.57],
        [127.01, 37.575],
      ],
    },
    provider: 'KAKAO_MAP',
    attribution: { displayText: '카카오맵 제공' },
  },
};
async function setup(page: Page, acknowledged = true) {
  await page.route(/^https:\/\//, (route) => route.abort('blockedbyclient'));
  await page.addInitScript(
    ({ marker, markerVersion, acknowledged }) => {
      const fixture = { locations: 0, document: Math.random() };
      Object.assign(window, { __directionsFixture: fixture });
      Object.defineProperty(Document.prototype, 'cookie', {
        configurable: true,
        get: () => '__Host-pinpop_csrf=cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA',
        set: () => undefined,
      });
      Object.defineProperty(navigator, 'geolocation', {
        configurable: true,
        value: {
          getCurrentPosition(success: PositionCallback) {
            fixture.locations++;
            queueMicrotask(() =>
              success({
                timestamp: Date.now(),
                coords: { longitude: 126.978, latitude: 37.5665, accuracy: 10 },
              } as GeolocationPosition),
            );
          },
        },
      });
      if (acknowledged) localStorage.setItem(marker, markerVersion);
    },
    { marker, markerVersion, acknowledged },
  );
  let maps = 0;
  let details = 0;
  let sessions = 0;
  const posts: unknown[] = [];
  await page.route('**/api/v1/auth/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/bootstrap'))
      return json(route, {
        schemaVersion: '1',
        provider: 'kakao',
        enabled: true,
        channelReady: true,
        policy: {
          termsVersion: 'terms-v1',
          privacyVersion: 'privacy-v1',
          termsPath: '/legal/terms/terms-v1',
          privacyPath: '/legal/privacy/privacy-v1',
        },
      });
    if (path.endsWith('/me')) {
      sessions++;
      return json(route, {
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      });
    }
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
    return route.abort();
  });
  await page.route('**/api/v2/saved-place-cards/*', (route) => {
    details++;
    const id = new URL(route.request().url()).pathname.split('/').at(-1);
    return json(route, {
      ...detail,
      card: { ...detail.card, id },
      presentation: {
        ...detail.presentation,
        displayTitle: id === otherId ? '다른 상세 장소' : detail.presentation.displayTitle,
      },
      place: { ...detail.place, name: id === otherId ? '다른 상세 장소' : detail.place.name },
    });
  });
  await page.route('**/api/v2/saved-place-map-pins*', (route) => {
    maps++;
    return json(route, mapResponse([place]));
  });
  await page.route('**/api/v2/saved-place-walking-routes', (route) => {
    posts.push(route.request().postDataJSON());
    return json(route, routeResponse);
  });
  return { posts, maps: () => maps, details: () => details, sessions: () => sessions };
}
const locations = (page: Page) =>
  page.evaluate(
    () =>
      (window as unknown as { __directionsFixture: { locations: number } }).__directionsFixture
        .locations,
  );
test('arbitrary static detail transfers to exact home once, preserves the document/provider and never replays on history or reload', async ({
  page,
}) => {
  const s = await setup(page);
  await page.goto(`/archive/${cardId}`);
  await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
  await expect(page.getByRole('link', { name: /웹 출처 \d+/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /출처 \d+개 보기/ })).toHaveCount(0);
  const document = await page.evaluate(
    () =>
      (window as unknown as { __directionsFixture: { document: number } }).__directionsFixture
        .document,
  );
  await page.getByRole('button', { name: '길찾기', exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toEqual([
    {
      schemaVersion: 'pinpop-saved-place-walking-route-request.v2',
      cardId,
      origin: { longitude: 126.978, latitude: 37.5665 },
    },
  ]);
  expect(await locations(page)).toBe(1);
  expect(s.sessions()).toBe(1);
  expect(
    await page.evaluate(
      () =>
        (window as unknown as { __directionsFixture: { document: number } }).__directionsFixture
          .document,
    ),
  ).toBe(document);
  const privacy = await page.evaluate(() => ({
    search: location.search,
    hash: location.hash,
    history: JSON.stringify(history.state),
    storage: Object.fromEntries(
      Object.keys(localStorage).map((key) => [key, localStorage.getItem(key)]),
    ),
    session: Object.keys(sessionStorage),
  }));
  expect(privacy.search).toBe('');
  expect(privacy.hash).toBe('');
  expect(privacy.history).not.toContain(cardId);
  expect(privacy.storage).toEqual({ [marker]: markerVersion });
  expect(privacy.session).toEqual([]);
  await page.goBack();
  await expect(page).toHaveURL(new RegExp(`/archive/${cardId}$`));
  await expect(page.getByRole('heading', { name: 'XYZ 팝업스토어' })).toBeVisible();
  expect(s.details()).toBe(2);
  await page.goForward();
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByTestId('map-home-screen')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  await page.reload();
  await expect(page.getByTestId('map-home-screen')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  expect(await locations(page)).toBe(0);
  await page.goto(`/archive/${otherId}`);
  await expect(page.getByRole('heading', { name: '다른 상세 장소' })).toBeVisible();
  expect(s.posts).toHaveLength(1);
});
test('embedded detail collapses in the same map without collection refetch and cancel/clear restore live focus', async ({
  page,
}) => {
  const s = await setup(page, false);
  await page.goto('/');
  await page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' }).click();
  await page
    .getByTestId('saved-place-list')
    .getByRole('button', { name: /XYZ 팝업스토어/ })
    .click();
  const sheet = page.locator('[data-preview-kind="pinned"]');
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await expect(sheet.getByRole('link', { name: /웹 출처 \d+/ })).toHaveCount(0);
  await expect(sheet.getByRole('button', { name: /출처 \d+개 보기/ })).toHaveCount(0);
  const directions = sheet.getByRole('button', { name: '길찾기', exact: true });
  const bounds = await directions.boundingBox();
  expect(bounds?.width).toBeGreaterThanOrEqual(44);
  expect(bounds?.height).toBeGreaterThanOrEqual(44);
  await directions.focus();
  await expect(directions).toBeFocused();
  await directions.press('Enter');
  await expect(sheet).toHaveAttribute('data-expanded', 'false');
  const disclosure = page.getByRole('dialog', { name: '현재 위치로 도보 길찾기' });
  await expect(disclosure).toBeVisible();
  expect(s.posts).toHaveLength(0);
  expect(await locations(page)).toBe(0);
  expect(s.maps()).toBe(1);
  await disclosure.getByRole('button', { name: '취소', exact: true }).click();
  await expect(sheet.getByRole('button', { name: '도보 길찾기', exact: true })).toBeFocused();
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await sheet.getByRole('button', { name: '길찾기', exact: true }).click();
  await disclosure.getByRole('button', { name: '확인하고 계속', exact: true }).click();
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  expect(s.maps()).toBe(1);
  expect(s.details()).toBe(1);
  await expect(page).toHaveURL(/\/$/);
  await page.getByRole('button', { name: '길찾기 종료', exact: true }).click();
  await expect(page.locator('[data-walking-route-phase]')).toHaveCount(0);
  expect(await locations(page)).toBe(1);
});
test('a fresh same-card detail click clears the previous route before disclosure and cancel cannot restore it', async ({
  page,
}) => {
  const s = await setup(page);
  await page.goto(`/archive/${cardId}`);
  await page.getByRole('button', { name: '길찾기', exact: true }).click();
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  expect(await locations(page)).toBe(1);

  const sheet = page.locator('[data-preview-kind="pinned"]');
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await page.evaluate((key) => localStorage.removeItem(key), marker);
  await sheet.getByRole('button', { name: '길찾기', exact: true }).click();
  const disclosure = page.getByRole('dialog', { name: '현재 위치로 도보 길찾기' });
  await expect(disclosure).toBeVisible();
  await disclosure.getByRole('button', { name: '취소', exact: true }).click();
  await expect(page.locator('[data-walking-route-phase]')).toHaveCount(0);
  await expect(page.getByText('카카오맵 제공')).toHaveCount(0);
  expect(s.posts).toHaveLength(1);
  expect(await locations(page)).toBe(1);
  expect(s.maps()).toBe(1);
});
test('route starts during a late collection and empty terminal collection cannot restart it', async ({
  page,
}) => {
  const s = await setup(page);
  let release!: () => void;
  const gate = new Promise<void>((yes) => {
    release = yes;
  });
  await page.route('**/api/v2/saved-place-map-pins*', async (route) => {
    await gate;
    return json(route, mapResponse([]));
  });
  await page.goto(`/archive/${cardId}`);
  await page.getByRole('button', { name: '길찾기', exact: true }).click();
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  expect(await locations(page)).toBe(1);
  release();
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toHaveLength(1);
  await page.getByRole('button', { name: '길찾기 종료', exact: true }).click();
  expect(s.posts).toHaveLength(1);
});

test('hidden immediately after detail acceptance purges the handoff without recovery or history replay', async ({
  page,
}) => {
  const s = await setup(page);
  await page.goto(`/archive/${cardId}`);
  await expect(page.getByRole('button', { name: '길찾기', exact: true })).toBeVisible();
  await page.evaluate(() => {
    let visible = true;
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => (visible ? 'visible' : 'hidden'),
    });
    Object.assign(window, {
      __restoreDirectionsVisibility: () => {
        visible = true;
        document.dispatchEvent(new Event('visibilitychange'));
      },
    });
    document.addEventListener(
      'click',
      () => {
        visible = false;
        document.dispatchEvent(new Event('visibilitychange'));
      },
      { once: true },
    );
  });
  await page.getByRole('button', { name: '길찾기', exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByTestId('map-home-screen')).toBeVisible();
  expect(await locations(page)).toBe(0);
  expect(s.posts).toHaveLength(0);
  await page.evaluate(() =>
    (
      window as unknown as { __restoreDirectionsVisibility: () => void }
    ).__restoreDirectionsVisibility(),
  );
  await expect(page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' })).toBeVisible();
  expect(await locations(page)).toBe(0);
  expect(s.posts).toHaveLength(0);
  await page.goBack();
  await expect(page.getByRole('button', { name: '길찾기', exact: true })).toBeVisible();
  await page.goForward();
  await expect(page.getByTestId('map-home-screen')).toBeVisible();
  expect(await locations(page)).toBe(0);
  expect(s.posts).toHaveLength(0);
});


test('confirmation dots keep embedded detail actions, private reads and card-only directions intact', async ({ page }) => {
  const s = await setup(page);
  await page.clock.install({ time: new Date('2026-10-08T00:00:00Z') });
  const raw = { ...detail, placeEnrichment: {
    status: 'PREPARING', researchedAt: null, facts: [], citations: [], summaryItems: [],
    keywords: [], businessHours: { status: 'NOT_READY' },
  } };
  let reads = 0;
  await page.route(`**/api/v2/saved-place-cards/${cardId}`, route => {
    reads++;
    return json(route, raw);
  });
  const privateRequests: string[] = [];
  page.on('request', request => {
    const path = new URL(request.url()).pathname;
    if (path.includes('favorite') || path.includes('visit-state')) privateRequests.push(path);
  });
  await page.goto('/');
  await page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' }).click();
  await page.getByTestId('saved-place-list').getByRole('button', { name: /XYZ 팝업스토어/ }).click();
  const sheet = page.locator('[data-preview-kind="pinned"]');
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await expect(sheet.getByTestId('saved-place-detail-confirmation').first()).toHaveText('확인중.');
  await page.clock.pauseAt(await page.evaluate(() => Date.now() + 10));
  await expect.poll(() => privateRequests.length).toBeGreaterThan(0);
  const before = privateRequests.length;
  expect(before).toBeGreaterThan(0);
  await page.clock.runFor(1_000);
  await expect(sheet.getByTestId('saved-place-detail-confirmation').first()).toHaveText('확인중..');
  expect(reads).toBe(1);
  expect(privateRequests).toHaveLength(before);
  expect(s.posts).toHaveLength(0);
  expect(await locations(page)).toBe(0);
  const directions = sheet.getByRole('button', { name: '길찾기', exact: true });
  await directions.focus();
  await directions.press('Enter');
  await page.clock.runFor(100);
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  expect(s.posts).toEqual([{
    schemaVersion: 'pinpop-saved-place-walking-route-request.v2', cardId,
    origin: { longitude: 126.978, latitude: 37.5665 },
  }]);
  expect(await locations(page)).toBe(1);
  expect(s.maps()).toBe(1);
  await page.clock.runFor(15_000);
  expect(reads).toBe(6);
  expect(s.posts).toHaveLength(1);
  expect(await locations(page)).toBe(1);
});
