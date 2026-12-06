import { readdirSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import { codePointLength, codePointSlice, lowestOccurrenceStart } from "./code-points";
import {
  ExtractionContractViolation,
  parseExtractionPreviewRequest,
  parseExtractionPreviewResponse,
  parseExtractionProblemResponse,
} from "./parse";
import type { InputRouteKind } from "./types";
import { isCanonicalInstagramPreviewUrl, parseCanonicalInstagramUrl } from "./url";

/**
 * Locks TypeScript against the same canonical JSON resources as the Java
 * suite (backend/src/test/resources/url-preview/contract): both sides must
 * accept, reject and re-serialize exactly the same documents.
 */

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/url-preview/contract/",
  import.meta.url,
);
const INVALID_DIR = new URL("invalid/", FIXTURE_DIR);

const readJson = (directory: URL, name: string): unknown =>
  JSON.parse(readFileSync(new URL(name, directory), { encoding: "utf8" }));

const listJson = (directory: URL): string[] =>
  readdirSync(directory)
    .filter((name) => name.endsWith(".json"))
    .sort();

const validResponseNames = listJson(FIXTURE_DIR).filter((name) =>
  name.startsWith("preview-response-"),
);
const problemNames = listJson(FIXTURE_DIR).filter((name) => name.startsWith("problem-"));
const invalidNames = listJson(INVALID_DIR);

interface UrlCases {
  readonly accept: readonly {
    readonly url: string;
    readonly normalizedUrl: string;
    readonly inputRouteKind: InputRouteKind;
    readonly shortcode: string;
  }[];
  readonly reject: readonly { readonly url: string; readonly problemCode: string }[];
}

interface IntegerTokenCases {
  readonly accept: readonly { readonly json: string; readonly expected: number }[];
  readonly reject: readonly { readonly json: string }[];
}

describe("canonical contract fixtures", () => {
  it("finds the shared fixture corpus", () => {
    expect(validResponseNames.length).toBeGreaterThanOrEqual(10);
    expect(problemNames.length).toBeGreaterThanOrEqual(3);
    expect(invalidNames.length).toBeGreaterThanOrEqual(14);
  });

  it.each(validResponseNames)("accepts and round-trips %s", (name) => {
    const fixture = readJson(FIXTURE_DIR, name);
    const response = parseExtractionPreviewResponse(fixture);
    expect(JSON.parse(JSON.stringify(response))).toEqual(fixture);
  });

  it.each(problemNames)("accepts and round-trips %s", (name) => {
    const fixture = readJson(FIXTURE_DIR, name);
    const problem = parseExtractionProblemResponse(fixture);
    expect(JSON.parse(JSON.stringify(problem))).toEqual(fixture);
  });

  it.each(invalidNames)("rejects invalid/%s", (name) => {
    const fixture = readJson(INVALID_DIR, name);
    const parse = name.startsWith("request-")
      ? () => parseExtractionPreviewRequest(fixture)
      : name.startsWith("problem-")
        ? () => parseExtractionProblemResponse(fixture)
        : () => parseExtractionPreviewResponse(fixture);
    expect(parse).toThrowError(ExtractionContractViolation);
  });
});

describe("cross-runtime canonical rejection edges", () => {
  const integerTokenCases = readJson(FIXTURE_DIR, "integer-token-cases.json") as IntegerTokenCases;

  it("treats integral IEEE-754 JSON numbers as integers regardless of token spelling", () => {
    for (const accepted of integerTokenCases.accept) {
      const value: unknown = JSON.parse(accepted.json);
      expect(value).toBe(accepted.expected);
      expect(Number.isInteger(value)).toBe(true);
    }
    for (const rejected of integerTokenCases.reject) {
      const value: unknown = JSON.parse(rejected.json);
      expect(Number.isInteger(value)).toBe(false);
    }
  });

  it("uses the same precision-loss semantics through both public parsers", () => {
    const problem = parseExtractionProblemResponse(
      readJson(FIXTURE_DIR, "precision-problem-status-rounded.json"),
    );
    expect(problem.status).toBe(400);

    const response = parseExtractionPreviewResponse(
      readJson(FIXTURE_DIR, "precision-response-bytelength-underflow.json"),
    );
    expect(response.document?.caption.byteLength).toBe(0);
  });

  it("rejects ECMAScript-trimmed Unicode whitespace in captions, fields and problem titles", () => {
    const response = readJson(FIXTURE_DIR, "preview-response-ready-one-candidate.json") as {
      document: {
        caption: { text: string; byteLength: number };
      };
      places: {
        placeName: {
          value: string | null;
          evidence: {
            channel: string;
            quote: string;
            startCodePoint: number;
            endCodePoint: number;
          } | null;
        };
        address: { value: null; evidence: null; warningCodes: string[] };
        businessHours: { value: null; evidence: null; warningCodes: string[] };
        description: { value: null; evidence: null; warningCodes: string[] };
      }[];
    };
    response.document.caption.text = "\u00a0x\u00a0";
    response.document.caption.byteLength = 5;
    const first = response.places[0];
    expect(first).toBeDefined();
    if (first === undefined) {
      return;
    }
    first.placeName.value = "\u00a0";
    first.placeName.evidence = {
      channel: "CAPTION",
      quote: "\u00a0x\u00a0",
      startCodePoint: 0,
      endCodePoint: 3,
    };
    first.address = { value: null, evidence: null, warningCodes: [] };
    first.businessHours = { value: null, evidence: null, warningCodes: [] };
    first.description = { value: null, evidence: null, warningCodes: [] };
    expect(() => parseExtractionPreviewResponse(response)).toThrowError(
      ExtractionContractViolation,
    );

    const problem = readJson(FIXTURE_DIR, "problem-unsupported-host.json") as {
      title: string;
    };
    problem.title = "\u00a0";
    expect(() => parseExtractionProblemResponse(problem)).toThrowError(ExtractionContractViolation);
  });

  it("rejects non-canonical or leap-second collectedAt values without leaking RangeError", () => {
    for (const collectedAt of [
      "2026-07-24T24:00:00.000Z",
      "2016-12-31T23:59:60.000Z",
      "2026-99-99T99:99:99.999Z",
    ]) {
      const response = readJson(FIXTURE_DIR, "preview-response-ready-one-candidate.json") as {
        document: { provenance: { collectedAt: string } };
      };
      response.document.provenance.collectedAt = collectedAt;
      expect(() => parseExtractionPreviewResponse(response)).toThrowError(
        ExtractionContractViolation,
      );
    }
  });
});

describe("ten-candidate boundary fixture", () => {
  const response = parseExtractionPreviewResponse(
    readJson(FIXTURE_DIR, "preview-response-ready-ten-candidates.json"),
  );

  it("keeps ten source-ordered request-local candidate ids and the limit warning", () => {
    expect(response.places).toHaveLength(10);
    response.places.forEach((place, index) => {
      expect(place.candidateId).toBe(`p-${index + 1}`);
    });
    expect(response.extraction.warningCodes).toContain("CANDIDATE_LIMIT_REACHED");
    expect(response.retryable).toBe(false);
  });

  it("binds evidence at code-point offsets, lowest occurrence first", () => {
    const caption = response.document?.caption.text;
    expect(caption).toBeTypeOf("string");
    if (typeof caption !== "string") {
      return;
    }
    expect(caption.length).toBeGreaterThan(codePointLength(caption));

    const repeated = response.places[0]?.placeName.evidence;
    expect(repeated?.quote).toBe("카페 무브먼트");
    if (repeated == null) {
      return;
    }
    expect(lowestOccurrenceStart(caption, repeated.quote)).toBe(repeated.startCodePoint);
    expect(codePointSlice(caption, repeated.startCodePoint, repeated.endCodePoint)).toBe(
      repeated.quote,
    );

    const emojiQuote = response.places[0]?.description.evidence;
    expect(emojiQuote?.quote.endsWith("💛")).toBe(true);
    if (emojiQuote == null) {
      return;
    }
    expect(codePointSlice(caption, emojiQuote.startCodePoint, emojiQuote.endCodePoint)).toBe(
      emojiQuote.quote,
    );
  });
});

describe("url canonical-form agreement with the Java validator table", () => {
  const urlCases = readJson(FIXTURE_DIR, "url-cases.json") as UrlCases;

  it("recognizes every Backend-normalized URL as canonical with matching parts", () => {
    for (const accept of urlCases.accept) {
      const parts = parseCanonicalInstagramUrl(accept.normalizedUrl);
      expect(parts, accept.normalizedUrl).not.toBeNull();
      expect(parts?.inputRouteKind).toBe(accept.inputRouteKind);
      expect(parts?.shortcode).toBe(accept.shortcode);
    }
  });

  it("treats non-canonical submitted spellings and every rejected URL as non-canonical", () => {
    for (const accept of urlCases.accept) {
      if (accept.url !== accept.normalizedUrl) {
        expect(isCanonicalInstagramPreviewUrl(accept.url), accept.url).toBe(false);
      }
    }
    for (const reject of urlCases.reject) {
      expect(isCanonicalInstagramPreviewUrl(reject.url), reject.url).toBe(false);
    }
  });
});

describe("explicit null versus absent key", () => {
  it("keeps document as an explicit null key for unbound responses", () => {
    const fixture = readJson(FIXTURE_DIR, "preview-response-source-disabled.json") as Record<
      string,
      unknown
    >;
    expect(Object.hasOwn(fixture, "document")).toBe(true);
    expect(fixture["document"]).toBeNull();
    const response = parseExtractionPreviewResponse(fixture);
    expect(response.document).toBeNull();
    expect(Object.hasOwn(JSON.parse(JSON.stringify(response)), "document")).toBe(true);
  });
});
