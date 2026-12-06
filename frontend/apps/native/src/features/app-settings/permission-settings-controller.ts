export type PushPermission =
  'authorized' | 'provisional' | 'denied' | 'not-determined' | 'unavailable';
export type LocationPermission =
  | 'granted'
  | 'requestable'
  | 'denied-settings-required'
  | 'restricted-settings-required'
  | 'services-disabled'
  | 'service-unavailable'
  | 'indeterminate';
export interface PermissionSettingsPort {
  readPushPermission(): Promise<PushPermission>;
  readLocationPermission(): Promise<LocationPermission>;
  openSettings(): Promise<void>;
  /** Present only on iOS; requests permission without acquiring location. */
  requestLocationPermission?(isCurrent: () => boolean): Promise<void>;
  tryOpenPushSettings?(isCurrent: () => boolean): Promise<boolean>;
}
export interface PermissionSettingsSnapshot {
  readonly push: PushPermission | 'checking' | 'error';
  readonly location: LocationPermission | 'checking' | 'error';
  readonly settingsBusy: boolean;
  readonly settingsError: boolean;
  readonly locationActionError: boolean;
}
export function readPushPermissionStatus(value: {
  granted: boolean;
  canAskAgain?: boolean;
  ios?: { status: number };
}): PushPermission {
  if (value.ios) {
    if (value.ios.status === 2) return 'authorized';
    if (value.ios.status === 3 || value.ios.status === 4) return 'provisional';
    if (value.ios.status === 1) return 'denied';
    if (value.ios.status === 0) return 'not-determined';
    throw new Error('Unknown OS authorization status');
  }
  return value.granted ? 'authorized' : value.canAskAgain === false ? 'denied' : 'not-determined';
}
/** Entry/return inspections are read-only; only the location CTA may request permission. */
export function createPermissionSettingsController(port: PermissionSettingsPort) {
  let current: PermissionSettingsSnapshot = Object.freeze({
    push: 'checking',
    location: 'checking',
    settingsBusy: false,
    settingsError: false,
    locationActionError: false,
  });
  const listeners = new Set<() => void>();
  let active = true,
    disposed = false,
    pushGeneration = 0,
    locationGeneration = 0,
    opening = 0,
    lifecycle = 0;
  let locationFlight: object | null = null;
  const publish = (patch: Partial<PermissionSettingsSnapshot>) => {
    if (disposed) return;
    current = Object.freeze({ ...current, ...patch });
    listeners.forEach((listener) => listener());
  };
  const refresh = () => {
    const pushId = ++pushGeneration;
    const locationId = ++locationGeneration;
    if (!active || disposed) return;
    publish({ push: 'checking', location: 'checking' });
    void Promise.resolve()
      .then(() => {
        if (disposed || !active || pushId !== pushGeneration) throw new Error('Stale permission read');
        return port.readPushPermission();
      })
      .then(
        (push) => {
          if (!disposed && active && pushId === pushGeneration) publish({ push });
        },
        () => {
          if (!disposed && active && pushId === pushGeneration) publish({ push: 'error' });
        },
      );
    void Promise.resolve()
      .then(() => {
        if (disposed || !active || locationId !== locationGeneration) throw new Error('Stale permission read');
        return port.readLocationPermission();
      })
      .then(
        (location) => {
          if (!disposed && active && locationId === locationGeneration) {
            publish({ location });
          }
        },
        () => {
          if (!disposed && active && locationId === locationGeneration) {
            publish({ location: 'error' });
          }
        },
      );
  };
  const openSettings = (target: 'app' | 'push'): Promise<void> => {
    if (!active || disposed || current.settingsBusy) return Promise.resolve();
    const id = ++opening;
    const isCurrent = () => !disposed && active && id === opening;
    publish({ settingsBusy: true, settingsError: false });
    return Promise.resolve()
      .then(async () => {
        if (!isCurrent()) return;
        if (target === 'push' && port.tryOpenPushSettings) {
          const opened = await port.tryOpenPushSettings(isCurrent);
          if (opened || !isCurrent()) return;
        }
        return port.openSettings();
      })
      .then(
        () => {
          if (isCurrent()) publish({ settingsBusy: false });
        },
        () => {
          if (isCurrent()) publish({ settingsBusy: false, settingsError: true });
        },
      );
  };
  const openLocationSettings = async (): Promise<void> => {
    if (!active || disposed || current.settingsBusy || locationFlight !== null) return;
    // Android keeps its existing app-Settings route, including unknown permission states.
    if (!port.requestLocationPermission) return openSettings('app');
    const epoch = lifecycle;
    const flight = {};
    locationFlight = flight;
    const isCurrent = () => !disposed && active && locationFlight === flight;
    let operation: 'read' | 'request' | 'settings' = 'read';
    let requested = false;
    const read = async () => {
      const revision = ++locationGeneration;
      try {
        const permission = await port.readLocationPermission();
        if (isCurrent() && revision === locationGeneration) publish({ location: permission });
        return { permission, fresh: revision === locationGeneration };
      } catch (error) {
        if (isCurrent() && revision === locationGeneration && (requested || epoch === lifecycle))
          publish({ location: 'error', locationActionError: true });
        throw error;
      }
    };
    publish({ settingsBusy: true, settingsError: false, locationActionError: false });
    try {
      const { permission, fresh } = await read();
      if (!isCurrent() || !fresh || epoch !== lifecycle) return;
      if (permission === 'requestable') {
        operation = 'request';
        requested = true;
        await port.requestLocationPermission(() => isCurrent() && epoch === lifecycle);
        operation = 'read';
        // The OS dialog can temporarily make the app inactive. Its completion is not a
        // grant; only a fresh inspection can publish the result. Never chain Settings.
        if (isCurrent()) await read();
      } else if (['granted', 'denied-settings-required', 'restricted-settings-required',
        'services-disabled'].includes(permission)) {
        operation = 'settings';
        await port.openSettings();
      }
    } catch {
      if (operation !== 'read' && isCurrent() && epoch === lifecycle)
        publish({ locationActionError: true });
    } finally {
      if (locationFlight === flight) {
        locationFlight = null;
        if (!disposed) publish({ settingsBusy: false });
      }
    }
  };
  return {
    getSnapshot: () => current,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    refresh,
    setForeground: (foreground: boolean) => {
      if (active !== foreground) ++lifecycle;
      active = foreground;
      ++pushGeneration;
      ++locationGeneration;
      ++opening;
      publish({ settingsBusy: locationFlight !== null });
      if (foreground) refresh();
    },
    openSettings: () => {
      void openSettings('app');
    },
    openLocationSettings: () => {
      void openLocationSettings();
    },
    openPushSettings: () => {
      void openSettings('push');
    },
    dispose: () => {
      disposed = true;
      locationFlight = null;
      ++pushGeneration;
      ++locationGeneration;
      ++opening;
      listeners.clear();
    },
  };
}
