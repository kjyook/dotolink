vi.mock('../../components/ui/loading-skeleton', () => ({SkeletonBlock: 'skeleton-block', useSkeletonMotion: () => null}));
const imageRequire = require('node:module').createRequire(import.meta.url);
imageRequire.cache[imageRequire.resolve('react-native-svg')] = {exports: {default: 'svg', Path: 'path', Circle: 'circle', Defs: 'defs', LinearGradient: 'linearGradient', Rect: 'rect', Stop: 'stop'}};
import { readFileSync } from 'node:fs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

// Native SVG host rendering is covered by the device bundle, not Node's RN-web fixture.
vi.mock('../../components/ui/image-scrim', () => ({ ImageScrim: 'image-scrim' }));
vi.mock('./candidate-v2-icon', () => ({ CandidateV2Icon: 'candidate-v2-icon' }));
vi.mock('../../components/ui/toast-icon', () => ({ ToastIcon: 'toast-icon' }));

vi.hoisted(() => {
  (globalThis as { __DEV__?: boolean }).__DEV__ = true;
});

const nativeHeroHarness = vi.hoisted(() => {
  const runtime = {
    announcements: [] as string[],
    failOpen: false,
    fontScale: 1,
    openedUrls: [] as string[],
    reset() {
      runtime.announcements = [];
      runtime.failOpen = false;
      runtime.fontScale = 1;
      runtime.openedUrls = [];
    },
  };
  return runtime;
});

vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  const React = await import('react');
  return {
    ...actual,
    // Test-only font-metric input for RN's default scaling; this is not device layout.
    Text: ({ style, allowFontScaling = true, ...props }: import('react-native').TextProps) => {
      const flat = actual.StyleSheet.flatten(style) ?? {};
      const scale = allowFontScaling ? nativeHeroHarness.fontScale : 1;
      return React.createElement(actual.Text, {
        ...props,
        style: [
          style,
          {
            ...(flat.fontSize === undefined ? {} : { fontSize: flat.fontSize * scale }),
            ...(flat.lineHeight === undefined ? {} : { lineHeight: flat.lineHeight * scale }),
          },
        ],
      });
    },
    AccessibilityInfo: {
      announceForAccessibility: (message: string) => nativeHeroHarness.announcements.push(message),
    },
    Linking: {
      openURL: async (url: string) => {
        nativeHeroHarness.openedUrls.push(url);
        if (nativeHeroHarness.failOpen) {
          throw new Error('system handler unavailable');
        }
      },
    },
    useWindowDimensions: () => ({ fontScale: 1, height: 844, scale: 3, width: 390 }),
  };
});
vi.mock('react-native-safe-area-context', async () => {
  const React = await import('react');
  return {
    SafeAreaProvider: ({ children }: { readonly children?: React.ReactNode }) =>
      React.createElement(React.Fragment, null, children),
    useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
  };
});

import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import {
  createNativePlaceResolutionDevFixture,
  createNativePlaceResolutionDevFixtureV3,
} from './dev-fixtures';
import {
  PLACE_CANDIDATE_TUTORIAL_FIXTURE,
  PlaceCandidateTutorialPreview,
} from './place-candidate-tutorial-preview';
import {
  PlaceCandidateRowView,
  PlaceCandidateSelectionScreen,
  PlaceResolutionFailureScreen,
  PlaceResolutionLoadingScreen,
  SourceSummaryHero,
  UrlEntryBottomSheet,
  createPlaceResolutionSourceSummary,
  createNativeSaveCtaPresentation,
  createSourceHeroPresentation,
  isVerifiedKakaoPlaceUrl,
  openInstagramSourceUrl,
  resolveHeroMediaState,
  resolveCandidateIconCategory,
} from './place-candidate-selection-screen';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { createPlaceCandidateSelectionState } from './selection-state';
import type { NativeSavedPlaceSaveSnapshot } from './saved-place-save-controller';
import screenSource from './place-candidate-selection-screen.tsx?raw';
import tutorialPreviewSource from './place-candidate-tutorial-preview.tsx?raw';

const callbacks = {
  onCommit: vi.fn(),
  onOpenProviderLink: vi.fn(),
  onOpenUrlModal: vi.fn(),
  onRetry: vi.fn(),
  onSaveAction: vi.fn(),
  onReturnToPrimary: vi.fn(),
  onToggle: vi.fn(),
};

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) return;
    if (predicate(node)) matches.push(node);
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

function componentName(element: TestElement): string {
  if (typeof element.type === 'string') return element.type;
  if (typeof element.type === 'function') return element.type.name;
  return '';
}

function renderResult(
  id: 'ready' | 'partial' | 'no-places' | 'failed',
  savePresentation: NativeSavedPlaceSaveSnapshot = {
    action: null,
    busy: false,
    buttonLabel: '선택 완료' as const,
    message: null as string | null,
    outcomeCounts: null,
    phase: 'idle' as const,
    tone: 'neutral' as const,
  },
) {
  const response = createNativePlaceResolutionDevFixtureV3(id, true);
  const provisional = createPlaceCandidateSelectionPresentation(response, {});
  const selections = createPlaceCandidateSelectionState(provisional.view.rows);
  const presentation = createPlaceCandidateSelectionPresentation(response, selections);

  return renderToStaticMarkup(
    createElement(PlaceCandidateSelectionScreen, {
      ...callbacks,
      headingRef: null,
      principalEpoch: 1,
      presentation,
      saveFeedbackRef: null,
      savePresentation,
      selections,
      sessionIdentity: response,
      summary: presentation.source,
    }),
  );
}

describe('Native place candidate selection presentation', () => {
  beforeEach(() => {
    nativeHeroHarness.reset();
  });

  it('shows a Figma-aligned summary, disclosure rows and a conditional M/N confirmation bar', () => {
    const markup = renderResult('ready');

    expect(markup).toContain('추출 결과');
    expect(markup).toContain('성수와 홍대에서 찾은 테스트 장소');
    expect(markup).toContain('인스타 게시물');
    expect(markup.indexOf('조용한 공간')).toBeLessThan(markup.indexOf('성수 · 홍대'));
    expect(markup).not.toContain('https://www.instagram.com/p/PinPopNative123/');
    expect(markup).toContain('성수 테스트 카페');
    expect(markup).toContain('홍대 테스트 식당');
    expect(markup).not.toContain('새 URL 입력');
    expect(markup).not.toContain('Instagram에서 원본 보기');
    expect(markup).toContain('선택 1곳, 선택 가능 2곳, 1곳 저장하기');
    expect(markup).not.toContain('>선택 1곳 / 선택 가능 2곳<');
    expect(markup).toContain('data-testid="place-selection-confirmation-bar"');
    expect(markup).toContain('aria-label="Instagram 원본 게시물 열기"');
    expect(markup).toContain('role="link"');
  });

  it('renders retryable and terminal save feedback in place with 44pt actions and inert terminal rows', () => {
    const retryable = renderResult('ready', {
      action: 'retry' as const,
      busy: false,
      buttonLabel: '선택 완료' as const,
      message: '장소를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.',
      outcomeCounts: null,
      phase: 'retryable-failed' as const,
      tone: 'error' as const,
    });
    expect(retryable).toContain('장소를 저장하지 못했어요');
    expect(retryable).toContain('다시 시도');
    expect(screenSource).toContain('minHeight: 44');
    expect(screenSource).toMatch(
      /accessibilityLiveRegion=\{isError \? ['"]assertive['"] : ['"]polite['"]\}/,
    );

    const terminal = renderResult('ready', {
      action: 'recheck' as const,
      busy: false,
      buttonLabel: '선택 완료' as const,
      message: '현재 장소 정보를 저장할 수 없어요. 장소를 다시 확인해 주세요.',
      outcomeCounts: null,
      phase: 'terminal-failed' as const,
      tone: 'error' as const,
    });
    expect(terminal).toContain('장소 다시 확인');
    expect(screenSource).toContain('accessibilityElementsHidden={');
    expect(screenSource).toContain("? 'no-hide-descendants'");
    expect(screenSource).toContain("? 'none'");
    expect(terminal).toContain('선택 1곳, 선택 가능 2곳, 장소 다시 확인');
  });

  it('lets the confirmation bar grow with dynamic text and measures its content inset', () => {
    expect(screenSource).toContain('minHeight: 52');
    expect(screenSource).toContain('paddingVertical: 8');
    expect(screenSource).not.toMatch(/confirmationButton:\s*\{[^}]*\bheight:\s*52/);
    expect(screenSource).toContain(
      'onLayout={(event) => onHeightChange(event.nativeEvent.layout.height)}',
    );
    expect(screenSource).toContain('confirmationBarHeight + nativeLightTokens.spacing.xl');
  });

  it('projects the tutorial fixture without product selection or save actions', () => {
    const markup = renderToStaticMarkup(
      createElement(PlaceCandidateTutorialPreview, { onTutorialShare: vi.fn() }),
    );

    expect(markup).toContain('data-testid="place-candidate-tutorial-preview"');
    expect(markup).toContain('data-testid="place-candidate-tutorial-share-action"');
    expect(markup).toContain('추출된 장소');
    expect(markup).toContain('선택하고 연습 완료');
    for (const place of PLACE_CANDIDATE_TUTORIAL_FIXTURE.places) {
      expect(markup).toContain(place.name);
      expect(markup).toContain(place.address);
    }
    // Provider/recovery-looking labels are inert examples, never links or row actions.
    expect(markup).not.toMatch(/role="link"|새 URL|다시 시도|선택 완료/);
    expect(markup).toContain('연습용 예시');
    expect(PLACE_CANDIDATE_TUTORIAL_FIXTURE.places.length).toBeGreaterThanOrEqual(2);
    expect(
      new Set(PLACE_CANDIDATE_TUTORIAL_FIXTURE.places.map((place) => place.postTitle)),
    ).toHaveProperty('size', 1);
    expect(PLACE_CANDIDATE_TUTORIAL_FIXTURE.source).not.toMatch(/^https?:/);
    expect(tutorialPreviewSource).not.toMatch(
      /\bfetch\s*\(|XMLHttpRequest|axios|\bLinking\b|useQuery|AsyncStorage|SecureStore|saveProof/,
    );
    expect(tutorialPreviewSource).toContain('PlaceCandidateReadOnlyCard');
    expect(tutorialPreviewSource).not.toContain('onToggle=');
  });

  it('omits the confirmation bar for every zero-selectable terminal state', () => {
    for (const id of ['no-places', 'failed'] as const) {
      const markup = renderResult(id);
      expect(markup).not.toContain('data-testid="place-selection-confirmation-bar"');
      expect(markup).not.toMatch(/[0-9]+ \/ [0-9]+ 선택 완료/);
    }
    expect(renderResult('no-places')).toContain('잠실 테스트 공간');
    expect(renderResult('failed')).not.toContain('후보 그룹');
    expect(renderResult('failed')).not.toContain('Instagram에서 원본 보기');
    expect(renderResult('failed')).not.toContain('추출된 장소');
  });

  it('uses toggle buttons with selected state and renders only the allowed result actions', () => {
    expect(screenSource).toContain('accessibilityRole="button"');
    expect(screenSource).toContain('accessibilityState={{ selected }}');
    expect(screenSource).toContain('onPress={onToggle}');
    expect(screenSource).toContain('onPress={onOpenUrlModal}');
    expect(screenSource).toMatch(/row\.state === ['"]LOOKUP_FAILED['"] &&/);
    expect(screenSource).toContain('minHeight: 196');
    expect(screenSource).toMatch(/alignSelf: ['"]stretch['"]/);
    expect(screenSource).toContain('<ContentImage uri={previewImageUrl}');
    expect(screenSource).toMatch(/heroImage:\s*\{\s*borderRadius: 20/);
    expect(screenSource).toContain('minHeight: 96');
    expect(screenSource).toMatch(/from ['"]\.\/assets\/category-cafe\.png['"]/);
    expect(screenSource).toMatch(/from ['"]\.\/assets\/category-restaurant\.png['"]/);
    expect(screenSource).toMatch(/from ['"]\.\/assets\/category-popup\.png['"]/);
    expect(screenSource).toContain('추출된 장소');
    expect(screenSource).toContain('{presentation.counts.selected}곳 선택');
    expect(screenSource).not.toMatch(/accessibilityRole="radio"|보관함으로|실행 큐로/);
  });

  it('uses a response-bound comparison draft and applies only a changed member on confirm', () => {
    expect(screenSource).toContain('interface NativeCandidateComparisonState');
    expect(screenSource).toContain('sessionIdentity');
    expect(screenSource).toContain("row?.state !== 'NEEDS_CHOICE'");
    expect(screenSource).toContain('comparison.principalEpoch !== principalEpoch');
    expect(screenSource).toContain('comparison.sessionIdentity !== sessionIdentity');
    expect(screenSource).toContain('comparisonRow.candidates.some');
    expect(screenSource).toContain('selections[comparison.placeContextId] !== candidateId');
    expect(screenSource).toContain('onToggle(comparison.placeContextId, candidateId)');
    expect(screenSource).toContain(
      "comparison !== null && !selectionLocked && comparisonRow?.state === 'NEEDS_CHOICE'",
    );
    expect(screenSource).toMatch(/if \(\s*!selectionLocked &&\s*candidateId !== null/);
    expect(screenSource).toContain('onRequestClose={onClose}');
    expect(screenSource).toContain('accessibilityViewIsModal');
    expect(screenSource).toContain('AccessibilityInfo.setAccessibilityFocus(target)');
    expect(screenSource).toContain('ref={headingRef} accessible accessibilityRole="header"');
    expect(screenSource).toContain('이 장소 선택하기');
    expect(screenSource).not.toContain('선택한 후보를 다시 누르면 해제');
  });

  it('renders the exact category exports and retained fallback PNGs through the raw RN image path', () => {
    const assetNames = [
      'cafeIcon',
      'checkIcon',
      'foodIcon',
      'heroGradient',
      'loadingIcon',
      'mapIcon',
      'popupIcon',
    ];

    expect(screenSource.match(/from '\.\/assets\/[^']+\.png'/g) ?? []).toHaveLength(7);
    for (const assetName of assetNames) {
      expect(screenSource).toContain(`import ${assetName} from './assets/`);
    }
    expect(screenSource).toContain('return createElement(Image, props)');
    expect(screenSource).toContain('return createElement(ImageBackground, props, children)');
    expect(screenSource).not.toMatch(/<Image(?:Background)?(?:\s|>)/);
    expect(screenSource).not.toMatch(/transform:\s*expanded\s*\?[^\n]+:\s*undefined/);
  });

  it('bundles transparent category art at the displayed device scales', () => {
    for (const category of ['cafe', 'restaurant', 'popup']) {
      for (const [suffix, pixels] of [
        ['', 30],
        ['@2x', 60],
        ['@3x', 90],
      ] as const) {
        const png = readFileSync(
          new URL(`./assets/category-${category}${suffix}.png`, import.meta.url),
        );
        const bytes = new DataView(png.buffer, png.byteOffset, png.byteLength);
        expect([...png.subarray(0, 8)]).toEqual([137, 80, 78, 71, 13, 10, 26, 10]);
        expect(bytes.getUint32(16)).toBe(pixels);
        expect(bytes.getUint32(20)).toBe(pixels);
        expect(png[25]).toBe(6); // RGBA: the selected icon well remains transparent.
      }
    }
  });

  it('uses only allowed semantic source fields without deriving a caption title or save payload', () => {
    const response = createNativePlaceResolutionDevFixture('ready', true);
    const summary = createPlaceResolutionSourceSummary(response);

    expect(summary).toEqual({
      category: '카페',
      contentType: 'POST',
      placeCount: 2,
      previewImageUrl: 'https://scontent.fbcdn.net/v/pinpop/native.jpg?fixture=1',
      region: null,
      sourceUrl: 'https://www.instagram.com/p/PinPopNative123/',
    });
    expect(summary).not.toHaveProperty('caption');
    expect(summary).not.toHaveProperty('title');
    expect(summary).not.toHaveProperty('saveProof');
    expect(screenSource).not.toMatch(/document\.caption|saveProof/);
  });

  it('preserves exact source title/tag bytes and applies title and tag fallbacks independently', () => {
    const base = {
      category: '카페',
      contentType: 'REEL',
      placeCount: 2,
      previewImageUrl: null,
      region: '서울',
      sourceUrl: 'https://www.instagram.com/p/PinPopNative123/',
    } as const;
    const exact = createSourceHeroPresentation({
      ...base,
      sourcePresentation: {
        title: '  줄바꿈\n그대로  ',
        tags: [
          { type: 'THEME', text: '  첫 태그  ' },
          { type: 'REGION', text: '둘째\n태그' },
        ],
      },
    });
    expect(exact).toEqual({
      badge: '인스타 릴스',
      tags: [
        { type: 'THEME', text: '  첫 태그  ' },
        { type: 'REGION', text: '둘째\n태그' },
      ],
      title: '  줄바꿈\n그대로  ',
    });

    expect(
      createSourceHeroPresentation({
        ...base,
        sourcePresentation: { title: '제목만', tags: [] },
      }),
    ).toEqual({
      badge: '인스타 릴스',
      tags: [
        { type: 'CATEGORY', text: '카페' },
        { type: 'REGION', text: '서울' },
      ],
      title: '제목만',
    });
    expect(
      createSourceHeroPresentation({
        ...base,
        sourcePresentation: {
          title: null,
          tags: [{ type: 'CATEGORY', text: '서버 태그' }],
        },
      }),
    ).toEqual({
      badge: '인스타 릴스',
      tags: [{ type: 'CATEGORY', text: '서버 태그' }],
      title: '서울\n카페 · 장소 2곳',
    });
    expect(screenSource).not.toMatch(/document\.caption|placeContext\.keywords|saveProof/);
  });

  it('uses typed save outcomes for zero, saving, success, retry and terminal CTA states', () => {
    const idle: NativeSavedPlaceSaveSnapshot = {
      action: null,
      busy: false,
      buttonLabel: '선택 완료',
      message: null,
      outcomeCounts: null,
      phase: 'idle',
      tone: 'neutral',
    };
    expect(createNativeSaveCtaPresentation(idle, false, 0)).toEqual({
      enabled: false,
      label: '장소를 선택해주세요',
      useSaveAction: false,
    });
    expect(createNativeSaveCtaPresentation(idle, true, 2)).toEqual({
      enabled: true,
      label: '2곳 저장하기',
      useSaveAction: false,
    });
    expect(
      createNativeSaveCtaPresentation(
        { ...idle, busy: true, buttonLabel: '저장 중…', phase: 'saving' },
        true,
        2,
      ),
    ).toEqual({ enabled: false, label: '저장 중…', useSaveAction: false });
    expect(
      createNativeSaveCtaPresentation(
        { ...idle, buttonLabel: '저장 완료', phase: 'succeeded' },
        true,
        2,
      ),
    ).toEqual({ enabled: false, label: '저장 완료', useSaveAction: false });
    expect(
      createNativeSaveCtaPresentation(
        { ...idle, action: 'retry', phase: 'retryable-failed', tone: 'error' },
        true,
        2,
      ),
    ).toEqual({ enabled: true, label: '다시 시도', useSaveAction: true });
    for (const action of ['confirm', 'reload'] as const) {
      expect(
        createNativeSaveCtaPresentation(
          { ...idle, action, phase: 'retryable-failed', tone: 'error' },
          true,
          2,
        ),
      ).toEqual({ enabled: true, label: '로그인 상태 확인', useSaveAction: true });
    }
    expect(
      createNativeSaveCtaPresentation(
        { ...idle, phase: 'retryable-failed', tone: 'error' },
        true,
        2,
      ),
    ).toEqual({ enabled: false, label: '다시 시도', useSaveAction: true });
    expect(
      createNativeSaveCtaPresentation(
        { ...idle, action: 'recheck', phase: 'terminal-failed', tone: 'error' },
        true,
        2,
      ),
    ).toEqual({ enabled: true, label: '장소 다시 확인', useSaveAction: true });

    const success = renderResult('ready', {
      action: null,
      busy: false,
      buttonLabel: '저장 완료',
      message: '현지화 문구 999곳은 count source가 아니에요.',
      outcomeCounts: { total: 3, created: 1, sourceAttached: 1, alreadySaved: 1 },
      phase: 'succeeded',
      tone: 'success',
    });
    expect(success).toContain('3곳이 저장되었어요');
    expect(success).toContain('새 카드 1곳, 출처 추가 1곳, 이미 저장됨 1곳');
    expect(success).not.toContain('새 카드 1곳 · 출처 추가 1곳 · 이미 저장됨');
    expect(screenSource).not.toMatch(/message\.(?:match|split)|parseInt\([^)]*message/);
  });

  it('renders explicit direct find affordances and preserves true empty copy', () => {
    const unresolvedResponse = createNativePlaceResolutionDevFixtureV3('no-places', true);
    const unresolvedPresentation = createPlaceCandidateSelectionPresentation(
      unresolvedResponse,
      {},
    );
    const unresolvedRow = renderToStaticMarkup(
      createElement(PlaceCandidateRowView, {
        expanded: false,
        onExpandedChange: vi.fn(),
        onOpenProviderLink: vi.fn(),
        onToggle: vi.fn(),
        row: unresolvedPresentation.view.rows[0]!,
        selections: {},
      }),
    );
    expect(unresolvedRow).toContain('aria-label="직접 찾기"');
    expect(unresolvedRow).not.toContain('준비 중');

    const emptyResponse = { ...unresolvedResponse, places: [] };
    const emptyPresentation = createPlaceCandidateSelectionPresentation(emptyResponse, {});
    const emptyMarkup = renderToStaticMarkup(
      createElement(PlaceCandidateSelectionScreen, {
        ...callbacks,
        headingRef: null,
        principalEpoch: 1,
        presentation: emptyPresentation,
        saveFeedbackRef: null,
        savePresentation: {
          action: null,
          busy: false,
          buttonLabel: '선택 완료',
          message: null,
          outcomeCounts: null,
          phase: 'idle',
          tone: 'neutral',
        },
        selections: {},
        sessionIdentity: emptyResponse,
        summary: emptyPresentation.source,
      }),
    );
    expect(emptyMarkup).toContain('일치하는 장소를 찾지 못했어요');
    expect(emptyMarkup).toContain('게시물에 장소가 없다는 뜻은');
    expect(emptyMarkup).toContain('직접 찾기');
    expect(emptyMarkup).not.toContain('place-selection-confirmation-bar');

    const directFindSource = screenSource.slice(
      screenSource.indexOf('function DirectFindAffordance'),
      screenSource.indexOf('function CandidateChoice'),
    );
    expect(directFindSource).not.toMatch(/fetch|request|navigate|saveProof/);
  });

  it('uses responsive Figma minima without fixed-width or fixed-height text containers', () => {
    expect(screenSource).toContain('maxWidth: 390');
    expect(screenSource).toMatch(/width: ['"]100%['"]/);
    expect(screenSource).toContain('minHeight: 96');
    expect(screenSource).toContain('minHeight: 28');
    expect(screenSource).toContain('minHeight: 72');
    expect(screenSource).toContain('minHeight: 180');
    expect(screenSource).not.toMatch(/rowHeader:\s*\{[^}]*\bheight:/);
    // Figma v2 truncates the identity copy, not the source hero or recovery copy.
    expect(screenSource).toMatch(/numberOfLines=\{1\} style=\{styles.rowAddress\}/);
    expect(screenSource).not.toMatch(/numberOfLines=\{1\}[^>]*heroHeadline/);
  });

  it('exposes the source-type badge and ordered tag set as separate semantic groups', () => {
    expect(screenSource).toMatch(
      /<View accessible accessibilityLabel=\{translateText\(`출처 유형, \$\{badge\}`\)\}/,
    );
    expect(screenSource).toMatch(
      /<View\s+accessible\s+accessibilityLabel=\{`\$\{translateText\('출처 태그, '\)\}\$\{source\.tags\.map/,
    );
  });

  it('uses the placeholder until the exact current preview loads and resets on URL changes', () => {
    const validPreview = 'https://scontent.fbcdn.net/v/pinpop/native.jpg?fixture=1';

    expect(resolveHeroMediaState(null, { phase: 'LOADED', url: null })).toBe('PLACEHOLDER');
    expect(
      resolveHeroMediaState('https://evil.invalid/preview.jpg', {
        phase: 'LOADED',
        url: 'https://evil.invalid/preview.jpg',
      }),
    ).toBe('PLACEHOLDER');
    expect(resolveHeroMediaState(validPreview, { phase: 'LOADING', url: validPreview })).toBe(
      'PLACEHOLDER',
    );
    expect(resolveHeroMediaState(validPreview, { phase: 'ERROR', url: validPreview })).toBe(
      'PLACEHOLDER',
    );
    expect(
      resolveHeroMediaState(validPreview, {
        phase: 'LOADED',
        url: 'https://scontent.fbcdn.net/v/pinpop/previous.jpg',
      }),
    ).toBe('PLACEHOLDER');
    expect(resolveHeroMediaState(validPreview, { phase: 'LOADED', url: validPreview })).toBe(
      'VALID_PREVIEW',
    );

    const response = createNativePlaceResolutionDevFixture('no-places', true);
    const summary = createPlaceResolutionSourceSummary(response);
    const placeholder = renderToStaticMarkup(createElement(SourceSummaryHero, { summary }));
    const invalid = renderToStaticMarkup(
      createElement(SourceSummaryHero, {
        summary: { ...summary, previewImageUrl: 'https://evil.invalid/preview.jpg' },
      }),
    );
    expect(placeholder).not.toContain('evil.invalid');
    expect(invalid).not.toContain('evil.invalid');
    expect(screenSource).toContain('<ContentImage uri={previewImageUrl}');
    const previewStyle = screenSource.match(/heroPreview:\s*\{([^}]+)\}/)?.[1];
    expect(previewStyle).toContain("position: 'absolute'");
    for (const edge of ['left', 'right', 'top', 'bottom']) {
      expect(previewStyle).toContain(`${edge}: 0`);
    }
    expect(previewStyle).not.toMatch(/(?:width|height):\s*['"]100%['"]/);
    expect(screenSource).toMatch(/key=\{previewImageUrl \?\? ['"]placeholder['"]\}/);
  });

  it('labels a TikTok PHOTO served at /video and opens the same canonical post without a preview', async () => {
    const sourceUrl = 'https://www.tiktok.com/@pinpop/video/1234';
    const summary = {
      ...createPlaceResolutionSourceSummary(createNativePlaceResolutionDevFixture('no-places', true)),
      platform: 'TIKTOK' as const, contentType: 'PHOTO', sourceUrl,
      previewImageUrl: 'https://invalid.example/picture.jpg',
    };
    const tree = SourceSummaryHero({ summary });
    const markup = renderToStaticMarkup(createElement(SourceSummaryHero, { summary }));
    expect(markup).toContain('TikTok 사진');
    expect(markup).not.toContain('invalid.example');
    const link = findElements(tree, element => element.props.accessibilityLabel === 'TikTok 원본 게시물 열기')[0]!;
    (link.props.onPress as () => void)();
    await Promise.resolve();
    expect(nativeHeroHarness.openedUrls).toEqual([sourceUrl]);
    const short = {...summary, sourceUrl: 'https://vt.tiktok.com/AbC9'};
    expect(findElements(SourceSummaryHero({summary: short}), element => element.props.accessibilityRole === 'link')).toHaveLength(0);
  });

  it('opens only canonical Instagram sources and announces system-handler rejection', async () => {
    const sourceUrl = 'https://www.instagram.com/p/PinPopNative123/';

    await openInstagramSourceUrl(sourceUrl);
    expect(nativeHeroHarness.openedUrls).toEqual([sourceUrl]);
    expect(nativeHeroHarness.announcements).toEqual([]);

    nativeHeroHarness.failOpen = true;
    await expect(openInstagramSourceUrl(sourceUrl)).resolves.toBeUndefined();
    expect(nativeHeroHarness.announcements).toEqual(['Instagram 원본 게시물을 열 수 없어요']);

    await openInstagramSourceUrl('https://evil.invalid/p/PinPopNative123/');
    expect(nativeHeroHarness.openedUrls).toEqual([sourceUrl, sourceUrl]);
  });

  it('shows an accessible modal, visible loading status and safe failure actions', () => {
    const modal = UrlEntryBottomSheet({
      draft: '',
      inlineError: 'URL을 확인해 주세요.',
      visible: true,
      onChangeDraft: vi.fn(),
      onDismiss: vi.fn(),
      onDismissed: vi.fn(),
      onSubmit: vi.fn(),
    });
    expect(modal.props.accessibilityViewIsModal).toBeUndefined();
    expect(screenSource).toContain('accessibilityViewIsModal');
    expect(screenSource).toContain('onRequestClose={onDismiss}');
    expect(screenSource).toContain('autoFocus');

    const loading = renderToStaticMarkup(
      createElement(PlaceResolutionLoadingScreen, { onCancel: vi.fn() }),
    );
    expect(loading).toContain('잠시만 기다려 주세요');
    expect(loading).toContain('aria-live="polite"');
    expect(loading).not.toMatch(/https:\/\/|provider|가짜 진행률/);

    const failure = renderToStaticMarkup(
      createElement(PlaceResolutionFailureScreen, {
        canRetry: true,
        headingRef: null,
        message: '요청을 안전하게 완료하지 못했어요.',
        onOpenUrlModal: vi.fn(),
        onRetry: vi.fn(),
        onReturnToPrimary: vi.fn(),
      }),
    );
    expect(failure).toContain('새 URL 입력');
    expect(failure).toContain('이전 화면');
    expect(failure).toContain('다시 시도');
  });

  it('only allows canonical Kakao place links without credentials, query or fragments', () => {
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/123456')).toBe(true);
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/123456/')).toBe(true);
    expect(isVerifiedKakaoPlaceUrl('http://place.map.kakao.com/123456')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://evil.example/123456')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/123456?token=x')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://user@place.map.kakao.com/123456')).toBe(false);
  });

  it('keeps a deselected single row name, address and Kakao action bound to one candidate', () => {
    const response = createNativePlaceResolutionDevFixtureV3('ready', true);
    const presentation = createPlaceCandidateSelectionPresentation(response, {});
    const row = presentation.view.rows.find(({ state }) => state === 'SINGLE_CANDIDATE')!;
    const candidate = row.candidates[0]!;
    const markup = renderToStaticMarkup(
      createElement(PlaceCandidateRowView, {
        expanded: false,
        onExpandedChange: vi.fn(),
        onOpenProviderLink: vi.fn(),
        onToggle: vi.fn(),
        row: { ...row, addressHint: '서로 다른 캡션 주소' },
        selections: {},
      }),
    );

    expect(markup).toContain(candidate.providerPlaceName);
    expect(markup).toContain(candidate.displayAddress);
    expect(markup).not.toContain('서로 다른 캡션 주소');
    expect(screenSource).toContain('onOpenProviderLink(displayedCandidate.placeUrl)');
  });

  it('reuses semantic tokens with only the two missing Figma v2 selection shades', () => {
    expect(screenSource).toContain('nativePlaceCandidateTokens.page');
    expect(screenSource.match(/#[0-9a-fA-F]{3,8}/g)).toEqual(['#A6E1D4', '#D2F0E9']);

    const rowMetaTextStyle = screenSource.slice(
      screenSource.indexOf('rowMetaText: {'),
      screenSource.indexOf('readOnlyStatus: {'),
    );
    expect(rowMetaTextStyle).not.toContain('color:');
  });

  it('matches the pinned Figma geometry without adding result-screen utility controls', () => {
    expect(screenSource).toMatch(/resultHeader:\s*\{[^}]*minHeight: 72/s);
    expect(screenSource).toMatch(/hero:\s*\{[^}]*minHeight: 196/s);
    expect(screenSource).toMatch(/heroGroup:\s*\{[^}]*gap: 20/s);
    expect(screenSource).toMatch(
      /row:\s*\{[^}]*borderRadius: 20,[^}]*minHeight: 96,[^}]*paddingHorizontal: 12/s,
    );
    expect(screenSource).toMatch(/rowHeaderCopy:\s*\{[^}]*gap: 2/s);
    expect(screenSource).toMatch(/rowIcon:\s*\{[^}]*height: 40,[^}]*width: 40/s);
    expect(screenSource).toMatch(/categoryIcon:\s*\{[^}]*height: 30,[^}]*width: 30/s);
    expect(screenSource).toMatch(/singleSelectVisual:\s*\{[^}]*height: 22,[^}]*width: 22/s);
    expect(screenSource).toMatch(/candidate:\s*\{[^}]*minHeight: 72/s);
    expect(screenSource).toMatch(/comparisonSheet:\s*\{[^}]*maxHeight: ['"]82%['"]/s);
    expect(screenSource).toMatch(/providerLink:\s*\{[^}]*minHeight: 44/s);
    expect(screenSource).toMatch(/rowHeaderMeta:\s*\{[^}]*minHeight: 28/s);
    expect(screenSource).toMatch(/stickyBar:\s*\{[^}]*paddingTop: 12/s);
    expect(screenSource).toMatch(/confirmationButton:\s*\{[^}]*minHeight: 52/s);
    expect(screenSource).not.toContain('confirmationCount');
    expect(screenSource).toContain('선택한 장소만 보관함에 저장돼요');
    expect(screenSource).toContain('정확한 장소를 골라주세요');
  });

  it.each([
    ['음식점 > 카페 > 커피전문점', 'CAFE'],
    ['카페', 'CAFE'],
    ['음식점 > 한식 > 국밥', 'FOOD'],
    ['음식점', 'FOOD'],
    ['팝업', 'OTHER'],
    ['쇼핑 > 팝업스토어', 'OTHER'],
    ['문화,예술 > 전시관', 'OTHER'],
    ['교육,학문 > 학원 > 폴댄스', 'OTHER'],
    ['카페용품판매', 'CAFE'],
    [null, 'OTHER'],
  ] as const)(
    'maps %s to the exact %s artwork without guessing unknown categories',
    (category, expected) => {
      expect(resolveCandidateIconCategory(category)).toBe(expected);
    },
  );

  it('updates the icon along with the chosen candidate, not the first candidate category', () => {
    const response = createNativePlaceResolutionDevFixtureV3('ready', true);
    const presentation = createPlaceCandidateSelectionPresentation(response, {});
    const row = presentation.view.rows.find(({ state }) => state === 'NEEDS_CHOICE')!;
    const candidates = row.candidates.map((candidate, index) => ({
      ...candidate,
      categoryName: index === 0 ? '음식점' : '음식점 > 카페',
    }));
    const markup = renderToStaticMarkup(
      createElement(PlaceCandidateRowView, {
        expanded: false,
        onExpandedChange: vi.fn(),
        onOpenProviderLink: vi.fn(),
        onToggle: vi.fn(),
        row: { ...row, candidates },
        selections: { [row.placeContextId]: candidates[1]!.candidateId },
      }),
    );
    expect(markup).toContain('candidate-category-cafe');
    expect(markup).not.toContain('candidate-category-food');
    expect(markup).toContain('선택 완료');
  });
});

it.each([320, 390, 480])(
  'keeps the %i-width / 200%% text-scale hero overlay relative to the hero alone',
  (width) => {
    const summary = {
      category: null,
      contentType: 'POST',
      placeCount: 0,
      previewImageUrl: null,
      region: null,
      sourceUrl: 'https://www.instagram.com/p/HeroCaption001/',
      titleExcerpt: '가👩‍🔬e\u0301'.repeat(39) + '가👩‍🔬…',
      sourcePresentation: { title: null, tags: [{ type: 'THEME' as const, text: '아래 태그' }] },
    };
    const tree = SourceSummaryHero({ summary });
    const children = tree.props.children as TestElement[];
    const frame = children[0]!;
    const media = findElements(
      frame,
      (element) => componentName(element) === 'SourceSummaryHeroMedia',
    )[0]!;
    const overlay = findElements(
      frame,
      (element) => element.props.accessibilityRole === 'link',
    )[0]!;
    expect(media.props.title).toBe(summary.titleExcerpt);
    expect(frame.props.style).toMatchObject({ position: 'relative', alignSelf: 'stretch' });
    expect(overlay.props.style).toMatchObject({
      position: 'absolute',
      top: 0,
      right: 0,
      bottom: 0,
      left: 0,
    });
    expect(overlay.props.style).not.toHaveProperty('height');
    expect(
      findElements(frame, (element) => element.props.accessibilityLabel === '출처 태그, 아래 태그'),
    ).toHaveLength(0);
    expect(
      findElements(tree, (element) => element.props.accessibilityLabel === '출처 태그, 아래 태그'),
    ).toHaveLength(1);
    // RN-web rendering is a component/text-input fixture, not native device layout evidence.
    nativeHeroHarness.fontScale = 2;
    const markup = renderToStaticMarkup(
      createElement('div', { style: { width } }, createElement(SourceSummaryHero, { summary })),
    );
    expect(markup).toContain('font-size:34px');
    expect(markup).toContain('line-height:48px');
    nativeHeroHarness.fontScale = 1;
    expect(markup).toContain('가👩‍🔬é');
    expect(markup).toContain('아래 태그');
    expect(screenSource).not.toMatch(/heroHeadline:\s*\{[^}]*height:/s);
    expect(
      screenSource.slice(
        screenSource.indexOf('function SourceSummaryHeroMedia('),
        screenSource.indexOf('export function SourceSummaryHero('),
      ),
    ).not.toMatch(/numberOfLines|maxFontSizeMultiplier|allowFontScaling=\{false\}/);
  },
);


it.each(['브런치카페', '애견카페', '음식점 > 브런치카페', '카페,디저트', 'coffee shop'])(
  'uses cafe art for raw category %s even when canonical library category is OTHER', category => {
    expect(resolveCandidateIconCategory(category, 'OTHER')).toBe('CAFE');
  });
it.each(['레스토랑', '이자카야', '음식점 > 일식당', '식당'])(
  'groups food category %s without changing its source', category => {
    expect(resolveCandidateIconCategory(category, 'OTHER')).toBe('FOOD');
  });
