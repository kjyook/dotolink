import { afterEach, describe, expect, it, vi } from 'vitest';

const hooks = vi.hoisted(() => ({ loaded: null as unknown, phase: null as unknown }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  // 랭킹 화면은 불러온 결과를 state로 가진다. 불러오는 중인 초깃값 자리에 준비한 결과를 넣는다.
  useState: (initial: unknown) => {
    const value = typeof initial === 'function' ? (initial as () => unknown)() : initial;
    const kind = value !== null && typeof value === 'object' ? (value as { kind?: unknown }).kind : undefined;
    // 홀짝 화면은 진행 단계를 state로 가진다. 고르는 단계 자리에 준비한 단계를 넣는다.
    if (kind === 'choose' && hooks.phase) return [hooks.phase, () => undefined];
    return [kind === 'loading' && hooks.loaded ? hooks.loaded : value, () => undefined];
  },
  useEffect: () => undefined,
  useRef: (initial: unknown) => ({ current: initial }),
  useCallback: (callback: unknown) => callback,
  useId: () => 'id',
  memo: (component: unknown) => component,
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { announceForAccessibility: () => undefined },
  Animated: { View: 'view', Value: class { setValue() { /* 값은 쓰지 않는다 */ } interpolate() { return 0; } }, loop: () => ({ start: () => undefined, stop: () => undefined }), sequence: () => ({}), timing: () => ({}) },
  Easing: { linear: 0 },
  FlatList: 'flat-list', Pressable: 'pressable', ScrollView: 'scroll', Switch: 'switch', View: 'view',
  StyleSheet: { create: (styles: unknown) => styles, absoluteFill: {}, hairlineWidth: 1 },
}));
vi.mock('expo-image', () => ({ Image: 'image' }));
vi.mock('react-native-svg', () => ({ default: 'svg', Defs: 'defs', LinearGradient: 'gradient', Rect: 'rect', Stop: 'stop' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../../../components/ui', () => ({ Text: 'text', useSquirrelReducedMotion: () => true }));
vi.mock('../model/haptics', () => ({ playHaptic: () => undefined }));
vi.mock('../../my-home', () => ({ useNativeMyHomeRankingAvatar: () => null }));
vi.mock('../assets', () => ({
  PLAYGROUND_ART: new Proxy({}, { get: () => 1 }), PLAYGROUND_UI: new Proxy({}, { get: () => 1 }),
  PLAYGROUND_SQUIRREL: 1, TIER_ART: new Proxy({}, { get: () => 1 }), VILLAGE_BACKDROP: 1,
}));
vi.mock('./page-frame', () => ({ usePlaygroundBack: () => () => undefined }));

import { readPlaygroundState } from '@pinpop/shared/acorn-playground';
import { installEnglishMode, restoreKoreanMode } from '../../../app/english-mode.test-support';
import { countOf, expandWith, shownStrings, untranslated, type ExpandRules } from '../../community-board/english-mode.test-support';
import { englishCopy } from '../copy.en';
import { stateBody } from '../model/playground-test-support';
import type { PlaygroundSession } from '../model/session';
import { translateText } from '../../../components/ui/localization';
import { TIER_LABEL } from '../model/copy';
import { CelebrationScreen } from './celebration';
import { PlaygroundHub } from './hub';
import { OddEvenPage } from './odd-even';
import { RankingsPage } from './rankings';

// 닉네임은 다른 사용자가 정한 값이다. 사전에 있는 문구와 같아도 그대로 보여야 한다.
const NAMES = ['저장됨', '도토리', '설정 닫기', '나'];
const row = (rank: number, displayName: string, isMe = false) => ({ rank, displayName, avatar: null, value: 130 - rank * 10, anonymous: false, isMe });
const ranking = { board: 'LEAGUE', periodKey: '2026-11-16', rows: [row(1, '저장됨'), row(2, '도토리'), row(3, '설정 닫기', true), row(4, '나')], me: { rank: 3, value: 100, hidden: false } };
const state = readPlaygroundState(stateBody({ profile: { displayName: '설정 닫기', rankingVisible: true } }));
const session = { open: () => undefined, setRankingTab: () => undefined, client: {}, signal: () => undefined } as unknown as PlaygroundSession;

const rules: ExpandRules = {
  skip: ['GradientFill', 'Avatar'],
  replace: new Map<unknown, (props: never) => unknown>([
    ['flat-list', (props: { ListHeaderComponent?: unknown; data?: readonly unknown[]; renderItem: (info: { item: unknown; index: number }) => unknown; ListEmptyComponent?: unknown; ListFooterComponent?: unknown }) => [
      props.ListHeaderComponent,
      ...(props.data?.length ? props.data.map((item, index) => props.renderItem({ item, index })) : [props.ListEmptyComponent]),
      props.ListFooterComponent,
    ]],
  ]),
};
const shown = (render: () => unknown) => shownStrings(expandWith(render(), rules), { textHosts: ['text'] });
const both = (render: () => unknown) => {
  const korean = shown(render);
  installEnglishMode([englishCopy]);
  const english = shown(render);
  restoreKoreanMode();
  return { korean, english };
};

afterEach(() => { restoreKoreanMode(); hooks.loaded = null; hooks.phase = null; });

describe('Acorn Playground in English mode', () => {
  it('shows the playground hub in English', () => {
    const hub = both(() => PlaygroundHub({ session, state }));

    expect(untranslated(hub.english, [])).toEqual([]);
    expect(hub.english).toEqual(expect.arrayContaining([
      'Acorn Playground', 'Leaf league, No. 3', 'Leaf league, No. 3, View rankings', '120 acorns', 'Acorn scratch ticket', '2 tickets left',
      'Acorn Ten', '2 rounds left today · Best 42 pts', 'Squirrel Odd or Even', 'Guess where?', '🔒 Opening soon',
      "Acorns can't be bought or sold · View odds and rules ›",
    ]));
    expect(hub.korean).toEqual(expect.arrayContaining(['도토리 놀이터', '잎새 리그 3위', '잎새 리그 3위, 랭킹 보기', '도토리 120개', '남은 복권 2장', '오늘 2판 남음 · 최고 42점']));
  });

  it('shows the league rankings in English and keeps every nickname as written', () => {
    hooks.loaded = { kind: 'ready', ranking };
    const page = both(() => RankingsPage({ session, state, epoch: 1, tab: 'LEAGUE' }));

    expect(untranslated(page.english, NAMES)).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      'Rankings', 'League', 'Acorn rich', 'This week', 'Leaf league · No. 3', 'Weekend reward', 'Tier ladder, now Leaf', 'Sprout', 'Golden',
      'No. 1 저장됨 120 pts', 'No. 3 Me, 설정 닫기 100 pts', 'No. 4 나 90 pts', 'Me (설정 닫기)', 'No. 3', '120 pts', 'Show my name in the rankings',
    ]));
    expect(page.korean).toEqual(expect.arrayContaining(['3위 나, 설정 닫기 100점', '나 (설정 닫기)', '1위 저장됨 120점']));
    // 목록의 닉네임은 영어에서도 한 번씩 그대로 보인다.
    for (const name of ['저장됨', '도토리', '나']) expect(countOf(page.english, name), name).toBe(1);
    // `도토리`는 티어 이름이기도 하다. 티어 사다리의 `도토리`만 `Acorn`으로 바뀐다.
    expect(countOf(page.korean, '도토리')).toBe(2);
    expect(countOf(page.english, 'Acorn')).toBe(1);
    for (const translated of ['Saved', 'Close 설정', 'Me']) expect(page.english, translated).not.toContain(translated);
  });

  it('shows the league chip in English when there is no rank yet', () => {
    const unranked = readPlaygroundState(stateBody({ league: { tier: 'GOLDEN_ACORN', weekKey: '2026-11-16', points: 0, rank: null, groupSize: 18, state: 'ACTIVE', celebration: null } }));
    const hub = both(() => PlaygroundHub({ session, state: unranked }));

    expect(hub.korean).toEqual(expect.arrayContaining(['황금 도토리 리그 -위', '황금 도토리 리그 -위, 랭킹 보기']));
    expect(untranslated(hub.english, [])).toEqual([]);
    expect(hub.english).toEqual(expect.arrayContaining(['Golden acorn league, unranked', 'Golden acorn league, unranked, View rankings']));
  });

  it.each([
    ['PROMOTED', 'Promoted! Branch league'],
    ['DEMOTED', 'Moving to the Branch league'],
    ['STAYED', 'Stayed in the Branch league!'],
  ] as const)('shows the weekly result for %s in English', (outcome, headline) => {
    const celebration = { weekKey: '2026-11-09', previousTier: 'LEAF', newTier: 'BRANCH', outcome, rank: 2, reward: 30, creditStatus: 'PAID' } as never;
    const page = both(() => CelebrationScreen({ celebration, onDone: () => undefined, onLeague: () => undefined }));

    expect(untranslated(page.english, [])).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      "This week's results", headline, 'Finished the Leaf league at No. 2', 'Branch league reward', 'Acorns received',
      'A new league starts every Monday at 0:00 · You compete with 30 players in the same tier',
    ]));
  });

  it('has English for every tier in the phrases the screens build from a tier name', () => {
    installEnglishMode([englishCopy]);
    const built = Object.values(TIER_LABEL).flatMap((tier) => [
      `${tier} 리그`, `승급! ${tier} 리그`, `${tier} 리그로 이동해요`, `${tier} 리그 유지!`, `${tier} 리그 보상`,
      `${tier} 리그를 3위로 마쳤어요`, `${tier} 리그 3위`, `${tier} 리그 -위`, `${tier} 리그 · 3위`, `${tier} 리그 · -위`,
    ]);

    expect(built).toHaveLength(60);
    expect(untranslated(built.map((phrase) => translateText(phrase)), [])).toEqual([]);
  });

  it('uses singular and plural forms and has English for the short win titles', () => {
    installEnglishMode([englishCopy]);

    expect(translateText('홀!')).toBe('Odd!');
    expect(translateText('짝!')).toBe('Even!');
    expect(translateText('시간 끝. 1점, 도토리 1개')).toBe("Time's up. 1 pt, 1 acorn");
    expect(translateText('시간 끝. 42점, 도토리 3개')).toBe("Time's up. 42 pts, 3 acorns");
    expect(translateText('아쉬워요. 숨긴 도토리는 1개였어요')).toBe('Too bad. 1 acorn was hidden');
    expect(translateText('아쉬워요! 숨긴 도토리는 7개였어요')).toBe('Too bad! 7 acorns were hidden');
    expect(translateText('홀! 맞혔어요. 숨긴 도토리는 1개, 20개를 받았어요')).toBe('Odd! You got it. 1 acorn was hidden, and you got 20');
    expect(translateText('남은 시간 1초')).toBe('1 second left');
    expect(translateText('더블업 1번 했어요, 최대 3번')).toBe('Doubled up 1 time, 3 at most');
  });

  it('shows an Odd or Even win in English, with the guess as the title', () => {
    const chain = { chainId: '22222222-2222-4222-8222-222222222222', round: 1, chainAmount: 20, choiceExpiresAt: '2099-01-01T00:00:00Z', doubleUpAllowed: true, blockedReason: null };
    hooks.phase = { kind: 'won', chain, outcome: { outcome: 'WIN', guess: 'EVEN', revealedCount: 8, credited: 20 } };
    const page = both(() => OddEvenPage({ session, state }));

    expect(page.korean).toEqual(expect.arrayContaining(['짝!', '더블업! 홀', '더블업! 짝']));
    expect(untranslated(page.english, [])).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      'Even!', 'The squirrel hid 8 acorns', 'Double up', 'Take 20 and finish', 'Double up! Odd', 'Double up! Even', 'Play for 40',
      'If you miss the double up, you lose the 20 you just won',
    ]));
  });

  it('shows the Odd or Even betting screen in English', () => {
    const page = both(() => OddEvenPage({ session, state }));

    expect(untranslated(page.english, [])).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      'Squirrel Odd or Even', 'Are the hidden acorns odd or even?', 'Acorns to bet', 'Bet 10 acorns', 'Odd', 'Even', '1, 3, 5, 7 or 9', '2, 4, 6, 8 or 10',
      'Double if you guess right · 49% chance to win · double up 3 times at most',
    ]));
  });
});
