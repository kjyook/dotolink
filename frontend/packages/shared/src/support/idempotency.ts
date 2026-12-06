import { integer, uuid, invalidCommunication, SUPPORT_RECEIPT_RETENTION_MS } from "./wire";
import { parseTicketCreate, parseReplyWrite, parseEmptySupportMutation } from "./contract";
import { parseAnnouncementCreate, parseAnnouncementUpdate } from "../announcements/index";
import { type SupportMutationAction } from "./types";

export function parseSupportIdempotencyKey(value: unknown): Readonly<{key: string; issuedAtMilliseconds: number}> {
  if (typeof value !== "string" || !/^support-v1\.[0-9]{13}\.[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u.test(value)) return invalidCommunication("idempotencyKey");
  return {key: value, issuedAtMilliseconds: integer(Number(value.split(".")[1]), 0)};
}
/** The app supplies entropy and clock; this contract package never reads a platform API. */
export function createSupportIdempotencyKey(issuedAtMilliseconds: number, randomUuid: string): string {
  integer(issuedAtMilliseconds, 1_000_000_000_000, 9_999_999_999_999);
  return parseSupportIdempotencyKey(`support-v1.${issuedAtMilliseconds}.${uuid(randomUuid)}`).key;
}
export function classifySupportKeyTime(key: string, databaseNowMilliseconds: number, existingReceipt: boolean): "NEW" | "REPLAY" | "INVALID" | "EXPIRED" {
  const {issuedAtMilliseconds} = parseSupportIdempotencyKey(key);
  integer(databaseNowMilliseconds, 0);
  if (databaseNowMilliseconds >= issuedAtMilliseconds + SUPPORT_RECEIPT_RETENTION_MS) return "EXPIRED";
  if (existingReceipt) return "REPLAY";
  if (issuedAtMilliseconds > databaseNowMilliseconds + 120_000) return "INVALID";
  return issuedAtMilliseconds < databaseNowMilliseconds - 600_000 ? "EXPIRED" : "NEW";
}
/** D3 SHA-256 input, after normalizing all fields into the fixed wire order. */
export function canonicalSupportMutationPayload(action: SupportMutationAction, payload: unknown): string {
  switch (action) {
    case "CREATE_TICKET": return JSON.stringify(parseTicketCreate(payload));
    case "PUBLISH_REPLY": return JSON.stringify(parseReplyWrite(payload));
    case "ACKNOWLEDGE_TICKET": case "RETRY_NOTIFICATION": return JSON.stringify(parseEmptySupportMutation(payload));
    case "CREATE_ANNOUNCEMENT": return JSON.stringify(parseAnnouncementCreate(payload));
    case "UPDATE_ANNOUNCEMENT": return JSON.stringify(parseAnnouncementUpdate(payload));
    default: return invalidCommunication();
  }
}
