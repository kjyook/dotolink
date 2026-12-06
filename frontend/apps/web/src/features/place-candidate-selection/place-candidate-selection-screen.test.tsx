import { readFileSync } from 'node:fs';

import { createRef } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';

import { createWebPlaceResolutionDevFixture } from './dev-fixtures';
import {
  PlaceCandidateRowView,
  PlaceCandidateSelectionScreen,
  PlaceResolutionFailureScreen,
  PlaceResolutionLoadingScreen,
  SourceSummaryHero,
  UrlEntryBottomSheet,
  createPlaceResolutionSourceSummary,
  createWebSaveCtaPresentation,
  isVerifiedKakaoPlaceUrl,
  resolveHeroMediaState,
} from './place-candidate-selection-screen';
import {
  createPlaceCandidateSelectionPresentation,
  type PlaceCandidateSelectionPresentation,
} from './selection-model';
import { createPlaceCandidateSelectionState, type PlaceSelectionState } from './selection-state';
import type { SavedPlaceSavePresentation } from './saved-place-save-controller';
import type {
  PlaceResolutionSourceSummary,
  WebPlaceResolutionSourceSummaryV3,
  WebSavedPlaceSaveOutcomeCounts,
} from './place-candidate-selection-v3-presentation';

const noop = () => undefined;
const screenSource = readFileSync(
  new URL('./place-candidate-selection-screen.tsx', import.meta.url),
  'utf8',
);
const resultScreenSource = screenSource.split('export function PlaceResolutionLoadingScreen')[0]!;

type TestSavePresentation = SavedPlaceSavePresentation & {
  readonly outcomeCounts?: WebSavedPlaceSaveOutcomeCounts | null;
};

const idleSave: TestSavePresentation = {
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  phase: 'idle',
  tone: 'neutral',
};

interface FixtureState {
  readonly presentation: PlaceCandidateSelectionPresentation;
  readonly selections: PlaceSelectionState;
  readonly summary: PlaceResolutionSourceSummary;
}

function createFixtureState(
  id: 'ready' | 'partial' | 'no-places',
  selectionsOverride?: PlaceSelectionState,
): FixtureState {
  const response = createWebPlaceResolutionDevFixture(id, 'test');
  const initial = createPlaceCandidateSelectionPresentation(response, {});
  const selections = selectionsOverride ?? createPlaceCandidateSelectionState(initial.view.rows);
  return {
    presentation: createPlaceCandidateSelectionPresentation(response, selections),
    selections,
    summary: createPlaceResolutionSourceSummary(response),
  };
}

function renderScreen(
  state: FixtureState,
  savePresentation: TestSavePresentation = idleSave,
): string {
  return renderToStaticMarkup(
    <PlaceCandidateSelectionScreen
      headingRef={createRef<HTMLHeadingElement>()}
      principalEpoch={1}
      presentation={state.presentation}
      savePresentation={savePresentation}
      selections={state.selections}
      summary={state.summary}
      onCommit={noop}
      onOpenUrlModal={noop}
      onRetry={noop}
      onSaveAction={noop}
      onReturnToPrimary={noop}
      onToggle={noop}
    />,
  );
}

describe('Web place candidate selection v3 Figma screen', () => {
  it('consumes exact v3 title, ordered tags and a separate badge without mixed fallback chips', () => {
    const base = createFixtureState('ready').summary;
    const summary: WebPlaceResolutionSourceSummaryV3 = {
      ...base,
      category: '파생 카테고리',
      contentType: 'POST',
      region: '파생 지역',
      sourcePresentation: {
        title: '  원문 제목\n둘째 줄  ',
        tags: [
          { type: 'THEME', text: '  야간 산책  ' },
          { type: 'CATEGORY', text: '카페·바' },
          { type: 'REGION', text: '서울\n성수' },
        ],
      },
    };
    const markup = renderToStaticMarkup(<SourceSummaryHero summary={summary} />);

    expect(markup).toContain('  원문 제목\n둘째 줄  ');
    expect(markup).toContain('aria-label="출처 유형, 인스타 게시물"');
    expect(markup).toContain('aria-label="출처 태그,   야간 산책  , 카페·바, 서울\n성수"');
    expect(markup.indexOf('aria-label="출처 유형, 인스타 게시물"')).toBeLessThan(
      markup.indexOf('aria-label="출처 태그,   야간 산책  , 카페·바, 서울\n성수"'),
    );
    expect(markup.indexOf('  야간 산책  ')).toBeLessThan(markup.indexOf('카페·바'));
    expect(markup.indexOf('카페·바')).toBeLessThan(markup.indexOf('서울\n성수'));
    expect(markup.indexOf('서울\n성수')).toBeLessThan(
      markup.indexOf('aria-label="Instagram 원본 게시물 열기"'),
    );
    expect(markup).not.toContain('파생 카테고리');
    expect(markup).not.toContain('파생 지역');
    expect(markup).not.toContain('원본 ·');
  });

  it('falls back title and tags independently', () => {
    const base = createFixtureState('ready').summary;
    const sourceTagsOnly: WebPlaceResolutionSourceSummaryV3 = {
      ...base,
      category: '파생 카테고리',
      region: '파생 지역',
      sourcePresentation: {
        title: null,
        tags: [{ type: 'USE_CASE', text: '데이트' }],
      },
    };
    const sourceTitleOnly: WebPlaceResolutionSourceSummaryV3 = {
      ...base,
      category: '파생 카테고리',
      region: '파생 지역',
      sourcePresentation: { title: '소스 제목', tags: [] },
    };
    const tagsOnly = renderToStaticMarkup(<SourceSummaryHero summary={sourceTagsOnly} />);
    const titleOnly = renderToStaticMarkup(<SourceSummaryHero summary={sourceTitleOnly} />);

    expect(tagsOnly).toContain('파생 지역\n파생 카테고리 · 장소 2곳');
    expect(tagsOnly).toContain('데이트');
    expect(tagsOnly).not.toContain('출처 태그, 파생 카테고리');
    expect(titleOnly).toContain('소스 제목');
    expect(titleOnly).toContain('출처 태그, 파생 카테고리, 파생 지역');
  });

  it('keeps the Instagram original and preview as strict no-referrer browser resources', () => {
    const state = createFixtureState('ready');
    const markup = renderToStaticMarkup(<SourceSummaryHero summary={state.summary} />);

    expect(markup).toContain('aria-label="Instagram 원본 게시물 열기"');
    expect(markup).toContain('href="https://www.instagram.com/p/PinPop123/"');
    expect(markup).toContain('target="_blank"');
    expect(markup).toContain('rel="noopener noreferrer"');
    expect(markup).toContain('referrerPolicy="no-referrer"');
    expect(markup).toContain('data-hero-media-state="PLACEHOLDER"');
    expect(markup).toContain('<img alt="" aria-hidden="true"');
    expect(markup).not.toContain('원본 ·');
    expect(markup).not.toContain('saveProof');

    const invalid = renderToStaticMarkup(
      <SourceSummaryHero
        summary={{
          ...state.summary,
          previewImageUrl: 'https://evil.invalid/preview.jpg',
          sourceUrl: 'https://evil.invalid/source',
        }}
      />,
    );
    expect(invalid).not.toContain('evil.invalid');
    expect(invalid).not.toContain('Instagram 원본 게시물 열기');
    expect(invalid).toContain('data-hero-media-state="PLACEHOLDER"');
  });

  it('keeps null, loading, error and changed preview URLs on the local placeholder', () => {
    const validPreview = 'https://scontent.cdninstagram.com/v/pinpop/web.jpg?fixture=1';

    expect(resolveHeroMediaState(null, { phase: 'LOADED', url: null })).toBe('PLACEHOLDER');
    expect(resolveHeroMediaState(validPreview, { phase: 'LOADING', url: validPreview })).toBe(
      'PLACEHOLDER',
    );
    expect(resolveHeroMediaState(validPreview, { phase: 'ERROR', url: validPreview })).toBe(
      'PLACEHOLDER',
    );
    expect(
      resolveHeroMediaState(validPreview, {
        phase: 'LOADED',
        url: 'https://scontent.cdninstagram.com/v/pinpop/previous.jpg',
      }),
    ).toBe('PLACEHOLDER');
    expect(resolveHeroMediaState(validPreview, { phase: 'LOADED', url: validPreview })).toBe(
      'VALID_PREVIEW',
    );
  });

  it('renders the four typed row states and moves comparison choices into the sheet', () => {
    const ready = createFixtureState('ready');
    const readyMarkup = renderScreen(ready);
    const partialMarkup = renderScreen(createFixtureState('partial'));
    const unresolvedMarkup = renderScreen(createFixtureState('no-places'));

    expect(readyMarkup).toContain('후보 1곳');
    expect(readyMarkup).toContain('후보 2곳 · 선택 필요');
    expect(readyMarkup).toContain('aria-expanded="false"');
    expect(partialMarkup).toContain('조회 실패');
    expect(partialMarkup).toContain('카카오 조회에 실패했어요');
    expect(unresolvedMarkup).toContain('후보 없음');
    expect(unresolvedMarkup).toContain('일치하는 장소를 찾지 못했어요');

    const choiceRow = ready.presentation.view.rows[1]!;
    const selectedCandidate = choiceRow.candidates[1]!;
    const expanded = renderToStaticMarkup(
      <PlaceCandidateRowView
        expanded
        row={choiceRow}
        selections={{ [choiceRow.placeContextId]: selectedCandidate.candidateId }}
        onExpandedChange={noop}
        onToggle={noop}
      />,
    );
    expect(expanded).toContain('aria-expanded="true"');
    expect(expanded).toContain('선택 완료');
    expect(expanded).not.toContain('aria-pressed=');
    expect(resultScreenSource).toContain('<ProductSheet\n          geometry="candidate"');
    expect(resultScreenSource).toContain(
      'restoreFocusWhen={() => choiceFocusRestoreRequestedRef.current}',
    );
    expect(resultScreenSource).toContain('setChoiceDraft(candidate.candidateId)');
    expect(resultScreenSource).toContain('choiceSession.principalEpoch === principalEpoch');
    expect(resultScreenSource).toContain('principalEpoch,');
    expect(resultScreenSource).toContain(
      'selections[choiceRow.placeContextId] !== candidate.candidateId',
    );

    const single = ready.presentation.view.rows[0]!;
    const candidate = single.candidates[0]!;
    const deselectedSingle = renderToStaticMarkup(
      <PlaceCandidateRowView
        expanded={false}
        row={{ ...single, addressHint: '서로 다른 캡션 주소' }}
        selections={{}}
        onExpandedChange={noop}
        onToggle={noop}
      />,
    );
    expect(deselectedSingle).toContain(candidate.providerPlaceName);
    expect(deselectedSingle).toContain(candidate.displayAddress);
    expect(deselectedSingle).toContain(candidate.placeUrl);
    expect(deselectedSingle).not.toContain('서로 다른 캡션 주소');
  });

  it('offers explicit direct search next to candidate count and preserves the zero-result entry', () => {
    const unresolved = renderScreen(createFixtureState('no-places'));
    expect(unresolved).toContain('직접 찾기');
    expect(unresolved).not.toContain('준비 중');
    expect(resultScreenSource).toContain('onClick={onDirectFind}');
    const noPlaces = createFixtureState('no-places');
    const emptyMarkup = renderScreen({
      ...noPlaces,
      presentation: {
        ...noPlaces.presentation,
        counts: { selectable: 0, selected: 0 },
        view: { ...noPlaces.presentation.view, rows: [] },
      },
      summary: { ...noPlaces.summary, placeCount: 0 },
    });
    expect(emptyMarkup).toContain('일치하는 장소를 찾지 못했어요');
    expect(emptyMarkup).toContain('직접 찾기');
    expect(emptyMarkup).not.toContain('place-selection-confirmation-bar');
  });

  it('emits only exact strict Kakao anchors and removes invalid actions', () => {
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/12345')).toBe(true);
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/12345/')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('http://place.map.kakao.com/12345')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/abc')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://place.map.kakao.com/12345?next=evil')).toBe(false);
    expect(isVerifiedKakaoPlaceUrl('https://evil.example/12345')).toBe(false);

    const ready = createFixtureState('ready');
    const row = ready.presentation.view.rows[0]!;
    const valid = renderToStaticMarkup(
      <PlaceCandidateRowView
        expanded={false}
        row={row}
        selections={ready.selections}
        onExpandedChange={noop}
        onToggle={noop}
      />,
    );
    expect(valid).toContain('href="https://place.map.kakao.com/1101"');
    expect(valid).toContain('target="_blank"');
    expect(valid).toContain('rel="noopener noreferrer"');
    expect(valid).toContain('referrerPolicy="no-referrer"');

    const invalidRow = {
      ...row,
      candidates: row.candidates.map((candidate) => ({
        ...candidate,
        provider: "KAKAO" as const,
        placeUrl: `${candidate.placeUrl}/`,
      })),
    };
    const invalid = renderToStaticMarkup(
      <PlaceCandidateRowView
        expanded={false}
        row={invalidRow}
        selections={ready.selections}
        onExpandedChange={noop}
        onToggle={noop}
      />,
    );
    expect(invalid).not.toContain('카카오맵에서 보기');
    expect(resultScreenSource).not.toMatch(/window\.open|prefetch|router\.push/);
  });

  it('projects exact zero, idle, saving, success, retry/backoff and terminal CTA states', () => {
    expect(createWebSaveCtaPresentation(idleSave, false, 0)).toEqual({
      enabled: false,
      label: '장소를 선택해주세요',
      useSaveAction: false,
    });
    expect(createWebSaveCtaPresentation(idleSave, true, 1)).toEqual({
      enabled: true,
      label: '1곳 저장하기',
      useSaveAction: false,
    });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, busy: true, buttonLabel: '저장 중…', phase: 'saving' },
        true,
        1,
      ),
    ).toEqual({ enabled: false, label: '저장 중…', useSaveAction: false });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, buttonLabel: '저장 완료', phase: 'succeeded', tone: 'success' },
        true,
        1,
      ),
    ).toEqual({ enabled: false, label: '저장 완료', useSaveAction: false });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, action: 'retry', phase: 'retryable-failed', tone: 'error' },
        false,
        1,
      ),
    ).toEqual({ enabled: true, label: '다시 시도', useSaveAction: true });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, action: null, phase: 'retryable-failed', tone: 'error' },
        false,
        1,
      ),
    ).toEqual({ enabled: false, label: '다시 시도', useSaveAction: true });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, action: 'reload', phase: 'retryable-failed', tone: 'error' },
        false,
        1,
      ),
    ).toEqual({ enabled: true, label: '로그인 상태 확인', useSaveAction: true });
    expect(
      createWebSaveCtaPresentation(
        { ...idleSave, action: 'policy', phase: 'terminal-failed', tone: 'error' },
        false,
        1,
      ),
    ).toEqual({ enabled: true, label: '약관 확인', useSaveAction: true });
  });

  it('locks row mutation and renders typed success counts without parsing message prose', () => {
    const zero = renderScreen(createFixtureState('ready', {}));
    expect(zero).toContain('장소를 선택해주세요');
    expect(zero).toContain('disabled=""');

    const saving = renderScreen(createFixtureState('ready'), {
      action: null,
      busy: true,
      buttonLabel: '저장 중…',
      message: '선택한 장소를 저장하고 있어요.',
      phase: 'saving',
      tone: 'neutral',
    });
    expect(saving).toContain('aria-busy="true"');
    expect(saving).toContain('저장 중…');
    expect(saving).toContain('animate-spin');
    expect(saving).toContain('inert=""');

    const succeeded = renderScreen(createFixtureState('ready'), {
      action: null,
      busy: false,
      buttonLabel: '저장 완료',
      message: '문장 속 가짜 합계 999곳',
      outcomeCounts: { total: 3, created: 1, sourceAttached: 1, alreadySaved: 1 },
      phase: 'succeeded',
      tone: 'success',
    });
    expect(succeeded).toContain('저장 완료');
    expect(succeeded).toContain('3곳이 저장되었어요');
    expect(succeeded).toContain('새 카드 1곳 · 출처 추가 1곳 · 이미 저장됨 1곳');
    expect(succeeded).not.toContain('가짜 합계 999곳');
    expect(succeeded).toContain('aria-live="polite"');
    expect(succeeded).toContain('inert=""');

    const terminal = renderScreen(createFixtureState('ready'), {
      action: 'recheck',
      busy: false,
      buttonLabel: '선택 완료',
      message: '현재 장소 정보를 저장할 수 없어요.',
      phase: 'terminal-failed',
      tone: 'error',
    });
    expect(terminal).toContain('장소 다시 확인');
    expect(terminal).toContain('role="alert"');
    expect(terminal).toContain('aria-live="assertive"');
    expect(terminal).toContain('inert=""');
  });

  it('matches responsive geometry, measured footer and place-candidate token envelope', () => {
    const markup = renderScreen(createFixtureState('ready'));

    expect(markup).toContain('추출 결과');
    expect(markup).toContain('링크가 자동으로 정리되었어요');
    expect(markup).not.toContain('>새 URL<');
    expect(markup).toContain('min-h-[196px]');
    expect(markup).toContain('min-h-24');
    expect(markup).toContain('size-10');
    expect(markup).toContain('rounded-[20px]');
    expect(markup).toContain('min-h-[52px]');
    expect(markup).toContain('max-w-[390px]');
    expect(markup).toContain('style="padding-bottom:calc(106px + 8px)"');
    expect(resultScreenSource).toContain('ResizeObserver');
    expect(resultScreenSource).toContain('break-words');
    expect(resultScreenSource).toContain('geometry="candidate"');
    expect(resultScreenSource).not.toContain('h-[75px]');
    expect(resultScreenSource).not.toContain('text-ellipsis');
    expect(resultScreenSource).toContain('overflow-wrap:anywhere');
    expect(resultScreenSource).not.toContain('--pp-color-');
    expect(resultScreenSource).toContain('border-[var(--pp-place-candidate-accent)]');
    expect(resultScreenSource).toContain('bg-[var(--pp-category-cafe-soft)]');
    expect(resultScreenSource).not.toContain('figma.com');
  });

  it('renders API FAILED through the existing row-free failure surface', () => {
    const response = createWebPlaceResolutionDevFixture('failed', 'test');
    const presentation = createPlaceCandidateSelectionPresentation(response, {});
    const markup = renderToStaticMarkup(
      <PlaceResolutionFailureScreen
        canRetry={presentation.actions.includes('RETRY')}
        headingRef={createRef<HTMLHeadingElement>()}
        message="장소 후보 결과를 만들지 못했어요."
        onOpenUrlModal={noop}
        onRetry={noop}
        onReturnToPrimary={noop}
      />,
    );

    expect(presentation.view.state).toBe('FAILED');
    expect(presentation.view.rows).toEqual([]);
    expect(markup).toContain('장소 후보 결과를 만들지 못했어요.');
    expect(markup).not.toContain('추출된 장소');
    expect(markup).not.toContain('place-selection-confirmation-bar');
  });

  it('keeps the input dialog and loading surface accessible and request-free', () => {
    const modal = renderToStaticMarkup(
      <UrlEntryBottomSheet
        draft=""
        inlineError={null}
        inputRef={createRef<HTMLInputElement>()}
        visible
        onChangeDraft={noop}
        onDismiss={noop}
        onSubmit={noop}
      />,
    );
    const loading = renderToStaticMarkup(<PlaceResolutionLoadingScreen onCancel={noop} />);

    expect(modal).toContain('role="dialog"');
    expect(modal).toContain('aria-modal="true"');
    expect(modal).toContain('type="url"');
    expect(modal).not.toContain('개발 전용 offline fixture');
    expect(loading).toContain('role="status"');
    expect(loading).toContain('aria-live="polite"');
    expect(resultScreenSource).not.toMatch(/localStorage|sessionStorage|indexedDB|sendBeacon/);
  });
});

it('renders the bounded excerpt as inert text and preserves source title precedence', () => {
  const base = createFixtureState('ready').summary;
  const summary = {
    ...base,
    titleExcerpt: '<b>첫 내용</b> **카페**.',
    sourcePresentation: { title: null, tags: [] },
  };
  const markup = renderToStaticMarkup(<SourceSummaryHero summary={summary} />);
  expect(markup).toContain('&lt;b&gt;첫 내용&lt;/b&gt; **카페**.');
  expect(markup).not.toContain('<b>첫 내용</b>');
  expect(markup).toContain('[overflow-wrap:anywhere]');
  const titledSummary = { ...summary, sourcePresentation: { title: '원본  제목', tags: [] } };
  const titled = renderToStaticMarkup(<SourceSummaryHero summary={titledSummary} />);
  expect(titled).toContain('원본  제목');
  expect(titled).not.toContain('첫 내용');
});
