import { describe, expect, it } from "vitest";

import * as shared from "./index";
import * as library from "@pinpop/shared/saved-place-library-ux";
import { utf8Bytes } from "./saved-place-card-query-v2";

const CARD = "19500000-0000-4000-8000-000000000001";
const CURSOR = `pplq1.k.${"A".repeat(16)}.${"A".repeat(103)}`;
const bytes = (value: string): Uint8Array =>
  Uint8Array.from(utf8Bytes(value, "test JSON"));

const response = () => ({
  schemaVersion: "pinpop-saved-place-library.v1",
  query: {
    category: "ALL",
    favoriteOnly: false,
    execution: "ALL",
    sort: "RECENT",
    timeZone: "Asia/Seoul",
    weekStart: "2026-09-07",
    weekEndExclusive: "2026-09-14",
  },
  library: { activeTotal: 1 },
  counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
  items: [
    {
      cardId: CARD,
      displayName: "핀팝 카페",
      region: {
        status: "AVAILABLE",
        code: "SEOUL",
        label: "서울",
        reason: null,
      },
      address: {
        displayLabel: "서울특별시 마포구 아주 긴 도로명 주소 195",
        road: "서울특별시 마포구 아주 긴 도로명 주소 195",
        lot: "서울 마포구 합정동 195",
      },
      category: {
        displayLabel: "카페",
        name: "음식점 > 카페",
        groupCode: "CE7",
        groupName: "카페",
      },
      lastSavedAt: "2026-09-10T03:04:05.123456Z",
      thumbnail: null,
      libraryCategory: "CAFE",
      displayCategoryLabel: "카페",
      displayKeywords: ["Ａ", "A"],
      executionStatus: "PENDING",
      visitCount: 0,
      lastVisitedAt: null,
      nextPlannedForDate: null,
      favorite: false,
      keywordCount: 2,
      hasAdditionalKeywords: false,
      revision: 1,
    },
  ],
  page: { limit: 20, nextCursor: null },
});

describe("saved-place library UX public contract", () => {
  it("publishes one root namespace and the exact package subpath", () => {
    expect(
      shared.savedPlaceLibraryUxContract.parseSavedPlaceLibraryResponse,
    ).toBe(library.parseSavedPlaceLibraryResponse);
    expect(shared.savedPlaceLibraryUxContract.SAVED_PLACE_LIBRARY_SCHEMA).toBe(
      "pinpop-saved-place-library.v1",
    );
    expect("parseSavedPlaceLibraryResponse" in shared).toBe(false);
  });

  it("builds the bounded canonical query, favorite body, paths and ETag", () => {
    expect(
      library.savedPlaceLibraryListPath({
        q: "  ＡＢＣ　카페 ",
        category: "CAFE",
        favoriteOnly: true,
        execution: "THIS_WEEK",
        sort: "NAME",
        cursor: CURSOR,
        limit: 50,
      }),
    ).toBe(
      "/api/v2/saved-place-library?q=abc%20%EC%B9%B4%ED%8E%98" +
        `&category=CAFE&favoriteOnly=true&execution=THIS_WEEK&sort=NAME&cursor=${CURSOR}&limit=50`,
    );
    expect(library.buildSavedPlaceLibraryFavoriteBody(false)).toBe(
      '{"favorite":false}',
    );
    expect(library.savedPlaceLibraryFavoritePath(CARD)).toBe(
      `/api/v2/saved-place-library/cards/${CARD}/favorite`,
    );
    expect(library.buildSavedPlaceLibraryEtag(CARD, 7)).toBe(
      `"pplc1.${CARD}.7"`,
    );
    expect(library.normalizeSavedPlaceLibrarySearch("  ＦＦ　카페 ")).toBe(
      "ff 카페",
    );
    expect(library.normalizeSavedPlaceLibrarySearch("ﬀ")).toBe("ff");
    expect(() => library.buildSavedPlaceLibraryQuery({ q: "한" })).toThrow();
    expect(() => library.buildSavedPlaceLibraryQuery({ q: "aa\0" })).toThrow();
    expect(() => library.buildSavedPlaceLibraryQuery({ limit: 51 })).toThrow();
    const accessor = {} as { q?: string };
    Object.defineProperty(accessor, "q", { get: () => "카페" });
    expect(() => library.buildSavedPlaceLibraryQuery(accessor)).toThrow();
    expect(() =>
      library.buildSavedPlaceLibraryQuery({
        cursor: `pplq1.k.${"A".repeat(16)}.${"A".repeat(102)}B`,
      }),
    ).toThrow();
  });

  it("strictly parses list keywords mutations and closed problems", () => {
    expect(
      library.parseSavedPlaceLibraryResponse(response()).items[0]?.address
        .displayLabel,
    ).toContain("아주 긴 도로명");
    expect(
      library.parseSavedPlaceLibraryKeywords({
        schemaVersion: "pinpop-saved-place-library-keywords.v1",
        cardId: CARD,
        totalCount: 2,
        keywords: ["Ａ", "A"],
      }).keywords,
    ).toEqual(["Ａ", "A"]);
    expect(
      library.parseSavedPlaceLibraryFavorite(
        {
          schemaVersion: "pinpop-saved-place-library-favorite.v1",
          cardId: CARD,
          favorite: true,
          revision: 2,
        },
        `"pplc1.${CARD}.2"`,
      ).favorite,
    ).toBe(true);
    expect(
      library.parseSavedPlaceLibraryRemoval(
        {
          schemaVersion: "pinpop-saved-place-library-removal.v1",
          cardId: CARD,
          storageState: "REMOVED",
          revision: 3,
        },
        `"pplc1.${CARD}.3"`,
      ).storageState,
    ).toBe("REMOVED");
    expect(
      library.parseSavedPlaceLibraryProblem(
        {
          type: "https://pinpop.example/problems/saved-place-library",
          title: "Saved place library request failed",
          status: 503,
          code: "SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE",
          retryable: true,
        },
        503,
      ).retryable,
    ).toBe(true);
  });

  it("rejects reordered members and count drift while preserving valid duplicate keywords", () => {
    const reordered = response();
    expect(() =>
      library.parseSavedPlaceLibraryResponse({
        query: reordered.query,
        schemaVersion: reordered.schemaVersion,
        library: reordered.library,
        counts: reordered.counts,
        items: reordered.items,
        page: reordered.page,
      }),
    ).toThrow();
    expect(
      library.parseSavedPlaceLibraryKeywords({
        schemaVersion: "pinpop-saved-place-library-keywords.v1",
        cardId: CARD,
        totalCount: 2,
        keywords: ["카페", "카페"],
      }).keywords,
    ).toEqual(["카페", "카페"]);
    expect(() =>
      library.parseSavedPlaceLibraryResponse({
        ...response(),
        counts: { total: 2, pending: 1, thisWeek: 0, visited: 0 },
      }),
    ).toThrow();
    const canonical = JSON.stringify(response());
    expect(library.decodeSavedPlaceLibraryJson(bytes(canonical))).toEqual(
      response(),
    );
    expect(() =>
      library.decodeSavedPlaceLibraryJson(bytes(` ${canonical}`)),
    ).toThrow();
    expect(() =>
      library.decodeSavedPlaceLibraryJson(
        bytes(canonical.replace("핀팝", "\\ud540\\ud31d")),
      ),
    ).toThrow();
  });

  it("accepts every keyword member order while preserving array order and duplicates", () => {
    const expected = {
      schemaVersion: "pinpop-saved-place-library-keywords.v1",
      cardId: CARD,
      totalCount: 3,
      keywords: ["데이트", "카페", "데이트"],
    };
    const permutations = (entries: [string, unknown][]): [string, unknown][][] =>
      entries.length === 0
        ? [[]]
        : entries.flatMap((entry, index) =>
            permutations(
              entries.filter((_, candidate) => candidate !== index),
            ).map((rest) => [entry, ...rest]),
          );
    const orders = permutations(Object.entries(expected));
    expect(orders).toHaveLength(24);
    for (const entries of orders) {
      const decoded = library.decodeSavedPlaceLibraryJson(
        bytes(JSON.stringify(Object.fromEntries(entries))),
      );
      expect(library.parseSavedPlaceLibraryKeywords(decoded)).toEqual(expected);
    }
    expect(
      library.parseSavedPlaceLibraryKeywords({
        keywords: [],
        totalCount: 0,
        cardId: CARD,
        schemaVersion: expected.schemaVersion,
      }).keywords,
    ).toEqual([]);
    expect(
      library.parseSavedPlaceLibraryKeywords({
        ...expected,
        totalCount: 50,
        keywords: Array.from({ length: 50 }, () => "가".repeat(21) + "a"),
      }).keywords,
    ).toHaveLength(50);
  });

  it("keeps keyword fields and values strict regardless of member order", () => {
    const valid = {
      keywords: ["카페"],
      totalCount: 1,
      cardId: CARD,
      schemaVersion: "pinpop-saved-place-library-keywords.v1",
    };
    for (const key of Object.keys(valid)) {
      const missing = Object.fromEntries(
        Object.entries(valid).filter(([field]) => field !== key),
      );
      expect(() => library.parseSavedPlaceLibraryKeywords(missing)).toThrow();
      expect(() =>
        library.parseSavedPlaceLibraryKeywords({ ...missing, unexpected: null }),
      ).toThrow();
    }
    for (const invalid of [
      null,
      [],
      1,
      { ...valid, unexpected: null },
      { ...valid, schemaVersion: "unknown" },
      { ...valid, cardId: "NOT-A-UUID" },
      ...[-1, -0, 0, 1.5, Number.MAX_SAFE_INTEGER + 1, "1"].map((totalCount) => ({
        ...valid,
        totalCount,
      })),
      ...[
        null,
        "카페",
        [1],
        [""],
        ["　"],
        ["a".repeat(65)],
        ["가".repeat(22)],
        ["\ud800"],
      ].map((keywords) => ({ ...valid, keywords })),
      {
        ...valid,
        totalCount: 51,
        keywords: Array.from({ length: 51 }, () => "카페"),
      },
    ])
      expect(() => library.parseSavedPlaceLibraryKeywords(invalid)).toThrow();

    const raw = JSON.stringify(valid);
    for (const invalid of [
      raw.replace('"totalCount":1', '"totalCount":1,"totalCount":1'),
      ` ${raw}`,
      `${raw}\n`,
      raw.replace("카페", "\\uce74\\ud398"),
    ])
      expect(() => library.decodeSavedPlaceLibraryJson(bytes(invalid))).toThrow();
    expect(() =>
      library.decodeSavedPlaceLibraryJson(new Uint8Array([0xff])),
    ).toThrow();
  });

  it("keeps favorite removal and problem member order strict", () => {
    expect(() =>
      library.parseSavedPlaceLibraryFavorite(
        {
          cardId: CARD,
          schemaVersion: "pinpop-saved-place-library-favorite.v1",
          favorite: true,
          revision: 1,
        },
        `"pplc1.${CARD}.1"`,
      ),
    ).toThrow();
    expect(() =>
      library.parseSavedPlaceLibraryRemoval(
        {
          cardId: CARD,
          schemaVersion: "pinpop-saved-place-library-removal.v1",
          storageState: "REMOVED",
          revision: 1,
        },
        `"pplc1.${CARD}.1"`,
      ),
    ).toThrow();
    expect(() =>
      library.parseSavedPlaceLibraryProblem(
        {
          title: "Saved place library request failed",
          type: "https://pinpop.example/problems/saved-place-library",
          status: 503,
          code: "SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE",
          retryable: true,
        },
        503,
      ),
    ).toThrow();
  });

  it("rejects effective-filter, week-anchor and keyset-order drift", () => {
    const favoriteDrift = response();
    favoriteDrift.query.favoriteOnly = true;
    expect(() =>
      library.parseSavedPlaceLibraryResponse(favoriteDrift),
    ).toThrow();

    const weekDrift = response();
    weekDrift.query.weekStart = "2026-09-08";
    weekDrift.query.weekEndExclusive = "2026-09-15";
    expect(() => library.parseSavedPlaceLibraryResponse(weekDrift)).toThrow();

    const misordered = response();
    misordered.library.activeTotal = 2;
    misordered.counts.total = 2;
    misordered.counts.pending = 2;
    misordered.items = [
      misordered.items[0]!,
      {
        ...misordered.items[0]!,
        cardId: "19500000-0000-4000-8000-000000000002",
      },
    ];
    expect(() => library.parseSavedPlaceLibraryResponse(misordered)).toThrow();
  });

  it("rejects normalized or pre-1970 library dates and instants", () => {
    const invalidCalendarInstant = response();
    Object.assign(invalidCalendarInstant.items[0]!, {
      visitCount: 1,
      lastVisitedAt: "2026-02-30T03:04:05.123456Z",
      executionStatus: "VISITED",
    });
    expect(() =>
      library.parseSavedPlaceLibraryResponse(invalidCalendarInstant),
    ).toThrow();

    const earlyInstant = response();
    Object.assign(earlyInstant.items[0]!, {
      visitCount: 1,
      lastVisitedAt: "0000-01-01T00:00:00.000000Z",
      executionStatus: "VISITED",
    });
    expect(() =>
      library.parseSavedPlaceLibraryResponse(earlyInstant),
    ).toThrow();

    const earlyPlannedDate = response();
    Object.assign(earlyPlannedDate.items[0]!, {
      nextPlannedForDate: "0000-01-01",
    });
    expect(() =>
      library.parseSavedPlaceLibraryResponse(earlyPlannedDate),
    ).toThrow();

    const earlyWeek = response();
    earlyWeek.query.weekStart = "0000-01-03";
    earlyWeek.query.weekEndExclusive = "0000-01-10";
    expect(() => library.parseSavedPlaceLibraryResponse(earlyWeek)).toThrow();
  });
});


describe("opt-in personal-place library contract",()=>{
  it("requires the opt-in version and preserves generic addresses without road or lot",()=>{
    const original=response();
    const privateItem={...original.items[0]!,address:{kind:"USER_CONFIRMED",displayLabel:"대구 남구"},category:{displayLabel:null,name:null,groupCode:null,groupName:null},
      libraryCategory:"OTHER",displayCategoryLabel:"기타",displayKeywords:[],keywordCount:0};
    const value={...original,schemaVersion:"pinpop-saved-place-library.v2",items:[privateItem]};
    const parsed=library.parseSavedPlaceLibraryResponse(value,true);
    expect(parsed.items[0]!.address).toEqual(privateItem.address);
    expect(()=>library.parseSavedPlaceLibraryResponse(value)).toThrow();
    expect(()=>library.parseSavedPlaceLibraryResponse(original,true)).toThrow();
    expect(()=>library.parseSavedPlaceLibraryResponse({...value,items:[{...privateItem,address:{...privateItem.address,road:"대구 남구"}}]},true)).toThrow();
    expect(()=>library.parseSavedPlaceLibraryResponse({...value,items:[{...privateItem,displayKeywords:["공용 정보"],keywordCount:1}]},true)).toThrow();
    expect(library.savedPlaceLibraryListPath({includeUserConfirmed:true})).toBe("/api/v2/saved-place-library?includeUserConfirmed=true");
    expect(library.savedPlaceLibraryKeywordsPath(CARD,true)).toContain("?includeUserConfirmed=true");
    expect(()=>library.savedPlaceLibraryListPath({includeUserConfirmed:false} as never)).toThrow();
  });
});
