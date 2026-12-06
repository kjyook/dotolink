import {hybridFixtureJob, savedCompletion, partialCompletion} from '../extraction-jobs/hybrid-job.test-fixtures';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    readonly deps?: readonly unknown[];
    readonly cleanup?: () => void;
  }
  const effects: EffectSlot[] = [];
  const refs: Array<{ current: unknown }> = [];
  let effectIndex = 0;
  let refIndex = 0;
  return {
    begin() {
      effectIndex = 0;
      refIndex = 0;
    },
    reset() {
      effects.forEach((value) => value.cleanup?.());
      effects.splice(0);
      refs.splice(0);
      effectIndex = 0;
      refIndex = 0;
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = effectIndex++;
      const previous = effects[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return;
      previous?.cleanup?.();
      const cleanup = effect();
      effects[index] = { deps, cleanup: typeof cleanup === 'function' ? cleanup : undefined };
    },
    useRef<T>(initial: T) {
      const index = refIndex++;
      refs[index] ??= { current: initial };
      return refs[index] as { current: T };
    },
  };
});

const notifications = vi.hoisted(() => {
  let lastResponse: any = null;
  let responseListener: ((value: any) => void) | null = null;
  let arrivalListener: ((value: any) => void) | null = null;
  return {
    reset() {
      lastResponse = null;
      responseListener = null;
      arrivalListener = null;
    },
    setLast(value: any) {
      lastResponse = value;
    },
    respond(value: any) {
      responseListener?.(value);
    },
    arrive(value: any) {
      arrivalListener?.(value);
    },
    getLastNotificationResponseAsync: vi.fn(async () => lastResponse),
    addNotificationResponseReceivedListener: vi.fn((listener: (value: any) => void) => {
      responseListener = listener;
      return { remove: vi.fn(() => (responseListener = null)) };
    }),
    addNotificationReceivedListener: vi.fn((listener: (value: any) => void) => {
      arrivalListener = listener;
      return { remove: vi.fn(() => (arrivalListener = null)) };
    }),
  };
});

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useEffect: hooks.useEffect,
  useRef: hooks.useRef,
}));
vi.mock('expo-notifications', () => ({
  getLastNotificationResponseAsync: notifications.getLastNotificationResponseAsync,
  addNotificationResponseReceivedListener: notifications.addNotificationResponseReceivedListener,
  addNotificationReceivedListener: notifications.addNotificationReceivedListener,
}));

import { useExtractionNotificationResponses } from './use-extraction-notification-responses';

const payload = {
  aps: {
    alert: { title: '도토링크', body: '추출이 완료되었어요. 장소를 선택해 주세요!' },
    sound: 'default',
  },
  schemaVersion: 'native-extraction-notification.v1',
  type: 'EXTRACTION_READY',
  resumeId: 'A'.repeat(43),
};

function response(identifier = 'notification-1', nextPayload: unknown = payload) {
  return {
    actionIdentifier: 'expo.modules.notifications.actions.DEFAULT',
    notification: {
      request: {
        identifier,
        trigger: { type: 'push', payload: nextPayload },
      },
    },
  };
}

function notification(identifier = 'notification-1') {
  return response(identifier).notification;
}

async function flush(): Promise<void> {
  for (let index = 0; index < 8; index += 1) await Promise.resolve();
}

async function waitForListenerInstall(): Promise<void> {
  await vi.dynamicImportSettled();
  await vi.waitFor(() => {
    expect(notifications.addNotificationResponseReceivedListener).toHaveBeenCalled();
    expect(notifications.addNotificationReceivedListener).toHaveBeenCalled();
  });
  await flush();
}

function render(overrides: Partial<Parameters<typeof useExtractionNotificationResponses>[0]> = {}) {
  const options = {
    enabled: true,
    authenticated: true,
    principalEpoch: 1,
    bindingEpoch: 1,
    resolve: vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'native-notification-resolution.v1' as const,
        jobId: '8d959f5c-e07b-45ca-a549-0818e653639a',
      },
      serverTimeMs: Date.parse('2026-09-15T00:00:00Z'),
    })),
    readJob: vi.fn(async (jobId: string) => ({kind: 'success' as const, value: {...hybridFixtureJob, jobId, status: 'PROCESSING', completion: {...partialCompletion, outcome: 'PENDING', reason: null}} as any, serverTimeMs: Date.now()})),
    onAppEntry: vi.fn(),
    onResolved: vi.fn(),
    onUnavailable: vi.fn(),
    onArrival: vi.fn(),
    ...overrides,
  };
  hooks.begin();
  useExtractionNotificationResponses(options);
  return options;
}

describe('useExtractionNotificationResponses', () => {
  beforeEach(() => {
    hooks.reset();
    notifications.reset();
    vi.clearAllMocks();
    notifications.getLastNotificationResponseAsync.mockReset();
    notifications.getLastNotificationResponseAsync.mockImplementation(async () => null);
  });

  it('feeds cold and warm retention taps through the existing iOS response listener with extraction off', async () => {
    const retained = { aps: { alert: { title: '제목', body: '본문' } }, family: 'retention.v1', locator: 'A'.repeat(43) };
    notifications.getLastNotificationResponseAsync.mockResolvedValue(response('cold', retained));
    const onRetentionTap = vi.fn();
    const options = render({ enabled: false, onRetentionTap });
    await waitForListenerInstall();
    expect(onRetentionTap).toHaveBeenCalledExactlyOnceWith('cold', retained);
    notifications.respond(response('warm', retained));
    notifications.arrive(notification('foreground'));
    notifications.respond({ ...response('dismissed', retained), actionIdentifier: 'dismiss' });
    expect(onRetentionTap).toHaveBeenLastCalledWith('warm', retained);
    expect(onRetentionTap).toHaveBeenCalledTimes(2);
    expect(options.resolve).not.toHaveBeenCalled();
    expect(options.onArrival).not.toHaveBeenCalled();
  });

  it.each(['cold','warm'] as const)('uses the fresh completion on %s entry for saved versus actionable READY', async entry => {
    for (const completion of [partialCompletion, savedCompletion, {...partialCompletion,mode:'MANUAL' as const,reason:'MANUAL_SELECTION' as const}]) {
      hooks.reset(); notifications.reset(); notifications.getLastNotificationResponseAsync.mockResolvedValue(null);
      const readJob=vi.fn(async()=>({kind:'success' as const,value:{...hybridFixtureJob,completion} as any,serverTimeMs:0}));
      if(entry==='cold') notifications.getLastNotificationResponseAsync.mockResolvedValue(response('entry-'+completion.reason));
      const options=render({readJob}); await waitForListenerInstall();
      if(entry==='warm') notifications.respond(response('entry-'+completion.reason));
      await flush();
      if (completion.outcome === 'AUTO_SAVED') {
        expect(options.onAppEntry).toHaveBeenCalledOnce();
        expect(options.onResolved).not.toHaveBeenCalled();
      } else {
        expect(options.onResolved).toHaveBeenCalledExactlyOnceWith(hybridFixtureJob.jobId);
        expect(options.onAppEntry).not.toHaveBeenCalled();
      }
      expect(options.onUnavailable).not.toHaveBeenCalled();
      notifications.respond(response('entry-'+completion.reason)); await flush();
      expect(readJob).toHaveBeenCalledOnce();
    }
  });

  it.each(['cold','warm'] as const)('routes %s failure and legacy READY from fresh Job, not resolver hint', async entry => {
    const {completion: _completion, ...legacy} = hybridFixtureJob;
    const unavailable = {...partialCompletion, outcome:'UNAVAILABLE' as const, reason:'RESULT_UNAVAILABLE' as const};
    for (const [job, expected] of [
      [{...legacy}, 'RESULT'],
      [{...hybridFixtureJob,status:'FAILED',failureCode:'EXTRACTION_UNAVAILABLE',completion:unavailable}, 'RESULT'],
      [{...hybridFixtureJob,status:'NO_CANDIDATE',completion:unavailable}, 'RESULT'],
      [{...hybridFixtureJob,status:'FAILED',failureCode:'RETENTION_NOT_AUTHORIZED',completion:unavailable}, 'INBOX'],
      [{...hybridFixtureJob,status:'EXPIRED',completion:unavailable}, 'INBOX'],
      [{...legacy,status:'EXPIRED'}, 'INBOX'],
    ] as const) {
      hooks.reset(); notifications.reset(); notifications.getLastNotificationResponseAsync.mockResolvedValue(null);
      if(entry==='cold') notifications.getLastNotificationResponseAsync.mockResolvedValue(response('recovery'));
      const options=render({
        resolve:vi.fn(async()=>({kind:'success' as const,value:{schemaVersion:'native-notification-resolution.v3' as const,
          jobId:hybridFixtureJob.jobId,profile:'NAVER_V1' as const,dataEpoch:hybridFixtureJob.dataEpoch,
          completion:unavailable,target:'INBOX' as const},serverTimeMs:0})),
        readJob:vi.fn(async()=>({kind:'success' as const,value:job as any,serverTimeMs:0})),
      });
      await waitForListenerInstall();
      if(entry==='warm') notifications.respond(response('recovery'));
      await flush();
      expect(options.onAppEntry).not.toHaveBeenCalled();
      expect(options.onResolved).toHaveBeenCalledTimes(expected==='RESULT'?1:0);
      if(expected==='RESULT') expect(options.onResolved).toHaveBeenCalledWith(job.jobId);
      expect(options.onUnavailable).toHaveBeenCalledTimes(expected==='INBOX'?1:0);
    }
  });

  it('does not block or replace the screen for slow/offline confirmation and drops a former owner result',async()=>{
    let finish!: (value:any)=>void;
    const options=render({readJob:vi.fn(()=>new Promise<any>(resolve=>{finish=resolve;}))});
    await waitForListenerInstall(); notifications.respond(response()); await flush();
    expect(options.onResolved).not.toHaveBeenCalled(); expect(options.onUnavailable).not.toHaveBeenCalled();
    render({...options,principalEpoch:2});
    finish({kind:'success',value:{...hybridFixtureJob,completion:savedCompletion},serverTimeMs:0}); await flush();
    expect(options.onAppEntry).not.toHaveBeenCalled(); expect(options.onResolved).not.toHaveBeenCalled();
    notifications.respond(response('offline')); await flush();
    finish({kind:'transport',outcomeUnknown:false}); await flush();
    expect(options.onUnavailable).not.toHaveBeenCalled();
  });

  it('checks exact fresh epoch before dispatching a saved push and refreshes saved arrivals without routing', async()=>{
    const savedPayload={...payload,schemaVersion:'native-extraction-notification.v2',type:'EXTRACTION_SAVED',aps:{...payload.aps,alert:{title:'도토링크',body:'추출완료! 장소가 자동으로 저장되었어요!'}}};
    const options=render({resolve:vi.fn(async()=>({kind:'success' as const,value:{schemaVersion:'native-notification-resolution.v3' as const,jobId:hybridFixtureJob.jobId,profile:'NAVER_V1' as const,dataEpoch:hybridFixtureJob.dataEpoch,completion:savedCompletion,target:'APP_ENTRY' as const},serverTimeMs:0})),readJob:vi.fn(async()=>({kind:'success' as const,value:{...hybridFixtureJob,dataEpoch:'different',completion:savedCompletion} as any,serverTimeMs:0}))});
    await waitForListenerInstall(); notifications.respond(response('saved',savedPayload as any)); await flush();
    expect(options.onAppEntry).not.toHaveBeenCalled(); expect(options.onResolved).not.toHaveBeenCalled();
    notifications.arrive(response('arrival',savedPayload as any).notification);
    expect(options.onArrival).toHaveBeenCalledOnce(); expect(options.onResolved).not.toHaveBeenCalled();
  });

  it.each(['cold', 'warm'] as const)('resolves a branded processing tap on %s entry without treating the hint as server state', async entry => {
    const processing = {...payload, type: 'EXTRACTION_PROCESSING', aps: {...payload.aps, alert: {title: '도토링크', body: '추출 진행 중이에요. 완료되면 알려드릴게요.'}}};
    if (entry === 'cold') notifications.getLastNotificationResponseAsync.mockResolvedValue(response('processing', processing));
    const options = render(); await waitForListenerInstall();
    if (entry === 'warm') notifications.respond(response('processing', processing));
    await vi.waitFor(() => expect(options.onResolved).toHaveBeenCalledOnce());
    expect(options.resolve).toHaveBeenCalledExactlyOnceWith(payload.resumeId, expect.any(AbortSignal));
  });

  it('holds a cold notification locator until authentication recovery succeeds', async () => {
    notifications.setLast(response());
    notifications.getLastNotificationResponseAsync.mockResolvedValue(response());
    const resolve = vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'native-notification-resolution.v1' as const,
        jobId: '8d959f5c-e07b-45ca-a549-0818e653639a',
      },
      serverTimeMs: Date.parse('2026-09-15T00:00:00Z'),
    }));
    const onResolved = vi.fn();
    render({ authenticated: false, resolve, onResolved });
    await waitForListenerInstall();
    expect(resolve).not.toHaveBeenCalled();

    render({ authenticated: true, resolve, onResolved });
    await vi.waitFor(() => expect(resolve).toHaveBeenCalledOnce());
    expect(resolve).toHaveBeenCalledOnce();
    expect(resolve).toHaveBeenCalledWith(payload.resumeId, expect.any(AbortSignal));
    await vi.waitFor(() => expect(onResolved).toHaveBeenCalledWith('8d959f5c-e07b-45ca-a549-0818e653639a'));
  });

  it('does not replay the prior account notification after a principal switch', async () => {
    notifications.setLast(response());
    notifications.getLastNotificationResponseAsync.mockResolvedValue(response());
    const resolve = vi.fn(async () => ({
      kind: 'problem' as const,
      problem: {
        type: 'https://pinpop.example/problems/extraction-job' as const,
        title: 'Extraction job request failed' as const,
        status: 404,
        code: 'NOT_FOUND' as const,
        retryable: false,
      },
      serverTimeMs: Date.parse('2026-09-15T00:00:00Z'),
    }));
    render({ principalEpoch: 1, resolve });
    await vi.waitFor(() => expect(resolve).toHaveBeenCalledOnce());

    render({ principalEpoch: 2, resolve });
    await waitForListenerInstall();
    expect(resolve).toHaveBeenCalledOnce();
  });

  it.each(['cold', 'warm'] as const)(
    'holds a %s tap until foreground session restoration is ready',
    async (entry) => {
      if (entry === 'cold')
        notifications.getLastNotificationResponseAsync.mockResolvedValue(response());
      const options = render({ ready: false });
      await waitForListenerInstall();
      if (entry === 'warm') notifications.respond(response());
      await flush();
      expect(options.resolve).not.toHaveBeenCalled();
      expect(options.onUnavailable).not.toHaveBeenCalled();
      render({ ...options, ready: true });
      await flush();
      expect(options.resolve).toHaveBeenCalledOnce();
      expect(options.onResolved).toHaveBeenCalledOnce();
    },
  );

  it('retains an interrupted resolver for foreground recovery but never routes its late result', async () => {
    const resolved = {
      kind: 'success',
      value: { schemaVersion: 'native-notification-resolution.v1', jobId: 'job' },
      serverTimeMs: 0,
    } as const;
    let complete!: (value: typeof resolved) => void;
    const options = render({
      ready: true,
      resolve: vi.fn(
        () =>
          new Promise<typeof resolved>((resolve) => {
            complete = resolve;
          }),
      ),
    });
    await waitForListenerInstall();
    notifications.respond(response());
    const oldComplete = complete;
    render({ ...options, ready: false, bindingEpoch: 2 });
    oldComplete(resolved);
    await flush();
    expect(options.onResolved).not.toHaveBeenCalled();
    render({ ...options, ready: true, bindingEpoch: 2 });
    complete(resolved);
    await flush();
    expect(options.resolve).toHaveBeenCalledTimes(2);
    expect(options.onResolved).toHaveBeenCalledExactlyOnceWith('job');
  });

  it('ignores a stale cold read and queued listeners before deduping the current response', async () => {
    let oldComplete!: (value: ReturnType<typeof response>) => void;
    let currentComplete!: (value: ReturnType<typeof response>) => void;
    notifications.getLastNotificationResponseAsync
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            oldComplete = resolve;
          }),
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            currentComplete = resolve;
          }),
      );
    const options = render({ ready: false });
    await waitForListenerInstall();
    const oldResponseListener =
      notifications.addNotificationResponseReceivedListener.mock.calls[0]![0];
    const oldArrivalListener = notifications.addNotificationReceivedListener.mock.calls[0]![0];
    render({ ...options, ready: true, bindingEpoch: 2 });
    await vi.waitFor(() =>
      expect(notifications.getLastNotificationResponseAsync).toHaveBeenCalledTimes(2),
    );
    oldComplete(response());
    oldResponseListener(response());
    oldArrivalListener(notification());
    await flush();
    expect(options.resolve).not.toHaveBeenCalled();
    expect(options.onArrival).not.toHaveBeenCalled();
    currentComplete(response());
    await flush();
    expect(options.resolve).toHaveBeenCalledOnce();
    expect(options.onResolved).toHaveBeenCalledOnce();
  });

  it.each(['identity', 'logout'] as const)(
    'discards a pending tap on %s change, not on a lease renewal',
    async (change) => {
      const options = render({ ready: false });
      await waitForListenerInstall();
      notifications.respond(response());
      render({ ...options, ready: false, bindingEpoch: 2 });
      render({
        ...options,
        ready: false,
        bindingEpoch: 2,
        ...(change === 'identity' ? { principalEpoch: 2 } : { authenticated: false }),
      });
      render({ ...options, ready: true, bindingEpoch: 2, principalEpoch: 2 });
      await flush();
      expect(options.resolve).not.toHaveBeenCalled();
      expect(options.onResolved).not.toHaveBeenCalled();
    },
  );

  it('preserves the current screen for an expired locator without a fresh Job',async()=>{
    const options=render({resolve:vi.fn(async()=>({kind:'problem' as const,problem:{code:'NOT_FOUND',retryable:false} as any,serverTimeMs:0}))});
    await waitForListenerInstall(); notifications.respond(response()); await flush();
    expect(options.onUnavailable).not.toHaveBeenCalled(); expect(options.onResolved).not.toHaveBeenCalled(); expect(options.readJob).not.toHaveBeenCalled();
  });

  it('preserves the current screen after a resolver network rejection', async () => {
    const options = render({
      resolve: vi.fn(async () => {
        throw new Error('network');
      }),
    });
    await waitForListenerInstall();
    notifications.respond(response());
    await flush();
    expect(options.onUnavailable).not.toHaveBeenCalled();
    expect(options.onResolved).not.toHaveBeenCalled();
  });

  it('coalesces warm response duplicates and refreshes only on strict push arrival', async () => {
    const resolve = vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'native-notification-resolution.v1' as const,
        jobId: '8d959f5c-e07b-45ca-a549-0818e653639a',
      },
      serverTimeMs: Date.parse('2026-09-15T00:00:00Z'),
    }));
    const onResolved = vi.fn();
    const onArrival = vi.fn();
    render({ resolve, onResolved, onArrival });
    await waitForListenerInstall();

    notifications.respond(response());
    notifications.respond(response());
    notifications.arrive(notification('arrival-valid'));
    notifications.arrive({
      request: {
        identifier: 'arrival-invalid',
        trigger: { type: 'push', payload: { ...payload, jobId: 'private' } },
      },
    });
    await flush();

    expect(resolve).toHaveBeenCalledOnce();
    expect(onResolved).toHaveBeenCalledOnce();
    expect(onArrival).toHaveBeenCalledOnce();
  });
});
