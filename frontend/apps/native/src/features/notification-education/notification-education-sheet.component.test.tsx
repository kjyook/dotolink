import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { EducationSnapshot } from './education-controller';

const environment = vi.hoisted(() => ({
  width: 390,
  height: 844,
  fontScale: 1,
  bottom: 34,
  top: 47,
  focus: vi.fn(),
  measurement: null as null | { width: number; fontScale: number; height: number },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: any) => [
    environment.measurement ?? initial,
    (update: any) => {
      environment.measurement =
        typeof update === 'function' ? update(environment.measurement ?? initial) : update;
    },
  ],
  useRef: (value: unknown) => ({ current: value === null ? 42 : value }),
  useEffect: (effect: () => void) => effect(),
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: environment.focus },
  Image: 'image',
  Modal: 'modal',
  Platform: { OS: 'ios' },
  Pressable: 'pressable',
  ScrollView: 'scroll',
  View: 'view',
  findNodeHandle: (value: number) => value,
  StyleSheet: {
    create: (value: unknown) => value,
    absoluteFill: { position: 'absolute', top: 0, left: 0, bottom: 0, right: 0 },
  },
  useWindowDimensions: () => environment,
}));
vi.mock('./education-video', () => ({ EducationVideo: 'education-video' }));
vi.mock('./education-modal', () => ({ EducationModal: 'modal' }));
vi.mock('react-native-svg', () => ({
  default: 'svg',
  Defs: 'defs',
  LinearGradient: 'gradient',
  Rect: 'rect',
  Stop: 'stop',
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({
    left: 0,
    right: 0,
    top: environment.top,
    bottom: environment.bottom,
  }),
}));
vi.mock('../../components/ui/text', () => ({ Text: 'text' }));
vi.mock('../../components/ui', async () => ({
  Text: 'text',
  PillAction: (await import('../../components/ui/pill-action')).PillAction,
}));
import { NotificationEducationSheet } from './notification-education-sheet';

interface Element {
  type: unknown;
  props: Record<string, any>;
}
function all(node: any): Element[] {
  if (Array.isArray(node)) return node.flatMap(all);
  if (!node || typeof node !== 'object' || !('props' in node)) return [];
  if (typeof node.type === 'function') return all(node.type(node.props));
  return [node, ...all(node.props.children)];
}
const style = (value: any): Record<string, any> =>
  typeof value === 'function'
    ? style(value({ pressed: false }))
    : Object.assign({}, ...(Array.isArray(value) ? value.filter(Boolean) : [value]));
function render(patch: Partial<EducationSnapshot> = {}, measure = true, androidShareGuide = false) {
  const props = {
    snapshot: {
      presentation: 1,
      visible: true,
      example: 'processing',
      step: 'notification',
      sharePhase: 'idle',
      shareError: false,
      permission: 'not-determined',
      registration: 'not-determined',
      busy: false,
      actionError: false,
      ...patch,
    } as EducationSnapshot,
    androidShareGuide,
    shareSheetHeight: 470,
    onSharePreviewReady: vi.fn(),
    onShare: vi.fn(),
    onDismiss: vi.fn(),
    onModalDismissed: vi.fn(),
    onEnable: vi.fn(),
    onOpenSettings: vi.fn(),
    onRetryPermission: vi.fn(),
  };
  let nodes = all(NotificationEducationSheet(props));
  const measurement = nodes.find((n) => n.props.testID === 'notification-education-measurement');
  if (measure && measurement) {
    measurement.props.children.props.onLayout({
      nativeEvent: { layout: { height: 540 * environment.fontScale } },
    });
    nodes = all(NotificationEducationSheet(props));
  }
  return { props, nodes };
}
describe('production notification education sheet', () => {
  beforeEach(() => {
    environment.focus.mockClear();
    environment.measurement = null;
  });
  it.each([320, 390])('shows the Android guide with reachable dismissal at %ddp', (width) => {
    Object.assign(environment, { width, fontScale: 2 });
    const { props, nodes } = render({ step: 'share' }, false, true);
    const preview = nodes.find((node) => node.props.testID === 'android-share-pin-preview')!;
    const copy = all(preview).filter((node) => node.type === 'text').map((node) => node.props.children);
    expect(copy.join(' ')).toContain('연필 아이콘');
    expect(copy.join(' ')).toContain('도토링크를 선택하고 ‘완료’');
    expect(copy.join(' ')).toContain('도토링크를 길게 눌러');
    expect(copy.join(' ')).toContain('고정 메뉴가 없으면');
    expect(all(preview).find((node) => node.type === 'education-video')?.props.kind).toBe('galaxyShare');
    expect(nodes.find((node) => node.type === 'scroll')?.props.scrollEnabled).toBe(true);
    for (const label of ['설정하기', '닫기']) {
      const button = nodes.find((node) => node.props.accessibilityLabel === label)!;
      expect(style(button.props.style).minHeight).toBeGreaterThanOrEqual(44);
      button.props.onPress();
    }
    const backdrop = nodes.find((node) => node.props.accessibilityLabel === '공유 설정 안내 건너뛰기');
    expect(backdrop?.props).toMatchObject({
      accessible: false,
      importantForAccessibility: 'no-hide-descendants',
    });
    nodes.find((node) => node.type === 'modal')?.props.onRequestClose();
    expect(props.onDismiss).toHaveBeenCalledTimes(2);
    expect(props.onShare).toHaveBeenCalledOnce();
  });

  it.each([
    [320, 1],
    [320, 2],
    [390, 1],
    [390, 2],
  ])(
    'renders scrollable content and reachable actions at %ddp / font scale %d',
    (width, fontScale) => {
      Object.assign(environment, { width, fontScale });
      const { nodes } = render();
      const sheet = nodes.find((n) => n.props.accessibilityViewIsModal)!;
      expect(style(sheet.props.style).maxHeight).toBe(844 - 47 - 12);
      expect(style(sheet.props.style).width).toBe('100%');
      const scroll = nodes.find((n) => n.type === 'scroll')!;
      expect(style(scroll.props.contentContainerStyle).paddingBottom).toBe(34);
      for (const label of ['알림 켜기', '닫기']) {
        const button = nodes.find((n) => n.props.accessibilityLabel === label)!;
        expect(style(button.props.style).minHeight).toBeGreaterThanOrEqual(44);
        expect(style(button.props.style).height).toBeUndefined();
        expect(style(button.props.style).minWidth).toBeGreaterThanOrEqual(44);
        const text = all(button).find((n) => n.type === 'text')!;
        expect(text.props.allowFontScaling).not.toBe(false);
      }
      const preview = nodes.find((n) => n.props.testID === 'notification-education-preview')!;
      expect(style(preview.props.style)).toMatchObject({
        width: '100%',
        minHeight: 210,
        overflow: 'hidden',
      });
      const video = nodes.find((n) => n.type === 'education-video')!;
      expect(video.props).toMatchObject({ kind: 'notification', active: true });
    },
  );
  it.each(['share', 'notification'] as const)(
    'preserves the brown %s CTA through NativeWind',
    (step) => {
      const { nodes } = render({ step });
      const button = nodes.find(
        (n) => n.props.accessibilityLabel === (step === 'share' ? '설정하기' : '알림 켜기'),
      )!;
      expect(button.props.cssInterop).toBe(false);
      expect(style(button.props.style)).toMatchObject({
        backgroundColor: '#6B4632',
        minHeight: step === 'share' ? 56 : 52,
      });
    },
  );
  it('shows the share guide first, with the approved CTA and a contained video', () => {
    const { props, nodes } = render({ step: 'share' });
    expect(nodes.some((n) => n.props.children === '더 빠르게 저장해보세요')).toBe(true);
    nodes.find((n) => n.props.accessibilityLabel === '설정하기')!.props.onPress();
    expect(props.onShare).toHaveBeenCalledOnce();
    expect(props.onEnable).not.toHaveBeenCalled();
    expect(nodes.find((n) => n.type === 'education-video')!.props.kind).toBe('share');
  });
  it('keeps the same video above the reserved system sheet area with no white side background', () => {
    const before = render({ step: 'share' });
    const compact = render({ step: 'share', sharePhase: 'preparing' });
    expect(compact.nodes.find((n) => n.type === 'modal')!.props.visible).toBe(true);
    const video = compact.nodes.find((n) => n.type === 'education-video')!;
    expect(video.props).toMatchObject({ kind: 'share', active: true });
    const preview = compact.nodes.find((n) => n.props.testID === 'share-education-preview')!;
    const previewStyle = style(preview.props.style);
    expect(previewStyle.height + environment.top + 12).toBeLessThan(844 - 470 - environment.bottom);
    expect(previewStyle.backgroundColor).toBe('#F7F3EC');
    expect(
      style(before.nodes.find((n) => n.props.testID === 'share-education-preview')!.props.style)
        .backgroundColor,
    ).toBe('#F7F3EC');
    preview.props.onLayout();
    expect(compact.props.onSharePreviewReady).toHaveBeenCalledOnce();
  });
  it('pauses media but retains the presentation when an activity temporarily backgrounds the app', () => {
    const { nodes } = render({ step: 'share', sharePhase: 'presenting', visible: false });
    expect(nodes.find((n) => n.type === 'modal')!.props.visible).toBe(true);
    expect(nodes.find((n) => n.type === 'education-video')!.props.active).toBe(false);
  });
  it('premeasures notification content instead of opening a fixed-height blank panel', () => {
    Object.assign(environment, { width: 390, fontScale: 1 });
    const before = render({}, false);
    expect(before.nodes.find((n) => n.type === 'modal')!.props.visible).toBe(false);
    const measurement = before.nodes.find(
      (n) => n.props.testID === 'notification-education-measurement',
    )!;
    expect(measurement.props.pointerEvents).toBe('none');
    measurement.props.children.props.onLayout({ nativeEvent: { layout: { height: 518 } } });
    const after = render({}, false);
    expect(after.nodes.find((n) => n.type === 'modal')!.props).toMatchObject({
      visible: true,
      sheetHeight: 518,
    });
    expect(after.nodes.filter((n) => n.type === 'education-video')).toHaveLength(1);
  });
  it('does not focus a guide after it is hidden', () => {
    const { nodes } = render({ visible: false });
    nodes.find((n) => n.type === 'modal')!.props.onShow();
    expect(environment.focus).not.toHaveBeenCalled();
  });
  it('announces an example and connects modal entry, Back, accessibility escape and focus return ports', () => {
    const { props, nodes } = render({ example: 'completed' });
    expect(
      nodes.some((n) => n.props.accessibilityLabel?.includes('실제 알림이 아닌 미리보기 예시')),
    ).toBe(true);
    const modal = nodes.find((n) => n.type === 'modal')!;
    expect(modal.props).toMatchObject({ stage: 'notification', visible: true });
    modal.props.onShow();
    expect(environment.focus).toHaveBeenCalledWith(42);
    modal.props.onRequestClose();
    nodes.find((n) => n.props.accessibilityViewIsModal)!.props.onAccessibilityEscape();
    expect(props.onDismiss).toHaveBeenCalledTimes(2);
    modal.props.onDismiss();
    expect(props.onModalDismissed).toHaveBeenCalledTimes(1);
    expect(props.onEnable).not.toHaveBeenCalled();
    expect(
      nodes.find((n) => n.props.testID === 'notification-education-preview')!.props.pointerEvents,
    ).toBe('none');
  });
  it.each([
    [{ permission: 'checking' }, '알림 설정 확인 중', true],
    [{ registration: 'registering' }, '알림 설정 확인 중', true],
    [{ registration: 'unavailable' }, '알림을 사용할 수 없어요', true],
    [{ registration: 'error' }, '다시 시도', false],
    [{ permission: 'authorized', registration: 'error' }, '알림 연결 다시 시도', false],
    [{ permission: 'provisional', registration: 'error' }, '알림 연결 다시 시도', false],
    [{ permission: 'error' }, '권한 상태 다시 확인', false],
    [{ permission: 'denied' }, '기기 설정 열기', false],
    [{ permission: 'authorized', registration: 'enabled' }, '알림 켜기', false],
    [{ permission: 'provisional' }, '알림 켜기', false],
  ] as const)(
    'projects %j without claiming success for busy/error/unavailable',
    (patch, label, disabled) => {
      const { props, nodes } = render(patch);
      const button = nodes.find((n) => n.props.accessibilityLabel === label)!;
      expect(button.props.disabled).toBe(disabled);
      if (!disabled) button.props.onPress();
      const success = nodes.some((n) => n.props.children === '알림이 켜졌어요.');
      expect(success).toBe(false);
      if (label === '기기 설정 열기') expect(props.onOpenSettings).toHaveBeenCalledTimes(1);
      if (label === '알림 켜기') expect(props.onEnable).toHaveBeenCalledTimes(1);
      if (label === '권한 상태 다시 확인') expect(props.onRetryPermission).toHaveBeenCalledTimes(1);
      if (label === '알림 연결 다시 시도') {
        expect(props.onEnable).toHaveBeenCalledOnce();
        expect(props.onOpenSettings).not.toHaveBeenCalled();
        expect(
          nodes.some(
            (n) =>
              n.props.children === '기기 알림 권한은 허용됐어요. 알림 연결을 완료하지 못했어요.',
          ),
        ).toBe(true);
      }
    },
  );
});
