import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import {
  createSavedPlaceCardDetailClientState,
  projectSavedPlaceCardDetailConfirmationProgress,
  completeSavedPlaceCardDetail,
  startSavedPlaceCardDetail,
  reachSavedPlaceCardDetailPollBoundary,
  selectSavedPlaceCardDetailPollBoundarySchedule,
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailPresentation,
  toggleSavedPlaceCardDetailDisclosure,
} from '@pinpop/shared/saved-place-card-detail-client';

import {
  SavedPlaceCardDetailScreen,
  type SavedPlaceCardDetailScreenProps,
} from './saved-place-card-detail-screen';
import { SavedPlaceCardDetailSheetScreen } from './saved-place-card-detail-sheet-screen';
import { collectWebDetailCitations, projectWebDetailPresentation } from './web-detail-presentation';

const FIXTURE_RESPONSE = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
const screenSource = readFileSync(
  new URL('./saved-place-card-detail-screen.tsx', import.meta.url),
  'utf8',
);

function readyState(thumbnailLoadFailed = false, hoursExpanded = false, response = FIXTURE_RESPONSE) {
  const initialPresentation = projectSavedPlaceCardDetailPresentation(response, {
    currentEpochMs: Date.parse('2026-01-01T00:00:00.000Z'),
    reduceMotion: false,
    thumbnailLoadFailed,
  });
  const presentation = hoursExpanded
    ? toggleSavedPlaceCardDetailDisclosure(initialPresentation, 'BUSINESS_HOURS')
    : initialPresentation;
  return Object.freeze({
    ...createSavedPlaceCardDetailClientState(1),
    phase: presentation.phase,
    canonicalCardId: response.card.id,
    presentation,
  });
}

describe('saved-place card detail Figma/semantic Web screen', () => {
  it.each([['CE7', true], ['FD6', true], ['AT4', false], [null, false]] as const)(
    'shows menu and price in full and map detail according to the saved category %s',
    (groupCode, expected) => {
      const response = {...FIXTURE_RESPONSE, place: {...FIXTURE_RESPONSE.place,
        category: {name: null, groupName: null, groupCode}}};
      const props = {
        state: readyState(false, false, response),
        details: projectWebDetailPresentation(response),
        onAuthAction: () => {},
        onBack: () => {},
        onPlaceholder: () => {},
        onRetry: () => {},
        onToggle: () => {},
        favorite: {phase: 'loading' as const},
        onFavorite: () => {},
        visit: {phase: 'loading' as const},
        onVisitRetry: () => {},
      };
      for (const html of [
        renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
        renderToStaticMarkup(<SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="장소" />),
      ]) {
        expect(html.includes('>대표 메뉴<')).toBe(expected);
        expect(html.includes('>가격대<')).toBe(expected);
        expect(html).toContain('>운영시간<');
        expect(html).toContain('>주차<');
      }
    },
  );
  it('shows the natural paragraph once as plaintext or hides it entirely in full and sheet detail', () => {
    const text = '<b>조용한 곳</b> **혼밥** https://example.org';
    for (const naturalDescription of [text, null]) {
      const state = readyState();
      const body = {
        ...state.presentation!,
        naturalDescription,
        webInformation: {
          ...state.presentation!.webInformation,
          kind: 'ABSENT' as const,
          units: [],
          body: null,
          title: null,
        },
      };
      const props = {
        state: { ...state, presentation: body },
        details: projectWebDetailPresentation(FIXTURE_RESPONSE),
        onAuthAction: () => {},
        onBack: () => {},
        onPlaceholder: () => {},
        onRetry: () => {},
        onToggle: () => {},
        favorite: { phase: 'loading' as const },
        onFavorite: () => {},
        visit: { phase: 'loading' as const },
        onVisitRetry: () => {},
      };
      for (const html of [
        renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
        renderToStaticMarkup(
          <SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="카페" />,
        ),
      ]) {
        expect(html.match(/aria-label="장소 설명"/g) ?? []).toHaveLength(
          naturalDescription === null ? 0 : 1,
        );
        expect(html).not.toContain('<b>조용한 곳</b>');
        expect(html).not.toContain('href="https://example.org"');
        if (naturalDescription)
          expect(html).toContain('&lt;b&gt;조용한 곳&lt;/b&gt; **혼밥** https://example.org');
        expect(html).not.toContain('웹에서 찾은 정보');
        expect(html).toContain('주차');
        expect(html).toContain('게시글 속 이곳');
      }
    }
  });

  it('shows READY map values with unresolved field warnings in full and embedded detail', () => {
    const citationId = '00000000-0000-0000-0000-000000000001';
    const fields = [
      ['MENU', '합성 메뉴'],
      ['PRICE', '합성 메뉴 19,000원'],
      ['PARKING', '자체 주차장 없음·인근 유료주차장 이용 가능'],
      ['BUSINESS_HOURS', '월요일 11:00~20:30'],
    ] as const;
    const response = {
      ...FIXTURE_RESPONSE,
      mapFirstEnrichment: {
        status: 'READY' as const,
        researchedAt: '2026-10-05T01:00:00Z',
        facts: fields.map(([field, value], i) => ({
          id: `00000000-0000-0000-0000-00000000001${i}`,
          field,
          value,
          citationIds: [citationId],
        })),
        citations: [
          {
            id: citationId,
            sourceKind: 'KAKAO_MAP_PLACE_PAGE' as const,
            retrievalMethod: 'TAVILY_EXTRACT' as const,
            sourceUrl: 'https://place.map.kakao.com/123',
            sourceTitle: null,
            publishedAt: null,
            observedAt: '2026-10-05T01:00:00Z',
          },
        ],
        keywords: ['혼밥', '조용한 분위기', '친절한 서비스', '추가 키워드'].map((text) => ({
          text,
          citationIds: [citationId],
        })),
        conflicts: [
          {
            field: 'PARKING' as const,
            alternatives: [
              { value: '주차 불가', citationIds: [citationId] },
              { value: '인근 유료주차 가능', citationIds: [citationId] },
            ],
            selectedValue: null,
            selectionReason: 'UNRESOLVED' as const,
          },
        ],
        warnings: [{ code: 'CONFLICT' as const, field: 'PARKING' as const }],
      },
    };
    const presentation = projectSavedPlaceCardDetailPresentation(response, {
      currentEpochMs: Date.parse('2026-10-05T02:00:00Z'),
      reduceMotion: true,
    });
    const state = {
      ...createSavedPlaceCardDetailClientState(1),
      phase: presentation.phase,
      canonicalCardId: response.card.id,
      presentation,
    };
    const props = {
      state,
      details: projectWebDetailPresentation(response),
      onAuthAction: () => {},
      onBack: () => {},
      onPlaceholder: () => {},
      onRetry: () => {},
      onToggle: () => {},
      favorite: { phase: 'loading' as const },
      onFavorite: () => {},
      visit: { phase: 'loading' as const },
      onVisitRetry: () => {},
    };
    for (const html of [
      renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
      renderToStaticMarkup(
        <SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="카페" />,
      ),
    ]) {
      expect(html).toContain('자체 주차장 없음·인근 유료주차장 이용 가능');
      expect(html).toContain('미해결 후보: 주차 불가');
      expect(html).toContain('미해결 후보: 인근 유료주차 가능');
      expect(html).toContain('확인');
      expect(html).toContain('조용한 분위기');
    }
    expect(presentation.phase).toBe('READY');
    expect(presentation.hero.keywords).toHaveLength(3);
    const noSignature = {
      ...response,
      placeEnrichment: {
        ...response.placeEnrichment!,
        summaryItems: response.placeEnrichment!.summaryItems.filter(
          (item) => item.topic !== 'SIGNATURE',
        ),
      },
    };
    const noSignatureBody = projectSavedPlaceCardDetailPresentation(noSignature, {
      currentEpochMs: Date.parse('2026-10-05T02:00:00Z'),
    });
    const noSignatureProps = {
      ...props,
      state: { ...state, presentation: noSignatureBody },
      details: projectWebDetailPresentation(noSignature),
    };
    for (const html of [
      renderToStaticMarkup(<SavedPlaceCardDetailScreen {...noSignatureProps} />),
      renderToStaticMarkup(
        <SavedPlaceCardDetailSheetScreen {...noSignatureProps} visible categoryLabel="카페" />,
      ),
    ]) {
      expect(html).not.toContain('웹에서 찾은 정보');
      expect(html).toContain('자체 주차장 없음·인근 유료주차장 이용 가능');
      expect(html).toContain('미해결 후보: 주차 불가');
    }
  });
  it('announces detail and authentication failures after loading ends', () => {
    const failedState = Object.freeze({
      ...createSavedPlaceCardDetailClientState(1),
      phase: 'DETAIL_GET_FAILED' as const,
    });
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={failedState}
        details={null}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'loading' }}
        onFavorite={() => undefined}
        visit={{ phase: 'loading' }}
        onVisitRetry={() => undefined}
      />,
    );

    expect(html).toContain('role="alert"');
    expect(html).toContain('카드를 불러오지 못했어요');
    expect(html).toContain('다시 시도');
  });

  it('renders the Clean & Sources order with the favorite beside the title', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={readyState()}
        details={projectWebDetailPresentation(FIXTURE_RESPONSE)}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );
    expect(html.indexOf('방문 전에 확인해요')).toBeLessThan(html.indexOf('게시글 속 이곳'));
    expect(html.indexOf('게시글 속 이곳')).toBeLessThan(html.indexOf('웹에서 찾은 정보'));
    expect(html.indexOf('웹에서 찾은 정보')).toBeLessThan(html.indexOf('내 방문과 저장일'));
    expect(html).not.toContain('웹 출처 1');
    expect(html).not.toContain('개 보기');
    expect(html).toContain('aria-label="장소 상세 정보"');
    expect(html).toContain('saved-place-detail-business-hours-panel');
    expect(html).toContain('saved-place-detail-representative-menu-panel');
    expect(html).toContain('aria-label="뒤로"');
    expect(html).not.toContain('role="dialog"');
    expect(html).toContain('aria-pressed="false"');
    expect(html.indexOf('aria-label="찜하기"')).toBeGreaterThan(html.indexOf('</header>'));
    expect(html).toContain('whitespace-pre-wrap');
    expect(html).toContain('referrerPolicy="no-referrer"');
    expect(html).toContain('height:calc(100dvh - var(--pp-navigation-reservation, 0px))');
    expect(html).toContain('max-w-[480px]');
    expect(html).not.toContain('max-w-[390px]');
    expect(html).not.toContain('next/image');
  });

  it('keeps citation associations but hides ordinary citation actions in embedded detail', () => {
    const state = readyState();
    const body = state.presentation!;
    const details = projectWebDetailPresentation(FIXTURE_RESPONSE);
    const nonSignatureUnit = body.webInformation.units.find(
      (_, index) => details.summaryTopics[index] !== 'SIGNATURE',
    )!;
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailSheetScreen
        state={state}
        details={details}
        categoryLabel="카페"
        visible
        onAuthAction={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );

    expect(html).not.toContain(nonSignatureUnit.text);
    for (const citation of collectWebDetailCitations(body, details)) {
      expect(html).not.toContain(`href="${citation.url.replaceAll('&', '&amp;')}"`);
    }
    expect(collectWebDetailCitations(body, details).length).toBeGreaterThan(0);
    expect(html).not.toContain('출처 목록');
  });

  it.each(['MENU', 'PARKING', 'PRICE'] as const)(
    'keeps one independent PARTIAL status without a %s-only extra section in both render paths',
    (topic) => {
      const enrichment = FIXTURE_RESPONSE.placeEnrichment!;
      const response = {
        ...FIXTURE_RESPONSE,
        placeEnrichment: {
          ...enrichment,
          status: 'PARTIAL' as const,
          summaryItems: enrichment.summaryItems.filter((item) => item.topic === topic),
        },
      };
      const presentation = projectSavedPlaceCardDetailPresentation(response, {
        currentEpochMs: Date.parse('2026-01-01T00:00:00.000Z'),
        reduceMotion: false,
        thumbnailLoadFailed: false,
      });
      const state = Object.freeze({
        ...createSavedPlaceCardDetailClientState(1),
        phase: presentation.phase,
        canonicalCardId: response.card.id,
        presentation,
      });
      const props = {
        state,
        details: projectWebDetailPresentation(response),
        onAuthAction: () => {},
        onBack: () => {},
        onPlaceholder: () => {},
        onRetry: () => {},
        onToggle: () => {},
        favorite: { phase: 'ready' as const, value: false, revision: 1 },
        onFavorite: () => {},
        visit: { phase: 'ready' as const, value: 0 },
        onVisitRetry: () => {},
      };
      for (const html of [
        renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
        renderToStaticMarkup(
          <SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="카페" />,
        ),
      ]) {
        expect(html.split(presentation.statusMessage!.body)).toHaveLength(2);
        expect(html).not.toContain('웹에서 찾은 정보');
        expect(html).not.toContain('웹에서 추가로 표시할 장소 특징이 없어요.');
      }
    },
  );

  it('names the local hero-media fallback exactly', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={readyState(true)}
        details={projectWebDetailPresentation(FIXTURE_RESPONSE)}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'failed', action: 'retry-read', value: null }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );
    expect(html).toContain('aria-label="대표 이미지 없음"');
    expect(html).toContain('role="img"');
  });

  it('renders the Tavily/Kakao hours provenance inside the Figma disclosure sheet', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={readyState(false, true)}
        details={projectWebDetailPresentation(FIXTURE_RESPONSE)}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );
    expect(html).toContain('role="dialog"');
    expect(html).toContain('카카오맵에서 수집한 영업시간');
    expect(html).not.toContain('카카오맵 출처 1');
    expect(html).toContain('현재 영업시간과 다를 수 있어요.');
  });

  it('threads a removed disclosure focus target into its compact replacement row', () => {
    const ready = readyState();
    const presentation = ready.presentation!;
    const state = Object.freeze({
      ...ready,
      presentation: Object.freeze({
        ...presentation,
        infoGrid: Object.freeze(
          presentation.infoGrid.map((cell) =>
            cell.id === 'BUSINESS_HOURS' ? Object.freeze({ ...cell, disclosure: null }) : cell,
          ),
        ) as typeof presentation.infoGrid,
      }),
      focusTarget: 'BUSINESS_HOURS_CELL' as const,
    });
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={state}
        details={projectWebDetailPresentation(FIXTURE_RESPONSE)}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );

    expect(html).toContain('tabindex="-1"');
    expect(screenSource).toContain('(disclosureControl.current ?? compactRow.current)?.focus();');
  });

  it('does not offer address copying when the validated card has no address', () => {
    const response = {
      ...FIXTURE_RESPONSE,
      place: {
        ...FIXTURE_RESPONSE.place,
        address: { road: null, lot: null },
      },
    };
    const presentation = projectSavedPlaceCardDetailPresentation(response, {
      currentEpochMs: Date.parse('2026-01-01T00:00:00.000Z'),
      reduceMotion: false,
      thumbnailLoadFailed: false,
    });
    const state = Object.freeze({
      ...createSavedPlaceCardDetailClientState(1),
      phase: presentation.phase,
      canonicalCardId: response.card.id,
      presentation,
    });
    const html = renderToStaticMarkup(
      <SavedPlaceCardDetailScreen
        state={state}
        details={projectWebDetailPresentation(response)}
        onAuthAction={() => undefined}
        onBack={() => undefined}
        onPlaceholder={() => undefined}
        onRetry={() => undefined}
        onToggle={() => undefined}
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={() => undefined}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={() => undefined}
      />,
    );

    expect(html).toContain('주소 정보 없음');
    expect(html).not.toContain('aria-label="주소 복사"');
  });

  it('distinguishes visit loading, failure retry, and an actual zero count', () => {
    const renderVisit = (visit: SavedPlaceCardDetailScreenProps['visit']) =>
      renderToStaticMarkup(
        <SavedPlaceCardDetailScreen
          state={readyState()}
          details={projectWebDetailPresentation(FIXTURE_RESPONSE)}
          onAuthAction={() => undefined}
          onBack={() => undefined}
          onPlaceholder={() => undefined}
          onRetry={() => undefined}
          onToggle={() => undefined}
          favorite={{ phase: 'ready', value: false, revision: 1 }}
          onFavorite={() => undefined}
          visit={visit}
          onVisitRetry={() => undefined}
        />,
      );

    const loading = renderVisit({ phase: 'loading' });
    expect(loading).toContain('내 방문 횟수 확인 중');
    expect(loading).toContain('role="status"');

    const failed = renderVisit({ phase: 'failed' });
    expect(failed).toContain('내 방문 횟수 미확인 · 다시 시도');
    expect(failed).toContain('aria-label="방문 횟수 다시 시도"');

    expect(renderVisit({ phase: 'ready', value: 0 })).toContain('내 방문 0회');
  });
});

it.each([false, true])(
  'cycles the same silent confirmation dots in both Web consumers (reduced motion %s)',
  (reduceMotion) => {
    const response = {
      ...FIXTURE_RESPONSE,
      sourceContexts: FIXTURE_RESPONSE.sourceContexts.map((context) => ({
        ...context,
        businessHours: [],
      })),
      placeEnrichment: {
        status: 'PREPARING' as const,
        researchedAt: null,
        facts: [],
        citations: [],
        summaryItems: [],
        keywords: [],
        businessHours: { status: 'NOT_READY' as const },
      },
    };
    const body = projectSavedPlaceCardDetailPresentation(response, { reduceMotion });
    const opened = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(1), {
      cardId: response.card.id,
      principalEpoch: 1,
    });
    const initial = completeSavedPlaceCardDetail(opened.state, {
      fence: opened.dispatch!.fence,
      result: { kind: 'DETAIL_RESPONSE', response },
      completedAtEpochMs: 0,
      presentation: { reduceMotion },
    }).state;
    const running = [0, 1, 2, 3, 9, 10].map((seconds) => ({
      ...initial,
      presentation: projectSavedPlaceCardDetailConfirmationProgress(body, seconds),
    }));
    const stopped = reachSavedPlaceCardDetailPollBoundary(
      initial,
      selectSavedPlaceCardDetailPollBoundarySchedule(initial)!,
      12_000,
    ).state;
    for (const state of [...running, stopped]) {
      const presentation = state.presentation!;
      const props: SavedPlaceCardDetailScreenProps = {
        state,
        details: projectWebDetailPresentation(response),
        onAuthAction: () => {},
        onBack: () => {},
        onPlaceholder: () => {},
        onRetry: () => {},
        onToggle: () => {},
        favorite: { phase: 'loading' },
        onFavorite: () => {},
        visit: { phase: 'loading' },
        onVisitRetry: () => {},
      };
      for (const html of [
        renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
        renderToStaticMarkup(
          <SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="카페" />,
        ),
      ]) {
        expect(
          html.match(/data-testid="saved-place-detail-confirmation" aria-live="off"/g),
        ).toHaveLength(4);
        expect(html).not.toContain('role="timer"');
        expect(html).not.toContain('영업시간 확인 중');
        if (presentation.phase === 'PREPARING') {
          const dots = '.'.repeat(
            (presentation.infoGrid[1].confirmationProgress!.elapsedSeconds % 3) + 1,
          );
          const indicators =
            html.match(/>확인중<span aria-hidden="true"[^>]*>[^<]*<\/span><\/span>/g) ?? [];
          expect(indicators).toHaveLength(4);
          expect(indicators.every((indicator) => indicator.includes(`>${dots}</span>`))).toBe(true);
        } else {
          expect(html.match(/>확인 지연<\/span>/g)).toHaveLength(4);
          expect(html).not.toContain('초 경과');
        }
        const statuses = html.match(/<div role="status"[^>]*>[\s\S]*?<\/div>/g) ?? [];
        expect(
          statuses.every((status) => !status.includes('saved-place-detail-confirmation')),
        ).toBe(true);
        expect(/내 방문 횟수 확인 중|방문 횟수 · 불러오는 중/.test(html)).toBe(true);
      }
    }
  },
);
