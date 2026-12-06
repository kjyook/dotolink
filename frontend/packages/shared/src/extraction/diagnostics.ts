/**
 * Diagnostic code registry. Codes are extensible additive diagnostics for
 * display only: clients never derive state, retryability or allowed actions
 * from a code string, and unknown codes fall back to one generic safe key.
 */

export const DIAGNOSTIC_CODE_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/;

export const KNOWN_REASON_CODES = [
  "FEATURE_DISABLED",
  "PROVIDER_DISABLED",
  "MISSING_CONFIGURATION",
  "CONCURRENCY_LIMITED",
  "LOGIN_REQUIRED",
  "PRIVATE_CONTENT",
  "DELETED_CONTENT",
  "REGION_RESTRICTED",
  "CHALLENGE_REQUIRED",
  "POLICY_BLOCKED",
  "APIFY_BUILD_UNAVAILABLE",
  "APIFY_BUILD_MISMATCH",
  "APIFY_COST_LIMIT_UNAVAILABLE",
  "APIFY_RUN_FAILED",
  "APIFY_RUN_ID_UNKNOWN",
  "APIFY_RUN_TIMED_OUT",
  "APIFY_RATE_LIMITED",
  "APIFY_RESULT_EMPTY",
  "APIFY_RESULT_FANOUT",
  "APIFY_RESULT_SHAPE_INVALID",
  "SOURCE_TARGET_MISMATCH",
  "PROVIDER_RESPONSE_TOO_LARGE",
  "CAPTION_NOT_FOUND",
  "PROVIDER_CLEANUP_FAILED",
  "PROVIDER_CLEANUP_UNCONFIRMED",
  "GEMINI_SAFETY_BLOCKED",
  "GEMINI_INVALID_JSON",
  "GEMINI_SCHEMA_MISMATCH",
  "GEMINI_OUTPUT_LIMIT",
  "GEMINI_TIMED_OUT",
  "GEMINI_RATE_LIMITED",
  "GEMINI_UNEXPECTED_RESPONSE",
  "EVIDENCE_MISMATCH",
  "NO_CANDIDATE_FOUND",
  "UPSTREAM_UNAVAILABLE",
  "INTERNAL_ERROR",
] as const;
export type KnownReasonCode = (typeof KNOWN_REASON_CODES)[number];

/** Reserved access reasons; the current acquisition profile never emits them. */
export const RESERVED_ACCESS_REASON_CODES = [
  "LOGIN_REQUIRED",
  "PRIVATE_CONTENT",
  "DELETED_CONTENT",
  "REGION_RESTRICTED",
  "CHALLENGE_REQUIRED",
  "POLICY_BLOCKED",
] as const;

export const WARNING_EVIDENCE_MISMATCH = "EVIDENCE_MISMATCH";
export const WARNING_RESOLVED_TYPE_CONFLICT = "RESOLVED_TYPE_CONFLICT";
export const WARNING_CANDIDATE_LIMIT_REACHED = "CANDIDATE_LIMIT_REACHED";

export const KNOWN_WARNING_CODES = [
  WARNING_EVIDENCE_MISMATCH,
  WARNING_RESOLVED_TYPE_CONFLICT,
  WARNING_CANDIDATE_LIMIT_REACHED,
] as const;
export type KnownWarningCode = (typeof KNOWN_WARNING_CODES)[number];

export const KNOWN_PROBLEM_CODES = {
  URL_REQUIRED: 400,
  INVALID_URL: 400,
  URL_TOO_LONG: 400,
  UNSUPPORTED_HOST: 400,
  UNSUPPORTED_URL_FORMAT: 400,
  INVALID_REQUEST: 400,
  REQUEST_TOO_LARGE: 413,
  UNSUPPORTED_REQUEST_MEDIA_TYPE: 415,
  INTERNAL_ERROR: 500,
  SYNC_EXTRACTION_USER_QUOTA_EXCEEDED: 429,
  SYNC_EXTRACTION_CONCURRENCY_LIMITED: 429,
  SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED: 429,
  SYNC_EXTRACTION_DISABLED: 503,
  SYNC_EXTRACTION_CAPACITY_UNAVAILABLE: 503,
} as const;
export type KnownProblemCode = keyof typeof KNOWN_PROBLEM_CODES;

export function isCanonicalDiagnosticCode(code: string): boolean {
  return DIAGNOSTIC_CODE_PATTERN.test(code);
}

export function isKnownReasonCode(code: string): code is KnownReasonCode {
  return (KNOWN_REASON_CODES as readonly string[]).includes(code);
}

export function isKnownWarningCode(code: string): code is KnownWarningCode {
  return (KNOWN_WARNING_CODES as readonly string[]).includes(code);
}

export function isKnownProblemCode(code: string): code is KnownProblemCode {
  return Object.hasOwn(KNOWN_PROBLEM_CODES, code);
}

export const GENERIC_DIAGNOSTIC_FALLBACK_KEY = "UNKNOWN_DIAGNOSTIC";

/**
 * Display key for a reason code: the code itself when registered, otherwise the
 * generic fallback. Unknown codes never change status, retryability or actions.
 */
export function reasonDisplayKey(code: string | null): string | null {
  if (code === null) {
    return null;
  }
  return isKnownReasonCode(code) ? code : GENERIC_DIAGNOSTIC_FALLBACK_KEY;
}

export function warningDisplayKey(code: string): string {
  return isKnownWarningCode(code) ? code : GENERIC_DIAGNOSTIC_FALLBACK_KEY;
}

export function problemDisplayKey(code: string): string {
  return isKnownProblemCode(code) ? code : GENERIC_DIAGNOSTIC_FALLBACK_KEY;
}
