import { exact, enumeration, integer, uuid, timestamp, nullable, bool, version, boundedJson, canonicalText,
  normalizeCommunicationText, responseRecord, parseCommunicationList, COMMUNICATION_REQUEST_MAX_BYTES, invalidCommunication } from "../support/wire";
import { assertCommunicationOrder, descendingText } from "../support/wire";
import { ANNOUNCEMENT_CATEGORIES, ANNOUNCEMENT_STATUSES, type AnnouncementSummary, type AnnouncementDetail,
  type AnnouncementWrite, type AnnouncementUpdate, type OperatorAnnouncement } from "./types";
export * from "./types";

export function parseAnnouncementWrite(value: unknown): AnnouncementWrite {
  boundedJson(value, COMMUNICATION_REQUEST_MAX_BYTES);
  const row = exact(value, ["schemaVersion", "category", "title", "body", "pinned", "status"]);
  return {schemaVersion: version(row.schemaVersion), category: enumeration(row.category, ANNOUNCEMENT_CATEGORIES),
    title: normalizeCommunicationText(row.title, "title", 80), body: normalizeCommunicationText(row.body, "body", 10000),
    pinned: bool(row.pinned), status: enumeration(row.status, ANNOUNCEMENT_STATUSES)};
}
export function parseAnnouncementCreate(value: unknown): AnnouncementWrite {
  const result = parseAnnouncementWrite(value);
  if (result.status !== "DRAFT") return invalidCommunication();
  return result;
}
export function parseAnnouncementUpdate(value: unknown): AnnouncementUpdate {
  boundedJson(value, COMMUNICATION_REQUEST_MAX_BYTES);
  const row = exact(value, ["schemaVersion", "category", "title", "body", "pinned", "status", "expectedRevision"]);
  const {expectedRevision, ...write} = row;
  return {...parseAnnouncementWrite(write), expectedRevision: integer(expectedRevision)};
}
const SUMMARY = ["id", "category", "title", "pinned", "publishedAt", "updatedAt"] as const;
function summary(row: Record<string, unknown>): AnnouncementSummary {
  return {id: uuid(row.id), category: enumeration(row.category, ANNOUNCEMENT_CATEGORIES), title: canonicalText(row.title, "title", 80),
    pinned: bool(row.pinned), publishedAt: timestamp(row.publishedAt), updatedAt: timestamp(row.updatedAt)};
}
export function parseAnnouncementListResponse(value: unknown) {
  const page = parseCommunicationList(value, input => summary(exact(input, SUMMARY)));
  assertCommunicationOrder(page.items, t => t.id, (a, b) => Number(b.pinned) - Number(a.pinned)
    || descendingText(a.publishedAt, b.publishedAt) || descendingText(a.id, b.id));
  return page;
}
export function parseAnnouncementDetailResponse(value: unknown): Readonly<AnnouncementDetail & {schemaVersion: 1}> {
  const row = responseRecord(value, [...SUMMARY, "body"]);
  return {schemaVersion: 1, ...summary(row), body: canonicalText(row.body, "body", 10000)};
}
export function parseAnnouncementMutationReceiptResponse(value: unknown) {
  const row = responseRecord(value, ["id", "revision"]);
  return {schemaVersion: 1 as const, id: uuid(row.id), revision: integer(row.revision)};
}
function operator(value: unknown): OperatorAnnouncement {
  const row = exact(value, ["id", "category", "title", "body", "pinned", "status", "revision", "publishedAt", "createdAt", "updatedAt"]);
  const status = enumeration(row.status, ANNOUNCEMENT_STATUSES), publishedAt = nullable(row.publishedAt, timestamp);
  const createdAt = timestamp(row.createdAt), updatedAt = timestamp(row.updatedAt);
  if ((status === "DRAFT") !== (publishedAt === null) || updatedAt < createdAt) return invalidCommunication();
  return {id: uuid(row.id), category: enumeration(row.category, ANNOUNCEMENT_CATEGORIES), title: canonicalText(row.title, "title", 80),
    body: canonicalText(row.body, "body", 10000), pinned: bool(row.pinned), status, revision: integer(row.revision), publishedAt, createdAt, updatedAt};
}
export function parseOperatorAnnouncementListResponse(value: unknown) {
  const page = parseCommunicationList(value, operator);
  assertCommunicationOrder(page.items, t => t.id, (a, b) => descendingText(a.updatedAt, b.updatedAt) || descendingText(a.id, b.id));
  return page;
}
export function canonicalAnnouncementPayload(value: unknown, update = false): string {
  return JSON.stringify(update ? parseAnnouncementUpdate(value) : parseAnnouncementCreate(value));
}
