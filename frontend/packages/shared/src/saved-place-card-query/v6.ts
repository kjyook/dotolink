import { utf8ByteLength } from "../extraction/code-points";
import { SavedPlaceCardQueryContractViolation } from "./parse";
import { parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import { inheritedSavedPlaceDetail, parseSavedPlaceCardDetailV3Response, type AnySavedPlaceCardDetailResponse } from "./v3";
import { parseMapFirstSavedEnrichment, parseSavedPlaceCardDetailProjection, type MapFirstNaturalDescription, type MapFirstSavedEnrichment } from "./v4";
import { parseSavedPlaceCardDetailV5Response } from "./v5";

export const SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR = "map-first-v2";
export const SAVED_PLACE_CARD_DETAIL_V6_SCHEMA_VERSION = "pinpop-saved-place-card-detail.v6";
const invalid = (): never => { throw new SavedPlaceCardQueryContractViolation("Invalid natural-description detail projection"); };
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalid();
  return row;
}
function optionalDescription(value: unknown, base: MapFirstSavedEnrichment): MapFirstNaturalDescription | null {
  try {
    if (value === null || value === undefined) return null;
    const row = exact(value, ["text", "citationIds"]);
    const text = row.text;
    if (typeof text !== "string" || text.trim().length === 0 || text.includes("\0") || text.normalize("NFC") !== text
      || [...text].length > 200 || utf8ByteLength(text) > 600) return null;
    for (let index = 0; index < text.length; index++) {
      const c = text.charCodeAt(index);
      if (c >= 0xd800 && c <= 0xdbff) { const next = text.charCodeAt(++index); if (!(next >= 0xdc00 && next <= 0xdfff)) return null; }
      else if (c >= 0xdc00 && c <= 0xdfff) return null;
    }
    if (!Array.isArray(row.citationIds) || row.citationIds.length === 0 || row.citationIds.length > 5) return null;
    const sources = new Set(base.citations.map(c => c.id));
    const citationIds: string[] = [];
    for (const id of row.citationIds) {
      if (typeof id !== "string" || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u.test(id)
        || !sources.has(id) || citationIds.includes(id)) return null;
      citationIds.push(id);
    }
    return { text, citationIds };
  } catch { return null; } // Only the optional extension is isolated, never the base graph.
}

/** One received response only. A server's unknown-selector 400 is not retried here. */
export function parseSavedPlaceCardDetailDescriptionProjection(value: unknown, expectedVersion: 2 | 3 | 5,
  receivedByteLength?: number): AnySavedPlaceCardDetailResponse {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  if ((value as Record<string, unknown>).schemaVersion !== SAVED_PLACE_CARD_DETAIL_V6_SCHEMA_VERSION)
    return expectedVersion === 5 ? parseSavedPlaceCardDetailV5Response(value, receivedByteLength)
      : parseSavedPlaceCardDetailProjection(value, expectedVersion, receivedByteLength);
  if (utf8ByteLength(JSON.stringify(value)) > 2097152 || receivedByteLength !== undefined
    && (!Number.isSafeInteger(receivedByteLength) || receivedByteLength < 0 || receivedByteLength > 2097152)) return invalid();
  const root = exact(value, ["schemaVersion", "detail", "mapFirstEnrichment"]);
  if (utf8ByteLength(JSON.stringify(root.detail)) > (expectedVersion === 2 ? 262144 : 1048576)) return invalid();
  const detail = expectedVersion === 5 ? parseSavedPlaceCardDetailV5Response(root.detail)
    : expectedVersion === 2 ? parseSavedPlaceCardDetailV2Response(root.detail) : parseSavedPlaceCardDetailV3Response(root.detail);
  let base: MapFirstSavedEnrichment | null = null;
  let rawDescription: unknown;
  if (root.mapFirstEnrichment !== null) {
    if (typeof root.mapFirstEnrichment !== "object" || Array.isArray(root.mapFirstEnrichment)) return invalid();
    const { description, ...fields } = root.mapFirstEnrichment as Record<string, unknown>;
    rawDescription = description;
    base = parseMapFirstSavedEnrichment(fields);
    const inherited = inheritedSavedPlaceDetail(detail);
    if (inherited === null || inherited.placeEnrichment?.status !== base.status) return invalid();
  }
  // Validate the duplicated v5 base before isolating a malformed optional description.
  if (expectedVersion === 5 && JSON.stringify(detail.mapFirstEnrichment ?? null) !== JSON.stringify(base)) return invalid();
  const mapFirstEnrichment = base === null ? null : { ...base, description: optionalDescription(rawDescription, base) };
  return { ...detail, mapFirstEnrichment, mapFirstDescriptionProjection: true };
}
