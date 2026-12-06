import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import * as querySubpath from "@pinpop/shared/saved-place-card-query";
import {
  SavedPlaceCardQueryContractViolation,
  decodeSavedPlaceCardQueryJson,
  parseSavedPlaceCardDetailResponse,
} from "./parse";
import { parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import type { SavedPlaceCardDetailV2Input } from "./v2-types";

type JsonObject = Record<string, any>;
type HostileCase = Readonly<{
  name: string;
  mutation: string;
  expected: "REJECT";
}>;

const FIXTURES = new URL("./fixtures/", import.meta.url);
const BACKEND_V1_FIXTURES = new URL(
  "../../../../../backend/src/test/resources/saved-place-card-query/contract/",
  import.meta.url,
);
const bytes = (name: string): Uint8Array => readFileSync(new URL(name, FIXTURES));
const raw = (name: string): string =>
  readFileSync(new URL(name, FIXTURES), { encoding: "utf8" }).trimEnd();
const fixture = (name: string): JsonObject =>
  JSON.parse(raw(name)) as JsonObject;
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const encodeUtf8 = (value: string): Uint8Array => {
  const output: number[] = [];
  for (const character of value) {
    const codePoint = character.codePointAt(0) ?? 0;
    if (codePoint <= 0x7f) output.push(codePoint);
    else if (codePoint <= 0x7ff) {
      output.push(0xc0 | (codePoint >> 6), 0x80 | (codePoint & 0x3f));
    } else if (codePoint <= 0xffff) {
      output.push(
        0xe0 | (codePoint >> 12),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    } else {
      output.push(
        0xf0 | (codePoint >> 18),
        0x80 | ((codePoint >> 12) & 0x3f),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    }
  }
  return Uint8Array.from(output);
};

const enrichment = (value: JsonObject): JsonObject => value["placeEnrichment"] as JsonObject;
const hours = (value: JsonObject): JsonObject => enrichment(value)["businessHours"] as JsonObject;
const contexts = (value: JsonObject): JsonObject[] => value["sourceContexts"] as JsonObject[];
const claims = (value: JsonObject): JsonObject[] => value["sharedPlaceClaims"] as JsonObject[];
const facts = (value: JsonObject): JsonObject[] => enrichment(value)["facts"] as JsonObject[];
const citations = (value: JsonObject): JsonObject[] => enrichment(value)["citations"] as JsonObject[];
const summaries = (value: JsonObject): JsonObject[] => enrichment(value)["summaryItems"] as JsonObject[];

const mutate = (canonical: JsonObject, mutation: string): JsonObject => {
  const value = clone(canonical);
  switch (mutation) {
    case "ROOT_REORDERED": {
      const { schemaVersion, ...rest } = value;
      return { card: value["card"], schemaVersion, ...rest };
    }
    case "ROOT_UNKNOWN":
      value["snapshotId"] = "private";
      return value;
    case "SOURCE_CONTEXT_UNKNOWN":
      contexts(value)[0]!["evidenceQuote"] = "private";
      return value;
    case "SOURCE_CONTEXT_ORDER":
      value["sourceContexts"] = [...contexts(value)].reverse();
      return value;
    case "SOURCE_CONTEXT_PRIVATE_ID":
      contexts(value)[0]!["sourceContextId"] = "60000000-0000-4000-8000-000000000149";
      return value;
    case "SOURCE_CONTEXT_KEYWORD_NORMALIZED_DUPLICATE":
      contexts(value)[0]!["keywords"] = ["Cafe", "ＣＡＦＥ"];
      return value;
    case "SOURCE_CONTEXT_ITEM_NORMALIZED_DUPLICATE":
      contexts(value)[0]!["mentionedItems"] = [
        { type: "PRODUCT", text: "Cafe" },
        { type: "PRODUCT", text: "  ＣＡＦＥ  " },
      ];
      return value;
    case "SOURCE_CONTEXT_HOURS_NORMALIZED_DUPLICATE":
      contexts(value)[0]!["businessHours"] = [
        { text: "Cafe Hours", provenance: "CAPTION_MENTION" },
        { text: "  ＣＡＦＥ   HOURS  ", provenance: "CAPTION_MENTION" },
      ];
      return value;
    case "CAPTION_TIMESTAMP":
      ((contexts(value)[0]!["businessHours"] as JsonObject[])[0] as JsonObject)["observedAt"] =
        "2026-09-01T00:00:00Z";
      return value;
    case "CLAIM_UNBOUND_SOURCE":
      claims(value)[0]!["sourceId"] = "70000000-0000-4000-8000-000000000149";
      return value;
    case "SHARED_CLAIM_NORMALIZED_DUPLICATE": {
      const sourceId = contexts(value)[0]!["sourceId"];
      value["sharedPlaceClaims"] = [
        { sourceId, attributeType: "ATMOSPHERE", text: "Cafe" },
        { sourceId, attributeType: "ATMOSPHERE", text: "  ＣＡＦＥ  " },
      ];
      return value;
    }
    case "TERMINAL_TUPLE":
      enrichment(value)["status"] = "PREPARING";
      return value;
    case "PARTIAL_FAILED_HOURS_WITHOUT_FACTS":
      enrichment(value)["status"] = "PARTIAL";
      enrichment(value)["facts"] = [];
      enrichment(value)["citations"] = [];
      enrichment(value)["summaryItems"] = [];
      enrichment(value)["keywords"] = [];
      enrichment(value)["businessHours"] = { status: "FAILED" };
      return value;
    case "FACT_VALUE":
      (facts(value)[0]!["value"] as JsonObject)["providerText"] = "private";
      return value;
    case "FACT_CITATION":
      facts(value)[0]!["citationIds"] = ["50000000-0000-4000-8000-000000000999"];
      return value;
    case "ORPHAN_CITATION":
      citations(value).push({
        id: "50000000-0000-4000-8000-000000000999",
        sourceKind: "GENERAL_WEB_PAGE",
        retrievalMethod: "TAVILY_SEARCH",
        sourceUrl: "https://pinpop.example/orphan",
        sourceTitle: null,
        publishedAt: null,
        observedAt: "2026-09-01T00:00:00Z",
      });
      return value;
    case "SUMMARY_FACT_ORDER":
      [summaries(value)[0], summaries(value)[1]] = [summaries(value)[1]!, summaries(value)[0]!];
      return value;
    case "SUMMARY_CITATION_UNION":
      summaries(value)[0]!["citationIds"] = ["50000000-0000-4000-8000-000000000150"];
      return value;
    case "ENRICHMENT_KEYWORD_EXACT_DUPLICATE":
      enrichment(value)["keywords"] = ["persisted keyword", "persisted keyword"];
      return value;
    case "HOURS_DAY_ORDER": {
      const days = (hours(value)["value"] as JsonObject)["days"] as JsonObject[];
      [days[0], days[1]] = [days[1]!, days[0]!];
      return value;
    }
    case "HOURS_AVAILABLE_WITHOUT_SURVIVOR": {
      const schedule = hours(value)["value"] as JsonObject;
      schedule["days"] = (schedule["days"] as JsonObject[]).map((entry) => ({
        day: entry["day"],
        status: "NOT_STATED",
        openIntervals: [],
        breakIntervals: [],
      }));
      schedule["exceptions"] = [];
      return value;
    }
    case "HOURS_BREAK_OUTSIDE":
      ((((hours(value)["value"] as JsonObject)["days"] as JsonObject[])[0] as JsonObject)
        ["breakIntervals"] as JsonObject[])[0] = {
          start: "21:00", end: "22:00", endsNextDay: false,
        };
      return value;
    case "HOURS_SCHEDULE_LINES":
      hours(value)["scheduleLines"] = ["매일 10:00 - 20:00"];
      return value;
    case "HOURS_STATUS_EXTRA":
      enrichment(value)["businessHours"] = {
        status: "NOT_FOUND",
        value: hours(value)["value"],
      };
      return value;
    case "HOURS_EXCEPTION_LABEL":
      ((hours(value)["value"] as JsonObject)["exceptions"] as JsonObject[])[0]!["label"] =
        "임의 휴일";
      return value;
    case "HOURS_NAVER_CITATION":
      citations(value)[4]!["sourceUrl"] = "https://map.naver.com/p/entry/place/123";
      return value;
    case "HOURS_PLACE_MISMATCH":
      citations(value)[4]!["sourceUrl"] = "https://place.map.kakao.com/999";
      return value;
    case "CITATION_SEMANTIC_DUPLICATE": {
      const duplicate = clone(citations(value)[0]!);
      duplicate["id"] = "50000000-0000-4000-8000-000000000999";
      citations(value).push(duplicate);
      (facts(value)[0]!["citationIds"] as string[]).push(duplicate["id"] as string);
      (summaries(value)[0]!["citationIds"] as string[]).push(duplicate["id"] as string);
      return value;
    }
    case "CITATION_RFC3986_PATH":
      citations(value)[0]!["sourceUrl"] = "https://example.com/{pinpop}";
      return value;
    case "CITATION_DNS_HOST_TOO_LONG":
      citations(value)[0]!["sourceUrl"] =
        `https://${Array.from({ length: 5 }, () => "a".repeat(63)).join(".")}/pinpop`;
      return value;
    case "TIMESTAMP_FRACTION":
      enrichment(value)["researchedAt"] = "2026-09-01T00:00:00.000000Z";
      return value;
    case "NUL_TEXT":
      contexts(value)[0]!["summary"] = "설명\0";
      return value;
    case "OVERSIZE_TEXT":
      contexts(value)[0]!["summary"] = "가".repeat(201);
      return value;
    default:
      throw new Error(`unknown hostile mutation: ${mutation}`);
  }
};

describe("saved-place detail v2 canonical fixtures", () => {
  it("accepts and byte-round-trips READY, FAILED and no-job payloads", () => {
    for (const name of [
      "detail-v2-ready.json",
      "detail-v2-failed.json",
      "detail-v2-null.json",
    ]) {
      const parsed = parseSavedPlaceCardDetailV2Response(
        decodeSavedPlaceCardQueryJson(bytes(name)),
      );
      expect(JSON.stringify(parsed), name).toBe(raw(name));
    }
  });

  it("preserves the inherited v1 parser and typed absence contract", () => {
    const v1Raw = readFileSync(new URL("detail-valid.json", BACKEND_V1_FIXTURES), {
      encoding: "utf8",
    }).trimEnd();
    const parsed = parseSavedPlaceCardDetailResponse(JSON.parse(v1Raw) as unknown);
    expect(JSON.stringify(parsed)).toBe(v1Raw);
    expect(parsed.contentAvailability.businessHours).toBe("NOT_RETAINED");
  });

  it("accepts the closed terminal state matrix without merging source hours", () => {
    const preparing = fixture("detail-v2-failed.json");
    enrichment(preparing)["status"] = "PREPARING";
    enrichment(preparing)["businessHours"] = { status: "NOT_READY" };
    expect(parseSavedPlaceCardDetailV2Response(preparing).placeEnrichment?.status)
      .toBe("PREPARING");

    const rendererFallback = fixture("detail-v2-ready.json");
    enrichment(rendererFallback)["status"] = "PARTIAL";
    enrichment(rendererFallback)["summaryItems"] = [];
    enrichment(rendererFallback)["keywords"] = [];
    expect(parseSavedPlaceCardDetailV2Response(rendererFallback).placeEnrichment)
      .toMatchObject({ status: "PARTIAL", summaryItems: [], keywords: [] });

    const emptyReady = fixture("detail-v2-ready.json");
    enrichment(emptyReady)["facts"] = [];
    enrichment(emptyReady)["citations"] = [];
    enrichment(emptyReady)["summaryItems"] = [];
    enrichment(emptyReady)["keywords"] = [];
    enrichment(emptyReady)["businessHours"] = { status: "NOT_FOUND" };
    expect(parseSavedPlaceCardDetailV2Response(emptyReady).placeEnrichment)
      .toMatchObject({ status: "READY", facts: [], businessHours: { status: "NOT_FOUND" } });

    const sourceHoursOnly = parseSavedPlaceCardDetailV2Response(
      fixture("detail-v2-failed.json"),
    );
    expect(sourceHoursOnly.sourceContexts[0]).toMatchObject({
      status: "NOT_STATED_FOR_PLACE",
      summary: null,
      keywords: [],
      mentionedItems: [],
      businessHours: [{ provenance: "CAPTION_MENTION" }],
    });
  });

  it("preserves normalized source text and private persisted keyword vocabulary", () => {
    const historical = fixture("detail-v2-ready.json");
    contexts(historical)[0]!["keywords"] = ["Ｃａｆｅ  Spot"];
    enrichment(historical)["keywords"] = ["후속 템플릿", "이전 템플릿"];

    const parsed = parseSavedPlaceCardDetailV2Response(historical);
    expect(parsed.sourceContexts[0]?.keywords).toEqual(["Ｃａｆｅ  Spot"]);
    expect(parsed.placeEnrichment?.keywords).toEqual(["후속 템플릿", "이전 템플릿"]);
  });
});

describe("saved-place detail v2 hostile fixture corpus", () => {
  const manifest = fixture("detail-v2-hostile-cases.json");
  const canonical = fixture(manifest["canonicalFixture"] as string);
  const cases = manifest["cases"] as HostileCase[];

  it("declares unique executable reject cases", () => {
    expect(manifest["schemaVersion"])
      .toBe("pinpop-saved-place-card-detail-v2-hostile-corpus.v1");
    expect(new Set(cases.map((entry) => entry.name)).size).toBe(cases.length);
    expect(cases.length).toBeGreaterThanOrEqual(20);
    expect(cases.every((entry) => entry.expected === "REJECT")).toBe(true);
  });

  for (const hostile of cases) {
    it(`rejects ${hostile.name}`, () => {
      expect(() => parseSavedPlaceCardDetailV2Response(
        mutate(canonical, hostile.mutation),
      )).toThrowError(SavedPlaceCardQueryContractViolation);
    });
  }

  it("rejects duplicate members, malformed UTF-8, U+0000 and unpaired surrogates", () => {
    const duplicate = raw("detail-v2-ready.json").replace(
      '"sourceContexts":',
      '"sourceContexts":[],"sourceContexts":',
    );
    const unicode = fixture("detail-v2-ready.json");
    contexts(unicode)[0]!["summary"] = "\ud800";
    expect(() => parseSavedPlaceCardDetailV2Response(unicode))
      .toThrowError(SavedPlaceCardQueryContractViolation);
    for (const hostileBytes of [
      encodeUtf8(duplicate),
      new Uint8Array([0xff]),
      new Uint8Array([0xef, 0xbb, 0xbf, ...bytes("detail-v2-ready.json")]),
    ]) {
      expect(() => decodeSavedPlaceCardQueryJson(hostileBytes))
        .toThrowError(SavedPlaceCardQueryContractViolation);
    }
  });

  it("rejects fact caps, graph duplicates and malformed schedule tuples", () => {
    const duplicateFact = fixture("detail-v2-ready.json");
    const duplicateFactValue = clone(facts(duplicateFact)[0]!);
    duplicateFactValue["id"] = "40000000-0000-4000-8000-000000000999";
    facts(duplicateFact).push(duplicateFactValue);
    (summaries(duplicateFact)[0]!["factIds"] as string[]).push(
      duplicateFactValue["id"] as string,
    );
    expect(() => parseSavedPlaceCardDetailV2Response(duplicateFact))
      .toThrowError(SavedPlaceCardQueryContractViolation);

    const equalInterval = fixture("detail-v2-ready.json");
    const open = (((hours(equalInterval)["value"] as JsonObject)["days"] as JsonObject[])[0] as JsonObject)
      ["openIntervals"] as JsonObject[];
    open[0] = { start: "10:00", end: "10:00", endsNextDay: false };
    expect(() => parseSavedPlaceCardDetailV2Response(equalInterval))
      .toThrowError(SavedPlaceCardQueryContractViolation);

    const duplicateException = fixture("detail-v2-ready.json");
    const exceptions = (hours(duplicateException)["value"] as JsonObject)["exceptions"] as JsonObject[];
    exceptions.push(clone(exceptions[0]!));
    expect(() => parseSavedPlaceCardDetailV2Response(duplicateException))
      .toThrowError(SavedPlaceCardQueryContractViolation);

    const noncanonicalUrl = fixture("detail-v2-ready.json");
    citations(noncanonicalUrl)[0]!["sourceUrl"] = "https://EXAMPLE.com/pinpop";
    expect(() => parseSavedPlaceCardDetailV2Response(noncanonicalUrl))
      .toThrowError(SavedPlaceCardQueryContractViolation);
  });

  it("rejects pre-epoch Research publication dates and accepts the epoch boundary", () => {
    const beforeEpoch = fixture("detail-v2-ready.json");
    citations(beforeEpoch)[0]!["retrievalMethod"] = "TAVILY_RESEARCH";
    citations(beforeEpoch)[0]!["publishedAt"] = "1969-12-31T23:59:59Z";
    expect(() => parseSavedPlaceCardDetailV2Response(beforeEpoch))
      .toThrowError(SavedPlaceCardQueryContractViolation);

    const epoch = fixture("detail-v2-ready.json");
    citations(epoch)[0]!["retrievalMethod"] = "TAVILY_RESEARCH";
    citations(epoch)[0]!["publishedAt"] = "1970-01-01T00:00:00Z";
    expect(() => parseSavedPlaceCardDetailV2Response(epoch)).not.toThrow();
  });

  it("accepts a post-midnight break contained by an overnight open interval", () => {
    const overnight = fixture("detail-v2-ready.json");
    const monday = (
      ((hours(overnight)["value"] as JsonObject)["days"] as JsonObject[])[0]
    ) as JsonObject;
    monday["openIntervals"] = [{ start: "22:00", end: "02:00", endsNextDay: true }];
    monday["breakIntervals"] = [{ start: "00:30", end: "01:00", endsNextDay: false }];
    expect(() => parseSavedPlaceCardDetailV2Response(overnight)).not.toThrow();
  });
});

describe("saved-place detail v2 request boundary and exports", () => {
  it("keeps request failure separate from a parsed enrichment FAILED payload", () => {
    const requestFailure: SavedPlaceCardDetailV2Input = {
      kind: "DETAIL_REQUEST_FAILURE",
      failure: { kind: "HTTP", status: 503, retryable: true },
    };
    const parsedFailure: SavedPlaceCardDetailV2Input = {
      kind: "DETAIL_RESPONSE",
      response: parseSavedPlaceCardDetailV2Response(fixture("detail-v2-failed.json")),
    };
    expect(requestFailure.kind).toBe("DETAIL_REQUEST_FAILURE");
    expect(parsedFailure.kind).toBe("DETAIL_RESPONSE");
    if (parsedFailure.kind === "DETAIL_RESPONSE") {
      expect(parsedFailure.response.placeEnrichment?.status).toBe("FAILED");
    }
  });

  it("publishes v2 only through the existing query namespace and subpath", () => {
    expect(shared.placeCardQueryContract.parseSavedPlaceCardDetailV2Response)
      .toBe(parseSavedPlaceCardDetailV2Response);
    expect(querySubpath.parseSavedPlaceCardDetailV2Response)
      .toBe(parseSavedPlaceCardDetailV2Response);
    expect("parseSavedPlaceCardDetailV2Response" in shared).toBe(false);
  });
});
