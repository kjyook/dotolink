import { withNativeSharedStateTransactions } from './native-shared-state-mutation-coordinator';

/** One nonsecret record per app: no IDs, credentials, URLs or user/session data. */
export const SHARE_GRANT_DIAGNOSTIC_KEY = 'pinpop.native.share-grant-diagnostic.v1';
export const SHARE_GRANT_AUTOMATIC_RESET_INTERVAL_MS = 24 * 60 * 60 * 1000;

export const SHARE_GRANT_DIAGNOSTIC_CODES = [
  'GRANT_GENERATION_CONFLICT',
  'IDEMPOTENCY_CONFLICT',
  'GRANT_REISSUE_REQUIRED',
  'RATE_LIMITED',
  'FEATURE_UNAVAILABLE',
  'NOT_FOUND',
  'REQUEST_INVALID',
  'OTHER_PROBLEM',
  'TRANSPORT',
  'INVALID_RESPONSE',
  'COMMIT_REJECTED',
  'FOREIGN_JOURNAL',
] as const;
export type ShareGrantDiagnosticCode = (typeof SHARE_GRANT_DIAGNOSTIC_CODES)[number];

export const SHARE_GRANT_DIAGNOSTIC_PHASES = ['INITIAL', 'REPLAY', 'REISSUE', 'REBIND', 'KNOWN_RETRY', 'POST_RESET'] as const;
export type ShareGrantDiagnosticPhase = (typeof SHARE_GRANT_DIAGNOSTIC_PHASES)[number];

export interface ShareGrantFailure {
  readonly code: ShareGrantDiagnosticCode;
  readonly httpStatus: number | null;
  readonly phase: ShareGrantDiagnosticPhase;
  readonly expected: 'ZERO' | 'POSITIVE';
  readonly at: string;
}

export interface ShareGrantDiagnostic {
  readonly schemaVersion: 'native-share-grant-diagnostic.v1';
  readonly lastFailure: ShareGrantFailure | null;
  readonly consecutiveConflicts: number;
  readonly lastAutomaticResetAt: string | null;
  readonly automaticResetCount: number;
}

const CODE_ABBREVIATIONS: Readonly<Record<ShareGrantDiagnosticCode, string>> = {
  GRANT_GENERATION_CONFLICT: 'GGC',
  IDEMPOTENCY_CONFLICT: 'IDC',
  GRANT_REISSUE_REQUIRED: 'GRR',
  RATE_LIMITED: 'RTL',
  FEATURE_UNAVAILABLE: 'FUN',
  NOT_FOUND: 'NFD',
  REQUEST_INVALID: 'RQI',
  OTHER_PROBLEM: 'OTP',
  TRANSPORT: 'TRN',
  INVALID_RESPONSE: 'IVR',
  COMMIT_REJECTED: 'CMR',
  FOREIGN_JOURNAL: 'FJN',
};
const PHASE_ABBREVIATIONS: Readonly<Record<ShareGrantDiagnosticPhase, string>> = {
  INITIAL: 'INI',
  REPLAY: 'RPL',
  REISSUE: 'RIS',
  REBIND: 'RBD',
  KNOWN_RETRY: 'KRT',
  POST_RESET: 'PRS',
};

const MINUTE = /^\d{4}-(0[1-9]|1[0-2])-([0-2]\d|3[01])T([01]\d|2[0-3]):[0-5]\dZ$/;
const MAX_COUNT = 99;

export const EMPTY_SHARE_GRANT_DIAGNOSTIC: ShareGrantDiagnostic = {
  schemaVersion: 'native-share-grant-diagnostic.v1',
  lastFailure: null,
  consecutiveConflicts: 0,
  lastAutomaticResetAt: null,
  automaticResetCount: 0,
};

export function diagnosticMinute(now: number): string {
  return `${new Date(now).toISOString().slice(0, 16)}Z`;
}

function objectWithKeys(value: unknown, keys: readonly string[]): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value) &&
    Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}
function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= MAX_COUNT;
}
function minute(value: unknown): value is string {
  return typeof value === 'string' && MINUTE.test(value) && Number.isFinite(Date.parse(value));
}

/** Malformed content is treated as absent; storage I/O failures propagate to the caller. */
export function parseShareGrantDiagnostic(text: string | null): ShareGrantDiagnostic | null {
  if (text === null || text.length > 1024) return null;
  let value: unknown;
  try { value = JSON.parse(text); } catch { return null; }
  if (JSON.stringify(value) !== text || !objectWithKeys(value,
    ['schemaVersion', 'lastFailure', 'consecutiveConflicts', 'lastAutomaticResetAt', 'automaticResetCount']) ||
    value.schemaVersion !== 'native-share-grant-diagnostic.v1' || !count(value.consecutiveConflicts) ||
    !count(value.automaticResetCount) || (value.lastAutomaticResetAt !== null && !minute(value.lastAutomaticResetAt))) return null;
  const failure = value.lastFailure;
  if (failure !== null && (!objectWithKeys(failure, ['code', 'httpStatus', 'phase', 'expected', 'at']) ||
    !(SHARE_GRANT_DIAGNOSTIC_CODES as readonly unknown[]).includes(failure.code) ||
    !(SHARE_GRANT_DIAGNOSTIC_PHASES as readonly unknown[]).includes(failure.phase) ||
    (failure.expected !== 'ZERO' && failure.expected !== 'POSITIVE') || !minute(failure.at) ||
    (failure.httpStatus !== null && !(typeof failure.httpStatus === 'number' &&
      Number.isSafeInteger(failure.httpStatus) && failure.httpStatus >= 100 && failure.httpStatus <= 599)))) return null;
  return value as unknown as ShareGrantDiagnostic;
}

function serialize(value: ShareGrantDiagnostic): string {
  const text = JSON.stringify({
    schemaVersion: value.schemaVersion,
    lastFailure: value.lastFailure === null ? null : {
      code: value.lastFailure.code,
      httpStatus: value.lastFailure.httpStatus,
      phase: value.lastFailure.phase,
      expected: value.lastFailure.expected,
      at: value.lastFailure.at,
    },
    consecutiveConflicts: value.consecutiveConflicts,
    lastAutomaticResetAt: value.lastAutomaticResetAt,
    automaticResetCount: value.automaticResetCount,
  });
  if (parseShareGrantDiagnostic(text) === null) throw new Error('Invalid share grant diagnostic');
  return text;
}

export function withShareGrantFailure(
  current: ShareGrantDiagnostic,
  failure: ShareGrantFailure,
  conflict: boolean,
): ShareGrantDiagnostic {
  return {
    ...current,
    lastFailure: failure,
    // Any other outcome ends the streak.
    consecutiveConflicts: conflict ? Math.min(MAX_COUNT, current.consecutiveConflicts + 1) : 0,
  };
}

/** A successful preparation ends the conflict streak while keeping the reset bound. */
export function withShareGrantSuccess(current: ShareGrantDiagnostic): ShareGrantDiagnostic {
  return current.consecutiveConflicts === 0 ? current : { ...current, consecutiveConflicts: 0 };
}

export function withAutomaticReset(current: ShareGrantDiagnostic, now: number): ShareGrantDiagnostic {
  return {
    ...current,
    lastAutomaticResetAt: diagnosticMinute(now),
    automaticResetCount: Math.min(MAX_COUNT, current.automaticResetCount + 1),
  };
}

/** True when an automatic reset happened within the last 24 hours. */
export function automaticResetRecentlyUsed(current: ShareGrantDiagnostic, now: number): boolean {
  if (current.lastAutomaticResetAt === null) return false;
  return now - Date.parse(current.lastAutomaticResetAt) < SHARE_GRANT_AUTOMATIC_RESET_INTERVAL_MS;
}

export function shareGrantDiagnosticCode(failure: ShareGrantFailure | null): string | null {
  if (failure === null) return null;
  const status = failure.httpStatus === null ? '000' : String(failure.httpStatus);
  return `${status}-${CODE_ABBREVIATIONS[failure.code]}-${PHASE_ABBREVIATIONS[failure.phase]}`;
}

export async function loadShareGrantDiagnosticStore(signal: AbortSignal) {
  const { default: storage } = await import('@react-native-async-storage/async-storage');
  return withNativeSharedStateTransactions({
    async read(): Promise<ShareGrantDiagnostic> {
      return parseShareGrantDiagnostic(await storage.getItem(SHARE_GRANT_DIAGNOSTIC_KEY)) ?? EMPTY_SHARE_GRANT_DIAGNOSTIC;
    },
    async write(value: ShareGrantDiagnostic): Promise<void> {
      await storage.setItem(SHARE_GRANT_DIAGNOSTIC_KEY, serialize(value));
    },
  }, signal);
}

/** Called inside the admitted logout transaction together with the binding hint removal. */
export async function removeShareGrantDiagnostic(): Promise<void> {
  const { default: storage } = await import('@react-native-async-storage/async-storage');
  await storage.removeItem(SHARE_GRANT_DIAGNOSTIC_KEY);
}
