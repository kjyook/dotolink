import type { AuthProblem } from '@pinpop/shared/auth';

export type NativeRecommendationScope = 'MY_PLACES' | 'ALL_PLACES';
export type NativeRecommendationCategory = 'ALL' | 'CAFE' | 'FOOD' | 'EXHIBITION' | 'POPUP' | 'OTHER';
export type NativeRecommendationInput = Readonly<{
  scope: NativeRecommendationScope;
  query: string;
  region: string;
  category: NativeRecommendationCategory;
}>;
export type NativeRecommendationItem = Readonly<{
  placeId: string;
  cardId: string | null;
  placeName: string;
  address: string | null;
  reason: string;
}>;
export type NativeRecommendationValue = Readonly<{
  scope: NativeRecommendationScope;
  mode: 'COURSE';
}> & (
  | Readonly<{ status: 'READY'; method: 'AI' | 'SIMILARITY'; items: readonly NativeRecommendationItem[] }>
  | Readonly<{ status: 'EMPTY'; items: readonly [] }>
);
export type NativeRecommendationField = 'query' | 'region' | 'request';
export type NativeRecommendationResult =
  | Readonly<{ kind: 'success'; value: NativeRecommendationValue }>
  | Readonly<{ kind: 'invalid'; field: NativeRecommendationField }>
  | Readonly<{ kind: 'limited'; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'unavailable' }>
  | Readonly<{ kind: 'auth-required' }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'transport'; reason: 'network' | 'timeout' | 'contract' | 'aborted' }>;

const categories: readonly string[] = ['ALL', 'CAFE', 'FOOD', 'EXHIBITION', 'POPUP', 'OTHER'];
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const invalidUnicode = /\u0000|[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/;
const text = (value: unknown): value is string => typeof value === 'string' && !invalidUnicode.test(value);
const object = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value);
const invalid = (field: NativeRecommendationField) => ({ valid: false, field } as const);

/** Creates a private immutable input snapshot before any asynchronous work. */
export function validateNativeRecommendationInput(input: NativeRecommendationInput) {
  if (!text(input.query) || [...input.query.trim()].length > 500) return invalid('query');
  if (!text(input.region) || [...input.region.trim()].length > 80) return invalid('region');
  if (!['MY_PLACES', 'ALL_PLACES'].includes(input.scope) || !categories.includes(input.category)) return invalid('request');
  const value = Object.freeze({ scope: input.scope, query: input.query.trim(), region: input.region.trim(), category: input.category });
  const body = JSON.stringify({ query: value.query, mode: 'COURSE', region: value.region, category: value.category });
  if (new TextEncoder().encode(body).byteLength > 8_192) return invalid('request');
  return { valid: true, value, body } as const;
}

export function parseNativeRecommendation(value: unknown, scope: NativeRecommendationScope): NativeRecommendationValue {
  const fail = (): never => { throw new Error('Invalid recommendation response'); };
  if (!object(value) || value.scope !== scope || value.mode !== 'COURSE' || !Array.isArray(value.items)) return fail();
  if (value.status === 'EMPTY') {
    if (value.items.length !== 0 || value.method !== undefined && value.method !== 'AI' && value.method !== 'SIMILARITY') return fail();
    return Object.freeze({ status: 'EMPTY', scope, mode: 'COURSE', items: Object.freeze([]) as readonly [] });
  }
  if (value.status !== 'READY' || !['AI', 'SIMILARITY'].includes(value.method as string) || value.items.length < 1 || value.items.length > 3) return fail();
  const ids = new Set<string>();
  const items = value.items.map((item: unknown): NativeRecommendationItem => {
    if (!object(item) || typeof item.placeId !== 'string' || !uuid.test(item.placeId) || ids.has(item.placeId) ||
      item.cardId !== null && (typeof item.cardId !== 'string' || !uuid.test(item.cardId)) ||
      !text(item.placeName) || item.placeName.trim().length === 0 ||
      item.address !== null && !text(item.address) || !text(item.reason) || item.reason.trim().length === 0 || [...item.reason].length > 200) return fail();
    ids.add(item.placeId);
    return Object.freeze({ placeId: item.placeId, cardId: item.cardId as string | null, placeName: item.placeName,
      address: item.address as string | null, reason: item.reason });
  });
  return Object.freeze({ status: 'READY', scope, mode: 'COURSE', method: value.method as 'AI' | 'SIMILARITY', items: Object.freeze(items) });
}

export function recommendationRetryAt(header: string | null, now: number): number | null {
  if (header === null) return null;
  if (/^[0-9]+$/.test(header)) {
    const deadline = now + Number(header) * 1_000;
    return Number.isSafeInteger(deadline) ? deadline : null;
  }
  // HTTP-date only; Date.parse also accepts unrelated numeric/locale strings.
  if (!/^(Mon|Tue|Wed|Thu|Fri|Sat|Sun), \d{2} (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) \d{4} \d{2}:\d{2}:\d{2} GMT$/.test(header)) return null;
  const deadline = Date.parse(header);
  return Number.isFinite(deadline) && new Date(deadline).toUTCString() === header ? Math.max(now, deadline) : null;
}
