import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { elements, frames, hooks } from './native-sheet-test-support';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./native-sheet-test-support');
  return {
    ...actual,
    useRef: hooks.useRef.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
const native = vi.hoisted(() => ({ focus: vi.fn() }));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  ScrollView: 'scroll',
  StyleSheet: { create: (value: unknown) => value, absoluteFill: { position: 'absolute' } },
  AccessibilityInfo: { setAccessibilityFocus: native.focus },
  findNodeHandle: (value: unknown) => (value ? 43 : null),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, right: 0, bottom: 34, left: 0 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));

import {
  NativeSavedPlaceWalkingRoutePanel,
  formatNativeWalkingRouteDistance,
  formatNativeWalkingRouteDuration,
} from './saved-place-walking-route-panel';
import { expandTree, installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { translateText } from '../../components/ui/localization';
import { shownStrings, untranslated } from '../saved-place-card-detail/english-mode.test-support';
import { englishCopy } from './copy.en';

const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const callbacks = {
  onConfirmDisclosure: vi.fn(),
  onCancelDisclosure: vi.fn(),
  onRetry: vi.fn(),
  onClear: vi.fn(),
};

function acquiringRoute() {
  return reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: SYNTHETIC_NON_USER_CARD_ID,
  });
}

beforeEach(() => {
  hooks.reset();
  frames.pending.clear();
  vi.stubGlobal('requestAnimationFrame', frames.request.bind(frames));
  vi.stubGlobal('cancelAnimationFrame', frames.cancel.bind(frames));
  vi.clearAllMocks();
});
afterEach(() => hooks.reset());

describe('Native saved-place walking-route panel lifecycle', () => {
  it('moves focus to the newly active route status once per route generation', () => {
    const acquiring = acquiringRoute();
    let route = acquiring;
    const render = () =>
      hooks.render(() =>
        NativeSavedPlaceWalkingRoutePanel({
          snapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
          ...callbacks,
        }),
      );

    render();
    expect(native.focus).not.toHaveBeenCalled();
    frames.flush();
    expect(native.focus).toHaveBeenCalledOnce();
    expect(native.focus).toHaveBeenCalledWith(43);

    route = reduceSavedPlaceWalkingRouteState(acquiring, {
      type: 'ORIGIN_ACCEPTED',
      generation: acquiring.generation,
      origin: { longitude: 126.978, latitude: 37.5665 },
    });
    render();
    frames.flush();
    expect(native.focus).toHaveBeenCalledOnce();
  });

  it('reports the rendered panel height with its exact generation and phase', () => {
    const route = acquiringRoute();
    const onLayoutHeight = vi.fn();
    const tree = hooks.render(() =>
      NativeSavedPlaceWalkingRoutePanel({
        snapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
        onLayoutHeight,
        ...callbacks,
      }),
    );
    const panel = elements(
      tree,
      (node) => node.props.testID === 'native-walking-route-acquiring',
    )[0]!;
    panel.props.onLayout({ nativeEvent: { layout: { height: 176 } } });

    expect(onLayoutHeight).toHaveBeenCalledWith({
      generation: route.generation,
      phase: 'ACQUIRING',
      height: 176,
    });
  });

  it('keeps route details and close control scrollable within the measured map height', () => {
    const route = acquiringRoute();
    const tree = hooks.render(() =>
      NativeSavedPlaceWalkingRoutePanel({
        snapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
        mapViewportHeight: 400,
        ...callbacks,
      }),
    );
    const panel = elements(
      tree,
      (node) => node.props.testID === 'native-walking-route-acquiring',
    )[0]!;
    expect(panel.type).toBe('view');
    expect(panel.props.style[1].maxHeight).toBe(140);
    expect(elements(panel, (node) => node.type === 'scroll')).toHaveLength(1);
    expect(elements(panel, (node) => node.props.label === '길찾기 종료')).toHaveLength(1);
  });
});

describe('walking directions in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const panel = (snapshot: Parameters<typeof NativeSavedPlaceWalkingRoutePanel>[0]['snapshot']) =>
    shownStrings(
      hooks.render(() => expandTree(NativeSavedPlaceWalkingRoutePanel({ snapshot, ...callbacks }))),
      { textHosts: ['text'] },
    );

  it('shows the location check, the route calculation and the disclosure without Korean', () => {
    const acquiring = acquiringRoute();
    const requesting = reduceSavedPlaceWalkingRouteState(acquiring, {
      type: 'ORIGIN_ACCEPTED',
      generation: acquiring.generation,
      origin: { longitude: 126.978, latitude: 37.5665 },
    });
    installEnglishMode([englishCopy]);
    const checking = panel({ route: acquiring, disclosureOpen: false, disclosureStorageFailed: false });
    hooks.reset();
    const calculating = panel({ route: requesting, disclosureOpen: false, disclosureStorageFailed: false });
    hooks.reset();
    const disclosure = panel({ route: acquiring, disclosureOpen: true, disclosureStorageFailed: true });

    for (const strings of [checking, calculating, disclosure]) expect(untranslated(strings, [])).toEqual([]);
    expect(checking).toEqual(
      expect.arrayContaining([
        'Checking current location',
        'Checking current location. Checking once where the walking route starts.',
        'End directions',
      ]),
    );
    expect(calculating).toContain('Calculating walking route');
    expect(disclosure).toEqual(
      expect.arrayContaining(['Walking directions from your location', 'Confirm and continue', 'Cancel']),
    );
  });

  it('formats the distance and duration for the display language', () => {
    expect(formatNativeWalkingRouteDistance(850)).toBe('850m');
    expect(formatNativeWalkingRouteDuration(74_040)).toBe('약 20시간 34분');
    installEnglishMode([englishCopy]);

    expect(formatNativeWalkingRouteDistance(12_345)).toBe('12.3km');
    expect(translateText(formatNativeWalkingRouteDuration(1_020))).toBe('about 17 min');
    expect(translateText(formatNativeWalkingRouteDuration(60))).toBe('about 1 min');
    expect(translateText(formatNativeWalkingRouteDuration(7_200))).toBe('about 2 hr');
    expect(translateText(formatNativeWalkingRouteDuration(74_040))).toBe('about 20 hr 34 min');
    expect(translateText(`${formatNativeWalkingRouteDistance(1_400)} · ${formatNativeWalkingRouteDuration(1_020)}`)).toBe(
      '1.4km · about 17 min',
    );
  });
});
