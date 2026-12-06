import { describe, expect, it, vi } from 'vitest';
import { createNativeSavedPlaceDirectionsNavigation } from './saved-place-directions-navigation';
import { NativeSavedPlaceCardDetailController } from '../features/saved-place-card-detail/saved-place-card-detail-controller';
import { createNativeSavedPlaceWalkingRouteRuntime } from '../features/map/saved-place-walking-route-runtime';
import { createSavedPlaceCardDetailR26Fixtures } from '@pinpop/shared/saved-place-card-detail-client';
import { parseSavedPlaceCardDetailV2Response } from '@pinpop/shared/saved-place-card-query';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';
const cardId = '10000000-0000-4000-8000-000000000149';
const flush = async () => {
  for (let i = 0; i < 20; i++) await Promise.resolve();
};
async function setup(route: string = 'archive', enabled = true) {
  const context = { route, principalEpoch: 7 as number | null, foreground: true, rootActive: true };
  const navigation = createNativeSavedPlaceDirectionsNavigation(() => context);
  const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
  raw.card.id = cardId;
  const response = parseSavedPlaceCardDetailV2Response(raw);
  const detail = new NativeSavedPlaceCardDetailController(7, cardId, {
    request: vi.fn(
      async () => ({ kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response } }) as const,
    ),
    recoverAuth: vi.fn(async () => 'failed' as const),
    confirmSession: vi.fn(async () => 'failed' as const),
    handoffAuth: vi.fn(),
    openExternal: vi.fn(),
    now: () => 1000,
    setTimeout: globalThis.setTimeout,
    clearTimeout: globalThis.clearTimeout,
    onBackToArchive: vi.fn(),
    onPrincipalUnavailable: vi.fn(),
  });
  detail.start(7);
  await flush();
  const source = { mounted: true, visible: true };
  const presentation = detail.snapshot();
  const click = () => {
    if (
      !source.mounted ||
      !source.visible ||
      context.principalEpoch !== presentation.principalEpoch
    )
      return null;
    const id = detail.directions(presentation);
    return id === null ? null : navigation.admit(id, presentation.principalEpoch);
  };
  const origin = {
    acquire: vi.fn(
      async () =>
        ({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } }) as const,
    ),
  };
  const request = vi.fn(
    async (_cardId: string, _origin: unknown, _signal: AbortSignal) =>
      ({ kind: 'auth-handoff' }) as const,
  );
  const preference = { isEnabled: () => enabled, subscribe: () => () => undefined };
  const runtime = createNativeSavedPlaceWalkingRouteRuntime({
    request,
    origin,
    locationUsage: preference,
    currentPrincipalEpoch: () =>
      context.foreground && context.rootActive ? context.principalEpoch : null,
    storage: {
      getItem: vi.fn(async () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION),
      setItem: vi.fn(),
    },
  });
  const consume = () => {
    const intent = navigation.snapshot();
    if (intent) {
      const id = navigation.take(intent.generation);
      if (id) runtime.requestRoute(id);
    }
  };
  const dispose = () => {
    detail.dispose();
    runtime.dispose();
    navigation.clear();
  };
  return { context, navigation, detail, source, click, runtime, origin, request, consume, dispose };
}
describe('Native production detail + app handoff + walking runtime ports (platform-independent synthetic ports)', () => {
  for (const platform of ['ios', 'android'])
    for (const route of ['archive', 'me', 'map']) {
      it(`${platform} ${route} transfers once despite source close before late map consumption`, async () => {
        const s = await setup(route);
        expect(s.click()).toBe(1);
        expect(s.click()).toBeNull();
        s.source.mounted = false;
        s.detail.dispose();
        s.context.route = 'map';
        s.navigation.contextChanged();
        s.consume();
        s.consume();
        await flush();
        expect(s.origin.acquire).toHaveBeenCalledOnce();
        expect(s.request).toHaveBeenCalledOnce();
        expect(s.request.mock.calls[0]?.[0]).toBe(cardId);
        s.dispose();
      });
    }
  it.each(['hidden-source', 'source-unmount', 'principal-change-before'])(
    '%s rejects source admission with zero location/POST',
    async (reason) => {
      const s = await setup();
      if (reason === 'hidden-source') s.source.visible = false;
      else if (reason === 'source-unmount') s.source.mounted = false;
      else s.context.principalEpoch = 8;
      expect(s.click()).toBeNull();
      s.context.route = 'map';
      s.consume();
      await flush();
      expect(s.origin.acquire).not.toHaveBeenCalled();
      expect(s.request).not.toHaveBeenCalled();
      s.dispose();
    },
  );
  it.each([
    'exit',
    'cancel',
    'root-unmount',
    'map-unmount',
    'principal-change',
    'auth-unavailable',
    'background',
  ])('%s discards the accepted generation and does not replay after recovery', async (reason) => {
    const s = await setup();
    s.click();
    s.source.mounted = false;
    s.detail.dispose();
    if (reason === 'exit') s.context.route = 'queue';
    else if (reason === 'principal-change') s.context.principalEpoch = 8;
    else if (reason === 'auth-unavailable') s.context.principalEpoch = null;
    else if (reason === 'background') s.context.foreground = false;
    else s.navigation.clear();
    s.navigation.contextChanged();
    Object.assign(s.context, { route: 'map', principalEpoch: 7, foreground: true });
    s.navigation.contextChanged();
    s.consume();
    await flush();
    expect(s.origin.acquire).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
    s.dispose();
  });
  it('OFF consumes without a fix/POST and ON alone cannot replay', async () => {
    const s = await setup('archive', false);
    s.click();
    s.context.route = 'map';
    s.consume();
    await flush();
    s.consume();
    await flush();
    expect(s.navigation.snapshot()?.consumed).toBe(true);
    expect(s.origin.acquire).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
    s.dispose();
  });
});
