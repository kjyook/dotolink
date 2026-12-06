import type { NativeSavedPlaceForegroundResult } from '../auth-runtime';

export interface NativeWalkingRoutePermissionLease {
  readonly signal: AbortSignal;
  readonly requestPermission: (request: () => Promise<boolean>) => Promise<boolean>;
  readonly canRetainIntent: () => boolean;
  readonly currentPrincipalEpoch: () => number | null;
  readonly timedOut: () => boolean;
  readonly release: () => void;
}

export interface NativeWalkingRoutePermissionPort {
  readonly begin: (signal: AbortSignal) => NativeWalkingRoutePermissionLease | null;
  readonly currentPrincipalEpoch: () => number | null;
}

export interface NativeAndroidWalkingRoutePermissionLifecycle {
  readonly begin: () => number | null;
  readonly snapshot: (id: number) => 'pending' | 'paused' | 'returned' | 'left' | 'unknown';
  readonly finish: (id: number) => void;
}

interface Dependencies {
  readonly os?: string;
  readonly androidLifecycle?: NativeAndroidWalkingRoutePermissionLifecycle | null;
  readonly isActive: () => boolean;
  readonly currentPrincipalEpoch: () => number | null;
  readonly session: () => Readonly<{ lineage: number; available: boolean }>;
  readonly lifetimeMs?: number;
}

/** Auth owns identity proof; this coordinator never receives a token, destination or fix. */
export function createNativeWalkingRoutePermissionCoordinator(dependencies: Dependencies) {
  let foregroundReady = false;
  let operation: {
    cancel: () => void;
    appState: (state: string) => void;
    authChanged: () => void;
    foreground: (result: NativeSavedPlaceForegroundResult | null) => void;
  } | null = null;
  const currentPrincipalEpoch = () =>
    foregroundReady && dependencies.isActive() ? dependencies.currentPrincipalEpoch() : null;
  const lifetimeMs = dependencies.lifetimeMs ?? 30_000;
  if (!Number.isFinite(lifetimeMs) || lifetimeMs <= 0) throw new Error('Invalid permission lifetime');

  const port: NativeWalkingRoutePermissionPort = Object.freeze({
    currentPrincipalEpoch,
    begin: (parentSignal: AbortSignal) => {
      operation?.cancel();
      const initialEpoch = currentPrincipalEpoch();
      const identity = dependencies.session();
      if (parentSignal.aborted || initialEpoch === null || !identity.available) return null;
      const initialLineage = identity.lineage;
      const controller = new AbortController();
      let closed = false;
      let expired = false;
      let requested = false;
      let permissionPending = false;
      let permissionSettled = false;
      let suspended = false;
      let returned = false;
      let authorizedEpoch: number | null = initialEpoch;
      let proofEpoch: number | null = null;
      let androidTicket: number | null = null;
      let wake: (() => void) | null = null;
      const androidState = () => {
        if (androidTicket === null) return 'unknown';
        try {
          return dependencies.androidLifecycle?.snapshot(androidTicket) ?? 'unknown';
        } catch {
          return 'unknown';
        }
      };
      const sameIdentity = () => {
        const current = dependencies.session();
        return current.available && current.lineage === initialLineage;
      };
      const cleanup = () => {
        clearTimeout(timer);
        parentSignal.removeEventListener('abort', cancel);
        if (operation === owned) operation = null;
        if (androidTicket !== null) {
          try { dependencies.androidLifecycle?.finish(androidTicket); } catch { /* Fail closed. */ }
          androidTicket = null;
        }
        wake?.();
        wake = null;
      };
      const cancel = () => {
        if (closed) return;
        closed = true;
        cleanup();
        controller.abort();
      };
      const authorizeReturn = () => {
        if (!suspended || !returned || !permissionSettled || proofEpoch === null || closed) return;
        if (
          (dependencies.os === 'android' && androidState() !== 'returned') ||
          !sameIdentity() ||
          currentPrincipalEpoch() !== proofEpoch
        ) return cancel();
        authorizedEpoch = proofEpoch;
        wake?.();
      };
      const owned = {
        cancel,
        appState: (state: string) => {
          if (state === 'background') {
            // Android's own permission Activity may pause this Activity. This is only a
            // provisional hold: native pause/resume without stop and Auth SAME are
            // required before location or a route request may continue.
            if (
              dependencies.os !== 'android' ||
              androidTicket === null ||
              (!permissionPending && !suspended) ||
              returned ||
              androidState() === 'left' ||
              androidState() === 'unknown'
            ) return cancel();
            suspended = true;
            authorizedEpoch = null;
          } else if (state === 'unknown' || state === 'extension') {
            cancel();
          } else if (state === 'inactive') {
            // Only an actual, currently owned system request can open this exception.
            if (
              (!permissionPending && !suspended) ||
              returned ||
              (dependencies.os === 'android' && androidTicket === null)
            ) return cancel();
            suspended = true;
            authorizedEpoch = null;
          } else if (state === 'active' && suspended) {
            returned = true;
            authorizeReturn();
          }
        },
        authChanged: () => {
          if (!sameIdentity()) cancel();
          else if (authorizedEpoch !== null && currentPrincipalEpoch() !== authorizedEpoch) cancel();
        },
        foreground: (result: NativeSavedPlaceForegroundResult | null) => {
          if (!suspended) return;
          if (result?.outcome !== 'SAME' || !sameIdentity()) return cancel();
          proofEpoch = result.principalEpoch;
          authorizeReturn();
        },
      };
      const timer = setTimeout(() => {
        expired = true;
        cancel();
      }, lifetimeMs);
      operation = owned;
      parentSignal.addEventListener('abort', cancel, { once: true });
      return Object.freeze({
        signal: controller.signal,
        timedOut: () => expired,
        canRetainIntent: () =>
          !closed && sameIdentity() &&
          (permissionPending || (suspended && authorizedEpoch === null)) &&
          (dependencies.os !== 'android' ||
            (androidTicket !== null && !['left', 'unknown'].includes(androidState()))),
        currentPrincipalEpoch: () =>
          !closed && sameIdentity() && currentPrincipalEpoch() === authorizedEpoch
            ? authorizedEpoch
            : null,
        requestPermission: async (request: () => Promise<boolean>) => {
          if (closed || requested || currentPrincipalEpoch() !== initialEpoch) {
            throw new Error('Walking-route permission intent is no longer current');
          }
          requested = true;
          if (dependencies.os === 'android') {
            try { androidTicket = dependencies.androidLifecycle?.begin() ?? null; } catch { androidTicket = null; }
            if (androidTicket === null) {
              cancel();
              throw new Error('Android walking-route permission lifecycle unavailable');
            }
          }
          permissionPending = true;
          let rejectCancelled: () => void = () => undefined;
          const cancelled = new Promise<never>((_, reject) => {
            rejectCancelled = () => reject(new Error('Permission cancelled'));
          });
          controller.signal.addEventListener('abort', rejectCancelled, { once: true });
          try {
            return await Promise.race([
              (async () => {
                const granted = await request();
                permissionPending = false;
                permissionSettled = true;
                if (dependencies.os === 'android' && suspended && ['left', 'unknown'].includes(androidState())) {
                  cancel();
                }
                authorizeReturn();
                if (!closed && suspended && authorizedEpoch === null) {
                  await new Promise<void>((resolve) => { wake = resolve; });
                }
                if (
                  closed || !sameIdentity() || currentPrincipalEpoch() !== authorizedEpoch ||
                  (dependencies.os === 'android' && suspended && androidState() !== 'returned')
                ) {
                  throw new Error('Walking-route foreground authorization unavailable');
                }
                return granted;
              })(),
              cancelled,
            ]);
          } finally {
            controller.signal.removeEventListener('abort', rejectCancelled);
            permissionPending = false;
          }
        },
        release: () => {
          if (closed) return;
          closed = true;
          cleanup();
        },
      });
    },
  });
  return Object.freeze({
    port,
    appState: (state: string) => {
      if (state !== 'active') foregroundReady = false;
      operation?.appState(state);
    },
    authChanged: () => operation?.authChanged(),
    foreground: (result: NativeSavedPlaceForegroundResult | null) => {
      foregroundReady = dependencies.isActive();
      operation?.foreground(result);
    },
    dispose: () => {
      foregroundReady = false;
      operation?.cancel();
    },
  });
}
