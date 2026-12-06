import { expect, test, type BrowserContext } from '@playwright/test';
import { CSRF_A, CSRF_B, authProblem, installFixture, json } from './fixture';

const cursor = 'C'.repeat(135);
const placePath = '/api/v1/ops/places';
const batchPath = '/api/v1/ops/place-enrichment-retries';
const row = (index: number) => {
  const imageOnly = index % 2 === 0;
  return {
    publicPlaceId: '00000000-0000-5000-8000-' + index.toString(16).padStart(12, '0'),
    name: '테스트 장소 ' + index,
    address: '테스트 주소 ' + index,
    status: imageOnly ? 'IMAGE_ONLY_FAILED' : 'BOTH_FAILED',
    textStatus: imageOnly ? 'READY' : 'FAILED',
    imageStatus: 'FAILED',
    displayableImageCount: imageOnly ? 1 : 0,
    currentPhase: 'IDLE',
    waitReason: null,
    queuedAt: null,
    startedAt: null,
    imagePublishedAt: null,
    terminalAt: null,
    terminalReason: 'PROVIDER_UNAVAILABLE',
    retryAfter: null,
    retryEligible: true,
    retryBlockedReason: null,
    expectedMode: imageOnly ? 'PHOTO_REPAIR' : 'FULL',
    selectionVersion: 'a'.repeat(64),
    lastTerminalSummary: null,
  };
};

async function fixture(context: BrowserContext, origin: string) {
  const auth = await installFixture(context, origin);
  const state = { loseFirstResponse: true, recordFirstRequest: false };
  const posts: { key: string; body: string; csrf: string }[] = [];
  const reads: string[] = [];
  const lists: string[] = [];
  let accepted: { publicPlaceId: string; selectionVersion: string }[] = [];
  let stored = false;
  await context.route(
    (url) =>
      url.origin === origin &&
      (url.pathname === placePath ||
        url.pathname.startsWith(placePath + '/') ||
        url.pathname === batchPath ||
        url.pathname.startsWith(batchPath + '/')),
    async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      if (!auth.state.authenticated)
        return json(route, 401, authProblem('AUTH_SESSION_REVOKED', 401), true);
      if (url.pathname === placePath) {
        lists.push(url.search);
        if (url.searchParams.get('cursor') === cursor)
          return json(route, 200, { items: [row(50)], nextCursor: 'D'.repeat(135) });
        if (url.searchParams.get('cursor'))
          return json(route, 200, { items: [], nextCursor: null });
        if (url.searchParams.get('status') === 'IMAGE_ONLY_FAILED')
          return json(route, 200, { items: [row(0)], nextCursor: null });
        return json(route, 200, {
          items: Array.from({ length: 50 }, (_, i) => row(i)),
          nextCursor: cursor,
        });
      }
      if (url.pathname.startsWith(placePath + '/')) {
        const current = row(0);
        return json(route, 200, { current, lastTerminalSummary: null, traceAvailable: true });
      }
      if (request.method() === 'POST' && url.pathname === batchPath) {
        const headers = await request.allHeaders();
        const body = request.postData()!;
        posts.push({ key: headers['idempotency-key']!, body, csrf: headers['x-pinpop-csrf']! });
        accepted = request.postDataJSON().selections;
        if (posts.length === 1 && state.loseFirstResponse) {
          stored = state.recordFirstRequest;
          await route.abort('connectionreset');
          return;
        }
        stored = true;
      } else if (request.method() === 'GET' && url.pathname.startsWith(batchPath + '/')) {
        reads.push(url.pathname.slice(-36));
      } else {
        throw new Error('Unexpected place operation ' + request.method() + ' ' + url.pathname);
      }
      if (!stored) return json(route, 404, { schemaVersion: 1, code: 'NOT_FOUND', field: null });
      return json(route, 200, {
        batchId: posts[0]!.key.slice(-36),
        acceptance: accepted.map(({ publicPlaceId }) => ({
          publicPlaceId,
          status: 'ACCEPTED',
          mode: publicPlaceId === row(0).publicPlaceId ? 'PHOTO_REPAIR' : 'FULL',
          reason: null,
          retryAfter: null,
        })),
        currentProgress: accepted.map(({ publicPlaceId }) => ({
          publicPlaceId,
          state: 'WAITING',
          reason: 'GLOBAL_CAPACITY',
          queuedAt: null,
          startedAt: null,
          terminalAt: null,
          retryAfter: null,
          textStatus: null,
          imageStatus: null,
        })),
      });
    },
  );
  return { auth, state, posts, reads, lists };
}

test('operator inventory uses 50 rows, clears filters, and recovers a lost response with the same key', async ({
  page,
  context,
  baseURL,
}) => {
  const f = await fixture(context, baseURL!);
  const response = await page.goto('/ops/places');
  expect(response?.status()).toBe(200);
  expect(response?.headers()['cache-control']).toBe('no-store');
  expect(response?.headers()['referrer-policy']).toBe('no-referrer');
  const head = await page.request.head('/ops/places');
  expect(head.status()).toBe(200);
  expect(head.headers()['referrer-policy']).toBe('no-referrer');
  expect(await head.text()).toBe('');
  const list = page.getByRole('region', { name: '장소 목록' });
  const choices = list.getByRole('checkbox');
  await expect(choices).toHaveCount(50);
  await page.getByRole('button', { name: '다음 페이지' }).click();
  await expect(choices).toHaveCount(1);
  await expect(choices.first()).toHaveAccessibleName('테스트 장소 50 재시도 선택');
  await page.getByRole('button', { name: '다음 페이지' }).click();
  await expect(list.getByText('마지막 페이지입니다.')).toBeVisible();
  await expect(page.getByRole('button', { name: '다음 페이지' })).toHaveCount(0);
  await page.getByRole('button', { name: '조회', exact: true }).click();
  await expect(choices).toHaveCount(50);
  await choices.first().focus();
  await page.keyboard.press('Space');
  for (let i = 1; i < 10; i++) await choices.nth(i).check();
  await expect(list.getByText('10/10곳 선택')).toBeVisible();
  await expect(choices.nth(10)).toBeDisabled();
  await page.getByLabel('상태', { exact: true }).selectOption('IMAGE_ONLY_FAILED');
  await page.getByLabel('이름 또는 주소').fill('테스트 장소');
  await expect(list.getByText('0/10곳 선택')).toBeVisible();
  await page.getByRole('button', { name: '조회', exact: true }).click();
  await expect(choices).toHaveCount(1);
  expect(new URLSearchParams(f.lists.at(-1)).get('q')).toBe('테스트 장소');

  await list.getByRole('button', { name: '테스트 장소 0', exact: true }).click();
  await expect(page.getByRole('region', { name: '보강 상세' })).toBeVisible();
  await page.getByRole('button', { name: '상세 닫기' }).click();
  await choices.first().check();
  await page.getByRole('button', { name: '선택한 장소 재시도' }).click();
  const confirm = page.getByRole('region', { name: '재시도할 장소 확인' });
  await expect(confirm.getByRole('heading')).toBeFocused();
  await expect(confirm.getByText(/테스트 장소 0 · 사진만 다시 가져오기/)).toBeVisible();
  await expect(confirm.getByText(/호출 비용/)).toBeVisible();
  await confirm
    .getByRole('button', { name: '재시도 접수' })
    .evaluate((element: HTMLButtonElement) => {
      element.click();
      element.click();
    });
  const recovery = page.getByRole('region', { name: '접수 확인' });
  await expect(recovery).toBeVisible();
  expect(f.posts).toHaveLength(1);
  expect(f.posts[0]!.key).toMatch(/^ops-enrich-v1\.\d{13}\./);
  expect([CSRF_A, CSRF_B]).toContain(f.posts[0]!.csrf);
  expect(f.reads).toEqual([f.posts[0]!.key.slice(-36)]);
  await recovery.getByRole('button', { name: '접수 결과 확인' }).click();
  await expect.poll(() => f.reads.length).toBe(2);
  expect(f.posts).toHaveLength(1);
  await recovery.getByRole('button', { name: '같은 번호로 다시 접수' }).click();
  const result = page.getByRole('region', { name: '배치 결과' });
  await expect(result).toBeVisible();
  expect(f.posts).toHaveLength(2);
  expect(f.posts[1]!.key).toBe(f.posts[0]!.key);
  expect(f.posts[1]!.body).toBe(f.posts[0]!.body);
  await result.getByRole('button', { name: '진행 상태 새로고침' }).click();
  await expect.poll(() => f.reads.length).toBe(3);
  expect(f.posts).toHaveLength(2);
  expect(f.reads.every((id) => id === f.posts[0]!.key.slice(-36))).toBe(true);
  expect(f.auth.denied).toEqual([]);
  await page.reload();
  await expect(choices).toHaveCount(50);
  expect(f.posts).toHaveLength(2);
});

test('recorded acceptance is recovered by one GET and expires with the web session', async ({
  page,
  context,
  baseURL,
}) => {
  const f = await fixture(context, baseURL!);
  f.state.recordFirstRequest = true;
  await page.goto('/ops/places');
  await page.getByRole('checkbox', { name: '테스트 장소 1 재시도 선택', exact: true }).check();
  await page.getByRole('button', { name: '선택한 장소 재시도' }).click();
  const confirm = page.getByRole('region', { name: '재시도할 장소 확인' });
  await expect(confirm.getByText(/테스트 장소 1 · 정보와 사진 다시 보강/)).toBeVisible();
  await confirm.getByRole('button', { name: '재시도 접수' }).click();
  const result = page.getByRole('region', { name: '배치 결과' });
  await expect(result).toBeVisible();
  expect(f.posts).toHaveLength(1);
  expect(f.reads).toEqual([f.posts[0]!.key.slice(-36)]);
  f.auth.state.authenticated = false;
  await result.getByRole('button', { name: '진행 상태 새로고침' }).click();
  await expect(page.getByRole('button', { name: /카카오로/ })).toBeVisible();
  await expect(result).toHaveCount(0);
  await expect(page.getByText('테스트 장소 1', { exact: true })).toHaveCount(0);
  expect(f.posts).toHaveLength(1);
});

test('retained failures keep null-label retry and distinguish read failures from an empty result', async ({
  page,
  context,
  baseURL,
}) => {
  const f = await fixture(context, baseURL!);
  let response: 'rows' | 'unavailable' | 'old-cursor' | 'empty' = 'rows';
  const hidden = { ...row(1), name: null, address: null };
  const noHistory = {
    ...row(3),
    status: 'NOT_REQUESTED',
    textStatus: null,
    imageStatus: null,
    terminalReason: null,
  };
  await context.route(
    (url) => url.origin === baseURL && url.pathname === placePath,
    async (route) => {
      if (response === 'unavailable')
        return json(route, 503, { schemaVersion: 1, code: 'TEMPORARILY_UNAVAILABLE', field: null });
      if (response === 'old-cursor')
        return json(route, 400, { schemaVersion: 1, code: 'INVALID_CURSOR', field: null });
      return json(route, 200, {
        items: response === 'empty' ? [] : [hidden, noHistory],
        nextCursor: response === 'rows' ? cursor : null,
      });
    },
  );
  await page.goto('/ops/places');
  const list = page.getByRole('region', { name: '장소 목록' });
  await expect(list.getByText('보존된 실행 이력 없음')).toBeVisible();
  await expect(
    page.getByText(/처음 실행하지 않은 장소와 과거 이력이 정리된 장소를 구분하지 않아요/),
  ).toBeVisible();
  const choice = list.getByRole('checkbox', {
    name: '현재 표시 가능한 장소 정보 없음 · ' + hidden.publicPlaceId + ' 재시도 선택',
  });
  await expect(choice).toBeEnabled();
  await choice.check();
  await page.getByRole('button', { name: '선택한 장소 재시도' }).click();
  const confirm = page.getByRole('region', { name: '재시도할 장소 확인' });
  await expect(confirm).toContainText(hidden.publicPlaceId);
  await expect(confirm).toContainText('정보와 사진');
  await confirm.getByRole('button', { name: '취소' }).click();
  response = 'old-cursor';
  await page.getByRole('button', { name: '다음 페이지' }).click();
  await expect(page.getByRole('main').getByRole('alert')).toContainText('첫 페이지');
  await expect(list).toContainText('0/10곳 선택');
  await expect(list.getByText('조건에 맞는 장소 없음')).toHaveCount(0);
  response = 'unavailable';
  await page.getByRole('button', { name: '조회', exact: true }).click();
  await expect(page.getByRole('main').getByRole('alert')).toContainText('정보를 불러오지 못했어요');
  await expect(list.getByText('조건에 맞는 장소 없음')).toHaveCount(0);
  response = 'empty';
  await page.getByRole('button', { name: '조회', exact: true }).click();
  await expect(list.getByText('조건에 맞는 장소 없음')).toBeVisible();
  expect(f.posts).toHaveLength(0);
});
