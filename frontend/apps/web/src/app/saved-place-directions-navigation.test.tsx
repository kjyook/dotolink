import { describe, expect, it, vi } from 'vitest';
vi.mock('next/navigation', () => ({ usePathname: vi.fn() }));
vi.mock('../features/auth', () => ({ useAuth: vi.fn() }));
import { createSavedPlaceDirectionsNavigation } from './saved-place-directions-navigation';
import { createSavedPlaceWalkingRouteWebRuntime } from '../features/map/saved-place-walking-route-runtime';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';
const cardId = '10000000-0000-4000-8000-000000000149';
const other = '10000000-0000-4000-8000-000000000150';
function setup() {
  const context = {
    pathname: `/archive/${cardId}`,
    principalEpoch: 7 as number | null,
    foreground: true,
  };
  const navigation = createSavedPlaceDirectionsNavigation(() => context);
  const request = vi.fn<Parameters<typeof createSavedPlaceWalkingRouteWebRuntime>[0]['request']>(
    async () => ({ kind: 'auth-handoff' }),
  );
  const location = vi.fn((success: PositionCallback) =>
    success({
      timestamp: 1000,
      coords: { latitude: 37.5665, longitude: 126.978, accuracy: 10 },
    } as GeolocationPosition),
  );
  const runtime = createSavedPlaceWalkingRouteWebRuntime({
    request,
    geolocation: { getCurrentPosition: location },
    storage: { getItem: () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION, setItem: vi.fn() },
    now: () => 1000,
  });
  const consume = () => {
    const intent = navigation.snapshot();
    if (intent) {
      const id = navigation.take(intent.generation);
      if (id) runtime.requestRoute(id);
    }
  };
  return { context, navigation, runtime, request, location, consume };
}
const flush = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
describe('app-owned detail directions handoff', () => {
  it('survives intentional source teardown before a late map mount and consumes before synchronous re-entry', async () => {
    const s = setup();
    const generation = s.navigation.admit(cardId, 7, s.context.pathname);
    s.context.pathname = '/'; // Source lease ends; app root still owns the accepted generation.
    s.navigation.contextChanged();
    s.navigation.subscribe(s.consume); // Re-enter take synchronously during publication.
    s.consume();
    s.consume();
    s.consume();
    await flush();
    expect(generation).toBe(1);
    expect(s.location).toHaveBeenCalledOnce();
    expect(s.request).toHaveBeenCalledOnce();
    expect(s.request.mock.calls[0]?.[0]).toBe(cardId);
    expect(s.navigation.snapshot()).toEqual({ generation: 1, cardId, consumed: true });
    s.runtime.dispose();
  });
  it.each([
    'other-exit',
    'cancel',
    'root-unmount',
    'map-unmount',
    'principal-change',
    'auth-unavailable',
    'hidden',
  ])('%s purges pending before location/POST and recovery cannot replay', async (reason) => {
    const s = setup();
    s.navigation.admit(cardId, 7, s.context.pathname);
    if (reason === 'other-exit') s.context.pathname = '/me';
    else if (reason === 'principal-change') s.context.principalEpoch = 8;
    else if (reason === 'auth-unavailable') s.context.principalEpoch = null;
    else if (reason === 'hidden') s.context.foreground = false;
    else s.navigation.clear();
    s.navigation.contextChanged();
    Object.assign(s.context, { pathname: '/', principalEpoch: 7, foreground: true });
    s.navigation.contextChanged();
    s.consume();
    await flush();
    expect(s.navigation.snapshot()).toBeNull();
    expect(s.location).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
    s.runtime.dispose();
  });
  it('rejects stale source/principal and never revives consumed generations on Back/Forward/direct map', async () => {
    const s = setup();
    expect(s.navigation.admit(cardId, 6, s.context.pathname)).toBeNull();
    expect(s.navigation.admit(cardId, 7, '/archive/stale')).toBeNull();
    expect(s.navigation.admit('bad-id', 7, s.context.pathname)).toBeNull();
    s.navigation.admit(cardId, 7, s.context.pathname);
    s.context.pathname = '/';
    s.consume();
    await flush();
    s.context.pathname = `/archive/${other}`;
    s.navigation.contextChanged();
    s.context.pathname = '/';
    s.navigation.contextChanged();
    s.consume();
    expect(s.location).toHaveBeenCalledOnce();
    expect(s.request).toHaveBeenCalledOnce();
    const freshDocument = createSavedPlaceDirectionsNavigation(() => s.context);
    expect(freshDocument.snapshot()).toBeNull();
    s.runtime.dispose();
  });
  it('a new explicit same/new card click has a fresh monotonic generation and exactly one route start', async () => {
    const s = setup();
    s.context.pathname = '/';
    for (const id of [cardId, cardId, other]) {
      s.navigation.admit(id, 7, '/');
      s.consume();
      s.consume();
      await flush();
    }
    expect(s.navigation.snapshot()?.generation).toBe(3);
    expect(s.location).toHaveBeenCalledTimes(3);
    expect(s.request).toHaveBeenCalledTimes(3);
    s.runtime.dispose();
  });
});
