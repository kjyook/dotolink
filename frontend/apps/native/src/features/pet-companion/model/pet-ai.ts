import {
  PET_INTERPRETATIONS_PATH,
  PET_LIMITS,
  PET_QUOTA_PATH,
  petInterpretationRequestBody,
  readPetError,
  readPetInterpretation,
  readPetQuota,
  sanitizeSlots,
  type PetInterpretation,
  type PetQuota,
  type PetUnderstoodIntent,
} from '@pinpop/shared/pet-companion';

import type { PetSlots } from '../intent/pet-intent-contract';

/** The two calls App lets the pet make through auth's `NativePetRequester` (`squirrel-pet-ai-questions` R10). */
export type PetAiRequest =
  | Readonly<{ method: 'GET'; path: typeof PET_QUOTA_PATH }>
  | Readonly<{ method: 'POST'; path: typeof PET_INTERPRETATIONS_PATH; body: string }>;

export type PetAiWire =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array; retryNotBefore?: number }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'auth-required' }>;

/**
 * Paid step port. App builds one per owner epoch and passes null when the My Home client flag is off or nobody is
 * signed in, which hides every paid surface (R1).
 */
export type PetAiPort = Readonly<{
  owner: number;
  request: (request: PetAiRequest, signal: AbortSignal) => Promise<PetAiWire>;
  /** Lowercase UUIDv4. */
  newRequestId: () => Promise<string>;
  /** Owner epoch now; a change discards late responses. */
  currentEpoch: () => number;
  /** `pet-ai-gemini-notice` R4/R5: opens the current privacy policy; never sends a pet request. */
  openPrivacyPolicy: () => Promise<'opened' | 'unavailable'>;
}>;

export const PET_PRICE = PET_LIMITS.price;
export const PET_DAILY_LIMIT = PET_LIMITS.dailyLimit;

export type PetQuotaResult =
  | Readonly<{ kind: 'quota'; quota: PetQuota }>
  /** 503 or an off-contract reply: hide the paid step for this owner epoch. */
  | Readonly<{ kind: 'unavailable' }>
  | Readonly<{ kind: 'offline' }>
  | Readonly<{ kind: 'signed-out' }>;

export type PetAiAnswer =
  | Readonly<{ kind: 'understood'; intent: PetUnderstoodIntent; slots: PetSlots; interpretation: PetInterpretation }>
  | Readonly<{ kind: 'refunded'; outcome: 'NOT_UNDERSTOOD' | 'FAILED'; interpretation: PetInterpretation }>;

export type PetAskResult =
  | Readonly<{ kind: 'answer'; answer: PetAiAnswer }>
  | Readonly<{ kind: 'insufficient'; balance: number }>
  | Readonly<{ kind: 'daily-limit' }>
  | Readonly<{ kind: 'unavailable' }>
  /** 409 QUESTION_IN_PROGRESS: an earlier question (maybe this one) is still being answered; "다시 확인" later. */
  | Readonly<{ kind: 'in-progress' }>
  /** 409 ACTIVITY_SYNC_PENDING: nothing was charged; ask again a little later. */
  | Readonly<{ kind: 'retry-later' }>
  /** Nothing was charged and asking the same way again will not help. */
  | Readonly<{ kind: 'rejected' }>
  /** Sent, result not known: keep the requestId and body and offer "다시 확인" (R5). */
  | Readonly<{ kind: 'unknown' }>
  | Readonly<{ kind: 'signed-out' }>
  /** The owner changed while waiting; drop the answer. */
  | Readonly<{ kind: 'stale' }>;

/** One paid question kept in memory until it reaches a terminal answer; a retry reuses the same id and bytes. */
export type PetPendingQuestion = Readonly<{ question: string; requestId: string; body: string }>;

const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: false });
const json = (bytes: Uint8Array): unknown => JSON.parse(decoder.decode(bytes));

export async function readPetAiQuota(port: PetAiPort, signal: AbortSignal): Promise<PetQuotaResult> {
  const wire = await port.request({ method: 'GET', path: PET_QUOTA_PATH }, signal);
  if (port.currentEpoch() !== port.owner || wire.kind === 'auth-required') return { kind: 'signed-out' };
  if (wire.kind === 'transport') return { kind: 'offline' };
  try {
    if (wire.status === 200) return { kind: 'quota', quota: readPetQuota(json(wire.bytes)) };
  } catch {
    return { kind: 'unavailable' };
  }
  return { kind: 'unavailable' };
}

/** Builds the paid question once; null when the question cannot be sent. */
export async function preparePetQuestion(port: PetAiPort, question: string): Promise<PetPendingQuestion | null> {
  try {
    const requestId = await port.newRequestId();
    return { question, requestId, body: petInterpretationRequestBody(requestId, question) };
  } catch {
    return null;
  }
}

export async function askPetAi(port: PetAiPort, pending: PetPendingQuestion, signal: AbortSignal): Promise<PetAskResult> {
  const wire = await port.request({ method: 'POST', path: PET_INTERPRETATIONS_PATH, body: pending.body }, signal);
  if (port.currentEpoch() !== port.owner) return { kind: 'stale' };
  if (wire.kind === 'auth-required') return { kind: 'signed-out' };
  if (wire.kind === 'transport') return wire.outcomeUnknown ? { kind: 'unknown' } : { kind: 'rejected' };
  if (wire.status === 200) {
    try {
      const interpretation = readPetInterpretation(json(wire.bytes));
      if (interpretation.requestId !== pending.requestId) return { kind: 'unknown' };
      if (interpretation.outcome === 'UNDERSTOOD') {
        // R11: the answer goes through Shared `sanitizeSlots` before the free handlers see it.
        const slots = sanitizeSlots(interpretation.intent, interpretation.slots);
        return { kind: 'answer', answer: { kind: 'understood', intent: interpretation.intent, slots, interpretation } };
      }
      return { kind: 'answer', answer: { kind: 'refunded', outcome: interpretation.outcome, interpretation } };
    } catch {
      return { kind: 'unknown' };
    }
  }
  let error;
  try {
    error = readPetError(wire.status, json(wire.bytes));
  } catch {
    // A 5xx without the closed problem body may have charged and settled; ask with the same id again.
    return wire.status >= 500 ? { kind: 'unknown' } : { kind: 'rejected' };
  }
  if (error.kind === 'auth') return { kind: 'signed-out' };
  switch (error.code) {
    case 'INSUFFICIENT_ACORNS': return { kind: 'insufficient', balance: error.balance };
    case 'PET_DAILY_LIMIT': return { kind: 'daily-limit' };
    // A 503 after the request left may still have a reservation behind it (a settlement storage failure); the
    // server refunds it as EXPIRED and replays that answer for the same id, so offer "다시 확인" too.
    case 'PET_UNAVAILABLE': return { kind: 'unavailable' };
    case 'QUESTION_IN_PROGRESS': return { kind: 'in-progress' };
    case 'ACTIVITY_SYNC_PENDING': return { kind: 'retry-later' };
    default: return { kind: 'rejected' };
  }
}

/** R6 charge wording for the judgement trace. */
export function petChargeLine(interpretation: PetInterpretation): string {
  if (interpretation.charge.status === 'CHARGED') return `도토리 ${PET_PRICE}개 사용`;
  return interpretation.charge.refundBlocked === null ? '도토리를 돌려드렸어요' : '도토리가 가득 차서 돌려드리지 못했어요';
}

export function petRefundText(answer: Extract<PetAiAnswer, { kind: 'refunded' }>): string {
  const back = answer.interpretation.charge.status === 'REFUNDED' && answer.interpretation.charge.refundBlocked !== null
    ? '도토리 보관함이 가득 차서 돌려드리지 못했어요.'
    : `도토리 ${PET_PRICE}개는 돌려드렸어요.`;
  return answer.outcome === 'NOT_UNDERSTOOD'
    ? `무슨 말인지 잘 모르겠어요. ${back}`
    : `지금은 찾지 못했어요. ${back}`;
}

/** Remaining questions today, 0..10. */
export function petRemainingToday(quota: Pick<PetQuota, 'used'>): number {
  return Math.max(0, PET_DAILY_LIMIT - quota.used);
}
