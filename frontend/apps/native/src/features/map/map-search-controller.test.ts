import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativeMapSearchSession, type NativeMapSearchPort } from './map-search-controller';
import type { MapPlaceSearchResponse } from '@pinpop/shared/map-place-search';
const id = '00000000-0000-4000-8000-000000000001';
const response = (expiry = '2026-10-06T01:10:00.000000Z'): MapPlaceSearchResponse => ({
  schemaVersion: 'pinpop-map-place-search.v1',
  searchId: id,
  status: 'FOUND',
  results: [
    {
      kind: 'KAKAO_PLACE',
      resultId: `map:${id}:place:123`,
      providerPlaceId: '123',
      placeName: '서울 숲 카페',
      categoryName: '카페',
      addressName: '서울 성동구',
      roadAddressName: '서울 성동구 연무장길',
      longitude: 127,
      latitude: 37,
      placeUrl: 'https://place.map.kakao.com/123',
      savedCardId: null,
    },
  ],
  selectionProof: 'p'.repeat(64),
  expiresAt: expiry,
});
function setup() {
  let now = Date.parse('2026-10-06T01:00:00Z'),
    epoch = 1;
  const port: NativeMapSearchPort = {
    onCardCreated: vi.fn(),
    epoch: () => epoch,
    now: () => now,
    search: vi.fn(async () => ({ kind: 'success' as const, value: response() })),
    save: vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'pinpop-map-place-save.v1' as const,
        cardId: id,
        outcome: 'CREATED' as const,
      },
    })),
    key: vi.fn(async () => id),
    changed: vi.fn(),
  };
  const session = new NativeMapSearchSession(1, port);
  session.activate(true);
  return { session, port, clock: (x: number) => (now = x), owner: (x: number) => (epoch = x) };
}
afterEach(() => vi.useRealTimers());
describe('owner memory search and frozen save', () => {
  it('opens an explicit empty direct-find intent without calling search/save and preserves unresolved receipts', async () => {
    const {session,port,owner}=setup();
    expect(session.beginDirectFind()).toBe(true);
    expect(session.snapshot()).toMatchObject({query:'',dropdown:true,selected:null,response:null});
    expect(port.search).not.toHaveBeenCalled();expect(port.save).not.toHaveBeenCalled();
    session.input('게시글과 다른 부산 카페');await session.search();session.select(response().results[0]!.resultId);
    vi.mocked(port.save).mockResolvedValueOnce({kind:'transport'});await session.save();
    const receipt=vi.mocked(port.save).mock.calls[0]!.slice(0,2);
    expect(session.beginDirectFind()).toBe(false);expect(session.hasUnresolvedSave()).toBe(true);
    await session.save();expect(vi.mocked(port.save).mock.calls[1]!.slice(0,2)).toEqual(receipt);
    expect(port.key).toHaveBeenCalledOnce();
    owner(2);expect(session.beginDirectFind()).toBe(false);session.dispose();
  });
  it('debounces actual Native text changes for 350ms and reuses the normalized query without saving', async () => {
    vi.useFakeTimers();
    const { session, port } = setup();
    session.input('경');
    await vi.advanceTimersByTimeAsync(350);
    await session.search();
    expect(session.snapshot().message).toBeNull();
    expect(port.search).not.toHaveBeenCalled();
    session.input('경북대');
    await vi.advanceTimersByTimeAsync(200);
    session.input('경북대학교');
    await vi.advanceTimersByTimeAsync(349);
    expect(port.search).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(port.search).toHaveBeenCalledTimes(1);
    await session.search();
    expect(port.search).toHaveBeenCalledTimes(1);
    session.select(response().results[0]!.resultId);
    expect(session.snapshot().selectionRevision).toBe(1);
    expect(port.save).not.toHaveBeenCalled();
    session.clear();
    expect(session.snapshot().selected).toBeNull();
    expect(port.save).not.toHaveBeenCalled();
    session.dispose();
  });
  it('does not cancel or duplicate an in-flight query when only outer whitespace changes', async () => {
    vi.useFakeTimers();
    const { session, port } = setup();
    let resolve!: (value: Awaited<ReturnType<NativeMapSearchPort['search']>>) => void;
    vi.mocked(port.search).mockImplementation(() => new Promise((r) => (resolve = r)));
    session.input('서울 숲');
    await vi.advanceTimersByTimeAsync(350);
    const signal = vi.mocked(port.search).mock.calls[0]![1];
    session.input('서울 숲 ');
    await vi.advanceTimersByTimeAsync(1000);
    expect(signal.aborted).toBe(false);
    expect(port.search).toHaveBeenCalledTimes(1);
    resolve({ kind: 'success', value: response() });
    await Promise.resolve();
    session.dispose();
  });

  it('cannot select or save query A results during query B debounce or its pending request', async () => {
    vi.useFakeTimers();
    const { session, port } = setup();
    session.input('서울 숲');
    await session.search();
    const oldId = response().results[0]!.resultId;
    let resolve!: (value: Awaited<ReturnType<NativeMapSearchPort['search']>>) => void;
    vi.mocked(port.search).mockImplementationOnce(() => new Promise((r) => (resolve = r)));
    session.input('부산 카페');
    session.select(oldId);
    await session.save();
    expect(session.snapshot().selected).toBeNull();
    await vi.advanceTimersByTimeAsync(349);
    expect(port.search).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    const pendingSignal = vi.mocked(port.search).mock.calls[1]![1];
    session.select(oldId);
    await session.save();
    expect(pendingSignal.aborted).toBe(false);
    expect(port.save).not.toHaveBeenCalled();
    expect(port.key).not.toHaveBeenCalled();
    const fresh = {
      ...response(),
      selectionProof: 'q'.repeat(64),
      results: response().results.map((r) =>
        r.kind === 'KAKAO_PLACE'
          ? {
              ...r,
              resultId: `map:${id}:place:456`,
              providerPlaceId: '456',
              placeName: '부산 카페',
            }
          : r,
      ),
    };
    resolve({ kind: 'success', value: fresh });
    for (let i = 0; i < 5; i++) await Promise.resolve();
    session.select(fresh.results[0]!.resultId);
    await session.save();
    expect(port.save).toHaveBeenCalledWith(
      { selectionProof: fresh.selectionProof, resultId: fresh.results[0]!.resultId },
      id,
      expect.any(AbortSignal),
    );
    session.dispose();
  });

  it('expires authority, explicit new search requires reselect and saves new proof', async () => {
    const { session, port, clock } = setup();
    session.input('서울 숲');
    await session.search();
    session.select(response().results[0]!.resultId);
    clock(Date.parse('2026-10-06T01:10:01Z'));
    await session.save();
    expect(port.save).not.toHaveBeenCalled();
    expect(session.snapshot().message).toContain('만료');
    const fresh = { ...response('2026-10-06T01:20:00.000000Z'), selectionProof: 'q'.repeat(64) };
    vi.mocked(port.search).mockResolvedValue({ kind: 'success' as const, value: fresh });
    await session.search(true);
    await session.save();
    expect(port.save).not.toHaveBeenCalled();
    session.select(fresh.results[0]!.resultId);
    await session.save();
    expect(port.save).toHaveBeenCalledWith(
      { selectionProof: fresh.selectionProof, resultId: fresh.results[0]!.resultId },
      id,
      expect.any(AbortSignal),
    );
    expect(port.changed).toHaveBeenCalledTimes(1);
    session.dispose();
  });
  it('retains unknown key/body across expiry, close, background and prevents authority replacement', async () => {
    const { session, port, clock } = setup();
    session.input('서울 숲');
    await session.search();
    session.select(response().results[0]!.resultId);
    vi.mocked(port.save).mockResolvedValueOnce({ kind: 'transport' as const });
    await session.save();
    const first = vi.mocked(port.save).mock.calls[0]!.slice(0, 2);
    expect(port.onCardCreated).not.toHaveBeenCalled();
    clock(Date.parse('2026-10-07T01:00:00Z'));
    session.clear();
    session.input('새 장소');
    await session.search(true);
    expect(port.search).toHaveBeenCalledTimes(2);
    expect(session.snapshot().query).toBe('새 장소');
    session.activate(false);
    session.activate(true);
    expect(session.snapshot().selected).toBeNull();
    expect(session.snapshot().saveNoticeVisible).toBe(false);
    session.restoreUnresolvedSave();
    await session.save();
    expect(vi.mocked(port.save).mock.calls[1]!.slice(0, 2)).toEqual(first);
    expect(session.snapshot().savePhase).toBe('success');
    expect(port.onCardCreated).toHaveBeenCalledExactlyOnceWith();
    session.dispose();
  });
  it.each(['CREATED', 'SOURCE_ATTACHED', 'ALREADY_SAVED'] as const)(
    'observes only a new card after the confirmed %s outcome', async (outcome) => {
      const { session, port } = setup();
      vi.mocked(port.save).mockResolvedValue({ kind: 'success', value: {
        schemaVersion: 'pinpop-map-place-save.v1', cardId: id, outcome,
      } });
      session.input('서울 숲');
      await session.search();
      session.select(response().results[0]!.resultId);
      await session.save();
      await session.save();
      expect(port.onCardCreated).toHaveBeenCalledTimes(outcome === 'CREATED' ? 1 : 0);
      session.dispose();
    },
  );
  it('429 preserves previous results and rate limit does not auto-request after the time', async () => {
    vi.useFakeTimers();
    const { session, port, clock } = setup();
    session.input('서울 숲');
    await session.search();
    vi.mocked(port.search).mockResolvedValue({
      kind: 'problem',
      problem: { code: 'MAP_SEARCH_RATE_LIMITED', status: 429, retryable: true },
      retryNotBefore: Date.parse('2026-10-06T01:01:00Z'),
    });
    session.input('부산 카페');
    await session.search();
    expect(session.snapshot().response?.results).toHaveLength(1);
    expect(session.canSelectResults()).toBe(false);
    session.select(response().results[0]!.resultId);
    expect(session.snapshot().selected).toBeNull();
    await session.search();
    expect(port.search).toHaveBeenCalledTimes(2);
    session.clear();
    session.input('서울 다른 장소');
    await vi.advanceTimersByTimeAsync(350);
    await session.search();
    expect(port.search).toHaveBeenCalledTimes(2);
    expect(session.snapshot().message).toContain('잠시');
    clock(Date.parse('2026-10-06T01:01:01Z'));
    await vi.advanceTimersByTimeAsync(70000);
    expect(port.search).toHaveBeenCalledTimes(2);
    await session.search(true);
    expect(port.search).toHaveBeenCalledTimes(3);
    session.dispose();
  });
  it('rejects late owner response and releases sensitive cache on disposal', async () => {
    const { session, port, owner } = setup();
    let resolve!: Function;
    vi.mocked(port.search).mockImplementation(() => new Promise((r) => (resolve = r)));
    session.input('서울 숲');
    const pending = session.search();
    owner(2);
    resolve({ kind: 'success' as const, value: response() });
    await pending;
    expect(session.snapshot().response).toBeNull();
    session.dispose();
    expect(session.snapshot().query).toBe('');
  });
});

it('lets a new search browse while an ambiguous write keeps the old receipt and requires its explicit resolution before another save', async () => {
  const { session, port } = setup();
  session.input('서울 숲');
  await session.search();
  session.select(response().results[0]!.resultId);
  vi.mocked(port.save).mockResolvedValueOnce({ kind: 'transport' });
  await session.save();
  const first = vi.mocked(port.save).mock.calls[0]!.slice(0, 2);
  session.clear();
  expect(session.snapshot()).toMatchObject({
    selected: null,
    dropdown: false,
    message: null,
    saveNoticeVisible: false,
  });
  const fresh = {
    ...response(),
    selectionProof: 'q'.repeat(64),
    results: response().results.map((x) => ({
      ...x,
      resultId: `map:${id}:place:456`,
      placeName: '새 카페',
    })),
  };
  vi.mocked(port.search).mockResolvedValueOnce({ kind: 'success', value: fresh });
  session.input('새 카페');
  await session.search();
  session.select(fresh.results[0]!.resultId);
  expect(session.snapshot().selected?.resultId).toBe(fresh.results[0]!.resultId);
  await session.save(); // Only opens the old place's recovery; never writes for the new place.
  expect(port.save).toHaveBeenCalledTimes(1);
  expect(session.snapshot().selected?.resultId).toBe(response().results[0]!.resultId);
  await session.save();
  expect(vi.mocked(port.save).mock.calls[1]!.slice(0, 2)).toEqual(first);
  expect(port.key).toHaveBeenCalledTimes(1);
  expect(port.changed).toHaveBeenCalledTimes(1);
  session.dispose();
});
it('does not reopen a dismissed preview when an in-flight write loses its response', async () => {
  const { session, port } = setup();
  session.input('서울 숲');
  await session.search();
  session.select(response().results[0]!.resultId);
  let finish!: (r: Awaited<ReturnType<NativeMapSearchPort['save']>>) => void;
  vi.mocked(port.save).mockImplementation(
    () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  );
  const pending = session.save();
  for (let i = 0; i < 5; i++) await Promise.resolve();
  session.clear();
  finish({ kind: 'transport' });
  await pending;
  expect(session.snapshot()).toMatchObject({
    selected: null,
    savePhase: 'unknown',
    message: null,
    saveNoticeVisible: false,
  });
  expect(session.hasUnresolvedSave()).toBe(true);
  session.dispose();
});
