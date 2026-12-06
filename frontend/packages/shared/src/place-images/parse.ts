import { decodePlaceImagesJson } from "./json";
import { PLACE_IMAGES_MAX_CARDS, PLACE_IMAGES_SCHEMA, type PlaceImage, type PlaceImagesProblem,
  type PlaceImagesProblemCode, type PlaceImagesResponse, type PlaceImagesStatus } from "./types";
import { fail, integer, list, record, text, uuid } from "./validation";

/** The caller supplies the trusted deployment origin; no response field may choose it. */
export const validatePlaceImagesOrigin = (input: string): string => {
  const match = /^https:\/\/([a-z0-9.-]+)(?::([1-9][0-9]{0,4}))?$/.exec(input);
  const host = match?.[1], port = match?.[2];
  if (!host || host.length > 253 || !/[a-z]/.test(host)
    || host.split(".").some(label => !/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label))
    || port !== undefined && (Number(port) === 443 || Number(port) > 65535)) return fail("Invalid image origin");
  return input;
};
export const validatePlaceImagesCardIds = (input: unknown): readonly string[] => {
  const ids = list(input, 1, PLACE_IMAGES_MAX_CARDS).map(uuid);
  if (new Set(ids).size !== ids.length) return fail("Duplicate card identity");
  return ids;
};
export const createPlaceImagesRequest = (cardIds: readonly string[]): string =>
  JSON.stringify({ cardIds: validatePlaceImagesCardIds(cardIds) });

const image = (input: unknown, index: number, origin: string): PlaceImage => {
  const value = record(input, ["id", "url", "width", "height", "order", "label"]);
  const id = uuid(value.id);
  const url = text(value.url), order = integer(value.order, 1, 3), label = text(value.label);
  if (url !== `${origin}/place-images/v1/${id}.webp` || order !== index + 1 || label !== `장소 사진 ${order}`)
    return fail("Invalid image projection");
  return { id, url, width: integer(value.width, 1, 1280), height: integer(value.height, 1, 1280), order, label };
};
export const parsePlaceImagesResponse = (
  input: Uint8Array | string, expectedCardIds: readonly string[], publicOrigin: string,
): PlaceImagesResponse => {
  const ids = validatePlaceImagesCardIds(expectedCardIds), origin = validatePlaceImagesOrigin(publicOrigin);
  const body = record(decodePlaceImagesJson(input, "response"), ["schemaVersion", "items"]);
  if (body.schemaVersion !== PLACE_IMAGES_SCHEMA) return fail("Unknown image schema");
  const items = list(body.items, ids.length, ids.length).map((raw, index) => {
    const item = record(raw, ["cardId", "status", "images"]);
    const cardId = uuid(item.cardId), status = text(item.status) as PlaceImagesStatus;
    if (cardId !== ids[index] || !["NOT_COLLECTED", "READY", "EMPTY", "FAILED", "SKIPPED", "PENDING"].includes(status))
      return fail("Image response does not cover the requested cards");
    const images = list(item.images, 0, 3).map((entry, position) => image(entry, position, origin));
    if (new Set(images.map(entry => entry.id)).size !== images.length
      || status === "READY" && !images.length || status === "NOT_COLLECTED" && images.length)
      return fail("Inconsistent image state");
    return { cardId, status, images };
  });
  return { schemaVersion: PLACE_IMAGES_SCHEMA, items };
};
const problemStatuses: Record<PlaceImagesProblemCode, number> = {
  PLACE_IMAGES_QUERY_INVALID: 400, PLACE_IMAGES_REQUEST_TOO_LARGE: 413,
  PLACE_IMAGES_UNSUPPORTED_MEDIA_TYPE: 415, PLACE_IMAGES_NOT_FOUND: 404, PLACE_IMAGES_UNAVAILABLE: 503,
};
export const parsePlaceImagesProblem = (input: Uint8Array | string, expectedStatus: number): PlaceImagesProblem => {
  const body = record(decodePlaceImagesJson(input, "problem"), ["type", "title", "status", "code", "retryable"]);
  const code = text(body.code) as PlaceImagesProblemCode;
  if (!Object.hasOwn(problemStatuses, code) || body.status !== problemStatuses[code] || body.status !== expectedStatus
    || body.type !== "https://pinpop.example/problems/place-images" || body.title !== "Place image query failed"
    || body.retryable !== (body.status === 503)) return fail("Invalid image problem");
  return { type: body.type, title: body.title, status: body.status, code, retryable: body.retryable };
};
