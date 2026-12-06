import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const env = vi.hoisted(() => ({
  reduced: false,
  font: [false, null] as [boolean, Error | null],
  back: [] as (() => boolean)[],
  timings: [] as { toValue: number; duration: number; started: boolean; stopped: boolean }[],
}));

vi.mock('react-native', () => {
  class Value {
    value: number;
    constructor(v: number) { this.value = v; }
    setValue(v: number) { this.value = v; }
    stopAnimation() {}
  }
  return {
    View: 'view',
    Pressable: 'button',
    Text: 'native-text',
    StyleSheet: { create: (value: unknown) => value },
    Easing: { bezier: (...args: number[]) => args },
    Animated: {
      View: 'animated-view',
      Value,
      timing: (_value: unknown, config: { toValue: number; duration: number }) => {
        const job = { ...config, started: false, stopped: false };
        env.timings.push(job);
        return { start: () => { job.started = true; }, stop: () => { job.stopped = true; } };
      },
    },
    BackHandler: {
      addEventListener: (_name: string, handler: () => boolean) => {
        env.back.push(handler);
        return { remove: () => env.back.splice(env.back.indexOf(handler), 1) };
      },
    },
  };
});
vi.mock('expo-font', () => ({ useFonts: () => env.font }));
vi.mock('./title-font', () => ({ VILLAGE_TITLE_FONT: 'PinPopJua', VILLAGE_TITLE_FONT_SOURCE: { PinPopJua: 1 } }));
vi.mock('../../../components/ui', () => ({ Text: 'text', useSquirrelReducedMotion: () => env.reduced }));

import { mountReact, type HostNode } from '../../app-launch/react-mount.test-support';
import { VillageBuildingSheet, type VillageBuildingSheetProps } from './building-sheet';
import { VILLAGE_BUILDING_SHEET_FIXTURES } from './building-sheet.fixture';
import { installEnglishMode, restoreKoreanMode } from '../../../app/english-mode.test-support';
import { englishCopy as boardEnglishCopy } from '../../community-board/copy.en';
import { COMMUNITY_BUILDING_SHEET } from '../../community-board/model/copy';

const mounts: ReturnType<typeof mountReact>[] = [];
beforeEach(() => {
  env.reduced = false;
  env.font = [false, null];
  env.back.length = 0;
  env.timings.length = 0;
});
afterEach(() => mounts.splice(0).forEach((m) => m.unmount()));

const style = (node: HostNode) =>
  Object.assign({}, ...[node.props.style].flat(3).filter(Boolean)) as Record<string, unknown>;
function setup(overrides: Partial<VillageBuildingSheetProps> = {}) {
  const view = mountReact();
  mounts.push(view);
  const onPress = vi.fn(), onClose = vi.fn();
  const props: VillageBuildingSheetProps = { visible: true, ...VILLAGE_BUILDING_SHEET_FIXTURES[0], onPress, onClose, ...overrides };
  view.render(<VillageBuildingSheet {...props} />);
  const find = (id: string) => view.all().find((n) => n.props.testID === id)!;
  const title = () => view.all().find((n) => n.props.accessibilityRole === 'header')!;
  return { view, onPress, onClose, find, title, rerender: (next: Partial<VillageBuildingSheetProps>) => view.render(<VillageBuildingSheet {...props} {...next} />) };
}

describe('VillageBuildingSheet', () => {
  it('renders the prototype layout, copy and 44pt buttons', () => {
    const { view, find } = setup();
    const sheet = style(find('village-building-sheet'));
    expect(sheet).toMatchObject({ left: 10, right: 10, bottom: 10, borderRadius: 22, paddingTop: 10, paddingHorizontal: 16, paddingBottom: 14, gap: 6, backgroundColor: '#FFFFFF' });
    const texts = view.all().filter((n) => n.type === '#text').map((n) => n.props.text);
    expect(texts).toEqual(['마을회관', '동네 게시판', '이웃들이 남긴 장소 후기와 질문을 모아봐요.', '게시판 들어가기', '닫기']);
    const grip = view.all().find((n) => style(n).width === 36)!;
    expect(style(grip)).toMatchObject({ height: 4, borderRadius: 2, backgroundColor: '#E6DCCD' });
    expect(style(find('village-building-sheet-cta'))).toMatchObject({ minHeight: 44, flex: 1, borderRadius: 14, backgroundColor: '#6B4632' });
    expect(style(find('village-building-sheet-close'))).toMatchObject({ minHeight: 44, borderWidth: 1, borderColor: '#E6DCCD', backgroundColor: '#F7F3EC' });
    expect(view.all().some((n) => 'height' in style(n) && n.type !== 'view')).toBe(false);
  });

  it('uses Jua for the title only after it loads and Kakao Bold otherwise', () => {
    const first = setup();
    expect(first.title().type).toBe('text');
    expect(style(first.title())).toMatchObject({ fontSize: 22, fontWeight: '700' });
    env.font = [true, null];
    const loaded = setup();
    expect(loaded.title().type).toBe('native-text');
    expect(style(loaded.title())).toMatchObject({ fontFamily: 'PinPopJua', fontSize: 22, lineHeight: 26.4 });
    env.font = [true, new Error('font')];
    expect(setup().title().type).toBe('text');
  });

  it('calls CTA and close once each and closes on Android Back only while visible', () => {
    const { view, find, onPress, onClose, rerender } = setup();
    view.flush(() => (find('village-building-sheet-cta').props.onPress as () => void)());
    view.flush(() => (find('village-building-sheet-close').props.onPress as () => void)());
    expect([onPress.mock.calls.length, onClose.mock.calls.length]).toEqual([1, 1]);
    expect(env.back).toHaveLength(1);
    expect(env.back[0]!()).toBe(true);
    expect(onClose).toHaveBeenCalledTimes(2);
    rerender({ visible: false });
    expect(env.back).toHaveLength(0);
  });

  it('slides in with the prototype curve, or appears at once under Reduce Motion', () => {
    setup();
    expect(env.timings.at(-1)).toMatchObject({ toValue: 0, duration: 380, started: true });
    env.timings.length = 0;
    env.reduced = true;
    setup();
    expect(env.timings).toHaveLength(0);
  });

  it('removes a hidden sheet from touch and accessibility', () => {
    const { find } = setup({ visible: false });
    expect(find('village-building-sheet').props).toMatchObject({
      pointerEvents: 'none',
      accessibilityElementsHidden: true,
      importantForAccessibility: 'no-hide-descendants',
    });
    expect(env.back).toHaveLength(0);
  });
});

describe('VillageBuildingSheet in English mode', () => {
  afterEach(() => restoreKoreanMode());

  it('shows the Jua title and reads the buttons in English', () => {
    env.font = [true, null];
    installEnglishMode([boardEnglishCopy]);
    const { view, find, title } = setup(COMMUNITY_BUILDING_SHEET);

    // 제목은 React Native `Text`를 직접 쓴다. 나머지 글자는 공통 `Text`가 번역한다.
    expect(view.all().filter((node) => node.type === '#text').map((node) => node.props.text)).toContain('Neighborhood board');
    expect(title().type).not.toBe('text');
    expect(find('village-building-sheet-cta').props.accessibilityLabel).toBe('Enter the board');
    expect(find('village-building-sheet-close').props.accessibilityLabel).toBe('Close');
  });

  it('keeps the Korean title and labels in Korean mode', () => {
    env.font = [true, null];
    const { view, find } = setup(COMMUNITY_BUILDING_SHEET);

    expect(view.all().filter((node) => node.type === '#text').map((node) => node.props.text)).toContain('동네 게시판');
    expect(find('village-building-sheet-cta').props.accessibilityLabel).toBe('게시판 들어가기');
    expect(find('village-building-sheet-close').props.accessibilityLabel).toBe('닫기');
  });
});
