import { describe, expect, it, vi } from 'vitest';
import type {
  SavedPlaceMapPreviewItem,
  SavedPlaceMapPreviewRequest,
  SavedPlaceMapPreviewResponse,
} from '@pinpop/shared/saved-place-map-preview';
import type { SavedPlaceMapPreviewRequestResult } from '../auth';

import { createSavedPlaceMapPreviewRuntime } from './saved-place-map-preview-runtime';

function item(index: number, latitude = '37.566500000000000'): SavedPlaceMapPreviewItem {
  return {
    cardId: `00000000-0000-4000-8000-${index.toString(16).padStart(12, '0')}`,
    displayName: `저장한 장소 ${index}`,
    longitude: '126.978000000000000',
    latitude,
    libraryCategory: 'CAFE',
    displayCategoryLabel: '카페',
    displayKeywords: index % 2 === 0 ? [] : ['라떼'],
  };
}

function page(
  items: readonly SavedPlaceMapPreviewItem[],
  nextCursor: string | null,
): SavedPlaceMapPreviewResponse {
  return {
    schemaVersion: 'pinpop-saved-place-map-preview.v1',
    items,
    page: { limit: 100, nextCursor },
  };
}

const success = (response: SavedPlaceMapPreviewResponse): SavedPlaceMapPreviewRequestResult => ({
  kind: 'success',
  response,
});

describe('saved-place map preview Web runtime', () => {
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
        return success(pages.shift() as SavedPlaceMapPreviewResponse);
      }),
    });
    runtime.start(7);

    await vi.waitFor(() => expect(runtime.snapshot().phase).toBe('READY'));
    expect(requests.map((request) => request.path)).toEqual([
      '/api/v2/saved-place-map-pins',
      '/api/v2/saved-place-map-pins?cursor=second',
      '/api/v2/saved-place-map-pins?cursor=third',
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
      '/api/v2/saved-place-map-pins',
      '/api/v2/saved-place-map-pins?cursor=more',
      '/api/v2/saved-place-map-pins',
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
