import { parseSavedPlaceCardListResponse, parseSavedPlaceCardListItem } from "../saved-place-card-query/parse";
import type { SavedPlaceCardListItem } from "../saved-place-card-query/types";
import {
  SAVED_PLACE_CARD_LIBRARY_CATEGORIES,
  SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS,
  SAVED_PLACE_CARD_LIBRARY_EXECUTION_STATUSES,
  SAVED_PLACE_CARD_LIBRARY_LIST_V2_SCHEMA_VERSION,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_MAX_BYTES,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_TITLE,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_TYPE,
  SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES,
  SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_LIMIT,
  SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES,
  SAVED_PLACE_CARD_LIBRARY_TIME_ZONE,
  type SavedPlaceCardLibraryCategory,
  type SavedPlaceCardLibraryDisplayKeywords,
  type SavedPlaceCardLibraryExecutionFilter,
  type SavedPlaceCardLibraryExecutionStatus,
  type SavedPlaceCardLibraryListV2Item,
  type SavedPlaceCardLibraryListV2Response,
  type SavedPlaceCardLibraryProblem,
  type SavedPlaceCardLibraryProblemCode,
  type SavedPlaceCardLibraryQueryCategory,
} from "./types";
import {
  assertWellFormedUnicode,
  failSavedPlaceCardLibraryV2Contract,
  normalizeSavedPlaceCardLibrarySearchV1,
  utf8Bytes,
  utf8Length,
  validateSavedPlaceCardLibraryCursorV2,
} from "./normalization";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const TIMESTAMP = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})\.(\d{6})Z$/;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const DAY_MILLISECONDS = 86_400_000;
const MAX_SAFE_INTEGER = 9_007_199_254_740_991;

const exactObject = (
  value: unknown,
  label: string,
  keys: readonly string[],
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return failSavedPlaceCardLibraryV2Contract(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    keys.some((key) => !Object.hasOwn(record, key)) ||
    actual.some((key, index) => key !== keys[index]) ||
    Reflect.ownKeys(record).some((key) => typeof key !== "string")
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must contain the exact ordered contract fields`,
    );
  }
  return record;
};

const literal = <T extends string | number | boolean | null>(
  value: unknown,
  expected: T,
  label: string,
): T => {
  if (value !== expected) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} is outside the closed contract`,
    );
  }
  return expected;
};

const enumValue = <T extends string>(
  value: unknown,
  allowed: readonly T[],
  label: string,
): T => {
  if (typeof value !== "string" || !allowed.includes(value as T)) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} is outside the closed contract`,
    );
  }
  return value as T;
};

const boundedText = (
  value: unknown,
  minimum: number,
  maximum: number,
  label: string,
): string => {
  const candidate = assertWellFormedUnicode(value, label);
  const length = utf8Length(candidate, label);
  if (length < minimum || length > maximum) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} is outside the UTF-8 byte bound`,
    );
  }
  return candidate;
};

const boundedNullableText = (
  value: unknown,
  maximum: number,
  label: string,
): string | null => value === null ? null : boundedText(value, 1, maximum, label);

const safeNonnegativeInteger = (value: unknown, label: string): number => {
  if (
    typeof value !== "number" ||
    !Number.isSafeInteger(value) ||
    Object.is(value, -0) ||
    value < 0 ||
    value > MAX_SAFE_INTEGER
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must be a canonical nonnegative safe integer`,
    );
  }
  return value;
};

const canonicalUuid = (value: unknown, label: string): string => {
  const candidate = assertWellFormedUnicode(value, label);
  if (!UUID.test(candidate)) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must be a canonical lowercase UUID`,
    );
  }
  return candidate;
};

const canonicalTimestamp = (value: unknown, label: string): string => {
  const candidate = assertWellFormedUnicode(value, label);
  const match = TIMESTAMP.exec(candidate);
  if (match === null || Number(match[1]) < 1970) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must be a canonical in-range microsecond UTC instant`,
    );
  }
  const milliseconds = `${candidate.slice(0, 23)}Z`;
  const parsed = new Date(milliseconds);
  if (!Number.isFinite(parsed.valueOf()) || parsed.toISOString() !== milliseconds) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must be a valid canonical UTC instant`,
    );
  }
  return candidate;
};

const canonicalDate = (
  value: unknown,
  label: string,
): Readonly<{ value: string; epochDay: number }> => {
  const candidate = assertWellFormedUnicode(value, label);
  const match = DATE.exec(candidate);
  if (match === null || Number(match[1]) < 1970) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} must be a canonical in-range date`,
    );
  }
  const instant = new Date(`${candidate}T00:00:00.000Z`);
  if (
    !Number.isFinite(instant.valueOf()) ||
    instant.toISOString().slice(0, 10) !== candidate
  ) {
    return failSavedPlaceCardLibraryV2Contract(`${label} must be a valid date`);
  }
  return { value: candidate, epochDay: instant.valueOf() / DAY_MILLISECONDS };
};

const isMonday = (epochDay: number): boolean =>
  ((epochDay + 3) % 7 + 7) % 7 === 0;

const derivedLibraryCategory = (
  categoryName: string | null,
  groupCode: string | null,
): SavedPlaceCardLibraryCategory => {
  const segments = categoryName?.split(" > ") ?? [];
  if (segments.includes("팝업스토어")) return "POPUP";
  if (segments.some((value) => ["전시관", "미술관", "박물관", "갤러리"].includes(value))) {
    return "EXHIBITION";
  }
  if (
    groupCode === "CE7" ||
    segments.some((value) => ["카페", "디저트카페", "테마카페"].includes(value))
  ) return "CAFE";
  if (
    groupCode === "FD6" ||
    segments.some((value) => [
      "음식점", "한식", "일식", "중식", "양식", "분식", "뷔페",
      "패스트푸드", "치킨", "피자", "술집", "주점", "호프", "요리주점",
      "이자카야", "와인바", "칵테일바", "포장마차",
    ].includes(value))
  ) return "FOOD";
  return "OTHER";
};

const displayCategoryLabel = (
  categoryName: string | null,
  groupName: string | null,
  libraryCategory: SavedPlaceCardLibraryCategory,
): string => {
  const segments = categoryName?.split(" > ") ?? [];
  for (let index = segments.length - 1; index >= 0; index -= 1) {
    const segment = segments[index];
    if (
      segment !== undefined &&
      normalizeSavedPlaceCardLibrarySearchV1(segment).length > 0
    ) return segment;
  }
  if (
    groupName !== null &&
    normalizeSavedPlaceCardLibrarySearchV1(groupName).length > 0
  ) return groupName;
  return {
    POPUP: "팝업",
    EXHIBITION: "전시",
    CAFE: "카페",
    FOOD: "맛집",
    OTHER: "기타",
  }[libraryCategory];
};

const parseV1Prefix = (
  record: Record<string, unknown>,
  index: number,
  includeUserConfirmed: boolean,
  includeMapSaved: boolean,
): SavedPlaceCardListItem => {
  const label = `list.items[${String(index)}]`;
  exactObject(record["region"], `${label}.region`, [
    "status", "code", "label", "reason",
  ]);
  if (includeUserConfirmed || includeMapSaved) return parseSavedPlaceCardListItem(Object.fromEntries(["cardId", "displayName", "region", "address", "category", "lastSavedAt", "thumbnail"].map(key => [key,record[key]])),index,includeUserConfirmed,includeMapSaved);
  exactObject(record["address"], `${label}.address`, [
    "displayLabel", "road", "lot",
  ]);
  exactObject(record["category"], `${label}.category`, [
    "displayLabel", "name", "groupCode", "groupName",
  ]);
  if (record["thumbnail"] !== null) {
    exactObject(record["thumbnail"], `${label}.thumbnail`, ["kind", "url"]);
  }
  try {
    const parsed = parseSavedPlaceCardListResponse({
      schemaVersion: "pinpop-saved-place-card-list.v1",
      items: [{
        cardId: record["cardId"],
        displayName: record["displayName"],
        region: record["region"],
        address: record["address"],
        category: record["category"],
        lastSavedAt: record["lastSavedAt"],
        thumbnail: record["thumbnail"],
      }],
      page: { limit: 1, nextCursor: null },
    }).items[0];
    if (parsed === undefined) {
      return failSavedPlaceCardLibraryV2Contract(
        `list.items[${String(index)}] is missing its v1 prefix`,
      );
    }
    return parsed;
  } catch {
    return failSavedPlaceCardLibraryV2Contract(
      `list.items[${String(index)}] violates the inherited v1 item contract`,
    );
  }
};

const parseItem = (
  value: unknown,
  index: number,
  queryCategory: SavedPlaceCardLibraryQueryCategory,
  queryExecution: SavedPlaceCardLibraryExecutionFilter,
  weekStartEpochDay: number,
  weekEndEpochDay: number,
  includeUserConfirmed = false,
  includeMapSaved = false,
): SavedPlaceCardLibraryListV2Item => {
  const label = `list.items[${String(index)}]`;
  const record = exactObject(value, label, [
    "cardId", "displayName", "region", "address", "category", "lastSavedAt",
    "thumbnail", "libraryCategory", "displayCategoryLabel", "displayKeywords",
    "executionStatus", "visitCount", "lastVisitedAt", "nextPlannedForDate",
  ]);
  const v1 = parseV1Prefix(record, index, includeUserConfirmed, includeMapSaved);

  boundedText(v1.displayName, 1, 1_024, `${label}.displayName`);
  boundedNullableText(v1.address.displayLabel, 1_024, `${label}.address.displayLabel`);
  boundedNullableText(v1.address.road ?? null, 1_024, `${label}.address.road`);
  boundedNullableText(v1.address.lot ?? null, 1_024, `${label}.address.lot`);
  boundedNullableText(v1.category.displayLabel, 1_024, `${label}.category.displayLabel`);
  const categoryName = boundedNullableText(
    v1.category.name,
    1_024,
    `${label}.category.name`,
  );
  const groupCode = boundedNullableText(
    v1.category.groupCode,
    64,
    `${label}.category.groupCode`,
  );
  const groupName = boundedNullableText(
    v1.category.groupName,
    256,
    `${label}.category.groupName`,
  );
  if (v1.thumbnail !== null) {
    boundedText(v1.thumbnail.url, 1, 4_096, `${label}.thumbnail.url`);
  }
  canonicalTimestamp(v1.lastSavedAt, `${label}.lastSavedAt`);

  const libraryCategory = enumValue<SavedPlaceCardLibraryCategory>(
    record["libraryCategory"],
    SAVED_PLACE_CARD_LIBRARY_CATEGORIES,
    `${label}.libraryCategory`,
  );
  if (
    libraryCategory !== derivedLibraryCategory(categoryName, groupCode) ||
    (queryCategory !== "ALL" && libraryCategory !== queryCategory)
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label}.libraryCategory violates category policy or filter context`,
    );
  }

  const displayLabel = boundedText(
    record["displayCategoryLabel"],
    1,
    1_024,
    `${label}.displayCategoryLabel`,
  );
  if (
    displayLabel !== displayCategoryLabel(categoryName, groupName, libraryCategory)
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label}.displayCategoryLabel violates the C-policy fallback`,
    );
  }

  if (!Array.isArray(record["displayKeywords"]) || record["displayKeywords"].length > 3) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label}.displayKeywords must be source-opaque string[0..3]`,
    );
  }
  const displayKeywordValues = Array.from(
    record["displayKeywords"],
    (entry, keywordIndex) => {
      const keyword = boundedText(
        entry,
        1,
        64,
        `${label}.displayKeywords[${String(keywordIndex)}]`,
      );
      if (normalizeSavedPlaceCardLibrarySearchV1(keyword).length === 0) {
        return failSavedPlaceCardLibraryV2Contract(
          `${label}.displayKeywords contains a normalized-empty value`,
        );
      }
      return keyword;
    },
  );
  const displayKeywords: SavedPlaceCardLibraryDisplayKeywords =
    displayKeywordValues.length === 0
      ? []
      : displayKeywordValues.length === 1
        ? [displayKeywordValues[0]!]
        : displayKeywordValues.length === 2
          ? [
            displayKeywordValues[0]!,
            displayKeywordValues[1]!,
          ]
          : [
            displayKeywordValues[0]!,
            displayKeywordValues[1]!,
            displayKeywordValues[2]!,
          ];

  const executionStatus = enumValue<SavedPlaceCardLibraryExecutionStatus>(
    record["executionStatus"],
    SAVED_PLACE_CARD_LIBRARY_EXECUTION_STATUSES,
    `${label}.executionStatus`,
  );
  if (queryExecution !== "ALL" && executionStatus !== queryExecution) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label}.executionStatus violates the execution filter context`,
    );
  }

  const visitCount = safeNonnegativeInteger(
    record["visitCount"],
    `${label}.visitCount`,
  );
  const lastVisitedAt = record["lastVisitedAt"] === null
    ? null
    : canonicalTimestamp(record["lastVisitedAt"], `${label}.lastVisitedAt`);
  if ((visitCount === 0) !== (lastVisitedAt === null)) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label}.visitCount and lastVisitedAt are inconsistent`,
    );
  }
  const planned = record["nextPlannedForDate"] === null
    ? null
    : canonicalDate(
      record["nextPlannedForDate"],
      `${label}.nextPlannedForDate`,
    );
  const plannedThisWeek = planned !== null &&
    planned.epochDay >= weekStartEpochDay && planned.epochDay < weekEndEpochDay;
  if (
    (executionStatus === "THIS_WEEK") !== plannedThisWeek ||
    (executionStatus === "PENDING" && visitCount !== 0) ||
    (executionStatus === "VISITED" && visitCount === 0)
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} violates the execution-state projection`,
    );
  }

  return {
    cardId: canonicalUuid(v1.cardId, `${label}.cardId`),
    displayName: v1.displayName,
    region: v1.region,
    address: v1.address,
    category: v1.category,
    lastSavedAt: v1.lastSavedAt,
    thumbnail: v1.thumbnail,
    libraryCategory,
    displayCategoryLabel: displayLabel,
    displayKeywords,
    executionStatus,
    visitCount,
    lastVisitedAt,
    nextPlannedForDate: planned?.value ?? null,
  };
};

const parseListValue = (value: unknown, includeUserConfirmed = false, includeMapSaved = false): SavedPlaceCardLibraryListV2Response => {
  const root = exactObject(value, "list", [
    "schemaVersion",
    "query",
    "counts",
    "items",
    "page",
  ]);
  literal(
    root["schemaVersion"],
    includeMapSaved ? "pinpop-saved-place-card-list.v4" : includeUserConfirmed ? "pinpop-saved-place-card-list.v3" : SAVED_PLACE_CARD_LIBRARY_LIST_V2_SCHEMA_VERSION,
    "list.schemaVersion",
  );
  const queryValue = exactObject(root["query"], "list.query", [
    "category",
    "execution",
    "timeZone",
    "weekStart",
    "weekEndExclusive",
  ]);
  const category = enumValue<SavedPlaceCardLibraryQueryCategory>(
    queryValue["category"],
    SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES,
    "list.query.category",
  );
  const execution = enumValue<SavedPlaceCardLibraryExecutionFilter>(
    queryValue["execution"],
    SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS,
    "list.query.execution",
  );
  literal(
    queryValue["timeZone"],
    SAVED_PLACE_CARD_LIBRARY_TIME_ZONE,
    "list.query.timeZone",
  );
  const weekStart = canonicalDate(queryValue["weekStart"], "list.query.weekStart");
  const weekEnd = canonicalDate(
    queryValue["weekEndExclusive"],
    "list.query.weekEndExclusive",
  );
  if (!isMonday(weekStart.epochDay) || weekEnd.epochDay !== weekStart.epochDay + 7) {
    return failSavedPlaceCardLibraryV2Contract(
      "list query week must be a Monday-based seven-day interval",
    );
  }

  const countsValue = exactObject(root["counts"], "list.counts", [
    "total",
    "pending",
    "thisWeek",
    "visited",
  ]);
  const pending = safeNonnegativeInteger(countsValue["pending"], "list.counts.pending");
  const thisWeek = safeNonnegativeInteger(countsValue["thisWeek"], "list.counts.thisWeek");
  const visited = safeNonnegativeInteger(countsValue["visited"], "list.counts.visited");
  const total = safeNonnegativeInteger(countsValue["total"], "list.counts.total");
  if (pending + thisWeek + visited !== total || !Number.isSafeInteger(total)) {
    return failSavedPlaceCardLibraryV2Contract(
      "list.counts.total must equal the safe status sum",
    );
  }

  if (!Array.isArray(root["items"])) {
    return failSavedPlaceCardLibraryV2Contract("list.items must be an array");
  }
  const items = Array.from(root["items"], (entry, index) => parseItem(
    entry,
    index,
    category,
    execution,
    weekStart.epochDay,
    weekEnd.epochDay,
    includeUserConfirmed,
    includeMapSaved,
  ));
  const returnedStatusCounts = {
    pending: items.filter((item) => item.executionStatus === "PENDING").length,
    thisWeek: items.filter((item) => item.executionStatus === "THIS_WEEK").length,
    visited: items.filter((item) => item.executionStatus === "VISITED").length,
  };
  if (
    items.length > total ||
    returnedStatusCounts.pending > pending ||
    returnedStatusCounts.thisWeek > thisWeek ||
    returnedStatusCounts.visited > visited
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      "list counts cannot be smaller than returned status membership",
    );
  }

  const pageValue = exactObject(root["page"], "list.page", ["limit", "nextCursor"]);
  const limit = pageValue["limit"];
  if (
    typeof limit !== "number" ||
    !Number.isInteger(limit) ||
    Object.is(limit, -0) ||
    limit < 1 ||
    limit > SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_LIMIT
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      "list.page.limit is outside the closed contract",
    );
  }
  if (items.length > limit) {
    return failSavedPlaceCardLibraryV2Contract("list.items exceeds the page limit");
  }
  if (new Set(items.map((item) => item.cardId)).size !== items.length) {
    return failSavedPlaceCardLibraryV2Contract("list.items contains duplicate cards");
  }
  for (let index = 1; index < items.length; index += 1) {
    const previous = items[index - 1];
    const current = items[index];
    if (
      previous === undefined ||
      current === undefined ||
      previous.lastSavedAt < current.lastSavedAt ||
      (previous.lastSavedAt === current.lastSavedAt && previous.cardId < current.cardId)
    ) {
      return failSavedPlaceCardLibraryV2Contract(
        "list.items is not in descending keyset order",
      );
    }
  }
  const nextCursor = pageValue["nextCursor"] === null
    ? null
    : validateSavedPlaceCardLibraryCursorV2(
      pageValue["nextCursor"],
      "list.page.nextCursor",
    );
  if (nextCursor !== null && items.length !== limit) {
    return failSavedPlaceCardLibraryV2Contract(
      "list.page.nextCursor requires a full returned page",
    );
  }

  return {
    schemaVersion: includeMapSaved ? "pinpop-saved-place-card-list.v4" : includeUserConfirmed ? "pinpop-saved-place-card-list.v3" : SAVED_PLACE_CARD_LIBRARY_LIST_V2_SCHEMA_VERSION,
    query: {
      category,
      execution,
      timeZone: SAVED_PLACE_CARD_LIBRARY_TIME_ZONE,
      weekStart: weekStart.value,
      weekEndExclusive: weekEnd.value,
    },
    counts: { total, pending, thisWeek, visited },
    items,
    page: { limit, nextCursor },
  };
};

const parseProblemValue = (
  value: unknown,
  observedStatus: number,
): SavedPlaceCardLibraryProblem => {
  const root = exactObject(value, "problem", [
    "type",
    "title",
    "status",
    "code",
    "retryable",
  ]);
  const code = enumValue<SavedPlaceCardLibraryProblemCode>(
    root["code"],
    SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES,
    "problem.code",
  );
  const status = SAVED_PLACE_CARD_LIBRARY_PROBLEM_STATUS[code];
  if (
    observedStatus !== status ||
    root["status"] !== status ||
    root["retryable"] !== SAVED_PLACE_CARD_LIBRARY_PROBLEM_RETRYABLE[code]
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      "problem observed-status/code/retryable tuple is invalid",
    );
  }
  return {
    type: literal(root["type"], SAVED_PLACE_CARD_LIBRARY_PROBLEM_TYPE, "problem.type"),
    title: literal(root["title"], SAVED_PLACE_CARD_LIBRARY_PROBLEM_TITLE, "problem.title"),
    status,
    code,
    retryable: SAVED_PLACE_CARD_LIBRARY_PROBLEM_RETRYABLE[code],
  };
};

const decodeUtf8Fatal = (bytes: Uint8Array, maximum: number, label: string): string => {
  if (!(bytes instanceof Uint8Array) || bytes.length > maximum) {
    return failSavedPlaceCardLibraryV2Contract(`${label} exceeds its raw byte cap`);
  }
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return failSavedPlaceCardLibraryV2Contract(`${label} must not contain a UTF-8 BOM`);
  }
  let output = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return failSavedPlaceCardLibraryV2Contract(`${label} is not valid UTF-8`);
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) {
      return failSavedPlaceCardLibraryV2Contract(`${label} is not valid UTF-8`);
    }
    if (first <= 0x7f) {
      output += String.fromCharCode(first);
      index += 1;
    } else if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      output += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
    } else if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if ((first === 0xe0 && second < 0xa0) || (first === 0xed && second > 0x9f)) {
        return failSavedPlaceCardLibraryV2Contract(`${label} is not valid UTF-8`);
      }
      output += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
    } else if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if ((first === 0xf0 && second < 0x90) || (first === 0xf4 && second > 0x8f)) {
        return failSavedPlaceCardLibraryV2Contract(`${label} is not valid UTF-8`);
      }
      output += String.fromCodePoint(
        ((first & 0x07) << 18) |
        ((second & 0x3f) << 12) |
        ((third & 0x3f) << 6) |
        (fourth & 0x3f),
      );
      index += 4;
    } else {
      return failSavedPlaceCardLibraryV2Contract(`${label} is not valid UTF-8`);
    }
  }
  return output;
};

const jsonString = (
  text: string,
  open: number,
): Readonly<{ value: string; next: number }> => {
  let index = open + 1;
  while (index < text.length) {
    if (text[index] === '"') {
      const token = text.slice(open, index + 1);
      try {
        return { value: JSON.parse(token) as string, next: index + 1 };
      } catch {
        return failSavedPlaceCardLibraryV2Contract(
          "JSON contains an invalid string token",
        );
      }
    }
    if (text[index] === "\\") index += 1;
    index += 1;
  }
  return failSavedPlaceCardLibraryV2Contract(
    "JSON contains an unterminated string token",
  );
};

const rejectDuplicateMembers = (text: string): void => {
  interface Frame {
    readonly object: boolean;
    readonly members: Set<string>;
    expectMember: boolean;
  }
  const stack: Frame[] = [];
  let index = 0;
  while (index < text.length) {
    const character = text[index];
    if (character === '"') {
      const parsed = jsonString(text, index);
      const frame = stack.at(-1);
      if (frame?.object === true && frame.expectMember) {
        if (frame.members.has(parsed.value)) {
          return failSavedPlaceCardLibraryV2Contract(
            "JSON contains a duplicate object member",
          );
        }
        frame.members.add(parsed.value);
      }
      index = parsed.next;
      continue;
    }
    if (character === "{" || character === "[") {
      stack.push({
        object: character === "{",
        members: new Set<string>(),
        expectMember: character === "{",
      });
    } else if (character === "}" || character === "]") stack.pop();
    else if (character === ":") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = false;
    } else if (character === ",") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = frame.object;
    }
    index += 1;
  }
};

const decodeJson = (bytes: Uint8Array, maximum: number, label: string): unknown => {
  const text = decodeUtf8Fatal(bytes, maximum, label);
  let parsed: unknown;
  try {
    parsed = JSON.parse(text) as unknown;
  } catch {
    return failSavedPlaceCardLibraryV2Contract(`${label} is not one JSON document`);
  }
  rejectDuplicateMembers(text);
  return parsed;
};

const encodeCanonical = (
  value: SavedPlaceCardLibraryListV2Response | SavedPlaceCardLibraryProblem,
  maximum: number,
  label: string,
): Uint8Array => {
  const bytes = Uint8Array.from(utf8Bytes(JSON.stringify(value), label));
  if (bytes.length > maximum) {
    return failSavedPlaceCardLibraryV2Contract(`${label} exceeds its raw byte cap`);
  }
  return bytes;
};

const equalBytes = (left: Uint8Array, right: Uint8Array): boolean =>
  left.length === right.length && left.every((byte, index) => byte === right[index]);

export const encodeSavedPlaceCardLibraryListV2Response = (
  value: SavedPlaceCardLibraryListV2Response,
): Uint8Array => encodeCanonical(
  parseListValue(value),
  SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES,
  "list response",
);

export const parseSavedPlaceCardLibraryListV2Response = (
  bytes: Uint8Array,
  observedStatus = 200,
  includeUserConfirmed = false, includeMapSaved = false,
): SavedPlaceCardLibraryListV2Response => {
  if (observedStatus !== 200) {
    return failSavedPlaceCardLibraryV2Contract(
      "list response is valid only for observed HTTP 200",
    );
  }
  const parsed = parseListValue(decodeJson(
    bytes,
    SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES,
    "list response",
  ), includeUserConfirmed, includeMapSaved);
  if (!equalBytes(
    bytes,
    encodeCanonical(parsed, SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES, "list response"),
  )) {
    return failSavedPlaceCardLibraryV2Contract(
      "list response is not canonical JSON",
    );
  }
  return parsed;
};

export const encodeSavedPlaceCardLibraryV2Problem = (
  value: SavedPlaceCardLibraryProblem,
): Uint8Array => encodeCanonical(
  parseProblemValue(value, value.status),
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_MAX_BYTES,
  "problem response",
);

export const parseSavedPlaceCardLibraryV2Problem = (
  bytes: Uint8Array,
  observedStatus: number,
): SavedPlaceCardLibraryProblem => {
  const parsed = parseProblemValue(
    decodeJson(bytes, SAVED_PLACE_CARD_LIBRARY_PROBLEM_MAX_BYTES, "problem response"),
    observedStatus,
  );
  if (!equalBytes(
    bytes,
    encodeCanonical(parsed, SAVED_PLACE_CARD_LIBRARY_PROBLEM_MAX_BYTES, "problem response"),
  )) {
    return failSavedPlaceCardLibraryV2Contract(
      "problem response is not canonical JSON",
    );
  }
  return parsed;
};
