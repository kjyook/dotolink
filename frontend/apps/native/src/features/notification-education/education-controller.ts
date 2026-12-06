import type { NativeNotificationRegistrationController } from '../extraction-jobs';
import type { PermissionSettingsPort, PushPermission } from '../app-settings';
import type { NotificationEducationStore } from './education-store';

export interface EducationContext {
  readonly owner: number;
  readonly signedOut: boolean;
  readonly authenticated: boolean;
  readonly sessionReady: boolean;
  readonly foreground: boolean;
  readonly supported: boolean;
  readonly mapAvailable: boolean;
  readonly reducedMotion: boolean;
  readonly registration: NativeNotificationRegistrationController['status'];
}
export interface EducationSnapshot {
  readonly presentation: number | null;
  readonly visible: boolean;
  readonly example: 'processing' | 'completed';
  readonly step: 'share' | 'notification';
  readonly sharePhase: 'idle' | 'preparing' | 'presenting';
  readonly shareError: boolean;
  readonly permission: PushPermission | 'checking' | 'error';
  readonly busy: boolean;
  readonly actionError: boolean;
  readonly registration: NativeNotificationRegistrationController['status'];
}
export interface EducationPorts {
  readonly shareOnly?: boolean;
  readonly waitForForegroundAfterShare?: boolean;
  readonly permissions: Pick<PermissionSettingsPort, 'readPushPermission' | 'openSettings'>;
  readonly enable: () => void;
  readonly share?: (id: number) => Promise<unknown>;
  readonly cancelShare?: (id: number) => void;
  readonly onComplete?: () => void;
  readonly now?: () => number;
}
const empty: EducationSnapshot = {
  presentation: null,
  visible: false,
  example: 'processing',
  step: 'notification',
  sharePhase: 'idle',
  shareError: false,
  permission: 'checking',
  busy: false,
  actionError: false,
  registration: 'unavailable',
};

/** Marker lifetime and presentation lifetime are intentionally independent. */
export function createNotificationEducationController(
  store: NotificationEducationStore,
  ports: EducationPorts,
) {
  let snapshot: EducationSnapshot = Object.freeze(empty);
  let context: EducationContext | null = null;
  let owner: number | null = null;
  let generation = 0;
  let readGeneration = 0;
  let enabledAttempt = false;
  let completionRequested = false;
  let completing = false;
  let settingsAttempt = false;
  let shareReturned = false;
  let active = false;
  let unsubscribe: (() => void) | null = null;
  let elapsed = 0;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let startedAt: number | null = null;
  const now = ports.now ?? (() => performance.now());
  const listeners = new Set<() => void>();
  const publish = (patch: Partial<EducationSnapshot>) => {
    const next = { ...snapshot, ...patch };
    if (
      (Object.keys(next) as Array<keyof EducationSnapshot>).every(
        (key) => next[key] === snapshot[key],
      )
    )
      return;
    snapshot = Object.freeze(next);
    listeners.forEach((listener) => listener());
  };
  const pauseTimer = () => {
    if (timer !== null) clearTimeout(timer);
    timer = null;
    if (startedAt !== null) elapsed += Math.max(0, now() - startedAt);
    startedAt = null;
  };
  const end = () => {
    if (snapshot.presentation !== null && snapshot.sharePhase === 'presenting')
      ports.cancelShare?.(snapshot.presentation);
    completionRequested = false;
    settingsAttempt = false;
    shareReturned = false;
    pauseTimer();
    elapsed = 0;
    owner = null;
    ++generation;
    ++readGeneration;
    enabledAttempt = false;
    publish(empty);
  };
  const owns = (id: number) => active && snapshot.presentation === id && owner === context?.owner;
  const canAct = (id: number) =>
    owns(id) &&
    snapshot.visible &&
    context?.foreground &&
    context.authenticated &&
    context.sessionReady &&
    context.mapAvailable &&
    context.supported;
  const complete = () => {
    completing = true;
    // Persist the user's decision before publishing the closed presentation.
    void store.consume();
    end();
    completing = false;
    ports.onComplete?.();
  };
  const finishIfEnabled = () => {
    if (
      snapshot.presentation !== null &&
      canAct(snapshot.presentation) &&
      completionRequested &&
      snapshot.registration === 'enabled' &&
      ['authorized', 'provisional'].includes(snapshot.permission)
    ) {
      complete();
      return true;
    }
    return false;
  };
  const readPermission = () => {
    const id = snapshot.presentation;
    if (id === null || !canAct(id) || snapshot.step !== 'notification') return;
    const revision = ++readGeneration;
    publish({ permission: 'checking' });
    void Promise.resolve()
      .then(() => {
        if (!canAct(id) || revision !== readGeneration) return null;
        return ports.permissions.readPushPermission();
      })
      .then(
        (permission) => {
          if (permission !== null && canAct(id) && revision === readGeneration) {
            publish({ permission });
            if (finishIfEnabled()) return;
            if (
              settingsAttempt &&
              ['authorized', 'provisional'].includes(permission) &&
              snapshot.registration !== 'registering' &&
              snapshot.registration !== 'unavailable' &&
              snapshot.registration !== 'signed-out'
            ) {
              settingsAttempt = false;
              enabledAttempt = true;
              publish({ busy: true, actionError: false });
              try {
                ports.enable();
              } catch {
                enabledAttempt = false;
                publish({ busy: false, actionError: true });
              }
            }
          }
        },
        () => {
          if (canAct(id) && revision === readGeneration) publish({ permission: 'error' });
        },
      );
  };
  const reconcile = () => {
    if (!active || !context || completing) return;
    if (
      snapshot.presentation !== null &&
      (owner !== context.owner || context.signedOut || !context.supported)
    )
      end();
    const ready =
      !context.signedOut &&
      context.authenticated &&
      context.sessionReady &&
      context.foreground &&
      context.supported &&
      context.mapAvailable;
    if (snapshot.presentation === null) {
      const stored = store.getSnapshot();
      if (!ready || !stored.readable || stored.marker === 'consumed') return;
      if (stored.marker === 'unseen') {
        store.acceptLogin();
        return;
      }
      owner = context.owner;
      elapsed = 0;
      publish({
        ...empty,
        step: ports.share ? 'share' : 'notification',
        presentation: ++generation,
        registration: context.registration,
      });
    }
    const returning = ready && !snapshot.visible;
    if (!ready) {
      pauseTimer();
      ++readGeneration;
    }
    publish({ visible: ready, registration: context.registration });
    if (ready && shareReturned) {
      shareReturned = false;
      advanceToNotification();
      return;
    }
    if (returning) readPermission();
    if (finishIfEnabled()) return;
    if (snapshot.step !== 'notification') {
      pauseTimer();
      return;
    }
    if (context.reducedMotion) {
      pauseTimer();
      elapsed = 2000;
      publish({ example: 'completed' });
    } else if (ready && snapshot.example === 'processing' && timer === null) {
      const id = snapshot.presentation;
      startedAt = now();
      timer = setTimeout(
        () => {
          timer = null;
          if (id === null || !canAct(id)) return;
          pauseTimer();
          elapsed = 2000;
          publish({ example: 'completed' });
        },
        Math.max(0, 2000 - elapsed),
      );
    }
  };
  const advanceToNotification = () => {
    if (ports.shareOnly) {
      complete();
      return;
    }
    publish({ step: 'notification', sharePhase: 'idle', shareError: false });
    readPermission();
    reconcile();
  };
  return {
    getSnapshot: () => snapshot,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    start: () => {
      if (active) return;
      active = true;
      unsubscribe = store.subscribe(reconcile);
      void store.initialize();
      reconcile();
    },
    stop: () => {
      active = false;
      unsubscribe?.();
      unsubscribe = null;
      end();
    },
    update: (next: EducationContext) => {
      const previous = context;
      context = next;
      // The existing registration controller owns the async mutation and its owner fence.
      if (
        enabledAttempt &&
        next.registration !== 'registering' &&
        previous?.registration !== next.registration
      ) {
        enabledAttempt = false;
        publish({ busy: false });
        if (snapshot.presentation !== null) readPermission();
      }
      reconcile();
    },
    requestShare: (id: number) => {
      if (!canAct(id) || snapshot.step !== 'share' || snapshot.sharePhase !== 'idle') return;
      // Keep the modal and player mounted; wait until the compact preview has laid out.
      publish({ sharePhase: 'preparing', shareError: false });
    },
    sharePreviewReady: (id: number) => {
      if (!owns(id) || snapshot.step !== 'share' || snapshot.sharePhase !== 'preparing') return;
      if (!canAct(id)) {
        publish({ sharePhase: 'idle' });
        return;
      }
      publish({ sharePhase: 'presenting' });
      void Promise.resolve()
        .then(() => {
          if (!canAct(id)) return false;
          return ports.share?.(id).then(() => true);
        })
        .then(
          (opened) => {
            if (!owns(id)) return;
            // Closing/cancelling the sheet does not prove a favorite was configured.
            if (opened && ports.waitForForegroundAfterShare && !canAct(id)) shareReturned = true;
            else if (opened) advanceToNotification();
            else publish({ sharePhase: 'idle' });
          },
          () => {
            if (owns(id)) publish({ sharePhase: 'idle', shareError: true });
          },
        );
    },
    dismiss: (id: number) => {
      if (!canAct(id)) return;
      if (snapshot.step === 'share') {
        if (ports.shareOnly) {
          complete();
          return;
        }
        if (snapshot.sharePhase === 'idle') advanceToNotification();
        else if (snapshot.sharePhase === 'presenting') ports.cancelShare?.(id);
        else publish({ sharePhase: 'idle' });
        return;
      }
      complete();
    },
    retryPermission: (id: number) => {
      if (!canAct(id) || snapshot.step !== 'notification' || snapshot.permission !== 'error')
        return;
      readPermission();
    },
    enable: (id: number) => {
      if (
        !canAct(id) ||
        snapshot.step !== 'notification' ||
        snapshot.busy ||
        snapshot.registration === 'registering' ||
        snapshot.registration === 'unavailable' ||
        snapshot.registration === 'signed-out' ||
        !['authorized', 'provisional', 'not-determined'].includes(snapshot.permission)
      )
        return;
      completionRequested = true;
      if (finishIfEnabled()) return;
      enabledAttempt = true;
      publish({ busy: true, actionError: false });
      try {
        ports.enable();
      } catch {
        enabledAttempt = false;
        publish({ busy: false, actionError: true });
      }
    },
    openSettings: (id: number) => {
      if (
        !canAct(id) ||
        snapshot.step !== 'notification' ||
        snapshot.busy ||
        snapshot.registration === 'registering' ||
        snapshot.permission === 'checking' ||
        snapshot.permission !== 'denied'
      )
        return;
      completionRequested = true;
      settingsAttempt = true;
      publish({ busy: true, actionError: false });
      void Promise.resolve()
        .then(() => {
          if (!canAct(id)) return;
          return ports.permissions.openSettings();
        })
        .then(
          () => {
            if (owns(id)) publish({ busy: false });
          },
          () => {
            if (owns(id)) publish({ busy: false, actionError: true });
          },
        );
    },
  };
}
export type NotificationEducationController = ReturnType<
  typeof createNotificationEducationController
>;
