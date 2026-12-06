import { LocationManager } from '@maplibre/maplibre-react-native';
import { Platform } from 'react-native';
import type { SavedPlaceVisitLocation } from '@pinpop/shared/saved-place-visit-v2';
import type { NativeLocationUsageGate } from './location-usage-gate';
import type {
  NativeMapWalkingRoutePermissionLease,
  NativeMapWalkingRoutePermissionPort,
} from './walking-route-permission/permission-port';
import { readNativeLocationSettingsPermission } from './native-location-permission-observation';
import { createNativeUserLocationRuntimePort } from './native-user-location-platform';

export type VisitSampleResult =
  | { kind: 'success'; location: SavedPlaceVisitLocation }
  | { kind: 'failure'; reason: 'app-off' | 'os-denied' | 'stale' | 'inaccurate' | 'unavailable' };
export interface VisitSampleDependencies {
  os: string;
  now(): number;
  inspect(): Promise<string>;
  request(): Promise<boolean>;
  position(): Promise<unknown>;
  listen(fn: (value: unknown) => void): void;
  remove(fn: (value: unknown) => void): void;
}
export function normalizeVisitSample(raw: unknown, os: string, now: number): VisitSampleResult {
  const r = raw as {
    timestamp?: unknown;
    coords?: { latitude?: unknown; longitude?: unknown; accuracy?: unknown };
  } | null;
  const lat = r?.coords?.latitude,
    lon = r?.coords?.longitude,
    accuracy = r?.coords?.accuracy;
  const time = typeof r?.timestamp === 'number' ? r.timestamp * (os === 'ios' ? 1000 : 1) : NaN;
  if (
    typeof lat !== 'number' ||
    !Number.isFinite(lat) ||
    Math.abs(lat) > 90 ||
    typeof lon !== 'number' ||
    !Number.isFinite(lon) ||
    Math.abs(lon) > 180 ||
    typeof accuracy !== 'number' ||
    !Number.isFinite(accuracy) ||
    accuracy < 0 ||
    !Number.isFinite(time)
  )
    return { kind: 'failure', reason: 'unavailable' };
  if (now - time > 30000 || time - now > 5000) return { kind: 'failure', reason: 'stale' };
  if (accuracy > 50) return { kind: 'failure', reason: 'inaccurate' };
  return {
    kind: 'success',
    location: {
      latitude: lat,
      longitude: lon,
      accuracyMeters: accuracy,
      capturedAt: new Date(Math.round(time)).toISOString(),
    },
  };
}
/** One shot; usage/owner/foreground cancellation removes every listener. Never uses walking's 250m quality. */
export function createNativeVisitSampleAdapter(
  usage: NativeLocationUsageGate,
  permission: NativeMapWalkingRoutePermissionPort,
  provided?: VisitSampleDependencies,
) {
  const action = provided ? null : createNativeUserLocationRuntimePort();
  const d = provided ?? {
    os: Platform.OS,
    now: Date.now,
    inspect: readNativeLocationSettingsPermission,
    request: async () => (await action!.requestPermission()) === 'granted',
    position: () => LocationManager.getCurrentPosition(),
    listen: (fn: (x: unknown) => void) => LocationManager.addListener(fn),
    remove: (fn: (x: unknown) => void) => LocationManager.removeListener(fn),
  };
  let activeLease: NativeMapWalkingRoutePermissionLease | null = null;
  const acquire = async (signal: AbortSignal): Promise<VisitSampleResult> => {
    if (!usage.isEnabled()) return { kind: 'failure', reason: 'app-off' };
    const abort = new AbortController();
    const cancel = () => abort.abort();
    signal.addEventListener('abort', cancel, { once: true });
    if (signal.aborted) cancel();
    const unsub = usage.subscribe(() => {
      if (!usage.isEnabled()) cancel();
    });
    const lease = permission.begin(abort.signal);
    if (!lease) {
      unsub();
      signal.removeEventListener('abort', cancel);
      return { kind: 'failure', reason: 'unavailable' };
    }
    activeLease = lease;
    const leaseCancel = () => abort.abort();
    lease.signal.addEventListener('abort', leaseCancel, { once: true });
    let stop: (() => void) | undefined;
    let lastFailure: VisitSampleResult = { kind: 'failure', reason: 'unavailable' };
    const deadline = setTimeout(() => {
      stop?.();
      abort.abort();
    }, 8000);
    try {
      const interrupted = new Promise<VisitSampleResult>((resolve) => {
        const end = () => resolve(lastFailure);
        abort.signal.addEventListener('abort', end, { once: true });
        stop = end;
        if (abort.signal.aborted) end();
      });
      const perform = async (): Promise<VisitSampleResult> => {
        const observed = await d.inspect();
        if (abort.signal.aborted) return { kind: 'failure', reason: 'unavailable' };
        if (observed === 'denied-settings-required' || observed === 'restricted-settings-required')
          return { kind: 'failure', reason: 'os-denied' };
        if (observed !== 'granted' && observed !== 'requestable')
          return { kind: 'failure', reason: 'unavailable' };
        if (observed === 'requestable' && !(await lease.requestPermission(d.request)))
          return { kind: 'failure', reason: 'os-denied' };
        if (
          abort.signal.aborted ||
          !usage.isEnabled() ||
          lease.currentPrincipalEpoch() === null ||
          lease.currentPrincipalEpoch() !== permission.currentPrincipalEpoch()
        )
          return { kind: 'failure', reason: 'unavailable' };
        return new Promise((resolve) => {
          let done = false;
          const finish = (value: VisitSampleResult) => {
            if (done) return;
            done = true;
            d.remove(listener);
            abort.signal.removeEventListener('abort', end);
            resolve(value);
          };
          const end = () => finish(lastFailure);
          const listener = (raw: unknown) => {
            if (done || abort.signal.aborted) return;
            const sample = normalizeVisitSample(raw, d.os, d.now());
            if (sample.kind === 'success') finish(sample);
            else lastFailure = sample;
          };
          abort.signal.addEventListener('abort', end, { once: true });
          try {
            d.listen(listener);
            if (!done)
              void d
                .position()
                .then(listener, () => finish({ kind: 'failure', reason: 'unavailable' }));
          } catch {
            finish({ kind: 'failure', reason: 'unavailable' });
          }
        });
      };
      return await Promise.race([perform(), interrupted]);
    } catch {
      return { kind: 'failure', reason: 'unavailable' };
    } finally {
      clearTimeout(deadline);
      abort.abort();
      unsub();
      signal.removeEventListener('abort', cancel);
      lease.signal.removeEventListener('abort', leaseCancel);
      lease.release();
      if (activeLease === lease) activeLease = null;
    }
  };
  acquire.isPermissionPromptPending = () => activeLease?.canRetainIntent() ?? false;
  return acquire;
}
