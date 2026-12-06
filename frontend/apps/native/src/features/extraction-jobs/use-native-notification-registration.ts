import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, Platform } from 'react-native';
import * as Crypto from 'expo-crypto';
import type { DevicePushToken, NotificationPermissionsStatus } from 'expo-notifications';
import type { NativeNotificationDevice } from '@pinpop/shared/extraction-job';

import type { ExtractionJobRequestResult } from './extraction-job-request';
import {
  canonicalDeviceMutationJournal,
  normalizeApnsToken,
  parseDeviceMutationJournal,
  type DeviceMutationJournal,
  type NativeNotificationPermission,
  type NativeNotificationPutBody,
} from './native-notification-registration-model';
import { withNativeSharedStateTransactions, waitForNativeRegistrationRetry } from './native-shared-state-mutation-coordinator';

class RetryableRegistrationError extends Error {}

async function acquirePushToken(operation: Promise<DevicePushToken>, signal: AbortSignal) {
  try { return await waitForMutation(operation, signal); }
  catch (error) {
    if (signal.aborted) throw error;
    throw new RetryableRegistrationError('APNs token temporarily unavailable');
  }
}

function requireTransportRecovery(result: { readonly kind: string }) {
  if (result.kind === 'transport') throw new RetryableRegistrationError('Device request temporarily unavailable');
}

function generationConflict(result: ExtractionJobRequestResult<NativeNotificationDevice>) {
  return result.kind === 'problem' && result.problem.code === 'DEVICE_GENERATION_CONFLICT';
}

function bindingConflict(result: ExtractionJobRequestResult<NativeNotificationDevice>) {
  return result.kind === 'problem' && result.problem.code === 'DEVICE_BINDING_CONFLICT';
}

function tokenBindingChanged(previous: NativeNotificationPutBody, current: NativeNotificationPutBody) {
  return previous.token !== current.token || previous.environment !== current.environment ||
    previous.bundleId !== current.bundleId;
}

const MAX_SAFE_INTEGER = 9_007_199_254_740_991;
const MUTATION_TIMEOUT_MS = 30_000;

// Native token acquisition can remain pending when APNs is unreachable. Race each
// step against cancellation so a late native response cannot resume an old owner.
function waitForMutation<T>(pending: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const aborted = () => reject(new Error('Notification registration cancelled'));
    if (signal.aborted) {
      void pending.catch(() => undefined);
      aborted();
      return;
    }
    signal.addEventListener('abort', aborted, { once: true });
    pending.then(
      (value) => {
        signal.removeEventListener('abort', aborted);
        if (signal.aborted) aborted();
        else resolve(value);
      },
      (error: unknown) => {
        signal.removeEventListener('abort', aborted);
        reject(error);
      },
    );
  });
}

interface DeviceNativeModule {
  prepareInstallation(): Promise<{
    readonly installationId: string;
    readonly installationGeneration: string;
  }>;
  writeDeviceMutationJournal(canonicalJson: string): Promise<void>;
  readDeviceMutationJournal(): Promise<string | null>;
  commitDeviceRegistrationMutation(
    canonicalJson: string,
    metadata: {
      readonly deviceRegistrationId: string;
      readonly clientGeneration: number;
      readonly bodyVerifier: string;
    },
  ): Promise<boolean>;
  commitDeviceRevocationMutation(canonicalJson: string): Promise<boolean>;
  readDeviceRegistrationMetadata(): Promise<{
    readonly deviceRegistrationId: string;
    readonly clientGeneration: number;
    readonly bodyVerifier: string;
  } | null>;
  readDeviceGenerationHighWater(): Promise<number | null>;
  writeNotificationPreference(enabled: boolean): Promise<void>;
  readNotificationPreference(): Promise<boolean | null>;
}

export type NativeNotificationRegistrationStatus =
  'unavailable' | 'signed-out' | 'not-determined' | 'denied' | 'registering' | 'enabled' | 'error';

async function loadNativeModule(signal: AbortSignal): Promise<DeviceNativeModule> {
  const imported = await import('../../../modules/pinpop-share-ingestion');
  return withNativeSharedStateTransactions(imported.default, signal);
}

async function loadNotifications() {
  return import('expo-notifications');
}

function permissionFrom(value: NotificationPermissionsStatus): NativeNotificationPermission {
  switch (value.ios?.status) {
    case 2:
      return 'AUTHORIZED';
    case 3:
      return 'PROVISIONAL';
    case 1:
    case 4:
      return 'DENIED';
    default:
      return 'NOT_DETERMINED';
  }
}

async function bodyVerifier(value: object): Promise<string> {
  const digest = await Crypto.digestStringAsync(
    Crypto.CryptoDigestAlgorithm.SHA256,
    JSON.stringify(value),
    {
      encoding: Crypto.CryptoEncoding.HEX,
    },
  );
  return digest.toLowerCase();
}

type RegistrationProjection = Readonly<{
  body: NativeNotificationPutBody;
  completionPolicy: 'hybrid-v1' | undefined;
  verifier: string;
}>;

async function previousPolicyForToken(
  body: NativeNotificationPutBody,
  verifier: string,
  signal: AbortSignal,
): Promise<RegistrationProjection | null> {
  for (const permission of ['AUTHORIZED', 'PROVISIONAL'] as const) {
    const previous = { ...body, permission };
    for (const completionPolicy of [undefined, 'hybrid-v1'] as const) {
      const digest = await waitForMutation(bodyVerifier(completionPolicy ? { body: previous, completionPolicy } : previous), signal);
      if (digest === verifier) return { body: previous, completionPolicy, verifier };
    }
  }
  return null;
}

function parsedJournal(value: string | null): DeviceMutationJournal | null {
  const parsed = parseDeviceMutationJournal(value);
  if (value !== null && parsed === null) throw new Error('Device mutation journal is malformed');
  return parsed;
}

export interface ConfirmedNativeNotificationBinding {
  readonly deviceRegistrationId: string;
  readonly clientGeneration: number;
}

export interface NativeNotificationRegistrationController {
  readonly status: NativeNotificationRegistrationStatus;
  readonly syncPending?: boolean;
  readonly deviceRegistrationId: string | null;
  readonly bindingReady: boolean;
  readonly enable: () => void;
  readonly disable: () => void;
}

export function useNativeNotificationRegistration(
  options: Readonly<{
    enabled: boolean;
    hybridCompletion?: boolean;
    authenticated: boolean;
    clearLocalCredential: boolean;
    principalEpoch: number;
    /** Increments when the share installation was reset; a new installation needs a fresh registration. */
    installationEpoch?: number;
    sessionReady?: boolean;
    put: (
      installationId: string,
      input: Readonly<{
        completionMode?: 'HYBRID' | 'MANUAL';
        installationGeneration: string;
        clientGeneration: number;
        platform: 'IOS';
        token: string;
        environment: 'SANDBOX' | 'PRODUCTION';
        bundleId: string;
        permission: 'AUTHORIZED' | 'PROVISIONAL';
      }>,
      signal: AbortSignal,
    ) => Promise<ExtractionJobRequestResult<NativeNotificationDevice>>;
    remove: (
      installationId: string,
      input: Readonly<{ installationGeneration: string; clientGeneration: number }>,
      signal: AbortSignal,
    ) => Promise<ExtractionJobRequestResult<null>>;
  }>,
): NativeNotificationRegistrationController & {
  readonly storageReady: boolean;
  readonly confirmedBinding: ConfirmedNativeNotificationBinding | null;
  /** Installation epoch the reported binding belongs to. */
  readonly bindingEpoch: number;
} {
  const [status, setStatus] = useState<NativeNotificationRegistrationStatus>('not-determined');
  const [syncPending, setSyncPending] = useState(false);
  const confirmedPrincipal = useRef<number | null>(null);
  const confirmedInstallationEpoch = useRef(0);
  const [deviceBinding, setDeviceBinding] = useState<ConfirmedNativeNotificationBinding | null>(null);
  const [foregroundRevision, setForegroundRevision] = useState(0);
  const [resolvedBinding, setResolvedBinding] = useState<{
    principalEpoch: number;
    foregroundRevision: number;
    /** A share installation reset leaves the old binding unresolved until the new installation restores. */
    installationEpoch?: number;
  } | null>(null);
  const [restoredMetadata, setRestoredMetadata] = useState<{ principalEpoch: number; foregroundRevision: number } | null>(null);
  const foregroundRevisionRef = useRef(foregroundRevision);
  foregroundRevisionRef.current = foregroundRevision;
  const requestRegistration = useRef(0);
  const removeNowRef = useRef<(signal: AbortSignal) => Promise<void>>(async () => undefined);
  const explicitMutationAbortRef = useRef<AbortController | null>(null);
  const restorationAbortRef = useRef<AbortController | null>(null);
  const confirmedVerifierRef = useRef<string | null>(null);
  const mutationQueue = useRef<Promise<void>>(Promise.resolve());
  const notificationWantedRef = useRef(false);
  const listenerAbortRef = useRef<AbortController | null>(null);
  const previousAppState = useRef(AppState.currentState);
  const queuedOperations = useRef(0);
  const lastRequestedToken = useRef<string | null>(null);
  const deferredToken = useRef<DevicePushToken | null>(null);
  const drainDeferredToken = useRef<() => void>(() => undefined);
  const optionsRef = useRef(options);
  optionsRef.current = options;

  const registrationConfirmed = useCallback((principal: number) => {
    if (principal !== optionsRef.current.principalEpoch) return;
    confirmedPrincipal.current = principal;
    setSyncPending(false);
    setStatus('enabled');
  }, []);
  const registrationFailed = useCallback((error: unknown, lastConfirmedOnInstall = false) => {
    if (error instanceof RetryableRegistrationError && notificationWantedRef.current &&
        (lastConfirmedOnInstall || confirmedPrincipal.current === optionsRef.current.principalEpoch)) {
      setSyncPending(true);
      setStatus('enabled');
    } else {
      confirmedPrincipal.current = null;
      setDeviceBinding(null);
      setSyncPending(false);
      setStatus('error');
    }
  }, []);

  const registerNow = useCallback(
    async (prompt: boolean, signal: AbortSignal, observedToken?: DevicePushToken) => {
      if (!optionsRef.current.authenticated || optionsRef.current.sessionReady === false || AppState.currentState !== 'active' || Platform.OS !== 'ios') return;
      if (signal.aborted) return;
      if (observedToken !== undefined && !notificationWantedRef.current) return;
      const principal = optionsRef.current.principalEpoch;
      if (confirmedPrincipal.current !== principal) setStatus('registering');
      const [Notifications, Application, nativeModule] = await waitForMutation(
        Promise.all([loadNotifications(), import('expo-application'), loadNativeModule(signal)]),
        signal,
      );
      const installation = await waitForMutation(nativeModule.prepareInstallation(), signal);
      let [existing, highWater] = await waitForMutation(
        Promise.all([
          nativeModule.readDeviceRegistrationMetadata(),
          nativeModule.readDeviceGenerationHighWater(),
        ]),
        signal,
      );
      let permissions = await waitForMutation(Notifications.getPermissionsAsync(), signal);
      if (prompt && permissionFrom(permissions) === 'NOT_DETERMINED') {
        permissions = await waitForMutation(
          Notifications.requestPermissionsAsync({
            ios: { allowAlert: true, allowBadge: true, allowSound: true },
          }),
          signal,
        );
      }
      const permission = permissionFrom(permissions);
      if (permission !== 'AUTHORIZED' && permission !== 'PROVISIONAL') {
        confirmedPrincipal.current = null;
        setSyncPending(false);
        await removeNowRef.current(signal);
        if (signal.aborted) return;
        setStatus(permission === 'DENIED' ? 'denied' : 'not-determined');
        return;
      }
      const bundleId = Application.applicationId;
      // The listener already supplies the token. Querying it from the listener
      // emits another token event and creates an endless registration loop.
      const tokenResult =
        observedToken ?? (await acquirePushToken(Notifications.getDevicePushTokenAsync(), signal));
      const token = tokenResult.type === 'ios' ? normalizeApnsToken(tokenResult.data) : null;
      if (bundleId === null || token === null || !/^[\x21-\x7e]{1,255}$/.test(bundleId)) {
        throw new Error('Native APNs registration metadata is unavailable');
      }
      lastRequestedToken.current = token;
      const apnsEnvironment = await waitForMutation(
        Application.getIosPushNotificationServiceEnvironmentAsync(),
        signal,
      );
      let environment: 'SANDBOX' | 'PRODUCTION' | null =
        apnsEnvironment === 'development'
          ? 'SANDBOX'
          : apnsEnvironment === 'production'
            ? 'PRODUCTION'
            : null;
      if (apnsEnvironment === null) {
        // TestFlight can return no APNs environment from its provisioning profile.
        // Only the native App Store release type permits a production fallback.
        const releaseType = await waitForMutation(
          Application.getIosApplicationReleaseTypeAsync(),
          signal,
        );
        if (releaseType === Application.ApplicationReleaseType.APP_STORE) {
          environment = 'PRODUCTION';
        }
      }
      if (environment === null) {
        throw new Error('Native APNs environment is unavailable');
      }
      const body: NativeNotificationPutBody = {
        platform: 'IOS',
        token,
        environment,
        bundleId,
        permission,
      };
      const completionPolicy = optionsRef.current.hybridCompletion ? 'hybrid-v1' as const : undefined;
      const verifier = await waitForMutation(bodyVerifier(completionPolicy ? { body, completionPolicy } : body), signal);
      const pending = parsedJournal(
        await waitForMutation(nativeModule.readDeviceMutationJournal(), signal),
      );
      let committedMetadata = existing;
      let reconfirmationRejected = false;
      let previousBodyVerified = false;
      if (pending !== null) {
        if (
          pending.installationId !== installation.installationId ||
          pending.installationGeneration !== installation.installationGeneration
        ) {
          throw new Error('A different device mutation is still unresolved');
        }
        const pendingJournal = canonicalDeviceMutationJournal(pending);
        if (pending.operation === 'PUT' && pending.body !== null) {
          if (
            (await waitForMutation(bodyVerifier(pending.completionPolicy ? { body: pending.body, completionPolicy: pending.completionPolicy } : pending.body), signal)) !== pending.bodyVerifier
          ) {
            throw new Error('Device registration recovery body is malformed');
          }
          const recovered = await waitForMutation(
            optionsRef.current.put(
              installation.installationId,
              {
                ...pending.body,
                completionMode: pending.completionPolicy ? 'HYBRID' : 'MANUAL',
                installationGeneration: installation.installationGeneration,
                clientGeneration: pending.clientGeneration,
              },
              signal,
            ),
            signal,
          );
          requireTransportRecovery(recovered);
          const exactReconfirmation = existing?.clientGeneration === pending.clientGeneration &&
            existing.bodyVerifier === pending.bodyVerifier;
          reconfirmationRejected = exactReconfirmation && (generationConflict(recovered) ||
            (bindingConflict(recovered) && tokenBindingChanged(pending.body, body)));
          if (!reconfirmationRejected) {
            if (
              recovered.kind !== 'success' ||
              recovered.value.clientGeneration !== pending.clientGeneration
            ) {
              throw new Error('Device registration recovery was rejected');
            }
            if (signal.aborted) return;
            const committed = await waitForMutation(
              nativeModule.commitDeviceRegistrationMutation(pendingJournal, {
                deviceRegistrationId: recovered.value.deviceRegistrationId,
                clientGeneration: recovered.value.clientGeneration,
                bodyVerifier: pending.bodyVerifier,
              }),
              signal,
            );
            if (!committed) throw new Error('Device registration commit was superseded');
            committedMetadata = {
              deviceRegistrationId: recovered.value.deviceRegistrationId,
              clientGeneration: recovered.value.clientGeneration,
              bodyVerifier: pending.bodyVerifier,
            };
            existing = committedMetadata;
            highWater = pending.clientGeneration;
            previousBodyVerified = true;
            if (pending.bodyVerifier === verifier) {
              confirmedVerifierRef.current = verifier;
              setDeviceBinding({ deviceRegistrationId: recovered.value.deviceRegistrationId, clientGeneration: recovered.value.clientGeneration });
              registrationConfirmed(principal);
              return;
            }
          }
        } else if (pending.operation === 'DELETE' && pending.body === null) {
          const deleteVerifier = await waitForMutation(
            bodyVerifier({ operation: 'DELETE' }),
            signal,
          );
          if (pending.bodyVerifier !== deleteVerifier) {
            throw new Error('Device revocation recovery body is malformed');
          }
          const recovered = await waitForMutation(
            optionsRef.current.remove(
              installation.installationId,
              {
                installationGeneration: installation.installationGeneration,
                clientGeneration: pending.clientGeneration,
              },
              signal,
            ),
            signal,
          );
          requireTransportRecovery(recovered);
          if (recovered.kind !== 'success') {
            throw new Error('Device revocation recovery was rejected');
          }
          if (signal.aborted) return;
          const committed = await waitForMutation(
            nativeModule.commitDeviceRevocationMutation(pendingJournal),
            signal,
          );
          if (!committed) throw new Error('Device revocation commit was superseded');
          committedMetadata = null;
          existing = null;
          highWater = pending.clientGeneration;
        } else {
          throw new Error('A different device mutation is still unresolved');
        }
      }
      const unchangedMetadata =
        committedMetadata?.bodyVerifier === verifier ? committedMetadata : null;
      // Only coalesce events after this principal lifecycle has received a server
      // acknowledgement. Persisted metadata alone is not sufficient.
      if (
        observedToken !== undefined &&
        unchangedMetadata !== null &&
        confirmedVerifierRef.current === verifier
      ) {
        setDeviceBinding({ deviceRegistrationId: unchangedMetadata.deviceRegistrationId, clientGeneration: unchangedMetadata.clientGeneration });
        registrationConfirmed(principal);
        return;
      }
      // Reopening the app must not rotate the generation captured by pending
      // extraction jobs, share grants and notification resume links. Revalidate
      // an unchanged binding with the server's authenticated exact-PUT replay.
      const initialGeneration =
        unchangedMetadata !== null && !reconfirmationRejected
          ? unchangedMetadata.clientGeneration
          : Math.max(highWater ?? 0, committedMetadata?.clientGeneration ?? 0) + 1;
      const projection = { body, completionPolicy, verifier };
      const put = async (clientGeneration: number, input: RegistrationProjection = projection) => {
        if (clientGeneration > MAX_SAFE_INTEGER) throw new Error('Device generation exhausted');
        const journal: DeviceMutationJournal = {
          schemaVersion: input.completionPolicy ? 'native-notification-device-mutation.v3' : 'native-notification-device-mutation.v2',
          ...(input.completionPolicy ? { completionPolicy: input.completionPolicy } : {}),
          operation: 'PUT',
          installationId: installation.installationId,
          installationGeneration: installation.installationGeneration,
          clientGeneration,
          bodyVerifier: input.verifier,
          body: input.body,
        };
        const serializedJournal = canonicalDeviceMutationJournal(journal);
        if (signal.aborted || optionsRef.current.principalEpoch !== principal) throw new Error('Notification registration cancelled');
        await waitForMutation(nativeModule.writeDeviceMutationJournal(serializedJournal), signal);
        const response = await waitForMutation(
          optionsRef.current.put(
            installation.installationId,
            {
              ...input.body,
              completionMode: input.completionPolicy ? 'HYBRID' : 'MANUAL',
              installationGeneration: installation.installationGeneration,
              clientGeneration,
            },
            signal,
          ),
          signal,
        );
        requireTransportRecovery(response);
        return { clientGeneration, serializedJournal, response };
      };
      // Permission and completion policy can change without issuing a new APNs
      // token. Check the exact previously confirmed binding before rotating it.
      if (committedMetadata && !unchangedMetadata && !reconfirmationRejected && !previousBodyVerified) {
        const previous = await previousPolicyForToken(body, committedMetadata.bodyVerifier, signal);
        if (previous) {
          const probe = await put(committedMetadata.clientGeneration, previous);
          if (!generationConflict(probe.response)) {
            if (probe.response.kind !== 'success' ||
                probe.response.value.clientGeneration !== committedMetadata.clientGeneration ||
                probe.response.value.deviceRegistrationId !== committedMetadata.deviceRegistrationId) {
              throw new Error('Device registration reconfirmation was rejected');
            }
            const committed = await waitForMutation(
              nativeModule.commitDeviceRegistrationMutation(probe.serializedJournal, committedMetadata),
              signal,
            );
            if (!committed) throw new Error('Device registration commit was superseded');
          }
        }
      }
      let attempted = await put(initialGeneration);
      // A definitive conflict on the exact confirmed generation permits one
      // successor. Transport failures keep the original journal and generation.
      if (!reconfirmationRejected && unchangedMetadata !== null && generationConflict(attempted.response)) {
        attempted = await put(Math.max(highWater ?? 0, initialGeneration) + 1);
      }
      const { clientGeneration, serializedJournal, response } = attempted;
      if (response.kind !== 'success') throw new Error('Device registration rejected');
      if (signal.aborted) return;
      if (response.value.clientGeneration !== clientGeneration) {
        throw new Error('Device registration generation did not match');
      }
      const committed = await waitForMutation(
        nativeModule.commitDeviceRegistrationMutation(serializedJournal, {
          deviceRegistrationId: response.value.deviceRegistrationId,
          clientGeneration: response.value.clientGeneration,
          bodyVerifier: verifier,
        }),
        signal,
      );
      if (!committed) throw new Error('Device registration commit was superseded');
      confirmedVerifierRef.current = verifier;
      setDeviceBinding({ deviceRegistrationId: response.value.deviceRegistrationId, clientGeneration: response.value.clientGeneration });
      registrationConfirmed(principal);
    },
    [registrationConfirmed],
  );

  const removeNow = useCallback(async (signal: AbortSignal) => {
    if (signal.aborted) return;
    const nativeModule = await waitForMutation(loadNativeModule(signal), signal);
    const installation = await waitForMutation(nativeModule.prepareInstallation(), signal);
    let [existing, highWater] = await waitForMutation(
      Promise.all([
        nativeModule.readDeviceRegistrationMetadata(),
        nativeModule.readDeviceGenerationHighWater(),
      ]),
      signal,
    );
    let pending = parsedJournal(
      await waitForMutation(nativeModule.readDeviceMutationJournal(), signal),
    );
    if (
      pending !== null &&
      (pending.installationId !== installation.installationId ||
        pending.installationGeneration !== installation.installationGeneration)
    ) {
      throw new Error('A different device mutation is still unresolved');
    }
    if (pending?.operation === 'PUT' && pending.body !== null) {
      if ((await waitForMutation(bodyVerifier(pending.completionPolicy ? { body: pending.body, completionPolicy: pending.completionPolicy } : pending.body), signal)) !== pending.bodyVerifier) {
        throw new Error('Device registration recovery body is malformed');
      }
      const pendingJournal = canonicalDeviceMutationJournal(pending);
      const recovered = await waitForMutation(
        optionsRef.current.put(
          installation.installationId,
          {
            ...pending.body,
                completionMode: pending.completionPolicy ? 'HYBRID' : 'MANUAL',
            installationGeneration: installation.installationGeneration,
            clientGeneration: pending.clientGeneration,
          },
          signal,
        ),
        signal,
      );
      requireTransportRecovery(recovered);
      const rejectedReconfirmation = (generationConflict(recovered) || bindingConflict(recovered)) &&
        existing?.clientGeneration === pending.clientGeneration && existing.bodyVerifier === pending.bodyVerifier;
      if (!rejectedReconfirmation) {
        if (
          recovered.kind !== 'success' ||
          recovered.value.clientGeneration !== pending.clientGeneration
        ) {
          throw new Error('Device registration recovery was rejected');
        }
        if (signal.aborted) return;
        const committed = await waitForMutation(
          nativeModule.commitDeviceRegistrationMutation(pendingJournal, {
            deviceRegistrationId: recovered.value.deviceRegistrationId,
            clientGeneration: recovered.value.clientGeneration,
            bodyVerifier: pending.bodyVerifier,
          }),
          signal,
        );
        if (!committed) throw new Error('Device registration commit was superseded');
        existing = {
          deviceRegistrationId: recovered.value.deviceRegistrationId,
          clientGeneration: recovered.value.clientGeneration,
          bodyVerifier: pending.bodyVerifier,
        };
        highWater = pending.clientGeneration;
      }
      pending = null;
    }
    if (existing === null && pending === null) {
      confirmedVerifierRef.current = null;
      lastRequestedToken.current = null;
      deferredToken.current = null;
      setDeviceBinding(null);
      setStatus('not-determined');
      return;
    }
    const verifier = await waitForMutation(bodyVerifier({ operation: 'DELETE' }), signal);
    const reusable =
      pending?.operation === 'DELETE' &&
      pending.installationId === installation.installationId &&
      pending.installationGeneration === installation.installationGeneration &&
      pending.bodyVerifier === verifier;
    if (pending !== null && !reusable) {
      throw new Error('A different device mutation is still unresolved');
    }
    const clientGeneration = reusable
      ? pending!.clientGeneration
      : Math.max(highWater ?? 0, existing?.clientGeneration ?? 0) + 1;
    if (clientGeneration > MAX_SAFE_INTEGER) throw new Error('Device generation exhausted');
    const journal: DeviceMutationJournal = {
      schemaVersion: 'native-notification-device-mutation.v2',
      operation: 'DELETE',
      installationId: installation.installationId,
      installationGeneration: installation.installationGeneration,
      clientGeneration,
      bodyVerifier: verifier,
      body: null,
    };
    const serializedJournal = canonicalDeviceMutationJournal(journal);
    if (signal.aborted) return;
    await waitForMutation(nativeModule.writeDeviceMutationJournal(serializedJournal), signal);
    if (signal.aborted) return;
    const response = await waitForMutation(
      optionsRef.current.remove(
        installation.installationId,
        {
          installationGeneration: installation.installationGeneration,
          clientGeneration,
        },
        signal,
      ),
      signal,
    );
    requireTransportRecovery(response);
    if (response.kind !== 'success') throw new Error('Device registration revoke rejected');
    if (signal.aborted) return;
    const committed = await waitForMutation(
      nativeModule.commitDeviceRevocationMutation(serializedJournal),
      signal,
    );
    if (!committed) throw new Error('Device revocation commit was superseded');
    confirmedVerifierRef.current = null;
    lastRequestedToken.current = null;
    deferredToken.current = null;
    setDeviceBinding(null);
    setStatus('not-determined');
  }, []);

  const enqueueMutation = useCallback(
    (
      operation: (signal: AbortSignal) => Promise<void>,
      parentSignal: AbortSignal,
    ): Promise<void> => {
      queuedOperations.current += 1;
      const queued = mutationQueue.current.catch(() => undefined).then(async () => {
        if (parentSignal.aborted) return;
        const controller = new AbortController();
        const abort = () => controller.abort();
        parentSignal.addEventListener('abort', abort, { once: true });
        let timedOut = false;
        const timer = setTimeout(() => {
          timedOut = true;
          abort();
        }, MUTATION_TIMEOUT_MS);
        try {
          for (let attempt = 0; ; attempt += 1) {
            try {
              await waitForMutation(operation(controller.signal), controller.signal);
              return;
            } catch (error) {
              if (controller.signal.aborted || !(error instanceof RetryableRegistrationError) || attempt >= 2) throw error;
              await waitForNativeRegistrationRetry(attempt === 0 ? 500 : 1500, controller.signal);
            }
          }
        } catch (error) {
          if (timedOut && !parentSignal.aborted) throw new RetryableRegistrationError('Device sync temporarily unavailable');
          throw error;
        } finally {
          clearTimeout(timer);
          parentSignal.removeEventListener('abort', abort);
        }
      });
      const completed = queued.finally(() => {
        queuedOperations.current -= 1;
        if (queuedOperations.current === 0) drainDeferredToken.current();
      });
      mutationQueue.current = completed;
      return completed;
    },
    [],
  );

  removeNowRef.current = removeNow;

  const register = useCallback(
    (prompt: boolean, signal: AbortSignal, token?: DevicePushToken) =>
      enqueueMutation((activeSignal) => registerNow(prompt, activeSignal, token), signal),
    [enqueueMutation, registerNow],
  );

  useEffect(() => {
    const subscription = AppState.addEventListener('change', (next) => {
      const previous = previousAppState.current;
      previousAppState.current = next;
      if (next === 'active') {
        if (previous !== 'active') setForegroundRevision((value) => value + 1);
      } else {
        listenerAbortRef.current?.abort();
        restorationAbortRef.current?.abort();
        explicitMutationAbortRef.current?.abort();
      }
    });
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    explicitMutationAbortRef.current?.abort();
    explicitMutationAbortRef.current = null;
    restorationAbortRef.current?.abort();
    confirmedVerifierRef.current = null;
    lastRequestedToken.current = null;
    deferredToken.current = null;
    drainDeferredToken.current = () => undefined;
    requestRegistration.current += 1;
    const restorationId = requestRegistration.current;
    if (!options.enabled || Platform.OS !== 'ios') {
      notificationWantedRef.current = false;
      confirmedPrincipal.current = null;
      setSyncPending(false);
      setStatus('unavailable');
      return;
    }
    const controller = new AbortController();
    listenerAbortRef.current = controller;
    if (options.clearLocalCredential) {
      notificationWantedRef.current = false;
      confirmedPrincipal.current = null;
      setSyncPending(false);
      setDeviceBinding(null);
      setStatus('signed-out');
      return () => {
        controller.abort();
        explicitMutationAbortRef.current?.abort();
      };
    }
    if (!options.authenticated) {
      notificationWantedRef.current = false;
      confirmedPrincipal.current = null;
      setSyncPending(false);
      setDeviceBinding(null);
      setStatus('signed-out');
      return () => {
        controller.abort();
        explicitMutationAbortRef.current?.abort();
      };
    }
    if (confirmedPrincipal.current !== options.principalEpoch ||
        confirmedInstallationEpoch.current !== (options.installationEpoch ?? 0)) {
      confirmedPrincipal.current = null;
      confirmedInstallationEpoch.current = options.installationEpoch ?? 0;
      setDeviceBinding(null);
      setSyncPending(false);
    }
    if (options.sessionReady === false || AppState.currentState !== 'active') return;
    const notificationsReady = loadNotifications();
    const restorationController = new AbortController();
    restorationAbortRef.current = restorationController;
    let metadataRead = false;
    let lastConfirmedOnInstall = false;
    const finishBinding = () => {
      if (!restorationController.signal.aborted && restorationId === requestRegistration.current && metadataRead) {
        setResolvedBinding({ principalEpoch: options.principalEpoch, foregroundRevision, installationEpoch: options.installationEpoch ?? 0 });
      }
    };
    void enqueueMutation(async (signal) => {
      const [nativeModule, Notifications] = await waitForMutation(
        Promise.all([loadNativeModule(signal), notificationsReady]),
        signal,
      );
      const installation = await nativeModule.prepareInstallation();
      const [metadata, preference, pendingText] = await waitForMutation(
        Promise.all([
          nativeModule.readDeviceRegistrationMetadata(),
          nativeModule.readNotificationPreference(),
          nativeModule.readDeviceMutationJournal(),
        ]),
        signal,
      );
      const pending = parsedJournal(pendingText);
      if (pending !== null && (pending.installationId !== installation.installationId || pending.installationGeneration !== installation.installationGeneration)) {
        throw new Error('Foreign device mutation journal');
      }
      if (signal.aborted || restorationId !== requestRegistration.current) return;
      metadataRead = true;
      setRestoredMetadata({ principalEpoch: options.principalEpoch, foregroundRevision });
      const permissions = permissionFrom(
        await waitForMutation(Notifications.getPermissionsAsync(), signal),
      );
      if (signal.aborted || restorationId !== requestRegistration.current) return;
      const wanted =
        preference === true ||
        (preference !== false && (permissions === 'AUTHORIZED' || permissions === 'PROVISIONAL'));
      notificationWantedRef.current = wanted;
      if (
        (pending?.operation === 'DELETE' && preference !== true) ||
        (preference === false && (metadata !== null || pending !== null))
      ) {
        await removeNow(signal);
        // Finish an old revocation first, then restore an installation that is
        // currently allowed. A legacy DELETE is not an explicit preference OFF.
        if (wanted && (permissions === 'AUTHORIZED' || permissions === 'PROVISIONAL')) {
          await registerNow(false, signal);
        }
      } else if (wanted && (permissions === 'AUTHORIZED' || permissions === 'PROVISIONAL')) {
        lastConfirmedOnInstall = metadata !== null;
        await registerNow(false, signal);
      } else {
        confirmedPrincipal.current = null;
        setSyncPending(false);
        if (metadata !== null || pending !== null) await removeNow(signal);
        if (signal.aborted) return;
        setDeviceBinding(null);
        setStatus(permissions === 'DENIED' ? 'denied' : 'not-determined');
      }
    }, restorationController.signal).then(finishBinding).catch((error: unknown) => {
      if (!restorationController.signal.aborted && restorationId === requestRegistration.current)
        registrationFailed(error, lastConfirmedOnInstall);
    });
    let removeTokenListener: (() => void) | null = null;
    void notificationsReady
      .then((Notifications) => {
        if (controller.signal.aborted) return;
        const onToken = (token: DevicePushToken) => {
          if (controller.signal.aborted || AppState.currentState !== 'active' || !notificationWantedRef.current) return;
          if (queuedOperations.current > 0) {
            deferredToken.current = token;
            return;
          }
          const requestId = requestRegistration.current;
          void register(false, controller.signal, token).catch((error: unknown) => {
            if (!controller.signal.aborted && requestId === requestRegistration.current)
              registrationFailed(error);
          });
        };
        drainDeferredToken.current = () => {
          const token = deferredToken.current;
          deferredToken.current = null;
          if (token === null || controller.signal.aborted) return;
          const normalized = token.type === 'ios' ? normalizeApnsToken(token.data) : null;
          if (normalized !== null && normalized === lastRequestedToken.current) return;
          onToken(token);
        };
        const subscription = Notifications.addPushTokenListener(onToken);
        removeTokenListener = () => subscription.remove();
      })
      .catch(() => {
        if (!controller.signal.aborted && restorationId === requestRegistration.current)
          setStatus('error');
      });
    return () => {
      controller.abort();
      restorationController.abort();
      explicitMutationAbortRef.current?.abort();
      removeTokenListener?.();
    };
  }, [
    options.authenticated,
    options.clearLocalCredential,
    options.enabled,
    options.principalEpoch,
    options.installationEpoch,
    options.sessionReady,
    foregroundRevision,
    register,
    registerNow,
    registrationFailed,
    removeNow,
    enqueueMutation,
  ]);

  const ownsExplicitAction = (epoch: number, foreground: number) => {
    const current = optionsRef.current;
    return current.enabled && Platform.OS === 'ios' && current.authenticated && !current.clearLocalCredential &&
      current.sessionReady !== false && AppState.currentState === 'active' &&
      current.principalEpoch === epoch && foregroundRevisionRef.current === foreground &&
      listenerAbortRef.current?.signal.aborted === false;
  };

  const enable = useCallback(() => {
    if (!ownsExplicitAction(options.principalEpoch, foregroundRevision)) return;
    const id = ++requestRegistration.current;
    const controller = new AbortController();
    restorationAbortRef.current?.abort();
    explicitMutationAbortRef.current?.abort();
    explicitMutationAbortRef.current = controller;
    notificationWantedRef.current = true;
    setStatus('registering');
    void enqueueMutation(async (signal) => {
      const nativeModule = await waitForMutation(loadNativeModule(signal), signal);
      await waitForMutation(nativeModule.writeNotificationPreference(true), signal);
      await registerNow(true, signal);
    }, controller.signal).then(() => {
      if (requestRegistration.current === id && !controller.signal.aborted && ownsExplicitAction(options.principalEpoch, foregroundRevision)) {
        setRestoredMetadata({ principalEpoch: options.principalEpoch, foregroundRevision });
        setResolvedBinding({ principalEpoch: options.principalEpoch, foregroundRevision, installationEpoch: options.installationEpoch ?? 0 });
      }
    }).catch(() => {
      if (requestRegistration.current === id && !controller.signal.aborted) setStatus('error');
    });
  }, [enqueueMutation, registerNow, options.principalEpoch, options.installationEpoch, foregroundRevision]);
  const disable = useCallback(() => {
    if (!ownsExplicitAction(options.principalEpoch, foregroundRevision)) return;
    const id = ++requestRegistration.current;
    const controller = new AbortController();
    restorationAbortRef.current?.abort();
    explicitMutationAbortRef.current?.abort();
    explicitMutationAbortRef.current = controller;
    notificationWantedRef.current = false;
    confirmedPrincipal.current = null;
    setSyncPending(false);
    setStatus('registering');
    void enqueueMutation(async (signal) => {
      const nativeModule = await waitForMutation(loadNativeModule(signal), signal);
      await waitForMutation(nativeModule.writeNotificationPreference(false), signal);
      await removeNow(signal);
    }, controller.signal).then(() => {
      if (requestRegistration.current === id && !controller.signal.aborted && ownsExplicitAction(options.principalEpoch, foregroundRevision)) {
        setRestoredMetadata({ principalEpoch: options.principalEpoch, foregroundRevision });
        setResolvedBinding({ principalEpoch: options.principalEpoch, foregroundRevision, installationEpoch: options.installationEpoch ?? 0 });
      }
    }).catch(() => {
      if (requestRegistration.current === id && !controller.signal.aborted) setStatus('error');
    });
  }, [enqueueMutation, removeNow, options.principalEpoch, options.installationEpoch, foregroundRevision]);

  // A startup null is unresolved, not an instruction to unbind an existing grant.
  const bindingReady = !options.enabled || Platform.OS !== 'ios' || (
    options.authenticated && !options.clearLocalCredential && options.sessionReady !== false &&
    resolvedBinding?.principalEpoch === options.principalEpoch &&
    resolvedBinding.foregroundRevision === foregroundRevision && status !== 'registering' &&
    (resolvedBinding.installationEpoch ?? 0) === (options.installationEpoch ?? 0)
  );
  const storageReady = !options.enabled || Platform.OS !== 'ios' || (
    options.authenticated && !options.clearLocalCredential && options.sessionReady !== false &&
    restoredMetadata?.principalEpoch === options.principalEpoch && restoredMetadata.foregroundRevision === foregroundRevision
  );
  const currentBinding = confirmedPrincipal.current === options.principalEpoch ? deviceBinding : null;
  return { status, syncPending: status === 'enabled' && syncPending, deviceRegistrationId: currentBinding?.deviceRegistrationId ?? null,
    confirmedBinding: bindingReady ? currentBinding : null, bindingReady, storageReady, enable, disable,
    bindingEpoch: options.installationEpoch ?? 0 };
}
