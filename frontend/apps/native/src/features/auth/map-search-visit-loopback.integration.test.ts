interface Server {
  close(fn: (error?: Error) => void): void;
  closeAllConnections(): void;
  listen(port: number, host: string, fn: () => void): void;
  address(): { port: number } | string | null;
}
interface Incoming extends AsyncIterable<Uint8Array> {
  url?: string;
  method?: string;
  headers: Record<string, string | undefined>;
  socket: { destroy(): void };
}
interface Outgoing {
  writeHead(status: number, headers?: Record<string, string | number>): void;
  end(body?: string): void;
}
const { createServer } = require('node:http') as {
  createServer(handler: (req: Incoming, res: Outgoing) => Promise<void>): Server;
};
import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativeMapSearchVisitRequester } from './map-search-visit-request';
import { NativeMapSearchSession } from '../map/map-search-controller';
import { NativeLocationVisitSession } from '../saved-place-card-detail/location-visit-controller';
const card = 'abcdef00-0000-4000-8000-000000000001';
const searchId = 'abcdef00-0000-4000-8000-000000000002';
const key = 'abcdef00-0000-4000-8000-000000000003';
const token = 'pp_at_v1.' + 'A'.repeat(43);
const sample = {
  latitude: 37.5,
  longitude: 126.9,
  accuracyMeters: 12,
  capturedAt: '2026-10-06T01:00:00.000Z',
};
const search = {
  schemaVersion: 'pinpop-map-place-search.v1',
  searchId,
  status: 'FOUND',
  results: [
    {
      resultId: `map:${searchId}:place:123`,
      kind: 'KAKAO_PLACE',
      providerPlaceId: '123',
      placeName: '경북대학교',
      categoryName: '교육,학문 > 학교 > 대학교',
      addressName: '대구 북구 대학로 80',
      roadAddressName: null,
      longitude: 128.612,
      latitude: 35.888,
      placeUrl: 'https://place.map.kakao.com/123',
      savedCardId: null,
    },
  ],
  selectionProof: 'opaque-map-proof',
  expiresAt: '2026-10-06T01:10:00Z',
};
const visited = {
  schemaVersion: 'pinpop-saved-place-visit-record.v2',
  visit: {
    visitId: key,
    visitCount: 1,
    lastVisitedAt: '2026-10-06T01:00:00.000000Z',
    executionStatus: 'VISITED',
    completedPlanRevision: null,
  },
  visitDay: '2026-10-06',
  nextEligibleAt: '2026-10-06T15:00:00.000000Z',
};
const zero = {
  schemaVersion: 'pinpop-saved-place-visit-state.v2',
  executionStatus: 'PENDING',
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  activePlan: null,
  visitDay: '2026-10-06',
  todayRecorded: false,
  nextEligibleAt: null,
  canRequestLocationVisit: true,
};
const servers: Server[] = [];
afterEach(async () => {
  await Promise.all(
    servers.splice(0).map(
      (s) =>
        new Promise<void>((resolve, reject) => {
          s.close((error) => (error ? reject(error) : resolve()));
          s.closeAllConnections();
        }),
    ),
  );
});
async function fixture(cacheControl?: string) {
  const calls: {
    path: string;
    method: string;
    body: unknown;
    key: string | undefined;
    authorization: string | undefined;
  }[] = [];
  let count = 0,
    unknown = false;
  const server = createServer(async (req, res) => {
    const parts: Uint8Array[] = [];
    let size = 0;
    for await (const part of req) {
      parts.push(part);
      size += part.byteLength;
    }
    const bytes = new Uint8Array(size);
    let offset = 0;
    for (const part of parts) {
      bytes.set(part, offset);
      offset += part.byteLength;
    }
    const text = new TextDecoder().decode(bytes);
    calls.push({
      path: req.url!,
      method: req.method!,
      body: text ? JSON.parse(text) : undefined,
      key: req.headers['idempotency-key'] as string | undefined,
      authorization: req.headers.authorization,
    });
    let body: unknown;
    if (req.url === '/api/v2/map-place-searches') body = search;
    else if (req.url === '/api/v2/saved-place-cards/from-map')
      body = { schemaVersion: 'pinpop-map-place-save.v1', cardId: card, outcome: 'CREATED' };
    else if (req.url?.endsWith('/visit-state'))
      body = count
        ? {
            ...zero,
            executionStatus: 'VISITED',
            visitCount: count,
            lastVisitedAt: visited.visit.lastVisitedAt,
            todayRecorded: true,
            nextEligibleAt: visited.nextEligibleAt,
            canRequestLocationVisit: false,
          }
        : zero;
    else if (req.url?.endsWith('/visits')) {
      count = Math.max(1, count);
      if (unknown) {
        unknown = false;
        req.socket.destroy();
        return;
      }
      body = visited;
    } else {
      res.writeHead(404);
      res.end();
      return;
    }
    const encoded = JSON.stringify(body);
    res.writeHead(200, {
      'Content-Type': 'application/json',
      'Content-Length': new TextEncoder().encode(encoded).byteLength,
      'Cache-Control':
        cacheControl ??
        (req.url === '/api/v2/map-place-searches' ||
        req.url === '/api/v2/saved-place-cards/from-map'
          ? 'private, no-store'
          : 'private, no-store, max-age=0'),
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
    });
    res.end(encoded);
  });
  servers.push(server);
  await new Promise<void>((r) => server.listen(0, '127.0.0.1', r));
  const address = server.address();
  if (!address || typeof address === 'string') throw new Error('Missing loopback listener');
  const wire = new NativeMapSearchVisitRequester({
    apiOrigin: `http://127.0.0.1:${address.port}`,
    fetch,
  });
  const normalized = async <T>(promise: Promise<T>) => {
    const result = await promise;
    if (typeof result === 'object' && result && 'kind' in result && result.kind === 'auth')
      throw new Error('Unexpected auth fixture');
    return result as Exclude<T, { kind: 'auth' }>;
  };
  const changed = vi.fn();
  const session = new NativeMapSearchSession(1, {
    epoch: () => 1,
    key: async () => key,
    now: () => Date.parse(sample.capturedAt),
    changed,
    search: (query, signal) => normalized(wire.search(token, query, signal)),
    save: (body, attempt, signal) => normalized(wire.save(token, body, attempt, signal)),
  });
  session.activate(true);
  const acquire = vi.fn(async () => ({ kind: 'success' as const, location: sample }));
  const visits = new NativeLocationVisitSession(1, {
    currentEpoch: () => 1,
    newKey: async () => key,
    read: (id, signal) => normalized(wire.state(token, id, signal)),
    request: (id, body, attempt, signal) =>
      normalized(wire.visit(token, id, body, attempt, signal)),
    acquire,
    settings: vi.fn(),
    changed,
  });
  return {
    session,
    visits,
    wire,
    calls,
    changed,
    acquire,
    commitUnknown: () => (unknown = true),
    laterCount: () => (count = 8),
  };
}
async function ready(read: () => boolean) {
  for (let i = 0; i < 100; i++) {
    if (read()) return;
    await new Promise((r) => setTimeout(r, 5));
  }
  throw new Error('Loopback did not settle');
}
describe('production Native search/save/visit transport and owner sessions on loopback', () => {
  it.each([
    'private, no-store',
    'no-store, private',
    'Private, No-Store',
    'private, no-store, max-age=0',
  ])(
    'accepts the W2 private cache directives %s for search and keyed save',
    async (cacheControl) => {
      const f = await fixture(cacheControl);
      expect((await f.wire.search(token, '경북대학교', new AbortController().signal)).kind).toBe(
        'success',
      );
      expect(
        (
          await f.wire.save(
            token,
            { selectionProof: search.selectionProof, resultId: search.results[0]!.resultId },
            key,
            new AbortController().signal,
          )
        ).kind,
      ).toBe('success');
      f.session.dispose();
      f.visits.dispose();
    },
  );
  it.each([
    'no-store',
    'private',
    'public, no-store',
    'private, no-store, max-age=1',
    'private, no-store, max-age=0, public',
    'private, no-store, no-store',
    'private, no-store,',
  ])('rejects unsafe or malformed private cache directives %s', async (cacheControl) => {
    const f = await fixture(cacheControl);
    expect((await f.wire.search(token, '경북대학교', new AbortController().signal)).kind).toBe(
      'transport',
    );
    expect(
      (
        await f.wire.save(
          token,
          { selectionProof: search.selectionProof, resultId: search.results[0]!.resultId },
          key,
          new AbortController().signal,
        )
      ).kind,
    ).toBe('transport');
    f.session.dispose();
    f.visits.dispose();
  });
  it('searches any Kakao POI, selection writes zero, explicit save uses only proof/result, visit refetches authoritative count', async () => {
    const f = await fixture();
    f.session.input(' 경북대학교 ');
    await f.session.search();
    f.session.select(search.results[0]!.resultId);
    expect(f.calls).toHaveLength(1);
    expect(f.session.snapshot().selected).toMatchObject({ placeName: '경북대학교' });
    await f.session.save();
    expect(f.session.snapshot().savedCardId).toBe(card);
    expect(f.calls[1]).toMatchObject({
      method: 'POST',
      path: '/api/v2/saved-place-cards/from-map',
      body: { selectionProof: search.selectionProof, resultId: search.results[0]!.resultId },
      key,
    });
    const stamp = f.visits.forCard(card);
    stamp.activate(true);
    await ready(() => stamp.snapshot().readPhase === 'ready');
    expect(f.acquire).not.toHaveBeenCalled();
    await stamp.record();
    await ready(() => stamp.snapshot().visitState?.visitCount === 1);
    expect(f.calls.find((c) => c.path.endsWith('/visits'))).toMatchObject({
      body: { completionMethod: 'LOCATION', location: sample },
      key,
    });
    expect(f.changed).toHaveBeenCalledTimes(2);
    expect(f.calls.every((c) => c.authorization === `Bearer ${token}`)).toBe(true);
    f.session.dispose();
    f.visits.dispose();
  });
  it('unknown committed visit replays identical key/body after foreground, then reads newer count instead of stale receipt count', async () => {
    const f = await fixture();
    const stamp = f.visits.forCard(card);
    stamp.activate(true);
    await ready(() => stamp.snapshot().readPhase === 'ready');
    f.commitUnknown();
    await stamp.record();
    expect(stamp.snapshot().phase).toBe('retry');
    f.laterCount();
    stamp.activate(false);
    stamp.activate(true);
    await ready(() => stamp.snapshot().visitState?.visitCount === 8);
    await stamp.record();
    await ready(() => stamp.snapshot().readPhase === 'ready');
    const writes = f.calls.filter((c) => c.path.endsWith('/visits'));
    expect(writes).toHaveLength(2);
    expect(writes[1]!.body).toEqual(writes[0]!.body);
    expect(writes[1]!.key).toBe(writes[0]!.key);
    expect(f.acquire).toHaveBeenCalledOnce();
    expect(stamp.snapshot().visitState?.visitCount).toBe(8);
    expect(stamp.snapshot().message).not.toContain('+1');
    f.visits.dispose();
    f.session.dispose();
  });
  it('rejects untrusted response envelopes and never sends a malformed key or location body', async () => {
    const r = new NativeMapSearchVisitRequester({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(
        async () =>
          new Response(JSON.stringify(search), {
            headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
          }),
      ),
    });
    expect(await r.search(token, '대구 학교', new AbortController().signal)).toEqual({
      kind: 'transport',
    });
    expect(() =>
      r.save(
        token,
        { selectionProof: search.selectionProof, resultId: search.results[0]!.resultId },
        'bad',
        new AbortController().signal,
      ),
    ).toThrow();
    expect(() =>
      r.visit(
        token,
        card,
        { completionMethod: 'LOCATION', location: { ...sample, latitude: NaN } },
        key,
        new AbortController().signal,
      ),
    ).toThrow();
  });
});
