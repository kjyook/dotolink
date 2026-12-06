import { expect, test, type Page, type Route } from '@playwright/test';
import { fakeSdk } from './fake-kakao-sdk';
const mapOrigin = `http://127.0.0.1:${Number(process.env.PINPOP_BROWSER_TEST_PORT ?? 34131)}`;
const mapEnabled = process.env.PINPOP_TEST_CANDIDATE_MAP === 'true';
const source = 'https://www.instagram.com/p/Daegu123/';
const searchId = '00000000-0000-4000-8000-000000000210';
const candidateId = `ms:${searchId}:kakao:123`;
const proof = `ppsp1.test.${'A'.repeat(16)}.${'B'.repeat(40)}`;
const candidate = {
  candidateId,
  provider: 'KAKAO',
  providerPlaceId: '123',
  placeName: '언덕집',
  categoryName: '음식점 > 술집',
  categoryGroupCode: 'FD6',
  categoryGroupName: '음식점',
  phone: null,
  addressName: '대구 중구 동성로12길 82',
  roadAddressName: null,
  longitude: 128.6,
  latitude: 35.8,
  placeUrl: 'https://place.map.kakao.com/123',
  providerRank: 1,
  regionMatch: 'NOT_CONSTRAINED',
};
async function json(route: Route, body: unknown, status = 200) {
  await route.fulfill({
    status,
    contentType: status === 200 ? 'application/json' : 'application/problem+json',
    body: JSON.stringify(body),
  });
}
async function setup(page: Page) {
  await page.context().addInitScript(() =>
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => `__Host-pinpop_csrf=${'A'.repeat(43)}`,
      set: () => undefined,
    }),
  );
  await page
    .context()
    .route('**/*', (route) =>
      (mapEnabled && new URL(route.request().url()).origin === mapOrigin) ||
      new URL(route.request().url()).origin ===
        `http://127.0.0.1:${process.env.PINPOP_BROWSER_TEST_PORT ?? 34131}`
        ? route.continue()
        : route.abort(),
    );
  if (mapEnabled)
    await page.route('https://dapi.kakao.com/v2/maps/sdk.js?*', (route) => {
      expect(route.request().headers().referer).toBe(`${mapOrigin}/`);
      expect(route.request().url()).not.toContain('libraries=');
      return route.fulfill({ contentType: 'text/javascript', body: fakeSdk });
    });
  await page.route('**/api/v1/auth/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/bootstrap'))
      return json(route, {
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
      });
    if (path.endsWith('/me'))
      return json(route, {
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      });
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
  });
  await page.route('**/api/v2/place-candidate-resolutions**', (route) =>
    json(
      route,
      {
        type: 'https://pinpop.example/problems/place-resolution',
        title: 'Place resolution request failed',
        status: 500,
        code: 'INTERNAL_ERROR',
        retryable: true,
      },
      500,
    ),
  );
  await page.route('**/api/v2/place-searches', (route) => {
    expect(route.request().postDataJSON()).toEqual({ url: source, query: '대구 언덕집' });
    expect(route.request().headers()['x-pinpop-csrf']).toBe('A'.repeat(43));
    return json(route, {
      schemaVersion: 'place-manual-search.v1',
      searchId,
      status: 'FOUND',
      candidates: [candidate],
      searchProof: proof,
      expiresAt: new Date(Date.now() + 300000).toISOString(),
    });
  });
  await page.route('**/api/v2/saved-place-cards/source-information-comparisons', (route) =>
    json(route, {
      schemaVersion: 'saved-place-source-information-comparison.v1',
      items: route
        .request()
        .postDataJSON()
        .selectedCandidateIds.map((candidateId: string) => ({
          candidateId,
          expectedCardId: null,
          expectedRevision: null,
          action: 'NEW',
          existingInformation: null,
          incomingInformation: null,
        })),
    }),
  );
  await page.goto('/');
  await page.getByRole('button', { name: '정보 추출', exact: true }).click();
  await page.getByRole('textbox', { name: 'Instagram URL' }).fill(source);
  await page.getByRole('button', { name: '추출하기', exact: true }).click();
  await page.getByRole('button', { name: '직접 찾기', exact: true }).click();
}
async function search(page: Page) {
  await page.getByRole('combobox', { name: '상호명 또는 주소' }).fill('대구 언덕집');
  await page.getByRole('button', { name: '검색', exact: true }).click();
  await expect(page.getByRole('option', { name: /언덕집/ })).toBeVisible();
  await expect(page.getByRole('button', { name: '장소를 선택해 주세요' })).toBeDisabled();
  await page.getByRole('option', { name: /언덕집/ }).click();
  await page.getByRole('button', { name: '이 장소 선택하기', exact: true }).click();
  await expect(
    page.getByText('직접 찾은 장소에는 게시글 속 소개가 자동으로 연결되지 않아요.'),
  ).toBeVisible();
}
for (const width of [320, 390, 480])
  test(`manual-only recovery, confirmation and save at ${width}px`, async ({ page }, info) => {
    await page.setViewportSize({ width, height: 844 });
    let composed = 0,
      saved = 0;
    await page.route('**/api/v2/place-selection-proofs', (route) => {
      composed++;
      expect(route.request().postDataJSON()).toEqual({
        url: source,
        baseSaveProof: null,
        manualSearchProofs: [proof],
        selections: [{ origin: 'MANUAL', candidateId }],
      });
      return json(route, {
        schemaVersion: 'place-selection-proof.v1',
        saveProof: proof,
        expiresAt: new Date(Date.now() + 240000).toISOString(),
        selectedCandidateIds: [candidateId],
      });
    });
    await page.route('**/api/v2/saved-place-cards/batch', (route) => {
      saved++;
      expect(route.request().postDataJSON().selections).toEqual([
        {
          origin: 'KAKAO_VERIFIED',
          candidateId,
          sourceInformationChoice: {
            expectedCardId: null,
            expectedRevision: null,
            decision: 'AUTO',
          },
        },
      ]);
      return json(route, {
        schemaVersion: 'saved-place-card-batch.v1',
        items: [
          {
            selectionIndex: 0,
            cardId: '20000000-0000-4000-8000-000000000150',
            outcome: 'CREATED',
            revision: 1,
          },
        ],
      });
    });
    await setup(page);
    await search(page);
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth),
    ).toBe(true);
    await page.screenshot({ path: info.outputPath(`confirm-${width}.png`) });
    await page.getByRole('button', { name: '이 장소 선택하기', exact: true }).click();
    await expect(page.getByRole('dialog', { name: '선택한 장소 확인' })).toBeHidden();
    await expect(page.getByText('직접 선택', { exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: '카카오맵에서 보기' })).toHaveAttribute(
      'href',
      candidate.placeUrl,
    );
    await page.screenshot({ path: info.outputPath(`applied-${width}.png`) });
    await page.getByRole('button', { name: /1곳 저장하기/ }).click();
    await expect.poll(() => composed).toBe(1);
    await expect.poll(() => saved).toBe(1);
  });
test('cancel returns focus and editing invalidates selected results without an automatic repeat', async ({
  page,
}) => {
  let searches = 0;
  page.on('request', (r) => {
    if (new URL(r.url()).pathname === '/api/v2/place-searches') searches++;
  });
  await setup(page);
  await search(page);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog', { name: '직접 찾기', exact: true })).toBeVisible();
  await page.getByRole('combobox', { name: '상호명 또는 주소' }).fill('수정한 상호');
  await expect(page.getByRole('option')).toHaveCount(0);
  expect(searches).toBe(1);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: '직접 찾기', exact: true })).toBeFocused();
});

test('manual search remains usable with 200% CSS zoom and keyboard focus returns', async ({
  page,
}, info) => {
  await page.setViewportSize({ width: 780, height: 1688 });
  await setup(page);
  await page.evaluate(() => {
    document.documentElement.style.zoom = '2';
  });
  await search(page);
  const confirmation = page.getByRole('dialog', { name: '선택한 장소 확인' });
  await expect(confirmation).toBeVisible();
  const bounds = await confirmation.boundingBox();
  expect(bounds).not.toBeNull();
  expect(bounds!.x).toBeGreaterThanOrEqual(0);
  expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(780);
  await expect(
    page.getByRole('button', { name: '이 장소 선택하기', exact: true }),
  ).toBeInViewport();
  await page.screenshot({ path: info.outputPath('confirm-css-zoom-200.png') });
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog', { name: '직접 찾기', exact: true })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: '직접 찾기', exact: true })).toBeFocused();
});

test('marker selection and fit do not repeat search; window messages cannot select', async ({
  page,
}) => {
  test.skip(!mapEnabled, 'Fake SDK build must be enabled');
  let searches = 0;
  page.on('request', (request) => {
    if (new URL(request.url()).pathname === '/api/v2/place-searches') searches++;
  });
  await setup(page);
  await page.getByRole('combobox', { name: '상호명 또는 주소' }).fill('대구 언덕집');
  await page.getByRole('button', { name: '검색', exact: true }).click();
  const frame = page.locator('[data-candidate-map]');
  await page.evaluate(() =>
    window.dispatchEvent(
      new MessageEvent('message', {
        data: JSON.stringify({ version: 1, type: 'select', markerId: 'm0' }),
      }),
    ),
  );
  await expect(page.getByRole('option')).toHaveAttribute('aria-selected', 'false');
  await page.getByRole('option').click();
  await expect(frame.locator('[data-marker-id]')).toHaveCount(1);
  await frame.locator('[data-marker-id]').click();
  await expect(page.getByRole('option')).toHaveAttribute('aria-selected', 'true');
  await expect(frame.locator('[data-marker-id]')).toHaveAttribute('data-selected', 'true');
  await page.getByRole('button', { name: '전체 결과', exact: true }).click();
  await page.setViewportSize({ width: 390, height: 780 });
  expect(searches).toBe(1);
  await page.getByRole('combobox', { name: '상호명 또는 주소' }).fill('다른 검색');
  await expect(page.locator('[data-candidate-map]')).toHaveCount(0);
  expect(searches).toBe(1);
});

test('SDK failure keeps manual confirmation and selected result available', async ({ page }) => {
  test.skip(!mapEnabled, 'Fake SDK build must be enabled');
  await setup(page);
  await page.route('https://dapi.kakao.com/v2/maps/sdk.js?*', (route) => route.abort());
  await search(page);
  await page.keyboard.press('Escape');
  await expect(page.getByText('지도를 표시할 수 없어요.', { exact: false })).toBeVisible();
  await expect(page.getByRole('option')).toHaveAttribute('aria-selected', 'true');
});

test('silent SDK timeout removes the map and preserves result selection', async ({ page }) => {
  test.skip(!mapEnabled, 'Fake SDK build must be enabled');
  await setup(page);
  await page.route('https://dapi.kakao.com/v2/maps/sdk.js?*', (route) =>
    route.fulfill({
      contentType: 'text/javascript',
      body: 'window.kakao = { maps: { load: function () {} } };',
    }),
  );
  await page.clock.install();
  await page.getByRole('combobox', { name: '상호명 또는 주소' }).fill('대구 언덕집');
  await page.getByRole('button', { name: '검색', exact: true }).click();
  await page.getByRole('option').click();
  await expect(page.locator('[data-candidate-map]')).toBeAttached();
  await page.clock.fastForward(10001);
  await expect(page.getByText('지도를 표시할 수 없어요.', { exact: false })).toBeVisible();
  await expect(page.locator('[data-candidate-map]')).toHaveCount(0);
  await page.getByRole('option').click();
  await expect(page.getByRole('button', { name: '이 장소 선택하기', exact: true })).toBeEnabled();
});
