import { afterEach, describe, expect, it, vi } from 'vitest';

import type { AuthenticatedAccount } from '@pinpop/shared';

import {
  AuthApi,
  AuthApiFailure,
  AuthApiTimeoutFailure,
  AuthCsrfCookieFailure,
} from './auth-api';
import {
  AUTH_REFRESH_STORAGE_KEY,
  AuthRefreshCoordinator,
  createBrowserRefreshCoordinator,
  createRefreshRequestId,
  isRefreshMessage,
  parseRefreshRecord,
  type RefreshCoordinatorEnvironment,
  type AuthRefreshRecord,
} from './refresh-coordinator';

afterEach(() => {
  vi.unstubAllGlobals();
});

const ACCOUNT: AuthenticatedAccount = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
};

const accessMissing = () =>
  new AuthApiFailure('problem', {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status: 401,
    code: 'AUTH_ACCESS_MISSING',
    retryable: true,
  });

const transportFailure = () => new AuthApiFailure('transport');

const observedTransportFailure = (retryAfterSeconds: number | null = null) =>
  new AuthApiFailure('transport', null, retryAfterSeconds, 'observed-response');

const authProblem = (
  code: 'AUTH_REFRESH_IN_PROGRESS' | 'AUTH_CSRF_INVALID',
  status: number,
  retryable: boolean,
) =>
  new AuthApiFailure('problem', {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status,
    code,
    retryable,
  });

function memoryEnvironment(now = 1_000): {
  readonly environment: RefreshCoordinatorEnvironment;
  readonly values: Map<string, string>;
  readonly messages: unknown[];
} {
  const values = new Map<string, string>();
  const messages: unknown[] = [];
  return {
    values,
    messages,
    environment: {
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: {
        request: async (_name, _options, callback) => callback(),
      },
      electionMutex: serialElectionMutex(),
      channel: () => ({
        postMessage: (message) => void messages.push(message),
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
        close: () => undefined,
      }),
      now: () => now,
      randomBytes: (length) => Uint8Array.from({ length }, (_, index) => index),
      delay: async () => undefined,
    },
  };
}

function serialElectionMutex(): NonNullable<RefreshCoordinatorEnvironment['electionMutex']> {
  let tail = Promise.resolve();
  return {
    run<T>(criticalSection: () => T): Promise<T> {
      const result = tail.then(criticalSection);
      tail = result.then(
        () => undefined,
        () => undefined,
      );
      return result;
    },
  };
}

describe('refresh coordination contract', () => {
  it('creates canonical 128-bit non-secret request IDs', () => {
    expect(createRefreshRequestId((length) => new Uint8Array(length))).toBe(
      'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
    );
  });

  it('accepts only the exact storage and channel shapes', () => {
    expect(
      parseRefreshRecord(
        JSON.stringify({
          requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
          startedAt: 1,
          leaseUntil: 2,
        }),
      ),
    ).not.toBeNull();
    expect(
      parseRefreshRecord(
        JSON.stringify({
          requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
          startedAt: 1,
          leaseUntil: 2,
          token: 'forbidden',
        }),
      ),
    ).toBeNull();
    expect(isRefreshMessage({ type: 'refresh-started', timestamp: 1 })).toBe(true);
    expect(isRefreshMessage({ type: 'refresh-started', timestamp: 1, userId: 'x' })).toBe(false);
  });

  it('uses one tab-local promise and clears the record only after success', async () => {
    const { environment, values, messages } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    const first = coordinator.recover();
    const second = coordinator.recover();
    expect(first).toBe(second);
    await expect(first).resolves.toEqual(ACCOUNT);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
    expect(messages).toEqual([
      { type: 'refresh-started', timestamp: 1_000 },
      { type: 'refresh-finished', timestamp: 1_000 },
    ]);
  });

  it('probes and retries a plain outcome-unknown failure once with the same request ID', async () => {
    const { environment, values } = memoryEnvironment(40_000);
    values.set(
      AUTH_REFRESH_STORAGE_KEY,
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    );
    const requestIds: string[] = [];
    const failures = [transportFailure(), transportFailure()];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        throw failures[requestIds.length - 1];
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).rejects.toBe(failures[1]);
    expect(requestIds).toEqual([
      'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
      'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
    ]);
    expect(api.me).toHaveBeenCalledTimes(3);
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)?.requestId).toBe(
      'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
    );
  });

  it('takes over a frozen wall-clock lease after one wait with the same request ID', async () => {
    const { environment, values } = memoryEnvironment();
    let waits = 0;
    values.set(
      AUTH_REFRESH_STORAGE_KEY,
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 100_000,
        leaseUntil: 105_000,
      }),
    );
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: null,
      electionMutex: null,
      now: () => 100_001,
      delay: async () => {
        waits += 1;
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(waits).toBe(1);
    expect(api.me).toHaveBeenCalledTimes(2);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.refresh).toHaveBeenCalledWith('pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA');
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('rebases every dispatch renewal after clock rollback and preserves the same request ID', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 100_000;
    const requestIds: string[] = [];
    const api = {
      me: vi.fn(async () => {
        now = 90_000;
        throw accessMissing();
      }),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        if (requestIds.length === 1) throw transportFailure();
        return ACCOUNT;
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);
    expect(requestIds).toEqual([
      'pp_rq_v1.AAECAwQFBgcICQoLDA0ODw',
      'pp_rq_v1.AAECAwQFBgcICQoLDA0ODw',
    ]);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('uses one captured clock when expiring an unresolved generation', async () => {
    const { environment, values } = memoryEnvironment();
    values.set(
      AUTH_REFRESH_STORAGE_KEY,
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 10_000,
        leaseUntil: 10_000,
      }),
    );
    const clock = [50_000, 50_000, 50_000, 50_000, 5_000];
    let clockReads = 0;
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockRejectedValue(observedTransportFailure()),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => clock[Math.min(clockReads++, clock.length - 1)] ?? 5_000,
    });

    await expect(coordinator.recover()).rejects.toMatchObject({ kind: 'transport' });

    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)).toEqual({
      requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
      startedAt: 10_000,
      leaseUntil: 50_000,
    });
    expect(clockReads).toBe(4);
  });

  it('uses a finite response-unknown successor in the same recovery', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 1_000;
    let successorApplied = false;
    const api = {
      me: vi.fn(async () => {
        if (successorApplied) return ACCOUNT;
        throw accessMissing();
      }),
      refresh: vi.fn(async () => {
        successorApplied = true;
        throw transportFailure();
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: null,
      electionMutex: serialElectionMutex(),
      now: () => now,
      delay: async (milliseconds) => {
        now += milliseconds;
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.me).toHaveBeenCalledTimes(2);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('preserves the request ID when the successor probe is also unavailable', async () => {
    const { environment, values } = memoryEnvironment();
    const probeFailure = transportFailure();
    const api = {
      me: vi
        .fn()
        .mockRejectedValueOnce(accessMissing())
        .mockRejectedValueOnce(probeFailure),
      refresh: vi.fn().mockRejectedValue(transportFailure()),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).rejects.toBe(probeFailure);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.me).toHaveBeenCalledTimes(2);
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)?.requestId).toMatch(
      /^pp_rq_v1\./,
    );
  });

  it('probes a successor after an actual 200 mid-body refresh failure', async () => {
    const { environment, values } = memoryEnvironment();
    let successorApplied = false;
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const path = typeof input === 'string' ? input : input.toString();
      if (path === '/api/v1/auth/me') {
        if (successorApplied) {
          return new Response(JSON.stringify(ACCOUNT), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          });
        }
        return new Response(JSON.stringify(accessMissing().problem), {
          status: 401,
          headers: { 'Content-Type': 'application/problem+json' },
        });
      }
      if (path === '/api/v1/auth/session/refresh') {
        successorApplied = true;
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(new TextEncoder().encode('{"schemaVersion":"1"'));
            controller.error(new Error('finite-mid-body-reset'));
          },
        });
        return new Response(stream, {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        });
      }
      throw new Error(`unexpected auth request: ${path}`);
    });
    const api = new AuthApi({
      fetch: fetchMock,
      cookieHeader: () => `__Host-pinpop_csrf=${'A'.repeat(43)}`,
      origin: () => 'https://pinpop.example',
    });
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(fetchMock.mock.calls.map(([input]) => input)).toEqual([
      '/api/v1/auth/me',
      '/api/v1/auth/session/refresh',
      '/api/v1/auth/me',
    ]);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('does not let an early peer probe erase an active same-ID dispatch lease', async () => {
    const { environment, values } = memoryEnvironment();
    const active: AuthRefreshRecord = {
      requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
      startedAt: 1,
      leaseUntil: 6_000,
    };
    values.set(AUTH_REFRESH_STORAGE_KEY, JSON.stringify(active));
    const api = {
      me: vi.fn().mockResolvedValue(ACCOUNT),
      refresh: vi.fn(),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: null,
      electionMutex: serialElectionMutex(),
      // Models a refresh-finished broadcast that wakes this follower before
      // the observed active dispatch lease expires.
      delay: async () => undefined,
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).not.toHaveBeenCalled();
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)).toEqual(active);
  });

  it('clears the record and announces terminal only after a terminal server response', async () => {
    const { environment, values, messages } = memoryEnvironment();
    const terminal = new AuthApiFailure('problem', {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 401,
      code: 'AUTH_REFRESH_EXPIRED',
      retryable: false,
    });
    const coordinator = new AuthRefreshCoordinator(
      {
        me: vi.fn().mockRejectedValue(accessMissing()),
        refresh: vi.fn().mockRejectedValue(terminal),
      },
      environment,
    );

    await expect(coordinator.recover()).rejects.toBe(terminal);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
    expect(messages.at(-1)).toEqual({ type: 'session-terminal', timestamp: 1_000 });
  });

  it('preserves the request ID for non-cleaning non-retryable problems', async () => {
    const { environment, values, messages } = memoryEnvironment();
    const rejected = new AuthApiFailure('problem', {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 400,
      code: 'AUTH_REQUEST_INVALID',
      retryable: false,
    });
    const coordinator = new AuthRefreshCoordinator(
      {
        me: vi.fn().mockRejectedValue(accessMissing()),
        refresh: vi.fn().mockRejectedValue(rejected),
      },
      environment,
    );

    await expect(coordinator.recover()).rejects.toBe(rejected);
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)).not.toBeNull();
    expect(messages).toEqual([{ type: 'refresh-started', timestamp: 1_000 }]);
  });

  it('clears coordination state only after an explicit successful session end', () => {
    const { environment, values, messages } = memoryEnvironment();
    values.set(
      AUTH_REFRESH_STORAGE_KEY,
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    );
    const coordinator = new AuthRefreshCoordinator({ me: vi.fn(), refresh: vi.fn() }, environment);

    coordinator.sessionEnded();

    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
    expect(messages).toEqual([{ type: 'session-terminal', timestamp: 1_000 }]);
  });

  it('fails before refresh when the mandatory storage record cannot be written', async () => {
    const { environment } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      storage: {
        getItem: () => null,
        setItem: () => {
          throw new Error('storage disabled');
        },
        removeItem: () => undefined,
      },
    });

    await expect(coordinator.recover()).rejects.toMatchObject({ kind: 'transport' });
    expect(api.refresh).not.toHaveBeenCalled();
  });

  it('fails closed when a present Web Locks manager fails before entry', async () => {
    const { environment } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: {
        request: async () => {
          throw new Error('locks unavailable');
        },
      },
      electionMutex: serialElectionMutex(),
      channel: () => {
        throw new Error('channel unavailable');
      },
    });

    await expect(coordinator.recover()).rejects.toMatchObject({ kind: 'transport' });
    expect(api.refresh).not.toHaveBeenCalled();
  });

  it('bounds a Web Locks manager that never enters its callback', async () => {
    const { environment } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: {
        request: () => new Promise(() => undefined),
      },
      electionMutexDeadline: async () => undefined,
    });

    await expect(coordinator.recover()).rejects.toMatchObject({ kind: 'transport' });
    expect(api.me).not.toHaveBeenCalled();
    expect(api.refresh).not.toHaveBeenCalled();
  });

  it('uses the entered Web Lock when IndexedDB is unavailable', async () => {
    const { environment, values } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      electionMutex: {
        run: async () => {
          throw new Error('indexeddb unavailable');
        },
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('serializes concurrent no-lock claims before one stored request ID reaches the network', async () => {
    const values = new Map<string, string>();
    const refreshIds: string[] = [];
    const storedAtDispatch: string[] = [];
    const mutex = serialElectionMutex();
    let refreshed = false;
    let randomCalls = 0;
    let finishLeader!: () => void;
    const leaderFinished = new Promise<void>((resolve) => {
      finishLeader = resolve;
    });
    const api = {
      me: vi.fn(async () => {
        if (refreshed) return ACCOUNT;
        throw accessMissing();
      }),
      refresh: vi.fn(async (requestId: string) => {
        refreshIds.push(requestId);
        storedAtDispatch.push(
          parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)?.requestId ?? '',
        );
        refreshed = true;
        finishLeader();
        return ACCOUNT;
      }),
    };
    const environment = (fill: number): RefreshCoordinatorEnvironment => ({
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: null,
      electionMutex: mutex,
      channel: () => null,
      now: () => 1_000,
      randomBytes: (length) => {
        randomCalls += 1;
        return new Uint8Array(length).fill(fill);
      },
      delay: async () => leaderFinished,
    });
    const first = new AuthRefreshCoordinator(api, environment(0));
    const second = new AuthRefreshCoordinator(api, environment(1));

    await expect(Promise.all([first.recover(), second.recover()])).resolves.toEqual([
      ACCOUNT,
      ACCOUNT,
    ]);

    expect(refreshIds).toHaveLength(1);
    expect(storedAtDispatch).toEqual(refreshIds);
    expect(randomCalls).toBe(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('arbitrates overlapping localStorage-only claims when Web Locks and IndexedDB are absent', async () => {
    const values = new Map<string, string>();
    const refreshIds: string[] = [];
    const storedAtDispatch: string[] = [];
    let refreshed = false;
    let probeCount = 0;
    let releaseProbes!: () => void;
    const probesReady = new Promise<void>((resolve) => {
      releaseProbes = resolve;
    });
    let finishLeader!: () => void;
    const leaderFinished = new Promise<void>((resolve) => {
      finishLeader = resolve;
    });
    const api = {
      me: vi.fn(async () => {
        if (refreshed) return ACCOUNT;
        probeCount += 1;
        if (probeCount === 2) releaseProbes();
        await probesReady;
        throw accessMissing();
      }),
      refresh: vi.fn(async (requestId: string) => {
        refreshIds.push(requestId);
        storedAtDispatch.push(
          parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)?.requestId ?? '',
        );
        refreshed = true;
        finishLeader();
        return ACCOUNT;
      }),
    };
    let secondRecovery: Promise<AuthenticatedAccount> | null = null;
    let startSecondOnFirstWrite = true;
    const storage: RefreshCoordinatorEnvironment['storage'] = {
      getItem: (key) => values.get(key) ?? null,
      setItem: (key, value) => {
        if (startSecondOnFirstWrite) {
          startSecondOnFirstWrite = false;
          secondRecovery = second.recover();
        }
        values.set(key, value);
      },
      removeItem: (key) => void values.delete(key),
    };
    const environment = (fill: number): RefreshCoordinatorEnvironment => ({
      storage,
      locks: null,
      electionMutex: null,
      channel: () => null,
      now: () => 1_000,
      randomBytes: (length) => new Uint8Array(length).fill(fill),
      delay: async () => leaderFinished,
    });
    const second = new AuthRefreshCoordinator(api, environment(1));
    const first = new AuthRefreshCoordinator(api, environment(0));

    const firstRecovery = first.recover();
    if (secondRecovery === null) throw new Error('second contender did not enter the election');
    await expect(Promise.all([firstRecovery, secondRecovery])).resolves.toEqual([
      ACCOUNT,
      ACCOUNT,
    ]);

    expect(probeCount).toBe(2);
    expect(refreshIds).toHaveLength(1);
    expect(storedAtDispatch).toEqual(refreshIds);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('uses the same election mutex for Web Locks and no-lock participants', async () => {
    const values = new Map<string, string>();
    const refreshIds: string[] = [];
    const mutex = serialElectionMutex();
    let refreshed = false;
    let finishLeader!: () => void;
    const leaderFinished = new Promise<void>((resolve) => {
      finishLeader = resolve;
    });
    const api = {
      me: vi.fn(async () => {
        if (refreshed) return ACCOUNT;
        throw accessMissing();
      }),
      refresh: vi.fn(async (requestId: string) => {
        refreshIds.push(requestId);
        refreshed = true;
        finishLeader();
        return ACCOUNT;
      }),
    };
    const baseEnvironment = (fill: number): RefreshCoordinatorEnvironment => ({
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: null,
      electionMutex: mutex,
      channel: () => null,
      now: () => 1_000,
      randomBytes: (length) => new Uint8Array(length).fill(fill),
      delay: async () => leaderFinished,
    });
    const withWebLocks = new AuthRefreshCoordinator(api, {
      ...baseEnvironment(0),
      locks: {
        request: async (_name, _options, callback) => callback(),
      },
    });
    const withoutWebLocks = new AuthRefreshCoordinator(api, baseEnvironment(1));

    await expect(Promise.all([withWebLocks.recover(), withoutWebLocks.recover()])).resolves.toEqual(
      [ACCOUNT, ACCOUNT],
    );

    expect(refreshIds).toHaveLength(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('re-probes after a delayed stale follower response before dispatching a new ID', async () => {
    const values = new Map<string, string>();
    const mutex = serialElectionMutex();
    const refreshIds: string[] = [];
    let meCalls = 0;
    let leaderProbeStarted!: () => void;
    let followerProbeStarted!: () => void;
    let releaseLeaderProbe!: () => void;
    let releaseFollowerProbe!: () => void;
    const leaderStarted = new Promise<void>((resolve) => {
      leaderProbeStarted = resolve;
    });
    const followerStarted = new Promise<void>((resolve) => {
      followerProbeStarted = resolve;
    });
    const leaderProbe = new Promise<void>((resolve) => {
      releaseLeaderProbe = resolve;
    });
    const followerProbe = new Promise<void>((resolve) => {
      releaseFollowerProbe = resolve;
    });
    const api = {
      me: vi.fn(async () => {
        meCalls += 1;
        if (meCalls === 1) {
          leaderProbeStarted();
          await leaderProbe;
          throw accessMissing();
        }
        if (meCalls === 2) {
          followerProbeStarted();
          await followerProbe;
          throw accessMissing();
        }
        return ACCOUNT;
      }),
      refresh: vi.fn(async (requestId: string) => {
        refreshIds.push(requestId);
        return ACCOUNT;
      }),
    };
    const environment = (fill: number): RefreshCoordinatorEnvironment => ({
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: null,
      electionMutex: mutex,
      channel: () => null,
      now: () => 1_000,
      randomBytes: (length) => new Uint8Array(length).fill(fill),
      delay: async () => undefined,
    });

    const first = new AuthRefreshCoordinator(api, environment(0)).recover();
    await leaderStarted;
    const second = new AuthRefreshCoordinator(api, environment(1)).recover();
    await followerStarted;
    releaseLeaderProbe();
    await expect(first).resolves.toEqual(ACCOUNT);
    releaseFollowerProbe();
    await expect(second).resolves.toEqual(ACCOUNT);

    expect(refreshIds).toHaveLength(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('revalidates the exact claim after a slow probe loses its lease to a winner', async () => {
    const values = new Map<string, string>();
    const mutex = serialElectionMutex();
    const refreshIds: string[] = [];
    let now = 1_000;
    let meCalls = 0;
    let slowProbeStarted!: () => void;
    let releaseSlowProbe!: () => void;
    const slowStarted = new Promise<void>((resolve) => {
      slowProbeStarted = resolve;
    });
    const slowProbe = new Promise<void>((resolve) => {
      releaseSlowProbe = resolve;
    });
    const api = {
      me: vi.fn(async () => {
        meCalls += 1;
        if (meCalls === 1) {
          slowProbeStarted();
          await slowProbe;
          throw accessMissing();
        }
        if (meCalls === 2) throw accessMissing();
        return ACCOUNT;
      }),
      refresh: vi.fn(async (requestId: string) => {
        refreshIds.push(requestId);
        return ACCOUNT;
      }),
    };
    const environment = (fill: number): RefreshCoordinatorEnvironment => ({
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: null,
      electionMutex: mutex,
      channel: () => null,
      now: () => now,
      randomBytes: (length) => new Uint8Array(length).fill(fill),
      delay: async () => undefined,
    });

    const slow = new AuthRefreshCoordinator(api, environment(0)).recover();
    await slowStarted;
    now = 7_000;
    const winner = new AuthRefreshCoordinator(api, environment(1)).recover();
    await expect(winner).resolves.toEqual(ACCOUNT);
    releaseSlowProbe();
    await expect(slow).resolves.toEqual(ACCOUNT);

    expect(refreshIds).toHaveLength(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('does not let an older success erase a newer same-ID recovery lease', async () => {
    const values = new Map<string, string>();
    const mutex = serialElectionMutex();
    let now = 1_000;
    values.set(
      AUTH_REFRESH_STORAGE_KEY,
      JSON.stringify({
        requestId: 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA',
        startedAt: 1,
        leaseUntil: 2,
      }),
    );
    let firstDispatchStarted!: () => void;
    let secondDispatchStarted!: () => void;
    let resolveFirst!: (account: AuthenticatedAccount) => void;
    let rejectSecond!: (failure: AuthApiFailure) => void;
    const firstStarted = new Promise<void>((resolve) => {
      firstDispatchStarted = resolve;
    });
    const secondStarted = new Promise<void>((resolve) => {
      secondDispatchStarted = resolve;
    });
    const firstResponse = new Promise<AuthenticatedAccount>((resolve) => {
      resolveFirst = resolve;
    });
    const secondResponse = new Promise<AuthenticatedAccount>((_resolve, reject) => {
      rejectSecond = reject;
    });
    let dispatches = 0;
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(() => {
        dispatches += 1;
        if (dispatches === 1) {
          firstDispatchStarted();
          return firstResponse;
        }
        secondDispatchStarted();
        return secondResponse;
      }),
    };
    const environment: RefreshCoordinatorEnvironment = {
      storage: {
        getItem: (key) => values.get(key) ?? null,
        setItem: (key, value) => void values.set(key, value),
        removeItem: (key) => void values.delete(key),
      },
      locks: null,
      electionMutex: mutex,
      channel: () => null,
      now: () => now,
      randomBytes: () => {
        throw new Error('the retained request ID must be adopted');
      },
      delay: async () => undefined,
    };

    const older = new AuthRefreshCoordinator(api, environment).recover();
    await firstStarted;
    const olderClaim = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
    expect(olderClaim).not.toBeNull();

    now = 7_000;
    const newer = new AuthRefreshCoordinator(api, environment).recover();
    await secondStarted;
    const newerClaim = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
    expect(newerClaim?.requestId).toBe(olderClaim?.requestId);
    expect(newerClaim?.leaseUntil).toBeGreaterThan(olderClaim?.leaseUntil ?? 0);

    resolveFirst(ACCOUNT);
    await expect(older).resolves.toEqual(ACCOUNT);
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)).toEqual(newerClaim);

    rejectSecond(observedTransportFailure());
    await expect(newer).rejects.toMatchObject({ kind: 'transport' });
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)).toEqual(newerClaim);
    expect(api.refresh).toHaveBeenCalledTimes(2);
  });

  it('keeps and dispatches the localStorage request ID when the mutex aborts after confirmation', async () => {
    const { environment, values } = memoryEnvironment();
    let abortOnce = true;
    const electionMutex: NonNullable<RefreshCoordinatorEnvironment['electionMutex']> = {
      async run<T>(criticalSection: () => T): Promise<T> {
        const result = criticalSection();
        if (abortOnce) {
          abortOnce = false;
          throw new Error('transaction aborted');
        }
        return result;
      },
    };
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const fallbackEnvironment: RefreshCoordinatorEnvironment = {
      ...environment,
      locks: null,
      electionMutex,
    };
    const first = new AuthRefreshCoordinator(api, fallbackEnvironment);

    await expect(first.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.refresh.mock.calls[0]?.[0]).toMatch(/^pp_rq_v1\./);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('falls back to the exact localStorage election when no-lock IndexedDB is unavailable', async () => {
    const { environment, values } = memoryEnvironment();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: null,
      electionMutex: {
        run: async () => {
          throw new Error('indexeddb unavailable');
        },
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('bounds a never-settling election mutex before localStorage fallback', async () => {
    const { environment, values } = memoryEnvironment();
    const criticalSection = vi.fn();
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockResolvedValue(ACCOUNT),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      locks: null,
      electionMutex: {
        run: (action) => {
          criticalSection.mockImplementation(action);
          return new Promise(() => undefined);
        },
      },
      electionMutexDeadline: async () => undefined,
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(criticalSection).not.toHaveBeenCalled();
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('does not throw terminal cleanup when the localStorage getter is unavailable', async () => {
    const api = {
      me: vi.fn(),
      refresh: vi.fn(),
    };
    vi.stubGlobal('navigator', {});
    vi.stubGlobal('BroadcastChannel', undefined);
    vi.stubGlobal('window', {
      get indexedDB() {
        throw new Error('indexeddb unavailable');
      },
      get localStorage() {
        throw new Error('localStorage unavailable');
      },
      setTimeout,
    });

    const coordinator = createBrowserRefreshCoordinator(api as unknown as AuthApi);

    expect(() => coordinator.sessionEnded()).not.toThrow();
    await expect(coordinator.recover()).rejects.toMatchObject({ kind: 'transport' });
    expect(api.refresh).not.toHaveBeenCalled();
  });

  it('rebinds server-invalid CSRF once and retries the same request ID', async () => {
    const { environment, values } = memoryEnvironment();
    const requestIds: string[] = [];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      rebindCsrf: vi.fn().mockResolvedValue(undefined),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        if (requestIds.length === 1) {
          throw authProblem('AUTH_CSRF_INVALID', 403, true);
        }
        return ACCOUNT;
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.rebindCsrf).toHaveBeenCalledTimes(1);
    expect(requestIds).toHaveLength(2);
    expect(requestIds[1]).toBe(requestIds[0]);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('does not rebind a second time when the retried refresh still rejects CSRF', async () => {
    const { environment, values } = memoryEnvironment();
    const csrfInvalid = authProblem('AUTH_CSRF_INVALID', 403, true);
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      rebindCsrf: vi.fn().mockResolvedValue(undefined),
      refresh: vi.fn().mockRejectedValue(csrfInvalid),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).rejects.toBe(csrfInvalid);

    expect(api.rebindCsrf).toHaveBeenCalledTimes(1);
    expect(api.refresh).toHaveBeenCalledTimes(2);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(true);
  });

  it('does not send after a slow CSRF rebind loses the exact lease generation', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 1_000;
    let meCalls = 0;
    const api = {
      me: vi.fn(async () => {
        meCalls += 1;
        if (meCalls === 1) throw accessMissing();
        return ACCOUNT;
      }),
      refresh: vi.fn().mockRejectedValue(new AuthCsrfCookieFailure()),
      rebindCsrf: vi.fn(async () => {
        const current = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
        if (current === null) throw new Error('expected the first dispatch generation');
        now = 7_000;
        values.set(
          AUTH_REFRESH_STORAGE_KEY,
          JSON.stringify({ ...current, leaseUntil: now + 5_000 }),
        );
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
      delay: async (milliseconds) => {
        now += milliseconds;
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.rebindCsrf).toHaveBeenCalledTimes(1);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('keeps one CSRF rebind budget across follower wait and lease takeover', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 1_000;
    const requestIds: string[] = [];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        throw new AuthCsrfCookieFailure();
      }),
      rebindCsrf: vi.fn(async () => {
        const current = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
        if (current === null) throw new Error('expected the first dispatch generation');
        now = 7_000;
        values.set(
          AUTH_REFRESH_STORAGE_KEY,
          JSON.stringify({ ...current, leaseUntil: now + 5_000 }),
        );
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
      delay: async (milliseconds) => {
        now += milliseconds;
      },
    });

    await expect(coordinator.recover()).rejects.toBeInstanceOf(AuthCsrfCookieFailure);

    expect(api.rebindCsrf).toHaveBeenCalledTimes(1);
    expect(api.refresh).toHaveBeenCalledTimes(2);
    expect(new Set(requestIds).size).toBe(1);
    expect(parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null)?.requestId).toBe(
      requestIds[0],
    );
  });

  it('clears an expired record when an in-progress peer probe confirms the successor', async () => {
    const { environment, values, messages } = memoryEnvironment();
    let now = 1_000;
    let meCalls = 0;
    const api = {
      me: vi.fn(async () => {
        meCalls += 1;
        if (meCalls === 1) throw accessMissing();
        return ACCOUNT;
      }),
      refresh: vi.fn().mockRejectedValue(authProblem('AUTH_REFRESH_IN_PROGRESS', 409, true)),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
      delay: async (milliseconds) => {
        now += milliseconds;
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
    expect(messages).toEqual([
      { type: 'refresh-started', timestamp: 1_000 },
      { type: 'refresh-finished', timestamp: 6_000 },
    ]);
  });

  it('does not retry an in-progress generation after a newer lease takes over', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 1_000;
    let meCalls = 0;
    let waits = 0;
    const api = {
      me: vi.fn(async () => {
        meCalls += 1;
        if (meCalls <= 2) throw accessMissing();
        return ACCOUNT;
      }),
      refresh: vi.fn().mockRejectedValue(authProblem('AUTH_REFRESH_IN_PROGRESS', 409, true)),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
      delay: async (milliseconds) => {
        waits += 1;
        now += milliseconds;
        if (waits === 1) {
          const current = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
          if (current === null) throw new Error('expected the first dispatch generation');
          values.set(
            AUTH_REFRESH_STORAGE_KEY,
            JSON.stringify({ ...current, leaseUntil: now + 5_000 }),
          );
        }
      },
    });

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(meCalls).toBe(3);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('waits for an in-progress peer then reuses the same request ID once', async () => {
    const { environment, values } = memoryEnvironment();
    const requestIds: string[] = [];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        if (requestIds.length === 1) {
          throw authProblem('AUTH_REFRESH_IN_PROGRESS', 409, true);
        }
        return ACCOUNT;
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);
    expect(requestIds).toHaveLength(2);
    expect(requestIds[1]).toBe(requestIds[0]);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('probes the successor after a timed-out refresh response before retrying', async () => {
    const { environment, values } = memoryEnvironment();
    let successorApplied = false;
    const api = {
      me: vi.fn(async () => {
        if (successorApplied) return ACCOUNT;
        throw accessMissing();
      }),
      refresh: vi.fn(async () => {
        successorApplied = true;
        throw new AuthApiTimeoutFailure();
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.me).toHaveBeenCalledTimes(2);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('does not retry a timeout after a retryable response was already observed', async () => {
    const { environment, values } = memoryEnvironment();
    const failure = new AuthApiTimeoutFailure('observed-response', 60);
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn().mockRejectedValue(failure),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).rejects.toBe(failure);

    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(api.me).toHaveBeenCalledTimes(1);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(true);
  });

  it.each([
    { response: '429', retryAfterSeconds: 60 },
    { response: '5xx', retryAfterSeconds: null },
  ])(
    'does not probe or replay an observed $response transport response',
    async ({ retryAfterSeconds }) => {
      const { environment, values } = memoryEnvironment();
      const failure = observedTransportFailure(retryAfterSeconds);
      const api = {
        me: vi.fn().mockRejectedValue(accessMissing()),
        refresh: vi.fn().mockRejectedValue(failure),
      };
      const coordinator = new AuthRefreshCoordinator(api, environment);

      await expect(coordinator.recover()).rejects.toBe(failure);

      expect(api.refresh).toHaveBeenCalledTimes(1);
      expect(api.me).toHaveBeenCalledTimes(1);
      expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(true);
    },
  );

  it('retries a timed-out uncommitted refresh once with the exact request ID', async () => {
    const { environment, values } = memoryEnvironment();
    const requestIds: string[] = [];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        if (requestIds.length === 1) throw new AuthApiTimeoutFailure();
        return ACCOUNT;
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, environment);

    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(requestIds).toHaveLength(2);
    expect(requestIds[1]).toBe(requestIds[0]);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });

  it('shares one outcome-unknown retry budget across transport failure classes', async () => {
    const { environment, values } = memoryEnvironment();
    let now = 1_000;
    const requestIds: string[] = [];
    const api = {
      me: vi.fn().mockRejectedValue(accessMissing()),
      refresh: vi.fn(async (requestId: string) => {
        requestIds.push(requestId);
        if (requestIds.length === 1) throw transportFailure();
        if (requestIds.length === 2) throw new AuthApiTimeoutFailure();
        return ACCOUNT;
      }),
    };
    const coordinator = new AuthRefreshCoordinator(api, {
      ...environment,
      now: () => now,
      delay: async (milliseconds) => {
        now += milliseconds;
      },
    });

    await expect(coordinator.recover()).rejects.toBeInstanceOf(AuthApiTimeoutFailure);
    const preserved = parseRefreshRecord(values.get(AUTH_REFRESH_STORAGE_KEY) ?? null);
    expect(preserved).not.toBeNull();
    await expect(coordinator.recover()).resolves.toEqual(ACCOUNT);

    expect(requestIds).toHaveLength(3);
    expect(new Set(requestIds).size).toBe(1);
    expect(requestIds[0]).toBe(preserved?.requestId);
    expect(values.has(AUTH_REFRESH_STORAGE_KEY)).toBe(false);
  });
});
