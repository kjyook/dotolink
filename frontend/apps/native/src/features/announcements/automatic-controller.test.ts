import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AnnouncementSummary } from '@pinpop/shared/announcements';
import type { NativeCommunicationResponse } from '../auth';
import { AutomaticAnnouncementController, type AutomaticAnnouncementContext, type AutomaticAnnouncementPorts } from './automatic-controller';
import { AnnouncementConfirmationStore } from './confirmation-store';
import { comparePublishedAnnouncements, publicationKey } from './publication';

const date = '2026-10-29T00:00:00.000Z';
const notice = (n: number, patch: Partial<AnnouncementSummary> = {}): AnnouncementSummary => ({
  id: `72000000-0000-4000-8000-${n.toString(16).padStart(12, '0')}`,
  category: 'GENERAL', title: `공지 ${n}`, pinned: false, publishedAt: date, updatedAt: date, ...patch,
});
const ok = (body: unknown, status = 200): NativeCommunicationResponse => ({ kind: 'response', status, body, retryAfterSeconds: null });
const page = (items: readonly AnnouncementSummary[], nextCursor: string | null = null) => ok({ schemaVersion: 1, items, nextCursor });
const notFound = () => ok({ schemaVersion: 1, code: 'NOT_FOUND', field: null }, 404);
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(r => { resolve = r; });
  return { resolve, promise };
}
const flush = async () => { for (let i = 0; i < 400; i++) await Promise.resolve(); };
const live: AutomaticAnnouncementContext = { owner: 1, entry: 'boot-or-login-1', foreground: true, available: true };
const controllers: AutomaticAnnouncementController[] = [];
function fixture(count = 3, confirmed: readonly AnnouncementSummary[] = []) {
  const notices = Array.from({ length: count }, (_, n) => notice(count - n));
  let disk: string | null = confirmed.length ? JSON.stringify({ schemaVersion: 1,
    confirmed: confirmed.map(({ id, publishedAt }) => ({ id, publishedAt })) }) : null;
  const storage = { getItem: vi.fn(async () => disk), setItem: vi.fn(async (_key: string, value: string) => { disk = value; }) };
  const store = new AnnouncementConfirmationStore(storage);
  const request = vi.fn<AutomaticAnnouncementPorts['request']>().mockImplementation(async input => {
    if (input.kind === 'announcements') {
      const offset = input.cursor ? Number(input.cursor.slice(1)) : 0;
      return page(notices.slice(offset, offset + 20), offset + 20 < notices.length ? `c${offset + 20}` : null);
    }
    if (input.kind === 'announcement') {
      const summary = notices.find(n => n.id === input.id);
      return summary ? ok({ schemaVersion: 1, ...summary, body: '일반 텍스트 본문' }) : notFound();
    }
    throw new Error('Only public announcement GETs are permitted');
  });
  const controller = new AutomaticAnnouncementController(store, { request, now: () => Date.now() });
  controllers.push(controller);
  return { notices, storage, store, request, controller, disk: () => disk };
}
async function open(f: ReturnType<typeof fixture>, context = live) {
  f.controller.update(context);
  await flush();
}
afterEach(() => { controllers.splice(0).forEach(c => c.dispose()); vi.useRealTimers(); });

describe('bounded complete publication catalog', () => {
  it.each([0, 1, 3, 8, 500])('collects all %s notices, then lazily holds at most three bodies', async count => {
    const f = fixture(count);
    await open(f);
    expect(f.controller.snapshot().phase).toBe(count ? 'open' : 'closed');
    expect(f.controller.snapshot().items).toHaveLength(count);
    expect(f.request.mock.calls.filter(([r]) => r.kind === 'announcements')).toHaveLength(Math.max(1, Math.ceil(count / 20)));
    expect(Object.keys(f.controller.snapshot().details).length).toBeLessThanOrEqual(3);
    expect(f.storage.setItem).not.toHaveBeenCalled();
  });
  it('defers a 501-record catalog rather than treating the first 500 as complete', async () => {
    const f = fixture(501);
    await open(f);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'deferred', visible: false, items: [] });
    expect(f.request.mock.calls).toHaveLength(25);
    expect(f.request.mock.calls.every(([r]) => r.kind === 'announcements')).toBe(true);
  });
  it('never offers the first page when a later page fails', async () => {
    const f = fixture(21);
    f.request.mockResolvedValueOnce(page(f.notices.slice(0, 20), 'cursor')).mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false });
    await open(f);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'deferred', items: [] });
    f.controller.update(live);
    await flush();
    expect(f.request).toHaveBeenCalledTimes(2);
  });
  it.each(['duplicate', 'backwards', 'repeated-cursor', 'empty-cursor', 'malformed', 'oversize'])('rejects %s catalog corruption', async kind => {
    const f = fixture(4);
    if (kind === 'duplicate') f.request.mockResolvedValueOnce(page([f.notices[0]!], 'c1')).mockResolvedValueOnce(page([f.notices[0]!]));
    if (kind === 'backwards') f.request.mockResolvedValueOnce(page([f.notices[2]!], 'c1')).mockResolvedValueOnce(page([f.notices[1]!]));
    if (kind === 'repeated-cursor') f.request.mockResolvedValueOnce(page([f.notices[0]!], 'c1')).mockResolvedValueOnce(page([f.notices[1]!], 'c1'));
    if (kind === 'empty-cursor') f.request.mockResolvedValueOnce(page([], 'c1'));
    if (kind === 'malformed') f.request.mockResolvedValueOnce(ok({ schemaVersion: 2, items: [], nextCursor: null }));
    if (kind === 'oversize') f.request.mockResolvedValueOnce(page([notice(1, { title: 'x'.repeat(256 * 1024) })]));
    await open(f);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'deferred', visible: false, items: [] });
    expect(f.storage.setItem).not.toHaveBeenCalled();
  });
  it('keeps pin-first order and finds unread older publications after a confirmed latest publication', async () => {
    const latest = notice(3, { publishedAt: '2026-10-30T00:00:00.000Z', updatedAt: '2026-10-30T00:00:00.000Z' });
    const f = fixture(0, [latest]);
    const oldPinned = notice(1, { pinned: true });
    f.notices.push(...[latest, oldPinned, notice(2)].sort(comparePublishedAnnouncements));
    await open(f);
    expect(f.controller.snapshot().items.map(n => n.id)).toEqual([oldPinned.id, notice(2).id]);
  });
  it('retains exact publication identity through text edits/pinning but offers republication', async () => {
    const f = fixture(1, [notice(1)]);
    f.notices[0] = notice(1, { title: 'edited', pinned: true, updatedAt: '2026-10-30T00:00:00.000Z' });
    await open(f);
    expect(f.controller.snapshot().phase).toBe('closed');
    f.notices[0] = { ...f.notices[0], publishedAt: '2026-10-30T00:00:00.000Z' } as AnnouncementSummary;
    await open(f, { ...live, entry: 'new-accepted-login' });
    expect(f.controller.snapshot().phase).toBe('open');
    expect(f.controller.currentDetail()?.publishedAt).toBe('2026-10-30T00:00:00.000Z');
  });
  it('enforces the requester deadline even if transport never settles', async () => {
    vi.useFakeTimers();
    const f = fixture();
    f.request.mockReturnValue(new Promise(() => {}));
    await open(f);
    const signal = f.request.mock.calls[0]![1];
    await vi.advanceTimersByTimeAsync(8000);
    expect(signal.aborted).toBe(true);
    expect(f.controller.snapshot().phase).toBe('deferred');
  });
  it('keeps the overall 30-second budget across otherwise successful pages', async () => {
    vi.useFakeTimers();
    const f = fixture(500);
    const original = f.request.getMockImplementation()!;
    f.request.mockImplementation(async (input, signal) => {
      await new Promise(resolve => setTimeout(resolve, 1500));
      return original(input, signal);
    });
    await open(f);
    await vi.advanceTimersByTimeAsync(31_000);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'deferred', items: [] });
    expect(f.request.mock.calls.length).toBeLessThanOrEqual(20);
  });
  it('does not reset the first-dispatch deadline after background interruption', async () => {
    vi.useFakeTimers();
    const f = fixture();
    f.request.mockReturnValueOnce(new Promise(() => {}));
    await open(f);
    f.controller.update({ ...live, foreground: false });
    await vi.advanceTimersByTimeAsync(30_001);
    await open(f);
    expect(f.controller.snapshot().phase).toBe('deferred');
    expect(f.request).toHaveBeenCalledOnce();
  });
});

describe('whole-entry confirmation and presentation lifetime', () => {
  it('does not query while admission or installation storage is unresolved', async () => {
    const f = fixture();
    const read = deferred<string | null>();
    f.storage.getItem.mockReturnValueOnce(read.promise);
    await open(f, { ...live, available: false });
    expect(f.request).not.toHaveBeenCalled();
    f.controller.update(live);
    await flush();
    expect(f.request).not.toHaveBeenCalled();
    read.resolve(null);
    await flush();
    expect(f.controller.snapshot().phase).toBe('open');
  });
  it('blocks corrupt storage, then resumes only its still-pending valid entry after a successful retry', async () => {
    const f = fixture();
    f.storage.getItem.mockResolvedValueOnce('invalid');
    await open(f);
    expect(f.request).not.toHaveBeenCalled();
    await f.store.foreground();
    await flush();
    expect(f.controller.snapshot().phase).toBe('open');
  });
  it('records nothing on swipe/ordinary foreground and clamps the selected slide', async () => {
    const f = fixture(8);
    await open(f);
    f.controller.select(4);
    await flush();
    expect(f.controller.snapshot().index).toBe(4);
    expect(Object.keys(f.controller.snapshot().details)).toHaveLength(3);
    f.controller.update({ ...live, foreground: false });
    expect(f.controller.snapshot().visible).toBe(false);
    await open(f);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'open', visible: true, index: 4 });
    f.controller.select(100);
    await flush();
    expect(f.controller.snapshot().index).toBe(7);
    f.controller.select(-5);
    await flush();
    expect(f.controller.snapshot().index).toBe(0);
    expect(Object.keys(f.controller.snapshot().details).length).toBeLessThanOrEqual(3);
    expect(f.storage.setItem).not.toHaveBeenCalled();
    expect(f.request.mock.calls.filter(([r]) => r.kind === 'announcements')).toHaveLength(1);
  });
  it('closes only after the entire durable batch succeeds and coalesces repeated taps', async () => {
    const f = fixture(3); await open(f);
    const pending = deferred<void>();
    f.storage.setItem.mockImplementationOnce(async () => pending.promise);
    const keys = f.controller.snapshot().items.map(publicationKey);
    const first = f.controller.confirm(); await f.controller.confirm(); f.controller.select(2);
    expect(f.controller.snapshot()).toMatchObject({ index: 0, confirming: true, phase: 'open', visible: true });
    expect(f.store.snapshot().confirmed).toHaveLength(0);
    pending.resolve(); await first; await flush();
    expect(f.store.snapshot().confirmed.map(publicationKey)).toEqual(keys);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false, items: [] });
    expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it.each([3, 8, 500].flatMap(count => [0, Math.floor(count / 2), count - 1].map(index => [count, index])))
    ('confirms all %s publications from index %s including unloaded neighbors', async (count, index) => {
      const f = fixture(count); await open(f); f.controller.select(index); await flush();
      const detailRequests = f.request.mock.calls.filter(([r]) => r.kind === 'announcement').length;
      expect(Object.keys(f.controller.snapshot().details).length).toBeLessThanOrEqual(3);
      await f.controller.confirm(); await flush();
      expect(f.controller.snapshot().phase).toBe('closed');
      expect(f.store.snapshot().confirmed).toHaveLength(count);
      expect(f.notices.every(notice => f.store.has(notice))).toBe(true);
      expect(f.storage.setItem).toHaveBeenCalledOnce();
      expect(f.request.mock.calls.filter(([r]) => r.kind === 'announcement')).toHaveLength(detailRequests);
    });
  it('keeps a failed batch open, then confirms all remaining publications on retry', async () => {
    const f = fixture(); await open(f);
    f.storage.setItem.mockRejectedValueOnce(new Error('disk'));
    await f.controller.confirm();
    expect(f.controller.snapshot()).toMatchObject({ confirmationError: true, confirming: false, index: 0, phase: 'open' });
    expect(f.store.snapshot().confirmed).toHaveLength(0);
    await f.controller.confirm(); await flush();
    expect(f.notices.every(notice => f.store.has(notice))).toBe(true);
    expect(f.controller.snapshot().phase).toBe('closed');
  });
  it('does not pre-confirm a later republication on the next entry', async () => {
    const f = fixture(); await open(f); await f.controller.confirm();
    f.notices[0] = { ...f.notices[0]!, publishedAt: '2026-10-30T00:00:00.000Z' };
    await open(f, { ...live, entry: 'next-login' });
    expect(f.controller.snapshot().items).toEqual([f.notices[0]]);
    expect(f.store.has(f.notices[0]!)).toBe(false);
    f.controller.dismiss(); expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('freezes the accepted batch against a late adjacent404 and settles safely in background', async () => {
    const f = fixture(3);
    const original = f.request.getMockImplementation()!;
    const detail = deferred<NativeCommunicationResponse>();
    f.request.mockImplementation((input, signal) => input.kind === 'announcement' && input.id === f.notices[1]!.id
      ? detail.promise : original(input, signal));
    await open(f);
    expect(f.controller.currentDetail()).not.toBeNull();
    const pending = deferred<void>(); f.storage.setItem.mockImplementationOnce(async () => pending.promise);
    const writing = f.controller.confirm(); await flush();
    f.controller.update({ ...live, foreground: false });
    detail.resolve(notFound()); await flush();
    expect(f.controller.snapshot().items).toHaveLength(3);
    expect(f.store.snapshot().confirmed).toHaveLength(0);
    pending.resolve(); await writing; f.controller.update(live);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false });
    expect(f.notices.every(item => f.store.has(item))).toBe(true); expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('resumes cancelled neighboring details after rejection and recaptures the remaining entry on retry', async () => {
    const f = fixture(3), original = f.request.getMockImplementation()!;
    const detail = deferred<NativeCommunicationResponse>(); let neighboringCalls = 0;
    f.request.mockImplementation((input, signal) => input.kind === 'announcement' && input.id === f.notices[1]!.id
      ? (++neighboringCalls === 1 ? detail.promise : Promise.resolve(notFound())) : original(input, signal));
    await open(f); expect(neighboringCalls).toBe(1);
    f.storage.setItem.mockRejectedValueOnce(new Error('disk'));
    await f.controller.confirm(); await flush();
    expect(neighboringCalls).toBe(2); expect(f.controller.snapshot().items).toHaveLength(2);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'open', confirming: false, confirmationError: true });
    expect(f.store.snapshot().confirmed).toHaveLength(0);
    detail.resolve(notFound()); await flush();
    await f.controller.confirm();
    expect(f.controller.snapshot().phase).toBe('closed');
    expect(f.store.snapshot().confirmed).toHaveLength(2); expect(f.store.has(f.notices[1]!)).toBe(false);
  });
  it('does not confirm before its body loads or after a body error', async () => {
    const f = fixture(1);
    f.request.mockResolvedValueOnce(page(f.notices)).mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false });
    await open(f);
    expect(f.controller.currentDetail()).toBeNull();
    await f.controller.confirm();
    expect(f.storage.setItem).not.toHaveBeenCalled();
    f.controller.retryDetail();
    await flush();
    expect(f.controller.currentDetail()).not.toBeNull();
    await f.controller.confirm();
    expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('does not treat a journal-capacity failure as a successful current confirmation', async () => {
    const prior = Array.from({ length: 500 }, (_, n) => notice(n + 1000));
    const f = fixture(1, prior);
    await open(f);
    await f.controller.confirm();
    expect(f.controller.snapshot()).toMatchObject({ phase: 'open', confirmationError: true });
    expect(f.storage.setItem).not.toHaveBeenCalled();
  });
  it('X ends the entry with no write or foreground reopening, but a new accepted login retries unread notices', async () => {
    const f = fixture(3);
    await open(f);
    f.controller.dismiss();
    f.controller.update({ ...live, foreground: false });
    await open(f);
    expect(f.controller.snapshot().phase).toBe('closed');
    expect(f.request.mock.calls.filter(([r]) => r.kind === 'announcements')).toHaveLength(1);
    expect(f.storage.setItem).not.toHaveBeenCalled();
    await open(f, { ...live, entry: 'new-login' });
    expect(f.controller.snapshot().items).toHaveLength(3);
  });
  it('does not reopen a dismissed entry if an earlier installation read later resolves', async () => {
    const f = fixture();
    const pending = deferred<string | null>();
    f.storage.getItem.mockReturnValueOnce(pending.promise);
    await open(f);
    f.controller.dismiss();
    pending.resolve(null);
    await flush();
    f.controller.update(live);
    expect(f.controller.snapshot().phase).toBe('closed');
    expect(f.request).not.toHaveBeenCalled();
  });
  it('removes 404 candidates without any confirmation write, including an entirely withdrawn catalog', async () => {
    const f = fixture(3);
    f.request.mockResolvedValueOnce(page(f.notices)).mockResolvedValue(notFound());
    await open(f);
    expect(f.controller.snapshot()).toMatchObject({ phase: 'closed', items: [] });
    expect(f.storage.setItem).not.toHaveBeenCalled();
  });
  it('does not confirm an old key when detail reflects republication', async () => {
    const f = fixture(1);
    f.request.mockResolvedValueOnce(page(f.notices)).mockResolvedValueOnce(ok({ schemaVersion: 1,
      ...f.notices[0], publishedAt: '2026-10-30T00:00:00.000Z', updatedAt: '2026-10-30T00:00:00.000Z', body: 'new' }));
    await open(f);
    expect(f.controller.snapshot().phase).toBe('closed');
    await f.controller.confirm();
    expect(f.storage.setItem).not.toHaveBeenCalled();
  });
  it('fences late catalog/detail requests at owner change and disposal', async () => {
    const f = fixture();
    const pending = deferred<NativeCommunicationResponse>();
    f.request.mockReturnValueOnce(pending.promise);
    await open(f);
    const oldSignal = f.request.mock.calls[0]![1];
    await open(f, { ...live, owner: 2, entry: 'owner-two' });
    expect(oldSignal.aborted).toBe(true);
    pending.resolve(page([notice(99)]));
    await flush();
    expect(f.controller.snapshot().items).toEqual(f.notices);
    f.controller.dispose();
    f.controller.update(live);
    await flush();
    expect(f.controller.snapshot().visible).toBe(false);
  });
  it('allows an accepted installation write to settle but never lets its old-owner callback advance the new owner', async () => {
    const f = fixture(3);
    await open(f);
    const pending = deferred<void>();
    f.storage.setItem.mockImplementationOnce(async () => pending.promise);
    const confirm = f.controller.confirm();
    await flush();
    await open(f, { ...live, owner: 2, entry: 'owner-two' });
    pending.resolve();
    await confirm;
    await flush();
    expect(f.controller.snapshot()).toMatchObject({ index: 0, confirming: false, phase: 'open' });
    expect(f.controller.snapshot().items).toHaveLength(3);
    expect(f.store.snapshot().confirmed).toHaveLength(3);
  });
  it('lets X close during an accepted write without reopening when the write succeeds', async () => {
    const f = fixture(1);
    await open(f);
    const pending = deferred<void>();
    f.storage.setItem.mockImplementationOnce(async () => pending.promise);
    const confirm = f.controller.confirm();
    await flush();
    f.controller.dismiss();
    pending.resolve();
    await confirm;
    f.controller.update(live);
    expect(f.controller.snapshot().phase).toBe('closed');
    expect(f.store.snapshot().confirmed).toHaveLength(1);
  });
});
