import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PlaceResolutionRowViewModel } from '@pinpop/shared';

const hooks = vi.hoisted(() => {
  let cursor = 0;
  const slots: unknown[] = [];
  const cleanups: Array<() => void> = [];
  return {
    begin() { cursor = 0; },
    reset() { cleanups.forEach(fn => fn()); cleanups.length = 0; slots.length = 0; cursor = 0; },
    useRef<T>(value: T) { const i = cursor++; slots[i] ??= { current: value }; return slots[i] as { current: T }; },
    useState<T>(value: T) { const i = cursor++; if (!(i in slots)) slots[i] = value;
      return [slots[i] as T, (next: T | ((old: T) => T)) => { slots[i] = typeof next === 'function' ? (next as (v: T) => T)(slots[i] as T) : next; }] as const; },
    useCallback<T>(value: T, deps: readonly unknown[]) { const i = cursor++; const old = slots[i] as { deps: readonly unknown[]; value: T } | undefined;
      if (old && old.deps.length === deps.length && deps.every((d, n) => d === old.deps[n])) return old.value;
      slots[i] = { deps, value }; return value; },
    useEffect(effect: () => void | (() => void), deps: readonly unknown[]) { const i = cursor++; const old = slots[i] as { deps: readonly unknown[]; cleanup?: () => void } | undefined;
      if (old && old.deps.length === deps.length && deps.every((d, n) => d === old.deps[n])) return;
      old?.cleanup?.(); const cleanup = effect(); slots[i] = { deps, cleanup }; if (cleanup) cleanups.push(cleanup); },
  };
});
const transport = vi.hoisted(() => ({ proof: vi.fn(), compare: vi.fn() }));
const storage = vi.hoisted(() => ({ setItem: vi.fn() }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: storage }));
vi.mock('react', () => ({ useRef: hooks.useRef, useState: hooks.useState, useEffect: hooks.useEffect, useLayoutEffect: hooks.useEffect, useCallback: hooks.useCallback, useMemo: <T,>(factory: () => T, deps: readonly unknown[]) => hooks.useCallback(factory(), deps) }));
vi.mock('./recovery-request', () => ({ requestPlaceSelectionProof: transport.proof, requestSourceInformationComparison: transport.compare,
  PlaceRecoveryRequestError: class extends Error {}, SourceInformationRequestError: class extends Error {} }));
import { useSourceInformationSave } from './use-source-information-save';
import { PlaceRecoveryRequestError } from './recovery-request';

const URL = 'https://www.instagram.com/p/NewPost/';
const PROOF = 'ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA';
function fixture(conflicts = [0], count = 1, withPrivate = false, distinctIds = true) {
  const ids = Array.from({ length: count }, (_, i) => `pc-${i + 1}:kakao:${i + 101}`);
  const displayIds = ids.map((id, i) => distinctIds ? `kc-${i + 1}-1` : id);
  const rows: PlaceResolutionRowViewModel[] = displayIds.map((id, i) => ({ placeContextId: `pc-${i + 1}`, captionPlaceName: `장소${i}`, addressHint: null,
    state: 'SINGLE_CANDIDATE', retryable: false, candidates: [{ candidateId: id, provider: 'KAKAO', providerPlaceName: `장소${i}`,
      displayAddress: '대구 중구', categoryName: null, longitude: 128, latitude: 35, isRegionVerified: false, placeUrl: `https://place.map.kakao.com/${i + 101}` }] }));
  const providerIds = withPrivate ? ids.slice(0, -1) : ids;
  const privatePlace = { origin: 'USER_CONFIRMED' as const, draftId: '00000000-0000-4000-8000-000000000210', name: '개인 장소',
    address: '대구 중구', longitude: '128.000000000000000', latitude: '35.000000000000000', note: '사용자 메모' };
  if (withPrivate) rows[count - 1] = { ...rows[count - 1]!, candidates: [{ ...rows[count - 1]!.candidates[0]!, provider: 'USER_CONFIRMED', placeUrl: null, candidateId: `uc:${privatePlace.draftId}` }] };
  const comparison = { schemaVersion: 'saved-place-source-information-comparison.v1', items: providerIds.map((candidateId, i) => ({ candidateId,
    expectedCardId: conflicts.includes(i) ? `00000000-0000-4000-8000-${String(i + 100).padStart(12, '0')}` : null,
    expectedRevision: conflicts.includes(i) ? 2 : null, action: conflicts.includes(i) ? 'CHOOSE' : 'NEW',
    existingInformation: conflicts.includes(i) ? { sourceUrl: 'https://www.instagram.com/p/OldPost/', summary: '기존 정보', displayTexts: [] } : null,
    incomingInformation: conflicts.includes(i) ? { sourceUrl: URL, summary: '새 정보', displayTexts: [] } : null,
  })) };
  transport.proof.mockResolvedValue({ saveProof: PROOF, selectedCandidateIds: providerIds });
  transport.compare.mockResolvedValue(comparison);
  const input: Parameters<typeof useSourceInformationSave>[0] = { generation: 'owner-1', sourceUrl: URL, rows,
    selections: Object.fromEntries(rows.map(row => [row.placeContextId, row.candidates[0]!.candidateId])), manualSelections: [],
    automaticIds: Object.fromEntries(providerIds.map((id, i) => [displayIds[i]!, id])), baseSaveProof: PROOF,
    requestContext: () => ({ apiBaseUrl: 'https://api.pinpop.test', accessToken: null }), onSave: vi.fn() };
  const useTestSave = () => { hooks.begin(); return useSourceInformationSave(input); };
  return { input, render: useTestSave, comparison, privatePlace };
}

beforeEach(() => { hooks.reset(); vi.clearAllMocks(); });
afterEach(() => { vi.unstubAllEnvs(); vi.restoreAllMocks(); });
describe('source comparison submits the original save intent', () => {
  it('starts unselected and final apply saves immediately without a second result-screen action', async () => {
    const { input, render } = fixture(); await render().begin();
    expect(render().comparison?.selected).toBeNull(); render().apply();
    expect(input.onSave).not.toHaveBeenCalled(); render().select('KEEP_EXISTING');
    const final = render(); final.apply(); final.applyAllIncoming(); final.apply(); await final.begin();
    expect(input.onSave).toHaveBeenCalledOnce();
    expect(input.onSave).toHaveBeenCalledWith(expect.objectContaining({ selections: [expect.objectContaining({ sourceInformationChoice: expect.objectContaining({ decision: 'KEEP_EXISTING' }) })] }));
    expect(render().comparison).toBeNull();
  });
  it('all-new replaces previous KEEP choices and retains ten provider rows in order', async () => {
    const { input, render } = fixture([0, 3], 10); await render().begin();
    render().select('KEEP_EXISTING'); render().apply();
    const last = render(); expect(last.comparison).toMatchObject({ position: 2, total: 2, selected: null });
    expect(input.onSave).not.toHaveBeenCalled(); last.applyAllIncoming(); last.applyAllIncoming();
    expect(input.onSave).toHaveBeenCalledOnce();
    const saved = vi.mocked(input.onSave).mock.calls[0]![0]; expect(saved.selections).toHaveLength(10);
    for (let i = 0; i < 10; i++) expect(saved.selections[i]).toMatchObject({ candidateId: `pc-${i + 1}:kakao:${i + 101}`,
      sourceInformationChoice: { decision: i === 0 || i === 3 ? 'USE_INCOMING' : 'AUTO' } });
  });
  it.each([false, true])('preserves signed automatic and manual IDs when descriptions conflict=%s', async conflict => {
    const { input, render, comparison } = fixture(conflict ? [0, 1] : [], 2);
    const manualId = 'ms:00000000-0000-4000-8000-000000000210:kakao:102';
    input.rows = input.rows.map((row, i) => i === 1 ? { ...row, candidates: [{ ...row.candidates[0]!, candidateId: manualId, providerPlaceName: '직접 찾은 장소' }] } : row);
    input.selections = { ...input.selections, 'pc-2': manualId };
    input.manualSelections = [{ rowKey: 'pc-2', candidate: { candidateId: manualId, provider: 'KAKAO', providerPlaceId: '102',
      placeName: '직접 찾은 장소', categoryName: null, categoryGroupCode: null, categoryGroupName: null, phone: null,
      addressName: '대구 중구', roadAddressName: null, longitude: 128, latitude: 35, placeUrl: 'https://place.map.kakao.com/102',
      providerRank: 1, regionMatch: 'NOT_CONSTRAINED' }, searchProof: PROOF, expiresAt: '2099-01-01T00:00:00Z' }];
    comparison.items[1]!.candidateId = manualId;
    transport.proof.mockResolvedValue({ saveProof: PROOF, selectedCandidateIds: ['pc-1:kakao:101', manualId] });
    await render().begin();
    expect(transport.proof.mock.calls[0]![0].selections).toEqual([
      { origin: 'AUTO', candidateId: 'pc-1:kakao:101' }, { origin: 'MANUAL', candidateId: manualId },
    ]);
    if (conflict) {
      expect(render().comparison?.placeName).toBe('장소0'); render().select('KEEP_EXISTING'); render().apply();
      expect(render().comparison?.placeName).toBe('직접 찾은 장소'); render().select('USE_INCOMING'); render().apply();
    }
    expect(input.onSave).toHaveBeenCalledOnce();
    expect(vi.mocked(input.onSave).mock.calls[0]![0].selections.map(row => row.origin === 'KAKAO_VERIFIED' ? row.candidateId : null)).toEqual(['pc-1:kakao:101', manualId]);
    expect(render().message).toBeNull();
  });
  it('keeps legacy identity-mapped automatic IDs saveable', async () => {
    const { input, render } = fixture([], 2, false, false); await render().begin();
    expect(input.onSave).toHaveBeenCalledOnce();
    expect(vi.mocked(input.onSave).mock.calls[0]![0].selections.map(row => row.origin === 'KAKAO_VERIFIED' ? row.candidateId : null)).toEqual(['pc-1:kakao:101', 'pc-2:kakao:102']);
  });
  it.each(['mismatch', 'reorder'])('rejects a comparison signed-ID %s after normalizing display IDs', async mode => {
    const { input, render, comparison } = fixture([], 2);
    if (mode === 'mismatch') comparison.items[0]!.candidateId = 'pc-1:kakao:999';
    else comparison.items.reverse();
    await render().begin();
    expect(input.onSave).not.toHaveBeenCalled(); expect(render().message).not.toBeNull();
  });
  it('rejects a fabricated private row before proof, comparison or save', async () => {
    const { input, render } = fixture([], 2, true); await render().begin();
    expect(input.onSave).not.toHaveBeenCalled(); expect(transport.proof).not.toHaveBeenCalled();
    expect(transport.compare).not.toHaveBeenCalled(); expect(render().message).not.toBeNull();
  });
  it.each(['apply', 'applyAllIncoming'] as const)('competing final actions dispatch exactly once when %s wins', async winner => {
    const { input, render } = fixture([0, 1], 2); await render().begin(); render().select('KEEP_EXISTING'); render().apply();
    render().select('KEEP_EXISTING'); const last = render(); last[winner](); last.apply(); last.applyAllIncoming();
    expect(input.onSave).toHaveBeenCalledOnce();
    expect(vi.mocked(input.onSave).mock.calls[0]![0].selections).toEqual(expect.arrayContaining([
      expect.objectContaining({ sourceInformationChoice: expect.objectContaining({ decision: winner === 'apply' ? 'KEEP_EXISTING' : 'USE_INCOMING' }) }),
    ]));
  });
  it('saves immediately when no descriptions conflict', async () => {
    const { input, render } = fixture([], 3); await render().begin(); expect(input.onSave).toHaveBeenCalledOnce(); expect(render().comparison).toBeNull();
  });
  it('uses one immutable request context for proof composition and comparison', async () => {
    const { input, render } = fixture([], 1);
    const context = { apiBaseUrl: 'https://api.pinpop.test', accessToken: 'pp_at_v1.fixture' };
    input.requestContext = vi.fn(() => context);
    await render().begin();
    expect(input.requestContext).toHaveBeenCalledOnce();
    expect(transport.proof.mock.calls[0]![2]).toBe(context);
    expect(transport.compare.mock.calls[0]![2]).toBe(context);
  });
  it('cancel preserves the original draft, discards choices, and a reopened comparison starts unselected', async () => {
    const { input, render } = fixture([0, 1], 2); const original = JSON.stringify(input.selections);
    await render().begin(); render().select('KEEP_EXISTING'); render().apply(); render().cancel();
    expect(input.onSave).not.toHaveBeenCalled(); expect(JSON.stringify(input.selections)).toBe(original);
    await render().begin(); expect(render().comparison).toMatchObject({ position: 1, selected: null });
  });
  it.each(['cancel', 'invalidate'] as const)('invalidates queued final actions synchronously on %s, even after reopening', async cancel => {
    const { input, render } = fixture([0, 1], 2); await render().begin(); render().select('KEEP_EXISTING'); render().apply();
    render().select('USE_INCOMING'); const stale = render(); stale[cancel](); stale.apply(); stale.applyAllIncoming();
    expect(input.onSave).not.toHaveBeenCalled(); await render().begin(); stale.select('KEEP_EXISTING'); stale.applyAllIncoming(); stale.apply();
    expect(input.onSave).not.toHaveBeenCalled(); expect(render().comparison).toMatchObject({ position: 1, selected: null });
  });
  it('late comparison after cancellation cannot open or submit', async () => {
    const { input, render, comparison } = fixture([], 2); let finish!: (v: unknown) => void;
    transport.compare.mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
    const work = render().begin(); await vi.waitFor(() => expect(transport.compare).toHaveBeenCalled());
    render().cancel(); finish(comparison); await work;
    expect(input.onSave).not.toHaveBeenCalled(); expect(render().comparison).toBeNull();
  });
  it.each(['cancel', 'invalidate', 'generation', 'sourceUrl'] as const)('does not restore an old error or cooldown after %s while diagnostic storage is pending', async change => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO', '1');
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    const { input, render } = fixture();
    let finishStorage!: () => void;
    storage.setItem.mockReturnValueOnce(new Promise<void>(resolve => { finishStorage = resolve; }));
    transport.proof.mockRejectedValueOnce(Object.assign(new PlaceRecoveryRequestError('UNAVAILABLE'), { retryAfterSeconds: 60 }));
    const oldAttempt = render().begin();
    await vi.waitFor(() => expect(storage.setItem).toHaveBeenCalledOnce());
    if (change === 'cancel' || change === 'invalidate') render()[change]();
    else { input[change] = change === 'generation' ? 'owner-2' : 'https://www.instagram.com/p/Changed/'; render(); }
    expect(render().message).toBeNull();
    finishStorage(); await oldAttempt;
    expect(render().message).toBeNull();
    expect(render().busy).toBe(false);
    await render().begin();
    expect(transport.proof).toHaveBeenCalledTimes(2);
    expect(render().comparison).not.toBeNull();
    expect(input.onSave).not.toHaveBeenCalled();
  });
  it.each(['generation', 'sourceUrl', 'baseSaveProof'] as const)('invalidates stale handlers when %s changes', async field => {
    const { input, render } = fixture([0, 1], 2); await render().begin(); render().select('USE_INCOMING'); const stale = render();
    input[field] = field === 'sourceUrl' ? 'https://www.instagram.com/p/Changed/' : 'changed'; render();
    stale.applyAllIncoming(); stale.apply(); expect(input.onSave).not.toHaveBeenCalled(); expect(render().comparison).toBeNull();
  });
});
