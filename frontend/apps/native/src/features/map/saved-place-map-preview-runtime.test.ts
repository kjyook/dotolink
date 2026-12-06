import { describe, expect, it, vi } from 'vitest';
import type {
  SavedPlaceMapPreviewV2Item,
  SavedPlaceMapPreviewRequest,
  SavedPlaceMapPreviewV2Response,
} from '@pinpop/shared/saved-place-map-preview';
type SavedPlaceMapPreviewRequestResult =
  | { kind: 'success'; response: SavedPlaceMapPreviewV2Response }
  | { kind: 'failure'; reason: 'HTTP' | 'AUTH' | 'NETWORK' | 'DEADLINE' | 'INVALID_RESPONSE' };

import { createSavedPlaceMapPreviewRuntime } from './saved-place-map-preview-runtime';

function item(index: number, latitude = '37.566500000000000'): SavedPlaceMapPreviewV2Item {
  return {
    cardId: `00000000-0000-4000-8000-${index.toString(16).padStart(12, '0')}`,
    displayName: `저장한 장소 ${index}`,
    displayAddress: index % 2 === 0 ? null : `서울 성동구 가상길 ${index}`,
    longitude: '126.978000000000000',
    latitude,
    libraryCategory: 'CAFE',
    displayCategoryLabel: '카페',
    displayKeywords: index % 2 === 0 ? [] : ['라떼'],
  };
}

function page(
  items: readonly SavedPlaceMapPreviewV2Item[],
  nextCursor: string | null,
): SavedPlaceMapPreviewV2Response {
  return {
    schemaVersion: 'pinpop-saved-place-map-preview.v2',
    items,
    page: { limit: 100, nextCursor },
  };
}

const success = (response: SavedPlaceMapPreviewV2Response): SavedPlaceMapPreviewRequestResult => ({
  kind: 'success',
  response,
});

describe('saved-place map preview Native runtime', () => {
  it.each([0, 99, 100, 101])('publishes %i rows only at the terminal page', async (count) => {
    const rows = Array.from({ length: count }, (_, index) => item(index + 1));
    const states: { phase: string; count: number | null }[] = [];
    const requests: string[] = [];
    const runtime = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => 7,
      request: async (request) => {
        requests.push(request.path);
        await Promise.resolve();
        const offset = request.path.includes('cursor=') ? 100 : 0;
        return success(
          page(rows.slice(offset, offset + 100), count > 100 && offset === 0 ? 'next' : null),
        );
      },
    });
    runtime.subscribe(() =>
      states.push({
        phase: runtime.snapshot().phase,
        count: runtime.snapshot().collection?.orderedCardIds.length ?? null,
      }),
    );
    runtime.start(7);
    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe(count ? 'READY' : 'EMPTY'));
    expect(
      states.filter((state) => state.phase === 'LOADING').every((state) => state.count === null),
    ).toBe(true);
    expect(states.filter((state) => state.count !== null)).toEqual([
      { phase: count ? 'READY' : 'EMPTY', count },
    ]);
    expect(requests).toHaveLength(count > 100 ? 2 : 1);
    runtime.dispose();
  });

  it('bounds an uncooperative whole request and discards its late completion after retry', async () => {
    vi.useFakeTimers();
    try {
      let complete!: (result: SavedPlaceMapPreviewRequestResult) => void;
      let signal: AbortSignal | undefined;
      const request = vi.fn((_request, incoming) => {
        signal = incoming;
        return new Promise<SavedPlaceMapPreviewRequestResult>((resolve) => { complete = resolve; });
      });
      const runtime = createSavedPlaceMapPreviewRuntime({ request, currentAuthenticatedPrincipalEpoch: () => 7 });
      runtime.start(7);
      await vi.advanceTimersByTimeAsync(7999);
      expect(runtime.snapshot().phase).toBe('LOADING');
      expect(signal?.aborted).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      expect(runtime.snapshot().phase).toBe('ERROR');
      expect(runtime.snapshot().collection).toBeNull();
      expect(signal?.aborted).toBe(true);
      const late = complete;
      runtime.retry(7);
      await vi.advanceTimersByTimeAsync(0);
      late(success(page([item(1)], null)));
      await vi.advanceTimersByTimeAsync(0);
      expect(runtime.snapshot().phase).toBe('LOADING');
      complete(success(page([item(2)], null)));
      await vi.advanceTimersByTimeAsync(0);
      expect(runtime.snapshot().collection?.orderedCardIds).toEqual([item(2).cardId]);
      expect(vi.getTimerCount()).toBe(0);
      runtime.dispose();
    } finally { vi.useRealTimers(); }
  });

  it('cancels the page timer immediately on background even if its requester ignores abort', async () => {
    vi.useFakeTimers();
    try {
      const runtime = createSavedPlaceMapPreviewRuntime({
        request: () => new Promise(() => undefined),
        currentAuthenticatedPrincipalEpoch: () => 7,
      });
      runtime.start(7);
      await vi.advanceTimersByTimeAsync(10);
      runtime.clear('native-background');
      await vi.advanceTimersByTimeAsync(0);
      expect(runtime.snapshot().phase).toBe('NO_SESSION');
      expect(vi.getTimerCount()).toBe(0);
      runtime.dispose();
    } finally { vi.useRealTimers(); }
  });

  it('publishes 201 rows once after all 100/100/1 pages complete', async () => {
    const requests: SavedPlaceMapPreviewRequest[] = [];
    const pages = [
      page(
        Array.from({ length: 100 }, (_, index) => item(index + 1)),
        'second',
      ),
      page(
        Array.from({ length: 100 }, (_, index) => item(index + 101)),
        'third',
      ),
      page([item(201, '86.000000000000000')], null),
    ];
    const runtime = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => 7,
      request: vi.fn(async (request): Promise<SavedPlaceMapPreviewRequestResult> => {
        requests.push(request);
        return success(pages.shift() as SavedPlaceMapPreviewV2Response);
      }),
    });
    runtime.start(7);

    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('READY'));
    expect(requests.map((request) => request.path)).toEqual([
      '/api/v2/saved-place-map-pins?includeAddress=true',
      '/api/v2/saved-place-map-pins?cursor=second&includeAddress=true',
      '/api/v2/saved-place-map-pins?cursor=third&includeAddress=true',
    ]);
    expect(runtime.snapshot().collection?.orderedCardIds).toHaveLength(201);
    expect(runtime.snapshot().collection?.mapPinCardIds).toHaveLength(200);
    expect(runtime.snapshot().collection?.accessibleListOnlyCardIds).toEqual([item(201).cardId]);
  });

  it('purges a partial traversal and retries from the bare first page', async () => {
    const paths: string[] = [];
    let attempt = 0;
    const runtime = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => 3,
      request: vi.fn(async (request): Promise<SavedPlaceMapPreviewRequestResult> => {
        paths.push(request.path);
        attempt += 1;
        if (attempt === 1) {
          return success(
            page(
              Array.from({ length: 100 }, (_, index) => item(index + 1)),
              'more',
            ),
          );
        }
        if (attempt === 2) return { kind: 'failure', reason: 'HTTP' };
        return success(page([item(401)], null));
      }),
    });
    runtime.start(3);

    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('ERROR'));
    expect(runtime.snapshot().collection).toBeNull();
    expect(runtime.snapshot().canRetry).toBe(true);
    runtime.retry(3);
    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('READY'));
    expect(paths).toEqual([
      '/api/v2/saved-place-map-pins?includeAddress=true',
      '/api/v2/saved-place-map-pins?cursor=more&includeAddress=true',
      '/api/v2/saved-place-map-pins?includeAddress=true',
    ]);
    expect(runtime.snapshot().collection?.orderedCardIds).toEqual([item(401).cardId]);
  });

  it('clears immediately and discards a late completion across the principal fence', async () => {
    let resolveRequest: ((result: SavedPlaceMapPreviewRequestResult) => void) | null = null;
    let currentPrincipal: number | null = 9;
    const runtime = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => currentPrincipal,
      request: vi.fn(
        () =>
          new Promise<SavedPlaceMapPreviewRequestResult>((resolve) => {
            resolveRequest = resolve;
          }),
      ),
    });
    runtime.start(9);
    expect(runtime.snapshot().phase).toBe('LOADING');

    await Promise.resolve();
    currentPrincipal = null;
    runtime.clear('principal-change');
    expect(runtime.snapshot().phase).toBe('NO_SESSION');
    const completeLateRequest = resolveRequest as unknown as (
      result: SavedPlaceMapPreviewRequestResult,
    ) => void;
    completeLateRequest(success(page([item(1)], null)));
    await Promise.resolve();
    await Promise.resolve();

    expect(runtime.snapshot().phase).toBe('NO_SESSION');
    expect(runtime.snapshot().collection).toBeNull();
  });

  it('keeps an empty terminal response distinct from no-session and error', async () => {
    const runtime = createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => 1,
      request: vi.fn(async () => success(page([], null))),
    });
    runtime.start(1);
    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('EMPTY'));
    expect(runtime.snapshot().collection?.orderedCardIds).toEqual([]);
  });
});


describe('Native v2 traversal identity and private addresses', () => {
  it('fixes user-confirmed mode once across continuation and retry even if the public flag changes', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
    const paths: string[] = [];
    let pageNumber = 0;
    const runtime = createSavedPlaceMapPreviewRuntime({ currentAuthenticatedPrincipalEpoch: () => 7,
      request: async (request) => {
        paths.push(request.path);
        pageNumber++;
        vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'false');
        return pageNumber === 1 ? success(page(Array.from({ length: 100 }, (_, index) => item(index + 1)), 'second')) : { kind: 'failure', reason: 'HTTP' };
      } });
    try {
      runtime.start(7);
      await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('ERROR'));
      expect(runtime.snapshot().collection).toBeNull();
      runtime.retry(7);
      await vi.waitFor(() => expect(paths).toHaveLength(3));
      expect(paths).toEqual([
        '/api/v2/saved-place-map-pins?includeAddress=true&includeUserConfirmed=true',
        '/api/v2/saved-place-map-pins?cursor=second&includeAddress=true&includeUserConfirmed=true',
        '/api/v2/saved-place-map-pins?includeAddress=true&includeUserConfirmed=true',
      ]);
    } finally { runtime.dispose(); vi.unstubAllEnvs(); }
  });

  it.each(['legacy', 'missing', 'bad-address'] as const)('purges staging after a %s continuation, then retries a clean v2 collection', async (invalid) => {
    const paths: string[] = [];
    let requestNumber = 0;
    const invalidPage: unknown = invalid === 'legacy'
      ? { ...page([item(2)], null), schemaVersion: 'pinpop-saved-place-map-preview.v1' }
      : { ...page([item(2)], null), items: [{ ...item(2), displayAddress: invalid === 'missing' ? undefined : '  ' }] };
    const runtime = createSavedPlaceMapPreviewRuntime({ currentAuthenticatedPrincipalEpoch: () => 7,
      request: async (request) => {
        paths.push(request.path); requestNumber++;
        return success(requestNumber === 1 ? page(Array.from({ length: 100 }, (_, index) => item(index + 1)), 'next') : requestNumber === 2
          ? invalidPage as SavedPlaceMapPreviewV2Response : page([item(3), item(4)], null));
      } });
    runtime.start(7);
    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('ERROR'));
    expect(runtime.snapshot().collection).toBeNull();
    runtime.retry(7);
    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('READY'));
    const collection = runtime.snapshot().collection!;
    expect(collection.orderedCardIds).toEqual([item(3).cardId, item(4).cardId]);
    expect(collection.previewByCardId.get(item(3).cardId)?.displayAddress).toBe(item(3).displayAddress);
    expect(collection.previewByCardId.get(item(4).cardId)?.displayAddress).toBeNull();
    expect(collection.geoJson.features.every((feature) => Object.keys(feature.properties).length === 1 && !('displayAddress' in feature.properties))).toBe(true);
    expect(paths[2]).toBe('/api/v2/saved-place-map-pins?includeAddress=true');
    runtime.dispose();
  });
});
