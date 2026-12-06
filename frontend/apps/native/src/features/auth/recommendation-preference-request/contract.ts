import type { AuthProblem } from '@pinpop/shared/auth';

export type NativePreferenceRequest = Readonly<{ kind: 'read' }> | Readonly<{ kind: 'write'; preferenceText: string }>;
export type NativePreferenceResult =
  | Readonly<{ kind: 'success'; preferenceText: string }>
  | Readonly<{ kind: 'invalid' }>
  | Readonly<{ kind: 'auth-required' }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null; outcomeUnknown?: true }>
  | Readonly<{ kind: 'unavailable'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'transport'; reason: 'network' | 'timeout' | 'contract' | 'aborted'; outcomeUnknown: boolean }>;

// java.lang.Character.isWhitespace / String.strip: NBSP, figure space and
// narrow NBSP are intentionally not stripped, unlike JavaScript trim().
const edgeWhitespace = /^[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+|[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+$/g;
const invalidUnicode = /\u0000|[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/;
export const normalizeNativePreference = (value: string): string => value.replace(edgeWhitespace, '');
export function validNativePreference(value: unknown, allowEmpty = false): value is string {
  if (typeof value !== 'string' || invalidUnicode.test(value)) return false;
  const length = [...normalizeNativePreference(value)].length;
  return length <= 500 && (allowEmpty || length > 0);
}
export function parseNativePreference(value: unknown): string {
  if (typeof value !== 'object' || value === null || Array.isArray(value) ||
      Object.keys(value).length !== 1 || !('preferenceText' in value) || !validNativePreference(value.preferenceText, true))
    throw new Error('Invalid preference response');
  return normalizeNativePreference(value.preferenceText);
}
