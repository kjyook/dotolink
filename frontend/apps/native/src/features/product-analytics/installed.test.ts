import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const native = vi.hoisted(() => ({
  storage: { getItem: vi.fn(), setItem: vi.fn(), removeItem: vi.fn() },
  init: vi.fn(async () => undefined),
  track: vi.fn(),
  flush: vi.fn(),
  server: vi.fn(),
  geo: vi.fn(),
  construct: vi.fn(),
  tenjin: { initialize: vi.fn(), connect: vi.fn(), eventWithName: vi.fn(), setAppStore: vi.fn() },
}));
vi.mock('react-native', () => ({ Platform: { OS: 'ios' } }));
vi.mock('expo-constants', () => ({ default: { expoConfig: { version: '1.2.3' } } }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: native.storage }));
vi.mock('mixpanel-react-native', () => ({
  Mixpanel: class {
    constructor(...args: unknown[]) {
      native.construct(...args);
    }
    init = native.init;
    track = native.track;
    flush = native.flush;
    setServerURL = native.server;
    setUseIpAddressForGeolocation = native.geo;
  },
}));
vi.mock('react-native-tenjin', () => ({ default: native.tenjin }));

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  native.init.mockResolvedValue(undefined);
  vi.stubEnv('EXPO_PUBLIC_MIXPANEL_TOKEN', 'synthetic-project-token');
  vi.stubEnv('EXPO_PUBLIC_MIXPANEL_REGION', 'eu');
  vi.stubEnv('EXPO_PUBLIC_TENJIN_IOS_API_KEY', 'synthetic-ios-sdk-key');
  vi.stubEnv('EXPO_PUBLIC_TENJIN_ANDROID_API_KEY', 'synthetic-android-sdk-key');
});
afterEach(() => vi.unstubAllEnvs());

describe('installed SDK adapters', () => {
  it('loads only on product entry and uses the configured token, region and OS key', async () => {
    const { productAnalytics } = await import('./installed');
    expect(native.construct).not.toHaveBeenCalled();
    expect(native.tenjin.initialize).not.toHaveBeenCalled();
    productAnalytics.setEligible(true);
    await vi.waitFor(() => expect(native.track).toHaveBeenCalledOnce());
    expect(native.construct).toHaveBeenCalledExactlyOnceWith(
      'synthetic-project-token',
      false,
      false,
      native.storage,
    );
    expect(native.server).toHaveBeenCalledWith('https://api-eu.mixpanel.com');
    expect(native.geo).toHaveBeenCalledWith(false);
    expect(native.init).toHaveBeenCalledExactlyOnceWith(
      false,
      {},
      'https://api-eu.mixpanel.com',
      false,
      { enabled: false },
    );
    await vi.waitFor(() =>
      expect(native.tenjin.initialize).toHaveBeenCalledExactlyOnceWith('synthetic-ios-sdk-key'),
    );
    expect(native.tenjin.connect).toHaveBeenCalledOnce();
    expect(native.tenjin.setAppStore).not.toHaveBeenCalled();
    expect(native.track).toHaveBeenCalledWith('app_opened', {
      platform: 'ios',
      app_version: '1.2.3',
      event_schema_version: 1,
    });
  });

  it('does not load a provider without its key, while the other provider still sends', async () => {
    vi.stubEnv('EXPO_PUBLIC_MIXPANEL_TOKEN', '');
    const { productAnalytics } = await import('./installed');
    productAnalytics.setEligible(true);
    productAnalytics.track({ name: 'card_saved', saveOrigin: 'map_search' });
    await vi.waitFor(() =>
      expect(native.tenjin.eventWithName).toHaveBeenCalledExactlyOnceWith('card_saved'),
    );
    expect(native.construct).not.toHaveBeenCalled();
  });

  it('keeps Tenjin conversions working when Mixpanel initialization fails', async () => {
    native.init.mockRejectedValueOnce(new Error('Synthetic SDK failure'));
    const { productAnalytics } = await import('./installed');
    productAnalytics.setEligible(true);
    productAnalytics.track({ name: 'visit_recorded' });
    await vi.waitFor(() =>
      expect(native.tenjin.eventWithName).toHaveBeenCalledExactlyOnceWith('visit_recorded'),
    );
    expect(native.track).not.toHaveBeenCalled();
  });
});
