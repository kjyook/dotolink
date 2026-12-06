import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES,
  SAVED_PLACE_CARD_LIBRARY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES,
  SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES,
  SavedPlaceCardLibraryV2ContractViolation,
  buildSavedPlaceCardLibraryQueryV2,
  encodeSavedPlaceCardLibraryListV2Response,
  encodeSavedPlaceCardLibraryV2Problem,
  normalizeSavedPlaceCardLibrarySearchV1,
  parseSavedPlaceCardLibraryListV2Response,
  parseSavedPlaceCardLibraryV2Problem,
  utf8Bytes,
  validateSavedPlaceCardLibraryCursorV2,
  type SavedPlaceCardLibraryDisplayKeywords,
  type SavedPlaceCardLibraryListV2Response,
  type SavedPlaceCardLibraryProblem,
} from "./index";

type JsonObject = Record<string, any>;

const FIXTURES = new URL("./fixtures/", import.meta.url);
const raw = (name: string): string =>
  readFileSync(new URL(name, FIXTURES), { encoding: "utf8" }).trimEnd();
const canonicalBytes = (name: string): Uint8Array =>
  Uint8Array.from(utf8Bytes(raw(name), "canonical fixture"));
const fixture = (name: string): JsonObject => JSON.parse(raw(name)) as JsonObject;
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const encoded = (value: unknown): Uint8Array =>
  Uint8Array.from(utf8Bytes(JSON.stringify(value), "test fixture"));

const CURSOR =
  "ppcq2.k1.AAECAwQFBgcICQoL.M94BDcZN17270f44QhxaRW0nNnVZZ-v8eU9j2YzRB2gUhGkLM0QQn7FATNe_BY_c47TdcVvWBkSNlszizg";
const ZERO_NONCE_12_BYTES = "A".repeat(16);
const ZERO_CIPHERTEXT_AND_TAG_61_BYTES = "A".repeat(82);
const cursorEnvelope = (
  nonce = ZERO_NONCE_12_BYTES,
  ciphertextAndTag = ZERO_CIPHERTEXT_AND_TAG_61_BYTES,
  kid = "k1",
): string => `ppcq2.${kid}.${nonce}.${ciphertextAndTag}`;

describe("saved-place library v2 normalizer and query builder", () => {
  it("implements the exact NFKC, ASCII-fold and whitespace policy", () => {
    expect(normalizeSavedPlaceCardLibrarySearchV1("ＡＢＣ　카페"))
      .toBe("abc 카페");
    expect(normalizeSavedPlaceCardLibrarySearchV1("Straße")).toBe("straße");
    expect(normalizeSavedPlaceCardLibrarySearchV1("가")).toBe("가");

    const whitespace = [
      ...Array.from({ length: 5 }, (_, index) => String.fromCodePoint(0x0009 + index)),
      ...Array.from({ length: 5 }, (_, index) => String.fromCodePoint(0x001c + index)),
      "\u0085", "\u00a0", "\u1680",
      ...Array.from({ length: 11 }, (_, index) => String.fromCodePoint(0x2000 + index)),
      "\u2028", "\u2029", "\u202f", "\u205f", "\u3000", "\ufeff",
    ].join("");
    expect(normalizeSavedPlaceCardLibrarySearchV1(`${whitespace}A${whitespace}B${whitespace}`))
      .toBe("a b");
    expect(normalizeSavedPlaceCardLibrarySearchV1("A\u200bB")).toBe("a\u200bb");
  });

  it("emits only ordered RFC3986 query components and preserves literals", () => {
    expect(buildSavedPlaceCardLibraryQueryV2({})).toBe("");
    expect(buildSavedPlaceCardLibraryQueryV2({
      limit: 20,
      cursor: CURSOR,
      execution: "THIS_WEEK",
      category: "CAFE",
      q: "  ＡＢＣ　카페 %_/\\  ",
    })).toBe(
      `q=abc%20%EC%B9%B4%ED%8E%98%20%25_%2F%5C&category=CAFE&execution=THIS_WEEK&cursor=${CURSOR}&limit=20`,
    );
    expect(buildSavedPlaceCardLibraryQueryV2({
      q: null,
      category: undefined,
      execution: "ALL",
      limit: null,
    })).toBe("execution=ALL");
  });

  it("emits every closed filter and each optional member independently", () => {
    for (const category of SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES) {
      expect(buildSavedPlaceCardLibraryQueryV2({ category }))
        .toBe(`category=${category}`);
    }
    for (const execution of SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS) {
      expect(buildSavedPlaceCardLibraryQueryV2({ execution }))
        .toBe(`execution=${execution}`);
    }
    expect(buildSavedPlaceCardLibraryQueryV2({ q: "카페" }))
      .toBe("q=%EC%B9%B4%ED%8E%98");
    expect(buildSavedPlaceCardLibraryQueryV2({ cursor: CURSOR }))
      .toBe(`cursor=${CURSOR}`);
    expect(buildSavedPlaceCardLibraryQueryV2({ limit: 1 })).toBe("limit=1");
  });

  it("rejects every noncanonical input type, key, value and cursor envelope", () => {
    const withGetter = {} as { q?: string };
    Object.defineProperty(withGetter, "q", { get: () => "카페" });
    const withSymbol = { [Symbol("q")]: "카페" };
    for (const hostile of [
      null,
      [],
      "query",
      { unknown: "private" },
      withGetter,
      withSymbol,
      { q: "a" },
      { q: "　\t" },
      { q: "x".repeat(65) },
      { q: "😀".repeat(65) },
      { q: "\ud800x" },
      { q: "\0x" },
      { category: "OTHER" },
      { category: "cafe" },
      { execution: "DONE" },
      { cursor: "ppcq2.k1.bad.bad" },
      { limit: -0 },
      { limit: 0 },
      { limit: 1.5 },
      { limit: 51 },
    ]) {
      expect(
        () => buildSavedPlaceCardLibraryQueryV2(hostile as never),
        JSON.stringify(hostile),
      ).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
    expect(validateSavedPlaceCardLibraryCursorV2(CURSOR)).toBe(CURSOR);
    expect(buildSavedPlaceCardLibraryQueryV2({ q: "😀".repeat(64) }))
      .toMatch(/^q=(?:%[0-9A-F]{2})+$/);
  });

  it("fixes exact cursor segment lengths, canonical Base64url and the byte cap", () => {
    expect(validateSavedPlaceCardLibraryCursorV2(cursorEnvelope()))
      .toBe(cursorEnvelope());
    expect(validateSavedPlaceCardLibraryCursorV2(
      cursorEnvelope(undefined, undefined, "k".repeat(32)),
    )).toBe(cursorEnvelope(undefined, undefined, "k".repeat(32)));

    for (const hostile of [
      cursorEnvelope("A".repeat(15)),
      cursorEnvelope("A".repeat(18)),
      cursorEnvelope(undefined, "A".repeat(80)),
      cursorEnvelope(undefined, "A".repeat(83)),
      cursorEnvelope(`${ZERO_NONCE_12_BYTES}=`),
      cursorEnvelope(undefined, `${"A".repeat(81)}B`),
      cursorEnvelope(undefined, undefined, "k".repeat(33)),
      "x".repeat(513),
    ]) {
      expect(() => validateSavedPlaceCardLibraryCursorV2(hostile))
        .toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
  });
});

describe("saved-place library v2 canonical response contract", () => {
  it("accepts and byte-round-trips the canonical list fixture", () => {
    const parsed = parseSavedPlaceCardLibraryListV2Response(
      canonicalBytes("list-v2-valid.json"),
      200,
    );
    expect(parsed.schemaVersion).toBe("pinpop-saved-place-card-list.v2");
    expect(parsed.items[0]?.displayKeywords).toEqual([
      "딸기 라떼",
      "주차 가능",
      "1인 15000원",
    ]);
    expect([...encodeSavedPlaceCardLibraryListV2Response(parsed)])
      .toEqual([...canonicalBytes("list-v2-valid.json")]);
  });

  it("keeps V5-only, V6-only and mixed keywords on one source-opaque wire", () => {
    const keywordCases: readonly SavedPlaceCardLibraryDisplayKeywords[] = [
      ["연남동", "데이트", "딸기 라떼"],
      ["주차 가능", "딸기 라떼", "1인 15000원"],
      ["딸기 라떼", "연남동", "데이트"],
      ["같음", "같음"],
      [],
    ];
    for (const displayKeywords of keywordCases) {
      const value = fixture("list-v2-valid.json");
      value["items"][0]["displayKeywords"] = displayKeywords;
      const parsed = parseSavedPlaceCardLibraryListV2Response(encoded(value), 200);
      expect(parsed.items[0]?.displayKeywords).toEqual(displayKeywords);
      expect("keywordSource" in (parsed.items[0] ?? {})).toBe(false);
      expect("keywordStatus" in (parsed.items[0] ?? {})).toBe(false);
    }
  });

  it("accepts every closed category and execution projection", () => {
    const categoryCases = [
      ["CAFE", "음식점 > 카페", "CE7", "카페", "카페"],
      ["FOOD", "음식점 > 한식", "FD6", "음식점", "한식"],
      ["EXHIBITION", "문화시설 > 미술관", "CT1", "문화시설", "미술관"],
      ["POPUP", "쇼핑 > 팝업스토어", "SW8", "쇼핑", "팝업스토어"],
      ["OTHER", "관광 > 공원", "AT4", "관광명소", "공원"],
    ] as const;
    for (const [libraryCategory, name, groupCode, groupName, label] of categoryCases) {
      const value = fixture("list-v2-valid.json");
      value["items"][0]["category"] = {
        displayLabel: groupName,
        name,
        groupCode,
        groupName,
      };
      value["items"][0]["libraryCategory"] = libraryCategory;
      value["items"][0]["displayCategoryLabel"] = label;
      expect(parseSavedPlaceCardLibraryListV2Response(encoded(value), 200)
        .items[0]).toMatchObject({ libraryCategory, displayCategoryLabel: label });
    }

    const executionCases = [
      ["PENDING", 0, null, null],
      ["THIS_WEEK", 2, "2026-09-01T03:04:05.000000Z", "2026-09-09"],
      ["VISITED", 2, "2026-09-01T03:04:05.000000Z", null],
    ] as const;
    for (const [executionStatus, visitCount, lastVisitedAt, nextPlannedForDate]
      of executionCases) {
      const value = fixture("list-v2-valid.json");
      Object.assign(value["items"][0], {
        executionStatus,
        visitCount,
        lastVisitedAt,
        nextPlannedForDate,
      });
      expect(parseSavedPlaceCardLibraryListV2Response(encoded(value), 200)
        .items[0]).toMatchObject({ executionStatus, visitCount });
    }
  });

  it("accepts empty pagination and a full page with a nonnull cursor", () => {
    const empty = fixture("list-v2-valid.json");
    empty["items"] = [];
    expect(parseSavedPlaceCardLibraryListV2Response(encoded(empty), 200))
      .toMatchObject({ items: [], page: { limit: 20, nextCursor: null } });

    const full = fixture("list-v2-valid.json");
    full["page"] = { limit: 1, nextCursor: CURSOR };
    const parsed = parseSavedPlaceCardLibraryListV2Response(encoded(full), 200);
    expect(parsed.items).toHaveLength(1);
    expect(parsed.page).toEqual({ limit: 1, nextCursor: CURSOR });
    expect([...encodeSavedPlaceCardLibraryListV2Response(parsed)])
      .toEqual([...encoded(full)]);
  });

  it("closes all four list-v2 problem tuples against observed status", () => {
    const fixtureByCode = {
      PLACE_CARD_QUERY_INVALID: "problem-query-invalid.json",
      PLACE_CARD_CURSOR_INVALID: "problem-cursor-invalid.json",
      PLACE_CARD_TEMPORARILY_UNAVAILABLE: "problem-unavailable.json",
      PLACE_CARD_INTERNAL_ERROR: "problem-internal.json",
    } as const;
    for (const code of SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES) {
      const observed = SAVED_PLACE_CARD_LIBRARY_PROBLEM_STATUS[code];
      expect(parseSavedPlaceCardLibraryV2Problem(
        canonicalBytes(fixtureByCode[code]),
        observed,
      )).toMatchObject({ code, status: observed });
      expect([
        ...encodeSavedPlaceCardLibraryV2Problem(
          fixture(fixtureByCode[code]) as SavedPlaceCardLibraryProblem,
        ),
      ]).toEqual([...canonicalBytes(fixtureByCode[code])]);
      expect(() => parseSavedPlaceCardLibraryV2Problem(
        canonicalBytes(fixtureByCode[code]),
        observed === 400 ? 500 : 400,
      )).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
  });

  it("rejects semantic drift across category, execution, counts and pagination", () => {
    const cases: JsonObject[] = [];

    const badCount = fixture("list-v2-valid.json");
    badCount["counts"]["total"] = 4;
    cases.push(badCount);

    const badCategory = fixture("list-v2-valid.json");
    badCategory["items"][0]["libraryCategory"] = "FOOD";
    cases.push(badCategory);

    const badLabel = fixture("list-v2-valid.json");
    badLabel["items"][0]["displayCategoryLabel"] = "맛집";
    cases.push(badLabel);

    const filteredCategory = fixture("list-v2-valid.json");
    filteredCategory["query"]["category"] = "FOOD";
    cases.push(filteredCategory);

    const filteredExecution = fixture("list-v2-valid.json");
    filteredExecution["query"]["execution"] = "VISITED";
    cases.push(filteredExecution);

    const keywords = fixture("list-v2-valid.json");
    keywords["items"][0]["displayKeywords"] = ["1", "2", "3", "4"];
    cases.push(keywords);

    const emptyKeyword = fixture("list-v2-valid.json");
    emptyKeyword["items"][0]["displayKeywords"] = ["　"];
    cases.push(emptyKeyword);

    const longKeyword = fixture("list-v2-valid.json");
    longKeyword["items"][0]["displayKeywords"] = ["x".repeat(65)];
    cases.push(longKeyword);

    const visit = fixture("list-v2-valid.json");
    visit["items"][0]["visitCount"] = 0;
    cases.push(visit);

    const statusCount = fixture("list-v2-valid.json");
    statusCount["counts"] = { total: 1, pending: 1, thisWeek: 0, visited: 0 };
    cases.push(statusCount);

    const plan = fixture("list-v2-valid.json");
    plan["items"][0]["nextPlannedForDate"] = "2026-09-15";
    cases.push(plan);

    const week = fixture("list-v2-valid.json");
    week["query"]["weekStart"] = "2026-09-08";
    cases.push(week);

    const cursor = fixture("list-v2-valid.json");
    cursor["page"]["nextCursor"] = CURSOR;
    cases.push(cursor);

    const timestamp = fixture("list-v2-valid.json");
    timestamp["items"][0]["lastVisitedAt"] = "2026-09-01T03:04:05Z";
    cases.push(timestamp);

    const second = clone(fixture("list-v2-valid.json")["items"][0]);
    second["cardId"] = "20000000-0000-4000-8000-000000000191";
    second["lastSavedAt"] = "2026-09-06T12:34:56.123000Z";
    const sort = fixture("list-v2-valid.json");
    sort["items"].push(second);
    cases.push(sort);

    const duplicate = fixture("list-v2-valid.json");
    duplicate["items"].push(clone(duplicate["items"][0]));
    cases.push(duplicate);

    for (const hostile of cases) {
      expect(
        () => parseSavedPlaceCardLibraryListV2Response(encoded(hostile), 200),
      ).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
  });

  it("rejects hostile raw JSON, UTF-8 and body-cap variants", () => {
    const canonical = raw("list-v2-valid.json");
    const reordered = fixture("list-v2-valid.json");
    const reorderedRaw = JSON.stringify({
      query: reordered["query"],
      schemaVersion: reordered["schemaVersion"],
      counts: reordered["counts"],
      items: reordered["items"],
      page: reordered["page"],
    });
    const duplicate = canonical.replace(
      '"schemaVersion":',
      '"schemaVersion":"pinpop-saved-place-card-list.v2","schemaVersion":',
    );
    const alternateEscape = canonical.replace("핀팝", "\\ud540\\ud31d");
    const alternateNumber = canonical.replace('"limit":20', '"limit":20.0');
    const unknown = canonical.replace(
      '"schemaVersion":"pinpop-saved-place-card-list.v2",',
      '"schemaVersion":"pinpop-saved-place-card-list.v2","ownerId":"private",',
    );
    const escapedMemberName = canonical.replace(
      '"schemaVersion"',
      '"\\u0073chemaVersion"',
    );
    const badUuid = fixture("list-v2-valid.json");
    badUuid["items"][0]["cardId"] = "NOT-A-UUID";

    for (const hostile of [
      Uint8Array.from(utf8Bytes(reorderedRaw, "hostile")),
      Uint8Array.from(utf8Bytes(duplicate, "hostile")),
      Uint8Array.from(utf8Bytes(unknown, "hostile")),
      Uint8Array.from(utf8Bytes(` ${canonical}`, "hostile")),
      Uint8Array.from(utf8Bytes(`${canonical}\n`, "hostile")),
      Uint8Array.from(utf8Bytes(alternateEscape, "hostile")),
      Uint8Array.from(utf8Bytes(alternateNumber, "hostile")),
      Uint8Array.from(utf8Bytes(escapedMemberName, "hostile")),
      encoded(badUuid),
      new Uint8Array([0xff]),
      new Uint8Array([0xef, 0xbb, 0xbf, ...canonicalBytes("list-v2-valid.json")]),
      new Uint8Array(SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES + 1),
    ]) {
      expect(() => parseSavedPlaceCardLibraryListV2Response(hostile, 200))
        .toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
    expect(() => parseSavedPlaceCardLibraryListV2Response(
      canonicalBytes("list-v2-valid.json"),
      201,
    )).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    expect(() => parseSavedPlaceCardLibraryV2Problem(
      new Uint8Array(4_097),
      400,
    )).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
  });

  it("uses the exact canonical control-string escaping", () => {
    const value = fixture("list-v2-valid.json");
    value["items"][0]["displayKeywords"] = ["A\b\t\n\f\r\u0001\"\\/"];
    const bytes = encodeSavedPlaceCardLibraryListV2Response(
      value as SavedPlaceCardLibraryListV2Response,
    );
    const text = String.fromCodePoint(...bytes);
    expect(text).toContain('"A\\b\\t\\n\\f\\r\\u0001\\"\\\\/"');
    expect(parseSavedPlaceCardLibraryListV2Response(bytes, 200)
      .items[0]?.displayKeywords).toEqual(["A\b\t\n\f\r\u0001\"\\/"]);
  });

  it("rejects hostile problem JSON and the removed collection 404 tuple", () => {
    const canonical = raw("problem-query-invalid.json");
    const problem = fixture("problem-query-invalid.json");
    const hostileValues: JsonObject[] = [];
    for (const [key, value] of [
      ["type", "https://pinpop.example/problems/other"],
      ["title", "Other title"],
      ["status", 500],
      ["code", "PLACE_CARD_NOT_FOUND"],
      ["retryable", true],
    ] as const) {
      const hostile = clone(problem);
      hostile[key] = value;
      hostileValues.push(hostile);
    }
    const reordered = JSON.stringify({
      title: problem["title"],
      type: problem["type"],
      status: problem["status"],
      code: problem["code"],
      retryable: problem["retryable"],
    });
    const duplicate = canonical.replace(
      '"type":',
      '"type":"https://pinpop.example/problems/saved-place-card-query","type":',
    );
    const unknown = canonical.replace('"type":', '"detail":"private","type":');
    const alternateEscape = canonical.replace("Saved", "\\u0053aved");
    const alternateNumber = canonical.replace('"status":400', '"status":400.0');
    for (const bytes of [
      ...hostileValues.map(encoded),
      encoded({ ...problem, ownerId: "private" }),
      Uint8Array.from(utf8Bytes(reordered, "hostile problem")),
      Uint8Array.from(utf8Bytes(duplicate, "hostile problem")),
      Uint8Array.from(utf8Bytes(unknown, "hostile problem")),
      Uint8Array.from(utf8Bytes(` ${canonical}`, "hostile problem")),
      Uint8Array.from(utf8Bytes(`${canonical}\n`, "hostile problem")),
      Uint8Array.from(utf8Bytes(alternateEscape, "hostile problem")),
      Uint8Array.from(utf8Bytes(alternateNumber, "hostile problem")),
      new Uint8Array([0xff]),
      new Uint8Array([0xef, 0xbb, 0xbf, ...canonicalBytes("problem-query-invalid.json")]),
    ]) {
      expect(() => parseSavedPlaceCardLibraryV2Problem(bytes, 400))
        .toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
  });

  it("keeps the hostile manifest unique and executable by the suite", () => {
    const manifest = fixture("list-v2-hostile-cases.json");
    const cases = manifest["cases"] as string[];
    expect(manifest["schemaVersion"])
      .toBe("pinpop-saved-place-card-list-v2-hostile-corpus.v1");
    expect(new Set(cases).size).toBe(cases.length);
    expect(cases.length).toBeGreaterThanOrEqual(20);

    const canonical = raw("list-v2-valid.json");
    const changed = (mutate: (value: JsonObject) => void): Uint8Array => {
      const value = fixture("list-v2-valid.json");
      mutate(value);
      return encoded(value);
    };
    const sortedSecond = clone(fixture("list-v2-valid.json")["items"][0]);
    sortedSecond["cardId"] = "20000000-0000-4000-8000-000000000191";
    sortedSecond["lastSavedAt"] = "2026-09-06T12:34:56.123000Z";
    const duplicateSecond = clone(fixture("list-v2-valid.json")["items"][0]);
    const hostileByName: Readonly<Record<string, Uint8Array>> = {
      ROOT_REORDERED: Uint8Array.from(utf8Bytes(JSON.stringify({
        query: fixture("list-v2-valid.json")["query"],
        schemaVersion: "pinpop-saved-place-card-list.v2",
        counts: fixture("list-v2-valid.json")["counts"],
        items: fixture("list-v2-valid.json")["items"],
        page: fixture("list-v2-valid.json")["page"],
      }), "hostile")),
      ROOT_UNKNOWN: Uint8Array.from(utf8Bytes(canonical.replace(
        '"schemaVersion":',
        '"ownerId":"private","schemaVersion":',
      ), "hostile")),
      ROOT_DUPLICATE: Uint8Array.from(utf8Bytes(canonical.replace(
        '"schemaVersion":',
        '"schemaVersion":"pinpop-saved-place-card-list.v2","schemaVersion":',
      ), "hostile")),
      ESCAPED_MEMBER_NAME: Uint8Array.from(utf8Bytes(canonical.replace(
        '"schemaVersion"',
        '"\\u0073chemaVersion"',
      ), "hostile")),
      NONCANONICAL_WHITESPACE: Uint8Array.from(utf8Bytes(` ${canonical}`, "hostile")),
      NONCANONICAL_ESCAPE: Uint8Array.from(utf8Bytes(
        canonical.replace("핀팝", "\\ud540\\ud31d"),
        "hostile",
      )),
      NONCANONICAL_NUMBER: Uint8Array.from(utf8Bytes(
        canonical.replace('"limit":20', '"limit":20.0'),
        "hostile",
      )),
      BAD_SCHEMA: changed((value) => {
        value["schemaVersion"] = "pinpop-saved-place-card-list.v1";
      }),
      BAD_UUID: changed((value) => {
        value["items"][0]["cardId"] = "NOT-A-UUID";
      }),
      BAD_WEEK: changed((value) => {
        value["query"]["weekStart"] = "2026-09-08";
      }),
      BAD_COUNT_SUM: changed((value) => {
        value["counts"]["total"] = 4;
      }),
      BAD_CATEGORY_POLICY: changed((value) => {
        value["items"][0]["libraryCategory"] = "FOOD";
      }),
      BAD_DISPLAY_LABEL: changed((value) => {
        value["items"][0]["displayCategoryLabel"] = "맛집";
      }),
      BAD_CATEGORY_FILTER: changed((value) => {
        value["query"]["category"] = "FOOD";
      }),
      BAD_KEYWORD_CARDINALITY: changed((value) => {
        value["items"][0]["displayKeywords"] = ["1", "2", "3", "4"];
      }),
      BAD_KEYWORD_EMPTY: changed((value) => {
        value["items"][0]["displayKeywords"] = ["　"];
      }),
      BAD_EXECUTION_FILTER: changed((value) => {
        value["query"]["execution"] = "VISITED";
      }),
      BAD_VISIT_TUPLE: changed((value) => {
        value["items"][0]["visitCount"] = 0;
      }),
      BAD_TIMESTAMP: changed((value) => {
        value["items"][0]["lastVisitedAt"] = "2026-09-01T03:04:05Z";
      }),
      BAD_DATE: changed((value) => {
        value["items"][0]["nextPlannedForDate"] = "2026-02-30";
      }),
      BAD_SORT: changed((value) => {
        value["counts"] = { total: 3, pending: 1, thisWeek: 2, visited: 0 };
        value["items"].push(sortedSecond);
      }),
      DUPLICATE_CARD: changed((value) => {
        value["counts"] = { total: 3, pending: 1, thisWeek: 2, visited: 0 };
        value["items"].push(duplicateSecond);
      }),
      BAD_CURSOR: changed((value) => {
        value["page"] = { limit: 1, nextCursor: "ppcq2.k1.bad.bad" };
      }),
      CURSOR_NONCE_11_BYTES: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope("A".repeat(15)),
        };
      }),
      CURSOR_NONCE_13_BYTES: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope("A".repeat(18)),
        };
      }),
      CURSOR_CIPHERTEXT_60_BYTES: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope(undefined, "A".repeat(80)),
        };
      }),
      CURSOR_CIPHERTEXT_62_BYTES: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope(undefined, "A".repeat(83)),
        };
      }),
      CURSOR_PADDING: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope(`${ZERO_NONCE_12_BYTES}=`),
        };
      }),
      CURSOR_RESIDUAL_BITS: changed((value) => {
        value["page"] = {
          limit: 1,
          nextCursor: cursorEnvelope(undefined, `${"A".repeat(81)}B`),
        };
      }),
      CURSOR_CAP_PLUS_ONE: changed((value) => {
        value["page"] = { limit: 1, nextCursor: "x".repeat(513) };
      }),
      PARTIAL_PAGE_CURSOR: changed((value) => {
        value["page"]["nextCursor"] = CURSOR;
      }),
      INVALID_UTF8: new Uint8Array([0xff]),
      UTF8_BOM: new Uint8Array([
        0xef, 0xbb, 0xbf, ...canonicalBytes("list-v2-valid.json"),
      ]),
      SUCCESS_CAP_PLUS_ONE: new Uint8Array(
        SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES + 1,
      ),
    };
    expect(Object.keys(hostileByName)).toEqual(cases);
    for (const name of cases) {
      expect(
        () => parseSavedPlaceCardLibraryListV2Response(hostileByName[name]!, 200),
        name,
      ).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
    }
  });

  it("rejects unsafe typed values before encoding", () => {
    const value = fixture("list-v2-valid.json");
    value["counts"]["total"] = Number.MAX_SAFE_INTEGER + 1;
    expect(() => encodeSavedPlaceCardLibraryListV2Response(
      value as SavedPlaceCardLibraryListV2Response,
    )).toThrowError(SavedPlaceCardLibraryV2ContractViolation);

    const sparse = fixture("list-v2-valid.json");
    sparse["items"][0]["displayKeywords"] = Array(1);
    expect(() => encodeSavedPlaceCardLibraryListV2Response(
      sparse as SavedPlaceCardLibraryListV2Response,
    )).toThrowError(SavedPlaceCardLibraryV2ContractViolation);
  });
});
