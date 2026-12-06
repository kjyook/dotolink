vi.mock('../../components/ui/feedback-modal', () => ({ FeedbackModal: 'Modal', FeedbackScrollView: 'ScrollView' }));
vi.mock('../../components/ui/checkbox-mark', () => ({ CheckboxMark: 'CheckboxMark' }));
import { currentQuests, legacyHome } from './quest-test-fixture';
vi.mock('./assets/verified-artwork', () => ({ VerifiedArtworkImage: 'Image' }));
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  MY_HOME_STARTER_ITEM_IDS,
  createDefaultMyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS, type MyHomeState } from '@pinpop/shared/my-home-economy';
const hooks = vi.hoisted(() => ({
  index: 0,
  fontScale: 1,
  width: 390,
  slots: [] as unknown[],
  alerts: vi.fn(),
  back: undefined as (() => boolean) | undefined,
  runEffects: false,
  cleanups: [] as (() => void)[],
  motionSetting: vi.fn(() => Promise.resolve(true)),
  motionListener: undefined as ((value: boolean) => void) | undefined,
  effect(effect: () => void | (() => void), deps?: readonly unknown[]) {
    if (!hooks.runEffects) return;
    const index = hooks.index++,
      slots = hooks.slots;
    const old = slots[index] as { deps?: readonly unknown[]; cleanup?: () => void } | undefined;
    if (old && deps && old.deps?.length === deps.length && deps.every((v, i) => v === old.deps![i]))
      return;
    old?.cleanup?.();
    const cleanup = effect();
    slots[index] = { deps, cleanup };
    if (cleanup) hooks.cleanups.push(cleanup);
  },
  state<T>(initial: T | (() => T)) {
    const i = hooks.index++,
      slots = hooks.slots;
    if (!(i in slots)) slots[i] = typeof initial === 'function' ? (initial as () => T)() : initial;
    return [
      slots[i] as T,
      (next: T | ((current: T) => T)) => {
        slots[i] = typeof next === 'function' ? (next as (current: T) => T)(slots[i] as T) : next;
      },
    ] as const;
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  memo: (fn: unknown) => fn,
  useState: hooks.state,
  useRef: (value: unknown) => hooks.state(() => ({ current: value }))[0],
  useCallback: (fn: unknown) => fn,
  useEffect: hooks.effect,
  useLayoutEffect: hooks.effect,
  useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('react-native', () => ({
  View: 'View',
  Pressable: 'Pressable',
  FlatList: 'FlatList',
  ScrollView: 'ScrollView',
  Modal: 'Modal',
  Platform: { OS: 'ios' },
  useWindowDimensions: () => ({ fontScale: hooks.fontScale, height: 844, width: hooks.width }),
  AccessibilityInfo: {
    isReduceMotionEnabled: hooks.motionSetting,
    addEventListener: (event: string, listener: (value: boolean) => void) => {
      if (event === 'reduceMotionChanged') hooks.motionListener = listener;
      return {
        remove: () => {
          if (hooks.motionListener === listener) hooks.motionListener = undefined;
        },
      };
    },
    setAccessibilityFocus: vi.fn(),
  },
  Alert: { alert: hooks.alerts },
  BackHandler: {
    addEventListener: (_event: string, handler: () => boolean) => {
      hooks.back = handler;
      return {
        remove: () => {
          hooks.back = undefined;
        },
      };
    },
  },
  findNodeHandle: vi.fn(() => null),
  StyleSheet: {
    create: (value: unknown) => value,
    flatten: (value: unknown) => Object.assign({}, ...[value].flat().filter(Boolean)),
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 52, bottom: 0 }),
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui/toast-icon', () => ({ ToastIcon: 'ToastIcon' }));
vi.mock('../../components/ui', () => ({ Button: 'Button', Text: 'Text', Surface: 'Surface' }));
vi.mock('../../components/layout/feature-header', () => ({
  FeatureHeader: 'Header',
  DotoLinkLogo: 'Logo',
}));
vi.mock('./assets', () => ({
  getMyHomeBundleAsset: () => 1,
  getMyHomeThumbnail: () => 'thumb',
}));
vi.mock('./home-scene', () => ({ NativeHomeScene: 'Scene' }));
vi.mock('./home-ui', async (original) => ({
  ...(await original<typeof import('./home-ui')>()),
  HomeAction: 'Button',
  HomeChevron: 'Chevron',
}));
vi.mock('./home-toast', async (original) => ({
  ...(await original<typeof import('./home-toast')>()),
  MyRoomToast: 'MyRoomToast',
}));
import { VisitFootprints, RecentVisitsContent } from './home-visits';
import { NativeMyHomeFeature, NativeMyHomePage } from './my-home-feature';
import { NativeMyHomeController, type MyHomePort } from './home-controller';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { expandWith, shownStrings, untranslated } from '../community-board/english-mode.test-support';
import { englishCopy } from './copy.en';
// Metro resolves these assets; node-based composition uses only their opaque identity.
const { createRequire } = require('node:module') as {
  createRequire(path: string): {
    extensions: Record<string, (module: { exports: unknown }, path: string) => void>;
  };
};
const assetRequire = createRequire(import.meta.url);
assetRequire.extensions['.png'] = assetRequire.extensions['.webp'] = (module, path) => {
  module.exports = path;
};
assetRequire.extensions['.svg'] = (module, path) => {
  module.exports = path;
};
type Node = { type?: unknown; props?: Record<string, unknown> };
function nodes(value: unknown): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!value || typeof value !== 'object') return [];
  const node = value as Node;
  if (typeof node.type === 'function')
    return nodes((node.type as (props: unknown) => unknown)(node.props));
  return [
    node,
    ...nodes(node.props?.children),
    ...nodes(node.props?.ListHeaderComponent),
    ...nodes(node.props?.leading),
    ...nodes(node.props?.trailing),
  ];
}
const base = (): MyHomeState => ({
  serverTime: '2026-10-03T00:00:00Z',
  catalogVersion: 'my-home-v4',
  economyVersion: 'acorn-v1',
  customization: { revision: 0, selection: createDefaultMyHomeSelection() },
  wallet: { balance: 100 },
  ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest'],
  quests: currentQuests(),
  syncPending: true,
  syncPendingReason: 'BALANCE_LIMIT',
});
async function setup(value = base(), grantAttendance = false) {
  const port: MyHomePort = {
    currentEpoch: () => 7,
    newId: async () => 'b1f4548c-0f1d-4e31-b273-000000000001',
    readRecentVisits: async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 0,
        visits: [],
      },
    }),
    readCounts: async () => ({ saved: 4, visited: 2 }),
    request: async (wire) => ({
      kind: 'response',
      status: 200,
      bytes: new TextEncoder().encode(
        JSON.stringify(
          wire.path === '/catalog'
            ? {
                catalogVersion: 'my-home-v4',
                economyVersion: 'acorn-v1',
                offers: MY_HOME_OFFERS,
              }
            : wire.path === '/attendance'
              ? {
                  requestId: JSON.parse(wire.body!).requestId,
                  outcome: grantAttendance ? 'GRANTED' : 'ALREADY_GRANTED',
                  amount: grantAttendance ? 5 : 0,
                  home: legacyHome(value),
                }
              : value,
        ),
      ),
    }),
  };
  const controller = new NativeMyHomeController(7, port);
  await controller.activate(true);
  const props = {
    epoch: 7,
    port,
    controller,
    active: true,
    fallback: 'legacy',
    onOpenAuth: vi.fn(),
    onGuide: vi.fn(),
    onLogout: vi.fn(),
  };
  const render = () => {
    hooks.index = 0;
    return NativeMyHomeFeature(props);
  };
  return { controller, props, render, port };
}
beforeEach(() => {
  hooks.runEffects = false;
  hooks.index = 0;
  hooks.fontScale = 1;
  hooks.width = 390;
  hooks.slots = [];
  hooks.alerts.mockClear();
  hooks.motionSetting.mockReset().mockResolvedValue(true);
  hooks.motionListener = undefined;
});
describe('production Native home composition', () => {
  it('routes confirmed attendance to the sign while preserving a subsequent read failure', async () => {
    const { render, controller, port } = await setup(
      { ...base(), syncPending: false, syncPendingReason: 'NONE' },
      true,
    );
    const tree = nodes(render());
    expect(tree.find((n) => n.type === 'MyRoomToast')?.props?.message).toBe(
      '오늘의 접속 보상 (5도토리)',
    );
    expect(tree.some((n) => n.props?.children === '오늘의 접속 보상 5도토리를 받았어요.')).toBe(
      false,
    );
    const revision = controller.snapshot().messageRevision;
    port.request = async () => ({ kind: 'transport' });
    await controller.refresh();
    const failure = nodes(render());
    expect(failure.some((n) => n.props?.children === '최신 상태를 확인하지 못했어요.')).toBe(true);
    expect(failure.some((n) => n.props?.label === '최신 상태 다시 확인')).toBe(true);
    expect(controller.snapshot().messageRevision).toBe(revision);
    controller.dispose();
  });
  it.each(['BALANCE_LIMIT', 'BACKLOG'] as const)(
    'keeps %s as a persistent notice rather than a completion toast',
    async (reason) => {
      const { render, controller } = await setup({
        ...base(),
        syncPending: true,
        syncPendingReason: reason,
      });
      const tree = nodes(render());
      expect(tree.find((n) => n.type === 'MyRoomToast')?.props?.message).toBeNull();
      expect(
        tree.some(
          (n) =>
            n.props?.children ===
            (reason === 'BACKLOG'
              ? '활동 보상을 정리하고 있어요.'
              : '도토리 보관 한도에 도달했어요.'),
        ),
      ).toBe(true);
      controller.dispose();
    },
  );

  it('recovers a failed home read when the user reopens My Room without polling', async () => {
    const subject = await setup();
    const healthyRequest = subject.port.request;
    let unavailable = true;
    const request = vi.fn<MyHomePort['request']>((...args) =>
      unavailable
        ? Promise.resolve({ kind: 'response', status: 503, bytes: new Uint8Array() })
        : healthyRequest(...args),
    );
    subject.props.port = { ...subject.port, request };
    subject.controller.updatePort(subject.props.port);
    await subject.controller.refresh();
    expect(subject.controller.snapshot().phase).toBe('unavailable');
    hooks.runEffects = true;
    const renderPage = () => {
      hooks.index = 0;
      return NativeMyHomePage(subject.props);
    };
    subject.props.active = false;
    renderPage();
    unavailable = false;
    subject.props.active = true;
    renderPage();
    await vi.waitFor(() => expect(subject.controller.snapshot().phase).toBe('ready'));
    const calls = request.mock.calls.length;
    renderPage();
    expect(request).toHaveBeenCalledTimes(calls);
    subject.controller.dispose();
  });

  it('starts static until Reduced Motion resolves and applies live setting changes', async () => {
    hooks.motionSetting.mockResolvedValue(false);
    const subject = await setup();
    hooks.runEffects = true;
    const scene = () => nodes(subject.render()).find((node) => node.type === 'Scene')!;
    expect(scene().props?.reduceMotion).toBe(true);
    await Promise.resolve();
    await Promise.resolve();
    expect(scene().props?.reduceMotion).toBe(false);
    hooks.motionListener!(true);
    expect(scene().props?.reduceMotion).toBe(true);
    hooks.motionListener!(false);
    expect(scene().props?.reduceMotion).toBe(false);
    subject.controller.dispose();
  });
  it.each([
    { live: true, initial: false, reject: false },
    { live: false, initial: true, reject: false },
    { live: false, initial: true, reject: true },
  ])(
    'retains live Reduced Motion $live after a late initial response/rejection $reject',
    async (scenario) => {
      let resolve!: (value: boolean) => void;
      let reject!: (error: Error) => void;
      hooks.motionSetting.mockReturnValue(
        new Promise<boolean>((yes, no) => {
          resolve = yes;
          reject = no;
        }),
      );
      const subject = await setup();
      hooks.runEffects = true;
      const scene = () => nodes(subject.render()).find((node) => node.type === 'Scene')!;
      expect(scene().props?.reduceMotion).toBe(true);
      hooks.motionListener!(scenario.live);
      if (scenario.reject) reject(new Error('Initial setting query failed'));
      else resolve(scenario.initial);
      await Promise.resolve();
      await Promise.resolve();
      expect(scene().props?.reduceMotion).toBe(scenario.live);
      subject.controller.dispose();
    },
  );
  it('ignores Reduced Motion callbacks after cleanup', async () => {
    let resolve!: (value: boolean) => void;
    hooks.motionSetting.mockReturnValue(
      new Promise<boolean>((yes) => {
        resolve = yes;
      }),
    );
    const subject = await setup();
    hooks.runEffects = true;
    const scene = () => nodes(subject.render()).find((node) => node.type === 'Scene')!;
    expect(scene().props?.reduceMotion).toBe(true);
    const lateListener = hooks.motionListener!;
    hooks.cleanups.splice(0).forEach((cleanup) => cleanup());
    resolve(false);
    lateListener(false);
    await Promise.resolve();
    await Promise.resolve();
    expect(scene().props?.reduceMotion).toBe(true);
    subject.controller.dispose();
  });
  it('observes home touch, scroll and accessibility actions without resetting for renders or server refresh', async () => {
    const subject = await setup();
    const read = () => nodes(subject.render());
    const scene = () => read().find((node) => node.type === 'Scene')!;
    expect(scene().props?.ambientMotion).toBe(true);
    expect(scene().props?.reduceMotion).toBe(true); // Safe before the OS setting resolves.
    expect(scene().props?.interactionEpoch).toBe(0);
    for (const [index, action] of [
      'onTouchStart',
      'onScrollBeginDrag',
      'onAccessibilityTap',
    ].entries()) {
      const scroll = read().find((node) => node.props?.[action])!;
      (scroll.props![action] as () => void)();
      expect(scene().props?.interactionEpoch).toBe(index + 1);
    }
    await subject.controller.refresh();
    expect(scene().props?.interactionEpoch).toBe(3);
    const decorate = read().find((node) => node.props?.accessibilityLabel === '꾸미기')!;
    (decorate.props!.onPress as () => void)();
    expect(subject.controller.snapshot().page).toBe('room');
    expect(scene().props?.interactionEpoch).toBe(4);
    expect(scene().props?.ambientMotion).toBe(false);
    subject.controller.dispose();
  });
  it('connects only a ready squirrel tap to the local reaction and removes it for Reduced Motion', async () => {
    hooks.motionSetting.mockResolvedValue(false);
    const subject = await setup();
    hooks.runEffects = true;
    const read = () => nodes(subject.render());
    const scene = () => read().find((node) => node.type === 'Scene')!;
    const target = () => read().find((node) => node.props?.testID === 'my-home-squirrel-touch');
    expect(scene().props?.tickleEpoch).toBe(0);
    await Promise.resolve();
    await Promise.resolve();
    (read().find((node) => node.props?.testID === 'my-home-fixed-room')!.props!.onLayout as any)({
      nativeEvent: { layout: { width: 390, height: 700 } },
    });
    expect(target()).toBeUndefined();
    (scene().props!.onReady as (ready: boolean) => void)(true);
    const requests = vi.spyOn(subject.port, 'request');
    (target()!.props!.onPress as () => void)();
    expect(scene().props?.tickleEpoch).toBe(1);
    (read().find((node) => node.props?.onTouchStart)!.props!.onTouchStart as () => void)();
    expect(scene().props?.tickleEpoch).toBe(1);
    expect(requests).not.toHaveBeenCalled();
    hooks.motionListener!(true);
    expect(target()).toBeUndefined();
    hooks.motionListener!(false);
    subject.props.active = false;
    expect(target()).toBeUndefined();
    subject.controller.dispose();
  });
  it('places the always-visible settings CTA after Guide and before Account and forwards its focus target', async () => {
    const { render, props, controller } = await setup();
    const settingsEntryRef = { current: null };
    const onOpenSettings = vi.fn();
    Object.assign(props, { onOpenSettings, settingsEntryRef });
    (
      nodes(render()).find((n) => n.props?.accessibilityLabel === '설정 열기')!.props!
        .onPress as () => void
    )();
    const tree = nodes(render());
    expect(controller.snapshot().page).toBe('settings');
    const actions = tree
      .filter((n) => n.type === 'Pressable')
      .map((n) => n.props?.accessibilityLabel);
    const index = actions.indexOf('알림 및 권한 설정');
    expect(actions.slice(index - 1, index + 2)).toEqual([
      '사용 가이드',
      '알림 및 권한 설정',
      '계정 관리',
    ]);
    const entry = tree.find((n) => n.props?.testID === 'home-menu-알림 및 권한 설정')!;
    expect(entry.props?.ref).toBe(settingsEntryRef);
    (entry.props!.onPress as () => void)();
    expect(onOpenSettings).toHaveBeenCalledOnce();
    controller.dispose();
  });

  it('opens the full-room actions and keeps current-device logout behind confirmation in Settings', async () => {
    const { render, controller, props } = await setup();
    let tree = nodes(render());
    expect(
      tree.filter((n) => n.type === 'Pressable').map((n) => n.props?.accessibilityLabel),
    ).toEqual(['꾸미기', '방문', '퀘스트', '상점', '설정 열기']);
    expect(tree.some((n) => n.props?.children === '나의 마이룸')).toBe(false);
    (tree.find((n) => n.props?.accessibilityLabel === '설정 열기')!.props!.onPress as () => void)();
    tree = nodes(render());
    expect(controller.snapshot().page).toBe('settings');
    const logout = tree.find((n) => n.props?.accessibilityLabel === '로그아웃')!;
    (logout.props!.onPress as () => void)();
    expect(props.onLogout).not.toHaveBeenCalled();
    hooks.alerts.mock.calls.at(-1)![2][1].onPress();
    expect(props.onLogout).toHaveBeenCalledOnce();
    controller.dispose();
  });
  it('uses category and body/outfit tabs, blocks Save until the decoded preview and preserves no-op selection readiness', async () => {
    const { controller, render } = await setup();
    controller.open('avatar');
    let tree = nodes(render());
    expect(
      tree
        .filter((n) => n.props?.accessibilityRole === 'tab')
        .map((n) => n.props?.accessibilityLabel),
    ).toEqual(['테마', '다람쥐', '몸색', '의상']);
    let save = tree.find((n) => n.props?.label === '이 모습으로 저장')!;
    expect(save.props?.disabled).toBe(true);
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    tree = nodes(render());
    (tree.find((n) => n.type === 'Scene')!.props!.onReady as (ready: boolean) => void)(true);
    tree = nodes(render());
    save = tree.find((n) => n.props?.label === '이 모습으로 저장')!;
    expect(save.props?.disabled).toBe(false);
    const list = tree.find((n) => n.type === 'FlatList')!;
    const tile = (list.props!.renderItem as (input: unknown) => Node)({
      item: (list.props!.data as unknown[])[0],
    });
    (tile.props!.onPress as (id: string) => void)('body.acorn');
    expect(
      nodes(render()).find((n) => n.props?.label === '이 모습으로 저장')!.props?.disabled,
    ).toBe(false);
    controller.dispose();
  });
  it('lists the six v4 outfits after the existing six with Korean names and prices, and saves one only after its preview decodes', async () => {
    const { controller, render } = await setup({
      ...base(),
      ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest', 'outfit.honey-bee'],
    });
    controller.open('avatar');
    controller.select({ type: 'select', itemId: 'outfit.peach-mochi' });
    let tree = nodes(render());
    (tree.find((n) => n.props?.label === '상점에서 구매')!.props!.onPress as () => void)();
    tree = nodes(render());
    const list = tree.find((n) => n.type === 'FlatList')!;
    const data = list.props!.data as { id: string; category: string; name: string }[];
    expect(data.map((item) => item.id)).toEqual([
      'outfit.moonlight-pajamas', 'outfit.honey-bear', 'outfit.cloud-bunny', 'outfit.clover-frog',
      'outfit.forest-mushroom', 'outfit.butter-chick', 'outfit.peach-mochi', 'outfit.baby-dinosaur',
      'outfit.honey-bee', 'outfit.strawberry-mochi', 'outfit.baby-penguin', 'outfit.lavender-lamb',
    ]);
    expect(data.slice(6).map((item) => item.name)).toEqual(
      ['복숭아모찌후드', '아기공룡한벌잠옷', '꿀벌포근잠옷', '딸기찹쌀후드', '아기펭귄한벌잠옷', '라벤더양후드잠옷']);
    for (const item of data.slice(6)) {
      const tile = (list.props!.renderItem as (input: unknown) => Node)({ item });
      // The artwork is an independent child: name, price and label stay available without it.
      const shown = nodes((tile.type as (props: unknown) => Node)(tile.props));
      expect(String(shown[0]!.props?.accessibilityLabel)).toContain(item.name);
      expect(shown.some((n) => n.props?.children === item.name)).toBe(true);
      const owned = item.id === 'outfit.honey-bee';
      expect(shown.some((n) => n.props?.accessibilityLabel === '가격 120')).toBe(!owned);
      expect(shown.some((n) => n.props?.children === '보유')).toBe(owned);
    }
    const back = tree.find((n) => n.props?.accessibilityLabel === '다람쥐 꾸미기로')!;
    (back.props!.onPress as () => void)();
    controller.select({ type: 'select', itemId: 'outfit.honey-bee' });
    tree = nodes(render());
    expect(tree.find((n) => n.props?.label === '이 모습으로 저장')!.props?.disabled).toBe(true);
    (tree.find((n) => n.type === 'Scene')!.props!.onReady as (ready: boolean) => void)(false);
    expect(nodes(render()).find((n) => n.props?.label === '이 모습으로 저장')!.props?.disabled).toBe(true);
    (nodes(render()).find((n) => n.type === 'Scene')!.props!.onReady as (ready: boolean) => void)(true);
    expect(nodes(render()).find((n) => n.props?.label === '이 모습으로 저장')!.props?.disabled).toBe(false);
    controller.dispose();
  });
  it('replaces Save with a shop CTA during continuous unowned preview, keeps the exact item on shop entry and restores the editor on return', async () => {
    const { controller, render } = await setup();
    controller.open('avatar');
    controller.select({ type: 'select', itemId: 'outfit.cloud-bunny' });
    let tree = nodes(render());
    expect(tree.some((n) => n.props?.label === '미리보기 닫기')).toBe(false);
    expect(tree.some((n) => n.props?.label === '이 모습으로 저장')).toBe(false);
    const shop = tree.find((n) => n.props?.label === '상점에서 구매')!;
    expect(shop.props?.disabled).toBe(false);
    (shop.props!.onPress as () => void)();
    tree = nodes(render());
    const list = tree.find((n) => n.type === 'FlatList')!;
    expect(
      (list.props!.data as { category: string }[]).every((item) => item.category === 'OUTFIT'),
    ).toBe(true);
    expect(tree.some((n) => n.props?.label === '퀘스트에서 도토리 모으기')).toBe(true);
    const back = tree.find((n) => n.props?.accessibilityLabel === '다람쥐 꾸미기로')!;
    (back.props!.onPress as () => void)();
    expect(controller.snapshot().page).toBe('avatar');
    const bodyList = nodes(render()).find((n) => n.type === 'FlatList')!;
    const tile = (bodyList.props!.renderItem as (input: unknown) => Node)({
      item: (bodyList.props!.data as unknown[])[0],
    });
    (tile.props!.onPress as (id: string) => void)('body.acorn');
    expect(controller.snapshot().tryOnRestore).toBeNull();
    expect(nodes(render()).some((n) => n.props?.label === '이 모습으로 저장')).toBe(true);
    controller.dispose();
  });
  it('opens counts through the visit button and keeps quests on their own page', async () => {
    const { controller, render } = await setup();
    const home = nodes(render());
    expect(home.some((n) => n.props?.testID === 'visit-footprint-board')).toBe(false);
    (home.find((n) => n.props?.accessibilityLabel === '방문')!.props!.onPress as () => void)();
    expect(controller.snapshot().page).toBe('visits');
    expect(nodes(render()).some((n) => n.props?.children === '차곡차곡, 나의 발걸음')).toBe(true);
    controller.discard();
    render();
    (home.find((n) => n.props?.accessibilityLabel === '퀘스트')!.props!.onPress as () => void)();
    const tree = nodes(render());
    expect(tree.find((n) => n.type === 'Header')?.props?.title).toBe('도토리 퀘스트');
    expect(tree.some((n) => n.props?.children === '차곡차곡, 나의 발걸음')).toBe(false);
    expect(
      tree
        .filter((n) => n.props?.accessibilityRole === 'tab')
        .map((n) => nodes(n.props?.children)[0]?.props?.children),
    ).toEqual(['일일 퀘스트', '주간 퀘스트']);
    expect(tree.some((n) => n.props?.label === '도토리 상점')).toBe(true);
    controller.dispose();
  });
  it.each([
    [0, 0],
    [4, 4],
    [5, 5],
    [9, 9],
    [10, 10],
    [11, 1],
    [20, 10],
    [21, 1],
  ])(
    'renders %i retained visits as %i colored squirrel prints without weekly reset',
    async (totalVisitCount, filled) => {
      const { controller, port } = await setup();
      port.readRecentVisits = async () => ({
        kind: 'success',
        value: {
          schemaVersion: 'pinpop-saved-place-recent-visits.v1',
          totalVisitCount,
          visits: [],
        },
      });
      await controller.refreshActivity(true);
      const open = vi.fn();
      const tree = nodes(
        VisitFootprints({ state: controller.snapshot(), onOpen: open, onRetry: vi.fn() }),
      );
      expect(tree.filter((n) => n.props?.testID === 'visit-paw-filled')).toHaveLength(filled);
      expect(tree.filter((n) => n.props?.testID === 'visit-paw-empty')).toHaveLength(10 - filled);
      expect(tree.filter((n) => n.props?.accessibilityRole === 'button')).toHaveLength(1);
      (tree[0]!.props!.onPress as () => void)();
      expect(open).toHaveBeenCalledOnce();
      controller.dispose();
    },
  );
  it.each([1, 1.5, 2])(
    'keeps landing footprint geometry stable through loading, ready and failure at font scale %s',
    async (fontScale) => {
      hooks.fontScale = fontScale;
      const { controller } = await setup();
      const snapshot = controller.snapshot();
      const retry = vi.fn();
      const open = vi.fn();
      const render = (phase: 'loading' | 'ready' | 'error' | 'unavailable') =>
        nodes(
          VisitFootprints({
            compact: true,
            onOpen: open,
            onRetry: retry,
            state: {
              ...snapshot,
              recentVisitsPhase: phase,
              recentVisits:
                phase === 'ready'
                  ? {
                      schemaVersion: 'pinpop-saved-place-recent-visits.v1',
                      totalVisitCount: 4,
                      visits: [],
                    }
                  : null,
            },
          }),
        );
      const trees = ['loading', 'ready', 'error', 'unavailable'].map((phase) =>
        render(phase as 'loading' | 'ready' | 'error' | 'unavailable'),
      );
      const heights = trees.map(
        (tree) => Object.assign({}, ...[tree[0]!.props!.style].flat().filter(Boolean)).height,
      );
      expect(new Set(heights).size).toBe(1);
      const loading = trees[0]!;
      expect(loading[0]!.props?.accessibilityState).toEqual({ busy: true });
      const loadingBoard = nodes(
        loading.find((node) => node.props?.testID === 'visit-footprint-board'),
      );
      expect(loadingBoard.filter((node) => node.props?.testID === 'visit-paw-empty')).toHaveLength(
        10,
      );
      expect(loadingBoard.filter((node) => node.props?.testID === 'visit-paw-filled')).toHaveLength(
        0,
      );
      expect(loading.some((node) => node.props?.children === '총 방문 횟수 미확인')).toBe(false);
      const readyBoard = nodes(
        trees[1]!.find((node) => node.props?.testID === 'visit-footprint-board'),
      );
      expect(readyBoard.filter((node) => node.props?.testID === 'visit-paw-filled')).toHaveLength(
        4,
      );
      expect(readyBoard.filter((node) => node.props?.testID === 'visit-paw-empty')).toHaveLength(6);
      (
        trees[2]!.find((node) => node.props?.accessibilityLabel === '발자국 다시 확인')!.props!
          .onPress as () => void
      )();
      expect(retry).toHaveBeenCalledOnce();
      (trees[1]![0]!.props!.onPress as () => void)();
      expect(open).toHaveBeenCalledOnce();
      controller.dispose();
    },
  );
  it('distinguishes failed reads from an empty board and keeps a paid home available', async () => {
    const { controller, port, render } = await setup();
    port.readRecentVisits = async () => ({ kind: 'error' });
    await controller.refreshActivity(true);
    const tree = nodes(render());
    expect(tree.some((n) => n.type === 'Scene')).toBe(true);
    const visits = tree.find((n) => n.props?.accessibilityLabel === '방문')!;
    expect(visits.props?.disabled).toBe(false);
    (visits.props!.onPress as () => void)();
    const visitsTree = nodes(render());
    expect(visitsTree.some((n) => n.props?.children === '발자국을 불러오지 못했어요.')).toBe(true);
    expect(tree.filter((n) => n.props?.testID === 'visit-paw-empty')).toHaveLength(0);
    expect(visitsTree.some((n) => n.props?.label === '발자국 다시 확인')).toBe(true);
    controller.dispose();
  });
  it('opens repeated visits through the public detail callback, newest first, and retains stamps when ACTIVE list is empty', async () => {
    const { controller, port } = await setup();
    const cardId = '19500000-0000-4000-8000-000000000001';
    const visits = [1, 2].map((n) => ({
      visitId: `19500000-0000-4000-8000-00000000000${n}`,
      cardId,
      displayName: `방문 ${n}`,
      visitedAt: `2026-10-0${n}T10:00:00.000001Z`,
    }));
    port.readRecentVisits = async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 11,
        visits,
      },
    });
    await controller.refreshActivity(true);
    const onOpenCard = vi.fn();
    let tree = nodes(RecentVisitsContent({ state: controller.snapshot(), controller, onOpenCard }));
    const links = tree.filter((n) => n.type === 'Pressable');
    expect(links).toHaveLength(2);
    expect(links[0]?.props?.accessibilityLabel).toContain('방문 2');
    (links[0]!.props!.onPress as () => void)();
    expect(onOpenCard).toHaveBeenCalledWith(cardId);
    port.readRecentVisits = async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 11,
        visits: [],
      },
    });
    await controller.refreshActivity(true);
    tree = nodes(RecentVisitsContent({ state: controller.snapshot(), controller, onOpenCard }));
    expect(tree.filter((n) => n.props?.testID === 'visit-paw-filled')).toHaveLength(1);
    expect(
      tree.some((n) => String(n.props?.children).includes('이미 남긴 발자국은 그대로예요')),
    ).toBe(true);
    controller.dispose();
  });
  it('reflows the wardrobe into two columns and scrolls the preview with large system text', async () => {
    const { controller, render } = await setup();
    hooks.fontScale = 1.8;
    controller.open('avatar');
    const tree = nodes(render());
    const list = tree.find((n) => n.type === 'FlatList')!;
    expect(list.props?.numColumns).toBe(2);
    expect(nodes(list.props?.ListHeaderComponent).some((n) => n.type === 'Scene')).toBe(true);
    expect(tree.some((n) => n.props?.label === '이 모습으로 저장')).toBe(true);
    controller.dispose();
  });
  it.each([320, 390, 480].flatMap((width) => [1, 1.5, 2].map((fontScale) => [width, fontScale])))(
    'keeps the home background fixed and foreground actions reachable at %sdp / font %s',
    async (width, fontScale) => {
      hooks.width = width!;
      hooks.fontScale = fontScale!;
      const { controller, render } = await setup();
      const tree = nodes(render());
      const scroll = tree.find((node) => node.type === 'ScrollView')!;
      const content = nodes(scroll);
      expect(content.some((node) => node.type === 'Scene')).toBe(false);
      expect(tree.find((node) => node.type === 'Scene')?.props?.ambientMotion).toBe(true);
      expect(scroll.props?.bounces).toBe(false);
      for (const label of ['꾸미기', '퀘스트', '상점']) {
        const action = content.find((node) => node.props?.accessibilityLabel === label)!;
        expect(action.props?.disabled).toBe(false);
        expect(action.props?.onPress).toBeTypeOf('function');
      }
      (
        content.find((node) => node.props?.accessibilityLabel === '꾸미기')!.props!
          .onPress as () => void
      )();
      let editor = nodes(render());
      expect(editor.find((node) => node.type === 'Scene')?.props?.ambientMotion).toBe(false);
      expect(editor.find((node) => node.type === 'FlatList')?.props?.numColumns).toBe(2);
      (
        editor.find((node) => node.props?.accessibilityLabel === '다람쥐')!.props!
          .onPress as () => void
      )();
      editor = nodes(render());
      expect(editor.find((node) => node.type === 'FlatList')?.props?.numColumns).toBe(
        fontScale! >= 1.5 ? 2 : 3,
      );
      controller.dispose();
    },
  );
  it.each([
    ['theme.starry-forest', '테마', 'room'],
    ['body.chestnut', '다람쥐', 'avatar'],
  ] as const)(
    'preserves the owned edit and comparison base when applying %s from the shop',
    async (itemId, category, page) => {
      const value = base();
      const { controller, render, port } = await setup({
        ...value,
        ownedItemIds: [...value.ownedItemIds, 'body.chestnut'],
      });
      const request = vi.spyOn(port, 'request');
      controller.open('room');
      controller.select({ type: 'select', itemId: 'theme.starry-forest' });
      const editorBase = controller.snapshot().editorBase;
      controller.select({ type: 'select', itemId: 'theme.sunny-forest' });
      controller.open('shop');
      const tab = nodes(render()).find((n) => n.props?.accessibilityLabel === category)!;
      (tab.props!.onPress as () => void)();
      const list = nodes(render()).find((n) => n.type === 'FlatList')!;
      const tile = (list.props!.renderItem as (input: unknown) => Node)({
        item: (list.props!.data as Array<{ id: string }>).find((i) => i.id === itemId),
      });
      (tile.props!.onPress as (id: string) => void)(itemId);
      const apply = nodes(render()).find((n) => n.props?.label === '꾸미기에서 적용하기')!;
      (apply.props!.onPress as () => void)();
      expect(controller.snapshot().page).toBe(page);
      expect(controller.snapshot().editorBase).toBe(editorBase);
      expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
      expect(controller.snapshot().draft?.home.slots.greenery).toBeNull();
      expect(controller.snapshot().tryOnRestore).toBeNull();
      expect(controller.dirty()).toBe(true);
      expect(controller.snapshot().home?.customization.selection).toEqual(
        value.customization.selection,
      );
      expect(request).not.toHaveBeenCalled();
      controller.dispose();
    },
  );
  it('offers applying an owned paid item even when the wallet is now empty', async () => {
    const value = base();
    const { controller, render } = await setup({
      ...value,
      wallet: { balance: 0 },
      ownedItemIds: [...value.ownedItemIds, 'body.chestnut'],
    });
    controller.open('shop');
    const list = nodes(render()).find((n) => n.type === 'FlatList')!;
    const tile = (list.props!.renderItem as (input: unknown) => Node)({
      item: (list.props!.data as Array<{ id: string }>).find((i) => i.id === 'body.chestnut'),
    });
    (tile.props!.onPress as (id: string) => void)('body.chestnut');
    const tree = nodes(render());
    expect(tree.some((n) => n.props?.label === '퀘스트에서 도토리 모으기')).toBe(false);
    const apply = tree.find((n) => n.props?.label === '꾸미기에서 적용하기')!;
    expect(apply.props?.disabled).toBe(false);
    (apply.props!.onPress as () => void)();
    expect(controller.snapshot().page).toBe('avatar');
    expect(controller.snapshot().draft?.bodyId).toBe('body.chestnut');
    expect(controller.snapshot().home?.customization.selection.bodyId).toBe('body.acorn');
    controller.dispose();
  });
});

// Each native page has a separate React hook lifetime. The transport double only
// exposes the actual PageBackPolicy; controller and production composition are real.
type Navigation = import('../../components/layout/page-navigation').PageNavigation;
type Policy = import('../../components/layout/page-navigation').PageBackPolicy;
type StackProps = import('../../components/layout/page-navigation').PageStackProps;
afterEach(() => {
  hooks.cleanups.splice(0).forEach((cleanup) => cleanup());
});
function nativeStackSubject(props: Awaited<ReturnType<typeof setup>>['props']) {
  hooks.runEffects = true;
  const frames = new Map<string, unknown[]>(),
    policies = new Map<string, Policy>(),
    ports = new Map<string, Navigation>();
  const inFrame = <T,>(id: string, render: () => T): T => {
    if (!frames.has(id)) frames.set(id, []);
    hooks.slots = frames.get(id)!;
    hooks.index = 0;
    return render();
  };
  const render = () => {
    const output = inFrame('owner', () => {
      const element = NativeMyHomeFeature({ ...props, PageStack: 'PageStack' as never });
      return (element.type as (props: unknown) => { props: StackProps })(element.props);
    });
    const pages = output.props.pages;
    const trees = new Map<string, Node[]>();
    for (const page of pages) {
      if (!ports.has(page.id))
        ports.set(page.id, {
          requestBack: vi.fn(),
          setPolicy: (policy) => {
            policies.set(page.id, policy);
            return () => undefined;
          },
        });
      trees.set(
        page.id,
        inFrame(page.id, () => nodes(page.render(ports.get(page.id)))),
      );
    }
    for (const id of frames.keys())
      if (id !== 'owner' && !pages.some((page) => page.id === id)) frames.delete(id);
    return { ids: pages.map((page) => page.id), tree: trees.get(pages.at(-1)!.id)!, policies };
  };
  return { render, policies };
}
it('native retained editor/shop/quests preserve exact product and semantic return ancestry', async () => {
  const subject = await setup();
  const stack = nativeStackSubject(subject.props);
  stack.render();
  subject.controller.open('avatar');
  stack.render();
  subject.controller.select({ type: 'select', itemId: 'outfit.cloud-bunny' });
  const editor = stack.render().tree;
  (editor.find((node) => node.props?.label === '상점에서 구매')!.props!.onPress as () => void)();
  let result = stack.render();
  expect(result.ids).toEqual(['home', 'editor', 'shop']);
  expect(
    (
      result.tree.find((node) => node.type === 'FlatList')!.props!.data as {
        category: string;
      }[]
    ).every((item) => item.category === 'OUTFIT'),
  ).toBe(true);
  (
    result.tree.find((node) => node.props?.label === '퀘스트에서 도토리 모으기')!.props!
      .onPress as () => void
  )();
  result = stack.render();
  expect(result.ids).toEqual(['home', 'editor', 'shop', 'quests']);
  result.policies.get('quests')!.onBack();
  result = stack.render();
  expect(result.ids).toEqual(['home', 'editor', 'shop']);
  expect(result.tree.some((node) => node.props?.label === '퀘스트에서 도토리 모으기')).toBe(true);
  result.policies.get('shop')!.onBack();
  expect(stack.render().ids).toEqual(['home', 'editor']);
  expect(subject.controller.snapshot().tryOnRestore).not.toBeNull();
  subject.controller.dispose();
});
it('native dirty Back keeps the draft on cancel and discards only after accepted removal', async () => {
  const subject = await setup();
  const stack = nativeStackSubject(subject.props);
  stack.render();
  subject.controller.open('room');
  stack.render();
  subject.controller.select({ type: 'select', itemId: 'theme.starry-forest' });
  const before = subject.controller.snapshot().draft;
  const policy = stack.render().policies.get('editor')!;
  expect(policy.guarded).toBe(true);
  expect(policy.disabled).toBe(false);
  const accept = vi.fn(),
    cancel = vi.fn();
  policy.confirmBack!(accept, cancel);
  hooks.alerts.mock.calls.at(-1)![2][0].onPress();
  expect(cancel).toHaveBeenCalledOnce();
  expect(subject.controller.snapshot().draft).toBe(before);
  policy.confirmBack!(accept, cancel);
  hooks.alerts.mock.calls.at(-1)![2][1].onPress();
  expect(subject.controller.snapshot().page).toBe('room');
  accept.mock.calls[0]![0]();
  expect(stack.render().ids).toEqual(['home']);
  subject.controller.dispose();
});
it('native pending mutation disables header/gesture policy and keeps the original request', async () => {
  const subject = await setup();
  const stack = nativeStackSubject(subject.props);
  stack.render();
  subject.controller.open('room');
  stack.render();
  subject.controller.select({ type: 'select', itemId: 'theme.starry-forest' });
  let finish!: (result: Awaited<ReturnType<MyHomePort['request']>>) => void;
  const request = vi.spyOn(subject.port, 'request').mockImplementation(
    () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  );
  const saving = subject.controller.save(true);
  for (let i = 0; i < 12; i++) await Promise.resolve();
  const snapshot = subject.controller.snapshot();
  expect(snapshot.mutation).toBe('pending');
  const result = stack.render();
  expect(result.policies.get('editor')!.disabled).toBe(true);
  expect(request).toHaveBeenCalledOnce();
  hooks.slots = [];
  hooks.index = 0;
  nodes(subject.render()); // Production Android composition uses no PageStack/navigation port.
  expect(hooks.back).toBeTypeOf('function');
  expect(hooks.back!()).toBe(true);
  expect(subject.controller.snapshot().page).toBe('home');
  expect(subject.controller.snapshot().draft).toBe(snapshot.draft);
  expect(subject.controller.snapshot().mutation).toBe('pending');
  finish({ kind: 'transport' });
  await saving;
  expect(subject.controller.snapshot().mutation).toBe('retry');
  expect(request).toHaveBeenCalledOnce();
  subject.controller.dispose();
});

it.each(['claim', 'purchase'] as const)(
  'native %s retry returns home and retains the exact frozen request',
  async (operation) => {
    const subject = await setup({
      ...base(),
      wallet: { balance: operation === 'purchase' ? 1000 : 100 },
      syncPending: false,
      syncPendingReason: 'NONE',
    });
    const stack = nativeStackSubject(subject.props);
    stack.render();
    subject.controller.open('avatar');
    stack.render();
    subject.controller.select({ type: 'select', itemId: 'outfit.cloud-bunny' });
    const editor = stack.render().tree;
    (editor.find((node) => node.props?.label === '상점에서 구매')!.props!.onPress as () => void)();
    let result = stack.render();
    if (operation === 'claim') {
      (
        result.tree.find((node) => node.props?.label === '퀘스트에서 도토리 모으기')!.props!
          .onPress as () => void
      )();
      result = stack.render();
      expect(result.ids).toEqual(['home', 'editor', 'shop', 'quests']);
    }
    const draft = subject.controller.snapshot().draft;
    const request = vi.spyOn(subject.port, 'request').mockResolvedValue({ kind: 'transport' });
    if (operation === 'claim')
      await subject.controller.claim({
        questId: 'onboarding.check-in',
        periodKey: 'ONCE',
        progress: 1,
        goal: 1,
        rewardAmount: 10,
        status: 'CLAIMABLE',
        claimUntil: null,
      });
    else await subject.controller.purchase('outfit.cloud-bunny');
    expect(subject.controller.snapshot().mutation).toBe('retry');
    const page = operation === 'claim' ? 'quests' : 'shop';
    result = stack.render();
    expect(result.ids).toEqual(['home', page]);
    expect(result.policies.get(page)!.disabled).toBe(false);
    result.policies.get(page)!.onBack();
    expect(stack.render().ids).toEqual(['home']);
    expect(subject.controller.snapshot().draft).toBe(draft);
    expect(subject.controller.snapshot().mutation).toBe('retry');
    expect(request).toHaveBeenCalledOnce();
    await subject.controller.retry();
    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).toBe(request.mock.calls[0]![0]);
    subject.controller.dispose();
  },
);

it('restores home CTA focus once for its completed page return, never for visibility alone', async () => {
  const subject = await setup();
  const { AccessibilityInfo, findNodeHandle } = await import('react-native');
  vi.mocked(findNodeHandle).mockReturnValue(77);
  hooks.runEffects = true;
  const entryOrigin = { current: { current: {} } } as never;
  const navigation = { requestBack: vi.fn(), setPolicy: () => () => undefined };
  const render = (active: boolean, homeReturnEpoch: number) => {
    hooks.index = 0;
    NativeMyHomePage({
      ...subject.props,
      page: 'home',
      navigation,
      entryOrigin,
      active,
      homeReturnEpoch,
    });
  };
  render(true, 0);
  render(false, 0);
  render(true, 0);
  expect(AccessibilityInfo.setAccessibilityFocus).not.toHaveBeenCalled();
  render(true, 1);
  expect(AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledExactlyOnceWith(77);
  render(false, 1); // Settings/auth cover or ordinary background.
  render(true, 1);
  expect(AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledOnce();
  vi.mocked(findNodeHandle).mockReturnValue(null);
  subject.controller.dispose();
});

it('expires the cached landing reward without navigation and does not rewind on page return', async () => {
  let elapsed = 0;
  const clock = vi.spyOn(performance, 'now').mockImplementation(() => elapsed);
  const value = { ...base(), serverTime: '2026-10-11T14:59:58Z' };
  const q = {
    questId: 'weekly-v2.check-in',
    periodKey: '2026-10-05',
    status: 'CLAIMABLE',
    progress: 5,
    goal: 5,
    rewardAmount: 50,
    claimUntil: '2026-10-11T15:00:00Z',
  } as const;
  const subject = await setup({ ...value, quests: currentQuests(value.serverTime).map(item => item.questId === q.questId ? q : item) });
  let tick: (() => void) | undefined;
  const interval = vi.spyOn(globalThis, 'setInterval').mockImplementation(((fn: () => void) => {
    tick = fn;
    return 987;
  }) as typeof setInterval);
  const clear = vi.spyOn(globalThis, 'clearInterval').mockImplementation(() => undefined);
  hooks.runEffects = true;
  const landing = () => {
    hooks.index = 0;
    const tree = NativeMyHomePage(subject.props);
    return (tree as any).props.children.find((child: any) => child?.type?.name === 'HomeLanding');
  };
  try {
    expect(landing().props.rewardAvailable).toBe(true);
    expect(tick).toBeTypeOf('function');
    elapsed = 2000;
    tick!();
    expect(landing().props.rewardAvailable).toBe(false);
    subject.controller.open('settings');
    hooks.index = 0;
    NativeMyHomePage(subject.props);
    elapsed = 3000;
    subject.controller.open('home');
    expect(landing().props.rewardAvailable).toBe(false);
  } finally {
    hooks.cleanups.splice(0).forEach((fn) => fn());
    interval.mockRestore();
    clear.mockRestore();
    clock.mockRestore();
    subject.controller.dispose();
  }
});

it.each(['avatar', 'shop'] as const)(
  'keeps the body category selected while filtering owned items in %s',
  async (page) => {
    const { controller, render } = await setup();
    controller.open(page);
    const click = (label: string) =>
      (
        nodes(render()).find((n) => n.props?.accessibilityLabel === label)!.props!
          .onPress as () => void
      )();
    click('다람쥐');
    click('내 것만');
    const tree = nodes(render());
    expect(
      tree.find((n) => n.props?.accessibilityLabel === '몸색')?.props?.accessibilityState,
    ).toMatchObject({ selected: true });
    expect(
      tree.find((n) => n.props?.accessibilityLabel === '내 것만')?.props?.accessibilityState,
    ).toMatchObject({ checked: true });
    const items = tree.find((n) => n.type === 'FlatList')!.props!.data as Array<{
      id: Parameters<typeof controller.owned>[0];
      category: string;
    }>;
    expect(items.length).toBeGreaterThan(0);
    expect(items.every((item) => item.category === 'BODY' && controller.owned(item.id))).toBe(true);
    click('의상');
    expect(
      nodes(render()).find((n) => n.props?.accessibilityLabel === '의상')?.props
        ?.accessibilityState,
    ).toMatchObject({ selected: true });
    expect(
      nodes(render()).find((n) => n.props?.accessibilityLabel === '내 것만')?.props
        ?.accessibilityState,
    ).toMatchObject({ checked: false });
    controller.dispose();
  },
);

it('keeps one native editor and previews owned choices across catalog tabs before explicit Save', async () => {
  const original = base();
  const value: MyHomeState = {
    ...original,
    ownedItemIds: [...original.ownedItemIds, 'body.chestnut', 'outfit.cloud-bunny'],
  };
  const subject = await setup(value);
  const writes = vi.spyOn(subject.port, 'request');
  const stack = nativeStackSubject(subject.props);
  stack.render();
  subject.controller.open('room');
  const clickTab = (label: string) => {
    const tree = stack.render().tree;
    (tree.find((n) => n.props?.accessibilityLabel === label)!.props!.onPress as () => void)();
  };
  const choose = (id: string) => {
    const list = stack.render().tree.find((n) => n.type === 'FlatList')!;
    const item = (list.props!.data as Array<{ id: string }>).find((i) => i.id === id)!;
    const tile = (list.props!.renderItem as (input: unknown) => Node)({ item });
    (tile.props!.onPress as (id: string) => void)(id);
    return nodes((tile.type as (props: unknown) => unknown)(tile.props));
  };
  const preview = () => stack.render().tree.find((n) => n.type === 'Scene')!;
  clickTab('테마');
  choose('theme.starry-forest');
  expect((preview().props!.selection as any).home.themeId).toBe('theme.starry-forest');
  choose('theme.starry-forest');
  const ownedDraft = subject.controller.snapshot().draft;
  choose('theme.sunny-forest');
  expect(subject.controller.snapshot().tryOnRestore).toEqual(ownedDraft);
  choose('theme.sunny-forest');
  expect(subject.controller.snapshot().tryOnRestore).toEqual(ownedDraft);
  subject.controller.endTryOn();
  expect(subject.controller.snapshot().draft).toEqual(ownedDraft);
  clickTab('다람쥐');
  expect(stack.render().ids).toEqual(['home', 'editor']);
  choose('body.chestnut');
  expect((preview().props!.selection as any).bodyId).toBe('body.chestnut');
  clickTab('의상');
  choose('outfit.cloud-bunny');
  expect((preview().props!.selection as any).outfitId).toBe('outfit.cloud-bunny');
  clickTab('테마');
  expect(stack.render().ids).toEqual(['home', 'editor']);
  expect((preview().props!.selection as any).home.slots.lighting).toBeNull();
  expect((preview().props!.selection as any).bodyId).toBe('body.chestnut');
  expect((preview().props!.selection as any).outfitId).toBe('outfit.cloud-bunny');
  expect(hooks.alerts).not.toHaveBeenCalled();
  expect(writes).not.toHaveBeenCalled();
  expect(subject.controller.snapshot().home?.customization.selection).toEqual(
    value.customization.selection,
  );
  expect(stack.render().policies.get('editor')!.guarded).toBe(true);
  subject.controller.discard();
  subject.controller.open('avatar');
  expect(subject.controller.snapshot().draft).toEqual(value.customization.selection);
  subject.controller.dispose();
});

it('keeps daily and weekly cards separate when Monday shares the same period key', async () => {
  const { ExplorationContent } = await import('./home-content');
  const value = {
    ...base(),
    serverTime: '2026-10-26T00:00:00Z',
    quests: currentQuests('2026-10-26T00:00:00Z'),
  };
  const subject = await setup(value);
  const render = () => {
    hooks.index = 0;
    return nodes(
      ExplorationContent({
        state: subject.controller.snapshot(),
        controller: subject.controller,
        serverNow: Date.parse(value.serverTime),
      }),
    );
  };
  let tree = render();
  expect(tree.some((n) => n.props?.children === '일일 출석')).toBe(true);
  expect(tree.some((n) => n.props?.children === '이번 주 5일 접속')).toBe(false);
  expect(tree.some((n) => n.props?.children === '이전 기간 보상')).toBe(false);
  const weekly = tree.filter((n) => n.props?.accessibilityRole === 'tab')[1]!;
  (weekly.props!.onPress as () => void)();
  tree = render();
  expect(tree.some((n) => n.props?.children === '이번 주 5일 접속')).toBe(true);
  expect(tree.some((n) => n.props?.children === '일일 출석')).toBe(false);
  expect(tree.some((n) => n.props?.children === '이전 기간 보상')).toBe(false);
  subject.controller.dispose();
});

it('offers explicit refresh after a stale rollover read without rewinding or polling', async () => {
  let elapsed=0; const clock=vi.spyOn(performance,'now').mockImplementation(()=>elapsed);
  const stamp='2026-10-26T14:59:58Z';const before={...base(),serverTime:stamp,quests:currentQuests(stamp).map(q=>q.questId==='daily.save'?{...q,status:'CLAIMABLE' as const,progress:q.goal}:q)};
  const subject=await setup(before);const originalRequest=subject.port.request;let reads=0,mutations=0;let resolve!: (value:any)=>void;
  subject.port.request=async (wire, signal)=>{
    if(wire.path===''){reads++;return await new Promise(resolveValue=>{resolve=resolveValue;});}
    if(wire.method!=='GET')mutations++;
    return originalRequest(wire, signal);
  };
  hooks.runEffects=true;
  const landing=()=>{hooks.index=0;const tree=NativeMyHomePage(subject.props);return (tree as any).props.children.find((child:any)=>child?.type?.name==='HomeLanding');};
  try {
    expect(landing().props.rewardAvailable).toBe(true);
    elapsed=2000;expect(landing().props.rewardAvailable).toBe(false);
    await vi.waitFor(()=>expect(reads).toBe(1));
    const delayed={...before,serverTime:'2026-10-26T14:59:59Z'};
    resolve({kind:'response',status:200,bytes:new TextEncoder().encode(JSON.stringify(delayed))});
    await vi.waitFor(()=>expect(subject.controller.snapshot().home?.serverTime).toBe(delayed.serverTime));
    expect(landing().props.rewardAvailable).toBe(false);
    // A distinct mounted page uses the same owner clock rather than restarting elapsed time.
    const previousSlots=hooks.slots;hooks.slots=[];hooks.index=0;
    NativeMyHomePage({...subject.props,page:'quests'});
    expect(subject.controller.serverNow()).toBeGreaterThanOrEqual(Date.parse('2026-10-26T15:00:00Z'));
    hooks.slots=previousSlots;
    expect(landing().props.rewardAvailable).toBe(false);
    await Promise.resolve();expect(reads).toBe(1);expect(mutations).toBe(0);
    const { ExplorationContent } = await import('./home-content');
    const questSlots: unknown[] = [];
    const quests = (pending = false) => {
      const landingSlots = hooks.slots;
      hooks.slots = questSlots;
      hooks.index = 0;
      try {
        return nodes(ExplorationContent({
          state: {...subject.controller.snapshot(), ...(pending ? {mutation: 'pending' as const} : {})},
          controller: subject.controller,
          serverNow: subject.controller.serverNow(),
        }));
      } finally { hooks.slots = landingSlots; }
    };
    const refresh = quests().find(node => node.props?.label === '새로고침')!;
    expect(refresh).toBeDefined();
    expect(quests(true).find(node => node.props?.label === '새로고침')?.props?.disabled).toBe(true);
    const freshStamp = '2026-10-26T15:00:01Z';
    const fresh = {...before, serverTime: freshStamp, quests: currentQuests(freshStamp).map(q =>
      q.questId === 'daily.save' ? {...q, status: 'CLAIMABLE' as const, progress: q.goal} : q)};
    subject.port.request = async (wire, signal) => {
      if (wire.path === '') { reads++; return {kind:'response', status:200, bytes:new TextEncoder().encode(JSON.stringify(fresh))}; }
      if (wire.method !== 'GET') mutations++;
      return originalRequest(wire, signal);
    };
    (refresh.props!.onPress as () => void)();
    await vi.waitFor(() => expect(reads).toBe(2));
    await vi.waitFor(() => expect({phase: subject.controller.snapshot().phase, invalid: subject.controller.snapshot().invalidResponse, time: subject.controller.snapshot().home?.serverTime}).toEqual({phase: 'ready', invalid: false, time: freshStamp}));
    expect(subject.controller.snapshot().home?.quests.filter(q => q.questId.startsWith('daily.'))).toHaveLength(3);
    expect(subject.controller.snapshot().home?.quests.filter(q => q.questId.startsWith('weekly-v2.'))).toHaveLength(3);
    expect(quests().some(node => node.props?.label === '새로고침')).toBe(false);
    expect(landing().props.rewardAvailable).toBe(true);
    expect(quests().some(node => node.props?.accessibilityLabel === `보유 도토리 ${fresh.quests.find(q => q.questId === 'daily.save')!.rewardAmount}`)).toBe(true);
    await Promise.resolve();expect(reads).toBe(2);expect(mutations).toBe(0);
  } finally {subject.controller.dispose();clock.mockRestore();}
});

describe('My Room home and dress-up in English mode', () => {
  // 대신한 `Button`은 받은 `label`을, `Header`는 `title`을 공통 `Text`로 그린다.
  const shown = (tree: unknown) => shownStrings(expandWith(tree, { skip: [] }), { textHosts: ['Text'], translatedProps: ['label', 'title'] });

  it('shows the My Room home in English', async () => {
    const { render, controller } = await setup();
    const korean = shown(render());
    installEnglishMode([englishCopy]);
    const english = shown(render());
    restoreKoreanMode();

    expect(korean).toEqual(expect.arrayContaining(['꾸미기', '방문', '퀘스트']));
    expect(untranslated(english, [])).toEqual([]);
    expect(english).toEqual(expect.arrayContaining(['Dress up', 'Visits', 'Quests', 'Shop', 'Open settings']));
    controller.dispose();
  });

  it('shows squirrel dress-up in English with the catalog names', async () => {
    const { render, controller } = await setup();
    controller.open('avatar');
    const korean = shown(render());
    installEnglishMode([englishCopy]);
    const english = shown(render());
    restoreKoreanMode();

    expect(korean).toEqual(expect.arrayContaining(['테마', '다람쥐', '몸색', '의상', '이 모습으로 저장']));
    expect(untranslated(english, [])).toEqual([]);
    expect(english).toEqual(expect.arrayContaining(['Theme', 'Squirrel', 'Body color', 'Outfit', 'Mine only', 'To my home', 'Acorns you have 100', 'Save this look']));
    controller.dispose();
  });

  it('shows the shop in English', async () => {
    const { render, controller } = await setup();
    controller.open('shop');
    installEnglishMode([englishCopy]);
    const english = shown(render());
    restoreKoreanMode();

    expect(untranslated(english, [])).toEqual([]);
    expect(english).toEqual(expect.arrayContaining(['Acorn shop', 'To my home', 'Acorns you have 100', 'Theme', 'Squirrel', 'Mine only']));
    controller.dispose();
  });
});
