import type { SavedPlaceCardDetailResponse } from "./types";

export const SAVED_PLACE_CARD_DETAIL_V2_SCHEMA_VERSION =
  "pinpop-saved-place-card-detail.v2";

export const SAVED_PLACE_CARD_SOURCE_CONTEXT_STATUSES = [
  "AVAILABLE",
  "NOT_STATED_FOR_PLACE",
  "AMBIGUOUS_ATTRIBUTION",
] as const;
export type SavedPlaceCardSourceContextStatus =
  (typeof SAVED_PLACE_CARD_SOURCE_CONTEXT_STATUSES)[number];

export const SAVED_PLACE_CARD_MENTIONED_ITEM_TYPES = [
  "MENU_ITEM",
  "PRODUCT",
  "SERVICE",
  "AMENITY",
  "OTHER",
] as const;
export type SavedPlaceCardMentionedItemType =
  (typeof SAVED_PLACE_CARD_MENTIONED_ITEM_TYPES)[number];

export interface SavedPlaceCardSourceContext {
  readonly sourceId: string;
  readonly sourceContextId: string;
  readonly status: SavedPlaceCardSourceContextStatus;
  readonly summary: string | null;
  readonly keywords: readonly string[];
  readonly mentionedItems: readonly Readonly<{
    type: SavedPlaceCardMentionedItemType;
    text: string;
  }>[];
  readonly businessHours: readonly Readonly<{
    text: string;
    provenance: "CAPTION_MENTION";
  }>[];
}

export const SAVED_PLACE_CARD_SHARED_CLAIM_TYPES = [
  "MENU_ITEM_QUALITY",
  "USE_CASE",
  "ATMOSPHERE",
  "AMENITY",
] as const;
export type SavedPlaceCardSharedClaimType =
  (typeof SAVED_PLACE_CARD_SHARED_CLAIM_TYPES)[number];

export interface SavedPlaceCardSharedPlaceClaim {
  readonly sourceId: string;
  readonly attributeType: SavedPlaceCardSharedClaimType;
  readonly text: string;
}

export const SAVED_PLACE_CARD_ENRICHMENT_STATUSES = [
  "PREPARING",
  "READY",
  "PARTIAL",
  "FAILED",
] as const;
export type SavedPlaceCardEnrichmentStatus =
  (typeof SAVED_PLACE_CARD_ENRICHMENT_STATUSES)[number];

export const SAVED_PLACE_CARD_ENRICHMENT_FACT_TYPES = [
  "SIGNATURE_FEATURE",
  "REPRESENTATIVE_MENU",
  "PARKING",
  "PRICE_RANGE",
] as const;
export type SavedPlaceCardEnrichmentFactType =
  (typeof SAVED_PLACE_CARD_ENRICHMENT_FACT_TYPES)[number];

interface SavedPlaceCardEnrichmentFactBase {
  readonly id: string;
  readonly citationIds: readonly string[];
}

export type SavedPlaceCardEnrichmentFact =
  | Readonly<SavedPlaceCardEnrichmentFactBase & {
    type: "SIGNATURE_FEATURE";
    value: Readonly<{
      label: string;
      predicate: "SELLS" | "OFFERS" | "HAS";
    }>;
  }>
  | Readonly<SavedPlaceCardEnrichmentFactBase & {
    type: "REPRESENTATIVE_MENU";
    value: Readonly<{ name: string }>;
  }>
  | Readonly<SavedPlaceCardEnrichmentFactBase & {
    type: "PARKING";
    value: Readonly<{ availability: "AVAILABLE" | "UNAVAILABLE" }>;
  }>
  | Readonly<SavedPlaceCardEnrichmentFactBase & {
    type: "PRICE_RANGE";
    value: Readonly<{
      currency: "KRW";
      minimumKrw: number | null;
      maximumKrw: number | null;
      basis: "ITEM" | "PERSON" | "UNKNOWN";
      subject: string | null;
    }>;
  }>;

export type SavedPlaceCardEnrichmentCitation = Readonly<{
  id: string;
  sourceKind: "GENERAL_WEB_PAGE" | "KAKAO_MAP_PLACE_PAGE";
  retrievalMethod: "TAVILY_SEARCH" | "TAVILY_EXTRACT" | "TAVILY_RESEARCH";
  sourceUrl: string;
  sourceTitle: string | null;
  publishedAt: string | null;
  observedAt: string;
}>;

export const SAVED_PLACE_CARD_SUMMARY_TOPICS = [
  "SIGNATURE",
  "MENU",
  "PARKING",
  "PRICE",
] as const;
export type SavedPlaceCardSummaryTopic =
  (typeof SAVED_PLACE_CARD_SUMMARY_TOPICS)[number];

export interface SavedPlaceCardEnrichmentSummaryItem {
  readonly topic: SavedPlaceCardSummaryTopic;
  readonly text: string;
  readonly factIds: readonly string[];
  readonly citationIds: readonly string[];
}

export const SAVED_PLACE_CARD_BUSINESS_DAYS = [
  "MON",
  "TUE",
  "WED",
  "THU",
  "FRI",
  "SAT",
  "SUN",
] as const;
export type SavedPlaceCardBusinessDay =
  (typeof SAVED_PLACE_CARD_BUSINESS_DAYS)[number];

export type SavedPlaceCardBusinessHoursInterval = Readonly<{
  start: string;
  end: string;
  endsNextDay: boolean;
}>;

export const SAVED_PLACE_CARD_BUSINESS_HOURS_DAY_STATUSES = [
  "OPEN",
  "CLOSED",
  "OPEN_24_HOURS",
  "NOT_STATED",
] as const;
export type SavedPlaceCardBusinessHoursDayStatus =
  (typeof SAVED_PLACE_CARD_BUSINESS_HOURS_DAY_STATUSES)[number];

export interface SavedPlaceCardBusinessHoursDayEntry {
  readonly day: SavedPlaceCardBusinessDay;
  readonly status: SavedPlaceCardBusinessHoursDayStatus;
  readonly openIntervals: readonly SavedPlaceCardBusinessHoursInterval[];
  readonly breakIntervals: readonly SavedPlaceCardBusinessHoursInterval[];
}

export const SAVED_PLACE_CARD_BUSINESS_HOURS_EXCEPTION_KINDS = [
  "PUBLIC_HOLIDAY",
  "LUNAR_NEW_YEAR",
  "CHUSEOK",
  "NTH_WEEKDAY",
] as const;
export type SavedPlaceCardBusinessHoursExceptionKind =
  (typeof SAVED_PLACE_CARD_BUSINESS_HOURS_EXCEPTION_KINDS)[number];

export interface SavedPlaceCardBusinessHoursException {
  readonly kind: SavedPlaceCardBusinessHoursExceptionKind;
  readonly label: string;
  readonly status: Exclude<SavedPlaceCardBusinessHoursDayStatus, "NOT_STATED">;
  readonly openIntervals: readonly SavedPlaceCardBusinessHoursInterval[];
  readonly breakIntervals: readonly SavedPlaceCardBusinessHoursInterval[];
}

export interface SavedPlaceCardBusinessHoursValue {
  readonly timeZone: "Asia/Seoul";
  readonly days: readonly SavedPlaceCardBusinessHoursDayEntry[];
  readonly exceptions: readonly SavedPlaceCardBusinessHoursException[];
}

export const SAVED_PLACE_CARD_BUSINESS_HOURS_ABSENCE_STATUSES = [
  "NOT_READY",
  "NOT_FOUND",
  "CONFLICTED",
  "FAILED",
] as const;
export type SavedPlaceCardBusinessHoursAbsenceStatus =
  (typeof SAVED_PLACE_CARD_BUSINESS_HOURS_ABSENCE_STATUSES)[number];

export type SavedPlaceCardEnrichmentBusinessHours =
  | Readonly<{ status: SavedPlaceCardBusinessHoursAbsenceStatus }>
  | Readonly<{
    status: "AVAILABLE";
    value: SavedPlaceCardBusinessHoursValue;
    provenance: "KAKAO_MAP_PLACE_PAGE" | "GENERAL_WEB_PAGE";
    observedAt: string;
    citationIds: readonly string[];
  }>;

export interface SavedPlaceCardEnrichment {
  readonly status: SavedPlaceCardEnrichmentStatus;
  readonly researchedAt: string | null;
  readonly facts: readonly SavedPlaceCardEnrichmentFact[];
  readonly citations: readonly SavedPlaceCardEnrichmentCitation[];
  readonly summaryItems: readonly SavedPlaceCardEnrichmentSummaryItem[];
  readonly keywords: readonly string[];
  readonly businessHours: SavedPlaceCardEnrichmentBusinessHours;
}

type SavedPlaceCardDetailV2Inherited = Omit<
  SavedPlaceCardDetailResponse,
  "schemaVersion"
>;

export type SavedPlaceCardDetailV2Response = Readonly<
  SavedPlaceCardDetailV2Inherited & {
    schemaVersion: typeof SAVED_PLACE_CARD_DETAIL_V2_SCHEMA_VERSION;
    sourceContexts: readonly SavedPlaceCardSourceContext[];
    sharedPlaceClaims: readonly SavedPlaceCardSharedPlaceClaim[];
    placeEnrichment: SavedPlaceCardEnrichment | null;
    /** Present only after the opt-in v4 wrapper has passed strict parsing. */
    mapFirstEnrichment?: import("./v4").MapFirstSavedEnrichment | null;
    /** Internal marker, not a wire field: a missing new description must not revive keyword prose. */
    mapFirstDescriptionProjection?: true;
  }
>;

export type SavedPlaceCardDetailV2RequestFailure =
  | Readonly<{ kind: "TRANSPORT"; retryable: true }>
  | Readonly<{ kind: "HTTP"; status: number; retryable: boolean }>
  | Readonly<{ kind: "INVALID_RESPONSE"; retryable: false }>;

export type SavedPlaceCardDetailV2Input =
  | Readonly<{
    kind: "DETAIL_RESPONSE";
    response: SavedPlaceCardDetailV2Response;
  }>
  | Readonly<{
    kind: "DETAIL_REQUEST_FAILURE";
    failure: SavedPlaceCardDetailV2RequestFailure;
  }>;
