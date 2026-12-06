import { describe, expect, it, vi } from 'vitest';
import { createSupportIdempotencyKey } from '@pinpop/shared/support';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationResult,
} from '../auth';
import { WebSupportController, type WebSupportPort } from './model';
import { CommunicationReadFlight } from './read-flight';

const ID = '11111111-1111-4111-8111-111111111111';
const NOW = Date.UTC(2026, 9, 22, 12);
const receivedAt = new Date(NOW).toISOString();
const expiresAt = new Date(NOW + 90 * 86_400_000).toISOString();
const receipt = {
  schemaVersion: 1,
  ticketId: ID,
  ticketNumber: 'SUP-AAAAAAAAAAAA',
  receivedAt,
  expiresAt,
};
const summary = {
  ticketId: ID,
  ticketNumber: receipt.ticketNumber,
  receivedAt,
  expiresAt,
  category: 'BUG',
  title: '문의 제목',
  replyState: 'WAITING_FOR_REPLY',
};
const detail = { schemaVersion: 1, ...summary, body: '문의 내용', diagnostics: null, reply: null };
const ok = (body: unknown, status = 200): WebCommunicationResult => ({
  kind: 'response',
  status,
  body,
  retryAfterSeconds: null,
});
const failure = (
  code: string,
  status: number,
  retryAfterSeconds: number | null = null,
): WebCommunicationResult => ({
  kind: 'response',
  status,
  body: { schemaVersion: 1, code, field: null },
  retryAfterSeconds,
});
const unknown: WebCommunicationResult = {
  kind: 'transport',
  reason: 'network',
  outcomeUnknown: true,
};
function deferred<T>() {
  let resolve!: (value: T) => void;
  return {
    promise: new Promise<T>((done) => {
      resolve = done;
    }),
    resolve: (value: T) => resolve(value),
  };
}
function fixture() {
  const owner = {} as CommunicationOwner;
  const environment = { owner: owner as CommunicationOwner | null, now: NOW, serial: 0 };
  const diagnostics = vi.fn(() => ({
    platform: 'WEB' as const,
    appVersion: null,
    buildVersion: null,
    osMajor: null,
    screen: 'MY_PAGE' as const,
  }));
  const request = vi.fn(
    async (request: PrivateCommunicationRequest): Promise<WebCommunicationResult> => {
      if (request.kind === 'create-ticket') return ok(receipt, 201);
      if (request.kind === 'tickets')
        return ok({ schemaVersion: 1, items: [summary], nextCursor: null });
      if (request.kind === 'ticket') return ok(detail);
      throw new Error('Unexpected support request');
    },
  );
  const port: WebSupportPort = {
    currentOwner: () => environment.owner,
    checkOwner: (candidate) => candidate === environment.owner,
    prepare: async () => environment.owner,
    registerCleanup: () => () => undefined,
    createKey: async () =>
      createSupportIdempotencyKey(
        environment.now,
        '00000000-0000-4000-8000-' + String(++environment.serial).padStart(12, '0'),
      ),
    now: () => environment.now,
    diagnostics,
    request,
  };
  const model = new WebSupportController(port, owner);
  model.open();
  model.edit({ title: '문의 제목', body: '문의 내용' });
  return { model, port, request, environment, diagnostics };
}
async function flush() {
  for (let i = 0; i < 15; i++) await Promise.resolve();
}

describe('same-session inquiry state', () => {
  it('retains unsent input across compose/list/detail and confirms closing from any view', async () => {
    const f = fixture();
    f.model.list();
    await flush();
    expect(f.model.snapshot().items).toHaveLength(1);
    f.model.detail(ID);
    await flush();
    expect(f.model.snapshot().detail?.body).toBe('문의 내용');
    expect(f.model.snapshot().draft.body).toBe('문의 내용');
    f.model.requestClose();
    expect(f.model.snapshot().confirm).toBe('close');
    f.model.cancelConfirm();
    f.model.back();
    await flush();
    expect(f.model.snapshot().view).toBe('list');
    f.model.requestClose();
    f.model.confirmDiscard();
    expect(f.model.snapshot()).toMatchObject({ open: false, draft: { title: '', body: '' } });
  });
  it('freezes unknown payload/key through close/reopen and accepts only explicit same-key recovery', async () => {
    const f = fixture();
    f.request.mockResolvedValueOnce(unknown);
    await f.model.submit();
    expect(f.model.snapshot().uncertain).toBe(true);
    const original = f.request.mock.calls[0]![0];
    f.model.edit({ body: '변경 시도' });
    f.model.list();
    expect(f.model.snapshot().view).toBe('compose');
    expect(f.model.snapshot().draft.body).toBe('문의 내용');
    f.model.requestClose();
    expect(f.model.snapshot().open).toBe(false);
    expect(f.request).toHaveBeenCalledTimes(1);
    f.model.open();
    expect(f.request).toHaveBeenCalledTimes(1);
    await f.model.submit();
    expect(f.request.mock.calls[1]![0]).toEqual(original);
    expect(f.model.snapshot()).toMatchObject({ view: 'receipt', uncertain: false });
  });
  it('releases only a first confirmed quota key, preserving the draft across a >10 minute wait', async () => {
    const f = fixture();
    f.request.mockResolvedValueOnce(failure('RATE_LIMITED', 429, 1200));
    await f.model.submit();
    expect(f.model.locked()).toBe(false);
    expect(f.model.snapshot().draft.body).toBe('문의 내용');
    await f.model.submit();
    expect(f.request).toHaveBeenCalledTimes(1);
    f.environment.now += 1_200_000;
    await f.model.submit();
    expect(f.request).toHaveBeenCalledTimes(2);
    const a = f.request.mock.calls[0]![0],
      b = f.request.mock.calls[1]![0];
    expect(a.kind === 'create-ticket' && b.kind === 'create-ticket' && a.key !== b.key).toBe(true);
    expect(f.model.snapshot().view).toBe('receipt');
  });
  it('does not release an unknown key after a later quota or feature flag rejection', async () => {
    const f = fixture();
    f.request
      .mockResolvedValueOnce(unknown)
      .mockResolvedValueOnce(failure('RATE_LIMITED', 429, 1))
      .mockResolvedValueOnce(failure('FEATURE_UNAVAILABLE', 503));
    await f.model.submit();
    await f.model.submit();
    expect(f.model.snapshot().uncertain).toBe(true);
    f.environment.now += 1000;
    await f.model.submit();
    expect(f.model.locked()).toBe(true);
    expect(f.model.snapshot().uncertain).toBe(true);
    expect(
      f.request.mock.calls.map(([request]) =>
        request.kind === 'create-ticket' ? request.key : null,
      ),
    ).toEqual([
      expect.any(String),
      f.request.mock.calls[0]![0].kind === 'create-ticket' ? f.request.mock.calls[0]![0].key : null,
      f.request.mock.calls[0]![0].kind === 'create-ticket' ? f.request.mock.calls[0]![0].key : null,
    ]);
  });
  it.each(['FEATURE_UNAVAILABLE', 'WRITE_DISABLED'])(
    'releases a first confirmed %s rejection without losing input',
    async (code) => {
      const f = fixture();
      f.request.mockResolvedValueOnce(failure(code, 503));
      await f.model.submit();
      expect(f.model.locked()).toBe(false);
      expect(f.model.snapshot()).toMatchObject({ uncertain: false, draft: { body: '문의 내용' } });
    },
  );
  it('keeps a first TEMPORARILY_UNAVAILABLE ambiguous because server commit can be uncertain', async () => {
    const f = fixture();
    f.request.mockResolvedValueOnce(failure('TEMPORARILY_UNAVAILABLE', 503));
    await f.model.submit();
    expect(f.model.locked()).toBe(true);
    expect(f.model.snapshot().uncertain).toBe(true);
  });
  it('ends 24h recovery without a POST and requires explicit reset after checking history', async () => {
    const f = fixture();
    f.request.mockResolvedValueOnce(unknown);
    await f.model.submit();
    f.environment.now += 86_400_000;
    await f.model.submit();
    expect(f.request).toHaveBeenCalledTimes(1);
    expect(f.model.snapshot().expired).toBe(true);
    f.model.requestClear();
    expect(f.model.snapshot().confirm).toBe('clear');
    expect(f.model.snapshot().draft.body).toBe('문의 내용');
    f.model.confirmDiscard();
    expect(f.model.locked()).toBe(false);
    expect(f.model.snapshot().draft.body).toBe('');
  });
  it('validates code points without truncation and collects diagnostics only on explicit opt-in submit', async () => {
    const f = fixture();
    const oversized = '🙂'.repeat(81);
    f.model.edit({ title: oversized });
    await f.model.submit();
    expect(f.request).not.toHaveBeenCalled();
    expect(f.model.snapshot().field).toBe('title');
    expect(f.model.snapshot().draft.title).toBe(oversized);
    expect(f.diagnostics).not.toHaveBeenCalled();
    f.model.edit({ title: '🙂'.repeat(80), diagnostics: true });
    await f.model.submit();
    expect(f.diagnostics).toHaveBeenCalledTimes(1);
  });
  it('coalesces a double send into one request and drops a late prior-owner receipt', async () => {
    const f = fixture(),
      waiting = deferred<WebCommunicationResult>();
    f.request.mockImplementationOnce(() => waiting.promise);
    const a = f.model.submit(),
      b = f.model.submit();
    expect(a).toBe(b);
    await flush();
    expect(f.request).toHaveBeenCalledTimes(1);
    f.environment.owner = {} as CommunicationOwner;
    f.model.dispose();
    waiting.resolve(ok(receipt, 201));
    await a;
    expect(f.model.snapshot()).toMatchObject({
      receipt: null,
      draft: { title: '', body: '' },
      open: false,
    });
  });
  it('does not use list results as submission success and drops late reads after hide', async () => {
    const f = fixture(),
      waiting = deferred<WebCommunicationResult>();
    f.request.mockImplementationOnce(() => waiting.promise);
    f.model.list();
    f.model.setPresented(false);
    waiting.resolve(ok({ schemaVersion: 1, items: [summary], nextCursor: null }));
    await flush();
    expect(f.model.snapshot().items).toEqual([]);
    expect(f.model.snapshot().receipt).toBeNull();
    expect(f.model.snapshot().loading).toBe(false);
  });
});
describe('visible-resource trigger batching', () => {
  it('executes the initial read plus at most one trailing read, including triggers during that trailing read', async () => {
    const flight = new CommunicationReadFlight(),
      first = deferred<void>(),
      second = deferred<void>();
    let visible = true;
    const read = vi
      .fn<() => Promise<void>>()
      .mockImplementationOnce(() => first.promise)
      .mockImplementationOnce(() => second.promise);
    const pending = flight.run('same', () => visible, read);
    expect(flight.run('same', () => visible, read)).toBe(pending);
    first.resolve();
    await flush();
    expect(read).toHaveBeenCalledTimes(2);
    flight.run('same', () => visible, read);
    flight.run('same', () => visible, read);
    second.resolve();
    await pending;
    expect(read).toHaveBeenCalledTimes(2);
    visible = false;
    await flight.run('same', () => visible, read);
    expect(read).toHaveBeenCalledTimes(2);
  });
});
