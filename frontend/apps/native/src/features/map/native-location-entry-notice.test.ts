import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createNativeLocationEntryNotice,
  createNativeLocationNoticeBudget,
  type NativeLocationNoticeContext,
  type NativeLocationNoticePermission,
} from './native-location-entry-notice';
const flush = async () => {
  for (let i = 0; i < 12; ++i) await Promise.resolve();
};
const context = (
  patch: Partial<NativeLocationNoticeContext> = {},
): NativeLocationNoticeContext => ({
  entryEpoch: 1,
  principalEpoch: 7,
  active: true,
  foreground: true,
  covered: false,
  usage: 'on',
  ...patch,
});
function setup(
  permission: NativeLocationNoticePermission = 'denied-settings-required',
  budget = createNativeLocationNoticeBudget(),
) {
  const port = {
    readPermission: vi.fn(async () => permission),
    openAppSettings: vi.fn(),
    openDeviceSettings: vi.fn(async () => undefined),
  };
  return { port, budget, subject: createNativeLocationEntryNotice(port, budget) };
}
afterEach(() => vi.useRealTimers());
describe('map route-entry settings guidance has no acquisition authority', () => {
  it.each([
    ['denied-settings-required', 'denied'],
    ['restricted-settings-required', 'restricted'],
    ['services-disabled', 'services-disabled'],
  ] as const)(
    'shows confirmed %s once and opens public device Settings only from its CTA',
    async (permission, kind) => {
      const s = setup(permission);
      s.subject.setContext(context());
      await flush();
      expect(s.subject.getSnapshot().kind).toBe(kind);
      expect(s.port.openDeviceSettings).not.toHaveBeenCalled();
      s.subject.primaryAction();
      s.subject.primaryAction();
      await flush();
      expect(s.port.openDeviceSettings).toHaveBeenCalledOnce();
      s.subject.setContext(context({ foreground: false }));
      s.subject.setContext(context());
      await flush();
      expect(s.subject.getSnapshot().kind).toBeNull();
    },
  );
  it.each(['granted', 'requestable', 'indeterminate', 'service-unavailable'] as const)(
    'does not misreport %s as OFF',
    async (permission) => {
      const s = setup(permission);
      s.subject.setContext(context());
      await flush();
      expect(s.subject.getSnapshot().kind).toBeNull();
      expect(s.port.openDeviceSettings).not.toHaveBeenCalled();
    },
  );
  it('prioritizes confirmed app OFF, including both OFF, and links to app preferences', async () => {
    const s = setup();
    s.subject.setContext(context({ usage: 'off' }));
    expect(s.subject.getSnapshot().kind).toBe('app-off');
    await flush();
    expect(s.subject.getSnapshot().permission).toBe('denied-settings-required');
    s.subject.primaryAction();
    expect(s.port.openAppSettings).toHaveBeenCalledOnce();
    expect(s.port.openDeviceSettings).not.toHaveBeenCalled();
    s.subject.setContext(context({ usage: 'on' }));
    await flush();
    expect(s.subject.getSnapshot().kind).toBeNull();
  });
  it('waits for confirmed preference and rechecks after higher-priority covered UI closes', async () => {
    const s = setup();
    s.subject.setContext(context({ usage: 'unknown' }));
    await flush();
    expect(s.port.readPermission).not.toHaveBeenCalled();
    s.subject.setContext(context({ covered: true }));
    await flush();
    expect(s.port.readPermission).not.toHaveBeenCalled();
    s.subject.setContext(context());
    await flush();
    expect(s.subject.getSnapshot().kind).toBe('denied');
    s.subject.dismiss();
    s.subject.setContext(context({ covered: true }));
    s.subject.setContext(context());
    await flush();
    expect(s.subject.getSnapshot().kind).toBeNull();
  });
  it('retains the root budget across provider/renderer/route remount and Auth changes within one entry', async () => {
    const first = setup();
    first.subject.setContext(context());
    await flush();
    first.subject.dispose();
    const next = setup('denied-settings-required', first.budget);
    next.subject.setContext(context());
    await flush();
    next.subject.setContext(context({ principalEpoch: 8 }));
    await flush();
    expect(next.subject.getSnapshot().kind).toBeNull();
    next.subject.setContext(context({ entryEpoch: 2, principalEpoch: 8 }));
    await flush();
    expect(next.subject.getSnapshot().kind).toBe('denied');
  });
  it.each(['entry', 'principal', 'background', 'covered', 'inactive', 'dispose'] as const)(
    'discards a stale blocked read after %s',
    async (change) => {
      let resolve!: (value: NativeLocationNoticePermission) => void;
      const pending = new Promise<NativeLocationNoticePermission>((yes) => {
        resolve = yes;
      });
      const s = setup('granted');
      s.port.readPermission.mockReturnValueOnce(pending);
      s.subject.setContext(context());
      await flush();
      if (change === 'dispose') s.subject.dispose();
      else
        s.subject.setContext(
          context({
            ...(change === 'entry' ? { entryEpoch: 2 } : {}),
            ...(change === 'principal' ? { principalEpoch: 8 } : {}),
            ...(change === 'background' ? { foreground: false } : {}),
            ...(change === 'covered' ? { covered: true } : {}),
            ...(change === 'inactive' ? { active: false } : {}),
          }),
        );
      resolve('denied-settings-required');
      await flush();
      expect(s.subject.getSnapshot().kind).toBeNull();
    },
  );
  it('bounds a never-settling observer at five seconds and ignores its late grant', async () => {
    vi.useFakeTimers();
    let resolve!: (value: NativeLocationNoticePermission) => void;
    const s = setup();
    s.port.readPermission.mockReturnValueOnce(
      new Promise((yes) => {
        resolve = yes;
      }),
    );
    s.subject.setContext(context());
    await flush();
    expect(s.subject.getSnapshot()).toMatchObject({ permission: 'checking', observed: false });
    await vi.advanceTimersByTimeAsync(5_000);
    expect(s.subject.getSnapshot()).toMatchObject({
      kind: null,
      permission: 'indeterminate',
      observed: true,
    });
    resolve('granted');
    await flush();
    expect(s.subject.getSnapshot().permission).toBe('indeterminate');
  });
  it('keeps Settings-open failure retryable and cancels queued actions on dismiss/background', async () => {
    const s = setup();
    s.port.openDeviceSettings.mockRejectedValueOnce(Error('Settings'));
    s.subject.setContext(context());
    await flush();
    s.subject.primaryAction();
    await flush();
    expect(s.subject.getSnapshot()).toMatchObject({ kind: 'denied', settingsError: true });
    s.subject.primaryAction();
    s.subject.dismiss();
    await flush();
    expect(s.port.openDeviceSettings).toHaveBeenCalledOnce();
    s.subject.setContext(context({ entryEpoch: 2 }));
    await flush();
    s.subject.primaryAction();
    s.subject.setContext(context({ entryEpoch: 2, foreground: false }));
    await flush();
    expect(s.port.openDeviceSettings).toHaveBeenCalledOnce();
  });
});
