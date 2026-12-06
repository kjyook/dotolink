import { utf8ByteLength } from "../extraction/code-points";
import { mapExact, mapBytes } from "../map-place-search/wire";
import { parseSavedPlaceSourceInformation } from "../saved-place-card/source-information";
import { SavedPlaceCardQueryContractViolation } from "./parse";
import { parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import { parseSavedPlaceCardDetailV3Response, type SavedPlaceCardDetailV3Response } from "./v3";
import { parseMapFirstSavedEnrichment } from "./v4";

const invalid = (): never => { throw new SavedPlaceCardQueryContractViolation("Invalid map-aware detail"); };
/** Wire v5 is explicit; the returned internal model preserves existing presentation and poll policies. */
export function parseSavedPlaceCardDetailV5Response(value: unknown, receivedByteLength?: number): SavedPlaceCardDetailV3Response {
  const root = mapExact(value, ["schemaVersion", "origin", "detail", "sourceInformation", "mapFirstEnrichment"]);
  if (root.schemaVersion !== "pinpop-saved-place-card-detail.v5" || utf8ByteLength(JSON.stringify(value)) > 2097152
    || receivedByteLength !== undefined && (!Number.isSafeInteger(receivedByteLength) || receivedByteLength < 0 || receivedByteLength > 2097152)) return invalid();
  const legacyRoot = { schemaVersion: "pinpop-saved-place-card-detail.v3", origin: root.origin, detail: root.detail, sourceInformation: root.sourceInformation };
  if (utf8ByteLength(JSON.stringify(legacyRoot)) > 1048576) return invalid();
  if (root.origin === "USER_CONFIRMED") {
    if (root.mapFirstEnrichment !== null) return invalid();
    return { ...parseSavedPlaceCardDetailV3Response(legacyRoot), mapFirstEnrichment: null };
  }
  if (root.origin !== "KAKAO_VERIFIED" || utf8ByteLength(JSON.stringify(root.detail)) > 262144) return invalid();
  const detail = parseSavedPlaceCardDetailV2Response(root.detail, true);
  const sourceInformation = parseSavedPlaceSourceInformation(root.sourceInformation);
  if (detail.sources.items.every(source => source.platform === "KAKAO_MAP") && sourceInformation !== null) return invalid();
  const mapFirstEnrichment = root.mapFirstEnrichment === null ? null : parseMapFirstSavedEnrichment(root.mapFirstEnrichment);
  if (mapFirstEnrichment !== null && detail.placeEnrichment?.status !== mapFirstEnrichment.status) return invalid();
  return { schemaVersion: "pinpop-saved-place-card-detail.v3", origin: "KAKAO_VERIFIED", detail, sourceInformation, mapFirstEnrichment };
}
export const decodeSavedPlaceCardDetailV5Response = (bytes: Uint8Array): SavedPlaceCardDetailV3Response =>
  parseSavedPlaceCardDetailV5Response(mapBytes(bytes, 2097152), bytes.length);
