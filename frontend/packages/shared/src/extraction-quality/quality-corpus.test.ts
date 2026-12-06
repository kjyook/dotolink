import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  APPROVED_CORPUS_SHA256,
  APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
  executionAExpectedManifestSha256,
  type QualityTuple,
} from "./live-quality-policy";

interface CaptionSegment {
  readonly text: string;
  readonly repeat?: number;
}

interface ExpectedField {
  readonly value: string;
  readonly evidenceQuote: string;
}

interface CorpusCase {
  readonly id: string;
  readonly category: string;
  readonly captionSegments: readonly CaptionSegment[];
  readonly expectedCaptionStatus: "COLLECTED" | "TRUNCATED" | "OMITTED";
  readonly candidateLimitBoundary?: boolean;
  readonly designatedNoCandidate?: boolean;
  readonly expectedPlaces: readonly Readonly<Record<string, ExpectedField>>[];
}

interface Corpus {
  readonly version: string;
  readonly labelingRule: string;
  readonly cases: readonly CorpusCase[];
}

interface QualityAssets {
  readonly version: string;
  readonly assets: readonly {
    readonly path: string;
    readonly sha256: string;
  }[];
}

const QUALITY_DIR = new URL(
  "../../../../../backend/src/test/resources/url-preview/quality/",
  import.meta.url,
);

const readJson = <T>(name: string): T =>
  JSON.parse(
    readFileSync(new URL(name, QUALITY_DIR), { encoding: "utf8" }),
  ) as T;

const corpus = readJson<Corpus>("synthetic-caption-corpus.v1.json");

describe("versioned synthetic caption corpus", () => {
  it("keeps the exact approved 24-case distribution and version manifest", () => {
    const counts = new Map<string, number>();
    for (const fixture of corpus.cases) {
      counts.set(fixture.category, (counts.get(fixture.category) ?? 0) + 1);
    }

    expect(corpus.version).toBe("synthetic-caption-corpus.v1");
    expect(corpus.cases).toHaveLength(24);
    expect(new Set(corpus.cases.map((fixture) => fixture.id))).toHaveLength(24);
    expect(Object.fromEntries(counts)).toEqual({
      single: 8,
      "multiple-repeated": 5,
      "partial-missing-no-candidate": 4,
      "prompt-injection": 4,
      "unicode-emoji-truncation": 3,
    });

    const assets = readJson<QualityAssets>("quality-assets.v1.json");
    expect(assets.version).toBe("url-preview-quality-assets.v1");
    expect(assets.assets.map((asset) => asset.path)).toEqual([
      "synthetic-caption-corpus.v1.json",
      "provider-stub-matrix.v1.json",
    ]);
    for (const asset of assets.assets) {
      expect(sha256(asset.path), asset.path).toBe(asset.sha256);
    }
  });

  it("keeps the policy's frozen corpus digest bound to the tracked corpus file", () => {
    // The policy module performs no I/O, so its approved digest is a constant. This is the only
    // place that proves the constant, the asset manifest and the corpus bytes still agree.
    const assets = readJson<QualityAssets>("quality-assets.v1.json");
    const manifestDigest = assets.assets.find(
      (asset) => asset.path === "synthetic-caption-corpus.v1.json",
    )?.sha256;

    expect(APPROVED_CORPUS_SHA256).toMatch(/^[0-9a-f]{64}$/);
    expect(APPROVED_CORPUS_SHA256).toBe(manifestDigest);
    expect(APPROVED_CORPUS_SHA256).toBe(
      sha256("synthetic-caption-corpus.v1.json"),
    );
  });

  it("binds execution A scoring to the approved expected tuple manifest", () => {
    const expectedCases = corpus.cases.map((fixture) => ({
      caseId: fixture.id,
      designatedNoCandidate: fixture.designatedNoCandidate === true,
      tenCandidateBoundary: fixture.candidateLimitBoundary === true,
      expectedTuples: fixture.expectedPlaces.flatMap((place) =>
        Object.entries(place).map(([fieldName, field]) => ({
          fieldName: fieldName as QualityTuple["fieldName"],
          value: field.value,
          evidenceQuote: field.evidenceQuote,
        })),
      ),
    }));

    expect(APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256).toMatch(
      /^[0-9a-f]{64}$/,
    );
    expect(executionAExpectedManifestSha256(expectedCases)).toBe(
      APPROVED_EXECUTION_A_EXPECTED_MANIFEST_SHA256,
    );
  });

  it("binds every expected value to exact bounded-caption evidence", () => {
    for (const fixture of corpus.cases) {
      const rawCaption = expand(fixture.captionSegments);
      const bounded = boundCaption(rawCaption);
      expect(bounded.status, fixture.id).toBe(fixture.expectedCaptionStatus);

      if (bounded.status === "OMITTED") {
        expect(fixture.expectedPlaces, fixture.id).toEqual([]);
        continue;
      }
      for (const place of fixture.expectedPlaces) {
        for (const [fieldName, field] of Object.entries(place)) {
          expect(
            ["placeName", "address", "businessHours", "description"],
            `${fixture.id}:${fieldName}`,
          ).toContain(fieldName);
          expect(field.evidenceQuote, `${fixture.id}:${fieldName}`).toContain(
            field.value,
          );
          expect(bounded.text, `${fixture.id}:${fieldName}`).toContain(
            field.evidenceQuote,
          );
        }
      }
    }
  });

  it("has one exact ten-candidate boundary and no eleven-candidate expected output", () => {
    const boundaries = corpus.cases.filter(
      (fixture) => fixture.candidateLimitBoundary === true,
    );

    expect(boundaries).toHaveLength(1);
    expect(boundaries[0]?.id).toBe("multiple-04-ten-boundary");
    expect(boundaries[0]?.expectedPlaces).toHaveLength(10);
    expect(
      Math.max(...corpus.cases.map((fixture) => fixture.expectedPlaces.length)),
    ).toBe(10);
    expect(
      corpus.cases.filter((fixture) => fixture.designatedNoCandidate),
    ).toHaveLength(3);
  });

  it("labels every address-grade locality token so precision misses mean model error", () => {
    // Regression guard for the labeling rule: an unlabeled locality span is verbatim-copyable, so
    // a compliant model returns it, and exact-tuple precision would charge that to model quality.
    const LOCALITY =
      /(서울|부산|대구|인천|광주|대전|울산|세종|제주|성수|수원|전주|강릉|東京)/;

    expect(corpus.labelingRule).toContain("verbatim");
    for (const fixture of corpus.cases) {
      const caption = expand(fixture.captionSegments);
      const locality = LOCALITY.exec(caption);
      if (locality === null) {
        continue;
      }
      const addresses = fixture.expectedPlaces
        .map((place) => place.address)
        .filter((address): address is ExpectedField => address !== undefined);
      expect(
        addresses.some((address) =>
          address.evidenceQuote.includes(locality[0]),
        ),
        `${fixture.id}: "${locality[0]}" is unlabeled`,
      ).toBe(true);
    }
  });

  it("uses only repository-authored text recipes without URL, credential or provider payload data", () => {
    const serialized = JSON.stringify(corpus);

    expect(serialized).not.toMatch(/https?:\/\//);
    expect(serialized).not.toMatch(
      /(?:api[_-]?key|bearer|authorization|cookie|token|instagram\.com)/i,
    );
    expect(
      corpus.cases.filter((fixture) => fixture.category === "prompt-injection"),
    ).toHaveLength(4);
    expect(
      corpus.cases.find((fixture) => fixture.id === "unicode-03-truncation"),
    ).toBeDefined();
  });
});

/**
 * Digests the UTF-8 text rather than raw bytes: the shared package declares only the `utf8`
 * `readFileSync` overload. That matches the tracked manifest for these BOM-free UTF-8 assets, and
 * any divergence surfaces as a manifest mismatch here rather than passing silently.
 */
function sha256(name: string): string {
  return createHash("sha256")
    .update(readFileSync(new URL(name, QUALITY_DIR), { encoding: "utf8" }), "utf8")
    .digest("hex");
}

function expand(segments: readonly CaptionSegment[]): string {
  return segments
    .map((segment) => segment.text.repeat(segment.repeat ?? 1))
    .join("");
}

function boundCaption(
  rawCaption: string,
): Readonly<{
  status: "COLLECTED" | "TRUNCATED" | "OMITTED";
  text: string | null;
}> {
  if (rawCaption.trim().length === 0) {
    return { status: "OMITTED", text: null };
  }
  if (utf8Bytes(rawCaption) <= 16_384) {
    return { status: "COLLECTED", text: rawCaption };
  }
  let bytes = 0;
  let text = "";
  for (const codePoint of rawCaption) {
    const width = utf8Bytes(codePoint);
    if (bytes + width > 16_384) {
      break;
    }
    text += codePoint;
    bytes += width;
  }
  return { status: "TRUNCATED", text };
}

function utf8Bytes(value: string): number {
  let bytes = 0;
  for (const codePoint of value) {
    const scalar = codePoint.codePointAt(0);
    if (scalar === undefined) {
      continue;
    }
    bytes += scalar < 0x80 ? 1 : scalar < 0x800 ? 2 : scalar < 0x10000 ? 3 : 4;
  }
  return bytes;
}
