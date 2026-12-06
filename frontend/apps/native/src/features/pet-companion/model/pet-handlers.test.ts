import { describe, expect, it, vi } from 'vitest';

import { EMPTY_PET_SLOTS, type PetIntentDecision } from '../intent/pet-intent-contract';
import { createPetDataPort } from './pet-data-adapter';
import type { PetDataPort, PetLibraryRow, PetPin } from './pet-data-port';
import { runPetIntent } from './pet-handlers';

const NOW = Date.parse('2026-11-20T03:00:00Z');
const HOME = { latitude: 37.5446, longitude: 127.0559 };
const row = (cardId: string, savedDaysAgo: number, status: PetLibraryRow['executionStatus'] = 'PENDING'): PetLibraryRow => ({
  cardId, displayName: `장소 ${cardId}`, address: `주소 ${cardId}`, categoryLabel: '카페',
  lastSavedAt: new Date(NOW - savedDaysAgo * 86_400_000).toISOString(), executionStatus: status,
});
const pin = (cardId: string, kmNorth: number, libraryCategory = 'CAFE'): PetPin => ({
  cardId, displayName: `장소 ${cardId}`, address: null, categoryLabel: '카페', libraryCategory,
  latitude: HOME.latitude + kmNorth / 111.2, longitude: HOME.longitude,
});
const decision = (intent: PetIntentDecision['intent'], slots: Partial<PetIntentDecision['slots']> = {}): PetIntentDecision =>
  ({ intent, slots: { ...EMPTY_PET_SLOTS, ...slots } });

function port(overrides: Partial<PetDataPort> & { rows?: PetLibraryRow[]; pins?: PetPin[] } = {}): PetDataPort & { calls: string[] } {
  const calls: string[] = [];
  return {
    calls,
    now: () => NOW,
    readLibrary: overrides.readLibrary ?? vi.fn(async (query) => {
      calls.push(`library:${query.execution}:${query.category ?? '-'}:${query.q ?? '-'}:${query.cursor ?? '-'}`);
      const rows = (overrides.rows ?? []).filter((entry) => query.execution === 'ALL' || entry.executionStatus === query.execution);
      return { rows, nextCursor: null, activeTotal: rows.length };
    }),
    readPins: overrides.readPins ?? vi.fn(async (cursor) => { calls.push(`pins:${cursor ?? '-'}`); return { pins: overrides.pins ?? [], nextCursor: null }; }),
    readRecentVisits: overrides.readRecentVisits ?? vi.fn(async () => ({ total: 0, visits: [] })),
    sampleLocation: overrides.sampleLocation ?? vi.fn(async () => { calls.push('location'); return HOME; }),
  };
}
const run = (question: string, value: PetIntentDecision, data: PetDataPort) => runPetIntent(question, value, data, new AbortController().signal);

describe('pet handlers', () => {
  it('picks the three nearest saved pins within 3km and never reads location without the port', async () => {
    const data = port({ pins: [pin('far', 3.5), pin('b', 1.2), pin('a', 0.4), pin('c', 2.1), pin('d', 2.9)] });
    const outcome = await run('근처', decision('NEARBY_SAVED'), data);
    expect(outcome).toMatchObject({ kind: 'places', browse: 'map' });
    expect(outcome.kind === 'places' && outcome.places.map((place) => [place.cardId, place.detail])).toEqual([['a', '0.4km'], ['b', '1.2km'], ['c', '2.1km']]);
  });

  it('hands off to the map when location is unavailable', async () => {
    const outcome = await run('근처', decision('NEARBY_SAVED'), port({ sampleLocation: async () => null }));
    expect(outcome).toEqual({ kind: 'message', text: expect.stringContaining('지도'), action: 'map' });
  });

  it('recommends nearby unvisited places first, oldest-saved ties, and explains why', async () => {
    const data = port({
      rows: [row('old-near', 200), row('new-near', 3), row('far', 400), row('visited', 500, 'VISITED')],
      pins: [pin('old-near', 1), pin('new-near', 1), pin('far', 9), pin('visited', 0.1)],
    });
    const outcome = await run('안 가본 곳', decision('RECOMMEND_UNVISITED'), data);
    expect(outcome.kind === 'places' && outcome.places.map((place) => place.cardId)).toEqual(['old-near', 'new-near']);
    expect(outcome.kind === 'places' && outcome.why).toContain('3km 안의 안 가본 곳');
    expect(data.calls[0]).toBe('library:PENDING:-:-:-');
  });

  it('falls back to oldest saved when nothing is nearby or location is unknown', async () => {
    const rows = [row('a', 10), row('b', 300), row('c', 90), row('d', 120)];
    const noneNear = await run('x', decision('RECOMMEND_UNVISITED'), port({ rows, pins: [pin('a', 8)] }));
    expect(noneNear.kind === 'places' && noneNear.places.map((place) => [place.cardId, place.detail])).toEqual([['b', '300일 전 저장'], ['d', '120일 전 저장'], ['c', '90일 전 저장']]);
    expect(noneNear.kind === 'places' && noneNear.why).toContain('근처 3km 안에는');
    const noLocation = await run('x', decision('RECOMMEND_UNVISITED'), port({ rows, sampleLocation: async () => null }));
    expect(noLocation.kind === 'places' && noLocation.why).toBe('저장한 지 오래된 순으로 골랐어요');
  });

  it('says so when there is no unvisited place', async () => {
    expect(await run('x', decision('RECOMMEND_UNVISITED'), port({ rows: [row('v', 1, 'VISITED')] }))).toMatchObject({ kind: 'message', text: '아직 안 가본 저장 장소가 없어요', action: null });
  });

  it('caps library paging at five pages', async () => {
    let pages = 0;
    const data = port({
      readLibrary: async () => { pages += 1; return { rows: [row(`p${pages}`, pages)], nextCursor: `c${pages}`, activeTotal: 99 }; },
      sampleLocation: async () => null,
    });
    await run('x', decision('RECOMMEND_UNVISITED'), data);
    expect(pages).toBe(5);
  });

  it('searches the library with the region span, category and visit filter and filters the period on device', async () => {
    const data = port({ rows: [row('recent', 2, 'VISITED'), row('old', 60, 'VISITED')] });
    const outcome = await run('성수 카페 찾아줘', decision('SEARCH_LIBRARY', {
      category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 }, visit: 'VISITED', period: 'LAST_WEEK',
    }), data);
    expect(data.calls[0]).toBe('library:VISITED:CAFE:성수:-');
    expect(outcome.kind === 'places' && outcome.places.map((place) => place.cardId)).toEqual(['recent']);
  });

  it('recalls recent visits within the period', async () => {
    const data = port({
      readRecentVisits: async () => ({ total: 7, visits: [
        { cardId: 'a', displayName: 'A', visitedAt: new Date(NOW - 2 * 86_400_000).toISOString() },
        { cardId: 'b', displayName: 'B', visitedAt: new Date(NOW - 40 * 86_400_000).toISOString() },
      ] }),
    });
    const outcome = await run('지난주', decision('RECALL_VISITS', { period: 'LAST_WEEK' }), data);
    // With a period only the recent list is filtered, so the overall total is not shown.
    expect(outcome).toMatchObject({ kind: 'visits', summary: '최근 방문 2건 중 1곳', visits: [{ cardId: 'a', detail: '2일 전' }] });
    expect(JSON.stringify(outcome)).not.toContain('7');
  });

  it('treats a pin traversal that fails on a later page as a failed read, not as zero nearby', async () => {
    let page = 0;
    const readPins = vi.fn(async () => (page++ === 0 ? { pins: [pin('far', 8)], nextCursor: 'next' } : null));
    expect(await run('근처', decision('NEARBY_SAVED'), port({ readPins }))).toMatchObject({ kind: 'error' });
    page = 0;
    const recommend = await run('x', decision('RECOMMEND_UNVISITED'), port({ rows: [row('p', 30, 'PENDING')], readPins }));
    expect(recommend).toMatchObject({ kind: 'places', why: '저장한 지 오래된 순으로 골랐어요' });
  });

  it('treats a library traversal that fails on a later page as a failed read, not as a partial answer', async () => {
    const pages = (first: PetLibraryRow[]) => {
      let page = 0;
      return vi.fn(async () => (page++ === 0 ? { rows: first, nextCursor: 'next', activeTotal: 9 } : null));
    };
    expect(await run('x', decision('RECOMMEND_UNVISITED'), port({ readLibrary: pages([row('p', 30)]), pins: [pin('p', 1)] })))
      .toMatchObject({ kind: 'error' });
    expect(await run('성수 카페', decision('SEARCH_LIBRARY', { region: { kind: 'SPAN', start: 0, end: 2 } }), port({ readLibrary: pages([]) })))
      .toMatchObject({ kind: 'error' });
  });

  it('says so when nothing saved is within 3km and offers the map', async () => {
    const data = port({ pins: [pin('far', 3.5)] });
    expect(await run('근처', decision('NEARBY_SAVED'), data)).toEqual({
      kind: 'message', text: '근처 3km 안에 저장한 곳이 없어요. 지도에서 더 넓게 볼까요?', action: 'map',
    });
  });

  it('explains the oldest-first fallback without claiming a nearby check when the pins could not be read', async () => {
    const data = port({ rows: [row('p', 30, 'PENDING')], readPins: vi.fn(async () => null) });
    const outcome = await run('x', decision('RECOMMEND_UNVISITED'), data);
    expect(outcome).toMatchObject({ kind: 'places', why: '저장한 지 오래된 순으로 골랐어요' });
  });

  it('words an empty visit history without a period plainly', async () => {
    expect(await run('다녀온 곳', decision('RECALL_VISITS'), port())).toEqual({ kind: 'message', text: '아직 다녀온 기록이 없어요.', action: null });
  });

  it('shows the visit total only without a period', async () => {
    const data = port({
      readRecentVisits: async () => ({ total: 7, visits: [
        { cardId: 'a', displayName: 'A', visitedAt: new Date(NOW - 2 * 86_400_000).toISOString() },
      ] }),
    });
    expect(await run('다녀온 곳', decision('RECALL_VISITS'), data)).toMatchObject({ kind: 'visits', summary: '총 7번 방문' });
  });

  it('searches without the region when the span does not fit the library q', async () => {
    const data = port({ rows: [row('recent', 2, 'VISITED')] });
    await run('역 카페 찾아줘', decision('SEARCH_LIBRARY', { category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 1 } }), data);
    expect(data.calls[0]).toBe('library:ALL:CAFE:-:-');
  });

  it('turns a day plan into a seed without calling any reader', async () => {
    const data = port();
    expect(await run('이번 주말 일정 짜줘', decision('PLAN_DAY', { time: 'THIS_WEEKEND' }), data)).toEqual({
      kind: 'plan-day', query: '이번 주말 일정 짜줘', plannedForDate: '2026-11-21',
    });
    expect(data.calls).toEqual([]);
  });

  it('reports a read failure instead of throwing', async () => {
    const outcome = await run('x', decision('RECALL_VISITS'), port({ readRecentVisits: async () => null }));
    expect(outcome.kind).toBe('error');
  });
});

describe('pet data adapter', () => {
  it('maps the existing library, pin and visit results and hides failures as null', async () => {
    const requestLibrary = vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        items: [{ cardId: 'a', displayName: 'A', address: { displayLabel: '서울' }, displayCategoryLabel: '카페', lastSavedAt: '2026-11-01T00:00:00Z', executionStatus: 'PENDING' as const }],
        page: { nextCursor: 'n' },
        library: { activeTotal: 3 },
      },
    }));
    const data = createPetDataPort({
      requestLibrary,
      requestPins: async () => ({ kind: 'success', response: { items: [
        { cardId: 'a', displayName: 'A', longitude: '127.05', latitude: '37.54', libraryCategory: 'CAFE', displayCategoryLabel: '카페', displayAddress: '서울' },
        { cardId: 'bad', displayName: 'B', longitude: 'x', latitude: '37', libraryCategory: 'CAFE', displayCategoryLabel: '카페' },
      ], page: { nextCursor: null } } }),
      requestRecentVisits: async () => ({ kind: 'transport' }),
      sampleLocation: async () => { throw new Error('gps'); },
    });
    const signal = new AbortController().signal;
    expect(await data.readLibrary({ execution: 'PENDING', category: null, q: null, cursor: null }, signal)).toEqual({
      rows: [{ cardId: 'a', displayName: 'A', address: '서울', categoryLabel: '카페', lastSavedAt: '2026-11-01T00:00:00Z', executionStatus: 'PENDING' }],
      nextCursor: 'n',
      activeTotal: 3,
    });
    expect(requestLibrary).toHaveBeenCalledWith(
      { includeUserConfirmed: true, execution: 'PENDING', category: 'ALL', q: null, sort: 'RECENT', limit: 50, cursor: null }, signal);
    expect(await data.readPins(null, signal)).toEqual({ pins: [expect.objectContaining({ cardId: 'a', latitude: 37.54, longitude: 127.05 })], nextCursor: null });
    expect(await data.readRecentVisits(signal)).toBeNull();
    expect(await data.sampleLocation(signal)).toBeNull();
  });
});
