import { describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
  type SavedPlaceWalkingRouteResponse,
} from '@pinpop/shared/saved-place-walking-route';

import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
  createSavedPlaceWalkingRouteWebRuntime,
  type SavedPlaceWalkingRouteWebRequestResult,
} from './saved-place-walking-route-runtime';

// Repository-fixed synthetic non-user fixtures; never captured from runtime or a provider.
const SYNTHETIC_NON_USER_CARD_A = '20000000-0000-4000-8000-000000000239';
const SYNTHETIC_NON_USER_CARD_B = '20000000-0000-4000-8000-000000000240';
const SYNTHETIC_NON_USER_NOW_MS = 1_800_000_000_000;

const SYNTHETIC_NON_USER_RESPONSE: SavedPlaceWalkingRouteResponse = Object.freeze({
  schemaVersion: 'pinpop-saved-place-walking-route.v2',
  route: Object.freeze({
    mode: 'WALK',
    distanceMeters: 1_450,
    durationSeconds: 1_020,
    geometry: Object.freeze({
      type: 'LineString',
      coordinates: Object.freeze([
        Object.freeze([126.978, 37.5665] as const),
        Object.freeze([127.01, 37.57] as const),
      ]),
    }),
    provider: 'KAKAO_MAP',
    attribution: Object.freeze({ displayText: '카카오맵 제공' }),
  }),
});

function syntheticNonUserPosition(
  longitude = 126.978,
  latitude = 37.5665,
  accuracy = 10,
  timestamp = SYNTHETIC_NON_USER_NOW_MS,
): GeolocationPosition {
  return {
    coords: {
      accuracy,
      altitude: null,
      altitudeAccuracy: null,
      heading: null,
      latitude,
      longitude,
      speed: null,
      toJSON: () => ({}),
    },
    timestamp,
    toJSON: () => ({}),
  };
}

function memoryStorage(initial?: Readonly<Record<string, string>>) {
  const values = new Map(Object.entries(initial ?? {}));
  return {
    getItem: vi.fn((key: string) => values.get(key) ?? null),
    setItem: vi.fn((key: string, value: string) => values.set(key, value)),
  };
}

function harness(
  request: (
    cardId: string,
    origin: { longitude: number; latitude: number },
    signal?: AbortSignal,
  ) => Promise<SavedPlaceWalkingRouteWebRequestResult>,
  storage = memoryStorage(),
) {
  let accept: PositionCallback | null = null;
  let reject: PositionErrorCallback | null | undefined = null;
  const geolocation = {
    getCurrentPosition: vi.fn((success: PositionCallback, error?: PositionErrorCallback | null) => {
      accept = success;
      reject = error;
    }),
  };
  const runtime = createSavedPlaceWalkingRouteWebRuntime({
    request,
    storage,
    geolocation,
    now: () => SYNTHETIC_NON_USER_NOW_MS,
    maximumPositionAgeMs: 30_000,
    maximumPositionAccuracyMeters: 100,
  });
  return {
    runtime,
    storage,
    geolocation,
    accept: (value = syntheticNonUserPosition()) => (accept as PositionCallback | null)?.(value),
    reject: (value: GeolocationPositionError) => reject?.(value),
  };
}

describe('saved-place walking-route Web runtime', () => {
  it('does not read location or call the API before first-use disclosure confirmation', () => {
    const request = vi.fn(
      async () => ({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE }) as const,
    );
    const { runtime, geolocation } = harness(request);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    expect(runtime.snapshot()).toMatchObject({ disclosureOpen: true, route: { phase: 'IDLE' } });
    expect(geolocation.getCurrentPosition).not.toHaveBeenCalled();
    expect(request).not.toHaveBeenCalled();

    runtime.cancelDisclosure();
    expect(runtime.snapshot().disclosureOpen).toBe(false);
    expect(geolocation.getCurrentPosition).not.toHaveBeenCalled();
  });

  it('persists only the disclosure version, then acquires one fix and renders the result in memory', async () => {
    const request = vi.fn(
      async () => ({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE }) as const,
    );
    const storage = memoryStorage();
    const { runtime, geolocation, accept } = harness(request, storage);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    runtime.confirmDisclosure();
    expect(storage.setItem).toHaveBeenCalledWith(
      SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
      SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    );
    expect(geolocation.getCurrentPosition).toHaveBeenCalledTimes(1);
    expect(runtime.snapshot().route.phase).toBe('ACQUIRING');

    accept();
    expect(runtime.snapshot().route).toMatchObject({
      phase: 'REQUESTING',
      squirrelVisible: true,
      routeVisible: false,
    });
    await vi.waitFor(() => expect(runtime.snapshot().route.phase).toBe('READY'));
    expect(runtime.snapshot().route).toMatchObject({
      squirrelVisible: true,
      routeVisible: true,
      response: SYNTHETIC_NON_USER_RESPONSE,
    });
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('reuses the version marker after relaunch and reopens disclosure after a version mismatch', () => {
    const request = vi.fn(
      () => new Promise<SavedPlaceWalkingRouteWebRequestResult>(() => undefined),
    );
    const accepted = memoryStorage({
      [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
        SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    });
    const first = harness(request, accepted);
    first.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    expect(first.runtime.snapshot().disclosureOpen).toBe(false);
    expect(first.geolocation.getCurrentPosition).toHaveBeenCalledTimes(1);

    const outdated = memoryStorage({
      [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
        'pinpop-saved-place-walking-route-disclosure.v1',
    });
    const second = harness(request, outdated);
    second.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    expect(second.runtime.snapshot().disclosureOpen).toBe(true);
    expect(second.geolocation.getCurrentPosition).not.toHaveBeenCalled();
  });

  it('keeps geolocation and API at zero when disclosure storage fails', () => {
    const request = vi.fn(
      async () => ({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE }) as const,
    );
    const storage = {
      getItem: vi.fn(() => null),
      setItem: vi.fn(() => {
        throw new Error('storage unavailable');
      }),
    };
    const { runtime, geolocation } = harness(request, storage);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    runtime.confirmDisclosure();
    expect(runtime.snapshot()).toMatchObject({
      disclosureOpen: true,
      disclosureStorageFailed: true,
      route: { phase: 'IDLE' },
    });
    expect(geolocation.getCurrentPosition).not.toHaveBeenCalled();
    expect(request).not.toHaveBeenCalled();
  });

  it.each([
    ['stale', syntheticNonUserPosition(126.978, 37.5665, 10, SYNTHETIC_NON_USER_NOW_MS - 30_001)],
    ['inaccurate', syntheticNonUserPosition(126.978, 37.5665, 101)],
    ['out-of-range', syntheticNonUserPosition(181, 37.5665, 10)],
  ] as const)(
    'rejects a %s fix before the API and keeps explicit retry available',
    (_label, fix) => {
      const request = vi.fn(
        async () => ({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE }) as const,
      );
      const storage = memoryStorage({
        [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
      });
      const { runtime, accept } = harness(request, storage);

      runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
      accept(fix);

      expect(runtime.snapshot().route).toMatchObject({
        phase: 'LOCAL_FAILURE',
        origin: null,
        response: null,
        failure: { kind: 'LOCAL', reason: 'POSITION_INVALID' },
        canRetry: true,
        squirrelVisible: false,
        routeVisible: false,
      });
      expect(request).not.toHaveBeenCalled();
    },
  );

  it('turns a synchronous browser geolocation failure into retryable unavailable state', () => {
    const request = vi.fn(
      async () => ({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE }) as const,
    );
    const runtime = createSavedPlaceWalkingRouteWebRuntime({
      request,
      storage: memoryStorage({
        [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
      }),
      geolocation: {
        getCurrentPosition: vi.fn(() => {
          throw new Error('synthetic geolocation unavailable');
        }),
      },
      now: () => SYNTHETIC_NON_USER_NOW_MS,
    });

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);

    expect(runtime.snapshot().route).toMatchObject({
      phase: 'LOCAL_FAILURE',
      failure: { kind: 'LOCAL', reason: 'POSITION_UNAVAILABLE' },
      canRetry: true,
    });
    expect(request).not.toHaveBeenCalled();
  });

  it('purges origin, geometry and squirrel for typed not-enabled without offering retry', async () => {
    const storage = memoryStorage({
      [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
        SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    });
    const request = vi.fn(
      async () =>
        ({
          kind: 'feature-problem',
          problem: {
            type: 'https://pinpop.example/problems/saved-place-walking-route',
            title: 'Saved place walking route request failed',
            status: 503,
            code: 'WALKING_ROUTE_NOT_ENABLED',
            retryable: false,
          },
        }) as const,
    );
    const { runtime, accept } = harness(request, storage);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    accept();
    await vi.waitFor(() => expect(runtime.snapshot().route.phase).toBe('UNAVAILABLE'));
    expect(runtime.snapshot().route).toMatchObject({
      cardId: null,
      origin: null,
      response: null,
      canRetry: false,
      squirrelVisible: false,
      routeVisible: false,
    });
  });

  it('purges provider quota 429 without allowing an immediate retry', async () => {
    const storage = memoryStorage({
      [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
        SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    });
    const request = vi.fn(
      async () =>
        ({
          kind: 'feature-problem',
          problem: {
            type: 'https://pinpop.example/problems/saved-place-walking-route',
            title: 'Saved place walking route request failed',
            status: 429,
            code: 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED',
            retryable: false,
          },
        }) as const,
    );
    const { runtime, accept } = harness(request, storage);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    accept();
    await vi.waitFor(() => expect(runtime.snapshot().route.phase).toBe('PROVIDER_FAILURE'));
    expect(runtime.snapshot().route).toMatchObject({
      cardId: null,
      origin: null,
      response: null,
      canRetry: false,
      squirrelVisible: false,
      routeVisible: false,
      failure: { kind: 'PROVIDER', code: 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED' },
    });
    runtime.retry();
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('aborts and fences late completions on clear and destination change', async () => {
    let complete: ((value: SavedPlaceWalkingRouteWebRequestResult) => void) | null = null;
    const request = vi.fn(
      () =>
        new Promise<SavedPlaceWalkingRouteWebRequestResult>((resolve) => {
          complete = resolve;
        }),
    );
    const storage = memoryStorage({
      [SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY]:
        SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    });
    const { runtime, accept } = harness(request, storage);

    runtime.requestRoute(SYNTHETIC_NON_USER_CARD_A);
    accept();
    const firstGeneration = runtime.snapshot().route.generation;
    runtime.destinationChanged(SYNTHETIC_NON_USER_CARD_B);
    expect(runtime.snapshot().route).toMatchObject({ phase: 'IDLE', origin: null, response: null });

    (complete as unknown as (value: SavedPlaceWalkingRouteWebRequestResult) => void)({
      kind: 'success',
      response: SYNTHETIC_NON_USER_RESPONSE,
    });
    await Promise.resolve();
    expect(runtime.snapshot().route.phase).toBe('IDLE');
    expect(runtime.snapshot().route.generation).toBeGreaterThan(firstGeneration);
  });
});
