import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailR26Fixtures,
  createSavedPlaceCardDetailClientState,
  selectSavedPlaceCardDetailConfirmationSchedule,
  tickSavedPlaceCardDetailConfirmation,
  startSavedPlaceCardDetail,
  toggleSavedPlaceCardDetail,
} from '@pinpop/shared/saved-place-card-detail-client';
import { parseSavedPlaceCardDetailV2Response } from '@pinpop/shared/saved-place-card-query';
import { frames, hooks, elements, renderedText } from '../map/native-sheet-test-support';
import fixture from './map-sheet-review-detail.json';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../map/native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useCallback: (value: unknown, deps: unknown[]) => hooks.useMemo(() => value, deps),
    useEffect: hooks.useEffect.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
  };
});
const native = vi.hoisted(() => ({ back: [] as (() => boolean)[], copy: vi.fn(), focus: vi.fn() }));
vi.mock('react-native', () => ({
  View: 'view',
  Text: 'text',
  Image: 'image',
  Pressable: 'button',
  ScrollView: 'scroll',
  ActivityIndicator: 'activity',
  StyleSheet: { create: (value: unknown) => value },
  findNodeHandle: (value: unknown) => value,
  AccessibilityInfo: { setAccessibilityFocus: native.focus },
  Clipboard: { setString: native.copy },
  BackHandler: {
    addEventListener: (_: string, listener: () => boolean) => {
      native.back.push(listener);
      return {
        remove: () => {
          native.back = native.back.filter((value) => value !== listener);
        },
      };
    },
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('./place-sheet-icon', () => ({ PlaceSheetIcon: 'icon' }));
vi.mock('./saved-place-card-detail-icons', () => ({ SavedPlaceCardDetailIcon: 'icon' }));
import {NaverDirectInformation} from './naver-direct-information';
import type {NaverDirectInformationView} from './naver-direct-presentation';
import { DetailConfirmationValue } from './saved-place-card-detail-confirmation-value';
import { SavedPlaceCardDetailSheetScreen } from './saved-place-card-detail-sheet-screen';
import { copyNativeSavedPlaceAddress } from './native-detail-clipboard';
import {
  projectNativeDetailPresentation,
  type NativeDetailPresentation,
} from './native-detail-presentation';
import type { FavoritePresentation, VisitPresentation } from './saved-place-card-detail-actions';
import { mapFirstDetailTestFixture, descriptionFlowDetailTestFixture } from './map-first-detail-test-fixture';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';

function setup({
  auxiliaryActionsEnabled = true,
  loading = false,
  details: detailsOverride,
  response: responseOverride,
  naturalDescription,
  locationVisit = false,
}: {
  auxiliaryActionsEnabled?: boolean;
  loading?: boolean;
  details?: NativeDetailPresentation | null;
  response?: ReturnType<typeof parseSavedPlaceCardDetailV2Response>;
  naturalDescription?: string | null;
  locationVisit?: boolean;
} = {}) {
  const response = responseOverride ?? parseSavedPlaceCardDetailV2Response(fixture);
  let details =
    detailsOverride === undefined ? projectNativeDetailPresentation(response) : detailsOverride;
  const start = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
    cardId: response.card.id,
    principalEpoch: 7,
  });
  let state = loading
    ? start.state
    : completeSavedPlaceCardDetail(start.state, {
        fence: start.state.activeRequest!.fence,
        result: { kind: 'DETAIL_RESPONSE', response },
        completedAtEpochMs: 0,
        presentation: { reduceMotion: true },
      }).state;
  let favorite: FavoritePresentation = { phase: 'ready', value: false, revision: 2 };
  if (naturalDescription !== undefined && state.presentation) state = { ...state, presentation: {
    ...state.presentation, naturalDescription,
    webInformation: { ...state.presentation.webInformation, kind: 'ABSENT', units: [], body: null, title: null },
  } };
  let visit: VisitPresentation = { phase: 'ready', value: 0 };
  let visible = true;
  const collapse = vi.fn();
  const overlay = vi.fn();
  const external = vi.fn();
  const directions = vi.fn();
  const placeholder = vi.fn();
  const onFavorite = vi.fn();
  const visitRetry = vi.fn();
  const onRecordVisit = vi.fn();
  const scroll = vi.fn();
  const toggle = vi.fn((target: Parameters<typeof toggleSavedPlaceCardDetail>[1]) => {
    state = toggleSavedPlaceCardDetail(state, target).state;
  });
  const render = () =>
    hooks.render(() =>
      SavedPlaceCardDetailSheetScreen({
        state,
        details,
        auxiliaryActionsEnabled,
        reduceMotion: true,
        sheet: {
          visible,
          categoryLabel: '카페',
          onCollapse: collapse,
          onOverlayChange: overlay,
          onScrollOffset: scroll,
        },
        favorite,
        visit,
        visitRecord: { phase: 'idle', message: null, locationVisit },
        onRecordVisit,
        onFavorite,
        onVisitRetry: visitRetry,
        onCopyAddress: copyNativeSavedPlaceAddress,
        onRetry: vi.fn(),
        onAuthAction: vi.fn(),
        onToggle: toggle,
        onExternal: external,
        onDirections: directions,
        onPlaceholder: placeholder,
        onBack: vi.fn(),
      }),
    );
  return {
    render,
    tick: (at: number) => {
      state = tickSavedPlaceCardDetailConfirmation(state, selectSavedPlaceCardDetailConfirmationSchedule(state)!, at).state;
      return render();
    },
    collapse,
    overlay,
    external,
    directions,
    placeholder,
    onFavorite,
    visitRetry,
    onRecordVisit,
    scroll,
    toggle,
    get details() {
      return details;
    },
    get state() {
      return state;
    },
    hide: () => {
      visible = false;
      return render();
    },
    show: () => {
      visible = true;
      return render();
    },
    update: (nextFavorite: FavoritePresentation, nextVisit: VisitPresentation) => {
      favorite = nextFavorite;
      visit = nextVisit;
      return render();
    },
    dropCitations: () => {
      const body = state.presentation!;
      state = {
        ...state,
        presentation: {
          ...body,
          webInformation: { ...body.webInformation, units: [] },
        },
      };
      details = details === null ? null : { ...details, citations: [], summaryTopics: [] };
      return render();
    },
    fail: () => {
      state = { ...state, phase: 'DETAIL_GET_FAILED' };
      return render();
    },
  };
}
const button = (tree: unknown, label: string) =>
  elements(tree, (node) => node.type === 'button' && node.props.accessibilityLabel === label)[0]!;
beforeEach(() => {
  hooks.reset();
  frames.pending.clear();
  vi.stubGlobal('requestAnimationFrame', frames.request.bind(frames));
  vi.stubGlobal('cancelAnimationFrame', frames.cancel.bind(frames));
  native.back = [];
  vi.clearAllMocks();
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
});
describe('Native embedded detail presentation', () => {
  it('connects the description success and optional-failure wire to the production map sheet', () => {
    for (const failed of [false, true]) {
      hooks.reset();
      const subject = setup({ response: descriptionFlowDetailTestFixture(failed) });
      const tree = subject.render();
      expect(subject.state.presentation!.phase).toBe('READY');
      expect(subject.state.presentation!.naturalDescription).toBe(failed ? null : '혼자 편하게 방문하기 좋은 카페예요.');
      expect(elements(tree, n => n.props.accessibilityLabel === '장소 설명')).toHaveLength(failed ? 0 : 1);
      expect(subject.state.presentation!.infoGrid.find(cell => cell.id === 'PARKING')?.value).toContain('주차');
      expect(renderedText(tree)).not.toContain('웹에서 찾은 정보');
    }
  });

  it('shows one non-linked natural paragraph or no paragraph while retaining the grid and warnings', () => {
    const text = '<b>조용한 곳</b> **혼밥** https://example.org';
    for (const naturalDescription of [text, null]) {
      hooks.reset();
      const subject = setup({ response: mapFirstDetailTestFixture(), naturalDescription });
      const tree = subject.render();
      expect(elements(tree, n => n.props.accessibilityLabel === '장소 설명')).toHaveLength(naturalDescription === null ? 0 : 1);
      expect(elements(tree, n => n.props.children === text && n.props.dataDetectorType === 'none')).toHaveLength(naturalDescription === null ? 0 : 1);
      const parking = elements(tree, n => n.type === DetailConfirmationValue && n.props.cell.id === 'PARKING')[0]!;
      expect(renderedText(DetailConfirmationValue(parking.props as Parameters<typeof DetailConfirmationValue>[0]))).toContain('자체 주차장 없음');
      expect(renderedText(tree)).toContain('미해결 후보');
      expect(renderedText(tree)).not.toContain('웹에서 찾은 정보');
      expect(elements(tree, n => n.props.href === 'https://example.org')).toHaveLength(0);
    }
  });

  it('does not turn map-first objective facts into a feature summary when SIGNATURE is absent', () => {
    const response = mapFirstDetailTestFixture();
    const subject = setup({response: {...response, placeEnrichment: {...response.placeEnrichment!,
      summaryItems: response.placeEnrichment!.summaryItems.filter(item=>item.topic !== 'SIGNATURE')}}});
    const tree = subject.render();
    const text = renderedText(tree).replaceAll('|', '');
    expect(text).not.toContain('웹에서 찾은 정보');
    expect(text).toContain('미해결 후보: 주차 불가');
    expect(subject.state.presentation!.infoGrid.find(cell=>cell.id==='PARKING')?.value).toBe('자체 주차장 없음·인근 유료주차장 이용 가능');
  });
  it.each(['MENU', 'PARKING', 'PRICE'] as const)('keeps one independent PARTIAL status without a %s-only extra section', (topic) => {
    const response = parseSavedPlaceCardDetailV2Response(fixture);
    const subject = setup({response: {...response, placeEnrichment: {...response.placeEnrichment!,
      status: 'PARTIAL', summaryItems: response.placeEnrichment!.summaryItems.filter(item=>item.topic === topic)}}});
    const text = renderedText(subject.render()).replaceAll('|', '');
    expect(text.split(subject.state.presentation!.statusMessage!.body)).toHaveLength(2);
    expect(text).not.toContain('웹에서 찾은 정보');
    expect(text).not.toContain('웹에서 추가로 표시할 장소 특징이 없어요.');
  });
  it('shows READY map values and unresolved alternatives without hiding the warning', () => {
    const fixture = setup({ response: mapFirstDetailTestFixture() });
    const text = renderedText(fixture.render()).replaceAll('|', '');
    expect(fixture.state.phase).toBe('READY');
    const tree = fixture.render();
    const parking = elements(tree, (node) => node.type === DetailConfirmationValue && node.props.cell.id === 'PARKING')[0]!;
    expect(renderedText(DetailConfirmationValue(parking.props as Parameters<typeof DetailConfirmationValue>[0]))).toContain('자체 주차장 없음·인근 유료주차장 이용 가능');
    expect(text).toContain('미해결 후보: 주차 불가'); expect(text).toContain('미해결 후보: 인근 유료주차 가능');
    expect(text).toContain('방문 전에 확인'); expect(text).toContain('조용한 분위기');
  });
  it('reserves the final hero space while detail loads so sheet expansion cannot jump', () => {
    const tree = setup({ loading: true }).render();
    const placeholder = elements(
      tree,
      (node) => node.props.testID === 'map-place-detail-hero-placeholder',
    )[0]!;
    expect(placeholder.props.style.height).toBe(266);
    expect(renderedText(tree)).toContain('카드 정보를 불러오고 있어요');
  });
  it('cancels stale title and overlay focus after target replacement, hiding or unmount', () => {
    const subject = setup();
    let tree = subject.render();
    frames.tick();
    button(tree, '영업시간 전체 보기').props.onPress();
    tree = subject.render();
    frames.flush();
    expect(native.focus).toHaveBeenCalledTimes(1);
    expect(native.focus).toHaveBeenLastCalledWith(button(tree, '운영시간 닫기').props.ref.current);
    button(tree, '운영시간 닫기').props.onPress();
    subject.render();
    frames.tick();
    subject.hide();
    frames.flush();
    expect(native.focus).toHaveBeenCalledTimes(1);
    hooks.reset();
    native.focus.mockClear();
    setup().render();
    hooks.reset();
    frames.flush();
    expect(native.focus).not.toHaveBeenCalled();
  });
  it('renders the Figma hierarchy and keeps favorite/visit errors independent from loaded detail', () => {
    const subject = setup();
    let tree = subject.render();
    const text = renderedText(tree).replaceAll('|', '');
    for (const value of [
      '핀팝 카페',
      '방문 전에 확인해요',
      '게시글 속 이곳',
      '웹에서 찾은 정보',
      '내 방문 0회',
      '원본 보기',
      '길찾기',
    ])
      expect(text).toContain(value);
    tree = subject.update({ phase: 'unknown', value: false }, { phase: 'failed' });
    expect(renderedText(tree).replaceAll('|', '')).toContain('내 방문 미확인');
    expect(renderedText(tree)).toContain('핀팝 카페');
    button(tree, '찜 변경 결과 다시 확인').props.onPress();
    expect(subject.onFavorite).toHaveBeenCalledOnce();
    elements(
      tree,
      (node) => node.type === 'button' && renderedText(node).includes('방문 횟수 다시 불러오기'),
    )[0]!.props.onPress();
    expect(subject.visitRetry).toHaveBeenCalledOnce();
    tree = subject.update(
      { phase: 'ready', value: true, revision: 3 },
      { phase: 'ready', value: 12 },
    );
    expect(renderedText(tree).replaceAll('|', '')).toContain('내 방문 12회');
    expect(button(tree, '찜 해제').props.accessibilityState.selected).toBe(true);
  });
  it('disables favorite and visit recovery actions while auxiliary auth is refreshing', () => {
    const subject = setup({ auxiliaryActionsEnabled: false });
    const tree = subject.update({ phase: 'ready', value: false, revision: 2 }, { phase: 'failed' });
    const favorite = button(tree, '찜하기');
    const visit = elements(
      tree,
      (node) => node.type === 'button' && renderedText(node).includes('방문 횟수 다시 불러오기'),
    )[0]!;

    expect(favorite.props.disabled).toBe(true);
    expect(favorite.props.accessibilityState.disabled).toBe(true);
    expect(visit.props.disabled).toBe(true);
    expect(visit.props.accessibilityState.disabled).toBe(true);
  });
  it('keeps the accessible web heading without ordinary inline or source actions', () => {
    const tree = setup().render();
    const heading = elements(
      tree,
      (node) => node.props.accessibilityLabel === '웹에서 찾은 정보',
    )[0]!;
    expect(heading.props.accessible).toBe(true);
    expect(heading.props.accessibilityRole).toBe('header');
    expect(
      elements(
        heading,
        (node) =>
          node.props.accessibilityRole === 'link' || node.props.accessibilityRole === 'button',
      ),
    ).toHaveLength(0);
    expect(
      elements(
        tree,
        (node) =>
          node.props.accessibilityRole === 'link' &&
          String(node.props.accessibilityLabel).endsWith('출처 원본 열기'),
      ).length,
    ).toBe(0);
    expect(button(tree, '출처 목록 보기')).toBeUndefined();
  });
  it('announces an asynchronous embedded detail failure as an assertive alert', () => {
    const tree = setup().fail();
    const alert = elements(tree, (node) => node.props.accessibilityRole === 'alert')[0]!;
    expect(alert.type).toBe('scroll');
    expect(alert.props.accessibilityLiveRegion).toBe('assertive');
    expect(alert.props.showsVerticalScrollIndicator).toBe(false);
    expect(alert.props.contentContainerStyle).toEqual(
      expect.arrayContaining([expect.objectContaining({ paddingBottom: 34 })]),
    );
    expect(renderedText(alert)).toContain('카드 정보를 불러오지 못했어요');
  });
  it('handles Android Back in hours disclosure → collapse order and removes its listener while hidden', () => {
    const subject = setup();
    let tree = subject.render();
    frames.flush();
    native.focus.mockClear();
    button(tree, '영업시간 전체 보기').props.onPress();
    tree = subject.render();
    expect(subject.state.presentation!.expandedDetail).toBe('BUSINESS_HOURS');
    const fieldSheet = elements(
      tree,
      (node) => node.props.accessibilityLabel === '운영시간 상세',
    )[0]!;
    expect(fieldSheet.props.accessibilityViewIsModal).toBe(true);
    expect(
      elements(
        tree,
        (node) =>
          node.props.pointerEvents === 'none' &&
          node.props.importantForAccessibility === 'no-hide-descendants',
      ).length,
    ).toBeGreaterThanOrEqual(3);
    frames.flush();
    expect(native.focus).toHaveBeenCalledTimes(1);
    expect(native.focus).toHaveBeenLastCalledWith(button(tree, '운영시간 닫기').props.ref.current);
    expect(subject.overlay).toHaveBeenLastCalledWith(true);
    expect(
      elements(
        tree,
        (node) => node.type === 'scroll' && node.props.showsVerticalScrollIndicator === false,
      ).length,
    ).toBeGreaterThanOrEqual(2);
    expect(native.back.at(-1)!()).toBe(true);
    tree = subject.render();
    expect(subject.state.presentation!.expandedDetail).toBeNull();
    expect(subject.collapse).not.toHaveBeenCalled();
    expect(native.back.at(-1)!()).toBe(true);
    expect(subject.collapse).toHaveBeenCalledOnce();
    subject.hide();
    expect(native.back).toHaveLength(0);
  });
  it('clears transient disclosures when the outer sheet hides detail before re-expansion', () => {
    const subject = setup();
    let tree = subject.render();
    button(tree, '영업시간 전체 보기').props.onPress();
    tree = subject.render();
    expect(subject.state.presentation!.expandedDetail).toBe('BUSINESS_HOURS');
    expect(button(tree, '운영시간 닫기')).toBeDefined();
    expect(subject.overlay).toHaveBeenLastCalledWith(true);

    tree = subject.hide();
    tree = subject.render();
    expect(subject.state.presentation!.expandedDetail).toBeNull();
    expect(button(tree, '운영시간 닫기')).toBeUndefined();
    expect(subject.overlay).toHaveBeenLastCalledWith(false);

    tree = subject.show();
    expect(subject.state.presentation!.expandedDetail).toBeNull();
    expect(button(tree, '운영시간 닫기')).toBeUndefined();
    expect(subject.overlay).toHaveBeenLastCalledWith(false);
  });
  it('keeps citation replacement free of hidden overlays and focus jumps', () => {
    const subject = setup();
    let tree = subject.render();
    expect(button(tree, '출처 목록 보기')).toBeUndefined();
    frames.flush();
    native.focus.mockClear();

    tree = subject.dropCitations();
    expect(button(tree, '출처 목록 보기')).toBeUndefined();
    expect(button(tree, '출처 목록 닫기')).toBeUndefined();
    expect(subject.overlay).toHaveBeenLastCalledWith(false);
    frames.flush();
    expect(native.focus).not.toHaveBeenCalled();
  });
  it('uses exact persisted address and public external actions; share/more stay notice-only and copy timers are cleaned', () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const subject = setup();
    let tree = subject.render();
    button(tree, '주소 복사').props.onPress();
    tree = subject.render();
    expect(native.copy).toHaveBeenCalledWith(subject.details!.addressCopyValue);
    expect(renderedText(tree)).toContain('주소를 복사했어요');
    button(tree, '공유').props.onPress();
    button(tree, '더보기').props.onPress();
    expect(subject.placeholder.mock.calls).toEqual([['SHARE'], ['MORE']]);
    expect(subject.external).not.toHaveBeenCalled();
    button(tree, subject.state.presentation!.representativeSourceAction.label).props.onPress();
    button(tree, subject.state.presentation!.directionsAction.label).props.onPress();
    expect(subject.external.mock.calls).toEqual([
      [subject.state.presentation!.representativeSourceAction],
    ]);
    expect(subject.directions).toHaveBeenCalledOnce();
    expect(vi.getTimerCount()).toBe(1);
    hooks.reset();
    expect(vi.getTimerCount()).toBe(0);
    expect(native.back).toHaveLength(0);
  });
  it('projects SIGNATURE-only copy while keeping source associations off screen', () => {
    const subject = setup();
    let tree = subject.render();
    const body = subject.state.presentation!;
    const text = renderedText(tree).replaceAll('|', '');
    body.webInformation.units.forEach((unit, index) => {
      if (subject.details!.summaryTopics[index] === 'SIGNATURE') expect(text).toContain(unit.text);
      else expect(text).not.toContain(unit.text);
    });
    const sourceUrls = [
      ...new Map(
        body.webInformation.units
          .flatMap((unit) => unit.citations)
          .map((citation) => [citation.url, citation.url]),
      ).values(),
    ];
    expect(sourceUrls.length).toBeGreaterThan(0);
    expect(text).not.toContain('개 보기');
    expect(button(tree, '출처 목록 보기')).toBeUndefined();
    for (const url of sourceUrls) expect(text).not.toContain(url);
    for (const citation of subject.details!.citations) {
      expect(text).not.toContain(citation.url);
    }
  });
  it('does not expose copy for a display-only address fallback and reports adapter failure honestly', () => {
    const base = setup();
    const addressless = setup({
      details: { ...base.details!, addressCopyValue: null },
    });
    expect(button(addressless.render(), '주소 복사')).toBeUndefined();
    expect(native.copy).not.toHaveBeenCalled();

    native.copy.mockImplementationOnce(() => {
      throw new Error('clipboard unavailable');
    });
    let tree = base.render();
    button(tree, '주소 복사').props.onPress();
    tree = base.render();
    expect(renderedText(tree)).toContain('주소를 복사하지 못했어요');
  });
  it('reports body scroll, preserves a safe-area footer and exposes 44-point controls with wrapping text', () => {
    const subject = setup();
    const tree = subject.render();
    const bodyScroll = elements(
      tree,
      (node) => node.props.testID === 'map-place-detail-scroll',
    )[0]!;
    expect(bodyScroll.props.showsVerticalScrollIndicator).toBe(false);
    bodyScroll.props.onScroll({
      nativeEvent: { contentOffset: { y: 80 } },
    });
    expect(subject.scroll).toHaveBeenCalledWith(80);
    const footer = elements(
      tree,
      (node) =>
        Array.isArray(node.props.style) &&
        node.props.style.some((style: any) => style?.paddingBottom === 34),
    );
    expect(footer).toHaveLength(1);
    expect(button(tree, '찜하기').props.style[0].minHeight).toBe(44);
    expect(
      elements(tree, (node) => node.type === 'activity').every(
        (node) => node.props.animating === false,
      ),
    ).toBe(true);
  });
});


it('keeps sheet focus and open disclosure while its unknown cells update silently', () => {
  const raw = JSON.parse(JSON.stringify(fixture));
  raw.sourceContexts[0].businessHours = [
    { text: '평일 10:00 - 20:00', provenance: 'CAPTION_MENTION' },
    { text: '토요일 11:00 - 18:00', provenance: 'CAPTION_MENTION' },
  ];
  raw.placeEnrichment = {
    status: 'PREPARING', researchedAt: null, facts: [], citations: [],
    summaryItems: [], keywords: [], businessHours: { status: 'NOT_READY' },
  };
  const setupResult = setup({ response: parseSavedPlaceCardDetailV2Response(raw) });
  setupResult.render();
  setupResult.toggle('BUSINESS_HOURS');
  setupResult.render();
  frames.flush();
  native.focus.mockClear();
  const tree = setupResult.tick(1_000);
  expect(setupResult.state.presentation?.expandedDetail).toBe('BUSINESS_HOURS');
  const values = elements(tree, node => node.type === DetailConfirmationValue)
    .map(node => DetailConfirmationValue(node.props as Parameters<typeof DetailConfirmationValue>[0]));
  const indicators = elements(values, node => node.props.accessibilityLabel === '확인중');
  expect(indicators).toHaveLength(3);
  expect(indicators.every(node => node.props.accessibilityLiveRegion === 'none')).toBe(true);
  expect(indicators.map(node => renderedText(node).replaceAll('|', '')))
    .toEqual(Array(3).fill('확인중..'));
  expect(renderedText(values)).toContain('평일');
  expect(native.focus).not.toHaveBeenCalled();
});

it.each([false, true])('keeps visit recording out of map detail with locationVisit=%s', (locationVisit) => {
  const subject = setup({ locationVisit });
  const tree = subject.render();
  expect(elements(tree, node => node.props.testID === 'visit-stamp-action')).toHaveLength(0);
  expect(elements(tree, node => node.props.onRecord === subject.onRecordVisit || node.props.onPress === subject.onRecordVisit)).toHaveLength(0);
  expect(renderedText(tree)).not.toContain('방문 완료 기록하기');
});

it.each(['EXACT_PLACE', 'SEARCH', 'COORDINATE', 'PERSONAL'] as const)('opens the existing Naver action from the primary map button for %s in map detail', async mode => {
 const fixtures = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
 const response = mode === 'PERSONAL' ? fixtures.personalDetailFixture() : fixtures.neutralDetailFixture(mode);
 const start = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.detail.card.id, principalEpoch: 7});
 const state = completeSavedPlaceCardDetail(start.state, {fence: start.state.activeRequest!.fence, result: (await import('@pinpop/shared/saved-place-card-detail-client')).admitClientDetailIdentity(response, response.detail.card.id), completedAtEpochMs: 1000, presentation: {placeProfile: 'NAVER_V1'}}).state;
 const onExternal = vi.fn(), onDirections = vi.fn(), tree = hooks.render(() => SavedPlaceCardDetailSheetScreen({state, details: null, reduceMotion: true, auxiliaryActionsEnabled: true,
  sheet: {visible: true, categoryLabel: '기타', onCollapse: vi.fn(), onOverlayChange: vi.fn(), onScrollOffset: vi.fn()},
  favorite: {phase: 'ready', value: false, revision: 1}, visit: {phase: 'ready', value: 0}, onFavorite: vi.fn(), onVisitRetry: vi.fn(), onCopyAddress: () => true,
  onRetry: vi.fn(), onAuthAction: vi.fn(), onToggle: vi.fn(), onExternal, onDirections, onPlaceholder: vi.fn(), onBack: vi.fn()}));
 const links = elements(tree, n => n.props.accessibilityRole === 'link' && n.props.accessibilityLabel === '네이버 지도 보기');
 expect(renderedText(tree)).not.toContain('길찾기');
 expect(links).toHaveLength(1); const action = state.presentation!.providerMapAction ?? state.presentation!.directionsAction;
 expect(links[0]!.props.disabled).toBe(false); expect(renderedText(tree)).toContain('네이버 지도 보기');
 links[0]!.props.onPress(); expect(onExternal).toHaveBeenCalledExactlyOnceWith(action);
 expect(onDirections).not.toHaveBeenCalled();
});


it('keeps the source disclosure last in sheet scroll content and removes it while hidden', () => {
  const subject = setup({response: createSavedPlaceCardDetailR26Fixtures().maximumKakao.response}); const tree = subject.render();
  const isSection = (node: {type: unknown}) => typeof node.type === 'function' && node.type.name === 'PlaceInformationSources';
  const section = elements(tree, isSection)[0]!;
  expect(section).toBeDefined(); expect(section.props.sources.length).toBeGreaterThan(0);
  const scroll = elements(tree, node => node.props.testID === 'map-place-detail-scroll')[0]!;
  const children = (Array.isArray(scroll.props.children) ? scroll.props.children : [scroll.props.children]).flat(Infinity).filter(Boolean);
  expect(children.at(-1)).toBe(section);
  expect(elements(subject.hide(), isSection)).toHaveLength(0);
  expect(elements(subject.show(), isSection)).toHaveLength(1);
  // Real keyed React state reset is covered by the shared component and actual browser test.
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
 const tree = hooks.render(() => SavedPlaceCardDetailSheetScreen({state, details, reduceMotion: true, auxiliaryActionsEnabled: true,
  sheet: {visible: true, categoryLabel: '카페', onCollapse: vi.fn(), onOverlayChange: vi.fn(), onScrollOffset: vi.fn()},
  favorite: {phase: 'ready', value: false, revision: 1}, visit: {phase: 'ready', value: 0}, onFavorite: vi.fn(), onVisitRetry: vi.fn(), onCopyAddress: () => true,
  onRetry: vi.fn(), onAuthAction: vi.fn(), onToggle: vi.fn(), onExternal: vi.fn(), onDirections: vi.fn(), onPlaceholder: vi.fn(), onBack: vi.fn()}));
 const text = renderedText(tree).replaceAll('|', '');
 expect(text).toContain('방문 전에 확인해요');
 expect(text).toContain(response.detail.place.roadAddress ?? response.detail.place.lotAddress!);
 expect(text.includes('게시글 속 이곳')).toBe(mode !== 'map');
 expect(text.includes('이 게시글에서 확인된 장소별 설명이 없어요.')).toBe(mode === 'empty');
 if (mode === 'summary') expect(text).toContain(response.sourceInformation!.summary);
 expect(text).toContain(state.presentation!.representativeSourceAction.label);
 expect(text).toContain('네이버 지도 보기');
});


describe('map detail same-snapshot review summaries',()=>{
 const information:NaverDirectInformationView={snapshotKey:'first',status:'READY',message:null,collectedAt:null,informationSources:[],description:null,keywords:Array.from({length:16},(_,i)=>({text:'특징'+i,stale:false,sources:[]})),fields:['메뉴','가격','주차','운영시간'].map(label=>({label,summary:{text:label+' 전체 요약',stale:false,sources:[]},values:[{text:label+' 상세 조건 A',stale:false,sources:[]},{text:label+' 불가 조건 B',stale:true,sources:[]},...(label==='가격'?['메뉴2 - 변동','메뉴3 - L 7.5','추가 옵션 별도'].map(text=>({text,stale:false,sources:[]})):[])],empty:null,partial:false,alternatives:[]}))};
 const projection=(tree:unknown)=>{const node=elements(tree,n=>n.type===NaverDirectInformation)[0]!;return NaverDirectInformation(node.props as Parameters<typeof NaverDirectInformation>[0]);};
 it('omits menu and price fields and their sources for a non-food map place', () => {
  const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
  const place = {...response.place, category: {name: '관광명소', groupCode: 'AT4', groupName: '관광명소'}};
  const nonFood = {...response, place};
  const details = {...projectNativeDetailPresentation(nonFood), naverDirect: {...information,
    informationSources: [{id: 'https://example.org', label: '웹 자료', domain: 'example.org', items: ['메뉴', '가격', '주차'], checkedOn: null}]}};
  const tree = setup({response: nonFood, details}).render();
  const view = projection(tree);
  expect(renderedText(view)).toContain('주차 전체 요약');
  expect(renderedText(view)).toContain('운영시간 전체 요약');
  expect(renderedText(view)).not.toContain('메뉴 전체 요약');
  expect(renderedText(view)).not.toContain('가격 전체 요약');
  expect(elements(view, n => /^(메뉴|가격) 펼치기$/.test(n.props.accessibilityLabel ?? ''))).toHaveLength(0);
  expect(elements(tree, n => n.type === NaverDirectInformation)[0]!.props.value.informationSources[0].items).toEqual(['주차']);
 });
 it.each(['메뉴','가격','주차','운영시간'])('expands %s locally, back closes it before collapsing and hidden sheet clears it',label=>{
  const base=setup();const subject=setup({details:{...base.details!,naverDirect:information}});hooks.reset();
  let view=projection(subject.render());expect(renderedText(view)).toContain(label+' 전체 요약');expect(renderedText(view)).not.toContain('특징15');
  const open=elements(view,n=>n.props.accessibilityLabel===label+' 펼치기')[0]!;expect(elements(open,n=>n.props.numberOfLines===1)).toHaveLength(1);open.props.onPress();
  view=projection(subject.render());const detailed=elements(view,n=>typeof n.type==='function' && (n.props.value?.text as string|undefined)?.startsWith(label) === true)[0]!;
  expect(detailed.props.value.text).toBe(label+' 상세 조건 A');for(const detail of information.fields.find(f=>f.label===label)!.values)expect(elements(view,n=>n.props.value?.text===detail.text).length).toBeGreaterThan(0);expect(native.back.at(-1)!()).toBe(true);view=projection(subject.render());expect(subject.collapse).not.toHaveBeenCalled();expect(elements(view,n=>n.props.accessibilityLabel===label+' 펼치기')).toHaveLength(1);
  elements(view,n=>n.props.accessibilityLabel===label+' 펼치기')[0]!.props.onPress();subject.render();subject.hide();view=projection(subject.show());expect(elements(view,n=>n.props.accessibilityLabel===label+' 펼치기')).toHaveLength(1);expect(information.keywords).toHaveLength(16);
 });
});
vi.mock('../../components/ui/dp-icon', () => ({DpIcon: 'dp-icon'}));

describe('map detail sheet values in English mode', () => {
  beforeEach(() => hooks.reset());
  afterEach(() => restoreKoreanMode());
  /** 정보 칸마다 화면에 그리는 값. */
  const cellValues = (response?: NonNullable<Parameters<typeof setup>[0]>['response']) => {
    const tree = setup(response === undefined ? {} : { response }).render();
    return Object.fromEntries(elements(tree, (node) => node.type === DetailConfirmationValue).map((node) => [
      node.props.cell.id,
      renderedText(DetailConfirmationValue(node.props as Parameters<typeof DetailConfirmationValue>[0])),
    ]));
  };

  it('keeps map-first fact sentences that equal a value Shared makes exactly as written', () => {
    const base = mapFirstDetailTestFixture();
    const lookalikes = { MENU: '휴무', PRICE: '5,000원', PARKING: '주차 불가', BUSINESS_HOURS: '24시간' } as const;
    const response = { ...base, mapFirstEnrichment: { ...base.mapFirstEnrichment,
      facts: base.mapFirstEnrichment.facts.map((fact) => ({ ...fact, value: lookalikes[fact.field] })) } };
    const korean = cellValues(response as never);
    hooks.reset();
    installEnglishMode([englishCopy]);

    expect(korean).toMatchObject({ REPRESENTATIVE_MENU: '휴무', PRICE_RANGE: '5,000원', PARKING: '주차 불가', BUSINESS_HOURS: '24시간' });
    expect(cellValues(response as never)).toEqual(korean);
  });

  it('translates the parking state Shared makes', () => {
    const korean = cellValues();
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = cellValues();

    expect(korean.PARKING).toMatch(/^주차 (가능|불가)$/);
    expect(english.PARKING).toBe(korean.PARKING === '주차 가능' ? 'Parking available' : 'No parking');
  });
});
