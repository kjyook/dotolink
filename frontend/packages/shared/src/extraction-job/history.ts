import { isTikTokPreviewUrl } from "../extraction/tiktok-url";
import {
  invalidMapPlace,
  mapCap,
  mapExact,
  mapText,
  mapTimestamp,
  mapUuid,
} from "../map-place-search/wire";
import { isPlaceResolutionSourcePreviewUrl } from "../place-resolution/source-preview";
import { decodeExtractionJson } from "./strict-json";

export const EXTRACTION_HISTORY_MAX_BYTES = 128 * 1024;
const PAGE_SIZE = 20;
const STATES = ["QUEUED", "PROCESSING", "READY", "NO_CANDIDATE", "FAILED"] as const;

export type ExtractionHistoryPlatform = "INSTAGRAM" | "TIKTOK";
export type ExtractionHistoryKind = "recent" | "saved";
export type RecentExtractionHistoryState = (typeof STATES)[number];

interface PostPresentation {
  readonly title: string | null;
  readonly thumbnailUrl: string | null;
}

export interface RecentExtractionHistoryItem extends PostPresentation {
  readonly jobId: string;
  readonly sourceId: string | null;
  readonly platform: ExtractionHistoryPlatform | null;
  readonly acceptedAt: string;
  readonly state: RecentExtractionHistoryState;
  readonly candidateCount: number | null;
}

export interface SavedExtractionHistoryItem extends PostPresentation {
  readonly sourceId: string;
  readonly platform: ExtractionHistoryPlatform;
  readonly lastLinkedAt: string;
  readonly savedPlaceCount: number;
}

interface Page<Kind, Item> {
  readonly schemaVersion: "extraction-history-page.v1";
  readonly kind: Kind;
  readonly items: readonly Item[];
  readonly nextCursor: string | null;
}

export type ExtractionHistoryPage =
  | Page<"recent", RecentExtractionHistoryItem>
  | Page<"saved", SavedExtractionHistoryItem>;

export interface SavedExtractionHistoryPlace {
  readonly cardId: string;
  readonly displayName: string;
  readonly address: string | null;
}

export interface SavedExtractionHistorySource extends PostPresentation {
  readonly schemaVersion: "extraction-history-source.v1";
  readonly sourceId: string;
  readonly platform: ExtractionHistoryPlatform;
  readonly savedPlaceCount: number;
  readonly places: readonly SavedExtractionHistoryPlace[];
  readonly nextCursor: string | null;
}

function platform(value: unknown): ExtractionHistoryPlatform {
  if (value === "INSTAGRAM" || value === "TIKTOK") return value;
  return invalidMapPlace();
}

function optionalText(value: unknown, bytes: number): string | null {
  return value === null ? null : mapText(value, bytes);
}

function presentation(row: Record<string, unknown>, source: ExtractionHistoryPlatform | null): PostPresentation {
  const title = optionalText(row.title, 256);
  const thumbnailUrl = optionalText(row.thumbnailUrl, 4096);
  if (thumbnailUrl !== null) {
    const valid = source === "TIKTOK"
      ? isTikTokPreviewUrl(thumbnailUrl)
      : source === "INSTAGRAM" && isPlaceResolutionSourcePreviewUrl(thumbnailUrl);
    if (!valid) return invalidMapPlace();
  }
  return { title, thumbnailUrl };
}

function positiveInteger(value: unknown, maximum = Number.MAX_SAFE_INTEGER): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 1 || value > maximum) {
    return invalidMapPlace();
  }
  return value;
}

function nextCursor(value: unknown, count: number): string | null {
  if (value === null) return value;
  if (count !== PAGE_SIZE || typeof value !== "string"
    || !/^[a-z0-9][a-z0-9_-]{0,31}\.[A-Za-z0-9_-]{1,128}\.[A-Za-z0-9_-]{43}$/u.test(value)) {
    return invalidMapPlace();
  }
  return value;
}

function items<T>(value: unknown, parse: (item: unknown) => T, id: (item: T) => string): T[] {
  if (!Array.isArray(value) || value.length > PAGE_SIZE) return invalidMapPlace();
  const parsed = Array.from(value, parse);
  if (new Set(parsed.map(id)).size !== parsed.length) return invalidMapPlace();
  return parsed;
}

function timestampKey(value: string): string {
  return value.slice(0, 19) + value.slice(19, -1).replace(".", "").padEnd(9, "0");
}

function ordered<T>(rows: T[], time: (row: T) => string, id: (row: T) => string): T[] {
  let previous: string | undefined;
  for (const row of rows) {
    const key = timestampKey(time(row)) + id(row);
    if (previous !== undefined && key >= previous) return invalidMapPlace();
    previous = key;
  }
  return rows;
}

function recentItem(value: unknown): RecentExtractionHistoryItem {
  const row = mapExact(value, ["jobId", "sourceId", "platform", "title", "thumbnailUrl",
    "acceptedAt", "state", "candidateCount"]);
  const sourceId = row.sourceId === null ? null : mapUuid(row.sourceId);
  const source = row.platform === null ? null : platform(row.platform);
  const state = STATES.find(candidate => candidate === row.state);
  if (state === undefined || source === null && sourceId !== null
    || state !== "READY" && row.candidateCount !== null) return invalidMapPlace();
  const details = presentation(row, source);
  if ((state === "QUEUED" || state === "PROCESSING")
    && (sourceId !== null || details.title !== null || details.thumbnailUrl !== null)) return invalidMapPlace();
  return {
    jobId: mapUuid(row.jobId), sourceId, platform: source, ...details,
    acceptedAt: mapTimestamp(row.acceptedAt), state,
    candidateCount: row.candidateCount === null ? null : positiveInteger(row.candidateCount, 50),
  };
}

function savedItem(value: unknown): SavedExtractionHistoryItem {
  const row = mapExact(value, ["sourceId", "platform", "title", "thumbnailUrl", "lastLinkedAt", "savedPlaceCount"]);
  const source = platform(row.platform);
  return {
    sourceId: mapUuid(row.sourceId), platform: source, ...presentation(row, source),
    lastLinkedAt: mapTimestamp(row.lastLinkedAt), savedPlaceCount: positiveInteger(row.savedPlaceCount),
  };
}

export function parseExtractionHistoryPage(value: unknown): ExtractionHistoryPage {
  const row = mapExact(value, ["schemaVersion", "kind", "items", "nextCursor"]);
  mapCap(value, EXTRACTION_HISTORY_MAX_BYTES);
  const schemaVersion = row.schemaVersion;
  if (schemaVersion !== "extraction-history-page.v1") return invalidMapPlace();
  switch (row.kind) {
    case "recent": {
      const page = ordered(items(row.items, recentItem, item => item.jobId), item => item.acceptedAt, item => item.jobId);
      return { schemaVersion, kind: "recent", items: page, nextCursor: nextCursor(row.nextCursor, page.length) };
    }
    case "saved": {
      const page = ordered(items(row.items, savedItem, item => item.sourceId), item => item.lastLinkedAt, item => item.sourceId);
      return { schemaVersion, kind: "saved", items: page, nextCursor: nextCursor(row.nextCursor, page.length) };
    }
    default: return invalidMapPlace();
  }
}

function place(value: unknown): SavedExtractionHistoryPlace {
  const row = mapExact(value, ["cardId", "displayName", "address"]);
  return { cardId: mapUuid(row.cardId), displayName: mapText(row.displayName, 1024), address: optionalText(row.address, 1024) };
}

export function parseSavedExtractionHistorySource(value: unknown): SavedExtractionHistorySource {
  const row = mapExact(value, ["schemaVersion", "sourceId", "platform", "title", "thumbnailUrl",
    "savedPlaceCount", "places", "nextCursor"]);
  mapCap(value, EXTRACTION_HISTORY_MAX_BYTES);
  const schemaVersion = row.schemaVersion;
  if (schemaVersion !== "extraction-history-source.v1") return invalidMapPlace();
  const source = platform(row.platform);
  const places = items(row.places, place, item => item.cardId);
  const count = positiveInteger(row.savedPlaceCount);
  const cursor = nextCursor(row.nextCursor, places.length);
  if (count < places.length || cursor !== null && count <= places.length) return invalidMapPlace();
  return { schemaVersion, sourceId: mapUuid(row.sourceId), platform: source, ...presentation(row, source),
    savedPlaceCount: count, places, nextCursor: cursor };
}

export function decodeExtractionHistoryPage(bytes: Uint8Array): ExtractionHistoryPage {
  return parseExtractionHistoryPage(decodeExtractionJson(bytes, EXTRACTION_HISTORY_MAX_BYTES));
}

export function decodeSavedExtractionHistorySource(bytes: Uint8Array): SavedExtractionHistorySource {
  return parseSavedExtractionHistorySource(decodeExtractionJson(bytes, EXTRACTION_HISTORY_MAX_BYTES));
}
