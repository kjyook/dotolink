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
import { NativePetRequester, type NativePetRequest, type NativePetResponse } from '../../auth/pet-request';
import type { PrivateJsonResponse } from '../../auth/my-home-request';
import type { PetAiPort } from '../model/pet-ai';
import { createPetPreferencesStore } from '../model/pet-preferences';
import type { PetDataPort } from '../model/pet-data-port';
import { PetCompanionHost, type PetCompanionHostProps } from './pet-companion-host';
import recorded from './pet-ai-recorded-http.fixture.json';

/**
 * Closure AC8 replay (`squirrel-pet-ai-questions` AC10). The bodies, statuses and headers were answered by the real
 * backend composition on V59 (`PetAiClosureHttpIntegrationTest`, which fails when this fixture drifts from the server).
 * Here they come back through auth's real `NativePetRequester` over a fake `fetch`, into the pet client, the talk
 * controller and the handlers of the real `PetCompanionHost`.
 */
type Exchange = Readonly<{
  request: Readonly<{ method: 'GET' | 'POST'; path: string; body?: string }>;
  status: number;
  headers: Readonly<Record<string, string>>;
  body: string;
}>;
const EXCHANGES = recorded.exchanges as unknown as Readonly<Record<'quota' | 'understood' | 'notUnderstood' | 'preDispatchRefund' | 'dailyLimit', Exchange>>;
const ORIGIN = 'https://api.pinpop.test';
const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
/** The free-tier miss the backend test asked with every recorded question. */
const MISS = '성수에 조용히 책 읽을 북카페 있어?';
const requestIdOf = (exchange: Exchange) => (JSON.parse(exchange.request.body!) as { requestId: string }).requestId;

const mounts: ReturnType<typeof mountReact>[] = [];
beforeEach(() => {
  env.reduced = false;
  env.announcements.length = 0;
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
  // The fixture day: kstDate 2026-11-21, 12:00 KST.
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

/** Answers only a request the backend recorded: the quota GET, or a POST whose exact body the server received. */
function recordedServer(posts: readonly Exchange[]) {
  const calls: { method: string; url: string; body?: string; headers: Record<string, string> }[] = [];
  const fetch = vi.fn(async (url: string, init: RequestInit) => {
    calls.push({ method: String(init.method), url, ...(typeof init.body === 'string' ? { body: init.body } : {}), headers: init.headers as Record<string, string> });
    const exchange = init.method === 'GET' ? EXCHANGES.quota : posts.find((candidate) => candidate.request.body === init.body);
    if (!exchange || url !== `${ORIGIN}${exchange.request.path}`) throw new Error(`unrecorded request ${String(init.method)} ${url}`);
    return new Response(exchange.body, { status: exchange.status, headers: { ...exchange.headers, 'Content-Length': String(new TextEncoder().encode(exchange.body).byteLength) } });
  });
  return { fetch, calls, posts: () => calls.filter((call) => call.method === 'POST') };
}

/**
 * App's port (`App.tsx`): auth's requester behind `requestPet`, which for a signed-in owner of the current epoch passes a
 * reply through, reports a sent POST's transport failure as `outcomeUnknown` and an auth problem as `auth-required`.
 */
function appPort(server: ReturnType<typeof recordedServer>, ids: string[]): PetAiPort {
  const requester = new NativePetRequester({ apiOrigin: ORIGIN, fetch: server.fetch as unknown as typeof globalThis.fetch });
  const toWire = (request: NativePetRequest, signal: AbortSignal, response: PrivateJsonResponse): NativePetResponse => {
    if (response.kind === 'auth') return { kind: 'auth-required' };
    if (response.kind === 'transport') return { kind: 'transport', outcomeUnknown: request.method === 'POST' && !signal.aborted };
    return response;
  };
  return {
    owner: 1,
    request: async (request, signal) => toWire(request, signal, await requester.request(TOKEN, request, signal)),
    newRequestId: async () => ids.shift() ?? '9f8fad5b-d9cb-469f-a165-70867728950e',
    currentEpoch: () => 1,
    openPrivacyPolicy: async () => 'opened',
  };
}

async function setup(ai: PetAiPort) {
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
    onSelectRoute: vi.fn(), onScheduleSeed: vi.fn(),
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
  const ask = async () => {
    await openTalk();
    await say(MISS);
    await press('pet-ai-offer');
    await press('pet-ai-confirm');
    vi.advanceTimersByTime(1200);
    await settle();
  };
  return { data, find, settle, press, openTalk, say, askCard, ask };
}

describe('recorded backend replay through the Native production composition (squirrel-pet-ai-questions AC10)', () => {
  it('records the backend answers it replays', () => {
    expect(recorded.source).toContain('PetAiClosureHttpIntegrationTest');
    expect(EXCHANGES.quota.request).toEqual({ method: 'GET', path: '/api/v1/pet/quota' });
    for (const name of ['understood', 'notUnderstood', 'preDispatchRefund', 'dailyLimit'] as const) {
      expect(JSON.parse(EXCHANGES[name].request.body!)).toEqual({ requestId: requestIdOf(EXCHANGES[name]), text: MISS });
    }
  });

  it('keeps the free tier free: a rule-tier question and the cliff send no pet POST', async () => {
    const server = recordedServer([EXCHANGES.understood]);
    const t = await setup(appPort(server, [requestIdOf(EXCHANGES.understood)]));
    await t.openTalk();
    expect(textOf(t.find('pet-acorn-balance')!)).toContain('100');
    expect(textOf(t.find('pet-acorn-balance')!)).toContain('10 / 10');
    await t.say('성수 카페 찾아줘');
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(t.data.readLibrary).toHaveBeenLastCalledWith(expect.objectContaining({ category: 'CAFE', q: '성수' }), expect.anything());
    await t.openTalk();
    await t.say(MISS);
    expect(textOf(t.find('pet-ai-offer')!)).toBe('AI에게 물어보기(도토리 10개)');
    expect(server.posts()).toHaveLength(0);
    // Each opened talk reads the quota; reading never charges.
    expect(server.calls.length).toBeGreaterThan(0);
    expect(server.calls.every((call) => call.method === 'GET' && call.url === `${ORIGIN}/api/v1/pet/quota`)).toBe(true);
  });

  it('confirms, posts the recorded question once and shows the AI step through the free handler (UNDERSTOOD)', async () => {
    const server = recordedServer([EXCHANGES.understood]);
    const t = await setup(appPort(server, [requestIdOf(EXCHANGES.understood)]));
    await t.openTalk();
    await t.say(MISS);
    await t.press('pet-ai-offer');
    const confirm = textOf(t.find('pet-ai-confirm-sheet')!);
    expect(confirm).toContain('지금 100개에서 10개가 빠져요');
    expect(confirm).toContain('90');
    expect(server.posts()).toHaveLength(0);
    await t.press('pet-ai-confirm');
    expect(server.posts()).toHaveLength(1);
    expect(server.posts()[0]!.body).toBe(EXCHANGES.understood.request.body);
    expect(server.posts()[0]!.headers).toMatchObject({ Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json', 'X-PinPop-Pet-Intent-Version': 'pet-intent-v2' });
    vi.advanceTimersByTime(1200);
    await t.settle();
    expect(t.data.readLibrary).toHaveBeenLastCalledWith(expect.objectContaining({ category: 'CAFE', q: '성수' }), expect.anything());
    expect(textOf(t.askCard()!)).toContain('1곳을 찾았어요');
    (t.askCard()!.props.onPress as () => void)();
    await t.settle();
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('(AI · 도토리 10개 사용)');
  });

  it('answers the recorded NOT_UNDERSTOOD refund as a refund', async () => {
    const server = recordedServer([EXCHANGES.notUnderstood]);
    const t = await setup(appPort(server, [requestIdOf(EXCHANGES.notUnderstood)]));
    await t.ask();
    expect(server.posts().map((call) => call.body)).toEqual([EXCHANGES.notUnderstood.request.body]);
    expect(textOf(t.askCard()!)).toContain('도토리 10개는 돌려드렸어요');
    (t.askCard()!.props.onPress as () => void)();
    await t.settle();
    expect(textOf(t.find('pet-talk-sheet')!)).toContain('(AI · 도토리를 돌려드렸어요)');
  });

  it('answers the recorded pre-dispatch failure as a refund', async () => {
    const server = recordedServer([EXCHANGES.preDispatchRefund]);
    const t = await setup(appPort(server, [requestIdOf(EXCHANGES.preDispatchRefund)]));
    await t.ask();
    expect(server.posts().map((call) => call.body)).toEqual([EXCHANGES.preDispatchRefund.request.body]);
    expect(textOf(t.askCard()!)).toContain('도토리 10개는 돌려드렸어요');
  });

  it('answers the recorded 429 with the daily limit and hides the offer', async () => {
    const server = recordedServer([EXCHANGES.dailyLimit]);
    const t = await setup(appPort(server, [requestIdOf(EXCHANGES.dailyLimit)]));
    await t.ask();
    expect(server.posts().map((call) => call.body)).toEqual([EXCHANGES.dailyLimit.request.body]);
    expect(textOf(t.askCard()!)).toContain('오늘은 AI에게 더 물어볼 수 없어요');
    await t.openTalk();
    await t.say(MISS);
    expect(t.find('pet-ai-offer')).toBeUndefined();
  });
});
