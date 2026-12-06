import { describe, expect, it, vi } from 'vitest';

import {
  NativeUserLocationSession,
  type NativeUserLocationPermissionInspection,
  type NativeUserLocationPermissionResult,
  type NativeUserLocationRuntimePort,
} from './native-user-location-session';

async function settle(): Promise<void> {
  for (let index = 0; index < 12; index += 1) await Promise.resolve();
}

function createPort(options?: {
  readonly read?: () => Promise<boolean>;
  readonly remember?: () => Promise<boolean>;
  readonly action?: () => Promise<NativeUserLocationPermissionResult>;
  readonly actionPermissionUsesOsRequest?: boolean;
  readonly inspect?: () => Promise<NativeUserLocationPermissionInspection>;
  readonly inspectAfterSettings?: () => Promise<NativeUserLocationPermissionResult>;
  readonly request?: () => Promise<NativeUserLocationPermissionResult>;
  readonly hasFix?: () => Promise<boolean>;
}) {
  let activeFixListener: (() => void) | null = null;
  const stopped = vi.fn();
  const defaultInspection = async (): Promise<NativeUserLocationPermissionResult> => 'requestable';
  const inspection = options?.inspect ?? defaultInspection;
  const port: NativeUserLocationRuntimePort = {
    readRationaleAcknowledgment: vi.fn(options?.read ?? (async () => false)),
    rememberRationaleAcknowledgment: vi.fn(options?.remember ?? (async () => true)),
    ...(options?.action ? { inspectPermissionForAction: vi.fn(options.action) } : {}),
    actionPermissionUsesOsRequest: options?.actionPermissionUsesOsRequest ?? false,
    inspectPermission: vi.fn(inspection),
    inspectPermissionAfterSettings: vi.fn(options?.inspectAfterSettings ?? defaultInspection),
    requestPermission: vi.fn(
      options?.request ?? (async (): Promise<NativeUserLocationPermissionResult> => 'granted'),
    ),
    openSettings: vi.fn(async () => undefined),
    hasCurrentFix: vi.fn(options?.hasFix ?? (async () => false)),
    observeFix: vi.fn((listener) => {
      activeFixListener = listener;
      return stopped;
    }),
  };

  return {
    port,
    stopped,
    emitFix: () => activeFixListener?.(),
    currentFixListener: () => activeFixListener,
  };
}

describe('Native current-location session', () => {
  it('resumes only the previous display after an explicit secondary cover, without replaying focus', async () => {
    const fake = createPort({ inspect: async () => 'granted', hasFix: async () => true });
    const session = new NativeUserLocationSession(fake.port);
    const context = { entryEpoch: 4, principalEpoch: 9, mounted: true, foreground: true };
    session.setUsageEnabled(true);
    session.setContext(context);
    await settle();
    session.acceptAlreadyGrantedEntry(4, 9);
    await settle();
    const focus = session.getSnapshot().focusRequestId;
    expect(session.getSnapshot().shouldRenderSquirrel).toBe(true);
    for (let round = 1; round <= 3; round++) {
      const cover = { ...context, mounted: false, secondaryPageCovered: true };
      session.setContext(cover);
      session.setContext(cover); // A cancelled edge swipe still belongs to the secondary page.
      expect(session.getSnapshot().shouldMountUserLocation).toBe(false);
      expect(fake.stopped).toHaveBeenCalledTimes(round);
      session.setContext(context);
      await settle();
      expect(session.getSnapshot().shouldRenderSquirrel).toBe(true);
      expect(session.getSnapshot().focusRequestId).toBe(focus);
      expect(fake.port.observeFix).toHaveBeenCalledTimes(round + 1);
    }
    expect(fake.port.inspectPermission).toHaveBeenCalledTimes(4);
    expect(fake.port.requestPermission).not.toHaveBeenCalled();
    expect(fake.port.openSettings).not.toHaveBeenCalled();
    session.dispose();
  });

  it.each(['indeterminate', 'requestable', 'denied-settings-required', 'restricted-settings-required', 'service-unavailable'] as const)(
    'does not restore a secondary-return display for fresh %s permission', async permission => {
      const fake = createPort({ inspect: async () => 'granted', hasFix: async () => true });
      const session = new NativeUserLocationSession(fake.port);
      const context = { entryEpoch: 1, principalEpoch: 1, mounted: true, foreground: true };
      session.setUsageEnabled(true); session.setContext(context); await settle();
      session.acceptAlreadyGrantedEntry(1, 1); await settle();
      session.setContext({ ...context, mounted: false, secondaryPageCovered: true });
      vi.mocked(fake.port.inspectPermission).mockResolvedValue(permission);
      session.setContext(context); await settle();
      expect(fake.port.observeFix).toHaveBeenCalledOnce();
      expect(session.getSnapshot().shouldMountUserLocation).toBe(false);
      expect(session.getSnapshot().focusRequestId).toBe(0);
      expect(fake.port.requestPermission).not.toHaveBeenCalled();
      session.dispose();
    },
  );

  it.each(['background', 'principal', 'entry', 'unmount', 'off'] as const)(
    'discards an in-flight display restoration after %s', async barrier => {
      const fake = createPort({ inspect: async () => 'granted', hasFix: async () => true });
      const session = new NativeUserLocationSession(fake.port);
      const context = { entryEpoch: 1, principalEpoch: 1, mounted: true, foreground: true };
      session.setUsageEnabled(true); session.setContext(context); await settle();
      session.acceptAlreadyGrantedEntry(1, 1); await settle();
      session.setContext({ ...context, mounted: false, secondaryPageCovered: true });
      let finish!: (value: 'granted') => void;
      vi.mocked(fake.port.inspectPermission).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
      session.setContext(context);
      if (barrier === 'background') session.setContext({ ...context, foreground: false });
      if (barrier === 'principal') session.setContext({ ...context, principalEpoch: 2 });
      if (barrier === 'entry') session.setContext({ ...context, entryEpoch: 2 });
      if (barrier === 'unmount') session.setContext({ ...context, mounted: false });
      if (barrier === 'off') { session.setUsageEnabled(false); session.setUsageEnabled(true); }
      finish('granted'); await settle();
      session.setContext(context); await settle();
      expect(fake.port.observeFix).toHaveBeenCalledOnce();
      expect(session.getSnapshot().shouldMountUserLocation).toBe(false);
      expect(session.getSnapshot().focusRequestId).toBe(0);
      session.dispose();
    },
  );

  it('does not start a display that was inactive before the secondary page', async () => {
    const fake = createPort({ inspect: async () => 'granted' });
    const session = new NativeUserLocationSession(fake.port);
    const context = { entryEpoch: 1, mounted: true, foreground: true };
    session.setUsageEnabled(true); session.setContext(context); await settle();
    session.setContext({ ...context, mounted: false, secondaryPageCovered: true });
    session.setContext(context); await settle();
    expect(fake.port.observeFix).not.toHaveBeenCalled();
    expect(fake.port.hasCurrentFix).not.toHaveBeenCalled();
    session.dispose();
  });

  it('requires a new permission read after another cover interrupts a pending restoration', async () => {
    const fake = createPort({ inspect: async () => 'granted', hasFix: async () => true });
    const session = new NativeUserLocationSession(fake.port);
    const context = { entryEpoch: 1, mounted: true, foreground: true };
    const cover = { ...context, mounted: false, secondaryPageCovered: true };
    session.setUsageEnabled(true); session.setContext(context); await settle();
    session.acceptAlreadyGrantedEntry(1, undefined); await settle();
    session.setContext(cover);
    let finish!: (value: 'granted') => void;
    vi.mocked(fake.port.inspectPermission).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    session.setContext(context); session.setContext(cover);
    finish('granted'); await settle();
    expect(fake.port.observeFix).toHaveBeenCalledOnce();
    session.setContext(context); await settle();
    expect(fake.port.observeFix).toHaveBeenCalledTimes(2);
    expect(fake.port.inspectPermission).toHaveBeenCalledTimes(3);
    expect(session.getSnapshot().focusRequestId).toBe(0);
    session.dispose();
  });

  it.each(['denied-settings-required', 'restricted-settings-required', 'service-unavailable', 'indeterminate', 'requestable'] as const)(
    'revokes accepted entry authority on read-only %s without auto recovery', async (permission) => {
      const fake = createPort({ read: async () => true, inspect: async () => 'granted',
        action: async () => 'granted' });
      const session = new NativeUserLocationSession(fake.port);
      session.setUsageEnabled(true);
      const context = { entryEpoch: 1, principalEpoch: 1, foreground: true, mounted: true };
      session.setContext(context);
      await settle();
      expect(session.acceptAlreadyGrantedEntry(1, 1)).toBe(true);
      const lateFix = fake.currentFixListener();
      session.rejectObservedPermission(permission);
      expect(fake.stopped).toHaveBeenCalledOnce();
      lateFix?.();
      await settle();
      expect(session.getSnapshot().shouldMountUserLocation).toBe(false);
      expect(session.getSnapshot().shouldRenderSquirrel).toBe(false);
      session.setContext({ ...context, foreground: false });
      session.setContext(context);
      await settle();
      expect(fake.port.observeFix).toHaveBeenCalledOnce();
      expect(fake.port.requestPermission).not.toHaveBeenCalled();
      session.activateLocationControl();
      await settle();
      expect(fake.port.observeFix).toHaveBeenCalledTimes(2);
      expect(session.getSnapshot().permission).toBe('granted');
      session.dispose();
    },
  );

  it.each(['principal', 'remount', 'background', 'dismiss', 'replacement', 'dispose'])(
    'discards a late Settings-open rejection after %s',
    async (change) => {
      let rejectSettings!: (error: Error) => void;
      const fake = createPort({ request: async () => 'denied-settings-required' });
      const session = new NativeUserLocationSession(fake.port);
      const context = { principalEpoch: 1, entryEpoch: 1, foreground: true, mounted: true };
      session.setContext(context);
      await settle();
      session.activateLocationControl();
      await settle();
      session.activatePrimaryAction();
      await settle();
      vi.mocked(fake.port.openSettings).mockImplementation(
        () =>
          new Promise((_, reject) => {
            rejectSettings = reject;
          }),
      );
      session.activatePrimaryAction();
      if (change === 'principal') session.setContext({ ...context, principalEpoch: 2 });
      else if (change === 'remount') {
        session.setContext({ ...context, mounted: false });
        session.setContext(context);
      } else if (change === 'background') {
        session.setContext({ ...context, foreground: false });
        session.setContext(context);
      } else if (change === 'dispose') session.dispose();
      else {
        session.dismissSolicitation();
        if (change === 'replacement') session.activateLocationControl();
      }
      await settle();
      const before = session.getSnapshot();
      rejectSettings(Error('private Settings failure'));
      await settle();
      expect(session.getSnapshot()).toEqual(before);
      expect(session.getSnapshot().focusRequestId).toBe(0);
      expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
      session.dispose();
    },
  );
  it.each(['denied-settings-required', 'restricted-settings-required'] as const)(
    'retains %s through Settings/action service failures until a verified grant',
    async (blocked) => {
      for (const failure of ['settings', 'action']) {
        let inspected: NativeUserLocationPermissionResult = 'service-unavailable';
        const fake = createPort({ action: async () => inspected, request: async () => blocked });
        const session = new NativeUserLocationSession(fake.port);
        session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
        await settle();
        session.activateLocationControl();
        await settle();
        session.activatePrimaryAction();
        await settle();
        if (failure === 'settings') {
          vi.mocked(fake.port.openSettings).mockRejectedValueOnce(
            Error('private Settings failure'),
          );
          session.activatePrimaryAction();
        } else session.activateLocationControl();
        await settle();
        expect(session.getSnapshot()).toMatchObject({
          phase: 'service-unavailable',
          permission: blocked,
          shouldMountUserLocation: false,
        });
        inspected = 'requestable';
        session.activateLocationControl();
        await settle();
        expect(session.getSnapshot()).toMatchObject({ phase: blocked, permission: blocked });
        expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
        inspected = 'granted';
        session.dismissSolicitation();
        session.activateLocationControl();
        await settle();
        expect(session.getSnapshot()).toMatchObject({ permission: 'granted', focusRequestId: 1 });
        expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
        session.dispose();
      }
    },
  );
  it('does not preserve an old grant after an unsuccessful authority check', async () => {
    let permission: NativeUserLocationPermissionResult = 'granted';
    const fake = createPort({ read: async () => true, action: async () => permission });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    permission = 'service-unavailable';
    session.activateLocationControl();
    await settle();
    expect(session.getSnapshot()).toMatchObject({
      phase: 'service-unavailable',
      permission: 'service-unavailable',
      shouldMountUserLocation: false,
      focusRequestId: 1,
    });
    expect(fake.port.requestPermission).not.toHaveBeenCalled();
    session.dispose();
  });
  it('reuses acknowledgment after cold restart while still consulting OS authority on every button', async () => {
    let acknowledged = false;
    let permission: NativeUserLocationPermissionResult = 'granted';
    const fake = createPort({
      inspect: async () => 'indeterminate',
      read: async () => acknowledged,
      remember: async () => {
        acknowledged = true;
        return true;
      },
      action: async () => permission,
    });
    const first = new NativeUserLocationSession(fake.port);
    first.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    first.activateLocationControl();
    await settle();
    expect(fake.port.requestPermission).not.toHaveBeenCalled();
    first.activatePrimaryAction();
    first.activatePrimaryAction();
    await settle();
    expect(first.getSnapshot().focusRequestId).toBe(1);
    expect(fake.port.rememberRationaleAcknowledgment).toHaveBeenCalledTimes(1);
    first.dispose();
    const second = new NativeUserLocationSession(fake.port);
    second.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    expect(second.getSnapshot().focusRequestId).toBe(0);
    second.activateLocationControl();
    second.activateLocationControl();
    await settle();
    expect(second.getSnapshot().phase).toBe('granted-waiting-fix');
    expect(second.getSnapshot().focusRequestId).toBe(1);
    second.activateLocationControl();
    await settle();
    expect(second.getSnapshot().focusRequestId).toBe(2);
    permission = 'denied-settings-required';
    second.activateLocationControl();
    await settle();
    expect(second.getSnapshot().phase).toBe('denied-settings-required');
    expect(second.getSnapshot().shouldMountUserLocation).toBe(false);
    expect(second.getSnapshot().focusRequestId).toBe(2);
    expect(fake.port.inspectPermissionForAction).toHaveBeenCalledTimes(3);
    expect(fake.port.openSettings).not.toHaveBeenCalled();
  });
  it.each(['read', 'write'])(
    'keeps the rationale retryable when acknowledgment %s fails',
    async (mode) => {
      const fake = createPort({
        read: async () => {
          throw Error('private');
        },
        remember: async () => mode !== 'write',
      });
      const session = new NativeUserLocationSession(fake.port);
      session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
      await settle();
      session.activateLocationControl();
      await settle();
      expect(session.getSnapshot().phase).toBe('entry-solicitation-visible');
      session.activatePrimaryAction();
      await settle();
      if (mode === 'write') {
        expect(session.getSnapshot().phase).toBe('rationale-save-failed');
        expect(fake.port.requestPermission).not.toHaveBeenCalled();
        expect(session.getSnapshot().focusRequestId).toBe(0);
      } else expect(session.getSnapshot().focusRequestId).toBe(1);
    },
  );
  it.each(['principal', 'unmount', 'background', 'dismiss'])(
    'does not request after acknowledgment completes across %s',
    async (change) => {
      let remember!: (value: boolean) => void;
      const fake = createPort({
        remember: () =>
          new Promise((resolve) => {
            remember = resolve;
          }),
      });
      const session = new NativeUserLocationSession(fake.port);
      const context = { principalEpoch: 1, entryEpoch: 1, foreground: true, mounted: true };
      session.setContext(context);
      await settle();
      session.activateLocationControl();
      await settle();
      session.activatePrimaryAction();
      session.activatePrimaryAction();
      expect(session.getSnapshot().phase).toBe('acknowledgment-saving');
      if (change === 'dismiss') session.dismissSolicitation();
      else
        session.setContext({
          ...context,
          principalEpoch: change === 'principal' ? 2 : 1,
          mounted: change !== 'unmount',
          foreground: change !== 'background',
        });
      remember(true);
      await settle();
      expect(fake.port.requestPermission).not.toHaveBeenCalled();
      expect(fake.port.observeFix).not.toHaveBeenCalled();
      expect(session.getSnapshot().focusRequestId).toBe(0);
    },
  );
  it('continues an acknowledged iOS OS-sheet action on foreground exactly once', async () => {
    let permission!: (value: NativeUserLocationPermissionResult) => void;
    const fake = createPort({
      read: async () => true,
      actionPermissionUsesOsRequest: true,
      action: () =>
        new Promise((resolve) => {
          permission = resolve;
        }),
    });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.setContext({ entryEpoch: 1, foreground: false, mounted: true });
    permission('granted');
    await settle();
    expect(session.getSnapshot().focusRequestId).toBe(0);
    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    expect(session.getSnapshot().focusRequestId).toBe(1);
    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    expect(session.getSnapshot().focusRequestId).toBe(1);
  });
  it.each(['granted', 'requestable'] as const)(
    'discards an Android read-only %s result completed during background or after resume',
    async (result) => {
      for (const resolveAfterResume of [false, true]) {
        let permission!: (value: NativeUserLocationPermissionResult) => void;
        const fake = createPort({
          read: async () => true,
          action: () =>
            new Promise((resolve) => {
              permission = resolve;
            }),
        });
        const session = new NativeUserLocationSession(fake.port);
        const context = { entryEpoch: 1, foreground: true, mounted: true };
        session.setContext(context);
        await settle();
        session.activateLocationControl();
        await settle();
        session.setContext({ ...context, foreground: false });
        if (resolveAfterResume) {
          session.setContext(context);
          await settle();
        }
        permission(result);
        await settle();
        session.setContext(context);
        await settle();
        expect(session.getSnapshot().focusRequestId).toBe(0);
        expect(session.getSnapshot().phase).not.toBe('requesting');
        expect(fake.port.requestPermission).not.toHaveBeenCalled();
        session.dispose();
      }
    },
  );
  it('never solicits, requests or recenters on entry, resume or route remount', async () => {
    const fake = createPort();
    const session = new NativeUserLocationSession(fake.port);
    for (const context of [
      { entryEpoch: 1, mounted: true, foreground: true },
      { entryEpoch: 1, mounted: true, foreground: false },
      { entryEpoch: 1, mounted: true, foreground: true },
      { entryEpoch: 1, mounted: false, foreground: true },
      { entryEpoch: 1, mounted: true, foreground: true },
      { entryEpoch: 2, mounted: true, foreground: true },
    ]) {
      session.setContext(context);
      await settle();
      expect(session.getSnapshot().phase).not.toBe('entry-solicitation-visible');
      expect(session.getSnapshot().focusRequestId).toBe(0);
    }
    expect(fake.port.requestPermission).not.toHaveBeenCalled();
    session.activateLocationControl();
    await settle();
    expect(session.getSnapshot().phase).toBe('entry-solicitation-visible');
    session.dismissSolicitation();
    session.activateLocationControl();
    await settle();
    expect(session.getSnapshot().phase).toBe('entry-solicitation-visible');
    expect(fake.port.requestPermission).not.toHaveBeenCalled();
  });

  it('allows one explicit request per entry and retries a requestable denial on a new entry', async () => {
    const fake = createPort({ request: async () => 'requestable' });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 4, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    session.activatePrimaryAction();
    await settle();

    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
    expect(session.getSnapshot().phase).toBe('denied-requestable');

    session.activatePrimaryAction();
    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);

    session.setContext({ entryEpoch: 4, foreground: true, mounted: false });
    session.setContext({ entryEpoch: 5, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    await settle();

    expect(fake.port.requestPermission).toHaveBeenCalledTimes(2);
  });
  it('routes permanent denial to Settings without repeating either action in one entry', async () => {
    let inspection: NativeUserLocationPermissionResult = 'requestable';
    const fake = createPort({
      inspect: async () => inspection,
      inspectAfterSettings: async () => inspection,
      request: async () => 'denied-settings-required',
      hasFix: async () => true,
    });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 7, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();

    expect(session.getSnapshot().phase).toBe('denied-settings-required');
    session.activatePrimaryAction();
    session.activatePrimaryAction();
    expect(fake.port.openSettings).toHaveBeenCalledTimes(1);
    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);

    inspection = 'granted';
    session.setContext({ entryEpoch: 7, foreground: false, mounted: true });
    session.setContext({ entryEpoch: 7, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toMatchObject({ phase: 'visible', shouldRenderSquirrel: true });
    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
  });
  it('carries an explicit permission result across the OS-sheet inactive transition', async () => {
    let resolveRequest: ((result: NativeUserLocationPermissionResult) => void) | undefined;
    const request = new Promise<NativeUserLocationPermissionResult>((resolve) => {
      resolveRequest = resolve;
    });
    const fake = createPort({ request: () => request, hasFix: async () => false });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 11, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.setContext({ entryEpoch: 11, foreground: false, mounted: true });
    resolveRequest?.('granted');
    await settle();

    expect(session.getSnapshot().phase).toBe('background');
    session.setContext({ entryEpoch: 11, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toMatchObject({
      phase: 'granted-waiting-fix',
      permission: 'granted',
      shouldMountUserLocation: true,
    });
    expect(fake.port.inspectPermission).toHaveBeenCalledTimes(1);
    expect(fake.port.observeFix).toHaveBeenCalledTimes(1);
  });
  it('retains a known iOS grant across an ordinary no-fix background resume', async () => {
    let inspectionCount = 0;
    const fake = createPort({
      inspect: async () => {
        inspectionCount += 1;
        return inspectionCount === 1 ? 'requestable' : 'indeterminate';
      },
      request: async () => 'granted',
      hasFix: async () => false,
    });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 17, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    expect(session.getSnapshot()).toMatchObject({
      phase: 'granted-waiting-fix',
      permission: 'granted',
      shouldMountUserLocation: true,
    });

    session.setContext({ entryEpoch: 17, foreground: false, mounted: true });
    session.setContext({ entryEpoch: 17, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toMatchObject({
      phase: 'granted-waiting-fix',
      permission: 'granted',
      shouldMountUserLocation: true,
    });
    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
    expect(fake.port.inspectPermission).toHaveBeenCalledTimes(2);
    expect(fake.port.observeFix).toHaveBeenCalledTimes(2);
    expect(fake.stopped).toHaveBeenCalledTimes(1);
  });
  it('uses the explicit Settings-return inspection even when no cached fix exists', async () => {
    const fake = createPort({
      request: async () => 'denied-settings-required',
      inspectAfterSettings: async () => 'granted',
      hasFix: async () => false,
    });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 12, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.setContext({ entryEpoch: 12, foreground: false, mounted: true });
    session.setContext({ entryEpoch: 12, foreground: true, mounted: true });
    await settle();

    expect(fake.port.inspectPermissionAfterSettings).toHaveBeenCalledTimes(1);
    expect(session.getSnapshot()).toMatchObject({
      phase: 'granted-waiting-fix',
      permission: 'granted',
      shouldMountUserLocation: true,
    });
  });
  it('carries a Settings-return inspection across a second background transition', async () => {
    let resolveInspection: ((result: NativeUserLocationPermissionResult) => void) | undefined;
    const inspection = new Promise<NativeUserLocationPermissionResult>((resolve) => {
      resolveInspection = resolve;
    });
    const fake = createPort({
      request: async () => 'denied-settings-required',
      inspectAfterSettings: () => inspection,
      hasFix: async () => false,
    });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 16, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.setContext({ entryEpoch: 16, foreground: false, mounted: true });
    session.setContext({ entryEpoch: 16, foreground: true, mounted: true });

    expect(session.getSnapshot().phase).toBe('requesting');
    expect(fake.port.inspectPermissionAfterSettings).toHaveBeenCalledTimes(1);

    session.setContext({ entryEpoch: 16, foreground: false, mounted: true });
    resolveInspection?.('granted');
    await settle();
    expect(session.getSnapshot().phase).toBe('background');

    session.setContext({ entryEpoch: 16, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toMatchObject({
      phase: 'granted-waiting-fix',
      permission: 'granted',
      shouldMountUserLocation: true,
    });
    expect(fake.port.inspectPermissionAfterSettings).toHaveBeenCalledTimes(1);
    expect(fake.port.inspectPermission).toHaveBeenCalledTimes(1);
  });
  it('keeps a continued Android denial on the settings-only branch after return', async () => {
    const fake = createPort({
      request: async () => 'denied-settings-required',
      inspectAfterSettings: async () => 'requestable',
    });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 15, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.activatePrimaryAction();
    await settle();
    session.setContext({ entryEpoch: 15, foreground: false, mounted: true });
    session.setContext({ entryEpoch: 15, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toMatchObject({
      phase: 'denied-settings-required',
      permission: 'denied-settings-required',
    });
    expect(fake.port.requestPermission).toHaveBeenCalledTimes(1);
    session.activatePrimaryAction();
    expect(fake.port.openSettings).toHaveBeenCalledTimes(2);
  });
  it('keeps dismissed denial and settings guidance closed on ordinary resume', async () => {
    const requestable = createPort({ request: async () => 'requestable' });
    const requestableSession = new NativeUserLocationSession(requestable.port);
    requestableSession.setContext({ entryEpoch: 13, foreground: true, mounted: true });
    await settle();
    requestableSession.activateLocationControl();
    await settle();
    requestableSession.activatePrimaryAction();
    await settle();
    requestableSession.dismissSolicitation();
    requestableSession.setContext({ entryEpoch: 13, foreground: false, mounted: true });
    requestableSession.setContext({ entryEpoch: 13, foreground: true, mounted: true });
    await settle();
    expect(requestableSession.getSnapshot().phase).toBe('entry-solicitation-dismissed');

    const settings = createPort({ request: async () => 'denied-settings-required' });
    const settingsSession = new NativeUserLocationSession(settings.port);
    settingsSession.setContext({ entryEpoch: 14, foreground: true, mounted: true });
    await settle();
    settingsSession.activateLocationControl();
    await settle();
    settingsSession.activatePrimaryAction();
    await settle();
    settingsSession.dismissSolicitation();
    settingsSession.setContext({ entryEpoch: 14, foreground: false, mounted: true });
    settingsSession.setContext({ entryEpoch: 14, foreground: true, mounted: true });
    await settle();
    expect(settingsSession.getSnapshot().phase).toBe('entry-solicitation-dismissed');
  });
  it('starts and stops one foreground MapLibre fix observation and ignores stale fixes', async () => {
    const fake = createPort({ inspect: async () => 'granted', hasFix: async () => false });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    expect(session.getSnapshot().phase).toBe('granted-waiting-fix');
    expect(fake.port.observeFix).toHaveBeenCalledTimes(1);

    const staleFix = fake.currentFixListener();
    fake.emitFix();
    expect(session.getSnapshot()).toMatchObject({ phase: 'visible', shouldRenderSquirrel: true });

    session.setContext({ entryEpoch: 1, foreground: false, mounted: true });
    expect(fake.stopped).toHaveBeenCalledTimes(1);
    expect(session.getSnapshot()).toMatchObject({
      phase: 'background',
      shouldRenderSquirrel: false,
    });

    staleFix?.();
    expect(session.getSnapshot().phase).toBe('background');

    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await settle();
    expect(fake.port.observeFix).toHaveBeenCalledTimes(2);
    expect(session.getSnapshot().phase).toBe('granted-waiting-fix');
  });

  it('ignores a permission completion after route unmount', async () => {
    let resolveRequest: ((result: NativeUserLocationPermissionResult) => void) | undefined;
    const request = new Promise<NativeUserLocationPermissionResult>((resolve) => {
      resolveRequest = resolve;
    });
    const fake = createPort({ request: () => request });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 2, foreground: true, mounted: true });
    await settle();
    session.activateLocationControl();
    await settle();
    session.activatePrimaryAction();
    await settle();
    expect(session.getSnapshot().phase).toBe('requesting');

    session.setContext({ entryEpoch: 2, foreground: true, mounted: false });
    resolveRequest?.('granted');
    await settle();

    expect(session.getSnapshot()).toMatchObject({
      phase: 'unmounted',
      shouldRenderSquirrel: false,
    });
    expect(fake.port.observeFix).not.toHaveBeenCalled();
  });
  it('keeps an unavailable location engine isolated from map rendering state', async () => {
    const fake = createPort({ inspect: async () => 'service-unavailable' });
    const session = new NativeUserLocationSession(fake.port);

    session.setContext({ entryEpoch: 9, foreground: true, mounted: true });
    await settle();

    expect(session.getSnapshot()).toEqual({
      focusRequestId: 0,
      entryEpoch: 9,
      phase: 'service-unavailable',
      permission: 'service-unavailable',
      shouldMountUserLocation: false,
      shouldRenderSquirrel: false,
    });
  });
});


describe('retained foreground observation during button checks', () => {
  it.each(['background', 'principal', 'entry', 'unmount', 'replacement', 'dispose'])(
    'invalidates an issued but unconsumed focus request after %s',
    async (change) => {
      const fake = createPort({
        read: async () => true,
        inspect: async () => 'granted',
        action: async () => 'granted',
      });
      const session = new NativeUserLocationSession(fake.port);
      const context = { principalEpoch: 7, entryEpoch: 1, mounted: true, foreground: true };
      session.setContext(context);
      await settle();
      session.activateLocationControl();
      await settle();
      const issuedId = session.getSnapshot().focusRequestId;
      expect(issuedId).toBe(1);
      expect(session.isFocusRequestCurrent(issuedId)).toBe(true);
      expect(session.isFocusRequestCurrent(0)).toBe(false);

      if (change === 'dispose') session.dispose();
      else if (change === 'replacement') session.activateLocationControl();
      else {
        session.setContext({
          ...context,
          principalEpoch: change === 'principal' ? 8 : 7,
          entryEpoch: change === 'entry' ? 2 : 1,
          mounted: change !== 'unmount',
          foreground: change !== 'background',
        });
        // No intervening React render: numeric ID and entry key can be unchanged.
        if (change === 'background' || change === 'unmount') session.setContext(context);
      }
      expect(session.isFocusRequestCurrent(issuedId)).toBe(false);
      await settle();
      expect(session.isFocusRequestCurrent(issuedId)).toBe(false);
      if (change === 'replacement') {
        const replacementId = session.getSnapshot().focusRequestId;
        expect(replacementId).toBe(2);
        expect(session.isFocusRequestCurrent(replacementId)).toBe(true);
      }
      session.dispose();
    },
  );

  it.each(['visible', 'granted-waiting-fix'] as const)('retains %s and its listener during the current OS check', async (phase) => {
    let grant!: (value: NativeUserLocationPermissionResult) => void;
    const fake = createPort({ read: async () => true, inspect: async () => 'granted', hasFix: async () => phase === 'visible',
      action: () => new Promise((resolve) => { grant = resolve; }) });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ principalEpoch: 7, entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    const retained = fake.currentFixListener();
    session.activateLocationControl();
    session.activateLocationControl();
    await settle();
    expect(session.getSnapshot().phase).toBe(phase);
    expect(fake.stopped).not.toHaveBeenCalled();
    expect(fake.port.observeFix).toHaveBeenCalledTimes(1);
    expect(fake.port.inspectPermissionForAction).toHaveBeenCalledTimes(1);
    retained?.();
    expect(session.getSnapshot().phase).toBe('visible');
    grant('granted');
    await settle();
    expect(session.getSnapshot().focusRequestId).toBe(1);
    expect(fake.port.observeFix).toHaveBeenCalledTimes(1);
    expect(fake.port.hasCurrentFix).toHaveBeenCalledTimes(1);
    expect(fake.stopped).not.toHaveBeenCalled();
    session.dispose();
    expect(fake.stopped).toHaveBeenCalledTimes(1);
  });

  it('accepts an in-flight fix check across a same-context permission operation', async () => {
    let hasFix!: (value: boolean) => void;
    let grant!: (value: NativeUserLocationPermissionResult) => void;
    const fake = createPort({ read: async () => true, inspect: async () => 'granted',
      hasFix: () => new Promise((resolve) => { hasFix = resolve; }),
      action: () => new Promise((resolve) => { grant = resolve; }) });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    session.activateLocationControl();
    await settle();
    hasFix(true);
    await settle();
    expect(session.getSnapshot().phase).toBe('visible');
    grant('granted');
    await settle();
    expect(fake.port.observeFix).toHaveBeenCalledTimes(1);
    expect(session.getSnapshot().focusRequestId).toBe(1);
    session.dispose();
  });

  it.each(['background', 'principal', 'entry', 'unmount', 'dispose'])('discards a late warm iOS check and old observation after %s', async (change) => {
    let grant!: (value: NativeUserLocationPermissionResult) => void;
    const fake = createPort({ read: async () => true, inspect: async () => 'granted',
      hasFix: async () => false, actionPermissionUsesOsRequest: true,
      action: () => new Promise((resolve) => { grant = resolve; }) });
    const session = new NativeUserLocationSession(fake.port);
    const context = { principalEpoch: 7, entryEpoch: 1, mounted: true, foreground: true };
    session.setContext(context);
    await settle();
    const oldFix = fake.currentFixListener();
    session.activateLocationControl();
    await settle();
    if (change === 'dispose') session.dispose();
    else session.setContext({ ...context,
      principalEpoch: change === 'principal' ? 8 : 7,
      entryEpoch: change === 'entry' ? 2 : 1,
      mounted: change !== 'unmount', foreground: change !== 'background' });
    if (change === 'background') session.setContext(context);
    await settle();
    const before = session.getSnapshot();
    oldFix?.();
    grant('granted');
    await settle();
    expect(session.getSnapshot()).toEqual(before);
    expect(session.getSnapshot().focusRequestId).toBe(0);
    expect(fake.stopped).toHaveBeenCalledTimes(1);
    session.dispose();
  });

  it.each(['denied-settings-required', 'service-unavailable'] as const)('stops the retained listener when the current result is %s', async (permission) => {
    const fake = createPort({ read: async () => true, inspect: async () => 'granted', hasFix: async () => true,
      action: async () => permission });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    const stale = fake.currentFixListener();
    session.activateLocationControl();
    await settle();
    const before = session.getSnapshot();
    expect(before.permission).toBe(permission);
    expect(before.shouldMountUserLocation).toBe(false);
    expect(before.focusRequestId).toBe(0);
    stale?.();
    expect(session.getSnapshot()).toEqual(before);
    expect(fake.stopped).toHaveBeenCalledTimes(1);
    session.dispose();
  });

  it('does not authorize a button from an indeterminate inspection and old grant', async () => {
    let result: NativeUserLocationPermissionInspection = 'granted';
    const fake = createPort({ read: async () => true, inspect: async () => result, hasFix: async () => true });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    result = 'indeterminate';
    session.activateLocationControl();
    await settle();
    expect(session.getSnapshot()).toMatchObject({ phase: 'service-unavailable', focusRequestId: 0, shouldMountUserLocation: false });
    expect(fake.stopped).toHaveBeenCalledTimes(1);
    session.dispose();
  });

  it('stops observation before a missing-acknowledgment rationale and ignores the old callback', async () => {
    const fake = createPort({ read: async () => false, inspect: async () => 'granted', hasFix: async () => true });
    const session = new NativeUserLocationSession(fake.port);
    session.setContext({ entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    const stale = fake.currentFixListener();
    session.activateLocationControl();
    await settle();
    stale?.();
    expect(session.getSnapshot().phase).toBe('entry-solicitation-visible');
    expect(session.getSnapshot().focusRequestId).toBe(0);
    expect(fake.stopped).toHaveBeenCalledTimes(1);
    session.dispose();
  });
});
