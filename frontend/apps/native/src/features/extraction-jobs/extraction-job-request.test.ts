import {NativeTikTokCreateJournal} from './tiktok-create-journal';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativeExtractionJobRequester, NativeSocialSourceCapabilities, parseNativeRetryAfter } from './extraction-job-request';
import { notificationJob } from './extraction-job.test-fixtures';

const access = `pp_at_v1.${'A'.repeat(43)}`;
const job = '19500000-0000-4000-8000-000000000001';
const problem = {
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status: 401,
  code: 'AUTH_ACCESS_EXPIRED',
  retryable: true,
};
const requester = (fetch: typeof globalThis.fetch) =>
  new NativeExtractionJobRequester({
    apiOrigin: 'https://api.pinpop.test',
    fetch,
  });
afterEach(() => vi.useRealTimers());

describe('extraction HTTP exchange boundary', () => {
  it.each([false, true])(
    'uses exact progress opt-in with strict legacy compatibility (wrapper=%s)',
    async (wrapper) => {
      const value = notificationJob({ jobId: job, expiresAt: '2026-09-17T12:00:00Z' });
      const body = wrapper
        ? { schemaVersion: 'extraction-job-progress.v1', job: value, stage: 'COMPLETE' }
        : value;
      const fetch = vi.fn().mockResolvedValue(
        new Response(JSON.stringify(body), {
          headers: {
            'Content-Type': 'application/json',
            'PinPop-Server-Time': '2026-09-18T00:00:00Z',
          },
        }),
      );
      const result = await requester(fetch).progress(access, job);
      expect(result).toMatchObject({ kind: 'success', value: { job: value, stage: 'COMPLETE' } });
      expect(fetch.mock.calls[0]![1].headers).toMatchObject({
        'X-PinPop-Extraction-Progress': 'stages-v1',
      });
    },
  );

  it.each([false, true])('binds a restriction to a validated v3 single status or progress body (progress=%s)', async progress => {
    const value = {...notificationJob({jobId:job, status:'FAILED', failureCode:'SOURCE_UNAVAILABLE', candidateCount:null,
      retryable:false, expiresAt:'2026-09-17T12:00:00Z'}),schemaVersion:'extraction-job.v2',profile:'NAVER_V1',
      dataEpoch:'19500000-0000-4000-8000-000000000020', failureDiagnostic:null};
    const body = progress ? {schemaVersion:'extraction-job-progress.v2',profile:value.profile,dataEpoch:value.dataEpoch,job:value,stage:'TERMINAL'} : value;
    const beforeExpiry = '2026-09-16T12:02:00Z';
    for (const [id, header, serverTime, expected] of [
        [job, 'INSTAGRAM_AGE_RESTRICTED', beforeExpiry, true],
        [job, 'UNKNOWN', beforeExpiry, false],
        ['19500000-0000-4000-8000-000000000099', 'INSTAGRAM_AGE_RESTRICTED', beforeExpiry, false],
        [job, 'INSTAGRAM_AGE_RESTRICTED', value.expiresAt, false],
    ] as const) {
      const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify(body),{headers:{'Content-Type':'application/json',
        'PinPop-Server-Time':serverTime,'PinPop-Source-Restriction':header}}));
      const api = new NativeExtractionJobRequester({apiOrigin:'https://api.pinpop.test',placeProfile:'NAVER_V1',fetch});
      const result = progress ? await api.progress(access,id) : await api.get(access,id);
      expect(result.kind).toBe('success');
      expect(result.kind === 'success' && result.instagramAgeRestricted === true).toBe(expected);
    }
  });

  it('caps the entire progress response at 8KiB including wrapper and rejects mismatched schema', async () => {
    for (const body of [
      JSON.stringify({
        schemaVersion: 'extraction-job-progress.v1',
        job: notificationJob({ jobId: job }),
        stage: 'UNKNOWN',
      }),
      ' '.repeat(8193) + JSON.stringify(notificationJob({ jobId: job })),
    ]) {
      const fetch = vi.fn().mockResolvedValue(
        new Response(body, {
          headers: {
            'Content-Type': 'application/json',
            'PinPop-Server-Time': '2026-09-18T00:00:00Z',
          },
        }),
      );
      expect(await requester(fetch).progress(access, job)).toEqual({ kind: 'invalid-response' });
    }
  });
  it.each(['application/problem+json', 'application/problem+json;charset=UTF-8'])(
    'recognizes clockless Auth rejection (%s) without inventing a server anchor',
    async (type) => {
      const result = await requester(
        vi.fn().mockResolvedValue(
          new Response(JSON.stringify(problem), {
            status: 401,
            headers: { 'Content-Type': type },
          }),
        ),
      ).get(access, job);
      expect(result).toEqual({ kind: 'auth-problem', problem });
    },
  );

  it('still rejects a feature success without the feature clock', async () => {
    expect(
      await requester(
        vi.fn().mockResolvedValue(
          new Response('{}', {
            headers: { 'Content-Type': 'application/json' },
          }),
        ),
      ).get(access, job),
    ).toEqual({ kind: 'invalid-response' });
  });

  it.each([false, true])(
    'bounds a stalled body after headers (external abort=%s)',
    async (external) => {
      vi.useFakeTimers();
      const cancel = vi.fn();
      const body = new ReadableStream<Uint8Array>({ cancel });
      let signal: AbortSignal | undefined;
      const fetch = vi.fn().mockImplementation(async (_url, init) => {
        signal = init.signal;
        return new Response(body, { headers: { 'Content-Type': 'application/json' } });
      });
      const controller = new AbortController();
      const result = requester(fetch).get(access, job, controller.signal);
      await vi.advanceTimersByTimeAsync(0);
      expect(vi.getTimerCount()).toBe(1);
      if (external) controller.abort();
      else await vi.advanceTimersByTimeAsync(8000);
      expect(await result).toEqual({ kind: 'transport', outcomeUnknown: false });
      expect(signal?.aborted).toBe(true);
      expect(cancel).toHaveBeenCalled();
      expect(vi.getTimerCount()).toBe(0);
    },
  );

  it('also bounds RN arrayBuffer fallback and reports unknown mutation outcome', async () => {
    vi.useFakeTimers();
    const response = {
      status: 204,
      ok: true,
      redirected: false,
      url: '',
      body: null,
      headers: new Headers({ 'PinPop-Server-Time': '2026-09-18T00:00:00Z' }),
      arrayBuffer: () => new Promise<ArrayBuffer>(() => undefined),
    };
    const result = requester(vi.fn().mockResolvedValue(response)).dismiss(access, job);
    await vi.advanceTimersByTimeAsync(8000);
    expect(await result).toEqual({ kind: 'transport', outcomeUnknown: true });
  });
});

describe('native retry scheduling metadata', () => {
  const serverTime = Date.parse('2026-11-02T12:00:00Z');
  it.each([[null, undefined], ['12', 12_000], ['Mon, 02 Nov 2026 12:00:30 GMT', 30_000],
    ['0', null], ['3601', null], ['tomorrow', null], ['Mon, 02 Nov 2026 11:59:00 GMT', null],
    ['Tue, 02 Nov 2026 12:00:30 GMT', null]] as const)('validates Retry-After %s using server time', (header, expected) => {
    expect(parseNativeRetryAfter(header, serverTime)).toBe(expected);
  });
});

describe('YouTube admission and private replay', () => {
  const origin = 'https://api.pinpop.test';
  const epoch = '19500000-0000-4000-8000-000000000020';
  const input = {url: 'https://youtu.be/DemoPlace3X?t=10',
    clientRequestId: '19500000-0000-4000-8000-000000000002', deviceRegistrationId: null, completionMode: 'MANUAL' as const};
  const cap = (state: 'OLD' | 'ENABLED' | 'DISABLED') => new Response(JSON.stringify(state === 'OLD'
    ? {schemaVersion: 'extraction-source-capabilities.v1', tiktokAdmission: 'ENABLED'}
    : {schemaVersion: 'extraction-source-capabilities.v2', tiktokAdmission: 'DISABLED', youtubeAdmission: state}),
  {headers: {'Content-Type': 'application/json', 'Cache-Control': 'no-store',
    ...(state === 'OLD' ? {} : {'X-PinPop-Source-Contract': 'social-v2'})}});

  it('negotiates only public capability, preserves the submitted body, and replays an uncertain request under OFF for its owner only', async () => {
    const stored = new Map<string, string>();
    const vault = {read: async (key: string) => stored.get(key) ?? null,
      write: async (key: string, value: string) => {stored.set(key, value);},
      remove: async (key: string) => {stored.delete(key);}};
    const send = vi.fn().mockRejectedValueOnce(new Error('lost response')).mockResolvedValueOnce(new Response(
      JSON.stringify({...notificationJob({jobId: job, expiresAt: '2026-09-17T12:00:00Z'}),
        schemaVersion: 'extraction-job.v2', profile: 'NAVER_V1', dataEpoch: epoch, failureDiagnostic: null}),
      {headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-09-16T12:02:00Z',
        'X-PinPop-Source-Contract': 'social-v2'}}));
    const checks = vi.fn().mockImplementationOnce(() => Promise.resolve(cap('OLD')))
      .mockImplementationOnce(() => Promise.resolve(cap('DISABLED')))
      .mockImplementationOnce(() => Promise.resolve(cap('ENABLED')))
      .mockImplementationOnce(() => Promise.resolve(cap('DISABLED')));
    const make = () => new NativeExtractionJobRequester({apiOrigin: origin, placeProfile: 'NAVER_V1', fetch: send,
      socialCapabilities: new NativeSocialSourceCapabilities(origin, checks),
      youtubeCreateJournal: new NativeTikTokCreateJournal(vault, async scope => scope, () => 100, 'social-v2')});
    const owner = {epoch, current: () => true, owner: async () => '19500000-0000-4000-8000-000000000021'};
    const other = {...owner, owner: async () => '19500000-0000-4000-8000-000000000022'};
    const blocked = {kind: 'producer-disabled', source: 'YOUTUBE'};
    expect(await make().create(access, input, undefined, owner)).toEqual(blocked);
    expect(await make().create(access, input, undefined, owner)).toEqual(blocked);
    expect(send).not.toHaveBeenCalled();
    expect(await make().create(access, input, undefined, owner)).toEqual({kind: 'transport', outcomeUnknown: true});
    const off = make();
    expect(await off.create(access, input, undefined, other)).toEqual(blocked);
    expect(await off.create(access, input, undefined, {...owner, current: () => false})).toEqual({kind: 'transport', outcomeUnknown: false});
    expect(await off.create(access, {...input, clientRequestId: job, completionMode: 'HYBRID'}, undefined, owner))
      .toMatchObject({kind: 'success', sourceContract: 'social-v2', value: {jobId: job}});
    expect(send).toHaveBeenCalledTimes(2);
    expect(send.mock.calls[1]![1].body).toBe(send.mock.calls[0]![1].body);
    expect(JSON.parse(send.mock.calls[1]![1].body).url).toBe(input.url);
    expect(send.mock.calls[1]![1].headers).toMatchObject({'X-PinPop-Source-Contract': 'social-v2', 'X-PinPop-Place-Contract': 'neutral-v2'});
    expect(send.mock.calls[1]![1].headers).not.toHaveProperty('X-PinPop-Extraction-Completion');
    expect(stored.size).toBe(0);
    for (const [, options] of checks.mock.calls) {
      expect(options.headers).not.toHaveProperty('Authorization');
      expect(options.credentials).toBe('omit');
    }
  });
});

describe('TikTok admission across the same installed build', () => {
  const input = {
    url: 'https://m.tiktok.com/@pinpop/photo/12345/?share=1',
    clientRequestId: '19500000-0000-4000-8000-000000000002',
    deviceRegistrationId: null,
  };
  const capability = (state: 'ENABLED' | 'DISABLED') => new Response(
    JSON.stringify({schemaVersion: 'extraction-source-capabilities.v1', tiktokAdmission: state}),
    {headers: {'Content-Type': 'application/json', 'Cache-Control': 'no-store'}},
  );

  it('opens only on a current ON response and invalidates it on a server rejection', async () => {
    const cap = vi.fn()
      .mockResolvedValueOnce(new Response(null, {status: 404}))
      .mockResolvedValueOnce(capability('DISABLED'))
      .mockResolvedValueOnce(capability('ENABLED'))
      .mockResolvedValueOnce(capability('DISABLED'));
    const send = vi.fn().mockImplementation(() => Promise.resolve(new Response(JSON.stringify({
      type: 'https://pinpop.example/problems/extraction-job',
      title: 'Extraction job request failed',
      status: 409, code: 'TIKTOK_ADMISSION_DISABLED', retryable: false,
    }), {status: 409, headers: {
      'Content-Type': 'application/problem+json', 'PinPop-Server-Time': '2026-09-18T00:00:00Z',
    }})));
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    for (let i = 0; i < 2; i++) {
      expect(await api.create(access, input)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    }
    expect(send).not.toHaveBeenCalled();
    api.refreshTikTokAdmission();
    expect(await api.create(access, input)).toMatchObject({kind: 'problem', problem: {code: 'TIKTOK_ADMISSION_DISABLED'}});
    expect(send).toHaveBeenCalledTimes(1);
    expect(JSON.parse(send.mock.calls[0]![1].body)).toEqual({...input, url: 'https://www.tiktok.com/@pinpop/photo/12345'});
    expect(send.mock.calls[0]![1].headers).toMatchObject({
      'X-PinPop-Place-Contract': 'neutral-v2', 'X-PinPop-Source-Contract': 'tiktok-v1',
    });
    expect(await api.create(access, input)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(send).toHaveBeenCalledTimes(1);
    for (const [target, request] of cap.mock.calls) {
      expect(target).toBe('https://api.pinpop.test/api/v3/extraction-source-capabilities');
      expect(request).toMatchObject({method: 'GET', credentials: 'omit', redirect: 'error'});
      expect(request.headers).not.toHaveProperty('Authorization');
    }
  });

  it('accepts an opted-in job with the existing receipt schema and expires the ON cache', async () => {
    const perf = vi.spyOn(performance, 'now').mockReturnValue(100);
    const cap = vi.fn().mockResolvedValueOnce(capability('ENABLED')).mockResolvedValueOnce(capability('DISABLED'));
    const body = { ...notificationJob({jobId: job, expiresAt: '2026-09-17T12:00:00Z'}), schemaVersion: 'extraction-job.v2',
      profile: 'NAVER_V1', dataEpoch: '19500000-0000-4000-8000-000000000020', failureDiagnostic: null };
    const send = vi.fn().mockImplementation(() => Promise.resolve(new Response(JSON.stringify(body), {
      status: 202, headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-09-18T00:00:00Z',
        'X-PinPop-Source-Contract': 'tiktok-v1'},
    })));
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    try {
      expect(await api.create(access, {...input, completionMode: 'MANUAL'})).toMatchObject({kind: 'success', value: body});
      perf.mockReturnValue(60_099);
      expect(await api.create(access, {...input, completionMode: 'MANUAL'})).toMatchObject({kind: 'success', value: body});
      expect(cap).toHaveBeenCalledTimes(1);
      perf.mockReturnValue(60_100);
      expect(await api.create(access, input)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
      expect(cap).toHaveBeenCalledTimes(2);
      expect(send).toHaveBeenCalledTimes(2);
    } finally {
      perf.mockRestore();
    }
  });

  it.each(['malformed', 'oversize', 'offline', 'timeout'] as const)('never submits when the capability is %s', async failure => {
    vi.useFakeTimers();
    const send = vi.fn();
    const cap = vi.fn().mockImplementation(async () => {
      if (failure === 'offline') throw new Error('offline');
      if (failure === 'timeout') return await new Promise<Response>(() => {});
      return new Response(failure === 'oversize' ? ' '.repeat(1_025) : '{}', {
        headers: {'Content-Type': 'application/json', 'Cache-Control': 'no-store'},
      });
    });
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    const result = api.create(access, input);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(await result).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(cap).toHaveBeenCalledTimes(1);
    expect(send).not.toHaveBeenCalled();
  });

  it('fences an unclassified retry while OFF and preserves the header of an uncertain dispatch', async () => {
    const cap = vi.fn()
      .mockResolvedValueOnce(capability('ENABLED'))
      .mockResolvedValueOnce(capability('DISABLED'))
      .mockResolvedValueOnce(capability('DISABLED'));
    const send = vi.fn().mockRejectedValue(new Error('connection lost'));
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    expect(await api.retry(access, job, input)).toEqual({kind: 'transport', outcomeUnknown: true});
    api.refreshTikTokAdmission();
    expect(await api.retry(access, job, input)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(send).toHaveBeenCalledTimes(1);
    expect(send.mock.calls[0]![1].headers).toHaveProperty('X-PinPop-Source-Contract', 'tiktok-v1');
    await api.retry(access, job, {...input, clientRequestId: '19500000-0000-4000-8000-000000000003'});
    expect(send).toHaveBeenCalledTimes(2);
    expect(send.mock.calls[1]![1].headers).not.toHaveProperty('X-PinPop-Source-Contract');
  });

  it('reopens the same frozen body, key, and selector after restart without sharing it across accounts on the same epoch', async () => {
    const stored = new Map<string, string>();
    let now = 100;
    const store = {read: async (key: string) => stored.get(key) ?? null,
      write: async (key: string, value: string) => {stored.set(key, value);},
      remove: async (key: string) => {stored.delete(key);}};
    const send = vi.fn().mockRejectedValue(new Error('response lost after dispatch'));
    const make = (on: boolean) => new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send,
      capabilityFetch: vi.fn().mockResolvedValue(capability(on ? 'ENABLED' : 'DISABLED')),
      tiktokCreateJournal: new NativeTikTokCreateJournal(store, async epoch => 'pinpop.tiktok.test.' + epoch, () => now),
    });
    const owner = {epoch: '19500000-0000-4000-8000-000000000020', current: () => true,
      owner: async () => '19500000-0000-4000-8000-000000000021'};
    const other = {...owner, owner: async () => '19500000-0000-4000-8000-000000000022'};
    const differentKey = {...input, clientRequestId: '19500000-0000-4000-8000-000000000004'};
    expect(await make(true).create(access, input, undefined, owner)).toEqual({kind: 'transport', outcomeUnknown: true});
    expect(await make(false).create(access, differentKey, undefined, owner)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(send).toHaveBeenCalledTimes(1);
    await make(true).create(access, differentKey, undefined, other);
    now += 36 * 60 * 60_000;
    await make(true).create(access, {...differentKey, completionMode: 'MANUAL'}, undefined, owner);
    const wire = send.mock.calls.map(([, init]) => init.body);
    expect(JSON.parse(wire[1]!).clientRequestId).toBe(differentKey.clientRequestId);
    expect(wire[2]).toBe(wire[0]);
    expect(send.mock.calls[2]![1].headers).toMatchObject({
      'X-PinPop-Source-Contract': 'tiktok-v1', 'X-PinPop-Extraction-Completion': 'hybrid-v1',
    });
  });

  it('never uses a prior ON generation after waiting for durable storage', async () => {
    let stored: string | null = null;
    let storageWritten!: () => void;
    const persisted = new Promise<void>(resolve => {storageWritten = resolve;});
    let finishWrite!: () => void;
    const store = {read: async () => stored, write: (_key: string, value: string) => new Promise<void>(resolve => {
      stored = value;
      finishWrite = resolve;
      storageWritten();
    }), remove: async () => {stored = null;}};
    const send = vi.fn();
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send,
      capabilityFetch: vi.fn().mockResolvedValue(capability('ENABLED')),
      tiktokCreateJournal: new NativeTikTokCreateJournal(store, async () => 'pinpop.tiktok.test'),
    });
    const create = api.create(access, input, undefined,
      {epoch: '19500000-0000-4000-8000-000000000020', current: () => true,
        owner: async () => '19500000-0000-4000-8000-000000000021'});
    await persisted;
    api.suspendTikTokAdmission();
    finishWrite();
    expect(await create).toEqual({kind: 'transport', outcomeUnknown: false});
    expect(send).not.toHaveBeenCalled();
  });

  it.each(['create', 'retry'] as const)('rechecks the account after a delayed capability before %s', async action => {
    let complete!: (response: Response) => void;
    let owned = true;
    const send = vi.fn();
    const cap = vi.fn().mockImplementation(() => new Promise<Response>(resolve => {complete = resolve;}));
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    const current = () => owned;
    const pending = action === 'create'
      ? api.create(access, input, undefined, {epoch: null, current})
      : api.retry(access, job, input, undefined, current);
    owned = false;
    complete(capability('ENABLED'));
    expect(await pending).toEqual({kind: 'transport', outcomeUnknown: false});
    expect(send).not.toHaveBeenCalled();
  });

  it('discards an aborted foreground read even if the older request resolves ON', async () => {
    let complete!: (response: Response) => void;
    const cap = vi.fn()
      .mockImplementationOnce(() => new Promise<Response>(resolve => {complete = resolve;}))
      .mockResolvedValueOnce(capability('DISABLED'));
    const send = vi.fn();
    const api = new NativeExtractionJobRequester({
      apiOrigin: 'https://api.pinpop.test', placeProfile: 'NAVER_V1', fetch: send, capabilityFetch: cap,
    });
    const older = api.create(access, input);
    api.refreshTikTokAdmission();
    complete(capability('ENABLED'));
    expect(await older).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(await api.create(access, input)).toEqual({kind: 'producer-disabled', source: 'TIKTOK'});
    expect(send).not.toHaveBeenCalled();
  });
});
