import { describe, expect, it } from "vitest";
import * as root from "../index";
import * as subpath from "@pinpop/shared/community-board";
import {
  COMMUNITY_ERROR_POLICY, COMMUNITY_LIMITS, CommunityContractViolation, readCommunityAttachablePlaces, readCommunityBest, readCommunityBlocked,
  readCommunityBlocks, readCommunityCommentDetail, readCommunityComments, readCommunityError, readCommunityFeed, readCommunityOperatorError,
  readCommunityPostDetail, readCommunityReactions, readCommunityReportQueue, readCommunitySavedPlace,
} from "./contract";

const ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
const ID2 = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
const AT = "2026-11-19T01:02:03.123456Z";
const author = { displayName: "용감한 수달 #0042", avatar: { bodyId: "body.acorn", outfitId: null }, isMe: false };
const place = { position: 0, available: true, name: "샘플카페", categoryLabel: "카페", regionLabel: "서울 마포구", thumbnailAvailable: true, savedByMe: false };
const tombstone = { position: 1, available: false, name: null, categoryLabel: null, regionLabel: null, thumbnailAvailable: false, savedByMe: false };
const reactions = { like: { count: 2, mine: true }, wantToGo: { count: 0, mine: false } };
const post = {
  postId: ID, topic: "CAFE", body: "맛있어요", bodyTruncated: false, author, places: [place, tombstone], reactions, commentCount: 1,
  createdAt: AT, editedAt: null, revision: 1, review: null,
};
const comment = { commentId: ID2, body: "좋아요", author: { ...author, isMe: true }, createdAt: AT, editedAt: AT, revision: 2, review: "UNDER_REVIEW" };
const page = (items: unknown[], nextCursor: string | null = null) => ({ schemaVersion: "community-board.v1", serverTime: AT, items, nextCursor });
const violates = (read: () => unknown) => expect(read).toThrow(CommunityContractViolation);

describe("community-board strict readers", () => {
  it("reads every response shape", () => {
    const feed = readCommunityFeed(page([post], `1763514123123456.${ID}`));
    expect(feed.items[0]?.places[1]?.available).toBe(false);
    expect(feed.nextCursor).toBe(`1763514123123456.${ID}`);
    expect(readCommunityPostDetail({ schemaVersion: "community-board.v1", serverTime: AT, post }).post.postId).toBe(ID);
    expect(readCommunityBest({ schemaVersion: "community-board.v1", serverTime: AT, weekKey: "2026-11-16", items: [{ rank: 1, post }] }).items).toHaveLength(1);
    expect(readCommunityComments(page([comment])).items[0]?.review).toBe("UNDER_REVIEW");
    expect(readCommunityCommentDetail({ schemaVersion: "community-board.v1", serverTime: AT, comment }).comment.revision).toBe(2);
    expect(readCommunityReactions({ schemaVersion: "community-board.v1", ...reactions }).like.count).toBe(2);
    expect(readCommunityAttachablePlaces(page([
      { cardId: ID, name: "샘플", categoryLabel: "카페", regionLabel: null, thumbnailAvailable: false, shareable: true, reason: null },
      { cardId: ID2, name: "직접 등록", categoryLabel: "기타", regionLabel: "서울 마포구", thumbnailAvailable: false, shareable: false, reason: "USER_CONFIRMED" },
    ])).items).toHaveLength(2);
    expect(readCommunitySavedPlace({ schemaVersion: "community-board.v1", cardId: ID, outcome: "ALREADY_SAVED" }).outcome).toBe("ALREADY_SAVED");
    expect(readCommunityBlocked({ schemaVersion: "community-board.v1", blockId: ID, displayName: "졸린 곰 #0001" }).blockId).toBe(ID);
    expect(readCommunityBlocks(page([{ blockId: ID, displayName: "졸린 곰 #0001", avatar: null, createdAt: AT }])).items).toHaveLength(1);
    const queue = readCommunityReportQueue(page([{ targetKind: "USER", targetId: ID, state: "USER", reportCount: 3,
      reasons: { ABUSE: 1, FALSE_INFO: 0, OTHER: 0, PRIVACY: 0, SEXUAL: 0, SPAM: 2 }, lastReportedAt: AT, snapshot: null, authorDisplayName: "익명 다람쥐" }]));
    expect(queue.items[0]?.reasons.SPAM).toBe(2);
  });

  it("reads posts with zero to five places", () => {
    expect(readCommunityFeed(page([{ ...post, places: [] }])).items[0]?.places).toEqual([]);
    expect(readCommunityPostDetail({ schemaVersion: "community-board.v1", serverTime: AT, post: { ...post, places: [] } }).post.places).toHaveLength(0);
    expect(readCommunityBest({ schemaVersion: "community-board.v1", serverTime: AT, weekKey: "2026-11-16", items: [{ rank: 1, post: { ...post, places: [] } }] })
      .items[0]?.post.places).toHaveLength(0);
    const five = Array.from({ length: COMMUNITY_LIMITS.placesPerPost }, (_, i) => ({ ...place, position: i }));
    expect(readCommunityFeed(page([{ ...post, places: five }])).items[0]?.places).toHaveLength(5);
  });

  it("rejects malformed, unknown and inconsistent values", () => {
    violates(() => readCommunityFeed({ ...page([post]), extra: 1 }));
    violates(() => readCommunityFeed({ ...page([post]), schemaVersion: "community-board.v2" }));
    violates(() => readCommunityFeed(page([{ ...post, authorId: ID }])));
    violates(() => readCommunityFeed(page([{ ...post, topic: "SHOP" }])));
    violates(() => readCommunityFeed(page([{ ...post, places: Array.from({ length: COMMUNITY_LIMITS.placesPerPost + 1 }, (_, i) => ({ ...place, position: i })) }])));
    violates(() => readCommunityFeed(page([{ ...post, places: null }])));
    violates(() => readCommunityFeed(page([{ ...post, places: [tombstone] }])));
    violates(() => readCommunityFeed(page([{ ...post, places: [{ ...tombstone, name: "leak" }] }])));
    violates(() => readCommunityFeed(page([{ ...post, body: "가".repeat(COMMUNITY_LIMITS.postBodyCodePoints + 1) }])));
    violates(() => readCommunityFeed(page([{ ...post, body: "\uD800" }])));
    violates(() => readCommunityFeed(page([], `1.${ID}`)));
    violates(() => readCommunityFeed(page([post], "not-a-cursor")));
    violates(() => readCommunityFeed(page(Array.from({ length: COMMUNITY_LIMITS.feedPage + 1 }, () => post))));
    violates(() => readCommunityPostDetail({ schemaVersion: "community-board.v1", serverTime: AT, post: { ...post, bodyTruncated: true } }));
    violates(() => readCommunityBest({ schemaVersion: "community-board.v1", serverTime: AT, weekKey: "2026-11-17", items: [] }));
    violates(() => readCommunityBest({ schemaVersion: "community-board.v1", serverTime: AT, weekKey: "2026-11-16", items: [{ rank: 2, post }] }));
    violates(() => readCommunityComments(page([{ ...comment, body: "가".repeat(COMMUNITY_LIMITS.commentBodyCodePoints + 1) }])));
    violates(() => readCommunityReactions({ schemaVersion: "community-board.v1", like: { count: -1, mine: false }, wantToGo: { count: 0, mine: false } }));
    violates(() => readCommunityAttachablePlaces(page([{ cardId: ID, name: "x", categoryLabel: "y", regionLabel: null, thumbnailAvailable: false, shareable: true, reason: "OWNER_PRIVATE" }])));
    violates(() => readCommunitySavedPlace({ schemaVersion: "community-board.v1", cardId: ID, outcome: "SAVED" }));
    violates(() => readCommunityReportQueue(page([{ targetKind: "POST", targetId: ID, state: "HIDDEN", reportCount: 3,
      reasons: { ABUSE: 1, FALSE_INFO: 0, OTHER: 0, PRIVACY: 0, SEXUAL: 0, SPAM: 1 }, lastReportedAt: AT, snapshot: "x", authorDisplayName: "a" }])));
  });

  it("reads the closed error union and inherited auth problems", () => {
    for (const [code, policy] of Object.entries(COMMUNITY_ERROR_POLICY))
      expect(readCommunityError(policy.status, { code, retryable: policy.retryable })).toEqual({ kind: "community", code, retryable: policy.retryable });
    expect(readCommunityError(401, { type: "https://pinpop.example/problems/auth", title: "Authentication request failed", status: 401,
      code: "AUTH_ACCESS_MISSING", retryable: true }).kind).toBe("auth");
    violates(() => readCommunityError(500, { code: "RATE_LIMITED", retryable: true }));
    violates(() => readCommunityError(429, { code: "RATE_LIMITED", retryable: false }));
    violates(() => readCommunityError(400, { code: "UNKNOWN", retryable: false }));
    expect(readCommunityError(503, { code: "TEMPORARILY_UNAVAILABLE", retryable: true })).toEqual({ kind: "community", code: "TEMPORARILY_UNAVAILABLE", retryable: true });
    violates(() => readCommunityError(500, { code: "TEMPORARILY_UNAVAILABLE", retryable: true }));
    violates(() => readCommunityError(503, { code: "TEMPORARILY_UNAVAILABLE", retryable: false }));
    // The closed union matches the Backend CommunityFailure.Code list exactly.
    expect(Object.keys(COMMUNITY_ERROR_POLICY)).toEqual(["INVALID_REQUEST", "POST_NOT_FOUND", "COMMENT_NOT_FOUND", "PLACE_NOT_FOUND", "BLOCK_NOT_FOUND",
      "REVISION_CONFLICT", "IDEMPOTENCY_KEY_REUSED", "POST_UNDER_REVIEW", "PLACE_NOT_SHAREABLE", "PLACE_UNAVAILABLE", "SELF_ACTION_NOT_ALLOWED", "BLOCK_LIMIT",
      "REQUEST_TOO_LARGE", "RATE_LIMITED", "COMMUNITY_UNAVAILABLE", "TEMPORARILY_UNAVAILABLE"]);
    expect(readCommunityOperatorError(403, { code: "OPERATOR_FORBIDDEN", retryable: false }).code).toBe("OPERATOR_FORBIDDEN");
    violates(() => readCommunityOperatorError(404, { code: "OPERATOR_FORBIDDEN", retryable: false }));
  });

  it("is reachable only through its subpath", () => {
    expect(subpath.readCommunityFeed).toBe(readCommunityFeed);
    expect("readCommunityFeed" in root).toBe(false);
    expect(subpath.COMMUNITY_LIMITS.requestBytes).toBe(8192);
  });
});
