import { utf8ByteLength } from "../extraction/code-points";
import { SavedPlaceCardQueryContractViolation } from "./parse";
import { citationUrl, parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import { inheritedSavedPlaceDetail, parseSavedPlaceCardDetailV3Response, type AnySavedPlaceCardDetailResponse } from "./v3";

export const SAVED_PLACE_CARD_MAP_FIRST_HEADER = "X-PinPop-Enrichment-Projection";
export const SAVED_PLACE_CARD_MAP_FIRST_SELECTOR = "map-first-v1";
export const SAVED_PLACE_CARD_DETAIL_V4_SCHEMA_VERSION = "pinpop-saved-place-card-detail.v4";
const FIELDS = ["MENU", "PRICE", "PARKING", "BUSINESS_HOURS"] as const;
export type MapFirstField = typeof FIELDS[number];
export interface MapFirstNaturalDescription {
  readonly text: string;
  readonly citationIds: readonly string[];
}
export interface MapFirstSavedEnrichment {
  /** Present only in the new projection. Undefined preserves the strict legacy representation. */
  readonly description?: MapFirstNaturalDescription | null;
  readonly status: "READY" | "PARTIAL" | "FAILED";
  readonly researchedAt: string;
  readonly facts: readonly Readonly<{ id: string; field: MapFirstField; value: string; citationIds: readonly string[] }>[];
  readonly citations: readonly Readonly<{ id: string; sourceKind: "GENERAL_WEB_PAGE" | "KAKAO_MAP_PLACE_PAGE";
    retrievalMethod: "TAVILY_SEARCH" | "TAVILY_EXTRACT"; sourceUrl: string; sourceTitle: string | null;
    publishedAt: string | null; observedAt: string }>[];
  readonly keywords: readonly Readonly<{ text: string; citationIds: readonly string[] }>[];
  readonly conflicts: readonly Readonly<{ field: MapFirstField; alternatives: readonly Readonly<{ value: string; citationIds: readonly string[] }>[];
    selectedValue: string | null; selectionReason: "OFFICIAL" | "LATEST" | "SCORE" | "RETURN_ORDER" | "SINGLETON" | "UNRESOLVED" }>[];
  readonly warnings: readonly Readonly<{ code: "CONFLICT" | "SINGLETON_CONFLICT" | "REJECTED_ITEM" | "STAGE_FAILURE" | "SUPPLEMENTED" | "SKIPPED";
    field: MapFirstField | null }>[];
}
export interface SavedPlaceCardDetailV4Response {
  readonly schemaVersion: typeof SAVED_PLACE_CARD_DETAIL_V4_SCHEMA_VERSION;
  readonly detail: AnySavedPlaceCardDetailResponse;
  readonly mapFirstEnrichment: MapFirstSavedEnrichment | null;
}
const invalid = (): never => { throw new SavedPlaceCardQueryContractViolation("Invalid map-first saved place detail"); };
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalid();
  return row;
}
function array(value: unknown, cap: number): unknown[] { return Array.isArray(value) && value.length <= cap ? value : invalid(); }
function oneOf<T extends string>(value: unknown, allowed: readonly T[]): T {
  return typeof value === "string" && allowed.includes(value as T) ? value as T : invalid();
}
function uuid(value: unknown): string {
  return typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u.test(value) ? value : invalid();
}
function display(value: unknown, cap: number): string {
  if (typeof value !== "string" || value.trim().length === 0 || value.includes("\0") || value.normalize("NFC") !== value || utf8ByteLength(value) > cap) return invalid();
  // Reject unpaired surrogates rather than silently replacing provider-derived display text.
  for (let i = 0; i < value.length; i++) {
    const c = value.charCodeAt(i);
    if (c >= 0xd800 && c <= 0xdbff) { const next = value.charCodeAt(++i); if (!(next >= 0xdc00 && next <= 0xdfff)) return invalid(); }
    else if (c >= 0xdc00 && c <= 0xdfff) return invalid();
  }
  return value;
}
function second(value: unknown): string {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/u.test(value)) return invalid();
  const date = new Date(value);
  return Number.isFinite(date.valueOf()) && date.valueOf() >= 0 && date.toISOString() === value.replace("Z", ".000Z") ? value : invalid();
}
function links(value: unknown): readonly string[] {
  const ids = array(value, 3).map(uuid);
  return ids.length > 0 && new Set(ids).size === ids.length ? ids : invalid();
}
export function parseMapFirstSavedEnrichment(value: unknown): MapFirstSavedEnrichment {
  const row = exact(value, ["status", "researchedAt", "facts", "citations", "keywords", "conflicts", "warnings"]);
  const status = oneOf(row.status, ["READY", "PARTIAL", "FAILED"]);
  const researchedAt = second(row.researchedAt);
  const facts = array(row.facts, 48).map(item => {
    const f = exact(item, ["id", "field", "value", "citationIds"]);
    return { id: uuid(f.id), field: oneOf(f.field, FIELDS), value: display(f.value, 4096), citationIds: links(f.citationIds) };
  });
  const citations = array(row.citations, 5).map(item => {
    const c = exact(item, ["id", "sourceKind", "retrievalMethod", "sourceUrl", "sourceTitle", "publishedAt", "observedAt"]);
    const sourceKind = oneOf(c.sourceKind, ["GENERAL_WEB_PAGE", "KAKAO_MAP_PLACE_PAGE"]);
    const retrievalMethod = oneOf(c.retrievalMethod, ["TAVILY_SEARCH", "TAVILY_EXTRACT"]);
    const observedAt = second(c.observedAt), publishedAt = c.publishedAt === null ? null : second(c.publishedAt);
    const sourceTitle = c.sourceTitle === null ? null : display(c.sourceTitle, 256);
    const url = citationUrl(c.sourceUrl, "mapFirstEnrichment.citation.sourceUrl");
    if (observedAt !== researchedAt || (publishedAt !== null && publishedAt > observedAt)
      || (sourceKind === "KAKAO_MAP_PLACE_PAGE" && (retrievalMethod !== "TAVILY_EXTRACT" || sourceTitle !== null || publishedAt !== null || !/^https:\/\/place\.map\.kakao\.com\/[1-9][0-9]*$/u.test(url)))) return invalid();
    return { id: uuid(c.id), sourceKind, retrievalMethod, sourceUrl: url, sourceTitle, publishedAt, observedAt };
  });
  const keywords = array(row.keywords, 16).map(item => {
    const k = exact(item, ["text", "citationIds"]);
    return { text: display(k.text, 64), citationIds: links(k.citationIds) };
  });
  const conflicts = array(row.conflicts, 32).map(item => {
    const c = exact(item, ["field", "alternatives", "selectedValue", "selectionReason"]);
    const alternatives = array(c.alternatives, 48).map(item => { const a = exact(item, ["value", "citationIds"]);
      return { value: display(a.value, 4096), citationIds: links(a.citationIds) }; });
    const selectedValue = c.selectedValue === null ? null : display(c.selectedValue, 4096);
    const selectionReason = oneOf(c.selectionReason, ["OFFICIAL", "LATEST", "SCORE", "RETURN_ORDER", "SINGLETON", "UNRESOLVED"]);
    if (alternatives.length === 0 || (selectedValue === null) !== (selectionReason === "UNRESOLVED")) return invalid();
    return { field: oneOf(c.field, FIELDS), alternatives, selectedValue, selectionReason };
  });
  const warnings = array(row.warnings, 512).map(item => { const w = exact(item, ["code", "field"]);
    return { code: oneOf(w.code, ["CONFLICT", "SINGLETON_CONFLICT", "REJECTED_ITEM", "STAGE_FAILURE", "SUPPLEMENTED", "SKIPPED"]),
      field: w.field === null ? null : oneOf(w.field, FIELDS) }; });
  const sourceIds = new Set(citations.map(c => c.id)), usedIds = new Set<string>();
  if (sourceIds.size !== citations.length || new Set(facts.map(f => f.id)).size !== facts.length || facts.length + keywords.length > 48
    || facts.filter(f => f.field === "MENU").length > 3) return invalid();
  for (const item of [...facts, ...keywords, ...conflicts.flatMap(c => c.alternatives)]) {
    for (const id of item.citationIds) { if (!sourceIds.has(id)) return invalid(); usedIds.add(id); }
  }
  if (usedIds.size !== sourceIds.size || conflicts.some(c => c.selectedValue !== null && !facts.some(f => f.field === c.field && f.value === c.selectedValue))) return invalid();
  if (status === "READY" && (keywords.length === 0 || FIELDS.some(field => !facts.some(f => f.field === field)))) return invalid();
  return { status, researchedAt, facts, citations, keywords, conflicts, warnings };
}

/** Parse the one response received. Legacy fallback is accepted only at the expected path/schema. */
export function parseSavedPlaceCardDetailProjection(value: unknown, expectedVersion: 2 | 3, receivedByteLength?: number): AnySavedPlaceCardDetailResponse {
  const legacyCap = expectedVersion === 2 ? 262144 : 1048576;
  const parseLegacy = (detail: unknown) => {
    if (utf8ByteLength(JSON.stringify(detail)) > legacyCap) return invalid();
    return expectedVersion === 2 ? parseSavedPlaceCardDetailV2Response(detail) : parseSavedPlaceCardDetailV3Response(detail);
  };
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const v4 = (value as Record<string, unknown>).schemaVersion === SAVED_PLACE_CARD_DETAIL_V4_SCHEMA_VERSION;
  const cap = v4 ? 2097152 : legacyCap;
  if (receivedByteLength !== undefined && (!Number.isSafeInteger(receivedByteLength) || receivedByteLength < 0 || receivedByteLength > cap)) return invalid();
  if (!v4) return parseLegacy(value);
  const wrapper = exact(value, ["schemaVersion", "detail", "mapFirstEnrichment"]);
  if (utf8ByteLength(JSON.stringify(value)) > 2097152) return invalid();
  const detail = parseLegacy(wrapper.detail);
  const mapFirstEnrichment = wrapper.mapFirstEnrichment === null ? null : parseMapFirstSavedEnrichment(wrapper.mapFirstEnrichment);
  if (mapFirstEnrichment !== null) {
    const inherited = inheritedSavedPlaceDetail(detail);
    if (inherited === null || inherited.placeEnrichment?.status !== mapFirstEnrichment.status) return invalid();
  }
  // Internal normalized response retains existing identity/auth/poll policies, not a new wire schema.
  return { ...detail, mapFirstEnrichment };
}
