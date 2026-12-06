import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import * as querySubpath from "@pinpop/shared/saved-place-card-query";
import {
  SavedPlaceCardQueryContractViolation,
  decodeSavedPlaceCardQueryJson,
  parseSavedPlaceCardDetailResponse,
  parseSavedPlaceCardListResponse,
  parseSavedPlaceCardQueryProblem,
  validateSavedPlaceCardDetailCardId,
  validateSavedPlaceCardListQuery,
} from "./parse";
import {
  SAVED_PLACE_CARD_QUERY_PROBLEM_CODES,
  SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
} from "./types";

const FIXTURES = new URL(
  "../../../../../backend/src/test/resources/saved-place-card-query/contract/",
  import.meta.url,
);
const bytes = (name: string): Uint8Array => readFileSync(new URL(name, FIXTURES));
const raw = (name: string): string =>
  readFileSync(new URL(name, FIXTURES), { encoding: "utf8" }).trimEnd();
const value = (name: string): Record<string, unknown> =>
  JSON.parse(raw(name)) as Record<string, unknown>;
const clone = <T>(entry: T): T => JSON.parse(JSON.stringify(entry)) as T;
const ascii = (entry: string): Uint8Array =>
  Uint8Array.from([...entry].map((character) => character.charCodeAt(0)));

const CURSOR = `ppcq1.key.${"A".repeat(55)}.${"A".repeat(43)}`;

describe("saved-place query canonical Backend fixtures", () => {
  it("accepts and byte-round-trips detail and list independently", () => {
    const detail = parseSavedPlaceCardDetailResponse(
      decodeSavedPlaceCardQueryJson(bytes("detail-valid.json")),
    );
    const list = parseSavedPlaceCardListResponse(
      decodeSavedPlaceCardQueryJson(bytes("list-valid.json")),
    );
    expect(JSON.stringify(detail)).toBe(raw("detail-valid.json"));
    expect(JSON.stringify(list)).toBe(raw("list-valid.json"));
    expect(JSON.stringify(detail.presentation.thumbnail)).toContain("clickUrl");
    expect(JSON.stringify(list.items[0]?.thumbnail)).not.toContain("clickUrl");
  });

  it("accepts the canonical unavailable problem", () => {
    expect(
      JSON.stringify(
        parseSavedPlaceCardQueryProblem(
          decodeSavedPlaceCardQueryJson(bytes("problem-unavailable.json")),
          503,
        ),
      ),
    ).toBe(raw("problem-unavailable.json"));
  });
});

describe("saved-place query strict response contract", () => {
  it("rejects reordered, unknown, duplicate, malformed UTF-8, BOM and trailing JSON", () => {
    const detail = value("detail-valid.json");
    const reordered = { card: detail["card"], schemaVersion: detail["schemaVersion"] };
    expect(() => parseSavedPlaceCardDetailResponse(reordered)).toThrowError(
      SavedPlaceCardQueryContractViolation,
    );
    expect(() =>
      parseSavedPlaceCardDetailResponse({ ...detail, userId: "private" }),
    ).toThrowError(SavedPlaceCardQueryContractViolation);

    const duplicate = raw("detail-valid.json").replace(
      '"schemaVersion":',
      '"schemaVersion":"pinpop-saved-place-card-detail.v1","schemaVersion":',
    );
    for (const hostile of [
      ascii(duplicate),
      new Uint8Array([0xff]),
      new Uint8Array([0xef, 0xbb, 0xbf, ...bytes("detail-valid.json")]),
      ascii(`${raw("detail-valid.json")} {}`),
    ]) {
      expect(() => decodeSavedPlaceCardQueryJson(hostile)).toThrowError(
        SavedPlaceCardQueryContractViolation,
      );
    }
  });

  it("rejects semantic drift and private or synthetic detail values", () => {
    const hostile: Record<string, unknown>[] = [];
    const unsafe = clone(value("detail-valid.json"));
    (unsafe["card"] as Record<string, unknown>)["revision"] =
      9_007_199_254_740_992;
    hostile.push(unsafe);
    const inferred = clone(value("detail-valid.json"));
    (inferred["summary"] as Record<string, unknown>)["status"] = "AVAILABLE";
    hostile.push(inferred);
    const swapped = clone(value("detail-valid.json"));
    (swapped["presentation"] as Record<string, unknown>)["thumbnail"] = {
      kind: "SOURCE_PREVIEW",
      url: "https://www.instagram.com/p/source-one/",
      clickUrl: "https://cdn.example.com/preview.jpg",
    };
    hostile.push(swapped);
    const sourceDrift = clone(value("detail-valid.json"));
    (sourceDrift["representativeSource"] as Record<string, unknown>)["id"] =
      "40000000-0000-4000-8000-000000000149";
    hostile.push(sourceDrift);
    const coordinate = clone(value("detail-valid.json"));
    (((coordinate["place"] as Record<string, unknown>)["location"] as Record<string, unknown>))["longitude"] =
      "1e2";
    hostile.push(coordinate);
    const precisionBoundary = clone(value("detail-valid.json"));
    (((precisionBoundary["place"] as Record<string, unknown>)["location"] as Record<string, unknown>))["longitude"] =
      "180.000000000000001";
    hostile.push(precisionBoundary);
    const negativeZero = clone(value("detail-valid.json"));
    (((negativeZero["place"] as Record<string, unknown>)["location"] as Record<string, unknown>))["latitude"] =
      "-0.000000000000000";
    hostile.push(negativeZero);
    const regionLabel = clone(value("detail-valid.json"));
    (((regionLabel["presentation"] as Record<string, unknown>)["region"] as Record<string, unknown>))["label"] =
      "대구";
    hostile.push(regionLabel);
    const titleDrift = clone(value("detail-valid.json"));
    (titleDrift["presentation"] as Record<string, unknown>)["displayTitle"] =
      "저장 당시 이름";
    hostile.push(titleDrift);
    const uppercaseRoute = clone(value("detail-valid.json"));
    const uppercaseUrl = "https://www.instagram.com/P/source-one/";
    (uppercaseRoute["representativeSource"] as Record<string, unknown>)["openUrl"] =
      uppercaseUrl;
    (((uppercaseRoute["sources"] as Record<string, unknown>)["items"] as Record<string, unknown>[])[0] as Record<string, unknown>)["openUrl"] =
      uppercaseUrl;
    (((uppercaseRoute["presentation"] as Record<string, unknown>)["thumbnail"] as Record<string, unknown>))["clickUrl"] =
      uppercaseUrl;
    hostile.push(uppercaseRoute);

    for (const entry of hostile) {
      expect(() => parseSavedPlaceCardDetailResponse(entry)).toThrowError(
        SavedPlaceCardQueryContractViolation,
      );
    }
  });

  it("rejects list click URLs and fallback drift", () => {
    const click = clone(value("list-valid.json"));
    ((((click["items"] as Record<string, unknown>[])[0]?.["thumbnail"] as Record<string, unknown>)))["clickUrl"] =
      "https://www.instagram.com/p/source-one/";
    expect(() => parseSavedPlaceCardListResponse(click)).toThrowError(
      SavedPlaceCardQueryContractViolation,
    );
    const address = clone(value("list-valid.json"));
    ((((address["items"] as Record<string, unknown>[])[0]?.["address"] as Record<string, unknown>)))["displayLabel"] =
      "서울 마포구 합정동 1";
    expect(() => parseSavedPlaceCardListResponse(address)).toThrowError(
      SavedPlaceCardQueryContractViolation,
    );
    const cursor = clone(value("list-valid.json"));
    (cursor["page"] as Record<string, unknown>)["nextCursor"] = "opaque";
    expect(() => parseSavedPlaceCardListResponse(cursor)).toThrowError(
      SavedPlaceCardQueryContractViolation,
    );

    for (const hostileUrl of [
      "https://scontent.cdninstagram.com/preview.jpg\n",
      "https://scontent.cdninstagram.com/preview.jpg ",
      "https://scontent.cdninstagram.com/preview%ZZ.jpg",
      "https://scontent.cdninstagram.com:/preview.jpg",
      "https://scontent.cdninstagram.com:0443/preview.jpg",
    ]) {
      const preview = clone(value("list-valid.json"));
      ((((preview["items"] as Record<string, unknown>[])[0]?.["thumbnail"] as Record<string, unknown>)))["url"] =
        hostileUrl;
      expect(() => parseSavedPlaceCardListResponse(preview)).toThrowError(
        SavedPlaceCardQueryContractViolation,
      );
    }
    const explicitTlsPort = clone(value("list-valid.json"));
    ((((explicitTlsPort["items"] as Record<string, unknown>[])[0]?.["thumbnail"] as Record<string, unknown>)))["url"] =
      "HTTPS://SContent.CDNInstagram.com:443/preview.jpg";
    expect(parseSavedPlaceCardListResponse(explicitTlsPort).items[0]?.thumbnail?.url)
      .toBe("HTTPS://SContent.CDNInstagram.com:443/preview.jpg");
  });
});

describe("saved-place query input and problem contract", () => {
  it("validates the pure structured query and cursor outer grammar", () => {
    expect(validateSavedPlaceCardDetailCardId("10000000-0000-4000-8000-000000000149"))
      .toBe("10000000-0000-4000-8000-000000000149");
    expect(validateSavedPlaceCardListQuery({
      categoryGroupCode: "CE7",
      regionCode: "DAEGU",
      cursor: CURSOR,
      limit: 50,
    })).toEqual({
      categoryGroupCode: "CE7",
      regionCode: "DAEGU",
      cursor: CURSOR,
      limit: 50,
    });
    for (const hostile of [
      { categoryGroupCode: "\u00a0" },
      { categoryGroupCode: "x".repeat(65) },
      { categoryGroupCode: "\ud800" },
      { regionCode: "daegu" },
      { cursor: "ppcq1.key.bad.bad" },
      { limit: 0 },
      { limit: 1.5 },
      { userId: "private" },
    ]) {
      expect(
        () => validateSavedPlaceCardListQuery(hostile),
        JSON.stringify(hostile),
      ).toThrowError(
        SavedPlaceCardQueryContractViolation,
      );
    }
    expect(validateSavedPlaceCardListQuery({ categoryGroupCode: "\u200b" }))
      .toMatchObject({ categoryGroupCode: "\u200b", limit: 20 });
  });

  it("closes every problem tuple", () => {
    for (const code of SAVED_PLACE_CARD_QUERY_PROBLEM_CODES) {
      const canonical = {
        type: SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
        title: SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
        status: SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS[code],
        code,
        retryable: SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE[code],
      };
      expect(parseSavedPlaceCardQueryProblem(canonical, canonical.status)).toEqual(canonical);
      expect(() => parseSavedPlaceCardQueryProblem(
        { ...canonical, retryable: !canonical.retryable }, canonical.status,
      )).toThrowError(SavedPlaceCardQueryContractViolation);
    }
  });
});

describe("saved-place query exports", () => {
  it("publishes a root namespace and dedicated subpath without flattening", () => {
    expect(shared.placeCardQueryContract.parseSavedPlaceCardDetailResponse)
      .toBe(parseSavedPlaceCardDetailResponse);
    expect(querySubpath.parseSavedPlaceCardListResponse)
      .toBe(parseSavedPlaceCardListResponse);
    expect(shared.placeCardBatchContract).toBeDefined();
    expect("parseSavedPlaceCardDetailResponse" in shared).toBe(false);
  });
});
