import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test, type Page, type Route } from '@playwright/test';

test.use({ viewport: { width: 480, height: 900 } });

test.beforeEach(async ({ context }) => {
  await context.route(/^https:\/\/(?:[^/]+\.)?maptiler\.com\//, (route) =>
    route.abort('blockedbyclient'),
  );
});

const BOOTSTRAP = {
  schemaVersion: '1',
  provider: 'kakao',
  enabled: true,
  policy: {
    termsVersion: 'terms-v1',
    privacyVersion: 'privacy-v1',
    termsPath: '/legal/terms/terms-v1',
    privacyPath: '/legal/privacy/privacy-v1',
  },
  channelReady: true,
};

const ACCOUNT = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
};
const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';

function authProblem(code: string, status: number, retryable: boolean) {
  return {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status,
    code,
    retryable,
  };
}

function endpointProblem() {
  return {
    type: 'https://pinpop.example/problems/saved-place-map-preview',
    title: 'Saved place map preview failed',
    status: 503,
    code: 'PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE',
    retryable: true,
  };
}

function savedPlace(
  suffix: string,
  displayName: string,
  latitude = '37.566500000000000',
  displayKeywords: readonly string[] = ['분위기 좋은', '라떼'],
) {
  return {
    cardId: `10000000-0000-4000-8000-${suffix.padStart(12, '0')}`,
    displayName,
    longitude: '126.978400000000000',
    latitude,
    libraryCategory: 'CAFE',
    displayCategoryLabel: '카페',
    displayKeywords,
  };
}

async function json(route: Route, status: number, body: unknown, problem = false) {
  await route.fulfill({
    status,
    contentType: problem ? 'application/problem+json' : 'application/json',
    body: JSON.stringify(body),
  });
}

async function installAuthenticatedSession(page: Page) {
  await page.addInitScript((csrf) => {
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => `__Host-pinpop_csrf=${csrf}`,
      set: () => undefined,
    });
  }, CSRF);
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 401, authProblem('AUTH_SIGNUP_CONTINUATION_INVALID', 401, false), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    return route.abort();
  });
}

function response(
  items: readonly ReturnType<typeof savedPlace>[],
  nextCursor: string | null = null,
) {
  return {
    schemaVersion: 'pinpop-saved-place-map-preview.v1',
    items,
    page: { limit: 100, nextCursor },
  };
}

async function openSheet(page: Page) {
  await page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' }).click();
  await page
    .getByTestId('saved-place-list')
    .getByRole('button', { name: /느린오후/ })
    .click();
  return page.locator('[data-preview-kind="pinned"]');
}

async function installSheetFixture(page: Page) {
  await installAuthenticatedSession(page);
  const place = savedPlace('149', '느린오후', '37.566500000000000', [
    '햇살맛집',
    '파스타',
    '우드톤',
  ]);
  await page.route('**/api/v2/saved-place-map-pins*', (route) =>
    json(route, 200, response([place])),
  );
  const detail = JSON.parse(
    readFileSync(resolve(process.cwd(), 'e2e/saved-place-card-detail/detail-fixture.json'), 'utf8'),
  );
  detail.card.id = place.cardId;
  detail.place.name = '느린오후';
  detail.presentation.displayTitle = '느린오후';
  const image = readFileSync(
    resolve(process.cwd(), 'src/features/place-candidate-selection/assets/cafe.png'),
  );
  await page.route('https://scontent.cdninstagram.com/preview.jpg', (route) =>
    route.fulfill({ status: 200, contentType: 'image/png', body: image }),
  );
  return detail;
}

// Repository-fixed synthetic non-user fixture; never captured from runtime or a provider.
function walkingRouteResponse() {
  return {
    schemaVersion: 'pinpop-saved-place-walking-route.v2',
    route: {
      mode: 'WALK',
      distanceMeters: 1_450,
      durationSeconds: 1_020,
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
}

test('walking route waits for first-use disclosure, then shows and clears the route session', async ({
  page,
  context,
  baseURL,
}) => {
  const detail = await installSheetFixture(page);
  await page.route('**/api/v2/saved-place-cards/*', (route) => json(route, 200, detail));
  await context.grantPermissions(['geolocation'], { origin: baseURL! });
  await context.setGeolocation({ longitude: 126.978, latitude: 37.5665 });
  const requests: { url: string; method: string; body: unknown }[] = [];
  await page.route('**/api/v2/saved-place-walking-routes', async (route) => {
    requests.push({
      url: route.request().url(),
      method: route.request().method(),
      body: route.request().postDataJSON(),
    });
    await json(route, 200, walkingRouteResponse());
  });

  await page.goto('/');
  const sheet = await openSheet(page);
  const cta = sheet.getByRole('button', { name: '도보 길찾기', exact: true });
  await cta.click();
  const disclosure = page.getByRole('dialog', { name: '현재 위치로 도보 길찾기' });
  await expect(disclosure).toBeVisible();
  await expect(disclosure).toContainText('PinPop 서버와 카카오맵에');
  expect(requests).toHaveLength(0);
  await disclosure.getByRole('button', { name: '취소', exact: true }).click();
  await expect(cta).toBeFocused();
  expect(requests).toHaveLength(0);

  await cta.click();
  await disclosure.getByRole('button', { name: '확인하고 계속', exact: true }).click();
  await expect(page.getByText('카카오맵 제공')).toBeVisible();
  await expect(page.getByText('1.5km')).toBeVisible();
  await expect(
    page.locator('.maplibregl-marker img[src*="pinpop-current-location-squirrel"]'),
  ).toBeVisible();
  expect(requests).toHaveLength(1);
  expect(requests[0]).toMatchObject({
    method: 'POST',
    body: {
      schemaVersion: 'pinpop-saved-place-walking-route-request.v2',
      cardId: '10000000-0000-4000-8000-000000000149',
      origin: { longitude: 126.978, latitude: 37.5665 },
    },
  });
  expect(new URL(requests[0]!.url).search).toBe('');
  expect(
    await page.evaluate(() =>
      Object.fromEntries(
        Array.from({ length: localStorage.length }, (_, index) => localStorage.key(index)!).map(
          (key) => [key, localStorage.getItem(key)],
        ),
      ),
    ),
  ).toEqual({
    'pinpop.saved-place-walking-route.disclosure-version':
      'pinpop-saved-place-walking-route-disclosure.v2',
  });

  await page.getByRole('button', { name: '길찾기 종료', exact: true }).click();
  await expect(page.locator('[data-walking-route-phase]')).toHaveCount(0);
  await expect(
    page.locator('.maplibregl-marker img[src*="pinpop-current-location-squirrel"]'),
  ).toHaveCount(0);

  await page.reload();
  const relaunchedSheet = await openSheet(page);
  await relaunchedSheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(relaunchedSheet).toHaveAttribute('data-expanded', 'true');
  await relaunchedSheet
    .locator('button[data-sheet-no-drag]')
    .evaluate((button: HTMLButtonElement) => button.click());
  await expect(relaunchedSheet).toHaveAttribute('data-expanded', 'false');
  await expect(disclosure).toHaveCount(0);
  await expect.poll(() => requests.length).toBe(2);
  await expect(page.locator('[data-walking-route-phase]')).toBeFocused();
});

test('walking route disclosure keeps its actions reachable with enlarged text', async ({
  page,
}) => {
  await page.setViewportSize({ width: 320, height: 320 });
  await installSheetFixture(page);
  await page.goto('/');
  await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });

  const sheet = await openSheet(page);
  await sheet.getByRole('button', { name: '도보 길찾기', exact: true }).click();

  const disclosure = page.getByRole('dialog', { name: '현재 위치로 도보 길찾기' });
  const scroller = page.locator('[data-walking-route-disclosure-scroll]');
  const confirm = disclosure.getByRole('button', { name: '확인하고 계속', exact: true });
  await expect(disclosure).toBeVisible();
  await expect
    .poll(() => scroller.evaluate((element) => element.scrollHeight > element.clientHeight))
    .toBe(true);
  await confirm.scrollIntoViewIfNeeded();
  await expect(confirm).toBeInViewport();
});

test('typed not-enabled preserves the map and saved-place preview without retry UI', async ({
  page,
  context,
  baseURL,
}) => {
  await installSheetFixture(page);
  await context.grantPermissions(['geolocation'], { origin: baseURL! });
  await context.setGeolocation({ longitude: 126.978, latitude: 37.5665 });
  await page.addInitScript(() => {
    localStorage.setItem(
      'pinpop.saved-place-walking-route.disclosure-version',
      'pinpop-saved-place-walking-route-disclosure.v2',
    );
  });
  let routeRequests = 0;
  await page.route('**/api/v2/saved-place-walking-routes', async (route) => {
    routeRequests += 1;
    await json(
      route,
      503,
      {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 503,
        code: 'WALKING_ROUTE_NOT_ENABLED',
        retryable: false,
      },
      true,
    );
  });

  await page.goto('/');
  const sheet = await openSheet(page);
  const canvas = page.locator('.maplibregl-canvas');
  await sheet.getByRole('button', { name: '도보 길찾기', exact: true }).click();
  await expect(page.getByText('현재 도보 길찾기를 사용할 수 없어요')).toBeVisible();
  await expect(page.getByRole('button', { name: '다시 시도', exact: true })).toHaveCount(0);
  await expect(canvas).toBeVisible();
  await expect(sheet).toBeVisible();
  await expect(
    page.locator('.maplibregl-marker img[src*="pinpop-current-location-squirrel"]'),
  ).toHaveCount(0);
  expect(routeRequests).toBe(1);
});

test('an old provider disclosure marker asks again before any route request', async ({ page }) => {
  await installSheetFixture(page);
  await page.addInitScript(() => {
    localStorage.setItem(
      'pinpop.saved-place-walking-route.disclosure-version',
      'pinpop-saved-place-walking-route-disclosure.v1',
    );
  });
  let routeRequests = 0;
  await page.route('**/api/v2/saved-place-walking-routes', (route) => {
    routeRequests += 1;
    return json(route, 200, walkingRouteResponse());
  });

  await page.goto('/');
  const sheet = await openSheet(page);
  await sheet.getByRole('button', { name: '도보 길찾기', exact: true }).click();
  const disclosure = page.getByRole('dialog', { name: '현재 위치로 도보 길찾기' });
  await expect(disclosure).toBeVisible();
  await expect(disclosure).toContainText('PinPop 서버와 카카오맵에');
  expect(routeRequests).toBe(0);
  await disclosure.getByRole('button', { name: '취소', exact: true }).click();
  expect(routeRequests).toBe(0);
});

test('provider quota 429 keeps the map and saved place without an immediate retry', async ({
  page,
  context,
  baseURL,
}) => {
  await installSheetFixture(page);
  await context.grantPermissions(['geolocation'], { origin: baseURL! });
  await context.setGeolocation({ longitude: 126.978, latitude: 37.5665 });
  await page.addInitScript(() => {
    localStorage.setItem(
      'pinpop.saved-place-walking-route.disclosure-version',
      'pinpop-saved-place-walking-route-disclosure.v2',
    );
  });
  let routeRequests = 0;
  await page.route('**/api/v2/saved-place-walking-routes', async (route) => {
    routeRequests += 1;
    await json(
      route,
      429,
      {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 429,
        code: 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED',
        retryable: false,
      },
      true,
    );
  });

  await page.goto('/');
  const sheet = await openSheet(page);
  const canvas = page.locator('.maplibregl-canvas');
  await sheet.getByRole('button', { name: '도보 길찾기', exact: true }).click();
  await expect(page.getByText('현재 카카오맵 도보 길찾기를 사용할 수 없어요')).toBeVisible();
  await expect(page.getByRole('button', { name: '다시 시도', exact: true })).toHaveCount(0);
  await expect(canvas).toBeVisible();
  await expect(sheet).toBeVisible();
  await expect(
    page.locator('.maplibregl-marker img[src*="pinpop-current-location-squirrel"]'),
  ).toHaveCount(0);
  expect(routeRequests).toBe(1);
});

test('Figma sheet expands in place, preserves the map and reuses one detail session', async ({
  page,
}, testInfo) => {
  const detail = await installSheetFixture(page);
  let gets = 0;
  await page.route('**/api/v2/saved-place-cards/*', (route) => {
    gets++;
    return json(route, 200, detail);
  });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  const canvas = await page.locator('.maplibregl-canvas').elementHandle();
  const initial = await page.evaluate(() => ({ path: location.pathname, length: history.length }));
  const sheet = await openSheet(page);
  await expect(sheet).toHaveAttribute('data-expanded', 'false');
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
  await sheet.getByRole('heading', { name: '느린오후' }).click();
  expect(gets).toBe(0);
  await page.screenshot({ path: testInfo.outputPath('sheet-summary-390.png') });
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  await expect(sheet.getByRole('heading', { name: '장소 상세', exact: true })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(sheet.getByRole('button', { name: '길찾기', exact: true })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(sheet.locator('[data-sheet-handle]')).toBeFocused();
  await sheet.getByRole('heading', { name: '장소 상세', exact: true }).focus();
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toHaveCount(0);
  expect(gets).toBe(1);
  await expect.poll(async () => Math.round((await sheet.boundingBox())!.y)).toBe(0);
  await page.screenshot({ path: testInfo.outputPath('sheet-detail-390.png') });
  await sheet.getByRole('button', { name: '접기', exact: true }).click();
  await expect(sheet.getByRole('button', { name: '상세 펼치기', exact: true })).toBeFocused();
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toBeVisible();
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  expect(gets).toBe(1);
  expect(await canvas?.evaluate((node) => node.isConnected)).toBe(true);
  expect(await page.evaluate(() => ({ path: location.pathname, length: history.length }))).toEqual(
    initial,
  );
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  await expect(sheet).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible();
});

test('expanding the embedded detail keeps the map auth surface and saved pins alive', async ({
  page,
}) => {
  const detail = await installSheetFixture(page);
  let bootstraps = 0;
  await page.route('**/api/v1/auth/bootstrap*', async (route) => {
    bootstraps++;
    if (bootstraps === 1) return json(route, 200, BOOTSTRAP);
    // A second root activation must never be caused by opening a child sheet.
    return json(route, 403, authProblem('AUTH_FORBIDDEN', 403, false), true);
  });
  let details = 0;
  await page.route('**/api/v2/saved-place-cards/*', (route) => {
    details++;
    return json(route, 200, detail);
  });
  await page.goto('/');
  const sheet = await openSheet(page);
  const handle = (await sheet.locator('[data-sheet-handle]').boundingBox())!;
  await page.mouse.move(handle.x + handle.width / 2, handle.y + 22);
  await page.mouse.down();
  await page.mouse.move(handle.x + handle.width / 2, handle.y - 100, { steps: 10 });
  await page.mouse.up();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  await expect.poll(() => bootstraps).toBe(1);
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  await expect(page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' })).toBeVisible();
  await openSheet(page);
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  expect(bootstraps).toBe(1);
  expect(details).toBe(2);
  await expect(page).toHaveURL('/');
});

test('handle drag, body scroll and nested Escape have distinct outcomes', async ({ page }) => {
  const detail = await installSheetFixture(page);
  await page.route('**/api/v2/saved-place-cards/*', (route) => json(route, 200, detail));
  await page.goto('/');
  const sheet = await openSheet(page);
  const handle = sheet.locator('[data-sheet-handle]');
  const box = (await handle.boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + 22);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2, box.y - 100, { steps: 10 });
  await page.mouse.up();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  const scroll = sheet.locator('[data-sheet-scroll]').last();
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  await scroll.evaluate((node) => {
    node.scrollTop = 200;
  });
  const scrollBox = (await scroll.boundingBox())!;
  await page.mouse.move(scrollBox.x + 5, scrollBox.y + 30);
  await page.mouse.down();
  await page.mouse.move(scrollBox.x + 5, scrollBox.y + 120, { steps: 8 });
  await page.mouse.up();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await sheet.getByRole('button', { name: '영업시간 전체 보기' }).click();
  await expect(sheet.getByRole('region', { name: '전체 영업시간' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(sheet.getByRole('region', { name: '전체 영업시간' })).toBeHidden();
  await expect(sheet).toHaveAttribute('data-expanded', 'true');
  await page.keyboard.press('Escape');
  await expect(sheet).toHaveAttribute('data-expanded', 'false');
  await page.keyboard.press('Escape');
  await expect(sheet).toHaveCount(0);
});

test('a pending response cannot reopen a collapsed or dismissed sheet', async ({ page }) => {
  const detail = await installSheetFixture(page);
  let finish: (() => void) | undefined;
  let gets = 0;
  const gate = new Promise<void>((resolve) => {
    finish = resolve;
  });
  await page.route('**/api/v2/saved-place-cards/*', async (route) => {
    gets++;
    await gate;
    await json(route, 200, detail).catch(() => undefined);
  });
  await page.goto('/');
  const sheet = await openSheet(page);
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('status')).toBeVisible();
  await sheet.getByRole('button', { name: '접기', exact: true }).click();
  finish?.();
  await expect(sheet).toHaveAttribute('data-expanded', 'false');
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
  expect(gets).toBe(1);
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  let releaseClosed: (() => void) | undefined;
  const closedGate = new Promise<void>((resolve) => {
    releaseClosed = resolve;
  });
  await page.route('**/api/v2/saved-place-cards/*', async (route) => {
    await closedGate;
    await json(route, 200, detail).catch(() => undefined);
  });
  await openSheet(page);
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('status')).toBeVisible();
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  releaseClosed?.();
  await expect(sheet).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible();
});

test('mobile touch drag respects content scrolling and keeps the same detail session', async ({
  browser,
  baseURL,
}) => {
  const context = await browser.newContext({
    baseURL,
    viewport: { width: 390, height: 844 },
    hasTouch: true,
    isMobile: true,
  });
  try {
    await context.route(/^https:\/\/(?:[^/]+\.)?maptiler\.com\//, (route) =>
      route.abort('blockedbyclient'),
    );
    const page = await context.newPage();
    const detail = await installSheetFixture(page);
    let gets = 0;
    await page.route('**/api/v2/saved-place-cards/*', (route) => {
      gets++;
      return json(route, 200, detail);
    });
    const touch = await context.newCDPSession(page);
    const drag = async (x: number, y: number, distance: number, cancel = false) => {
      await touch.send('Input.dispatchTouchEvent', {
        type: 'touchStart',
        touchPoints: [{ x, y, id: 1 }],
      });
      for (let step = 1; step <= 8; step++) {
        await touch.send('Input.dispatchTouchEvent', {
          type: 'touchMove',
          touchPoints: [{ x, y: y + (distance * step) / 8, id: 1 }],
        });
      }
      await touch.send('Input.dispatchTouchEvent', {
        type: cancel ? 'touchCancel' : 'touchEnd',
        touchPoints: [],
      });
    };
    await page.goto('/');
    const sheet = await openSheet(page);
    const handle = sheet.locator('[data-sheet-handle]');
    const summaryBox = (await handle.boundingBox())!;
    await drag(195, summaryBox.y + 22, -120, true);
    await expect(sheet).toHaveAttribute('data-expanded', 'false');
    expect(gets).toBe(0);
    await drag(195, summaryBox.y + 22, -120);
    await expect(sheet).toHaveAttribute('data-expanded', 'true');
    await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeVisible();
    await expect.poll(async () => Math.round((await sheet.boundingBox())!.y)).toBe(0);
    const scroll = sheet.locator('[data-sheet-scroll]').last();
    await scroll.evaluate((node) => {
      node.scrollTop = 220;
    });
    await drag(6, 150, 90);
    await expect(sheet).toHaveAttribute('data-expanded', 'true');
    await expect.poll(() => scroll.evaluate((node) => node.scrollTop)).toBeLessThan(220);
    await scroll.evaluate((node) => {
      node.scrollTop = 0;
    });
    await drag(6, 150, 120);
    await expect(sheet).toHaveAttribute('data-expanded', 'false');
    await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).tap();
    await expect(sheet).toHaveAttribute('data-expanded', 'true');
    expect(gets).toBe(1);
    await sheet.getByRole('button', { name: '장소 시트 닫기' }).tap();
    await expect(sheet).toHaveCount(0);
    await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible();
  } finally {
    await context.close();
  }
});

test('failed detail retries inside the sheet and large text keeps summary actions reachable', async ({
  page,
}) => {
  const detail = await installSheetFixture(page);
  let gets = 0;
  await page.route('**/api/v2/saved-place-cards/*', (route) =>
    ++gets === 1 ? route.fulfill({ status: 500, body: '' }) : json(route, 200, detail),
  );
  await page.setViewportSize({ width: 320, height: 480 });
  await page.goto('/');
  const sheet = await openSheet(page);
  await page.addStyleTag({ content: 'html { font-size: 32px; }' });
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).scrollIntoViewIfNeeded();
  await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
  await expect(sheet.getByRole('alert')).toBeVisible();
  await sheet.getByRole('button', { name: '다시 시도', exact: true }).click();
  await expect(sheet.getByRole('heading', { name: '방문 전에 확인해요' })).toBeAttached();
  await expect(sheet.getByRole('button', { name: '장소 시트 닫기' })).toBeVisible();
  expect(await sheet.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBe(true);
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  await expect(sheet).toHaveCount(0);
});

test('local map keeps a selectable cluster below the acorn zoom without refetching', async ({
  page,
}) => {
  await installSheetFixture(page);
  let mapRequests = 0;
  let detailRequests = 0;
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname;
    if (path === '/api/v2/saved-place-map-pins') mapRequests++;
    if (path.startsWith('/api/v2/saved-place-cards/')) detailRequests++;
  });
  await page.goto('/');
  await expect(page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' })).toBeVisible();
  const bounds = (await page.getByRole('application', { name: '저장한 장소 지도' }).boundingBox())!;
  const x = bounds.x + bounds.width / 2;
  const y = bounds.y + bounds.height / 2;
  const sheet = page.locator('[data-preview-kind="pinned"]');
  await page.mouse.click(x, y);
  await expect(sheet).toBeVisible();
  await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
  await page.locator('.maplibregl-ctrl-zoom-out').click();
  await page.waitForTimeout(400);
  await page.locator('.maplibregl-ctrl-zoom-out').click();
  await page.waitForTimeout(400);
  await page.mouse.click(x, y);
  await expect(sheet).toHaveCount(0);
  await page.waitForTimeout(400);
  await page.mouse.click(x, y);
  await expect(sheet.getByRole('heading', { name: '느린오후' })).toBeVisible();
  expect(mapRequests).toBe(1);
  expect(detailRequests).toBe(0);
});

for (const exit of ['close', 'replace'] as const) {
  test(`manual favorite and visit reads are cancelled on sheet ${exit}`, async ({ page }) => {
    const detail = await installSheetFixture(page);
    const places = [
      savedPlace('149', '느린오후', '86.000000000000000'),
      savedPlace('150', '다음 도토리 카페'),
    ];
    await page.route('**/api/v2/saved-place-map-pins*', (route) =>
      json(route, 200, response(places)),
    );
    await page.addInitScript(() => {
      const original = window.fetch.bind(window);
      const reads: { path: string; aborted: boolean }[] = [];
      Object.assign(window, { sheetReadSignals: reads });
      window.fetch = (input, init) => {
        const path =
          typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
        if (/\/(favorite|visit-state)$/.test(path)) {
          const signal = init?.signal ?? (input instanceof Request ? input.signal : undefined);
          const read = { path, aborted: signal?.aborted ?? false };
          reads.push(read);
          signal?.addEventListener(
            'abort',
            () => {
              read.aborted = true;
            },
            { once: true },
          );
        }
        return original(input, init);
      };
    });
    await page.route('**/api/v2/saved-place-cards/*', (route) => json(route, 200, detail));
    let favorites = 0;
    let visits = 0;
    await page.route('**/api/v2/saved-place-library/cards/*/favorite', (route) => {
      if (++favorites === 1) return route.abort('failed');
    });
    await page.route('**/api/v1/saved-place-cards/*/visit-state', (route) => {
      if (++visits === 1) return route.abort('failed');
    });
    const retrySignals = () =>
      page.evaluate(() => {
        const reads = (
          window as unknown as {
            sheetReadSignals: { path: string; aborted: boolean }[];
          }
        ).sheetReadSignals;
        return ['/favorite', '/visit-state'].map(
          (suffix) => reads.filter((read) => read.path.endsWith(suffix)).at(-1)?.aborted,
        );
      });
    await page.goto('/');
    await page.getByRole('button', { name: '저장 장소 목록 열기, 2곳' }).click();
    await page
      .getByTestId('saved-place-list')
      .getByRole('button', { name: /느린오후/ })
      .click();
    const sheet = page.locator('[data-preview-kind="pinned"]');
    await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
    await page.getByRole('button', { name: '찜 상태 다시 불러오기' }).click();
    await page.getByRole('button', { name: '방문 횟수 다시 불러오기', exact: true }).click();
    await expect.poll(() => favorites).toBe(2);
    await expect.poll(() => visits).toBe(2);
    await sheet.getByRole('button', { name: '접기', exact: true }).click();
    await expect.poll(retrySignals).toEqual([false, false]);
    if (exit === 'close') {
      await sheet.getByRole('button', { name: '장소 시트 닫기' }).click();
      await expect(sheet).toHaveCount(0);
    } else {
      const bounds = (await page
        .getByRole('application', { name: '저장한 장소 지도' })
        .boundingBox())!;
      const pinY = bounds.y + bounds.height * 0.48;
      await expect.poll(async () => (await sheet.boundingBox())!.y).toBeGreaterThan(pinY);
      await page.mouse.click(bounds.x + bounds.width / 2, pinY);
      await expect(sheet.getByRole('heading', { name: '다음 도토리 카페' })).toBeVisible();
      await expect(sheet).toHaveAttribute('data-expanded', 'false');
    }
    await expect.poll(retrySignals).toEqual([true, true]);
    await expect(page).toHaveURL(/\/$/);
  });
}

test('saved acorns and list open a sheet only on selection, never on hover or focus', async ({
  page,
}) => {
  await installAuthenticatedSession(page);
  const places = [
    savedPlace('1', '시청 앞 도토리 카페', '37.566500000000000', ['라떼', '라떼']),
    savedPlace('2', '을지로 전시 라운지', '37.567100000000000', ['전시', '조용한']),
    savedPlace('3', '북극 연구소', '86.000000000000000', []),
  ];
  const mapRequests: string[] = [];
  const forbiddenRequests: string[] = [];
  page.on('request', (request) => {
    const url = new URL(request.url());
    if (url.pathname === '/api/v2/saved-place-map-pins') {
      mapRequests.push(`${request.method()} ${url.pathname}${url.search}`);
    }
    if (
      /^\/api\/v1\/saved-place-cards\/[0-9a-f-]{36}$/.test(url.pathname) ||
      url.pathname === '/place-candidate-selection' ||
      url.hostname.includes('maptiler')
    ) {
      forbiddenRequests.push(
        url.hostname.includes('maptiler') ? 'unexpected provider request' : url.pathname,
      );
    }
  });
  await page.route('**/api/v2/saved-place-map-pins*', (route) =>
    json(route, 200, response(places)),
  );

  await page.goto('/');
  const listTrigger = page.getByRole('button', { name: '저장 장소 목록 열기, 3곳' });
  const preview = page.getByRole('region', { name: '저장 장소 프리뷰' });
  await expect(listTrigger).toBeVisible();
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(0);
  await expect(page.locator('.maplibregl-canvas')).toBeVisible();

  const mapBounds = await page.getByRole('application', { name: '저장한 장소 지도' }).boundingBox();
  expect(mapBounds).not.toBeNull();
  if (mapBounds === null) throw new Error('Saved-place map bounds are unavailable.');
  await page.mouse.move(mapBounds.x + mapBounds.width / 2, mapBounds.y + mapBounds.height * 0.48);
  await expect(preview).toHaveCount(0);
  await expect(listTrigger).toBeVisible();
  await page.mouse.click(mapBounds.x + mapBounds.width / 2, mapBounds.y + mapBounds.height * 0.48);
  await expect(preview).toHaveAttribute('data-preview-kind', 'pinned');
  await expect(preview.getByRole('heading', { name: /시청 앞|을지로/ })).toBeVisible();
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(1);
  await preview.getByRole('button', { name: '장소 시트 닫기' }).click();
  await expect(preview).toHaveCount(0);

  await listTrigger.click();
  const list = page.getByTestId('saved-place-list');
  await expect(list).toBeVisible();
  await expect(list.locator('ul').getByRole('button')).toHaveCount(3);
  await expect(list.getByText('목록에서만 표시')).toBeVisible();
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(1);

  const first = list.getByRole('button', { name: /시청 앞 도토리 카페/ });
  await first.hover();
  await expect(preview).toHaveCount(0);
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(1);
  await first.click();
  await expect(list).toHaveCount(0);
  await expect(preview).toHaveAttribute('data-preview-kind', 'pinned');
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(1);
  await preview.getByRole('button', { name: '장소 시트 닫기' }).click();
  await expect(preview).toHaveCount(0);
  await expect(listTrigger).toBeFocused();

  await listTrigger.click();
  const listOnly = list.getByRole('button', { name: /북극 연구소/ });
  await listOnly.focus();
  await expect(preview).toHaveCount(0);
  await listOnly.press('Enter');
  await expect(list).toHaveCount(0);
  await expect(preview).toHaveAttribute('data-preview-kind', 'pinned');
  await expect(preview.getByText('키워드 없음')).toBeVisible();

  await preview.getByRole('button', { name: '장소 시트 닫기' }).click();
  await listTrigger.click();
  const before = await page.evaluate(() => ({ href: location.href, length: history.length }));
  await list.getByRole('button', { name: /을지로 전시 라운지/ }).press('Space');
  const after = await page.evaluate(() => ({ href: location.href, length: history.length }));
  expect(after).toEqual(before);
  await expect(list).toHaveCount(0);
  await expect(preview).toHaveAttribute('data-preview-kind', 'pinned');
  await expect(preview.getByRole('heading', { name: '을지로 전시 라운지' })).toBeVisible();
  await expect(page.locator('[data-saved-place-panel]')).toHaveCount(1);
  expect(mapRequests).toEqual(['GET /api/v2/saved-place-map-pins']);
  expect(forbiddenRequests).toEqual([]);
  await expect(page.getByText('© MapTiler')).toHaveCount(0);
  await expect(page.getByText('© OpenStreetMap contributors')).toHaveCount(0);
  await expect(page.locator('img[alt="MapTiler"]')).toHaveCount(0);
});

test('a later-page failure exposes no partial places and retry starts at the bare first page', async ({
  page,
}) => {
  await installAuthenticatedSession(page);
  const paths: string[] = [];
  let retrying = false;
  await page.route('**/api/v2/saved-place-map-pins*', async (route) => {
    const url = new URL(route.request().url());
    paths.push(`${url.pathname}${url.search}`);
    if (!retrying && url.search === '') {
      return json(
        route,
        200,
        response(
          Array.from({ length: 100 }, (_, index) =>
            savedPlace((index + 1).toString(16), `부분 장소 ${index + 1}`),
          ),
          'later',
        ),
      );
    }
    if (!retrying) {
      retrying = true;
      return json(route, 503, endpointProblem(), true);
    }
    return json(route, 200, response([savedPlace('999', '재시도로 복구한 장소')]));
  });

  await page.goto('/');
  await expect(page.getByText('저장한 장소를 불러오지 못했어요')).toBeVisible();
  await expect(page.getByTestId('saved-place-list')).toHaveCount(0);
  await page.getByRole('button', { name: '처음부터 다시 불러오기' }).click();
  const listTrigger = page.getByRole('button', { name: '저장 장소 목록 열기, 1곳' });
  await expect(listTrigger).toBeVisible();
  await listTrigger.click();
  await expect(page.getByRole('button', { name: /재시도로 복구한 장소/ })).toBeVisible();
  expect(paths).toEqual([
    '/api/v2/saved-place-map-pins',
    '/api/v2/saved-place-map-pins?cursor=later',
    '/api/v2/saved-place-map-pins',
  ]);
});

test('loading, empty and no-session stay visible and distinct while the basemap remains mounted', async ({
  page,
}) => {
  await installAuthenticatedSession(page);
  let finishMapRequest: (() => void) | null = null;
  const mapGate = new Promise<void>((resolve) => {
    finishMapRequest = resolve;
  });
  await page.route('**/api/v2/saved-place-map-pins', async (route) => {
    await mapGate;
    await json(route, 200, response([]));
  });

  await page.goto('/');
  await expect(page.getByText('저장한 장소를 불러오는 중')).toBeVisible();
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toBeVisible();
  const releaseMapRequest = finishMapRequest as unknown as () => void;
  releaseMapRequest();
  await expect(page.getByText('아직 저장한 장소가 없어요')).toBeVisible();

  const anonymous = await page.context().newPage();
  let anonymousMapRequests = 0;
  anonymous.on('request', (request) => {
    if (new URL(request.url()).pathname === '/api/v2/saved-place-map-pins') {
      anonymousMapRequests += 1;
    }
  });
  await anonymous.route('**/api/v1/auth/bootstrap', (route) =>
    json(route, 200, { ...BOOTSTRAP, channelReady: false }),
  );
  await anonymous.goto('/');
  await expect(anonymous.getByRole('application', { name: '저장한 장소 지도' })).toHaveCount(0);
  await expect(anonymous.getByRole('main')).toBeVisible();
  expect(anonymousMapRequests).toBe(0);
  await anonymous.close();
});

async function privateJson(route: Route, value: unknown, etag?: string) {
  const body = JSON.stringify(value);
  await route.fulfill({
    status: 200,
    contentType: 'application/json',
    body,
    headers: {
      'Content-Length': String(Buffer.byteLength(body)),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...(etag ? { ETag: etag } : {}),
    },
  });
}

for (const embedded of [true, false]) {
  test(`${embedded ? 'sheet' : 'standalone'} preserves favorite unknown retry, visit zero and detail actions`, async ({
    page,
    context,
  }) => {
    const detail = await installSheetFixture(page);
    const cardId = detail.card.id;
    await page.route('**/api/v2/saved-place-cards/*', (route) => json(route, 200, detail));
    let favoriteGets = 0;
    const mutations: { key: string | undefined; match: string | undefined; body: string | null }[] =
      [];
    await page.route('**/api/v2/saved-place-library/cards/*/favorite', async (route) => {
      if (route.request().method() === 'GET') {
        if (++favoriteGets === 1) return route.abort('failed');
        return privateJson(
          route,
          {
            schemaVersion: 'pinpop-saved-place-library-favorite.v1',
            cardId,
            favorite: false,
            revision: 7,
          },
          `"pplc1.${cardId}.7"`,
        );
      }
      const headers = route.request().headers();
      mutations.push({
        key: headers['idempotency-key'],
        match: headers['if-match'],
        body: route.request().postData(),
      });
      if (mutations.length === 1) return route.abort('failed');
      return privateJson(
        route,
        {
          schemaVersion: 'pinpop-saved-place-library-favorite.v1',
          cardId,
          favorite: true,
          revision: 8,
        },
        `"pplc1.${cardId}.8"`,
      );
    });
    let visits = 0;
    await page.route('**/api/v1/saved-place-cards/*/visit-state', (route) => {
      if (++visits === 1) return route.abort('failed');
      return privateJson(route, {
        schemaVersion: 'pinpop-saved-place-visit-state.v1',
        executionStatus: 'PENDING',
        visitCount: 0,
        lastVisitedAt: null,
        nextPlannedForDate: null,
        activePlan: null,
      });
    });
    await page.goto(embedded ? '/' : `/archive/${cardId}`);
    if (embedded) {
      const sheet = await openSheet(page);
      expect(favoriteGets).toBe(0);
      expect(visits).toBe(0);
      await sheet.getByRole('button', { name: '상세 펼치기', exact: true }).click();
    }
    await page.getByRole('button', { name: '찜 상태 다시 불러오기' }).click();
    await page.getByRole('button', { name: '찜하기', exact: true }).click();
    await page.getByRole('button', { name: '찜 변경 결과 다시 확인하기' }).click();
    await expect(page.getByRole('button', { name: '찜 해제' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(mutations).toHaveLength(2);
    expect(mutations[0]).toEqual(mutations[1]);
    expect(mutations[0]!.key).toMatch(/^[0-9a-f-]{36}$/);
    expect(mutations[0]!.match).toBe(`"pplc1.${cardId}.7"`);
    expect(mutations[0]!.body).toBe('{"favorite":true}');
    await page
      .getByRole('button', {
        name: embedded ? '방문 횟수 다시 불러오기' : '방문 횟수 다시 시도',
        exact: true,
      })
      .click();
    await expect(
      page.getByText(embedded ? '방문 횟수 · 0회' : '내 방문 0회', { exact: true }),
    ).toBeVisible();
    await context.grantPermissions(['clipboard-read', 'clipboard-write']);
    await page.getByRole('button', { name: '주소 복사' }).click();
    await expect(page.getByText('주소를 복사했어요', { exact: true })).toBeVisible();
    expect(await page.evaluate(() => navigator.clipboard.readText())).not.toBe('');
    await page.getByRole('button', { name: '공유', exact: true }).click();
    await expect(page.getByText('개발 예정입니다.', { exact: true })).toBeVisible();
    await page.getByRole('button', { name: '더보기', exact: true }).click();
    await expect(page.getByText('개발 예정입니다.', { exact: true })).toBeVisible();
    if (embedded) {
      await page.getByRole('button', { name: '접기', exact: true }).click();
      await page.getByRole('button', { name: '상세 펼치기', exact: true }).click();
      await expect(page.getByRole('button', { name: '찜 해제' })).toHaveAttribute(
        'aria-pressed',
        'true',
      );
      expect(favoriteGets).toBe(2);
      expect(visits).toBe(2);
    }
  });
}

test('root authentication and post-login tutorial gate every map request', async ({ page }) => {
  await installAuthenticatedSession(page);
  let finish: () => void = () => undefined;
  const gate = new Promise<void>((resolve) => {
    finish = resolve;
  });
  await page.route('**/api/v1/auth/bootstrap', async (route) => {
    await gate;
    await json(route, 200, BOOTSTRAP);
  });
  let maps = 0;
  await page.route('**/api/v2/saved-place-map-pins*', (route) => {
    maps++;
    return json(route, 200, response([]));
  });
  await page.goto('/#auth=login-completed');
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toHaveCount(0);
  expect(maps).toBe(0);
  finish();
  await expect(page.getByRole('button', { name: '공유 방법 연습 시작' })).toBeVisible();
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toHaveCount(0);
  expect(maps).toBe(0);
  await page.getByRole('button', { name: '공유 방법 연습 나가기' }).click();
  await expect(page.getByText('아직 저장한 장소가 없어요')).toBeVisible();
  expect(maps).toBe(1);
});

test('policy-required root never mounts the map or reads private places', async ({ page }) => {
  await installAuthenticatedSession(page);
  await page.route('**/api/v1/auth/me', (route) =>
    json(route, 200, { ...ACCOUNT, policyAcceptanceRequired: true }),
  );
  const privateRequests: string[] = [];
  page.on('request', (request) => {
    if (/\/api\/v[12]\/saved-place/.test(request.url())) privateRequests.push(request.url());
  });
  await page.goto('/');
  await expect(
    page.getByRole('checkbox', { name: '이용약관 및 개인정보 처리방침 동의 (필수)' }),
  ).toBeVisible();
  await expect(page.getByRole('application', { name: '저장한 장소 지도' })).toHaveCount(0);
  expect(privateRequests).toEqual([]);
});

test('keeps both independent map recovery actions reachable when renderer and saved places fail', async ({
  page,
}) => {
  await page.setViewportSize({ width: 320, height: 900 });
  await installAuthenticatedSession(page);
  await page.addInitScript(() => {
    const original = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (
      this: HTMLCanvasElement,
      contextId: string,
      ...args: unknown[]
    ) {
      if (contextId.includes('webgl')) return null;
      return Reflect.apply(original, this, [contextId, ...args]);
    } as typeof original;
  });
  let savedRequests = 0;
  await page.route('**/api/v2/saved-place-map-pins*', (route) => {
    savedRequests += 1;
    return json(route, 503, endpointProblem(), true);
  });
  await page.goto('/');
  const rendererRetry = page.getByRole('button', { name: '지도 다시 불러오기', exact: true });
  const savedRetry = page.getByRole('button', { name: '처음부터 다시 불러오기', exact: true });
  await expect(rendererRetry).toBeVisible();
  await expect(savedRetry).toBeVisible();
  const stack = page.getByTestId('map-recovery-stack');
  const cards = await stack.locator(':scope > *').evaluateAll((nodes) =>
    nodes.map((node) => {
      const bounds = node.getBoundingClientRect();
      return { top: bounds.top, bottom: bounds.bottom };
    }),
  );
  expect(cards).toHaveLength(2);
  expect(cards[0]!.bottom).toBeLessThanOrEqual(cards[1]!.top);
  await rendererRetry.click();
  await expect(rendererRetry).toBeVisible();
  expect(savedRequests).toBe(1);
  await savedRetry.click();
  await expect.poll(() => savedRequests).toBe(2);
  await expect(rendererRetry).toBeVisible();
  await expect(savedRetry).toBeVisible();
  await page.evaluate(() => {
    const nodes = [...document.querySelectorAll<HTMLElement>('body *')]
      .filter((node) => !(node instanceof SVGElement))
      .map((node) => ({
        node,
        font: parseFloat(getComputedStyle(node).fontSize),
        line: parseFloat(getComputedStyle(node).lineHeight),
      }));
    nodes.forEach(({ node, font, line }) => {
      if (Number.isFinite(font)) node.style.fontSize = `${font * 2}px`;
      if (Number.isFinite(line)) node.style.lineHeight = `${line * 2}px`;
    });
  });
  for (const action of [rendererRetry, savedRetry]) {
    await action.scrollIntoViewIfNeeded();
    await expect(action).toBeVisible();
    const visible = await action.evaluate((node) => {
      const box = node.getBoundingClientRect();
      return node.contains(
        document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2),
      );
    });
    expect(visible).toBe(true);
  }
});
