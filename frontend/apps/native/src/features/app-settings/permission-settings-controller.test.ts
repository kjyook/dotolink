import { describe, expect, it, vi } from 'vitest';
import {
  createPermissionSettingsController,
  readPushPermissionStatus,
  type PermissionSettingsPort,
} from './permission-settings-controller';
const flush = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};
const deferred = <T>() => {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
};
const port = (): PermissionSettingsPort => ({
  readPushPermission: vi.fn(async () => 'authorized' as const),
  readLocationPermission: vi.fn(async () => 'indeterminate' as const),
  openSettings: vi.fn(async () => undefined),
});
describe('actual OS permission state and settings return', () => {
  it.each([
    [0, 'not-determined'],
    [1, 'denied'],
    [2, 'authorized'],
    [3, 'provisional'],
    [4, 'provisional'],
  ] as const)('reads iOS authorization %s as %s', (status, expected) =>
    expect(readPushPermissionStatus({ granted: status === 2, ios: { status } })).toBe(expected),
  );
  it('does not invent an OS grant from unknown status', () =>
    expect(() => readPushPermissionStatus({ granted: true, ios: { status: 99 } })).toThrow());
  it.each([true, false])(
    'distinguishes Android permission denial when canAskAgain=%s',
    (canAskAgain) =>
      expect(readPushPermissionStatus({ granted: false, canAskAgain })).toBe(
        canAskAgain ? 'not-determined' : 'denied',
      ),
  );
  it('inspects on entry and return without prompting and keeps iOS location indeterminate', async () => {
    const api = port();
    const subject = createPermissionSettingsController(api);
    subject.refresh();
    await flush();
    expect(subject.getSnapshot()).toMatchObject({ push: 'authorized', location: 'indeterminate' });
    subject.setForeground(false);
    subject.setForeground(true);
    await flush();
    expect(api.readPushPermission).toHaveBeenCalledTimes(2);
    expect(api.openSettings).not.toHaveBeenCalled();
  });
  it('ignores late reads from the previous foreground and disposed screen', async () => {
    const old = deferred<'authorized'>();
    const api = port();
    vi.mocked(api.readPushPermission).mockReturnValueOnce(old.promise).mockResolvedValue('denied');
    const subject = createPermissionSettingsController(api);
    subject.refresh();
    await flush();
    subject.setForeground(false);
    subject.setForeground(true);
    await flush();
    old.resolve('authorized');
    await flush();
    expect(subject.getSnapshot().push).toBe('denied');
    subject.dispose();
    subject.refresh();
    expect(api.readPushPermission).toHaveBeenCalledTimes(2);
  });
  it('reports lookup and Settings-open failures, prevents double-open and supports retry', async () => {
    const api = port();
    vi.mocked(api.readPushPermission).mockRejectedValueOnce(Error('read'));
    vi.mocked(api.openSettings).mockRejectedValueOnce(Error('open'));
    const subject = createPermissionSettingsController(api);
    subject.refresh();
    await flush();
    expect(subject.getSnapshot().push).toBe('error');
    subject.openSettings();
    subject.openSettings();
    await flush();
    expect(api.openSettings).toHaveBeenCalledOnce();
    expect(subject.getSnapshot().settingsError).toBe(true);
    subject.openSettings();
    await flush();
    expect(subject.getSnapshot()).toMatchObject({ settingsBusy: false, settingsError: false });
  });
  it('cannot open Settings after synchronous close/background or revive a late rejection after return', async () => {
    const api = port();
    const subject = createPermissionSettingsController(api);
    subject.openSettings();
    subject.dispose();
    await flush();
    expect(api.openSettings).not.toHaveBeenCalled();
    const pending = deferred<void>();
    vi.mocked(api.openSettings).mockReturnValueOnce(pending.promise);
    const next = createPermissionSettingsController(api);
    next.openSettings();
    await flush();
    next.setForeground(false);
    next.setForeground(true);
    pending.reject(Error('late'));
    await flush();
    expect(next.getSnapshot().settingsError).toBe(false);
  });
});


describe('explicit iOS permission-only recovery', () => {
  const ios = () => ({ ...port(), requestLocationPermission: vi.fn(async (_current: () => boolean) => {}) });
  it.each(['requestable', 'granted', 'denied-settings-required', 'restricted-settings-required',
    'services-disabled', 'service-unavailable', 'indeterminate'] as const)(
    'uses a fresh %s observation for the explicit CTA only', async state => {
      const api = ios();
      vi.mocked(api.readLocationPermission).mockResolvedValue(state);
      const subject = createPermissionSettingsController(api);
      subject.refresh(); await flush();
      subject.setForeground(false); subject.setForeground(true); await flush();
      expect(api.requestLocationPermission).not.toHaveBeenCalled();
      expect(api.openSettings).not.toHaveBeenCalled();
      subject.openLocationSettings(); subject.openLocationSettings(); await flush();
      expect(api.requestLocationPermission).toHaveBeenCalledTimes(state === 'requestable' ? 1 : 0);
      expect(api.openSettings).toHaveBeenCalledTimes(['granted', 'denied-settings-required',
        'restricted-settings-required', 'services-disabled'].includes(state) ? 1 : 0);
      subject.dispose();
    });
  it.each(['granted', 'denied-settings-required'] as const)(
    'rereads %s after one prompt across inactive/active and never chains Settings', async result => {
      const api = ios(); const prompt = deferred<void>();
      vi.mocked(api.readLocationPermission).mockResolvedValue('requestable');
      api.requestLocationPermission.mockReturnValue(prompt.promise);
      const subject = createPermissionSettingsController(api);
      subject.openLocationSettings(); await flush();
      subject.setForeground(false); subject.setForeground(true);
      subject.openLocationSettings(); await flush();
      expect(subject.getSnapshot().settingsBusy).toBe(true);
      vi.mocked(api.readLocationPermission).mockResolvedValue(result);
      prompt.resolve(); await flush();
      expect(subject.getSnapshot()).toMatchObject({ location: result, settingsBusy: false });
      expect(api.requestLocationPermission).toHaveBeenCalledOnce();
      expect(api.openSettings).not.toHaveBeenCalled();
    });
  it.each(['background-return', 'dispose', 'newer-read'] as const)(
    'rejects a stale requestable read after %s', async interruption => {
      const api = ios(); const read = deferred<'requestable'>();
      vi.mocked(api.readLocationPermission).mockReturnValueOnce(read.promise).mockResolvedValue('granted');
      const subject = createPermissionSettingsController(api);
      subject.openLocationSettings();
      if (interruption === 'dispose') subject.dispose();
      else if (interruption === 'background-return') { subject.setForeground(false); subject.setForeground(true); }
      else subject.refresh();
      await flush(); read.resolve('requestable'); await flush();
      expect(api.requestLocationPermission).not.toHaveBeenCalled();
      expect(api.openSettings).not.toHaveBeenCalled();
    });
  it('uses the pre-launch current guard after adapter loading and ignores a disposed request result', async () => {
    const api = ios(); const prompt = deferred<void>(); let current!: () => boolean;
    api.requestLocationPermission.mockImplementation(guard => { current = guard; return prompt.promise; });
    vi.mocked(api.readLocationPermission).mockResolvedValue('requestable');
    const subject = createPermissionSettingsController(api);
    subject.openLocationSettings(); await flush(); expect(current()).toBe(true);
    subject.setForeground(false); subject.setForeground(true); expect(current()).toBe(false);
    subject.dispose(); prompt.resolve(); await flush();
    expect(api.openSettings).not.toHaveBeenCalled();
  });
  it.each(['read', 'request', 'settings'] as const)('reports %s failure and allows explicit retry', async failure => {
    const api = ios(); vi.mocked(api.readLocationPermission).mockResolvedValue('requestable');
    if (failure === 'read') vi.mocked(api.readLocationPermission).mockRejectedValueOnce(Error('read'));
    if (failure === 'request') api.requestLocationPermission.mockRejectedValueOnce(Error('request'));
    if (failure === 'settings') {
      vi.mocked(api.readLocationPermission).mockResolvedValueOnce('granted');
      vi.mocked(api.openSettings).mockRejectedValueOnce(Error('settings'));
    }
    const subject = createPermissionSettingsController(api);
    subject.openLocationSettings(); await flush();
    expect(subject.getSnapshot()).toMatchObject({ locationActionError: true, settingsBusy: false });
    subject.openLocationSettings(); await flush();
    expect(subject.getSnapshot()).toMatchObject({ locationActionError: false, settingsBusy: false });
  });
});


it('does not revive a stale location read failure after foreground replacement', async () => {
  const old = deferred<'requestable'>();
  const api = { ...port(), requestLocationPermission: vi.fn(async () => {}) };
  vi.mocked(api.readLocationPermission).mockReturnValueOnce(old.promise).mockResolvedValue('granted');
  const subject = createPermissionSettingsController(api);
  subject.openLocationSettings(); subject.setForeground(false); subject.setForeground(true);
  await flush(); old.reject(Error('stale')); await flush();
  expect(subject.getSnapshot()).toMatchObject({ location: 'granted', locationActionError: false });
  expect(api.requestLocationPermission).not.toHaveBeenCalled(); expect(api.openSettings).not.toHaveBeenCalled();
  vi.mocked(api.readLocationPermission).mockRejectedValueOnce(Error('current'));
  subject.openLocationSettings(); await flush();
  expect(subject.getSnapshot()).toMatchObject({ location: 'error', locationActionError: true });
});

it.each(['resolve', 'reject'] as const)('keeps a pending push read current during a location-only retry (%s)', async outcome => {
  const push = deferred<'authorized'>();
  const api = { ...port(), requestLocationPermission: vi.fn(async () => {}) };
  vi.mocked(api.readPushPermission).mockReturnValueOnce(push.promise);
  const subject = createPermissionSettingsController(api);
  subject.refresh(); await flush();
  expect(subject.getSnapshot()).toMatchObject({ push: 'checking', location: 'indeterminate' });
  subject.openLocationSettings(); await flush();
  if (outcome === 'resolve') push.resolve('authorized');
  else push.reject(Error('push inspection failed'));
  await flush();
  expect(subject.getSnapshot()).toMatchObject({
    push: outcome === 'resolve' ? 'authorized' : 'error',
    location: 'indeterminate', settingsBusy: false,
  });
  expect(api.readPushPermission).toHaveBeenCalledTimes(1);
  expect(api.requestLocationPermission).not.toHaveBeenCalled();
  subject.dispose();
});
