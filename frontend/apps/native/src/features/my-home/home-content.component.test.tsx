vi.mock('./assets/verified-artwork', () => ({ VerifiedArtworkImage: 'Image' }));
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createDefaultMyHomeSelection,
  MY_HOME_STARTER_ITEM_IDS,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS, type MyHomeState, type MyHomeQuest } from '@pinpop/shared/my-home-economy';

const hooks = vi.hoisted(() => ({
  index: 0,
  dirty: false,
  os: 'android',
  slots: [] as unknown[],
  effects: [] as (() => void)[],
  cleanups: new Map<number, (() => void) | void>(),
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useContext: () => false,
  useState: (initial: unknown) => {
    const index = hooks.index++;
    if (!(index in hooks.slots)) hooks.slots[index] = initial;
    return [hooks.slots[index], (next: unknown) => {
      if (!Object.is(hooks.slots[index], next)) { hooks.slots[index] = next; hooks.dirty = true; }
    }];
  },
  useRef: (value: unknown) => {
    const index = hooks.index++;
    hooks.slots[index] ??= { current: value };
    return hooks.slots[index];
  },
  useEffect: (effect: () => (() => void) | void, deps: unknown[]) => {
    const index = hooks.index++;
    const previous = hooks.slots[index] as unknown[] | undefined;
    if (!previous || deps.some((value, i) => !Object.is(value, previous[i]))) {
      hooks.slots[index] = deps;
      hooks.effects.push(() => {
        hooks.cleanups.get(index)?.();
        hooks.cleanups.set(index, effect());
      });
    }
  },
}));
vi.mock('react-native', () => ({
  Modal: 'Modal',
  Animated: { View: 'View', Value: class {
    constructor(public value: number) {}
    setValue(value: number) { this.value = value; }
    interpolate(config: unknown) { return config; }
  } },
  View: 'View',
  ScrollView: 'ScrollView',
  Pressable: 'Pressable',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ fontScale: 1 }),
  Platform: {
    get OS() {
      return hooks.os;
    },
  },
}));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ bottom: 0 }) }));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./assets', () => ({
  getMyHomeBundleAsset: () => 1,
  getMyHomeThumbnail: () => 'thumb',
}));
vi.mock('./home-ui', () => ({
  HomeAction: 'HomeAction',
  HomeCoin: 'HomeCoin',
  HomeMoney: 'HomeMoney',
  HomeNotice: 'HomeNotice',
  HomeProgress: 'HomeProgress',
  HomeStatus: 'HomeStatus',
  homeStyles: {},
  homeColors: {},
}));
import { FeedbackModal } from '../../components/ui/feedback-modal';
import { PurchaseDialog, QuestCard } from './home-content';
import { NativeMyHomeController } from './home-controller';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { shownStrings, untranslated } from '../community-board/english-mode.test-support';
import { englishCopy } from './copy.en';

type Node = { type?: unknown; props?: Record<string, unknown> };
function nodes(value: unknown): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!value || typeof value !== 'object') return [];
  const node = value as Node;
  return [node, ...nodes(node.props?.children)];
}
const frames = new Map<number, FrameRequestCallback>();
function flushFrames() {
  const pending = [...frames.values()];
  frames.clear();
  pending.forEach((callback) => callback(0));
}
function setup() {
  const controller = new NativeMyHomeController(7, {
    currentEpoch: () => 7,
    newId: async () => 'b1f4548c-0f1d-4e31-b273-000000000001',
    request: async () => ({ kind: 'transport' }),
    readRecentVisits: async () => ({ kind: 'unavailable' }),
    readCounts: async () => null,
  });
  const home: MyHomeState = {
    serverTime: '2026-10-04T00:00:00Z',
    catalogVersion: 'my-home-v4',
    economyVersion: 'acorn-v1',
    customization: { revision: 0, selection: createDefaultMyHomeSelection() },
    wallet: { balance: 1000 },
    ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest'],
    quests: [],
    syncPending: false,
    syncPendingReason: 'NONE',
  };
  const focus = vi.fn();
  const render = (): ReturnType<typeof FeedbackModal> => {
    hooks.index = 0;
    hooks.dirty = false;
    const dialog = PurchaseDialog({
      state: { ...controller.snapshot(), home, offers: MY_HOME_OFFERS },
      controller,
      onDismiss: focus,
    });
    const modal = FeedbackModal(dialog.props);
    hooks.effects.splice(0).forEach((effect) => effect());
    return hooks.dirty ? render() : modal;
  };
  return { controller, focus, render, home };
}
beforeEach(() => {
  hooks.index = 0;
  hooks.os = 'android';
  hooks.slots = [];
  hooks.effects = [];
  hooks.cleanups.clear();
  frames.clear();
  let id = 0;
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    frames.set(++id, callback);
    return id;
  });
  vi.stubGlobal('cancelAnimationFrame', (frame: number) => frames.delete(frame));
});
describe('purchase dialog focus restoration', () => {
  it.each(['cancel', 'system Back'] as const)(
    'restores Android focus after %s without relying on iOS onDismiss',
    (action) => {
      const { controller, focus, render } = setup();
      expect(render().props.visible).toBe(false);
      flushFrames();
      expect(focus).not.toHaveBeenCalled();
      controller.confirmPurchase('theme.sunny-forest');
      const opened = render();
      expect(opened.props.visible).toBe(true);
      expect(opened.props.animationType).toBe('none');
      if (action === 'system Back') opened.props.onRequestClose();
      else
        (
          nodes(opened).find((node) => node.props?.label === '취소')!.props!.onPress as () => void
        )();
      const closed = render();
      expect(closed.type).toBe('Modal');
      expect(closed.props.visible).toBe(false);
      expect(focus).not.toHaveBeenCalled();
      flushFrames();
      expect(focus).toHaveBeenCalledOnce();
      render();
      flushFrames();
      expect(focus).toHaveBeenCalledOnce();
      controller.dispose();
    },
  );
  it('keeps the iOS modal mounted until its dismissal callback can restore focus', () => {
    hooks.os = 'ios';
    const { controller, focus, render } = setup();
    render();
    controller.confirmPurchase('theme.sunny-forest');
    render().props.onRequestClose();
    const closed = render();
    expect(closed.type).toBe('Modal');
    expect(closed.props.visible).toBe(false);
    flushFrames();
    expect(focus).not.toHaveBeenCalled();
    closed.props.onDismiss();
    expect(focus).toHaveBeenCalledOnce();
    controller.dispose();
  });
  it.each(['reopen', 'unmount'] as const)(
    'cancels pending Android focus when the dialog owner must %s',
    (action) => {
      const { controller, focus, render } = setup();
      render();
      controller.confirmPurchase('theme.sunny-forest');
      render().props.onRequestClose();
      render();
      if (action === 'reopen') {
        controller.confirmPurchase('theme.sunny-forest');
        render();
      } else hooks.cleanups.forEach((cleanup) => cleanup?.());
      flushFrames();
      expect(focus).not.toHaveBeenCalled();
      controller.dispose();
    },
  );
});

describe('quest reward actions', () => {
  const quest: MyHomeQuest = {
    questId: 'daily.check-in',
    periodKey: '1970-01-01',
    progress: 1,
    goal: 1,
    rewardAmount: 20,
    status: 'CLAIMABLE',
    claimUntil: null,
  };
  it.each([
    ['daily.save', '장소 저장'],
    ['daily.visit', '장소 방문'],
    ['weekly-v2.save', '10곳 저장'],
    ['weekly-v2.visit', '3곳 방문하기'],
  ] as const)('labels %s without changing its claim identity or reward', (questId, title) => {
    const { controller, home } = setup();
    const claim = vi.spyOn(controller, 'claim').mockResolvedValue();
    const item = { ...quest, questId };
    const tree = nodes(
      QuestCard({
        quest: item,
        state: { ...controller.snapshot(), home },
        controller,
        serverNow: 0,
      }),
    );
    expect(tree.some((node) => node.props?.children === title)).toBe(true);
    expect(tree.find((node) => node.type === 'HomeMoney')?.props?.amount).toBe(item.rewardAmount);
    (tree.find((node) => node.props?.label === '보상 받기')!.props!.onPress as () => void)();
    expect(claim).toHaveBeenCalledExactlyOnceWith(item);
    controller.dispose();
  });
  it('claims the authoritative quest and keeps progress visible in every reward state', () => {
    const { controller, home } = setup();
    const claim = vi.spyOn(controller, 'claim').mockResolvedValue();
    const state = { ...controller.snapshot(), home };
    for (const status of ['CLAIMABLE', 'CLAIMED', 'IN_PROGRESS', 'EXPIRED'] as const) {
      const item = { ...quest, status };
      const tree = nodes(QuestCard({ quest: item, state, controller, serverNow: 0 }));
      expect(tree.find((n) => n.type === 'HomeProgress')?.props).toMatchObject({
        progress: 1,
        goal: 1,
      });
      const action = tree.find((n) => n.props?.label === '보상 받기');
      if (status === 'CLAIMABLE') {
        expect(action?.props?.disabled).toBe(false);
        (action!.props!.onPress as () => void)();
        expect(claim).toHaveBeenCalledWith(item);
      } else expect(action).toBeUndefined();
    }
    expect(claim).toHaveBeenCalledOnce();
    controller.dispose();
  });
  it('keeps claim blocked while synchronizing, pending or invalid and removes an expired claim action', () => {
    const { controller, home } = setup();
    const base = { ...controller.snapshot(), home };
    const states = [
      { ...base, mutation: 'pending' as const },
      { ...base, refreshFailed: true },
      { ...base, invalidResponse: true },
      {
        ...base,
        home: { ...home, syncPending: true, syncPendingReason: 'BALANCE_LIMIT' as const },
      },
    ];
    for (const state of states) {
      const tree = nodes(QuestCard({ quest, state, controller, serverNow: 0 }));
      expect(tree.find((n) => n.props?.label === '보상 받기')?.props?.disabled).toBe(true);
    }
    const expired = nodes(
      QuestCard({
        quest: { ...quest, claimUntil: '2026-10-13T00:00:00Z' },
        state: base,
        controller,
        serverNow: Date.parse('2026-10-13T00:00:00Z'),
      }),
    );
    expect(expired.some((n) => n.props?.label === '보상 받기')).toBe(false);
    expect(expired.some((n) => n.props?.children === '기간 종료')).toBe(true);
    controller.dispose();
  });
});

describe('quests and purchases in English mode', () => {
  // `HomeAction`은 받은 `label`을 공통 `Text`로 그리는 버튼이다. 이 테스트에서는 host로 대신한다.
  const shown = (tree: unknown) => shownStrings(tree, { textHosts: ['Text'], translatedProps: ['label'] });
  const quest: MyHomeQuest = { questId: 'daily.check-in', periodKey: '1970-01-01', progress: 1, goal: 1, rewardAmount: 20, status: 'CLAIMABLE', claimUntil: null };

  it('shows a quest card in English', () => {
    const { controller, home } = setup();
    const card = () => shown(QuestCard({ quest, state: { ...controller.snapshot(), home }, controller, serverNow: 0 }));
    const korean = card();
    installEnglishMode([englishCopy]);
    const english = card();
    restoreKoreanMode();

    expect(korean).toEqual(expect.arrayContaining(['일일 출석', '보상 받기', '도토리 20 받기']));
    expect(untranslated(english, [])).toEqual([]);
    expect(english).toEqual(expect.arrayContaining(['Daily check-in', '1 / 1 time', 'Claim reward', 'Get 20 acorns']));
    controller.dispose();
  });

  it('asks to buy an item by its English name instead of the Korean name and particle', () => {
    installEnglishMode([englishCopy]);
    const { controller, render } = setup();
    // `theme.sunny-forest`의 화면 이름은 `숲속 온실`이고 질문은 `숲속 온실을 구매할까요?`다.
    controller.confirmPurchase('theme.sunny-forest');
    const strings = shown(render());
    restoreKoreanMode();

    expect(untranslated(strings, [])).toEqual([]);
    expect(strings).toEqual(expect.arrayContaining([
      'Buy Forest greenhouse?', 'It is added to your items. Wearing and saving are separate choices.', 'Item price', 'My acorns', 'Acorns left after buying', 'Cancel',
    ]));
    controller.dispose();
  });
});
