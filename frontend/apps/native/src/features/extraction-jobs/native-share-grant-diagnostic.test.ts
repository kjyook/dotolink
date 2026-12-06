import { describe, expect, it } from 'vitest';

import {
  EMPTY_SHARE_GRANT_DIAGNOSTIC,
  SHARE_GRANT_DIAGNOSTIC_CODES,
  SHARE_GRANT_DIAGNOSTIC_PHASES,
  automaticResetRecentlyUsed,
  diagnosticMinute,
  parseShareGrantDiagnostic,
  shareGrantDiagnosticCode,
  withAutomaticReset,
  withShareGrantFailure,
  withShareGrantSuccess,
} from './native-share-grant-diagnostic';

const NOW = Date.parse('2026-11-23T03:04:59.000Z');

describe('share grant diagnostic record', () => {
  it('round-trips only the closed nonsecret schema within 1KiB', () => {
    let value = withShareGrantFailure(EMPTY_SHARE_GRANT_DIAGNOSTIC, {
      code: 'GRANT_GENERATION_CONFLICT', httpStatus: 409, phase: 'REPLAY', expected: 'ZERO', at: diagnosticMinute(NOW),
    }, true);
    value = withAutomaticReset(value, NOW);
    const text = JSON.stringify(value);
    expect(text.length).toBeLessThanOrEqual(1024);
    expect(parseShareGrantDiagnostic(text)).toEqual(value);
    expect(value.lastFailure?.at).toBe('2026-11-23T03:04Z');
    expect(parseShareGrantDiagnostic(JSON.stringify({ ...value, installationId: 'x' }))).toBeNull();
    expect(parseShareGrantDiagnostic(JSON.stringify({ ...value, lastFailure: { ...value.lastFailure, code: 'ppig1_secret' } }))).toBeNull();
    expect(parseShareGrantDiagnostic(JSON.stringify({ ...value, consecutiveConflicts: 100 }))).toBeNull();
    expect(parseShareGrantDiagnostic('not json')).toBeNull();
  });

  it('ends the conflict streak on any other failure or on success', () => {
    const failure = { code: 'GRANT_GENERATION_CONFLICT', httpStatus: 409, phase: 'INITIAL', expected: 'ZERO', at: diagnosticMinute(NOW) } as const;
    let value = withShareGrantFailure(withShareGrantFailure(EMPTY_SHARE_GRANT_DIAGNOSTIC, failure, true), failure, true);
    expect(value.consecutiveConflicts).toBe(2);
    value = withShareGrantFailure(value, { ...failure, code: 'TRANSPORT', httpStatus: null }, false);
    expect(value.consecutiveConflicts).toBe(0);
    value = withShareGrantFailure(value, failure, true);
    expect(value.consecutiveConflicts).toBe(1);
    const reset = withAutomaticReset(value, NOW);
    const succeeded = withShareGrantSuccess(reset);
    expect(succeeded).toMatchObject({ consecutiveConflicts: 0, automaticResetCount: 1, lastAutomaticResetAt: reset.lastAutomaticResetAt });
    expect(withShareGrantSuccess(succeeded)).toBe(succeeded);
  });

  it('caps counters and bounds automatic resets to one per 24 hours', () => {
    let value = EMPTY_SHARE_GRANT_DIAGNOSTIC;
    for (let i = 0; i < 120; i += 1) value = withAutomaticReset(value, NOW);
    expect(value.automaticResetCount).toBe(99);
    expect(automaticResetRecentlyUsed(value, NOW + 23 * 3_600_000)).toBe(true);
    expect(automaticResetRecentlyUsed(value, NOW + 24 * 3_600_000)).toBe(false);
    expect(automaticResetRecentlyUsed(EMPTY_SHARE_GRANT_DIAGNOSTIC, NOW)).toBe(false);
  });

  it('formats a short support code for every code and phase', () => {
    const codes = new Set<string>();
    for (const code of SHARE_GRANT_DIAGNOSTIC_CODES) {
      for (const phase of SHARE_GRANT_DIAGNOSTIC_PHASES) {
        const support = shareGrantDiagnosticCode({ code, httpStatus: null, phase, expected: 'POSITIVE', at: diagnosticMinute(NOW) })!;
        expect(support).toMatch(/^000-[A-Z]{3}-[A-Z]{3}$/);
        codes.add(support);
      }
    }
    expect(codes.size).toBe(SHARE_GRANT_DIAGNOSTIC_CODES.length * SHARE_GRANT_DIAGNOSTIC_PHASES.length);
    expect(shareGrantDiagnosticCode({ code: 'IDEMPOTENCY_CONFLICT', httpStatus: 409, phase: 'KNOWN_RETRY', expected: 'ZERO', at: diagnosticMinute(NOW) }))
      .toBe('409-IDC-KRT');
    expect(shareGrantDiagnosticCode(null)).toBeNull();
  });
});
