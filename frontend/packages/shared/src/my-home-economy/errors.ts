import { decodeMyHomeJson, readMyHomeCustomization, type MyHomeCustomization } from "../my-home-customization";
import { readMyHomeOffer } from "./responses";
import type { MyHomeOffer } from "./policy";
import { exact, fail, member } from "./validation";

export const MY_HOME_ERROR_POLICY = Object.freeze({
  INVALID_REQUEST: { status: 400, retryable: false, terminalReceipt: false },
  ITEM_NOT_FOUND: { status: 404, retryable: false, terminalReceipt: true },
  QUEST_NOT_FOUND: { status: 404, retryable: false, terminalReceipt: true },
  REVISION_CONFLICT: { status: 409, retryable: false, terminalReceipt: true },
  CATALOG_VERSION_UNSUPPORTED: { status: 409, retryable: false, terminalReceipt: true },
  OFFER_CHANGED: { status: 409, retryable: false, terminalReceipt: true },
  ITEM_NOT_OWNED: { status: 409, retryable: false, terminalReceipt: true },
  INSUFFICIENT_BALANCE: { status: 409, retryable: false, terminalReceipt: true },
  QUEST_NOT_COMPLETE: { status: 409, retryable: false, terminalReceipt: true },
  QUEST_EXPIRED: { status: 409, retryable: false, terminalReceipt: true },
  IDEMPOTENCY_KEY_REUSED: { status: 409, retryable: false, terminalReceipt: false },
  ACTIVITY_SYNC_PENDING: { status: 409, retryable: true, terminalReceipt: false },
  BALANCE_LIMIT: { status: 409, retryable: true, terminalReceipt: false },
  HOME_UNAVAILABLE: { status: 503, retryable: true, terminalReceipt: false },
} as const);
Object.values(MY_HOME_ERROR_POLICY).forEach(Object.freeze);
export type MyHomeErrorCode = keyof typeof MY_HOME_ERROR_POLICY;
export type MyHomeError =
  | { readonly code: "REVISION_CONFLICT"; readonly retryable: false; readonly currentCustomization: MyHomeCustomization }
  | { readonly code: "OFFER_CHANGED"; readonly retryable: false; readonly currentOffer: MyHomeOffer }
  | { readonly code: Exclude<MyHomeErrorCode, "REVISION_CONFLICT" | "OFFER_CHANGED">; readonly retryable: boolean };
// Auth/policy and a transport-only 413 stay with the existing transport/auth readers.
export const readMyHomeError = (status: number, value: unknown): MyHomeError => {
  if (value === null || typeof value !== "object" || !Object.hasOwn(value, "code")) return fail("Expected a home error");
  const code = member((value as { code: unknown }).code, Object.keys(MY_HOME_ERROR_POLICY) as MyHomeErrorCode[]);
  const policy = MY_HOME_ERROR_POLICY[code];
  const r = exact(value, ["code", "retryable", ...(code === "REVISION_CONFLICT" ? ["currentCustomization"] : code === "OFFER_CHANGED" ? ["currentOffer"] : [])]);
  if (status !== policy.status || r["retryable"] !== policy.retryable) return fail("Mismatched error status/retry policy");
  if (code === "REVISION_CONFLICT") return { code, retryable: false, currentCustomization: readMyHomeCustomization(r["currentCustomization"]) };
  if (code === "OFFER_CHANGED") return { code, retryable: false, currentOffer: readMyHomeOffer(r["currentOffer"]) };
  return { code, retryable: policy.retryable };
};
export const parseMyHomeError = (status: number, bytes: Uint8Array) => readMyHomeError(status, decodeMyHomeJson(bytes));
export const myHomeRetryIdentity = (code: MyHomeErrorCode | "TIMEOUT" | "TRANSPORT_FAILURE"):
  "SAME_FROZEN_REQUEST" | "NEW_REQUEST_AFTER_CONFIRMATION" | "CORRECT_REQUEST" => {
  if (code === "TIMEOUT" || code === "TRANSPORT_FAILURE") return "SAME_FROZEN_REQUEST";
  // This error writes no new receipt, but the existing receipt permanently owns the ID.
  if (code === "IDEMPOTENCY_KEY_REUSED") return "NEW_REQUEST_AFTER_CONFIRMATION";
  const policy = MY_HOME_ERROR_POLICY[code];
  return policy.retryable ? "SAME_FROZEN_REQUEST" : policy.terminalReceipt ? "NEW_REQUEST_AFTER_CONFIRMATION" : "CORRECT_REQUEST";
};
