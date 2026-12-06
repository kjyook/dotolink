import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import type { RetentionBatch, RetentionPreviewRequest } from '@pinpop/shared/retention-notification';
import { CSRF_A, CSRF_B, installFixture, json, privateMemoryOnly } from './fixture';

const api = '/api/v1/ops/retention-notifications';
const previewId = '33333333-3333-4333-8333-333333333333';
const batchId = '44444444-4444-4444-8444-444444444444';
const receipt = { batchId, opensAt: '2026-11-22T02:00:00Z', expiresAt: '2026-11-22T08:00:00Z' };
const historyRow: RetentionBatch = {
  ...receipt,
  audience: 'SELF_TEST',
  createdAt: '2026-11-22T02:04:00Z',
  closedAt: '2026-11-22T02:05:00Z',
  recipientCount: 1,
  pendingCount: 0,
  inProgressCount: 0,
  acceptedCount: 1,
  skippedCount: 0,
  failedCount: 0,
  unknownCount: 0,
  expiredCount: 0,
  deletedCount: 0,
};

async function installPushFixture(context: BrowserContext, origin: string) {
  const shared = await installFixture(context, origin);
  const previews: RetentionPreviewRequest[] = [];
  const confirms: Array<{ body: Record<string, string>; key: string | undefined }> = [];
  const state = {
    readStatus: 200,
    previewStatus: 200,
    confirmStatus: 202,
    unknownConfirms: 0,
    batches: [] as RetentionBatch[],
    waitForPreview: null as Promise<void> | null,
    completedPreviews: 0,
  };
  const problems: Readonly<Record<number, string>> = {
    403: 'FORBIDDEN', 409: 'CONFLICT', 410: 'EXPIRED', 422: 'RECIPIENT_COUNT', 503: 'UNAVAILABLE',
  };
  await context.route((url) => url.origin === origin && url.pathname.startsWith(api + '/'), async (route) => {
    const request = route.request();
    const headers = await request.allHeaders();
    const url = new URL(request.url());
    expect(url.search).toBe('');
    expect(headers.authorization).toBeUndefined();
    expect(headers.referer).toBeUndefined();
    if (request.method() === 'GET' && url.pathname === api + '/batches') {
      return state.readStatus === 200
        ? json(route, 200, { batches: state.batches })
        : json(route, state.readStatus, { code: problems[state.readStatus] });
    }
    expect(request.method()).toBe('POST');
    expect(headers['x-pinpop-csrf']).toBe(CSRF_A);
    if (url.pathname === api + '/previews') {
      expect(headers['idempotency-key']).toBeUndefined();
      const message = request.postDataJSON() as RetentionPreviewRequest;
      previews.push(message);
      if (state.waitForPreview !== null) await state.waitForPreview;
      try {
        await (state.previewStatus === 200
          ? json(route, 200, {
            ...message, previewId, opensAt: receipt.opensAt, expiresAt: receipt.expiresAt,
            previewExpiresAt: '2026-11-22T02:14:00Z',
            recipientCount: message.audience === 'SELF_TEST' ? 1 : 78,
          })
          : json(route, state.previewStatus, { code: problems[state.previewStatus] }));
      } finally {
        state.completedPreviews++;
      }
      return;
    }
    expect(url.pathname).toBe(api + '/batches');
    confirms.push({ body: request.postDataJSON(), key: headers['idempotency-key'] });
    expect(headers['idempotency-key']).toBeTruthy();
    if (state.unknownConfirms > 0) {
      state.unknownConfirms--;
      await route.abort('failed');
      return;
    }
    if (state.confirmStatus === 202) {
      state.batches = [{ ...historyRow, closedAt: null, pendingCount: 1, acceptedCount: 0 }];
      return json(route, 202, receipt);
    }
    return json(route, state.confirmStatus, { code: problems[state.confirmStatus] });
  });
  return { shared, state, previews, confirms };
}

const pushEntry = (page: Page) => page.getByRole('button', { name: '푸시 알림', exact: true });
const previewButton = (page: Page) => page.getByRole('button', { name: '미리보기', exact: true });
const refreshHistory = (page: Page) => page.getByRole('button', { name: '발송 이력 새로고침' });
const operatorAlert = (page: Page) => page.getByRole('main').getByRole('alert');
const confirmButton = (page: Page) => page.getByRole('button', { name: /^(테스트|푸시) 발송 접수$/ });
const title = (page: Page) => page.getByRole('textbox', { name: /^제목/ });
const body = (page: Page) => page.getByRole('textbox', { name: /^본문/ });
const sendToRegistered = (page: Page) => page.getByRole('radio', { name: '푸시 수신 대상에게 보내기' });

async function enter(page: Page) {
  await page.goto('/ops/support');
  await pushEntry(page).click();
  await expect(page.getByRole('heading', { name: '푸시 알림', exact: true })).toBeVisible();
}
async function fill(page: Page) {
  await title(page).fill('  합성 운영 공지 🎉  ');
  await body(page).fill('  앱에서 새 소식을 확인해요.  ');
}
async function showPreview(page: Page) {
  await previewButton(page).click();
  await expect(page.getByRole('heading', { name: '푸시 발송 확인' })).toBeFocused();
}

async function replaceSession(page: Page) {
  await page.evaluate((cookie) => {
    const browser = window as unknown as { __setCommunicationCookie(next: string): void };
    browser.__setCommunicationCookie('__Host-pinpop_csrf=' + cookie);
    window.dispatchEvent(new Event('focus'));
  }, CSRF_B);
}

test('a test push needs explicit confirmation, accepts keyboard input, and shows queueing and APNs acceptance separately', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  await page.setViewportSize({ width: 320, height: 820 });
  await enter(page);
  await page.evaluate(() => { document.documentElement.style.fontSize = '200%'; });
  await expect(page.getByRole('radio', { name: '내 기기로 테스트' })).toBeChecked();
  await fill(page);
  await body(page).fill('첫 줄\n두 번째 줄');
  await previewButton(page).press('Enter');
  await expect(operatorAlert(page)).toContainText('줄바꿈');
  expect(f.previews).toEqual([]);
  await fill(page);
  await previewButton(page).press('Enter');
  await expect(page.getByRole('heading', { name: '푸시 발송 확인' })).toBeFocused();
  await expect(page.getByText('내 기기로 테스트 · 1명')).toBeVisible();
  await expect(page.getByText(/한국시간/).first()).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
  expect(f.previews).toEqual([{ audience: 'SELF_TEST', title: '합성 운영 공지 🎉', body: '앱에서 새 소식을 확인해요.' }]);
  expect(f.confirms).toEqual([]);
  await confirmButton(page).evaluate((button: HTMLButtonElement) => {
    button.click();
    button.click();
  });
  await expect(page.getByText('발송 요청을 접수했어요.')).toBeVisible();
  expect(f.confirms.map(({ body }) => body)).toEqual([{ previewId }]);
  const history = page.getByRole('region', { name: '푸시 발송 이력' });
  await expect(history.getByText('대기', { exact: true })).toBeVisible();
  await expect(history.getByText('APNs 수락', { exact: true }).locator('..')).toHaveText('APNs 수락0명');
  f.state.batches = [historyRow];
  await refreshHistory(page).click();
  await expect(history.getByText('APNs 수락', { exact: true }).locator('..')).toHaveText('APNs 수락1명');
  expect(f.confirms).toHaveLength(1);
  await privateMemoryOnly(page, [previewId, '합성 운영 공지', '앱에서 새 소식을', f.confirms[0]!.key!]);
  expect(f.shared.denied).toEqual([]);
});

test('registered sends handle the recipient cap, Korean dispatch window changes, and expired previews', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  await enter(page);
  await fill(page);
  await sendToRegistered(page).check();
  f.state.previewStatus = 422;
  await previewButton(page).click();
  await expect(operatorAlert(page)).toContainText('500명을 초과');
  expect(f.confirms).toEqual([]);
  f.state.previewStatus = 200;
  await showPreview(page);
  await expect(page.getByText('푸시 수신 대상에게 보내기 · 78명')).toBeVisible();
  f.state.confirmStatus = 409;
  await confirmButton(page).click();
  await expect(operatorAlert(page)).toContainText('발송 시간이 바뀌었거나');
  await expect(title(page)).toHaveValue('  합성 운영 공지 🎉  ');
  await showPreview(page);
  f.state.confirmStatus = 410;
  await confirmButton(page).click();
  await expect(operatorAlert(page)).toContainText('미리보기 시간이 지났어요');
  await expect(confirmButton(page)).toHaveCount(0);
  expect(f.confirms).toHaveLength(2);
  expect(f.confirms[1]?.key).not.toBe(f.confirms[0]?.key);
});

test('an ambiguous confirmation never resends on status reads and retries the same preview and key', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  f.state.unknownConfirms = 1;
  await enter(page);
  await fill(page);
  await showPreview(page);
  await confirmButton(page).click();
  const retry = page.getByRole('button', { name: '같은 요청으로 접수 확인', exact: true });
  await expect(retry).toBeVisible();
  await refreshHistory(page).click();
  await expect(retry).toBeEnabled();
  await page.getByRole('button', { name: '문의·공지 관리', exact: true }).click();
  await expect(page.getByRole('button', { name: /합성 문의/ })).toBeVisible();
  await pushEntry(page).click();
  await expect(retry).toBeEnabled();
  expect(f.confirms).toHaveLength(1);
  await retry.click();
  await expect(page.getByText('발송 요청을 접수했어요.')).toBeVisible();
  expect(f.confirms).toHaveLength(2);
  expect(f.confirms[1]).toEqual(f.confirms[0]);
  expect(f.previews).toHaveLength(1);
});

test('the panel is gated by announcement permission and rechecks it before sending', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  f.shared.state.capabilities = ['support.read'];
  await page.goto('/ops/support');
  await expect(page.getByRole('button', { name: /합성 문의/ })).toBeVisible();
  await expect(pushEntry(page)).toHaveCount(0);
  f.shared.state.capabilities = ['announcement.manage'];
  await enter(page);
  await fill(page);
  await showPreview(page);
  f.shared.state.capabilities = [];
  await confirmButton(page).click();
  await expect(operatorAlert(page)).toContainText('푸시 알림 발송 권한이 없어요');
  await expect(title(page)).toHaveCount(0);
  await expect(pushEntry(page)).toHaveCount(0);
  await expect(confirmButton(page)).toHaveCount(0);
  expect(f.confirms).toEqual([]);
});

test('a changed browser session discards a preview and the typed message', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  await enter(page);
  await fill(page);
  await showPreview(page);
  await replaceSession(page);
  await expect(confirmButton(page)).toHaveCount(0);
  await expect(page.getByText('합성 운영 공지 🎉', { exact: true })).toHaveCount(0);
  expect(f.confirms).toEqual([]);
});

test('a late preview is discarded after the session changes', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  let releasePreview!: () => void;
  f.state.waitForPreview = new Promise<void>(resolve => { releasePreview = resolve; });
  await enter(page);
  await fill(page);
  try {
    await previewButton(page).click();
    await expect.poll(() => f.previews.length).toBe(1);
    await replaceSession(page);
    await expect(title(page)).toHaveCount(0);
    releasePreview();
    await expect.poll(() => f.state.completedPreviews).toBe(1);
    await expect(confirmButton(page)).toHaveCount(0);
    expect(f.confirms).toEqual([]);
  } finally {
    releasePreview();
  }
});

test('read-only or unavailable service locks the composer and preserves the existing tools', async ({ page, context, baseURL }) => {
  const f = await installPushFixture(context, baseURL!);
  f.state.readStatus = 503;
  await enter(page);
  await expect(operatorAlert(page)).toContainText('지금은 푸시 알림을 접수할 수 없어요');
  await expect(previewButton(page)).toBeDisabled();
  f.state.readStatus = 200;
  f.state.previewStatus = 503;
  await refreshHistory(page).click();
  await expect(previewButton(page)).toBeEnabled();
  await fill(page);
  await previewButton(page).click();
  await expect(operatorAlert(page)).toContainText('지금은 푸시 알림을 접수할 수 없어요');
  await expect(previewButton(page)).toBeDisabled();
  await page.getByRole('button', { name: '문의·공지 관리', exact: true }).click();
  await expect(page.getByRole('button', { name: /합성 문의/ })).toBeVisible();
  expect(f.confirms).toEqual([]);
});
