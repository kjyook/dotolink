import { afterEach, expect, it, vi } from 'vitest';
import { enrichmentIntentContract } from '@pinpop/shared';
import { NativeEnrichmentIntentClient, enrichmentIntentLabel } from './enrichment-intent-client';
import type { NativeNaverImportResponse } from './naver-bookmark-import-request';

const date = '2026-11-09T00:00:00Z';
const id = (n: number) => `30000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const waiting = (cardId: string) => enrichmentIntentContract.parseEnrichmentIntentStatus({ cardId,
  generation: '1', state: 'WAITING', jobState: null, textStatus: null, imageStatus: null,
  reason: null, expiresAt: '2026-11-10T00:00:00Z', nextCheckAt: null, retryAfter: null, canRetry: false, evaluatedAt: date,
});

function fixture() {
  let owner = 1;
  const query = vi.fn(async (ids: readonly string[], _signal: AbortSignal) => ({ kind: 'success' as const, value: ids.map(waiting) }));
  const retry = vi.fn<(_id: string, _generation: string, _key: string, _signal: AbortSignal) =>
    Promise<NativeNaverImportResponse<enrichmentIntentContract.EnrichmentIntentStatus>>>()
    .mockResolvedValue({ kind: 'unobserved' });
  const createKey = vi.fn(async () => id(7000));
  const invalidate = vi.fn();
  const client = new NativeEnrichmentIntentClient({ owner: () => owner, now: Date.now, query, retry,
    createKey, invalidate });
  client.setForeground(true);
  return { client, query, retry, createKey, invalidate, changeOwner: () => { owner++; client.syncOwner(); } };
}

afterEach(() => { vi.useRealTimers(); });

it('accepts a newer retry generation even when an overlapping old-generation read has a later timestamp', async () => {
  vi.useFakeTimers(); vi.setSystemTime(new Date(date));
  const { client, query, retry, invalidate } = fixture();
  const cardId = id(1);
  const failed = { ...waiting(cardId), state: 'FAILED' as const, reason: 'JOB_FAILED' as const, canRetry: true };
  query.mockResolvedValue({ kind: 'success', value: [failed] });
  client.setVisible({}, [cardId]);
  await vi.advanceTimersByTimeAsync(0);
  let finish!: (value: NativeNaverImportResponse<enrichmentIntentContract.EnrichmentIntentStatus>) => void;
  retry.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
  const pending = client.retry(cardId);
  await vi.advanceTimersByTimeAsync(0);
  const laterOld = { ...failed, evaluatedAt: '2026-11-09T00:00:02Z' };
  query.mockResolvedValue({ kind: 'success', value: [laterOld] });
  await client.read();
  const admitted = { ...waiting(cardId), generation: '2', state: 'ADMITTED' as const,
    jobState: 'PENDING' as const, evaluatedAt: '2026-11-09T00:00:01Z' };
  finish({ kind: 'success', value: admitted });
  expect(await pending).toBe(true);
  expect(client.getSnapshot()[cardId]).toEqual(admitted);
  expect(invalidate).toHaveBeenCalledExactlyOnceWith([cardId]);
  // An old generation cannot overwrite the accepted retry, even at a later time.
  await client.read();
  expect(client.getSnapshot()[cardId]).toEqual(admitted);
  query.mockResolvedValue({ kind: 'success', value: [{ ...admitted, state: 'WAITING', jobState: null, evaluatedAt: date }] });
  await client.read();
  expect(client.getSnapshot()[cardId]).toEqual(admitted);
});

it('invalidates a previously empty detail before publishing the cache-hit completion', async () => {
  vi.useFakeTimers(); vi.setSystemTime(new Date(date));
  const { client, query, invalidate, retry } = fixture();
  const cardId = id(1);
  const cached = { ...waiting(cardId), state: 'SATISFIED' as const };
  query.mockResolvedValue({ kind: 'success', value: [cached] });
  let invalidationsAtCompletion = 0;
  const stop = client.subscribe(() => {
    if (client.getSnapshot()[cardId]?.state === 'SATISFIED') {
      invalidationsAtCompletion = invalidate.mock.calls.length;
    }
  });
  client.setVisible({}, [cardId]);
  await vi.advanceTimersByTimeAsync(0);
  expect(invalidationsAtCompletion).toBe(1);
  expect(invalidate).toHaveBeenCalledExactlyOnceWith([cardId]);
  expect(retry).not.toHaveBeenCalled();
  stop();
});

it('caps visible reads at 50 and the foreground schedule at ten without resetting on rerender', async () => {
  vi.useFakeTimers(); vi.setSystemTime(new Date(date));
  const { client, query } = fixture();
  const scope = {};
  const ids = Array.from({ length: 60 }, (_, n) => id(n + 1));
  client.setVisible(scope, ids);
  await vi.advanceTimersByTimeAsync(5000);
  client.setVisible(scope, ids.slice(1));
  await vi.advanceTimersByTimeAsync(600_000);
  expect(query).toHaveBeenCalledTimes(10);
  expect(query.mock.calls.every(([cards]) => cards.length <= 50)).toBe(true);
  expect(enrichmentIntentLabel(client.getSnapshot()[id(2)])).toBe('정보 보강 대기 중');
});

it('clears previous owner status and suppresses background reads and UNKNOWN retries', async () => {
  vi.useFakeTimers(); vi.setSystemTime(new Date(date));
  const { client, query, retry, changeOwner } = fixture();
  query.mockResolvedValueOnce({ kind: 'success', value: [{
    ...waiting(id(1)), state: 'FAILED', reason: 'JOB_UNKNOWN', jobState: 'UNKNOWN',
  }] });
  client.setVisible({}, [id(1)]);
  await vi.advanceTimersByTimeAsync(0);
  expect(enrichmentIntentLabel(client.getSnapshot()[id(1)])).toBe('정보 보강 결과를 확인하지 못했어요.');
  expect(await client.retry(id(1))).toBe(false);
  expect(retry).not.toHaveBeenCalled();
  client.setForeground(false);
  await vi.advanceTimersByTimeAsync(300_000);
  expect(query).toHaveBeenCalledOnce();
  changeOwner();
  expect(client.getSnapshot()).toEqual({});
});

it('restores visible intent status on re-entry, and replays a lost retry with the same key', async () => {
  vi.useFakeTimers(); vi.setSystemTime(new Date(date));
  const { client, query, retry, createKey, invalidate } = fixture();
  const scope = {};
  const cardId = id(1);
  const failed = { ...waiting(cardId), state: 'FAILED' as const, reason: 'JOB_FAILED' as const, canRetry: true };
  const ready = { ...waiting(cardId), generation: '2', state: 'SATISFIED' as const, textStatus: 'READY' as const };
  query.mockResolvedValue({ kind: 'success', value: [failed] });
  client.setVisible(scope, [cardId]);
  await vi.advanceTimersByTimeAsync(0);
  expect(await client.retry(cardId)).toBe(false);
  client.setVisible(scope, []);
  expect(client.getSnapshot()).toEqual({});
  client.setVisible({}, [cardId]);
  await vi.advanceTimersByTimeAsync(0);
  expect(client.getSnapshot()[cardId]).toEqual(failed);
  retry.mockResolvedValueOnce({ kind: 'success', value: ready });
  expect(await client.retry(cardId)).toBe(true);
  expect(createKey).toHaveBeenCalledOnce();
  expect(retry.mock.calls.map(([id, generation, key]) => [id, generation, key])).toEqual([
    [cardId, '1', id(7000)], [cardId, '1', id(7000)],
  ]);
  expect(client.getSnapshot()[cardId]).toEqual(ready);
  expect(invalidate).toHaveBeenCalledExactlyOnceWith([cardId]);
});

it.each(['READY', 'PARTIAL'] as const)('distinguishes queued photo repair with %s text from actual execution', (textStatus) => {
  const pending = { ...waiting(id(1)), state: 'ADMITTED' as const, jobState: 'PENDING' as const,
    textStatus, imageStatus: 'PENDING' as const };
  expect(enrichmentIntentLabel(pending)).toBe('정보 보강 대기 중');
  expect(enrichmentIntentLabel({ ...pending, jobState: 'RUNNING' })).toBe('장소 정보는 준비됐고 사진을 가져오는 중');
});

it('keeps durable waiting after five minutes and resumes read-only observation on foreground re-entry',async()=>{
  vi.useFakeTimers();vi.setSystemTime(new Date(date));
  const {client,query,retry,invalidate}=fixture();const cardId=id(1);
  const deferred=enrichmentIntentContract.parseDeferredEnrichmentIntentStatus({...waiting(cardId),expiresAt:null,
    reason:'BACKLOG_FULL',waitState:'DEFERRED_CAPACITY',firstAcceptedAt:'2026-11-08T00:00:00Z',
    jobAdmittedAt:null,executionStartedAt:null,executionDeadline:null,terminalAt:null});
  query.mockResolvedValue({kind:'success',value:[deferred]});client.setVisible({},[cardId]);
  await vi.advanceTimersByTimeAsync(600_000);expect(query).toHaveBeenCalledTimes(10);
  expect(enrichmentIntentLabel(client.getSnapshot()[cardId])).toContain('자동으로 처리');
  client.setForeground(false);await vi.advanceTimersByTimeAsync(60_000);
  const partial={...waiting(cardId),state:'ADMITTED' as const,jobState:'RUNNING' as const,textStatus:'READY' as const,
    imageStatus:'PROCESSING' as const,evaluatedAt:new Date(Date.now()).toISOString()};
  query.mockResolvedValue({kind:'success',value:[partial]});client.setForeground(true);await vi.advanceTimersByTimeAsync(0);
  expect(query).toHaveBeenCalledTimes(11);expect(enrichmentIntentLabel(client.getSnapshot()[cardId])).toBe('장소 정보는 준비됐고 사진을 가져오는 중');
  expect(invalidate).toHaveBeenCalledExactlyOnceWith([cardId]);expect(retry).not.toHaveBeenCalled();
});
