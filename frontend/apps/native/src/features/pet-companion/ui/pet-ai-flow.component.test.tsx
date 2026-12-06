import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const env = vi.hoisted(() => ({ reduced: false, announcements: [] as string[], modalMounts: 0 }));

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
    // Counts Modal instances: every talk phase must reuse one Modal (a swapped iOS Modal can strand an invisible one).
    Modal: ({ visible, children }: { visible: boolean; children: unknown }) => {
      const React = require('react') as typeof import('react');
      React.useEffect(() => { env.modalMounts += 1; }, []);
      return visible ? children : null;
    },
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
import type { PetAiPort, PetAiRequest, PetAiWire } from '../model/pet-ai';
import { createPetPreferencesStore } from '../model/pet-preferences';
import type { PetDataPort } from '../model/pet-data-port';
import { PetCompanionHost, type PetCompanionHostProps } from './pet-companion-host';
import { PET_AI_PROVIDER_NOTE, PET_PRIVACY_LINK_LABEL, PET_PRIVACY_UNAVAILABLE, PET_REFUND_NOTE } from './pet-sheets';

const mounts: ReturnType<typeof mountReact>[] = [];
beforeEach(() => {
  env.reduced = false;
  env.announcements.length = 0;
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
  vi.setSystemTime(Date.parse('2026-11-21T03:00:00Z'));
});
afterEach(() => { mounts.splice(0).forEach((mount) => mount.unmount()); vi.useRealTimers(); });

const textOf = (node: HostNode): string => node.type === '#text' ? String(node.props.text) : node.children.map(textOf).join('');
const flushAsync = async (view: ReturnType<typeof mountReact>) => {
  for (let i = 0; i < 8; i += 1) {
    await new Promise<void>((resolve) => setImmediate(resolve));
    view.flush();
  }
};

const ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const ID2 = '1f8fad5b-d9cb-469f-a165-70867728950e';
const bytes = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
const reply = (status: number, value: unknown): PetAiWire => ({ kind: 'response', status, bytes: bytes(value) });
const quota = (balance = 128, used = 3, kstDate = '2026-11-21') => reply(200, {
  schemaVersion: 'pet-quota.v1', kstDate, price: 10, dailyLimit: 10, used, inFlight: false, balance, resetsAt: `${kstDate}T15:00:00Z`,
});
const base = (requestId = ID) => ({ schemaVersion: 'pet-interpretation.v1', policyVersion: 'pet-intent-v1', requestId, kstDate: '2026-11-21', dailyLimit: 10 });
const understood = (requestId = ID) => reply(200, {
  ...base(requestId), outcome: 'UNDERSTOOD', intent: 'SEARCH_LIBRARY',
  slots: { time: null, category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 }, period: null, visit: null },
  charge: { status: 'CHARGED', amount: 10 }, balance: 118, used: 4,
});
const notUnderstood = (requestId = ID) => reply(200, {
  ...base(requestId), outcome: 'NOT_UNDERSTOOD', intent: null, slots: null,
  charge: { status: 'REFUNDED', amount: 0, reason: 'NOT_UNDERSTOOD', refundBlocked: null }, balance: 128, used: 4,
});
/** A free-tier miss: the rule tier cannot read it, so the pet answers the cliff (squirrel-pet-companion R7). */
const MISS = '성수에 조용히 책 읽을 북카페 있어?';

type Script = (request: PetAiRequest) => PetAiWire | Promise<PetAiWire>;
function aiPort(script: Script, ids = [ID, ID2], privacy: () => Promise<'opened' | 'unavailable'> = async () => 'opened') {
  const requests: PetAiRequest[] = [];
  const port: PetAiPort = {
    owner: 1,
    request: vi.fn(async (request: PetAiRequest) => { requests.push(request); return script(request); }),
    newRequestId: vi.fn(async () => ids.shift() ?? ID2),
    currentEpoch: () => 1,
    openPrivacyPolicy: vi.fn(privacy),
  };
  return { port, requests, posts: () => requests.filter((request) => request.method === 'POST') };
}

async function setup(ai: PetAiPort | null, overrides: Partial<PetCompanionHostProps> = {}) {
  const store = createPetPreferencesStore({ getItem: async () => JSON.stringify({}), setItem: async () => undefined });
  await store.load();
  const data: PetDataPort = {
    now: () => Date.now(),
    readLibrary: vi.fn(async () => ({
      rows: [{ cardId: 'c1', displayName: '숲속 북카페', address: '서울 성동구', categoryLabel: '카페', lastSavedAt: '2026-01-01T00:00:00Z', executionStatus: 'PENDING' as const }],
      nextCursor: null,
      activeTotal: 1,
    })),
    readPins: vi.fn(async () => ({ pins: [], nextCursor: null })),
    readRecentVisits: vi.fn(async () => ({ total: 0, visits: [] })),
    sampleLocation: vi.fn(async () => null),
  };
  const props: PetCompanionHostProps = {
    eligible: true, ownerKey: '1', bottomBand: 140, data, ai, extractionRows: [], entryPending: null, seedEvent: null,
    preferences: store, onOpenNotifications: vi.fn(), onOpenResult: vi.fn(), onOpenShareGuide: vi.fn(),
    onSelectRoute: vi.fn(), onScheduleSeed: vi.fn(), ...overrides,
  };
  const view = mountReact();
  mounts.push(view);
  view.render(<PetCompanionHost {...props} />);
  await flushAsync(view);
  const find = (testID: string) => view.all().find((node) => node.props.testID === testID);
  const byLabel = (label: string) => view.all().find((node) => node.props.accessibilityLabel === label);
  const settle = () => flushAsync(view);
  const press = async (testID: string) => { (find(testID)!.props.onPress as () => void)(); await settle(); };
  const openTalk = async () => {
    const pan = find('pet-avatar')!.props.panConfig as { onPanResponderGrant: () => void; onPanResponderRelease: () => void };
    pan.onPanResponderGrant(); pan.onPanResponderRelease(); await settle();
    (byLabel('다람쥐에게 말 걸기')!.props.onPress as () => void)();
    await settle();
  };
  const say = async (text: string) => {
    (find('pet-talk-input')!.props.onChangeText as (value: string) => void)(text);
    await settle();
    (find('pet-talk-input')!.props.onSubmitEditing as () => void)();
    await settle();
  };
  const askCard = () => view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith('pet-card-ask:'));
  const rerender = (next: Partial<PetCompanionHostProps>) => { Object.assign(props, next); view.render(<PetCompanionHost {...props} />); };
  return { view, props, data, find, byLabel, settle, press, openTalk, say, askCard, rerender };
}

describe('confirm-sheet Gemini notice (pet-ai-gemini-notice AC1·AC2)', () => {
  it('shows the notice and the policy link after the refund note only on the confirm sheet, and the link never posts', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : understood()));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-provider-note')).toBeUndefined();
    expect(t.find('pet-ai-privacy-link')).toBeUndefined();
    await t.press('pet-ai-offer');
    expect(PET_AI_PROVIDER_NOTE).toBe('‘10개 쓰고 찾기’를 누르면 질문 문장이 AI 해석을 위해 Google Gemini로 전송돼요. 기기 위치·계정 정보는 보내지 않아요.');
    const confirm = textOf(t.find('pet-ai-confirm-sheet')!);
    expect(confirm.indexOf(PET_REFUND_NOTE)).toBeGreaterThanOrEqual(0);
    expect(confirm.indexOf(PET_AI_PROVIDER_NOTE)).toBeGreaterThan(confirm.indexOf(PET_REFUND_NOTE));
    expect(confirm.indexOf(PET_PRIVACY_LINK_LABEL)).toBeGreaterThan(confirm.indexOf(PET_AI_PROVIDER_NOTE));
    expect(t.find('pet-ai-privacy-link')!.props.accessibilityRole).toBe('link');
    await t.press('pet-ai-privacy-link');
    expect(ai.port.openPrivacyPolicy).toHaveBeenCalledTimes(1);
    expect(ai.posts()).toHaveLength(0);
    expect(ai.port.newRequestId).not.toHaveBeenCalled();
    expect(textOf(t.find('pet-ai-confirm-sheet')!)).toContain('118');
    expect(t.find('pet-ai-privacy-error')).toBeUndefined();
    await t.press('pet-ai-confirm');
    expect(ai.posts()).toEqual([{ method: 'POST', path: '/api/v1/pet/interpretations', body: JSON.stringify({ requestId: ID, text: MISS }) }]);
    expect(t.find('pet-ai-provider-note')).toBeUndefined();
  });

  it('stays on the sheet with an inline note when the policy cannot open; confirming still posts once', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : understood()), [ID, ID2], async () => 'unavailable');
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-privacy-link');
    expect(textOf(t.find('pet-ai-privacy-error')!)).toBe(PET_PRIVACY_UNAVAILABLE);
    expect(t.find('pet-ai-privacy-error')!.props.accessibilityLiveRegion).toBe('polite');
    expect(t.find('pet-ai-confirm-sheet')).toBeDefined();
    expect(ai.posts()).toHaveLength(0);
    expect(ai.port.newRequestId).not.toHaveBeenCalled();
    await t.press('pet-ai-confirm');
    expect(ai.posts()).toHaveLength(1);
  });

  it('clears the inline note once the confirm sheet is left and opened again', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : understood()), [ID, ID2], async () => 'unavailable');
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-privacy-link');
    expect(t.find('pet-ai-privacy-error')).toBeDefined();
    (t.byLabel('괜찮아요')!.props.onPress as () => void)();
    await t.settle();
    expect(t.find('pet-ai-confirm-sheet')).toBeUndefined();
    await t.press('pet-ai-offer');
    expect(t.find('pet-ai-confirm-sheet')).toBeDefined();
    expect(t.find('pet-ai-privacy-error')).toBeUndefined();
  });
});

describe('paid pet step (squirrel-pet-ai-questions AC4)', () => {
  it('shows no paid surface without the port: the free cliff stays exactly as before', async () => {
    const t = await setup(null);
    await t.openTalk();
    expect(t.find('pet-acorn-balance')).toBeUndefined();
    await t.say(MISS);
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('아직 그건 잘 몰라요');
    expect(t.find('pet-ai-offer')).toBeUndefined();
  });

  it('offers AI under the cliff, confirms the charge first and only then posts once with the same id (Figma 03→04→05→06)', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : understood()));
    const t = await setup(ai.port);
    await t.openTalk();
    // Figma 03: reading the balance never charges.
    expect(textOf(t.find('pet-acorn-balance')!)).toContain('128');
    expect(textOf(t.find('pet-acorn-balance')!)).toContain('7 / 10');
    await t.say(MISS);
    const mountsAtCliff = env.modalMounts;
    expect(textOf(t.find('pet-ai-offer')!)).toBe('AI에게 물어보기(도토리 10개)');
    // R1: never taken automatically.
    expect(ai.posts()).toHaveLength(0);
    await t.press('pet-ai-offer');
    const confirm = textOf(t.find('pet-ai-confirm-sheet')!);
    expect(confirm).toContain('도토리 10개 쓸까요?');
    expect(confirm).toContain(MISS);
    expect(confirm).toContain('지금 128개에서 10개가 빠져요');
    expect(confirm).toContain('118');
    expect(confirm).toContain('7 / 10');
    expect(confirm).toContain('못 알아들으면 도토리를 돌려드려요');
    expect(ai.posts()).toHaveLength(0);
    expect(env.modalMounts).toBe(mountsAtCliff);
    const mountsBeforeConfirm = env.modalMounts;
    await t.press('pet-ai-confirm');
    expect(ai.posts()).toEqual([{ method: 'POST', path: '/api/v1/pet/interpretations', body: JSON.stringify({ requestId: ID, text: MISS }) }]);
    // Cliff → confirm → checking → closed all ran inside the same Modal instance.
    expect(env.modalMounts).toBe(mountsBeforeConfirm);
    expect(t.find('pet-talk-sheet')).toBeUndefined();
    vi.advanceTimersByTime(1200);
    await t.settle();
    // The sanitized answer runs the free SEARCH_LIBRARY handler with the region span as `q`.
    expect(t.data.readLibrary).toHaveBeenLastCalledWith(expect.objectContaining({ category: 'CAFE', q: '성수' }), expect.anything());
    expect(textOf(t.askCard()!)).toContain('1곳을 찾았어요');
    (t.askCard()!.props.onPress as () => void)();
    await t.settle();
    // R6: the judgement trace names the AI step and the charge.
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('(AI · 도토리 10개 사용)');
  });

  it('answers a refund as a refund and says the acorns came back', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : notUnderstood()));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(textOf(t.askCard()!)).toContain('도토리 10개는 돌려드렸어요');
    (t.askCard()!.props.onPress as () => void)();
    await t.settle();
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('(AI · 도토리를 돌려드렸어요)');
  });

  it('sends a short balance to the acorn sheet and from there to My Page quests without posting', async () => {
    const ai = aiPort(() => quota(3));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    const sheet = textOf(t.find('pet-ai-insufficient-sheet')!);
    expect(sheet).toContain('도토리가 조금 더 필요해요.');
    expect(sheet).toContain('퀘스트에서 도토리 모으기');
    await t.press('pet-ai-collect');
    expect(t.props.onSelectRoute).toHaveBeenCalledWith('me');
    expect(ai.posts()).toHaveLength(0);
  });

  it('opens the acorn sheet on a 402 from the question too', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : reply(402, { code: 'INSUFFICIENT_ACORNS', retryable: false, balance: 4, price: 10 })));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    expect(textOf(t.find('pet-ai-insufficient-sheet')!)).toContain('지금 도토리가 4개 있어요');
    expect(t.askCard()).toBeUndefined();
  });

  it('hides the offer for the rest of the KST day after a 429', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : reply(429, { code: 'PET_DAILY_LIMIT', retryable: false, resetsAt: '2026-11-21T15:00:00Z' })));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(textOf(t.askCard()!)).toContain('오늘은 AI에게 더 물어볼 수 없어요');
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeUndefined();
    // 00:00 KST is 15:00Z: the offer returns the next day.
    vi.setSystemTime(Date.parse('2026-11-21T15:00:01Z'));
    (t.byLabel('닫기')!.props.onPress as () => void)();
    await t.settle();
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeDefined();
  });

  it('hides the offer for the owner epoch after a 503 and shows it again for the next owner', async () => {
    const ai = aiPort(() => reply(503, { code: 'PET_UNAVAILABLE', retryable: true }));
    const t = await setup(ai.port);
    await t.openTalk();
    expect(t.find('pet-acorn-balance')).toBeUndefined();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeUndefined();
    const next = aiPort(() => quota());
    t.rerender({ ownerKey: '2', ai: next.port });
    await t.settle();
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeDefined();
  });

  it('keeps the same request id and body for "다시 확인" when the result is unknown, never retrying by itself', async () => {
    let first = true;
    const ai = aiPort((request) => {
      if (request.method === 'GET') return quota();
      if (first) { first = false; return { kind: 'transport', outcomeUnknown: true }; }
      return understood();
    });
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    expect(textOf(t.find('pet-ai-unknown-sheet')!)).toContain('다시 확인');
    vi.advanceTimersByTime(60_000);
    await t.settle();
    expect(ai.posts()).toHaveLength(1);
    await t.press('pet-ai-recheck');
    expect(ai.posts()).toHaveLength(2);
    expect(ai.posts()[1]).toEqual(ai.posts()[0]);
    expect(ai.port.newRequestId).toHaveBeenCalledOnce();
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(textOf(t.askCard()!)).toContain('1곳을 찾았어요');
  });

  it.each([
    ['QUESTION_IN_PROGRESS', reply(409, { code: 'QUESTION_IN_PROGRESS', retryable: true })],
    ['PET_UNAVAILABLE after sending', reply(503, { code: 'PET_UNAVAILABLE', retryable: true })],
  ])('offers "다시 확인" with the same id for %s', async (_name, answer) => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : answer));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    expect(textOf(t.find('pet-ai-unknown-sheet')!)).toContain(_name === 'QUESTION_IN_PROGRESS' ? '아직 찾는 중이에요' : '결과를 아직 받지 못했어요');
    await t.press('pet-ai-recheck');
    expect(ai.posts().map((request) => request.method === 'POST' && request.body)).toEqual([
      JSON.stringify({ requestId: ID, text: MISS }), JSON.stringify({ requestId: ID, text: MISS }),
    ]);
  });

  it('hides the offer for a server without pet routes (bare 404) like a 503', async () => {
    const ai = aiPort(() => reply(404, ''));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeUndefined();
    expect(ai.posts()).toHaveLength(0);
  });

  it('tells an offline quota read to check the connection without charging', async () => {
    const ai = aiPort(() => ({ kind: 'transport', outcomeUnknown: false }));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('인터넷 연결을 확인해 주세요');
    expect(ai.posts()).toHaveLength(0);
  });

  it('drops the conversation and the kept request id when the owner changes', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : { kind: 'transport', outcomeUnknown: true }));
    const t = await setup(ai.port);
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
    expect(t.find('pet-ai-unknown-sheet')).toBeDefined();
    t.rerender({ ownerKey: '2', ai: aiPort(() => quota()).port });
    await t.settle();
    expect(t.find('pet-ai-unknown-sheet')).toBeUndefined();
    expect(t.find('pet-talk-sheet')).toBeUndefined();
  });
});

describe('new-place recommendation handoff (pet-ai-recommend-handoff AC2)', () => {
  /** A recorded pet-intent-v2 answer: "성수" is the question span (0..2), no coordinates. */
  const recommendNew = (requestId = ID) => reply(200, {
    ...base(requestId), policyVersion: 'pet-intent-v2', outcome: 'UNDERSTOOD', intent: 'RECOMMEND_NEW',
    slots: { time: null, category: 'FOOD', region: { kind: 'SPAN', start: 0, end: 2 }, period: null, visit: null },
    charge: { status: 'CHARGED', amount: 10 }, balance: 118, used: 4,
  });
  const card = (t: Awaited<ReturnType<typeof setup>>, prefix: string) =>
    t.view.all().find((node) => typeof node.props.testID === 'string' && node.props.testID.startsWith(`pet-card-${prefix}`));
  const askAi = async (t: Awaited<ReturnType<typeof setup>>) => {
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    await t.press('pet-ai-confirm');
  };

  it('fills the recommendation input with a PLACE_QUERY seed and says so, posting only the question', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : recommendNew()));
    const t = await setup(ai.port, { recommendationHandoff: true });
    await askAi(t);
    expect(t.props.onScheduleSeed).toHaveBeenCalledTimes(1);
    expect(t.props.onScheduleSeed).toHaveBeenCalledWith({ kind: 'PLACE_QUERY', key: expect.any(String), query: MISS, region: '성수', plannedForDate: null });
    const handoff = textOf(card(t, 'info:recommend-handoff:')!);
    expect(handoff).toContain('추천 입력을 채워 뒀어요');
    expect(handoff).toContain('일정 탭에서 ‘추천받기’를 눌러 주세요 · 도토리 10개 사용');
    expect(t.askCard()).toBeUndefined();
    expect(ai.posts()).toHaveLength(1);
    expect(t.data.sampleLocation).not.toHaveBeenCalled();
    // R4: the card opens the answer with the judgement trace (AI step, `새 장소 추천`, the charge).
    (card(t, 'info:recommend-handoff:')!.props.onPress as () => void)();
    await t.settle();
    const sheet = textOf(t.find('pet-talk-sheet')!);
    expect(sheet).toContain('추천 입력을 채워 뒀어요. 일정 탭에서 ‘추천받기’를 눌러 주세요.');
    expect(sheet).toContain('이렇게 이해했어요: 새 장소 추천 · 맛집 · 성수 (AI · 도토리 10개 사용)');
    expect(t.props.onScheduleSeed).toHaveBeenCalledTimes(1);
    expect(ai.posts()).toHaveLength(1);
  });

  it('replaces the handoff card with the busy card when another draft is open', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : recommendNew()));
    const t = await setup(ai.port, { recommendationHandoff: true });
    await askAi(t);
    const seed = (t.props.onScheduleSeed as ReturnType<typeof vi.fn>).mock.calls[0]![0] as { key: string };
    t.rerender({ seedEvent: { key: seed.key, status: 'busy' } });
    await t.settle();
    expect(textOf(card(t, `info:draft-busy:${seed.key}`)!)).toContain('작성 중인 일정이 있어요');
    expect(card(t, 'info:recommend-handoff:')).toBeUndefined();
  });

  it('falls back to unvisited saved places with the reason when the input cannot open', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : recommendNew()));
    const t = await setup(ai.port, { recommendationHandoff: false });
    await askAi(t);
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(t.props.onScheduleSeed).not.toHaveBeenCalled();
    expect(t.data.readLibrary).toHaveBeenLastCalledWith(expect.objectContaining({ execution: 'PENDING', category: 'FOOD', q: null }), expect.anything());
    expect(textOf(t.askCard()!)).toContain('1곳을 찾았어요');
    (t.askCard()!.props.onPress as () => void)();
    await t.settle();
    const sheet = textOf(t.find('pet-talk-sheet')!);
    expect(sheet).toContain('새 장소 추천은 지금 열 수 없어서 저장한 지 오래된 순으로 골랐어요');
    expect(sheet).toContain('이렇게 이해했어요: 새 장소 추천 · 맛집 · 성수 (AI · 도토리 10개 사용)');
  });

  it('says both are unavailable when there is no unvisited saved place either', async () => {
    const ai = aiPort((request) => (request.method === 'GET' ? quota() : recommendNew()));
    const t = await setup(ai.port);
    (t.data.readLibrary as ReturnType<typeof vi.fn>).mockImplementation(async () => ({ rows: [], nextCursor: null, activeTotal: 1 }));
    await askAi(t);
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(textOf(t.askCard()!)).toContain('새 장소 추천은 지금 열 수 없고, 아직 안 가본 저장 장소도 없어요');
  });
});
