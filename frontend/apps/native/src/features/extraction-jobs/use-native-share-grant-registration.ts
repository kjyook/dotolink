import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, Platform } from 'react-native';
import * as Crypto from 'expo-crypto';
import type { NativeShareIngestionGrant } from '@pinpop/shared/extraction-job';

import type { ExtractionJobRequestResult } from './extraction-job-request';
import { enqueueNativeSharedStateMutation, withNativeSharedStateTransactions, waitForNativeRegistrationRetry, awaitNativeRegistration } from './native-shared-state-mutation-coordinator';

import {
  automaticResetRecentlyUsed,
  diagnosticMinute,
  loadShareGrantDiagnosticStore,
  removeShareGrantDiagnostic,
  shareGrantDiagnosticCode,
  withAutomaticReset,
  withShareGrantFailure,
  withShareGrantSuccess,
  type ShareGrantDiagnostic,
  type ShareGrantDiagnosticCode,
  type ShareGrantDiagnosticPhase,
  type ShareGrantFailure,
} from './native-share-grant-diagnostic';
import { emptyShareGrantBindingHint, loadShareGrantBindingHintStore, matchingShareBindingIntent, removeShareGrantBindingHint, sameShareDeviceBinding, type ShareDeviceBinding, type ShareBindingIntent } from './native-share-grant-binding-hint';

const MAX_SAFE_INTEGER = 9_007_199_254_740_991;
/** R5: renew a matching bound grant once it has less than 48 hours left. */
export const SHARE_GRANT_PROACTIVE_RENEWAL_MS = 48 * 60 * 60 * 1000;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

export interface ShareGrantMutationJournal {
  readonly schemaVersion: 'native-share-grant-mutation.v1';
  readonly installationId: string;
  readonly installationGeneration: string;
  readonly clientRequestId: string;
  readonly expectedGrantGeneration: number;
  readonly deviceRegistrationId: string | null;
}

interface ShareGrantNativeModule {
  prepareInstallation(): Promise<{
    readonly installationId: string;
    readonly installationGeneration: string;
  }>;
  commitGrantMutation(
    canonicalJson: string,
    value: {
      readonly grant: string;
      readonly generation: number;
      readonly expiresAt: string;
    },
  ): Promise<boolean>;
  readGrantMetadata(): Promise<{
    readonly generation: number;
    readonly expiresAt: string;
    readonly deviceRegistrationId: string | null;
  } | null>;
  clearSharedState(): Promise<void>;
  resetShareInstallation(): Promise<void>;
  readLastCommittedGrantGeneration(): Promise<number | null>;
  writeGrantMutationJournal(canonicalJson: string): Promise<void>;
  readGrantMutationJournal(): Promise<string | null>;
}

export type ShareGrantRegistrationState = 'idle' | 'preparing' | 'ready' | 'unavailable';

export function toNativeShareGrantPublication(value: NativeShareIngestionGrant): Readonly<{
  grant: string;
  generation: number;
  expiresAt: string;
}> {
  return {
    grant: value.grant,
    generation: value.generation,
    expiresAt: value.expiresAt,
  };
}

function canonicalJournal(value: ShareGrantMutationJournal): string {
  return JSON.stringify({
    schemaVersion: value.schemaVersion,
    installationId: value.installationId,
    installationGeneration: value.installationGeneration,
    clientRequestId: value.clientRequestId,
    expectedGrantGeneration: value.expectedGrantGeneration,
    deviceRegistrationId: value.deviceRegistrationId,
  });
}

export function parseShareGrantMutationJournal(
  value: string | null,
): ShareGrantMutationJournal | null {
  if (value === null || value.length > 2_048) return null;
  let decoded: unknown;
  try {
    decoded = JSON.parse(value);
  } catch {
    return null;
  }
  if (typeof decoded !== 'object' || decoded === null || Array.isArray(decoded)) return null;
  const record = decoded as Record<string, unknown>;
  const keys = Object.keys(record);
  if (
    keys.length !== 6 ||
    keys.some(
      (key) =>
        ![
          'schemaVersion',
          'installationId',
          'installationGeneration',
          'clientRequestId',
          'expectedGrantGeneration',
          'deviceRegistrationId',
        ].includes(key),
    )
  )
    return null;
  if (
    record.schemaVersion !== 'native-share-grant-mutation.v1' ||
    typeof record.installationId !== 'string' ||
    !UUID_V4.test(record.installationId) ||
    typeof record.installationGeneration !== 'string' ||
    !UUID_V4.test(record.installationGeneration) ||
    typeof record.clientRequestId !== 'string' ||
    !UUID_V4.test(record.clientRequestId) ||
    !Number.isSafeInteger(record.expectedGrantGeneration) ||
    (record.expectedGrantGeneration as number) < 0 ||
    (record.expectedGrantGeneration as number) > MAX_SAFE_INTEGER ||
    (record.deviceRegistrationId !== null &&
      (typeof record.deviceRegistrationId !== 'string' ||
        !UUID_V4.test(record.deviceRegistrationId)))
  )
    return null;
  return {
    schemaVersion: 'native-share-grant-mutation.v1',
    installationId: record.installationId,
    installationGeneration: record.installationGeneration,
    clientRequestId: record.clientRequestId,
    expectedGrantGeneration: record.expectedGrantGeneration as number,
    deviceRegistrationId: record.deviceRegistrationId as string | null,
  };
}

async function loadShareModule(): Promise<ShareGrantNativeModule> {
  const imported = await import('../../../modules/pinpop-share-ingestion');
  return imported.default;
}

export interface NativeShareGrantRegistrationController {
  readonly status: ShareGrantRegistrationState;
  /** True while a grant that was already ready for this login is checked again (foreground return, token refresh). */
  readonly revalidating?: boolean;
  readonly canRetry: boolean;
  readonly retry: () => void;
  /** Nonsecret support code of the last failed preparation, shown only while unavailable. */
  readonly diagnosticCode?: string | null;
}

type GrantOptions = Readonly<{
  enabled: boolean;
  authenticated: boolean;
  clearLocalCredential: boolean;
  sessionReady?: boolean;
  storageReady?: boolean;
  bindingReady: boolean;
  deviceRegistrationId: string | null;
  deviceClientGeneration?: number | null;
  principalEpoch: number;
  /** Called once a bounded share installation reset rotated the native installation. */
  onInstallationReset?: () => void;
  /** Installation epoch of the reported device binding; a binding from before a reset is never used. */
  bindingEpoch?: number;
  issue: (
    installationId: string,
    input: Readonly<{
      clientRequestId: string;
      installationGeneration: string;
      expectedGrantGeneration: number;
      deviceRegistrationId: string | null;
    }>,
    signal: AbortSignal,
  ) => Promise<ExtractionJobRequestResult<NativeShareIngestionGrant>>;
}>;

function confirmedBinding(options: GrantOptions): ShareDeviceBinding | undefined {
  if (!options.bindingReady) return undefined;
  if (options.deviceRegistrationId === null) return { deviceRegistrationId: null, deviceClientGeneration: null };
  return Number.isSafeInteger(options.deviceClientGeneration) && (options.deviceClientGeneration ?? 0) > 0
    ? { deviceRegistrationId: options.deviceRegistrationId, deviceClientGeneration: options.deviceClientGeneration! }
    : undefined;
}
const UNBOUND: ShareDeviceBinding = { deviceRegistrationId: null, deviceClientGeneration: null };

type PublicationFailure = Readonly<{ code: ShareGrantDiagnosticCode; httpStatus: number | null }>;
type PublicationResult =
  | { kind: 'ready'; generation: number }
  | { kind: 'reissue' }
  | { kind: 'conflict'; failure: PublicationFailure }
  | { kind: 'unavailable'; retryAt: number | null; unchanged: boolean; failure: PublicationFailure | null };

const CONFLICT_CODES: ReadonlySet<string> = new Set(['GRANT_GENERATION_CONFLICT', 'IDEMPOTENCY_CONFLICT']);
const DIAGNOSTIC_PROBLEM_CODES: ReadonlySet<string> = new Set([
  'GRANT_REISSUE_REQUIRED', 'RATE_LIMITED', 'FEATURE_UNAVAILABLE', 'NOT_FOUND', 'REQUEST_INVALID',
]);
function problemFailure(code: string, status: number): PublicationFailure {
  return { code: (DIAGNOSTIC_PROBLEM_CODES.has(code) || CONFLICT_CODES.has(code) ? code : 'OTHER_PROBLEM') as ShareGrantDiagnosticCode,
    httpStatus: Number.isSafeInteger(status) && status >= 100 && status <= 599 ? status : null };
}

async function issueAndPublish(
  nativeModule: ShareGrantNativeModule,
  issue: GrantOptions['issue'],
  journal: ShareGrantMutationJournal,
  signal: AbortSignal,
): Promise<PublicationResult> {
  const unavailable = { kind: 'unavailable', retryAt: null, unchanged: false, failure: null } as const;
  const failed = (code: ShareGrantDiagnosticCode, httpStatus: number | null = null) =>
    ({ ...unavailable, failure: { code, httpStatus } });
  if (signal.aborted || journal.expectedGrantGeneration >= MAX_SAFE_INTEGER) return unavailable;
  const serializedJournal = canonicalJournal(journal);
  await nativeModule.writeGrantMutationJournal(serializedJournal);
  let outcomeUnknown = false;
  for (let attempt = 0; attempt < 3; attempt += 1) {
    const response = await awaitNativeRegistration(issue(journal.installationId, {
      clientRequestId: journal.clientRequestId,
      installationGeneration: journal.installationGeneration,
      expectedGrantGeneration: journal.expectedGrantGeneration,
      deviceRegistrationId: journal.deviceRegistrationId,
    }, signal), signal);
    if (signal.aborted) return unavailable;
    if (response.kind === 'transport') {
      outcomeUnknown ||= response.outcomeUnknown;
      if (attempt < 2) {
        await waitForNativeRegistrationRetry(attempt === 0 ? 500 : 1500, signal);
        continue;
      }
      return { ...failed('TRANSPORT'), retryAt: Date.now() + 5000 };
    }
    if (response.kind === 'success') {
      const expiresAt = Date.parse(response.value.expiresAt);
      if (response.value.generation !== journal.expectedGrantGeneration + 1 ||
          !Number.isFinite(expiresAt) || expiresAt <= response.serverTimeMs) return failed('INVALID_RESPONSE', 200);
      const publication = toNativeShareGrantPublication(response.value);
      const committed = await nativeModule.commitGrantMutation(serializedJournal, publication);
      return committed ? { kind: 'ready', generation: response.value.generation } : failed('COMMIT_REJECTED');
    }
    if (response.kind === 'problem') {
      if (response.problem.code === 'GRANT_REISSUE_REQUIRED') return { kind: 'reissue' };
      const failure = problemFailure(response.problem.code, response.problem.status);
      if (CONFLICT_CODES.has(response.problem.code)) return { kind: 'conflict', failure };
      if (response.problem.status === 429 || response.problem.status === 503) {
        return { kind: 'unavailable', unchanged: !outcomeUnknown, failure,
          retryAt: response.retryAfterMs === null ? null : Date.now() + (response.retryAfterMs ?? 60_000) };
      }
      return { ...unavailable, failure };
    }
    if (response.kind === 'auth-problem') return { ...unavailable, failure: problemFailure('OTHER_PROBLEM', response.problem.status) };
    if (response.kind === 'invalid-response') return failed('INVALID_RESPONSE');
    return failed('OTHER_PROBLEM');
  }
  return unavailable;
}

export function useNativeShareGrantRegistration(options: GrantOptions): NativeShareGrantRegistrationController {
  const [status, setStatus] = useState<ShareGrantRegistrationState>('idle');
  const [canRetry, setCanRetry] = useState(false);
  const [revalidating, setRevalidating] = useState(false);
  const [diagnosticCode, setDiagnosticCode] = useState<string | null>(null);
  // One automatic reset per principal in this process (R6).
  const resetPrincipalRef = useRef<number | null>(null);
  // Counts resets in step with the composition's installation epoch.
  const installationEpochRef = useRef(0);
  const currentBinding = () => (optionsRef.current.bindingEpoch ?? 0) === installationEpochRef.current
    ? confirmedBinding(optionsRef.current) : undefined;
  const [foregroundRevision, setForegroundRevision] = useState(0);
  const optionsRef = useRef(options);
  optionsRef.current = options;
  const operationQueue = useRef<Promise<void>>(Promise.resolve());
  const abortRef = useRef<AbortController | null>(null);
  const activeRef = useRef(false);
  const deferredBinding = useRef(false);
  const previousAppState = useRef(AppState.currentState);
  const statusRef = useRef<ShareGrantRegistrationState>('idle');
  // A ready grant stays published while the same login re-converges, so that check is quiet.
  const readyOnceRef = useRef(false);
  const retryAtRef = useRef<number | null>(null);
  const pendingCooldown = useRef<{ installationId: string; installationGeneration: string; clientRequestId: string; deadline: number } | null>(null);
  const retryTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const startRef = useRef<() => void>(() => undefined);
  const setResult = (next: ShareGrantRegistrationState, retryAt: number | null = null) => {
    statusRef.current = next;
    if (next === 'ready') { readyOnceRef.current = true; setDiagnosticCode(null); }
    else if (next === 'unavailable') readyOnceRef.current = false;
    setStatus(next);
    setRevalidating(next === 'preparing' && readyOnceRef.current);
    retryAtRef.current = retryAt;
    setCanRetry(retryAt !== null && retryAt <= Date.now());
    if (retryTimer.current !== null) clearTimeout(retryTimer.current);
    retryTimer.current = retryAt !== null && retryAt > Date.now()
      ? setTimeout(() => { retryTimer.current = null; setCanRetry(true); }, retryAt - Date.now()) : null;
  };

  useEffect(() => {
    const subscription = AppState.addEventListener('change', next => {
      const previous = previousAppState.current;
      previousAppState.current = next;
      if (next === 'active') {
        if (previous !== 'active') setForegroundRevision(value => value + 1);
      } else {
        abortRef.current?.abort();
        if (retryTimer.current !== null) clearTimeout(retryTimer.current);
        retryAtRef.current = null;
        setCanRetry(false);
      }
    });
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    const lifecycle = new AbortController();
    abortRef.current?.abort();
    abortRef.current = lifecycle;
    activeRef.current = false;
    deferredBinding.current = false;
    if (!options.enabled || Platform.OS !== 'ios' || options.clearLocalCredential) {
      readyOnceRef.current = false;
      setDiagnosticCode(null);
    }
    setResult('idle');
    startRef.current = () => undefined;
    if (!options.enabled || Platform.OS !== 'ios') return () => lifecycle.abort();
    if (options.clearLocalCredential) {
      pendingCooldown.current = null;
      // Enqueue before loading the module so the next principal cannot overtake
      // this clear. Finish an admitted clear even if this lifecycle is cancelled.
      void enqueueNativeSharedStateMutation(async () => {
        const nativeModule = await loadShareModule();
        await nativeModule.clearSharedState();
        await removeShareGrantBindingHint();
        await removeShareGrantDiagnostic();
      })
        .catch(() => { if (!lifecycle.signal.aborted) setResult('unavailable'); });
    } else if (options.authenticated && options.sessionReady !== false && options.storageReady !== false && AppState.currentState === 'active') {
      const start = () => {
        if (activeRef.current || lifecycle.signal.aborted) return;
        activeRef.current = true;
        setResult('preparing');
        let convergedSuccessfully = false;
        const readBinding = currentBinding;
        const run = async () => {
          if (lifecycle.signal.aborted) return;
          const nativeModule = withNativeSharedStateTransactions(await loadShareModule(), lifecycle.signal);
          let installation = await nativeModule.prepareInstallation();
          const principal = optionsRef.current.principalEpoch;
          let phase: ShareGrantDiagnosticPhase = 'INITIAL';
          let resetDone = false;
          const recordFailure = async (failure: PublicationFailure, conflict: boolean, expected: number) => {
            const value: ShareGrantFailure = { ...failure, phase, expected: expected === 0 ? 'ZERO' : 'POSITIVE',
              at: diagnosticMinute(Date.now()) };
            setDiagnosticCode(shareGrantDiagnosticCode(value));
            try {
              const store = await loadShareGrantDiagnosticStore(lifecycle.signal);
              await store.write(withShareGrantFailure(await store.read(), value, conflict));
            } catch {
              // The visible code above still helps support; a lost record never changes the grant result.
            }
          };
          // R6(b): one bounded installation reset per cycle, process principal and 24 hours.
          const automaticReset = async (): Promise<boolean> => {
            if (resetDone || resetPrincipalRef.current === principal || lifecycle.signal.aborted ||
                AppState.currentState !== 'active' || !optionsRef.current.authenticated ||
                optionsRef.current.principalEpoch !== principal) return false;
            let store: Awaited<ReturnType<typeof loadShareGrantDiagnosticStore>>;
            let current: ShareGrantDiagnostic;
            try {
              store = await loadShareGrantDiagnosticStore(lifecycle.signal);
              current = await store.read();
              if (automaticResetRecentlyUsed(current, Date.now())) return false;
              await store.write(withAutomaticReset(current, Date.now()));
            } catch {
              return false;
            }
            if (lifecycle.signal.aborted || optionsRef.current.principalEpoch !== principal) return false;
            resetPrincipalRef.current = principal;
            resetDone = true;
            try {
              await nativeModule.resetShareInstallation();
            } finally {
              // The native installation may have rotated even if this lifecycle was cancelled right after;
              // keep the composition's epoch in step so no binding from before the reset is reused.
              installationEpochRef.current += 1;
              optionsRef.current.onInstallationReset?.();
              await removeShareGrantBindingHint().catch(() => undefined);
            }
            installation = await nativeModule.prepareInstallation();
            phase = 'POST_RESET';
            return true;
          };
          const pendingText = await nativeModule.readGrantMutationJournal();
          let pending = parseShareGrantMutationJournal(pendingText);
          if (pendingText !== null && pending === null) throw new Error('Malformed grant journal');
          if (pending !== null && (pending.installationId !== installation.installationId ||
              pending.installationGeneration !== installation.installationGeneration)) {
            await recordFailure({ code: 'FOREIGN_JOURNAL', httpStatus: null }, true, pending.expectedGrantGeneration);
            if (!await automaticReset()) throw new Error('Foreign grant journal');
            pending = null;
          }
          if (pending !== null) phase = 'REPLAY';
          const metadata = pending === null && !resetDone ? await nativeModule.readGrantMetadata() : null;
          // R3: a keychain copy removed by the extension does not erase the committed generation.
          const lastCommitted = resetDone ? null : await nativeModule.readLastCommittedGrantGeneration();
          if (lifecycle.signal.aborted) return;
          const hintStore = await loadShareGrantBindingHintStore(lifecycle.signal);
          const storedHint = resetDone ? null : await hintStore.readHint();
          let hint = storedHint?.installationId === installation.installationId &&
            storedHint.installationGeneration === installation.installationGeneration
            ? storedHint : emptyShareGrantBindingHint(installation);
          // Recover the narrow crash window after native CAS but before hint
          // publication. The original intent, never today's device version, wins.
          if (pending === null && metadata !== null && hint.intent !== null &&
              metadata.generation === hint.intent.expectedGrantGeneration + 1 &&
              metadata.deviceRegistrationId === hint.intent.deviceRegistrationId) {
            hint = { ...hint, committed: { grantGeneration: metadata.generation,
              deviceRegistrationId: hint.intent.deviceRegistrationId, deviceClientGeneration: hint.intent.deviceClientGeneration }, intent: null };
            await hintStore.writeHint(hint);
          }
          const currentBinding = resetDone ? UNBOUND : readBinding();
          const stillUsable = metadata !== null && Date.parse(metadata.expiresAt) > Date.now();
          const provenBinding = metadata !== null && hint.committed?.grantGeneration === metadata.generation &&
            hint.committed.deviceRegistrationId === metadata.deviceRegistrationId ? hint.committed : undefined;
          const bindingMatches = sameShareDeviceBinding(provenBinding, currentBinding) ||
            (metadata?.deviceRegistrationId === null && currentBinding?.deviceRegistrationId === null);
          if (pending === null && stillUsable && (currentBinding === undefined ||
              (bindingMatches && Date.parse(metadata.expiresAt) > Date.now() + SHARE_GRANT_PROACTIVE_RENEWAL_MS))) {
            convergedSuccessfully = true;
            setResult('ready');
            return;
          }
          const baseGeneration = metadata?.generation ?? lastCommitted ?? 0;
          // An orphan intent predates the native journal write. Reuse it only
          // against the same native generation; it is not a generation authority.
          const orphan = pending === null && hint.intent?.expectedGrantGeneration === baseGeneration
            ? hint.intent : null;
          let journal: ShareGrantMutationJournal = pending ?? {
            schemaVersion: 'native-share-grant-mutation.v1', ...installation,
            clientRequestId: orphan?.clientRequestId ?? Crypto.randomUUID(), expectedGrantGeneration: baseGeneration,
            deviceRegistrationId: (orphan ?? currentBinding ?? UNBOUND).deviceRegistrationId,
          };
          let intent: ShareBindingIntent | null = pending !== null ? matchingShareBindingIntent(hint, pending) :
            orphan ?? { clientRequestId: journal.clientRequestId, expectedGrantGeneration: journal.expectedGrantGeneration,
              ...(currentBinding ?? UNBOUND) };
          const cooldown = pendingCooldown.current;
          if (cooldown !== null && cooldown.installationId === journal.installationId &&
              cooldown.installationGeneration === journal.installationGeneration && cooldown.clientRequestId === journal.clientRequestId && cooldown.deadline > Date.now()) {
            setResult('unavailable', cooldown.deadline);
            return;
          }
          let reissued = false;
          let rebound = false;
          let knownRetried = false;
          const freshJournal = (expected: number, binding: ShareDeviceBinding) => {
            journal = { schemaVersion: 'native-share-grant-mutation.v1', ...installation, clientRequestId: Crypto.randomUUID(),
              expectedGrantGeneration: expected, deviceRegistrationId: binding.deviceRegistrationId };
            intent = { clientRequestId: journal.clientRequestId, expectedGrantGeneration: expected,
              deviceRegistrationId: binding.deviceRegistrationId, deviceClientGeneration: binding.deviceClientGeneration };
          };
          if (resetDone) {
            hint = emptyShareGrantBindingHint(installation);
            freshJournal(0, UNBOUND);
          }
          for (;;) {
            // New mutations durably bind their original device generation before
            // native journalling/HTTP. Legacy pending journals replay unchanged.
            if (intent !== null) {
              hint = { ...hint, intent };
              await hintStore.writeHint(hint);
            }
            const result = await issueAndPublish(nativeModule, optionsRef.current.issue, journal, lifecycle.signal);
            if (lifecycle.signal.aborted) return;
            if (result.kind === 'unavailable' && result.retryAt !== null) {
              pendingCooldown.current = { installationId: journal.installationId, installationGeneration: journal.installationGeneration,
                clientRequestId: journal.clientRequestId, deadline: result.retryAt };
            } else if (result.kind === 'ready') pendingCooldown.current = null;
            const latestBinding = resetDone ? undefined : readBinding();
            if (result.kind === 'reissue' && !reissued && journal.expectedGrantGeneration < MAX_SAFE_INTEGER) {
              reissued = true;
              phase = 'REISSUE';
              const nextBinding = latestBinding ?? intent ?? UNBOUND;
              journal = { ...journal, clientRequestId: Crypto.randomUUID(),
                expectedGrantGeneration: journal.expectedGrantGeneration + 1, deviceRegistrationId: nextBinding.deviceRegistrationId };
              intent = { clientRequestId: journal.clientRequestId, expectedGrantGeneration: journal.expectedGrantGeneration,
                deviceRegistrationId: nextBinding.deviceRegistrationId, deviceClientGeneration: nextBinding.deviceClientGeneration };
              continue;
            }
            if (result.kind === 'conflict') {
              // Only a device rebind of a still-valid grant keeps it; a renewal conflict means the
              // server is elsewhere and goes through the bounded ladder.
              const rebindOfUsableGrant = stillUsable && !bindingMatches && !resetDone && !knownRetried;
              if (rebindOfUsableGrant && phase === 'INITIAL') phase = 'REBIND';
              await recordFailure(result.failure, true, journal.expectedGrantGeneration);
              if (rebound || rebindOfUsableGrant) {
                setResult('ready');
                return;
              }
              // The rejected request created no credential, so its journal may be replaced.
              {
                const known = resetDone ? null : metadata?.generation ?? lastCommitted;
                if (!knownRetried && known !== null && known !== journal.expectedGrantGeneration) {
                  knownRetried = true;
                  phase = 'KNOWN_RETRY';
                  freshJournal(known, latestBinding ?? UNBOUND);
                  continue;
                }
                if (await automaticReset()) {
                  hint = emptyShareGrantBindingHint(installation);
                  freshJournal(0, UNBOUND);
                  continue;
                }
              }
              setResult('unavailable');
              return;
            }
            if (result.kind === 'ready') {
              // A legacy bound replay cannot prove its device generation. Keep it
              // unproven until a fresh confirmed binding is safely published.
              const publishedBinding = intent ?? (journal.deviceRegistrationId === null ? UNBOUND : undefined);
              hint = { ...hint, intent: null, committed: publishedBinding === undefined ? null : {
                grantGeneration: result.generation, deviceRegistrationId: publishedBinding.deviceRegistrationId,
                deviceClientGeneration: publishedBinding.deviceClientGeneration } };
              await hintStore.writeHint(hint);
              if (!rebound && latestBinding !== undefined && !sameShareDeviceBinding(publishedBinding, latestBinding)) {
                rebound = true;
                phase = 'REBIND';
                journal = { ...journal, clientRequestId: Crypto.randomUUID(),
                  expectedGrantGeneration: result.generation, deviceRegistrationId: latestBinding.deviceRegistrationId };
                intent = { clientRequestId: journal.clientRequestId, expectedGrantGeneration: journal.expectedGrantGeneration, ...latestBinding };
                continue;
              }
              convergedSuccessfully = true;
              setResult('ready');
              try {
                const store = await loadShareGrantDiagnosticStore(lifecycle.signal);
                const current = await store.read();
                const next = withShareGrantSuccess(current);
                if (next !== current) await store.write(next);
              } catch {
                // A stale streak count never changes the grant result.
              }
            } else if (result.kind === 'unavailable' && result.unchanged && stillUsable && !reissued && !rebound && !knownRetried && !resetDone) setResult('ready');
            else {
              if (result.kind === 'unavailable' && result.failure !== null) {
                await recordFailure(result.failure, false, journal.expectedGrantGeneration);
              }
              setResult('unavailable', result.kind === 'unavailable' ? result.retryAt : null);
            }
            return;
          }
        };
        const operation = operationQueue.current.catch(() => undefined).then(run);
        operationQueue.current = operation;
        void operation.catch(() => {
          if (!lifecycle.signal.aborted) setResult('unavailable');
        }).finally(() => {
          if (!lifecycle.signal.aborted) {
            activeRef.current = false;
            if (deferredBinding.current && convergedSuccessfully) {
              deferredBinding.current = false;
              startRef.current();
            }
          }
        });
      };
      startRef.current = start;
      start();
    }
    return () => {
      lifecycle.abort();
      if (retryTimer.current !== null) clearTimeout(retryTimer.current);
      startRef.current = () => undefined;
    };
  }, [options.enabled, options.authenticated, options.clearLocalCredential, options.sessionReady, options.storageReady,
      options.principalEpoch, foregroundRevision]);

  // Binding events may converge a ready grant but cannot restart an exhausted
  // retry budget. In-flight publication reads the latest confirmed binding.
  useEffect(() => {
    if (options.bindingReady) {
      if (activeRef.current) deferredBinding.current = true;
      else if (statusRef.current === 'ready') startRef.current();
    }
  }, [options.bindingReady, options.deviceRegistrationId, options.deviceClientGeneration]);

  const retry = useCallback(() => {
    if (AppState.currentState === 'active' && !activeRef.current && retryAtRef.current !== null && Date.now() >= retryAtRef.current) {
      startRef.current();
    }
  }, []);
  return { status, revalidating, canRetry, retry, diagnosticCode: status === 'unavailable' ? diagnosticCode : null };
}
