import {readFileSync} from 'node:fs';
import {hybridFixtureWire, savedCompletion, partialCompletion, hybridFixtureJob, unavailableCompletion} from './hybrid-job.test-fixtures';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  AnyExtractionJobSelection,
  ExtractionJob,
  ExtractionJobList,
  ExtractionNotificationList,
  ExtractionNotificationSummary,
} from '@pinpop/shared/extraction-job';

const hooks = vi.hoisted(() => {
  interface Slot<T> {
    value: T;
    deps?: readonly unknown[];
    cleanup?: () => void;
  }
  const states: Array<Slot<unknown>> = [];
  const refs: Array<{ current: unknown }> = [];
  const callbacks: Array<Slot<unknown>> = [];
  const effects: Array<Slot<unknown>> = [];
  let stateIndex = 0;
  let refIndex = 0;
  let callbackIndex = 0;
  let effectIndex = 0;
  const same = (left?: readonly unknown[], right?: readonly unknown[]) =>
    left !== undefined &&
    right !== undefined &&
    left.length === right.length &&
    left.every((value, index) => value === right[index]);
  return {
    begin() {
      stateIndex = 0;
      refIndex = 0;
      callbackIndex = 0;
      effectIndex = 0;
    },
    reset() {
      effects.forEach((slot) => slot.cleanup?.());
      states.splice(0);
      refs.splice(0);
      callbacks.splice(0);
      effects.splice(0);
      this.begin();
    },
    useState<T>(initial: T | (() => T)) {
      const index = stateIndex++;
      if (states[index] === undefined) {
        states[index] = {
          value: typeof initial === 'function' ? (initial as () => T)() : initial,
        };
      }
      const setValue = (next: T | ((previous: T) => T)) => {
        const prior = states[index]!.value as T;
        states[index]!.value =
          typeof next === 'function' ? (next as (previous: T) => T)(prior) : next;
      };
      return [states[index]!.value as T, setValue] as const;
    },
    useRef<T>(initial: T) {
      const index = refIndex++;
      refs[index] ??= { current: initial };
      return refs[index] as { current: T };
    },
    useCallback<T extends (...args: any[]) => any>(callback: T, deps: readonly unknown[]) {
      const index = callbackIndex++;
      if (callbacks[index] === undefined || !same(callbacks[index]!.deps, deps)) {
        callbacks[index] = { value: callback, deps };
      }
      return callbacks[index]!.value as T;
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = effectIndex++;
      const previous = effects[index];
      if (previous !== undefined && same(previous.deps, deps)) return;
      previous?.cleanup?.();
      const cleanup = effect();
      effects[index] = {
        value: undefined,
        deps,
        cleanup: typeof cleanup === 'function' ? cleanup : undefined,
      };
    },
  };
});

const appState = vi.hoisted(() => {
  let listener: ((state: string) => void) | null = null;
  return {
    currentState: 'active',
    addEventListener: vi.fn((_event: string, next: (state: string) => void) => {
      listener = next;
      return { remove: vi.fn(() => (listener = null)) };
    }),
    emit(value: string) {
      listener?.(value);
    },
    reset() {
      listener = null;
    },
  };
});

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useCallback: hooks.useCallback,
  useEffect: hooks.useEffect,
  useRef: hooks.useRef,
  useState: hooks.useState,
}));
vi.mock('react-native', () => ({ AppState: appState }));
vi.mock('expo-crypto', () => ({ randomUUID: vi.fn(() => '8e0a24d6-a0ef-444b-a682-6572d80d6108') }));
import * as Crypto from 'expo-crypto';

import { useExtractionQueue, type ExtractionQueuePort } from './use-extraction-queue';
import { readyExtractionSelection, notificationItem } from './extraction-job.test-fixtures';
import { extractionNotificationRows } from './extraction-notification-model';

const createdAtMs = Date.parse('2026-09-15T00:00:00Z');

function job(status: ExtractionJob['status'] = 'PROCESSING'): ExtractionJob {
  const terminal = !['QUEUED', 'PROCESSING'].includes(status);
  return {
    schemaVersion: 'extraction-job.v1',
    jobId: '8d959f5c-e07b-45ca-a549-0818e653639a',
    status,
    revision: terminal ? 2 : 1,
    notificationRevision: terminal ? 2 : 1,
    createdAt: '2026-09-15T00:00:00Z',
    processingDeadlineAt: '2026-09-15T00:15:00Z',
    expiresAt: '2026-09-16T00:00:00Z',
    completedAt: terminal ? '2026-09-15T00:01:00Z' : null,
    failureCode: null,
    retryable: false,
    candidateCount: status === 'READY' ? 1 : null,
    dismissed: false,
  };
}

const summary: ExtractionNotificationSummary = {
  schemaVersion: 'native-extraction-notification-summary.v1',
  processingCount: 1,
  readyCount: 0,
  attentionCount: 0,
  unreadCount: 0,
  highlight: null,
};
const notifications: ExtractionNotificationList = {
  schemaVersion: 'native-extraction-notification-list.v1',
  items: [],
  nextCursor: null,
};

function success<T>(value: T, serverTimeMs: number) {
  return Promise.resolve({ kind: 'success' as const, value, serverTimeMs });
}

function port(serverTimes: number[]): ExtractionQueuePort & {
  requestExtractionJobs: ReturnType<typeof vi.fn>;
} {
  let call = 0;
  const requestExtractionJobs = vi.fn(async () => {
    const serverTimeMs = serverTimes[Math.min(call, serverTimes.length - 1)]!;
    call += 1;
    return success<ExtractionJobList>(
      { schemaVersion: 'extraction-job-list.v1', items: [job()], nextCursor: null },
      serverTimeMs,
    );
  });
  return {
    requestExtractionJobs,
    requestExtractionJob: vi.fn(() => success(job(), serverTimes[0]!)),
    retryExtractionJob: vi.fn(),
    dismissExtractionJob: vi.fn(),
    requestExtractionNotificationSummary: vi.fn(() => success(summary, serverTimes[0]!)),
    requestExtractionNotifications: vi.fn(() => success(notifications, serverTimes[0]!)),
    markExtractionNotificationRead: vi.fn(),
    requestExtractionResult: vi.fn(),
  } as unknown as ExtractionQueuePort & { requestExtractionJobs: ReturnType<typeof vi.fn> };
}

async function flush(): Promise<void> {
  for (let index = 0; index < 10; index += 1) await Promise.resolve();
}

const onResultReady = vi.fn();

function render(
  value: ExtractionQueuePort,
  principalEpoch = 1,
  overrides: Partial<Parameters<typeof useExtractionQueue>[0]> = {},
) {
  hooks.begin();
  return useExtractionQueue({
    active: true,
    authenticated: true,
    deviceRegistrationId: null,
    principalEpoch,
    port: value,
    onResultReady,
    ...overrides,
  });
}

describe('useExtractionQueue anchored coordinator', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    hooks.reset();
    appState.reset();
    vi.clearAllMocks();
  });

  afterEach(() => {
    hooks.reset();
    vi.useRealTimers();
  });

  it('observes automatic saved receipts once, closes selected loading, never requests result/save or ACK on arrival',async()=>{
    const value=port([createdAtMs]); const saved={...hybridFixtureJob,completion:savedCompletion};
    const onAutomaticSaved=vi.fn(), onForeground=vi.fn();
    value.requestExtractionJobs.mockImplementation(()=>success({schemaVersion:'extraction-job-list.v3',profile:'NAVER_V1',dataEpoch:saved.dataEpoch,items:[saved],nextCursor:null},createdAtMs));
    vi.mocked(value.requestExtractionJob).mockImplementation(()=>success(saved as any,createdAtMs));
    const notice={...notificationItem(),jobId:saved.jobId,profile:'NAVER_V1',dataEpoch:saved.dataEpoch,completion:savedCompletion};
    vi.mocked(value.requestExtractionNotifications).mockImplementation(()=>success({...notifications,items:[notice]},createdAtMs));
    const options={onAutomaticSaved,onForeground,retryScopeEpoch:1,projectionKey:'naver:'+saved.dataEpoch};
    render(value,1,options); await flush();
    render(value,1,options).openResolvedJob(saved.jobId); await flush();
    expect(render(value,1,options).loadingState).toBeNull();
    expect(onAutomaticSaved).toHaveBeenCalledOnce();
    render(value,1,options).refresh(); await flush();
    expect(onAutomaticSaved).toHaveBeenCalledOnce();
    expect(value.requestExtractionResult).not.toHaveBeenCalled(); expect(onResultReady).not.toHaveBeenCalled();
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
    vi.mocked(value.markExtractionNotificationRead).mockImplementation(()=>success(null,createdAtMs));
    render(value,1,options).openNotification(notice as any); await flush();
    expect(value.markExtractionNotificationRead).toHaveBeenCalledExactlyOnceWith(saved.jobId,2,expect.any(AbortSignal));
    expect(value.requestExtractionResult).not.toHaveBeenCalled();
  });

  it('ignores an old owner automatic save observation during a pending refresh',async()=>{
    const value=port([createdAtMs]); let finish!:(value:any)=>void;
    value.requestExtractionJobs.mockImplementationOnce(()=>new Promise(resolve=>{finish=resolve;}));
    const observed=vi.fn(); render(value,1,{onAutomaticSaved:observed,retryScopeEpoch:1}); await flush();
    render(value,2,{onAutomaticSaved:observed,retryScopeEpoch:2});
    finish({kind:'success',serverTimeMs:createdAtMs,value:{schemaVersion:'extraction-job-list.v3',profile:'NAVER_V1',dataEpoch:hybridFixtureJob.dataEpoch,items:[{...hybridFixtureJob,completion:savedCompletion}],nextCursor:null}}); await flush();
    expect(observed).not.toHaveBeenCalled(); expect(onResultReady).not.toHaveBeenCalled();
  });

  it('closes a stale READY entry after fresh retention withdrawal without result access',async()=>{
    const value=port([createdAtMs]); const unavailable={...hybridFixtureJob,completion:unavailableCompletion};
    vi.mocked(value.requestExtractionJob).mockImplementation(()=>success(unavailable as any,createdAtMs));
    render(value).openResolvedJob(unavailable.jobId); await flush();
    expect(render(value).loadingState).toBeNull(); expect(render(value).resultState.kind).toBe('closed');
    expect(value.requestExtractionResult).not.toHaveBeenCalled(); expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
  });

  it('consumes strict completion wire through the production requester/queue and existing inbox',async()=>{
    const {NativeExtractionJobRequester}=await import('./extraction-job-request');
    const {parseHybridNativeExtractionPushPayload}=await import('@pinpop/shared/extraction-job');
    const directory=process.env.PINPOP_EXTRACTION_COMPLETION_FIXTURE_DIR;
    const wire=directory ? JSON.parse(readFileSync(directory+'/auto-save-job.json','utf8')) : {...hybridFixtureJob,completion:savedCompletion};
    if(directory) expect(parseHybridNativeExtractionPushPayload(JSON.parse(readFileSync(directory+'/auto-save-push.json','utf8'))).type).toBe('EXTRACTION_SAVED');
    const fetcher=vi.fn<typeof fetch>().mockImplementation(async()=>new Response(JSON.stringify(wire),{headers:{'Content-Type':'application/json','PinPop-Server-Time':'2026-11-06T00:02:00Z'}}));
    const requester=new NativeExtractionJobRequester({apiOrigin:'https://api.pinpop.test',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
    const value=port([createdAtMs]);
    vi.mocked(value.requestExtractionJob).mockImplementation((id,signal)=>requester.get('pp_at_v1.'+'A'.repeat(43),id,signal));
    const onAutomaticSaved=vi.fn(); render(value,1,{onAutomaticSaved}).openResolvedJob(wire.jobId); await flush(); await flush();
    const current=render(value,1,{onAutomaticSaved});
    expect(current.loadingState).toBeNull(); expect(onAutomaticSaved).toHaveBeenCalledOnce();
    expect(value.requestExtractionResult).not.toHaveBeenCalled(); expect(value.markExtractionNotificationRead).not.toHaveBeenCalled(); expect(onResultReady).not.toHaveBeenCalled();
    const notice={...notificationItem(),jobId:wire.jobId,profile:wire.profile,dataEpoch:wire.dataEpoch,completion:wire.completion};
    const rows=extractionNotificationRows({kind:'ready',items:[wire],nextCursor:null},[notice] as any);
    expect(rows[0]!.title).toBe(`장소가 ${wire.completion.savedPlaceCount}곳 저장되었어요.`); expect(rows[0]!.action).toBe('NONE');
  });

  it('reads only observed revisions and never acknowledges a completion arriving during mark-all', async () => {
    const value = port([createdAtMs]);
    const observed = notificationItem({ kind: 'PROCESSING', notificationRevision: 1 });
    let finish!: (result: any) => void;
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: { ...notifications, items: [observed] },
    });
    vi.mocked(value.markExtractionNotificationRead).mockImplementation(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    render(value);
    await flush();
    render(value).markNotificationsRead([observed]);
    expect(render(value).notificationReadBusy).toBe(true);
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: { ...notifications, items: [notificationItem()] },
    });
    finish({ kind: 'success', value: null, serverTimeMs: createdAtMs });
    await flush();
    expect(value.markExtractionNotificationRead).toHaveBeenCalledExactlyOnceWith(
      observed.jobId,
      1,
      expect.any(AbortSignal),
    );
    expect(render(value).notificationItems[0]).toMatchObject({
      notificationRevision: 2,
      unread: true,
    });
    expect(render(value).notificationReadBusy).toBe(false);
  });

  it('keeps failed read requests unread and exposes a retryable error', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: { ...notifications, items: [notificationItem()] },
    });
    vi.mocked(value.markExtractionNotificationRead).mockRejectedValue(new Error('offline'));
    render(value);
    await flush();
    render(value).markNotificationsRead([notificationItem()]);
    await flush();
    expect(render(value).notificationReadError).toBe(true);
    expect(render(value).notificationItems[0]?.unread).toBe(true);
  });

  it('keeps an acknowledged revision read when the follow-up refresh is stale', async () => {
    const value = port([createdAtMs]);
    const observed = notificationItem({ unread: true });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: { ...notifications, items: [observed] },
    });
    vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
      kind: 'success',
      value: null,
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: { ...notifications, items: [observed] },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 0,
        readyCount: 1,
        attentionCount: 0,
        unreadCount: 1,
        highlight: observed,
      },
      serverTimeMs: createdAtMs,
    });

    render(value).markNotificationsRead([observed]);
    await flush();

    expect(render(value).notificationItems[0]).toMatchObject({
      notificationRevision: observed.notificationRevision,
      unread: false,
    });
    expect(render(value).notificationSummary).toBeNull();
  });

  it('deduplicates notification pages and rejects an old append after refresh', async () => {
    const value = port([createdAtMs]);
    const request = vi.mocked(value.requestExtractionNotifications);
    request.mockResolvedValue({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: { ...notifications, items: [notificationItem()], nextCursor: 'page-2' },
    });
    render(value);
    await flush();
    let finish!: (result: any) => void;
    request.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    render(value).loadMoreNotifications();
    render(value).loadMoreNotifications();
    expect(request).toHaveBeenCalledTimes(2);
    request.mockResolvedValue({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: {
        ...notifications,
        items: [notificationItem({ kind: 'FAILED', notificationRevision: 3 })],
      },
    });
    render(value).refresh();
    await flush();
    finish({
      kind: 'success',
      serverTimeMs: createdAtMs,
      value: {
        ...notifications,
        items: [notificationItem(), notificationItem({ jobId: 'stale' })],
        nextCursor: 'stale-cursor',
      },
    });
    await flush();
    expect(render(value).notificationItems).toEqual([
      notificationItem({ kind: 'FAILED', notificationRevision: 3 }),
    ]);
    expect(render(value).notificationNextCursor).toBeNull();
  });

  it('restarts once instead of appending notifications from a new source projection', async () => {
    const value = port([createdAtMs]);
    const request = vi.mocked(value.requestExtractionNotifications);
    const page = (jobId: string, nextCursor: string | null, tiktok = false) => ({
      kind: 'success' as const, serverTimeMs: createdAtMs,
      ...(tiktok ? {sourceContract: 'tiktok-v1' as const} : {}),
      value: {...notifications, items: [notificationItem({jobId})], nextCursor},
    });
    request.mockResolvedValueOnce(page('legacy-first', 'old-cursor'))
      .mockResolvedValueOnce(page('different-projection-append', 'new-cursor', true))
      .mockResolvedValueOnce(page('tiktok-first', null, true));
    render(value);
    await flush();
    render(value).loadMoreNotifications();
    await flush();
    expect(request.mock.calls.map(([query]) => query.cursor ?? null)).toEqual([null, 'old-cursor', null]);
    expect(render(value).notificationItems.map(item => item.jobId)).toEqual(['tiktok-first']);
  });

  it('ignores delayed inbox reads after the principal changes', async () => {
    const value = port([createdAtMs]);
    let finish!: (result: any) => void;
    vi.mocked(value.markExtractionNotificationRead).mockImplementation(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    render(value);
    await flush();
    render(value).markNotificationsRead([notificationItem()]);
    render(value, 2);
    await flush();
    finish({ kind: 'success', value: null, serverTimeMs: createdAtMs });
    await flush();
    expect(render(value, 2).notificationReadBusy).toBe(false);
    expect(render(value, 2).notificationItems).toEqual([]);
  });

  it('opens the existing selection flow once after an explicit result read, without an intermediate result state', async () => {
    const value = port([createdAtMs]);
    value.requestExtractionJobs.mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();
    expect(onResultReady).not.toHaveBeenCalled();
    expect(value.requestExtractionResult).not.toHaveBeenCalled();

    render(value).openResult(job('READY'));
    expect(render(value).resultState.kind).toBe('loading');
    await flush();
    expect(onResultReady).toHaveBeenCalledExactlyOnceWith(
      readyExtractionSelection,
      expect.any(Function),
    );
    expect(render(value).resultState.kind).toBe('closed');
    render(value);
    expect(onResultReady).toHaveBeenCalledOnce();
  });

  it('discards a READY result when a fresher retention-withdrawal projection wins the race', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    let finishResult!: (
      result: Awaited<ReturnType<ExtractionQueuePort['requestExtractionResult']>>,
    ) => void;
    vi.mocked(value.requestExtractionResult).mockImplementation(
      () => new Promise((resolve) => (finishResult = resolve)),
    );
    const fallback = vi.fn();
    const queue = render(value);
    await flush();
    queue.openResult(job('READY'), fallback);
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'extraction-job-list.v1',
        items: [
          {
            ...job('FAILED'),
            revision: 3,
            notificationRevision: 3,
            failureCode: 'RETENTION_NOT_AUTHORIZED',
          },
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    queue.refresh();
    await flush();
    finishResult({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    await flush();

    expect(onResultReady).not.toHaveBeenCalled();
    expect(fallback).toHaveBeenCalledOnce();
    expect(render(value).resultState.kind).not.toBe('loading');
  });

  it('uses a FAILED notification revision to fence a stale READY result when Job refresh fails', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    let finishResult!: (
      result: Awaited<ReturnType<ExtractionQueuePort['requestExtractionResult']>>,
    ) => void;
    vi.mocked(value.requestExtractionResult).mockImplementation(
      () => new Promise((resolve) => (finishResult = resolve)),
    );
    const fallback = vi.fn();
    const queue = render(value);
    await flush();
    queue.openResult(job('READY'), fallback);
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 503,
        code: 'FEATURE_UNAVAILABLE',
        retryable: true,
      },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: job().jobId,
            kind: 'FAILED',
            notificationRevision: 3,
            unread: true,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    queue.refresh();
    await flush();
    finishResult({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    await flush();

    expect(onResultReady).not.toHaveBeenCalled();
    expect(fallback).toHaveBeenCalledOnce();
    const refreshed = render(value);
    expect(refreshed.state.kind).toBe('error');
    if (refreshed.state.kind === 'error') expect(refreshed.state.retained).toEqual([]);
  });

  it('uses a FAILED summary highlight to fence a stale READY result when both lists fail', async () => {
    const value = port([createdAtMs]);
    const initialReady = notificationItem({
      jobId: job().jobId,
      kind: 'READY',
      notificationRevision: 2,
      unread: true,
    });
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [initialReady],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    let finishResult!: (
      result: Awaited<ReturnType<ExtractionQueuePort['requestExtractionResult']>>,
    ) => void;
    vi.mocked(value.requestExtractionResult).mockImplementation(
      () => new Promise((resolve) => (finishResult = resolve)),
    );
    const fallback = vi.fn();
    const queue = render(value);
    await flush();
    queue.openResult(job('READY'), fallback);
    const failedHighlight = notificationItem({
      jobId: job().jobId,
      kind: 'FAILED',
      notificationRevision: 3,
      unread: true,
    });
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 503,
        code: 'FEATURE_UNAVAILABLE',
        retryable: true,
      },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 503,
        code: 'FEATURE_UNAVAILABLE',
        retryable: true,
      },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 0,
        readyCount: 0,
        attentionCount: 1,
        unreadCount: 1,
        highlight: failedHighlight,
      },
      serverTimeMs: createdAtMs,
    });
    queue.refresh();
    await flush();
    finishResult({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    await flush();

    expect(onResultReady).not.toHaveBeenCalled();
    expect(fallback).toHaveBeenCalledOnce();
    const refreshed = render(value);
    expect(refreshed.notificationSummary?.highlight).toEqual(failedHighlight);
    expect(refreshed.notificationItems).toEqual([failedHighlight]);
    expect(
      extractionNotificationRows(
        refreshed.state,
        refreshed.notificationItems,
        refreshed.pollingExhaustedJobIds,
      )[0]?.action,
    ).not.toBe('RESULT');
  });

  it('invalidates a stale READY summary when a newer FAILED notification is observed', async () => {
    const value = port([createdAtMs]);
    const ready = notificationItem({
      jobId: job().jobId,
      kind: 'READY',
      notificationRevision: 2,
      unread: true,
    });
    const staleReadySummary: ExtractionNotificationSummary = {
      schemaVersion: 'native-extraction-notification-summary.v1',
      processingCount: 0,
      readyCount: 1,
      attentionCount: 0,
      unreadCount: 1,
      highlight: ready,
    };
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'success',
      value: staleReadySummary,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [ready],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();
    expect(render(value).notificationSummary).toEqual(staleReadySummary);

    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: job().jobId,
            kind: 'FAILED',
            notificationRevision: 3,
            unread: true,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).refresh();
    await flush();

    expect(render(value).notificationSummary).toBeNull();
    expect(render(value).notificationItems[0]).toMatchObject({
      kind: 'FAILED',
      notificationRevision: 3,
    });
  });

  it('drops a cached summary when the summary refresh fails', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 0,
        readyCount: 1,
        attentionCount: 0,
        unreadCount: 1,
        highlight: notificationItem({ jobId: job().jobId }),
      },
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();
    expect(render(value).notificationSummary?.readyCount).toBe(1);

    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 503,
        code: 'FEATURE_UNAVAILABLE',
        retryable: true,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).refresh();
    await flush();

    expect(render(value).notificationSummary).toBeNull();
  });

  it('keeps a newer FAILED notification when refresh and pagination return stale READY rows', async () => {
    const value = port([createdAtMs]);
    const failed = notificationItem({
      jobId: job().jobId,
      kind: 'FAILED',
      notificationRevision: 3,
      unread: true,
    });
    const staleReady = notificationItem({
      jobId: job().jobId,
      kind: 'READY',
      notificationRevision: 2,
      unread: true,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [failed],
        nextCursor: 'digest-v1.payload.tag',
      },
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();
    expect(render(value).notificationItems).toEqual([failed]);

    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [staleReady],
        nextCursor: 'digest-v1.next-page.tag',
      },
      serverTimeMs: createdAtMs,
    });
    render(value).refresh();
    await flush();
    expect(render(value).notificationItems).toEqual([failed]);

    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [staleReady],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).loadMoreNotifications();
    await flush();
    expect(value.requestExtractionNotifications).toHaveBeenCalledTimes(3);
    expect(render(value).notificationItems).toEqual([failed]);
  });

  it('never regresses an observed same-revision EXPIRED notification to stale unread failure', async () => {
    const value = port([createdAtMs]);
    const expired = notificationItem({
      jobId: job().jobId,
      kind: 'EXPIRED',
      notificationRevision: 3,
      unread: false,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [expired],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();

    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: expired.jobId,
            kind: 'FAILED',
            notificationRevision: 3,
            unread: true,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).refresh();
    await flush();

    expect(render(value).notificationItems).toEqual([expired]);
  });

  it('projects a pagination FAILED notification across inbox, summary, and home state', async () => {
    const value = port([createdAtMs]);
    const readyJob = job('READY');
    const ready = notificationItem({
      jobId: readyJob.jobId,
      kind: 'READY',
      notificationRevision: readyJob.notificationRevision,
      unread: true,
    });
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [readyJob], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 0,
        readyCount: 1,
        attentionCount: 0,
        unreadCount: 1,
        highlight: ready,
      },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValueOnce({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [ready],
        nextCursor: 'digest-v1.next-page.tag',
      },
      serverTimeMs: createdAtMs,
    });
    render(value);
    await flush();

    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: readyJob.jobId,
            kind: 'FAILED',
            notificationRevision: 3,
            unread: true,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).loadMoreNotifications();
    await flush();

    const projected = render(value);
    expect(projected.notificationItems[0]).toMatchObject({
      kind: 'FAILED',
      notificationRevision: 3,
    });
    expect(projected.notificationSummary).toBeNull();
    expect(projected.state.kind).toBe('ready');
    if (projected.state.kind === 'ready') expect(projected.state.items).toEqual([]);
  });

  it('never lets a late same-revision READY list replace an observed EXPIRED projection', async () => {
    const value = port([createdAtMs]);
    const expired: ExtractionJob = {
      ...job('READY'),
      status: 'EXPIRED',
      completedAt: null,
      candidateCount: null,
    };
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [expired], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    const queue = render(value);
    await flush();
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    queue.refresh();
    await flush();

    const refreshed = render(value);
    expect(refreshed.state.kind).toBe('ready');
    if (refreshed.state.kind === 'ready') {
      expect(refreshed.state.items).toEqual([expired]);
    }
    refreshed.openResult(job('READY'));
    expect(value.requestExtractionResult).not.toHaveBeenCalled();
  });

  it('keeps a PROCESSING Job visible when its matching progress notification is loaded', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: job().jobId,
            kind: 'PROCESSING',
            notificationRevision: 1,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });

    render(value);
    await flush();
    const refreshed = render(value);
    expect(refreshed.state.kind).toBe('ready');
    if (refreshed.state.kind === 'ready') expect(refreshed.state.items).toEqual([job()]);
  });

  it('keeps a retryable FAILED Job visible beside its failure notification', async () => {
    const value = port([createdAtMs]);
    const failed: ExtractionJob = {
      ...job('FAILED'),
      failureCode: 'INFRASTRUCTURE_UNAVAILABLE',
      retryable: true,
    };
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [failed], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-list.v1',
        items: [
          notificationItem({
            jobId: failed.jobId,
            kind: 'FAILED',
            notificationRevision: 2,
          }),
        ],
        nextCursor: null,
      },
      serverTimeMs: createdAtMs,
    });

    render(value);
    await flush();
    const refreshed = render(value);
    expect(refreshed.state.kind).toBe('ready');
    if (refreshed.state.kind === 'ready') expect(refreshed.state.items).toEqual([failed]);
  });

  it.each(
    (['push', 'notification'] as const).flatMap((entry) =>
      (['READY', 'NO_CANDIDATE', 'FAILED'] as const).map((status) => [entry, status] as const),
    ),
  )('opens the selection flow from a %s entry with %s status', async (entry, status) => {
    const value = port([createdAtMs]);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
    const selectedJob =
      status === 'FAILED'
        ? { ...job(status), failureCode: 'PLACE_PROVIDER_UNAVAILABLE' as const, retryable: true }
        : job(status);
    const selection: AnyExtractionJobSelection =
      status === 'READY'
        ? readyExtractionSelection
        : {
            schemaVersion: 'extraction-job-selection.v2',
            jobId: selectedJob.jobId,
            resultRevision: 2,
            expiresAt: readyExtractionSelection.expiresAt,
            source: readyExtractionSelection.source,
            places: [],
            saveProof: null,
            saveProofExpiresAt: null,
            recovery: { reason: 'SOURCE_INCOMPLETE', nextAction: 'SEARCH' },
          };
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: selectedJob,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: selection,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
      kind: 'success',
      value: null,
      serverTimeMs: createdAtMs,
    });
    const queue = render(value);
    if (entry === 'push') queue.openResolvedJob(job().jobId);
    else
      queue.openNotification({
        jobId: job().jobId,
        notificationRevision: 2,
        kind: status,
        unread: true,
        createdAt: job().createdAt,
        occurredAt: selectedJob.completedAt!,
        expiresAt: job().expiresAt,
      });
    await flush();
    expect(value.requestExtractionResult).toHaveBeenCalledExactlyOnceWith(
      selectedJob.jobId,
      expect.any(AbortSignal),
    );
    expect(onResultReady).toHaveBeenCalledExactlyOnceWith(selection, expect.any(Function));
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
    onResultReady.mock.calls[0]![1]();
    await flush();
    expect(value.markExtractionNotificationRead).toHaveBeenCalledExactlyOnceWith(
      selectedJob.jobId,
      selectedJob.notificationRevision,
      expect.any(AbortSignal),
    );
  });

  it.each([true, false])(
    'restores legacy failed job actions when recovery is absent (retryable=%s)',
    async (retryable) => {
      vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
      const value = port([createdAtMs]);
      const failed: ExtractionJob = {
        ...job('FAILED'),
        failureCode: 'PLACE_PROVIDER_UNAVAILABLE',
        retryable,
      };
      vi.mocked(value.requestExtractionJobs).mockResolvedValue({
        kind: 'success',
        value: { schemaVersion: 'extraction-job-list.v1', items: [failed], nextCursor: null },
        serverTimeMs: createdAtMs,
      });
      vi.mocked(value.requestExtractionResult).mockResolvedValue({
        kind: 'problem',
        problem: {
          type: 'https://pinpop.example/problems/extraction-job',
          title: 'Extraction job request failed',
          status: 409,
          code: 'RESULT_FAILED',
          retryable: false,
        },
        serverTimeMs: createdAtMs,
      });
      render(value).openResult(failed);
      await flush();
      const queue = render(value);
      const rows = extractionNotificationRows(
        queue.state,
        [],
        queue.pollingExhaustedJobIds,
        queue.unavailableResultKeys,
      );
      expect(rows[0]?.action).toBe(retryable ? 'RETRY' : 'NONE');
      expect(queue.resultState.kind).toBe('manual-search');
      queue.openResult(failed);
      await flush();
      expect(value.requestExtractionResult).toHaveBeenCalledOnce();
      expect(onResultReady).not.toHaveBeenCalled();
      expect(value.retryExtractionJob).not.toHaveBeenCalled();
      expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
      // A fresh immutable revision may have a recovery payload and is not suppressed.
      render(value).openResult({ ...failed, revision: failed.revision + 1 });
      await flush();
      expect(value.requestExtractionResult).toHaveBeenCalledTimes(2);
      render(value, 2);
      expect(render(value, 2).unavailableResultKeys.size).toBe(0);
    },
  );

  it('keeps a manual fallback without refetching a known empty result', async () => {
    const value = port([createdAtMs]);
    const empty = job('NO_CANDIDATE');
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [empty], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 409,
        code: 'RESULT_EMPTY',
        retryable: false,
      },
      serverTimeMs: createdAtMs,
    });
    render(value).openResult(empty);
    await flush();
    const queue = render(value);
    expect(queue.resultState.kind).toBe('manual-search');
    expect(
      extractionNotificationRows(
        queue.state,
        [],
        queue.pollingExhaustedJobIds,
        queue.unavailableResultKeys,
      )[0]?.action,
    ).toBe('NONE');
    queue.openResult(empty);
    await flush();
    expect(value.requestExtractionResult).toHaveBeenCalledOnce();
    render(value).openResult({ ...empty, revision: empty.revision + 1 });
    await flush();
    expect(value.requestExtractionResult).toHaveBeenCalledTimes(2);
  });

  it('keeps a failed result read retryable without navigating or re-extracting', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionResult)
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce({
        kind: 'success',
        value: readyExtractionSelection,
        serverTimeMs: createdAtMs,
      });
    render(value).openResult(job('READY'));
    await flush();
    expect(render(value).resultState).toEqual({ kind: 'transient-error', job: job('READY') });
    expect(onResultReady).not.toHaveBeenCalled();
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
    render(value).openResult(job('READY'));
    await flush();
    expect(onResultReady).toHaveBeenCalledOnce();
    expect(value.retryExtractionJob).not.toHaveBeenCalled();
  });

  it('keeps a permanently invalid READY projection closed to blind result retries', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'problem',
      problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        status: 409,
        code: 'RESULT_PROJECTION_INVALID',
        retryable: false,
      },
      serverTimeMs: createdAtMs,
    });
    const fallback = vi.fn();
    render(value).openResult(job('READY'), fallback);
    await flush();
    expect(render(value).resultState).toEqual({
      kind: 'projection-invalid',
      job: job('READY'),
    });
    expect(fallback).toHaveBeenCalledOnce();
    expect(value.requestExtractionResult).toHaveBeenCalledOnce();
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
    expect(value.retryExtractionJob).not.toHaveBeenCalled();

    render(value).closeResult();
    render(value).openResult(job('READY'), fallback);
    await flush();
    expect(render(value).resultState.kind).toBe('projection-invalid');
    expect(value.requestExtractionResult).toHaveBeenCalledOnce();
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
  });

  it('acknowledges the displayed revision only, never a loaded-but-hidden result', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
      kind: 'success',
      value: null,
      serverTimeMs: createdAtMs,
    });
    render(value).openResult(job('READY'));
    await flush();
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
    const displayed = onResultReady.mock.calls[0]![1];
    // The containing primary surface hides before the candidate destination commits its effect.
    render(value, 1, { active: false });
    displayed();
    displayed();
    await flush();
    expect(value.markExtractionNotificationRead).toHaveBeenCalledExactlyOnceWith(
      job().jobId,
      2,
      expect.any(AbortSignal),
    );
  });

  it('keeps a displayed result read when its acknowledgement refresh returns stale unread data', async () => {
    const value = port([createdAtMs]);
    const ready = notificationItem({
      jobId: job().jobId,
      notificationRevision: 2,
      kind: 'READY',
      unread: true,
    });
    vi.mocked(value.requestExtractionNotifications).mockResolvedValue({
      kind: 'success',
      value: { ...notifications, items: [ready] },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionNotificationSummary).mockResolvedValue({
      kind: 'success',
      value: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 0,
        readyCount: 1,
        attentionCount: 0,
        unreadCount: 1,
        highlight: ready,
      },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionJobs).mockResolvedValue({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
      kind: 'success',
      value: null,
      serverTimeMs: createdAtMs,
    });

    render(value);
    await flush();
    render(value).openResult(job('READY'));
    await flush();
    onResultReady.mock.calls[0]![1]();
    await flush();

    expect(render(value).notificationItems).toEqual([{ ...ready, unread: false }]);
    expect(render(value).notificationSummary).toBeNull();
  });

  it('keeps only explicit selected progress intent and opens READY while that screen is retained', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job(),
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    render(value).openResolvedJob(job().jobId);
    await flush();
    expect(render(value).resultState.kind).toBe('waiting');
    expect(onResultReady).not.toHaveBeenCalled();
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job('READY'),
      serverTimeMs: createdAtMs,
    });
    render(value).refresh();
    await flush();
    render(value);
    await flush();
    expect(onResultReady).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1_100);
    expect(onResultReady).toHaveBeenCalledOnce();
  });

  it('does not automatically open a completed job after cancelling progress intent', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job(),
      serverTimeMs: createdAtMs,
    });
    render(value).openResolvedJob(job().jobId);
    await flush();
    render(value).closeResult();
    vi.mocked(value.requestExtractionJobs).mockImplementation(() =>
      success(
        { schemaVersion: 'extraction-job-list.v1', items: [job('READY')], nextCursor: null },
        createdAtMs,
      ),
    );
    render(value).refresh();
    await flush();
    render(value);
    expect(onResultReady).not.toHaveBeenCalled();
  });

  it.each([
    'deliver',
    'close',
    'background',
    'owner',
    'logout',
    'new-tap',
    'terminal',
    'unmount',
  ] as const)(
    'fences the production completion hold at %s and defers ACK until displayed',
    async (boundary) => {
      const value = port([createdAtMs]);
      const readyJob = { ...job('READY'), revision: 3 };
      const selection = { ...readyExtractionSelection, resultRevision: 1 };
      const progress = vi.fn(() =>
        success(
          {
            schemaVersion: 'extraction-job-progress.v1' as const,
            job: { ...job(), revision: 2 },
            stage: 'ORGANIZING_PLACES' as const,
          },
          createdAtMs,
        ),
      );
      value.requestExtractionJobProgress = progress;
      let finish!: (response: any) => void;
      vi.mocked(value.requestExtractionResult).mockImplementation(
        () =>
          new Promise((resolve) => {
            finish = resolve;
          }),
      );
      vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
        kind: 'success',
        value: null,
        serverTimeMs: createdAtMs,
      });
      render(value).openNotification(
        notificationItem({ jobId: job().jobId, kind: 'FAILED', notificationRevision: 1 }),
      );
      await flush();
      expect(render(value).loadingState).toMatchObject({
        stage: 'ORGANIZING_PLACES',
        position: 0.6,
      });
      progress.mockImplementation(() =>
        success(
          {
            schemaVersion: 'extraction-job-progress.v1',
            job: readyJob,
            stage: 'COMPLETE',
          } as any,
          createdAtMs,
        ),
      );
      render(value).refresh();
      await flush();
      render(value);
      await flush();
      expect(render(value).loadingState).toMatchObject({ phase: 'transferring', position: 0.6 });
      expect(onResultReady).not.toHaveBeenCalled();
      expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
      finish({ kind: 'success', value: selection, serverTimeMs: createdAtMs });
      await flush();
      expect(render(value).loadingState).toMatchObject({ phase: 'complete', position: 1 });
      const reads = progress.mock.calls.length;
      if (boundary === 'close') render(value).closeResult();
      if (boundary === 'background') appState.emit('background');
      if (boundary === 'owner') render(value, 2);
      if (boundary === 'logout') render(value, 1, { authenticated: false });
      if (boundary === 'new-tap') render(value).openResolvedJob('another-job');
      if (boundary === 'unmount') hooks.reset();
      if (boundary === 'terminal') {
        progress.mockImplementation(() =>
          success(
            {
              schemaVersion: 'extraction-job-progress.v1',
              job: { ...job('EXPIRED'), revision: 4 },
              stage: 'TERMINAL',
            } as any,
            createdAtMs,
          ),
        );
        render(value).refresh();
        await flush();
        render(value);
      }
      await vi.advanceTimersByTimeAsync(1099);
      expect(onResultReady).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);
      expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
      if (boundary === 'deliver') {
        expect(onResultReady).toHaveBeenCalledOnce();
        expect(progress).toHaveBeenCalledTimes(reads);
        onResultReady.mock.calls[0]![1]();
        onResultReady.mock.calls[0]![1]();
        await flush();
        expect(value.markExtractionNotificationRead).toHaveBeenCalledOnce();
      } else expect(onResultReady).not.toHaveBeenCalled();
      if (boundary === 'background') {
        appState.emit('active');
        await flush();
        render(value);
        await flush();
        finish({ kind: 'success', value: selection, serverTimeMs: createdAtMs });
        await flush();
        expect(onResultReady).toHaveBeenCalledOnce(); // Fresh READY reentry has no second hold.
      }
      expect(value.retryExtractionJob).not.toHaveBeenCalled();
      expect(value.dismissExtractionJob).not.toHaveBeenCalled();
    },
  );

  it.each(['expired', 'same-revision-expired', 'retention-revoked', 'same-revision-retention-revoked'] as const)(
    'rejects a pending result after %s is observed before refresh joins its responses',
    async (terminal) => {
      const value = port([createdAtMs]);
      const readyJob = { ...job('READY'), revision: 3 };
      const selection = { ...readyExtractionSelection, resultRevision: 1 };
      const progress = vi.fn(() =>
        success(
          { schemaVersion: 'extraction-job-progress.v1' as const, job: readyJob, stage: 'COMPLETE' as const },
          createdAtMs,
        ),
      );
      value.requestExtractionJobProgress = progress;
      let finishResult!: (response: any) => void;
      let finishList!: (response: any) => void;
      vi.mocked(value.requestExtractionResult).mockImplementation(
        () => new Promise((resolve) => { finishResult = resolve; }),
      );
      vi.mocked(value.requestExtractionJobs).mockResolvedValue({
        kind: 'success',
        value: { schemaVersion: 'extraction-job-list.v1', items: [readyJob], nextCursor: null },
        serverTimeMs: createdAtMs,
      });
      render(value);
      await flush();
      render(value).openResolvedJob(readyJob.jobId);
      await flush();
      expect(value.requestExtractionResult).toHaveBeenCalledOnce();
      vi.mocked(value.requestExtractionJobs).mockImplementationOnce(
        () => new Promise((resolve) => { finishList = resolve; }),
      );
      const revoked = terminal.includes('retention');
      const terminalJob: ExtractionJob = {
        ...readyJob,
        status: revoked ? 'FAILED' : 'EXPIRED',
        revision: terminal.startsWith('same-revision') ? 3 : 4,
        notificationRevision: 3,
        failureCode: revoked ? 'RETENTION_NOT_AUTHORIZED' : null,
      };
      progress.mockImplementation(() =>
        success(
          { schemaVersion: 'extraction-job-progress.v1', job: terminalJob, stage: 'TERMINAL' } as any,
          createdAtMs,
        ),
      );
      render(value).refresh();
      await flush();
      // The selected observation has settled; the list still prevents Promise.all from joining.
      expect(render(value).loadingState).toMatchObject({ phase: 'terminal', job: terminalJob });
      finishResult({ kind: 'success', value: selection, serverTimeMs: createdAtMs });
      await flush();
      await vi.advanceTimersByTimeAsync(1_100);
      expect(onResultReady).not.toHaveBeenCalled();
      expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
      finishList({
        kind: 'success',
        value: { schemaVersion: 'extraction-job-list.v1', items: [terminalJob], nextCursor: null },
        serverTimeMs: createdAtMs,
      });
      await flush();
      expect(onResultReady).not.toHaveBeenCalled();
    },
  );

  it.each([
    ['EXTRACTION_PROCESSING', 'PROCESSING'],
    ['EXTRACTION_READY', 'READY'],
    ['EXTRACTION_PROCESSING', 'READY'],
  ] as const)('opens explicitly selected %s result after resolver/current Naver %s', async (eventType, currentStatus) => {
    const {NativeExtractionJobRequester} = await import('./extraction-job-request');
    const {naverFixtureEpoch: dataEpoch, naverFixtureJob: ready, naverFixtureSelection: selection, naverFixtureProof: proof} = await import('./naver-job.test-fixtures');
    const current = currentStatus === 'READY' ? ready : {...ready, status: 'PROCESSING', revision: 1, notificationRevision: 1, completedAt: null, candidateCount: null};
    const {parseNeutralExtractionJob} = await import('@pinpop/shared/extraction-job');
    expect(parseNeutralExtractionJob(current).status).toBe(currentStatus);
    const fetcher = vi.fn<typeof fetch>().mockImplementation(async (target, init) => {
      const path = new URL(String(target)).pathname; let body: unknown;
      if (path.endsWith('/resolutions')) body = {schemaVersion: 'native-notification-resolution.v2', profile: 'NAVER_V1', dataEpoch, jobId: ready.jobId};
      else if (path.endsWith('/read')) return new Response(null, {status: 204, headers: {'PinPop-Server-Time': '2026-09-15T00:02:00Z'}});
      else if (path.endsWith('/result')) body = selection;
      else if (path.endsWith('/summary')) body = {schemaVersion: 'native-extraction-notification-summary.v2', profile: 'NAVER_V1', dataEpoch, processingCount: 0, readyCount: 1, attentionCount: 0, unreadCount: 0, highlight: null};
      else if (path.endsWith('/native-notifications/extractions')) body = {schemaVersion: 'native-extraction-notification-list.v2', profile: 'NAVER_V1', dataEpoch, items: [], nextCursor: null};
      else if (path.endsWith('/extraction-jobs')) body = {schemaVersion: 'extraction-job-list.v2', profile: 'NAVER_V1', dataEpoch, items: [current], nextCursor: null};
      else body = current;
      return new Response(JSON.stringify(hybridFixtureWire(body)), {headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-09-15T00:02:00Z'}});
    });
    const requester = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'}), access = 'pp_at_v1.'+'A'.repeat(43);
    const value: ExtractionQueuePort = {requestExtractionJobs: (query, signal) => requester.list(access, query, signal), requestExtractionJob: (id, signal) => requester.get(access, id, signal), requestExtractionResult: (id, signal) => requester.result(access, id, signal), requestExtractionNotifications: (query, signal) => requester.notifications(access, query, signal), requestExtractionNotificationSummary: signal => requester.notificationSummary(access, signal), markExtractionNotificationRead: (id, revision, signal) => requester.markNotificationRead(access, id, revision, signal), retryExtractionJob: (id, body, signal) => requester.retry(access, id, body, signal), dismissExtractionJob: (id, signal) => requester.dismiss(access, id, signal)};
    const {ExtractionNotificationBridge} = await import('../notifications/extraction-notification-bridge');
    const bridge = new ExtractionNotificationBridge();
    const payload = {aps: {alert: {title: '도토링크', body: eventType === 'EXTRACTION_PROCESSING' ? '추출 진행 중이에요. 완료되면 알려드릴게요.' : '추출이 완료되었어요. 장소를 선택해 주세요!'}, sound: 'default'}, schemaVersion: 'native-extraction-notification.v1', type: eventType, resumeId: 'a'.repeat(43)};
    const hint = bridge.consume('actual-push', payload)!; expect(hint).not.toBeNull();
    expect(bridge.consume('actual-push', payload)).toBeNull();
    const resolved = await requester.resolveNotification(access, hint.resumeId); expect(resolved.kind).toBe('success'); if (resolved.kind !== 'success') throw new Error('Expected resolver');
    render(value, 3, {retryScopeEpoch: 3, projectionKey: 'NAVER_V1:3:'+dataEpoch}).openResolvedJob(resolved.value.jobId); await flush();
    if (currentStatus === 'PROCESSING') {
      await vi.advanceTimersByTimeAsync(0); await flush();
      expect(render(value, 3, {retryScopeEpoch: 3, projectionKey: 'NAVER_V1:3:'+dataEpoch}).resultState.kind).toBe('waiting');
      expect(onResultReady).not.toHaveBeenCalled();
      expect(fetcher.mock.calls.some(([target]) => String(target).endsWith('/result'))).toBe(false);
      return;
    }
    await vi.advanceTimersByTimeAsync(1100); await flush(); render(value, 3, {retryScopeEpoch: 3, projectionKey: 'NAVER_V1:3:'+dataEpoch});
    expect(onResultReady).toHaveBeenCalledOnce(); expect(onResultReady.mock.calls[0]![0]).toMatchObject({schemaVersion: 'extraction-job-selection.v5', jobId: ready.jobId, dataEpoch, resultRevision: 1, saveProof: proof, places: [{lookup: {candidates: [{candidateId: 'original-observation', libraryCategory: 'OTHER'}]}}]});
    onResultReady.mock.calls[0]![1](); await flush(); expect(fetcher.mock.calls.filter(([target]) => String(target).endsWith('/read'))).toHaveLength(1);
    expect(fetcher.mock.calls.every(([target]) => new URL(String(target)).pathname.startsWith('/api/v3/'))).toBe(true);
  });

  it('coalesces retry taps and reuses the frozen request after an unknown response', async () => {
    const value = port([createdAtMs]);
    let finish!: (result: any) => void;
    vi.mocked(value.retryExtractionJob)
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finish = resolve;
          }),
      )
      .mockResolvedValue({ kind: 'success', value: job(), serverTimeMs: createdAtMs });
    const parent = { ...job('FAILED'), retryable: true };
    const queue = render(value);
    queue.retry(parent);
    queue.retry(parent);
    expect(value.retryExtractionJob).toHaveBeenCalledOnce();
    const input = vi.mocked(value.retryExtractionJob).mock.calls[0]![1];
    finish({ kind: 'transport', outcomeUnknown: true });
    await flush();
    render(value, 1, { deviceRegistrationId: 'new-device' }).retry(parent);
    await flush();
    expect(vi.mocked(value.retryExtractionJob).mock.calls[1]![1]).toEqual(input);
    render(value).retry(parent);
    expect(value.retryExtractionJob).toHaveBeenCalledTimes(2);
  });

  it('keeps an unknown retry across screen/foreground leases and drops it only at the neutral interaction boundary', async () => {
    vi.mocked(Crypto.randomUUID).mockReturnValueOnce('8e0a24d6-a0ef-444b-a682-6572d80d6101').mockReturnValueOnce('8e0a24d6-a0ef-444b-a682-6572d80d6102');
    const value = port([createdAtMs]);
    vi.mocked(value.retryExtractionJob).mockResolvedValue({kind: 'transport', outcomeUnknown: true});
    const parent = {...job('FAILED'), retryable: true};
    const identity = {retryScopeEpoch: 7, projectionKey: 'NAVER_V1:1:epoch-a'};
    render(value, 1, identity).retry(parent);
    await flush();
    const first = vi.mocked(value.retryExtractionJob).mock.calls[0]![1];
    render(value, 1, {...identity, active: false});
    render(value, 2, {...identity, projectionKey: 'NAVER_V1:2:epoch-a'}).retry(parent);
    await flush();
    expect(vi.mocked(value.retryExtractionJob).mock.calls[1]![1]).toEqual(first);
    render(value, 3, {retryScopeEpoch: 8, projectionKey: 'NAVER_V1:3:epoch-b'}).retry(parent);
    await flush();
    expect(vi.mocked(value.retryExtractionJob).mock.calls[2]![1].clientRequestId).not.toBe(first.clientRequestId);
  });

  it.each(['close', 'route', 'back'] as const)(
    'cancels pending status navigation on %s',
    async (boundary) => {
      const value = port([createdAtMs]);
      let resolve!: (result: any) => void;
      vi.mocked(value.requestExtractionJob).mockImplementationOnce(
        () =>
          new Promise((done) => {
            resolve = done;
          }),
      );
      const options = { selectionScopeKey: 'map', selectionScreenActive: true };
      render(value, 1, options).openResolvedJob(job().jobId);
      if (boundary === 'close') render(value, 1, options).closeResult();
      else
        render(value, 1, {
          ...options,
          ...(boundary === 'route'
            ? { selectionScopeKey: 'archive' }
            : { selectionScreenActive: false }),
        });
      resolve({ kind: 'success', value: job('READY'), serverTimeMs: createdAtMs });
      await flush();
      expect(value.requestExtractionResult).not.toHaveBeenCalled();
      expect(onResultReady).not.toHaveBeenCalled();
    },
  );

  it('ends selected progress waiting when the final nonterminal read exhausts polling', async () => {
    const value = port([createdAtMs + 15 * 60_000]);
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job(),
      serverTimeMs: createdAtMs + 15 * 60_000,
    });
    render(value).openResolvedJob(job().jobId);
    await flush();
    render(value);
    await vi.advanceTimersByTimeAsync(0);
    await flush();
    render(value);
    expect(render(value).resultState.kind).toBe('transient-error');
    expect(onResultReady).not.toHaveBeenCalled();
  });

  it('does not send a READY push to the inbox even if read acknowledgement fails', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job('READY'),
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockResolvedValue({
      kind: 'success',
      value: readyExtractionSelection,
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.markExtractionNotificationRead).mockRejectedValue(
      new Error('read receipt lost'),
    );
    const fallback = vi.fn();
    render(value).openResolvedJob(job().jobId, fallback);
    await flush();
    expect(onResultReady).toHaveBeenCalledExactlyOnceWith(
      readyExtractionSelection,
      expect.any(Function),
    );
    expect(fallback).not.toHaveBeenCalled();
  });

  it.each(['PROCESSING', 'EXPIRED'] as const)(
    'keeps a fresh %s push in the selected fullscreen flow',
    async (status) => {
      const value = port([createdAtMs]);
      vi.mocked(value.requestExtractionJob).mockResolvedValue({
        kind: 'success',
        value: job(status),
        serverTimeMs: createdAtMs,
      });
      vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
        kind: 'success',
        value: null,
        serverTimeMs: createdAtMs,
      });
      const fallback = vi.fn();
      render(value).openResolvedJob(job().jobId, fallback);
      await flush();
      expect(fallback).not.toHaveBeenCalled();
      expect(render(value).loadingState?.job?.status).toBe(status);
      expect(value.requestExtractionResult).not.toHaveBeenCalled();
      expect(onResultReady).not.toHaveBeenCalled();
    },
  );

  it.each([['fresh','close'],['fresh','route'],['fresh','back'],['waiting','close'],['waiting','route'],['waiting','back']] as const)(
    'keeps %s failure recovery selected after loading closes and cancels only on explicit %s',async(start,boundary)=>{
      const value=port([createdAtMs]);let current:ExtractionJob=start==='waiting'?job('PROCESSING'):{...job('FAILED'),failureCode:'EXTRACTION_UNAVAILABLE'};
      const failed:ExtractionJob={...job('FAILED'),failureCode:'EXTRACTION_UNAVAILABLE'};
      vi.mocked(value.requestExtractionJob).mockImplementation(async()=>({kind:'success',value:current,serverTimeMs:createdAtMs}));
      vi.mocked(value.requestExtractionJobs).mockImplementation(async()=>({kind:'success',value:{schemaVersion:'extraction-job-list.v1',items:[current],nextCursor:null},serverTimeMs:createdAtMs}));
      vi.mocked(value.requestExtractionResult).mockResolvedValue({kind:'problem',problem:{type:'https://pinpop.example/problems/extraction-job',title:'Extraction job request failed',status:409,code:'RESULT_FAILED',retryable:false},serverTimeMs:createdAtMs});
      let selected=false;const notify=vi.fn((active:boolean)=>{selected=active;});
      const screen=(override:Partial<Parameters<typeof useExtractionQueue>[0]>={})=>render(value,1,{selectionScopeKey:'map',selectionScreenActive:selected,onSelectionActiveChange:notify,...override});
      screen().openResolvedJob(current.jobId);await flush();screen();
      if(start==='waiting'){
        expect(screen().resultState.kind).toBe('waiting');expect(selected).toBe(true);
        current=failed;screen().refresh();
      }
      for(let i=0;i<4;i++){await flush();screen();}
      expect(screen().loadingState).toBeNull();expect(screen().resultState).toEqual({kind:'manual-search',job:failed});
      expect(selected).toBe(true);expect(notify).toHaveBeenLastCalledWith(true);
      expect(value.retryExtractionJob).not.toHaveBeenCalled();expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();
      if(boundary==='close')screen().closeResult();
      else screen(boundary==='route'?{selectionScopeKey:'archive'}:{selectionScreenActive:false});
      const closed=screen(boundary==='route'?{selectionScopeKey:'archive'}:boundary==='back'?{selectionScreenActive:false}:{});
      expect(closed.resultState.kind).toBe('closed');expect(notify).toHaveBeenLastCalledWith(false);
    },
  );
  it.each([['FAILED',false],['NO_CANDIDATE',false],['FAILED',true],['NO_CANDIDATE',true]] as const)('fresh %s push (hybrid=%s) keeps typed manual recovery without an inbox fallback', async (status,hybrid)=>{
    const fallback=vi.fn();
    const value=port([createdAtMs]);
    const legacyFailed={...job(status),failureCode:status==='FAILED'?'EXTRACTION_UNAVAILABLE' as const:null};
    const failed=hybrid?{...hybridFixtureJob,...legacyFailed,schemaVersion:'extraction-job.v3' as const,profile:'NAVER_V1' as const,completion:unavailableCompletion}:legacyFailed;
    vi.mocked(value.requestExtractionJob).mockResolvedValue({kind:'success',value:failed,serverTimeMs:createdAtMs});
    vi.mocked(value.requestExtractionResult).mockResolvedValue({kind:'problem',problem:{type:'https://pinpop.example/problems/extraction-job',title:'Extraction job request failed',status:409,code:status==='FAILED'?'RESULT_FAILED':'RESULT_EMPTY',retryable:false},serverTimeMs:createdAtMs});
    render(value).openResolvedJob(failed.jobId,fallback);await flush();
    expect(value.requestExtractionJob).toHaveBeenCalled();expect(value.requestExtractionResult).toHaveBeenCalledOnce();
    expect(vi.mocked(value.requestExtractionJob).mock.invocationCallOrder[0]).toBeLessThan(vi.mocked(value.requestExtractionResult).mock.invocationCallOrder[0]!);
    expect(render(value).resultState).toEqual({kind:'manual-search',job:failed});
    expect(value.markExtractionNotificationRead).not.toHaveBeenCalled();expect(value.retryExtractionJob).not.toHaveBeenCalled();expect(onResultReady).not.toHaveBeenCalled();
    render(value).openResolvedJob(failed.jobId,fallback);await flush();expect(value.requestExtractionResult).toHaveBeenCalledOnce();
    expect(render(value).resultState.kind).toBe('manual-search');
    expect(fallback).not.toHaveBeenCalled();
    render(value,2);expect(render(value,2).resultState.kind).toBe('closed');
  });
  it('reopens a read failed notification with its current restriction after restarting the app', async () => {
    const value=port([createdAtMs]);
    const failed={...hybridFixtureJob,...job('FAILED'),failureCode:'SOURCE_UNAVAILABLE' as const,retryable:false,
      schemaVersion:'extraction-job.v3' as const,profile:'NAVER_V1' as const,completion:unavailableCompletion};
    vi.mocked(value.requestExtractionJob).mockResolvedValue({kind:'success',value:failed,serverTimeMs:createdAtMs,instagramAgeRestricted:true});
    for (let attempt=0;attempt<2;attempt++) {
      hooks.reset();
      render(value).openNotification(notificationItem({jobId:failed.jobId,kind:'FAILED',unread:false,notificationRevision:2}));
      await flush();
      expect(render(value).resultState).toMatchObject({kind:'manual-search',instagramAgeRestricted:true,job:{jobId:failed.jobId}});
    }
    expect(value.requestExtractionResult).not.toHaveBeenCalled();
    expect(value.retryExtractionJob).not.toHaveBeenCalled();
  });

  it('exposes a result read failure through the inbox fallback instead of silently staying on the map', async () => {
    const value = port([createdAtMs]);
    vi.mocked(value.requestExtractionJob).mockResolvedValue({
      kind: 'success',
      value: job('READY'),
      serverTimeMs: createdAtMs,
    });
    vi.mocked(value.requestExtractionResult).mockRejectedValue(new Error('network'));
    vi.mocked(value.markExtractionNotificationRead).mockResolvedValue({
      kind: 'success',
      value: null,
      serverTimeMs: createdAtMs,
    });
    const fallback = vi.fn();
    render(value).openResolvedJob(job().jobId, fallback);
    await flush();
    expect(fallback).toHaveBeenCalledOnce();
    expect(render(value).resultState.kind).toBe('transient-error');
    expect(onResultReady).not.toHaveBeenCalled();
  });

  it.each([
    'cancel',
    'principal',
    'inactive',
    'logout',
    'background',
    'unmount',
    'superseded',
  ] as const)('does not route a late result after %s', async (boundary) => {
    const value = port([createdAtMs]);
    let resolve!: (
      result: Awaited<ReturnType<ExtractionQueuePort['requestExtractionResult']>>,
    ) => void;
    vi.mocked(value.requestExtractionResult).mockImplementation(
      () =>
        new Promise((complete) => {
          resolve = complete;
        }),
    );
    const queue = render(value);
    queue.openResult(job('READY'));
    const completeOld = resolve;
    if (boundary === 'cancel') queue.closeResult();
    if (boundary === 'principal') render(value, 2);
    if (boundary === 'inactive') render(value, 1, { active: false });
    if (boundary === 'logout') render(value, 1, { authenticated: false });
    if (boundary === 'background') appState.emit('background');
    if (boundary === 'unmount') hooks.reset();
    if (boundary === 'superseded') queue.openResult(job('READY'));
    completeOld({ kind: 'success', value: readyExtractionSelection, serverTimeMs: createdAtMs });
    await flush();
    expect(onResultReady).not.toHaveBeenCalled();
  });

  it('switches from five-second to thirty-second polling at the server-time boundary', async () => {
    const value = port([
      createdAtMs + 4 * 60_000 + 59_999,
      createdAtMs + 5 * 60_000 + 4_999,
      createdAtMs + 5 * 60_000 + 34_999,
    ]);
    render(value);
    await flush();
    render(value);
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(1);

    await vi.advanceTimersByTimeAsync(4_999);
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    await flush();
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(2);
    render(value);

    await vi.advanceTimersByTimeAsync(29_999);
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1);
    await flush();
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(3);
  });

  it('performs exactly one final read and converges to explicit refresh without a spinner', async () => {
    const value = port([
      createdAtMs + 14 * 60_000 + 59_000,
      createdAtMs + 15 * 60_000,
      createdAtMs + 15 * 60_000,
    ]);
    let state = render(value);
    await flush();
    state = render(value);
    expect(state.pollingExhaustedJobIds.size).toBe(0);

    await vi.advanceTimersByTimeAsync(1_000);
    await flush();
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(2);
    render(value);
    await vi.advanceTimersByTimeAsync(0);
    await flush();
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(3);
    state = render(value);

    expect(state.state.kind).toBe('ready');
    expect(state.pollingExhaustedJobIds).toEqual(new Set([job().jobId]));
    await vi.advanceTimersByTimeAsync(60_000);
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(3);
  });

  it('coalesces explicit refreshes and aborts in-flight reads on background', async () => {
    const deferred: {
      resolve?: (value: Awaited<ReturnType<ExtractionQueuePort['requestExtractionJobs']>>) => void;
    } = {};
    const value = port([createdAtMs]);
    value.requestExtractionJobs.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          deferred.resolve = resolve;
        }),
    );
    const state = render(value);
    await flush();
    state.refresh();
    state.refresh();
    expect(value.requestExtractionJobs).toHaveBeenCalledTimes(1);
    const signal = value.requestExtractionJobs.mock.calls[0]![1] as AbortSignal;
    appState.emit('background');
    expect(signal.aborted).toBe(true);
    deferred.resolve?.({
      kind: 'success',
      value: { schemaVersion: 'extraction-job-list.v1', items: [job()], nextCursor: null },
      serverTimeMs: createdAtMs,
    });
    await flush();
  });
});
