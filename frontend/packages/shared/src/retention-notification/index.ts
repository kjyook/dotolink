export type RetentionAudience = 'SELF_TEST' | 'REGISTERED';
export type RetentionDestination =
  | { destination: 'CARD_DETAIL'; cardId: string }
  | { destination: 'LIBRARY' | 'APP_HOME' };
export type RetentionPushData = { family: 'retention.v1'; locator: string };
export type RetentionResolveRequest = { locator: string };
export type RetentionPreviewRequest = { audience: RetentionAudience; title: string; body: string };
export type RetentionConfirmRequest = { previewId: string };
export type RetentionBatchReceipt = { batchId: string; opensAt: string; expiresAt: string };
export type RetentionPreview = RetentionPreviewRequest & {
  previewId: string; recipientCount: number; opensAt: string; expiresAt: string; previewExpiresAt: string;
};
export type RetentionBatch = RetentionBatchReceipt & {
  audience: RetentionAudience;
  createdAt: string;
  closedAt: string | null;
  recipientCount: number;
  pendingCount: number;
  inProgressCount: number;
  acceptedCount: number;
  skippedCount: number;
  failedCount: number;
  unknownCount: number;
  expiredCount: number;
  deletedCount: number;
};

const locator = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
const instant = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;
const batchCountKeys = [
  'pendingCount', 'inProgressCount', 'acceptedCount', 'skippedCount', 'failedCount',
  'unknownCount', 'expiredCount', 'deletedCount',
] as const;

function object(value: unknown): Record<string, unknown> | null {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null;
  const proto: unknown = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null ? value as Record<string, unknown> : null;
}

function exact(value: Record<string, unknown>, fields: readonly string[]): boolean {
  return Reflect.ownKeys(value).length === fields.length && fields.every(key => Object.hasOwn(value, key));
}

function matches(value: unknown, pattern: RegExp): value is string {
  return typeof value === 'string' && pattern.test(value);
}

function audience(value: unknown): value is RetentionAudience {
  return value === 'SELF_TEST' || value === 'REGISTERED';
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 500;
}

function timestamp(value: unknown): value is string {
  if (!matches(value, instant)) return false;
  const date = new Date(value);
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 19) === value.slice(0, 19);
}

function alertText(value: unknown, max: number): value is string {
  return typeof value === 'string' && value.trim() === value && value.length > 0
    && Array.from(value).length <= max && !/[\p{Cc}\p{Cs}\u2028\u2029]/u.test(value);
}

function previewFields(row: Record<string, unknown>): RetentionPreviewRequest | null {
  return audience(row.audience) && alertText(row.title, 40) && alertText(row.body, 120)
    ? { audience: row.audience, title: row.title, body: row.body } : null;
}

function window(row: Record<string, unknown>): Pick<RetentionBatchReceipt, 'opensAt' | 'expiresAt'> | null {
  return timestamp(row.opensAt) && timestamp(row.expiresAt) && Date.parse(row.opensAt) < Date.parse(row.expiresAt)
    ? { opensAt: row.opensAt, expiresAt: row.expiresAt } : null;
}

export function parseRetentionPushData(value: unknown): RetentionPushData | null {
  const row = object(value);
  return row && exact(row, ['family', 'locator']) && row.family === 'retention.v1' && matches(row.locator, locator)
    ? { family: row.family, locator: row.locator } : null;
}

export function parseRetentionResolveRequest(value: unknown): RetentionResolveRequest | null {
  const row = object(value);
  return row && exact(row, ['locator']) && matches(row.locator, locator) ? { locator: row.locator } : null;
}

export function parseRetentionDestination(value: unknown): RetentionDestination | null {
  const row = object(value);
  if (!row) return null;
  if (row.destination === 'CARD_DETAIL') {
    return exact(row, ['destination', 'cardId']) && matches(row.cardId, uuid)
      ? { destination: row.destination, cardId: row.cardId } : null;
  }
  return exact(row, ['destination']) && (row.destination === 'LIBRARY' || row.destination === 'APP_HOME')
    ? { destination: row.destination } : null;
}

export function parseRetentionPreviewRequest(value: unknown): RetentionPreviewRequest | null {
  const row = object(value);
  return row && exact(row, ['audience', 'title', 'body']) ? previewFields(row) : null;
}

export function parseRetentionConfirmRequest(value: unknown): RetentionConfirmRequest | null {
  const row = object(value);
  return row && exact(row, ['previewId']) && matches(row.previewId, uuid) ? { previewId: row.previewId } : null;
}

export function parseRetentionPreview(value: unknown): RetentionPreview | null {
  const row = object(value);
  if (!row || !exact(row, ['previewId', 'audience', 'title', 'body', 'recipientCount', 'opensAt', 'expiresAt', 'previewExpiresAt'])
      || !matches(row.previewId, uuid) || !timestamp(row.previewExpiresAt) || !count(row.recipientCount) || !row.recipientCount) return null;
  const preview = previewFields(row);
  const open = window(row);
  return preview && open && (preview.audience !== 'SELF_TEST' || row.recipientCount === 1)
    ? { ...preview, ...open, previewId: row.previewId, recipientCount: row.recipientCount, previewExpiresAt: row.previewExpiresAt } : null;
}

export function parseRetentionBatchReceipt(value: unknown): RetentionBatchReceipt | null {
  const row = object(value);
  if (!row || !exact(row, ['batchId', 'opensAt', 'expiresAt']) || !matches(row.batchId, uuid)) return null;
  const open = window(row);
  return open ? { batchId: row.batchId, ...open } : null;
}

function batch(value: unknown): RetentionBatch | null {
  const row = object(value);
  if (!row || !exact(row, ['batchId', 'opensAt', 'expiresAt', 'audience', 'createdAt', 'closedAt', 'recipientCount', ...batchCountKeys])
      || !matches(row.batchId, uuid) || !window(row) || !audience(row.audience) || !timestamp(row.createdAt)
      || (row.closedAt !== null && !timestamp(row.closedAt)) || !count(row.recipientCount) || row.recipientCount === 0
      || (row.audience === 'SELF_TEST' && row.recipientCount !== 1)) return null;
  const counts = batchCountKeys.map(key => row[key]);
  if (!counts.every(count) || counts.reduce((total, part) => total + part, 0) !== row.recipientCount) return null;
  if (row.closedAt !== null && (counts[0] !== 0 || counts[1] !== 0)) return null;
  return row as RetentionBatch;
}

export function parseRetentionBatchList(value: unknown): { batches: RetentionBatch[] } | null {
  const row = object(value);
  if (!row || !exact(row, ['batches']) || !Array.isArray(row.batches) || row.batches.length > 20) return null;
  const batches = Array.from(row.batches, batch);
  return batches.every(item => item !== null) ? { batches } : null;
}
