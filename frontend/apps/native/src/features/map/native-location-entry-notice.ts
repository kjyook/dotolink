export type NativeLocationNoticePermission =
  | 'granted'
  | 'requestable'
  | 'denied-settings-required'
  | 'restricted-settings-required'
  | 'services-disabled'
  | 'service-unavailable'
  | 'indeterminate';
export type NativeLocationNoticeKind = 'app-off' | 'denied' | 'restricted' | 'services-disabled';
export interface NativeLocationNoticeContext {
  readonly entryEpoch: number;
  readonly principalEpoch?: number;
  readonly active: boolean;
  readonly foreground: boolean;
  readonly covered: boolean;
  readonly usage: 'on' | 'off' | 'unknown';
}
export interface NativeLocationNoticeBudget {
  readonly claim: (entryEpoch: number) => boolean;
}
/** App-root lifetime, separate from permission continuation and camera intent. */
export function createNativeLocationNoticeBudget(): NativeLocationNoticeBudget {
  let presentedEpoch = 0;
  return Object.freeze({
    claim: (entryEpoch: number) => {
      if (!Number.isSafeInteger(entryEpoch) || entryEpoch <= presentedEpoch) return false;
      presentedEpoch = entryEpoch;
      return true;
    },
  });
}
export interface NativeLocationEntryNoticeSnapshot {
  readonly kind: NativeLocationNoticeKind | null;
  readonly permission: NativeLocationNoticePermission | 'checking';
  readonly observed: boolean;
  readonly settingsBusy: boolean;
  readonly settingsError: boolean;
}
export interface NativeLocationEntryNoticePort {
  readonly readPermission: () => Promise<NativeLocationNoticePermission>;
  readonly openAppSettings: () => void;
  readonly openDeviceSettings: () => Promise<void>;
  readonly isCurrent?: () => boolean;
  readonly currentPermissionActionEpoch?: () => number;
}
const permissions: readonly string[] = [
  'granted',
  'requestable',
  'denied-settings-required',
  'restricted-settings-required',
  'services-disabled',
  'service-unavailable',
  'indeterminate',
];
function blockedKind(permission: NativeLocationNoticePermission): NativeLocationNoticeKind | null {
  if (permission === 'denied-settings-required') return 'denied';
  if (permission === 'restricted-settings-required') return 'restricted';
  return permission === 'services-disabled' ? 'services-disabled' : null;
}
/** Coordinate-free guidance only: this port cannot request permission, a fix or a camera move. */
export function createNativeLocationEntryNotice(
  port: NativeLocationEntryNoticePort,
  budget: NativeLocationNoticeBudget,
) {
  let context: NativeLocationNoticeContext | null = null;
  let generation = 0;
  let inspecting = false;
  let disposed = false;
  let cancelRead = () => undefined;
  let snapshot: NativeLocationEntryNoticeSnapshot = Object.freeze({
    kind: null,
    permission: 'indeterminate',
    observed: false,
    settingsBusy: false,
    settingsError: false,
  });
  const listeners = new Set<() => void>();
  const active = () =>
    !disposed &&
    context !== null &&
    context.active &&
    context.foreground &&
    !context.covered &&
    context.entryEpoch > 0 &&
    port.isCurrent?.() !== false;
  const publish = (patch: Partial<NativeLocationEntryNoticeSnapshot>) => {
    if (disposed) return;
    snapshot = Object.freeze({ ...snapshot, ...patch });
    listeners.forEach((listener) => listener());
  };
  const invalidate = () => {
    inspecting = false;
    ++generation;
    cancelRead();
  };
  const inspect = () => {
    invalidate();
    publish({
      kind: null,
      permission: 'indeterminate',
      observed: false,
      settingsBusy: false,
      settingsError: false,
    });
    if (!active() || context?.usage === 'unknown') return;
    inspecting = true;
    const id = generation;
    const permissionActionEpoch = port.currentPermissionActionEpoch?.();
    const present = (permission: NativeLocationNoticePermission) => {
      if (
        id !== generation ||
        !active() ||
        permissionActionEpoch !== port.currentPermissionActionEpoch?.()
      )
        return;
      const kind = context?.usage === 'off' ? 'app-off' : blockedKind(permission);
      publish({ permission, observed: true });
      if (kind !== null && snapshot.kind === null && budget.claim(context!.entryEpoch))
        publish({ kind });
    };
    // A confirmed app OFF is sufficient even when the OS observer is unavailable.
    if (context?.usage === 'off') present('indeterminate');
    publish({ permission: 'checking', observed: false });
    let settled = false;
    const finish = (permission: NativeLocationNoticePermission) => {
      if (settled) return;
      settled = true;
      inspecting = false;
      clearTimeout(deadline);
      present(permission);
    };
    const deadline = setTimeout(() => finish('indeterminate'), 5_000);
    cancelRead = () => {
      settled = true;
      clearTimeout(deadline);
    };
    void Promise.resolve()
      .then(() => {
        if (id !== generation || !active()) return 'indeterminate' as const;
        return port.readPermission();
      })
      .then(
        (value) => finish(permissions.includes(value) ? value : 'indeterminate'),
        () => finish('indeterminate'),
      );
  };
  const dismiss = () => {
    invalidate();
    publish({ kind: null, settingsBusy: false, settingsError: false });
  };
  const openDeviceSettings = () => {
    if (!active() || snapshot.settingsBusy) return;
    const id = ++generation;
    inspecting = false;
    cancelRead();
    publish({ settingsBusy: true, settingsError: false });
    void Promise.resolve()
      .then(() => {
        if (id !== generation || !active()) throw Error('Stale Settings action');
        return port.openDeviceSettings();
      })
      .then(
        () => {
          if (id === generation && active()) dismiss();
        },
        () => {
          if (id === generation && active()) publish({ settingsBusy: false, settingsError: true });
        },
      );
  };
  return {
    getSnapshot: () => snapshot,
    /** UI occupancy only; a cancelled checking label is not a pending operation. */
    isInspecting: () => inspecting,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    setContext: (next: NativeLocationNoticeContext) => {
      if (disposed) return;
      if (
        context !== null &&
        (
          [
            'entryEpoch',
            'principalEpoch',
            'active',
            'foreground',
            'covered',
            'usage',
          ] as (keyof NativeLocationNoticeContext)[]
        ).every((key) => context![key] === next[key])
      )
        return;
      context = Object.freeze({ ...next });
      inspect();
    },
    refresh: inspect,
    supersedePendingRead: () => {
      invalidate();
      publish({
        kind: null,
        permission: 'indeterminate',
        observed: false,
        settingsBusy: false,
        settingsError: false,
      });
    },
    suspend: () => {
      if (context !== null) context = Object.freeze({ ...context, active: false });
      dismiss();
    },
    dismiss,
    openManualSettings: () => {
      if (!active()) return;
      budget.claim(context!.entryEpoch);
      openDeviceSettings();
    },
    primaryAction: () => {
      if (!active() || snapshot.kind === null || snapshot.settingsBusy) return;
      if (snapshot.kind === 'app-off') {
        try {
          port.openAppSettings();
          dismiss();
        } catch {
          publish({ settingsError: true });
        }
        return;
      }
      openDeviceSettings();
    },
    dispose: () => {
      invalidate();
      disposed = true;
      listeners.clear();
    },
  };
}
