import { beforeEach, describe, expect, it, vi } from 'vitest';

const native = vi.hoisted(() => ({
  current: 'active',
  listener: null as null | ((state: string) => void),
  subscribe: vi.fn(),
  remove: vi.fn(),
  mixpanelTrack: vi.fn(),
  tenjinConnect: vi.fn(),
}));
vi.mock('react-native', () => ({
  AppState: {
    get currentState() {
      return native.current;
    },
    addEventListener: (_event: string, listener: (state: string) => void) => {
      native.subscribe();
      native.listener = listener;
      return {
        remove: () => {
          native.remove();
          native.listener = null;
        },
      };
    },
  },
}));
vi.mock('./installed', async () => {
  const { ProductAnalytics } = await import('./product-analytics');
  return {
    productAnalytics: new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      mixpanel: async () => ({ track: native.mixpanelTrack }),
      tenjin: async () => {
        native.tenjinConnect();
        return { track: vi.fn(), connect: native.tenjinConnect };
      },
    }),
  };
});
const settle = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  native.current = 'active';
  native.listener = null;
});

describe('authenticated product lifetime', () => {
  it('keeps initial auth/tutorial/fixture entry free of SDK initialization and lifecycle subscriptions', async () => {
    const { mountProductAnalytics } = await import('./product-analytics-lifecycle');
    const stop = mountProductAnalytics(false);
    await settle();
    expect(native.subscribe).not.toHaveBeenCalled();
    expect(native.mixpanelTrack).not.toHaveBeenCalled();
    expect(native.tenjinConnect).not.toHaveBeenCalled();
    stop();
  });

  it('reconciles an unobserved tutorial interval on reentry without duplicating app_opened', async () => {
    const { mountProductAnalytics } = await import('./product-analytics-lifecycle');
    const stop = mountProductAnalytics(true);
    await settle();
    expect(native.tenjinConnect).toHaveBeenCalledOnce();
    stop();
    expect(native.remove).toHaveBeenCalledOnce();
    expect(native.listener).toBeNull();
    // Background and foreground occurred while the tutorial owned the host.
    native.current = 'active';
    const stopAgain = mountProductAnalytics(true);
    await settle();
    expect(native.tenjinConnect).toHaveBeenCalledTimes(2);
    expect(native.mixpanelTrack).toHaveBeenCalledExactlyOnceWith('app_opened', expect.any(Object));
    stopAgain();
  });
});
