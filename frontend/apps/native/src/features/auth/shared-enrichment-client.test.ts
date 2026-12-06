import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  SharedEnrichmentItem,
  SharedEnrichmentProjection,
  SharedEnrichmentResponse,
  SharedPlaceImage,
} from '@pinpop/shared';
import { NativeSharedEnrichmentClient } from './shared-enrichment-client';
import { naverParsed } from './naver-direct-test-fixtures';
const card = '10000000-0000-4000-8000-000000000001',
  epoch = '20000000-0000-4000-8000-000000000001';
const place = '30000000-0000-5000-8000-000000000001',
  incarnation = '40000000-0000-4000-8000-000000000001';
const start = Date.parse('2026-10-22T00:00:00Z');
const stamp = (ms: number) => new Date(ms).toISOString().replace('.000Z', 'Z');
const photo = (n: number): SharedPlaceImage => {
  const id = '50000000-0000-4000-8000-' + String(n).padStart(12, '0');
  return {
    id,
    url: `https://api.example.test/api/v2/saved-place-cards/${card}/enrichment/images/${id}`,
    width: 640,
    height: 480,
    order: n - 1,
    label: `장소 사진 ${n}` as SharedPlaceImage['label'],
    displayUntil: stamp(start + 3600000),
  };
};
const row = (patch: Partial<SharedEnrichmentItem> = {}): SharedEnrichmentItem => ({
  cardId: card,
  publicPlaceId: place,
  algorithmVersion: 'shared-place-enrichment.v1',
  incarnationId: incarnation,
  generation: '1',
  publicationRevision: '1',
  cacheState: 'FRESH',
  textStatus: 'EMPTY',
  imageStatus: 'READY',
  textValidity: null,
  researchedAt: stamp(start),
  freshUntil: stamp(start + 3600000),
  displayUntil: stamp(start + 3600000),
  retryAfter: null,
  processingDeadline: null,
  images: [photo(1), photo(2)],
  ...patch,
});
const response = (
  item: SharedEnrichmentItem,
  projection: SharedEnrichmentProjection,
): SharedEnrichmentResponse => ({
  schemaVersion: 'pinpop-shared-place-enrichment.v1',
  dataEpoch: epoch,
  projection,
  evaluatedAt: stamp(Math.floor(Date.now() / 1000) * 1000),
  items: [projection === 'DETAIL' ? { ...item, enrichment: item.enrichment ?? null } : item],
});
const problem = (status: 404 | 429 | 503, retryAfterMs?: number) => ({
  kind: 'problem' as const,
  problem: {
    type: 'https://pinpop.example/problems/shared-place-enrichment' as const,
    title: 'Shared place enrichment request failed' as const,
    status,
    code:
      status === 404
        ? ('NOT_FOUND' as const)
        : status === 429
          ? ('RATE_LIMITED' as const)
          : ('UNAVAILABLE' as const),
    retryable: status !== 404,
  },
  retryAfterMs,
});
const flush = async () => {
  for (let i = 0; i < 16; i++) await Promise.resolve();
};
const clients: NativeSharedEnrichmentClient[] = [];
function setup(
  query: (ids: readonly string[], p: SharedEnrichmentProjection, s: AbortSignal) => Promise<any>,
  image: (id: string, p: SharedPlaceImage, s: AbortSignal) => Promise<any>,
) {
  const port = {
    query: vi.fn(query),
    image: vi.fn(image),
    refresh: vi.fn(async () => ({ kind: 'transport' as const })),
  };
  const client = new NativeSharedEnrichmentClient(port, () => Date.now());
  clients.push(client);
  client.setScope('owner/session/epoch');
  return { client, port };
}
beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(start);
});
afterEach(() => {
  for (const client of clients) client.setScope(null);
  clients.length = 0;
  vi.useRealTimers();
});
describe('shared native memory lifecycle', () => {
  it('keeps information loading through the existing polling cycle and reveals the completed graph', async () => {
    const parsed = naverParsed();
    let item = row({cacheState: 'REFRESHING', textStatus: 'PROCESSING', imageStatus: 'PENDING',
      processingDeadline: stamp(start + 300000), images: []});
    const {client, port} = setup(async (_ids, p) => ({kind: 'success', value: response(item, p)}), vi.fn());
    expect(client.informationLoading(card)).toBe(true);
    client.watch([card], 'DETAIL'); await flush();
    expect(client.informationLoading(card)).toBe(true);
    item = row({textStatus: 'READY', imageStatus: 'PROCESSING', cacheState: 'REFRESHING',
      processingDeadline: stamp(start + 300000), publicationRevision: '2', textValidity: {displayUntil: null}, images: [],
      enrichment: {schemaVersion: 'pinpop-shared-place-facts.v1', graph: {...parsed.enrichment!, policyVersion: 'shared-place-enrichment.v1'}, freshness: parsed.freshness!}});
    await vi.advanceTimersByTimeAsync(2000); await flush();
    expect(port.query).toHaveBeenCalledTimes(2);
    expect(client.informationLoading(card)).toBe(false);
    expect(client.snapshot()[card]?.enrichment?.graph.facts).toEqual(parsed.enrichment!.facts);
    expect(port.refresh).not.toHaveBeenCalled();
    // Recollection must not cover already usable information with a skeleton.
    item = {...item, textStatus: 'PROCESSING'};
    client.invalidate([card]); await flush();
    expect(client.informationLoading(card)).toBe(false);
  });

  it.each(['EMPTY', 'FAILED', 'SKIPPED', 'NOT_COLLECTED'] as const)('stops the information skeleton on terminal %s', async status => {
    const {client} = setup(async (_ids, p) => ({kind: 'success', value: response(row({
      cacheState: status, textStatus: status, imageStatus: status, images: [],
    }), p)}), vi.fn());
    client.watch([card], 'DETAIL'); await flush();
    expect(client.informationLoading(card)).toBe(false);
  });

  it('waits for a DETAIL graph after SUMMARY but ends the initial placeholder on read failure', async () => {
    const {client, port} = setup(async (_ids, p) => p === 'SUMMARY'
      ? {kind: 'success', value: response(row({textStatus: 'READY', textValidity: {displayUntil: null}, images: []}), p)}
      : {kind: 'transport'}, vi.fn());
    client.watch([card], 'SUMMARY'); await flush();
    expect(client.informationLoading(card)).toBe(true);
    client.watch([card], 'DETAIL'); await flush();
    expect(client.informationLoading(card)).toBe(false);
    client.setForeground(false);
    expect(client.informationLoading(card)).toBe(false);
    client.setForeground(true); await flush();
    expect(client.informationLoading(card)).toBe(false);
    client.setScope('next-owner');
    expect(client.informationLoading(card)).toBe(true);
    await flush();
    expect(client.informationLoading(card)).toBe(false);
    expect(port.refresh).not.toHaveBeenCalled();
  });

  it('marks an existing photo as loading until its bytes arrive and reuses it on archive reentry', async () => {
    let release!: (value: {kind: 'success'; value: string}) => void;
    const {client} = setup(
      async (_ids, p) => ({kind: 'success', value: response(row({images: [photo(1)]}), p)}),
      () => new Promise(resolve => {release = resolve;}),
    );
    expect(client.loadingPhotoCardIds([card])).toEqual([card]);
    const stop = client.watch([card], 'SUMMARY');
    await flush();
    expect(client.photos([card])[card]?.images).toEqual([]);
    expect(client.loadingPhotoCardIds([card])).toEqual([card]);
    release({kind: 'success', value: 'data:image/webp;base64,synthetic'});
    await flush();
    expect(client.loadingPhotoCardIds([card])).toEqual([]);
    stop(); client.watch([card], 'SUMMARY');
    expect(client.photos([card])[card]?.images).toHaveLength(1);
    expect(client.loadingPhotoCardIds([card])).toEqual([]);
    client.setForeground(false);
    expect(client.loadingPhotoCardIds([card])).toEqual([card]);
    client.setForeground(true);
    expect(client.loadingPhotoCardIds([card])).toEqual([card]);
    await flush();
    expect(client.loadingPhotoCardIds([card])).toEqual([]);
  });
  it('releases the archive skeleton for confirmed empty images and failed metadata reads', async () => {
    for (const queryResult of [
      {kind: 'success', value: response(row({images: [], imageStatus: 'EMPTY'}), 'SUMMARY')},
      {kind: 'transport'},
    ]) {
      const {client} = setup(async () => queryResult, async () => ({kind: 'transport'}));
      expect(client.loadingPhotoCardIds([card])).toEqual([card]);
      client.watch([card], 'SUMMARY');
      await flush();
      expect(client.loadingPhotoCardIds([card])).toEqual([]);
    }
  });
  it('releases the archive skeleton when all photo download attempts fail', async () => {
    const {client} = setup(
      async (_ids, p) => ({kind: 'success', value: response(row({images: [photo(1)]}), p)}),
      async () => ({kind: 'transport'}),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    expect(client.loadingPhotoCardIds([card])).toEqual([card]);
    await vi.advanceTimersByTimeAsync(2000);
    await flush();
    expect(client.photos([card])[card]?.images).toEqual([]);
    expect(client.loadingPhotoCardIds([card])).toEqual([]);
  });
  it('observes delayed photos after 40 seconds and shares one read across detail and thumbnail', async () => {
    const { client, port } = setup(
      async (_ids, p) => ({
        kind: 'success',
        value: response(
          Date.now() - start < 40000
            ? row({
                cacheState: 'REFRESHING',
                textStatus: 'READY',
                imageStatus: 'PENDING',
                processingDeadline: stamp(start + 300000),
                images: [],
              })
            : row({ publicationRevision: '3' }),
          p,
        ),
      }),
      async () => ({ kind: 'success', value: 'data:image/webp;base64,synthetic' }),
    );
    client.watch([card], 'DETAIL');
    client.watch([card], 'SUMMARY');
    await flush();
    expect(client.photos([card])[card]?.images).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(40000);
    await flush();
    expect(client.photos([card])[card]?.images).toHaveLength(2);
    expect(port.query.mock.calls.length).toBeLessThanOrEqual(15);
    expect(port.refresh).not.toHaveBeenCalled();
  });
  it('limits transient attempts and obeys Retry-After before recovery grants one attempt', async () => {
    const { client, port } = setup(
      async (_ids, p) => ({ kind: 'success', value: response(row({ images: [photo(1)] }), p) }),
      async () => problem(429, 10000),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    expect(port.image).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(9999);
    expect(port.image).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(port.image).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(20000);
    expect(port.image).toHaveBeenCalledTimes(2);
    client.invalidate([card]);
    await flush();
    expect(port.image).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(10000);
    expect(port.image).toHaveBeenCalledTimes(3);
  });
  it('404 triggers exactly one read per asset revision and never a provider refresh', async () => {
    const { client, port } = setup(
      async (_ids, p) => ({ kind: 'success', value: response(row({ images: [photo(1)] }), p) }),
      async () => problem(404),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    expect(port.image).toHaveBeenCalledTimes(1);
    expect(port.query).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(60000);
    expect(port.image).toHaveBeenCalledTimes(1);
    expect(port.refresh).not.toHaveBeenCalled();
  });
  it('decode failure advances thumbnails, stays suppressed on recovery and resets on publication', async () => {
    let revision = '1';
    const { client, port } = setup(
      async (_ids, p) => ({
        kind: 'success',
        value: response(row({ publicationRevision: revision }), p),
      }),
      async (_id, image) => ({ kind: 'success', value: 'data:image/webp;base64,' + image.id }),
    );
    const unwatch = client.watch([card], 'SUMMARY');
    await flush();
    expect(port.image).toHaveBeenCalledTimes(1);
    client.decodedFailed(card, photo(1).id);
    await flush();
    expect(client.photos([card])[card]!.images[0]!.id).toBe(photo(2).id);
    unwatch();
    client.watch([card], 'SUMMARY');
    await flush();
    expect(port.image).toHaveBeenCalledTimes(2);
    client.setForeground(false);
    client.setForeground(true);
    await flush();
    expect(port.image).toHaveBeenCalledTimes(2);
    client.invalidate([card]);
    await flush();
    expect(port.image).toHaveBeenCalledTimes(2);
    revision = '2';
    client.invalidate([card]);
    await flush();
    expect(client.photos([card])[card]!.images[0]!.id).toBe(photo(1).id);
  });
  it('hides cached content until a foreground read and rejects late old auth image bytes', async () => {
    let release!: (x: any) => void;
    let delayed = false;
    const { client } = setup(
      async (_ids, p) => {
        if (delayed)
          return new Promise((resolve) => {
            release = resolve;
          });
        return { kind: 'success', value: response(row(), p) };
      },
      async () => ({ kind: 'success', value: 'data:image/webp;base64,synthetic' }),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    expect(client.photos([card])[card]!.images).toHaveLength(1);
    client.setForeground(false);
    expect(client.snapshot()).toEqual({});
    delayed = true;
    client.setForeground(true);
    expect(client.snapshot()).toEqual({});
    client.setScope(null);
    release({ kind: 'success', value: response(row(), 'SUMMARY') });
    await flush();
    expect(client.snapshot()).toEqual({});
    expect(client.photos([card])).toEqual({});
  });
  it('purges removed card bytes and never requests that card from its old watcher', async () => {
    let pending = false,
      release!: (x: any) => void;
    const { client, port } = setup(
      async (_ids, p) =>
        pending
          ? new Promise((resolve) => {
              release = resolve;
            })
          : { kind: 'success', value: response(row(), p) },
      async () => ({ kind: 'success', value: 'data:image/webp;base64,synthetic' }),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    expect(client.photos([card])[card]?.images).toHaveLength(1);
    pending = true;
    client.forget([card]);
    expect(client.photos([card])).toEqual({});
    await flush();
    expect(port.query).toHaveBeenCalledTimes(1);
    const next = client.watch([card], 'SUMMARY');
    await flush();
    expect(port.query).toHaveBeenCalledTimes(2);
    release(problem(404));
    await flush();
    expect(client.photos([card])).toEqual({});
    next();
  });
  it('drops an in-flight batch that includes the removed card and keeps demand for the other card', async () => {
    const sibling = '10000000-0000-4000-8000-000000000002';
    const { client, port } = setup(() => new Promise(() => {}), vi.fn());
    client.watch([card, sibling], 'SUMMARY');
    expect(port.query.mock.calls[0]?.[0]).toEqual([card, sibling]);
    const originalSignal = port.query.mock.calls[0]![2];

    client.forget([card]);
    expect(originalSignal.aborted).toBe(true);
    expect(port.query.mock.calls.slice(1).every(([ids]) => !ids.includes(card))).toBe(true);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(port.query).toHaveBeenLastCalledWith([sibling], 'SUMMARY', expect.any(AbortSignal));
  });
  it('a successful metadata read after connection failure grants only one image recovery attempt', async () => {
    let offline = false;
    const { client, port } = setup(
      async (_ids, p) =>
        offline
          ? { kind: 'transport' }
          : { kind: 'success', value: response(row({ images: [photo(1)] }), p) },
      async () => ({ kind: 'transport' }),
    );
    client.watch([card], 'SUMMARY');
    await flush();
    await vi.advanceTimersByTimeAsync(2000);
    expect(port.image).toHaveBeenCalledTimes(2);
    offline = true;
    await vi.advanceTimersByTimeAsync(58000);
    expect(port.image).toHaveBeenCalledTimes(2);
    offline = false;
    await vi.advanceTimersByTimeAsync(60000);
    await flush();
    expect(port.image).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(2000);
    expect(port.image).toHaveBeenCalledTimes(3);
  });

  it('loads only the selected image and one neighbor until the user selects the next page', async () => {
    const { client, port } = setup(
      async (_ids, p) => ({
        kind: 'success',
        value: response(row({ images: [photo(1), photo(2), photo(3)] }), p),
      }),
      async (_id, image) => ({ kind: 'success', value: 'data:image/webp;base64,' + image.id }),
    );
    client.watch([card], 'DETAIL');
    await flush();
    expect(port.image.mock.calls.map((call) => call[1].id)).toEqual([photo(1).id, photo(2).id]);
    expect(client.photos([card], 'DETAIL')[card]?.images).toHaveLength(3);
    expect(client.photos([card], 'DETAIL')[card]?.images[2]?.url).toBe('');
    client.selectImage(card, photo(2).id);
    await flush();
    expect(port.image.mock.calls.map((call) => call[1].id)).toEqual([
      photo(1).id,
      photo(2).id,
      photo(3).id,
    ]);
  });
  it('keeps a fenced card hidden when only its sibling was accepted by the foreground batch', async () => {
    const other = '10000000-0000-4000-8000-000000000002';
    const rows = (ids: readonly string[]) =>
      ids.map((id) =>
        row({
          cardId: id,
          publicPlaceId: id === card ? place : '30000000-0000-5000-8000-000000000002',
          images: [],
        }),
      );
    const waiting: ((value: any) => void)[] = [];
    let delayed = false;
    const { client } = setup(
      async (ids, p) =>
        delayed
          ? new Promise((resolve) => waiting.push(resolve))
          : { kind: 'success', value: { ...response(row(), p), items: rows(ids) } },
      async () => ({ kind: 'transport' }),
    );
    client.watch([card, other], 'SUMMARY');
    await flush();
    expect(Object.keys(client.snapshot())).toHaveLength(2);
    client.setForeground(false);
    delayed = true;
    client.setForeground(true);
    client.invalidate([card]);
    waiting.shift()!({
      kind: 'success',
      value: { ...response(row(), 'SUMMARY'), items: rows([card, other]) },
    });
    await flush();
    expect(client.snapshot()[card]).toBeUndefined();
    expect(client.snapshot()[other]).toBeDefined();
    waiting.shift()!({
      kind: 'success',
      value: { ...response(row(), 'SUMMARY'), items: rows([card]) },
    });
    await flush();
    expect(client.snapshot()[card]).toBeDefined();
  });
});

it('keeps archive thumbnails empty while detail assets are pending, without decode failures', async () => {
  let complete!: (value: any) => void;
  const { client, port } = setup(
    async (_ids, p) => ({ kind: 'success', value: response(row({ images: [photo(1)] }), p) }),
    async () =>
      new Promise((resolve) => {
        complete = resolve;
      }),
  );
  client.watch([card], 'SUMMARY');
  client.watch([card], 'DETAIL');
  await flush();
  expect(client.photos([card], 'DETAIL')[card]!.images[0]!.url).toBe('');
  expect(client.photos([card], 'SUMMARY')[card]!.images).toEqual([]);
  complete({ kind: 'success', value: 'data:image/webp;base64,synthetic' });
  await flush();
  expect(client.photos([card], 'SUMMARY')[card]!.images[0]!.url).toContain('data:image/webp');
  expect(port.image).toHaveBeenCalledTimes(1);
});

it('retains the loaded archive thumbnail across text publication while later carousel pages are selected', async () => {
  let revision = '1';
  const { client, port } = setup(
    async (_ids, p) => ({
      kind: 'success',
      value: response(
        row({ publicationRevision: revision, images: [photo(1), photo(2), photo(3)] }),
        p,
      ),
    }),
    async (_id, image) => ({ kind: 'success', value: 'data:image/webp;base64,' + image.id }),
  );
  client.watch([card], 'SUMMARY');
  client.watch([card], 'DETAIL');
  await flush();
  client.selectImage(card, photo(3).id);
  await flush();
  const before = client.photos([card], 'SUMMARY')[card]!.images[0]!;
  expect(before.id).toBe(photo(1).id);
  const calls = port.image.mock.calls.length;
  revision = '2';
  client.invalidate([card]);
  await flush();
  expect(client.photos([card], 'SUMMARY')[card]!.images[0]).toEqual(before);
  expect(port.image.mock.calls.length).toBe(calls);
});

it('keeps one demanded first-photo request across introduction and second-photo publications', async () => {
  const parsed = naverParsed();
  const first = photo(1), second = photo(2);
  let current = row({cacheState: 'REFRESHING', imageStatus: 'PROCESSING',
    processingDeadline: stamp(start + 300000), images: [first]});
  const pending = new Map<string, (result: {kind: 'success'; value: string}) => void>();
  const {client, port} = setup(
    async (_ids, projection) => ({kind: 'success', value: response(current, projection)}),
    async (_id, image) => new Promise(resolve => pending.set(image.id, resolve)),
  );
  client.watch([card], 'SUMMARY');
  client.watch([card], 'DETAIL');
  await flush();
  const firstRequest = pending.get(first.id)!;
  current = {...current, publicationRevision: '2', textStatus: 'READY',
    textValidity: {displayUntil: current.displayUntil},
    enrichment: {schemaVersion: 'pinpop-shared-place-facts.v1',
      graph: {...parsed.enrichment!, policyVersion: 'shared-place-enrichment.v1'}, freshness: parsed.freshness!}};
  await vi.advanceTimersByTimeAsync(2000);
  expect(client.snapshot()[card]!.publicationRevision).toBe('2');
  current = {...current, publicationRevision: '3', images: [first, second]};
  await vi.advanceTimersByTimeAsync(2000);
  expect(client.snapshot()[card]!.publicationRevision).toBe('3');
  const firstCalls = () => port.image.mock.calls.filter(([, image]) => image.id === first.id);
  expect(firstCalls()).toHaveLength(1);
  expect(firstCalls()[0]![2].aborted).toBe(false);
  expect(pending.get(first.id)).toBe(firstRequest);
  expect(client.photos([card], 'SUMMARY')[card]!.images).toEqual([]);
  firstRequest({kind: 'success', value: 'data:image/webp;base64,first'});
  await flush();
  expect(client.snapshot()[card]!.cacheState).toBe('REFRESHING');
  const thumbnail = client.photos([card], 'SUMMARY')[card]!.images[0]!;
  expect(thumbnail).toMatchObject({id: first.id, url: 'data:image/webp;base64,first'});
  client.selectImage(card, second.id);
  pending.get(second.id)!({kind: 'success', value: 'data:image/webp;base64,second'});
  await flush();
  expect(client.photos([card], 'DETAIL')[card]!.images.map(({url}) => url))
    .toEqual([thumbnail.url, 'data:image/webp;base64,second']);
  const observed: string[] = [];
  const stop = client.subscribe(() => observed.push(client.photos([card], 'SUMMARY')[card]?.images[0]?.url ?? ''));
  current = {...current, publicationRevision: '4', cacheState: 'FRESH', imageStatus: 'READY', processingDeadline: null};
  await vi.advanceTimersByTimeAsync(2000);
  expect(client.snapshot()[card]!.publicationRevision).toBe('4');
  const finalReads = port.query.mock.calls.length;
  await vi.advanceTimersByTimeAsync(10000);
  stop();
  expect(observed.length).toBeGreaterThan(0);
  expect(new Set(observed)).toEqual(new Set([thumbnail.url]));
  expect(firstCalls()).toHaveLength(1);
  expect(port.query).toHaveBeenCalledTimes(finalReads);
});

it('counts a carried retry as the first attempt of its new publication', async () => {
  let current = row({cacheState: 'REFRESHING', imageStatus: 'PROCESSING',
    processingDeadline: stamp(start + 300000), images: [photo(1)]});
  let completeRetry!: (result: ReturnType<typeof problem>) => void;
  let attempts = 0;
  const {client, port} = setup(
    async (_ids, projection) => ({kind: 'success', value: response(current, projection)}),
    async () => {
      attempts++;
      if (attempts === 1) return problem(503);
      if (attempts === 2) return new Promise(resolve => {completeRetry = resolve;});
      return {kind: 'success', value: 'data:image/webp;base64,recovered'};
    },
  );
  client.watch([card], 'SUMMARY');
  await flush();
  await vi.advanceTimersByTimeAsync(2000);
  expect(port.image).toHaveBeenCalledTimes(2);
  current = {...current, publicationRevision: '2'};
  await vi.advanceTimersByTimeAsync(2000);
  expect(client.snapshot()[card]!.publicationRevision).toBe('2');
  expect(port.image.mock.calls[1]![2].aborted).toBe(false);
  expect(port.image).toHaveBeenCalledTimes(2);
  completeRetry(problem(503));
  await flush();
  await vi.advanceTimersByTimeAsync(2000);
  expect(port.image).toHaveBeenCalledTimes(3);
  expect(client.photos([card])[card]!.images[0]!.url).toBe('data:image/webp;base64,recovered');
});

it.each(['removed', 'generation', 'incarnation', 'session', 'foreground', 'forgotten', 'unwatched'] as const)(
  'discards late bytes from a carried request after %s changes', async (fence) => {
    const image = photo(1);
    let current = row({images: [image]});
    const pending: {signal: AbortSignal; complete: (result: {kind: 'success'; value: string}) => void}[] = [];
    const {client} = setup(
      async (_ids, projection) => ({kind: 'success', value: response(current, projection)}),
      async (_id, _image, signal) => new Promise(complete => pending.push({signal, complete})),
    );
    const stop = client.watch([card], 'SUMMARY');
    await flush();
    current = {...current, publicationRevision: '2'};
    client.invalidate([card]);
    await flush();
    expect(pending).toHaveLength(1);
    expect(pending[0]!.signal.aborted).toBe(false);

    if (fence === 'removed' || fence === 'generation' || fence === 'incarnation') {
      current = {...current, publicationRevision: '3',
        ...(fence === 'removed' ? {images: [], displayUntil: null, imageStatus: 'EMPTY'} :
          fence === 'generation' ? {generation: '2'} : {incarnationId: '40000000-0000-4000-8000-000000000002'})};
      client.invalidate([card]);
      await flush();
      if (fence === 'removed') {
        current = {...current, publicationRevision: '4', images: [image], displayUntil: image.displayUntil, imageStatus: 'READY'};
        client.invalidate([card]);
      }
    } else if (fence === 'session') {
      client.setScope(null);
      client.setScope('owner/other-session/epoch');
    } else if (fence === 'foreground') {
      client.setForeground(false);
      client.setForeground(true);
    } else if (fence === 'forgotten') {
      client.forget([card]);
      client.watch([card], 'SUMMARY');
    } else {
      stop();
      client.watch([card], 'SUMMARY');
    }
    await flush();
    expect(pending[0]!.signal.aborted).toBe(true);
    expect(pending).toHaveLength(2);
    pending[1]!.complete({kind: 'success', value: 'data:image/webp;base64,new'});
    await flush();
    pending[0]!.complete({kind: 'success', value: 'data:image/webp;base64,old'});
    await flush();
    expect(client.photos([card], 'SUMMARY')[card]!.images[0]!.url).toBe('data:image/webp;base64,new');
  },
);

it('rejects carried bytes at a shortened deadline before the expiry timer runs', async () => {
  let current = row({images: [photo(1)]});
  let complete!: (result: {kind: 'success'; value: string}) => void;
  const {client, port} = setup(
    async (_ids, projection) => ({kind: 'success', value: response(current, projection)}),
    async () => new Promise(resolve => {complete = resolve;}),
  );
  client.watch([card], 'SUMMARY');
  await flush();
  const deadline = stamp(start + 5000);
  current = {...current, publicationRevision: '2', displayUntil: deadline,
    images: [{...photo(1), displayUntil: deadline}]};
  client.invalidate([card]);
  await flush();
  expect(port.image).toHaveBeenCalledTimes(1);
  const signal = port.image.mock.calls[0]![2];
  expect(signal.aborted).toBe(false);
  vi.setSystemTime(start + 5000);
  const displayed: string[] = [];
  const stop = client.subscribe(() => displayed.push(...(client.photos([card])[card]?.images ?? []).map(image => image.url)));
  complete({kind: 'success', value: 'data:image/webp;base64,expired'});
  await flush();
  stop();
  expect(signal.aborted).toBe(true);
  expect(displayed).toEqual([]);
  expect(client.photos([card])[card]?.images).toEqual([]);
  expect(port.image).toHaveBeenCalledTimes(1);
});

it('shows Naver facts with three stale photos during the web wait, then rejects a revoked replacement', async () => {
  const [first, second, third, replacement] = [photo(1), photo(2), photo(3), photo(4)] as const;
  const parsed = naverParsed();
  let current = row({cacheState: 'STALE', freshUntil: stamp(start - 1000), images: [first, second, third]});
  let releaseReplacement!: (result: {kind: 'success'; value: string}) => void;
  const display = (id: string) => 'data:image/webp;base64,' + id;
  const {client, port} = setup(
    async (_ids, projection) => ({kind: 'success', value: response(current, projection)}),
    async (_cardId, image) => image.id === replacement.id
      ? new Promise(resolve => {releaseReplacement = resolve;})
      : {kind: 'success', value: display(image.id)},
  );
  client.watch([card], 'DETAIL');
  client.watch([card], 'SUMMARY');
  await flush();
  const historicalThumbnail = client.photos([card])[card]!.images[0];
  current = {...current, generation: '2', publicationRevision: '2', cacheState: 'REFRESHING',
    textStatus: 'PROCESSING', imageStatus: 'PROCESSING', processingDeadline: stamp(start + 300000),
    textValidity: {displayUntil: null}, enrichment: {schemaVersion: 'pinpop-shared-place-facts.v1',
      graph: {...parsed.enrichment!, policyVersion: 'shared-place-enrichment.v1'}, freshness: parsed.freshness!}};
  client.invalidate([card]);
  await flush();
  expect(client.informationLoading(card)).toBe(false);
  expect(client.snapshot()[card]?.enrichment?.graph.facts).toEqual(parsed.enrichment!.facts);
  expect(client.photos([card], 'DETAIL')[card]!.images.map(image => image.id)).toEqual([first.id, second.id, third.id]);
  expect(client.photos([card])[card]!.images[0]).toEqual(historicalThumbnail);

  current = {...current, publicationRevision: '3', images: [replacement, first, second]};
  await vi.advanceTimersByTimeAsync(2000);
  expect(client.photos([card], 'DETAIL')[card]!.images.map(image => image.id)).toEqual([replacement.id, first.id, second.id]);
  const replacementRequests = port.image.mock.calls.filter(([, image]) => image.id === replacement.id);
  expect(replacementRequests).toHaveLength(1);
  current = {...current, publicationRevision: '4', images: [first, second]};
  await vi.advanceTimersByTimeAsync(2000);
  expect(replacementRequests[0]![2].aborted).toBe(true);
  releaseReplacement({kind: 'success', value: display(replacement.id)});
  await flush();
  expect(client.photos([card], 'DETAIL')[card]!.images.map(image => image.id)).toEqual([first.id, second.id]);
  expect(client.photos([card])[card]!.images[0]).toEqual(historicalThumbnail);
});

it('aborts orphaned downloads immediately, preserves attempt budgets and ignores their late completions', async () => {
  const pending: { signal: AbortSignal; done: (value: any) => void }[] = [];
  const { client, port } = setup(
    async (_ids, p) => ({ kind: 'success', value: response(row(), p) }),
    async (_id, _photo, signal) =>
      new Promise((resolve) => pending.push({ signal, done: resolve })),
  );
  const stop = client.watch([card], 'DETAIL');
  await flush();
  expect(pending).toHaveLength(2);
  stop();
  expect(pending.every((p) => p.signal.aborted)).toBe(true);
  const again = client.watch([card], 'DETAIL');
  await flush();
  expect(pending).toHaveLength(4);
  pending[0]!.done({ kind: 'success', value: 'data:image/webp;base64,old' });
  pending[1]!.done({ kind: 'success', value: 'data:image/webp;base64,old' });
  await flush();
  expect(client.photos([card], 'DETAIL')[card]!.images.every((p) => p.url === '')).toBe(true);
  again();
  client.watch([card], 'DETAIL');
  await flush();
  expect(port.image).toHaveBeenCalledTimes(4);
  expect(port.refresh).not.toHaveBeenCalled();
});
it('preserves downloads demanded by other detail/summary consumers and releases only the abandoned neighbor', async () => {
  const signals: AbortSignal[] = [];
  const { client } = setup(
    async (_ids, p) => ({
      kind: 'success',
      value: response(row({ images: [photo(1), photo(2), photo(3)] }), p),
    }),
    async (_id, _p, signal) => {
      signals.push(signal);
      return new Promise(() => {});
    },
  );
  const a = client.watch([card], 'DETAIL'),
    b = client.watch([card], 'DETAIL'),
    summary = client.watch([card], 'SUMMARY');
  await flush();
  a();
  expect(signals.map((s) => s.aborted)).toEqual([false, false]);
  client.selectImage(card, photo(3).id);
  expect(signals.map((s) => s.aborted)).toEqual([false, false]);
  b();
  expect(signals.map((s) => s.aborted)).toEqual([false, true]);
  summary();
  expect(signals.every((s) => s.aborted)).toBe(true);
});
it('gives a newly selected card both freed slots even when an aborted transport never settles', async () => {
  const other = '10000000-0000-4000-8000-000000000002';
  const signals: { id: string; signal: AbortSignal }[] = [];
  const { client } = setup(
    async (ids, p) => ({
      kind: 'success',
      value: {
        ...response(row(), p),
        items: ids.map((id) => ({
          ...row(),
          cardId: id,
          ...(p === 'DETAIL' ? { enrichment: null } : {}),
        })),
      },
    }),
    async (id, _p, signal) => {
      signals.push({ id, signal });
      return new Promise(() => {});
    },
  );
  const stop = client.watch([card], 'DETAIL');
  await flush();
  stop();
  client.watch([other], 'DETAIL');
  await flush();
  expect(signals.map((s) => [s.id, s.signal.aborted])).toEqual([
    [card, true],
    [card, true],
    [other, false],
    [other, false],
  ]);
});

it('cancels unused metadata reads so a rapid third selection starts immediately and preserves shared batches', async () => {
  const signals: AbortSignal[] = [];
  const pending: (() => void)[] = [];
  const { client, port } = setup(
    async (_ids, p, signal) =>
      new Promise((resolve) => {
        signals.push(signal);
        pending.push(() => resolve({ kind: 'success', value: response(row(), p) }));
      }),
    async () => ({ kind: 'transport' }),
  );
  const stopA = client.watch([card], 'DETAIL');
  await flush();
  stopA();
  const b = '10000000-0000-4000-8000-000000000002',
    c = '10000000-0000-4000-8000-000000000003';
  const stopB = client.watch([b], 'DETAIL');
  await flush();
  stopB();
  client.watch([c], 'DETAIL');
  await flush();
  expect(port.query).toHaveBeenCalledTimes(3);
  expect(signals.map((s) => s.aborted)).toEqual([true, true, false]);
  const keep = client.watch([c], 'SUMMARY');
  await flush();
  expect(signals[2]!.aborted).toBe(false);
  keep();
  pending[0]!();
  pending[1]!();
  await flush();
  expect(client.snapshot()[card]).toBeUndefined();
  expect(port.refresh).not.toHaveBeenCalled();
});

it('keeps a batched query when another live consumer still owns any of its cards', async () => {
  const signals: AbortSignal[] = [];
  const other = '10000000-0000-4000-8000-000000000002';
  const { client } = setup(
    async (_ids, _p, signal) => {
      signals.push(signal);
      return new Promise(() => {});
    },
    async () => ({ kind: 'transport' }),
  );
  const stopBatch = client.watch([card, other], 'SUMMARY');
  const stopSibling = client.watch([other], 'SUMMARY');
  await flush();
  expect(signals).toHaveLength(1);
  stopBatch();
  expect(signals[0]!.aborted).toBe(false);
  stopSibling();
  expect(signals[0]!.aborted).toBe(true);
});


it('never authorizes a source fallback for failed metadata or pending recollection', async () => {
  let succeed = false;
  const {client} = setup(async (_ids, p) => succeed
    ? {kind: 'success', value: response(row({cacheState: 'REFRESHING', imageStatus: 'PENDING', images: [],
        processingDeadline: stamp(start + 300000)}), p)}
    : {kind: 'transport'}, vi.fn());
  client.watch([card], 'SUMMARY'); await flush();
  expect(client.photoFallbackCardIds([card])).toEqual([]);
  succeed = true; client.invalidate([card]); await flush();
  expect(client.loadingPhotoCardIds([card])).toEqual([card]);
  expect(client.photoFallbackCardIds([card])).toEqual([]);
});
it('allows source fallback only after an accepted empty result', async () => {
  const {client} = setup(async (_ids,p) => ({kind: 'success', value: response(row({imageStatus: 'EMPTY', images: []}), p)}), vi.fn());
  expect(client.photoFallbackCardIds([card])).toEqual([]);
  client.watch([card], 'SUMMARY'); await flush();
  expect(client.photoFallbackCardIds([card])).toEqual([card]);
});

it.each(['PENDING', 'PROCESSING'] as const)('keeps %s photos unresolved even when text cache is fresh', async imageStatus => {
  const {client} = setup(async (_ids,p) => ({kind: 'success', value: response(row({
    cacheState: 'FRESH', imageStatus, images: [], processingDeadline: stamp(start + 300000),
  }), p)}), vi.fn());
  client.watch([card], 'SUMMARY'); await flush();
  expect(client.snapshot()[card]?.imageStatus).toBe(imageStatus);
  expect(client.loadingPhotoCardIds([card])).toEqual([card]);
  expect(client.photoFallbackCardIds([card])).toEqual([]);
});

it('does not promote expiry to accepted empty while the mandatory fresh read is unresolved', async () => {
 let calls=0;
 const {client}=setup(async(_ids,p)=> ++calls===1?{kind:'success',value:response(row({images:[photo(1)]}),p)}:new Promise(()=>{}), async()=>({kind:'success',value:'file:///place.webp'}));
 client.watch([card],'SUMMARY');await flush();
 expect(client.photos([card])[card]?.images).toHaveLength(1);
 await vi.advanceTimersByTimeAsync(3600000);await flush();
 expect(client.photos([card])[card]?.images).toHaveLength(0);
 expect(client.photoFallbackCardIds([card])).toEqual([]);
});

it('updates an overlapping demand atomically without cancelling or duplicating its image flight', async () => {
  const second='10000000-0000-4000-8000-000000000002';
  const {client,port}=setup(async(ids,p)=>({kind:'success',value:{...response(row(),p),
    items:ids.map(id=>({...row({images:[photo(1)]}),cardId:id}))}}),
    async()=>new Promise(()=>{}));
  const watch=client.watch([card],'SUMMARY');await flush();
  const original=port.image.mock.calls.find(([id])=>id===card)!;
  expect(original[2].aborted).toBe(false);
  watch.update([card,second],'SUMMARY');await flush();
  expect(original[2].aborted).toBe(false);
  expect(port.image.mock.calls.filter(([id])=>id===card)).toHaveLength(1);
  watch.update([second],'SUMMARY');await flush();
  expect(original[2].aborted).toBe(true);
  watch();
});

it.each([false, true])('ends exhausted pending-photo loading with another polling card=%s, preserving retry and generation budget', async mixed => {
  const other = '10000000-0000-4000-8000-000000000002';
  let pending = row({cacheState: 'REFRESHING', imageStatus: 'PENDING', textStatus: 'PROCESSING',
    processingDeadline: stamp(start + 300000), freshUntil: null, displayUntil: null, images: []});
  let hold: ((value: any) => void) | undefined;
  const result = (ids: readonly string[], projection: SharedEnrichmentProjection) => ({kind: 'success',
    value: {...response(pending, projection), items: ids.map(id => id === card ? pending :
      row({cardId: other, publicPlaceId: '30000000-0000-5000-8000-000000000002',
        cacheState: 'EMPTY', imageStatus: 'EMPTY', freshUntil: null, displayUntil: null, images: []}))}});
  let delayExplicit = false;
  const {client, port} = setup(async (ids, p) => delayExplicit && ids.includes(card)
    ? new Promise(resolve => {hold = resolve;}) : result(ids, p), async () => ({kind: 'success', value: 'data:photo'}));
  const ids = mixed ? [card, other] : [card];
  const stop = client.watch(ids, 'SUMMARY'); await flush();
  expect(client.loadingPhotoCardIds([card])).toEqual([card]);
  await vi.advanceTimersByTimeAsync(600000); await flush();
  const reads = () => port.query.mock.calls.filter(call => call[0].includes(card)).length;
  expect(reads()).toBe(41);
  expect(client.loadingPhotoCardIds([card])).toEqual([]);
  expect(client.photoFallbackCardIds([card])).toEqual([]);
  await vi.advanceTimersByTimeAsync(600000); await flush();
  expect(reads()).toBe(41);
  stop();
  const reopened = client.watch(ids, 'SUMMARY'); await flush();
  expect(reads()).toBe(42);
  expect(client.loadingPhotoCardIds([card])).toEqual([]);
  expect(client.photoFallbackCardIds([card])).toEqual([]);
  delayExplicit = true;
  client.invalidate([card]); await flush();
  expect(reads()).toBe(43);
  expect(client.loadingPhotoCardIds([card])).toEqual([card]);
  hold!(result([card], 'SUMMARY')); await flush();
  expect(client.loadingPhotoCardIds([card])).toEqual([]);
  delayExplicit = false;
  pending = {...pending, generation: '2', processingDeadline: stamp(Date.now() + 300000)};
  client.invalidate([card]); await flush();
  expect(client.loadingPhotoCardIds([card])).toEqual([card]);
  await vi.advanceTimersByTimeAsync(2000); await flush();
  expect(reads()).toBe(45);
  reopened();
});


describe('current successful DETAIL authority', () => {
  it('requires a new successful DETAIL after invalidation, in-flight reads and failure', async () => {
    let resolve!: (value: any) => void;
    const {client, port} = setup(async (_ids, projection) => ({kind:'success', value:response(row(), projection)}), async () => ({kind:'transport'}));
    client.watch([card], 'DETAIL'); await flush();
    expect(client.hasCurrentDetail(card)).toBe(true);
    port.query.mockImplementation(() => new Promise(done => {resolve=done;}));
    client.invalidate([card]); await flush();
    expect(client.hasCurrentDetail(card)).toBe(false);
    resolve({kind:'transport'}); await flush();
    expect(client.hasCurrentDetail(card)).toBe(false);
    port.query.mockImplementation(async (_ids, projection) => ({kind:'success', value:response(row(), projection)}));
    client.invalidate([card]); await flush();
    expect(client.hasCurrentDetail(card)).toBe(true);
    client.setForeground(false);
    expect(client.hasCurrentDetail(card)).toBe(false);
  });
  it('SUMMARY success never confirms empty DETAIL content', async () => {
    const {client} = setup(async (_ids, projection) => ({kind:'success', value:response(row({images:[],imageStatus:'EMPTY'}), projection)}), async () => ({kind:'transport'}));
    client.watch([card], 'SUMMARY'); await flush();
    expect(client.hasCurrentDetail(card)).toBe(false);
  });
});

it('invalidates DETAIL proof on sibling cards sharing the same public place', async () => {
  const sibling='10000000-0000-4000-8000-000000000002';
  const {client,port}=setup(async (ids,projection)=>({kind:'success',value:{...response(row(),projection),
    items:ids.map(id=>({...row({cardId:id}),enrichment:null}))}}),async()=>({kind:'transport'}));
  client.watch([card,sibling],'DETAIL');await flush();
  expect(client.hasCurrentDetail(card)).toBe(true);expect(client.hasCurrentDetail(sibling)).toBe(true);
  port.query.mockImplementation(()=>new Promise(()=>{}));
  client.invalidate([card]);
  expect(client.hasCurrentDetail(card)).toBe(false);expect(client.hasCurrentDetail(sibling)).toBe(false);
});

it('retains downloaded unlimited Archive photos on resume but keeps metadata and finite photos fenced', async () => {
  let pending = false, release!: (value: any) => void;
  const item = row({images: [{...photo(1), displayUntil: null}], displayUntil: null});
  const {client, port} = setup(async (_ids, projection) => pending
    ? new Promise(resolve => {release = resolve;})
    : {kind: 'success', value: response(item, projection)},
    async () => ({kind: 'success', value: 'data:image/webp;base64,retained'}));
  client.watch([card], 'SUMMARY'); await flush();
  const initial = client.photos([card], 'SUMMARY', true);
  expect(initial[card]?.images).toHaveLength(1);
  client.setForeground(false);
  expect(client.photos([card], 'SUMMARY', true)).toEqual({});
  pending = true; client.setForeground(true); await flush();
  expect(client.snapshot()).toEqual({});
  expect(client.photos([card])).toEqual({});
  expect(client.photos([card], 'SUMMARY', true)).toEqual(initial);
  expect(port.image).toHaveBeenCalledTimes(1);
  release(problem(404)); await flush();
  expect(client.photos([card], 'SUMMARY', true)).toEqual({});
  client.setScope(null);
  expect(client.photos([card], 'SUMMARY', true)).toEqual({});
});

it('never retains finite photos across the foreground fresh-read fence', async () => {
  let pending = false;
  const {client} = setup(async (_ids, p) => pending ? new Promise(() => {})
    : {kind: 'success', value: response(row(), p)},
    async () => ({kind: 'success', value: 'data:image/webp;base64,finite'}));
  client.watch([card], 'SUMMARY'); await flush();
  expect(client.photos([card], 'SUMMARY', true)[card]?.images).toHaveLength(1);
  client.setForeground(false); pending = true; client.setForeground(true); await flush();
  expect(client.photos([card], 'SUMMARY', true)[card]?.images).toHaveLength(0);
});
