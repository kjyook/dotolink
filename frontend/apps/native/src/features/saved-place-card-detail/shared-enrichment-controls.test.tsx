import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import type {SharedCacheState, SharedEnrichmentItem} from '@pinpop/shared';
import type {NativeSharedEnrichmentClient} from '../auth/shared-enrichment-client';
import {hooks, elements, renderedText} from '../auth/place-images-lifecycle-test-support';
vi.mock('react', async original => {
  const actual = await original<typeof import('react')>();
  const {hooks} = await import('../auth/place-images-lifecycle-test-support');
  return {...actual, useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks), useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot()};
});
vi.mock('react-native', () => ({Pressable: 'button', Text: 'text', View: 'view'}));
import {DeferredEnrichmentControls, SharedEnrichmentControls} from './shared-enrichment-controls';
const cardId = '10000000-0000-4000-8000-000000000001';
const row = (cacheState: SharedCacheState): SharedEnrichmentItem => ({cardId, publicPlaceId: null,
  algorithmVersion: 'shared-place-enrichment.v1', incarnationId: null, generation: '0', publicationRevision: '0',
  cacheState, textStatus: 'NOT_COLLECTED', imageStatus: 'NOT_COLLECTED', textValidity: null,
  researchedAt: null, freshUntil: null, displayUntil: null, retryAfter: null, processingDeadline: null, images: []});
const flush = async () => {for (let i = 0; i < 12; i++) await Promise.resolve();};
function setup(initial?: SharedCacheState) {
  let item = initial ? row(initial) : undefined;
  const refresh = vi.fn(async (): Promise<any> => ({kind: 'transport'}));
  const client = {refresh} as unknown as NativeSharedEnrichmentClient;
  const createKey = vi.fn(async () => 'request-1'), onReconfirm = vi.fn();
  const render = () => hooks.render(() => SharedEnrichmentControls({client, cardId, item, createKey, onReconfirm}));
  return {render, refresh, createKey, onReconfirm, setState: (state: SharedCacheState) => {item = row(state);}};
}
const actions = (tree: unknown) => elements(tree, n => n.props.accessibilityRole === 'button');
beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
describe('conditional enrichment recovery action', () => {
  it.each([undefined, 'FRESH'] as const)('leaves normal detail uncluttered without collection IO: %s', state => {
    const s = setup(state);
    expect(s.render()).toBeNull();
    expect(s.refresh).not.toHaveBeenCalled();
    expect(s.createKey).not.toHaveBeenCalled();
  });
  it('shows collection progress without a redundant refresh action', () => {
    const s = setup('REFRESHING'), tree = s.render();
    expect(renderedText(tree)).toContain('정보와 사진을 확인하고 있어요.');
    expect(actions(tree)).toHaveLength(0);
    expect(s.refresh).not.toHaveBeenCalled();
  });
  it.each(['NOT_COLLECTED', 'STALE', 'FAILED', 'EMPTY', 'SKIPPED'] as const)('retains an explicit recovery path for %s', state => {
    const s = setup(state), tree = s.render();
    expect(renderedText(tree)).toContain('정보 다시 불러오기');
    expect(actions(tree)).toHaveLength(1);
    expect(s.refresh).not.toHaveBeenCalled();
  });
  it('retains the same unknown request even when a fresh read arrives, then removes the action after settlement', async () => {
    const s = setup('STALE');
    actions(s.render())[0]!.props.onPress(); await flush();
    expect(s.refresh).toHaveBeenCalledWith(cardId, 'request-1', expect.any(AbortSignal));
    s.setState('FRESH');
    expect(actions(s.render())).toHaveLength(1);
    s.refresh.mockResolvedValueOnce({kind: 'success', value: {decision: 'CACHE_HIT', reason: null}});
    actions(s.render())[0]!.props.onPress(); await flush();
    const tree = s.render();
    expect(s.createKey).toHaveBeenCalledOnce();
    expect(s.refresh).toHaveBeenCalledTimes(2);
    expect(s.refresh.mock.calls[1]!.slice(0, 2)).toEqual([cardId, 'request-1']);
    expect(actions(tree)).toHaveLength(0);
    expect(renderedText(tree)).toContain('최근 수집한 정보와 사진이에요.');
  });
  it('keeps the existing place reconfirmation path for an ineligible legacy card', async () => {
    const s = setup('SKIPPED');
    s.refresh.mockResolvedValueOnce({kind: 'success', value: {decision: 'SKIPPED', reason: 'NEEDS_PLACE_RECONFIRMATION'}});
    actions(s.render())[0]!.props.onPress(); await flush();
    const tree = s.render();
    expect(renderedText(tree)).toContain('장소 다시 확인하기');
    actions(tree)[0]!.props.onPress();
    expect(s.onReconfirm).toHaveBeenCalledOnce();
    expect(s.refresh).toHaveBeenCalledOnce();
  });
});

it.each([
  ['empty', '추가로 가져온 정보나 사진이 없어요'],
  ['available', '정보 보강 완료'],
  [undefined, ''],
] as const)('shows a completion label based on the confirmed detail (%s)', (detailResult, label) => {
  const row = {cardId, generation: '1', state: 'SATISFIED', jobState: 'SUCCEEDED',
    textStatus: null, imageStatus: null, reason: null, retryAfter: null, canRetry: false};
  const client = {getSnapshot: () => ({[cardId]: row}), subscribe: () => () => undefined,
    setVisible: vi.fn(), retry: vi.fn()} as unknown as import('../auth/enrichment-intent-client').NativeEnrichmentIntentClient;
  const text = renderedText(hooks.render(() => DeferredEnrichmentControls({client, cardId,
    ownerEpoch: 1, active: true, fallback: null, detailResult, onReconfirm: vi.fn()})));
  expect(text.trim()).toBe(label);
  expect(client.retry).not.toHaveBeenCalled();
});

it('retains the existing refresh action after a completed intent while waiting remains automatic', () => {
  const status = {cardId, generation: '1', state: 'SATISFIED', jobState: 'SUCCEEDED', canRetry: false,
    reason: null, retryAfter: null, textStatus: 'READY', imageStatus: 'READY'};
  const client = {getSnapshot: () => ({[cardId]: status}), subscribe: () => () => undefined,
    setVisible: vi.fn(), retry: vi.fn()} as unknown as import('../auth/enrichment-intent-client').NativeEnrichmentIntentClient;
  const render = () => hooks.render(() => DeferredEnrichmentControls({client, cardId, ownerEpoch: 1, active: true,
    fallback: <span>정보 다시 불러오기</span>, onReconfirm: vi.fn()}));
  expect(renderedText(render())).toContain('정보 다시 불러오기');
  status.state = 'WAITING';status.jobState = '';
  expect(renderedText(render())).not.toContain('정보 다시 불러오기');
  expect(renderedText(render())).toContain('정보 보강 대기 중');
  expect(client.retry).not.toHaveBeenCalled();
});
