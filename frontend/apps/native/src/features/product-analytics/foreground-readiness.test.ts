import { describe, expect, it, vi } from 'vitest';
import { ProductAnalytics, type ProductAnalyticsSdk } from './product-analytics';

const deferred = () => {
  let resolve!: () => void;
  const promise = new Promise<void>((release) => {
    resolve = release;
  });
  return { promise, resolve };
};
const settle = async () => {
  for (let i = 0; i < 40; i++) await Promise.resolve();
};

function fixture(failMixpanel = false) {
  const imported = deferred(),
    initialized = deferred();
  let foreground = true;
  const calls: { provider: string; kind: string; foreground: boolean }[] = [];
  const mixpanel = { track: vi.fn(), flush: vi.fn(), connect: vi.fn() };
  const tenjin = { track: vi.fn(), connect: vi.fn() };
  const factory = (provider: string, sdk: ProductAnalyticsSdk) =>
    vi.fn(async (eligible: () => boolean) => {
      await imported.promise;
      if (!eligible()) return null;
      calls.push({ provider, kind: 'initialize', foreground });
      if (provider === 'mixpanel' && failMixpanel) throw new Error('Synthetic SDK failure');
      await initialized.promise;
      return {
        ...sdk,
        track: (
          name: Parameters<ProductAnalyticsSdk['track']>[0],
          properties: Parameters<ProductAnalyticsSdk['track']>[1],
        ) => {
          calls.push({ provider, kind: 'track', foreground });
          sdk.track(name, properties);
        },
      };
    });
  const mixpanelFactory = factory('mixpanel', mixpanel),
    tenjinFactory = factory('tenjin', tenjin);
  const analytics = new ProductAnalytics({
    platform: 'ios',
    appVersion: 'test',
    mixpanel: mixpanelFactory,
    tenjin: tenjinFactory,
  });
  return {
    analytics,
    imported,
    initialized,
    calls,
    mixpanel,
    tenjin,
    mixpanelFactory,
    tenjinFactory,
    background: () => {
      foreground = false;
      analytics.setForeground(false);
    },
    foreground: () => {
      foreground = true;
      analytics.setForeground(true);
    },
    conversions: () => {
      analytics.track({ name: 'card_saved', saveOrigin: 'map_search' });
      analytics.track({ name: 'visit_recorded' });
    },
  };
}

describe('accepted events across foreground transitions', () => {
  it.each(['import', 'initialization'])(
    'waits for foreground when %s completes in background',
    async (stage) => {
      const h = fixture();
      if (stage === 'initialization') h.imported.resolve();
      h.analytics.setEligible(true);
      await settle();
      h.conversions();
      h.background();
      h.imported.resolve();
      h.initialized.resolve();
      await settle();
      expect(h.mixpanel.track).not.toHaveBeenCalled();
      expect(h.tenjin.track).not.toHaveBeenCalled();
      expect(h.calls.every((call) => call.foreground)).toBe(true);
      h.foreground();
      await settle();
      expect(h.mixpanel.track.mock.calls.map(([name]) => name)).toEqual([
        'app_opened',
        'card_saved',
        'visit_recorded',
      ]);
      expect(h.tenjin.track.mock.calls.map(([name]) => name)).toEqual([
        'card_saved',
        'visit_recorded',
      ]);
      expect(h.calls.filter((call) => call.kind === 'initialize')).toHaveLength(2);
      expect(h.calls.every((call) => call.foreground)).toBe(true);
    },
  );

  it('cancels old events when product eligibility ends during a foreground wait', async () => {
    const h = fixture();
    h.imported.resolve();
    h.analytics.setEligible(true);
    await settle();
    h.conversions();
    h.background();
    h.initialized.resolve();
    await settle();
    h.analytics.setEligible(false);
    await settle();
    h.foreground();
    h.analytics.setEligible(true);
    await settle();
    expect(h.mixpanel.track).toHaveBeenCalledExactlyOnceWith('app_opened', expect.any(Object));
    expect(h.tenjin.track).not.toHaveBeenCalled();
  });

  it('does not duplicate initialization or conversions after rapid repeated foreground changes', async () => {
    const h = fixture();
    h.imported.resolve();
    h.analytics.setEligible(true);
    await settle();
    h.conversions();
    h.background();
    h.initialized.resolve();
    await settle();
    h.foreground();
    h.background();
    await settle();
    expect(h.tenjin.track).not.toHaveBeenCalled();
    h.foreground();
    await settle();
    for (let i = 0; i < 5; i++) {
      h.background();
      h.foreground();
      await settle();
    }
    expect(h.tenjin.track.mock.calls.map(([name]) => name)).toEqual([
      'card_saved',
      'visit_recorded',
    ]);
    expect(h.mixpanel.track.mock.calls.map(([name]) => name)).toEqual([
      'app_opened',
      'card_saved',
      'visit_recorded',
    ]);
    expect(h.calls.filter((call) => call.kind === 'initialize')).toHaveLength(2);
    expect(h.calls.every((call) => call.foreground)).toBe(true);
  });

  it('does not turn an SDK failure into a retry loop or block the other provider', async () => {
    const h = fixture(true);
    h.imported.resolve();
    h.initialized.resolve();
    h.analytics.setEligible(true);
    h.conversions();
    await settle();
    await settle();
    expect(h.mixpanelFactory).toHaveBeenCalledOnce();
    expect(h.mixpanel.track).not.toHaveBeenCalled();
    expect(h.tenjin.track.mock.calls.map(([name]) => name)).toEqual([
      'card_saved',
      'visit_recorded',
    ]);
  });

  it('continues rejecting new events generated in background', async () => {
    const h = fixture();
    h.imported.resolve();
    h.initialized.resolve();
    h.analytics.setEligible(true);
    await settle();
    h.background();
    h.conversions();
    h.foreground();
    await settle();
    expect(h.mixpanel.track).toHaveBeenCalledExactlyOnceWith('app_opened', expect.any(Object));
    expect(h.tenjin.track).not.toHaveBeenCalled();
  });

  it.each([false, true])(
    'keeps only the new entry event when an old import settles (background=%s)',
    async (background) => {
      const h = fixture();
      h.analytics.setEligible(true);
      await settle();
      h.conversions();
      h.analytics.setEligible(false);
      h.analytics.setEligible(true);
      h.analytics.track({ name: 'card_saved', saveOrigin: 'extraction' });
      if (background) h.background();
      h.imported.resolve();
      h.initialized.resolve();
      await settle();
      if (background) {
        expect(h.calls).toHaveLength(0);
        h.foreground();
        await settle();
      }
      expect(h.mixpanel.track.mock.calls.map(([name]) => name)).toEqual([
        'app_opened',
        'card_saved',
      ]);
      expect(h.mixpanel.track).toHaveBeenCalledWith(
        'card_saved',
        expect.objectContaining({ save_origin: 'extraction' }),
      );
      expect(h.tenjin.track.mock.calls.map(([name]) => name)).toEqual(['card_saved']);
      expect(h.calls.filter((call) => call.kind === 'initialize')).toHaveLength(2);
    },
  );
});
