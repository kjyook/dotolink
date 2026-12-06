import { parseCanonicalTikTokPostUrl } from '@pinpop/shared';
import {
  projectSavedPlaceCardDetailPresentation,
  type TikTokSavedPlaceDetail,
} from '@pinpop/shared/saved-place-card-detail-client';
import type {
  ClientSavedPlaceDetailResponse,
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailWebInformationPresentation,
} from '@pinpop/shared/saved-place-card-detail-client';

export interface WebDetailPresentation {
  readonly sourceInformationPlatform?: 'TikTok' | 'Instagram';
  readonly addressCopyValue: string | null;
  readonly categoryLabel: string | null;
  readonly citations: readonly { readonly url: string; readonly label: string }[];
  readonly summaryTopics: readonly ('SIGNATURE' | 'MENU' | 'PARKING' | 'PRICE')[];
  readonly atomicFallbackIsSignature: boolean;
}

export interface WebDetailCitation {
  readonly url: string;
  readonly label: string;
}

/** Collects the complete, ordered citation set before the inline summary is narrowed. */
export function collectWebDetailCitations(
  body: SavedPlaceCardDetailBodyPresentation,
  details?: WebDetailPresentation | null,
): WebDetailCitation[] {
  const citations = new Map<string, WebDetailCitation>();
  for (const unit of body.webInformation.units) {
    for (const citation of unit.citations) {
      if (!citations.has(citation.url)) {
        citations.set(citation.url, {
          url: citation.url,
          label:
            details?.citations.find((entry) => entry.url === citation.url)?.label ??
            new URL(citation.url).hostname,
        });
      }
    }
  }
  return [...citations.values()];
}

/**
 * Narrows only the inline summary. The original body remains authoritative for
 * data-level citation associations and field disclosure content. Ordinary
 * citation controls are intentionally not rendered by the detail screens.
 */
export function projectSignatureWebInformation(
  body: SavedPlaceCardDetailBodyPresentation,
  details: WebDetailPresentation | null | undefined,
): SavedPlaceCardDetailWebInformationPresentation {
  const web = body.webInformation;
  if (details === null || details === undefined) return web;
  if (web.kind === 'SUMMARY_ITEMS') {
    const units = web.units.filter((_, index) => details.summaryTopics[index] === 'SIGNATURE');
    if (units.length > 0) return Object.freeze({ ...web, units: Object.freeze(units) });
    return Object.freeze({
      ...web,
      kind: 'EMPTY',
      units: Object.freeze([]),
      title: null,
      body: null,
      activity: null,
    });
  }
  if (web.kind === 'ATOMIC_FALLBACK' && !details.atomicFallbackIsSignature) {
    return Object.freeze({
      ...web,
      kind: 'EMPTY',
      units: Object.freeze([]),
      title: null,
      body: null,
      activity: null,
    });
  }
  return web;
}

/** Web-only information needed by the Figma layout, from an already validated response. */
export function projectWebDetailPresentation(
  detail: ClientSavedPlaceDetailResponse,
): WebDetailPresentation {
  if (detail.schemaVersion === 'saved-place-detail.neutral.v2') {
    const { place } = detail.detail;
    return {
      addressCopyValue: place.roadAddress ?? place.lotAddress,
      categoryLabel: place.displayCategoryLabel,
      citations: [],
      summaryTopics: [],
      atomicFallbackIsSignature: false,
    };
  }
  if (
    detail.schemaVersion === 'pinpop-saved-place-card-detail.v3' &&
    detail.origin === 'USER_CONFIRMED'
  ) {
    return {
      addressCopyValue: detail.detail.place.address,
      categoryLabel: null,
      citations: [],
      summaryTopics: [],
      atomicFallbackIsSignature: false,
    };
  }
  const response =
    detail.schemaVersion === 'pinpop-saved-place-card-detail.v3' ? detail.detail : detail;
  const labels = [response.presentation.categoryLabel, response.presentation.region.label].filter(
    Boolean,
  );
  return {
    addressCopyValue: response.place.address.road ?? response.place.address.lot,
    categoryLabel: labels.length ? labels.join(' · ') : null,
    citations: (response.placeEnrichment?.citations ?? []).map((citation) => ({
      url: citation.sourceUrl,
      label: citation.sourceTitle ?? new URL(citation.sourceUrl).hostname,
    })),
    summaryTopics: response.placeEnrichment?.summaryItems.map((item) => item.topic) ?? [],
    atomicFallbackIsSignature:
      response.placeEnrichment?.summaryItems.length === 0 &&
      response.placeEnrichment.facts.some((fact) => fact.type === 'SIGNATURE_FEATURE'),
  };
}

// Shared owns the neutral layout; the negotiated source is projected only after strict decoding.
export function projectWebTikTokDetail(response: TikTokSavedPlaceDetail, reduceMotion: boolean) {
  const { detail, sourceInformation } = response;
  const source = detail.sources.items.find((item) => item.url !== null);
  const neutral = {
    ...response,
    schemaVersion: 'saved-place-detail.neutral.v2' as const,
    detail: {
      ...detail,
      sources: {
        ...detail.sources,
        items: detail.sources.items.filter((item) => item.platform !== 'TIKTOK'),
      },
    },
    sourceInformation: null,
  };
  const base = projectSavedPlaceCardDetailPresentation(neutral, { reduceMotion });
  const preview =
    source?.platform === 'TIKTOK' && 'previewUrl' in source ? source.previewUrl : null;
  const body: SavedPlaceCardDetailBodyPresentation = {
    ...base,
    representativeSourceAction: source?.url
      ? {
          id: 'OPEN_REPRESENTATIVE_SOURCE',
          target: 'REPRESENTATIVE_SOURCE',
          url: source.url,
          label: source.platform === 'TIKTOK' ? 'TikTok 원본 게시물 열기' : '게시글 보기',
        }
      : base.representativeSourceAction,
    sourceInformation: sourceInformation
      ? [
          {
            summary: sourceInformation.summary,
            keywordLine: sourceInformation.displayTexts.join(' · ') || null,
          },
        ]
      : [],
    hero: {
      ...base.hero,
      keywords: sourceInformation?.displayTexts.slice(0, 3) ?? [],
      media:
        preview === null
          ? base.hero.media
          : {
              kind: 'REMOTE',
              url: preview,
              accessibilityLabel: 'TikTok 게시글 썸네일',
              fallbackAccessibilityLabel: '대표 이미지 없음',
            },
    },
  };
  const presentation: WebDetailPresentation = sourceInformation
    ? {
        ...projectWebDetailPresentation(neutral),
        sourceInformationPlatform: parseCanonicalTikTokPostUrl(sourceInformation.sourceUrl)
          ? 'TikTok'
          : 'Instagram',
      }
    : projectWebDetailPresentation(neutral);
  return { body, presentation };
}
