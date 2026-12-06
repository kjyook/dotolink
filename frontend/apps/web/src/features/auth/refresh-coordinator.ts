import { projectAuthProblemAction, type AuthenticatedAccount } from '@pinpop/shared';

import {
  AuthApiFailure,
  AuthCsrfCookieFailure,
  isAuthProblem,
  isOutcomeUnknownTransportFailure,
  type AuthApi,
} from './auth-api';
import {
  createIndexedDbRefreshElectionMutex,
  type RefreshElectionMutex,
} from './refresh-election-mutex';

export const AUTH_REFRESH_CHANNEL = 'pinpop-auth-v1';
export const AUTH_REFRESH_STORAGE_KEY = 'pinpop-refresh-v1';
export const AUTH_REFRESH_LOCK = 'pinpop-refresh-v1';

const REFRESH_LEASE_MS = 5_000;
const REFRESH_RESOLUTION_WINDOW_MS = 30_000;
const ELECTION_MUTEX_DEADLINE_MS = 500;
const WEB_LOCK_ENTRY_DEADLINE_MS = 29_000;
const REQUEST_ID_PREFIX = 'pp_rq_v1.';
const REQUEST_ID_PATTERN = /^pp_rq_v1\.[A-Za-z0-9_-]{21}[AQgw]$/;

export type AuthRefreshMessageType = 'refresh-started' | 'refresh-finished' | 'session-terminal';

export interface AuthRefreshMessage {
  readonly type: AuthRefreshMessageType;
  readonly timestamp: number;
}

export interface AuthRefreshRecord {
  readonly requestId: string;
  readonly startedAt: number;
  readonly leaseUntil: number;
}

interface RefreshLockManager {
  request<T>(
    name: string,
    options: { readonly mode: 'exclusive' },
    callback: () => Promise<T>,
  ): Promise<T>;
}

interface RefreshChannel {
  postMessage(message: AuthRefreshMessage): void;
  addEventListener(type: 'message', listener: (event: MessageEvent<unknown>) => void): void;
  removeEventListener(type: 'message', listener: (event: MessageEvent<unknown>) => void): void;
  close(): void;
}

export interface RefreshCoordinatorEnvironment {
  readonly storage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
  readonly locks: RefreshLockManager | null;
  readonly electionMutex: RefreshElectionMutex | null;
  readonly channel: () => RefreshChannel | null;
  readonly now: () => number;
  readonly randomBytes: (length: number) => Uint8Array;
  readonly delay: (milliseconds: number) => Promise<void>;
  readonly electionMutexDeadline?: (milliseconds: number) => Promise<void>;
}

type ElectionResult =
  | { readonly role: 'leader'; readonly record: AuthRefreshRecord }
  | { readonly role: 'follower'; readonly record: AuthRefreshRecord | null };

interface RefreshOperation {
  csrfRebindUsed: boolean;
  refreshOutcomeUnknownRetryUsed: boolean;
}

type RefreshApi = Pick<AuthApi, 'me' | 'refresh'> & Partial<Pick<AuthApi, 'rebindCsrf'>>;

function base64Url(bytes: Uint8Array): string {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
  let value = '';
  for (let index = 0; index < bytes.length; index += 3) {
    const first = bytes[index] ?? 0;
    const second = bytes[index + 1];
    const third = bytes[index + 2];
    value += alphabet[first >>> 2];
    value += alphabet[((first & 0x03) << 4) | ((second ?? 0) >>> 4)];
    if (second !== undefined) {
      value += alphabet[((second & 0x0f) << 2) | ((third ?? 0) >>> 6)];
    }
    if (third !== undefined) value += alphabet[third & 0x3f];
  }
  return value;
}

export function createRefreshRequestId(randomBytes: (length: number) => Uint8Array): string {
  const bytes = randomBytes(16);
  if (bytes.byteLength !== 16) throw new Error('refresh request entropy unavailable');
  return `${REQUEST_ID_PREFIX}${base64Url(bytes)}`;
}

export function parseRefreshRecord(value: string | null): AuthRefreshRecord | null {
  if (value === null) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(value);
  } catch {
    return null;
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
  const record = parsed as Record<string, unknown>;
  if (
    Object.keys(record).sort().join(',') !== 'leaseUntil,requestId,startedAt' ||
    typeof record.requestId !== 'string' ||
    !REQUEST_ID_PATTERN.test(record.requestId) ||
    typeof record.startedAt !== 'number' ||
    !Number.isSafeInteger(record.startedAt) ||
    record.startedAt < 0 ||
    typeof record.leaseUntil !== 'number' ||
    !Number.isSafeInteger(record.leaseUntil) ||
    record.leaseUntil < record.startedAt
  ) {
    return null;
  }
  return {
    requestId: record.requestId,
    startedAt: record.startedAt,
    leaseUntil: record.leaseUntil,
  };
}

export function isRefreshMessage(value: unknown): value is AuthRefreshMessage {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) return false;
  const message = value as Record<string, unknown>;
  return (
    Object.keys(message).sort().join(',') === 'timestamp,type' &&
    (message.type === 'refresh-started' ||
      message.type === 'refresh-finished' ||
      message.type === 'session-terminal') &&
    typeof message.timestamp === 'number' &&
    Number.isSafeInteger(message.timestamp) &&
    message.timestamp >= 0
  );
}

function accessNeedsRefresh(failure: unknown): boolean {
  return (
    isAuthProblem(failure, 'AUTH_ACCESS_MISSING') ||
    isAuthProblem(failure, 'AUTH_ACCESS_EXPIRED') ||
    isAuthProblem(failure, 'AUTH_ACCESS_INVALID')
  );
}

function terminalServerResponse(failure: unknown): boolean {
  if (
    !(failure instanceof AuthApiFailure) ||
    failure.kind !== 'problem' ||
    failure.problem === null
  ) {
    return false;
  }
  return projectAuthProblemAction(failure.problem.code, 'web').cleanup === 'web-all-five-cookies';
}

function leaseIsActive(record: AuthRefreshRecord, now: number): boolean {
  const remaining = record.leaseUntil - now;
  // Date.now() can move backwards. A lease farther in the future than one
  // complete lease interval is not allowed to hold every tab indefinitely.
  return remaining > 0 && remaining <= REFRESH_LEASE_MS;
}

export class AuthRefreshCoordinator {
  private inFlight: Promise<AuthenticatedAccount> | null = null;

  constructor(
    private readonly api: RefreshApi,
    private readonly environment: RefreshCoordinatorEnvironment,
  ) {}

  recover(): Promise<AuthenticatedAccount> {
    if (this.inFlight !== null) return this.inFlight;
    const operation: RefreshOperation = {
      csrfRebindUsed: false,
      refreshOutcomeUnknownRetryUsed: false,
    };
    this.inFlight = this.coordinate(operation).finally(() => {
      this.inFlight = null;
    });
    return this.inFlight;
  }

  sessionEnded(): void {
    try {
      this.environment.storage.removeItem(AUTH_REFRESH_STORAGE_KEY);
    } catch {
      // A stale non-secret record cannot restore a session. Do not invert a
      // server-confirmed logout or withdrawal because browser storage is disabled.
    }
    // A transaction that was already queued may write after the synchronous
    // clear. Queue a second best-effort clear through the same mutex so a
    // successful logout/withdrawal wins that interleaving too.
    void this.withElectionGuard(() => {
      this.environment.storage.removeItem(AUTH_REFRESH_STORAGE_KEY);
    }).catch(() => undefined);
    this.broadcast('session-terminal');
  }

  private async coordinate(operation: RefreshOperation): Promise<AuthenticatedAccount> {
    const locks = this.environment.locks;
    if (locks !== null) {
      let entered = false;
      let admissionOpen = true;
      let announceEntry!: () => void;
      const entry = new Promise<void>((resolve) => {
        announceEntry = resolve;
      });
      const request = Promise.resolve().then(() =>
        locks.request(AUTH_REFRESH_LOCK, { mode: 'exclusive' }, () => {
          if (!admissionOpen) throw new AuthApiFailure('transport');
          entered = true;
          announceEntry();
          return this.refreshAsLeader(operation);
        }),
      );
      const settled = request.then(
        (value) => ({ kind: 'completed' as const, value }),
        (failure: unknown) => ({ kind: 'failed' as const, failure }),
      );
      const deadline = this.environment.electionMutexDeadline;
      const admission =
        deadline === undefined
          ? await settled
          : await Promise.race([
              entry.then(() => ({ kind: 'entered' as const })),
              settled,
              deadline(WEB_LOCK_ENTRY_DEADLINE_MS).then(() => ({ kind: 'timed-out' as const })),
            ]);

      if (admission.kind === 'entered') return request;
      if (admission.kind === 'completed') return admission.value;
      if (admission.kind === 'failed') {
        if (entered) throw admission.failure;
        // Never mix a failed Web Locks participant with a separate fallback
        // election while another tab may still hold the browser lock.
        throw new AuthApiFailure('transport');
      }
      admissionOpen = false;
      throw new AuthApiFailure('transport');
    }

    return this.coordinateWithoutLocks(operation);
  }

  private async coordinateWithoutLocks(operation: RefreshOperation): Promise<AuthenticatedAccount> {
    const existing = this.readRecord();
    const now = this.environment.now();
    if (existing !== null && leaseIsActive(existing, now)) {
      await this.waitForPeer(Math.min(existing.leaseUntil - now, REFRESH_LEASE_MS));
      try {
        const account = await this.api.me();
        await this.clearIfExpired(existing);
        this.broadcast('refresh-finished');
        return account;
      } catch (failure) {
        if (!accessNeedsRefresh(failure)) throw failure;
      }
      // The peer had one real bounded lease interval to finish. Do not let a
      // frozen or rolled-back wall clock classify this exact generation as a
      // follower forever; take it over with the same request ID.
      return this.refreshAsLeader(operation, existing);
    }
    return this.refreshAsLeader(operation);
  }

  private async refreshAsLeader(
    operation: RefreshOperation,
    waitedGeneration: AuthRefreshRecord | null = null,
  ): Promise<AuthenticatedAccount> {
    const election = await this.electRecord(waitedGeneration);
    if (election.role === 'follower') return this.followElection(election.record, operation);

    // Start this probe only after winning the serialized claim. A stale /me
    // response that began before a peer's successful rotation can otherwise
    // arrive after that peer clears the record and mint a second request ID.
    try {
      const account = await this.api.me();
      await this.clearIfCurrent(election.record);
      return account;
    } catch (failure) {
      if (!accessNeedsRefresh(failure)) {
        if (terminalServerResponse(failure)) {
          await this.clearIfCurrent(election.record);
          this.broadcast('session-terminal');
        }
        throw failure;
      }
    }

    const dispatchElection = await this.renewForDispatch(election.record);
    if (dispatchElection.role === 'follower') {
      return this.followElection(dispatchElection.record, operation);
    }
    this.broadcast('refresh-started');
    return this.resolveRefresh(dispatchElection.record, false, operation);
  }

  private async electRecord(waitedGeneration: AuthRefreshRecord | null): Promise<ElectionResult> {
    const elect = (): ElectionResult => {
      const now = this.environment.now();
      const current = this.readRecord();
      if (
        current !== null &&
        leaseIsActive(current, now) &&
        (waitedGeneration === null || !this.sameRecord(current, waitedGeneration))
      ) {
        return { role: 'follower', record: current };
      }
      const claimed: AuthRefreshRecord =
        current === null
          ? {
              requestId: createRefreshRequestId(this.environment.randomBytes),
              startedAt: now,
              leaseUntil: now + REFRESH_LEASE_MS,
            }
          : {
              ...current,
              // Rebase an implausibly future wall-clock tuple while retaining
              // the canonical response-unknown request ID.
              startedAt: Math.min(current.startedAt, now),
              leaseUntil: now + REFRESH_LEASE_MS,
            };
      this.writeRecord(claimed);
      return this.sameRecord(this.readRecord(), claimed)
        ? { role: 'leader', record: claimed }
        : { role: 'follower', record: this.readRecord() };
    };

    return this.withElectionGuard(elect);
  }

  private async followElection(
    observed: AuthRefreshRecord | null,
    operation: RefreshOperation,
  ): Promise<AuthenticatedAccount> {
    const current = observed ?? this.readRecord();
    const now = this.environment.now();
    const wait =
      current === null
        ? REFRESH_LEASE_MS
        : Math.min(Math.max(0, current.leaseUntil - now), REFRESH_LEASE_MS);
    await this.waitForPeer(wait);
    try {
      const account = await this.api.me();
      if (current !== null) await this.clearIfExpired(current);
      this.broadcast('refresh-finished');
      return account;
    } catch (failure) {
      if (!accessNeedsRefresh(failure)) throw failure;
    }
    // A transport-unknown winner leaves its exact record in storage. The next
    // pass adopts that ID; it never mints a replacement while the record exists.
    return this.refreshAsLeader(operation, current);
  }

  private async renewForDispatch(claimed: AuthRefreshRecord): Promise<ElectionResult> {
    return this.withElectionGuard(() => {
      const current = this.readRecord();
      if (!this.sameRecord(current, claimed)) {
        return { role: 'follower', record: current };
      }
      const now = this.environment.now();
      const renewed: AuthRefreshRecord = {
        ...claimed,
        startedAt: Math.min(claimed.startedAt, now),
        leaseUntil: now + REFRESH_LEASE_MS,
      };
      this.writeRecord(renewed);
      return this.sameRecord(this.readRecord(), renewed)
        ? { role: 'leader', record: renewed }
        : { role: 'follower', record: this.readRecord() };
    });
  }

  private writeRecord(record: AuthRefreshRecord): void {
    const encoded = JSON.stringify(record);
    if (parseRefreshRecord(encoded) === null) throw new AuthApiFailure('transport');
    try {
      this.environment.storage.setItem(AUTH_REFRESH_STORAGE_KEY, encoded);
    } catch {
      throw new AuthApiFailure('transport');
    }
  }

  private sameRecord(
    left: AuthRefreshRecord | null,
    right: AuthRefreshRecord,
  ): left is AuthRefreshRecord {
    return (
      left !== null &&
      left.requestId === right.requestId &&
      left.startedAt === right.startedAt &&
      left.leaseUntil === right.leaseUntil
    );
  }

  private async resolveRefresh(
    claimed: AuthRefreshRecord,
    retriedAfterInProgress: boolean,
    operation: RefreshOperation,
  ): Promise<AuthenticatedAccount> {
    try {
      const account = await this.api.refresh(claimed.requestId);
      await this.clearIfCurrent(claimed);
      this.broadcast('refresh-finished');
      return account;
    } catch (failure) {
      if (isOutcomeUnknownTransportFailure(failure)) {
        // A response-unknown transport failure may follow a committed cookie
        // rotation even when it is finite (for example, a mid-body reset).
        // Probe that successor before reusing the exact request ID.
        try {
          const account = await this.api.me();
          await this.clearIfCurrent(claimed);
          this.broadcast('refresh-finished');
          return account;
        } catch (probeFailure) {
          if (!accessNeedsRefresh(probeFailure)) throw probeFailure;
        }
        if (operation.refreshOutcomeUnknownRetryUsed) throw failure;
        operation.refreshOutcomeUnknownRetryUsed = true;
        const retryElection = await this.renewForDispatch(claimed);
        if (retryElection.role === 'follower') {
          return this.followElection(retryElection.record, operation);
        }
        return this.resolveRefresh(retryElection.record, retriedAfterInProgress, operation);
      }
      if (
        !operation.csrfRebindUsed &&
        (failure instanceof AuthCsrfCookieFailure ||
          isAuthProblem(failure, 'AUTH_CSRF_INVALID')) &&
        this.api.rebindCsrf !== undefined
      ) {
        // This budget belongs to the top-level recover() call. It must survive
        // follower waits and lease takeovers so one recovery cannot rebind
        // CSRF twice after losing an exact lease generation.
        operation.csrfRebindUsed = true;
        let rebound = false;
        try {
          await this.api.rebindCsrf();
          rebound = true;
        } catch (rebindFailure) {
          failure = rebindFailure;
        }
        if (rebound) {
          // Rebind is network I/O and can outlive this lease. The exact full
          // generation must still be current before the original ID is sent.
          const retryElection = await this.renewForDispatch(claimed);
          if (retryElection.role === 'follower') {
            return this.followElection(retryElection.record, operation);
          }
          return this.resolveRefresh(retryElection.record, retriedAfterInProgress, operation);
        }
      }
      if (isAuthProblem(failure, 'AUTH_REFRESH_IN_PROGRESS') && !retriedAfterInProgress) {
        await this.waitForPeer(REFRESH_LEASE_MS);
        try {
          const account = await this.api.me();
          await this.clearIfExpired(claimed);
          this.broadcast('refresh-finished');
          return account;
        } catch (probeFailure) {
          if (!accessNeedsRefresh(probeFailure)) throw probeFailure;
        }
        // The server is the final arbiter. A timed-out peer is resolved once
        // with the already-recorded request ID; a new ID is never minted. The
        // waiter must still own the exact generation before it dispatches.
        const retryElection = await this.renewForDispatch(claimed);
        if (retryElection.role === 'follower') {
          return this.followElection(retryElection.record, operation);
        }
        return this.resolveRefresh(retryElection.record, true, operation);
      }
      const resolutionNow = this.environment.now();
      if (terminalServerResponse(failure)) {
        await this.clearIfCurrent(claimed);
        this.broadcast('session-terminal');
      } else if (resolutionNow - claimed.startedAt > REFRESH_RESOLUTION_WINDOW_MS) {
        // Intentionally preserve the old request ID after 30 seconds. The next
        // resolution attempt must not mint a new ID.
        try {
          await this.withElectionGuard(() => {
            if (this.sameRecord(this.readRecord(), claimed)) {
              this.writeRecord({
                ...claimed,
                startedAt: Math.min(claimed.startedAt, resolutionNow),
                leaseUntil: resolutionNow,
              });
            }
          });
        } catch {
          // Keep the original request failure and old record. Minting a new ID
          // would be less safe than retaining the last confirmed value.
        }
      }
      throw failure;
    }
  }

  private readRecord(): AuthRefreshRecord | null {
    let raw: string | null;
    try {
      raw = this.environment.storage.getItem(AUTH_REFRESH_STORAGE_KEY);
    } catch {
      throw new AuthApiFailure('transport');
    }
    const parsed = parseRefreshRecord(raw);
    if (raw !== null && parsed === null) throw new AuthApiFailure('transport');
    return parsed;
  }

  private async withElectionGuard<T>(action: () => T): Promise<T> {
    const mutex = this.environment.electionMutex;
    if (mutex === null) return action();

    let active = true;
    let criticalCompleted = false;
    let criticalResult: T | undefined;
    let criticalFailed = false;
    let criticalFailure: unknown;
    const guarded = mutex
      .run(() => {
        if (!active) throw new Error('refresh election mutex deadline elapsed');
        try {
          criticalResult = action();
          criticalCompleted = true;
          return criticalResult;
        } catch (failure) {
          criticalFailed = true;
          criticalFailure = failure;
          throw failure;
        }
      })
      .then(
        (value) => ({ kind: 'completed' as const, value }),
        (failure: unknown) => ({ kind: 'failed' as const, failure }),
      );

    const deadline = this.environment.electionMutexDeadline;
    const outcome =
      deadline === undefined
        ? await guarded
        : await Promise.race([
            guarded,
            deadline(ELECTION_MUTEX_DEADLINE_MS).then(() => ({ kind: 'timed-out' as const })),
          ]);

    if (outcome.kind === 'completed') return outcome.value;
    active = false;
    if (criticalFailed) throw criticalFailure;
    // localStorage is the R22 authority. If the empty IDB transaction failed
    // after the critical section, its confirmed result is still authoritative;
    // otherwise run the same exact write-read confirmation without IDB.
    if (criticalCompleted) return criticalResult as T;
    return action();
  }

  private async clearIfCurrent(claimed: AuthRefreshRecord): Promise<void> {
    try {
      await this.withElectionGuard(() => {
        // The request ID intentionally survives lease takeover. Cleanup must
        // therefore bind the exact lease generation as well: a late success
        // from an older generation cannot erase a newer same-ID recovery claim.
        if (this.sameRecord(this.readRecord(), claimed)) {
          this.environment.storage.removeItem(AUTH_REFRESH_STORAGE_KEY);
        }
      });
    } catch {
      // Never turn a committed server refresh into a client-visible failure.
      // The next recovery probes /me before it could reuse this record.
    }
  }

  private async clearIfExpired(observed: AuthRefreshRecord): Promise<void> {
    try {
      await this.withElectionGuard(() => {
        // A peer can wake early from a broadcast while another same-ID refresh
        // is already using this lease generation. Its successful /me probe is
        // not authority to erase that active response-unknown recovery record.
        if (
          observed.leaseUntil <= this.environment.now() &&
          this.sameRecord(this.readRecord(), observed)
        ) {
          this.environment.storage.removeItem(AUTH_REFRESH_STORAGE_KEY);
        }
      });
    } catch {
      // A non-secret expired record is safer to retain than to turn a confirmed
      // session probe into a client-visible failure.
    }
  }

  private broadcast(type: AuthRefreshMessageType): void {
    try {
      const channel = this.environment.channel();
      if (channel === null) return;
      try {
        channel.postMessage({ type, timestamp: this.environment.now() });
      } catch {
        // The storage record and server are authoritative.
      }
      try {
        channel.close();
      } catch {
        // Notification cleanup cannot change the auth result.
      }
    } catch {
      // BroadcastChannel construction is best-effort.
    }
  }

  private async waitForPeer(milliseconds: number): Promise<void> {
    let channel: RefreshChannel | null;
    try {
      channel = this.environment.channel();
    } catch {
      channel = null;
    }
    if (channel === null) {
      await this.environment.delay(milliseconds);
      return;
    }
    await new Promise<void>((resolve) => {
      let settled = false;
      const finish = () => {
        if (settled) return;
        settled = true;
        try {
          channel.removeEventListener('message', listener);
          channel.close();
        } catch {
          // The bounded timer still resolves this wait.
        }
        resolve();
      };
      const listener = (event: MessageEvent<unknown>) => {
        if (
          isRefreshMessage(event.data) &&
          (event.data.type === 'refresh-finished' || event.data.type === 'session-terminal')
        ) {
          finish();
        }
      };
      try {
        channel.addEventListener('message', listener);
      } catch {
        finish();
        return;
      }
      void this.environment.delay(milliseconds).then(finish);
    });
  }
}

export function createBrowserRefreshCoordinator(api: AuthApi): AuthRefreshCoordinator {
  let locks: RefreshLockManager | null = null;
  try {
    locks = 'locks' in navigator ? (navigator.locks as RefreshLockManager) : null;
  } catch {
    locks = null;
  }
  let electionMutex: RefreshElectionMutex | null = null;
  try {
    electionMutex = createIndexedDbRefreshElectionMutex(window.indexedDB);
  } catch {
    electionMutex = null;
  }
  return new AuthRefreshCoordinator(api, {
    // Do not acquire localStorage while constructing the coordinator. Some
    // privacy modes throw from the property getter itself; each operation is
    // handled by the coordinator's transport or best-effort cleanup boundary.
    storage: {
      getItem: (key) => window.localStorage.getItem(key),
      setItem: (key, value) => window.localStorage.setItem(key, value),
      removeItem: (key) => window.localStorage.removeItem(key),
    },
    locks,
    electionMutex,
    channel: () =>
      typeof BroadcastChannel === 'undefined'
        ? null
        : (new BroadcastChannel(AUTH_REFRESH_CHANNEL) as RefreshChannel),
    now: () => Date.now(),
    randomBytes: (length) => crypto.getRandomValues(new Uint8Array(length)),
    delay: (milliseconds) =>
      new Promise((resolve) => window.setTimeout(resolve, Math.max(0, milliseconds))),
    electionMutexDeadline: (milliseconds) =>
      new Promise((resolve) => window.setTimeout(resolve, Math.max(0, milliseconds))),
  });
}
