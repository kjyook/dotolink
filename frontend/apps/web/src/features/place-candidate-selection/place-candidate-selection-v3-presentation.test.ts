import {
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
  parsePlaceCandidateResolutionResponseV3,
  type PlaceCandidateResolutionResponseV3,
  type SourcePresentationV3,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import { createWebPlaceResolutionDevFixture } from './dev-fixtures';
import {
  createPlaceResolutionSourceSummary,
  createSourceHeroPresentation,
  type WebSavedPlaceSaveOutcomeCounts,
} from './place-candidate-selection-v3-presentation';

function createStrictV3Fixture(
  sourcePresentation: SourcePresentationV3 | null,
  id: 'ready' | 'partial' | 'no-places' | 'failed' = 'ready',
): PlaceCandidateResolutionResponseV3 {
  const response = createWebPlaceResolutionDevFixture(id, 'test');
  const contextStatus = response.contextExtraction.status;
  return parsePlaceCandidateResolutionResponseV3({
    ...response,
    schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
    processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    document:
      response.document === null
        ? null
        : {
            ...response.document,
            provenance: {
              ...response.document.provenance,
              profileVersion: PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
            },
          },
    contextExtraction: {
      ...response.contextExtraction,
      origin:
        contextStatus === 'NOT_STARTED' ||
        contextStatus === 'DISABLED' ||
        contextStatus === 'SKIPPED'
          ? 'NONE'
          : 'GEMINI_CURRENT_REQUEST',
    },
    sourcePresentation,
  });
}

describe('Web place candidate v3 presentation seam', () => {
  it('preserves the current v2 source summary without fabricating v3 presentation', () => {
    const response = createWebPlaceResolutionDevFixture('ready', 'test');

    expect(createPlaceResolutionSourceSummary(response)).toEqual({
      category: '카페',
      contentType: 'POST',
      placeCount: 2,
      previewImageUrl: 'https://scontent.cdninstagram.com/v/pinpop/web.jpg?fixture=1',
      region: null,
      sourceUrl: 'https://www.instagram.com/p/PinPop123/',
    });
    expect(createPlaceResolutionSourceSummary(response)).not.toHaveProperty('sourcePresentation');
  });

  it('projects strict v3 title and ordered tags with exact bytes and identity', () => {
    const response = createStrictV3Fixture({
      status: 'AVAILABLE',
      title: '성수  오후의 카페',
      tags: [
        { type: 'THEME', text: '조용한 공간' },
        { type: 'CATEGORY', text: '같은 글자' },
        { type: 'REGION', text: '같은 글자' },
      ],
    });
    const summary = createPlaceResolutionSourceSummary(response);
    const hero = createSourceHeroPresentation(summary);

    expect(summary.sourcePresentation).toEqual({
      title: '성수  오후의 카페',
      tags: [
        { type: 'THEME', text: '조용한 공간' },
        { type: 'CATEGORY', text: '같은 글자' },
        { type: 'REGION', text: '같은 글자' },
      ],
    });
    expect(summary.sourcePresentation.tags).toBe(response.sourcePresentation?.tags);
    expect(hero).toEqual({
      badge: '인스타 게시물',
      title: '성수  오후의 카페',
      tags: summary.sourcePresentation.tags,
    });
    expect(hero.tags).toBe(summary.sourcePresentation.tags);
  });

  it('applies title and tag fallbacks independently without mixing chip sets', () => {
    const titleOnly = createPlaceResolutionSourceSummary(
      createStrictV3Fixture({ status: 'AVAILABLE', title: '제목만 사용', tags: [] }),
    );
    const titleOnlyHero = createSourceHeroPresentation({ ...titleOnly, region: '서울' });
    expect(titleOnlyHero.title).toBe('제목만 사용');
    expect(titleOnlyHero.tags).toEqual([
      { type: 'CATEGORY', text: '카페' },
      { type: 'REGION', text: '서울' },
    ]);

    const tagsOnly = createPlaceResolutionSourceSummary(
      createStrictV3Fixture({
        status: 'AVAILABLE',
        title: null,
        tags: [{ type: 'USE_CASE', text: '데이트' }],
      }),
    );
    const tagsOnlyHero = createSourceHeroPresentation({ ...tagsOnly, region: '서울' });
    expect(tagsOnlyHero.title).toBe('성수 테스트 카페');
    expect(tagsOnlyHero.tags).toEqual([{ type: 'USE_CASE', text: '데이트' }]);
  });

  it('uses truthful derived values for NOT_STATED and null terminal presentation', () => {
    const notStated = createPlaceResolutionSourceSummary(
      createStrictV3Fixture({ status: 'NOT_STATED', title: null, tags: [] }),
    );
    expect(createSourceHeroPresentation(notStated)).toEqual({
      badge: '인스타 게시물',
      title: '성수 테스트 카페',
      tags: [{ type: 'CATEGORY', text: '카페' }],
    });

    const terminal = createPlaceResolutionSourceSummary(createStrictV3Fixture(null, 'failed'));
    expect(terminal.sourcePresentation).toEqual({ title: null, tags: [] });
    expect(createSourceHeroPresentation(terminal)).toEqual({
      badge: '인스타그램',
      title: '장소 · 장소 0곳',
      tags: [],
    });
  });

  it('projects the exact source badge and exposes only typed save outcome counts', () => {
    const base = createPlaceResolutionSourceSummary(
      createStrictV3Fixture({ status: 'NOT_STATED', title: null, tags: [] }),
    );
    expect(createSourceHeroPresentation({ ...base, contentType: 'POST' }).badge).toBe(
      '인스타 게시물',
    );
    expect(createSourceHeroPresentation({ ...base, contentType: 'REEL' }).badge).toBe(
      '인스타 릴스',
    );
    expect(createSourceHeroPresentation({ ...base, contentType: null }).badge).toBe('인스타그램');

    const counts = {
      total: 3,
      created: 1,
      sourceAttached: 1,
      alreadySaved: 1,
    } satisfies WebSavedPlaceSaveOutcomeCounts;
    expect(counts.total).toBe(counts.created + counts.sourceAttached + counts.alreadySaved);
  });
});

// These are the same strict response bytes served by the loopback backend double.
import heroSourceTitle from '../../../e2e/place-candidate-selection-v3/fixtures/hero-source-title.json';
import heroCaptionExcerpt from '../../../e2e/place-candidate-selection-v3/fixtures/hero-caption-excerpt.json';
import heroExistingFallback from '../../../e2e/place-candidate-selection-v3/fixtures/hero-existing-fallback.json';

it.each([heroSourceTitle, heroCaptionExcerpt, heroExistingFallback])('parses browser fixture $requestId and keeps the wire/proof immutable', (fixture) => {
  const response = parsePlaceCandidateResolutionResponseV3(fixture);
  const before = JSON.stringify(response);
  const summary = createPlaceResolutionSourceSummary(response);
  const hero = createSourceHeroPresentation(summary);
  expect(JSON.stringify(response)).toBe(before);
  expect(summary.sourcePresentation.tags).toBe(response.sourcePresentation?.tags);
  expect(summary).not.toHaveProperty('caption');
  expect(summary).not.toHaveProperty('document');
  expect(hero.title).toBe(fixture === heroSourceTitle ? heroSourceTitle.sourcePresentation.title
    : fixture === heroExistingFallback ? '장소 · 장소 0곳'
    : '가👩‍🔬e\u0301'.repeat(39) + '가👩‍🔬…');
  expect(summary.titleExcerpt === null || [...new Intl.Segmenter('ko', { granularity: 'grapheme' }).segment(summary.titleExcerpt!)].length <= 120).toBe(true);
});
