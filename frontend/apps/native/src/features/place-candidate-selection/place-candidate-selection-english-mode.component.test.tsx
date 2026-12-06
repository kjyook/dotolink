import { afterEach, describe, expect, it, vi } from 'vitest';
import { hooks } from '../auth/place-images-lifecycle-test-support';

vi.mock('react', async (load) => ({
  ...(await load<typeof import('react')>()),
  useState: (initial: unknown) => hooks.useState(initial),
  useRef: (initial: unknown) => hooks.useRef(initial),
  useEffect: (effect: () => void, deps?: readonly unknown[]) => hooks.useEffect(effect, deps),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
}));
vi.mock('react-native', async () => ({
  ...(await import('react-native-web')),
  AccessibilityInfo: {
    announceForAccessibility: vi.fn(),
    sendAccessibilityEvent: vi.fn(),
    setAccessibilityFocus: vi.fn(),
  },
  findNodeHandle: () => 1,
  InteractionManager: { runAfterInteractions: () => ({ cancel: () => undefined }) },
}));
// 아이콘 컴포넌트는 렌더 중에 `react-native-svg`를 직접 불러오므로 host로 대신한다.
vi.mock('./candidate-v2-icon', () => ({ CandidateV2Icon: 'CandidateV2Icon' }));
vi.mock('../../components/ui/checkbox-mark', () => ({ CheckboxMark: 'CheckboxMark' }));
vi.mock('../../components/ui/content-image', () => ({ ContentImage: 'ContentImage' }));
vi.mock('../../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: 'AppOverlayPortal' }));
vi.mock('../../components/ui/toast-icon', () => ({ ToastIcon: 'ToastIcon' }));
vi.mock('../../components/ui/feedback-motion', () => ({
  useFeedbackPresence: () => ({ present: true, progress: { interpolate: () => 0 } }),
}));

import { containsHangul } from '../../components/ui/localization';
import {
  displayedStrings,
  expandTree,
  installEnglishMode,
  koreanStrings,
  restoreKoreanMode,
} from '../../app/english-mode.test-support';
import { englishCopy as urlPreviewEnglishCopy } from '../url-preview/copy.en';
import { englishCopy } from './copy.en';
import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PlaceCandidateSelectionScreen,
  PlaceResolutionFailureScreen,
  SourceSummaryHero,
  UrlEntryBottomSheet,
} from './place-candidate-selection-screen';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { createPlaceCandidateSelectionState } from './selection-state';
import { SourceInformationChoiceSheet } from './source-information-choice-sheet';

type ScreenProps = Parameters<typeof PlaceCandidateSelectionScreen>[0];
type SavePresentation = ScreenProps['savePresentation'];

/** 서버가 준 응답의 한글 문자열(장소 이름·주소·게시글 문구 등 콘텐츠)을 다른 값으로 바꾼다. */
function replaceContent<T>(value: T, replace: (text: string) => string): T {
  if (typeof value === 'string') return (containsHangul(value) ? replace(value) : value) as T;
  if (Array.isArray(value)) return value.map((item) => replaceContent(item, replace)) as T;
  if (value && typeof value === 'object')
    return Object.fromEntries(
      Object.entries(value).map(([key, item]) => [key, replaceContent(item, replace)]),
    ) as T;
  return value;
}

const idle: SavePresentation = {
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  outcomeCounts: null,
  phase: 'idle',
  tone: 'neutral',
};

function screenProps(replace: (text: string) => string, savePresentation = idle): ScreenProps {
  const response = replaceContent(createNativePlaceResolutionDevFixtureV3('ready', true), replace);
  const first = createPlaceCandidateSelectionPresentation(response, {});
  const selections = createPlaceCandidateSelectionState(first.view.rows);
  const presentation = createPlaceCandidateSelectionPresentation(response, selections);
  return {
    headingRef: null,
    onCommit: () => undefined,
    onDirectFind: () => undefined,
    onOpenProviderLink: () => undefined,
    onOpenUrlModal: () => undefined,
    onRetry: () => undefined,
    onSaveAction: () => undefined,
    onReturnToPrimary: () => undefined,
    onToggle: () => undefined,
    presentation,
    principalEpoch: 1,
    saveFeedbackRef: null,
    savePresentation,
    selections,
    sessionIdentity: Object.freeze({}),
    summary: presentation.source,
  };
}

const render = (node: () => unknown) => hooks.render(() => expandTree(node()));
const screen = (props: ScreenProps) => render(() => PlaceCandidateSelectionScreen(props));

/** 콘텐츠를 ASCII로 채운다. 같은 원문은 같은 값이 된다. */
function asciiContent() {
  const seen = new Map<string, string>();
  return (text: string) => seen.get(text) ?? seen.set(text, `Content ${seen.size + 1}`).get(text)!;
}

/** 다른 화면의 UI 문구와 같은 값. 사전에 있거나 공통 패턴(`{0} 닫기`)에 맞는다. */
const UI_LOOKALIKES = ['카페', '저장됨', '설정 닫기', '성수', '운영팀'] as const;
function lookalikeContent() {
  const seen = new Map<string, string>();
  return (text: string) =>
    seen.get(text) ?? seen.set(text, UI_LOOKALIKES[seen.size % UI_LOOKALIKES.length]!).get(text)!;
}

const count = (values: readonly string[], target: string) =>
  values.filter((value) => value === target).length;

afterEach(() => {
  hooks.reset();
  restoreKoreanMode();
});

describe('place candidate selection in English mode', () => {
  it('shows no Korean when the extracted content is ASCII', () => {
    installEnglishMode([englishCopy]);
    const tree = screen(screenProps(asciiContent()));

    expect(koreanStrings(tree)).toEqual([]);
    const shown = displayedStrings(tree);
    expect(shown).toEqual(
      expect.arrayContaining(['Extraction results', 'Extracted places', 'Only the places you select go to Saved']),
    );
    expect(shown.some((value) => value.startsWith('Content '))).toBe(true);
  });

  it('keeps place names, addresses and tags that look like UI copy exactly as they are', () => {
    const korean = displayedStrings(screen(screenProps(lookalikeContent())));
    hooks.reset();
    installEnglishMode([englishCopy]);
    const tree = screen(screenProps(lookalikeContent()));
    const english = displayedStrings(tree);

    for (const content of UI_LOOKALIKES) {
      expect(count(korean, content)).toBeGreaterThan(0);
      expect(count(english, content)).toBe(count(korean, content));
    }
    expect(english).not.toEqual(expect.arrayContaining(['Cafe']));
    expect(english).not.toEqual(expect.arrayContaining(['Close 설정']));
    // 콘텐츠가 섞이지 않은 문구에는 한글이 남지 않는다.
    const mixed = koreanStrings(tree).filter(
      (value) => !UI_LOOKALIKES.some((content) => value.includes(content)),
    );
    expect(mixed).toEqual([]);
  });

  it.each<[string, SavePresentation, readonly string[]]>([
    ['saving', { ...idle, busy: true, buttonLabel: '저장 중…', message: '선택한 장소를 저장하고 있어요.', phase: 'saving' }, ['Saving…', 'Saving the places you selected.']],
    [
      'saved',
      {
        ...idle,
        buttonLabel: '저장 완료',
        message: '장소 3곳을 저장했어요. 새 카드 1곳, 출처 추가 1곳, 이미 저장됨 1곳이에요.',
        outcomeCounts: { total: 3, created: 1, sourceAttached: 1, alreadySaved: 1 },
        phase: 'succeeded',
        tone: 'success',
      },
      ['Saved', '3 places saved', '3 places saved. 1 new, 1 with a source added, 1 already saved'],
    ],
    [
      'login required',
      { ...idle, action: 'login', message: '장소를 저장하려면 로그인이 필요해요.', phase: 'terminal-failed', tone: 'error' },
      ['Log in', 'Log in to save places'],
    ],
  ])('shows the %s state of saving in English', (_name, savePresentation, expected) => {
    installEnglishMode([englishCopy]);
    const tree = screen(screenProps(asciiContent(), savePresentation));

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(expect.arrayContaining([...expected]));
  });

  it('translates only the app-made part of a source title', () => {
    const source = screenProps((text) => text).summary;
    const hero = (summary: typeof source) => displayedStrings(render(() => SourceSummaryHero({ summary })));
    // 게시글에 제목이 없으면 앱이 지역·카테고리·장소 수로 제목을 만든다.
    const derived = { ...source, sourcePresentation: undefined, titleExcerpt: null, region: '성수', category: '카페', placeCount: 3 };
    // 게시글 제목은 앱이 만든 제목처럼 보여도 콘텐츠다.
    const posted = { ...derived, titleExcerpt: '카페 · 장소 3곳' };
    expect(hero(derived)).toContain('성수\n카페 · 장소 3곳');

    hooks.reset();
    installEnglishMode([englishCopy]);
    expect(hero(derived)).toContain('성수\n카페 · 3 places');
    expect(hero({ ...derived, category: null, placeCount: 1 })).toContain('성수\nPlace · 1 place');
    expect(hero(posted)).toContain('카페 · 장소 3곳');
  });

  it('shows the URL entry and its shared-link notice in English', () => {
    installEnglishMode([englishCopy, urlPreviewEnglishCopy]);
    const tree = render(() =>
      UrlEntryBottomSheet({
        draft: 'https://www.instagram.com/p/ABC123/',
        acceptsTikTok: true,
        sharedInput: true,
        sharedNotice: {
          message:
            '공유한 URL을 사용할 수 없습니다. URL은 한 번에 하나만 공유할 수 있습니다. HTTPS URL을 직접 입력해 주세요.',
          rejected: true,
        },
        inlineError: '현재 TikTok 링크를 가져올 수 없어요.',
        onChangeDraft: () => undefined,
        onDismiss: () => undefined,
        onDismissed: () => undefined,
        onSubmit: () => undefined,
        visible: true,
      }),
    );

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(
      expect.arrayContaining([
        'Enter a public post link',
        "The shared URL can't be used. You can share only one URL at a time. Enter an HTTPS URL yourself.",
        "TikTok links can't be fetched right now.",
        'Extract details',
      ]),
    );
  });

  it('shows the failure screen in English', () => {
    installEnglishMode([englishCopy]);
    const tree = render(() =>
      PlaceResolutionFailureScreen({
        canRetry: true,
        headingRef: null,
        message: '추출 요청을 접수하지 못했어요. 현재 상태를 확인한 뒤 다시 시도해 주세요.',
        onDirectFind: () => undefined,
        onOpenUrlModal: () => undefined,
        onRetry: () => undefined,
        onReturnToPrimary: () => undefined,
      }),
    );

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(
      expect.arrayContaining(['Search manually', 'Try again', 'Enter a new URL', 'Previous screen']),
    );
  });

  it('translates the post-information choice but not the place or the post details', () => {
    installEnglishMode([englishCopy]);
    const information = (summary: string) => ({
      summary,
      displayTexts: ['카페', '저장됨'],
      sourceUrl: 'https://www.instagram.com/p/ABC123/',
    });
    const tree = render(() =>
      SourceInformationChoiceSheet({
        item: {
          candidateId: 'candidate-1',
          action: 'CHOOSE',
          existingInformation: information('설정 닫기'),
          incomingInformation: information('운영팀'),
        } as never,
        placeName: '카페',
        address: '성수',
        selected: 'USE_INCOMING',
        position: 1,
        total: 2,
        onSelect: () => undefined,
        onApply: () => undefined,
        onApplyAllIncoming: () => undefined,
        onClose: () => undefined,
      }),
    );
    const shown = displayedStrings(tree);

    expect(shown).toEqual(
      expect.arrayContaining([
        'Choose post details',
        'Choice 1 of 2',
        'Details from\nthe existing post',
        'View new post',
        'New post details, selected',
        'Select existing post details',
        'Apply and continue',
        // 콘텐츠는 UI 문구와 같아도 그대로다.
        '카페',
        '성수',
        '설정 닫기',
        '운영팀',
        '저장됨',
        'Details from the existing post, 설정 닫기. 카페. 저장됨',
      ]),
    );
    expect(shown).not.toEqual(expect.arrayContaining(['Cafe']));
    expect(
      koreanStrings(tree).filter((value) => !UI_LOOKALIKES.some((content) => value.includes(content))),
    ).toEqual([]);
  });
});
