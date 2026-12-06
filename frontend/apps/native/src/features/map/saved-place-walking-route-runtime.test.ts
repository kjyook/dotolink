import { describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
  type SavedPlaceWalkingRouteResponse,
} from '@pinpop/shared/saved-place-walking-route';

import {
  NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
  createNativeSavedPlaceWalkingRouteRuntime,
  type NativeSavedPlaceWalkingRouteRequestResult,
} from './saved-place-walking-route-runtime';
import type { SavedPlaceWalkingRoutePosition } from '@pinpop/shared/saved-place-walking-route';

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const SYNTHETIC_NON_USER_POSITION = { longitude: 126.978, latitude: 37.5665 } as const;
const SYNTHETIC_NON_USER_RESPONSE: SavedPlaceWalkingRouteResponse = Object.freeze({
  schemaVersion: 'pinpop-saved-place-walking-route.v2',
  route: Object.freeze({
    mode: 'WALK',
    distanceMeters: 1_420,
    durationSeconds: 1_020,
    geometry: Object.freeze({
      type: 'LineString',
      coordinates: Object.freeze([
        Object.freeze([126.978, 37.5665] as const),
        Object.freeze([126.984, 37.571] as const),
      ]),
    }),
    provider: 'KAKAO_MAP',
    attribution: Object.freeze({ displayText: '카카오맵 제공' }),
  }),
});

async function flush(): Promise<void> {
  for (let index = 0; index < 12; index += 1) await Promise.resolve();
}

function memoryStorage(initial?: string) {
  const values = new Map<string, string>();
  if (initial !== undefined) {
    values.set(NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY, initial);
  }
  return {
    values,
    getItem: vi.fn(async (key: string) => values.get(key) ?? null),
    setItem: vi.fn(async (key: string, value: string) => {
      values.set(key, value);
    }),
  };
}

type WalkingRequester = (
  cardId: string,
  origin: SavedPlaceWalkingRoutePosition,
  signal: AbortSignal,
) => Promise<NativeSavedPlaceWalkingRouteRequestResult>;
type RequestMock = ReturnType<typeof vi.fn<WalkingRequester>>;
type StorageMock = Readonly<{
  values?: Map<string, string>;
  getItem: (key: string) => Promise<string | null>;
  setItem: (key: string, value: string) => Promise<void>;
}>;

function setup(
  options: Readonly<{
    accepted?: boolean;
    request?: RequestMock;
    storage?: StorageMock;
  }> = {},
) {
  const accepted = options.accepted ?? false;
  const request =
    options.request ??
    vi.fn<WalkingRequester>(async () => ({
      kind: 'success',
      response: SYNTHETIC_NON_USER_RESPONSE,
    }));
  const storage =
    options.storage ??
    memoryStorage(accepted ? SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION : undefined);
  const origin = {
    acquire: vi.fn(
      async () => ({ kind: 'success', position: SYNTHETIC_NON_USER_POSITION }) as const,
    ),
  };
  const runtime = createNativeSavedPlaceWalkingRouteRuntime({ storage, origin, request });
  return { runtime, storage, origin, request };
}

describe('Native saved-place walking-route runtime', () => {
  it('observes an admitted direct request once, without observing detail requests or disclosure confirmation', async () => {
    const subject = setup();
    const observed = vi.fn();
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID, observed);
    expect(observed).toHaveBeenCalledExactlyOnceWith();
    await flush();
    subject.runtime.confirmDisclosure();
    await flush();
    expect(observed).toHaveBeenCalledOnce();
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    expect(observed).toHaveBeenCalledOnce();
    subject.runtime.dispose();
  });

  it('does not observe disposed, location-disabled or stale-principal requests', () => {
    for (const blocked of ['disposed', 'location-disabled', 'stale-principal']) {
      const observed = vi.fn();
      const storage = memoryStorage();
      const runtime = createNativeSavedPlaceWalkingRouteRuntime({
        storage,
        origin: { acquire: vi.fn() },
        request: vi.fn(),
        locationUsage: { isEnabled: () => blocked !== 'location-disabled', subscribe: () => () => {} },
        currentPrincipalEpoch: () => blocked === 'stale-principal' ? null : 1,
      });
      if (blocked === 'disposed') runtime.dispose();
      runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID, observed);
      expect(observed).not.toHaveBeenCalled();
      expect(storage.getItem).not.toHaveBeenCalled();
      runtime.dispose();
    }
  });

  it('keeps an admitted route request working when its observer throws', async () => {
    const subject = setup();
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID, () => { throw new Error('Synthetic observer failure'); });
    await flush();
    expect(subject.runtime.snapshot().disclosureOpen).toBe(true);
    expect(subject.storage.getItem).toHaveBeenCalledOnce();
    subject.runtime.dispose();
  });

  it('keeps first-use cancel before location/API and reuses the persisted version after restart', async () => {
    const first = setup();
    first.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    expect(first.origin.acquire).not.toHaveBeenCalled();
    await flush();
    expect(first.runtime.snapshot()).toMatchObject({
      disclosureOpen: true,
      disclosureStorageFailed: false,
      route: { phase: 'IDLE' },
    });
    first.runtime.cancelDisclosure();
    expect(first.origin.acquire).not.toHaveBeenCalled();
    expect(first.request).not.toHaveBeenCalled();

    first.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    first.runtime.confirmDisclosure();
    await flush();
    expect(first.storage.setItem).toHaveBeenCalledWith(
      NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
      SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
    );
    expect(first.origin.acquire).toHaveBeenCalledOnce();
    expect(first.request).toHaveBeenCalledOnce();
    expect(first.runtime.snapshot().route).toMatchObject({
      phase: 'READY',
      origin: SYNTHETIC_NON_USER_POSITION,
      response: SYNTHETIC_NON_USER_RESPONSE,
      squirrelVisible: true,
      routeVisible: true,
    });

    const second = setup({ storage: first.storage });
    second.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    expect(second.runtime.snapshot().disclosureOpen).toBe(false);
    expect(second.origin.acquire).toHaveBeenCalledOnce();
  });

  it('shows a changed version again and performs no location/API when marker storage fails', async () => {
    const changed = setup({
      storage: memoryStorage('pinpop-saved-place-walking-route-disclosure.v1'),
    });
    changed.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    expect(changed.runtime.snapshot().disclosureOpen).toBe(true);

    const storage = {
      getItem: vi.fn(async () => {
        throw new Error('unavailable');
      }),
      setItem: vi.fn(async () => {
        throw new Error('unavailable');
      }),
    };
    const failed = setup({ storage });
    failed.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    expect(failed.runtime.snapshot()).toMatchObject({
      disclosureOpen: true,
      disclosureStorageFailed: true,
    });
    failed.runtime.confirmDisclosure();
    await flush();
    expect(failed.runtime.snapshot().disclosureStorageFailed).toBe(true);
    expect(failed.origin.acquire).not.toHaveBeenCalled();
    expect(failed.request).not.toHaveBeenCalled();
  });

  it('uses one accepted fix and one sole POST without any readiness request', async () => {
    const subject = setup({ accepted: true });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.origin.acquire).toHaveBeenCalledOnce();
    expect(subject.request).toHaveBeenCalledOnce();
    expect(subject.request).toHaveBeenCalledWith(
      SYNTHETIC_NON_USER_CARD_ID,
      SYNTHETIC_NON_USER_POSITION,
      expect.any(AbortSignal),
    );
  });

  it('keeps an origin rejection distinct from a route request failure', async () => {
    const subject = setup({ accepted: true });
    subject.origin.acquire.mockRejectedValueOnce(new Error('synthetic location failure'));
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.request).not.toHaveBeenCalled();
    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'LOCAL_FAILURE',
      origin: null,
      response: null,
      failure: { kind: 'LOCAL', reason: 'POSITION_UNAVAILABLE' },
      canRetry: true,
    });
  });

  it.each(['rejected', 'thrown'] as const)(
    'does not label a %s route request as a location failure',
    async (failure) => {
      const request = vi.fn<WalkingRequester>(() => {
        if (failure === 'thrown') throw new Error('synthetic request failure');
        return Promise.reject(new Error('synthetic request failure'));
      });
      const subject = setup({ accepted: true, request });
      subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
      await flush();

      expect(subject.origin.acquire).toHaveBeenCalledOnce();
      expect(request).toHaveBeenCalledOnce();
      expect(subject.runtime.snapshot().route).toMatchObject({
        phase: 'LOCAL_FAILURE',
        cardId: null,
        origin: null,
        response: null,
        failure: { kind: 'LOCAL', reason: 'INVALID_RESPONSE' },
        canRetry: false,
        squirrelVisible: false,
        routeVisible: false,
      });
      subject.runtime.retry();
      expect(request).toHaveBeenCalledOnce();
    },
  );

  it('purges a malformed route response instead of leaving the request pending', async () => {
    const request = vi.fn<WalkingRequester>(async () => ({
      kind: 'success',
      response: null as unknown as SavedPlaceWalkingRouteResponse,
    }));
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'LOCAL_FAILURE',
      cardId: null,
      origin: null,
      response: null,
      failure: { kind: 'LOCAL', reason: 'INVALID_RESPONSE' },
      canRetry: false,
    });
  });

  it('retries a typed network failure with a fresh origin after transport recovery', async () => {
    const request = vi
      .fn<WalkingRequester>()
      .mockResolvedValueOnce({ kind: 'local-failure', reason: 'NETWORK', retryable: true })
      .mockResolvedValueOnce({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE });
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'LOCAL_FAILURE',
      origin: null,
      response: null,
      failure: { kind: 'LOCAL', reason: 'NETWORK' },
      canRetry: true,
    });
    subject.runtime.retry();
    await flush();
    expect(subject.origin.acquire).toHaveBeenCalledTimes(2);
    expect(request).toHaveBeenCalledTimes(2);
    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'READY',
      response: SYNTHETIC_NON_USER_RESPONSE,
      squirrelVisible: true,
      routeVisible: true,
    });
    expect(subject.runtime.snapshot().disclosureOpen).toBe(false);
  });

  it('maps not-enabled to a non-retryable unavailable state and purges route-owned data', async () => {
    const request = vi.fn<WalkingRequester>(
      async (): Promise<NativeSavedPlaceWalkingRouteRequestResult> => ({
        kind: 'feature-problem',
        problem: {
          type: 'https://pinpop.example/problems/saved-place-walking-route',
          title: 'Saved place walking route request failed',
          status: 503,
          code: 'WALKING_ROUTE_NOT_ENABLED',
          retryable: false,
        },
      }),
    );
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.runtime.snapshot().route).toEqual(
      expect.objectContaining({
        phase: 'UNAVAILABLE',
        cardId: null,
        origin: null,
        response: null,
        canRetry: false,
        squirrelVisible: false,
        routeVisible: false,
      }),
    );
    subject.runtime.retry();
    expect(request).toHaveBeenCalledOnce();
    subject.runtime.destinationChanged('20000000-0000-4000-8000-000000000241');
    expect(subject.runtime.snapshot().route.phase).toBe('IDLE');
  });

  it('purges provider quota 429 without allowing an immediate retry', async () => {
    const request = vi.fn<WalkingRequester>(async () => ({
      kind: 'feature-problem',
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 429,
        code: 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED',
        retryable: false,
      },
    }));
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'PROVIDER_FAILURE',
      cardId: null,
      origin: null,
      response: null,
      canRetry: false,
      squirrelVisible: false,
      routeVisible: false,
      failure: { kind: 'PROVIDER', code: 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED' },
    });
    subject.runtime.retry();
    expect(request).toHaveBeenCalledOnce();
  });

  it('clears a purged auth-handoff status when another destination is selected', async () => {
    const request = vi.fn<WalkingRequester>(async () => ({ kind: 'auth-handoff' }));
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'AUTH_HANDOFF',
      cardId: null,
      origin: null,
    });
    subject.runtime.destinationChanged('20000000-0000-4000-8000-000000000241');
    expect(subject.runtime.snapshot().route.phase).toBe('IDLE');
  });

  it.each(['native-background', 'logout', 'principal-change', 'unmount'] as const)(
    'aborts and discards a late response after %s cleanup',
    async (reason) => {
      let complete!: (value: NativeSavedPlaceWalkingRouteRequestResult) => void;
      const request = vi.fn<WalkingRequester>(
        () =>
          new Promise<NativeSavedPlaceWalkingRouteRequestResult>((resolve) => {
            complete = resolve;
          }),
      );
      const subject = setup({ accepted: true, request });
      subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
      await flush();
      const signal = request.mock.calls[0]![2];
      expect(subject.runtime.snapshot().route.phase).toBe('REQUESTING');

      if (reason === 'unmount') subject.runtime.dispose();
      else subject.runtime.clear(reason);
      expect(signal.aborted).toBe(true);
      complete({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE });
      await flush();
      expect(subject.runtime.snapshot().route).toMatchObject({
        phase: 'IDLE',
        origin: null,
        response: null,
      });
    },
  );

  it('ignores a route request rejection after cleanup', async () => {
    let rejectRequest!: (reason: Error) => void;
    const request = vi.fn<WalkingRequester>(
      () =>
        new Promise<NativeSavedPlaceWalkingRouteRequestResult>((_resolve, reject) => {
          rejectRequest = reject;
        }),
    );
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();

    subject.runtime.clear('native-background');
    rejectRequest(new Error('late synthetic transport failure'));
    await flush();

    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'IDLE',
      origin: null,
      response: null,
      failure: null,
    });
  });

  it('keeps an in-flight request alive after an early render failure and purges once ready', async () => {
    let complete!: (value: NativeSavedPlaceWalkingRouteRequestResult) => void;
    const request = vi.fn<WalkingRequester>(
      () =>
        new Promise<NativeSavedPlaceWalkingRouteRequestResult>((resolve) => {
          complete = resolve;
        }),
    );
    const subject = setup({ accepted: true, request });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    const generation = subject.runtime.snapshot().route.generation;
    const signal = request.mock.calls[0]![2];
    expect(subject.runtime.snapshot().route.phase).toBe('REQUESTING');

    subject.runtime.renderFailed(generation);
    expect(signal.aborted).toBe(false);
    expect(subject.runtime.snapshot().route.phase).toBe('REQUESTING');

    complete({ kind: 'success', response: SYNTHETIC_NON_USER_RESPONSE });
    await flush();
    expect(subject.runtime.snapshot().route.phase).toBe('READY');

    subject.runtime.renderFailed(generation);
    expect(subject.runtime.snapshot().route).toMatchObject({
      phase: 'RENDER_FAILURE',
      cardId: null,
      origin: null,
      response: null,
      squirrelVisible: false,
      routeVisible: false,
    });
    subject.runtime.destinationChanged('20000000-0000-4000-8000-000000000241');
    expect(subject.runtime.snapshot().route.phase).toBe('IDLE');
  });

  it('invalidates an old destination before starting the selected replacement', async () => {
    const subject = setup({ accepted: true });
    subject.runtime.requestRoute(SYNTHETIC_NON_USER_CARD_ID);
    await flush();
    subject.runtime.destinationChanged('20000000-0000-4000-8000-000000000241');
    expect(subject.runtime.snapshot().route).toMatchObject({ phase: 'IDLE', cardId: null });
  });
});
