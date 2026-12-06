import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const env = vi.hoisted(() => ({ reduced: false, announcements: [] as string[] }));

vi.mock('react-native', () => {
  class Value {
    value: number;
    constructor(value: number) { this.value = value; }
    setValue(value: number) { this.value = value; }
    stopAnimation() {}
    interpolate() { return this; }
  }
  class ValueXY {
    value: { x: number; y: number };
    constructor(value: { x: number; y: number }) { this.value = value; }
    setValue(value: { x: number; y: number }) { this.value = value; }
    stopAnimation() {}
    getTranslateTransform() { return [{ translateX: this.value.x }, { translateY: this.value.y }]; }
  }
  const finished = () => ({ start(done?: (result: { finished: boolean }) => void) { done?.({ finished: true }); }, stop() {} });
  const curve = (value: number) => value;
  return {
    View: 'view',
    Pressable: 'button',
    ScrollView: 'scroll',
    Switch: 'switch',
    TextInput: 'input',
    KeyboardAvoidingView: 'keyboard',
    Modal: ({ visible, children }: { visible: boolean; children: unknown }) => (visible ? children : null),
    StyleSheet: { create: (value: unknown) => value, absoluteFill: {}, hairlineWidth: 1 },
    Platform: { OS: 'ios' },
    AppState: { currentState: 'active', addEventListener: () => ({ remove() {} }) },
    AccessibilityInfo: { announceForAccessibility: (text: string) => env.announcements.push(text) },
    useWindowDimensions: () => ({ width: 360, height: 740, fontScale: 1 }),
    Animated: {
      View: 'animated-view',
      Value,
      ValueXY,
      Text: 'animated-text',
      spring: finished,
      timing: finished,
      delay: finished,
      sequence: finished,
      loop: finished,
    },
    Easing: { bezier: () => curve, inOut: () => curve, out: () => curve, ease: curve, quad: curve, linear: curve },
    PanResponder: { create: (config: unknown) => ({ panHandlers: { panConfig: config } }) },
  };
});
vi.mock('expo-image', () => ({ Image: 'image' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }) }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: { getItem: async () => null, setItem: async () => undefined } }));
vi.mock('../../../components/ui', () => ({ Text: 'text', useSquirrelReducedMotion: () => env.reduced }));
vi.mock('../../../components/ui/dp-icon', () => ({ DpIcon: 'icon' }));
vi.mock('./pet-assets', () => ({
  PET_POSES: ['idle', 'blink', 'lifted', 'sleeping', 'acorn', 'excited', 'petted', 'alert', 'thinking', 'greeting'],
  PET_SPRITES: { idle: 1, blink: 2, lifted: 3, sleeping: 4, acorn: 5, excited: 6, petted: 7, alert: 8, thinking: 9, greeting: 10 },
  PET_PEEK_IMAGE: 11,
}));

import { mountReact, type HostNode } from '../../app-launch/react-mount.test-support';
import { createPetPreferencesStore, type PetPreferencesStore } from '../model/pet-preferences';
import type { PetDataPort } from '../model/pet-data-port';
import { PetCompanionHost, type PetCompanionHostProps } from './pet-companion-host';

type PanConfig = {
  onPanResponderGrant: () => void;
  onPanResponderMove: (event: unknown, move: { dx: number; dy: number; vx: number }) => void;
  onPanResponderRelease: () => void;
};

const mounts: ReturnType<typeof mountReact>[] = [];
beforeEach(() => {
  env.reduced = false;
  env.announcements.length = 0;
  // React schedules renders with setImmediate; only the component's own clocks are faked.
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
  vi.setSystemTime(Date.parse('2026-11-20T03:00:00Z'));
});
afterEach(() => { mounts.splice(0).forEach((mount) => mount.unmount()); vi.useRealTimers(); });

const textOf = (node: HostNode): string => node.type === '#text' ? String(node.props.text) : node.children.map(textOf).join('');
const flushAsync = async (view: ReturnType<typeof mountReact>) => {
  for (let i = 0; i < 6; i += 1) {
    await new Promise<void>((resolve) => setImmediate(resolve));
    view.flush();
  }
};

async function setup(overrides: Partial<PetCompanionHostProps> = {}, stored: Record<string, unknown> = {}) {
  const store: PetPreferencesStore = createPetPreferencesStore({ getItem: async () => JSON.stringify(stored), setItem: async () => undefined });
  await store.load();
  const data: PetDataPort = {
    now: () => Date.parse('2026-11-20T03:00:00Z'),
    readLibrary: vi.fn(async () => ({
      rows: [{ cardId: 'c1', displayName: '숲속 카페', address: '서울 성동구', categoryLabel: '카페', lastSavedAt: '2026-01-01T00:00:00Z', executionStatus: 'PENDING' as const }],
      nextCursor: null,
      activeTotal: 1,
    })),
    readPins: vi.fn(async () => ({ pins: [], nextCursor: null })),
    readRecentVisits: vi.fn(async () => ({ total: 0, visits: [] })),
    sampleLocation: vi.fn(async () => null),
  };
  const props: PetCompanionHostProps = {
    eligible: true,
    ownerKey: '1',
    bottomBand: 140,
    data,
    extractionRows: [],
    entryPending: null,
    seedEvent: null,
    preferences: store,
    onOpenNotifications: vi.fn(),
    onOpenResult: vi.fn(),
    onOpenShareGuide: vi.fn(),
    onSelectRoute: vi.fn(),
    onScheduleSeed: vi.fn(),
    ...overrides,
  };
  const view = mountReact();
  mounts.push(view);
  view.render(<PetCompanionHost {...props} />);
  await flushAsync(view);
  const find = (testID: string) => view.all().find((node) => node.props.testID === testID);
  const byLabel = (label: string) => view.all().find((node) => node.props.accessibilityLabel === label);
  const pan = () => (find('pet-avatar')!.props.panConfig as PanConfig);
  const settle = () => flushAsync(view);
  const tap = async () => { pan().onPanResponderGrant(); pan().onPanResponderRelease(); await settle(); };
  const rerender = (next: Partial<PetCompanionHostProps>) => { Object.assign(props, next); view.render(<PetCompanionHost {...props} />); };
  return { view, props, data, store, find, byLabel, pan, tap, rerender, settle };
}

describe('PetCompanionHost', () => {
  it('renders only on eligible root screens and when the user keeps it on', async () => {
    const hidden = await setup({ eligible: false });
    expect(hidden.find('pet-layer')).toBeUndefined();
    const off = await setup({}, { enabled: false });
    expect(off.find('pet-layer')).toBeUndefined();
    const on = await setup();
    expect(on.find('pet-avatar')).toBeDefined();
    // First appearance waves hello (prototype init) before settling into idle.
    expect(on.find('pet-sprite-greeting')).toBeDefined();
  });

  it('opens the bar on tap and answers the unvisited chip from existing reads, then hands the places to the schedule editor', async () => {
    const t = await setup();
    await t.tap();
    expect(t.find('pet-bar')).toBeDefined();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-talk-sheet')).toBeDefined();
    (t.find('pet-chip-unvisited')!.props.onPress as () => void)();
    await flushAsync(t.view);
    // The pet closes the sheet and carries the question off: progress card → done card (Figma 05→06).
    expect(t.find('pet-talk-sheet')).toBeUndefined();
    const askCard = () => t.view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith('pet-card-ask:'));
    expect(textOf(askCard()!)).toContain('찾아보는 중…');
    expect(t.find('pet-working-ring')).toBeDefined();
    vi.advanceTimersByTime(1200);
    await flushAsync(t.view);
    expect(textOf(askCard()!)).toContain('1곳을 찾았어요');
    expect(t.find('pet-working-ring')).toBeUndefined();
    (askCard()!.props.onPress as () => void)();
    await t.settle();
    const sheet = textOf(t.find('pet-talk-sheet')!);
    expect(sheet).toContain('숲속 카페');
    expect(sheet).toContain('저장한 지 오래된 순으로 골랐어요');
    expect(sheet).toContain('이렇게 이해했어요: 안 가본 곳 추천 (버튼)');
    const schedule = t.view.all().find((node) => node.type === 'button' && textOf(node) === '일정에 담기')!;
    (schedule.props.onPress as () => void)();
    await t.settle();
    expect(t.props.onScheduleSeed).toHaveBeenCalledWith({
      kind: 'COURSE_FROM_PLACES',
      key: expect.any(String),
      places: [{ cardId: 'c1', displayName: '숲속 카페', address: '서울 성동구' }],
    });
    expect(t.find('pet-talk-sheet')).toBeUndefined();
  });

  it('gives a slow answer its full 10 seconds as a done card instead of inheriting the progress time', async () => {
    const t = await setup();
    let release: (() => void) | null = null;
    const original = t.data.readLibrary;
    const slow: PetDataPort['readLibrary'] = (query, signal) =>
      new Promise((resolve) => { release = () => resolve(original(query, signal)); });
    (t.data as { readLibrary: PetDataPort['readLibrary'] }).readLibrary = vi.fn(slow);
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-unvisited')!.props.onPress as () => void)();
    await flushAsync(t.view);
    const askCard = () => t.view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith('pet-card-ask:'));
    vi.advanceTimersByTime(15_000);
    await flushAsync(t.view);
    expect(textOf(askCard()!)).toContain('찾아보는 중…');
    release!();
    await flushAsync(t.view);
    vi.advanceTimersByTime(1000);
    await flushAsync(t.view);
    expect(textOf(askCard()!)).toContain('1곳을 찾았어요');
    vi.advanceTimersByTime(8000);
    await flushAsync(t.view);
    expect(askCard()).toBeDefined();
    vi.advanceTimersByTime(3000);
    await flushAsync(t.view);
    expect(askCard()).toBeUndefined();
  });

  it('drops the empty-library card once a finished extraction leaves the library non-empty', async () => {
    let total = 0;
    const t = await setup();
    (t.data as { readLibrary: PetDataPort['readLibrary'] }).readLibrary = vi.fn(async () => ({ rows: [], nextCursor: null, activeTotal: total }));
    t.rerender({ eligible: false });
    await t.settle();
    t.rerender({ eligible: true });
    await t.settle();
    expect(t.find('pet-card-info:empty-library')).toBeDefined();
    total = 1;
    t.rerender({ extractionRows: [{ jobId: 'j', status: 'READY', unread: false, title: '링크', label: '', action: 'NONE' }] });
    await t.settle();
    expect(t.find('pet-card-info:empty-library')).toBeUndefined();
  });

  it('makes the hidden-state peek a full 44pt target without relying on clipped hitSlop', async () => {
    const t = await setup({}, { hidden: true });
    const slot = t.find('pet-peek-slot')!;
    expect(((slot.props.style as unknown[])[0] as { width: number }).width).toBeGreaterThanOrEqual(44);
    const peek = t.find('pet-peek')!;
    expect((peek.props.style as { width: number }).width).toBeGreaterThanOrEqual(44);
    expect(peek.props.hitSlop).toBeUndefined();
  });

  it('opts every pressable out of NativeWind so callback styles keep their surfaces', async () => {
    const t = await setup();
    await t.tap();
    const buttons = () => t.view.all().filter((node) => node.type === 'button');
    expect(buttons().length).toBeGreaterThan(0);
    expect(buttons().every((node) => node.props.cssInterop === false)).toBe(true);
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-unvisited')!.props.onPress as () => void)();
    await flushAsync(t.view);
    expect(buttons().every((node) => node.props.cssInterop === false)).toBe(true);
  });

  it('keeps the open talk sheet and its input while eligibility drops under the keyboard', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    // App's eligibility follows the navigation bar, which hides while the software keyboard is up.
    t.rerender({ eligible: false });
    await t.settle();
    expect(t.find('pet-talk-sheet')).toBeDefined();
    expect(t.find('pet-talk-input')).toBeDefined();
    expect(t.find('pet-avatar')).toBeUndefined();
    (t.byLabel('닫기')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-layer')).toBeUndefined();
  });

  it('answers a rule cliff without any request', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    const calls = (t.data.readLibrary as ReturnType<typeof vi.fn>).mock.calls.length;
    (t.find('pet-talk-input')!.props.onChangeText as (text: string) => void)('심심해');
    await t.settle();
    (t.find('pet-talk-input')!.props.onSubmitEditing as () => void)();
    await flushAsync(t.view);
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('아직 그건 잘 몰라요');
    expect((t.data.readLibrary as ReturnType<typeof vi.fn>).mock.calls.length).toBe(calls);
  });

  it('turns a day plan into a schedule seed without reading anything', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-weekend')!.props.onPress as () => void)();
    await t.settle();
    expect(t.props.onScheduleSeed).toHaveBeenCalledWith({ kind: 'DAY_QUERY', key: expect.any(String), query: '이번 주말 일정 짜줘', plannedForDate: '2026-11-21' });
  });

  it('hides to a static peek and comes back when the peek is tapped', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('더보기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-setting-hide')!.props.onPress as () => void)();
    await t.settle();
    await t.settle();
    expect(t.find('pet-avatar')).toBeUndefined();
    expect(t.find('pet-peek')).toBeDefined();
    expect(t.store.getSnapshot().value.hidden).toBe(true);
    (t.find('pet-peek')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-avatar')).toBeDefined();
  });

  it('rests until the next KST day', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('더보기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-setting-rest')!.props.onPress as () => void)();
    await t.settle();
    expect(textOf(t.find('pet-bubble')!)).toContain('잘자');
    vi.advanceTimersByTime(1500);
    await t.settle();
    expect(t.store.getSnapshot().value.restUntil).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(t.find('pet-peek')).toBeDefined();
    // Staying in the foreground across KST midnight brings the pet back by itself.
    vi.advanceTimersByTime(24 * 3_600_000);
    await t.settle();
    expect(t.find('pet-peek')).toBeUndefined();
    expect(t.find('pet-avatar')).toBeDefined();
  });

  it('shows extraction and entry cards, routes taps, and never marks them read on display', async () => {
    const t = await setup({
      extractionRows: [
        { jobId: 'job-1', status: 'READY', unread: true, title: '인스타 링크', label: '장소를 골라주세요', action: 'RESULT' },
        { jobId: 'job-2', status: 'PROCESSING', unread: true, title: '네이버 링크', label: '', action: 'NONE' },
      ],
      entryPending: { count: 2, revision: 'job-1:2', candidate: true },
    });
    expect(t.find('pet-card-done:job-1')).toBeDefined();
    expect(t.find('pet-card-progress:job-2')).toBeDefined();
    expect(t.find('pet-card-entry:job-1:2')).toBeDefined();
    expect(t.props.onOpenResult).not.toHaveBeenCalled();
    expect(env.announcements).toContain('확인할 결과 2건이 있어요. 눌러서 알림에서 확인해요');
    (t.find('pet-card-entry:job-1:2')!.props.onPress as () => void)();
    expect(t.props.onOpenNotifications).toHaveBeenCalledTimes(1);
    (t.find('pet-card-done:job-1')!.props.onPress as () => void)();
    expect(t.props.onOpenResult).toHaveBeenCalledWith('job-1');
  });

  it('shows the schedule-saved card only for its own seed', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-weekend')!.props.onPress as () => void)();
    await t.settle();
    const key = (t.props.onScheduleSeed as ReturnType<typeof vi.fn>).mock.calls[0]![0].key as string;
    t.rerender({ seedEvent: { key: 'someone-else', status: 'created' } });
    await t.settle();
    expect(t.view.all().some((node) => textOf(node) === '일정에 담겼어요')).toBe(false);
    t.rerender({ seedEvent: { key, status: 'created' } });
    await t.settle();
    expect(t.find(`pet-card-done:schedule:${key}`)).toBeDefined();
  });

  it('lifts after 320ms, keeps the drag inside the safe area and remembers the drop', async () => {
    const t = await setup();
    t.pan().onPanResponderGrant();
    vi.advanceTimersByTime(320);
    await t.settle();
    expect(t.find('pet-sprite-lifted')).toBeDefined();
    t.pan().onPanResponderMove({}, { dx: -2000, dy: -2000, vx: 0 });
    t.pan().onPanResponderRelease();
    await t.settle();
    // Dropped at the top-left corner, it settles 14pt down (prototype landing) and says so.
    const stored = t.store.getSnapshot().value.position!;
    expect(stored.x).toBe(0);
    expect(stored.y).toBeGreaterThan(0);
    expect(stored.y).toBeLessThan(0.1);
    expect(textOf(t.find('pet-bubble')!)).toContain('여기 좋다');
    expect(t.find('pet-bar')).toBeUndefined();
  });

  it('treats a long press without movement as a tap', async () => {
    const t = await setup();
    t.pan().onPanResponderGrant();
    vi.advanceTimersByTime(400);
    t.pan().onPanResponderRelease();
    await t.settle();
    expect(t.find('pet-bar')).toBeDefined();
    expect(t.store.getSnapshot().value.position).toBeNull();
  });

  it('hops on a tap, tickles on a triple tap and greets on first appearance', async () => {
    const t = await setup();
    vi.advanceTimersByTime(700);
    await t.settle();
    expect(textOf(t.find('pet-bubble')!)).toContain('나 여기 있어');
    await t.tap();
    expect(t.find('pet-bar')).toBeDefined();
    await t.tap();
    await t.tap();
    expect(textOf(t.find('pet-bubble')!)).toContain('간지러워');
  });

  it('gathers expired cards under the bell and says so when there is nothing', async () => {
    const t = await setup();
    await t.tap();
    (t.byLabel('알림 펼치기')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-card-info:no-notes')).toBeDefined();
    (t.byLabel('알림 접기')!.props.onPress as () => void)();
    await t.settle();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-unvisited')!.props.onPress as () => void)();
    await flushAsync(t.view);
    vi.advanceTimersByTime(1200);
    await flushAsync(t.view);
    const askKey = () => t.view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith('pet-card-ask:'));
    expect(askKey()).toBeDefined();
    vi.advanceTimersByTime(11_000);
    await flushAsync(t.view);
    expect(askKey()).toBeUndefined();
    await t.tap();
    const bell = t.view.all().find((node) => /^알림 (\d+개 )?펼치기$/.test(String(node.props.accessibilityLabel ?? '')))!;
    expect(bell.props.accessibilityLabel).toBe('알림 1개 펼치기');
    (bell.props.onPress as () => void)();
    await t.settle();
    expect(askKey()).toBeDefined();
    expect(t.view.all().some((node) => typeof node.props.accessibilityLabel === 'string' && node.props.accessibilityLabel.endsWith('닫기') && node.type === 'button')).toBe(true);
  });

  it('lets a progress card be cleared from the bell list without touching the job', async () => {
    const t = await setup({
      extractionRows: [{ jobId: 'job-2', status: 'PROCESSING', unread: true, title: '네이버 링크', label: '', action: 'NONE' }],
    });
    await t.tap();
    const bell = t.view.all().find((node) => /^알림 (\d+개 )?펼치기$/.test(String(node.props.accessibilityLabel ?? '')))!;
    (bell.props.onPress as () => void)();
    await t.settle();
    (t.byLabel('네이버 링크 닫기')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-card-progress:job-2')).toBeUndefined();
    expect(t.props.onOpenNotifications).not.toHaveBeenCalled();
  });

  it('anchors the bar to a pet restored from a saved spot, not to the default right edge', async () => {
    const t = await setup({}, { position: { x: 0, y: 0.5 } });
    await t.tap();
    const style = (t.find('pet-bar')!.props.style as readonly unknown[]).flat() as { left?: number }[];
    const left = style.reduce<number | undefined>((found, entry) => (entry && typeof entry.left === 'number' ? entry.left : found), undefined);
    expect(left).toBe(12);
  });

  it('closes the bar when tapping elsewhere', async () => {
    const t = await setup();
    await t.tap();
    expect(t.find('pet-bar')).toBeDefined();
    (t.find('pet-dismiss-catcher')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-bar')).toBeUndefined();
  });

  it('uses the static first frame with Reduced Motion', async () => {
    env.reduced = true;
    const t = await setup();
    const sprite = t.view.all().find((node) => node.type === 'image')!;
    expect(sprite.props.autoplay).toBe(false);
    await t.tap();
    // Poses still switch, just without motion: the tap shows the petted frame at once.
    expect(t.find('pet-sprite-petted')).toBeDefined();
    expect(t.view.all().find((node) => node.type === 'image')!.props.autoplay).toBe(false);
    // Entrances are immediate: the bar is fully there without waiting for a spring (R3).
    const entrance = (node: { props: Record<string, unknown> }) =>
      ((node.props.style as unknown[])[2] as { opacity: { value: number } }).opacity.value;
    expect(entrance(t.find('pet-bar')!)).toBe(1);
  });

  it('still falls asleep after 12 seconds under Reduced Motion, as an instant posture switch', async () => {
    env.reduced = true;
    const t = await setup();
    vi.advanceTimersByTime(12_500);
    await t.settle();
    expect(t.find('pet-sprite-sleeping')).toBeDefined();
    expect(t.view.all().find((node) => node.type === 'image')!.props.autoplay).toBe(false);
  });

  it('gives every bar button at least a 44pt touch target', async () => {
    const t = await setup();
    await t.tap();
    for (const label of ['다람쥐에게 말 걸기', '더보기']) {
      const button = t.byLabel(label)!;
      const style = (button.props.style as (state: { pressed: boolean }) => unknown[])({ pressed: false })[0] as { height: number };
      const slop = button.props.hitSlop as { top: number; bottom: number };
      expect(style.height + slop.top + slop.bottom).toBeGreaterThanOrEqual(44);
    }
  });

  it('shows cards and the peek at once with Reduced Motion', async () => {
    env.reduced = true;
    const t = await setup({ entryPending: { count: 1, revision: 'job-1:1', candidate: true } });
    const opacity = (node: { props: Record<string, unknown> }) => (node.props.style as { opacity: { value: number } }).opacity.value;
    expect(opacity(t.find('pet-card-enter-entry:job-1:1')!)).toBe(1);
    const hidden = await setup({}, { hidden: true });
    const slot = hidden.find('pet-peek-slot')!;
    expect(((slot.props.style as unknown[])[1] as { transform: { translateX: { value: number } }[] }).transform[0]!.translateX.value).toBe(1);
  });

  it('shows the speech bubble without scale or fade under Reduced Motion', async () => {
    env.reduced = true;
    const t = await setup();
    vi.advanceTimersByTime(700);
    await t.settle();
    const bubble = t.find('pet-bubble')!;
    expect(textOf(bubble)).toContain('나 여기 있어');
    const styles = (bubble.props.style as unknown[]).filter(Boolean) as Record<string, unknown>[];
    expect(styles.some((style) => 'transform' in style || 'opacity' in style)).toBe(false);
  });

  it('keeps the collapsed card stack inside a short viewport and folds the rest into +N', async () => {
    const rows = ['a', 'b', 'c'].map((id) => ({ jobId: id, status: 'READY', unread: true, title: `링크 ${id}`, label: '장소를 골라주세요', action: 'RESULT' as const }));
    // 740pt window, 100pt top band, 360pt bottom band: room for one card and the +N row.
    const t = await setup({ bottomBand: 360, extractionRows: rows }, { position: { x: 1, y: 0.5 } });
    const visible = ['a', 'b', 'c'].filter((id) => t.find(`pet-card-done:${id}`));
    expect(visible).toEqual(['a']);
    expect(t.byLabel('알림 2개 더 있음')).toBeDefined();
    const stack = t.find('pet-card-stack')!;
    const box = (stack.props.style as unknown[])[1] as { top: number; maxHeight: number };
    expect(box.top).toBeGreaterThanOrEqual(100);
    expect(box.top + 61 + 20).toBeLessThanOrEqual(740 - 360);
    // Even shorter: one card still shows, and the +N row drops rather than spilling into the top band.
    const tight = await setup({ bottomBand: 380, extractionRows: rows }, { position: { x: 1, y: 0.5 } });
    expect(['a', 'b', 'c'].filter((id) => tight.find(`pet-card-done:${id}`))).toEqual(['a']);
    expect(tight.byLabel('알림 2개 더 있음')).toBeUndefined();
    expect(((tight.find('pet-card-stack')!.props.style as unknown[])[1] as { top: number }).top).toBeGreaterThanOrEqual(100);
    // About 190pt above (three cards are 183pt) and nothing to fold: no +N row is reserved, all cards show.
    const exact = await setup({ bottomBand: 120, extractionRows: rows }, { position: { x: 1, y: 0.461 } });
    expect(['a', 'b', 'c'].filter((id) => exact.find(`pet-card-done:${id}`))).toEqual(['a', 'b', 'c']);
    expect(textOf(exact.find('pet-card-stack')!)).not.toContain('+');
  });

  it('hides both the trace and the why line when the trace is turned off', async () => {
    const t = await setup({}, { showTrace: false });
    await t.tap();
    (t.byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await t.settle();
    (t.find('pet-chip-unvisited')!.props.onPress as () => void)();
    await flushAsync(t.view);
    vi.advanceTimersByTime(1200);
    await flushAsync(t.view);
    const askCard = t.view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith('pet-card-ask:'))!;
    (askCard.props.onPress as () => void)();
    await t.settle();
    const sheet = textOf(t.find('pet-talk-sheet')!);
    expect(sheet).toContain('숲속 카페');
    expect(sheet).not.toContain('오래된 순으로 골랐어요');
    expect(sheet).not.toContain('이렇게 이해했어요');
  });

  it('springs the bar in when motion is allowed', async () => {
    const t = await setup();
    await t.tap();
    // The mocked spring never advances, so the entrance value stays at its start.
    expect(((t.find('pet-bar')!.props.style as unknown[])[2] as { opacity: { value: number } }).opacity.value).toBe(0);
  });
});
