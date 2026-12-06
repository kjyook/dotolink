import {
  COMMUNICATION_FIELDS, COMMUNICATION_REQUEST_MAX_BYTES, COMMUNICATION_PROBLEM_MAX_BYTES, SUPPORT_RETENTION_MS,
  exact, enumeration, integer, uuid, timestamp, nullable, version, boundedJson, canonicalText,
  normalizeCommunicationText, responseRecord, parseCommunicationList, invalidCommunication, assertCommunicationOrder, descendingText,
} from "./wire";
import {
  SUPPORT_CATEGORIES, SUPPORT_PLATFORMS, SUPPORT_SCREENS, SUPPORT_REPLY_STATES, SUPPORT_REVIEW_STATES,
  SUPPORT_DELIVERY_STATES, SUPPORT_DELIVERY_FAILURES, OPERATOR_CAPABILITIES,
  type SupportDiagnostics, type TicketCreate, type TicketReceipt, type TicketSummary, type TicketDetail,
  type PublicReply, type ReplyWrite, type ReviewRecord, type DeliveryRecord, type OperatorTicketSummary,
  type OperatorTicketDetail, type Versioned, type OperatorCapabilities,
} from "./types";

export function parseSupportDiagnostics(value: unknown): SupportDiagnostics {
  const row = exact(value, ["platform", "appVersion", "buildVersion", "osMajor", "screen"]);
  const parseVersion = (input: unknown): string => typeof input === "string" && /^[A-Za-z0-9._+-]{1,40}$/u.test(input)
    ? input : invalidCommunication("diagnostics");
  return {platform: enumeration(row.platform, SUPPORT_PLATFORMS), appVersion: nullable(row.appVersion, parseVersion),
    buildVersion: nullable(row.buildVersion, parseVersion), osMajor: nullable(row.osMajor, v => integer(v, 1, 99)),
    screen: enumeration(row.screen, SUPPORT_SCREENS)};
}
export function parseTicketCreate(value: unknown): TicketCreate {
  boundedJson(value, COMMUNICATION_REQUEST_MAX_BYTES);
  const row = exact(value, ["schemaVersion", "category", "title", "body", "diagnostics"]);
  return {schemaVersion: version(row.schemaVersion), category: enumeration(row.category, SUPPORT_CATEGORIES),
    title: normalizeCommunicationText(row.title, "title", 80), body: normalizeCommunicationText(row.body, "body", 5000),
    diagnostics: nullable(row.diagnostics, parseSupportDiagnostics)};
}
export function parseReplyWrite(value: unknown): ReplyWrite {
  boundedJson(value, COMMUNICATION_REQUEST_MAX_BYTES);
  const row = exact(value, ["schemaVersion", "body"]);
  return {schemaVersion: version(row.schemaVersion), body: normalizeCommunicationText(row.body, "body", 5000)};
}
export function parseEmptySupportMutation(value: unknown): Readonly<{schemaVersion: 1}> {
  const row = exact(value, ["schemaVersion"]);
  return {schemaVersion: version(row.schemaVersion)};
}
const RECEIPT = ["ticketId", "ticketNumber", "receivedAt", "expiresAt"] as const;
const SUMMARY = [...RECEIPT, "category", "title", "replyState"] as const;
const DETAIL = [...SUMMARY, "body", "diagnostics", "reply"] as const;
function receipt(row: Record<string, unknown>): TicketReceipt {
  if (typeof row.ticketNumber !== "string" || !/^SUP-[A-Z2-7]{12}$/u.test(row.ticketNumber)) return invalidCommunication();
  const receivedAt = timestamp(row.receivedAt), expiresAt = timestamp(row.expiresAt);
  if (Date.parse(expiresAt) - Date.parse(receivedAt) !== SUPPORT_RETENTION_MS) return invalidCommunication();
  return {ticketId: uuid(row.ticketId), ticketNumber: row.ticketNumber, receivedAt, expiresAt};
}
function summary(row: Record<string, unknown>): TicketSummary {
  return {...receipt(row), category: enumeration(row.category, SUPPORT_CATEGORIES),
    title: canonicalText(row.title, "title", 80), replyState: enumeration(row.replyState, SUPPORT_REPLY_STATES)};
}
function reply(value: unknown): PublicReply {
  const row = exact(value, ["body", "publishedAt", "authorLabel"]);
  if (row.authorLabel !== "운영팀") return invalidCommunication();
  return {body: canonicalText(row.body, "body", 5000), publishedAt: timestamp(row.publishedAt), authorLabel: "운영팀"};
}
function detail(row: Record<string, unknown>): TicketDetail {
  const item = summary(row), publicReply = nullable(row.reply, reply);
  if ((item.replyState === "REPLIED") !== (publicReply !== null)) return invalidCommunication();
  if (publicReply !== null && (publicReply.publishedAt < item.receivedAt || publicReply.publishedAt >= item.expiresAt)) return invalidCommunication();
  return {...item, body: canonicalText(row.body, "body", 5000), diagnostics: nullable(row.diagnostics, parseSupportDiagnostics), reply: publicReply};
}
export function parseTicketReceiptResponse(value: unknown): Versioned<TicketReceipt> {
  return {schemaVersion: 1, ...receipt(responseRecord(value, RECEIPT))};
}
export function parseTicketDetailResponse(value: unknown): Versioned<TicketDetail> {
  return {schemaVersion: 1, ...detail(responseRecord(value, DETAIL))};
}
export function parseTicketListResponse(value: unknown) {
  const page = parseCommunicationList(value, input => summary(exact(input, SUMMARY)));
  assertCommunicationOrder(page.items, t => t.ticketId, (a, b) => descendingText(a.receivedAt, b.receivedAt) || descendingText(a.ticketId, b.ticketId));
  return page;
}
export function parsePublicReplyResponse(value: unknown): Versioned<PublicReply> {
  const row = responseRecord(value, ["body", "publishedAt", "authorLabel"]);
  return {schemaVersion: 1, ...reply({body: row.body, publishedAt: row.publishedAt, authorLabel: row.authorLabel})};
}
export function parseAcknowledgementReceiptResponse(value: unknown) {
  const row = responseRecord(value, ["ticketId", "reviewedAt"]);
  return {schemaVersion: 1 as const, ticketId: uuid(row.ticketId), reviewedAt: timestamp(row.reviewedAt)};
}
export function parseNotificationRetryReceiptResponse(value: unknown) {
  const row = responseRecord(value, ["ticketId", "eventId", "attemptNumber", "requestedAt"]);
  return {schemaVersion: 1 as const, ticketId: uuid(row.ticketId), eventId: uuid(row.eventId),
    attemptNumber: integer(row.attemptNumber, 1, 3), requestedAt: timestamp(row.requestedAt)};
}
function review(value: unknown): ReviewRecord {
  const row = exact(value, ["state", "reviewedAt", "reviewedBy"]);
  const state = enumeration(row.state, SUPPORT_REVIEW_STATES), reviewedAt = nullable(row.reviewedAt, timestamp), reviewedBy = nullable(row.reviewedBy, uuid);
  if (state === "UNREVIEWED" ? reviewedAt !== null || reviewedBy !== null : reviewedAt === null) return invalidCommunication();
  return {state, reviewedAt, reviewedBy};
}
function delivery(value: unknown): DeliveryRecord {
  const row = exact(value, ["state", "attempts", "manualAttempts", "lastFailure", "nextAttemptAt", "sentAt"]);
  const result = {state: enumeration(row.state, SUPPORT_DELIVERY_STATES), attempts: integer(row.attempts, 0, 9),
    manualAttempts: integer(row.manualAttempts, 0, 3), lastFailure: nullable(row.lastFailure, v => enumeration(v, SUPPORT_DELIVERY_FAILURES)),
    nextAttemptAt: nullable(row.nextAttemptAt, timestamp), sentAt: nullable(row.sentAt, timestamp)};
  if (result.attempts < result.manualAttempts || result.attempts - result.manualAttempts > 6
    || (result.state === "SENT") !== (result.sentAt !== null) || (result.state === "PENDING") !== (result.nextAttemptAt !== null)) return invalidCommunication();
  return result;
}
export function parseOperatorTicketListResponse(value: unknown) {
  const page = parseCommunicationList<OperatorTicketSummary>(value, input => {
    const row = exact(input, [...SUMMARY, "reviewState", "deliveryState"]);
    return {...summary(row), reviewState: enumeration(row.reviewState, SUPPORT_REVIEW_STATES), deliveryState: enumeration(row.deliveryState, SUPPORT_DELIVERY_STATES)};
  });
  assertCommunicationOrder(page.items, t => t.ticketId, (a, b) => descendingText(a.receivedAt, b.receivedAt) || descendingText(a.ticketId, b.ticketId));
  return page;
}
export function parseOperatorTicketDetailResponse(value: unknown): Versioned<OperatorTicketDetail> {
  const row = responseRecord(value, [...DETAIL, "review", "delivery", "replyActorId"]), item = detail(row);
  const reviewRecord = review(row.review), replyActorId = nullable(row.replyActorId, uuid);
  if (item.reply === null && replyActorId !== null) return invalidCommunication();
  if (reviewRecord.reviewedAt !== null && (reviewRecord.reviewedAt < item.receivedAt || reviewRecord.reviewedAt >= item.expiresAt)) return invalidCommunication();
  return {schemaVersion: 1, ...item, review: reviewRecord, delivery: delivery(row.delivery), replyActorId};
}
export function parseOperatorCapabilities(value: unknown): OperatorCapabilities {
  const row = responseRecord(value, ["capabilities"]);
  if (!Array.isArray(row.capabilities) || row.capabilities.length > OPERATOR_CAPABILITIES.length) return invalidCommunication();
  const capabilities = row.capabilities.map(v => enumeration(v, OPERATOR_CAPABILITIES));
  if (new Set(capabilities).size !== capabilities.length || [...capabilities].sort().some((v, i) => v !== capabilities[i])) return invalidCommunication();
  return {schemaVersion: 1, capabilities};
}
export const COMMUNICATION_PROBLEM_STATUS = {
  INVALID_REQUEST: 400, INVALID_CURSOR: 400, INVALID_IDEMPOTENCY_KEY: 400, OPERATOR_FORBIDDEN: 403,
  NOT_FOUND: 404, IDEMPOTENCY_CONFLICT: 409, REVISION_CONFLICT: 409, REPLY_ALREADY_EXISTS: 409,
  NOTIFICATION_RETRY_NOT_ALLOWED: 409, IDEMPOTENCY_EXPIRED: 410, PAYLOAD_TOO_LARGE: 413,
  UNSUPPORTED_MEDIA_TYPE: 415, RATE_LIMITED: 429, FEATURE_UNAVAILABLE: 503, WRITE_DISABLED: 503, TEMPORARILY_UNAVAILABLE: 503,
} as const;
export type CommunicationProblemCode = keyof typeof COMMUNICATION_PROBLEM_STATUS;
export function parseCommunicationProblem(value: unknown, status: number) {
  boundedJson(value, COMMUNICATION_PROBLEM_MAX_BYTES);
  const row = exact(value, ["schemaVersion", "code", "field"]);
  version(row.schemaVersion);
  if (typeof row.code !== "string" || !Object.hasOwn(COMMUNICATION_PROBLEM_STATUS, row.code)
      || COMMUNICATION_PROBLEM_STATUS[row.code as CommunicationProblemCode] !== status) return invalidCommunication();
  return {schemaVersion: 1 as const, code: row.code as CommunicationProblemCode,
    field: nullable(row.field, v => enumeration(v, COMMUNICATION_FIELDS))};
}
