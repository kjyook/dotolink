// Domain fixtures keep host presentation synchronous; feedback-motion.test covers transition ownership.
vi.mock('../../components/ui/selection-feedback', () => ({ SelectionFeedback: ({ children }: any) => children }));
vi.mock('../../components/ui/feedback-motion', () => ({ useFeedbackPresence: (visible: boolean) => ({ present: visible, progress: { interpolate: () => 0 } }) }));
vi.mock('../../components/ui/feedback-modal', async () => {
  const { createElement } = await import('react');
  return { FeedbackPanel: 'mock-view', FeedbackModal: (props: any) => {
    native.modalDismiss = props.onDismiss;
    return props.visible ? createElement('mock-modal', props) : null;
  } };
});
vi.mock('../../components/ui/toast', async load => {
  const actual = await load<typeof import('../../components/ui/toast')>();
  const { createElement } = await import('react');
  return { ...actual, NoticeToast: ({ message, ...props }: any) => message ? createElement(actual.Toast, { ...props, message }) : null };
});
vi.mock('../../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: ({ children }: any) => children }));
vi.mock('../../components/ui/content-image', () => ({ContentImage: 'content-image'}));
vi.mock('../../components/ui/dp-icon', () => ({DpIcon: 'dp-icon'}));
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailConfirmationProgress,
  reachSavedPlaceCardDetailPollBoundary,
  selectSavedPlaceCardDetailPollBoundarySchedule,
  projectSavedPlaceCardDetailPresentation,
  startSavedPlaceCardDetail,
  toggleSavedPlaceCardDetail,
  type SavedPlaceCardDetailClientState,
} from '@pinpop/shared/saved-place-card-detail-client';
import screenSource from './saved-place-card-detail-screen.tsx?raw';
import { naverParsed } from '../auth/naver-direct-test-fixtures';
import { translateText } from '../../components/ui/localization';
import { projectNaverDirectInformation, type NaverDirectInformationView } from './naver-direct-presentation';
import { useSkeletonMotion } from '../../components/ui/loading-skeleton';

const native = vi.hoisted(() => ({
  modalDismiss: undefined as undefined | (() => void),
  announceForAccessibility: vi.fn(),
  copy: vi.fn(),
  findNodeHandle: vi.fn(() => 97),
  focus: vi.fn(),
  animations: [] as {
    value: { value: number };
    toValue: number;
    duration: number;
    useNativeDriver: boolean;
    callback?: (result: { finished: boolean }) => void;
  }[],
}));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  const { hooks } = await import('../map/native-sheet-test-support');
  return {
    ...actual,
    useContext: () => null,
    useEffect: hooks.useEffect.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useState: hooks.useState.bind(hooks),
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: {
    announceForAccessibility: native.announceForAccessibility,
    sendAccessibilityEvent: vi.fn(),
    setAccessibilityFocus: native.focus,
  },
  ActivityIndicator: 'mock-activity-indicator',
  Animated: {
    View: 'mock-animated-view',
    Value: class {
      constructor(public value: number) {}
      setValue(value: number) {
        this.value = value;
      }
      stopAnimation() {}
      interpolate(config: unknown) { return config; }
    },
    timing: (
      value: { value: number },
      config: {
        toValue: number;
        duration: number;
        useNativeDriver: boolean;
      },
    ) => ({
      start: (callback?: (result: { finished: boolean }) => void) => {
        native.animations.push({ value, ...config, callback });
      },
    }),
  },
  Clipboard: { setString: native.copy },
  Image: 'mock-image',
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Modal: 'mock-modal',
  Pressable: 'mock-pressable',
  ScrollView: 'mock-scroll-view',
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
  findNodeHandle: native.findNodeHandle,
  useWindowDimensions: () => ({ width: 390, height: 844 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 59 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'mock-text' }));
vi.mock('../../components/ui/text', () => ({ Text: 'mock-text' }));
vi.mock('../../components/ui/toast-icon', () => ({ ToastIcon: 'mock-toast-icon' }));
vi.mock('../../components/ui/loading-skeleton', () => ({
  SkeletonBlock: 'mock-skeleton-block',
  useSkeletonMotion: vi.fn(() => null),
}));
vi.mock('./saved-place-card-detail-icons', () => ({ SavedPlaceCardDetailIcon: 'mock-icon' }));

import { copyNativeSavedPlaceAddress } from './native-detail-clipboard';
import { hooks } from '../map/native-sheet-test-support';
import {
  projectNativeDetailPresentation,
  projectNativeSignatureWebInformation,
} from './native-detail-presentation';
import { SavedPlaceCardDetailScreen } from './saved-place-card-detail-screen';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';
import { countOf, hangulValues, shownStrings, untranslated } from './english-mode.test-support';
import {
  mapOnlyDetailTestFixture,
  mapFirstDetailTestFixture,
  descriptionFlowDetailTestFixture,
} from './map-first-detail-test-fixture';

interface ElementLike {
  readonly type: unknown;
  readonly props: Readonly<Record<string, any>>;
}

const isElement = (value: unknown): value is ElementLike =>
  typeof value === 'object' && value !== null && 'type' in value && 'props' in value;

function expand(node: unknown): unknown {
  if (Array.isArray(node)) return node.map(expand);
  if (!isElement(node)) return node;
  if (typeof node.type === 'function') return expand(node.type(node.props));
  if (node.type === 'mock-modal' && !node.props.visible) return null;
  return { ...node, props: { ...node.props, children: expand(node.props.children) } };
}

function elements(root: unknown, predicate: (value: ElementLike) => boolean): ElementLike[] {
  const found: ElementLike[] = [];
  const visit = (value: unknown): void => {
    if (Array.isArray(value)) return value.forEach(visit);
    if (!isElement(value)) return;
    if (predicate(value)) found.push(value);
    visit(value.props.children);
  };
  visit(root);
  return found;
}

function renderedText(root: unknown): string {
  const values: string[] = [];
  const visit = (value: unknown): void => {
    if (typeof value === 'string') values.push(value);
    else if (typeof value === 'number') values.push(String(value));
    else if (Array.isArray(value)) value.forEach(visit);
    else if (isElement(value)) visit(value.props.children);
  };
  visit(root);
  return values.join('|');
}

function stateFromResponse(
  response: import('@pinpop/shared/saved-place-card-query').AnySavedPlaceCardDetailResponse = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response,
): SavedPlaceCardDetailClientState {
  const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
    cardId:
      response.schemaVersion === 'pinpop-saved-place-card-detail.v3'
        ? response.detail.card.id
        : response.card.id,
    principalEpoch: 7,
  });
  return completeSavedPlaceCardDetail(started.state, {
    fence: started.state.activeRequest!.fence,
    result: { kind: 'DETAIL_RESPONSE', response },
    completedAtEpochMs: Date.parse('2026-09-08T03:00:00.000Z'),
    presentation: { reduceMotion: true },
  }).state;
}

const noop = () => undefined;
function render(
  state = stateFromResponse(),
  overrides: Partial<Parameters<typeof SavedPlaceCardDetailScreen>[0]> = {},
) {
  const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
  return hooks.render(() =>
    expand(
      SavedPlaceCardDetailScreen({
        state,
        details: projectNativeDetailPresentation(response),
        reduceMotion: true,
        onBack: noop,
        onRetry: noop,
        onAuthAction: noop,
        onToggle: noop,
        onPlaceholder: noop,
        onExternal: noop,
        auxiliaryActionsEnabled: true,
        favorite: { phase: 'ready', value: false, revision: 1 },
        onFavorite: noop,
        visit: { phase: 'ready', value: 0 },
        onVisitRetry: noop,
        onCopyAddress: () => true,
        ...overrides,
      }),
    ),
  );
}

it.each([false, true])('keeps visit recording out of full detail with locationVisit=%s', (locationVisit) => {
  const onRecordVisit = vi.fn();
  const tree = render(undefined, {
    visitRecord: { phase: 'idle', message: null, locationVisit },
    onRecordVisit,
  });
  expect(elements(tree, node => node.props.testID === 'visit-stamp-action')).toHaveLength(0);
  expect(elements(tree, node => node.props.onPress === onRecordVisit || node.props.onRecord === onRecordVisit)).toHaveLength(0);
  expect(renderedText(tree)).not.toContain('방문 완료 기록하기');
  const footer = elements(tree, node => node.props.testID === 'saved-place-detail-action-footer')[0]!;
  expect(elements(footer, node => node.type === 'mock-pressable')).toHaveLength(2);
  expect(renderedText(footer)).toContain('원본 보기');
});

describe('Native saved-place detail v2 renderer', () => {
  it('connects the description success and optional-failure wire to the production full detail', () => {
    for (const failed of [false, true]) {
      hooks.reset();
      const response = descriptionFlowDetailTestFixture(failed);
      const state = stateFromResponse(response);
      const tree = render(state, { details: projectNativeDetailPresentation(response) });
      expect(state.presentation!.phase).toBe('READY');
      expect(state.presentation!.naturalDescription).toBe(failed ? null : '혼자 편하게 방문하기 좋은 카페예요.');
      expect(elements(tree, n => n.props.accessibilityLabel === '장소 설명')).toHaveLength(failed ? 0 : 1);
      expect(state.presentation!.infoGrid.find(cell => cell.id === 'PARKING')?.value).toContain('주차');
      expect(renderedText(tree)).not.toContain('웹에서 찾은 정보');
    }
  });

  it('renders natural description once as non-linked plain text and hides null without losing facts', () => {
    const text = '<b>조용한 곳</b> **혼밥** https://example.org';
    for (const naturalDescription of [text, null]) {
      hooks.reset();
      const response = mapFirstDetailTestFixture();
      const initial = stateFromResponse(response);
      const state = { ...initial, presentation: { ...initial.presentation!, naturalDescription,
        webInformation: { ...initial.presentation!.webInformation, kind: 'ABSENT' as const, units: [], body: null, title: null } } };
      const tree = render(state, { details: projectNativeDetailPresentation(response) });
      expect(elements(tree, n => n.props.accessibilityLabel === '장소 설명')).toHaveLength(naturalDescription === null ? 0 : 1);
      expect(elements(tree, n => n.props.children === text && n.props.dataDetectorType === 'none')).toHaveLength(naturalDescription === null ? 0 : 1);
      expect(renderedText(tree)).toContain('자체 주차장 없음');
      expect(renderedText(tree)).not.toContain('웹에서 찾은 정보');
      expect(elements(tree, n => n.props.href === 'https://example.org' || n.props.accessibilityRole === 'link' && n.props.children === text)).toHaveLength(0);
    }
  });

  beforeEach(() => {
    hooks.reset();
    native.animations.length = 0;
    vi.clearAllMocks();
  });
  it('keeps READY values, literal conditional parking and unresolved warnings visible', () => {
    const response = mapFirstDetailTestFixture();
    const state = stateFromResponse(response);
    const tree = render(state, { details: projectNativeDetailPresentation(response) });
    const text = renderedText(tree);
    expect(state.phase).toBe('READY');
    expect(state.presentation!.hero.keywords).toHaveLength(3);
    expect(text).toContain('자체 주차장 없음·인근 유료주차장 이용 가능');
    expect(text).toContain('미해결 후보: 주차 불가');
    expect(text).toContain('미해결 후보: 인근 유료주차 가능');
    expect(text).toContain('방문 전에 확인');
    expect(text).toContain('조용한 분위기');
  });
  it('keeps loading actions visible but inert, then restores real actions when the card arrives', () => {
    const onExternal = vi.fn();
    const loading = render(createSavedPlaceCardDetailClientState(7), { onExternal });
    expect(
      elements(loading, (item) => item.props.accessibilityRole === 'progressbar'),
    ).toHaveLength(1);
    expect(elements(loading, (item) => item.type === 'mock-activity-indicator')).toHaveLength(0);
    for (const label of ['원본 보기', '길찾기']) {
      const action = elements(loading, (item) => item.props.accessibilityLabel === label)[0]!;
      expect(action.props.disabled).toBe(true);
      expect(action.props.accessibilityState).toEqual({ disabled: true });
      expect(action.props.onPress).toBeUndefined();
    }
    const state = stateFromResponse();
    const onDirections = vi.fn();
    const loaded = render(state, { onExternal, onDirections });
    expect(elements(loaded, (item) => item.props.accessibilityRole === 'progressbar')).toHaveLength(
      0,
    );
    for (const action of [state.presentation!.representativeSourceAction]) {
      const button = elements(loaded, (item) => item.props.accessibilityLabel === action.label)[0]!;
      expect(button.props.disabled).toBe(false);
      button.props.onPress();
      expect(onExternal).toHaveBeenLastCalledWith(action);
    }
    const directions = elements(loaded, (item) => item.props.accessibilityLabel === '길찾기')[0]!;
    expect(directions.props.accessibilityRole).toBe('button');
    directions.props.onPress();
    expect(onDirections).toHaveBeenCalledOnce();
    expect(onExternal).toHaveBeenCalledOnce();
  });
  it('routes the header through the native back port without observing body touches', () => {
    const onBack = vi.fn();
    const requestBack = vi.fn();
    const setPolicy = vi.fn((_policy: { onBack: () => void }) => () => undefined);
    const root = render(stateFromResponse(), { onBack, navigation: { requestBack, setPolicy } });
    expect(elements(root, item => typeof item.props.onTouchStart === 'function')).toHaveLength(0);
    elements(root, item => item.props.accessibilityLabel === '뒤로')[0]!.props.onPress();
    expect(requestBack).toHaveBeenCalledOnce();
    expect(onBack).not.toHaveBeenCalled();
    const policy = setPolicy.mock.calls.at(-1)![0] as { onBack: () => void };
    policy.onBack();
    expect(onBack).toHaveBeenCalledOnce();
  });

  it('blocks native removal while a disclosure owns interaction and restores it on close', () => {
    const setPolicy = vi.fn((_policy: { onBack: () => void }) => () => undefined);
    const navigation = { requestBack: vi.fn(), setPolicy };
    render(stateFromResponse(), { navigation });
    expect(setPolicy).toHaveBeenLastCalledWith(expect.objectContaining({ disabled: false }));
    render(toggleSavedPlaceCardDetail(stateFromResponse(), 'BUSINESS_HOURS').state, { navigation });
    expect(setPolicy).toHaveBeenLastCalledWith(expect.objectContaining({ disabled: true }));
    render(stateFromResponse(), { navigation });
    expect(setPolicy).toHaveBeenLastCalledWith(expect.objectContaining({ disabled: false }));
    expect(navigation.requestBack).not.toHaveBeenCalled();
  });

  it('renders the approved hierarchy, independent favorite/zero-visit state, and fixed actions', () => {
    const state = stateFromResponse();
    const root = render(state);
    const text = renderedText(root);
    expect(text).toContain('장소 상세');
    expect(text).toContain(state.presentation!.hero.title);
    expect(text).toContain('방문 전에 확인해요');
    expect(text).toContain('게시글 속 이곳');
    expect(text).toContain('웹에서 찾은 정보');
    expect(text).toContain('내 방문 0회');
    expect(text).toContain('원본 보기');
    expect(text).toContain('길찾기');
    expect(elements(root, (item) => item.props.accessibilityLabel === '찜하기')).toHaveLength(1);
    expect(screenSource).toContain('height: 266');
    expect(screenSource).toContain('Math.max(8, bottomInset)');
    expect(screenSource).not.toContain('style={({ pressed })');
    expect(screenSource).toContain('maxWidth: 480');
    expect(screenSource).not.toContain('InformationGrid');
    expect(screenSource).not.toContain('BottomNavigation');
  });

  it('disables favorite and visit recovery actions while auxiliary auth is refreshing', () => {
    const onFavorite = vi.fn();
    const onVisitRetry = vi.fn();
    const root = render(stateFromResponse(), {
      auxiliaryActionsEnabled: false,
      favorite: { phase: 'ready', value: false, revision: 1 },
      onFavorite,
      visit: { phase: 'failed' },
      onVisitRetry,
    });
    const favorite = elements(root, (item) => item.props.accessibilityLabel === '찜하기')[0]!;
    const visit = elements(
      root,
      (item) => item.props.accessibilityLabel === '방문 횟수 다시 시도',
    )[0]!;

    expect(favorite.props.disabled).toBe(true);
    expect(favorite.props.accessibilityState.disabled).toBe(true);
    expect(visit.props.disabled).toBe(true);
    expect(visit.props.accessibilityState.disabled).toBe(true);
    expect(onFavorite).not.toHaveBeenCalled();
    expect(onVisitRetry).not.toHaveBeenCalled();
  });

  it('keeps map-first facts and warnings in the grid without inventing a feature section', () => {
    const response = mapFirstDetailTestFixture();
    const input = {...response, placeEnrichment: {...response.placeEnrichment!,
      summaryItems: response.placeEnrichment!.summaryItems.filter(item=>item.topic !== 'SIGNATURE')}};
    const text = renderedText(render(stateFromResponse(input), {details: projectNativeDetailPresentation(input)}));
    expect(text).not.toContain('웹에서 찾은 정보');
    expect(text).toContain('자체 주차장 없음·인근 유료주차장 이용 가능');
    expect(text).toContain('미해결 후보: 주차 불가');
  });

  it('keeps the accessible web heading without ordinary citation or source actions', () => {
    const root = render();
    const heading = elements(
      root,
      (item) => item.props.accessibilityLabel === '웹에서 찾은 정보',
    )[0]!;
    expect(heading.props.accessible).toBe(true);
    expect(heading.props.accessibilityRole).toBe('header');
    expect(
      elements(
        heading,
        (item) =>
          item.props.accessibilityRole === 'link' || item.props.accessibilityRole === 'button',
      ),
    ).toHaveLength(0);
    expect(
      elements(
        root,
        (item) =>
          item.props.accessibilityRole === 'link' &&
          String(item.props.accessibilityLabel).startsWith('웹 출처 '),
      ).length,
    ).toBe(0);
    expect(
      elements(
        root,
        (item) =>
          item.props.accessibilityRole === 'button' &&
          String(item.props.accessibilityLabel).startsWith('출처 ') &&
          String(item.props.accessibilityLabel).endsWith('개 보기'),
      ),
    ).toHaveLength(0);
  });

  it('keeps only typed SIGNATURE summary units while preserving the original source actions', () => {
    const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const state = stateFromResponse();
    const body = state.presentation!;
    const details = projectNativeDetailPresentation(response);
    const projected = projectNativeSignatureWebInformation(body, details);
    const expected = body.webInformation.units.filter(
      (_, index) => response.placeEnrichment?.summaryItems[index]?.topic === 'SIGNATURE',
    );
    expect(projected.units).toEqual(expected);
    expect(projected.units.length).toBeLessThan(body.webInformation.units.length);
    expect(body.webInformation.units).toHaveLength(response.placeEnrichment!.summaryItems.length);
    expect(renderedText(render(state))).not.toContain(
      body.webInformation.units.find(
        (_, index) => response.placeEnrichment?.summaryItems[index]?.topic === 'MENU',
      )?.text,
    );
    const signatureUrls = new Set(
      projected.units.flatMap((unit) => unit.citations.map((c) => c.url)),
    );
    expect(details.citations.some((citation) => !signatureUrls.has(citation.url))).toBe(true);
  });

  it('keeps only a SIGNATURE atomic fallback and never reinserts a menu fallback', () => {
    const source = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const enrichment = source.placeEnrichment!;
    const projectAtomic = (type: 'SIGNATURE_FEATURE' | 'REPRESENTATIVE_MENU') => {
      const response = {
        ...source,
        placeEnrichment: {
          ...enrichment,
          summaryItems: [],
          facts: enrichment.facts.filter((fact) => fact.type === type),
        },
      };
      const body = projectSavedPlaceCardDetailPresentation(response, {
        currentEpochMs: Date.parse('2026-01-01T00:00:00.000Z'),
        reduceMotion: true,
        thumbnailLoadFailed: false,
      });
      return projectNativeSignatureWebInformation(body, projectNativeDetailPresentation(response));
    };

    expect(projectAtomic('SIGNATURE_FEATURE').kind).toBe('ATOMIC_FALLBACK');
    expect(projectAtomic('REPRESENTATIVE_MENU')).toMatchObject({
      kind: 'EMPTY',
      body: null,
      units: [],
    });
  });

  it.each(['MENU', 'PARKING', 'PRICE'] as const)('keeps one independent PARTIAL status without a %s-only extra section', (topic) => {
    const source = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const enrichment = source.placeEnrichment!;
    const response = {
      ...source,
      placeEnrichment: {
        ...enrichment,
        status: 'PARTIAL' as const,
        summaryItems: enrichment.summaryItems.filter((item) => item.topic === topic),
      },
    };
    const state = stateFromResponse(response);
    const root = render(state, { details: projectNativeDetailPresentation(response) });
    const text = renderedText(root);
    expect(text.split(state.presentation!.statusMessage!.body)).toHaveLength(2);
    expect(text).not.toContain('웹에서 찾은 정보');
    expect(text).not.toContain('웹에서 추가로 표시할 장소 특징이 없어요.');
  });

  it('copies only the validated actual address after an explicit press', () => {
    const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const details = projectNativeDetailPresentation(response);
    const copy = vi.fn(() => true);
    const root = render(stateFromResponse(), { details, onCopyAddress: copy });
    const button = elements(root, (item) => item.props.accessibilityLabel === '주소 복사')[0]!;
    expect(copy).not.toHaveBeenCalled();
    button.props.onPress();
    expect(copy).toHaveBeenCalledWith(details.addressCopyValue);

    native.copy.mockClear();
    expect(copyNativeSavedPlaceAddress(null)).toBe(false);
    expect(native.copy).not.toHaveBeenCalled();
    expect(copyNativeSavedPlaceAddress(details.addressCopyValue)).toBe(true);
    expect(native.copy).toHaveBeenCalledWith(details.addressCopyValue);
    expect(
      elements(
        render(stateFromResponse(), { details: null }),
        (item) => item.props.accessibilityLabel === '주소 복사',
      ),
    ).toHaveLength(0);
  });

  it('focuses a standalone sheet heading on open and restores its trigger on accepted close', () => {
    const initial = stateFromResponse();
    const onToggle = vi.fn();
    let root = render(initial, { onToggle });
    const trigger = elements(
      root,
      (item) =>
        item.props.accessibilityRole === 'button' &&
        String(item.props.accessibilityLabel).includes('영업시간'),
    )[0]!;
    trigger.props.onPress({ currentTarget: { kind: 'hours-trigger' } });
    const opened = toggleSavedPlaceCardDetail(initial, 'BUSINESS_HOURS').state;
    root = render(opened, { onToggle });
    const modal = elements(root, (item) => item.type === 'mock-modal')[0]!;
    expect(modal.props.accessibilityViewIsModal).toBe(true);
    expect(
      elements(
        root,
        (item) =>
          item.type === 'mock-view' &&
          item.props.pointerEvents === 'none' &&
          item.props.importantForAccessibility === 'no-hide-descendants',
      ),
    ).toHaveLength(1);
    expect(renderedText(modal)).toContain('운영시간');
    expect(native.findNodeHandle).toHaveBeenCalledWith({ testNode: '운영시간' });
    expect(native.focus).toHaveBeenCalledWith(97);
    native.focus.mockClear();
    modal.props.onRequestClose();
    expect(onToggle).toHaveBeenCalledWith('BUSINESS_HOURS');
    const closed = toggleSavedPlaceCardDetail(opened, 'BUSINESS_HOURS').state;
    root = render(closed, { onToggle });
    expect(elements(root, (item) => item.type === 'mock-modal')).toHaveLength(0);
    native.modalDismiss?.();
    expect(native.focus).toHaveBeenCalledWith(97);
  });

  it.each(['KAKAO', 'WEB', 'CAPTION'] as const)(
    'preserves every hours line, exception and provenance without citation links in the %s disclosure',
    (source) => {
      const fixtures = createSavedPlaceCardDetailR26Fixtures();
      const fixture = source === 'CAPTION' ? fixtures.maximumCaption : fixtures.maximumKakao;
      let response = fixture.response;
      if (source === 'WEB') {
        const enrichment = response.placeEnrichment!;
        const hours = enrichment.businessHours;
        if (hours.status !== 'AVAILABLE') throw new Error('fixture must provide hours');
        response = {
          ...response,
          placeEnrichment: {
            ...enrichment,
            businessHours: { ...hours, provenance: 'GENERAL_WEB_PAGE' },
          },
        };
      }
      const initial = stateFromResponse(response);
      const opened = toggleSavedPlaceCardDetail(initial, 'BUSINESS_HOURS').state;
      const root = render(opened, { details: projectNativeDetailPresentation(response) });
      const modal = elements(root, (item) => item.type === 'mock-modal')[0]!;
      const disclosure = opened.presentation!.infoGrid.find(
        (cell) => cell.id === 'BUSINESS_HOURS',
      )!.disclosure!;
      const labels = elements(modal, (item) => item.props.accessible === true).map(
        (item) => item.props.accessibilityLabel,
      );
      const text = renderedText(modal);
      for (const line of disclosure.overlayLines) {
        expect(labels.includes(line) || text.includes(line)).toBe(true);
      }
      for (const citation of disclosure.citations) {
        expect(text).not.toContain(citation.label);
      }
      expect(text.includes('요일')).toBe(source !== 'CAPTION');
    },
  );

  it('shows every representative menu name without inventing a price column', () => {
    const opened = toggleSavedPlaceCardDetail(stateFromResponse(), 'REPRESENTATIVE_MENU').state;
    const modal = elements(render(opened), (item) => item.type === 'mock-modal')[0]!;
    const text = renderedText(modal);
    expect(text).toContain('메뉴명');
    for (const name of opened.presentation!.menuItems) {
      expect(text).toContain(name);
    }
    expect(text).not.toContain('가격');
  });

  it('does not create a hidden source disclosure or refocus on citation replacement', () => {
    const initial = stateFromResponse();
    let root = render(initial);
    expect(elements(root, (item) => item.type === 'mock-modal')).toHaveLength(0);
    expect(renderedText(root)).not.toContain('개 보기');
    native.focus.mockClear();

    const body = initial.presentation!;
    const replacement: SavedPlaceCardDetailClientState = {
      ...initial,
      presentation: {
        ...body,
        webInformation: { ...body.webInformation, units: [] },
      },
    };
    const initialDetails = projectNativeDetailPresentation(
      createSavedPlaceCardDetailR26Fixtures().maximumKakao.response,
    );
    root = render(replacement, {
      details: { ...initialDetails, citations: [], summaryTopics: [] },
    });

    expect(renderedText(root)).not.toContain('웹 정보 출처');
    expect(elements(root, (item) => item.type === 'mock-modal')).toHaveLength(0);
    expect(native.focus).not.toHaveBeenCalled();
  });

  it('announces async detail failures and keeps every private-body action absent', () => {
    native.announceForAccessibility.mockClear();
    const state: SavedPlaceCardDetailClientState = {
      ...createSavedPlaceCardDetailClientState(7),
      phase: 'DETAIL_GET_FAILED',
    };
    const root = render(state, { details: null });
    expect(native.announceForAccessibility).toHaveBeenCalledWith('카드를 불러오지 못했어요');
    const failureScroll = elements(
      root,
      (item) => item.type === 'mock-scroll-view' && item.props.accessibilityRole === 'alert',
    )[0]!;
    expect(failureScroll.props.showsVerticalScrollIndicator).toBe(false);
    expect(renderedText(failureScroll)).toContain('다시 시도');
    expect(elements(root, (item) => item.props.accessibilityLabel === '공유')).toHaveLength(0);
    expect(elements(root, (item) => item.props.accessibilityLabel === '더보기')).toHaveLength(0);
  });
});

it('renders map-only original as an enabled local button and shows common toast without trailing punctuation with polite announcement', () => {
  hooks.reset();
  const state = stateFromResponse(mapOnlyDetailTestFixture());
  const onExternal = vi.fn();
  let tree = render(state, { onExternal });
  const source = elements(tree, (n) => n.props.accessibilityLabel === '원본 보기')[0]!;
  expect(source.props.accessibilityRole).toBe('button');
  expect(source.props.disabled).toBe(false);
  source.props.onPress();
  expect(onExternal).toHaveBeenCalledWith(expect.objectContaining({ originalUnavailable: true }));
  tree = render({
    ...state,
    notice: { message: '직접 저장한 카드라 원본이 없어요.', generation: 1, durationMs: 2000 },
  });
  expect(
    elements(tree, (n) => n.props.accessibilityLabel === '직접 저장한 카드라 원본이 없어요')[0]!
      .props.accessibilityLiveRegion,
  ).toBe('polite');
  expect(native.announceForAccessibility).toHaveBeenCalledWith('직접 저장한 카드라 원본이 없어요.');
});


it('keeps one collecting message and flowing lines through confirmation progress without refocusing', () => {
  const response = createSavedPlaceCardDetailR26Fixtures().maximumCaption.response;
  const preparing = {
    ...response,
    sourceContexts: response.sourceContexts.map(context => ({ ...context, businessHours: [] })),
    placeEnrichment: {
      status: 'PREPARING' as const, researchedAt: null, facts: [], citations: [],
      summaryItems: [], keywords: [], businessHours: { status: 'NOT_READY' as const },
    },
  };
  let state = stateFromResponse(preparing);
  render(state);
  native.announceForAccessibility.mockClear();
  native.focus.mockClear();
  for (const seconds of [0, 1, 2, 3, 9, 10]) {
    state = { ...state, presentation: projectSavedPlaceCardDetailConfirmationProgress(state.presentation!, seconds) };
    const tree = render(state);
    expect(renderedText(tree).match(/정보 수집하는 중/g)).toHaveLength(1);
    expect(elements(tree, node => node.props.testID === 'practical-information-skeleton')).toHaveLength(1);
    expect(elements(tree, node => node.props.testID === 'web-information-skeleton')).toHaveLength(1);
    expect(renderedText(tree)).not.toContain('영업시간 확인 중');
  }
  const schedule = selectSavedPlaceCardDetailPollBoundarySchedule(state)!;
  const stopped = render(reachSavedPlaceCardDetailPollBoundary(state, schedule, schedule.epochMs).state);
  expect(renderedText(stopped).match(/정보 수집하는 중/g)).toHaveLength(1);
  expect(native.announceForAccessibility).not.toHaveBeenCalled();
  expect(native.focus).not.toHaveBeenCalled();
});

it.each(['EXACT_PLACE', 'SEARCH', 'COORDINATE', 'PERSONAL'] as const)('opens the existing Naver action from the primary map button for %s in full detail', async mode => {
 const fixtures = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
 const response = mode === 'PERSONAL' ? fixtures.personalDetailFixture() : fixtures.neutralDetailFixture(mode);
 const start = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.detail.card.id, principalEpoch: 7});
 const state = completeSavedPlaceCardDetail(start.state, {fence: start.state.activeRequest!.fence, result: (await import('@pinpop/shared/saved-place-card-detail-client')).admitClientDetailIdentity(response, response.detail.card.id), completedAtEpochMs: 1000, presentation: {placeProfile: 'NAVER_V1'}}).state;
 const onExternal = vi.fn(), onDirections = vi.fn(), tree = render(state, {details: null, onExternal, onDirections});
 const links = elements(tree, n => n.props.accessibilityRole === 'link' && n.props.accessibilityLabel === '네이버 지도 보기');
 expect(renderedText(tree)).not.toContain('길찾기');
 expect(links).toHaveLength(1); const action = state.presentation!.providerMapAction ?? state.presentation!.directionsAction;
 expect(links[0]!.props.disabled).toBe(false); expect(renderedText(tree)).toContain('네이버 지도 보기');
 links[0]!.props.onPress(); expect(onExternal).toHaveBeenCalledExactlyOnceWith(action);
 expect(onDirections).not.toHaveBeenCalled();
});


it('places the collapsed information sources after visits as the last scroll content', () => {
  const tree = render();
  const section = elements(tree, node => node.props.testID === 'place-information-sources')[0]!;
  expect(section).toBeDefined();
  expect(elements(section, node => node.props.accessibilityLabel === '정보 출처 펼치기')).toHaveLength(1);
  const scroll = elements(tree, node => node.type === 'mock-scroll-view' && elements(node, child => child.props.testID === 'place-information-sources').length === 1)[0]!;
  const children = (Array.isArray(scroll.props.children) ? scroll.props.children : [scroll.props.children]).flat(Infinity).filter(Boolean);
  expect(children.at(-1)).toBe(section);
  expect(renderedText(section)).not.toContain('최근 확인일:');
});

it('maps actual full-screen card, principal, generation, contract and profile changes to disclosure identity', () => {
  const state = stateFromResponse();
  const details = projectNativeDetailPresentation(createSavedPlaceCardDetailR26Fixtures().maximumKakao.response);
  const inspect = (nextState = state, nextDetails = details) => {
    const tree = hooks.render(() => SavedPlaceCardDetailScreen({state: nextState, details: nextDetails, reduceMotion: true,
      onBack: noop, onRetry: noop, onAuthAction: noop, onToggle: noop, onPlaceholder: noop, onExternal: noop,
      auxiliaryActionsEnabled: false, favorite: {phase: 'loading'}, visit: {phase: 'loading'}, onFavorite: noop, onVisitRetry: noop, onCopyAddress: () => false}));
    return elements(tree, node => typeof node.type === 'function' && node.type.name === 'PlaceInformationSources')[0]!.props.contextKey;
  };
  const first = inspect(); expect(inspect()).toBe(first);
  for (const next of [{...state, canonicalCardId: '22222222-2222-4222-8222-222222222222'}, {...state, principalEpoch: state.principalEpoch + 1}, {...state, detailGeneration: state.detailGeneration + 1}]) expect(inspect(next)).not.toBe(first);
  expect(inspect(state, {...details, contractKey: 'different-supported-contract'})).not.toBe(first);
  expect(inspect(state, {...details, naverDirect: null})).not.toBe(first);
});

it.each(['summary', 'empty', 'map'] as const)('preserves the existing detail sections with absent Naver enrichment: %s', async mode => {
 const {neutralDetailFixture} = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
 const {admitClientDetailIdentity} = await import('@pinpop/shared/saved-place-card-detail-client');
 const response = neutralDetailFixture();
 if (mode !== 'map') response.detail.sources.items[0] = {...response.detail.sources.items[0]!, platform: 'INSTAGRAM', url: 'https://www.instagram.com/p/ABCDE/'};
 if (mode === 'summary') response.sourceInformation = {sourceUrl: 'https://www.instagram.com/p/ABCDE/', summary: '게시글에서 이 카페의 수제 디저트를 소개해요.', displayTexts: ['수제 디저트']};
 const start = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.detail.card.id, principalEpoch: 7});
 const state = completeSavedPlaceCardDetail(start.state, {fence: start.state.activeRequest!.fence,
  result: admitClientDetailIdentity(response, response.detail.card.id), completedAtEpochMs: 1000, presentation: {placeProfile: 'NAVER_V1'}}).state;
 const details = {...projectNativeDetailPresentation(response), naverDirect: null};
 const tree = render(state, {details});
 const text = renderedText(tree).replaceAll('|', '');
 expect(text).toContain('방문 전에 확인해요');
 expect(text).toContain(response.detail.place.roadAddress ?? response.detail.place.lotAddress!);
 expect(text.includes('게시글 속 이곳')).toBe(mode !== 'map');
 expect(text.includes('이 게시글에서 확인된 장소별 설명이 없어요.')).toBe(mode === 'empty');
 if (mode === 'summary') expect(text).toContain(response.sourceInformation!.summary);
 expect(text).toContain('원본 보기');
 expect(text).toContain('네이버 지도 보기');
});


describe('V22 information layout with current collection data', () => {
  beforeEach(() => { hooks.reset(); vi.clearAllMocks(); });
  function fixture(libraryCategory: 'FOOD' | 'OTHER' = 'FOOD') {
    const parsed = naverParsed();
    const label = libraryCategory === 'FOOD' ? '음식점' : '비즈니스호텔';
    const place = {...parsed.detail.detail.place, libraryCategory, providerCategoryRaw: label,
      displayCategoryLabel: label, category: {name: label, groupCode: null, groupName: null}};
    const response = {...parsed.detail, detail: {...parsed.detail.detail, place}};
    const base = projectNaverDirectInformation(parsed, Date.parse('2026-10-17T00:00:00Z'))!;
    const text = (text: string, stale = false) => ({text, stale, sources: ['example.org']});
    const information: NaverDirectInformationView = {...base, status: 'PARTIAL',
      description: text('<b>소개</b> https://example.org', true), keywords: [text('조용한 곳')],
      fields: [
        {label: '운영시간', values: [text('매일 09:00–19:00'), text('화요일 휴무 · 마지막 주문 17:00')], partial: true, empty: null, alternatives: []},
        {label: '메뉴', values: [text('브런치 플레이트'), text('포카치아'), text('연어 치아바타', true)], partial: false, empty: null, alternatives: [text('메뉴 변경 중')]},
        {label: '가격', values: [text('플레이트 14,000원')], partial: false, empty: null, alternatives: []},
        {label: '주차', values: [text('도보 5분 공영주차장 이용')], partial: false, empty: null, alternatives: [text('전용 주차장 없음')]},
      ]};
    const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: parsed.detail.detail.card.id, principalEpoch: 7});
    const state = completeSavedPlaceCardDetail(started.state, {fence: started.state.activeRequest!.fence,
      result: {kind: 'DETAIL_RESPONSE', response}, completedAtEpochMs: Date.parse('2026-10-17T00:00:00Z'),
      presentation: {placeProfile: 'NAVER_V1', reduceMotion: true}}).state;
    const details = {...projectNativeDetailPresentation(response), naverDirect: information};
    return {state, details, information};
  }
  function openMenu(tree: unknown) {
    elements(tree, n => n.props.accessibilityLabel === '메뉴 정보 펼치기')[0]!.props.onPress({currentTarget: {kind: 'menu-trigger'}});
  }
  it('omits menu and price rows and their controls for an OTHER place with populated facts', () => {
    const {state, details, information} = fixture('OTHER');
    const tree = render(state, {details});
    const text = renderedText(tree);
    expect(text).toContain('운영시간');
    expect(text).toContain('주차');
    expect(text).toContain(information.description!.text);
    expect(text).not.toContain('브런치 플레이트');
    expect(text).not.toContain('14,000원');
    expect(elements(tree, n => /^(메뉴|가격) 정보 펼치기$/.test(n.props.accessibilityLabel ?? ''))).toHaveLength(0);
  });
  it('groups all four practical fields under one collecting message and replaces both flowing skeletons when facts arrive', () => {
    const {state, details, information} = fixture();
    const tree = render(state, {informationLoading: true, reduceMotion: false, details: {...details, naverDirect: null}});
    expect(renderedText(tree).match(/정보 수집하는 중/g)).toHaveLength(1);
    expect(renderedText(tree)).toContain('방문 전에 확인해요');
    expect(renderedText(tree)).toContain('웹에서 찾은 정보');
    const practical = elements(tree, n => n.props.testID === 'practical-information-skeleton')[0]!;
    const web = elements(tree, n => n.props.testID === 'web-information-skeleton')[0]!;
    expect(elements(practical, n => n.type === 'mock-skeleton-block')).toHaveLength(4);
    expect(elements(web, n => n.type === 'mock-skeleton-block')).toHaveLength(3);
    for (const loading of [practical, web]) expect(loading.props).toMatchObject({accessibilityRole: 'progressbar', accessibilityState: {busy: true}});
    expect(useSkeletonMotion).toHaveBeenCalledWith(false);
    expect(renderedText(tree)).not.toContain('확인된 정보 없음');
    expect(elements(tree, n => n.props.accessibilityLabel === '메뉴 정보 펼치기')).toHaveLength(0);
    const completed = render(state, {informationLoading: false, details});
    expect(elements(completed, n => String(n.props.testID ?? '').endsWith('information-skeleton'))).toHaveLength(0);
    expect(renderedText(completed)).toContain(information.description!.text);
    expect(renderedText(completed)).toContain('브런치 플레이트');
  });

  it('keeps both loading regions for a map-only card and honors reduced motion', () => {
    const response = mapOnlyDetailTestFixture();
    const tree = render(stateFromResponse(response), {details: {...projectNativeDetailPresentation(response), naverDirect: null}, informationLoading: true, reduceMotion: true});
    expect(elements(tree, n => String(n.props.testID ?? '').endsWith('information-skeleton'))).toHaveLength(2);
    expect(useSkeletonMotion).toHaveBeenCalledWith(true);
  });

  it('replaces both pending regions with explicit empty copy when collection finishes without information', () => {
    const response = mapOnlyDetailTestFixture();
    const state = stateFromResponse(response);
    const details = {...projectNativeDetailPresentation(response), naverDirect: null};
    const pending = render(state, {details, informationLoading: true, informationEmpty: false});
    expect(elements(pending, n => String(n.props.testID ?? '').endsWith('information-skeleton'))).toHaveLength(2);
    const completed = render(state, {details, informationLoading: false, informationEmpty: true});
    expect(elements(completed, n => n.props.children === '정보 없음')).toHaveLength(2);
    expect(renderedText(completed)).toContain('방문 전에 확인해요');
    expect(renderedText(completed)).toContain('웹에서 찾은 정보');
    expect(elements(completed, n => String(n.props.testID ?? '').endsWith('information-skeleton'))).toHaveLength(0);
    expect(renderedText(completed)).not.toContain('정보 수집하는 중');
  });

  it.each(['practical', 'web'] as const)('shows empty copy only for the missing %s section in a completed partial result', missing => {
    const {state, details, information} = fixture();
    const partial = missing === 'practical'
      ? {...information, fields: information.fields.map(field => ({...field, values: [], alternatives: [], empty: '확인된 정보 없음'}))}
      : {...information, description: null, keywords: []};
    const tree = render(state, {details: {...details, naverDirect: partial}, informationLoading: false});
    expect(elements(tree, n => n.props.children === '정보 없음')).toHaveLength(1);
    expect(renderedText(tree)).toContain(missing === 'practical' ? information.description!.text : '브런치 플레이트');
    expect(elements(tree, n => String(n.props.testID ?? '').endsWith('information-skeleton'))).toHaveLength(0);
  });

  it('keeps summaries on one line and preserves complete Naver rows containing commas and semicolons', () => {
    const {state, details, information} = fixture();
    const menus = '수제쿠키, 라떼(따뜻한, 차가운); 티라미수';
    const prices = '수제쿠키 10,000원, 라떼 8,000원; 티라미수 7,000원';
    const updated = {...details, naverDirect: {...information, fields: information.fields.map(field =>
      field.label === '메뉴' || field.label === '가격' ? {...field, values: [{text: field.label === '메뉴' ? menus : prices, stale: false, sources: []}], alternatives: []} : field)}};
    let tree = render(state, {details: updated});
    for (const value of [menus, prices]) expect(elements(tree, n => n.props.children === value)[0]!.props.numberOfLines).toBe(1);
    openMenu(tree); tree = render(state, {details: updated});
    let modal = elements(tree, n => n.type === 'mock-modal')[0]!;
    expect(elements(modal, n => n.props.accessibilityLabel === menus)).toHaveLength(1);
    expect(elements(modal, n => n.props.accessibilityLabel === '수제쿠키')).toHaveLength(0);
    modal.props.onRequestClose(); tree = render(state, {details: updated});
    elements(tree, n => n.props.accessibilityLabel === '가격 정보 펼치기')[0]!.props.onPress({currentTarget: {}});
    tree = render(state, {details: updated}); modal = elements(tree, n => n.type === 'mock-modal')[0]!;
    expect(elements(modal, n => n.props.accessibilityLabel === prices)).toHaveLength(1);
    expect(elements(modal, n => n.props.accessibilityLabel === '라떼 8,000원')).toHaveLength(0);
    expect(modal.props.accessibilityViewIsModal).toBe(true);
    native.focus.mockClear(); modal.props.onRequestClose(); tree = render(state, {details: updated});
    expect(elements(tree, n => n.type === 'mock-modal')).toHaveLength(0);
    native.modalDismiss?.();
    expect(native.focus).toHaveBeenCalledWith(97);
  });
  it('discards the price overlay when its principal changes', () => {
    const {state, details} = fixture();
    elements(render(state, {details}), n => n.props.accessibilityLabel === '가격 정보 펼치기')[0]!.props.onPress({currentTarget: {}});
    expect(elements(render(state, {details}), n => n.type === 'mock-modal')).toHaveLength(1);
    expect(elements(render({...state, principalEpoch: state.principalEpoch + 1}, {details}), n => n.type === 'mock-modal')).toHaveLength(0);
    expect(elements(render(state, {details}), n => n.type === 'mock-modal')).toHaveLength(0);
  });
  it('uses the original four icon rows while preserving full values, warnings, description and source disclosure', () => {
    const {state, details, information} = fixture();
    const tree = render(state, {details});
    const section = elements(tree, n => n.props.testID === 'naver-direct-information')[0]!;
    const text = renderedText(section);
    expect(elements(section, n => n.type === 'mock-icon').map(n => n.props.name)).toEqual(['clock', 'chevron', 'menu', 'chevron', 'price', 'chevron', 'parking', 'chevron']);
    for (const field of information.fields) {
      for (const value of field.values) expect(text).toContain(value.text);
      for (const alternative of field.alternatives) expect(text).toContain(`미해결 후보: ${alternative.text}`);
    }
    expect(text).toContain('일부만 확인됐어요');
    expect(text).toContain('오래된 정보일 수 있어요');
    expect(text).toContain('출처마다 정보가 달라요');
    expect(elements(section, n => n.props.children === '도보 5분 공영주차장 이용')[0]!.props.numberOfLines).toBe(1);
    expect(elements(section, n => n.props.children === '브런치 플레이트 · 포카치아 · 연어 치아바타')[0]!.props.numberOfLines).toBe(1);
    expect(renderedText(tree)).toContain('웹에서 찾은 정보');
    expect(elements(tree, n => n.props.children === information.description!.text && n.props.dataDetectorType === 'none')).toHaveLength(1);
    expect(renderedText(tree)).toContain('#조용한 곳');
    expect(renderedText(tree)).toContain('정보 출처');
    expect(elements(tree, n => n.props.accessibilityRole === 'link' && n.props.children === information.description!.text)).toHaveLength(0);
  });
  it.each([['운영시간','영업시간 전체 보기'],['메뉴','메뉴 정보 펼치기'],['가격','가격 정보 펼치기'],['주차','주차 정보 펼치기']])('uses the %s summary collapsed and expands every original condition', (label, trigger) => {
    const {state,details,information}=fixture();const next={...details,naverDirect:{...information,snapshotKey:'snapshot-A',keywords:Array.from({length:16},(_,i)=>({text:'특징'+i,stale:false,sources:[]})),fields:information.fields.map(f=>({...f,values:f.label==='가격'?['메뉴0 - 6,000원','메뉴1 - 시가','메뉴2 - 변동','메뉴3 - L 7.5','추가 옵션 별도'].map(text=>({text,stale:false,sources:[]})):f.values,summary:{text:f.label+' 전체 요약',stale:false,sources:[]}}))}};
    let tree=render(state,{details:next});expect(renderedText(tree)).toContain(label+' 전체 요약');expect(renderedText(tree)).toContain('#특징2');expect(renderedText(tree)).not.toContain('#특징15');
    elements(tree,n=>n.props.accessibilityLabel===trigger)[0]!.props.onPress({currentTarget:{}});tree=render(state,{details:next});const modal=elements(tree,n=>n.type==='mock-modal')[0]!;
    for(const value of next.naverDirect.fields.find(f=>f.label===label)!.values)expect(renderedText(modal)).toContain(value.text);
    expect(next.naverDirect.keywords).toHaveLength(16);
    expect(elements(render(state,{details:{...next,naverDirect:{...next.naverDirect,snapshotKey:'snapshot-B'}}}),n=>n.type==='mock-modal')).toHaveLength(0);
  });
  it('opens the original modal locally, retains every menu line and warning, blocks page removal and restores focus', () => {
    const {state, details} = fixture();
    const onToggle = vi.fn();
    const setPolicy = vi.fn((_policy: unknown) => () => undefined);
    const props = {details, onToggle, navigation: {requestBack: vi.fn(), setPolicy}};
    openMenu(render(state, props));
    let tree = render(state, props);
    const modal = elements(tree, n => n.type === 'mock-modal')[0]!;
    for (const line of ['브런치 플레이트', '포카치아', '연어 치아바타', '오래된 정보일 수 있어요', '미해결 후보: 메뉴 변경 중']) expect(renderedText(modal)).toContain(line);
    expect(renderedText(modal)).not.toContain('가격');
    expect(modal.props.accessibilityViewIsModal).toBe(true);
    expect(setPolicy).toHaveBeenLastCalledWith(expect.objectContaining({disabled: true}));
    expect(elements(tree, n => n.props.pointerEvents === 'none' && n.props.importantForAccessibility === 'no-hide-descendants')).toHaveLength(1);
    native.focus.mockClear();
    modal.props.onRequestClose();
    tree = render(state, props);
    expect(elements(tree, n => n.type === 'mock-modal')).toHaveLength(0);
    expect(setPolicy).toHaveBeenLastCalledWith(expect.objectContaining({disabled: false}));
    native.modalDismiss?.();
    expect(native.focus).toHaveBeenCalledWith(97);
    expect(onToggle).not.toHaveBeenCalled();
  });
  it('displays unstructured hours verbatim without inventing seven weekday rows', () => {
    const {state, details} = fixture();
    let tree = render(state, {details});
    elements(tree, n => n.props.accessibilityLabel === '영업시간 전체 보기')[0]!.props.onPress({currentTarget: {}});
    tree = render(state, {details});
    const modal = elements(tree, n => n.type === 'mock-modal')[0]!;
    expect(renderedText(modal)).toContain('매일 09:00–19:00');
    expect(renderedText(modal)).toContain('화요일 휴무 · 마지막 주문 17:00');
    expect(renderedText(modal)).toContain('일부만 확인됐어요');
    expect(renderedText(modal)).not.toContain('요일|');
  });
  it.each(['card', 'principal', 'generation', 'contract', 'failed', 'absent', 'removed-field', 'auth', 'body'] as const)(
    'closes and discards a local sheet when its display context changes: %s', change => {
      const {state, details, information} = fixture();
      openMenu(render(state, {details}));
      expect(elements(render(state, {details}), n => n.type === 'mock-modal')).toHaveLength(1);
      let nextState = state;
      let nextDetails = details;
      if (change === 'card') nextState = {...state, canonicalCardId: 'other-card'};
      if (change === 'principal') nextState = {...state, principalEpoch: state.principalEpoch + 1};
      if (change === 'generation') nextState = {...state, detailGeneration: state.detailGeneration + 1};
      if (change === 'contract') nextDetails = {...details, contractKey: 'other-supported-contract'};
      if (change === 'failed') nextDetails = {...details, naverDirect: {...information, status: 'FAILED'}};
      if (change === 'absent') nextDetails = {...details, naverDirect: null as any};
      if (change === 'removed-field') nextDetails = {...details, naverDirect: {...information, fields: information.fields.filter(f => f.label !== '메뉴')}};
      if (change === 'auth') nextState = {...state, auth: {copy: {title: '로그인 필요'}} as any};
      if (change === 'body') nextState = {...state, presentation: null};
      expect(elements(render(nextState, {details: nextDetails}), n => n.type === 'mock-modal')).toHaveLength(0);
      expect(elements(render(state, {details}), n => n.type === 'mock-modal')).toHaveLength(0);
    },
  );
  it.each(['FAILED', 'PENDING', 'PROCESSING', 'RETRY_WAIT'] as const)('shows the current %s state without legacy facts or disclosures', status => {
    const {state, details} = fixture();
    const information = projectNaverDirectInformation(naverParsed(status), Date.parse('2026-10-17T00:00:00Z'))!;
    const tree = render(state, {details: {...details, naverDirect: information}});
    expect(renderedText(tree)).toContain(status === 'FAILED' ? information.message! : '정보 수집하는 중');
    expect(renderedText(tree)).not.toContain('브런치 플레이트');
    expect(elements(tree, n => n.props.children === '정보 없음')).toHaveLength(0);
    expect(elements(tree, n => n.props.accessibilityLabel === '영업시간 전체 보기' || n.props.accessibilityLabel === '메뉴 정보 펼치기')).toHaveLength(0);
    expect(elements(tree, n => n.props.accessibilityLabel === '웹에서 찾은 정보')).toHaveLength(0);
    expect(elements(tree, n => n.props.testID === 'practical-information-skeleton' || n.props.testID === 'web-information-skeleton')).toHaveLength(status === 'FAILED' ? 0 : 2);
  });
  it('keeps empty and not-applicable values and alternatives visible without creating dead disclosures', () => {
    const {state, details, information} = fixture();
    const tree = render(state, {details: {...details, naverDirect: {...information, description: null, keywords: [], fields: information.fields.map(f => ({...f, values: [], empty: f.label === '주차' ? '해당 없음' : '확인된 정보 없음'}))}}});
    const text = renderedText(tree);
    expect(text).toContain('해당 없음');
    expect(text).toContain('확인된 정보 없음');
    expect(text).toContain('미해결 후보: 메뉴 변경 중');
    expect(elements(tree, n => n.props.children === '정보 없음')).toHaveLength(1);
    expect(elements(tree, n => n.props.accessibilityLabel === '웹에서 찾은 정보' || n.props.accessibilityLabel === '메뉴 정보 펼치기')).toHaveLength(0);
  });
});

describe('saved place detail in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const shown = (tree: unknown) => shownStrings(tree, { textHosts: ['mock-text'] });
  const detail = (response: Parameters<typeof stateFromResponse>[0]) =>
    render(stateFromResponse(response), { details: projectNativeDetailPresentation(response as never) });

  it.each(['maximumKakao', 'maximumCaption'] as const)(
    'shows the %s detail without Korean outside the saved content',
    (name) => {
      const response = createSavedPlaceCardDetailR26Fixtures()[name].response;
      installEnglishMode([englishCopy]);
      const strings = shown(detail(response));

      expect(untranslated(strings, hangulValues(response))).toEqual([]);
      expect(strings).toEqual(
        expect.arrayContaining(['Place details', 'Check before you visit', 'Opening hours', 'View original', 'Directions']),
      );
    },
  );

  it('keeps a place name and address that look like UI copy exactly as written', () => {
    const base = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    // `설정 닫기`는 공통 패턴(`{0} 닫기`)에 맞고 `저장됨`은 공통 사전에 있는 문구다.
    const response = {
      ...base,
      place: { ...base.place, name: '설정 닫기', address: { ...base.place.address, road: '저장됨' } },
    };
    const korean = shown(detail(response));
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = shown(detail(response));

    for (const content of ['설정 닫기', '저장됨']) {
      expect(countOf(korean, content)).toBeGreaterThan(0);
      expect(countOf(english, content)).toBe(countOf(korean, content));
    }
    expect(english).not.toEqual(expect.arrayContaining(['Close 설정', 'Saved']));
  });

  // 서버가 문장으로 준 값이 Shared가 만드는 값과 글자가 같은 경우다.
  const LOOKALIKES = { MENU: '휴무', PRICE: '5,000원', PARKING: '주차 불가', BUSINESS_HOURS: '24시간' } as const;
  const MADE_ENGLISH = ['Closed', '₩5,000', 'No parking', 'Open 24 hours'];

  it('keeps map-first fact sentences that equal a value Shared makes exactly as written', () => {
    const base = mapFirstDetailTestFixture();
    const response = { ...base, mapFirstEnrichment: { ...base.mapFirstEnrichment,
      facts: base.mapFirstEnrichment.facts.map((fact) => ({ ...fact, value: LOOKALIKES[fact.field] })) } };
    const korean = shown(detail(response as never));
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = shown(detail(response as never));

    for (const content of Object.values(LOOKALIKES)) {
      expect(countOf(korean, content)).toBeGreaterThan(0);
      expect(countOf(english, content)).toBe(countOf(korean, content));
    }
    expect(english).not.toEqual(expect.arrayContaining(MADE_ENGLISH));
  });

  it('keeps Naver direct sentences that equal a value Shared makes, in the rows and in the sheet', () => {
    const parsed = naverParsed();
    const base = projectNaverDirectInformation(parsed, Date.parse('2026-10-17T00:00:00Z'))!;
    const text = (value: string) => ({ text: value, stale: false, sources: ['example.org'] });
    const information: NaverDirectInformationView = { ...base, status: 'READY', fields: [
      { label: '운영시간', values: [text(LOOKALIKES.BUSINESS_HOURS)], partial: false, empty: null, alternatives: [] },
      { label: '메뉴', values: [text(LOOKALIKES.MENU)], partial: false, empty: null, alternatives: [] },
      { label: '가격', values: [text(LOOKALIKES.PRICE)], partial: false, empty: null, alternatives: [] },
      { label: '주차', values: [text(LOOKALIKES.PARKING)], partial: true, empty: null, alternatives: [text(LOOKALIKES.PARKING)] },
    ] };
    // 메뉴와 가격 칸은 음식점에서만 보인다.
    const place = { ...parsed.detail.detail.place, libraryCategory: 'FOOD' as const, providerCategoryRaw: '음식점',
      displayCategoryLabel: '음식점', category: { name: '음식점', groupCode: null, groupName: null } };
    const response = { ...parsed.detail, detail: { ...parsed.detail.detail, place } };
    const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), { cardId: response.detail.card.id, principalEpoch: 7 });
    const state = completeSavedPlaceCardDetail(started.state, { fence: started.state.activeRequest!.fence,
      result: { kind: 'DETAIL_RESPONSE', response }, completedAtEpochMs: Date.parse('2026-10-17T00:00:00Z'),
      presentation: { placeProfile: 'NAVER_V1', reduceMotion: true } }).state;
    const details = { ...projectNativeDetailPresentation(response), naverDirect: information };
    /** 정보 칸과, 주차 시트를 연 뒤의 화면에 표시되는 문자열. */
    const rowsAndParkingSheet = () => {
      const rows = render(state, { details });
      const strings = shown(rows);
      elements(rows, (node) => node.props.accessibilityLabel === translateText('주차 정보 펼치기'))[0]!.props.onPress({ currentTarget: {} });
      return [...strings, ...shown(render(state, { details }))];
    };
    const korean = rowsAndParkingSheet();
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = rowsAndParkingSheet();

    for (const content of Object.values(LOOKALIKES)) {
      expect(countOf(korean, content)).toBeGreaterThan(0);
      expect(countOf(english, content)).toBe(countOf(korean, content));
    }
    expect(english).toEqual(expect.arrayContaining(['Only partly confirmed · Sources disagree', 'Unresolved candidate: 주차 불가']));
    expect(english).not.toEqual(expect.arrayContaining(MADE_ENGLISH));
  });

  it('translates the price, parking and weekday hours Shared makes from numbers and states', () => {
    const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const korean = shown(detail(response));
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = shown(detail(response));

    expect(korean.some((value) => /^주차 (가능|불가)$/.test(value))).toBe(true);
    expect(english.some((value) => value === 'Parking available' || value === 'No parking')).toBe(true);
    expect(english.some((value) => /^₩[0-9,]+/.test(value))).toBe(true);
  });

  it('labels the favorite, copy and footer controls in English', () => {
    installEnglishMode([englishCopy]);
    const labels = elements(detail(createSavedPlaceCardDetailR26Fixtures().maximumKakao.response), (node) =>
      typeof node.props.accessibilityLabel === 'string',
    ).map((node) => node.props.accessibilityLabel);

    expect(labels).toEqual(expect.arrayContaining(['Back', 'Add to favorites', 'Copy address', 'View original', 'Directions']));
  });
});
