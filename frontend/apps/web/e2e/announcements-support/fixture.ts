import { expect, type BrowserContext, type Page, type Route } from '@playwright/test';

export const ID = '11111111-1111-4111-8111-111111111111';
export const ANN_ID = '22222222-2222-4222-8222-222222222222';
export const CSRF_A = 'A'.repeat(43);
export const CSRF_B = 'B'.repeat(42) + 'A';
const receivedAt = new Date().toISOString();
const expiresAt = new Date(Date.parse(receivedAt) + 90 * 86_400_000).toISOString();
export const RECEIPT = {
  schemaVersion: 1,
  ticketId: ID,
  ticketNumber: 'SUP-AAAAAAAAAAAA',
  receivedAt,
  expiresAt,
};
const account = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
};
const policy = {
  termsVersion: 'terms-v1',
  privacyVersion: 'privacy-v1',
  termsPath: '/legal/terms/terms-v1',
  privacyPath: '/legal/privacy/privacy-v1',
};
export const authProblem = (code: string, status: number, retryable = false) => ({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status,
  code,
  retryable,
});
export async function json(route: Route, status: number, body: unknown, problem = false) {
  await route.fulfill({
    status,
    contentType: problem ? 'application/problem+json' : 'application/json',
    headers: { 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer' },
    body: JSON.stringify(body),
  });
}
export async function installFixture(context: BrowserContext, origin: string) {
  const requests: Array<{
    path: string;
    method: string;
    body: string | null;
    headers: Record<string, string>;
  }> = [];
  const denied: string[] = [];
  const state = {
    authenticated: true,
    policyRequired: false,
    capabilities: ['announcement.manage', 'support.manage', 'support.read'],
    title: '합성 문의',
    body: '문의 원문은 앱에서만 확인해요.',
    diagnostics: null as unknown,
    reply: null as { body: string; publishedAt: string; authorLabel: '운영팀' } | null,
    reviewed: false,
    sent: false,
    retryCount: 0,
    unknownCreates: 0,
    unknownReplies: 0,
    conflict: false,
    malformedPublic: false,
    emptyPublic: false,
    delayMe: false,
    delayCreate: false,
    notice: {
      id: ANN_ID,
      category: 'GENERAL',
      title: '새 공지',
      body: '<script>합성 텍스트</script>\n안내 본문',
      pinned: true,
      status: 'PUBLISHED',
      revision: 1,
      publishedAt: receivedAt as string | null,
      createdAt: receivedAt,
      updatedAt: receivedAt,
    },
  };
  const meWaiters: Array<() => void> = [],
    createWaiters: Array<() => void> = [];
  await context.addInitScript((csrf) => {
    let cookie = '__Host-pinpop_csrf=' + csrf;
    Object.defineProperty(window, '__setCommunicationCookie', {
      value: (next: string) => {
        cookie = next;
      },
    });
    // Script-visible CSRF projection for HTTP loopback only; secure real-cookie
    // browser integration belongs to the separate HTTPS closure environment.
    Object.defineProperty(Document.prototype, 'cookie', {
      configurable: true,
      get: () => cookie,
      set: () => undefined,
    });
  }, CSRF_A);
  const summary = () => ({
    ticketId: ID,
    ticketNumber: RECEIPT.ticketNumber,
    receivedAt,
    expiresAt,
    category: 'BUG',
    title: state.title,
    replyState: state.reply ? 'REPLIED' : 'WAITING_FOR_REPLY',
  });
  const detail = () => ({
    schemaVersion: 1,
    ...summary(),
    body: state.body,
    diagnostics: state.diagnostics,
    reply: state.reply,
  });
  const operatorDetail = () => ({
    ...detail(),
    review: {
      state: state.reviewed ? 'REVIEWED' : 'UNREVIEWED',
      reviewedAt: state.reviewed ? receivedAt : null,
      reviewedBy: state.reviewed ? ID : null,
    },
    delivery: {
      state: state.sent ? 'SENT' : 'FAILED',
      attempts: 6 + state.retryCount,
      manualAttempts: state.retryCount,
      lastFailure: state.sent ? null : 'RETRY_EXHAUSTED',
      nextAttemptAt: null,
      sentAt: state.sent ? receivedAt : null,
    },
    replyActorId: state.reply ? ID : null,
  });
  const noticeSummary = () => ({
    id: ANN_ID,
    category: state.notice.category,
    title: state.notice.title,
    pinned: state.notice.pinned,
    publishedAt: state.notice.publishedAt,
    updatedAt: state.notice.updatedAt,
  });
  await context.route('**/*', async (route) => {
    const request = route.request(),
      url = new URL(request.url());
    if (url.origin !== origin) {
      denied.push(url.origin + url.pathname);
      await route.abort();
      return;
    }
    if (!url.pathname.startsWith('/api/')) {
      await route.continue();
      return;
    }
    const path = url.pathname,
      method = request.method();
    requests.push({ path, method, body: request.postData(), headers: await request.allHeaders() });
    if (path.startsWith('/api/v1/auth/')) {
      if (path.endsWith('/bootstrap'))
        return json(route, 200, {
          schemaVersion: '1',
          provider: 'kakao',
          enabled: true,
          channelReady: true,
          policy,
        });
      if (path.endsWith('/signup-continuations/current'))
        return json(route, 401, authProblem('AUTH_SIGNUP_CONTINUATION_INVALID', 401), true);
      if (path.endsWith('/me')) {
        if (state.delayMe) await new Promise<void>((done) => meWaiters.push(done));
        if (!state.authenticated)
          return json(route, 401, authProblem('AUTH_SESSION_REVOKED', 401), true);
        return json(route, 200, { ...account, policyAcceptanceRequired: state.policyRequired });
      }
      if (path.endsWith('/refresh'))
        return state.authenticated
          ? json(route, 200, { ...account, policyAcceptanceRequired: state.policyRequired })
          : json(route, 401, authProblem('AUTH_SESSION_REVOKED', 401), true);
      if (path.includes('/sessions/')) {
        state.authenticated = false;
        await route.fulfill({ status: 204 });
        return;
      }
      throw new Error('Unexpected auth fixture path: ' + path);
    }
    if (path === '/api/v1/announcements') {
      if (state.malformedPublic) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          headers: { 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer' },
          body: '{"schemaVersion":1,"schemaVersion":1,"items":[],"nextCursor":null}',
        });
        return;
      }
      return json(route, 200, {
        schemaVersion: 1,
        items: state.emptyPublic || state.notice.status !== 'PUBLISHED' ? [] : [noticeSummary()],
        nextCursor: null,
      });
    }
    if (path === '/api/v1/announcements/' + ANN_ID)
      return state.notice.status === 'PUBLISHED'
        ? json(route, 200, { schemaVersion: 1, ...noticeSummary(), body: state.notice.body })
        : json(route, 404, { schemaVersion: 1, code: 'NOT_FOUND', field: null });
    if (path === '/api/v1/support/tickets' && method === 'POST') {
      const payload = request.postDataJSON() as {
        title: string;
        body: string;
        diagnostics: unknown;
      };
      state.title = payload.title;
      state.body = payload.body;
      state.diagnostics = payload.diagnostics;
      if (state.delayCreate) await new Promise<void>((done) => createWaiters.push(done));
      if (state.unknownCreates-- > 0) {
        await route.abort('failed');
        return;
      }
      return json(route, 201, RECEIPT);
    }
    if (path === '/api/v1/support/tickets')
      return json(route, 200, { schemaVersion: 1, items: [summary()], nextCursor: null });
    if (path === '/api/v1/support/tickets/' + ID) return json(route, 200, detail());
    if (path === '/api/v1/ops/place-photo-repairs' && method === 'GET')
      return json(route, 404, { schemaVersion: 1, code: 'NOT_FOUND', field: null });
    if (path === '/api/v1/ops/capabilities')
      return json(route, 200, { schemaVersion: 1, capabilities: state.capabilities });
    if (path.startsWith('/api/v1/ops/')) {
      const manages = state.capabilities.includes(
        path.includes('/announcements') ? 'announcement.manage' : 'support.manage',
      );
      const reads = manages || state.capabilities.includes('support.read');
      if ((method !== 'GET' && !manages) || (method === 'GET' && !reads))
        return json(route, 403, { schemaVersion: 1, code: 'OPERATOR_FORBIDDEN', field: null });
      if (path === '/api/v1/ops/support/tickets')
        return json(route, 200, {
          schemaVersion: 1,
          items: [
            {
              ...summary(),
              reviewState: state.reviewed ? 'REVIEWED' : 'UNREVIEWED',
              deliveryState: state.sent ? 'SENT' : 'FAILED',
            },
          ],
          nextCursor: null,
        });
      if (path === '/api/v1/ops/support/tickets/' + ID) return json(route, 200, operatorDetail());
      if (path === '/api/v1/ops/community/reports')
        return json(route, 200, { schemaVersion: 'community-board.v1', serverTime: receivedAt, items: [], nextCursor: null });
      if (path.endsWith('/acknowledgement')) {
        state.reviewed = true;
        return json(route, 200, { schemaVersion: 1, ticketId: ID, reviewedAt: receivedAt });
      }
      if (path.endsWith('/reply')) {
        const payload = request.postDataJSON() as { body: string };
        state.reply = { body: payload.body, publishedAt: receivedAt, authorLabel: '운영팀' };
        if (state.unknownReplies-- > 0) {
          await route.abort('failed');
          return;
        }
        return json(route, 201, { schemaVersion: 1, ...state.reply });
      }
      if (path.endsWith('/notification-retries')) {
        state.retryCount++;
        state.sent = true;
        return json(route, 202, {
          schemaVersion: 1,
          ticketId: ID,
          eventId: ID,
          attemptNumber: state.retryCount,
          requestedAt: receivedAt,
        });
      }
      if (path === '/api/v1/ops/announcements' && method === 'GET')
        return json(route, 200, { schemaVersion: 1, items: [state.notice], nextCursor: null });
      if (path === '/api/v1/ops/announcements' && method === 'POST') {
        const payload = request.postDataJSON() as Pick<
          typeof state.notice,
          'title' | 'body' | 'category' | 'pinned'
        >;
        state.notice = {
          ...state.notice,
          category: payload.category,
          title: payload.title,
          body: payload.body,
          pinned: payload.pinned,
          status: 'DRAFT',
          revision: 1,
          publishedAt: null,
        };
        return json(route, 201, { schemaVersion: 1, id: ANN_ID, revision: 1 });
      }
      if (path === '/api/v1/ops/announcements/' + ANN_ID && method === 'PATCH') {
        const payload = request.postDataJSON() as typeof state.notice & {
          expectedRevision: number;
        };
        if (state.conflict) {
          state.conflict = false;
          state.notice.revision++;
          state.notice.title = '다른 운영자의 최신본';
          return json(route, 409, { schemaVersion: 1, code: 'REVISION_CONFLICT', field: null });
        }
        expect(payload.expectedRevision).toBe(state.notice.revision);
        state.notice = {
          ...state.notice,
          category: payload.category,
          title: payload.title,
          body: payload.body,
          pinned: payload.pinned,
          status: payload.status,
          revision: payload.expectedRevision + 1,
          publishedAt: payload.status === 'DRAFT' ? null : receivedAt,
        };
        return json(route, 200, { schemaVersion: 1, id: ANN_ID, revision: state.notice.revision });
      }
    }
    throw new Error('Unexpected feature fixture request: ' + method + ' ' + path);
  });
  return {
    state,
    requests,
    denied,
    releaseMe: () => {
      state.delayMe = false;
      for (const done of meWaiters.splice(0)) done();
    },
    releaseCreate: () => {
      state.delayCreate = false;
      for (const done of createWaiters.splice(0)) done();
    },
  };
}
export async function openSupport(page: Page) {
  await page.goto('/me');
  await page.getByRole('button', { name: '문의하기', exact: true }).click();
  await expect(page.getByRole('combobox', { name: '문의 유형' })).toBeVisible();
}
export async function fillSupport(
  page: Page,
  title = '합성 문의',
  body = '앱의 문의 작성 테스트입니다.',
) {
  await page.getByLabel(/^제목/).fill(title);
  await page.getByLabel(/^내용/).fill(body);
}
export async function confirmOperation(page: Page) {
  await page.getByRole('button', { name: '확인하고 진행', exact: true }).click();
}
export async function privateMemoryOnly(page: Page, secrets: readonly string[]) {
  const persisted = await page.evaluate(() =>
    JSON.stringify({
      url: location.href,
      state: history.state,
      local: { ...localStorage },
      session: { ...sessionStorage },
    }),
  );
  for (const value of secrets) expect(persisted).not.toContain(value);
}
