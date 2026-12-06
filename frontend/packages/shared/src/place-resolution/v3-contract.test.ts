import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import { PlaceResolutionContractViolation } from "./parse";
import { parsePlaceCandidateResolutionResponseV3 } from "./v3-parse";
import { projectSourcePresentationV3 } from "./v3-projection";
import {
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
} from "./v3-types";
import type { PlaceCandidateResolutionResponseV3 } from "./v3-types";

const fixture = (name: string): Record<string, unknown> =>
  JSON.parse(readFileSync(new URL(
    `../../../../../backend/src/test/resources/place-resolution/contract/${name}`,
    import.meta.url,
  ), { encoding: "utf8" })) as Record<string, unknown>;

const successfulReasonCode: PlaceCandidateResolutionResponseV3["reasonCode"] = null;

const utf8ByteLength = (value: string): number => {
  let bytes = 0;
  for (const codePoint of value) {
    const scalar = codePoint.codePointAt(0)!;
    bytes += scalar <= 0x7f ? 1 : scalar <= 0x7ff ? 2 : scalar <= 0xffff ? 3 : 4;
  }
  return bytes;
};

const readyV3 = (name = "place-resolution-ready-address-hint.json"): Record<string, unknown> => {
  const value = fixture(name);
  value.schemaVersion = PLACE_RESOLUTION_V3_SCHEMA_VERSION;
  value.processingPolicy = PLACE_RESOLUTION_V3_PROCESSING_POLICY;
  const context = value.contextExtraction as Record<string, unknown>;
  context.origin = "GEMINI_CURRENT_REQUEST";
  const document = value.document as Record<string, unknown>;
  (document.provenance as Record<string, unknown>).profileVersion =
    PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION;
  const entries = Object.entries(value);
  const collectionIndex = entries.findIndex(([key]) => key === "collectionContext");
  return Object.fromEntries([
    ...entries.slice(0, collectionIndex + 1),
    ["sourcePresentation", {
      status: "AVAILABLE",
      title: "성수에서 찾은 조용한 카페",
      tags: [{ type: "CATEGORY", text: "카페" }, { type: "REGION", text: "성수" }],
    }],
    ...entries.slice(collectionIndex + 1),
  ]);
};

describe("place-resolution v3 contract", () => {
  it("keeps the successful root reason nullable", () => {
    expect(successfulReasonCode).toBeNull();
  });

  it("parses the exact Backend-serialized v3 golden bytes", () => {
    const response = parsePlaceCandidateResolutionResponseV3(
      JSON.parse(readFileSync(new URL(
        "./fixtures/place-resolution-v3-disabled-cache.json",
        import.meta.url,
      ), { encoding: "utf8" })) as Record<string, unknown>,
    );
    expect(response.schemaVersion).toBe(PLACE_RESOLUTION_V3_SCHEMA_VERSION);
    expect(response.contextExtraction).toEqual({
      status: "DISABLED",
      reasonCode: "SOURCE_CONTEXT_CACHE_DISABLED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    });
  });

  it("accepts a strict source presentation without changing the v2 parser", () => {
    const response = parsePlaceCandidateResolutionResponseV3(readyV3());
    expect(response.schemaVersion).toBe(PLACE_RESOLUTION_V3_SCHEMA_VERSION);
    expect(response.contextExtraction.origin).toBe("GEMINI_CURRENT_REQUEST");
    expect(projectSourcePresentationV3(response)).toEqual({
      title: "성수에서 찾은 조용한 카페",
      tags: [{ type: "CATEGORY", text: "카페" }, { type: "REGION", text: "성수" }],
    });
  });

  it("preserves Backend-verified shorthand regions and explicit selection with a road locality omission", () => {
    const value = readyV3("place-resolution-ready-verified-region.json");
    const caption = (value.document as Record<string, unknown>).caption as Record<string, unknown>;
    caption.text = "대구 삼덕동\n카페 알파";
    caption.byteLength = utf8ByteLength(caption.text as string);
    const collection = value.collectionContext as Record<string, unknown>;
    collection.regionText = {
      value: "대구 삼덕동",
      evidence: { channel: "CAPTION", quote: "대구 삼덕동", startCodePoint: 0, endCodePoint: 6 },
      warningCodes: [],
    };
    const place = (value.places as Record<string, unknown>[])[0]!;
    (place.placeName as Record<string, unknown>).evidence = {
      channel: "CAPTION", quote: "카페 알파", startCodePoint: 7, endCodePoint: 12,
    };
    place.effectiveRegion = {
      source: "COLLECTION",
      displayText: "대구 삼덕동",
      canonicalFirstLevel: "대구광역시",
      lowerLevelTokens: ["삼덕동"],
      canonicalProvenance: "ALIAS_TABLE",
      policyVersion: "korean-admin-region-v1",
    };
    const candidate = ((place.lookup as Record<string, unknown>).candidates as Record<string, unknown>[])[0]!;
    candidate.placeName = "카페 알파";
    candidate.addressName = "대구 중구 삼덕동2가 10";
    candidate.roadAddressName = "대구 중구 테스트로 10";
    value.sourcePresentation = { status: "AVAILABLE", title: "카페 알파 소개", tags: [] };

    const response = parsePlaceCandidateResolutionResponseV3(value);
    const lookup = response.places[0]!.lookup;
    expect(lookup).toMatchObject({
      status: "SINGLE_CANDIDATE", observedCount: 1, retainedCount: 1, rejectedCount: 0,
      requiresSelection: true, regionPolicyVersion: "korean-admin-region-v1",
    });
    expect(lookup.candidates[0]!.regionMatch).toBe("VERIFIED");
    expect(response.places[0]!.effectiveRegion?.lowerLevelTokens).toEqual(["삼덕동"]);

    candidate.regionMatch = "UNVERIFIED";
    expect(() => parsePlaceCandidateResolutionResponseV3(value))
      .toThrowError(PlaceResolutionContractViolation);
  });

  it("rejects unknown members, invalid source text and provenance/null mismatches", () => {
    const unknown = readyV3();
    unknown.extra = true;
    expect(() => parsePlaceCandidateResolutionResponseV3(unknown))
      .toThrowError(PlaceResolutionContractViolation);

    const hashtag = readyV3();
    ((hashtag.sourcePresentation as Record<string, unknown>).tags as Record<string, unknown>[])[0]!.text = "#카페";
    expect(() => parsePlaceCandidateResolutionResponseV3(hashtag))
      .toThrowError(PlaceResolutionContractViolation);

    const absent = readyV3();
    absent.sourcePresentation = null;
    expect(() => parsePlaceCandidateResolutionResponseV3(absent))
      .toThrowError(PlaceResolutionContractViolation);

    const surrogate = readyV3();
    (surrogate.sourcePresentation as Record<string, unknown>).title = "카페\uD800";
    expect(() => parsePlaceCandidateResolutionResponseV3(surrogate))
      .toThrowError(PlaceResolutionContractViolation);
  });

  it("accepts the exact disabled-cache terminal and rejects tuple drift", () => {
    const value = fixture("place-resolution-disabled-feature.json");
    value.schemaVersion = PLACE_RESOLUTION_V3_SCHEMA_VERSION;
    value.processingPolicy = PLACE_RESOLUTION_V3_PROCESSING_POLICY;
    value.contextExtraction = {
      status: "DISABLED",
      reasonCode: "SOURCE_CONTEXT_CACHE_DISABLED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    };
    const entries = Object.entries(value);
    const collectionIndex = entries.findIndex(([key]) => key === "collectionContext");
    const v3 = Object.fromEntries([
      ...entries.slice(0, collectionIndex + 1),
      ["sourcePresentation", null],
      ...entries.slice(collectionIndex + 1),
    ]);
    const response = parsePlaceCandidateResolutionResponseV3(v3);
    expect(response.status).toBe("DISABLED");

    v3.retryable = true;
    expect(() => parsePlaceCandidateResolutionResponseV3(v3))
      .toThrowError(PlaceResolutionContractViolation);

    v3.retryable = false;
    v3.document = readyV3().document;
    (v3.acquisition as Record<string, unknown>).status = "SUCCEEDED";
    (v3.acquisition as Record<string, unknown>).reasonCode = null;
    (v3.cleanup as Record<string, unknown>).status = "SUCCEEDED";
    expect(() => parsePlaceCandidateResolutionResponseV3(v3))
      .toThrowError(PlaceResolutionContractViolation);

    v3.document = null;
    (v3.acquisition as Record<string, unknown>).status = "NOT_STARTED";
    (v3.cleanup as Record<string, unknown>).status = "NOT_APPLICABLE";
    (v3.contextExtraction as Record<string, unknown>).origin = "GEMINI_CURRENT_REQUEST";
    expect(() => parsePlaceCandidateResolutionResponseV3(v3))
      .toThrowError(PlaceResolutionContractViolation);
  });

  it("rejects a cache-policy terminal without its acquisition evidence", () => {
    const value = readyV3();
    value.contextExtraction = {
      status: "CACHE_POLICY_BLOCKED",
      reasonCode: "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    };
    value.collectionContext = null;
    value.sourcePresentation = null;
    value.places = [];
    value.saveProof = null;
    value.status = "POLICY_BLOCKED";
    value.reasonCode = "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED";
    value.warningCodes = [];
    value.retryable = false;
    (value.acquisition as Record<string, unknown>).status = "NOT_STARTED";
    (value.acquisition as Record<string, unknown>).reasonCode = null;
    (value.cleanup as Record<string, unknown>).status = "NOT_APPLICABLE";

    expect(() => parsePlaceCandidateResolutionResponseV3(value))
      .toThrowError(PlaceResolutionContractViolation);
  });

  it("rejects hidden acquisition and cleanup tuple drift before cache shadowing", () => {
    const disabled = fixture("place-resolution-disabled-feature.json");
    disabled.schemaVersion = PLACE_RESOLUTION_V3_SCHEMA_VERSION;
    disabled.processingPolicy = PLACE_RESOLUTION_V3_PROCESSING_POLICY;
    disabled.contextExtraction = {
      status: "DISABLED",
      reasonCode: "SOURCE_CONTEXT_CACHE_DISABLED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    };
    const disabledEntries = Object.entries(disabled);
    const collectionIndex = disabledEntries.findIndex(([key]) => key === "collectionContext");
    const disabledV3 = Object.fromEntries([
      ...disabledEntries.slice(0, collectionIndex + 1),
      ["sourcePresentation", null],
      ...disabledEntries.slice(collectionIndex + 1),
    ]);
    (disabledV3.acquisition as Record<string, unknown>).reasonCode = "BAD";
    (disabledV3.acquisition as Record<string, unknown>).retryable = true;
    (disabledV3.acquisition as Record<string, unknown>).warningCodes = ["BAD"];
    expect(() => parsePlaceCandidateResolutionResponseV3(disabledV3))
      .toThrowError(PlaceResolutionContractViolation);

    const unauthorized = readyV3();
    unauthorized.document = null;
    unauthorized.access = {
      decision: "NOT_EVALUATED",
      policyVersion: "PUBLIC_URL_TRANSIENT_PREVIEW_V1",
    };
    unauthorized.contextExtraction = {
      status: "CACHE_POLICY_BLOCKED",
      reasonCode: "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    };
    unauthorized.collectionContext = null;
    unauthorized.sourcePresentation = null;
    unauthorized.places = [];
    unauthorized.saveProof = null;
    unauthorized.status = "POLICY_BLOCKED";
    unauthorized.reasonCode = "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED";
    unauthorized.warningCodes = [];
    unauthorized.retryable = false;
    unauthorized.acquisition = {
      status: "FAILED",
      reasonCode: "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED",
      retryable: true,
      warningCodes: [],
    };
    unauthorized.cleanup = {
      status: "SUCCEEDED",
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    };
    expect(() => parsePlaceCandidateResolutionResponseV3(unauthorized))
      .toThrowError(PlaceResolutionContractViolation);

    (unauthorized.acquisition as Record<string, unknown>).retryable = false;
    expect(parsePlaceCandidateResolutionResponseV3(unauthorized).status)
      .toBe("POLICY_BLOCKED");

    (unauthorized.cleanup as Record<string, unknown>).reasonCode = "BAD";
    (unauthorized.cleanup as Record<string, unknown>).retryable = true;
    (unauthorized.cleanup as Record<string, unknown>).warningCodes = ["BAD"];
    expect(() => parsePlaceCandidateResolutionResponseV3(unauthorized))
      .toThrowError(PlaceResolutionContractViolation);
  });

  it("preserves the acquired document when a cache miss finds Gemini disabled", () => {
    const value = readyV3();
    value.contextExtraction = {
      status: "DISABLED",
      reasonCode: "GEMINI_DISABLED",
      retryable: false,
      warningCodes: [],
      origin: "NONE",
    };
    value.collectionContext = null;
    value.sourcePresentation = null;
    value.places = [];
    value.saveProof = null;
    value.status = "DISABLED";
    value.reasonCode = "PROVIDER_DISABLED";
    value.warningCodes = [];
    value.retryable = false;

    const response = parsePlaceCandidateResolutionResponseV3(value);
    expect(response.document).not.toBeNull();
    expect(response.contextExtraction.origin).toBe("NONE");
  });
});
