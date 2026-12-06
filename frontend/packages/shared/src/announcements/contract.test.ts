import { describe, expect, it } from "vitest";
import { parseAnnouncementCreate, parseAnnouncementUpdate, parseAnnouncementListResponse, parseAnnouncementDetailResponse,
  parseOperatorAnnouncementListResponse, canonicalAnnouncementPayload } from "./index";
const id = "72000000-0000-4000-8000-000000000001", time = "2026-10-21T00:00:00.000Z";
const summary = {id, category: "GENERAL", title: "공지", pinned: false, publishedAt: time, updatedAt: time};
const write = {schemaVersion: 1, category: "GENERAL", title: "공지", body: "내용", pinned: false, status: "DRAFT"};
const page = (items: unknown[]) => ({schemaVersion: 1, items, nextCursor: null});
describe("announcements v1", () => {
  it("keeps initial creation draft-only and updates full-replacement with safe revision", () => {
    expect(parseAnnouncementCreate(write).status).toBe("DRAFT");
    expect(() => parseAnnouncementCreate({...write, status: "PUBLISHED"})).toThrow();
    expect(parseAnnouncementUpdate({...write, status: "PUBLISHED", expectedRevision: 1}).expectedRevision).toBe(1);
    for (const expectedRevision of [0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1]) expect(() => parseAnnouncementUpdate({...write, expectedRevision})).toThrow();
    expect(() => parseAnnouncementUpdate({schemaVersion: 1, title: "수정", expectedRevision: 1})).toThrow();
    expect(canonicalAnnouncementPayload({...write, title: " 공지 "})).toBe(JSON.stringify(write));
  });
  it("enforces notice bounds without executing markup and excludes operator-only fields", () => {
    expect(parseAnnouncementCreate({...write, body: "😀".repeat(10000)}).body).toHaveLength(20000);
    expect(() => parseAnnouncementCreate({...write, body: "x".repeat(10001)})).toThrow();
    for (const title of ["앞\u2028뒤", "앞\u2029뒤"]) expect(() => parseAnnouncementCreate({...write, title})).toThrow();
    expect(parseAnnouncementDetailResponse({...summary, schemaVersion: 1, body: "<script>alert(1)</script>"}).body).toContain("<script>");
    expect(() => parseAnnouncementDetailResponse({...summary, schemaVersion: 1, body: "내용", status: "PUBLISHED"})).toThrow();
  });
  it("requires pinned/publication/id descending order and unique announcements", () => {
    const pinned = {...summary, id: "72000000-0000-4000-8000-000000000002", pinned: true};
    expect(parseAnnouncementListResponse(page([pinned, summary])).items).toHaveLength(2);
    expect(() => parseAnnouncementListResponse(page([summary, pinned]))).toThrow();
    expect(() => parseAnnouncementListResponse(page([summary, summary]))).toThrow();
    expect(() => parseAnnouncementListResponse(page([{...summary, publishedAt: null}]))).toThrow();
  });
  it("rejects incoherent publication state and responses above the byte cap", () => {
    const operator = {...summary, body: "내용", status: "PUBLISHED", revision: 1, createdAt: time};
    expect(parseOperatorAnnouncementListResponse(page([operator])).items[0]?.status).toBe("PUBLISHED");
    expect(() => parseOperatorAnnouncementListResponse(page([{...operator, status: "DRAFT"}]))).toThrow();
    const many = Array.from({length: 50}, (_, i) => ({...operator, id: `72000000-0000-4000-8000-${String(50-i).padStart(12, "0")}`, body: "x".repeat(10000)}));
    expect(() => parseOperatorAnnouncementListResponse(page(many))).toThrow();
  });
});
