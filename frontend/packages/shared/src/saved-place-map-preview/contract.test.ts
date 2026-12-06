import { describe, expect, it } from "vitest";

import {
  SAVED_PLACE_MAP_PREVIEW_ACCEPT,
  SAVED_PLACE_MAP_PREVIEW_ENDPOINT,
  SAVED_PLACE_MAP_PREVIEW_PHASES,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_RETRYABLE,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_STATUS,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
  SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  SavedPlaceMapPreviewContractViolation,
  buildSavedPlaceMapPreviewCollection,
  buildSavedPlaceMapPreviewRequest,
  classifySavedPlaceMapPreviewCoordinate,
  createSavedPlaceMapPreviewPresentationPolicy,
  parseSavedPlaceMapPreviewProblem,
  parseSavedPlaceMapPreviewResponse,
  projectSavedPlaceMapPreviewKeywords,
  resolveSavedPlaceMapPreviewCategoryPresentation,
  validateSavedPlaceMapPreviewResponse,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewProblemCode,
  type SavedPlaceMapPreviewResponse,
} from "./index";

const cardId = (index: number): string =>
  `10000000-0000-4000-8000-${index.toString().padStart(12, "0")}`;

const item = (
  index: number,
  latitude = "37.566500000000000",
): SavedPlaceMapPreviewItem => ({
  cardId: cardId(index),
  displayName: `장소 ${index}`,
  longitude: "126.978000000000000",
  latitude,
  libraryCategory: "CAFE",
  displayCategoryLabel: "카페",
  displayKeywords: ["딸기 라떼"],
});

const response = (
  items: readonly SavedPlaceMapPreviewItem[],
  nextCursor: string | null = null,
): SavedPlaceMapPreviewResponse => ({
  schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  items,
  page: { limit: 100, nextCursor },
});

const json = (value: unknown): string => JSON.stringify(value);
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;

describe("saved-place map preview request contract", () => {
  it("keeps the five exact client phases without a feature-disabled state", () => {
    expect(SAVED_PLACE_MAP_PREVIEW_PHASES).toEqual([
      "NO_SESSION",
      "LOADING",
      "READY",
      "EMPTY",
      "ERROR",
    ]);
  });

  it("builds the bare first page and one encoded cursor continuation", () => {
    expect(buildSavedPlaceMapPreviewRequest()).toEqual({
      method: "GET",
      path: SAVED_PLACE_MAP_PREVIEW_ENDPOINT,
      accept: SAVED_PLACE_MAP_PREVIEW_ACCEPT,
      cache: "no-store",
      deadlineMs: SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
    });
    expect(buildSavedPlaceMapPreviewRequest("next+&= !")).toEqual({
      method: "GET",
      path: `${SAVED_PLACE_MAP_PREVIEW_ENDPOINT}?cursor=next%2B%26%3D%20%21`,
      accept: SAVED_PLACE_MAP_PREVIEW_ACCEPT,
      cache: "no-store",
      deadlineMs: 8_000,
    });
    expect(Object.keys(buildSavedPlaceMapPreviewRequest())).toEqual([
      "method",
      "path",
      "accept",
      "cache",
      "deadlineMs",
    ]);
  });

  it("rejects empty, non-ASCII and overlong cursors", () => {
    for (const cursor of ["", "다음", "x".repeat(513), 42, {}]) {
      expect(() => buildSavedPlaceMapPreviewRequest(cursor)).toThrowError(
        SavedPlaceMapPreviewContractViolation,
      );
    }
    expect(buildSavedPlaceMapPreviewRequest("x".repeat(512)).path)
      .toContain("x".repeat(512));
  });
});

describe("saved-place map preview success wire", () => {
  it("accepts unordered closed members, JSON whitespace and UTF-8 charset", () => {
    const unordered = {
      page: { nextCursor: null, limit: 100 },
      items: [{
        displayKeywords: ["딸기 라떼", "주차 가능", "1인 15000원"],
        displayCategoryLabel: "카페",
        libraryCategory: "CAFE",
        latitude: "37.566500000000000",
        longitude: "126.978000000000000",
        displayName: "핀팝 카페",
        cardId: cardId(1),
      }],
      schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
    };
    const parsed = parseSavedPlaceMapPreviewResponse(
      `\n ${JSON.stringify(unordered)} \t`,
      200,
      "Application/JSON; charset=\"UTF-8\"",
    );
    expect(parsed.items[0]).toEqual(unordered.items[0]);
    expect(parsed.page).toEqual({ limit: 100, nextCursor: null });
  });

  it("accepts 0, 99 and 100 item terminal pages and a full continuation page", () => {
    for (const count of [0, 99, 100]) {
      expect(parseSavedPlaceMapPreviewResponse(
        json(response(Array.from({ length: count }, (_, index) => item(index)))),
      ).items).toHaveLength(count);
    }
    expect(parseSavedPlaceMapPreviewResponse(json(response(
      Array.from({ length: 100 }, (_, index) => item(index)),
      "cursor-2",
    ))).page.nextCursor).toBe("cursor-2");
  });

  it("rejects missing, unknown and duplicate object members at every level", () => {
    const valid = response([item(1)]);
    const missingRoot = clone(valid) as unknown as Record<string, unknown>;
    delete missingRoot["page"];
    const extraRoot = { ...valid, privateMemo: "secret" };
    const missingItem = clone(valid) as any;
    delete missingItem.items[0].displayName;
    const extraItem = clone(valid) as any;
    extraItem.items[0].address = "비공개";
    const missingPage = clone(valid) as any;
    delete missingPage.page.limit;
    const extraPage = clone(valid) as any;
    extraPage.page.total = 1;
    for (const hostile of [
      missingRoot,
      extraRoot,
      missingItem,
      extraItem,
      missingPage,
      extraPage,
    ]) {
      expect(() => parseSavedPlaceMapPreviewResponse(json(hostile)))
        .toThrowError(SavedPlaceMapPreviewContractViolation);
    }

    expect(() => parseSavedPlaceMapPreviewResponse(
      `{"schemaVersion":"${SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION}","items":[],"items":[],"page":{"limit":100,"nextCursor":null}}`,
    )).toThrowError(/duplicate object member/u);
    expect(() => parseSavedPlaceMapPreviewResponse(
      `{"schemaVersion":"${SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION}","items":[],"page":{"limit":100,"limit":100,"nextCursor":null}}`,
    )).toThrowError(/duplicate object member/u);
  });

  it("rejects malformed JSON, UTF-8, BOM, unpaired Unicode and U+0000", () => {
    expect(() => parseSavedPlaceMapPreviewResponse("{} trailing"))
      .toThrowError(SavedPlaceMapPreviewContractViolation);
    expect(() => parseSavedPlaceMapPreviewResponse(Uint8Array.of(0xc0, 0xaf)))
      .toThrowError(/valid UTF-8/u);
    expect(() => parseSavedPlaceMapPreviewResponse(
      Uint8Array.of(0xef, 0xbb, 0xbf, 0x7b, 0x7d),
    )).toThrowError(/BOM/u);

    const unpaired = clone(response([item(1)])) as any;
    unpaired.items[0].displayName = "\ud800";
    expect(() => parseSavedPlaceMapPreviewResponse(json(unpaired)))
      .toThrowError(/well-formed Unicode/u);
    const nul = clone(response([item(1)])) as any;
    nul.items[0].displayCategoryLabel = "카페\0";
    expect(() => parseSavedPlaceMapPreviewResponse(json(nul)))
      .toThrowError(/U\+0000/u);
  });

  it("enforces IDs, field bytes, keyword count and closed categories", () => {
    const cases: Array<(value: any) => void> = [
      (value) => { value.items[0].cardId = "A0000000-0000-4000-8000-000000000001"; },
      (value) => { value.items[0].displayName = ""; },
      (value) => { value.items[0].displayName = "x".repeat(1_025); },
      (value) => { value.items[0].displayCategoryLabel = "x".repeat(1_025); },
      (value) => { value.items[0].libraryCategory = "RESTAURANT"; },
      (value) => { value.items[0].displayKeywords = ["a", "b", "c", "d"]; },
      (value) => { value.items[0].displayKeywords = [""]; },
      (value) => { value.items[0].displayKeywords = ["\u3000"]; },
      (value) => { value.items[0].displayKeywords = ["😀".repeat(17)]; },
    ];
    for (const mutate of cases) {
      const hostile = clone(response([item(1)]));
      mutate(hostile);
      expect(() => parseSavedPlaceMapPreviewResponse(json(hostile)))
        .toThrowError(SavedPlaceMapPreviewContractViolation);
    }
    const maximum = clone(response([item(1)])) as any;
    maximum.items[0].displayName = "x".repeat(1_024);
    maximum.items[0].displayCategoryLabel = "x".repeat(1_024);
    maximum.items[0].displayKeywords = ["😀".repeat(16), "x".repeat(64), "같음"];
    expect(parseSavedPlaceMapPreviewResponse(json(maximum)).items[0])
      .toMatchObject({ displayName: "x".repeat(1_024) });
  });

  it("enforces exponent-free scale-15 coordinate strings and persisted bounds", () => {
    const hostileCoordinates = [
      ["018.000000000000000", "37.566500000000000"],
      ["1e2", "37.566500000000000"],
      ["126.978", "37.566500000000000"],
      ["180.000000000000001", "37.566500000000000"],
      ["126.978000000000000", "90.000000000000001"],
      ["-0.000000000000000", "37.566500000000000"],
      ["126.978000000000000", "-0.000000000000000"],
    ] as const;
    for (const [longitude, latitude] of hostileCoordinates) {
      const hostile = clone(response([{ ...item(1), longitude, latitude }]));
      expect(() => parseSavedPlaceMapPreviewResponse(json(hostile)))
        .toThrowError(SavedPlaceMapPreviewContractViolation);
    }
    expect(parseSavedPlaceMapPreviewResponse(json(response([{
      ...item(1),
      longitude: "-180.000000000000000",
      latitude: "90.000000000000000",
    }]))).items[0]).toMatchObject({
      longitude: "-180.000000000000000",
      latitude: "90.000000000000000",
    });
  });

  it("rejects oversized pages, duplicate IDs and malformed termination", () => {
    expect(() => parseSavedPlaceMapPreviewResponse(json(response(
      Array.from({ length: 101 }, (_, index) => item(index)),
    )))).toThrowError(/fixed page bound/u);
    expect(() => parseSavedPlaceMapPreviewResponse(json(response([
      item(1),
      item(1),
    ])))).toThrowError(/duplicate cardId/u);
    expect(() => parseSavedPlaceMapPreviewResponse(json(response([item(1)], "more"))))
      .toThrowError(/short page/u);
    expect(() => validateSavedPlaceMapPreviewResponse({
      ...response([]),
      page: { limit: 99, nextCursor: null },
    })).toThrowError(/equal 100/u);
  });

  it("rejects wrong success status and media type", () => {
    const body = json(response([]));
    expect(() => parseSavedPlaceMapPreviewResponse(body, 201))
      .toThrowError(SavedPlaceMapPreviewContractViolation);
    for (const contentType of [
      null,
      "application/problem+json",
      "application/json; profile=x",
      "application/json, text/plain",
    ]) {
      expect(() => parseSavedPlaceMapPreviewResponse(body, 200, contentType))
        .toThrowError(SavedPlaceMapPreviewContractViolation);
    }
  });
});

describe("saved-place map preview problem wire", () => {
  it("accepts the exact code/status/retryable matrix", () => {
    for (const code of SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES) {
      const status = SAVED_PLACE_MAP_PREVIEW_PROBLEM_STATUS[code];
      const problem = {
        type: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE,
        title: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE,
        status,
        code,
        retryable: SAVED_PLACE_MAP_PREVIEW_PROBLEM_RETRYABLE[code],
      };
      expect(parseSavedPlaceMapPreviewProblem(json(problem), status)).toEqual(problem);
    }
  });

  it("rejects unknown/auth codes, metadata drift and success media", () => {
    const base = {
      type: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE,
      title: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE,
      status: 400,
      code: "PLACE_CARD_MAP_PREVIEW_QUERY_INVALID" as SavedPlaceMapPreviewProblemCode,
      retryable: false,
    };
    for (const hostile of [
      { ...base, code: "AUTH_REQUIRED" },
      { ...base, status: 500 },
      { ...base, retryable: true },
      { ...base, detail: "private" },
    ]) {
      expect(() => parseSavedPlaceMapPreviewProblem(json(hostile), 400))
        .toThrowError(SavedPlaceMapPreviewContractViolation);
    }
    expect(() => parseSavedPlaceMapPreviewProblem(json(base), 500))
      .toThrowError(SavedPlaceMapPreviewContractViolation);
    expect(() => parseSavedPlaceMapPreviewProblem(json(base), 400, "application/json"))
      .toThrowError(SavedPlaceMapPreviewContractViolation);
  });
});

describe("saved-place map preview projection and presentation", () => {
  it("partitions exact Web-Mercator boundaries without clamp, wrap or drop", () => {
    for (const latitude of [
      "-85.051128779806600",
      "85.051128779806600",
    ]) {
      expect(classifySavedPlaceMapPreviewCoordinate(
        "126.978000000000000",
        latitude,
      )).toBe("MAP_PIN");
    }
    for (const latitude of [
      "-90.000000000000000",
      "-85.051128779806601",
      "85.051128779806601",
      "90.000000000000000",
    ]) {
      expect(classifySavedPlaceMapPreviewCoordinate(
        "126.978000000000000",
        latitude,
      )).toBe("ACCESSIBLE_LIST_ONLY");
    }
  });

  it("keeps preview text in a dictionary and identity-only map GeoJSON", () => {
    const collection = buildSavedPlaceMapPreviewCollection([
      item(1, "37.566500000000000"),
      item(2, "90.000000000000000"),
    ]);
    expect(collection.orderedCardIds).toEqual([cardId(1), cardId(2)]);
    expect(collection.mapPinCardIds).toEqual([cardId(1)]);
    expect(collection.accessibleListOnlyCardIds).toEqual([cardId(2)]);
    expect(collection.previewByCardId.get(cardId(2))).toMatchObject({
      displayName: "장소 2",
      displayCategoryLabel: "카페",
    });
    expect(collection.dispositionByCardId.get(cardId(2)))
      .toBe("ACCESSIBLE_LIST_ONLY");
    expect(collection.geoJson.features).toEqual([{
      type: "Feature",
      geometry: { type: "Point", coordinates: [126.978, 37.5665] },
      properties: { cardId: cardId(1) },
    }]);
    const geoJson = JSON.stringify(collection.geoJson);
    for (const privateField of [
      "displayName",
      "libraryCategory",
      "displayCategoryLabel",
      "displayKeywords",
      "장소 1",
      "딸기 라떼",
    ]) {
      expect(geoJson).not.toContain(privateField);
    }
  });

  it("allows platform slot order while requiring the unique three-slot set", () => {
    expect(createSavedPlaceMapPreviewPresentationPolicy()).toEqual({
      slots: ["NAME", "CATEGORY", "KEYWORDS"],
      categoryMode: "TEXT",
    });
    expect(createSavedPlaceMapPreviewPresentationPolicy({
      slots: ["CATEGORY", "NAME", "KEYWORDS"],
      categoryMode: "ICON_AND_TEXT",
    })).toEqual({
      slots: ["CATEGORY", "NAME", "KEYWORDS"],
      categoryMode: "ICON_AND_TEXT",
    });
    for (const slots of [
      ["NAME", "CATEGORY"],
      ["NAME", "NAME", "KEYWORDS"],
      ["NAME", "CATEGORY", "ADDRESS"],
    ]) {
      expect(() => createSavedPlaceMapPreviewPresentationPolicy({
        slots: slots as never,
      })).toThrowError(/presentation slots/u);
    }
  });

  it("falls back from unavailable icons and represents empty keywords safely", () => {
    expect(resolveSavedPlaceMapPreviewCategoryPresentation("ICON", true))
      .toEqual({ mode: "ICON", showIcon: true, showText: false });
    expect(resolveSavedPlaceMapPreviewCategoryPresentation("ICON_AND_TEXT", true))
      .toEqual({ mode: "ICON_AND_TEXT", showIcon: true, showText: true });
    expect(resolveSavedPlaceMapPreviewCategoryPresentation("ICON", false))
      .toEqual({ mode: "TEXT", showIcon: false, showText: true });
    expect(projectSavedPlaceMapPreviewKeywords([])).toEqual({ kind: "EMPTY" });
    expect(projectSavedPlaceMapPreviewKeywords(["딸기 라떼"]))
      .toEqual({ kind: "VALUES", values: ["딸기 라떼"] });
  });
});
