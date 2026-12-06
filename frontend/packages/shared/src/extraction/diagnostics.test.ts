import { describe, expect, it } from "vitest";

import {
  GENERIC_DIAGNOSTIC_FALLBACK_KEY,
  isCanonicalDiagnosticCode,
  isKnownProblemCode,
  isKnownReasonCode,
  isKnownWarningCode,
  KNOWN_PROBLEM_CODES,
  KNOWN_REASON_CODES,
  KNOWN_WARNING_CODES,
  problemDisplayKey,
  reasonDisplayKey,
  RESERVED_ACCESS_REASON_CODES,
  warningDisplayKey,
} from "./diagnostics";

describe("diagnostic registry", () => {
  it("keeps the approved reason registry with the six reserved access reasons", () => {
    expect(KNOWN_REASON_CODES).toHaveLength(36);
    expect(new Set(KNOWN_REASON_CODES).size).toBe(36);
    expect(RESERVED_ACCESS_REASON_CODES).toHaveLength(6);
    for (const reserved of RESERVED_ACCESS_REASON_CODES) {
      expect(isKnownReasonCode(reserved)).toBe(true);
    }
  });

  it("keeps the warning registry and the extraction plus admission problem codes", () => {
    expect(KNOWN_WARNING_CODES).toEqual([
      "EVIDENCE_MISMATCH",
      "RESOLVED_TYPE_CONFLICT",
      "CANDIDATE_LIMIT_REACHED",
    ]);
    expect(Object.keys(KNOWN_PROBLEM_CODES)).toHaveLength(14);
    expect(KNOWN_PROBLEM_CODES.REQUEST_TOO_LARGE).toBe(413);
    expect(KNOWN_PROBLEM_CODES.UNSUPPORTED_REQUEST_MEDIA_TYPE).toBe(415);
    expect(KNOWN_PROBLEM_CODES.INTERNAL_ERROR).toBe(500);
    expect(KNOWN_PROBLEM_CODES.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED).toBe(429);
    expect(KNOWN_PROBLEM_CODES.SYNC_EXTRACTION_CONCURRENCY_LIMITED).toBe(429);
    expect(KNOWN_PROBLEM_CODES.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED).toBe(429);
    expect(KNOWN_PROBLEM_CODES.SYNC_EXTRACTION_DISABLED).toBe(503);
    expect(KNOWN_PROBLEM_CODES.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE).toBe(503);
  });

  it("checks the canonical ASCII uppercase snake-case format", () => {
    expect(isCanonicalDiagnosticCode("GEMINI_TIMED_OUT")).toBe(true);
    expect(isCanonicalDiagnosticCode("A")).toBe(true);
    expect(isCanonicalDiagnosticCode("A".repeat(64))).toBe(true);
    expect(isCanonicalDiagnosticCode("A".repeat(65))).toBe(false);
    expect(isCanonicalDiagnosticCode("lower_case")).toBe(false);
    expect(isCanonicalDiagnosticCode("1LEADING_DIGIT")).toBe(false);
    expect(isCanonicalDiagnosticCode("BAD-CODE")).toBe(false);
    expect(isCanonicalDiagnosticCode("")).toBe(false);
  });

  it("falls back to one generic key for unknown codes without changing anything else", () => {
    expect(reasonDisplayKey("GEMINI_TIMED_OUT")).toBe("GEMINI_TIMED_OUT");
    expect(reasonDisplayKey("FUTURE_ADDITIVE_DIAGNOSTIC")).toBe(GENERIC_DIAGNOSTIC_FALLBACK_KEY);
    expect(reasonDisplayKey(null)).toBeNull();
    expect(warningDisplayKey("CANDIDATE_LIMIT_REACHED")).toBe("CANDIDATE_LIMIT_REACHED");
    expect(warningDisplayKey("FUTURE_WARNING")).toBe(GENERIC_DIAGNOSTIC_FALLBACK_KEY);
    expect(problemDisplayKey("URL_REQUIRED")).toBe("URL_REQUIRED");
    expect(problemDisplayKey("FUTURE_PROBLEM")).toBe(GENERIC_DIAGNOSTIC_FALLBACK_KEY);
    expect(isKnownWarningCode("EVIDENCE_MISMATCH")).toBe(true);
    expect(isKnownProblemCode("URL_REQUIRED")).toBe(true);
  });
});
