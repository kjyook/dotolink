import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import {
  parseTicketCreate, parseTicketReceiptResponse, parseTicketListResponse, parseTicketDetailResponse,
  parseOperatorTicketDetailResponse, parseOperatorCapabilities, parseCommunicationProblem,
  normalizeCommunicationText, canonicalSupportMutationPayload, communicationUtf8, decodeCommunicationJson,
  createSupportIdempotencyKey, parseSupportIdempotencyKey, classifySupportKeyTime,
  encodeCommunicationCursor, decodeCommunicationCursor, parseCommunicationQuery, SUPPORT_RETENTION_MS,
} from "./index";
const id = "71000000-0000-4000-8000-000000000001";
const receivedAt = "2026-10-21T00:00:00.000Z", now = Date.parse(receivedAt);
const expiresAt = new Date(now + SUPPORT_RETENTION_MS).toISOString();
const create = {schemaVersion: 1, category: "BUG", title: "문의", body: "불편한 점", diagnostics: null};
const summary = {ticketId: id, ticketNumber: "SUP-ABCDEFGH2345", receivedAt, expiresAt, category: "BUG", title: "문의", replyState: "WAITING_FOR_REPLY"};
const detail = {...summary, schemaVersion: 1, body: "불편한 점", diagnostics: null, reply: null};
const page = (items: unknown[]) => ({schemaVersion: 1, items, nextCursor: null});
const bytes = communicationUtf8;

describe("support v1 wire", () => {
  it("normalizes exactly the approved trim set, CRLF and code point limits without truncation", () => {
    expect(parseTicketCreate({...create, title: "\ufeff 문의\u3000", body: "\t첫줄\r\n둘째\r셋째\u00a0"})).toEqual({...create, title: "문의", body: "첫줄\n둘째\n셋째"});
    expect(parseTicketCreate({...create, title: "😀".repeat(80), body: "😀".repeat(5000)}).body).toHaveLength(10000);
    for (const title of ["😀".repeat(81), " ", "a\nb", "a\tb", "\ud800", "a\u0085b", "앞\u2028뒤", "앞\u2029뒤"]) expect(() => parseTicketCreate({...create, title})).toThrow();
    expect(() => parseTicketCreate({...create, body: "x".repeat(5001)})).toThrow();
    expect(normalizeCommunicationText("e\u0301", "body", 2)).toBe("e\u0301");
  });
  it("rejects ownership and unknown fields, including an explicit diagnostic opt-in that leaks URL or identity", () => {
    for (const extra of [{ownerUserId: id}, {status: "REPLIED"}, {schemaVersion: 2}]) expect(() => parseTicketCreate({...create, ...extra})).toThrow();
    expect(() => parseTicketCreate({...create, category: "QUESTION"})).toThrow();
    expect(() => parseTicketCreate({...create, diagnostics: {platform: "IOS", appVersion: "1", buildVersion: null, osMajor: 18, screen: "MY_PAGE", url: "https://private.invalid"}})).toThrow();
    expect(() => parseTicketCreate({...create, diagnostics: {platform: "IOS", appVersion: "email@example.invalid", buildVersion: null, osMajor: 18, screen: "MY_PAGE"}})).toThrow();
    expect(() => parseTicketCreate({...create, diagnostics: undefined})).toThrow();
    expect(parseTicketCreate(create).diagnostics).toBeNull();
  });
  it("rejects raw duplicate keys, malformed UTF-8, lone surrogates and byte overflow", () => {
    for (const raw of ['{"schemaVersion":1,"schemaVersion":1}', '{"a":{"x":1,"\\u0078":2}}', '{"body":"\\ud800"}', '{"n":1e1000}', '{']) expect(() => decodeCommunicationJson(bytes(raw))).toThrow();
    expect(() => decodeCommunicationJson(Uint8Array.of(0xc0, 0xaf))).toThrow();
    expect(() => decodeCommunicationJson(bytes('{"x":"' + 'x'.repeat(262144) + '"}'))).toThrow();
    expect(decodeCommunicationJson(bytes('{"x":"😀"}'))).toEqual({x: "😀"});
  });
  it("requires the exact owner response and the unextended retention deadline", () => {
    expect(parseTicketDetailResponse(detail).reply).toBeNull();
    expect(parseTicketReceiptResponse({schemaVersion: 1, ticketId: id, ticketNumber: summary.ticketNumber, receivedAt, expiresAt}).ticketId).toBe(id);
    for (const extra of [{ownerUserId: id}, {review: {}}, {replyActorId: id}, {expiresAt: new Date(Date.parse(expiresAt) + 1).toISOString()}]) expect(() => parseTicketDetailResponse({...detail, ...extra})).toThrow();
    expect(() => parseTicketDetailResponse({...detail, replyState: "REPLIED"})).toThrow();
    const reply = {body: "확인했습니다", authorLabel: "운영팀", publishedAt: "2026-10-21T01:00:00.000Z"};
    expect(parseTicketDetailResponse({...detail, replyState: "REPLIED", reply}).reply?.authorLabel).toBe("운영팀");
    expect(() => parseTicketDetailResponse({...detail, replyState: "REPLIED", reply: {...reply, authorLabel: "관리자 이름"}})).toThrow();
  });
  it("rejects duplicate or incorrectly sorted ticket pages and unknown problem fields", () => {
    expect(parseTicketListResponse(page([summary])).items).toHaveLength(1);
    expect(() => parseTicketListResponse(page([summary, summary]))).toThrow();
    expect(() => parseTicketListResponse(page([summary, {...summary, ticketId: "71000000-0000-4000-8000-000000000002"}]))).toThrow();
    expect(() => parseCommunicationProblem({schemaVersion: 1, code: "NOT_FOUND", field: null, title: "private"}, 404)).toThrow();
    expect(() => parseCommunicationProblem({schemaVersion: 1, code: "NOT_FOUND", field: null}, 200)).toThrow();
    expect(parseCommunicationProblem({schemaVersion: 1, code: "RATE_LIMITED", field: null}, 429).code).toBe("RATE_LIMITED");
  });
  it("keeps a departed operator anonymous while preserving the reply and acknowledgement", () => {
    const reply = {body: "확인했습니다", authorLabel: "운영팀", publishedAt: "2026-10-21T01:00:00.000Z"};
    const item = {...detail, replyState: "REPLIED", reply, replyActorId: null,
      review: {state: "REVIEWED", reviewedAt: reply.publishedAt, reviewedBy: null},
      delivery: {state: "SENT", attempts: 1, manualAttempts: 0, lastFailure: null, nextAttemptAt: null, sentAt: receivedAt}};
    expect(parseOperatorTicketDetailResponse(item).replyActorId).toBeNull();
    expect(() => parseOperatorTicketDetailResponse({...item, review: {...item.review, state: "UNREVIEWED"}})).toThrow();
    expect(() => parseOperatorCapabilities({schemaVersion: 1, capabilities: ["support.read", "support.manage"]})).toThrow();
    expect(parseOperatorCapabilities({schemaVersion: 1, capabilities: []}).capabilities).toEqual([]);
  });
});
describe("mutation identity", () => {
  it("matches the language-neutral canonical UTF-8 and SHA-256 fixtures", () => {
    const vectors = JSON.parse(readFileSync(new URL("./fixtures/fingerprint-v1.json", import.meta.url), {encoding: "utf8"})) as {request: unknown; canonical: string; sha256: string}[];
    for (const vector of vectors) {
      const canonical = canonicalSupportMutationPayload("CREATE_TICKET", vector.request);
      expect(canonical).toBe(vector.canonical);
      expect(createHash("sha256").update(communicationUtf8(canonical)).digest("hex")).toBe(vector.sha256);
    }
  });
  it("keeps the same scoped key usable for an uncertain result but never after the 24h boundary", () => {
    const key = createSupportIdempotencyKey(now, id);
    expect(parseSupportIdempotencyKey(key).issuedAtMilliseconds).toBe(now);
    expect(classifySupportKeyTime(key, now + 600000, false)).toBe("NEW");
    expect(classifySupportKeyTime(key, now + 600001, false)).toBe("EXPIRED");
    expect(classifySupportKeyTime(key, now - 120000, false)).toBe("NEW");
    expect(classifySupportKeyTime(key, now - 120001, false)).toBe("INVALID");
    expect(classifySupportKeyTime(key, now + 86399999, true)).toBe("REPLAY");
    expect(classifySupportKeyTime(key, now + 86400000, true)).toBe("EXPIRED");
    expect(() => parseSupportIdempotencyKey(key.toUpperCase())).toThrow();
    expect(() => parseSupportIdempotencyKey(key + ".extra")).toThrow();
    expect(canonicalSupportMutationPayload("ACKNOWLEDGE_TICKET", {schemaVersion: 1})).toBe('{"schemaVersion":1}');
    expect(() => canonicalSupportMutationPayload("ACKNOWLEDGE_TICKET", {...create})).toThrow();
  });
});
describe("closed pagination", () => {
  const cursor = {v: 1 as const, kind: "owner-tickets" as const, filters: {}, anchor: {receivedAt, id}};
  it("round-trips canonical base64url and binds kind, filters and sort tuple without an owner identifier", () => {
    const encoded = encodeCommunicationCursor(cursor);
    expect(decodeCommunicationCursor(encoded, "owner-tickets", {})).toEqual(cursor);
    expect(() => decodeCommunicationCursor(encoded, "operator-tickets", {category: null, reviewState: null, replyState: null})).toThrow();
    expect(() => encodeCommunicationCursor({...cursor, anchor: {...cursor.anchor, ownerUserId: id}})).toThrow();
    expect(() => decodeCommunicationCursor(encoded + "=", "owner-tickets", {})).toThrow();
    const ops = {v: 1 as const, kind: "operator-tickets" as const, filters: {category: "BUG", reviewState: null, replyState: null}, anchor: {receivedAt, id}};
    expect(() => decodeCommunicationCursor(encodeCommunicationCursor(ops), "operator-tickets", {...ops.filters, category: "OTHER"})).toThrow();
  });
  it("rejects duplicate and unknown query fields and cursor plus exact ticket-number search", () => {
    expect(parseCommunicationQuery([], "owner-tickets").pageSize).toBe(20);
    for (const pairs of [[['pageSize','1'],['pageSize','2']], [['owner',id]], [['pageSize','51']], [['pageSize','01']], [['cursor','x'.repeat(1025)]]]) expect(() => parseCommunicationQuery(pairs as [string,string][], "owner-tickets")).toThrow();
    expect(() => parseCommunicationQuery([["ticketNumber", summary.ticketNumber], ["cursor", encodeCommunicationCursor(cursor)]], "operator-tickets")).toThrow();
    expect(parseCommunicationQuery([["ticketNumber", summary.ticketNumber]], "operator-tickets").ticketNumber).toBe(summary.ticketNumber);
  });
});
