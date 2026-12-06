import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

const app = 'http://127.0.0.1:34371';
const fixture = 'http://127.0.0.1:34372/__fixture';
const url = 'https://www.instagram.com/p/ABCDE/';
const job = '8d959f5c-e07b-45ca-a549-0818e653639a';
const jobs = '/api/v3/extraction-jobs';
const batch = '/api/v3/saved-place-cards/batch';
const proof = '/api/v3/place-selection-proofs';
const csrf = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const access = 'pp_at_v1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const otherAccess = 'pp_at_v1.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB';
const archiveList = '/api/v2/saved-place-library';
const savedCard = '7204484c-3ef2-41c2-9ee0-f68f14fd0261';
const savedDetail = `/api/v2/saved-place-card-details/${savedCard}`;
const savedHref = `/archive/${savedCard}`;

type RequestRecord = {
  path: string;
  method: string;
  input: Record<string, unknown> | null;
  valid: boolean;
  contract?: string | null;
  sourceContract?: string | null;
};
async function traffic(request: APIRequestContext): Promise<RequestRecord[]> {
  return (await request.get(fixture)).json();
}

async function openSheet(page: Page) {
  await page.goto('/');
  await page.getByRole('button', { name: '정보 추출' }).click();
}

async function submit(page: Page) {
  await openSheet(page);
  await page.getByRole('textbox', { name: 'Instagram URL' }).fill(url);
  await page.getByRole('button', { name: '추출하기' }).click();
}

async function saveOcrCandidate(page: Page) {
  await submit(page);
  await page
    .getByRole('button', { name: '카페 핀팝 후보 선택', exact: true })
    .click({ timeout: 10_000 });
  await page.getByRole('button', { name: /1곳 저장하기/u }).click();
  await expect(page.getByRole('button', { name: /저장 완료/u })).toBeVisible();
}

test('opens the same OCR card from the neutral archive and keeps legacy card actions detached', async ({
  page,
  request,
}) => {
  await saveOcrCandidate(page);
  const legacy = await page.evaluate(async (path) => {
    const response = await fetch(`${path}?limit=20`, { cache: 'no-store' });
    return { status: response.status, code: (await response.json()).code };
  }, archiveList);
  expect(legacy).toEqual({ status: 409, code: 'PLACE_CONTRACT_REQUIRED' });

  const listResponse = page.waitForResponse(
    (response) => response.url().startsWith(`${app}${archiveList}?`) && response.ok(),
  );
  await page.goto('/archive');
  expect((await listResponse).headers()['cache-control']).toContain('no-store');
  const cardLink = page.getByRole('link', { name: '카페 핀팝, 서울 마포구 백범로 12 상세 보기' });
  await expect(cardLink).toHaveAttribute('href', savedHref);
  await expect(page.getByRole('button', { name: /카페 핀팝 (찜|더보기)/u })).toHaveCount(0);
  const detailResponse = page.waitForResponse(
    (response) => response.url() === `${app}${savedDetail}`,
  );
  await cardLink.click();
  await expect(page).toHaveURL(savedHref);
  expect((await detailResponse).headers()['cache-control']).toContain('no-store');
  await expect(page.getByRole('heading', { name: '카페 핀팝' })).toBeVisible();
  await expect(page.getByText('서울 마포구 백범로 12').first()).toBeVisible();
  await expect(page.getByRole('link', { name: '게시글 보기' })).toHaveAttribute('href', url);
  await expect(page.getByRole('button', { name: /길찾기|찜|방문 횟수/u })).toHaveCount(0);
  const reads = (await traffic(request)).filter(
    (row) =>
      row.path.startsWith('/api/v2/saved-place') || row.path.startsWith('/api/v1/saved-place'),
  );
  expect(reads.map(({ path, method, contract, valid }) => [path, method, contract, valid])).toEqual(
    [
      [`${archiveList}?limit=20`, 'GET', null, false],
      [`${archiveList}?limit=20&includeUserConfirmed=true`, 'GET', 'neutral-v2', true],
      [savedDetail, 'GET', 'neutral-v2', true],
    ],
  );
});

test('keeps neutral filters, sorting, and cursor pagination in the existing archive', async ({
  page,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'archive-page' } });
  await page.goto('/archive');
  const results = page.getByRole('region', { name: '저장한 장소' });
  await expect(results.getByRole('link')).toHaveCount(20);
  await results.getByRole('link').last().scrollIntoViewIfNeeded();
  await expect(results.getByRole('link')).toHaveCount(21);
  await page.getByRole('button', { name: '카페', exact: true }).click();
  await page.getByRole('button', { name: /정렬 선택/u }).click();
  await page.getByRole('button', { name: '장소 이름순', exact: true }).click();
  await expect(results.getByRole('link').first()).toBeVisible();
  await expect
    .poll(async () =>
      (await traffic(request)).some(
        (row) =>
          row.path.includes('category=CAFE') &&
          row.path.includes('sort=NAME') &&
          row.contract === 'neutral-v2',
      ),
    )
    .toBe(true);
  expect(
    (await traffic(request)).some((row) => row.path.includes('cursor=pplq1.') && row.valid),
  ).toBe(true);
});

test('discards a page from a different data epoch and closes the old archive items', async ({
  page,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'archive-page-epoch' } });
  await page.goto('/archive');
  const results = page.getByRole('region', { name: '저장한 장소' });
  await expect(results.getByRole('link')).toHaveCount(20);
  await results.getByRole('link').last().scrollIntoViewIfNeeded();
  await expect(page.getByRole('heading', { name: '보관함을 불러오지 못했어요' })).toBeVisible();
  await expect(results.getByRole('link')).toHaveCount(0);
  const reads = (await traffic(request)).filter((row) => row.path.startsWith(archiveList));
  expect(reads).toHaveLength(2);
  expect(reads.every((row) => row.contract === 'neutral-v2' && row.valid)).toBe(true);
});

test('closes detail on rights denial, epoch expiry, and another owner', async ({
  page,
  context,
  request,
}) => {
  await saveOcrCandidate(page);
  await page.goto(savedHref);
  await expect(page.getByRole('heading', { name: '카페 핀팝' })).toBeVisible();
  const readDeniedDetail = async (status: number) => {
    const response = page.waitForResponse((result) => result.url() === `${app}${savedDetail}`);
    await page.goto(savedHref);
    expect((await response).status()).toBe(status);
    await expect(page.getByRole('heading', { name: '카드를 불러오지 못했어요' })).toBeVisible();
    await expect(page.getByRole('heading', { name: '카페 핀팝' })).toHaveCount(0);
    await expect(page.getByRole('link', { name: '게시글 보기' })).toHaveCount(0);
  };
  await request.patch(fixture, { data: { mode: 'archive-denied' } });
  await readDeniedDetail(503);
  await request.patch(fixture, { data: { mode: 'archive-expired' } });
  await readDeniedDetail(410);
  await context.clearCookies();
  await context.addCookies([
    {
      name: '__Host-pinpop_access',
      value: otherAccess,
      url: 'https://127.0.0.1:34371',
      secure: true,
      sameSite: 'Strict',
    },
  ]);
  await page.goto('/archive');
  await expect(page.getByRole('link', { name: /카페 핀팝/u })).toHaveCount(0);
  await readDeniedDetail(404);
  const reads = (await traffic(request)).filter((row) =>
    row.path.startsWith('/api/v2/saved-place'),
  );
  // Rights and epoch denials never probe the source-independent detail.
  // Another owner's exact 404 may probe that contract once, but must still expose no card.
  expect(reads.filter((row) => row.path === savedDetail).map((row) => row.sourceContract)).toEqual([
    'tiktok-v1',
    'tiktok-v1',
    'tiktok-v1',
    'tiktok-v1',
    null,
  ]);
  expect(reads.every((row) => row.valid && row.contract === 'neutral-v2')).toBe(true);
});

test.beforeEach(async ({ context, request }) => {
  await request.put(fixture, { data: { mode: 'normal' } });
  await context.addCookies([
    {
      name: '__Host-pinpop_access',
      value: access,
      url: 'https://127.0.0.1:34371',
      secure: true,
      sameSite: 'Strict',
    },
    {
      name: '__Host-pinpop_csrf',
      value: csrf,
      url: 'https://127.0.0.1:34371',
      secure: true,
      sameSite: 'Strict',
    },
  ]);
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === app ? route.continue() : route.abort(),
  );
});

test('acknowledges an authenticated URL-only job, polls once, and saves a verified candidate in place', async ({
  page,
  request,
}) => {
  const ack = page.waitForResponse(
    (response) => response.url() === `${app}${jobs}` && response.status() === 202,
  );
  await submit(page);
  expect((await ack).headers()['cache-control']).toContain('no-store');
  await expect(page.getByRole('heading', { name: '분석 요청을 접수했어요' })).toBeVisible();
  await expect(page.getByRole('heading', { name: '추출 결과' })).toBeVisible({ timeout: 10_000 });
  await expect(page.getByText('서울 마포구 백범로 12')).toBeVisible();
  const naver = page.getByRole('link', { name: '카페 핀팝 네이버 지도에서 검색' });
  await expect(naver).toHaveAttribute('href', /^https:\/\/map\.naver\.com\/p\/search\//u);
  await expect(naver).toHaveAttribute('referrerpolicy', 'no-referrer');
  expect(
    (await traffic(request)).filter((row) => row.method === 'POST').map((row) => row.path),
  ).toEqual([jobs]);
  await page.getByRole('button', { name: '카페 핀팝 후보 선택', exact: true }).click();
  await page.getByRole('button', { name: /1곳 저장하기/u }).click();
  await expect(page.getByRole('button', { name: /저장 완료/u })).toBeVisible();
  await expect(page).toHaveURL('/place-candidate-selection');
  const records = await traffic(request);
  expect(records.every((row) => row.valid)).toBe(true);
  expect(records.filter((row) => row.path === `${jobs}/${job}`)).toHaveLength(1);
  const post = records.find((row) => row.path === jobs && row.method === 'POST');
  expect(post?.input).toEqual({
    url,
    clientRequestId: expect.stringMatching(/^[0-9a-f-]{36}$/u),
    deviceRegistrationId: null,
  });
  expect(records.find((row) => row.path === proof)?.input).toMatchObject({
    selectionContext: { kind: 'SOURCE_RESULT', jobId: job, resultRevision: 1 },
    selections: [{ candidateId: 'original-observation', sourceEntryId: 'pc-1', origin: 'AUTO' }],
  });
  const clientStorage = await page.evaluate(() =>
    JSON.stringify({
      local: { ...localStorage },
      session: { ...sessionStorage },
      url: location.href,
    }),
  );
  expect(clientStorage).not.toContain(job);
  expect(clientStorage).not.toContain(url);
  expect(clientStorage).not.toContain('ppsp1.');
});

test('checks an uncertain acknowledgement with the original request ID and reopens the owner job after closing the tab', async ({
  page,
  context,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'lost' } });
  await submit(page);
  await expect(page.getByRole('button', { name: '접수 확인' })).toBeVisible();
  expect((await traffic(request)).filter((row) => row.path === jobs)).toHaveLength(1);
  await page.getByRole('button', { name: '접수 확인' }).click();
  await expect(page.getByRole('heading', { name: '분석 요청을 접수했어요' })).toBeVisible();
  await page.close();
  const reopened = await context.newPage();
  await openSheet(reopened);
  await reopened
    .getByRole('region', { name: '최근 분석' })
    .getByRole('button', { name: /결과 보기/u })
    .click();
  await expect(reopened.getByRole('heading', { name: '추출 결과' })).toBeVisible();
  const submissions = (await traffic(request)).filter(
    (row) => row.path === jobs && row.method === 'POST',
  );
  expect(submissions).toHaveLength(2);
  expect(submissions[0]?.input).toEqual(submissions[1]?.input);
});

test('direct find uses the address and name routes and saves a detached observation', async ({
  page,
  request,
}) => {
  await submit(page);
  await expect(page.getByRole('heading', { name: '추출 결과' })).toBeVisible({ timeout: 10_000 });
  await page.getByRole('button', { name: '직접 찾기', exact: true }).click();
  const sheet = page.getByRole('dialog', { name: '직접 찾기' });
  await sheet.getByRole('button', { name: '주소 확인' }).click();
  await sheet.getByRole('button', { name: '서울 마포구 백범로 20에서 장소 찾기' }).click();
  await sheet.getByRole('button', { name: /직접 찾은 카페/u }).click();
  await page.getByRole('button', { name: /1곳 저장하기/u }).click();
  await expect(page.getByRole('button', { name: /저장 완료/u })).toBeVisible();
  const records = await traffic(request);
  expect(records.find((row) => row.path === '/api/v3/place-address-searches')?.input).toEqual({
    url,
    address: '서울 마포구 백범로 12',
  });
  expect(records.find((row) => row.path === '/api/v3/place-searches')?.input).toEqual({
    url,
    query: '서울 마포구 백범로 20',
  });
  expect(records.find((row) => row.path === proof)?.input).toMatchObject({
    baseSaveProof: null,
    manualSearchProofs: [expect.any(String)],
    selections: [{ candidateId: 'manual-observation', sourceEntryId: 'pc-1', origin: 'MANUAL' }],
  });
  expect(JSON.stringify(records.find((row) => row.path === proof)?.input)).not.toContain(
    'sourceContext',
  );
});

for (const [mode, message] of [
  ['wrong-epoch', '계정의 장소 데이터가 바뀌었어요.'],
  ['epoch-expired', '계정의 장소 데이터가 바뀌었어요.'],
  ['expired', '분석 결과가 만료되었거나 더 이상 열 수 없어요.'],
  ['deadline', '처리 기한이 지났어요.'],
] as const) {
  test(`stops ${mode} without opening a new job`, async ({ page, request }) => {
    await request.put(fixture, { data: { mode } });
    await submit(page);
    await expect(page.getByRole('alert').filter({ hasText: message })).toBeVisible({
      timeout: 10_000,
    });
    await expect(page.getByText('카페 핀팝')).toHaveCount(0);
    const records = await traffic(request);
    expect(records.filter((row) => row.path === jobs && row.method === 'POST')).toHaveLength(1);
    expect(records.filter((row) => row.path === `${jobs}/${job}`)).toHaveLength(1);
    expect(records.some((row) => row.path === batch)).toBe(false);
  });
}

test('shows a definitive v3 contract denial without offering a new submission', async ({
  page,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'contract-denied' } });
  await submit(page);
  await expect(
    page.getByRole('alert').filter({ hasText: '지금은 이 방식으로 게시글을 분석할 수 없어요.' }),
  ).toBeVisible();
  await expect(page.getByRole('button', { name: '접수 확인' })).toHaveCount(0);
  expect(
    (await traffic(request)).filter((row) => row.method === 'POST').map((row) => row.path),
  ).toEqual([jobs]);
});

test('clears candidates and the save attempt on a v3 save epoch denial', async ({
  page,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'save-epoch-expired' } });
  await submit(page);
  await page
    .getByRole('button', { name: '카페 핀팝 후보 선택', exact: true })
    .click({ timeout: 10_000 });
  await page.getByRole('button', { name: /1곳 저장하기/u }).click();
  await expect(
    page.getByRole('alert').filter({ hasText: '계정의 장소 데이터가 바뀌었어요.' }),
  ).toBeVisible();
  await expect(page.getByText('카페 핀팝')).toHaveCount(0);
  await expect(page.getByRole('button', { name: '접수 확인' })).toHaveCount(0);
  expect((await traffic(request)).filter((row) => row.path === batch)).toHaveLength(1);
});

test('reuses the exact saved-place batch when the first save response is uncertain', async ({
  page,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'save-lost' } });
  await submit(page);
  await expect(page.getByRole('heading', { name: '추출 결과' })).toBeVisible({ timeout: 10_000 });
  await page.getByRole('button', { name: '카페 핀팝 후보 선택', exact: true }).click();
  await page.getByRole('button', { name: /1곳 저장하기/u }).click();
  await expect(page.getByText(/저장 응답을 확인하지 못했어요/u)).toBeVisible();
  await page.getByRole('button', { name: /다시 시도/u }).click();
  await expect(page.getByRole('button', { name: /저장 완료/u })).toBeVisible();
  const saves = (await traffic(request)).filter((row) => row.path === batch);
  expect(saves).toHaveLength(2);
  expect(saves[0]?.input).toEqual(saves[1]?.input);
});

test('pauses foreground polling while hidden and reads once after returning', async ({
  page,
  request,
}) => {
  await submit(page);
  await expect(page.getByRole('heading', { name: '분석 요청을 접수했어요' })).toBeVisible();
  await page.evaluate(() => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' });
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await page.waitForTimeout(5_300);
  expect((await traffic(request)).filter((row) => row.path === `${jobs}/${job}`)).toHaveLength(0);
  await page.evaluate(() => {
    Reflect.deleteProperty(document, 'visibilityState');
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await expect(page.getByRole('heading', { name: '추출 결과' })).toBeVisible();
  expect((await traffic(request)).filter((row) => row.path === `${jobs}/${job}`)).toHaveLength(1);
});

test('leaving ignores a late read and another signed-in owner sees only their recent jobs', async ({
  page,
  browser,
  request,
}) => {
  await request.put(fixture, { data: { mode: 'late' } });
  await submit(page);
  await page.waitForRequest((value) => value.url() === `${app}${jobs}/${job}`);
  await page.getByRole('button', { name: '닫기', exact: true }).click();
  await expect(page).toHaveURL('/');
  await page.waitForTimeout(1_000);
  expect((await traffic(request)).some((row) => row.path === `${jobs}/${job}/result`)).toBe(false);

  const other = await browser.newContext({ baseURL: app });
  try {
    await other.addCookies([
      {
        name: '__Host-pinpop_access',
        value: otherAccess,
        url: 'https://127.0.0.1:34371',
        secure: true,
        sameSite: 'Strict',
      },
    ]);
    await other.route('**/*', (route) =>
      new URL(route.request().url()).origin === app ? route.continue() : route.abort(),
    );
    const otherPage = await other.newPage();
    await openSheet(otherPage);
    await expect(otherPage.getByText('최근 분석이 없어요.')).toBeVisible();
    await expect(otherPage.getByRole('button', { name: /결과 보기/u })).toHaveCount(0);
  } finally {
    await other.close();
  }
});
