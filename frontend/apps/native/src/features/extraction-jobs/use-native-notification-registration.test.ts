import { createHash } from 'node:crypto';
import { diagnosticMinute } from './native-share-grant-diagnostic';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import {
  canonicalDeviceMutationJournal,
  type DeviceMutationJournal,
} from './native-notification-registration-model';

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

const native = vi.hoisted(() => ({
  prepareInstallation: vi.fn(),
  writeDeviceMutationJournal: vi.fn(),
  readDeviceMutationJournal: vi.fn(),
  commitDeviceRegistrationMutation: vi.fn(),
  commitDeviceRevocationMutation: vi.fn(),
  readDeviceRegistrationMetadata: vi.fn(),
  readDeviceGenerationHighWater: vi.fn(),
  writeNotificationPreference: vi.fn(),
  readNotificationPreference: vi.fn(),
  readGrantMetadata: vi.fn(),
  readGrantMutationJournal: vi.fn(),
  writeGrantMutationJournal: vi.fn(),
  commitGrantMutation: vi.fn(),
  clearSharedState: vi.fn(),
  resetShareInstallation: vi.fn(),
  readLastCommittedGrantGeneration: vi.fn(),
}));

const notifications = vi.hoisted(() => ({
  getPermissionsAsync: vi.fn(),
  requestPermissionsAsync: vi.fn(),
  getDevicePushTokenAsync: vi.fn(),
  addPushTokenListener: vi.fn(),
}));

const application = vi.hoisted(() => ({
  applicationId: 'com.pinpop.verification',
  getIosPushNotificationServiceEnvironmentAsync: vi.fn(),
  getIosApplicationReleaseTypeAsync: vi.fn(),
  ApplicationReleaseType: {
    UNKNOWN: 0, SIMULATOR: 1, ENTERPRISE: 2, DEVELOPMENT: 3, AD_HOC: 4, APP_STORE: 5,
  },
}));

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useCallback: hooks.useCallback,
  useEffect: hooks.useEffect,
  useRef: hooks.useRef,
  useState: hooks.useState,
}));
const appState = vi.hoisted(() => ({
  currentState: 'active',
  listeners: new Set<(value: string) => void>(),
  addEventListener: (_: string, listener: (value: string) => void) => {
    appState.listeners.add(listener);
    return { remove: () => { appState.listeners.delete(listener); } };
  },
  emit(value: string) { this.currentState = value; for (const listener of this.listeners) listener(value); },
}));
vi.mock('react-native', () => ({ Platform: { OS: 'ios' }, AppState: appState }));
vi.mock('expo-application', () => application);
const requestIds = vi.hoisted(() => ({ sequence: 0 }));
vi.mock('expo-crypto', async () => ({
  randomUUID: () => `8e0a24d6-a0ef-444b-a682-${String(++requestIds.sequence).padStart(12, '0')}`,
  CryptoDigestAlgorithm: { SHA256: 'SHA256' },
  CryptoEncoding: { HEX: 'hex' },
  digestStringAsync: async (_algorithm: string, value: string) =>
    (await import('node:crypto'))
      .createHash('sha256')
      .update(new TextEncoder().encode(value))
      .digest('hex'),
}));
vi.mock('expo-notifications', () => notifications);
vi.mock('../../../modules/pinpop-share-ingestion', () => ({ default: native }));

const hintStorage = vi.hoisted(() => ({ value: null as string | null, others: new Map<string, string>(), getItem: vi.fn(), setItem: vi.fn(), removeItem: vi.fn() }));
const HINT_KEY = 'pinpop.native.share-grant-binding.v1';
vi.mock('@react-native-async-storage/async-storage', () => ({ default: hintStorage }));

import { SHARE_GRANT_BINDING_HINT_KEY, emptyShareGrantBindingHint } from './native-share-grant-binding-hint';
import { useNativeNotificationRegistration } from './use-native-notification-registration';
import { useNativeShareGrantRegistration } from './use-native-share-grant-registration';

const INSTALLATION_ID = 'd4701a4c-fca1-4266-b0da-50334a1223b6';
const INSTALLATION_GENERATION = 'c05c5c8f-da95-4f9d-a848-07efad093046';
const DEVICE_ID = 'd10d8127-f3c4-47aa-a2af-027a61a83e2d';
const INITIAL_BODY = {
  platform: 'IOS' as const,
  token: 'aabb',
  environment: 'SANDBOX' as const,
  bundleId: 'com.pinpop.verification',
  permission: 'AUTHORIZED' as const,
};
const INITIAL_VERIFIER = createHash('sha256')
  .update(new TextEncoder().encode(JSON.stringify(INITIAL_BODY)))
  .digest('hex');

function success<T>(value: T) {
  return Promise.resolve({ kind: 'success' as const, value, serverTimeMs: 1_789_462_800_000 });
}

function baseOptions() {
  return {
    enabled: true,
    authenticated: true,
    clearLocalCredential: false,
    principalEpoch: 1,
    sessionReady: true,
    put: vi.fn<Parameters<typeof useNativeNotificationRegistration>[0]['put']>((_installationId, input) =>
      success({
        schemaVersion: 'native-notification-device.v1' as const,
        deviceRegistrationId: DEVICE_ID,
        clientGeneration: input.clientGeneration,
      }),
    ),
    remove: vi.fn(() => success(null)),
  };
}

async function flush(): Promise<void> {
  await vi.dynamicImportSettled();
  for (let index = 0; index < 100; index += 1) await Promise.resolve();
}

function render(options: ReturnType<typeof baseOptions>) {
  hooks.begin();
  return useNativeNotificationRegistration(options);
}

describe('useNativeNotificationRegistration mutation lifecycle', () => {
  beforeEach(() => {
    hooks.reset();
    vi.resetAllMocks();
    appState.currentState = 'active';
    hintStorage.value = null;
    hintStorage.others.clear();
    hintStorage.getItem.mockImplementation(async (key: string) => key === HINT_KEY ? hintStorage.value : hintStorage.others.get(key) ?? null);
    hintStorage.setItem.mockImplementation(async (key: string, value: string) => {
      if (key === HINT_KEY) hintStorage.value = value; else hintStorage.others.set(key, value);
    });
    hintStorage.removeItem.mockImplementation(async (key: string) => {
      if (key === HINT_KEY) hintStorage.value = null; else hintStorage.others.delete(key);
    });
    native.prepareInstallation.mockResolvedValue({
      installationId: INSTALLATION_ID,
      installationGeneration: INSTALLATION_GENERATION,
    });
    native.readDeviceMutationJournal.mockResolvedValue(null);
    native.readGrantMutationJournal.mockResolvedValue(null);
    native.readGrantMetadata.mockResolvedValue(null);
    native.readLastCommittedGrantGeneration.mockResolvedValue(null);
    native.writeGrantMutationJournal.mockImplementation(async text => {
      native.readGrantMutationJournal.mockResolvedValue(text);
    });
    native.commitGrantMutation.mockImplementation(async (text, value) => {
      native.readGrantMetadata.mockResolvedValue({ ...value, deviceRegistrationId: JSON.parse(text).deviceRegistrationId });
      native.readLastCommittedGrantGeneration.mockResolvedValue(value.generation);
      native.readGrantMutationJournal.mockResolvedValue(null);
      return true;
    });
    native.readDeviceRegistrationMetadata.mockResolvedValue(null);
    native.readDeviceGenerationHighWater.mockResolvedValue(null);
    application.getIosPushNotificationServiceEnvironmentAsync.mockResolvedValue('development');
    application.getIosApplicationReleaseTypeAsync.mockResolvedValue(application.ApplicationReleaseType.UNKNOWN);
    native.readNotificationPreference.mockResolvedValue(false);
    native.writeDeviceMutationJournal.mockImplementation(async (text: string) => {
      native.readDeviceMutationJournal.mockResolvedValue(text);
    });
    native.writeNotificationPreference.mockResolvedValue(undefined);
    native.commitDeviceRegistrationMutation.mockImplementation(async (_text, metadata) => {
      native.readDeviceRegistrationMetadata.mockResolvedValue(metadata);
      native.readDeviceGenerationHighWater.mockResolvedValue(metadata.clientGeneration);
      native.readDeviceMutationJournal.mockResolvedValue(null);
      return true;
    });
    native.commitDeviceRevocationMutation.mockResolvedValue(true);
    notifications.getPermissionsAsync.mockResolvedValue({ ios: { status: 2 } });
    notifications.requestPermissionsAsync.mockResolvedValue({ ios: { status: 2 } });
    notifications.getDevicePushTokenAsync.mockResolvedValue({ type: 'ios', data: '<AA bb>' });
    notifications.addPushTokenListener.mockReturnValue({ remove: vi.fn() });
  });

  afterEach(() => {
    hooks.reset();
    vi.useRealTimers();
  });

  it('registers production APNs when the environment is missing from an App Store release', async () => {
    application.getIosPushNotificationServiceEnvironmentAsync.mockResolvedValue(null);
    application.getIosApplicationReleaseTypeAsync.mockResolvedValue(application.ApplicationReleaseType.APP_STORE);
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();

    expect(render(options).status).toBe('enabled');
    expect(options.put).toHaveBeenCalledExactlyOnceWith(
      INSTALLATION_ID,
      expect.objectContaining({ environment: 'PRODUCTION' }),
      expect.any(AbortSignal),
    );
  });

  it.each([
    ['development', 'SANDBOX'],
    ['production', 'PRODUCTION'],
  ])('keeps the native %s environment without consulting the release type', async (environment, expected) => {
    application.getIosPushNotificationServiceEnvironmentAsync.mockResolvedValue(environment);
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();

    expect(render(options).status).toBe('enabled');
    expect(options.put).toHaveBeenCalledWith(
      INSTALLATION_ID,
      expect.objectContaining({ environment: expected }),
      expect.any(AbortSignal),
    );
    expect(application.getIosApplicationReleaseTypeAsync).not.toHaveBeenCalled();
  });

  it.each([0, 1, 2, 3, 4, null, undefined])(
    'does not register a missing APNs environment for release type %s',
    async (releaseType) => {
      application.getIosPushNotificationServiceEnvironmentAsync.mockResolvedValue(null);
      application.getIosApplicationReleaseTypeAsync.mockResolvedValue(releaseType);
      const options = baseOptions();
      render(options);
      await flush();
      render(options).enable();
      await flush();

      expect(render(options).status).toBe('error');
      expect(options.put).not.toHaveBeenCalled();
      expect(native.writeDeviceMutationJournal).not.toHaveBeenCalled();
    },
  );

  it('ignores a release-type result that arrives after logout', async () => {
    application.getIosPushNotificationServiceEnvironmentAsync.mockResolvedValue(null);
    let complete!: (value: number) => void;
    application.getIosApplicationReleaseTypeAsync.mockReturnValue(new Promise((resolve) => { complete = resolve; }));
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();
    const signedOut = { ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 };
    render(signedOut);
    complete(application.ApplicationReleaseType.APP_STORE);
    await flush();

    expect(render(signedOut).status).toBe('signed-out');
    expect(options.put).not.toHaveBeenCalled();
    expect(native.writeDeviceMutationJournal).not.toHaveBeenCalled();
  });

  function renderShare(options: ReturnType<typeof baseOptions>, issue: ReturnType<typeof grantIssuer>) {
    const registration = render(options);
    const grant = useNativeShareGrantRegistration({
      enabled: true, authenticated: options.authenticated,
      clearLocalCredential: options.clearLocalCredential, principalEpoch: options.principalEpoch,
      deviceRegistrationId: registration.deviceRegistrationId,
      deviceClientGeneration: registration.confirmedBinding?.clientGeneration ?? null,
      bindingReady: registration.bindingReady, storageReady: registration.storageReady, sessionReady: options.sessionReady, issue,
    });
    return { registration, grant };
  }

  function grantIssuer() {
    return vi.fn(async (_installation: string, input: Parameters<Parameters<typeof useNativeShareGrantRegistration>[0]['issue']>[1]) => ({
      kind: 'success' as const, serverTimeMs: Date.now(), value: {
        schemaVersion: 'native-share-ingestion-grant.v1' as const,
        grant: `ppig1_${'a'.repeat(43)}`, generation: input.expectedGrantGeneration + 1,
        expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(),
      },
    }));
  }

  it('keeps the push-bound grant across cold starts and foreground restoration without issuing twice', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    native.readGrantMetadata.mockResolvedValue({
      generation: 12, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(), deviceRegistrationId: DEVICE_ID,
    });
    hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
    const options = baseOptions();
    const issue = grantIssuer();
    expect(renderShare(options, issue).registration.bindingReady).toBe(false);
    await flush();
    renderShare(options, issue);
    await flush();
    expect(renderShare(options, issue).grant.status).toBe('ready');
    expect(issue).not.toHaveBeenCalled();
    expect(native.writeGrantMutationJournal).not.toHaveBeenCalled();

    appState.emit('background');
    const next = { ...options, principalEpoch: 2, sessionReady: false };
    expect(renderShare(next, issue).registration.bindingReady).toBe(false);
    appState.emit('active');
    next.sessionReady = true;
    expect(renderShare(next, issue).registration.bindingReady).toBe(false);
    await flush();
    renderShare(next, issue);
    await flush();
    expect(renderShare(next, issue).grant.status).toBe('ready');
    expect(issue).not.toHaveBeenCalled();
  });

  it('re-checks a ready grant quietly after foreground return and token refresh', async () => {
    const metadata = { generation: 12, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(), deviceRegistrationId: null };
    let hold: Promise<void> = Promise.resolve();
    let open: () => void = () => undefined;
    const pause = () => { hold = new Promise<void>((resolve) => { open = resolve; }); };
    // Hold the share-only metadata read so the in-flight status can be observed.
    native.readGrantMetadata.mockImplementation(async () => { await hold; return metadata; });
    const options = baseOptions();
    const issue = grantIssuer();
    const settle = async (next: ReturnType<typeof baseOptions>) => {
      for (let i = 0; i < 6; i += 1) { renderShare(next, issue); await flush(); }
      return renderShare(next, issue).grant;
    };

    pause();
    const first = await settle(options);
    expect(first).toMatchObject({ status: 'preparing', revalidating: false });
    open();
    expect(await settle(options)).toMatchObject({ status: 'ready', revalidating: false });

    pause();
    await settle({ ...options, authenticated: false });
    expect(await settle(options)).toMatchObject({ status: 'preparing', revalidating: true });
    open();
    expect(await settle(options)).toMatchObject({ status: 'ready', revalidating: false });

    await settle({ ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 });
    pause();
    expect(await settle({ ...options, principalEpoch: 3 })).toMatchObject({ status: 'preparing', revalidating: false });
    open();
  });

  it('publishes an unbound first grant before APNs, then binds future shares after its ACK', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    let complete!: (value: { type: string; data: string }) => void;
    notifications.getDevicePushTokenAsync.mockReturnValue(new Promise((resolve) => { complete = resolve; }));
    const options = baseOptions();
    const issue = grantIssuer();
    renderShare(options, issue);
    await flush();
    expect(renderShare(options, issue).registration.bindingReady).toBe(false);
    await flush();
    expect(issue).toHaveBeenCalledExactlyOnceWith(INSTALLATION_ID,
      expect.objectContaining({ deviceRegistrationId: null, expectedGrantGeneration: 0 }), expect.any(AbortSignal));
    complete({ type: 'ios', data: 'aabb' });
    await flush();
    renderShare(options, issue);
    await flush();
    expect(renderShare(options, issue).grant.status).toBe('ready');
    expect(issue).toHaveBeenCalledTimes(2);
    expect(issue).toHaveBeenLastCalledWith(INSTALLATION_ID,
      expect.objectContaining({ deviceRegistrationId: DEVICE_ID, expectedGrantGeneration: 1 }), expect.any(AbortSignal));
  });

  it('still issues an unbound grant when push is off and clears sharing immediately on logout', async () => {
    const options = baseOptions();
    const issue = grantIssuer();
    renderShare(options, issue);
    await flush();
    renderShare(options, issue);
    await flush();
    expect(renderShare(options, issue).grant.status).toBe('ready');
    expect(issue).toHaveBeenCalledExactlyOnceWith(INSTALLATION_ID,
      expect.objectContaining({ deviceRegistrationId: null }), expect.any(AbortSignal));
    renderShare({ ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 }, issue);
    await flush();
    expect(native.clearSharedState).toHaveBeenCalledOnce();
    expect(issue).toHaveBeenCalledOnce();
  });

  it('does not replace a saved push binding when its local metadata cannot be restored', async () => {
    native.readDeviceRegistrationMetadata.mockRejectedValue(new Error('Storage unavailable'));
    const options = baseOptions();
    const issue = grantIssuer();
    renderShare(options, issue);
    await flush();
    expect(renderShare(options, issue).registration).toMatchObject({ status: 'error', bindingReady: false });
    expect(issue).not.toHaveBeenCalled();
    expect(native.writeGrantMutationJournal).not.toHaveBeenCalled();
  });

  it('keeps sharing ready throughout a bounded APNs failure without claiming confirmed push', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(true);
    notifications.getDevicePushTokenAsync.mockReturnValue(new Promise(() => {}));
    const options = baseOptions();
    const issue = grantIssuer();
    renderShare(options, issue);
    await flush();
    renderShare(options, issue);
    await flush();
    expect(issue).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(renderShare(options, issue).registration).toMatchObject({ status: 'error', bindingReady: false });
    await flush();
    expect(renderShare(options, issue).grant.status).toBe('ready');
    expect(issue).toHaveBeenCalledExactlyOnceWith(INSTALLATION_ID,
      expect.objectContaining({ deviceRegistrationId: null }), expect.any(AbortSignal));
  });

  it('persists the exact next-generation journal before publishing device metadata', async () => {
    const events: string[] = [];
    native.writeNotificationPreference.mockImplementation(async () => {
      events.push('preference');
    });
    native.writeDeviceMutationJournal.mockImplementation(async () => {
      events.push('journal');
    });
    native.commitDeviceRegistrationMutation.mockImplementation(async () => {
      events.push('commit');
      return true;
    });
    const options = baseOptions();
    options.put.mockImplementation(async (_installationId, input) => {
      events.push(`put:${input.clientGeneration}`);
      return (await success({
        schemaVersion: 'native-notification-device.v1' as const,
        deviceRegistrationId: DEVICE_ID,
        clientGeneration: input.clientGeneration,
      })) as never;
    });

    let state = render(options);
    await flush();
    state.enable();
    await flush();
    state = render(options);

    expect(events).toEqual(['preference', 'journal', 'put:1', 'commit']);
    expect(options.put).toHaveBeenCalledWith(
      INSTALLATION_ID,
      expect.objectContaining({
        installationGeneration: INSTALLATION_GENERATION,
        clientGeneration: 1,
        platform: 'IOS',
        token: 'aabb',
        environment: 'SANDBOX',
        bundleId: 'com.pinpop.verification',
        permission: 'AUTHORIZED',
      }),
      expect.any(AbortSignal),
    );
    expect(state.status).toBe('enabled');
    expect(state.deviceRegistrationId).toBe(DEVICE_ID);
  });

  it('recovers an exact pending PUT after response loss without allocating a new generation', async () => {
    const body = {
      platform: 'IOS' as const,
      token: 'aabb',
      environment: 'SANDBOX' as const,
      bundleId: 'com.pinpop.verification',
      permission: 'AUTHORIZED' as const,
    };
    const pending: DeviceMutationJournal = {
      schemaVersion: 'native-notification-device-mutation.v2',
      operation: 'PUT',
      installationId: INSTALLATION_ID,
      installationGeneration: INSTALLATION_GENERATION,
      clientGeneration: 7,
      bodyVerifier: INITIAL_VERIFIER,
      body,
    };
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceMutationJournal.mockResolvedValue(canonicalDeviceMutationJournal(pending));
    native.readDeviceGenerationHighWater.mockResolvedValue(6);
    const options = baseOptions();

    render(options);
    await flush();
    const state = render(options);

    expect(options.put).toHaveBeenCalledTimes(1);
    expect(options.put).toHaveBeenCalledWith(
      INSTALLATION_ID,
      { ...body, completionMode: 'MANUAL', installationGeneration: INSTALLATION_GENERATION, clientGeneration: 7 },
      expect.any(AbortSignal),
    );
    expect(native.writeDeviceMutationJournal).not.toHaveBeenCalled();
    expect(native.commitDeviceRegistrationMutation).toHaveBeenCalledWith(
      canonicalDeviceMutationJournal(pending),
      { deviceRegistrationId: DEVICE_ID, clientGeneration: 7, bodyVerifier: INITIAL_VERIFIER },
    );
    expect(state.deviceRegistrationId).toBe(DEVICE_ID);
  });

  it('replays an old pending PUT without capability then advances generation for hybrid support', async () => {
    const pending: DeviceMutationJournal = {schemaVersion:'native-notification-device-mutation.v2', operation:'PUT', installationId:INSTALLATION_ID, installationGeneration:INSTALLATION_GENERATION, clientGeneration:7, bodyVerifier:INITIAL_VERIFIER, body:INITIAL_BODY};
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceMutationJournal.mockResolvedValue(canonicalDeviceMutationJournal(pending));
    native.readDeviceGenerationHighWater.mockResolvedValue(6);
    const options={...baseOptions(),hybridCompletion:true};
    render(options); await flush();
    expect(options.put).toHaveBeenCalledTimes(2);
    expect(options.put.mock.calls[0]![1]).toMatchObject({completionMode:'MANUAL',clientGeneration:7});
    expect(options.put.mock.calls[1]![1]).toMatchObject({completionMode:'HYBRID',clientGeneration:8});
    const written=JSON.parse(native.writeDeviceMutationJournal.mock.calls[0]![0]);
    expect(written).toMatchObject({schemaVersion:'native-notification-device-mutation.v3',completionPolicy:'hybrid-v1',clientGeneration:8,body:INITIAL_BODY});
    expect(written.bodyVerifier).not.toBe(INITIAL_VERIFIER);
    expect(render(options).status).toBe('enabled');
    appState.emit('background'); render({...options,sessionReady:false});
    appState.emit('active'); render(options); await flush();
    expect(options.put.mock.lastCall![1]).toMatchObject({completionMode:'HYBRID',clientGeneration:8});
  });

  it('replays the same generation on startup and foreground to preserve existing jobs and resume links', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID,
      clientGeneration: 9,
      bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();

    render(options);
    await flush();
    const state = render(options);

    expect(options.put).toHaveBeenCalledExactlyOnceWith(
      INSTALLATION_ID,
      expect.objectContaining({ clientGeneration: 9 }),
      expect.any(AbortSignal),
    );
    expect(state.status).toBe('enabled');
    expect(state.deviceRegistrationId).toBe(DEVICE_ID);
    render({ ...options, principalEpoch: 2 });
    await flush();
    expect(options.put.mock.calls.map((call) => call[1].clientGeneration)).toEqual([9, 9]);
    expect(render({ ...options, principalEpoch: 2 }).status).toBe('enabled');
  });

  it('retains a confirmed installation when the bounded foreground sync fails and retries the same generation', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(true);
    const options = baseOptions();
    render(options);
    await flush();
    expect(render(options)).toMatchObject({ status: 'enabled', deviceRegistrationId: DEVICE_ID, syncPending: false });
    const success = options.put.getMockImplementation()!;
    options.put.mockResolvedValue({ kind: 'transport', outcomeUnknown: true });
    appState.emit('background');
    appState.emit('active');
    render(options);
    await flush();
    await vi.advanceTimersByTimeAsync(500);
    await vi.advanceTimersByTimeAsync(1500);
    await flush();
    expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([1, 1, 1, 1]);
    expect(render(options)).toMatchObject({ status: 'enabled', deviceRegistrationId: DEVICE_ID, syncPending: true });
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
    options.put.mockImplementation(success);
    appState.emit('background');
    appState.emit('active');
    render(options);
    await flush();
    expect(options.put.mock.lastCall![1].clientGeneration).toBe(1);
    expect(render(options)).toMatchObject({ status: 'enabled', deviceRegistrationId: DEVICE_ID, syncPending: false });
  });

  it('shows cold-start sync separately while keeping unconfirmed metadata out of the current principal binding', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    options.put.mockResolvedValue({ kind: 'transport', outcomeUnknown: true });
    render(options);
    await flush();
    await vi.advanceTimersByTimeAsync(2000);
    await flush();
    expect(render(options)).toMatchObject({ status: 'enabled', syncPending: true, confirmedBinding: null });
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
  });

  it('recovers a definitive conflict on the confirmed binding with one successor generation', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    options.put.mockResolvedValueOnce({
      kind: 'problem', problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        code: 'DEVICE_GENERATION_CONFLICT',
        status: 409,
        retryable: false,
      }, serverTimeMs: Date.now(),
    });
    render(options);
    await flush();
    expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([9, 10]);
    expect(native.writeDeviceMutationJournal.mock.calls.map(([journal]) => JSON.parse(journal).clientGeneration)).toEqual([9, 10]);
    expect(render(options)).toMatchObject({ status: 'enabled', deviceRegistrationId: DEVICE_ID, syncPending: false });
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
  });

  it('keeps an inactive token fenced across restart and retries only after APNs changes it', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    const success = options.put.getMockImplementation()!;
    options.put.mockImplementation((installation, input, signal) => input.token === INITIAL_BODY.token
      ? Promise.resolve({ kind: 'problem', problem: {
        type: 'https://pinpop.example/problems/extraction-job',
        title: 'Extraction job request failed',
        code: 'DEVICE_BINDING_CONFLICT',
        status: 409,
        retryable: false,
      }, serverTimeMs: Date.now() })
      : success(installation, input, signal));
    render(options);
    await flush();
    expect(render(options)).toMatchObject({ status: 'error', confirmedBinding: null });
    hooks.reset();
    render(options);
    await flush();
    expect(render(options)).toMatchObject({ status: 'error', confirmedBinding: null });
    render(options).enable();
    await flush();
    expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([9, 9, 9]);

    notifications.getDevicePushTokenAsync.mockResolvedValue({ type: 'ios', data: '<CC dd>' });
    appState.emit('background');
    appState.emit('active');
    render(options);
    await flush();
    expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([9, 9, 9, 9, 10]);
    expect(options.put.mock.lastCall![1].token).toBe('ccdd');
    expect(render(options)).toMatchObject({ status: 'enabled', deviceRegistrationId: DEVICE_ID });
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
  });

  it.each([false, true])('probes the same token before a permission/mode update (inactive=%s)', async inactive => {
    native.readNotificationPreference.mockResolvedValue(true);
    const previous = { ...INITIAL_BODY, permission: 'PROVISIONAL' as const };
    const oldVerifier = createHash('sha256')
      .update(new TextEncoder().encode(JSON.stringify({ body: previous, completionPolicy: 'hybrid-v1' })))
      .digest('hex');
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: oldVerifier,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    if (inactive) {
      options.put.mockResolvedValue({
        kind: 'problem', problem: {
          type: 'https://pinpop.example/problems/extraction-job',
          title: 'Extraction job request failed',
          code: 'DEVICE_BINDING_CONFLICT',
          status: 409,
          retryable: false,
        }, serverTimeMs: Date.now(),
      });
    }
    render(options);
    await flush();
    expect(options.put.mock.calls[0]![1]).toMatchObject({
      token: INITIAL_BODY.token, clientGeneration: 9, permission: 'PROVISIONAL', completionMode: 'HYBRID',
    });
    if (inactive) {
      hooks.reset();
      render(options);
      await flush();
      expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([9, 9]);
      expect(render(options).status).toBe('error');
    } else {
      expect(options.put.mock.calls.map(call => call[1].clientGeneration)).toEqual([9, 10]);
      expect(options.put.mock.calls[1]![1]).toMatchObject({ permission: 'AUTHORIZED', completionMode: 'MANUAL' });
      expect(render(options).status).toBe('enabled');
    }
  });

  it('revokes the exact next generation after OS permission is removed in Settings', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID, clientGeneration: 9, bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    render(options);
    await flush();
    appState.emit('background');
    render({ ...options, principalEpoch: 2, sessionReady: false });
    await flush();
    notifications.getPermissionsAsync.mockResolvedValue({ ios: { status: 1 } });
    appState.emit('active');
    render({ ...options, principalEpoch: 2, sessionReady: false });
    await flush();
    expect(options.remove).not.toHaveBeenCalled();
    render({ ...options, principalEpoch: 2, sessionReady: true });
    await flush();
    expect(options.remove).toHaveBeenCalledExactlyOnceWith(INSTALLATION_ID,
      { installationGeneration: INSTALLATION_GENERATION, clientGeneration: 10 }, expect.any(AbortSignal));
    expect(native.commitDeviceRevocationMutation).toHaveBeenCalledOnce();
    expect(render({ ...options, principalEpoch: 2, sessionReady: true })).toMatchObject({ status: 'denied', deviceRegistrationId: null });
  });

  it('does not treat a persisted binding or token event as success after server rejection', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({
      deviceRegistrationId: DEVICE_ID,
      clientGeneration: 9,
      bodyVerifier: INITIAL_VERIFIER,
    });
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    const options = baseOptions();
    options.put.mockRejectedValue(new Error('Binding rejected'));
    render(options);
    await flush();
    expect(render(options).status).toBe('error');
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'aabb' });
    await flush();
    expect(options.put.mock.calls.map((call) => call[1].clientGeneration)).toEqual([9, 9]);
    expect(render(options).status).toBe('error');
  });

  it('bounds hung startup restoration and permits an explicit retry', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockImplementationOnce(() => new Promise(() => {}));
    const options = baseOptions();
    render(options);
    await flush();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(render(options).status).toBe('error');
    render(options).enable();
    await flush();
    expect(render(options).status).toBe('enabled');
  });

  it('cancels a stale restoration and ignores its late failure after explicit enable', async () => {
    let rejectPreference!: (reason: Error) => void;
    native.readNotificationPreference.mockImplementationOnce(
      () =>
        new Promise((_resolve, reject) => {
          rejectPreference = reject;
        }),
    );
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();
    expect(render(options).status).toBe('enabled');
    rejectPreference(new Error('Late storage failure'));
    await flush();
    expect(render(options).status).toBe('enabled');
    expect(options.put).toHaveBeenCalledTimes(1);
  });

  it('ends registering if a principal transition is followed by hung restoration', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(true);
    notifications.getDevicePushTokenAsync.mockImplementationOnce(() => new Promise(() => {}));
    const options = baseOptions();
    render(options);
    await flush();
    expect(render(options).status).toBe('registering');
    native.readNotificationPreference.mockImplementationOnce(() => new Promise(() => {}));
    const next = { ...options, principalEpoch: 2 };
    render(next);
    await flush();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(render(next).status).toBe('error');
    expect(options.put).not.toHaveBeenCalled();
  });

  it('does not query APNs from a token event or loop when acquisition emits that event', async () => {
    const options = baseOptions();
    render(options);
    await flush();
    const listener = notifications.addPushTokenListener.mock.calls[0]![0];
    const token = { type: 'ios', data: 'aabb' };
    notifications.getDevicePushTokenAsync.mockImplementation(async () => {
      listener(token);
      return token;
    });
    render(options).enable();
    await flush();
    await flush();
    expect(render(options).status).toBe('enabled');
    expect(notifications.getDevicePushTokenAsync).toHaveBeenCalledTimes(1);
    expect(options.put).toHaveBeenCalledTimes(1);

    listener(token);
    await flush();
    expect(options.put).toHaveBeenCalledTimes(1);
    listener({ type: 'ios', data: 'ccdd' });
    await flush();
    expect(options.put).toHaveBeenCalledTimes(2);
    expect(options.put.mock.calls[1]![1]).toMatchObject({ token: 'ccdd', clientGeneration: 2 });
    expect(notifications.getDevicePushTokenAsync).toHaveBeenCalledTimes(1);
    expect(render(options).status).toBe('enabled');
  });

  it('ends a stuck APNs wait, allows retry and ignores the late token result', async () => {
    vi.useFakeTimers();
    let resolveToken!: (value: { type: string; data: string }) => void;
    notifications.getDevicePushTokenAsync.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveToken = resolve;
        }),
    );
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();
    expect(render(options).status).toBe('registering');
    await vi.advanceTimersByTimeAsync(30_000);
    expect(render(options).status).toBe('error');
    expect(options.put).not.toHaveBeenCalled();
    render(options).enable();
    await flush();
    expect(render(options).status).toBe('enabled');
    resolveToken({ type: 'ios', data: 'ffff' });
    await flush();
    expect(options.put).toHaveBeenCalledTimes(1);
    expect(render(options).status).toBe('enabled');
  });

  it('reports a rejected local commit instead of leaving the button registering', async () => {
    native.commitDeviceRegistrationMutation.mockResolvedValue(false);
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();
    expect(render(options).status).toBe('error');
    expect(render(options).deviceRegistrationId).toBeNull();
  });

  it('keeps a timed-out PUT journal and retries the exact generation, fencing the late response', async () => {
    vi.useFakeTimers();
    const options = baseOptions();
    let resolvePut!: (value: Awaited<ReturnType<typeof options.put>>) => void;
    options.put.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolvePut = resolve;
        }),
    );
    render(options);
    await flush();
    render(options).enable();
    await flush();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(render(options).status).toBe('error');
    expect(options.put.mock.calls[0]![2].aborted).toBe(true);
    expect(native.commitDeviceRegistrationMutation).not.toHaveBeenCalled();
    render(options).enable();
    await flush();
    expect(options.put.mock.calls.map((call) => call[1].clientGeneration)).toEqual([1, 1]);
    expect(render(options).status).toBe('enabled');
    resolvePut(
      await success({
        schemaVersion: 'native-notification-device.v1',
        deviceRegistrationId: DEVICE_ID,
        clientGeneration: 1,
      }),
    );
    await flush();
    expect(native.commitDeviceRegistrationMutation).toHaveBeenCalledTimes(1);
  });

  it('lets disable finish while acquisition is stuck and does not publish its late result', async () => {
    let resolveToken!: (value: { type: string; data: string }) => void;
    notifications.getDevicePushTokenAsync.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveToken = resolve;
        }),
    );
    const options = baseOptions();
    render(options);
    await flush();
    render(options).enable();
    await flush();
    render(options).disable();
    await flush();
    expect(render(options).status).toBe('not-determined');
    resolveToken({ type: 'ios', data: 'aabb' });
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'aabb' });
    await flush();
    expect(options.put).not.toHaveBeenCalled();
  });

  it('aborts and fences a late registration response when the principal changes', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    let resolvePut:
      ((value: Awaited<ReturnType<ReturnType<typeof baseOptions>['put']>>) => void) | undefined;
    const options = baseOptions();
    options.put.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolvePut = resolve;
        }),
    );

    render(options);
    await flush();
    expect(options.put).toHaveBeenCalledTimes(1);
    const oldSignal = options.put.mock.calls[0]![2] as AbortSignal;

    render({ ...options, authenticated: false, principalEpoch: 2 });
    expect(oldSignal.aborted).toBe(true);
    resolvePut?.({
      kind: 'success',
      value: {
        schemaVersion: 'native-notification-device.v1',
        deviceRegistrationId: DEVICE_ID,
        clientGeneration: 1,
      },
      serverTimeMs: 1_789_462_800_000,
    });
    await flush();

    expect(native.commitDeviceRegistrationMutation).not.toHaveBeenCalled();
  });
  it.each([2, 3])('automatically restores an allowed installation without local registration records (permission %s)', async permission => {
    native.readNotificationPreference.mockResolvedValue(null);
    notifications.getPermissionsAsync.mockResolvedValue({ ios: { status: permission } });
    const options = baseOptions();
    render(options);
    await flush();
    expect(render(options).status).toBe('enabled');
    expect(options.put).toHaveBeenCalledOnce();
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
    expect(native.writeNotificationPreference).not.toHaveBeenCalled();
  });

  it('recovers a startup token failure without opening settings or a permission prompt', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(null);
    notifications.getDevicePushTokenAsync.mockRejectedValueOnce(new Error('temporarily offline'));
    const options = baseOptions();
    render(options);
    await flush();
    expect(options.put).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(500);
    await flush();
    expect(render(options).status).toBe('enabled');
    expect(notifications.getDevicePushTokenAsync).toHaveBeenCalledTimes(2);
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
  });

  it('recovers a lost startup PUT response with the exact durable device journal', async () => {
    vi.useFakeTimers();
    native.readNotificationPreference.mockResolvedValue(true);
    const options = baseOptions();
    options.put.mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: true } as never);
    render(options);
    await flush();
    expect(options.put).toHaveBeenCalledOnce();
    const originalBody = options.put.mock.calls[0]![1];
    await vi.advanceTimersByTimeAsync(500);
    await flush();
    expect(render(options).status).toBe('enabled');
    expect(options.put).toHaveBeenCalledTimes(2);
    expect(options.put.mock.calls[1]![1]).toEqual(originalBody);
    expect(native.writeDeviceMutationJournal).toHaveBeenCalledOnce();
  });

  it('bounds share transport retry and manual retry while retaining the exact pending request', async () => {
    vi.useFakeTimers();
    const options = baseOptions();
    const issue = grantIssuer();
    issue.mockResolvedValue({ kind: 'transport', outcomeUnknown: true } as never);
    renderShare(options, issue);
    await flush();
    renderShare(options, issue);
    await flush();
    expect(issue).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(499);
    expect(issue).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(1);
    expect(issue).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1500);
    await flush();
    let state = renderShare(options, issue).grant;
    expect(state).toMatchObject({ status: 'unavailable', canRetry: false });
    state.retry();
    expect(issue).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(5000);
    state = renderShare(options, issue).grant;
    expect(state.canRetry).toBe(true);
    state.retry(); state.retry(); state.retry();
    await flush();
    expect(issue).toHaveBeenCalledTimes(4);
    const bodies = issue.mock.calls.map(call => call[1]);
    expect(bodies.every(body => JSON.stringify(body) === JSON.stringify(bodies[0]))).toBe(true);
    // Background cancellation removes the remaining backoff, not the journal.
    appState.emit('background');
    await vi.advanceTimersByTimeAsync(10_000);
    expect(issue).toHaveBeenCalledTimes(4);
    await expect(native.readGrantMutationJournal()).resolves.not.toBeNull();
  });

  it.each([429, 503])('does not automatically replay HTTP %s and enforces manual cooldown', async status => {
    vi.useFakeTimers();
    const options = baseOptions();
    const issue = grantIssuer();
    issue.mockResolvedValue({ kind: 'problem', problem: { status }, serverTimeMs: Date.now(), retryAfterMs: 12_000 } as never);
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    await vi.advanceTimersByTimeAsync(11_999);
    expect(renderShare(options, issue).grant.canRetry).toBe(false);
    expect(issue).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(1);
    const state = renderShare(options, issue).grant;
    expect(state.canRetry).toBe(true);
    expect(issue).toHaveBeenCalledOnce();
    state.retry(); await flush();
    expect(issue).toHaveBeenCalledTimes(2);
    expect(issue.mock.calls[1]![1]).toEqual(issue.mock.calls[0]![1]);
  });

  it('clears shared state while grant HTTP is pending and discards its late success', async () => {
    const options = baseOptions();
    const issue = grantIssuer();
    let finish!: (value: Awaited<ReturnType<typeof issue>>) => void;
    issue.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    expect(issue).toHaveBeenCalledOnce();
    renderShare({ ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 }, issue);
    await flush();
    expect(native.clearSharedState).toHaveBeenCalledOnce();
    finish({ kind: 'success', serverTimeMs: Date.now(), value: {
      schemaVersion: 'native-share-ingestion-grant.v1', grant: `ppig1_${'a'.repeat(43)}`,
      generation: 1, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(),
    } });
    await flush();
    expect(native.commitGrantMutation).not.toHaveBeenCalled();
  });

  it.each(['auth-problem', 'invalid-response', 'conflict', 'malformed-retry'])('does not auto-repeat a permanent share failure: %s', async kind => {
    vi.useFakeTimers();
    const options = baseOptions(); const issue = grantIssuer();
    issue.mockResolvedValue((kind === 'conflict'
      ? { kind: 'problem', problem: { status: 409, code: 'GRANT_GENERATION_CONFLICT' }, serverTimeMs: Date.now() }
      : kind === 'malformed-retry'
        ? { kind: 'problem', problem: { status: 429 }, retryAfterMs: null, serverTimeMs: Date.now() }
        : { kind }) as never);
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    await vi.advanceTimersByTimeAsync(120_000);
    // A conflict gets exactly one bounded installation reset and one fresh request (R6); nothing repeats after that.
    expect(issue).toHaveBeenCalledTimes(kind === 'conflict' ? 2 : 1);
    expect(native.resetShareInstallation).toHaveBeenCalledTimes(kind === 'conflict' ? 1 : 0);
    expect(renderShare(options, issue).grant).toMatchObject({ status: 'unavailable', canRetry: false });
  });

  it('limits repeated reissue-required responses to one successor rather than a generation loop', async () => {
    const options = baseOptions(); const issue = grantIssuer();
    issue.mockResolvedValue({ kind: 'problem', problem: { status: 409, code: 'GRANT_REISSUE_REQUIRED' }, serverTimeMs: Date.now() } as never);
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    expect(issue).toHaveBeenCalledTimes(2);
    expect(issue.mock.calls.map(call => call[1].expectedGrantGeneration)).toEqual([0, 1]);
    expect(renderShare(options, issue).grant.status).toBe('unavailable');
  });

  it('coalesces token events during a failed startup cycle instead of granting another retry budget', async () => {
    vi.useFakeTimers(); native.readNotificationPreference.mockResolvedValue(true);
    const options = baseOptions();
    options.put.mockResolvedValue({ kind: 'transport', outcomeUnknown: true } as never);
    render(options); await flush();
    const listener = notifications.addPushTokenListener.mock.calls[0]![0];
    listener({ type: 'ios', data: 'aabb' }); listener({ type: 'ios', data: 'aabb' });
    appState.emit('active'); render(options);
    await vi.advanceTimersByTimeAsync(2000); await flush();
    expect(options.put).toHaveBeenCalledTimes(3);
    expect(render(options).status).toBe('error');
  });

  it('cancels an active token-listener PUT on background and ignores its late ACK', async () => {
    native.readNotificationPreference.mockResolvedValue(true);
    const options = baseOptions(); render(options); await flush();
    let finish!: (value: Awaited<ReturnType<typeof options.put>>) => void;
    options.put.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'ffff' });
    await flush();
    const signal = options.put.mock.calls[1]![2];
    appState.emit('background'); await flush();
    expect(signal.aborted).toBe(true);
    finish({ kind: 'success', value: { schemaVersion: 'native-notification-device.v1', deviceRegistrationId: DEVICE_ID, clientGeneration: 2 }, serverTimeMs: Date.now() });
    await flush();
    expect(native.commitDeviceRegistrationMutation).toHaveBeenCalledOnce();
  });

  it('prepares the installation before any device journal read on a retained login', async () => {
    let prepared = false;
    native.prepareInstallation.mockImplementation(async () => { prepared = true; return { installationId: INSTALLATION_ID, installationGeneration: INSTALLATION_GENERATION }; });
    native.readDeviceMutationJournal.mockImplementation(async () => {
      if (!prepared) throw new Error('No installation marker'); return null;
    });
    native.readNotificationPreference.mockResolvedValue(null);
    const options = baseOptions(); const issue = grantIssuer();
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    expect(renderShare(options, issue).registration.status).toBe('enabled');
    expect(renderShare(options, issue).grant.status).toBe('ready');
  });

  it('explicit local recovery also releases share storage readiness after startup storage failure', async () => {
    native.readNotificationPreference.mockRejectedValueOnce(new Error('temporary read failure'));
    const options = baseOptions(); const issue = grantIssuer();
    renderShare(options, issue); await flush();
    expect(renderShare(options, issue).registration.storageReady).toBe(false);
    renderShare(options, issue).registration.enable(); await flush();
    expect(renderShare(options, issue).registration.storageReady).toBe(true);
    await flush();
    expect(renderShare(options, issue).grant.status).toBe('ready');
  });

  it('rejects retained explicit callbacks from a prior principal and background lifecycle', async () => {
    const options = baseOptions(); const old = render(options); await flush();
    const next = { ...options, principalEpoch: 2 }; render(next); await flush();
    old.enable(); old.disable(); await flush();
    expect(native.writeNotificationPreference).not.toHaveBeenCalled();
    const current = render(next); appState.emit('background');
    current.enable(); current.disable(); await flush();
    expect(native.writeNotificationPreference).not.toHaveBeenCalled();
    expect(options.put).not.toHaveBeenCalled();
  });

  it('does not call an old valid grant ready after an unknown rotation followed by 503', async () => {
    vi.useFakeTimers();
    native.readGrantMetadata.mockResolvedValue({ generation: 8, expiresAt: new Date(Date.now() + 60_000).toISOString(), deviceRegistrationId: null });
    const options = baseOptions(); const issue = grantIssuer();
    issue.mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: true } as never)
      .mockResolvedValueOnce({ kind: 'problem', problem: { status: 503 }, serverTimeMs: Date.now() } as never);
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    await vi.advanceTimersByTimeAsync(500); await flush();
    expect(renderShare(options, issue).grant.status).toBe('unavailable');
    expect(native.commitGrantMutation).not.toHaveBeenCalled();
  });

  it('preserves the same pending journal Retry-After deadline across foreground recovery', async () => {
    vi.useFakeTimers(); const options = baseOptions(); const issue = grantIssuer();
    issue.mockResolvedValue({ kind: 'problem', problem: { status: 429 }, serverTimeMs: Date.now(), retryAfterMs: 60_000 } as never);
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    expect(issue).toHaveBeenCalledOnce();
    appState.emit('background');
    const next = { ...options, principalEpoch: 2, sessionReady: false }; renderShare(next, issue);
    appState.emit('active'); next.sessionReady = true;
    renderShare(next, issue); await flush(); renderShare(next, issue); await flush();
    expect(issue).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(60_000); await flush();
    expect(issue).toHaveBeenCalledOnce();
    expect(renderShare(next, issue).grant.canRetry).toBe(true);
  });

  function emptyHint() {
    return emptyShareGrantBindingHint({ installationId: INSTALLATION_ID, installationGeneration: INSTALLATION_GENERATION });
  }
  function seedBoundGrant(deviceGeneration = 9) {
    native.readNotificationPreference.mockResolvedValue(true);
    native.readDeviceRegistrationMetadata.mockResolvedValue({ deviceRegistrationId: DEVICE_ID, clientGeneration: deviceGeneration, bodyVerifier: INITIAL_VERIFIER });
    native.readDeviceGenerationHighWater.mockResolvedValue(deviceGeneration);
    native.readGrantMetadata.mockResolvedValue({ generation: 12, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(), deviceRegistrationId: DEVICE_ID });
  }
  async function settleShare(options: ReturnType<typeof baseOptions>, issue: ReturnType<typeof grantIssuer>) {
    for (let i = 0; i < 4; i += 1) { renderShare(options, issue); await flush(); }
    return renderShare(options, issue);
  }
  function intent(expectedGrantGeneration = 12, deviceClientGeneration = 9) {
    return { clientRequestId: '8e0a24d6-a0ef-444b-a682-6572d80d6108', expectedGrantGeneration, deviceRegistrationId: DEVICE_ID, deviceClientGeneration };
  }
  function pendingJournal(bindingIntent = intent()) {
    const { deviceClientGeneration: _, ...fields } = bindingIntent;
    return JSON.stringify({ schemaVersion: 'native-share-grant-mutation.v1', installationId: INSTALLATION_ID, installationGeneration: INSTALLATION_GENERATION, ...fields });
  }

  it('rebinds the same device ID after a token generation change without opening settings', async () => {
    seedBoundGrant();
    hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
    const options = baseOptions(); const issue = grantIssuer(); await settleShare(options, issue);
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'ccdd' });
    await flush();
    const state = await settleShare(options, issue);
    expect(state.registration.confirmedBinding).toEqual({ deviceRegistrationId: DEVICE_ID, clientGeneration: 10 });
    expect(issue).toHaveBeenCalledOnce();
    expect(JSON.parse(hintStorage.value!).committed).toEqual({ grantGeneration: 13, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 10 });
  });

  it('repairs a cold restart after device commit but before share rebind exactly once', async () => {
    seedBoundGrant();
    hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
    const options = baseOptions(); const issue = grantIssuer(); await settleShare(options, issue);
    expect(issue).not.toHaveBeenCalled();
    notifications.getDevicePushTokenAsync.mockResolvedValue({ type: 'ios', data: 'ccdd' });
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'ccdd' });
    await flush(); // Device CAS landed, but no render handed it to the grant hook.
    hooks.reset(); await settleShare(options, issue);
    expect(issue).toHaveBeenCalledOnce();
    appState.emit('background'); appState.emit('active'); await settleShare(options, issue);
    expect(issue).toHaveBeenCalledOnce();
  });

  it('resumes a durable intent when the app stopped before native journal write', async () => {
    seedBoundGrant(); native.writeGrantMutationJournal.mockRejectedValueOnce(new Error('interrupted before journal write'));
    const options = baseOptions(); const issue = grantIssuer(); await settleShare(options, issue);
    expect(issue).not.toHaveBeenCalled();
    const originalIntent = JSON.parse(hintStorage.value!).intent;
    hooks.reset(); await settleShare(options, issue);
    expect(issue).toHaveBeenCalledOnce();
    expect(issue.mock.calls[0]![1]).toMatchObject({ clientRequestId: originalIntent.clientRequestId, expectedGrantGeneration: 12 });
    expect(hintStorage.setItem.mock.invocationCallOrder[0]).toBeLessThan(native.writeGrantMutationJournal.mock.invocationCallOrder[0]!);
    expect(native.writeGrantMutationJournal.mock.invocationCallOrder[0]).toBeLessThan(issue.mock.invocationCallOrder[0]!);
  });

  it('replays an unknown HTTP outcome with its original intent generation after restart', async () => {
    const issue = grantIssuer();
    issue.mockImplementationOnce(() => new Promise(() => undefined));
    const draw = (generation: number) => { hooks.begin(); return useNativeShareGrantRegistration({ enabled: true, authenticated: true, clearLocalCredential: false,
      bindingReady: true, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: generation, principalEpoch: 1, issue }); };
    draw(9); await flush();
    const originalBody = issue.mock.calls[0]![1];
    hooks.reset(); await flush(); // Unknown network result; native journal and hint survive.
    draw(10); await flush(); draw(10); await flush();
    expect(issue).toHaveBeenCalledTimes(3);
    expect(issue.mock.calls[1]![1]).toEqual(originalBody);
    const commits = hintStorage.setItem.mock.calls.map(call => JSON.parse(call[1]).committed).filter(Boolean);
    expect(commits[0]).toMatchObject({ grantGeneration: 1, deviceClientGeneration: 9 });
    expect(commits.at(-1)).toMatchObject({ grantGeneration: 2, deviceClientGeneration: 10 });
    expect(issue.mock.calls[2]![1]).not.toHaveProperty('clientRequestId', originalBody.clientRequestId);
  });

  it('finishes a native commit whose hint publication failed without a fresh request', async () => {
    seedBoundGrant(); const options = baseOptions(); const issue = grantIssuer();
    hintStorage.setItem.mockImplementation(async (_key, value) => {
      if (JSON.parse(value).committed !== null) throw new Error('interrupted hint write');
      hintStorage.value = value;
    });
    expect((await settleShare(options, issue)).grant.status).toBe('unavailable');
    expect(issue).toHaveBeenCalledOnce();
    expect(JSON.parse(hintStorage.value!).intent).not.toBeNull();
    hooks.reset();
    hintStorage.setItem.mockImplementation(async (_key, value) => { hintStorage.value = value; });
    expect((await settleShare(options, issue)).grant.status).toBe('ready');
    expect(issue).toHaveBeenCalledOnce();
    expect(JSON.parse(hintStorage.value!).committed).toMatchObject({ grantGeneration: 13, deviceClientGeneration: 9 });
  });

  it('replays a legacy pending journal before a fresh generation-proven binding', async () => {
    seedBoundGrant(); native.readGrantMutationJournal.mockResolvedValue(pendingJournal());
    const options = baseOptions(); const issue = grantIssuer(); await settleShare(options, issue);
    expect(issue).toHaveBeenCalledTimes(2);
    expect(issue.mock.calls[0]![1]).toMatchObject({ clientRequestId: intent().clientRequestId });
    expect(hintStorage.setItem.mock.invocationCallOrder[0]).toBeGreaterThan(native.commitGrantMutation.mock.invocationCallOrder[0]!);
    expect(JSON.parse(hintStorage.value!).committed).toMatchObject({ grantGeneration: 14, deviceClientGeneration: 9 });
    hooks.reset(); await settleShare(options, issue); expect(issue).toHaveBeenCalledTimes(2);
  });

  it.each(['missing', 'corrupt', 'foreign'])('safely refreshes a bound grant once with a %s hint', async kind => {
    seedBoundGrant();
    hintStorage.value = kind === 'missing' ? null : kind === 'corrupt' ? '{bad' : JSON.stringify({ ...emptyHint(),
      installationId: '12345678-1234-4234-a234-123456789abc', committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
    const options = baseOptions(); const issue = grantIssuer(); await settleShare(options, issue);
    expect(issue).toHaveBeenCalledOnce(); expect(native.clearSharedState).not.toHaveBeenCalled();
    hooks.reset(); await settleShare(options, issue); expect(issue).toHaveBeenCalledOnce();
  });

  it.each(['read', 'write'])('preserves the native credential and stops new requests on hint %s failure', async operation => {
    seedBoundGrant();
    if (operation === 'read') hintStorage.getItem.mockRejectedValue(new Error('I/O'));
    else hintStorage.setItem.mockRejectedValue(new Error('I/O'));
    const options = baseOptions(); const issue = grantIssuer();
    expect((await settleShare(options, issue)).grant.status).toBe('unavailable');
    expect(issue).not.toHaveBeenCalled(); expect(native.writeGrantMutationJournal).not.toHaveBeenCalled();
    expect(native.clearSharedState).not.toHaveBeenCalled();
  });

  it('waits for an admitted hint write before logout clears both native state and hint', async () => {
    let finish!: () => void;
    hintStorage.setItem.mockImplementationOnce((_key, value) => new Promise<void>(resolve => {
      finish = () => { hintStorage.value = value; resolve(); };
    }));
    const options = baseOptions(); const issue = grantIssuer();
    renderShare(options, issue); await flush(); renderShare(options, issue); await flush();
    renderShare({ ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 }, issue); await flush();
    expect(native.clearSharedState).not.toHaveBeenCalled();
    finish(); await flush();
    expect(native.clearSharedState).toHaveBeenCalledOnce();
    expect(hintStorage.removeItem).toHaveBeenCalledWith(SHARE_GRANT_BINDING_HINT_KEY);
    expect(hintStorage.value).toBeNull(); expect(issue).not.toHaveBeenCalled();
  });

  it('still clears native credentials when hint removal fails', async () => {
    hintStorage.removeItem.mockRejectedValue(new Error('I/O'));
    const options = { ...baseOptions(), authenticated: false, clearLocalCredential: true };
    renderShare(options, grantIssuer()); await flush();
    expect(native.clearSharedState).toHaveBeenCalledOnce(); expect(hintStorage.removeItem).toHaveBeenCalledOnce();
    expect(native.clearSharedState.mock.invocationCallOrder[0]).toBeLessThan(hintStorage.removeItem.mock.invocationCallOrder[0]!);
  });

  it('keeps each in-flight intent immutable and converges newer generations after its bounded follow-up', async () => {
    const issue = grantIssuer();
    const resolvers: Array<() => void> = [];
    issue.mockImplementationOnce((_id, input) => new Promise(resolve => resolvers.push(() => resolve({ kind: 'success', serverTimeMs: Date.now(), value: {
      schemaVersion: 'native-share-ingestion-grant.v1', grant: `ppig1_${'a'.repeat(43)}`, generation: input.expectedGrantGeneration + 1, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(),
    } }))))
      .mockImplementationOnce((_id, input) => new Promise(resolve => resolvers.push(() => resolve({ kind: 'success', serverTimeMs: Date.now(), value: {
        schemaVersion: 'native-share-ingestion-grant.v1', grant: `ppig1_${'a'.repeat(43)}`, generation: input.expectedGrantGeneration + 1, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(),
      } }))));
    const draw = (generation: number) => { hooks.begin(); return useNativeShareGrantRegistration({ enabled: true, authenticated: true, clearLocalCredential: false,
      bindingReady: true, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: generation, principalEpoch: 1, issue }); };
    draw(1); await flush(); draw(2); resolvers[0]!(); await flush();
    expect(JSON.parse(hintStorage.value!).intent.deviceClientGeneration).toBe(2);
    draw(3); resolvers[1]!(); await flush(); draw(3); await flush();
    expect(issue).toHaveBeenCalledTimes(3);
    expect(JSON.parse(hintStorage.value!).committed.deviceClientGeneration).toBe(3);
    expect(draw(3).status).toBe('ready');
  });

  it.each([2, 3])('restores an allowed null-preference installation after exact pending DELETE recovery (permission %s)', async permission => {
    native.readNotificationPreference.mockResolvedValue(null);
    notifications.getPermissionsAsync.mockResolvedValue({ ios: { status: permission } });
    const verifier = createHash('sha256').update(new TextEncoder().encode(JSON.stringify({ operation: 'DELETE' }))).digest('hex');
    native.readDeviceGenerationHighWater.mockResolvedValue(9);
    native.readDeviceMutationJournal.mockResolvedValue(canonicalDeviceMutationJournal({
      schemaVersion: 'native-notification-device-mutation.v2', operation: 'DELETE',
      installationId: INSTALLATION_ID, installationGeneration: INSTALLATION_GENERATION,
      clientGeneration: 10, bodyVerifier: verifier, body: null,
    }));
    native.commitDeviceRevocationMutation.mockImplementation(async () => {
      native.readDeviceMutationJournal.mockResolvedValue(null);
      native.readDeviceRegistrationMetadata.mockResolvedValue(null);
      native.readDeviceGenerationHighWater.mockResolvedValue(10);
      return true;
    });
    const options = baseOptions(); const issue = grantIssuer();
    let finish!: (value: Awaited<ReturnType<typeof options.put>>) => void;
    options.put.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    renderShare(options, issue); await flush();
    expect(options.remove).toHaveBeenCalledOnce(); expect(options.put).toHaveBeenCalledOnce();
    expect(options.put.mock.calls[0]![1]).toMatchObject({ clientGeneration: 11 });
    // A token arriving during the replacement PUT must still drain after the
    // old DELETE; revocation must not erase the lifecycle's listener callback.
    notifications.addPushTokenListener.mock.calls[0]![0]({ type: 'ios', data: 'ccdd' });
    finish({ kind: 'success', serverTimeMs: Date.now(), value: { schemaVersion: 'native-notification-device.v1', deviceRegistrationId: DEVICE_ID, clientGeneration: 11 } });
    await flush(); const state = await settleShare(options, issue);
    expect(options.put).toHaveBeenCalledTimes(2);
    expect(options.put.mock.calls[1]![1]).toMatchObject({ clientGeneration: 12, token: 'ccdd' });
    expect(state.registration.status).toBe('enabled');
    expect(state.grant.status).toBe('ready');
    expect(JSON.parse(hintStorage.value!).committed.deviceClientGeneration).toBe(12);
    expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
    expect(native.writeNotificationPreference).not.toHaveBeenCalled();
  });


  describe('share grant generation recovery', () => {
    const DIAGNOSTIC_KEY = 'pinpop.native.share-grant-diagnostic.v1';
    const NEXT_INSTALLATION = {
      installationId: '3f9b6d2a-8c41-4e7a-9b25-6d1c0e4f7a90',
      installationGeneration: '5a2e8c71-0d3b-4f96-a1c4-7e6b9d2f0c53',
    };
    const conflict = () => ({ kind: 'problem', problem: { status: 409, code: 'GRANT_GENERATION_CONFLICT' }, serverTimeMs: Date.now() }) as never;
    const diagnostic = (lastAutomaticResetAt: string | null) => JSON.stringify({
      schemaVersion: 'native-share-grant-diagnostic.v1', lastFailure: null, consecutiveConflicts: 0,
      lastAutomaticResetAt, automaticResetCount: lastAutomaticResetAt === null ? 0 : 1,
    });

    it('asks from the last committed generation when the extension removed the keychain grant', async () => {
      native.readLastCommittedGrantGeneration.mockResolvedValue(5);
      const issue = grantIssuer();
      const state = await settleShare(baseOptions(), issue);
      expect(issue.mock.calls.map(call => call[1].expectedGrantGeneration)).toEqual([5]);
      expect(state.grant.status).toBe('ready');
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
    });

    it('recovers a legacy expected-zero journal with one known-generation retry before any reset', async () => {
      const stuck = '8e0a24d6-a0ef-444b-a682-6572d80d6108';
      native.readLastCommittedGrantGeneration.mockResolvedValue(5);
      native.readGrantMutationJournal.mockResolvedValue(JSON.stringify({
        schemaVersion: 'native-share-grant-mutation.v1', installationId: INSTALLATION_ID,
        installationGeneration: INSTALLATION_GENERATION, clientRequestId: stuck, expectedGrantGeneration: 0, deviceRegistrationId: null,
      }));
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      const state = await settleShare(baseOptions(), issue);
      expect(issue.mock.calls.map(call => call[1].expectedGrantGeneration)).toEqual([0, 5]);
      expect(issue.mock.calls[0]![1].clientRequestId).toBe(stuck);
      expect(issue.mock.calls[1]![1].clientRequestId).not.toBe(stuck);
      expect(state.grant.status).toBe('ready');
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
    });

    it('resets the share installation once without logout clear and issues from zero unbound', async () => {
      native.resetShareInstallation.mockImplementation(async () => {
        native.prepareInstallation.mockResolvedValue(NEXT_INSTALLATION);
      });
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      const state = await settleShare(baseOptions(), issue);
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(native.clearSharedState).not.toHaveBeenCalled();
      expect(native.writeNotificationPreference).not.toHaveBeenCalled();
      expect(issue.mock.calls.map(call => [call[0], call[1].expectedGrantGeneration, call[1].deviceRegistrationId])).toEqual([
        [INSTALLATION_ID, 0, null],
        [NEXT_INSTALLATION.installationId, 0, null],
      ]);
      expect(state.grant.status).toBe('ready');
      const record = hintStorage.others.get(DIAGNOSTIC_KEY)!;
      // The recovered grant ends the conflict streak but keeps the 24-hour reset bound.
      expect(JSON.parse(record)).toMatchObject({
        automaticResetCount: 1, consecutiveConflicts: 0,
        lastFailure: { code: 'GRANT_GENERATION_CONFLICT', httpStatus: 409, phase: 'INITIAL', expected: 'ZERO' },
      });
      expect(record).not.toContain(INSTALLATION_ID);
      expect(record).not.toContain('ppig1_');
    });

    it('stops after the reset when the new installation conflicts again', async () => {
      native.resetShareInstallation.mockImplementation(async () => {
        native.prepareInstallation.mockResolvedValue(NEXT_INSTALLATION);
      });
      const issue = grantIssuer();
      issue.mockImplementation(async () => conflict());
      const options = baseOptions();
      const state = await settleShare(options, issue);
      appState.emit('background'); appState.emit('active');
      const later = await settleShare(options, issue);
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(issue.mock.calls.length).toBeLessThanOrEqual(3);
      expect(state.grant).toMatchObject({ status: 'unavailable', diagnosticCode: '409-GGC-PRS' });
      expect(later.grant.status).toBe('unavailable');
    });

    it('does not reset again within 24 hours and shows a support code instead', async () => {
      hintStorage.others.set(DIAGNOSTIC_KEY, diagnostic(diagnosticMinute(Date.now() - 60 * 60 * 1000)));
      const issue = grantIssuer();
      issue.mockImplementation(async () => conflict());
      const state = await settleShare(baseOptions(), issue);
      expect(issue).toHaveBeenCalledOnce();
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
      expect(state.grant).toMatchObject({ status: 'unavailable', diagnosticCode: '409-GGC-INI' });
    });

    it('fails closed when the diagnostic record cannot be read', async () => {
      const read = hintStorage.getItem.getMockImplementation()!;
      hintStorage.getItem.mockImplementation(async (key: string) => {
        if (key === DIAGNOSTIC_KEY) throw new Error('storage unavailable');
        return read(key);
      });
      const issue = grantIssuer();
      issue.mockImplementation(async () => conflict());
      const state = await settleShare(baseOptions(), issue);
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
      expect(state.grant.status).toBe('unavailable');
    });

    it('renews a matching bound grant inside the 48-hour window', async () => {
      seedBoundGrant();
      native.readGrantMetadata.mockResolvedValue({ generation: 12, expiresAt: new Date(Date.now() + 86_400_000).toISOString(), deviceRegistrationId: DEVICE_ID });
      hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
      const issue = grantIssuer();
      const state = await settleShare(baseOptions(), issue);
      expect(issue.mock.calls.map(call => [call[1].expectedGrantGeneration, call[1].deviceRegistrationId])).toEqual([[12, DEVICE_ID]]);
      expect(state.grant.status).toBe('ready');
    });

    /** The App composition: a reset bumps the installation epoch that the notification owner follows. */
    function composed(options: ReturnType<typeof baseOptions>, issue: ReturnType<typeof grantIssuer>) {
      let epoch = 0;
      const draw = (next = options) => {
        hooks.begin();
        const registration = useNativeNotificationRegistration({ ...next, installationEpoch: epoch });
        const grant = useNativeShareGrantRegistration({
          enabled: true, authenticated: next.authenticated, clearLocalCredential: next.clearLocalCredential,
          principalEpoch: next.principalEpoch, deviceRegistrationId: registration.deviceRegistrationId,
          deviceClientGeneration: registration.confirmedBinding?.clientGeneration ?? null,
          bindingReady: registration.bindingReady, storageReady: registration.storageReady, sessionReady: next.sessionReady,
          issue, onInstallationReset: () => { epoch += 1; }, bindingEpoch: registration.bindingEpoch,
        });
        return { registration, grant };
      };
      const settle = async (next = options) => {
        for (let i = 0; i < 8; i += 1) { draw(next); await flush(); }
        return draw(next);
      };
      return { draw, settle, epoch: () => epoch };
    }
    function resetToNextInstallation() {
      native.resetShareInstallation.mockImplementation(async () => {
        native.prepareInstallation.mockResolvedValue(NEXT_INSTALLATION);
        native.readGrantMetadata.mockResolvedValue(null);
        native.readLastCommittedGrantGeneration.mockResolvedValue(null);
        native.readDeviceRegistrationMetadata.mockResolvedValue(null);
        native.readDeviceGenerationHighWater.mockResolvedValue(null);
        native.readDeviceMutationJournal.mockResolvedValue(null);
        native.readGrantMutationJournal.mockResolvedValue(null);
      });
    }

    it('re-registers notifications on the new installation after a reset and rebinds the grant once', async () => {
      seedBoundGrant();
      native.readGrantMetadata.mockResolvedValue(null);
      hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
      resetToNextInstallation();
      const options = baseOptions();
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      const app = composed(options, issue);
      const state = await app.settle();

      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(app.epoch()).toBe(1);
      expect(native.writeNotificationPreference).not.toHaveBeenCalled();
      // The new installation is registered for push without asking again.
      expect(options.put.mock.calls.some(call => call[0] === NEXT_INSTALLATION.installationId)).toBe(true);
      expect(notifications.requestPermissionsAsync).not.toHaveBeenCalled();
      const calls = issue.mock.calls.map(call => [call[0], call[1].expectedGrantGeneration, call[1].deviceRegistrationId]);
      // Conflict, unbound issue on the new installation, then exactly one rebind to the newly confirmed device.
      expect(calls[0]).toEqual([INSTALLATION_ID, 0, DEVICE_ID]);
      expect(calls.slice(1)).toEqual([[NEXT_INSTALLATION.installationId, 0, null], [NEXT_INSTALLATION.installationId, 1, DEVICE_ID]]);
      expect(state.grant.status).toBe('ready');
    });

    it('keeps an explicit notification OFF after a reset', async () => {
      native.readNotificationPreference.mockResolvedValue(false);
      resetToNextInstallation();
      const options = baseOptions();
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      const app = composed(options, issue);
      const state = await app.settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(options.put).not.toHaveBeenCalled();
      expect(issue.mock.calls.map(call => call[1].deviceRegistrationId)).toEqual([null, null]);
      expect(state.grant.status).toBe('ready');
    });

    it('does not reset when the conflict arrives during the rebind after a published grant', async () => {
      native.readNotificationPreference.mockResolvedValue(true);
      native.readGrantMetadata.mockResolvedValue({ generation: 3, expiresAt: new Date(Date.now() + 7 * 86_400_000).toISOString(), deviceRegistrationId: null });
      native.readLastCommittedGrantGeneration.mockResolvedValue(3);
      hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 3, deviceRegistrationId: null, deviceClientGeneration: null } });
      const options = baseOptions();
      const issue = grantIssuer();
      const success = issue.getMockImplementation()!;
      issue.mockImplementation(async (installation, input) =>
        input.deviceRegistrationId === null ? success(installation, input) : conflict());
      const app = composed(options, issue);
      const state = await app.settle();
      expect(issue.mock.calls.map(call => [call[1].expectedGrantGeneration, call[1].deviceRegistrationId])).toEqual([[3, DEVICE_ID]]);
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
      // The still-valid unbound grant stays usable for sharing.
      expect(state.grant.status).toBe('ready');
    });

    it('never resets after the lifecycle was aborted by background or logout', async () => {
      let release!: () => void;
      const hold = new Promise<void>(resolve => { release = resolve; });
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => { await hold; return conflict(); });
      const options = baseOptions();
      const app = composed(options, issue);
      app.draw(); await flush(); app.draw(); await flush();
      appState.emit('background');
      app.draw({ ...options, authenticated: false, clearLocalCredential: true, principalEpoch: 2 });
      release(); await flush(); await flush();
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
      expect(native.clearSharedState).toHaveBeenCalledOnce();
    });

    it('classifies an idempotency conflict and a conflict after reissue as recoverable conflicts', async () => {
      resetToNextInstallation();
      const idc = grantIssuer();
      idc.mockImplementationOnce(async () => ({ kind: 'problem', problem: { status: 409, code: 'IDEMPOTENCY_CONFLICT' }, serverTimeMs: Date.now() }) as never);
      expect((await composed(baseOptions(), idc).settle()).grant.status).toBe('ready');
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(JSON.parse(hintStorage.others.get(DIAGNOSTIC_KEY)!).lastFailure).toMatchObject({ code: 'IDEMPOTENCY_CONFLICT', phase: 'INITIAL' });
    });

    it('records a conflict that follows a reissue with the reissue phase', async () => {
      resetToNextInstallation();
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => ({ kind: 'problem', problem: { status: 409, code: 'GRANT_REISSUE_REQUIRED' }, serverTimeMs: Date.now() }) as never);
      issue.mockImplementationOnce(async () => conflict());
      const state = await composed(baseOptions(), issue).settle();
      expect(issue.mock.calls.map(call => call[1].expectedGrantGeneration)).toEqual([0, 1, 0]);
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(JSON.parse(hintStorage.others.get(DIAGNOSTIC_KEY)!).lastFailure).toMatchObject({ code: 'GRANT_GENERATION_CONFLICT', phase: 'REISSUE' });
      expect(state.grant.status).toBe('ready');
    });

    it('treats a foreign pending journal as a conflict and recovers on a fresh installation', async () => {
      resetToNextInstallation();
      native.readGrantMutationJournal.mockResolvedValue(JSON.stringify({
        schemaVersion: 'native-share-grant-mutation.v1', installationId: NEXT_INSTALLATION.installationId,
        installationGeneration: NEXT_INSTALLATION.installationGeneration, clientRequestId: '8e0a24d6-a0ef-444b-a682-6572d80d6108',
        expectedGrantGeneration: 4, deviceRegistrationId: null,
      }));
      native.resetShareInstallation.mockImplementation(async () => {
        native.prepareInstallation.mockResolvedValue(NEXT_INSTALLATION);
        native.readGrantMutationJournal.mockResolvedValue(null);
      });
      const issue = grantIssuer();
      const state = await composed(baseOptions(), issue).settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(issue.mock.calls.map(call => [call[0], call[1].expectedGrantGeneration])).toEqual([[NEXT_INSTALLATION.installationId, 0]]);
      expect(JSON.parse(hintStorage.others.get(DIAGNOSTIC_KEY)!).lastFailure).toMatchObject({ code: 'FOREIGN_JOURNAL' });
      expect(state.grant.status).toBe('ready');
    });

    it('sends a conflicting renewal of a matching bound grant through the ladder instead of keeping it', async () => {
      seedBoundGrant();
      native.readGrantMetadata.mockResolvedValue({ generation: 12, expiresAt: new Date(Date.now() + 86_400_000).toISOString(), deviceRegistrationId: DEVICE_ID });
      native.readLastCommittedGrantGeneration.mockResolvedValue(12);
      hintStorage.value = JSON.stringify({ ...emptyHint(), committed: { grantGeneration: 12, deviceRegistrationId: DEVICE_ID, deviceClientGeneration: 9 } });
      resetToNextInstallation();
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      const state = await composed(baseOptions(), issue).settle();
      expect(issue.mock.calls[0]![1]).toMatchObject({ expectedGrantGeneration: 12, deviceRegistrationId: DEVICE_ID });
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(state.grant.status).toBe('ready');
    });

    it('keeps the grant published in the same cycle when its immediate rebind conflicts', async () => {
      native.readNotificationPreference.mockResolvedValue(true);
      const options = baseOptions();
      const put = options.put.getMockImplementation()!;
      let releasePut!: () => void;
      const putHold = new Promise<void>(resolve => { releasePut = resolve; });
      options.put.mockImplementation(async (installation, input, signal) => { await putHold; return put(installation, input, signal); });
      const issue = grantIssuer();
      const success = issue.getMockImplementation()!;
      issue.mockImplementation(async (installation, input) => {
        if (input.deviceRegistrationId !== null) return conflict();
        // The device confirmation lands while the first unbound grant is being issued.
        releasePut();
        for (let i = 0; i < 6; i += 1) { app.draw(); await flush(); }
        return success(installation, input);
      });
      const app = composed(options, issue);
      const state = await app.settle();
      const devices = issue.mock.calls.map(call => call[1].deviceRegistrationId);
      expect(devices[0]).toBeNull();
      expect(devices[1]).toBe(DEVICE_ID);
      expect(devices.length).toBeLessThanOrEqual(3);
      expect(native.resetShareInstallation).not.toHaveBeenCalled();
      expect(state.grant.status).toBe('ready');
    });

    it('converges after restarting at any point around a reset without a second reset', async () => {
      resetToNextInstallation();
      const issue = grantIssuer();
      issue.mockImplementationOnce(async () => conflict());
      // The app stops right after the native reset, before the new installation is issued.
      native.resetShareInstallation.mockImplementation(async () => {
        native.prepareInstallation.mockResolvedValue(NEXT_INSTALLATION);
        native.readGrantMetadata.mockResolvedValue(null);
        native.readLastCommittedGrantGeneration.mockResolvedValue(null);
        native.readGrantMutationJournal.mockResolvedValue(null);
        appState.emit('background');
      });
      const options = baseOptions();
      const first = composed(options, issue);
      await first.settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(first.epoch()).toBe(1);
      // Cold start with the preserved native state, hint and diagnostic record.
      hooks.reset();
      appState.emit('active');
      const restarted = composed(options, issue);
      const state = await restarted.settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(issue.mock.calls.slice(1).map(call => [call[0], call[1].expectedGrantGeneration, call[1].deviceRegistrationId]))
        .toEqual([[NEXT_INSTALLATION.installationId, 0, null]]);
      expect(state.grant.status).toBe('ready');
      // A later conflict within 24 hours on a new process does not reset again.
      hooks.reset();
      native.readGrantMetadata.mockResolvedValue(null);
      native.readLastCommittedGrantGeneration.mockResolvedValue(null);
      issue.mockImplementation(async () => conflict());
      const later = await composed(options, issue).settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(later.grant.status).toBe('unavailable');
    });

    it('never resets for a previous owner after an owner change or withdrawal', async () => {
      for (const next of [{ principalEpoch: 2 }, { authenticated: false, clearLocalCredential: true, principalEpoch: 2 }]) {
        vi.clearAllMocks();
        hooks.reset();
        let release!: () => void;
        const hold = new Promise<void>(resolve => { release = resolve; });
        const issue = grantIssuer();
        issue.mockImplementationOnce(async () => { await hold; return conflict(); });
        const options = baseOptions();
        const app = composed(options, issue);
        app.draw(); await flush(); app.draw(); await flush();
        app.draw({ ...options, ...next });
        release(); await flush(); await flush();
        expect(native.resetShareInstallation).not.toHaveBeenCalled();
      }
    });

    it('recovers when the permission alert interrupts the first issue and the retry conflicts', async () => {
      resetToNextInstallation();
      const issue = grantIssuer();
      let release!: () => void;
      const hold = new Promise<void>(resolve => { release = resolve; });
      issue.mockImplementationOnce(async () => { await hold; return conflict(); });
      issue.mockImplementationOnce(async () => conflict());
      const options = baseOptions();
      const app = composed(options, issue);
      app.draw(); await flush(); app.draw(); await flush();
      appState.emit('inactive');
      release(); await flush();
      appState.emit('active');
      const state = await app.settle();
      expect(native.resetShareInstallation).toHaveBeenCalledOnce();
      expect(issue.mock.calls.at(-1)![0]).toBe(NEXT_INSTALLATION.installationId);
      expect(state.grant.status).toBe('ready');
    });

    it('removes the diagnostic record on logout', async () => {
      hintStorage.others.set(DIAGNOSTIC_KEY, diagnostic(null));
      const options = baseOptions();
      const issue = grantIssuer();
      await settleShare(options, issue);
      renderShare({ ...options, authenticated: false, clearLocalCredential: true }, issue);
      await flush();
      expect(hintStorage.others.has(DIAGNOSTIC_KEY)).toBe(false);
      expect(native.clearSharedState).toHaveBeenCalledOnce();
    });
  });
});
