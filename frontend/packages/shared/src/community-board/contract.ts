/** Strict readers for `/api/v1/community` and `/api/v1/ops/community`. Unknown fields, enums and out-of-range values fail closed. */
export class CommunityContractViolation extends Error {}

export const COMMUNITY_SCHEMA_VERSION = "community-board.v1";

/** R26 client caps (bytes) and R4/R17 product limits mirrored from the Backend contract. */
export const COMMUNITY_LIMITS = Object.freeze({
  requestBytes: 8 * 1024,
  listResponseBytes: 64 * 1024,
  detailResponseBytes: 32 * 1024,
  attachableResponseBytes: 32 * 1024,
  imageResponseBytes: 1024 * 1024,
  otherResponseBytes: 8 * 1024,
  postBodyCodePoints: 1000,
  postLineBreaks: 30,
  commentBodyCodePoints: 300,
  commentLineBreaks: 10,
  previewCodePoints: 200,
  placesPerPost: 5,
  feedPage: 20,
  commentPage: 30,
  attachablePage: 20,
  blockPage: 30,
  blockLimit: 500,
  bestSize: 3,
  operatorPage: 30,
} as const);

export const COMMUNITY_TOPICS = Object.freeze(["FOOD", "CAFE", "PLAY", "FREE"] as const);
export const COMMUNITY_REACTIONS = Object.freeze(["LIKE", "WANT_TO_GO"] as const);
export const COMMUNITY_REPORT_TARGETS = Object.freeze(["POST", "COMMENT", "USER"] as const);
export const COMMUNITY_REPORT_REASONS = Object.freeze(["SPAM", "ABUSE", "SEXUAL", "PRIVACY", "FALSE_INFO", "OTHER"] as const);
export const COMMUNITY_UNSHAREABLE_REASONS = Object.freeze(["OWNER_PRIVATE", "USER_CONFIRMED", "LEGACY_PROVIDER"] as const);
export const COMMUNITY_MODERATION_ACTIONS = Object.freeze(["RESTORE", "REMOVE", "DISMISS"] as const);
export const COMMUNITY_OPERATOR_STATES = Object.freeze(["VISIBLE", "HIDDEN", "REMOVED", "DELETED", "USER"] as const);

export type CommunityTopic = (typeof COMMUNITY_TOPICS)[number];
export type CommunityReaction = (typeof COMMUNITY_REACTIONS)[number];
export type CommunityReportTarget = (typeof COMMUNITY_REPORT_TARGETS)[number];
export type CommunityReportReason = (typeof COMMUNITY_REPORT_REASONS)[number];
export type CommunityUnshareableReason = (typeof COMMUNITY_UNSHAREABLE_REASONS)[number];
export type CommunityModerationAction = (typeof COMMUNITY_MODERATION_ACTIONS)[number];

const fail = (message: string): never => { throw new CommunityContractViolation(message); };
const object = (value: unknown, keys: readonly string[]): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  if (Object.keys(value).length !== keys.length || !keys.every(key => Object.hasOwn(value, key))) return fail("Missing or unknown fields");
  return value as Record<string, unknown>;
};
const int = (value: unknown, min: number, max: number): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < min || value > max || Object.is(value, -0)) return fail("Expected a bounded integer");
  return value;
};
const nullable = <T>(value: unknown, read: (value: unknown) => T): T | null => (value === null ? null : read(value));
const bool = (value: unknown): boolean => (typeof value === "boolean" ? value : fail("Expected a boolean"));
const member = <T extends string>(value: unknown, choices: readonly T[]): T =>
  typeof value === "string" && choices.includes(value as T) ? (value as T) : fail("Unknown enum value");
const uuid = (value: unknown): string =>
  typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value) ? value : fail("Expected a UUID");
const utc = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value)) return fail("Expected a UTC timestamp");
  if (!Number.isFinite(new Date(value).getTime())) return fail("Invalid UTC timestamp");
  return value;
};
const monday = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return fail("Expected a week key");
  const date = new Date(`${value}T00:00:00Z`);
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0, 10) !== value || date.getUTCDay() !== 1) return fail("Expected a Monday week key");
  return value;
};
const codePoints = (value: string): number => [...value].length;
const text = (value: unknown, max: number): string => {
  if (typeof value !== "string" || value.length === 0 || codePoints(value) > max) return fail("Expected bounded text");
  if (/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?:[^\uD800-\uDBFF]|^)[\uDC00-\uDFFF]/.test(value)) return fail("Lone surrogate");
  return value;
};
const label = (value: unknown): string => text(value, 128);
const cursor = (value: unknown): string | null =>
  nullable(value, v => (typeof v === "string" && /^(0|[1-9][0-9]{0,17})\.[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(v) ? v : fail("Expected a cursor")));
const schema = (value: unknown): void => { if (value !== COMMUNITY_SCHEMA_VERSION) fail("Unsupported schemaVersion"); };
const list = <T>(value: unknown, max: number, read: (value: unknown) => T): readonly T[] => {
  if (!Array.isArray(value) || value.length > max) return fail("Expected a bounded list");
  return Object.freeze(value.map(read));
};

export type CommunityAvatar = Readonly<{ bodyId: string; outfitId: string | null }>;
export type CommunityAuthor = Readonly<{ displayName: string; avatar: CommunityAvatar | null; isMe: boolean }>;
export type CommunityPlace = Readonly<{
  position: number; available: boolean; name: string | null; categoryLabel: string | null; regionLabel: string | null;
  thumbnailAvailable: boolean; savedByMe: boolean;
}>;
export type CommunityReactionCount = Readonly<{ count: number; mine: boolean }>;
export type CommunityReactions = Readonly<{ like: CommunityReactionCount; wantToGo: CommunityReactionCount }>;
export type CommunityPost = Readonly<{
  postId: string; topic: CommunityTopic; body: string; bodyTruncated: boolean; author: CommunityAuthor; places: readonly CommunityPlace[];
  reactions: CommunityReactions; commentCount: number; createdAt: string; editedAt: string | null; revision: number; review: "UNDER_REVIEW" | null;
}>;
export type CommunityComment = Readonly<{
  commentId: string; body: string; author: CommunityAuthor; createdAt: string; editedAt: string | null; revision: number; review: "UNDER_REVIEW" | null;
}>;
export type CommunityPage<T> = Readonly<{ serverTime: string; items: readonly T[]; nextCursor: string | null }>;

const avatar = (value: unknown): CommunityAvatar => {
  const r = object(value, ["bodyId", "outfitId"]);
  return Object.freeze({ bodyId: label(r["bodyId"]), outfitId: nullable(r["outfitId"], label) });
};
const author = (value: unknown): CommunityAuthor => {
  const r = object(value, ["displayName", "avatar", "isMe"]);
  return Object.freeze({ displayName: text(r["displayName"], 24), avatar: nullable(r["avatar"], avatar), isMe: bool(r["isMe"]) });
};
const place = (value: unknown, index: number): CommunityPlace => {
  const r = object(value, ["position", "available", "name", "categoryLabel", "regionLabel", "thumbnailAvailable", "savedByMe"]);
  const position = int(r["position"], 0, COMMUNITY_LIMITS.placesPerPost - 1);
  if (position !== index) fail("Places out of order");
  const available = bool(r["available"]);
  const name = nullable(r["name"], label);
  const categoryLabel = nullable(r["categoryLabel"], label);
  const regionLabel = nullable(r["regionLabel"], label);
  const thumbnailAvailable = bool(r["thumbnailAvailable"]);
  const savedByMe = bool(r["savedByMe"]);
  if (available ? name === null || categoryLabel === null : name !== null || categoryLabel !== null || regionLabel !== null || thumbnailAvailable || savedByMe)
    fail("Inconsistent place tombstone");
  return Object.freeze({ position, available, name, categoryLabel, regionLabel, thumbnailAvailable, savedByMe });
};
const count = (value: unknown): CommunityReactionCount => {
  const r = object(value, ["count", "mine"]);
  return Object.freeze({ count: int(r["count"], 0, Number.MAX_SAFE_INTEGER), mine: bool(r["mine"]) });
};
const reactionCounts = (r: Record<string, unknown>): CommunityReactions => Object.freeze({ like: count(r["like"]), wantToGo: count(r["wantToGo"]) });
const review = (value: unknown): "UNDER_REVIEW" | null => nullable(value, v => member(v, ["UNDER_REVIEW"] as const));

const post = (value: unknown): CommunityPost => {
  const r = object(value, ["postId", "topic", "body", "bodyTruncated", "author", "places", "reactions", "commentCount", "createdAt", "editedAt", "revision", "review"]);
  // Places are optional: a post carries zero to five places.
  if (!Array.isArray(r["places"]) || r["places"].length > COMMUNITY_LIMITS.placesPerPost) fail("Expected 0–5 places");
  return Object.freeze({
    postId: uuid(r["postId"]), topic: member(r["topic"], COMMUNITY_TOPICS), body: text(r["body"], COMMUNITY_LIMITS.postBodyCodePoints),
    bodyTruncated: bool(r["bodyTruncated"]), author: author(r["author"]), places: Object.freeze((r["places"] as unknown[]).map(place)),
    reactions: reactionCounts(object(r["reactions"], ["like", "wantToGo"])), commentCount: int(r["commentCount"], 0, Number.MAX_SAFE_INTEGER),
    createdAt: utc(r["createdAt"]), editedAt: nullable(r["editedAt"], utc), revision: int(r["revision"], 1, Number.MAX_SAFE_INTEGER), review: review(r["review"]),
  });
};
const comment = (value: unknown): CommunityComment => {
  const r = object(value, ["commentId", "body", "author", "createdAt", "editedAt", "revision", "review"]);
  return Object.freeze({
    commentId: uuid(r["commentId"]), body: text(r["body"], COMMUNITY_LIMITS.commentBodyCodePoints), author: author(r["author"]),
    createdAt: utc(r["createdAt"]), editedAt: nullable(r["editedAt"], utc), revision: int(r["revision"], 1, Number.MAX_SAFE_INTEGER), review: review(r["review"]),
  });
};
const page = <T>(value: unknown, max: number, read: (value: unknown) => T): CommunityPage<T> => {
  const r = object(value, ["schemaVersion", "serverTime", "items", "nextCursor"]);
  schema(r["schemaVersion"]);
  const items = list(r["items"], max, read);
  const next = cursor(r["nextCursor"]);
  if (next !== null && items.length === 0) fail("Cursor without items");
  return Object.freeze({ serverTime: utc(r["serverTime"]), items, nextCursor: next });
};

export const readCommunityFeed = (value: unknown): CommunityPage<CommunityPost> => page(value, COMMUNITY_LIMITS.feedPage, post);

export const readCommunityPostDetail = (value: unknown): Readonly<{ serverTime: string; post: CommunityPost }> => {
  const r = object(value, ["schemaVersion", "serverTime", "post"]);
  schema(r["schemaVersion"]);
  const detail = post(r["post"]);
  if (detail.bodyTruncated) fail("Detail body must be complete");
  return Object.freeze({ serverTime: utc(r["serverTime"]), post: detail });
};

export type CommunityBest = Readonly<{ serverTime: string; weekKey: string; items: readonly Readonly<{ rank: number; post: CommunityPost }>[] }>;
export const readCommunityBest = (value: unknown): CommunityBest => {
  const r = object(value, ["schemaVersion", "serverTime", "weekKey", "items"]);
  schema(r["schemaVersion"]);
  const items = list(r["items"], COMMUNITY_LIMITS.bestSize, (item) => {
    const i = object(item, ["rank", "post"]);
    return Object.freeze({ rank: int(i["rank"], 1, COMMUNITY_LIMITS.bestSize), post: post(i["post"]) });
  });
  items.forEach((item, index) => { if (item.rank !== index + 1) fail("Ranks out of order"); });
  return Object.freeze({ serverTime: utc(r["serverTime"]), weekKey: monday(r["weekKey"]), items });
};

export const readCommunityComments = (value: unknown): CommunityPage<CommunityComment> => page(value, COMMUNITY_LIMITS.commentPage, comment);

export const readCommunityCommentDetail = (value: unknown): Readonly<{ serverTime: string; comment: CommunityComment }> => {
  const r = object(value, ["schemaVersion", "serverTime", "comment"]);
  schema(r["schemaVersion"]);
  return Object.freeze({ serverTime: utc(r["serverTime"]), comment: comment(r["comment"]) });
};

export const readCommunityReactions = (value: unknown): CommunityReactions => {
  const r = object(value, ["schemaVersion", "like", "wantToGo"]);
  schema(r["schemaVersion"]);
  return reactionCounts(r);
};

export type CommunityAttachablePlace = Readonly<{
  cardId: string; name: string; categoryLabel: string; regionLabel: string | null; thumbnailAvailable: boolean; shareable: boolean;
  reason: CommunityUnshareableReason | null;
}>;
const attachable = (value: unknown): CommunityAttachablePlace => {
  const r = object(value, ["cardId", "name", "categoryLabel", "regionLabel", "thumbnailAvailable", "shareable", "reason"]);
  const shareable = bool(r["shareable"]);
  const reason = nullable(r["reason"], v => member(v, COMMUNITY_UNSHAREABLE_REASONS));
  if (shareable !== (reason === null)) fail("Shareable and reason disagree");
  return Object.freeze({ cardId: uuid(r["cardId"]), name: label(r["name"]), categoryLabel: label(r["categoryLabel"]), regionLabel: nullable(r["regionLabel"], label),
    thumbnailAvailable: bool(r["thumbnailAvailable"]), shareable, reason });
};
export const readCommunityAttachablePlaces = (value: unknown): CommunityPage<CommunityAttachablePlace> =>
  page(value, COMMUNITY_LIMITS.attachablePage, attachable);

export const readCommunitySavedPlace = (value: unknown): Readonly<{ cardId: string; outcome: "CREATED" | "ALREADY_SAVED" }> => {
  const r = object(value, ["schemaVersion", "cardId", "outcome"]);
  schema(r["schemaVersion"]);
  return Object.freeze({ cardId: uuid(r["cardId"]), outcome: member(r["outcome"], ["CREATED", "ALREADY_SAVED"] as const) });
};

export const readCommunityBlocked = (value: unknown): Readonly<{ blockId: string; displayName: string }> => {
  const r = object(value, ["schemaVersion", "blockId", "displayName"]);
  schema(r["schemaVersion"]);
  return Object.freeze({ blockId: uuid(r["blockId"]), displayName: text(r["displayName"], 24) });
};

export type CommunityBlock = Readonly<{ blockId: string; displayName: string; avatar: CommunityAvatar | null; createdAt: string }>;
export const readCommunityBlocks = (value: unknown): CommunityPage<CommunityBlock> => page(value, COMMUNITY_LIMITS.blockPage, (item) => {
  const r = object(item, ["blockId", "displayName", "avatar", "createdAt"]);
  return Object.freeze({ blockId: uuid(r["blockId"]), displayName: text(r["displayName"], 24), avatar: nullable(r["avatar"], avatar), createdAt: utc(r["createdAt"]) });
});

export type CommunityReportQueueItem = Readonly<{
  targetKind: CommunityReportTarget; targetId: string; state: (typeof COMMUNITY_OPERATOR_STATES)[number]; reportCount: number;
  reasons: Readonly<Record<CommunityReportReason, number>>; lastReportedAt: string; snapshot: string | null; authorDisplayName: string;
}>;
export const readCommunityReportQueue = (value: unknown): CommunityPage<CommunityReportQueueItem> => page(value, COMMUNITY_LIMITS.operatorPage, (item) => {
  const r = object(item, ["targetKind", "targetId", "state", "reportCount", "reasons", "lastReportedAt", "snapshot", "authorDisplayName"]);
  const counts = object(r["reasons"], [...COMMUNITY_REPORT_REASONS].sort());
  const reasons = Object.freeze(Object.fromEntries(COMMUNITY_REPORT_REASONS.map(reason => [reason, int(counts[reason], 0, Number.MAX_SAFE_INTEGER)]))) as
    Readonly<Record<CommunityReportReason, number>>;
  const reportCount = int(r["reportCount"], 1, Number.MAX_SAFE_INTEGER);
  if (Object.values(reasons).reduce((sum, n) => sum + n, 0) !== reportCount) fail("Reason counts disagree");
  return Object.freeze({ targetKind: member(r["targetKind"], COMMUNITY_REPORT_TARGETS), targetId: uuid(r["targetId"]), state: member(r["state"], COMMUNITY_OPERATOR_STATES),
    reportCount, reasons, lastReportedAt: utc(r["lastReportedAt"]), snapshot: nullable(r["snapshot"], v => text(v, COMMUNITY_LIMITS.postBodyCodePoints)),
    authorDisplayName: text(r["authorDisplayName"], 24) });
});

export const COMMUNITY_ERROR_POLICY = Object.freeze({
  INVALID_REQUEST: { status: 400, retryable: false },
  POST_NOT_FOUND: { status: 404, retryable: false },
  COMMENT_NOT_FOUND: { status: 404, retryable: false },
  PLACE_NOT_FOUND: { status: 404, retryable: false },
  BLOCK_NOT_FOUND: { status: 404, retryable: false },
  REVISION_CONFLICT: { status: 409, retryable: false },
  IDEMPOTENCY_KEY_REUSED: { status: 409, retryable: false },
  POST_UNDER_REVIEW: { status: 409, retryable: false },
  PLACE_NOT_SHAREABLE: { status: 409, retryable: false },
  PLACE_UNAVAILABLE: { status: 409, retryable: false },
  SELF_ACTION_NOT_ALLOWED: { status: 409, retryable: false },
  BLOCK_LIMIT: { status: 409, retryable: false },
  REQUEST_TOO_LARGE: { status: 413, retryable: false },
  RATE_LIMITED: { status: 429, retryable: true },
  /** Only a closed server gate. */
  COMMUNITY_UNAVAILABLE: { status: 503, retryable: true },
  /** Any other server failure while the gate is open; retry, never "not ready". */
  TEMPORARILY_UNAVAILABLE: { status: 503, retryable: true },
} as const);
Object.values(COMMUNITY_ERROR_POLICY).forEach(Object.freeze);
export type CommunityErrorCode = keyof typeof COMMUNITY_ERROR_POLICY;
export type CommunityError =
  | Readonly<{ kind: "community"; code: CommunityErrorCode; retryable: boolean }>
  /** Inherited auth problems (401/403/409/503) answered before the community gate. */
  | Readonly<{ kind: "auth"; code: string; status: number; retryable: boolean }>;

export const readCommunityError = (status: number, value: unknown): CommunityError => {
  if (value !== null && typeof value === "object" && (value as { type?: unknown }).type === "https://pinpop.example/problems/auth") {
    const r = object(value, ["type", "title", "status", "code", "retryable"]);
    if (r["status"] !== status || typeof r["code"] !== "string" || !/^AUTH_[A-Z_]{1,60}$/.test(r["code"])) return fail("Malformed auth problem");
    return Object.freeze({ kind: "auth", code: r["code"], status, retryable: bool(r["retryable"]) });
  }
  const r = object(value, ["code", "retryable"]);
  const code = member(r["code"], Object.keys(COMMUNITY_ERROR_POLICY) as CommunityErrorCode[]);
  const policy = COMMUNITY_ERROR_POLICY[code];
  if (status !== policy.status || r["retryable"] !== policy.retryable) return fail("Mismatched error status/retry policy");
  return Object.freeze({ kind: "community", code, retryable: policy.retryable });
};

export const COMMUNITY_OPERATOR_ERROR_POLICY = Object.freeze({
  INVALID_REQUEST: { status: 400, retryable: false },
  INVALID_IDEMPOTENCY_KEY: { status: 400, retryable: false },
  OPERATOR_FORBIDDEN: { status: 403, retryable: false },
  NOT_FOUND: { status: 404, retryable: false },
  IDEMPOTENCY_KEY_REUSED: { status: 409, retryable: false },
  TEMPORARILY_UNAVAILABLE: { status: 503, retryable: true },
} as const);
Object.values(COMMUNITY_OPERATOR_ERROR_POLICY).forEach(Object.freeze);
export type CommunityOperatorErrorCode = keyof typeof COMMUNITY_OPERATOR_ERROR_POLICY;

export const readCommunityOperatorError = (status: number, value: unknown): Readonly<{ code: CommunityOperatorErrorCode; retryable: boolean }> => {
  const r = object(value, ["code", "retryable"]);
  const code = member(r["code"], Object.keys(COMMUNITY_OPERATOR_ERROR_POLICY) as CommunityOperatorErrorCode[]);
  const policy = COMMUNITY_OPERATOR_ERROR_POLICY[code];
  if (status !== policy.status || r["retryable"] !== policy.retryable) return fail("Mismatched operator error status/retry policy");
  return Object.freeze({ code, retryable: policy.retryable });
};
