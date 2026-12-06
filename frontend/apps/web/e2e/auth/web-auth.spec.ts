import { expect, test, type BrowserContext, type Page, type Route } from '@playwright/test';

const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const ROTATED_CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAE';
const AUTH_PATH = '/api/v1/auth/';
const WEB_ORIGIN = `http://127.0.0.1:${process.env.PINPOP_BROWSER_TEST_PORT ?? 34131}`;
const LIST_CURSOR = `pplq1.k.${'A'.repeat(16)}.${'A'.repeat(103)}`;

const POLICY = {
  termsVersion: 'terms-v1',
  privacyVersion: 'privacy-v1',
  termsPath: '/legal/terms/terms-v1',
  privacyPath: '/legal/privacy/privacy-v1',
};

const BOOTSTRAP = {
  schemaVersion: '1',
  provider: 'kakao',
  enabled: true,
  policy: POLICY,
  channelReady: true,
};

const ACCOUNT = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
};

function problem(code: string, status: number, retryable: boolean) {
  return {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status,
    code,
    retryable,
  };
}

test.beforeEach(async ({ context }) => {
  // Provider navigations use explicit page fixtures; all other non-loopback dispatch is denied.
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === WEB_ORIGIN ? route.continue() : route.abort(),
  );
});

async function json(route: Route, status: number, body: unknown, isProblem = false) {
  await route.fulfill({
    status,
    contentType: isProblem ? 'application/problem+json' : 'application/json',
    headers:
      new URL(route.request().url()).pathname === '/api/v2/saved-place-library' && !isProblem
        ? {
            'Cache-Control': 'private, no-store, max-age=0',
            Pragma: 'no-cache',
            'X-Content-Type-Options': 'nosniff',
          }
        : { 'Cache-Control': 'no-store' },
    body: JSON.stringify(body),
  });
}

async function installCsrf(context: BrowserContext) {
  // Chrome correctly refuses a Secure __Host- cookie over the local HTTP test
  // origin. The server-side cookie contract is covered separately; this actual
  // browser suite injects the script-visible CSRF projection only.
  await context.addInitScript((csrf) => {
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => `__Host-pinpop_csrf=${csrf}`,
      set: () => undefined,
    });
  }, CSRF);
}

async function installMutableCsrf(context: BrowserContext, initial = '') {
  await context.addInitScript((value) => {
    let cookie = value;
    Object.defineProperty(window, '__setPinPopTestCsrf', {
      configurable: true,
      value: (next: string) => {
        cookie = next;
      },
    });
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => cookie,
      set: () => undefined,
    });
  }, initial);
}

async function setPageCsrf(page: import('@playwright/test').Page, value = CSRF) {
  await page.evaluate((csrf) => {
    (
      window as typeof window & {
        __setPinPopTestCsrf: (next: string) => void;
      }
    ).__setPinPopTestCsrf(csrf === '' ? '' : `__Host-pinpop_csrf=${csrf}`);
  }, value);
}

async function openAccountManagement(page: Page, timeout = 8_000) {
  const status = page.getByText('카카오 계정으로 로그인됨', { exact: true });
  const account = page.getByRole('button', { name: '계정 관리', exact: true });
  const restricted = page.getByRole('heading', { name: '변경된 약관 동의', exact: true });
  const tutorialExit = page.getByRole('button', { name: '공유 방법 연습 나가기', exact: true });
  if ((await status.isVisible()) || (await restricted.isVisible())) return;
  await expect(status.or(account).or(tutorialExit).or(restricted)).toBeVisible({ timeout });
  if (await restricted.isVisible()) return;
  if (await tutorialExit.isVisible()) {
    await tutorialExit.click();
    await page.getByRole('link', { name: '내 정보', exact: true }).click();
  }
  if (!(await status.isVisible())) await account.click();
  await expect(status).toBeVisible({ timeout });
}

async function prepareAndConfirmWithdrawal(page: Page) {
  await openAccountManagement(page);
  const checkbox = page.getByRole('checkbox', {
    name: '계정 삭제 결과를 확인했습니다.',
  });
  await checkbox.click();
  await expect(
    page.getByText('현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.'),
  ).toBeVisible();
  await checkbox.check();
}

async function rejectContinuation(route: Route) {
  await json(route, 401, problem('AUTH_SIGNUP_CONTINUATION_INVALID', 401, false), true);
}

test('root authenticates map and preview before any private feature request', async ({
  context,
}) => {
  for (const pathname of ['/', '/url-preview']) {
    const page = await context.newPage();
    const authRequests: string[] = [];
    const beforeAdmission: string[] = [];
    let admitted = false;
    let release!: () => void;
    const account = new Promise<void>((resolve) => {
      release = resolve;
    });
    page.on('request', (request) => {
      const path = new URL(request.url()).pathname;
      if (path.startsWith(AUTH_PATH)) authRequests.push(`${request.method()} ${path}`);
      else if (path.startsWith('/api/') && !admitted) beforeAdmission.push(path);
    });
    await page.route('**/api/v1/auth/**', async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
      if (path.endsWith('/signup-continuations/current')) return rejectContinuation(route);
      if (path.endsWith('/me')) {
        await account;
        return json(route, 200, ACCOUNT);
      }
      return route.abort();
    });
    await page.goto(pathname);
    await expect.poll(() => authRequests.filter((r) => r === 'GET /api/v1/auth/me').length).toBe(1);
    await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
    expect(beforeAdmission).toEqual([]);
    admitted = true;
    release();
    if (pathname === '/') {
      await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible();
    } else {
      await expect(
        page.getByRole('heading', { name: 'Instagram 장소 후보 Preview', exact: true }),
      ).toBeVisible();
      await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
    }
    expect(authRequests).toEqual([
      'GET /api/v1/auth/bootstrap',
      'GET /api/v1/auth/signup-continuations/current',
      'GET /api/v1/auth/me',
    ]);
    await page.close();
  }
});

test('archive authenticates once, loads the private list and never prefetches detail', async ({
  page,
}) => {
  const authRequests: string[] = [];
  const listRequests: string[] = [];
  const detailRequests: string[] = [];
  page.on('request', (request) => {
    const pathname = new URL(request.url()).pathname;
    if (pathname.startsWith(AUTH_PATH)) authRequests.push(`${request.method()} ${pathname}`);
    if (pathname === '/api/v2/saved-place-library') {
      const requestUrl = new URL(request.url());
      listRequests.push(`${request.method()} ${requestUrl.pathname}${requestUrl.search}`);
    }
    if (/^\/archive\/[0-9a-f-]{36}$/.test(pathname)) detailRequests.push(pathname);
  });
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    return route.abort();
  });
  await page.route('**/api/v2/saved-place-library*', (route) => {
    const next = new URL(route.request().url()).searchParams.get('cursor');
    const indexes = next === null ? Array.from({ length: 20 }, (_, i) => i) : [20];
    return json(route, 200, {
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
      library: { activeTotal: 21 },
      counts: { total: 21, pending: 21, thisWeek: 0, visited: 0 },
      items: indexes.map((i) => ({
        cardId:
          i === 20
            ? '20000000-0000-4000-8000-000000000149'
            : `10000000-0000-4000-8000-${String(149 - i).padStart(12, '0')}`,
        displayName: i === 0 ? '핀팝 카페' : i === 20 ? '핀팝 식당' : `합성 보관함 ${i + 1}`,
        region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
        address: {
          ...(new URL(route.request().url()).searchParams.get('includeUserConfirmed') === 'true'
            ? { kind: 'KAKAO' }
            : {}),
          displayLabel: '서울특별시 마포구 월드컵로 1',
          road: '서울특별시 마포구 월드컵로 1',
          lot: '서울 마포구 합정동 1',
        },
        category: {
          displayLabel: '카페',
          name: '음식점 > 카페',
          groupCode: 'CE7',
          groupName: '카페',
        },
        lastSavedAt: new Date(Date.UTC(2026, 0, 3, 3, 4, 5, 123) - i * 1000)
          .toISOString()
          .replace('Z', '000Z'),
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
      page: { limit: 20, nextCursor: next === null ? LIST_CURSOR : null },
    });
  });

  await page.goto('/archive');
  const card = page.getByRole('link', {
    name: '핀팝 카페, 서울특별시 마포구 월드컵로 1 상세 보기',
  });
  await expect(card).toBeVisible();
  await expect(card).toHaveAttribute('href', '/archive/10000000-0000-4000-8000-000000000149');
  await page
    .getByRole('link', { name: '합성 보관함 20, 서울특별시 마포구 월드컵로 1 상세 보기' })
    .scrollIntoViewIfNeeded();
  await expect(page.getByText('핀팝 식당')).toBeVisible();
  await expect(page.getByRole('heading', { name: '보관함' })).toBeVisible();
  await expect(page.getByText('가져오기')).toHaveCount(0);
  expect(authRequests).toEqual([
    'GET /api/v1/auth/bootstrap',
    'GET /api/v1/auth/signup-continuations/current',
    'GET /api/v1/auth/me',
  ]);
  expect(listRequests).toEqual([
    'GET /api/v2/saved-place-library?category=ALL&favoriteOnly=false&execution=ALL&sort=RECENT&limit=20',
    `GET /api/v2/saved-place-library?category=ALL&favoriteOnly=false&execution=ALL&sort=RECENT&cursor=${LIST_CURSOR}&limit=20`,
  ]);
  expect(detailRequests).toEqual([]);
});

test('archive keeps cleanup-only auth failures terminal without inventing login', async ({
  page,
}) => {
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    return route.abort();
  });
  await page.route('**/api/v2/saved-place-library*', (route) =>
    json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true),
  );

  await page.goto('/archive');
  await expect(
    page.getByRole('heading', { name: '로그인 보안 확인에 실패했습니다', exact: true }),
  ).toBeVisible();
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '로그인' })).toHaveCount(0);
  await expect(page.getByText('로그인이 필요해요.')).toHaveCount(0);
});

test('native fallback is raw, fragment-blind and script-free', async ({ page }) => {
  const response = await page.goto('/auth/kakao/native#private-fragment');
  expect(response?.status()).toBe(200);
  expect(response?.headers()['content-type']).toBe('text/html; charset=utf-8');
  expect(response?.headers()['cache-control']).toBe('no-store');
  expect(response?.headers().pragma).toBe('no-cache');
  expect(response?.headers()['referrer-policy']).toBe('no-referrer');
  expect(response?.headers()['content-security-policy']).toBe("default-src 'none'");
  await expect(page.getByRole('heading', { name: 'PinPop 앱으로 돌아가 주세요' })).toBeVisible();
  await expect(page.locator('script')).toHaveCount(0);
  expect(await page.locator('body').textContent()).not.toContain('private-fragment');
});

test('loopback edge emulator rejects non-local and server-like request surfaces', async ({
  request,
}) => {
  const wrongHost = await request.get(`${WEB_ORIGIN}/`, {
    headers: { Host: 'non-loopback.invalid' },
  });
  expect(wrongHost.status()).toBe(421);

  const post = await request.post(`${WEB_ORIGIN}/`);
  expect(post.status()).toBe(405);
  expect(post.headers().allow).toBe('GET, HEAD');

  const api = await request.get(`${WEB_ORIGIN}/api/v1/auth/bootstrap`);
  expect(api.status()).toBe(404);
  expect(api.headers()['access-control-allow-origin']).toBeUndefined();

  const traversal = await request.get(`${WEB_ORIGIN}/%2e%2e%2fpackage.json`);
  expect(traversal.status()).toBe(404);
  expect(traversal.headers()['access-control-allow-origin']).toBeUndefined();
});

test('root entry drops arbitrary query and invalid fragment on every static page', async ({
  page,
}) => {
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      return json(route, 200, { ...BOOTSTRAP, channelReady: false });
    }
    return route.abort();
  });

  for (const [entry, expected] of [
    ['/', '/'],
    ['/archive', '/archive'],
    ['/queue', '/queue'],
    ['/me', '/me'],
    ['/place-candidate-selection', '/place-candidate-selection'],
    ['/url-preview', '/url-preview'],
  ] as const) {
    await page.goto(`${entry}?code=discarded#auth=%63ancelled`);
    await expect(page).toHaveURL(expected);
  }
});

test('root activation consumes a sanitized callback once and reload never replays it', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let bootstrapCalls = 0;
  let continuationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/#auth=cancelled');
  await expect(page).toHaveURL('/');
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
  expect(bootstrapCalls).toBe(1);
  expect(continuationCalls).toBe(0);

  await page.reload();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toHaveCount(0);
  expect(bootstrapCalls).toBe(2);
  expect(continuationCalls).toBe(1);
});

test('archive callback is consumed by root without private reads and does not replay on /me', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let bootstrapCalls = 0;
  let continuationCalls = 0;
  let meCalls = 0;
  const privateReads: string[] = [];
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname;
    if (path.startsWith('/api/') && !path.startsWith(AUTH_PATH)) privateReads.push(path);
  });
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/archive#auth=cancelled');
  await expect(page).toHaveURL('/archive');
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  expect(bootstrapCalls).toBe(1);
  expect(continuationCalls).toBe(0);
  expect(meCalls).toBe(0);

  expect(privateReads).toEqual([]);
  await page.goto('/me');
  await expect(page).toHaveURL('/me');
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toHaveCount(0);
  expect(bootstrapCalls).toBe(2);
  expect(continuationCalls).toBe(1);
  // Refresh recovery performs its own access probe before the single refresh.
  expect(meCalls).toBe(2);
  expect(privateReads).toEqual([]);
});

test('anonymous /me has the exact accessible CTA and validates the opaque Kakao URL', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  const authRequests: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    authRequests.push(`${request.method()} ${pathname}`);
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) {
      expect(await request.postDataJSON()).toEqual({ channel: 'web', returnTarget: 'me' });
      await new Promise((resolve) => setTimeout(resolve, 100));
      return json(route, 201, {
        authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?opaque_wire=kept',
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    return route.abort();
  });
  await page.route('https://kauth.kakao.com/**', (route) =>
    route.fulfill({ status: 200, contentType: 'text/html', body: '<h1>Kakao</h1>' }),
  );

  await page.goto('/me');
  const heading = page.getByRole('heading', { name: '저장해 둔 그곳, 이제 가볼까요?' });
  const brand = page.getByLabel('DotoLink', { exact: true });
  const login = page.getByRole('button', { name: '카카오로 시작하기' });
  const main = page.locator('#main-content');
  const surface = page.locator('section[aria-labelledby="auth-heading"]');
  await expect(brand).toBeVisible();
  await expect(login).toBeVisible();
  await expect(heading).toBeFocused();
  const brandBox = await brand.boundingBox();
  const loginBox = await login.boundingBox();
  const mainBox = await main.boundingBox();
  const surfaceBox = await surface.boundingBox();
  const viewport = page.viewportSize();
  expect(loginBox?.height).toBeGreaterThanOrEqual(44);
  expect(brandBox?.y).toBeLessThan(loginBox?.y ?? 0);
  expect(loginBox?.y).toBeGreaterThan((viewport?.height ?? 0) * 0.55);
  expect(surfaceBox?.height).toBeGreaterThan((mainBox?.height ?? 0) - 2);
  expect(surfaceBox!.x).toBeGreaterThanOrEqual(mainBox!.x);
  expect(surfaceBox!.x + surfaceBox!.width).toBeLessThanOrEqual(mainBox!.x + mainBox!.width);
  expect(surfaceBox!.width).toBeLessThanOrEqual(390);
  expect(
    Math.abs((surfaceBox?.x ?? 0) + (surfaceBox?.width ?? 0) / 2 - (viewport?.width ?? 0) / 2),
  ).toBeLessThanOrEqual(1);
  expect(
    await surface.evaluate((element) => ({
      borderRadius: getComputedStyle(element).borderRadius,
      boxShadow: getComputedStyle(element).boxShadow,
    })),
  ).toEqual({ borderRadius: '0px', boxShadow: 'none' });
  expect(await login.evaluate((button) => getComputedStyle(button).backgroundColor)).toBe(
    'rgb(254, 229, 0)',
  );
  await page.setViewportSize({ width: 320, height: 560 });
  await page.evaluate(() => {
    const metrics = [...document.querySelectorAll<HTMLElement>('body *')]
      .filter((node) => !(node instanceof SVGElement))
      .map((node) => ({
        node,
        font: Number.parseFloat(getComputedStyle(node).fontSize),
        line: Number.parseFloat(getComputedStyle(node).lineHeight),
      }));
    for (const { node, font, line } of metrics) {
      if (Number.isFinite(font)) node.style.fontSize = `${font * 2}px`;
      if (Number.isFinite(line)) node.style.lineHeight = `${line * 2}px`;
    }
  });
  await login.scrollIntoViewIfNeeded();
  await expect(login).toBeInViewport();
  expect((await login.boundingBox())!.height).toBeGreaterThanOrEqual(44);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await heading.focus();
  for (
    let i = 0;
    i < 8 && !(await login.evaluate((node) => node === document.activeElement));
    i++
  ) {
    await page.keyboard.press('Tab');
  }
  await expect(login).toBeFocused();
  await login.evaluate((button) => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
  await expect(page).toHaveURL('https://kauth.kakao.com/oauth/authorize?opaque_wire=kept');
  expect(authRequests.filter((value) => value.endsWith('/kakao/login-attempts'))).toHaveLength(1);
});

test('locally missing anonymous CSRF is repaired by bootstrap before one login request', async ({
  context,
  page,
}) => {
  await installMutableCsrf(context);
  let bootstrapCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      if (bootstrapCalls === 2) await setPageCsrf(page);
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/kakao/login-attempts')) {
      loginCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      return json(route, 201, {
        authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?csrf_repaired=1',
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    return route.abort();
  });
  await page.route('https://kauth.kakao.com/**', (route) =>
    route.fulfill({ status: 200, contentType: 'text/html', body: '<h1>Kakao</h1>' }),
  );

  await page.goto('/me#auth=cancelled');
  await page.getByRole('button', { name: '카카오로 시작하기' }).click();
  await expect(page).toHaveURL('https://kauth.kakao.com/oauth/authorize?csrf_repaired=1');
  expect(bootstrapCalls).toBe(2);
  expect(loginCalls).toBe(1);
});

test('callback entry is sanitized before App Router capture and never revived', async ({
  context,
  page,
}) => {
  await context.addInitScript(() => {
    const events: Array<{
      method: 'push' | 'replace';
      beforeClean: boolean;
      targetClean: boolean;
    }> = [];
    Object.defineProperty(window, '__pinpopHistoryEvents', { value: events });
    const record = (
      method: 'push' | 'replace',
      original: History['pushState'] | History['replaceState'],
    ) =>
      function (data: unknown, unused: string, url?: string | URL | null) {
        const target =
          url === undefined || url === null ? window.location : new URL(url, location.href);
        events.push({
          method,
          beforeClean: location.search === '' && location.hash === '',
          targetClean: target.search === '' && target.hash === '',
        });
        original(data, unused, url);
      };
    history.replaceState = record('replace', history.replaceState.bind(history));
    history.pushState = record('push', history.pushState.bind(history));
  });
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me?discarded=1#auth=cancelled');
  await expect(page).toHaveURL('/me');
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  await page.evaluate(() => history.pushState(null, '', '/'));
  await expect(page).toHaveURL('/');
  await page.evaluate(() => history.pushState(null, '', '/me'));
  await expect(page).toHaveURL('/me');

  const events = await page.evaluate(
    () =>
      (
        window as typeof window & {
          __pinpopHistoryEvents: Array<{
            method: 'push' | 'replace';
            beforeClean: boolean;
            targetClean: boolean;
          }>;
        }
      ).__pinpopHistoryEvents,
  );
  expect(events[0]).toEqual({ method: 'replace', beforeClean: false, targetClean: true });
  expect(events.slice(1).every((event) => event.beforeClean && event.targetClean)).toBe(true);
});

test('callback outcome is removed before work and no credential enters DOM or storage', async ({
  page,
}) => {
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    return route.abort();
  });

  await page.goto('/me#auth=cancelled');
  await expect(page).toHaveURL('/me');
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  const documentText = await page.locator('body').textContent();
  expect(documentText).not.toMatch(/(?:^|[?&])(code|state)=/);
  expect(await page.evaluate(() => JSON.stringify({ ...localStorage }))).not.toContain('cancelled');
  expect(await page.evaluate(() => JSON.stringify({ ...sessionStorage }))).not.toContain(
    'cancelled',
  );
});

test('callback outcomes survive one bootstrap transport failure after fragment removal', async ({
  page,
}) => {
  const scenarios = [
    { outcome: 'cancelled', copy: '카카오 로그인을 취소했습니다.' },
    { outcome: 'deletion-pending', copy: '계정 삭제 처리 중' },
    { outcome: 'terminal-error', copy: '카카오 로그인을 완료하지 못했습니다' },
  ] as const;
  let failNextBootstrap = true;
  let bootstrapCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (!pathname.endsWith('/bootstrap')) return route.abort();
    bootstrapCalls += 1;
    if (failNextBootstrap) {
      failNextBootstrap = false;
      return route.abort('failed');
    }
    return json(route, 200, BOOTSTRAP);
  });

  for (const scenario of scenarios) {
    failNextBootstrap = true;
    await page.goto('about:blank');
    await page.goto(`/me#auth=${scenario.outcome}`);
    await expect(page).toHaveURL('/me');
    await expect(
      page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.'),
    ).toBeVisible();
    await page.getByRole('button', { name: '다시 시도' }).click();
    await expect(page.getByText(scenario.copy)).toBeVisible();
  }

  expect(bootstrapCalls).toBe(scenarios.length * 2);
});

test('terminal callback is shown before an explicit retry recovers an ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let continuationCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=terminal-error');
  await expect(page.getByText('카카오 로그인을 완료하지 못했습니다')).toBeVisible();
  expect(continuationCalls).toBe(0);
  expect(meCalls).toBe(0);

  await page.getByRole('button', { name: '처음부터 다시 확인' }).click();
  await openAccountManagement(page);
  expect(continuationCalls).toBe(1);
  expect(meCalls).toBe(1);
});

test('credential-like /me query is removed by the root entry before hydration', async ({
  page,
}) => {
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me?code=private-provider-code&state=private-oauth-state');
  await expect(page).toHaveURL('/me');
  const documentText = await page.locator('body').textContent();
  expect(documentText).not.toContain('private-provider-code');
  expect(documentText).not.toContain('private-oauth-state');
});

test('client navigation retains one root Auth activation and reload revalidates the session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let accountAvailable = true;
  let bootstrapCalls = 0;
  let continuationCalls = 0;
  let meCalls = 0;
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return accountAvailable
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '마이페이지로 돌아가기' }).click();
  await page.getByRole('link', { name: '지도' }).click();
  await expect(page).toHaveURL('/');
  accountAvailable = false;
  await page.getByRole('link', { name: '내 정보' }).click();

  await openAccountManagement(page);
  expect(bootstrapCalls).toBe(1);
  expect(continuationCalls).toBe(1);
  expect(meCalls).toBe(1);
  expect(refreshCalls).toBe(0);

  await page.reload();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  expect(bootstrapCalls).toBe(2);
  expect(continuationCalls).toBe(2);
  expect(meCalls).toBe(3);
  expect(refreshCalls).toBe(1);
});

test('a superseded document boot cannot overwrite the latest root auth activation', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let bootstrapCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      if (bootstrapCalls === 1) {
        await new Promise((resolve) => setTimeout(resolve, 300));
        return json(route, 200, { ...BOOTSTRAP, channelReady: false });
      }
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    return route.abort();
  });

  await page.goto('/me');
  await expect.poll(() => bootstrapCalls).toBe(1);
  await page.goto('/me');
  await openAccountManagement(page);
  await page.waitForTimeout(400);

  await openAccountManagement(page);
  expect(bootstrapCalls).toBe(2);
});

test('pending signup shows unchecked policy and completes without a second OAuth', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  const completionBodies: unknown[] = [];
  let bootstrapCalls = 0;
  let meCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionBodies.push(await request.postDataJSON());
      if (completionBodies.length === 1) {
        return json(route, 403, problem('AUTH_CSRF_INVALID', 403, true), true);
      }
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  const checkbox = page.getByRole('checkbox');
  const submit = page.getByRole('button', { name: '동의하고 계속' });
  await expect(
    page.getByRole('heading', { name: '시작하기 전에 약관을 확인해 주세요' }),
  ).toBeVisible();
  await expect(checkbox).not.toBeChecked();
  await expect(submit).toBeDisabled();
  await checkbox.check();
  await submit.evaluate((button) => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
  await openAccountManagement(page);
  expect(completionBodies).toEqual([
    {
      channel: 'web',
      policyAcceptance: {
        termsVersion: 'terms-v1',
        privacyVersion: 'privacy-v1',
        accepted: true,
      },
    },
    {
      channel: 'web',
      policyAcceptance: {
        termsVersion: 'terms-v1',
        privacyVersion: 'privacy-v1',
        accepted: true,
      },
    },
  ]);
  expect(bootstrapCalls).toBe(2);
  expect(meCalls).toBe(0);
  expect(loginCalls).toBe(0);
});

test('locally missing signup CSRF is repaired by bootstrap before one completion request', async ({
  context,
  page,
}) => {
  await installMutableCsrf(context);
  let bootstrapCalls = 0;
  let completionCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      if (bootstrapCalls === 2) await setPageCsrf(page);
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox', { name: '이용약관 및 개인정보 처리방침 동의 (필수)' }).check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(bootstrapCalls).toBe(2);
  expect(completionCalls).toBe(1);
});

test('pending signup cancel closes only the continuation with one guarded request', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let cancelCalls = 0;
  let completionCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      expect(await request.postDataJSON()).toEqual({ channel: 'web' });
      await new Promise((resolve) => setTimeout(resolve, 100));
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/signup-continuations/complete')) completionCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  const cancel = page.getByRole('button', { name: '가입 취소' });
  await cancel.evaluate((button) => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  expect(cancelCalls).toBe(1);
  expect(completionCalls).toBe(0);
});

test('successful signup cancel restores an ambient authenticated session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let cancelCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await openAccountManagement(page);
  expect(cancelCalls).toBe(1);
  expect(meCalls).toBe(1);
});

test('signup cancel expiry race keeps the typed expired recovery state', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let cancelCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return json(route, 410, problem('AUTH_SIGNUP_CONTINUATION_EXPIRED', 410, false), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await expect(page.getByText('가입 확인 시간이 만료되었습니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  expect(cancelCalls).toBe(1);
});

test('signup cancel does not retry when pre-dispatch CSRF bootstrap loses its response', async ({
  context,
  page,
}) => {
  await installMutableCsrf(context);
  let bootstrapCalls = 0;
  let cancelCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      if (bootstrapCalls === 1) return json(route, 200, BOOTSTRAP);
      return route.abort('failed');
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  await expect(page.getByRole('button', { name: '다시 시도' })).toBeVisible();
  expect(bootstrapCalls).toBe(2);
  expect(cancelCalls).toBe(0);
});

test('signup cancel response loss retries the same context once when the first request was not committed', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let cancelCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      expect(await request.postDataJSON()).toEqual({ channel: 'web' });
      if (cancelCalls === 1) return route.abort('failed');
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await openAccountManagement(page);
  expect(cancelCalls).toBe(2);
  expect(meCalls).toBe(1);
});

test('signup cancel response loss recovers the ambient session when the first request committed', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let cancelCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      expect(await request.postDataJSON()).toEqual({ channel: 'web' });
      if (cancelCalls === 1) return route.abort('failed');
      return json(route, 409, problem('AUTH_SIGNUP_CONTINUATION_REPLAYED', 409, false), true);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await openAccountManagement(page);
  expect(cancelCalls).toBe(2);
  expect(meCalls).toBe(1);
});

test('signup cancel stops after one bounded response-loss retry', async ({ context, page }) => {
  await installCsrf(context);
  let cancelCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return route.abort('failed');
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  await expect(page.getByRole('button', { name: '다시 시도' })).toBeVisible();
  expect(cancelCalls).toBe(2);
});

test('signup cancel does not replay an observed 503 response', async ({ context, page }) => {
  await installCsrf(context);
  let cancelCalls = 0;
  let currentCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return route.fulfill({ status: 503 });
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('button', { name: '가입 취소' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  await expect(page.getByRole('button', { name: '다시 시도' })).toBeVisible();
  expect(cancelCalls).toBe(1);
  expect(currentCalls).toBe(1);
  expect(meCalls).toBe(0);
});

test('observed signup 429 respects backoff without response-loss replay', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let completeCalls = 0;
  let currentCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      return route.fulfill({ status: 429, headers: { 'Retry-After': '60' } });
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await expect(page.getByRole('checkbox')).toBeVisible();
  const mountedAt = await page.evaluate(() => Date.now());
  await page.evaluate(
    (advancedNow) => {
      Date.now = () => advancedNow;
    },
    mountedAt + 10 * 60 * 1_000,
  );
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(
    page.getByRole('status').filter({
      hasText: '서버가 요청한 대기 시간을 지키고 있습니다.',
    }),
  ).toHaveText('서버가 요청한 대기 시간을 지키고 있습니다. 잠시 후 다시 시도해 주세요.');
  await expect(page.getByRole('button', { name: '잠시 후 다시 시도' })).toBeDisabled();
  await page.evaluate(
    (advancedNow) => {
      Date.now = () => advancedNow;
      window.dispatchEvent(new Event('focus'));
    },
    mountedAt + 10 * 60 * 1_000 + 30 * 1_000,
  );
  await expect(
    page.getByRole('status').filter({
      hasText: '서버가 요청한 대기 시간을 지키고 있습니다.',
    }),
  ).not.toContainText(/\d+초/);
  await expect(page.getByRole('button', { name: '잠시 후 다시 시도' })).toBeDisabled();
  await page.evaluate(
    (advancedNow) => {
      Date.now = () => advancedNow;
      window.dispatchEvent(new Event('focus'));
    },
    mountedAt + 10 * 60 * 1_000 + 61 * 1_000,
  );
  await expect(
    page.getByRole('status').filter({ hasText: '이제 다시 시도할 수 있습니다.' }),
  ).toHaveText('이제 다시 시도할 수 있습니다.');
  await expect(page.getByRole('button', { name: '다시 시도' })).toBeEnabled();
  expect(completeCalls).toBe(1);
  expect(currentCalls).toBe(1);
  expect(meCalls).toBe(0);
});

test('response-unknown signup preserves a later policy-stale outcome and focus', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  let completeCalls = 0;
  let meCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      const version = currentCalls < 3 ? 'v1' : 'v2';
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: {
          termsVersion: `terms-${version}`,
          privacyVersion: `privacy-${version}`,
          termsPath: `/legal/terms/terms-${version}`,
          privacyPath: `/legal/privacy/privacy-${version}`,
        },
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      if (completeCalls === 1) return route.abort('failed');
      return json(route, 409, problem('AUTH_POLICY_VERSION_STALE', 409, true), true);
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();
  await expect(page.getByText('약관이 변경되었습니다.')).toBeVisible();
  await expect(page.getByRole('checkbox')).not.toBeChecked();
  await expect(
    page.getByRole('heading', { name: '시작하기 전에 약관을 확인해 주세요' }),
  ).toBeFocused();
  await expect(page.getByRole('link', { name: '이용약관 보기' })).toHaveAttribute(
    'href',
    `${WEB_ORIGIN}/legal/terms/terms-v2`,
  );
  expect(completeCalls).toBe(2);
  expect(meCalls).toBe(0);
});

test('policy reload closure race keeps the typed closed recovery state', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      if (currentCalls === 1) {
        return json(route, 200, {
          schemaVersion: '1',
          state: 'signup-policy-required',
          policy: POLICY,
          expiresAt: '2026-08-21T23:59:59Z',
        });
      }
      return json(route, 409, problem('AUTH_SIGNUP_CONTINUATION_REPLAYED', 409, false), true);
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 409, problem('AUTH_POLICY_VERSION_STALE', 409, true), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(page.getByText('이전 가입 확인은 더 이상 사용할 수 없습니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  expect(currentCalls).toBe(2);
});

test('policy reload replayable race converges through the stored completion response', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  let completeCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      return json(
        route,
        200,
        currentCalls === 1
          ? {
              schemaVersion: '1',
              state: 'signup-policy-required',
              policy: POLICY,
              expiresAt: '2026-08-21T23:59:59Z',
            }
          : {
              schemaVersion: '1',
              state: 'signup-completion-replayable',
              replayExpiresAt: '2026-08-21T23:59:59Z',
            },
      );
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      if (completeCalls === 1) {
        return json(route, 409, problem('AUTH_POLICY_VERSION_STALE', 409, true), true);
      }
      expect(await request.postDataJSON()).toEqual({ channel: 'web', mode: 'replay' });
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(currentCalls).toBe(2);
  expect(completeCalls).toBe(2);
});

test('an observed concurrent signup closure recovers the ambient winner session', async ({
  context,
}) => {
  await installCsrf(context);
  let completed = false;
  let completeCalls = 0;
  let meCalls = 0;
  let refreshCalls = 0;
  let loginCalls = 0;
  await context.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      if (!completed) {
        completed = true;
        return json(route, 200, ACCOUNT);
      }
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return completed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) refreshCalls += 1;
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  const winner = await context.newPage();
  const loser = await context.newPage();
  await Promise.all([
    winner.goto('/me#auth=signup-policy-required'),
    loser.goto('/me#auth=signup-policy-required'),
  ]);
  await winner.getByRole('checkbox').check();
  await winner.getByRole('button', { name: '동의하고 계속' }).click();
  await openAccountManagement(winner);

  await loser.getByRole('checkbox').check();
  await loser.getByRole('button', { name: '동의하고 계속' }).click();
  await openAccountManagement(loser);

  expect(completeCalls).toBe(2);
  expect(meCalls).toBe(1);
  expect(refreshCalls).toBe(0);
  expect(loginCalls).toBe(0);
});

test('an observed signup closure keeps its fallback only after ambient recovery is absent', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let completeCalls = 0;
  let meCalls = 0;
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(page.getByText('이전 가입 확인은 더 이상 사용할 수 없습니다.')).toBeVisible();
  expect(completeCalls).toBe(1);
  expect(meCalls).toBe(2);
  expect(refreshCalls).toBe(1);
});

test('response-unknown signup probes the delivered session after continuation invalidation', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  let completeCalls = 0;
  let meCalls = 0;
  let refreshCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      if (currentCalls === 1) {
        return json(route, 200, {
          schemaVersion: '1',
          state: 'signup-policy-required',
          policy: POLICY,
          expiresAt: '2026-08-21T23:59:59Z',
        });
      }
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      return route.abort('failed');
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/session/refresh')) refreshCalls += 1;
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(currentCalls).toBe(2);
  expect(completeCalls).toBe(1);
  expect(meCalls).toBe(1);
  expect(refreshCalls).toBe(0);
  expect(loginCalls).toBe(0);
});

test('response-unknown replay probes R22 with the preserved refresh request before fresh login', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  let completeCalls = 0;
  let meCalls = 0;
  let refreshCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      return json(
        route,
        200,
        currentCalls === 1
          ? {
              schemaVersion: '1',
              state: 'signup-policy-required',
              policy: POLICY,
              expiresAt: '2026-08-21T23:59:59Z',
            }
          : {
              schemaVersion: '1',
              state: 'signup-completion-replayable',
              replayExpiresAt: '2026-08-21T23:59:59Z',
            },
      );
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completeCalls += 1;
      if (completeCalls === 1) return route.abort('failed');
      return json(route, 409, problem('AUTH_SIGNUP_CONTINUATION_REPLAYED', 409, false), true);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      expect(request.headers()['x-pinpop-refresh-request-id']).toMatch(/^pp_rq_v1\./);
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(completeCalls).toBe(2);
  expect(meCalls).toBe(2);
  expect(refreshCalls).toBe(1);
  expect(loginCalls).toBe(0);
});

test('response-unknown closed continuation offers fresh login only after access and refresh are absent', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      currentCalls += 1;
      if (currentCalls === 1) {
        return json(route, 200, {
          schemaVersion: '1',
          state: 'signup-policy-required',
          policy: POLICY,
          expiresAt: '2026-08-21T23:59:59Z',
        });
      }
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/signup-continuations/complete')) return route.abort('failed');
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  expect(loginCalls).toBe(0);
});

test('signup policy links bind to the current loopback origin', async ({ context, page }) => {
  await installCsrf(context);
  let cancelCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('http://127.0.0.1:34131/me#auth=signup-policy-required');
  await expect(
    page.getByRole('heading', { name: '시작하기 전에 약관을 확인해 주세요' }),
  ).toBeVisible();
  await expect(page.getByRole('link', { name: '이용약관 보기' })).toHaveAttribute(
    'href',
    `${WEB_ORIGIN}/legal/terms/terms-v1`,
  );
  await expect(page.getByRole('button', { name: '동의하고 계속' })).toBeVisible();
  await page.getByRole('button', { name: '가입 취소' }).click();
  await expect(page.getByText('카카오 로그인을 취소했습니다.')).toBeVisible();
  expect(cancelCalls).toBe(1);
});

test('replayable continuation performs one replay without rendering consent', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  const completionBodies: unknown[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionBodies.push(await request.postDataJSON());
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await expect(page.getByText('시작하기 전에 약관을 확인해 주세요')).toHaveCount(0);
  expect(completionBodies).toEqual([{ channel: 'web', mode: 'replay' }]);
});

test('signup completion account-disabled preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 401, problem('AUTH_ACCOUNT_DISABLED', 401, false), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(loginCalls).toBe(0);
});

test('signup replay account-disabled preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 401, problem('AUTH_ACCOUNT_DISABLED', 401, false), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(loginCalls).toBe(0);
});

test('signup account-disabled becomes terminal only when the ambient session is absent', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 401, problem('AUTH_ACCOUNT_DISABLED', 401, false), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await expect(page.getByRole('heading', { name: '사용할 수 없는 계정입니다' })).toBeVisible();
  expect(loginCalls).toBe(0);
});

test('signup completion tombstone preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(loginCalls).toBe(0);
});

test('signup replay tombstone preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(loginCalls).toBe(0);
});

test('signup current tombstone preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(loginCalls).toBe(0);
});

test('signup tombstone falls back to deletion-pending when ambient credentials are absent', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(loginCalls).toBe(0);
});

test('signup tombstone remains deletion-pending when the ambient probe sees the tombstone', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/session/refresh')) refreshCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(refreshCalls).toBe(0);
});

test('signup completion pre-fence preserves an authenticated ambient session', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let completionCalls = 0;
  let meCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionCalls += 1;
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await openAccountManagement(page);
  expect(completionCalls).toBe(1);
  expect(meCalls).toBe(1);
  expect(loginCalls).toBe(0);
});

test('signup completion pre-fence starts fresh login with the first recovery click', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let continuationCalls = 0;
  let completionCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionCalls += 1;
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) {
      loginCalls += 1;
      return json(route, 201, {
        authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?fresh_after_prefence=1',
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    return route.abort();
  });
  await page.route('https://kauth.kakao.com/**', (route) =>
    route.fulfill({ status: 200, contentType: 'text/html', body: '<h1>Kakao</h1>' }),
  );

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(loginCalls).toBe(0);
  await page.getByRole('button', { name: '다시 시도' }).click();
  await expect(page).toHaveURL('https://kauth.kakao.com/oauth/authorize?fresh_after_prefence=1');
  expect(continuationCalls).toBe(1);
  expect(completionCalls).toBe(1);
  expect(loginCalls).toBe(1);
});

test('signup replay dependency failure preserves the replay state', async ({ context, page }) => {
  await installCsrf(context);
  let replayCalls = 0;
  let meCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      replayCalls += 1;
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(replayCalls).toBe(1);
  expect(meCalls).toBe(0);
  expect(loginCalls).toBe(0);
});

test('response-unknown completion pre-fence keeps the one-click fresh-login recovery', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let continuationCalls = 0;
  let completionCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return json(
        route,
        200,
        continuationCalls === 1
          ? {
              schemaVersion: '1',
              state: 'signup-policy-required',
              policy: POLICY,
              expiresAt: '2026-08-21T23:59:59Z',
            }
          : {
              schemaVersion: '1',
              state: 'signup-policy-required',
              policy: POLICY,
              expiresAt: '2026-08-21T23:59:59Z',
            },
      );
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      completionCalls += 1;
      if (completionCalls === 1) return route.abort('failed');
      expect(await request.postDataJSON()).not.toHaveProperty('mode');
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/kakao/login-attempts')) {
      loginCalls += 1;
      return json(route, 201, {
        authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?fresh_after_unknown=1',
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    return route.abort();
  });
  await page.route('https://kauth.kakao.com/**', (route) =>
    route.fulfill({ status: 200, contentType: 'text/html', body: '<h1>Kakao</h1>' }),
  );

  await page.goto('/me#auth=signup-policy-required');
  await page.getByRole('checkbox').check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  await page.getByRole('button', { name: '다시 시도' }).click();
  await expect(page).toHaveURL('https://kauth.kakao.com/oauth/authorize?fresh_after_unknown=1');
  expect(continuationCalls).toBe(2);
  expect(completionCalls).toBe(2);
  expect(loginCalls).toBe(1);
});

test('read-only continuation and cancel 503 remain ordinary retryable failures', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let currentFailure = true;
  let cancelCalls = 0;
  let meCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      if (currentFailure) {
        return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
      }
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-policy-required',
        policy: POLICY,
        expiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/cancel')) {
      cancelCalls += 1;
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    if (pathname.endsWith('/me')) meCalls += 1;
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');
  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(meCalls).toBe(0);
  expect(loginCalls).toBe(0);

  currentFailure = false;
  await page.getByRole('button', { name: '다시 시도' }).click();
  await expect(page.getByRole('button', { name: '가입 취소' })).toBeVisible();
  await page.getByRole('button', { name: '가입 취소' }).click();
  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(cancelCalls).toBe(1);
  expect(meCalls).toBe(0);
  expect(loginCalls).toBe(0);
});

test('window-ended replay keeps its typed fresh-login recovery copy', async ({ context, page }) => {
  await installCsrf(context);
  let meCalls = 0;
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 409, problem('AUTH_SIGNUP_CONTINUATION_REPLAYED', 409, false), true);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await expect(page.getByText('이전 가입 확인은 더 이상 사용할 수 없습니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  expect(meCalls).toBe(2);
  expect(refreshCalls).toBe(1);
});

test('window-ended replay adopts a delivered completion session before fresh login', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let loginCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 200, {
        schemaVersion: '1',
        state: 'signup-completion-replayable',
        replayExpiresAt: '2026-08-21T23:59:59Z',
      });
    }
    if (pathname.endsWith('/signup-continuations/complete')) {
      return json(route, 409, problem('AUTH_SIGNUP_CONTINUATION_REPLAYED', 409, false), true);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/kakao/login-attempts')) loginCalls += 1;
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  expect(meCalls).toBe(1);
  expect(loginCalls).toBe(0);
});

test('expired signup preserves recovery order and explains the fresh-login boundary', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return json(route, 410, problem('AUTH_SIGNUP_CONTINUATION_EXPIRED', 410, false), true);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await expect(page.getByText('가입 확인 시간이 만료되었습니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
});

test('authenticated policy-stale reloads bootstrap without entering signup state', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let bootstrapCalls = 0;
  let continuationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      const version = bootstrapCalls === 1 ? 'v1' : 'v2';
      return json(route, 200, {
        ...BOOTSTRAP,
        policy: {
          termsVersion: `terms-${version}`,
          privacyVersion: `privacy-${version}`,
          termsPath: `/legal/terms/terms-${version}`,
          privacyPath: `/legal/privacy/privacy-${version}`,
        },
      });
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      return json(route, 200, { ...ACCOUNT, policyAcceptanceRequired: true });
    }
    if (pathname.endsWith('/policy-acceptances')) {
      return json(route, 409, problem('AUTH_POLICY_VERSION_STALE', 409, true), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await expect(page.getByRole('heading', { name: '변경된 약관 동의' })).toBeVisible();
  const policyCheckbox = page.getByRole('checkbox', {
    name: '이용약관 및 개인정보 처리방침 동의 (필수)',
  });
  const withdrawalCheckbox = page.getByRole('checkbox', {
    name: '계정 삭제 결과를 확인했습니다.',
  });
  await prepareAndConfirmWithdrawal(page);
  await policyCheckbox.check();
  await page.getByRole('button', { name: '동의하고 계속' }).click();
  await expect(page.getByText('약관이 다시 변경되었습니다.')).toBeVisible();
  await expect(policyCheckbox).not.toBeChecked();
  await expect(withdrawalCheckbox).not.toBeChecked();
  await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeDisabled();
  await expect(page.getByRole('heading', { name: '변경된 약관 동의' })).toBeFocused();
  await expect(page.getByRole('link', { name: '이용약관 보기' })).toHaveAttribute(
    'href',
    `${WEB_ORIGIN}/legal/terms/terms-v2`,
  );
  await expect(page.getByRole('button', { name: '모든 기기에서 로그아웃' })).toBeVisible();
  await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeVisible();
  await expect(
    page.getByRole('heading', { name: '시작하기 전에 약관을 확인해 주세요' }),
  ).toHaveCount(0);
  expect(bootstrapCalls).toBe(2);
  expect(continuationCalls).toBe(1);
});

for (const scenario of [
  {
    name: 'policy acceptance refreshes missing access and retries once',
    action: 'policy',
    accessCode: 'AUTH_ACCESS_MISSING',
  },
  {
    name: 'current logout refreshes expired access and retries once',
    action: 'current-logout',
    accessCode: 'AUTH_ACCESS_EXPIRED',
  },
  {
    name: 'all-session logout refreshes invalid access and retries once',
    action: 'all-logout',
    accessCode: 'AUTH_ACCESS_INVALID',
  },
  {
    name: 'withdrawal refreshes missing access and retries once',
    action: 'withdrawal',
    accessCode: 'AUTH_ACCESS_MISSING',
  },
] as const) {
  test(scenario.name, async ({ context, page }) => {
    await installCsrf(context);
    const initialAccount = {
      ...ACCOUNT,
      policyAcceptanceRequired: scenario.action === 'policy',
    };
    let meCalls = 0;
    let refreshCalls = 0;
    let mutationCalls = 0;
    let mutationCommitted = false;
    await page.route('**/api/v1/auth/**', async (route) => {
      const request = route.request();
      const pathname = new URL(request.url()).pathname;
      if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
      if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
      if (pathname.endsWith('/me')) {
        meCalls += 1;
        if (
          !mutationCommitted &&
          refreshCalls === 0 &&
          ((scenario.action !== 'withdrawal' && meCalls > 1) ||
            (scenario.action === 'withdrawal' && mutationCalls > 0))
        ) {
          return json(route, 401, problem(scenario.accessCode, 401, true), true);
        }
        return json(route, 200, mutationCommitted ? ACCOUNT : initialAccount);
      }
      if (pathname.endsWith('/session/refresh')) {
        refreshCalls += 1;
        expect(request.headers()['x-pinpop-refresh-request-id']).toMatch(/^pp_rq_v1\./);
        return json(route, 200, initialAccount);
      }
      const isMutation =
        (scenario.action === 'policy' &&
          pathname.endsWith('/policy-acceptances') &&
          request.method() === 'POST') ||
        (scenario.action === 'current-logout' &&
          pathname.endsWith('/sessions/current') &&
          request.method() === 'DELETE') ||
        (scenario.action === 'all-logout' &&
          pathname.endsWith('/sessions') &&
          request.method() === 'DELETE') ||
        (scenario.action === 'withdrawal' &&
          pathname.endsWith('/account') &&
          request.method() === 'DELETE');
      if (isMutation) {
        mutationCalls += 1;
        if (mutationCalls === 1) {
          return json(route, 401, problem(scenario.accessCode, 401, true), true);
        }
        mutationCommitted = true;
        return scenario.action === 'withdrawal'
          ? json(route, 202, { state: 'deletion-pending' })
          : route.fulfill({ status: 204, body: '' });
      }
      return route.abort();
    });

    await page.goto('/me');
    if (scenario.action === 'policy') {
      await page
        .getByRole('checkbox', { name: '이용약관 및 개인정보 처리방침 동의 (필수)' })
        .check();
      await page.getByRole('button', { name: '동의하고 계속' }).click();
      await openAccountManagement(page);
    } else if (scenario.action === 'withdrawal') {
      await prepareAndConfirmWithdrawal(page);
      await page.getByRole('button', { name: '계정 탈퇴' }).click();
      await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
    } else {
      const label =
        scenario.action === 'current-logout' ? '이 기기에서 로그아웃' : '모든 기기에서 로그아웃';
      await openAccountManagement(page);
      await page.getByRole('button', { name: label }).click();
      await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
    }

    expect(mutationCalls).toBe(2);
    expect(refreshCalls).toBe(1);
  });
}

test('bounded outcome-unknown refresh retries do not replay the session mutation', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let refreshCalls = 0;
  const refreshRequestIds: string[] = [];
  let mutationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return meCalls === 1
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
    }
    if (pathname.endsWith('/sessions/current')) {
      mutationCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      refreshRequestIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      return route.abort('failed');
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect(page.getByRole('dialog', { name: '연결을 확인해 주세요' })).toBeVisible();
  expect(mutationCalls).toBe(1);
  // R10's final logout probe may enter R22 recovery once more. Each recovery
  // gets one response-unknown retry; all four dispatches retain the same ID.
  expect(refreshCalls).toBe(4);
  expect(new Set(refreshRequestIds).size).toBe(1);
  expect(refreshRequestIds[0]).toMatch(/^pp_rq_v1\.[A-Za-z0-9_-]{22}$/);
  const stored = await page.evaluate(() =>
    JSON.parse(localStorage.getItem('pinpop-refresh-v1') ?? 'null'),
  );
  expect(stored.requestId).toBe(refreshRequestIds[0]);
  await page.waitForTimeout(100);
  expect(refreshCalls).toBe(4);
  expect(mutationCalls).toBe(1);
});

test('a terminal coordinated refresh returns the closed session to anonymous', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let refreshCalls = 0;
  let mutationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return meCalls === 1
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
    }
    if (pathname.endsWith('/sessions/current')) {
      mutationCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 401, problem('AUTH_SESSION_REVOKED', 401, false), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect(page.getByText('로그인 세션이 종료되었습니다. 다시 로그인해 주세요.')).toBeVisible();
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  await expect(page.getByRole('heading', { name: '로그인 보안 확인에 실패했습니다' })).toHaveCount(
    0,
  );
  expect(mutationCalls).toBe(1);
  expect(refreshCalls).toBe(1);
});

test('a second access failure stops after one coordinated refresh', async ({ context, page }) => {
  await installCsrf(context);
  let meCalls = 0;
  let refreshCalls = 0;
  let mutationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return meCalls === 1
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_INVALID', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/sessions/current')) {
      mutationCalls += 1;
      return json(route, 401, problem('AUTH_ACCESS_INVALID', 401, true), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect(page.getByRole('dialog', { name: '연결을 확인해 주세요' })).toBeVisible();
  expect(mutationCalls).toBe(2);
  expect(refreshCalls).toBe(1);
});

test('one session mutation can rebind CSRF and refresh access at most once each', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let csrfCalls = 0;
  let refreshCalls = 0;
  let mutationCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return meCalls === 1
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
    }
    if (pathname.endsWith('/csrf')) {
      csrfCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/sessions/current')) {
      mutationCalls += 1;
      if (mutationCalls === 1) {
        return json(route, 403, problem('AUTH_CSRF_INVALID', 403, true), true);
      }
      if (mutationCalls === 2) {
        return json(route, 401, problem('AUTH_ACCESS_EXPIRED', 401, true), true);
      }
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  expect(mutationCalls).toBe(3);
  expect(csrfCalls).toBe(1);
  expect(refreshCalls).toBe(1);
});

test('restricted authenticated state keeps guarded all-session logout', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let logoutCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 200, { ...ACCOUNT, policyAcceptanceRequired: true });
    }
    if (pathname.endsWith('/sessions') && request.method() === 'DELETE') {
      logoutCalls += 1;
      await new Promise((resolve) => setTimeout(resolve, 100));
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/me');
  const logout = page.getByRole('button', { name: '모든 기기에서 로그아웃' });
  await logout.evaluate((button) => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  expect(logoutCalls).toBe(1);
});

test('browser history during logout preserves the pending root outcome without a new boot', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let releaseLogout!: () => void;
  const logoutGate = new Promise<void>((resolve) => {
    releaseLogout = resolve;
  });
  let announceCommit!: () => void;
  const logoutCommitted = new Promise<void>((resolve) => {
    announceCommit = resolve;
  });
  let loggedOut = false;
  let meCalls = 0;
  let logoutCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      const accountWasActive = !loggedOut;
      if (meCalls > 1 && accountWasActive) await logoutCommitted;
      return accountWasActive
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      return json(route, 401, problem('AUTH_REFRESH_MISSING', 401, false), true);
    }
    if (pathname.endsWith('/sessions/current') && request.method() === 'DELETE') {
      logoutCalls += 1;
      await logoutGate;
      loggedOut = true;
      announceCommit();
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/');
  await page.getByRole('link', { name: '내 정보', exact: true }).click();
  await expect(page).toHaveURL('/me');
  await openAccountManagement(page);
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect.poll(() => logoutCalls).toBe(1);
  await page.goBack();
  await expect(page).toHaveURL('/');
  await expect(page.getByRole('heading', { name: '로그아웃하고 있어요' })).toBeVisible();
  await page.goForward();
  await expect(page).toHaveURL('/me');
  await expect(page.getByRole('heading', { name: '로그아웃하고 있어요' })).toBeVisible();
  await page.waitForTimeout(100);
  releaseLogout();

  expect(meCalls).toBe(1);
  await expect(page.getByRole('button', { name: '카카오로 시작하기' })).toBeVisible();
  await expect(page.getByText('카카오 계정으로 로그인됨')).toHaveCount(0);
  await expect(page.getByRole('button', { name: '계정 관리', exact: true })).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
});

test('leaving /me during logout never queues an off-surface auth boot', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let releaseLogout!: () => void;
  const logoutGate = new Promise<void>((resolve) => {
    releaseLogout = resolve;
  });
  let bootstrapCalls = 0;
  let continuationCalls = 0;
  let meCalls = 0;
  let logoutCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) {
      bootstrapCalls += 1;
      return json(route, 200, BOOTSTRAP);
    }
    if (pathname.endsWith('/signup-continuations/current')) {
      continuationCalls += 1;
      return rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/sessions/current') && request.method() === 'DELETE') {
      logoutCalls += 1;
      await logoutGate;
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/');
  await page.getByRole('link', { name: '내 정보', exact: true }).click();
  await expect(page).toHaveURL('/me');
  await openAccountManagement(page);
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();
  await expect.poll(() => logoutCalls).toBe(1);
  await page.goBack();
  await expect(page).toHaveURL('/');
  await page.goForward();
  await expect(page.getByRole('heading', { name: '로그아웃하고 있어요' })).toBeVisible();
  await page.goBack();
  await expect(page).toHaveURL('/');
  await page.waitForTimeout(50);
  releaseLogout();
  await page.waitForTimeout(250);

  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
  expect(bootstrapCalls).toBe(1);
  expect(continuationCalls).toBe(1);
  expect(meCalls).toBe(1);
});

test('restricted authenticated state keeps guarded account withdrawal', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let withdrawalCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 200, { ...ACCOUNT, policyAcceptanceRequired: true });
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      withdrawalCalls += 1;
      expect(await request.postDataJSON()).toEqual({ confirmed: true });
      await new Promise((resolve) => setTimeout(resolve, 100));
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await prepareAndConfirmWithdrawal(page);
  const withdraw = page.getByRole('button', { name: '계정 탈퇴' });
  await withdraw.evaluate((button) => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(withdrawalCalls).toBe(1);
});

test('same-task ownership loss invalidates withdrawal before a stale button click', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let withdrawalCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      withdrawalCalls += 1;
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  const withdrawalCheckbox = page.getByRole('checkbox', {
    name: '계정 삭제 결과를 확인했습니다.',
  });
  const withdraw = page.getByRole('button', { name: '계정 탈퇴' });
  await prepareAndConfirmWithdrawal(page);
  await expect(withdraw).toBeEnabled();

  await withdraw.evaluate((button) => {
    window.dispatchEvent(new Event('blur'));
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });

  await expect(withdrawalCheckbox).not.toBeChecked();
  await expect(withdraw).toBeDisabled();
  expect(withdrawalCalls).toBe(0);
});

test('withdrawal confirmation revalidates after cross-tab principal ownership changes', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let activePrincipal = 'account-a';
  let meCalls = 0;
  const withdrawnPrincipals: string[] = [];
  let announceRevalidation!: () => void;
  const revalidationRequested = new Promise<void>((resolve) => {
    announceRevalidation = resolve;
  });
  let releaseRevalidation!: () => void;
  const revalidationGate = new Promise<void>((resolve) => {
    releaseRevalidation = resolve;
  });
  await context.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      if (meCalls === 4) {
        announceRevalidation();
        await revalidationGate;
      }
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      withdrawnPrincipals.push(activePrincipal);
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  const withdrawalCheckbox = page.getByRole('checkbox', {
    name: '계정 삭제 결과를 확인했습니다.',
  });
  const withdraw = page.getByRole('button', { name: '계정 탈퇴' });
  await prepareAndConfirmWithdrawal(page);
  await expect(withdraw).toBeEnabled();

  const otherTab = await context.newPage();
  activePrincipal = 'account-b';
  await otherTab.goto('/me');
  await otherTab.bringToFront();
  // Headless Chromium keeps both pages focused, so dispatch the same window
  // ownership-loss event that a real tab switch delivers to this document.
  await page.evaluate(() => window.dispatchEvent(new Event('blur')));
  await page.bringToFront();
  await page.waitForFunction(() => document.hasFocus());

  await expect(withdrawalCheckbox).not.toBeChecked();
  await expect(withdraw).toBeDisabled();
  expect(withdrawnPrincipals).toEqual([]);

  await withdrawalCheckbox.click();
  await revalidationRequested;
  await expect(page.getByRole('status').filter({ hasText: '불러오는 중' })).toBeVisible();
  expect(withdrawnPrincipals).toEqual([]);
  releaseRevalidation();

  await expect(
    page.getByText('현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.'),
  ).toBeVisible();
  await expect(withdrawalCheckbox).not.toBeChecked();
  await expect(withdraw).toBeDisabled();
  await withdrawalCheckbox.check();
  await expect(withdraw).toBeEnabled();
  await withdraw.click();

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(meCalls).toBe(4);
  expect(withdrawnPrincipals).toEqual(['account-b']);
});

test('a background cookie rotation cannot retarget a confirmed withdrawal', async ({
  context,
  page,
}) => {
  await installMutableCsrf(context, `__Host-pinpop_csrf=${CSRF}`);
  let activePrincipal = 'account-a';
  let currentCsrf = CSRF;
  let csrfRebindCalls = 0;
  const withdrawalHeaders: string[] = [];
  const withdrawnPrincipals: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/csrf')) {
      csrfRebindCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      const suppliedCsrf = request.headers()['x-pinpop-csrf'] ?? '';
      withdrawalHeaders.push(suppliedCsrf);
      if (suppliedCsrf !== currentCsrf) {
        return json(route, 403, problem('AUTH_CSRF_INVALID', 403, true), true);
      }
      withdrawnPrincipals.push(activePrincipal);
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await prepareAndConfirmWithdrawal(page);

  // Model a delayed callback in a background tab: browser-wide credentials
  // rotate after reconfirmation without another focus or visibility event.
  activePrincipal = 'account-b';
  currentCsrf = ROTATED_CSRF;
  await setPageCsrf(page, ROTATED_CSRF);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();

  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(csrfRebindCalls).toBe(1);
  expect(withdrawalHeaders).toEqual([CSRF, CSRF]);
  expect(withdrawnPrincipals).toEqual([]);

  await page.getByRole('button', { name: '다시 시도' }).click();
  await openAccountManagement(page);
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(withdrawalHeaders).toEqual([CSRF, CSRF, ROTATED_CSRF]);
  expect(withdrawnPrincipals).toEqual(['account-b']);
});

test('browser history during withdrawal preserves deletion-pending and reload revalidates it', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let releaseWithdrawal!: () => void;
  const withdrawalGate = new Promise<void>((resolve) => {
    releaseWithdrawal = resolve;
  });
  let announceCommit!: () => void;
  const withdrawalCommitted = new Promise<void>((resolve) => {
    announceCommit = resolve;
  });
  let deletionPending = false;
  let meCalls = 0;
  const meDeletionPendingSnapshots: boolean[] = [];
  let withdrawalCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) {
      return deletionPending
        ? json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true)
        : rejectContinuation(route);
    }
    if (pathname.endsWith('/me')) {
      meCalls += 1;
      meDeletionPendingSnapshots.push(deletionPending);
      const accountWasActive = !deletionPending;
      if (withdrawalCalls > 0 && accountWasActive) await withdrawalCommitted;
      return accountWasActive
        ? json(route, 200, ACCOUNT)
        : json(route, 409, problem('AUTH_ACCOUNT_DELETION_PENDING', 409, true), true);
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      withdrawalCalls += 1;
      await withdrawalGate;
      deletionPending = true;
      announceCommit();
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/');
  await page.getByRole('link', { name: '내 정보', exact: true }).click();
  await expect(page).toHaveURL('/me');
  await openAccountManagement(page);
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();
  await expect.poll(() => withdrawalCalls).toBe(1);
  await page.goBack();
  await expect(page).toHaveURL('/');
  await expect(page.getByRole('heading', { name: '탈퇴 처리 중' })).toBeVisible();
  await page.goForward();
  await expect(page).toHaveURL('/me');
  await expect(page.getByRole('heading', { name: '탈퇴 처리 중' })).toBeVisible();
  await page.waitForTimeout(100);
  releaseWithdrawal();

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  await expect(page.getByText('카카오 계정으로 로그인됨')).toHaveCount(0);
  await expect(page.getByRole('button', { name: '계정 관리', exact: true })).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
  expect(meCalls).toBe(2);
  expect(meDeletionPendingSnapshots).toEqual([false, false]);
  await page.reload();
  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(meCalls).toBe(3);
  expect(meDeletionPendingSnapshots).toEqual([false, false, true]);
});

test('confirmed logout survives a throwing localStorage getter', async ({ context, page }) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      get: () => {
        throw new Error('localStorage unavailable');
      },
    });
  });
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return route.abort();
    }
    if (pathname.endsWith('/sessions/current') && request.method() === 'DELETE') {
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();

  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  expect(refreshCalls).toBe(0);
});

test('accepted withdrawal survives a throwing localStorage getter', async ({ context, page }) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      get: () => {
        throw new Error('localStorage unavailable');
      },
    });
  });
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return route.abort();
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(refreshCalls).toBe(0);
});

test('authenticated policy links use the current origin and preserve account controls', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let logoutCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 200, { ...ACCOUNT, policyAcceptanceRequired: true });
    }
    if (pathname.endsWith('/sessions') && request.method() === 'DELETE') {
      logoutCalls += 1;
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('http://127.0.0.1:34131/me');
  await expect(page.getByRole('heading', { name: '변경된 약관 동의' })).toBeVisible();
  await expect(page.getByRole('link', { name: '이용약관 보기' })).toHaveAttribute(
    'href',
    `${WEB_ORIGIN}/legal/terms/terms-v1`,
  );
  await expect(page.getByRole('button', { name: '동의하고 계속' })).toBeVisible();
  await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeVisible();
  await openAccountManagement(page);
  await page.getByRole('button', { name: '모든 기기에서 로그아웃' }).click();
  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  expect(logoutCalls).toBe(1);
});

test('locally missing authenticated CSRF rebinds once before logout', async ({ context, page }) => {
  await installMutableCsrf(context);
  let rebindCalls = 0;
  let logoutCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/csrf')) {
      rebindCalls += 1;
      expect(request.headers()['x-pinpop-csrf-rebind']).toBe('1');
      await setPageCsrf(page);
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/sessions/current') && request.method() === 'DELETE') {
      logoutCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      return route.fulfill({ status: 204, body: '' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  await page.getByRole('button', { name: '이 기기에서 로그아웃' }).click();

  await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
  expect(rebindCalls).toBe(1);
  expect(logoutCalls).toBe(1);
});

test('locally missing authenticated CSRF rebinds once before withdrawal', async ({
  context,
  page,
}) => {
  await installMutableCsrf(context);
  let rebindCalls = 0;
  let withdrawalCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/csrf')) {
      rebindCalls += 1;
      expect(request.headers()['x-pinpop-csrf-rebind']).toBe('1');
      await setPageCsrf(page);
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      withdrawalCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      expect(await request.postDataJSON()).toEqual({ confirmed: true });
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();

  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(rebindCalls).toBe(1);
  expect(withdrawalCalls).toBe(1);
});

for (const logout of [
  { label: '이 기기에서 로그아웃', path: '/sessions/current' },
  { label: '모든 기기에서 로그아웃', path: '/sessions' },
] as const) {
  test(`${logout.label} clears coordination only after server success`, async ({
    context,
    page,
  }) => {
    await installCsrf(context);
    let logoutCalls = 0;
    await page.route('**/api/v1/auth/**', async (route) => {
      const request = route.request();
      const pathname = new URL(request.url()).pathname;
      if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
      if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
      if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
      if (pathname.endsWith(logout.path) && request.method() === 'DELETE') {
        logoutCalls += 1;
        return route.fulfill({ status: 204, body: '' });
      }
      return route.abort();
    });

    await page.goto('/me');
    await openAccountManagement(page);
    await page.evaluate(() =>
      localStorage.setItem(
        'pinpop-refresh-v1',
        JSON.stringify({
          requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
          startedAt: 1,
          leaseUntil: 2,
        }),
      ),
    );
    await page.getByRole('button', { name: logout.label }).click();
    await expect(page.getByText('로그아웃했습니다.')).toBeVisible();
    expect(logoutCalls).toBe(1);
    expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
  });
}

test('failed all-session logout preserves refresh coordination', async ({ context, page }) => {
  await installCsrf(context);
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/sessions') && request.method() === 'DELETE') {
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await page.evaluate(() =>
    localStorage.setItem(
      'pinpop-refresh-v1',
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    ),
  );
  await openAccountManagement(page);
  await page.getByRole('button', { name: '모든 기기에서 로그아웃' }).click();
  await expect(
    page.getByRole('heading', { name: '로그아웃 상태를 확인하지 못했습니다' }),
  ).toBeVisible();
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).not.toBeNull();
});

test('accepted withdrawal enters deletion-pending and ends local coordination', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      expect(await request.postDataJSON()).toEqual({ confirmed: true });
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });

  await page.goto('/me');
  await page.evaluate(() =>
    localStorage.setItem(
      'pinpop-refresh-v1',
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    ),
  );
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();
  await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('failed withdrawal preserves refresh coordination and residual-session warning', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) return json(route, 200, ACCOUNT);
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      return json(route, 503, problem('AUTH_INTERNAL_RETRYABLE', 503, true), true);
    }
    return route.abort();
  });

  await page.goto('/me');
  await page.evaluate(() =>
    localStorage.setItem(
      'pinpop-refresh-v1',
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    ),
  );
  await prepareAndConfirmWithdrawal(page);
  await page.getByRole('button', { name: '계정 탈퇴' }).click();
  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).not.toBeNull();
  await page.getByRole('button', { name: '다시 시도' }).click();
  await openAccountManagement(page);
  await expect(
    page.getByRole('checkbox', { name: '계정 삭제 결과를 확인했습니다.' }),
  ).not.toBeChecked();
  await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeDisabled();
});

test('lost session CSRF rebinds once before the same refresh request is sent', async ({ page }) => {
  await page.addInitScript(() => {
    let cookie = '';
    Object.defineProperty(window, '__setPinPopTestCsrf', {
      configurable: true,
      value: (value: string) => {
        cookie = value;
      },
    });
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => cookie,
      set: () => undefined,
    });
  });
  let rebindCalls = 0;
  let refreshCalls = 0;
  const requestIds: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/csrf')) {
      rebindCalls += 1;
      expect(request.headers()['x-pinpop-csrf-rebind']).toBe('1');
      await page.evaluate((csrf) => {
        (
          window as typeof window & {
            __setPinPopTestCsrf: (value: string) => void;
          }
        ).__setPinPopTestCsrf(`__Host-pinpop_csrf=${csrf}`);
      }, CSRF);
      return route.fulfill({ status: 204, body: '' });
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      expect(request.headers()['x-pinpop-csrf']).toBe(CSRF);
      requestIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(rebindCalls).toBe(1);
  expect(refreshCalls).toBe(1);
  expect(requestIds).toHaveLength(1);
  expect(requestIds[0]).toMatch(/^pp_rq_v1\./);
});

test('refresh rate limit preserves the request record and disables early retry', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return route.fulfill({
        status: 429,
        headers: {
          'Content-Type': 'application/problem+json',
          'Retry-After': '60',
        },
        body: JSON.stringify(problem('AUTH_RATE_LIMITED', 429, true)),
      });
    }
    return route.abort();
  });

  await page.goto('/me');
  const retry = page.getByRole('button', { name: '잠시 후 다시 시도' });
  await expect(retry).toBeDisabled();
  await expect(page.getByText(/서버가 요청한 대기 시간을 지키고 있습니다/)).toBeVisible();
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).not.toBeNull();
  await retry.click({ force: true });
  expect(refreshCalls).toBe(1);
});

test('two tabs without Web Locks converge through one transaction-serialized refresh request', async ({
  context,
}) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: null,
    });
  });
  let refreshed = false;
  const refreshIds: string[] = [];
  await context.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      await new Promise((resolve) => setTimeout(resolve, 200));
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  const first = await context.newPage();
  const second = await context.newPage();
  await Promise.all([first.goto('/me'), second.goto('/me')]);
  await Promise.all([openAccountManagement(first), openAccountManagement(second)]);
  expect(refreshIds).toHaveLength(1);
  expect(refreshIds[0]).toMatch(/^pp_rq_v1\./);
  expect(await first.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
  expect(
    await first.evaluate(
      () =>
        new Promise<number>((resolve, reject) => {
          const open = indexedDB.open('pinpop-auth-coordination-internal-v1', 1);
          open.onerror = () => reject(new Error('mutex database unavailable'));
          open.onsuccess = () => {
            const database = open.result;
            const transaction = database.transaction('refresh-election-mutex', 'readonly');
            const count = transaction.objectStore('refresh-election-mutex').count();
            count.onerror = () => reject(new Error('mutex store unavailable'));
            count.onsuccess = () => resolve(count.result);
            transaction.oncomplete = () => database.close();
          };
        }),
    ),
  ).toBe(0);
});

test('Web Locks and no-lock tabs share the same transaction mutex', async ({ context }) => {
  await installCsrf(context);
  let refreshed = false;
  const refreshIds: string[] = [];
  await context.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      await new Promise((resolve) => setTimeout(resolve, 200));
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  const withWebLocks = await context.newPage();
  const withoutWebLocks = await context.newPage();
  await withoutWebLocks.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: null,
    });
  });
  await Promise.all([withWebLocks.goto('/me'), withoutWebLocks.goto('/me')]);
  await Promise.all([openAccountManagement(withWebLocks), openAccountManagement(withoutWebLocks)]);

  expect(refreshIds).toHaveLength(1);
  expect(refreshIds[0]).toMatch(/^pp_rq_v1\./);
});

test('no-lock outcome-unknown recovery retries immediately with the exact refresh request ID', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: null,
    });
  });
  let refreshed = false;
  const refreshIds: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      if (refreshIds.length === 1) return route.abort('failed');
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');
  await openAccountManagement(page);
  expect(refreshIds).toHaveLength(2);
  expect(refreshIds[1]).toBe(refreshIds[0]);
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('no-lock refresh falls back to localStorage when IndexedDB is unavailable', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: null,
    });
    Object.defineProperty(window, 'indexedDB', {
      configurable: true,
      get: () => {
        throw new Error('indexeddb unavailable');
      },
    });
  });
  let refreshed = false;
  const refreshIds: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(refreshIds).toHaveLength(1);
  expect(refreshIds[0]).toMatch(/^pp_rq_v1\./);
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('two tabs converge through localStorage when Web Locks and IndexedDB are unavailable', async ({
  context,
}) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: null,
    });
    Object.defineProperty(window, 'indexedDB', {
      configurable: true,
      get: () => {
        throw new Error('indexeddb unavailable');
      },
    });
  });
  let refreshed = false;
  const refreshIds: string[] = [];
  await context.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      await new Promise((resolve) => setTimeout(resolve, 200));
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  const first = await context.newPage();
  const second = await context.newPage();
  await Promise.all([first.goto('/me'), second.goto('/me')]);
  await Promise.all([openAccountManagement(first), openAccountManagement(second)]);

  expect(refreshIds).toHaveLength(1);
  expect(refreshIds[0]).toMatch(/^pp_rq_v1\./);
  expect(await first.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('an entered Web Lock does not require IndexedDB for refresh', async ({ context, page }) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(window, 'indexedDB', {
      configurable: true,
      get: () => {
        throw new Error('indexeddb unavailable');
      },
    });
  });
  let refreshed = false;
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page);
  expect(refreshCalls).toBe(1);
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('a stalled refresh is bounded and retries once with the exact request ID', async ({
  context,
  page,
}) => {
  test.setTimeout(30_000);
  await installCsrf(context);
  let refreshed = false;
  const refreshIds: string[] = [];
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return refreshed
        ? json(route, 200, ACCOUNT)
        : json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshIds.push(request.headers()['x-pinpop-refresh-request-id'] ?? '');
      if (refreshIds.length === 1) {
        await new Promise((resolve) => setTimeout(resolve, 12_000));
        try {
          return await route.abort('failed');
        } catch {
          return;
        }
      }
      refreshed = true;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');

  await openAccountManagement(page, 20_000);
  expect(refreshIds).toHaveLength(2);
  expect(refreshIds[1]).toBe(refreshIds[0]);
  expect(await page.evaluate(() => localStorage.getItem('pinpop-refresh-v1'))).toBeNull();
});

test('a present Web Locks failure does not dispatch through a second mutex', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: {
        request: () => Promise.reject(new Error('lock manager unavailable')),
      },
    });
  });
  let refreshCalls = 0;
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      return json(route, 401, problem('AUTH_ACCESS_MISSING', 401, true), true);
    }
    if (pathname.endsWith('/session/refresh')) {
      refreshCalls += 1;
      return json(route, 200, ACCOUNT);
    }
    return route.abort();
  });

  await page.goto('/me');
  await expect(page.getByText('연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.')).toBeVisible();
  expect(refreshCalls).toBe(0);
});

test('keeps the My Info heading complete at 320px with 200 percent text', async ({
  page,
  context,
}) => {
  await page.setViewportSize({ width: 320, height: 900 });
  await installCsrf(context);
  await page.route('**/api/v1/auth/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (path.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (path.endsWith('/me')) return json(route, 200, ACCOUNT);
    return route.abort();
  });
  await page.goto('/me');
  const heading = page.getByRole('heading', { name: '내 정보', exact: true });
  await expect(heading).toBeVisible();
  await page.evaluate(() => document.fonts.ready);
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
  await expect(heading).toHaveCSS('font-size', '44px');
  await expect
    .poll(() =>
      heading.evaluate((node) => {
        const range = document.createRange();
        range.selectNodeContents(node);
        const text = range.getBoundingClientRect();
        const header = node.closest('header')!.getBoundingClientRect();
        const logo = node.closest('header')!.querySelector('img')!.getBoundingClientRect();
        return (
          node.scrollWidth <= node.clientWidth &&
          text.left >= header.left &&
          text.right <= header.right &&
          text.top >= header.top &&
          text.bottom <= header.bottom &&
          text.top >= logo.bottom
        );
      }),
    )
    .toBe(true);
});

// Additional W2 lifetime cases; preserve the original152-case default-suite inventory.
test('account root preserves preparation while private children are unmounted', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let deleteCalls = 0;
  let release!: () => void;
  const pending = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route('**/api/v1/auth/**', async (route) => {
    const request = route.request();
    const pathname = new URL(request.url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      if (++meCalls === 2) await pending;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/account') && request.method() === 'DELETE') {
      deleteCalls++;
      return json(route, 202, { state: 'deletion-pending' });
    }
    return route.abort();
  });
  try {
    await page.goto('/me');
    await openAccountManagement(page);
    const checkbox = page.getByRole('checkbox', { name: '계정 삭제 결과를 확인했습니다.' });
    await checkbox.evaluate((input) => {
      input.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      input.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      input.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await expect.poll(() => meCalls).toBe(2);
    await expect(page.getByRole('status').filter({ hasText: '불러오는 중' })).toBeVisible();
    await expect(page.getByRole('button', { name: '마이페이지로 돌아가기' })).toBeVisible();
    await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: '정보 추출', exact: true })).toHaveCount(0);
    await expect(checkbox).toHaveCount(0);
    release();
    await expect(
      page.getByText('현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.'),
    ).toBeVisible();
    await expect(checkbox).not.toBeChecked();
    const withdraw = page.getByRole('button', { name: '계정 탈퇴' });
    await expect(withdraw).toBeDisabled();
    expect(meCalls).toBe(2);
    expect(deleteCalls).toBe(0);
    await checkbox.check();
    await withdraw.evaluate((button) => {
      button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    });
    await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
    expect(deleteCalls).toBe(1);
  } finally {
    release();
  }
});

for (const exit of ['close', 'history Back', 'client pathname'] as const) {
  test(`account revalidation cannot reopen confirmation after ${exit}`, async ({
    context,
    page,
  }) => {
    await installCsrf(context);
    let meCalls = 0;
    let deleteCalls = 0;
    let release!: () => void;
    const pending = new Promise<void>((resolve) => {
      release = resolve;
    });
    await page.route('**/api/v1/auth/**', async (route) => {
      const request = route.request();
      const pathname = new URL(request.url()).pathname;
      if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
      if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
      if (pathname.endsWith('/me')) {
        if (++meCalls === 2) await pending;
        return json(route, 200, ACCOUNT);
      }
      if (pathname.endsWith('/account') && request.method() === 'DELETE') {
        deleteCalls++;
        return json(route, 202, { state: 'deletion-pending' });
      }
      return route.abort();
    });
    try {
      await page.goto('/');
      await page.getByRole('link', { name: '내 정보', exact: true }).click();
      await openAccountManagement(page);
      const checkbox = page.getByRole('checkbox', { name: '계정 삭제 결과를 확인했습니다.' });
      await checkbox.click();
      await expect.poll(() => meCalls).toBe(2);
      await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toHaveCount(0);
      if (exit === 'close')
        await page.getByRole('button', { name: '마이페이지로 돌아가기' }).click();
      else if (exit === 'history Back') {
        await page.goBack();
        await expect(page).toHaveURL('/');
      } else {
        // Next's public history integration changes the client route without a new document.
        await page.evaluate(() => window.history.pushState(null, '', '/archive'));
        await expect(page).toHaveURL('/archive');
      }
      await expect(page.getByRole('heading', { name: '계정 관리', exact: true })).toHaveCount(0);
      release();
      await expect(page.getByRole('navigation', { name: '주요 메뉴' })).toBeVisible();
      await expect(checkbox).toHaveCount(0);
      await expect(
        page.getByText(
          '현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.',
        ),
      ).toHaveCount(0);
      expect(deleteCalls).toBe(0);
      expect(meCalls).toBe(2);
      if (exit !== 'close') await page.getByRole('link', { name: '내 정보', exact: true }).click();
      await openAccountManagement(page);
      await expect(checkbox).not.toBeChecked();
      await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeDisabled();
      await checkbox.click();
      await expect(
        page.getByText(
          '현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.',
        ),
      ).toBeVisible();
      await expect(checkbox).not.toBeChecked();
      expect(meCalls).toBe(3);
      expect(deleteCalls).toBe(0);
      await checkbox.check();
      await page.getByRole('button', { name: '계정 탈퇴' }).click();
      await expect(page.getByRole('heading', { name: '계정 삭제 처리 중' })).toBeVisible();
      expect(deleteCalls).toBe(1);
    } finally {
      release();
    }
  });
}

test('account revalidation retains blur invalidation until another fresh check', async ({
  context,
  page,
}) => {
  await installCsrf(context);
  let meCalls = 0;
  let deleteCalls = 0;
  let release!: () => void;
  const pending = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route('**/api/v1/auth/**', async (route) => {
    const pathname = new URL(route.request().url()).pathname;
    if (pathname.endsWith('/bootstrap')) return json(route, 200, BOOTSTRAP);
    if (pathname.endsWith('/signup-continuations/current')) return rejectContinuation(route);
    if (pathname.endsWith('/me')) {
      if (++meCalls === 2) await pending;
      return json(route, 200, ACCOUNT);
    }
    if (pathname.endsWith('/account')) {
      deleteCalls++;
      return route.fulfill({ status: 204 });
    }
    return route.abort();
  });
  try {
    await page.goto('/me');
    await openAccountManagement(page);
    const checkbox = page.getByRole('checkbox', { name: '계정 삭제 결과를 확인했습니다.' });
    await checkbox.click();
    await expect.poll(() => meCalls).toBe(2);
    await page.evaluate(() => window.dispatchEvent(new Event('blur')));
    release();
    await expect(checkbox).toBeVisible();
    await expect(checkbox).not.toBeChecked();
    await expect(page.getByRole('button', { name: '계정 탈퇴' })).toBeDisabled();
    await expect(
      page.getByText('현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.'),
    ).toHaveCount(0);
    await checkbox.click();
    await expect(
      page.getByText('현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.'),
    ).toBeVisible();
    await expect(checkbox).not.toBeChecked();
    expect(meCalls).toBe(3);
    expect(deleteCalls).toBe(0);
  } finally {
    release();
  }
});
