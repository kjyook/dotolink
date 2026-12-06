import { exact } from '@pinpop/shared/support';

export const PLACE_FILTERS = [
  'ALL',
  'IMAGE_ONLY_FAILED',
  'TEXT_FAILED',
  'BOTH_FAILED',
  'WAITING',
  'RUNNING',
  'EMPTY',
  'NOT_REQUESTED',
  'COMPLETE',
] as const;
const TEXT = [
  'PENDING',
  'PROCESSING',
  'RETRY_WAIT',
  'READY',
  'PARTIAL',
  'EMPTY',
  'FAILED',
  'SKIPPED',
] as const;
const IMAGE = ['PENDING', 'PROCESSING', 'READY', 'EMPTY', 'FAILED', 'SKIPPED'] as const;
const PHASES = ['IDLE', 'WAITING', 'RUNNING'] as const;
const MODES = ['FULL', 'PHOTO_REPAIR'] as const;
const ACCEPTANCE = ['ACCEPTED', 'ALREADY_QUEUED', 'SKIPPED'] as const;
const PROGRESS = [
  'WAITING',
  'ADMITTED',
  'SATISFIED',
  'FAILED',
  'BLOCKED',
  'CANCELLED',
  'UNKNOWN',
  'UNAVAILABLE',
] as const;
const BLOCK = [
  'ALREADY_COMPLETE',
  'ALREADY_QUEUED',
  'STALE_SELECTION',
  'SOURCE_NOT_ALLOWED',
  'RIGHTS_REVOKED',
  'UNKNOWN_EXECUTION',
  'COOLDOWN',
  'OPERATOR_BACKLOG_FULL',
  'ADMISSION_PAUSED',
  'WORKER_UNAVAILABLE',
  'GLOBAL_CAPACITY',
  'GLOBAL_QUOTA',
  'EPOCH_CHANGED',
  'OPERATOR_REVOKED',
  'MISSING',
] as const;
const TERMINAL = [
  'SOURCE_INCOMPLETE',
  'IDENTITY_UNVERIFIED',
  'ACCESS_BLOCKED',
  'PROVIDER_UNAVAILABLE',
  'BUDGET_EXHAUSTED',
  'DEADLINE',
  'INTERNAL_FAILURE',
  'ATTEMPT_EXHAUSTED',
  'RESULT_TOO_LARGE',
  'CAPABILITY_EXPIRED',
  'STALE_TARGET',
] as const;
export const PUBLIC_PLACE_ID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;
export const BATCH_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;
export const SELECTION_VERSION = /^[0-9a-f]{64}$/u;
export const PLACE_CURSOR = /^[A-Za-z0-9_-]{135}$/u;
export const BATCH_KEY =
  /^ops-enrich-v1\.[0-9]{13}\.[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;
export type PlaceFilter = (typeof PLACE_FILTERS)[number];
export type PlaceMode = (typeof MODES)[number];

function fail(): never {
  throw new Error('Invalid place operations contract');
}
function token(value: unknown, pattern: RegExp): string {
  return typeof value === 'string' && pattern.test(value) ? value : fail();
}
function enumValue<T extends string>(value: unknown, values: readonly T[]): T {
  return typeof value === 'string' && (values as readonly string[]).includes(value)
    ? (value as T)
    : fail();
}
function optionalEnum<T extends string>(value: unknown, values: readonly T[]): T | null {
  return value === null ? null : enumValue(value, values);
}
function label(value: unknown): string | null {
  if (value === null) return null;
  return typeof value === 'string' &&
    value.length > 0 &&
    new TextEncoder().encode(value).length <= 1024
    ? value
    : fail();
}
function time(value: unknown): string | null {
  if (value === null) return null;
  return typeof value === 'string' &&
    value.length <= 35 &&
    /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/u.test(value) &&
    Number.isFinite(Date.parse(value))
    ? value
    : fail();
}
function flag(value: unknown): boolean {
  return typeof value === 'boolean' ? value : fail();
}

function terminal(value: unknown) {
  if (value === null) return null;
  const row = exact(value, [
    'textStatus',
    'imageStatus',
    'terminalAt',
    'terminalReason',
    'retryAfter',
  ]);
  return {
    textStatus: optionalEnum(row.textStatus, TEXT),
    imageStatus: optionalEnum(row.imageStatus, IMAGE),
    terminalAt: time(row.terminalAt),
    terminalReason: optionalEnum(row.terminalReason, TERMINAL),
    retryAfter: time(row.retryAfter),
  };
}

function placeRow(value: unknown) {
  const row = exact(value, [
    'publicPlaceId',
    'name',
    'address',
    'status',
    'textStatus',
    'imageStatus',
    'displayableImageCount',
    'currentPhase',
    'waitReason',
    'queuedAt',
    'startedAt',
    'imagePublishedAt',
    'terminalAt',
    'terminalReason',
    'retryAfter',
    'retryEligible',
    'retryBlockedReason',
    'expectedMode',
    'selectionVersion',
    'lastTerminalSummary',
  ]);
  const retryEligible = flag(row.retryEligible);
  const expectedMode = optionalEnum(row.expectedMode, MODES);
  const retryBlockedReason = optionalEnum(row.retryBlockedReason, BLOCK);
  if (
    (retryEligible && (!expectedMode || retryBlockedReason !== null)) ||
    (!retryEligible && retryBlockedReason === null)
  )
    fail();
  if (
    typeof row.displayableImageCount !== 'number' ||
    !Number.isInteger(row.displayableImageCount) ||
    row.displayableImageCount < 0 ||
    row.displayableImageCount > 3
  )
    fail();
  return {
    publicPlaceId: token(row.publicPlaceId, PUBLIC_PLACE_ID),
    name: label(row.name),
    address: label(row.address),
    status: enumValue(row.status, PLACE_FILTERS),
    textStatus: optionalEnum(row.textStatus, TEXT),
    imageStatus: optionalEnum(row.imageStatus, IMAGE),
    displayableImageCount: row.displayableImageCount,
    currentPhase: enumValue(row.currentPhase, PHASES),
    waitReason: optionalEnum(row.waitReason, BLOCK),
    queuedAt: time(row.queuedAt),
    startedAt: time(row.startedAt),
    imagePublishedAt: time(row.imagePublishedAt),
    terminalAt: time(row.terminalAt),
    terminalReason: optionalEnum(row.terminalReason, TERMINAL),
    retryAfter: time(row.retryAfter),
    retryEligible,
    retryBlockedReason,
    expectedMode,
    selectionVersion: token(row.selectionVersion, SELECTION_VERSION),
    lastTerminalSummary: terminal(row.lastTerminalSummary),
  };
}

export function parsePlacePage(value: unknown) {
  const page = exact(value, ['items', 'nextCursor']);
  if (!Array.isArray(page.items) || page.items.length > 50) fail();
  const items = page.items.map(placeRow);
  if (new Set(items.map((row) => row.publicPlaceId)).size !== items.length) fail();
  return {
    items,
    nextCursor: page.nextCursor === null ? null : token(page.nextCursor, PLACE_CURSOR),
  };
}
export type PlaceRow = ReturnType<typeof placeRow>;
export type PlacePage = ReturnType<typeof parsePlacePage>;

export function parsePlaceDetail(value: unknown, id: string) {
  const detail = exact(value, ['current', 'lastTerminalSummary', 'traceAvailable']);
  const current = placeRow(detail.current);
  if (current.publicPlaceId !== id) fail();
  return {
    current,
    lastTerminalSummary: terminal(detail.lastTerminalSummary),
    traceAvailable: flag(detail.traceAvailable),
  };
}
export type PlaceDetail = ReturnType<typeof parsePlaceDetail>;

export function parsePlaceBatch(value: unknown, id: string) {
  const batch = exact(value, ['batchId', 'acceptance', 'currentProgress']);
  if (
    token(batch.batchId, BATCH_ID) !== id ||
    !Array.isArray(batch.acceptance) ||
    batch.acceptance.length < 1 ||
    batch.acceptance.length > 10 ||
    !Array.isArray(batch.currentProgress) ||
    batch.currentProgress.length > batch.acceptance.length
  )
    fail();
  const acceptance = batch.acceptance.map((item) => {
    const row = exact(item, ['publicPlaceId', 'status', 'mode', 'reason', 'retryAfter']);
    const status = enumValue(row.status, ACCEPTANCE);
    const mode = optionalEnum(row.mode, MODES);
    const reason = optionalEnum(row.reason, BLOCK);
    if (status === 'SKIPPED' ? reason === null : mode === null || reason !== null) fail();
    return {
      publicPlaceId: token(row.publicPlaceId, PUBLIC_PLACE_ID),
      status,
      mode,
      reason,
      retryAfter: time(row.retryAfter),
    };
  });
  const accepted = new Set(
    acceptance.filter((row) => row.status !== 'SKIPPED').map((row) => row.publicPlaceId),
  );
  if (new Set(acceptance.map((row) => row.publicPlaceId)).size !== acceptance.length) fail();
  const currentProgress = batch.currentProgress.map((item) => {
    const row = exact(item, [
      'publicPlaceId',
      'state',
      'reason',
      'queuedAt',
      'startedAt',
      'terminalAt',
      'retryAfter',
      'textStatus',
      'imageStatus',
    ]);
    const place = token(row.publicPlaceId, PUBLIC_PLACE_ID);
    if (!accepted.delete(place)) fail();
    return {
      publicPlaceId: place,
      state: enumValue(row.state, PROGRESS),
      reason: optionalEnum(row.reason, BLOCK),
      queuedAt: time(row.queuedAt),
      startedAt: time(row.startedAt),
      terminalAt: time(row.terminalAt),
      retryAfter: time(row.retryAfter),
      textStatus: optionalEnum(row.textStatus, TEXT),
      imageStatus: optionalEnum(row.imageStatus, IMAGE),
    };
  });
  if (accepted.size !== 0) fail();
  return { batchId: id, acceptance, currentProgress };
}
export type PlaceBatch = ReturnType<typeof parsePlaceBatch>;

export function parsePlaceProblem(value: unknown, status: number) {
  const problem = exact(value, ['schemaVersion', 'code', 'field']);
  const codes: Readonly<Record<number, readonly string[]>> = {
    400: ['INVALID_REQUEST', 'INVALID_CURSOR', 'INVALID_KEY'],
    401: ['AUTH_ACCESS_MISSING'],
    403: ['OPERATOR_FORBIDDEN'],
    404: ['NOT_FOUND'],
    409: ['KEY_CONFLICT', 'KEY_EXPIRED'],
    413: ['REQUEST_TOO_LARGE'],
    503: ['TEMPORARILY_UNAVAILABLE'],
  };
  if (
    problem.schemaVersion !== 1 ||
    problem.field !== null ||
    typeof problem.code !== 'string' ||
    !(codes[status] ?? []).includes(problem.code)
  )
    fail();
  return { code: problem.code };
}
