import { describe, expect, it, vi } from 'vitest';
import { measurementConfig } from './config';
import { ProductAnalytics, type ProductAnalyticsSdk, type ProductEvent } from './product-analytics';

const settle = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
const sdk = () => ({ track: vi.fn(), flush: vi.fn(), connect: vi.fn() });

describe('Native product measurement', () => {
  it('selects only the running platform key and validates the Mixpanel region independently', () => {
    const input = {
      mixpanelToken: 'test-token',
      tenjinIosKey: 'test-ios',
      tenjinAndroidKey: 'test-android',
    };
    expect(measurementConfig({ ...input, platform: 'ios', mixpanelRegion: 'eu' })).toMatchObject({
      tenjinKey: 'test-ios',
      serverURL: 'https://api-eu.mixpanel.com',
    });
    expect(
      measurementConfig({ ...input, platform: 'android', tenjinAndroidKey: '' }).tenjinKey,
    ).toBeNull();
    expect(
      measurementConfig({ ...input, platform: 'android', mixpanelRegion: 'wrong' }),
    ).toMatchObject({
      mixpanelToken: null,
      tenjinKey: 'test-android',
    });
    expect(measurementConfig({ ...input, platform: 'web' })).toMatchObject({
      mixpanelToken: null,
      tenjinKey: null,
    });
  });

  it('does not initialize before product entry, initializes once and waits before the first event', async () => {
    const mixpanel = sdk(),
      tenjin = sdk();
    let finish!: (value: ProductAnalyticsSdk) => void;
    const createMixpanel = vi.fn(
      () =>
        new Promise<ProductAnalyticsSdk>((resolve) => {
          finish = resolve;
        }),
    );
    const createTenjin = vi.fn(async () => tenjin);
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      mixpanel: createMixpanel,
      tenjin: createTenjin,
    });
    analytics.track({ name: 'visit_recorded' });
    await settle();
    expect(createMixpanel).not.toHaveBeenCalled();
    analytics.setEligible(true);
    analytics.setEligible(true);
    await settle();
    expect(createMixpanel).toHaveBeenCalledOnce();
    expect(mixpanel.track).not.toHaveBeenCalled();
    finish(mixpanel);
    await settle();
    expect(mixpanel.track).toHaveBeenCalledExactlyOnceWith('app_opened', {
      platform: 'ios',
      app_version: '1',
      event_schema_version: 1,
    });
    expect(tenjin.track).not.toHaveBeenCalled();
    analytics.setEligible(false);
    analytics.setEligible(true);
    await settle();
    expect(createMixpanel).toHaveBeenCalledOnce();
    expect(mixpanel.track).toHaveBeenCalledOnce();
  });

  it('routes only the two conversions to Tenjin and projects away raw payload and unknown events', async () => {
    const mixpanel = sdk(),
      tenjin = sdk();
    const analytics = new ProductAnalytics({
      platform: 'android',
      appVersion: '2',
      mixpanel: async () => mixpanel,
      tenjin: async () => tenjin,
    });
    analytics.setEligible(true);
    await settle();
    analytics.track({
      name: 'extraction_requested',
      entryPoint: 'incoming_share',
      url: 'https://private.invalid',
      token: 'private',
    } as ProductEvent);
    analytics.track({ name: 'extraction_result_viewed', resultKind: 'partial' });
    analytics.track({ name: 'card_saved', saveOrigin: 'extraction' });
    analytics.track({ name: 'directions_requested' });
    analytics.track({ name: 'visit_recorded' });
    analytics.track({ name: 'unknown' } as never);
    await settle();
    expect(mixpanel.track.mock.calls.map(([name]) => name)).toEqual([
      'app_opened',
      'extraction_requested',
      'extraction_result_viewed',
      'card_saved',
      'directions_requested',
      'visit_recorded',
    ]);
    expect(mixpanel.track.mock.calls[1]![1]).toEqual({
      platform: 'android',
      app_version: '2',
      event_schema_version: 1,
      entry_point: 'incoming_share',
    });
    expect(tenjin.track.mock.calls).toEqual([
      ['card_saved', {}],
      ['visit_recorded', {}],
    ]);
  });

  it('drops events from a hidden tutorial and late initializations, then permits the next product entry', async () => {
    const mixpanel = sdk();
    let finish!: (value: ProductAnalyticsSdk) => void;
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      mixpanel: () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    });
    analytics.setEligible(true);
    await settle();
    analytics.setEligible(false);
    analytics.track({ name: 'card_saved', saveOrigin: 'extraction' });
    finish(mixpanel);
    await settle();
    expect(mixpanel.track).not.toHaveBeenCalled();
    analytics.setEligible(true);
    await settle();
    expect(mixpanel.track).toHaveBeenCalledExactlyOnceWith('app_opened', expect.any(Object));
  });

  it('isolates provider failure and SDK exceptions from the product and other provider', async () => {
    const tenjin = sdk();
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      mixpanel: async () => {
        throw new Error('Unavailable');
      },
      tenjin: async () => tenjin,
    });
    analytics.setEligible(true);
    await settle();
    expect(() => analytics.track({ name: 'visit_recorded' })).not.toThrow();
    await settle();
    expect(tenjin.track).toHaveBeenCalledExactlyOnceWith('visit_recorded', {});
    tenjin.track.mockImplementation(() => {
      throw new Error('Unavailable');
    });
    analytics.track({ name: 'visit_recorded' });
    await settle();
  });

  it('flushes on background, reconnects Tenjin on foreground and never adds another app-open event', async () => {
    const mixpanel = sdk(),
      tenjin = sdk();
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      mixpanel: async () => mixpanel,
      tenjin: async () => tenjin,
    });
    analytics.setEligible(true);
    await settle();
    analytics.setForeground(false);
    analytics.track({ name: 'visit_recorded' });
    await settle();
    expect(mixpanel.flush).toHaveBeenCalledOnce();
    expect(tenjin.track).not.toHaveBeenCalled();
    analytics.setForeground(true);
    analytics.setForeground(true);
    await settle();
    expect(tenjin.connect).toHaveBeenCalledOnce();
    expect(mixpanel.track).toHaveBeenCalledOnce();
  });

  it('retries a cancelled lazy import that settles after the product becomes eligible again', async () => {
    const mixpanel = sdk();
    let cancelled!: (value: null) => void;
    const factory = vi
      .fn<() => Promise<ProductAnalyticsSdk | null>>()
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            cancelled = resolve;
          }),
      )
      .mockResolvedValue(mixpanel);
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: () => '3',
      mixpanel: factory,
    });
    analytics.setEligible(true);
    await settle();
    analytics.setEligible(false);
    analytics.setEligible(true);
    cancelled(null);
    await settle();
    await settle();
    expect(factory).toHaveBeenCalledTimes(2);
    expect(mixpanel.track).toHaveBeenCalledExactlyOnceWith(
      'app_opened',
      expect.objectContaining({ app_version: '3' }),
    );
  });

  it('connects once after a foreground return inside the tutorial when the normal product resumes', async () => {
    const tenjin = sdk();
    const analytics = new ProductAnalytics({
      platform: 'ios',
      appVersion: '1',
      tenjin: async () => tenjin,
    });
    analytics.setEligible(true);
    await settle();
    analytics.setEligible(false);
    analytics.setForeground(false);
    analytics.setForeground(true);
    await settle();
    expect(tenjin.connect).not.toHaveBeenCalled();
    analytics.setEligible(true);
    await settle();
    expect(tenjin.connect).toHaveBeenCalledOnce();
  });
});
