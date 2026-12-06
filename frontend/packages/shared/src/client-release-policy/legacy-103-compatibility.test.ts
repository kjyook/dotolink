import { expect, it } from "vitest";
import { parseNativeSessionTokens } from "../auth";
import {
  parseAnnouncementListResponse,
  parseAnnouncementDetailResponse,
} from "../announcements";
import {
  decodeExtractionJson,
  parseExtractionJobSelection,
} from "../extraction-job";
import { parseSavedPlaceCardListResponse } from "../saved-place-card-query";

// Candidate only, NOT proof of the App Store 1.0.3(13) source/binary identity.
// Frozen wire shapes from 065efe46f: auth/parse.ts, announcements/contract.test.ts,
// extraction-job/parse-selection.test.ts, saved-place-card-query/parse.ts.
const id = "8d959f5c-e07b-45ca-a549-0818e653639a";
const time = "2026-09-15T00:00:00.000Z";
it("candidate native session retains its exact legacy shape without a version field", () => {
  const wire = {
    kind: "session-issued",
    accessToken: "pp_at_v1." + "A".repeat(43),
    accessExpiresAt: time,
    refreshToken: "pp_rt_v1." + "A".repeat(43),
    refreshIdleExpiresAt: time,
    sessionAbsoluteExpiresAt: time,
  };
  expect(parseNativeSessionTokens(wire)).toEqual(wire);
});
it("candidate announcement list/detail remains decodable without policy metadata", () => {
  const summary = {
    id,
    category: "GENERAL",
    title: "업데이트 안내",
    pinned: false,
    publishedAt: time,
    updatedAt: time,
  };
  expect(
    parseAnnouncementListResponse({
      schemaVersion: 1,
      items: [summary],
      nextCursor: null,
    }).items,
  ).toEqual([summary]);
  expect(
    parseAnnouncementDetailResponse({
      ...summary,
      schemaVersion: 1,
      body: "기존 공지",
    }).body,
  ).toBe("기존 공지");
});
it("candidate manual result keeps the exact v1 envelope and selectable candidate", () => {
  const wire = {
    schemaVersion: "extraction-job-selection.v1",
    jobId: id,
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
        candidates: [
          {
            candidateId: "pc-1:kakao:123456789",
            provider: "KAKAO",
            providerPlaceId: "123456789",
            placeName: "테스트 장소",
            categoryName: null,
            categoryGroupCode: null,
            categoryGroupName: null,
            phone: null,
            addressName: "서울특별시",
            roadAddressName: null,
            longitude: 126.978,
            latitude: 37.5665,
            placeUrl: "https://place.map.kakao.com/123456789",
            providerRank: 1,
            regionMatch: "VERIFIED",
          },
        ],
      },
    ],
    saveProof: "ppsp1.test-envelope",
    saveProofExpiresAt: "2026-09-15T00:15:00Z",
  };
  const parsed = parseExtractionJobSelection(
    decodeExtractionJson(
      Uint8Array.from(
        JSON.stringify(wire).replace(
          /[^\x00-\x7f]/g,
          (value) => "\\u" + value.charCodeAt(0).toString(16).padStart(4, "0"),
        ),
        (value) => value.charCodeAt(0),
      ),
      512 * 1024,
    ),
  );
  expect(parsed.places[0]?.candidates[0]?.candidateId).toBe(
    "pc-1:kakao:123456789",
  );
  expect(parsed).not.toHaveProperty("completion");
});
it("candidate library page remains accepted by its original strict decoder", () => {
  const wire = {
    schemaVersion: "pinpop-saved-place-card-list.v1",
    items: [],
    page: { limit: 20, nextCursor: null },
  };
  expect(parseSavedPlaceCardListResponse(wire)).toEqual(wire);
});
