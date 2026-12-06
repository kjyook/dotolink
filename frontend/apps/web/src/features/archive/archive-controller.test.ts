import { QueryClient } from '@tanstack/react-query';
import { describe, expect, it, vi } from 'vitest';
import {
  createSavedPlaceLibraryCacheKey,
  type SavedPlaceLibraryDispatch,
  type SavedPlaceLibraryPublicAction,
} from '@pinpop/shared/saved-place-card-library-list-client';
import type { SavedPlaceCardListResponse } from '@pinpop/shared/saved-place-card-query';

import {
  getArchiveListController,
  purgeArchiveListControllers,
  type ArchiveListRequestResult,
  type ArchiveListRuntimePort,
} from './archive-controller';

const card = (cardId: string) => ({
  cardId,
  displayName: `place-${cardId}`,
  region: { status: 'AVAILABLE' as const, code: 'SEOUL' as const, label: '서울', reason: null },
  address: { displayLabel: '서울 마포구', road: null, lot: null },
  category: {
    displayLabel: '카페',
    name: null,
    groupCode: 'CE7',
    groupName: '카페',
  },
  lastSavedAt: '2026-08-29T00:00:00.000000Z',
  thumbnail: null,
});

const page = (
  items: ReturnType<typeof card>[],
  nextCursor: string | null,
): SavedPlaceCardListResponse => ({
  schemaVersion: 'pinpop-saved-place-card-list.v1',
  items,
  page: { limit: 20, nextCursor },
});

const flush = async () => {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((complete) => {
    resolve = complete;
  });
  return { promise, resolve };
}

describe('archive list Web controller', () => {
  it('runs initial once and appends only across sentinel re-entry', async () => {
    const client = new QueryClient();
    const responses = [
      deferred<ArchiveListRequestResult>(),
      deferred<ArchiveListRequestResult>(),
      deferred<ArchiveListRequestResult>(),
    ];
    const requests: SavedPlaceLibraryDispatch[] = [];
    const port: ArchiveListRuntimePort = {
      request: async (dispatch) => {
        requests.push(dispatch);
        return responses[requests.length - 1]!.promise;
      },
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      now: () => 100,
    };
    const controller = getArchiveListController(client, 7, port);
    expect(requests).toHaveLength(1);
    expect(requests[0]?.query).toEqual({});

    responses[0]!.resolve({ kind: 'success', response: page([card('one')], 'cursor-1') });
    await flush();
    expect(controller.snapshot().items.map((item) => item.cardId)).toEqual(['one']);

    controller.observeSentinel(true);
    controller.observeSentinel(true);
    expect(requests).toHaveLength(2);
    expect(requests[1]?.query).toEqual({ cursor: 'cursor-1' });
    responses[1]!.resolve({ kind: 'success', response: page([card('two')], 'cursor-2') });
    await flush();
    controller.observeSentinel(true);
    expect(requests).toHaveLength(2);

    controller.observeSentinel(false);
    controller.observeSentinel(true);
    expect(requests).toHaveLength(3);
    expect(requests[2]?.query).toEqual({ cursor: 'cursor-2' });
    responses[2]!.resolve({ kind: 'success', response: page([card('three')], null) });
    await flush();
    expect(controller.snapshot().append.phase).toBe('end');
    expect(controller.snapshot().items.map((item) => item.cardId)).toEqual([
      'one',
      'two',
      'three',
    ]);
    purgeArchiveListControllers(client);
  });

  it('retires timed-out fallback transport before allowing explicit retry', async () => {
    const client = new QueryClient();
    const requests: SavedPlaceLibraryDispatch[] = [];
    const port: ArchiveListRuntimePort = {
      request: vi.fn(async (dispatch): Promise<ArchiveListRequestResult> => {
        requests.push(dispatch);
        if (requests.length === 1) {
          return { kind: 'success', response: page([card('one')], 'cursor-1') };
        }
        if (requests.length === 2) {
          return {
            kind: 'failure',
            failure: { kind: 'transport', reason: 'timeout' },
          };
        }
        return { kind: 'success', response: page([card('two')], 'cursor-2') };
      }),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      now: () => 100,
    };
    const controller = getArchiveListController(client, 8, port);
    await flush();
    controller.setObserverAvailable(false);
    const fallback = controller.snapshot().append.action;
    expect(fallback).toEqual({ type: 'load-next-page' });
    controller.run(fallback as SavedPlaceLibraryPublicAction);
    await flush();
    expect(controller.snapshot().pendingTransportRetirement).toBeNull();
    expect(controller.snapshot().append.action).toEqual({ type: 'retry-append' });
    controller.run(controller.snapshot().append.action!);
    await flush();
    expect(requests[2]?.cause).toBe('append-retry');
    expect(controller.snapshot().append.action).toEqual({ type: 'load-next-page' });
    purgeArchiveListControllers(client);
  });

  it('runs one auth recovery and replays the exact query once', async () => {
    const client = new QueryClient();
    const attempts: boolean[] = [];
    const handled = vi.fn();
    const recover = vi.fn(async () => true);
    const port: ArchiveListRuntimePort = {
      request: vi.fn(
        async (_dispatch, alreadyRanAutomaticAuth): Promise<ArchiveListRequestResult> => {
        attempts.push(alreadyRanAutomaticAuth);
        if (!alreadyRanAutomaticAuth) {
          return {
            kind: 'failure',
            failure: {
              kind: 'auth',
              projection: {
                result: 'auto-auth-once',
                cleanup: 'none',
                operation: 'refresh',
                replayExactQueryOnSuccess: true,
                maxAttempts: 1,
              },
            },
          };
        }
        return { kind: 'success', response: page([card('one')], null) };
        },
      ),
      handleAuthProjection: handled,
      recoverAuth: recover,
      now: () => 100,
    };
    const controller = getArchiveListController(client, 9, port);
    await flush();
    await flush();
    expect(attempts).toEqual([false, true]);
    expect(handled).toHaveBeenCalledTimes(1);
    expect(recover).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().items.map((item) => item.cardId)).toEqual(['one']);
    purgeArchiveListControllers(client);
  });

  it('reuses the same process-memory controller for one principal epoch', () => {
    const client = new QueryClient();
    let activeSignal: AbortSignal | undefined;
    const port: ArchiveListRuntimePort = {
      request: vi.fn((_dispatch, _alreadyRanAutomaticAuth, signal) => {
        activeSignal = signal;
        return new Promise<ArchiveListRequestResult>(() => undefined);
      }),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      now: () => 100,
    };
    const first = getArchiveListController(client, 10, port);
    const second = getArchiveListController(client, 10, port);
    expect(second).toBe(first);
    expect(port.request).toHaveBeenCalledTimes(1);
    expect(client.getQueryData(createSavedPlaceLibraryCacheKey(10))).toBeDefined();
    purgeArchiveListControllers(client);
    expect(activeSignal?.aborted).toBe(true);
    expect(first.snapshot().items).toEqual([]);
    expect(first.snapshot().initial.phase).toBe('auth-required');
    expect(client.getQueryData(createSavedPlaceLibraryCacheKey(10))).toBeUndefined();
  });
});
