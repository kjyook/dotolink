import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  ClientManualSearchDraft,
  ManualSearchDraft,
  PlaceEffectiveProfile,
} from '@pinpop/shared';

const runtime = vi.hoisted(() => ({
  states: [] as unknown[],
  refs: [] as { current: unknown }[],
  si: 0,
  ri: 0,
  mounted: false,
  uuidCalls: 0,
  deferEffect: false,
  pendingEffect: undefined as undefined | (() => () => void),
  moduleAvailable: true,
  configured: true,
  cleanup: undefined as undefined | (() => void),
  listener: undefined as undefined | ((state: string) => void),
  begin() {
    this.si = 0;
    this.ri = 0;
  },
}));
vi.mock('react', () => ({
  useState(initial: unknown) {
    const i = runtime.si++;
    if (!(i in runtime.states))
      runtime.states[i] = typeof initial === 'function' ? initial() : initial;
    return [
      runtime.states[i],
      (value: unknown) => {
        runtime.states[i] = typeof value === 'function' ? value(runtime.states[i]) : value;
      },
    ];
  },
  useRef(initial: unknown) {
    return (runtime.refs[runtime.ri++] ??= { current: initial });
  },
  useLayoutEffect(effect: () => void) {
    effect();
  },
  useEffect(effect: () => () => void) {
    if (!runtime.mounted) {
      runtime.mounted = true;
      if (runtime.deferEffect) runtime.pendingEffect = effect;
      else runtime.cleanup = effect();
    }
  },
}));
vi.mock('react-native', () => ({
  TurboModuleRegistry: { get: () => (runtime.moduleAvailable ? {} : null) },
  View: 'View',
  Pressable: 'Pressable',
  StyleSheet: { create: (value: unknown) => value, absoluteFill: {} },
  AppState: {
    addEventListener: (_: string, listener: (state: string) => void) => {
      runtime.listener = listener;
      return {
        remove: () => {
          runtime.listener = undefined;
        },
      };
    },
  },
}));
vi.mock('expo-crypto', () => ({
  randomUUID: () =>
    '00000000-0000-4000-8000-' + String(210 + runtime.uuidCalls++).padStart(12, '0'),
}));
vi.mock('./direct-find-icon', () => ({ DirectFindIcon: 'DirectFindIcon' }));
vi.mock('pinpop-kakao-map', () => ({
  getCandidateMapView: () => (runtime.moduleAvailable && runtime.configured ? 'NativeMap' : null),
}));
vi.mock('pinpop-naver-map', () => ({
  getCandidateMapView: () =>
    runtime.moduleAvailable && runtime.configured ? 'NativeNaverMap' : null,
}));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
import { CandidateMap } from './candidate-map';

type Element = {
  type: string | ((props: Record<string, unknown>) => Element);
  props: Record<string, any>;
};
function find(element: Element, type: string): Element | undefined {
  if (element?.type === type) return element;
  return [element?.props?.children]
    .flat(Infinity)
    .filter(Boolean)
    .map((child) => find(child, type))
    .find(Boolean);
}
const draft = {
  generation: 'private-generation',
  requestRevision: 3,
  status: 'RESULTS',
  selectedCandidateId: null,
  result: {
    candidates: [
      { candidateId: 'private-id', latitude: 35.8, longitude: 128.6, placeName: 'private-name' },
    ],
  },
} as unknown as ManualSearchDraft;
function render(
  value: ClientManualSearchDraft = draft,
  onSelect = vi.fn(),
  placeProfile?: PlaceEffectiveProfile,
) {
  runtime.begin();
  const outer = CandidateMap({ draft: value, onSelect, placeProfile }) as unknown as Element;
  return (outer.type as (props: Record<string, unknown>) => Element)(outer.props);
}
beforeEach(() => {
  runtime.moduleAvailable = true;
  vi.useFakeTimers();
  runtime.configured = true;
});
afterEach(() => {
  runtime.cleanup?.();
  runtime.states = [];
  runtime.refs = [];
  runtime.mounted = false;
  runtime.uuidCalls = 0;
  runtime.deferEffect = false;
  runtime.pendingEffect = undefined;
  runtime.cleanup = undefined;
  vi.useRealTimers();
  vi.unstubAllEnvs();
});
describe.each([undefined, 'NAVER_V1'] as const)(
  'Native official SDK map adapter (%s)',
  (profile) => {
    const viewType = profile === 'NAVER_V1' ? 'NativeNaverMap' : 'NativeMap';
    const renderProfile = (value: ClientManualSearchDraft = draft, onSelect = vi.fn()) =>
      render(value, onSelect, profile);
    it('keeps list fallback available in an older build or with no native key', () => {
      runtime.moduleAvailable = false;
      expect(find(renderProfile(), viewType)).toBeUndefined();
      runtime.moduleAvailable = true;
      runtime.configured = false;
      expect(find(renderProfile(), viewType)).toBeUndefined();
    });
    it('projects coordinates and fences unready, stale, malformed and disposed selections', () => {
      const select = vi.fn();
      const view = find(renderProfile(draft, select), viewType)!;
      expect(view.props.renderCommand).not.toContain('private');
      expect(JSON.parse(view.props.renderCommand).markers).toEqual([
        { id: 'm0', latitude: 35.8, longitude: 128.6 },
      ]);
      const emit = (patch = {}) =>
        view.props.onMapEvent({
          nativeEvent: {
            data: JSON.stringify({
              version: 1,
              type: 'ready',
              session: '00000000-0000-4000-8000-000000000210',
              revision: 0,
              ...patch,
            }),
          },
        });
      emit({ type: 'select', revision: 3, markerId: 'm0' });
      emit({ session: 'stale' });
      expect(select).not.toHaveBeenCalled();
      emit();
      for (const patch of [
        { revision: 2 },
        { markerId: 'm4' },
        { session: 'stale' },
        { extra: 'private' },
      ])
        emit({ type: 'select', revision: 3, markerId: 'm0', ...patch });
      expect(select).not.toHaveBeenCalled();
      emit({ type: 'select', revision: 3, markerId: 'm0' });
      expect(select).toHaveBeenCalledWith('private-id');
      const selected = { ...draft, selectedCandidateId: 'private-id' };
      const tree = renderProfile(selected, select);
      expect(JSON.parse(find(tree, viewType)!.props.renderCommand).selected).toBe('m0');
      find(tree, 'Pressable')!.props.onPress();
      expect(find(renderProfile(selected, select), viewType)!.props.fitRequest).toBe(1);
      renderProfile({ ...draft, status: 'CONFIRMING' }, select);
      select.mockClear();
      emit({ type: 'select', revision: 3, markerId: 'm0' });
      expect(select).not.toHaveBeenCalled();
      runtime.listener?.('background');
      expect(find(renderProfile(), viewType)).toBeUndefined();
      emit({ type: 'select', revision: 3, markerId: 'm0' });
      expect(select).not.toHaveBeenCalled();
    });
    it('unmounts on native auth/load failure even before ready', () => {
      const view = find(renderProfile(), viewType)!;
      const command = JSON.parse(view.props.renderCommand);
      view.props.onMapEvent({
        nativeEvent: {
          data: JSON.stringify({
            version: 1,
            type: 'failed',
            session: command.session,
            revision: command.revision,
          }),
        },
      });
      expect(find(renderProfile(), viewType)).toBeUndefined();
    });
    it('keeps an SDK that becomes ready before the passive mount effect alive', () => {
      runtime.deferEffect = true;
      const view = find(renderProfile(), viewType)!;
      const command = JSON.parse(view.props.renderCommand);
      view.props.onMapEvent({
        nativeEvent: {
          data: JSON.stringify({
            version: 1,
            type: 'ready',
            session: command.session,
            revision: 0,
          }),
        },
      });
      runtime.cleanup = runtime.pendingEffect?.();
      vi.advanceTimersByTime(10_001);
      expect(find(renderProfile(), viewType)).toBeDefined();
    });
    it('retries only the map with a fresh session and rejects late events from the retired view', () => {
      const select = vi.fn();
      const oldView = find(renderProfile(draft, select), viewType)!;
      const oldCommand = JSON.parse(oldView.props.renderCommand);
      vi.advanceTimersByTime(10_000);
      const failed = renderProfile(draft, select);
      expect(find(failed, viewType)).toBeUndefined();
      failed.props.onRetry();
      const nextView = find(renderProfile(draft, select), viewType)!;
      const nextCommand = JSON.parse(nextView.props.renderCommand);
      expect(nextCommand.session).not.toBe(oldCommand.session);
      expect(nextCommand.markers).toEqual(oldCommand.markers);
      const emit = (view: Element, command: any, type: string) =>
        view.props.onMapEvent({
          nativeEvent: {
            data: JSON.stringify({
              version: 1,
              type,
              session: command.session,
              revision: type === 'ready' ? 0 : command.revision,
              ...(type === 'select' ? { markerId: 'm0' } : {}),
            }),
          },
        });
      emit(oldView, oldCommand, 'ready');
      emit(oldView, oldCommand, 'select');
      expect(select).not.toHaveBeenCalled();
      emit(nextView, nextCommand, 'ready');
      emit(nextView, nextCommand, 'select');
      expect(select).toHaveBeenCalledExactlyOnceWith('private-id');
      vi.advanceTimersByTime(10_001);
      expect(find(renderProfile(), viewType)).toBeDefined();
    });
    it('falls back at ten seconds and fences callbacks after cleanup', () => {
      const select = vi.fn();
      const view = find(renderProfile(draft, select), viewType)!;
      vi.advanceTimersByTime(10_000);
      expect(find(renderProfile(), viewType)).toBeUndefined();
      runtime.cleanup?.();
      const command = JSON.parse(view.props.renderCommand);
      view.props.onMapEvent({
        nativeEvent: { data: JSON.stringify({ ...command, type: 'select', markerId: 'm0' }) },
      });
      expect(select).not.toHaveBeenCalled();
    });
  },
);

describe('Naver candidate marker projection', () => {
  it('uses the explicit Naver profile and maps dense markers back past nullable coordinates', () => {
    const select = vi.fn();
    const value = {
      ...draft,
      result: {
        ...draft.result,
        candidates: [
          { candidateId: 'original-first', coordinate: null, name: '좌표 없음' },
          {
            candidateId: 'original-second',
            coordinate: { lat: 35.87, lng: 128.6, kind: 'NAVER_POI' },
            name: '좌표 있음',
          },
        ],
      },
    } as unknown as ClientManualSearchDraft;
    const view = find(render(value, select, 'NAVER_V1'), 'NativeNaverMap')!;
    expect(find(view, 'NativeMap')).toBeUndefined();
    expect(JSON.parse(view.props.renderCommand).markers).toEqual([
      { id: 'm0', latitude: 35.87, longitude: 128.6 },
    ]);
    const emit = (type: string, revision: number, markerId?: string) =>
      view.props.onMapEvent({
        nativeEvent: {
          data: JSON.stringify({
            version: 1,
            type,
            session: '00000000-0000-4000-8000-000000000210',
            revision,
            ...(markerId ? { markerId } : {}),
          }),
        },
      });
    emit('select', 3, 'm0');
    expect(select).not.toHaveBeenCalled();
    emit('ready', 0);
    emit('select', 3, 'm0');
    expect(select).toHaveBeenCalledExactlyOnceWith('original-second');
    runtime.listener?.('background');
    emit('select', 3, 'm0');
    expect(select).toHaveBeenCalledTimes(1);
  });
  it.each([0, 5])(
    'sends exactly %i dense markers without private IDs and preserves selection/fit',
    (count) => {
      const candidates = Array.from({ length: count }, (_, i) => ({
        candidateId: `private-${i}`,
        coordinate: { lat: 35.87 + i / 10000, lng: 128.6 + i / 10000, kind: 'NAVER_POI' },
        name: `후보${i}`,
      }));
      const value = {
        ...draft,
        selectedCandidateId: count ? 'private-4' : null,
        result: { ...draft.result, candidates },
      } as unknown as ClientManualSearchDraft;
      const select = vi.fn();
      const tree = render(value, select, 'NAVER_V1');
      const view = find(tree, 'NativeNaverMap')!;
      const cmd = JSON.parse(view.props.renderCommand);
      expect(cmd.markers.map((m: { id: string }) => m.id)).toEqual(
        Array.from({ length: count }, (_, i) => `m${i}`),
      );
      expect(cmd.selected).toBe(count ? 'm4' : null);
      expect(view.props.renderCommand).not.toContain('private');
      const emit = (type: string, revision: number, markerId?: string) =>
        view.props.onMapEvent({
          nativeEvent: {
            data: JSON.stringify({
              version: 1,
              type,
              session: cmd.session,
              revision,
              ...(markerId ? { markerId } : {}),
            }),
          },
        });
      emit('ready', 0);
      if (count) {
        emit('select', 3, 'm4');
        expect(select).toHaveBeenCalledExactlyOnceWith('private-4');
      } else {
        emit('select', 3, 'm0');
        expect(select).not.toHaveBeenCalled();
      }
      const ready = render(value, select, 'NAVER_V1');
      find(ready, 'Pressable')!.props.onPress();
      expect(find(render(value, select, 'NAVER_V1'), 'NativeNaverMap')!.props.fitRequest).toBe(1);
    },
  );
  it('disposes a map which never receives actual loaded ready after ten seconds', () => {
    expect(find(render(draft, vi.fn(), 'NAVER_V1'), 'NativeNaverMap')).toBeDefined();
    vi.advanceTimersByTime(10000);
    expect(find(render(draft, vi.fn(), 'NAVER_V1'), 'NativeNaverMap')).toBeUndefined();
  });
});
describe('candidate map label and the display language', () => {
  it('draws the selected place name as content that is never translated', () => {
    const selected = { ...draft, selectedCandidateId: 'private-id' } as unknown as ManualSearchDraft;
    const view = find(render(selected), 'NativeMap')!;
    view.props.onMapEvent({
      nativeEvent: {
        data: JSON.stringify({
          version: 1,
          type: 'ready',
          session: '00000000-0000-4000-8000-000000000210',
          revision: 0,
        }),
      },
    });
    const label = find(render(selected), 'Text')!;

    expect(label.props.children).toBe('private-name');
    expect(label.props.translate).toBe(false);
  });
});
