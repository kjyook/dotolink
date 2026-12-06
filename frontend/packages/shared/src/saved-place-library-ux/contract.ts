import {
  decodeSavedPlaceCardQueryJson,
  parseSavedPlaceCardListItem,
} from "../saved-place-card-query";
import {
  normalizeSavedPlaceCardLibrarySearchV1,
  utf8Bytes,
  utf8Length,
} from "../saved-place-card-query-v2";
import {
  SAVED_PLACE_LIBRARY_ENDPOINT,
  SAVED_PLACE_RECENT_VISITS_SCHEMA,
  SAVED_PLACE_RECENT_VISITS_CAP,
  SAVED_PLACE_RECENT_VISITS_LIMIT,
  type SavedPlaceRecentVisitsResponse,
  SAVED_PLACE_LIBRARY_EXECUTIONS,
  SAVED_PLACE_LIBRARY_FAVORITE_SCHEMA,
  SAVED_PLACE_LIBRARY_KEYWORDS_SCHEMA,
  SAVED_PLACE_LIBRARY_PROBLEM_CODES,
  SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
  SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
  SAVED_PLACE_LIBRARY_QUERY_CATEGORIES,
  SAVED_PLACE_LIBRARY_REMOVAL_SCHEMA,
  SAVED_PLACE_LIBRARY_SCHEMA,
  type SavedPlaceLibraryCategory,
  type SavedPlaceLibraryFavoriteResponse,
  type SavedPlaceLibraryKeywordsResponse,
  type SavedPlaceLibraryProblem,
  type SavedPlaceLibraryProblemCode,
  type SavedPlaceLibraryQueryInput,
  type SavedPlaceLibraryRemovalResponse,
  type SavedPlaceLibraryResponse,
} from "./types";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const ETAG =
  /^"pplc1\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.([1-9][0-9]*)"$/;
const TIMESTAMP = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})\.(\d{6})Z$/;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const MAX = Number.MAX_SAFE_INTEGER;

export class SavedPlaceLibraryContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceLibraryContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceLibraryContractViolation(message);
};

const exact = (
  value: unknown,
  keys: readonly string[],
  label: string,
  ordered = true,
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    actual.some((key, index) =>
      ordered ? key !== keys[index] : !keys.includes(key),
    )
  ) {
    return fail(`${label} has noncanonical members`);
  }
  return record;
};

const safe = (value: unknown, label: string, minimum = 0): number => {
  if (
    typeof value !== "number" ||
    !Number.isSafeInteger(value) ||
    Object.is(value, -0) ||
    value < minimum ||
    value > MAX
  )
    return fail(`${label} is not a safe integer`);
  return value;
};

const uuid = (value: unknown, label: string): string =>
  typeof value === "string" && UUID.test(value)
    ? value
    : fail(`${label} is not a UUID`);

const text = (value: unknown, label: string, maximum: number): string => {
  if (
    typeof value !== "string" ||
    utf8Length(value, label) < 1 ||
    utf8Length(value, label) > maximum ||
    normalizeSavedPlaceCardLibrarySearchV1(value).length === 0
  ) {
    return fail(`${label} is invalid text`);
  }
  return value;
};

const instant = (value: unknown, label: string): string => {
  if (typeof value !== "string") {
    return fail(`${label} is not a canonical instant`);
  }
  const match = TIMESTAMP.exec(value);
  if (match === null || Number(match[1]) < 1970) {
    return fail(`${label} is not a canonical instant`);
  }
  const milliseconds = `${value.slice(0, 23)}Z`;
  const parsed = new Date(milliseconds);
  if (
    !Number.isFinite(parsed.valueOf()) ||
    parsed.toISOString() !== milliseconds
  ) {
    return fail(`${label} is not a canonical instant`);
  }
  return value;
};

const date = (value: unknown, label: string): string => {
  if (typeof value !== "string") {
    return fail(`${label} is not a canonical date`);
  }
  const match = DATE.exec(value);
  if (match === null || Number(match[1]) < 1970) {
    return fail(`${label} is not a canonical date`);
  }
  const parsed = new Date(`${value}T00:00:00.000Z`);
  if (
    !Number.isFinite(parsed.valueOf()) ||
    parsed.toISOString().slice(0, 10) !== value
  ) {
    return fail(`${label} is not a canonical date`);
  }
  return value;
};

const enumValue = <T extends string>(
  value: unknown,
  values: readonly T[],
  label: string,
): T =>
  typeof value === "string" && values.includes(value as T)
    ? (value as T)
    : fail(`${label} is outside the contract`);

const libraryCategoryFor = (
  categoryName: string | null,
  groupCode: string | null,
): SavedPlaceLibraryCategory => {
  const segments = categoryName?.split(" > ") ?? [];
  if (segments.includes("팝업스토어")) return "POPUP";
  if (
    segments.some((entry) =>
      ["전시관", "미술관", "박물관", "갤러리"].includes(entry),
    )
  ) {
    return "EXHIBITION";
  }
  if (
    groupCode === "CE7" ||
    segments.some((entry) => ["카페", "디저트카페", "테마카페"].includes(entry))
  ) {
    return "CAFE";
  }
  if (
    groupCode === "FD6" ||
    segments.some((entry) =>
      [
        "음식점",
        "한식",
        "일식",
        "중식",
        "양식",
        "분식",
        "뷔페",
        "패스트푸드",
        "치킨",
        "피자",
        "술집",
        "주점",
        "호프",
        "요리주점",
        "이자카야",
        "와인바",
        "칵테일바",
        "포장마차",
      ].includes(entry),
    )
  )
    return "FOOD";
  return "OTHER";
};

const categoryLabelFor = (
  categoryName: string | null,
  groupName: string | null,
  category: SavedPlaceLibraryCategory,
): string => {
  const segments = categoryName?.split(" > ") ?? [];
  for (let index = segments.length - 1; index >= 0; index -= 1) {
    const segment = segments[index];
    if (
      segment !== undefined &&
      normalizeSavedPlaceCardLibrarySearchV1(segment).length > 0
    )
      return segment;
  }
  if (
    groupName !== null &&
    normalizeSavedPlaceCardLibrarySearchV1(groupName).length > 0
  )
    return groupName;
  return {
    CAFE: "카페",
    FOOD: "맛집",
    EXHIBITION: "전시",
    POPUP: "팝업",
    OTHER: "기타",
  }[category];
};

const cursor = (value: unknown): string => {
  if (
    typeof value !== "string" ||
    value.length > 512 ||
    !/^[\x00-\x7f]+$/.test(value)
  ) {
    return fail("cursor exceeds its envelope");
  }
  const parts = value.split(".");
  if (
    parts.length !== 4 ||
    parts[0] !== "pplq1" ||
    !/^[A-Za-z0-9_-]{1,32}$/.test(parts[1] ?? "") ||
    canonicalBase64UrlLength(parts[2] ?? "") !== 12 ||
    canonicalBase64UrlLength(parts[3] ?? "") !== 77
  )
    return fail("cursor grammar is invalid");
  return value;
};

const BASE64URL_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

const canonicalBase64UrlLength = (value: string): number | null => {
  if (!/^[A-Za-z0-9_-]+$/.test(value) || value.length % 4 === 1) return null;
  const remainder = value.length % 4;
  const last = BASE64URL_ALPHABET.indexOf(value.at(-1) ?? "");
  if (
    last < 0 ||
    (remainder === 2 && (last & 0x0f) !== 0) ||
    (remainder === 3 && (last & 0x03) !== 0)
  )
    return null;
  return Math.floor((value.length * 6) / 8);
};

const encode = (value: string): string =>
  encodeURIComponent(value).replace(
    /[!'()*]/g,
    (character) => `%${character.charCodeAt(0).toString(16).toUpperCase()}`,
  );

type QueryMember =
  "q" | "category" | "favoriteOnly" | "execution" | "sort" | "cursor" | "limit";

const queryMember = (
  record: Record<PropertyKey, unknown>,
  key: QueryMember,
): unknown => {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);
  if (descriptor === undefined) return undefined;
  if (!("value" in descriptor))
    return fail(`query.${key} must be a data property`);
  if (descriptor.value === null || descriptor.value === undefined)
    return undefined;
  return descriptor.value;
};

export function buildSavedPlaceLibraryQuery(
  input: SavedPlaceLibraryQueryInput,
): string {
  if (typeof input !== "object" || input === null || Array.isArray(input))
    return fail("query invalid");
  const allowed = new Set([
    "includeUserConfirmed",
    "includeMapSaved",
    "q",
    "category",
    "favoriteOnly",
    "execution",
    "sort",
    "cursor",
    "limit",
  ]);
  if (
    Reflect.ownKeys(input).some(
      (key) => typeof key !== "string" || !allowed.has(key),
    )
  ) {
    return fail("query has an unknown member");
  }
  const record = input as Record<PropertyKey, unknown>;
  const q = queryMember(record, "q");
  const category = queryMember(record, "category");
  const favoriteOnly = queryMember(record, "favoriteOnly");
  const execution = queryMember(record, "execution");
  const sort = queryMember(record, "sort");
  const cursorValue = queryMember(record, "cursor");
  const limitValue = queryMember(record, "limit");
  const parts: string[] = [];
  if (q !== undefined) {
    const normalized = normalizeSavedPlaceLibrarySearch(q);
    if (normalized.length > 0) {
      parts.push(`q=${encode(normalized)}`);
    }
  }
  if (category !== undefined)
    parts.push(
      `category=${enumValue(
        category,
        SAVED_PLACE_LIBRARY_QUERY_CATEGORIES,
        "category",
      )}`,
    );
  if (favoriteOnly !== undefined) {
    if (typeof favoriteOnly !== "boolean") return fail("favoriteOnly invalid");
    parts.push(`favoriteOnly=${String(favoriteOnly)}`);
  }
  if (execution !== undefined)
    parts.push(
      `execution=${enumValue(
        execution,
        SAVED_PLACE_LIBRARY_EXECUTIONS,
        "execution",
      )}`,
    );
  if (sort !== undefined)
    parts.push(`sort=${enumValue(sort, ["RECENT", "NAME"], "sort")}`);
  if (cursorValue !== undefined)
    parts.push(`cursor=${encode(cursor(cursorValue))}`);
  if (limitValue !== undefined) {
    const limit = safe(limitValue, "limit", 1);
    if (limit > 50) return fail("limit out of bounds");
    parts.push(`limit=${String(limit)}`);
  }
  if (record.includeUserConfirmed !== undefined) {
    if (record.includeUserConfirmed !== true) return fail("includeUserConfirmed must be true when present");
    parts.push("includeUserConfirmed=true");
  }
  if (record.includeMapSaved !== undefined) {
    if (record.includeMapSaved !== true) return fail("includeMapSaved must be true when present");
    parts.push("includeMapSaved=true");
  }
  const result = parts.join("&");
  if (result.length > 2_048) return fail("query too large");
  return result;
}

/** Returns the exact effective q used on the wire, or throws before any request. */
export function normalizeSavedPlaceLibrarySearch(value: unknown): string {
  if (typeof value !== "string") return fail("q invalid");
  let normalized: string;
  try {
    normalized = normalizeSavedPlaceCardLibrarySearchV1(value);
  } catch {
    return fail("q is not well-formed Unicode");
  }
  if (normalized.length === 0) return normalized;
  const scalarCount = [...normalized].length;
  const byteCount = utf8Length(normalized, "q");
  if (
    normalized.includes("\0") ||
    scalarCount < 2 ||
    scalarCount > 64 ||
    byteCount < 2 ||
    byteCount > 256
  )
    return fail("q out of bounds");
  return normalized;
}

export function savedPlaceLibraryListPath(
  input: SavedPlaceLibraryQueryInput,
): string {
  const query = buildSavedPlaceLibraryQuery(input);
  return query.length === 0
    ? SAVED_PLACE_LIBRARY_ENDPOINT
    : `${SAVED_PLACE_LIBRARY_ENDPOINT}?${query}`;
}

export function savedPlaceLibraryKeywordsPath(cardId: unknown, includeUserConfirmed = false, includeMapSaved = false): string {
  const mode = [includeUserConfirmed ? "includeUserConfirmed=true" : "", includeMapSaved ? "includeMapSaved=true" : ""].filter(Boolean).join("&");
  return `${SAVED_PLACE_LIBRARY_ENDPOINT}/cards/${uuid(cardId, "cardId")}/keywords${mode ? `?${mode}` : ""}`;
}

export function savedPlaceLibraryFavoritePath(cardId: unknown): string {
  return `${SAVED_PLACE_LIBRARY_ENDPOINT}/cards/${uuid(cardId, "cardId")}/favorite`;
}

export function savedPlaceLibraryRemovalPath(cardId: unknown): string {
  return `${SAVED_PLACE_LIBRARY_ENDPOINT}/cards/${uuid(cardId, "cardId")}`;
}

export function buildSavedPlaceLibraryFavoriteBody(favorite: unknown): string {
  if (typeof favorite !== "boolean") return fail("favorite must be boolean");
  return `{"favorite":${String(favorite)}}`;
}

export function validateSavedPlaceLibraryIdempotencyKey(
  value: unknown,
): string {
  return typeof value === "string" && UUID_V4.test(value)
    ? value
    : fail("Idempotency-Key must be a lowercase UUID v4");
}

export function buildSavedPlaceLibraryEtag(
  cardId: unknown,
  revision: unknown,
): string {
  return `"pplc1.${uuid(cardId, "cardId")}.${String(safe(revision, "revision", 1))}"`;
}

export function parseSavedPlaceLibraryEtag(
  value: unknown,
  cardId: unknown,
  revision: unknown,
): string {
  const expected = buildSavedPlaceLibraryEtag(cardId, revision);
  return typeof value === "string" && ETAG.test(value) && value === expected
    ? value
    : fail("ETag is invalid");
}

export const decodeSavedPlaceLibraryJson = (bytes: Uint8Array): unknown => {
  const value = decodeSavedPlaceCardQueryJson(bytes);
  const encoded = Uint8Array.from(
    utf8Bytes(JSON.stringify(value), "library response"),
  );
  if (
    bytes.length !== encoded.length ||
    bytes.some((byte, index) => byte !== encoded[index])
  ) {
    return fail("library response is not canonical JSON");
  }
  return value;
};

export function parseSavedPlaceLibraryResponse(
  value: unknown,
  includeUserConfirmed = false, includeMapSaved = false,
): SavedPlaceLibraryResponse {
  const root = exact(
    value,
    ["schemaVersion", "query", "library", "counts", "items", "page"],
    "list",
  );
  const schema = includeMapSaved ? "pinpop-saved-place-library.v3" : includeUserConfirmed ? "pinpop-saved-place-library.v2" : SAVED_PLACE_LIBRARY_SCHEMA;
  if (root.schemaVersion !== schema)
    return fail("schema invalid");
  const query = exact(
    root.query,
    [
      "category",
      "favoriteOnly",
      "execution",
      "sort",
      "timeZone",
      "weekStart",
      "weekEndExclusive",
    ],
    "query",
  );
  const category = enumValue(
    query.category,
    SAVED_PLACE_LIBRARY_QUERY_CATEGORIES,
    "category",
  );
  if (typeof query.favoriteOnly !== "boolean")
    return fail("favoriteOnly invalid");
  const execution = enumValue(
    query.execution,
    SAVED_PLACE_LIBRARY_EXECUTIONS,
    "execution",
  );
  const sort = enumValue(query.sort, ["RECENT", "NAME"] as const, "sort");
  if (query.timeZone !== "Asia/Seoul") return fail("timezone invalid");
  const weekStart = date(query.weekStart, "weekStart");
  const weekEndExclusive = date(query.weekEndExclusive, "weekEndExclusive");
  if (
    Date.parse(`${weekEndExclusive}T00:00:00Z`) -
      Date.parse(`${weekStart}T00:00:00Z`) !==
      7 * 86_400_000 ||
    new Date(`${weekStart}T00:00:00Z`).getUTCDay() !== 1
  )
    return fail("week invalid");
  const library = exact(root.library, ["activeTotal"], "library");
  const activeTotal = safe(library.activeTotal, "activeTotal");
  const countsValue = exact(
    root.counts,
    ["total", "pending", "thisWeek", "visited"],
    "counts",
  );
  const counts = {
    total: safe(countsValue.total, "total"),
    pending: safe(countsValue.pending, "pending"),
    thisWeek: safe(countsValue.thisWeek, "thisWeek"),
    visited: safe(countsValue.visited, "visited"),
  };
  if (counts.total !== counts.pending + counts.thisWeek + counts.visited)
    return fail("counts invalid");
  if (!Array.isArray(root.items)) return fail("items invalid");
  const items = root.items.map((entry, index) => {
    const item = exact(
      entry,
      [
        "cardId",
        "displayName",
        "region",
        "address",
        "category",
        "lastSavedAt",
        "thumbnail",
        "libraryCategory",
        "displayCategoryLabel",
        "displayKeywords",
        "executionStatus",
        "visitCount",
        "lastVisitedAt",
        "nextPlannedForDate",
        "favorite",
        "keywordCount",
        "hasAdditionalKeywords",
        "revision",
      ],
      `item${String(index)}`,
    );
    const prefix = parseSavedPlaceCardListItem({
      cardId:item.cardId, displayName:item.displayName, region:item.region, address:item.address,
      category:item.category, lastSavedAt:item.lastSavedAt, thumbnail:item.thumbnail,
    }, index, includeUserConfirmed, includeMapSaved);
    if (
      prefix === undefined ||
      !Array.isArray(item.displayKeywords) ||
      item.displayKeywords.length > 3
    )
      return fail("item prefix invalid");
    const displayKeywords = item.displayKeywords.map((keyword, keywordIndex) =>
      text(keyword, `keyword${String(keywordIndex)}`, 64),
    );
    const libraryCategory = enumValue(
      item.libraryCategory,
      ["ALL", "CAFE", "FOOD", "EXHIBITION", "POPUP", "OTHER"].slice(
        1,
      ) as SavedPlaceLibraryCategory[],
      "libraryCategory",
    );
    if (
      libraryCategory !==
      libraryCategoryFor(prefix.category.name, prefix.category.groupCode)
    ) {
      return fail("libraryCategory violates the category policy");
    }
    const executionStatus = enumValue(
      item.executionStatus,
      ["PENDING", "THIS_WEEK", "VISITED"] as const,
      "executionStatus",
    );
    const visitCount = safe(item.visitCount, "visitCount");
    const keywordCount = safe(item.keywordCount, "keywordCount");
    const revision = safe(item.revision, "revision", 1);
    if ((includeUserConfirmed && keywordCount > 13) || (prefix.address.kind === "USER_CONFIRMED" && keywordCount !== 0)) return fail("invalid selected keyword count");
    if (
      typeof item.favorite !== "boolean" ||
      typeof item.hasAdditionalKeywords !== "boolean" ||
      keywordCount < displayKeywords.length ||
      keywordCount > 50 ||
      item.hasAdditionalKeywords !== keywordCount > displayKeywords.length
    ) {
      return fail("item user state invalid");
    }
    const lastVisitedAt =
      item.lastVisitedAt === null
        ? null
        : instant(item.lastVisitedAt, "lastVisitedAt");
    const nextPlannedForDate =
      item.nextPlannedForDate === null
        ? null
        : date(item.nextPlannedForDate, "nextPlannedForDate");
    const plannedThisWeek =
      nextPlannedForDate !== null &&
      nextPlannedForDate >= weekStart &&
      nextPlannedForDate < weekEndExclusive;
    if (
      (visitCount === 0) !== (lastVisitedAt === null) ||
      (executionStatus === "PENDING" && visitCount !== 0) ||
      (executionStatus === "VISITED" && visitCount === 0) ||
      (executionStatus === "THIS_WEEK") !== plannedThisWeek ||
      (category !== "ALL" && libraryCategory !== category) ||
      (query.favoriteOnly && !item.favorite) ||
      (execution !== "ALL" && executionStatus !== execution)
    ) {
      return fail("item does not satisfy the effective library view");
    }
    const displayCategoryLabel = text(
      item.displayCategoryLabel,
      "displayCategoryLabel",
      1_024,
    );
    if (
      displayCategoryLabel !==
      categoryLabelFor(
        prefix.category.name,
        prefix.category.groupName,
        libraryCategory,
      )
    )
      return fail("displayCategoryLabel violates the category policy");
    return {
      ...prefix,
      libraryCategory,
      displayCategoryLabel,
      displayKeywords,
      executionStatus,
      visitCount,
      lastVisitedAt,
      nextPlannedForDate,
      favorite: item.favorite,
      keywordCount,
      hasAdditionalKeywords: item.hasAdditionalKeywords,
      revision,
    };
  });
  const page = exact(root.page, ["limit", "nextCursor"], "page");
  const limit = safe(page.limit, "limit", 1);
  if (
    limit > 50 ||
    items.length > limit ||
    items.length > counts.total ||
    activeTotal < counts.total
  )
    return fail("page/count relation invalid");
  const nextCursor = page.nextCursor === null ? null : cursor(page.nextCursor);
  if (nextCursor !== null && items.length !== limit)
    return fail("cursor requires full page");
  if (new Set(items.map((item) => item.cardId)).size !== items.length)
    return fail("duplicate cards");
  for (let index = 1; index < items.length; index += 1) {
    const previous = items[index - 1]!;
    const current = items[index]!;
    const order =
      sort === "RECENT"
        ? compareRecent(previous, current)
        : compareName(previous, current);
    if (order >= 0) return fail("items are not strictly ordered");
  }
  return {
    schemaVersion: schema,
    query: {
      category,
      favoriteOnly: query.favoriteOnly,
      execution,
      sort,
      timeZone: "Asia/Seoul",
      weekStart,
      weekEndExclusive,
    },
    library: { activeTotal },
    counts,
    items,
    page: { limit, nextCursor },
  };
}

export function parseSavedPlaceLibraryKeywords(
  value: unknown,
): SavedPlaceLibraryKeywordsResponse {
  const root = exact(
    value,
    ["schemaVersion", "cardId", "totalCount", "keywords"],
    "keywords",
    false, // Keyword response members may arrive in any order.
  );
  if (
    root.schemaVersion !== SAVED_PLACE_LIBRARY_KEYWORDS_SCHEMA ||
    !Array.isArray(root.keywords)
  ) {
    return fail("keywords response invalid");
  }
  const keywords = root.keywords.map((entry, index) =>
    text(entry, `keyword${String(index)}`, 64),
  );
  const totalCount = safe(root.totalCount, "totalCount");
  if (totalCount !== keywords.length || totalCount > 50) {
    return fail("keyword count invalid");
  }
  return {
    schemaVersion: SAVED_PLACE_LIBRARY_KEYWORDS_SCHEMA,
    cardId: uuid(root.cardId, "cardId"),
    totalCount,
    keywords,
  };
}

const compareUtf8 = (left: string, right: string): number => {
  const leftBytes = utf8Bytes(left, "ordered text");
  const rightBytes = utf8Bytes(right, "ordered text");
  const shared = Math.min(leftBytes.length, rightBytes.length);
  for (let index = 0; index < shared; index += 1) {
    const comparison = (leftBytes[index] ?? 0) - (rightBytes[index] ?? 0);
    if (comparison !== 0) return comparison;
  }
  return leftBytes.length - rightBytes.length;
};

const compareRecent = (
  left: SavedPlaceLibraryResponse["items"][number],
  right: SavedPlaceLibraryResponse["items"][number],
): number => {
  const timestamp = compareUtf8(right.lastSavedAt, left.lastSavedAt);
  return timestamp !== 0 ? timestamp : compareUtf8(right.cardId, left.cardId);
};

const compareName = (
  left: SavedPlaceLibraryResponse["items"][number],
  right: SavedPlaceLibraryResponse["items"][number],
): number => {
  const normalized = compareUtf8(
    normalizeSavedPlaceCardLibrarySearchV1(left.displayName),
    normalizeSavedPlaceCardLibrarySearchV1(right.displayName),
  );
  if (normalized !== 0) return normalized;
  const display = compareUtf8(left.displayName, right.displayName);
  return display !== 0 ? display : compareUtf8(left.cardId, right.cardId);
};

export function parseSavedPlaceLibraryFavorite(
  value: unknown,
  etag: unknown,
): SavedPlaceLibraryFavoriteResponse {
  const root = exact(
    value,
    ["schemaVersion", "cardId", "favorite", "revision"],
    "favorite",
  );
  if (
    root.schemaVersion !== SAVED_PLACE_LIBRARY_FAVORITE_SCHEMA ||
    typeof root.favorite !== "boolean"
  )
    return fail("favorite response invalid");
  const cardId = uuid(root.cardId, "cardId");
  const revision = safe(root.revision, "revision", 1);
  parseSavedPlaceLibraryEtag(etag, cardId, revision);
  return {
    schemaVersion: SAVED_PLACE_LIBRARY_FAVORITE_SCHEMA,
    cardId,
    favorite: root.favorite,
    revision,
  };
}

export function parseSavedPlaceLibraryRemoval(
  value: unknown,
  etag: unknown,
): SavedPlaceLibraryRemovalResponse {
  const root = exact(
    value,
    ["schemaVersion", "cardId", "storageState", "revision"],
    "removal",
  );
  if (
    root.schemaVersion !== SAVED_PLACE_LIBRARY_REMOVAL_SCHEMA ||
    root.storageState !== "REMOVED"
  )
    return fail("removal response invalid");
  const cardId = uuid(root.cardId, "cardId");
  const revision = safe(root.revision, "revision", 1);
  parseSavedPlaceLibraryEtag(etag, cardId, revision);
  return {
    schemaVersion: SAVED_PLACE_LIBRARY_REMOVAL_SCHEMA,
    cardId,
    storageState: "REMOVED",
    revision,
  };
}

const problemStatus: Record<SavedPlaceLibraryProblemCode, number> = {
  SAVED_PLACE_LIBRARY_REQUEST_INVALID: 400,
  SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE: 413,
  SAVED_PLACE_LIBRARY_UNSUPPORTED_MEDIA_TYPE: 415,
  SAVED_PLACE_LIBRARY_CURSOR_INVALID: 400,
  SAVED_PLACE_LIBRARY_NOT_FOUND: 404,
  SAVED_PLACE_LIBRARY_PRECONDITION_REQUIRED: 428,
  SAVED_PLACE_LIBRARY_REVISION_CONFLICT: 409,
  SAVED_PLACE_LIBRARY_IDEMPOTENCY_CONFLICT: 409,
  SAVED_PLACE_LIBRARY_LIMIT_EXHAUSTED: 409,
  SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE: 503,
  SAVED_PLACE_LIBRARY_INTERNAL_ERROR: 500,
};

export function parseSavedPlaceLibraryProblem(
  value: unknown,
  observedStatus: number,
): SavedPlaceLibraryProblem {
  const root = exact(
    value,
    ["type", "title", "status", "code", "retryable"],
    "problem",
  );
  const code = enumValue(
    root.code,
    SAVED_PLACE_LIBRARY_PROBLEM_CODES,
    "problem.code",
  );
  const status = problemStatus[code];
  const retryable = code === "SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE";
  if (
    root.type !== SAVED_PLACE_LIBRARY_PROBLEM_TYPE ||
    root.title !== SAVED_PLACE_LIBRARY_PROBLEM_TITLE ||
    root.status !== status ||
    observedStatus !== status ||
    root.retryable !== retryable
  ) {
    return fail("problem tuple invalid");
  }
  return {
    type: SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
    title: SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
    status,
    code,
    retryable,
  };
}

/** Bounded canonical wire reader; a failed read must never become a zero-visit state. */
export function parseSavedPlaceRecentVisitsResponse(
  bytes: Uint8Array,
): SavedPlaceRecentVisitsResponse {
  if (bytes.length > SAVED_PLACE_RECENT_VISITS_CAP) {
    return fail("recent visits exceeds its byte cap");
  }
  const root = exact(
    decodeSavedPlaceLibraryJson(bytes),
    ["schemaVersion", "totalVisitCount", "visits"],
    "recent visits",
  );
  if (
    root.schemaVersion !== SAVED_PLACE_RECENT_VISITS_SCHEMA ||
    !Array.isArray(root.visits) ||
    root.visits.length > SAVED_PLACE_RECENT_VISITS_LIMIT
  ) {
    return fail("recent visits response invalid");
  }
  const totalVisitCount = safe(root.totalVisitCount, "totalVisitCount");
  if (root.visits.length > totalVisitCount) {
    return fail("recent visits exceeds the retained visit count");
  }
  const seen = new Set<string>();
  const visits = root.visits.map((value) => {
    const visit = exact(
      value,
      ["visitId", "cardId", "displayName", "visitedAt"],
      "recent visit",
    );
    const visitId = uuid(visit.visitId, "visitId");
    if (seen.has(visitId)) return fail("duplicate visitId");
    seen.add(visitId);
    const displayName = visit.displayName;
    if (typeof displayName !== "string") return fail("displayName must be text");
    const nameBytes = utf8Length(displayName, "displayName");
    if (nameBytes < 1 || nameBytes > 1_024) return fail("displayName exceeds its byte cap");
    return {
      visitId,
      cardId: uuid(visit.cardId, "cardId"),
      displayName,
      visitedAt: instant(visit.visitedAt, "visitedAt"),
    };
  });
  for (let index = 1; index < visits.length; index += 1) {
    const previous = visits[index - 1]!;
    const current = visits[index]!;
    if (
      previous.visitedAt > current.visitedAt ||
      (previous.visitedAt === current.visitedAt && previous.visitId >= current.visitId)
    ) {
      return fail("recent visits must be ordered by ascending timestamp and UUID");
    }
  }
  return { schemaVersion: SAVED_PLACE_RECENT_VISITS_SCHEMA, totalVisitCount, visits };
}

/** Keep the completed tenth stamp until the next visit starts a new board. */
export function getSavedPlaceVisitFootprintCount(totalVisitCount: number): number {
  const count = safe(totalVisitCount, "totalVisitCount");
  return count === 0 ? 0 : ((count - 1) % SAVED_PLACE_RECENT_VISITS_LIMIT) + 1;
}
