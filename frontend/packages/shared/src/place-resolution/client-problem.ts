import { mapExact, mapCap, invalidMapPlace } from '../map-place-search/wire';
import { parseNaverProviderProblem, type PlaceProviderDiagnostic } from '../extraction-job';
const FAILURES = {
  PLACE_CONTRACT_REQUIRED: [409,false], REQUEST_INVALID: [400, false], REQUEST_TOO_LARGE: [413, false], UNSUPPORTED_MEDIA_TYPE: [415, false],
  SEARCH_CONCURRENCY_LIMITED: [429, true], CONCURRENCY_LIMITED: [429, true], SEARCH_TIMED_OUT: [504, true],
  SEARCH_PROOF_TOO_LARGE: [502, true], SEARCH_UNAVAILABLE: [503, true], RESULT_TOO_LARGE: [502, false],
  PROOF_INVALID: [422, false], PROOF_EXPIRED: [409, false], IDENTITY_SELECTION_CHANGED: [409, false],
  IDENTITY_CONFLICT: [409, false], IDENTITY_OPTIONS_UNAVAILABLE: [503, false], CATEGORY_POLICY_CHANGED: [409, false],
  PAYLOAD_TOO_LARGE: [413, false], PLACE_DATA_EPOCH_EXPIRED: [410, false], PLACE_CAPABILITY_UNAVAILABLE: [503, false], INTERNAL_ERROR: [500, false],
} as const;
export interface ClientPlaceProblem { readonly type: string; readonly title: string; readonly status: number; readonly code: keyof typeof FAILURES | 'UNAVAILABLE' | 'PLACE_PROVIDER_TIMEOUT' | 'PLACE_PROVIDER_REQUEST_FAILED' | 'PLACE_PROVIDER_UNAVAILABLE'; readonly retryable: boolean; readonly diagnostic: PlaceProviderDiagnostic | null; }
export function parseClientPlaceProblem(value: unknown, status: number): ClientPlaceProblem {
  const raw = mapExact(value, ['type','title','status','code','retryable','diagnostic']); mapCap(value, 4096);
  if (raw.diagnostic !== null) {
    const parsed = parseNaverProviderProblem(value, status, 'https://pinpop.example/problems/place-resolution', 'Place request failed');
    const code = status === 504 ? 'PLACE_PROVIDER_TIMEOUT' : status === 502 ? 'PLACE_PROVIDER_REQUEST_FAILED' : 'PLACE_PROVIDER_UNAVAILABLE';
    return { ...parsed, code };
  }
  if (raw.type !== 'https://pinpop.example/problems/place-resolution' || raw.title !== 'Place request failed' || raw.status !== status || typeof raw.retryable !== 'boolean') return invalidMapPlace();
  if (raw.code === 'UNAVAILABLE') { if (status !== 503) return invalidMapPlace(); return { type: raw.type, title: raw.title, status, code: raw.code, retryable: raw.retryable, diagnostic: null }; }
  if (typeof raw.code !== 'string' || !Object.hasOwn(FAILURES, raw.code)) return invalidMapPlace();
  const code = raw.code as keyof typeof FAILURES, [expectedStatus, retryable] = FAILURES[code];
  if (status !== expectedStatus || raw.retryable !== retryable) return invalidMapPlace();
  return { type: raw.type, title: raw.title, status, code, retryable, diagnostic: null };
}
export function placeProjectionExpired(code: string): boolean { return code === 'PLACE_DATA_EPOCH_EXPIRED' || code === 'PLACE_CAPABILITY_UNAVAILABLE'; }
