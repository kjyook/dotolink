import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: unknown) => [typeof initial === 'function' ? (initial as () => unknown)() : initial, () => undefined],
  useEffect: () => undefined,
  useRef: (initial: unknown) => ({ current: initial }),
}));
vi.mock('react-native', () => ({
  Pressable: 'pressable', View: 'view', ScrollView: 'scroll', StyleSheet: { create: (styles: unknown) => styles, absoluteFill: {} },
  useWindowDimensions: () => ({ fontScale: 1, width: 390, height: 844 }),
}));
vi.mock('expo-image', () => ({ Image: 'image' }));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('./home-ui', () => ({ HomeAction: 'home-action', HomeNotice: 'home-notice', HomeChevron: 'home-chevron', homeStyles: {}, homeColors: {} }));

import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { countOf, expandWith, shownStrings, untranslated } from '../community-board/english-mode.test-support';
import { englishCopy } from './copy.en';
import type { MyHomeSnapshot, NativeMyHomeController } from './home-controller';
import { MY_HOME_CATALOG } from '@pinpop/shared/my-home-customization';
import { translateText } from '../../components/ui/localization';
import { roomItemName } from './home-art';
import { myRoomToastMessage } from './home-toast';
import { RecentVisitsContent } from './home-visits';

// 장소 이름은 콘텐츠다. 다른 화면의 UI 문구와 같아도 그대로 보여야 한다.
const visit = (visitId: string, displayName: string, visitedAt: string) => ({ visitId, cardId: `card-${visitId}`, displayName, visitedAt });
const state = {
  recentVisitsPhase: 'ready', countsPhase: 'ready', counts: { visited: 1234, saved: 5678 },
  recentVisits: { totalVisitCount: 1234, visits: [visit('1', '저장됨', '2026-11-03T05:30:00Z'), visit('2', '설정 닫기', '2026-11-04T10:05:00Z')] },
} as unknown as MyHomeSnapshot;
const controller = { refreshActivity: async () => undefined } as unknown as NativeMyHomeController;
const shown = () => shownStrings(
  expandWith(RecentVisitsContent({ state, controller, onOpenCard: () => undefined }), { skip: ['SquirrelPaw'] }),
  // 대신한 `home-action`과 `home-notice`는 받은 `label`·`title`을 공통 `Text`로 그린다.
  { textHosts: ['text'], translatedProps: ['label', 'title'] },
);

afterEach(() => restoreKoreanMode());

describe('My Room in English mode', () => {
  it('shows the footprint page in English with en-US numbers and dates, and keeps place names as written', () => {
    const korean = shown();
    installEnglishMode([englishCopy]);
    const english = shown();

    expect(untranslated(english, ['저장됨', '설정 닫기'])).toEqual([]);
    expect(english).toEqual(expect.arrayContaining([
      'Step by step, my footsteps', 'Places visited', 'Places saved', '1,234', '5,678', 'places', 'My footprint notebook', 'Recent footsteps',
      'Places removed from Saved are hidden from the list.\nFootprints you already left are kept.',
    ]));
    expect(english.some((value) => /^저장됨, 11\/3\/2026, \d{1,2}:\d{2}:\d{2}\s?(AM|PM), View place details$/.test(value))).toBe(true);
    expect(english.some((value) => /^November \d{1,2}$/.test(value))).toBe(true);
    expect(english.some((value) => /^\d{1,2}:\d{2}\s?(AM|PM)$/.test(value))).toBe(true);
    expect(korean).toEqual(expect.arrayContaining(['1,234', '곳', '방문한 장소', '나의 발자국 수첩', '최근에 남긴 발걸음']));
    expect(korean.some((value) => /^11월 \d{1,2}일$/.test(value))).toBe(true);
    for (const name of ['저장됨', '설정 닫기']) {
      expect(countOf(korean, name)).toBe(1);
      expect(countOf(english, name)).toBe(1);
    }
    for (const translated of ['Saved', 'Close 설정']) expect(english).not.toContain(translated);
  });

  it('keeps choosing the toast by the Korean message in English mode', () => {
    installEnglishMode([englishCopy]);

    // 완료 문구를 고르는 비교는 controller가 준 한국어 원문으로 한다. 번역은 그린 뒤의 일이다.
    expect(myRoomToastMessage('오늘의 접속 보상 5도토리를 받았어요.')).toBe('오늘의 접속 보상 (5도토리)');
    expect(myRoomToastMessage('20도토리를 받았어요.')).toBe('퀘스트 보상 (20도토리)');
    expect(myRoomToastMessage('새로운 모습으로 저장했어요.')).toBe('새로운 모습으로 저장했어요');
    expect(myRoomToastMessage('You got 20 acorns.')).toBeNull();
  });

  it('has an English name for every catalog item and theme, with either Korean particle', () => {
    installEnglishMode([englishCopy]);
    const names = MY_HOME_CATALOG.map((item) => roomItemName(item));

    expect(names.length).toBeGreaterThan(25);
    expect(untranslated(names.map((name) => translateText(name)), [])).toEqual([]);
    // 화면은 이름의 받침에 따라 `을`·`를`, `이`·`가`를 붙인다. 어느 쪽이 붙어도 영어 문장이 된다.
    const phrases = names.flatMap((name) => [`${name}을 구매할까요?`, `${name}를 구매할까요?`, `${name}이 내 것이 됐어요`, `${name}가 내 것이 됐어요`]);
    expect(untranslated(phrases.map((phrase) => translateText(phrase)), [])).toEqual([]);
    expect(translateText('달빛파자마를 구매할까요?')).toBe('Buy Moonlight pajamas?');
    expect(translateText('달빛파자마가 내 것이 됐어요')).toBe('You now own Moonlight pajamas');
  });
});
