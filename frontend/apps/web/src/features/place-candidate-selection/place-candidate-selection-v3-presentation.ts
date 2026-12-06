import {
  isPlaceResolutionSourcePreviewUrl,
  projectSourcePresentationV3,
  projectSourceTitleExcerpt,
  type PlaceCandidateResolutionResponse,
  type SourceEntryResolutionResponse,
  type SourcePresentationTag,
  type SourcePresentationViewModel,
} from '@pinpop/shared';

export interface PlaceResolutionSourceSummary {
  readonly category: string | null;
  readonly contentType: string | null;
  readonly placeCount: number;
  readonly previewImageUrl: string | null;
  readonly region: string | null;
  readonly sourceUrl: string;
  readonly titleExcerpt?: string | null;
}

export interface WebPlaceResolutionSourceSummaryV3 extends PlaceResolutionSourceSummary {
  readonly sourcePresentation: SourcePresentationViewModel;
  readonly titleExcerpt?: string | null;
}

export interface SourceHeroPresentation {
  readonly badge: '인스타 게시물' | '인스타 릴스' | '인스타그램';
  readonly tags: readonly SourcePresentationTag[];
  readonly title: string;
}

export interface WebSavedPlaceSaveOutcomeCounts {
  readonly total: number;
  readonly created: number;
  readonly sourceAttached: number;
  readonly alreadySaved: number;
}

function mostFrequentCategory(
  response: PlaceCandidateResolutionResponse | SourceEntryResolutionResponse,
): string | null {
  const counts = new Map<string, number>();
  for (const place of response.places) {
    for (const candidate of place.lookup.candidates) {
      if (candidate.categoryName !== null) {
        counts.set(candidate.categoryName, (counts.get(candidate.categoryName) ?? 0) + 1);
      }
    }
  }
  return [...counts.entries()].sort((left, right) => right[1] - left[1])[0]?.[0] ?? null;
}

function createBaseSourceSummary(
  response: PlaceCandidateResolutionResponse | SourceEntryResolutionResponse,
): PlaceResolutionSourceSummary {
  const previewImageUrl = response.document?.previewImageUrl ?? null;
  return {
    category: mostFrequentCategory(response),
    contentType: response.document?.resolvedContentType ?? null,
    placeCount: response.places.length,
    previewImageUrl: isPlaceResolutionSourcePreviewUrl(previewImageUrl) ? previewImageUrl : null,
    region: response.collectionContext?.regionText.value ?? null,
    sourceUrl: response.input.normalizedUrl,
  };
}

export function createPlaceResolutionSourceSummary(
  response: SourceEntryResolutionResponse,
): WebPlaceResolutionSourceSummaryV3;
export function createPlaceResolutionSourceSummary(
  response: PlaceCandidateResolutionResponse,
): PlaceResolutionSourceSummary;
export function createPlaceResolutionSourceSummary(
  response: PlaceCandidateResolutionResponse | SourceEntryResolutionResponse,
): PlaceResolutionSourceSummary | WebPlaceResolutionSourceSummaryV3 {
  const summary = createBaseSourceSummary(response);
  if ('sourcePresentation' in response) {
    return {
      ...summary,
      sourcePresentation: projectSourcePresentationV3(response),
      titleExcerpt: projectSourceTitleExcerpt(response),
    };
  }
  return summary;
}

export function createSourceHeroPresentation(
  summary: PlaceResolutionSourceSummary | WebPlaceResolutionSourceSummaryV3,
): SourceHeroPresentation {
  const sourcePresentation =
    'sourcePresentation' in summary ? summary.sourcePresentation : undefined;
  const sourceTags = sourcePresentation?.tags ?? [];
  const derivedTitle = `${summary.region === null ? '' : `${summary.region}\n`}${summary.category ?? '장소'} · 장소 ${summary.placeCount}곳`;

  return {
    badge:
      summary.contentType === 'POST'
        ? '인스타 게시물'
        : summary.contentType === 'REEL'
          ? '인스타 릴스'
          : '인스타그램',
    tags:
      sourceTags.length > 0
        ? sourceTags
        : [
            summary.category === null
              ? null
              : { text: summary.category, type: 'CATEGORY' as const },
            summary.region === null ? null : { text: summary.region, type: 'REGION' as const },
          ].filter((tag): tag is NonNullable<typeof tag> => tag !== null),
    title:
      sourcePresentation?.title ??
      ('titleExcerpt' in summary ? summary.titleExcerpt : null) ??
      derivedTitle,
  };
}
