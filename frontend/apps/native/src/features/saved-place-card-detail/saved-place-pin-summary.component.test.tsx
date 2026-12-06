vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: ({ children }: any) => children }));
import { afterEach, expect, it, vi } from 'vitest';
import { elements, hooks, renderedText } from '../map/native-sheet-test-support';
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: hooks.useEffect.bind(hooks),
  useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks),
  useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  ScrollView: 'scroll',
  StyleSheet: { create: (value: unknown) => value },
  AccessibilityInfo: { announceForAccessibility: vi.fn() },
  Alert: { alert: vi.fn() },
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('../my-home', () => ({ getSquirrelPawSource: vi.fn() }));
vi.mock('../../components/layout/native-map-scrollables', () => ({
  NativeMapSheetScrollView: 'scroll',
  NativeMapSheetHorizontalScrollView: 'horizontal-gesture-scroll',
}));
import { PlaceImageGallery } from './place-image-gallery';
import { SavedPlacePinSummary, VisitStampAction, VisitStampNotice } from './visit-stamp';
import type { NativeLocationVisitSession } from './location-visit-controller';
afterEach(() => hooks.reset());
it('keeps an accessible compact expansion CTA separate from full detail and reports its measured minimum', () => {
  const expand = vi.fn(), detail = vi.fn();
  let expanded = false;
  const render = () => hooks.render(() => SavedPlacePinSummary({ cardId: 'android-place', name: '카페', category: '카페', address: '합성 주소',
    session: null, active: true, nativeSheet: true, nativeSheetExpanded: expanded, onExpand: expand, onDetail: detail, onClose: vi.fn() }));
  let tree = render();
  const footer = () => elements(tree, n => n.props.testID === 'map-summary-action-footer')[0]!;
  const compact = elements(footer(), n => n.props.accessibilityLabel === '상세 보기')[0]!;
  expect(compact.props.accessibilityState.expanded).toBe(false);
  expect(footer().props.accessibilityElementsHidden).toBe(false);
  compact.props.onPress(); expect(expand).toHaveBeenCalledOnce(); expect(detail).not.toHaveBeenCalled();
  elements(tree, n => n.props.testID === 'map-summary-identity')[0]!.props.onLayout({ nativeEvent: { layout: { height: 100 } } });
  footer().props.onLayout({ nativeEvent: { layout: { height: 90 } } }); tree = render();
  const slot = elements(tree, n => n.props.minimumContentHeight !== undefined)[0]!;
  expect(slot.props.minimumContentHeight).toBe(206);
  expanded = true; tree = render();
  expect(elements(tree, n => n.type === PlaceImageGallery)[0]!.props.ScrollComponent).toBe('horizontal-gesture-scroll');
  expect(renderedText(footer())).toContain('전체 상세 보기');
  expect(elements(footer(), n => n.props.accessibilityLabel === '상세 보기')).toHaveLength(0);
  elements(footer(), n => n.props.onPress === detail)[0]!.props.onPress(); expect(detail).toHaveBeenCalledOnce();
});
it('keeps the collapsed header, hides inactive demand and fixes actions beneath the expanded gallery', () => {
  const detail = vi.fn(),
    walking = vi.fn(),
    close = vi.fn();
  const activate = vi.fn(),
    record = vi.fn();
  const session = {
    forCard: () => ({
      subscribe: () => () => undefined,
      snapshot: () => ({ readPhase: 'ready', phase: 'idle', visitState: { visitCount: 4 } }),
      activate,
      record,
    }),
  } as unknown as NativeLocationVisitSession;
  let expanded = false;
  const render = () =>
    hooks.render(() =>
      SavedPlacePinSummary({
        cardId: 'place',
        name: '카페 에르브',
        category: '브런치카페',
        address: '중구 종로 88',
        nativeSheet: true,
        nativeSheetExpanded: expanded,
        keywords: ['브런치', '커피', '공간', '네번째'],
        session,
        active: true,
        onDetail: detail,
        onWalking: walking,
        onClose: close,
      }),
    );
  let tree = render();
  expect(renderedText(tree)).toContain('카페 에르브');
  expect(renderedText(tree)).toContain('중구 종로 88');
  expect(renderedText(tree)).toContain('공간');
  expect(renderedText(tree)).not.toContain('네번째');
  const body = (value: unknown) =>
    elements(value, (n) => n.props.testID === 'map-summary-expanded-body')[0]!;
  expect(body(tree).props.accessibilityElementsHidden).toBe(true);
  expect(body(tree).props.pointerEvents).toBe('none');
  expect(body(tree).props.style[1].opacity).toBe(0);
  expanded = true;
  tree = render();
  expect(elements(tree, (n) => n.type === 'scroll')).toHaveLength(1);
  expect(body(tree).props.accessibilityElementsHidden).toBe(false);
  expect(body(tree).props.style[1].opacity).toBe(1);
  expect(elements(tree, (n) => n.type === PlaceImageGallery)[0]!.props).toMatchObject({
    active: true,
    images: [],
    aspectRatio: 3 / 2,
  });
  expect(elements(tree, n => n.type === PlaceImageGallery)[0]!.props.ScrollComponent).toBeUndefined();
  expect(renderedText(tree)).not.toContain('내가 저장한 장소');
  const footer = elements(tree, (n) => n.props.testID === 'map-summary-action-footer')[0]!;
  expect(footer.props.style[0]).toMatchObject({
    zIndex: 2,
  });
  expect(
    elements(footer, (n) => n.type === VisitStampNotice)[0]!.props.withinSheet,
  ).toBeUndefined();
  expect(
    elements(elements(tree, (n) => n.type === 'scroll')[0], (n) => n.type === VisitStampAction),
  ).toHaveLength(0);
  expect(
    elements(tree, (n) => n.props.accessibilityLabel === '장소 요약 닫기')[0]!.props.style[1],
  ).toMatchObject({ width: 48, height: 48, backgroundColor: '#fff' });
  expect(elements(footer, (n) => n.type === VisitStampAction)).toHaveLength(0);
  const gallery = elements(tree, (n) => n.type === PlaceImageGallery)[0]!;
  const stamp = elements(gallery.props.overlay, (n) => n.type === VisitStampAction)[0]!;
  expect(stamp.props.onRecord).toBe(record);
  expect(stamp.props.enabled).toBe(true);
  elements(tree, (n) => renderedText(n) === '상세 보기' && n.type === 'button')[0]!.props.onPress();
  elements(
    tree,
    (n) => renderedText(n) === '도보 길찾기' && n.type === 'button',
  )[0]!.props.onPress();
  elements(tree, (n) => n.props.accessibilityLabel === '장소 요약 닫기')[0]!.props.onPress();
  expect(detail).toHaveBeenCalledOnce();
  expect(walking).toHaveBeenCalledOnce();
  expect(close).toHaveBeenCalledOnce();
  expect(record).not.toHaveBeenCalled();
  expect(activate).toHaveBeenCalledWith(true);
});
it('retains the non-native compact summary and its visible-height callback', () => {
  const height = vi.fn();
  const tree = hooks.render(() =>
    SavedPlacePinSummary({
      cardId: 'place',
      name: '카페',
      category: '카페',
      address: null,
      session: null,
      active: true,
      onDetail: vi.fn(),
      onClose: vi.fn(),
      onVisibleHeightChange: height,
    }),
  );
  elements(tree, (n) => n.props.testID === 'map-compact-place-summary')[0]!.props.onLayout({
    nativeEvent: { layout: { height: 207 } },
  });
  expect(height).toHaveBeenCalledExactlyOnceWith(207);
  expect(renderedText(tree)).toContain('상세 보기');
  expect(elements(tree, (n) => n.type === 'scroll')).toHaveLength(0);
});

it('pauses images during visit confirmation while retaining the original record requester', () => {
  const active = vi.fn(),
    record = vi.fn(),
    covered = vi.fn();
  let imageActive = false;
  const controller = {
    subscribe: () => () => undefined,
    snapshot: () => ({ readPhase: 'ready', phase: 'idle', visitState: { visitCount: 0 } }),
    activate: active,
    record,
  };
  const session = { forCard: () => controller } as unknown as NativeLocationVisitSession;
  const render = () =>
    hooks.render(() =>
      SavedPlacePinSummary({
        cardId: 'place',
        name: '장소',
        category: '카페',
        address: null,
        session,
        active: true,
        nativeSheet: true,
        onDetail() {},
        onClose() {},
        onPresentationCoveredChange: covered,
        renderImages: (props) => {
          imageActive = props.active;
          return null;
        },
      }),
    );
  let tree = render();
  const stamp = () => {
    const gallery = elements(tree, (n) => n.type === PlaceImageGallery)[0]!;
    return elements(gallery.props.overlay, (n) => n.type === VisitStampAction)[0]!;
  };
  stamp().props.onConfirmationChange(true);
  tree = render();
  expect(imageActive).toBe(false);
  expect(covered).toHaveBeenLastCalledWith(true);
  expect(stamp().props.enabled).toBe(true);
  expect(stamp().props.onRecord).toBe(record);
  stamp().props.onConfirmationChange(false);
  tree = render();
  expect(imageActive).toBe(true);
  expect(covered).toHaveBeenLastCalledWith(false);
  expect(active).toHaveBeenLastCalledWith(true);
});
