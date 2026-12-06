import { describe, expect, it, vi } from 'vitest';

import {
  askPetAi,
  petChargeLine,
  petRefundText,
  preparePetQuestion,
  readPetAiQuota,
  type PetAiPort,
  type PetAiWire,
} from './pet-ai';

const ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const bytes = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
const reply = (status: number, value: unknown): PetAiWire => ({ kind: 'response', status, bytes: bytes(value) });
const port = (wire: PetAiWire, epoch = { now: 7 }): PetAiPort & { request: ReturnType<typeof vi.fn> } => ({
  owner: 7,
  request: vi.fn(async () => wire),
  newRequestId: async () => ID,
  currentEpoch: () => epoch.now,
  openPrivacyPolicy: async () => 'opened',
});
const signal = () => new AbortController().signal;
const QUOTA = { schemaVersion: 'pet-quota.v1', kstDate: '2026-11-21', price: 10, dailyLimit: 10, used: 3, inFlight: false, balance: 128, resetsAt: '2026-11-21T15:00:00Z' };
const base = { schemaVersion: 'pet-interpretation.v1', policyVersion: 'pet-intent-v1', requestId: ID, kstDate: '2026-11-21', dailyLimit: 10 };
const understood = {
  ...base, outcome: 'UNDERSTOOD', intent: 'SEARCH_LIBRARY',
  slots: { time: null, category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 }, period: null, visit: null },
  charge: { status: 'CHARGED', amount: 10 }, balance: 118, used: 4,
};
const refunded = (outcome: 'NOT_UNDERSTOOD' | 'FAILED', reason: string, refundBlocked: 'BALANCE_LIMIT' | null = null) => ({
  ...base, outcome, intent: null, slots: null, charge: { status: 'REFUNDED', amount: 0, reason, refundBlocked }, balance: 128, used: 4,
});

describe('paid pet step client (squirrel-pet-ai-questions R5/R11)', () => {
  it('reads the quota with the exact GET and maps failures to closed states', async () => {
    const ok = port(reply(200, QUOTA));
    expect(await readPetAiQuota(ok, signal())).toMatchObject({ kind: 'quota', quota: { balance: 128, used: 3 } });
    expect(ok.request).toHaveBeenCalledWith({ method: 'GET', path: '/api/v1/pet/quota' }, expect.anything());
    expect(await readPetAiQuota(port(reply(503, { code: 'PET_UNAVAILABLE', retryable: true })), signal())).toEqual({ kind: 'unavailable' });
    expect(await readPetAiQuota(port(reply(200, { ...QUOTA, extra: 1 })), signal())).toEqual({ kind: 'unavailable' });
    expect(await readPetAiQuota(port({ kind: 'transport', outcomeUnknown: false }), signal())).toEqual({ kind: 'offline' });
    expect(await readPetAiQuota(port({ kind: 'auth-required' }), signal())).toEqual({ kind: 'signed-out' });
    expect(await readPetAiQuota(port(reply(200, QUOTA), { now: 8 }), signal())).toEqual({ kind: 'signed-out' });
  });

  it('builds the exact body once and posts it unchanged', async () => {
    const answer = port(reply(200, understood));
    const pending = await preparePetQuestion(answer, '  성수 카페\n');
    expect(pending).toEqual({ question: '  성수 카페\n', requestId: ID, body: `{"requestId":"${ID}","text":"성수 카페"}` });
    await askPetAi(answer, pending!, signal());
    expect(answer.request).toHaveBeenCalledWith({ method: 'POST', path: '/api/v1/pet/interpretations', body: pending!.body }, expect.anything());
    expect(await preparePetQuestion(answer, '\u0007')).toBeNull();
  });

  it('passes an understood answer through Shared sanitizeSlots and keeps refunds as refunds', async () => {
    const pending = { question: '성수 카페', requestId: ID, body: '{}' };
    expect(await askPetAi(port(reply(200, understood)), pending, signal())).toMatchObject({
      kind: 'answer', answer: { kind: 'understood', intent: 'SEARCH_LIBRARY', slots: { category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 } } },
    });
    const notUnderstood = await askPetAi(port(reply(200, refunded('NOT_UNDERSTOOD', 'NOT_UNDERSTOOD'))), pending, signal());
    expect(notUnderstood).toMatchObject({ kind: 'answer', answer: { kind: 'refunded', outcome: 'NOT_UNDERSTOOD' } });
    // A reply for another request id is not this question's answer.
    expect(await askPetAi(port(reply(200, { ...understood, requestId: '1f8fad5b-d9cb-469f-a165-70867728950e' })), pending, signal())).toEqual({ kind: 'unknown' });
    expect(await askPetAi(port(reply(200, { ...understood, intent: 'HELP' })), pending, signal())).toEqual({ kind: 'unknown' });
  });

  it.each([
    [402, { code: 'INSUFFICIENT_ACORNS', retryable: false, balance: 3, price: 10 }, { kind: 'insufficient', balance: 3 }],
    [429, { code: 'PET_DAILY_LIMIT', retryable: false, resetsAt: '2026-11-21T15:00:00Z' }, { kind: 'daily-limit' }],
    [503, { code: 'PET_UNAVAILABLE', retryable: true }, { kind: 'unavailable' }],
    [409, { code: 'QUESTION_IN_PROGRESS', retryable: true }, { kind: 'in-progress' }],
    [409, { code: 'ACTIVITY_SYNC_PENDING', retryable: true }, { kind: 'retry-later' }],
    [409, { code: 'IDEMPOTENCY_KEY_REUSED', retryable: false }, { kind: 'rejected' }],
    [409, { code: 'BALANCE_LIMIT', retryable: false }, { kind: 'rejected' }],
    [400, { code: 'INVALID_REQUEST', retryable: false }, { kind: 'rejected' }],
    [413, { code: 'REQUEST_TOO_LARGE', retryable: false }, { kind: 'rejected' }],
    [502, { message: 'bad gateway' }, { kind: 'unknown' }],
  ])('maps HTTP %s %j', async (status, body, expected) => {
    expect(await askPetAi(port(reply(status, body)), { question: 'q', requestId: ID, body: '{}' }, signal())).toEqual(expected);
  });

  it('keeps the question for "다시 확인" when the outcome is unknown and drops a stale owner', async () => {
    const pending = { question: 'q', requestId: ID, body: '{}' };
    expect(await askPetAi(port({ kind: 'transport', outcomeUnknown: true }), pending, signal())).toEqual({ kind: 'unknown' });
    expect(await askPetAi(port(reply(200, understood), { now: 9 }), pending, signal())).toEqual({ kind: 'stale' });
    expect(await askPetAi(port({ kind: 'auth-required' }), pending, signal())).toEqual({ kind: 'signed-out' });
  });

  it('words the charge for the judgement trace and the refund answer (R6)', () => {
    expect(petChargeLine(understood as never)).toBe('도토리 10개 사용');
    expect(petChargeLine(refunded('FAILED', 'MODEL_TIMEOUT') as never)).toBe('도토리를 돌려드렸어요');
    expect(petChargeLine(refunded('FAILED', 'MODEL_FAILED', 'BALANCE_LIMIT') as never)).toBe('도토리가 가득 차서 돌려드리지 못했어요');
    expect(petRefundText({ kind: 'refunded', outcome: 'NOT_UNDERSTOOD', interpretation: refunded('NOT_UNDERSTOOD', 'NOT_UNDERSTOOD') as never }))
      .toBe('무슨 말인지 잘 모르겠어요. 도토리 10개는 돌려드렸어요.');
  });
});
