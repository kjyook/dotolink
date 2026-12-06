import { readdirSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import {
  PlaceResolutionContractViolation,
  parsePlaceCandidateResolutionRequest,
  parsePlaceCandidateResolutionResponse,
} from "./parse";
import { isPlaceResolutionSourcePreviewUrl } from "./source-preview";
import {
  CONTEXT_EXTRACTION_STATUSES,
  EFFECTIVE_REGION_SOURCES,
  PLACE_LOOKUP_STATUSES,
  REGION_MATCHES,
  REGION_STATUSES,
  RESOLUTION_STATUSES,
  RESOLUTION_WARNING_CODES,
} from "./types";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/place-resolution/contract/",
  import.meta.url,
);
const INVALID_DIR = new URL("invalid/", FIXTURE_DIR);

const listJson = (directory: URL): string[] =>
  readdirSync(directory)
    .filter((name) => name.endsWith(".json"))
    .sort();

const readRaw = (directory: URL, name: string): string =>
  readFileSync(new URL(name, directory), { encoding: "utf8" });

const cloneFixture = (
  fixture: Record<string, unknown>,
): Record<string, unknown> =>
  JSON.parse(JSON.stringify(fixture)) as Record<string, unknown>;

const validNames = listJson(FIXTURE_DIR);
const invalidNames = listJson(INVALID_DIR);

describe("place-resolution canonical contract fixtures", () => {
  it("finds the serializer-owned fixture corpus", () => {
    expect(validNames.length).toBeGreaterThanOrEqual(12);
    expect(invalidNames.length).toBeGreaterThanOrEqual(4);
  });

  it.each(validNames)("accepts and byte-round-trips %s", (name) => {
    const raw = readRaw(FIXTURE_DIR, name);
    const fixture: unknown = JSON.parse(raw);
    const response = parsePlaceCandidateResolutionResponse(fixture);

    expect(JSON.stringify(response)).toBe(raw.trimEnd());
    expect(JSON.parse(JSON.stringify(response))).toEqual(fixture);
  });

  it.each(invalidNames)(
    "rejects invalid/%s with the typed violation",
    (name) => {
      const fixture: unknown = JSON.parse(readRaw(INVALID_DIR, name));
      expect(() => parsePlaceCandidateResolutionResponse(fixture)).toThrowError(
        PlaceResolutionContractViolation,
      );
    },
  );
});

describe("place-resolution public parser boundaries", () => {
  it("keeps the source-preview host perimeter exact and byte-preserving", () => {
    const preview = "HTTPS://EDGE.FBCDN.NET/v/source.jpg?opaque=1";
    expect(isPlaceResolutionSourcePreviewUrl(preview)).toBe(true);
    expect(
      isPlaceResolutionSourcePreviewUrl(
        "https://edge.fbcdn.net:443/v/source.jpg",
      ),
    ).toBe(true);
    expect(
      isPlaceResolutionSourcePreviewUrl(
        `https://${"a".repeat(64)}.fbcdn.net/v/source.jpg`,
      ),
    ).toBe(true);

    for (const invalid of [
      "http://edge.fbcdn.net/v/source.jpg",
      "https://fbcdn.net.evil.invalid/v/source.jpg",
      "https://user@edge.fbcdn.net/v/source.jpg",
      "https://edge.fbcdn.net:444/v/source.jpg",
      "https://edge.fbcdn.net:/v/source.jpg",
      "https://edge.fbcdn.net:0443/v/source.jpg",
      "https://edge.fbcdn.net/v/source.jpg#fragment",
      "https://127.0.0.1/v/source.jpg",
      "https://.fbcdn.net/v/source.jpg",
      "https://a..fbcdn.net/v/source.jpg",
      "https://-a.fbcdn.net/v/source.jpg",
      "https://a-.fbcdn.net/v/source.jpg",
      "https://cdninstagram.com/%zz",
      "https://cdninstagram.com/{",
      "https://cdninstagram.com/|",
      "https://cdninstagram.com/[/source.jpg",
      "https://edge.fbcdn.net/v/source.jpg\n",
    ]) {
      expect(isPlaceResolutionSourcePreviewUrl(invalid), invalid).toBe(false);
    }
  });

  it("accepts only the exact request object shape", () => {
    expect(
      parsePlaceCandidateResolutionRequest({
        url: "https://www.instagram.com/p/Abcde12345/",
      }),
    ).toEqual({ url: "https://www.instagram.com/p/Abcde12345/" });
    expect(() =>
      parsePlaceCandidateResolutionRequest({ url: "x", extra: true }),
    ).toThrowError(PlaceResolutionContractViolation);
  });

  it("exports every approved closed set without aliases", () => {
    expect(RESOLUTION_STATUSES).toHaveLength(11);
    expect(CONTEXT_EXTRACTION_STATUSES).toHaveLength(11);
    expect(PLACE_LOOKUP_STATUSES).toHaveLength(8);
    expect(REGION_MATCHES).toHaveLength(3);
    expect(REGION_STATUSES).toHaveLength(3);
    expect(EFFECTIVE_REGION_SOURCES).toHaveLength(3);
    expect(RESOLUTION_WARNING_CODES).toHaveLength(7);
    expect(shared.parsePlaceCandidateResolutionRequest).toBe(
      parsePlaceCandidateResolutionRequest,
    );
    expect(shared.parsePlaceCandidateResolutionResponse).toBe(
      parsePlaceCandidateResolutionResponse,
    );
    expect(shared.parseExtractionPreviewResponse).toBeTypeOf("function");
    expect(shared.parseExtractionProblemResponse).toBeTypeOf("function");
  });

  it("rejects legacy and incomplete v2 envelopes before projection", () => {
    const ready = JSON.parse(
      readRaw(FIXTURE_DIR, "place-resolution-ready-address-hint.json"),
    ) as Record<string, unknown>;

    expect(() =>
      parsePlaceCandidateResolutionResponse({
        ...ready,
        schemaVersion: "instagram-place-candidate-resolution.v1",
      }),
    ).toThrowError(PlaceResolutionContractViolation);

    const missingPreview = cloneFixture(ready);
    delete (missingPreview["document"] as Record<string, unknown>)[
      "previewImageUrl"
    ];
    expect(() =>
      parsePlaceCandidateResolutionResponse(missingPreview),
    ).toThrowError(PlaceResolutionContractViolation);

    const missingProof = cloneFixture(ready);
    delete missingProof["saveProof"];
    expect(() =>
      parsePlaceCandidateResolutionResponse(missingProof),
    ).toThrowError(PlaceResolutionContractViolation);
  });

  it("closes preview URL, opaque proof, and eligibility-warning tuples", () => {
    const ready = JSON.parse(
      readRaw(FIXTURE_DIR, "place-resolution-ready-address-hint.json"),
    ) as Record<string, unknown>;

    const invalidPreview = cloneFixture(ready);
    (invalidPreview["document"] as Record<string, unknown>)["previewImageUrl"] =
      "https://cdninstagram.com.evil.invalid/preview.jpg";
    expect(() =>
      parsePlaceCandidateResolutionResponse(invalidPreview),
    ).toThrowError(PlaceResolutionContractViolation);

    expect(() =>
      parsePlaceCandidateResolutionResponse({
        ...ready,
        saveProof: "ppsp1.bad",
      }),
    ).toThrowError(PlaceResolutionContractViolation);
    expect(() =>
      parsePlaceCandidateResolutionResponse({ ...ready, saveProof: null }),
    ).toThrowError(PlaceResolutionContractViolation);
    expect(() =>
      parsePlaceCandidateResolutionResponse({
        ...ready,
        warningCodes: [
          ...(ready["warningCodes"] as readonly string[]),
          "SAVE_PROOF_UNAVAILABLE",
        ],
      }),
    ).toThrowError(PlaceResolutionContractViolation);

    const disabled = JSON.parse(
      readRaw(FIXTURE_DIR, "place-resolution-disabled-feature.json"),
    ) as Record<string, unknown>;
    expect(() =>
      parsePlaceCandidateResolutionResponse({
        ...disabled,
        saveProof: "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
      }),
    ).toThrowError(PlaceResolutionContractViolation);
  });
});
