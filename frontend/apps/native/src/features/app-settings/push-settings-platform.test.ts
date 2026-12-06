import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createPermissionSettingsController } from './permission-settings-controller';
import { tryOpenInstalledPushSettings } from './platform';

const device = vi.hoisted(() => ({
  platform: 'android',
  applicationId: 'com.pinpop.local' as string | null,
  sendIntent: vi.fn(async (_action: string, _extras: unknown) => undefined as void),
  openSettings: vi.fn(async () => undefined as void),
  readPushPermission: vi.fn(async (): Promise<'denied' | 'authorized'> => 'denied'),
}));

vi.mock('react-native', () => ({
  Platform: {
    get OS() {
      return device.platform;
    },
  },
  Linking: { sendIntent: device.sendIntent },
}));
vi.mock('expo-application', () => ({
  get applicationId() {
    return device.applicationId;
  },
}));

function settings() {
  return createPermissionSettingsController({
    readPushPermission: device.readPushPermission,
    readLocationPermission: async () => 'granted',
    tryOpenPushSettings: tryOpenInstalledPushSettings,
    openSettings: device.openSettings,
  });
}

const settle = async () => {
  for (let i = 0; i < 20; i++) await Promise.resolve();
};

beforeEach(() => {
  device.platform = 'android';
  device.applicationId = 'com.pinpop.local';
  device.sendIntent.mockReset().mockResolvedValue(undefined);
  device.openSettings.mockReset().mockResolvedValue(undefined);
  device.readPushPermission.mockReset().mockResolvedValue('denied');
});

describe('app notification settings destination', () => {
  it('sends the installed package only once and refreshes actual permissions after returning', async () => {
    const controller = settings();
    controller.setForeground(true);
    await settle();
    controller.openPushSettings();
    controller.openPushSettings();
    controller.openSettings();
    await vi.waitFor(() => expect(controller.getSnapshot().settingsBusy).toBe(false));

    expect(device.sendIntent).toHaveBeenCalledExactlyOnceWith(
      'android.settings.APP_NOTIFICATION_SETTINGS',
      [{ key: 'android.provider.extra.APP_PACKAGE', value: 'com.pinpop.local' }],
    );
    expect(device.openSettings).not.toHaveBeenCalled();
    expect(device.readPushPermission).toHaveBeenCalledOnce();
    expect(controller.getSnapshot().push).toBe('denied');

    controller.setForeground(false);
    device.readPushPermission.mockResolvedValue('authorized');
    controller.setForeground(true);
    await settle();
    expect(device.readPushPermission).toHaveBeenCalledTimes(2);
    expect(controller.getSnapshot().push).toBe('authorized');
  });

  it.each(['missing package', 'iOS', 'location'] as const)(
    'uses app settings directly for %s',
    async (reason) => {
      if (reason === 'missing package') device.applicationId = null;
      if (reason === 'iOS') device.platform = 'ios';
      const controller = settings();
      if (reason === 'location') controller.openSettings();
      else controller.openPushSettings();

      await vi.waitFor(() => expect(device.openSettings).toHaveBeenCalledOnce());
      expect(device.sendIntent).not.toHaveBeenCalled();
      expect(controller.getSnapshot().settingsError).toBe(false);
    },
  );

  it('falls back once when the intent fails and supports retry if the fallback also fails', async () => {
    device.sendIntent.mockRejectedValueOnce(new Error('intent not found'));
    device.openSettings.mockRejectedValueOnce(new Error('settings not found'));
    const controller = settings();
    controller.openPushSettings();
    await vi.waitFor(() => expect(controller.getSnapshot().settingsError).toBe(true));
    expect(device.sendIntent).toHaveBeenCalledOnce();
    expect(device.openSettings).toHaveBeenCalledOnce();

    controller.openPushSettings();
    await vi.waitFor(() => expect(controller.getSnapshot().settingsBusy).toBe(false));
    expect(device.sendIntent).toHaveBeenCalledTimes(2);
    expect(device.openSettings).toHaveBeenCalledOnce();
    expect(controller.getSnapshot().settingsError).toBe(false);
  });

  it.each(['return', 'dispose'] as const)(
    'does not launch fallback after a late intent failure following %s',
    async (boundary) => {
      let reject!: (error: Error) => void;
      device.sendIntent.mockReturnValueOnce(new Promise<void>((_, fail) => { reject = fail; }));
      const controller = settings();
      controller.openPushSettings();
      await vi.waitFor(() => expect(device.sendIntent).toHaveBeenCalledOnce());
      if (boundary === 'return') {
        controller.setForeground(false);
        controller.setForeground(true);
      } else {
        controller.dispose();
      }
      reject(new Error('late intent failure'));
      await settle();
      expect(device.openSettings).not.toHaveBeenCalled();
      expect(controller.getSnapshot().settingsError).toBe(false);
    },
  );
});
