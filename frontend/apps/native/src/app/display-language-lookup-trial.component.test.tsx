/**
 * 조회 방식 시험. 사전에 한국어 원문(변수 자리는 `{0}`)을 key로 두고 화면 소스를 고치지 않은 채
 * 표시 직전에 조회하는 방식이 실제 화면에서 R5·R6·R8을 함께 만족하는지 확인한다.
 *
 * 대상 화면
 * - 지도의 도보 길찾기 패널: 여러 줄 JSX 문장, 함수가 만든 문구, 숫자·단위 조합, 서버 콘텐츠.
 * - 마이룸의 설정 메뉴: 조합 component가 받은 제목·부제.
 *
 * 누락 검사가 소스에서 읽는 문구와 런타임이 화면에서 만나는 문구가 같은지도 함께 본다. 소스에서
 * 읽은 문구마다 임시 영어를 등록하고 화면을 그렸을 때 `Text`가 그린 글에 한글이 남지 않으면 둘이
 * 같다.
 *
 * 두 화면은 기능군 Work가 뒤에 고친다. 그래서 여기서는 그 Work가 바꿀 것(`Text` 밖 label의 연결
 * 여부, 화면이 만드는 문구의 정확한 모양)을 단언하지 않는다. 사전이 소스에서 만들어지므로 화면
 * 문구가 바뀌어도 `Text`가 그린 글에 한글이 없다는 단언은 그대로 성립한다.
 */
import { readFileSync } from 'node:fs';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

vi.mock('react-native', async () => {
  const web = await import('react-native-web');
  return {
    ...web,
    AccessibilityInfo: { setAccessibilityFocus: () => undefined },
    Platform: { ...web.Platform, OS: 'ios' },
    findNodeHandle: () => 1,
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, right: 0, bottom: 34, left: 0 }),
}));
vi.mock('../components/ui', async () => ({
  Text: (await import('../components/ui/text')).Text,
}));
vi.mock('../components/ui/dp-icon', () => ({ DpIcon: () => null }));
vi.mock('../components/ui/list-separator', () => ({ ListSeparator: () => null }));
vi.mock('../components/layout/feature-header', () => ({ FeatureHeader: () => null }));
vi.mock('../components/layout/page-navigation', () => ({ usePageBack: () => () => undefined }));
vi.mock('../features/my-home/home-ui', () => ({
  HomeChevron: () => null,
  homeColors: { page: '#fff', accentSoft: '#eee', surface: '#fff' },
  homeStyles: {},
}));

import {
  containsHangul,
  installDisplayLanguage,
  plural,
  translateText,
  type EnglishCopy,
  type EnglishEntry,
} from '../components/ui/localization';
import { Text } from '../components/ui/text';
import { NativeSavedPlaceWalkingRoutePanel } from '../features/map/saved-place-walking-route-panel';
import { MyHomeSettingsContent } from '../features/my-home/home-settings';
import { collectKoreanLiterals } from './english-copy-coverage.test-support';

const appRoot = new URL('../../', import.meta.url);
const PANEL = 'src/features/map/saved-place-walking-route-panel.tsx';
const SETTINGS = 'src/features/my-home/home-settings.tsx';

/** 소스에서 읽은 문구마다 임시 영어(`T<n>`)를 등록한다. 자리 값은 그대로 이어 붙인다. */
function placeholderCopy(file: string, explicit: Record<string, EnglishEntry> = {}): EnglishCopy {
  const literals = collectKoreanLiterals(file, readFileSync(new URL(file, appRoot), 'utf8'));
  const entries: Record<string, EnglishEntry> = { ...explicit };
  literals.forEach((literal, index) => {
    if (literal.text in entries) return;
    const slots = literal.text.match(/\{\d+\}/g) ?? [];
    entries[literal.text] = [`T${index}`, ...slots].join(' ');
  });
  return { owner: 'trial', status: 'pending', entries };
}

/** markup에서 화면에 그려지는 글 조각만 모은다. */
function textNodes(html: string): string[] {
  return html
    .replace(/<[^>]*>/g, '\n')
    .split('\n')
    .map((part) => part.replace(/&#x27;/g, "'").replace(/&amp;/g, '&').trim())
    .filter(Boolean);
}
const koreanText = (html: string) => textNodes(html).filter(containsHangul);
const attributes = (html: string, name: string) =>
  [...html.matchAll(new RegExp(` ${name}="([^"]*)"`, 'g'))].map((match) => match[1]!);

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const callbacks = {
  onConfirmDisclosure: () => undefined,
  onCancelDisclosure: () => undefined,
  onRetry: () => undefined,
  onClear: () => undefined,
};
function requesting() {
  const started = reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: SYNTHETIC_NON_USER_CARD_ID,
  });
  return reduceSavedPlaceWalkingRouteState(started, {
    type: 'ORIGIN_ACCEPTED',
    generation: started.generation,
    origin: { longitude: 126.978, latitude: 37.5665 },
  });
}
function ready(distanceMeters: number, durationSeconds: number, attribution: string) {
  const route = requesting();
  return reduceSavedPlaceWalkingRouteState(route, {
    type: 'REQUEST_SUCCEEDED',
    generation: route.generation,
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters,
        durationSeconds,
        geometry: { type: 'LineString', coordinates: [[126.978, 37.5665], [126.984, 37.571]] },
        provider: 'KAKAO_MAP',
        attribution: { displayText: attribution },
      },
    },
  });
}
function unavailable() {
  const route = requesting();
  return reduceSavedPlaceWalkingRouteState(route, {
    type: 'FEATURE_PROBLEM',
    generation: route.generation,
    problem: {
      type: 'https://pinpop.example/problems/saved-place-walking-route',
      title: 'Saved place walking route request failed',
      status: 503,
      code: 'WALKING_ROUTE_NOT_ENABLED',
      retryable: false,
    },
  });
}
type Snapshot = Parameters<typeof NativeSavedPlaceWalkingRoutePanel>[0]['snapshot'];
const panel = (snapshot: Snapshot) =>
  renderToStaticMarkup(<NativeSavedPlaceWalkingRoutePanel snapshot={snapshot} {...callbacks} />);
const panelStates = (attribution: string): Snapshot[] => [
  { route: createInitialSavedPlaceWalkingRouteState(), disclosureOpen: true, disclosureStorageFailed: true },
  { route: requesting(), disclosureOpen: false, disclosureStorageFailed: false },
  { route: ready(1_420, 1_020, attribution), disclosureOpen: false, disclosureStorageFailed: false },
  { route: ready(850, 60, attribution), disclosureOpen: false, disclosureStorageFailed: false },
  { route: ready(9_300, 7_500, attribution), disclosureOpen: false, disclosureStorageFailed: false },
  { route: unavailable(), disclosureOpen: false, disclosureStorageFailed: false },
];
const settings = () =>
  renderToStaticMarkup(
    <MyHomeSettingsContent
      onGuide={() => undefined}
      onShareSetupGuide={() => undefined}
      onOpenSettings={() => undefined}
      onOpenSupport={() => undefined}
      onOpenAuth={() => undefined}
      onLogout={() => undefined}
    />,
  );

const durations: Record<string, EnglishEntry> = {
  '약 {0}분': ([minutes = '']) => `about ${minutes} ${plural(minutes, 'min', 'mins')}`,
  '약 {0}시간': ([hours = '']) => `about ${hours} ${plural(hours, 'hr', 'hrs')}`,
  '약 {0}시간 {1}분': 'about {0} hr {1} min',
};

afterEach(() => installDisplayLanguage('ko'));

describe('lookup trial: walking route panel', () => {
  it('reads from the source every phrase the screen draws through Text (R6)', () => {
    installDisplayLanguage('en', [placeholderCopy(PANEL, durations)]);
    for (const snapshot of panelStates('KakaoMap')) expect(koreanText(panel(snapshot))).toEqual([]);
  });

  it('fills numbers and units in English order with singular and plural forms (R5)', () => {
    installDisplayLanguage('en', [placeholderCopy(PANEL, durations)]);
    // 시험 때 패널이 그린 거리·시간 문구다. 패널 소스와 무관하게 조회 결과만 확인한다.
    expect(translateText('1.4km · 약 17분')).toBe('1.4km · about 17 mins');
    expect(translateText('850m · 약 1분')).toBe('850m · about 1 min');
    expect(translateText('9.3km · 약 2시간 5분')).toBe('9.3km · about 2 hr 5 min');
  });

  it('keeps server content as written next to translated UI (R8)', () => {
    installDisplayLanguage('en', [placeholderCopy(PANEL, durations)]);
    const html = panel(panelStates('카카오맵 제공')[2]!);
    expect(koreanText(html)).toEqual(['카카오맵 제공']);
  });

  it('draws exactly the Korean screen when the language is Korean', () => {
    const before = panelStates('카카오맵 제공').map(panel);
    installDisplayLanguage('ko', [placeholderCopy(PANEL, durations)]);
    expect(panelStates('카카오맵 제공').map(panel)).toEqual(before);
  });

});

describe('lookup trial: settings menu', () => {
  it('translates titles and subtitles passed through a composed row (R6)', () => {
    installDisplayLanguage('en', [placeholderCopy(SETTINGS)]);
    expect(koreanText(settings())).toEqual([]);
  });

  it('keeps identifiers in Korean and draws the Korean screen unchanged', () => {
    const before = settings();
    installDisplayLanguage('en', [placeholderCopy(SETTINGS)]);
    expect(attributes(settings(), 'data-testid')).toEqual(attributes(before, 'data-testid'));
    expect(attributes(before, 'data-testid')).toContain('home-menu-계정 관리');
    installDisplayLanguage('ko', [placeholderCopy(SETTINGS)]);
    expect(settings()).toBe(before);
  });
});

describe('lookup trial: content next to UI phrases', () => {
  const copy: EnglishCopy = {
    owner: 'trial',
    status: 'pending',
    entries: {
      카페: 'Cafe',
      저장됨: 'Saved',
      '{0}곳': ([count = '']) => `${count} ${plural(count, 'place', 'places')}`,
      '{0} 상세 보기': 'View details for {0}',
    },
  };
  // 장소 이름이 UI 문구와 같은 값인 카드. 콘텐츠를 그리는 `Text`만 번역을 끈다.
  const card = (name: string, category: string, count: number) =>
    renderToStaticMarkup(
      <>
        <Text translate={false}>{name}</Text>
        <Text>{category}</Text>
        <Text>{count}곳 · 저장됨</Text>
        <Text>{name} 상세 보기</Text>
      </>,
    );

  it('satisfies R5, R6 and R8 together on one card', () => {
    installDisplayLanguage('en', [copy]);
    expect(textNodes(card('카페', '카페', 1))).toEqual(['카페', 'Cafe', '1 place · Saved', 'View details for 카페']);
    expect(textNodes(card('저장됨', '카페', 3))).toEqual([
      '저장됨',
      'Cafe',
      '3 places · Saved',
      'View details for 저장됨',
    ]);
  });

  it('is unchanged in Korean', () => {
    expect(textNodes(card('카페', '카페', 1))).toEqual(['카페', '카페', '1곳 · 저장됨', '카페 상세 보기']);
  });
});
