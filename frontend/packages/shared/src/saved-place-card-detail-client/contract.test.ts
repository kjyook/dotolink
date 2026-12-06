import { readFileSync, readdirSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import * as subpath from "@pinpop/shared/saved-place-card-detail-client";
import {
  SAVED_PLACE_CARD_DETAIL_ACTIVITY_POLICY,
  SAVED_PLACE_CARD_DETAIL_FIXTURE_PROFILE,
  SAVED_PLACE_CARD_DETAIL_REQUEST_POLICY,
  admitSavedPlaceCardDetailResponseHead,
  admitSavedPlaceCardDetailStreamChunk,
  buildSavedPlaceCardDetailRequestPath,
  classifySavedPlaceCardDetailBodyReadFailure,
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailPresentation,
} from "./index";

const CARD_ID = "10000000-0000-4000-8000-000000000149";
const resolved = `https://pinpop.example/api/v2/saved-place-cards/${CARD_ID}`;
const utf8Length = (value: string): number => {
  let length = 0;
  for (const character of value) {
    const codePoint = character.codePointAt(0) ?? 0;
    length +=
      codePoint <= 0x7f
        ? 1
        : codePoint <= 0x7ff
          ? 2
          : codePoint <= 0xffff
            ? 3
            : 4;
  }
  return length;
};

describe("saved place card detail request perimeter", () => {
  it("fixes the exact bounded no-store request policy and target", () => {
    expect(SAVED_PLACE_CARD_DETAIL_REQUEST_POLICY).toEqual({
      method: "GET",
      body: null,
      cache: "no-store",
      redirect: "error",
      accept: "application/json, application/problem+json",
      deadlineMs: 8_000,
      successBodyMaxBytes: 256 * 1_024,
      problemBodyMaxBytes: 8 * 1_024,
      pollIntervalMs: 2_000,
      maximumLogicalDispatches: 6,
      pollCeilingMs: 12_000,
    });
    expect(buildSavedPlaceCardDetailRequestPath(CARD_ID)).toBe(
      `/api/v2/saved-place-cards/${CARD_ID}`,
    );
    expect(() => buildSavedPlaceCardDetailRequestPath(" INVALID ")).toThrow();
    expect(SAVED_PLACE_CARD_DETAIL_ACTIVITY_POLICY).toEqual({
      shimmerCycleMs: 1_200,
      shimmerWhiteCircleBacking: false,
      reduceMotionReplacement: "STATIC_HIGHLIGHT",
    });
  });

  it("admits only exact final targets, statuses, media grammar, and declared caps", () => {
    expect(
      admitSavedPlaceCardDetailResponseHead({
        status: 200,
        redirected: false,
        responseUrl: resolved,
        expectedResolvedUrl: resolved,
        contentType: "application/json; charset=\"UTF-8\"",
        contentLength: String(256 * 1_024),
      }),
    ).toEqual({ kind: "SUCCESS", bodyLimitBytes: 256 * 1_024 });
    expect(
      admitSavedPlaceCardDetailResponseHead({
        status: 200,
        redirected: false,
        responseUrl: "",
        expectedResolvedUrl: resolved,
        contentType: "application/json",
        contentLength: null,
      }),
    ).toEqual({ kind: "SUCCESS", bodyLimitBytes: 256 * 1_024 });
    expect(
      admitSavedPlaceCardDetailResponseHead({
        status: 404,
        redirected: false,
        responseUrl: resolved,
        expectedResolvedUrl: resolved,
        contentType: "APPLICATION/PROBLEM+JSON;CHARSET=UTF-8",
        contentLength: String(8 * 1_024),
      }),
    ).toEqual({ kind: "PROBLEM", bodyLimitBytes: 8 * 1_024 });
    for (const status of [400, 599]) {
      expect(
        admitSavedPlaceCardDetailResponseHead({
          status,
          redirected: false,
          responseUrl: resolved,
          expectedResolvedUrl: resolved,
          contentType: "application/problem+json",
          contentLength: null,
        }),
      ).toEqual({ kind: "PROBLEM", bodyLimitBytes: 8 * 1_024 });
    }

    for (const changed of [
      { redirected: true },
      { responseUrl: `${resolved}?leak=1` },
      { contentType: null },
      { contentType: "application/json; profile=x" },
      { contentType: "application/json; charset=utf-8; charset=utf-8" },
      { contentType: "application/json; charſet=utf-8" },
      { contentType: "application/json, text/plain" },
      { contentType: "application/json\u0007" },
      { contentLength: "8192, 8192" },
      { contentLength: "-1" },
      { contentLength: String(256 * 1_024 + 1) },
      { status: 201 },
    ]) {
      expect(
        admitSavedPlaceCardDetailResponseHead({
          status: 200,
          redirected: false,
          responseUrl: resolved,
          expectedResolvedUrl: resolved,
          contentType: "application/json",
          contentLength: null,
          ...changed,
        }).kind,
      ).toBe("INVALID_RESPONSE");
    }

    for (const changed of [
      { status: 399 },
      { status: 600 },
      { contentType: "application/json" },
      { contentType: "application/problem+json; charset=shift_jis" },
      { contentLength: String(8 * 1_024 + 1) },
    ]) {
      expect(
        admitSavedPlaceCardDetailResponseHead({
          status: 404,
          redirected: false,
          responseUrl: resolved,
          expectedResolvedUrl: resolved,
          contentType: "application/problem+json",
          contentLength: null,
          ...changed,
        }).kind,
      ).toBe("INVALID_RESPONSE");
    }
  });

  it("separates retryable transport, invalid response, and silent lifecycle abort", () => {
    for (const bodyLimitBytes of [256 * 1_024, 8 * 1_024] as const) {
      expect(
        admitSavedPlaceCardDetailStreamChunk({
          receivedBytesBefore: bodyLimitBytes - 1,
          nextChunkBytes: 1,
          bodyLimitBytes,
        }),
      ).toEqual({ kind: "ACCEPTED", receivedBytes: bodyLimitBytes });
      expect(
        admitSavedPlaceCardDetailStreamChunk({
          receivedBytesBefore: bodyLimitBytes,
          nextChunkBytes: 1,
          bodyLimitBytes,
        }),
      ).toEqual({
        kind: "INVALID_RESPONSE",
        failure: { kind: "INVALID_RESPONSE", retryable: false },
      });
    }
    expect(
      admitSavedPlaceCardDetailStreamChunk({
        receivedBytesBefore: Number.MAX_SAFE_INTEGER,
        nextChunkBytes: 1,
        bodyLimitBytes: 8 * 1_024,
      }).kind,
    ).toBe("INVALID_RESPONSE");
    expect(classifySavedPlaceCardDetailBodyReadFailure("NETWORK")).toEqual({
      kind: "TRANSPORT",
      retryable: true,
    });
    expect(classifySavedPlaceCardDetailBodyReadFailure("DEADLINE")).toEqual({
      kind: "TRANSPORT",
      retryable: true,
    });
    expect(
      classifySavedPlaceCardDetailBodyReadFailure("BODY_INTERRUPTED"),
    ).toEqual({ kind: "TRANSPORT", retryable: true });
    expect(
      classifySavedPlaceCardDetailBodyReadFailure("MALFORMED_JSON_OR_CONTRACT"),
    ).toEqual({ kind: "INVALID_RESPONSE", retryable: false });
    expect(
      classifySavedPlaceCardDetailBodyReadFailure(
        "DECLARED_OR_STREAMED_OVERSIZE",
      ),
    ).toEqual({ kind: "INVALID_RESPONSE", retryable: false });
    expect(classifySavedPlaceCardDetailBodyReadFailure("LIFECYCLE_ABORT"))
      .toBeNull();
  });
});

describe("saved place card detail public contract", () => {
  it("publishes one additive package subpath and root namespace without flattening", () => {
    expect(
      shared.placeCardDetailClientContract
        .projectSavedPlaceCardDetailPresentation,
    ).toBe(projectSavedPlaceCardDetailPresentation);
    expect(subpath.projectSavedPlaceCardDetailPresentation).toBe(
      projectSavedPlaceCardDetailPresentation,
    );
    expect(
      (shared as Record<string, unknown>)[
        "projectSavedPlaceCardDetailPresentation"
      ],
    ).toBeUndefined();
    expect(
      (subpath as Record<string, unknown>)[
        "activateSavedPlaceCardDetailExternalAction"
      ],
    ).toBeUndefined();
    expect(
      (subpath as Record<string, unknown>)[
        "projectSavedPlaceCardDetailPreparingDelayed"
      ],
    ).toBeUndefined();
    expect(
      (subpath as Record<string, unknown>)[
        "projectSavedPlaceCardDetailConfirmedSession"
      ],
    ).toBeUndefined();
    const packageJson = JSON.parse(
      readFileSync(new URL("../../package.json", import.meta.url), {
        encoding: "utf8",
      }),
    ) as { exports: Record<string, unknown> };
    expect(packageJson.exports["./saved-place-card-detail-client"]).toEqual({
      types: "./src/saved-place-card-detail-client/index.ts",
      default: "./src/saved-place-card-detail-client/index.ts",
    });
  });

  it("exports the shared parser-bound fixture profile", () => {
    expect(SAVED_PLACE_CARD_DETAIL_FIXTURE_PROFILE).toMatchObject({
      viewportWidths: [320, 390, 480],
      nativeTextScales: [1, 2],
      webTextZoomPercents: [100, 200],
      sourceContextMaximum: 20,
      sourceSummaryMaximumUtf8Bytes: 600,
      sourceKeywordsPerContextMaximum: 5,
      sourceKeywordMaximumUtf8Bytes: 64,
      heroKeywordMaximum: 5,
      captionHoursMaximum: 4,
      enrichmentFactsMaximum: 20,
      representativeMenuMaximum: 8,
      enrichmentCitationsMaximum: 32,
      summaryItemsMaximum: 15,
      citationsPerSummaryItemMaximum: 9,
      enrichmentKeywordsMaximum: 45,
      regularBusinessDays: 7,
      businessHoursExceptionsMaximum: 8,
      intervalsPerScheduleEntryMaximum: 3,
      effectiveKakaoCitationMaximum: 1,
    });
    expect(Object.isFrozen(SAVED_PLACE_CARD_DETAIL_FIXTURE_PROFILE)).toBe(true);
  });

  it("builds shared parser-valid maximum Kakao and Caption fixtures", () => {
    const { maximumKakao, maximumCaption } =
      createSavedPlaceCardDetailR26Fixtures();
    expect(maximumKakao.bodyUtf8Bytes).toBe(256 * 1_024);
    expect(utf8Length(maximumKakao.bodyJson)).toBe(256 * 1_024);
    expect(utf8Length(`${maximumKakao.bodyJson} `)).toBe(
      256 * 1_024 + 1,
    );
    expect(() => JSON.parse(`${maximumKakao.bodyJson} `)).not.toThrow();

    const response = maximumKakao.response;
    const enrichment = response.placeEnrichment!;
    expect(response.sources.items).toHaveLength(20);
    expect(response.sourceContexts).toHaveLength(20);
    expect(response.sharedPlaceClaims).toHaveLength(60);
    expect(enrichment.facts).toHaveLength(20);
    expect(
      Object.fromEntries(
        ["SIGNATURE_FEATURE", "REPRESENTATIVE_MENU", "PARKING", "PRICE_RANGE"]
          .map((type) => [
            type,
            enrichment.facts.filter((fact) => fact.type === type).length,
          ]),
      ),
    ).toEqual({
      SIGNATURE_FEATURE: 8,
      REPRESENTATIVE_MENU: 8,
      PARKING: 1,
      PRICE_RANGE: 3,
    });
    expect(enrichment.citations).toHaveLength(32);
    expect(enrichment.summaryItems).toHaveLength(15);
    expect(enrichment.summaryItems[0]?.factIds).toHaveLength(3);
    expect(enrichment.summaryItems[0]?.citationIds).toHaveLength(9);
    expect(enrichment.keywords).toHaveLength(45);
    expect(utf8Length(response.sourceContexts[0]!.summary!))
      .toBe(600);
    expect(utf8Length(response.sourceContexts[0]!.keywords[0]!))
      .toBe(64);
    expect(utf8Length(enrichment.summaryItems[0]!.text))
      .toBe(512);
    expect(utf8Length(enrichment.keywords[0]!)).toBe(256);
    expect(utf8Length(enrichment.citations[0]!.sourceUrl))
      .toBe(2_048);
    expect(utf8Length(enrichment.citations[0]!.sourceTitle!))
      .toBe(256);
    expect(enrichment.businessHours.status).toBe("AVAILABLE");
    if (enrichment.businessHours.status === "AVAILABLE") {
      expect(enrichment.businessHours.value.days).toHaveLength(7);
      expect(enrichment.businessHours.value.exceptions).toHaveLength(8);
      expect(enrichment.businessHours.value.days[0]?.openIntervals).toHaveLength(3);
      expect(enrichment.businessHours.value.days[0]?.breakIntervals).toHaveLength(3);
      expect(enrichment.businessHours.citationIds).toHaveLength(1);
    }
    expect(maximumCaption.response.placeEnrichment).toBeNull();
    expect(maximumCaption.response.sourceContexts[0]?.businessHours).toHaveLength(4);
  });

  it("contains no platform, runtime clock, network, storage, log, analytics, or mutation dependency", () => {
    const directory = new URL("./", import.meta.url);
    const source = readdirSync(directory)
      .filter((name) => name.endsWith(".ts") && !name.endsWith(".test.ts"))
      .map((name) =>
        readFileSync(new URL(name, directory), { encoding: "utf8" }),
      )
      .join("\n");
    expect(source).not.toMatch(/from ["'](?:react|react-native|next)/u);
    expect(source).not.toMatch(
      /\b(?:fetch|setTimeout|setInterval|localStorage|sessionStorage|AsyncStorage|Linking|window\.open|Date\.now|Intl\.)\b/u,
    );
    expect(source).not.toMatch(/console\.|analytics|metric|provider request/iu);
    expect(source).not.toMatch(
      /ADD_CALENDAR|OPEN_MORE_MENU|OPEN_SHARE_SHEET|navigator\.share/u,
    );
  });
});
