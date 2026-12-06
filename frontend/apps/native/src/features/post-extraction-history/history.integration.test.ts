import { createServer } from 'node:http';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type {
  RecentExtractionHistoryItem,
  SavedExtractionHistoryItem,
  SavedExtractionHistorySource,
} from '@pinpop/shared/extraction-job';
import { NativeExtractionJobRequester, type ExtractionHistoryQuery, type ExtractionHistoryRead } from '../extraction-jobs/extraction-job-request';
import { PostExtractionHistorySession, visibleSavedItems } from './session';

const id = (n: number) => `10000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const linkedSource = id(1);
const jobId = id(2);
const otherSource = id(3);
const cardId = id(4);
const time = '2026-10-01T12:00:00Z';
const cursor = `test.YWJj.${'A'.repeat(43)}`;
const validToken = `pp_at_v1.${'A'.repeat(43)}`;

const recent: RecentExtractionHistoryItem = {
  jobId, sourceId: linkedSource, platform: 'INSTAGRAM', title: null, thumbnailUrl: null,
  acceptedAt: time, state: 'READY', candidateCount: 2,
};
const saved = (sourceId: string): SavedExtractionHistoryItem => ({
  sourceId, platform: 'TIKTOK', title: null, thumbnailUrl: null, lastLinkedAt: time, savedPlaceCount: 1,
});
const source: SavedExtractionHistorySource = {
  schemaVersion: 'extraction-history-source.v1', sourceId: linkedSource, platform: 'INSTAGRAM',
  title: null, thumbnailUrl: null, savedPlaceCount: 1, places: [{ cardId, displayName: 'Fixture place', address: null }],
  nextCursor: null,
};

describe('post extraction history over the Native read port', () => {
  const close: (() => Promise<void>)[] = [];
  afterEach(async () => {
    await Promise.all(close.splice(0).map(clean => clean()));
  });

  it('opens lazily, deduplicates across lanes, retries the selected lane and resolves expiry to a fresh saved source', async () => {
    const requests: { path: string; method: string | undefined; bearer: string | undefined }[] = [];
    let expired = false;
    let linked = true;
    let failAppend = true;
    const firstSavedItems = [...Array.from({ length: 19 }, (_, i) => saved(id(40 - i))), saved(linkedSource)];
    const server = createServer((request, response) => {
      const url = new URL(request.url!, 'http://localhost');
      const headers = (request as typeof request & { headers: { authorization?: string } }).headers;
      requests.push({ path: request.url!, method: request.method, bearer: headers.authorization });
      const json = { 'Cache-Control': 'no-store', 'Content-Type': 'application/json' };
      if (url.pathname.endsWith(linkedSource)) {
        if (linked) {
          response.writeHead(200, json);
          return response.end(JSON.stringify(source));
        }
        response.writeHead(404, { ...json, 'Content-Type': 'application/problem+json' });
        return response.end(JSON.stringify({ code: 'EXTRACTION_HISTORY_SOURCE_NOT_FOUND' }));
      }
      const kind = url.searchParams.get('kind');
      const following = url.searchParams.has('cursor');
      if (following && failAppend) {
        failAppend = false;
        response.writeHead(503, json);
        return response.end('{}');
      }
      const items = kind === 'recent' ? (expired ? [] : [recent]) : following
        ? [saved(otherSource)] : linked ? firstSavedItems : [];
      response.writeHead(200, json);
      response.end(JSON.stringify({ schemaVersion: 'extraction-history-page.v1', kind, items,
        nextCursor: kind === 'saved' && !following && linked ? cursor : null }));
    });
    await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve));
    close.push(() => new Promise(resolve => server.close(() => resolve())));
    const requester = new NativeExtractionJobRequester({
      apiOrigin: `http://127.0.0.1:${(server.address() as { port: number }).port}`, fetch,
    });
    const openResult = vi.fn(async () => expired ? 'missing' as const : 'opened' as const);
    const session = new PostExtractionHistorySession({
      owns: () => true,
      request: async (query, signal) => {
        const result = await requester.history(validToken, query, signal);
        return result.kind === 'auth' ? { kind: 'unavailable' } : result;
      },
      openResult,
    });

    session.setActive(true);
    expect(session.snapshot().tab).toBe('places');
    expect(requests).toEqual([]);
    session.setTab('history');
    await vi.waitFor(() => expect(session.snapshot().lanes.saved.phase).toBe('ready'));
    expect(visibleSavedItems(session.snapshot())).toEqual(firstSavedItems.slice(0, 19));

    session.readLane('saved', true);
    await vi.waitFor(() => expect(session.snapshot().lanes.saved.phase).toBe('more-error'));
    session.readLane('saved', true);
    await vi.waitFor(() => expect(visibleSavedItems(session.snapshot())).toEqual([...firstSavedItems.slice(0, 19), saved(otherSource)]));
    expect(requests.filter(row => row.path.includes('kind=recent'))).toHaveLength(1);

    session.scrollOffset = 314;
    session.open(recent);
    await vi.waitFor(() => expect(session.snapshot().openingJob).toBeNull());
    expect(openResult).toHaveBeenCalledWith(jobId, expect.any(AbortSignal));
    session.setActive(false);
    session.setActive(true);
    expect(session.snapshot().tab).toBe('history');
    expect(session.scrollOffset).toBe(314);

    expired = true;
    session.open(recent);
    await vi.waitFor(() => expect(session.snapshot().detail?.value).toEqual(source));
    session.openPlace(cardId);
    expect(session.snapshot().cardId).toBe(cardId);
    linked = false;
    session.closePlace();
    await vi.waitFor(() => expect(session.snapshot().notice).toBe('source-unavailable'));
    expect(session.snapshot().detail).toBeNull();
    expect(session.snapshot().lanes.saved.items.some(item => item.sourceId === linkedSource)).toBe(false);
    expect(requests.every(row => row.method === 'GET' && row.bearer === `Bearer ${validToken}`)).toBe(true);
    expect(requests.some(row => row.path === `/api/v3/extraction-history?kind=saved&cursor=${cursor}`)).toBe(true);
  });

  it('discards late owner responses, declines unproven matches and never reads a rejected source', async () => {
    let owns = true;
    const pending: Array<() => void> = [];
    const request = vi.fn((query: ExtractionHistoryQuery, _signal: AbortSignal) =>
      new Promise<ExtractionHistoryRead>(resolve => {
        pending.push(() => resolve({
          kind: 'page',
          value: query.kind === 'recent'
            ? { schemaVersion: 'extraction-history-page.v1', kind: 'recent', items: [recent], nextCursor: null }
            : { schemaVersion: 'extraction-history-page.v1', kind: 'saved', items: [saved(linkedSource)], nextCursor: null },
        }));
      }));
    const openResult = vi.fn(async () => 'missing' as const);
    const session = new PostExtractionHistorySession({ owns: () => owns, openResult, request });
    session.setActive(true);
    session.setTab('history');
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    owns = false;
    session.dispose();
    pending.forEach(finish => finish());
    session.open(recent);
    await Promise.resolve();
    expect(session.snapshot().lanes.recent).toMatchObject({ phase: 'idle', items: [] });
    expect(openResult).not.toHaveBeenCalled();

    const unproven = { ...recent, sourceId: null };
    const nextRequest = vi.fn(async (query) => ({
      kind: 'page' as const,
      value: query.kind === 'recent'
        ? { schemaVersion: 'extraction-history-page.v1' as const, kind: 'recent' as const, items: [unproven], nextCursor: null }
        : { schemaVersion: 'extraction-history-page.v1' as const, kind: 'saved' as const, items: [saved(linkedSource)], nextCursor: null },
    }));
    const next = new PostExtractionHistorySession({ owns: () => true, request: nextRequest, openResult });
    next.setActive(true);
    next.setTab('history');
    await vi.waitFor(() => expect(visibleSavedItems(next.snapshot())).toEqual([saved(linkedSource)]));
    next.open(unproven);
    await vi.waitFor(() => expect(next.snapshot().notice).toBe('expired'));
    expect(next.snapshot().detail).toBeNull();
    expect(nextRequest.mock.calls.every(([query]) => query.kind !== 'source')).toBe(true);
    next.dispose();
    expect(next.snapshot().tab).toBe('places');
    expect(next.snapshot().lanes.saved.items).toEqual([]);
  });
});
