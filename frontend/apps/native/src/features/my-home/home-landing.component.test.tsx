import { afterAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { createElement, type ComponentProps, type ReactNode } from 'react';

const viewport = vi.hoisted(() => ({ width: 390, height: 700, fontScale: 1, scale: 2 }));
const state = vi.hoisted(() => ({ index: 0, values: [] as any[] }));
vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useRef: (current: unknown) => ({ current }),
  useState: (initial: any) => {
    const i = state.index++;
    if (!(i in state.values)) state.values[i] = initial;
    return [
      state.values[i],
      (next: any) => {
        state.values[i] = typeof next === 'function' ? next(state.values[i]) : next;
      },
    ];
  },
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  View: 'View',
  StyleSheet: {
    create: (value: unknown) => value,
    absoluteFill: { position: 'absolute', inset: 0 },
  },
  useWindowDimensions: () => viewport,
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('../../components/ui/floating-icon-button', () => ({ FloatingIconButton: 'Settings' }));
vi.mock('./home-ui', () => ({
  HomeMoney: 'Money',
  homeColors: { surface: 'white', textPrimary: 'black' },
}));
import { HomeLanding } from './home-landing';
const { createRequire } = require('node:module') as {
  createRequire(path: string): {
    extensions: Record<string, (module: { exports: unknown }, path: string) => void>;
  };
};
const assetRequire = createRequire(import.meta.url);
const previousWebp = assetRequire.extensions['.webp'];
const previousSvg = assetRequire.extensions['.svg'];
const previousPng = assetRequire.extensions['.png'];
assetRequire.extensions['.webp'] = (module, path) => {
  module.exports = path;
};
assetRequire.extensions['.svg'] = assetRequire.extensions['.png'] =
  assetRequire.extensions['.webp']!;
afterAll(() => {
  if (previousWebp) assetRequire.extensions['.webp'] = previousWebp;
  else delete assetRequire.extensions['.webp'];
  if (previousPng) assetRequire.extensions['.png'] = previousPng;
  else delete assetRequire.extensions['.png'];
  if (previousSvg) assetRequire.extensions['.svg'] = previousSvg;
  else delete assetRequire.extensions['.svg'];
});

type Node = { type?: unknown; props?: Record<string, any> };
function nodes(value: any): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!value || typeof value !== 'object') return [];
  if (typeof value.type === 'function') return nodes(value.type(value.props));
  return [value, ...nodes(value.props?.children)];
}
function make(
  topInset = 0,
  links: Partial<
    Pick<
      ComponentProps<typeof HomeLanding>,
      'onOpenAnnouncements' | 'notice' | 'onSquirrelPress' | 'disabled'
    >
  > = {},
) {
  state.index = 0;
  const interaction = vi.fn(),
    decorate = vi.fn(),
    visits = vi.fn(),
    quests = vi.fn(),
    shop = vi.fn();
  const refs = [{ current: null }, { current: null }, { current: null }, { current: null }];
  const settingsRef = { current: null };
  const onSettings = vi.fn();
  const tree = HomeLanding({
    topInset,
    onInteraction: interaction,
    stage: createElement('Stage'),
    trailing: createElement('Bell', { accessibilityLabel: '알림' }),
    toast: createElement('SignToast'),
    notice: null,
    onSettings,
    settingsRef,
    onDecorate: decorate,
    decorateRef: refs[0]!,
    onVisits: visits,
    visitsRef: refs[1]!,
    onQuests: quests,
    questRef: refs[2]!,
    onShop: shop,
    shopRef: refs[3]!,
    disabled: false,
    rewardAvailable: true,
    ...links,
  });
  const [background, scroll, header] = tree.props.children as unknown as Node[];
  const room = scroll!.props!.children[0] as Node;
  return {
    tree,
    room,
    background,
    scroll,
    header,
    refs,
    interaction,
    settingsRef,
    onSettings,
    handlers: [decorate, visits, quests, shop],
  };
}
beforeEach(() => {
  Object.assign(viewport, { width: 390, fontScale: 1 });
  state.values = [];
});
describe('Home accessibility layout and motion interaction', () => {
  it('keeps only the squirrel hit area aligned with the fixed artwork while scrolling', () => {
    const onSquirrelPress = vi.fn();
    let result = make(59, { onSquirrelPress });
    expect(nodes(result.room).some((node) => node.props?.testID === 'my-home-squirrel-touch')).toBe(
      false,
    );
    result.tree.props.onLayout({ nativeEvent: { layout: { width: 390, height: 700 } } });
    result = make(59, { onSquirrelPress });
    const target = () =>
      nodes(result.room).find((node) => node.props?.testID === 'my-home-squirrel-touch')!;
    const bounds = () => Object.assign({}, ...target().props!.style);
    expect(bounds().width).toBeCloseTo(147.07);
    expect(bounds().height).toBeCloseTo(bounds().width);
    expect(bounds().top).toBeCloseTo(385.35);
    result.tree.props.onTouchStart();
    result.scroll!.props!.onScrollBeginDrag();
    expect(onSquirrelPress).not.toHaveBeenCalled();
    target().props!.onPress();
    expect(onSquirrelPress).toHaveBeenCalledOnce();
    result.scroll!.props!.onScroll({ nativeEvent: { contentOffset: { y: 80 } } });
    result = make(59, { onSquirrelPress });
    expect(bounds().top - 80).toBeCloseTo(385.35);
    expect(
      nodes(make(59, { onSquirrelPress, disabled: true }).room).some(
        (node) => node.props?.testID === 'my-home-squirrel-touch',
      ),
    ).toBe(false);
    expect(
      nodes(make(59).room).some((node) => node.props?.testID === 'my-home-squirrel-touch'),
    ).toBe(false);
  });
  it('places the header below a nonzero safe area and preserves the settings focus port', () => {
    const { room, header, settingsRef, onSettings } = make(59);
    const [, , actions] = room.props!.children;
    expect(Object.assign({}, ...header!.props!.style).top).toBe(75);
    const settings = nodes(header).find((node) => node.type === 'Settings')!;
    expect(settings.props!.ref).toBe(settingsRef);
    settings.props!.onPress();
    expect(onSettings).toHaveBeenCalledOnce();
    expect(actions.props.children[0].props.style[1].top).toBe(75);
    expect(actions.props.children[1].props.style[1].top).toBe(147);
    expect(nodes(room).some((node) => node.type === 'Money')).toBe(false);
  });
  it.each([
    [320, 1],
    [390, 1.5],
    [480, 2],
  ])('keeps actions and toast outside the hero overlay at %idp / %sx', (width, fontScale) => {
    Object.assign(viewport, { width, fontScale });
    const { tree, room, background, scroll, refs, interaction, handlers } = make();
    const [scene, , actions, footprints] = room.props!.children;
    expect(nodes(background).some((node) => node.type === 'Stage')).toBe(true);
    expect(nodes(scroll).some((node) => node.type === 'Stage')).toBe(false);
    expect(
      nodes(scene).some((node) => node.type === 'Footprints' || node.type === 'Pressable'),
    ).toBe(false);
    expect(actions.props.style.position).toBeUndefined();
    expect(footprints.props.style.position).toBeUndefined();
    const buttons = nodes(actions).filter((node) => node.type === 'Pressable');
    expect(buttons.map((node) => node.props!.accessibilityLabel)).toEqual([
      '꾸미기',
      '방문',
      '퀘스트',
      '상점',
    ]);
    buttons.forEach((node, index) => {
      expect(node.props!.ref).toBe(refs[index]);
      node.props!.onPress();
    });
    handlers.forEach((handler) => expect(handler).toHaveBeenCalledOnce());
    tree.props.onTouchStart();
    scroll!.props!.onScrollBeginDrag();
    tree.props.onAccessibilityTap();
    expect(interaction).toHaveBeenCalledTimes(3);
  });
  it('preserves the regular overlay and its existing action/focus ports', () => {
    const { room, scroll, background } = make();
    expect(scroll!.props!.scrollEnabled).toBe(false);
    expect(scroll!.props!.bounces).toBe(false);
    expect(nodes(background).some((node) => node.type === 'Stage')).toBe(true);
    const [, , actions, footprints] = room.props!.children;
    expect(actions.props.style.position).toBe('absolute');
    expect(footprints.props.style.position).toBe('absolute');
    expect(nodes(actions).filter((node) => node.type === 'Pressable')).toHaveLength(4);
  });
  it('opens announcements from the megaphone before the bell and settings with a return-focus target', () => {
    const onOpenAnnouncements = vi.fn();
    const { header, room, scroll } = make(59, { onOpenAnnouncements });
    const controls = nodes(header).filter((n) => n.type === 'Settings' || n.type === 'Bell');
    expect(controls.map((n) => n.props!.accessibilityLabel)).toEqual([
      '공지사항',
      '알림',
      '설정 열기',
    ]);
    expect(controls[0]!.props!.icon).toBe('megaphone');
    const entry = { nativeTag: 7 };
    controls[0]!.props!.ref.current = entry;
    controls[0]!.props!.onPress();
    expect(onOpenAnnouncements).toHaveBeenCalledWith(entry);
    expect(nodes(room).some((n) => n.props?.accessibilityLabel === '공지사항')).toBe(false);
    expect(scroll!.props!.scrollEnabled).toBe(false);
  });
  it('keeps the room footer limited to its toast', () => {
    const { room, scroll } = make(59);
    const bottom = room.props!.children[3];
    expect(bottom.props.children.type).toBe('SignToast');
    expect(nodes(room).some((node) => node.props?.accessibilityLabel === '문의하기')).toBe(false);
    expect(scroll!.props!.scrollEnabled).toBe(false);
  });
  it.each([
    [360, 1],
    [390, 1.3],
    [390, 1.5],
  ])('keeps stacked recovery notices in scroll flow at %idp / %sx', (width, fontScale) => {
    Object.assign(viewport, { width, height: 480, fontScale });
    const retry = vi.fn();
    const notice = createElement(
      'Recovery',
      {},
      createElement('Text', {}, '응답을 읽을 수 없어요'),
      createElement('Text', {}, '최신 상태를 확인하지 못했어요'),
      createElement('Pressable', { accessibilityLabel: '보상 결과 다시 확인', onPress: retry }),
    );
    const { scroll, room } = make(52, { notice });
    const recovery = scroll!.props!.children[1];
    expect(scroll!.props!.scrollEnabled).toBe(true);
    expect(recovery.props.testID).toBe('my-home-recovery-notices');
    expect(recovery.props.style.position).toBeUndefined();
    expect(nodes(room).some((n) => n.type === 'Recovery')).toBe(false);
    nodes(recovery)
      .find((n) => n.props?.accessibilityLabel === '보상 결과 다시 확인')!
      .props!.onPress();
    expect(retry).toHaveBeenCalledOnce();
  });
});
