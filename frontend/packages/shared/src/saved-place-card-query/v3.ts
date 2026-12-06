import { utf8ByteLength } from "../extraction/code-points";
import { parseCanonicalInstagramUrl } from "../extraction/url";
import { validatePrivatePlaceText, isConfirmedCoordinate } from "../place-resolution/user-confirmed";
import { parseSavedPlaceSourceInformation, type SavedPlaceSourceInformation } from "../saved-place-card/source-information";
import { parseSavedPlaceCardIdentity, SavedPlaceCardQueryContractViolation } from "./parse";
import { parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import type { SavedPlaceCardDetailResponse } from "./types";
import type { SavedPlaceCardDetailV2Response, SavedPlaceCardDetailV2RequestFailure } from "./v2-types";

export type PersonalSavedPlaceDetail = Readonly<{
  card: SavedPlaceCardDetailResponse["card"];
  source: Readonly<{ url: string; platform: "INSTAGRAM" }>;
  place: Readonly<{ kind: "USER_CONFIRMED"; name: string; address: string; longitude: string; latitude: string; confirmedAt: string }>;
  privateNote: string | null;
}>;
export type SavedPlaceCardDetailV3Response = Readonly<{
  schemaVersion: "pinpop-saved-place-card-detail.v3";
  mapFirstEnrichment?: import("./v4").MapFirstSavedEnrichment | null;
  mapFirstDescriptionProjection?: true;
} & ({ origin: "KAKAO_VERIFIED"; detail: SavedPlaceCardDetailV2Response; sourceInformation: SavedPlaceSourceInformation | null }
  | { origin: "USER_CONFIRMED"; detail: PersonalSavedPlaceDetail; sourceInformation: null })>;
export type AnySavedPlaceCardDetailResponse = SavedPlaceCardDetailV2Response | SavedPlaceCardDetailV3Response;
const invalid = (): never => { throw new SavedPlaceCardQueryContractViolation("Invalid saved place detail v3"); };
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalid();
  return row;
}
function privateText(value: unknown, cap = 1024, multiline = false): string {
  const clean = validatePrivatePlaceText(value, cap, multiline);
  return clean !== null && clean === value ? clean : invalid();
}
export function parseSavedPlaceCardDetailV3Response(value: unknown): SavedPlaceCardDetailV3Response {
  const root = exact(value, ["schemaVersion", "origin", "detail", "sourceInformation"]);
  if (root.schemaVersion !== "pinpop-saved-place-card-detail.v3" || utf8ByteLength(JSON.stringify(value)) > 1048576) return invalid();
  if (root.origin === "KAKAO_VERIFIED") return { schemaVersion: root.schemaVersion, origin: root.origin,
    detail: parseSavedPlaceCardDetailV2Response(root.detail), sourceInformation: parseSavedPlaceSourceInformation(root.sourceInformation) };
  if (root.origin !== "USER_CONFIRMED" || root.sourceInformation !== null) return invalid();
  const detail = exact(root.detail, ["card", "source", "place", "privateNote"]);
  const card = parseSavedPlaceCardIdentity(detail.card);
  const source = exact(detail.source, ["url", "platform"]);
  if (source.platform !== "INSTAGRAM" || typeof source.url !== "string" || utf8ByteLength(source.url) > 2048 || parseCanonicalInstagramUrl(source.url) === null) return invalid();
  const place = exact(detail.place, ["kind", "name", "address", "longitude", "latitude", "confirmedAt"]);
  if (place.kind !== "USER_CONFIRMED" || place.confirmedAt !== card.savedAt || !isConfirmedCoordinate(place.longitude,180) || !isConfirmedCoordinate(place.latitude,90)) return invalid();
  return { schemaVersion: root.schemaVersion, origin: root.origin, sourceInformation: null, detail: {
    card, source: { url: source.url, platform: source.platform }, place: { kind: place.kind,
      name: privateText(place.name), address: privateText(place.address), longitude: place.longitude, latitude: place.latitude, confirmedAt: card.savedAt },
    privateNote: detail.privateNote === null ? null : privateText(detail.privateNote,4096,true),
  } };
}
export function inheritedSavedPlaceDetail(response: AnySavedPlaceCardDetailResponse): SavedPlaceCardDetailV2Response | null {
  return response.schemaVersion === "pinpop-saved-place-card-detail.v3" ? response.origin === "KAKAO_VERIFIED"
    ? { ...response.detail, ...(response.mapFirstEnrichment !== undefined ? { mapFirstEnrichment: response.mapFirstEnrichment } : {}),
      ...(response.mapFirstDescriptionProjection ? { mapFirstDescriptionProjection: true as const } : {}) }
    : null : response;
}
export function savedPlaceDetailIdentity(response: AnySavedPlaceCardDetailResponse): SavedPlaceCardDetailResponse["card"] {
  return response.schemaVersion === "pinpop-saved-place-card-detail.v3" ? response.detail.card : response.card;
}

export type AnySavedPlaceCardDetailInput = Readonly<{ kind: "DETAIL_RESPONSE"; response: AnySavedPlaceCardDetailResponse }> | Readonly<{ kind: "DETAIL_REQUEST_FAILURE"; failure: SavedPlaceCardDetailV2RequestFailure }>;
