import { describe, expect, it } from "vitest";

import { decodeExtractionJson, parseExtractionJobSelection } from ".";

const candidate = (providerPlaceId = "123456789", providerRank = 1) => ({
  candidateId: `pc-1:kakao:${providerPlaceId}`,
  provider: "KAKAO",
  providerPlaceId,
  placeName: "테스트 장소",
  categoryName: null,
  categoryGroupCode: null,
  categoryGroupName: null,
  phone: null,
  addressName: "서울특별시",
  roadAddressName: null,
  longitude: 126.978,
  latitude: 37.5665,
  placeUrl: `https://place.map.kakao.com/${providerPlaceId}`,
  providerRank,
  regionMatch: "VERIFIED",
});

const valid = () => ({
  schemaVersion: "extraction-job-selection.v1",
  jobId: "8d959f5c-e07b-45ca-a549-0818e653639a",
  resultRevision: 1,
  expiresAt: "2026-09-16T00:00:00Z",
  source: {
    platform: "INSTAGRAM",
    normalizedUrl: "https://www.instagram.com/p/AbCdEf12345/",
    resolvedContentType: "POST",
    previewImageUrl: null,
    title: "공유한 장소",
    tags: ["카페", "서울"],
  },
  places: [
    {
      placeContextId: "pc-1",
      captionPlaceName: "테스트 장소",
      status: "CANDIDATES",
      candidates: [candidate()],
    },
  ],
  saveProof: "ppsp1.test-envelope",
  saveProofExpiresAt: "2026-09-15T00:15:00Z",
});

describe("parseExtractionJobSelection", () => {
  it("accepts the exact bounded source-order contract", () => {
    const parsed = parseExtractionJobSelection(valid());
    expect(parsed.schemaVersion).toBe("extraction-job-selection.v1");
    expect(parsed.places[0]?.placeContextId).toBe("pc-1");
    expect(parsed.places[0]?.candidates[0]?.candidateId).toBe(
      "pc-1:kakao:123456789",
    );
  });

  it("rejects unknown and missing root, source, place, and candidate fields", () => {
    const cases: unknown[] = [
      { ...valid(), extra: true },
      (() => {
        const value = valid() as Record<string, unknown>;
        delete value.saveProof;
        return value;
      })(),
      {
        ...valid(),
        source: { ...valid().source, extra: true },
      },
      {
        ...valid(),
        places: [{ ...valid().places[0], extra: true }],
      },
      {
        ...valid(),
        places: [
          {
            ...valid().places[0],
            candidates: [{ ...candidate(), extra: true }],
          },
        ],
      },
    ];
    for (const value of cases) {
      expect(() => parseExtractionJobSelection(value)).toThrow();
    }
  });

  it("rejects duplicate JSON members before contract parsing", () => {
    const json = JSON.stringify(valid()).replace(
      '"resultRevision":1',
      '"resultRevision":1,"resultRevision":2',
    );
    const bytes = Uint8Array.from(json, (value) => value.charCodeAt(0));
    expect(() => decodeExtractionJson(bytes, 512 * 1_024)).toThrow();
  });

  it("binds place and candidate identifiers to source order", () => {
    expect(() =>
      parseExtractionJobSelection({
        ...valid(),
        places: [{ ...valid().places[0], placeContextId: "pc-2" }],
      }),
    ).toThrow("source order");
    expect(() =>
      parseExtractionJobSelection({
        ...valid(),
        places: [
          {
            ...valid().places[0],
            candidates: [
              { ...candidate(), candidateId: "pc-1:kakao:987654321" },
            ],
          },
        ],
      }),
    ).toThrow("canonical");
  });

  it("enforces candidate rank, status, coordinate, URL, and duplicate invariants", () => {
    const invalidCandidates = [
      { ...candidate(), providerRank: 2 },
      { ...candidate(), latitude: 91 },
      { ...candidate(), placeUrl: "https://example.com/123456789" },
      { ...candidate(), regionMatch: "UNVERIFIED" },
    ];
    for (const item of invalidCandidates) {
      expect(() =>
        parseExtractionJobSelection({
          ...valid(),
          places: [{ ...valid().places[0], candidates: [item] }],
        }),
      ).toThrow();
    }
    expect(() =>
      parseExtractionJobSelection({
        ...valid(),
        places: [
          {
            ...valid().places[0],
            candidates: [candidate(), candidate()],
          },
        ],
      }),
    ).toThrow();
    expect(() =>
      parseExtractionJobSelection({
        ...valid(),
        places: [{ ...valid().places[0], status: "NO_CANDIDATE" }],
      }),
    ).toThrow("does not match status");
  });

  it("enforces result, proof, source, tag, place, and candidate bounds", () => {
    const tooManyPlaces = Array.from({ length: 11 }, (_, index) => ({
      ...valid().places[0],
      placeContextId: `pc-${index + 1}`,
      candidates:
        index === 0
          ? [candidate()]
          : [],
      status: index === 0 ? "CANDIDATES" : "NO_CANDIDATE",
    }));
    const tooManyCandidates = Array.from({ length: 6 }, (_, index) => {
      const id = String(123456780 + index);
      return candidate(id, index + 1);
    });
    for (const value of [
      { ...valid(), resultRevision: 0 },
      { ...valid(), saveProof: "invalid" },
      { ...valid(), saveProofExpiresAt: "2026-09-17T00:00:00Z" },
      { ...valid(), source: { ...valid().source, tags: ["a", "a"] } },
      { ...valid(), source: { ...valid().source, tags: ["a", "b", "c", "d"] } },
      { ...valid(), places: [] },
      { ...valid(), places: tooManyPlaces },
      {
        ...valid(),
        places: [{ ...valid().places[0], candidates: tooManyCandidates }],
      },
      {
        ...valid(),
        places: [
          { ...valid().places[0], status: "NO_CANDIDATE", candidates: [] },
        ],
      },
    ]) {
      expect(() => parseExtractionJobSelection(value)).toThrow();
    }
  });
});
