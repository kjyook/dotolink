import { describe, expect, it, vi } from 'vitest';
import {
  ANNOUNCEMENT_CONFIRMATIONS_KEY, AnnouncementConfirmationStore,
  decodeAnnouncementConfirmations, type AnnouncementConfirmationStorage,
} from './confirmation-store';
import { announcementPaginationWindow, publicationKey } from './publication';

const publication = (n: number, publishedAt = '2026-10-29T00:00:00.000Z') => ({
  id: `72000000-0000-4000-8000-${n.toString(16).padStart(12, '0')}`, publishedAt,
});
const raw = (confirmed: unknown[]) => JSON.stringify({ schemaVersion: 1, confirmed });
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(r => { resolve = r; });
  return { resolve, promise };
}
function fixture(initial: string | null = null) {
  let disk = initial;
  const storage: AnnouncementConfirmationStorage = {
    getItem: vi.fn(async () => disk),
    setItem: vi.fn(async (_key, value) => { disk = value; }),
  };
  const store = new AnnouncementConfirmationStore(storage);
  return { store, storage, disk: () => disk, replaceDisk: (value: string | null) => { disk = value; } };
}

describe('installation announcement confirmation journal', () => {
  it('copies and deduplicates an entire batch into one durable write, preserving earlier successes', async () => {
    const f = fixture(raw([publication(9)])); await f.store.initialize();
    const batch = [publication(1), publication(2), publication(1)];
    const pending = deferred<void>();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => { await pending.promise; f.replaceDisk(value); });
    const writing = f.store.confirmAll(batch);
    batch[0] = publication(7); batch.push(publication(8));
    await Promise.resolve();
    expect(f.store.snapshot().confirmed).toEqual([publication(9)]);
    pending.resolve(); await writing;
    expect(f.storage.setItem).toHaveBeenCalledOnce();
    const restart = new AnnouncementConfirmationStore(f.storage); await restart.initialize();
    expect(restart.snapshot().confirmed).toEqual([publication(1), publication(2), publication(9)]);
  });
  it('rejects an oversized batch without partial writes or acknowledgement', async () => {
    const f = fixture(); await f.store.initialize();
    await expect(f.store.confirmAll(Array.from({ length: 501 }, (_, n) => publication(n)))).rejects.toThrow();
    expect(f.storage.setItem).not.toHaveBeenCalled(); expect(f.store.snapshot().confirmed).toHaveLength(0);
  });
  it('validates every publication before queuing any batch write', async () => {
    const f = fixture(raw([publication(9)])); await f.store.initialize();
    expect(() => f.store.confirmAll([publication(1), publication(2, 'invalid')])).toThrow();
    expect(f.storage.setItem).not.toHaveBeenCalled(); expect(f.store.snapshot().confirmed).toEqual([publication(9)]);
  });
  it('serializes overlapping batch and single confirms without losing either success', async () => {
    const f = fixture(); await f.store.initialize();
    const pending = deferred<void>();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => { await pending.promise; f.replaceDisk(value); });
    const batch = f.store.confirmAll([publication(1), publication(2)]);
    const duplicate = f.store.confirmAll([publication(2), publication(1)]);
    const single = f.store.confirm(publication(3));
    await Promise.resolve(); expect(f.storage.setItem).toHaveBeenCalledOnce();
    pending.resolve(); await Promise.all([batch, duplicate, single]);
    expect(f.storage.setItem).toHaveBeenCalledTimes(2);
    expect(decodeAnnouncementConfirmations(f.disk())).toEqual([publication(1), publication(2), publication(3)]);
  });
  it.each(['retry', 'reload'] as const)('recovers a full500 unknown replacement batch through %s', async recovery => {
    const originals = Array.from({ length: 500 }, (_, n) => publication(n));
    const batch = originals.map(item => ({ ...item, publishedAt: '2026-10-30T00:00:00.000Z' }));
    const f = fixture(raw(originals)); await f.store.initialize();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => { f.replaceDisk(value); throw new Error('unknown'); });
    await expect(f.store.confirmAll(batch)).rejects.toThrow();
    expect(batch.every(item => !f.store.has(item))).toBe(true);
    if (recovery === 'reload') await f.store.reload();
    await f.store.confirmAll(batch);
    expect(f.store.snapshot().confirmed).toHaveLength(500);
    expect(batch.every(item => f.store.has(item))).toBe(true);
    expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('requires another complete write when strict disk proof contains only part of an unknown batch', async () => {
    const f = fixture(raw([publication(1), publication(2)])); await f.store.initialize();
    const batch = [1, 2].map(n => publication(n, '2026-10-30T00:00:00.000Z'));
    vi.mocked(f.storage.setItem).mockRejectedValueOnce(new Error('unknown'));
    await expect(f.store.confirmAll(batch)).rejects.toThrow();
    f.replaceDisk(raw([batch[0]!, publication(2)]));
    const pending = deferred<void>();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => { await pending.promise; f.replaceDisk(value); });
    const retry = f.store.confirmAll(batch); await Promise.resolve(); await Promise.resolve();
    expect(f.store.has(batch[1]!)).toBe(false);
    pending.resolve(); await retry;
    expect(f.storage.setItem).toHaveBeenCalledTimes(2); expect(batch.every(item => f.store.has(item))).toBe(true);
  });
  it('loads missing once and serializes only public ID and publication time', async () => {
    const f = fixture();
    await Promise.all([f.store.initialize(), f.store.initialize()]);
    expect(f.storage.getItem).toHaveBeenCalledOnce();
    expect(f.store.snapshot()).toMatchObject({ phase: 'ready', readable: true, confirmed: [] });
    await f.store.confirm(publication(1));
    expect(f.storage.setItem).toHaveBeenCalledWith(ANNOUNCEMENT_CONFIRMATIONS_KEY, raw([publication(1)]));
    expect(Object.keys(JSON.parse(f.disk()!))).toEqual(['schemaVersion', 'confirmed']);
    expect(Object.keys(JSON.parse(f.disk()!).confirmed[0])).toEqual(['id', 'publishedAt']);
  });
  it.each([
    '', '{}', 'null', '[]', raw([publication(1), publication(1)]),
    raw([{ ...publication(1), userId: 'private' }]), raw([{ ...publication(1), publishedAt: 'invalid' }]),
    '{"schemaVersion":2,"confirmed":[]}', '{"schemaVersion":2,"schemaVersion":1,"confirmed":[]}',
    JSON.stringify({ schemaVersion: 1, confirmed: [], body: 'private' }),
    raw(Array.from({ length: 501 }, (_, n) => publication(n))), ' '.repeat(64 * 1024 + 1),
  ])('keeps corrupt/unsupported/oversize storage unavailable without overwriting it (%#)', async value => {
    const f = fixture(value);
    await f.store.initialize();
    expect(f.store.snapshot()).toMatchObject({ phase: 'read-error', readable: false });
    expect(f.storage.setItem).not.toHaveBeenCalled();
    await expect(f.store.confirm(publication(2))).rejects.toThrow();
  });
  it('retries a failed read once per foreground and coalesces simultaneous retries', async () => {
    const f = fixture();
    vi.mocked(f.storage.getItem).mockRejectedValueOnce(new Error('disk'));
    await f.store.initialize();
    const read = deferred<string | null>();
    vi.mocked(f.storage.getItem).mockReturnValueOnce(read.promise);
    const retry = f.store.foreground();
    void f.store.foreground();
    read.resolve(raw([publication(2)]));
    await retry;
    await f.store.foreground();
    expect(f.storage.getItem).toHaveBeenCalledTimes(2);
    expect(f.store.has(publication(2))).toBe(true);
  });
  it('waits for the initial read before confirming, then restores records on restart', async () => {
    const f = fixture(raw([publication(1)]));
    const read = deferred<string | null>();
    vi.mocked(f.storage.getItem).mockReturnValueOnce(read.promise);
    const initialize = f.store.initialize();
    const confirm = f.store.confirm(publication(2));
    read.resolve(raw([publication(1)]));
    await Promise.all([initialize, confirm]);
    const restart = new AnnouncementConfirmationStore(f.storage);
    await restart.initialize();
    expect(restart.snapshot().confirmed.map(publicationKey)).toEqual([publicationKey(publication(1)), publicationKey(publication(2))]);
  });
  it('coalesces duplicate confirms and preserves concurrent independent confirms in one writer', async () => {
    const f = fixture();
    await f.store.initialize();
    const pending = deferred<void>();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => {
      await pending.promise;
      f.replaceDisk(value);
    });
    const first = f.store.confirm(publication(1));
    const duplicate = f.store.confirm(publication(1));
    const second = f.store.confirm(publication(2));
    await Promise.resolve();
    expect(f.storage.setItem).toHaveBeenCalledOnce();
    pending.resolve();
    await Promise.all([first, duplicate, second]);
    expect(f.storage.setItem).toHaveBeenCalledTimes(2);
    expect(decodeAnnouncementConfirmations(f.disk())).toHaveLength(2);
  });
  it('does not let a late stale disk read erase a durable confirmation', async () => {
    const f = fixture();
    await f.store.initialize();
    await f.store.confirm(publication(1));
    vi.mocked(f.storage.getItem).mockResolvedValueOnce(null);
    await f.store.reload();
    expect(f.store.has(publication(1))).toBe(true);
  });
  it('does not acknowledge a rejected write and allows explicit same-key retry', async () => {
    const f = fixture();
    await f.store.initialize();
    vi.mocked(f.storage.setItem).mockRejectedValueOnce(new Error('disk'));
    await expect(f.store.confirm(publication(1))).rejects.toThrow();
    expect(f.store.has(publication(1))).toBe(false);
    expect(f.store.snapshot().phase).toBe('write-error');
    await f.store.confirm(publication(1));
    expect(f.store.has(publication(1))).toBe(true);
  });
  it('recovers a setItem that reached disk but returned an uncertain error', async () => {
    const f = fixture();
    await f.store.initialize();
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => {
      f.replaceDisk(value);
      throw new Error('uncertain');
    });
    await expect(f.store.confirm(publication(1))).rejects.toThrow();
    expect(f.store.has(publication(1))).toBe(false);
    await f.store.confirm(publication(1));
    expect(f.store.has(publication(1))).toBe(true);
    expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('never treats an unsuccessful recovery read as confirmation success', async () => {
    const f = fixture();
    await f.store.initialize();
    vi.mocked(f.storage.setItem).mockRejectedValueOnce(new Error('uncertain'));
    await expect(f.store.confirm(publication(1))).rejects.toThrow();
    vi.mocked(f.storage.getItem).mockRejectedValueOnce(new Error('read'));
    await expect(f.store.confirm(publication(1))).rejects.toThrow();
    expect(f.store.has(publication(1))).toBe(false);
  });
  it('fails capacity without evicting old IDs; a newer publication can replace the same ID', async () => {
    const originals = Array.from({ length: 500 }, (_, n) => publication(n));
    const f = fixture(raw(originals));
    await f.store.initialize();
    await expect(f.store.confirm(publication(501))).rejects.toThrow();
    expect(f.storage.setItem).not.toHaveBeenCalled();
    const newer = publication(1, '2026-10-30T00:00:00.000Z');
    await f.store.confirm(newer);
    expect(f.store.has(newer)).toBe(true);
    expect(f.store.has(publication(1))).toBe(false);
    expect(f.store.snapshot().confirmed).toHaveLength(500);
  });
  it('preserves the newer success if an older publication is explicitly confirmed later', async () => {
    const f = fixture();
    await f.store.initialize();
    const newer = publication(1, '2026-10-30T00:00:00.000Z');
    await f.store.confirm(newer);
    await f.store.confirm(publication(1));
    expect(f.store.has(newer)).toBe(true);
    expect(f.store.has(publication(1))).toBe(true);
  });
  it.each(['retry', 'reload'] as const)('recovers a full-capacity uncertain republication through %s', async recovery => {
    const originals = Array.from({ length: 500 }, (_, n) => publication(n));
    const f = fixture(raw(originals));
    await f.store.initialize();
    const newer = publication(1, '2026-10-30T00:00:00.000Z');
    vi.mocked(f.storage.setItem).mockImplementationOnce(async (_key, value) => {
      f.replaceDisk(value);
      throw new Error('persisted but uncertain');
    });
    await expect(f.store.confirm(newer)).rejects.toThrow();
    expect(f.store.has(newer)).toBe(false);
    if (recovery === 'reload') await f.store.reload();
    await f.store.confirm(newer);
    expect(f.store.snapshot().phase).toBe('ready');
    expect(f.store.has(newer)).toBe(true);
    expect(f.store.has(publication(1))).toBe(false);
    expect(f.store.snapshot().confirmed).toHaveLength(500);
    expect(originals.filter(item => item.id !== newer.id).every(item => f.store.has(item))).toBe(true);
    expect(f.storage.setItem).toHaveBeenCalledOnce();
  });
  it('only forgets an exact known-withdrawn publication and keeps unrelated records', async () => {
    const f = fixture(raw([publication(1), publication(2)]));
    await f.store.initialize();
    await f.store.forgetWithdrawn(publication(10));
    expect(f.storage.setItem).not.toHaveBeenCalled();
    await f.store.forgetWithdrawn(publication(1));
    expect(f.store.has(publication(1))).toBe(false);
    expect(f.store.has(publication(2))).toBe(true);
  });
});

describe('passive announcement pagination window', () => {
  it.each([0, 1])('does not show a pager for %s items', count => expect(announcementPaginationWindow(0, count)).toEqual([]));
  it('keeps all three markers and limits long catalogs to the current seven', () => {
    expect(announcementPaginationWindow(1, 3)).toEqual([0, 1, 2]);
    expect(announcementPaginationWindow(0, 8)).toEqual([0, 1, 2, 3, 4, 5, 6]);
    expect(announcementPaginationWindow(4, 8)).toEqual([1, 2, 3, 4, 5, 6, 7]);
    expect(announcementPaginationWindow(250, 500)).toEqual([247, 248, 249, 250, 251, 252, 253]);
    expect(announcementPaginationWindow(499, 500)).toEqual([493, 494, 495, 496, 497, 498, 499]);
  });
});
