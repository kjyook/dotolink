import { describe, expect, it, vi, type Mock } from 'vitest';

import type { PreviewRequestCoordinator } from '../url-preview/preview-request';
import {
  isExpoSharingEntry,
  isShareIntentEnabled,
  startShareEntryRuntime,
  type ShareLinkEvent,
  type ShareLinkSource,
} from './share-entry';
import type { ShareIntakeResult } from './share-intake';
import {
  createSharePreviewController,
  type SharePreviewController,
} from './share-preview-controller';

function deferred<T>() {
  let reject!: (reason?: unknown) => void;
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, reject, resolve };
}

function flushPromises() {
  return Promise.resolve().then(() => Promise.resolve());
}

function createCoordinator(): PreviewRequestCoordinator {
  return {
    begin: vi.fn(),
    canCommit: vi.fn(),
    invalidate: vi.fn(),
  };
}

function createLinkSource(initialPromise: Promise<string | null>) {
  let listener: ((event: ShareLinkEvent) => void) | null = null;
  const source: ShareLinkSource & {
    readonly addCount: Mock<() => void>;
    readonly getCount: Mock<() => void>;
    emit(url: string): void;
  } = {
    addCount: vi.fn<() => void>(),
    addEventListener(_event, nextListener) {
      source.addCount();
      listener = nextListener;
      return {
        remove() {
          listener = null;
        },
      };
    },
    emit(url) {
      listener?.({ url });
    },
    getCount: vi.fn<() => void>(),
    getInitialURL() {
      source.getCount();
      return initialPromise;
    },
  };
  return source;
}

const accepted = (url: string): ShareIntakeResult => ({
  kind: 'ACCEPTED_URL',
  url,
});

type ManualAction = 'open' | 'edit' | 'submit' | 'close' | 'map';

function applyManualAction(controller: SharePreviewController, action: ManualAction) {
  switch (action) {
    case 'open':
      controller.openManualPreview();
      return;
    case 'close':
      controller.closePreview();
      return;
    case 'map':
      controller.selectMap();
      return;
    case 'edit':
    case 'submit':
      controller.invalidateColdInitial();
  }
}

describe('share entry classifier and runtime', () => {
  it('uses an exact non-secret flag and exact expo-sharing hostname', () => {
    expect(isShareIntentEnabled('1')).toBe(true);
    expect(isShareIntentEnabled('0')).toBe(false);
    expect(isShareIntentEnabled('true')).toBe(false);
    expect(isShareIntentEnabled(undefined)).toBe(false);

    expect(isExpoSharingEntry('pinpop://expo-sharing')).toBe(true);
    expect(isExpoSharingEntry('https://expo-sharing/path')).toBe(true);
    expect(isExpoSharingEntry('https://EXPO-SHARING/path')).toBe(true);
    expect(isExpoSharingEntry('https://expo-sharing.example/path')).toBe(false);
    expect(isExpoSharingEntry('not a url')).toBe(false);
    expect(isExpoSharingEntry(null)).toBe(false);
  });

  it('does not register, query or consume while flag-off', async () => {
    const source = createLinkSource(Promise.resolve('pinpop://expo-sharing'));
    const consume = vi.fn(() => accepted('https://fixture.test/off'));
    startShareEntryRuntime({
      consume,
      controller: createSharePreviewController(createCoordinator()),
      enabled: false,
      linkSource: source,
    });

    source.emit('pinpop://expo-sharing');
    await flushPromises();
    expect(source.addCount).not.toHaveBeenCalled();
    expect(source.getCount).not.toHaveBeenCalled();
    expect(consume).not.toHaveBeenCalled();
  });

  it('registers warm listener before querying and ignores unrelated warm entries', async () => {
    const order: string[] = [];
    const initial = deferred<string | null>();
    const source = createLinkSource(initial.promise);
    source.addCount.mockImplementation(() => order.push('listen'));
    source.getCount.mockImplementation(() => order.push('initial'));
    const consume = vi.fn(() => accepted('https://fixture.test/cold'));
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));

    startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
    source.emit('https://example.com/unrelated');
    initial.resolve('pinpop://expo-sharing');
    await flushPromises();

    expect(order).toEqual(['listen', 'initial']);
    expect(consume).toHaveBeenCalledOnce();
    expect(snapshots).toHaveLength(1);
  });

  it('lets a matching warm entry stale a pending cold initial and keeps latest-wins', async () => {
    const initial = deferred<string | null>();
    const firstWarm = deferred<ShareIntakeResult>();
    const secondWarm = deferred<ShareIntakeResult>();
    const source = createLinkSource(initial.promise);
    const consume = vi
      .fn<() => Promise<ShareIntakeResult>>()
      .mockReturnValueOnce(firstWarm.promise)
      .mockReturnValueOnce(secondWarm.promise);
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: Array<{ readonly initial: { readonly kind: string; readonly url?: string } }> =
      [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));

    startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
    source.emit('pinpop://expo-sharing/first');
    source.emit('pinpop://expo-sharing/second');
    initial.resolve('pinpop://expo-sharing/cold');
    secondWarm.resolve(accepted('https://fixture.test/second'));
    firstWarm.resolve(accepted('https://fixture.test/first'));
    await flushPromises();

    expect(consume).toHaveBeenCalledTimes(2);
    expect(snapshots).toHaveLength(1);
    expect(snapshots[0]!.initial).toEqual({
      kind: 'ACCEPTED_URL',
      url: 'https://fixture.test/second',
    });
  });

  it('invalidates pending cold before read and still accepts a later warm share', async () => {
    const initial = deferred<string | null>();
    const source = createLinkSource(initial.promise);
    const consume = vi.fn(() => accepted('https://fixture.test/warm'));
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));

    startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
    controller.invalidateColdInitial();
    initial.resolve('pinpop://expo-sharing/cold');
    await flushPromises();
    expect(consume).not.toHaveBeenCalled();

    source.emit('pinpop://expo-sharing/warm');
    await flushPromises();
    expect(consume).toHaveBeenCalledOnce();
    expect(snapshots).toHaveLength(1);
  });

  it('finishes a started cold consume but suppresses publish after manual invalidation', async () => {
    const initial = deferred<string | null>();
    const consumed = deferred<ShareIntakeResult>();
    const source = createLinkSource(initial.promise);
    const consume = vi.fn(() => consumed.promise);
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));

    startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
    initial.resolve('pinpop://expo-sharing/cold');
    await flushPromises();
    expect(consume).toHaveBeenCalledOnce();

    controller.invalidateColdInitial();
    consumed.resolve(accepted('https://fixture.test/stale-cold'));
    await flushPromises();
    expect(snapshots).toEqual([]);
  });

  it.each<ManualAction>(['open', 'edit', 'submit', 'close', 'map'])(
    'invalidates pending cold before read for manual %s and accepts a later warm share',
    async (action) => {
      const initial = deferred<string | null>();
      const source = createLinkSource(initial.promise);
      const consume = vi.fn(() => accepted('https://fixture.test/warm-after-manual'));
      const controller = createSharePreviewController(createCoordinator());
      const snapshots: unknown[] = [];
      controller.subscribe((snapshot) => snapshots.push(snapshot));

      startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
      applyManualAction(controller, action);
      initial.resolve('pinpop://expo-sharing/cold');
      await flushPromises();
      expect(consume).not.toHaveBeenCalled();

      source.emit('pinpop://expo-sharing/warm');
      await flushPromises();
      expect(consume).toHaveBeenCalledOnce();
      expect(snapshots).toHaveLength(1);
    },
  );

  it.each<ManualAction>(['open', 'edit', 'submit', 'close', 'map'])(
    'suppresses a cold publish after read starts for manual %s and accepts a later warm share',
    async (action) => {
      const initial = deferred<string | null>();
      const coldConsume = deferred<ShareIntakeResult>();
      const source = createLinkSource(initial.promise);
      const consume = vi
        .fn<() => ShareIntakeResult | Promise<ShareIntakeResult>>()
        .mockReturnValueOnce(coldConsume.promise)
        .mockReturnValueOnce(accepted('https://fixture.test/warm-after-started-cold'));
      const controller = createSharePreviewController(createCoordinator());
      const snapshots: unknown[] = [];
      controller.subscribe((snapshot) => snapshots.push(snapshot));

      startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });
      initial.resolve('pinpop://expo-sharing/cold');
      await flushPromises();
      expect(consume).toHaveBeenCalledOnce();

      applyManualAction(controller, action);
      coldConsume.resolve(accepted('https://fixture.test/stale-cold'));
      await flushPromises();
      expect(snapshots).toEqual([]);

      source.emit('pinpop://expo-sharing/warm');
      await flushPromises();
      expect(consume).toHaveBeenCalledTimes(2);
      expect(snapshots).toHaveLength(1);
    },
  );

  it('suppresses a started consume when the root stops during read/clear', async () => {
    const initial = deferred<string | null>();
    const consumed = deferred<ShareIntakeResult>();
    const source = createLinkSource(initial.promise);
    const consume = vi.fn(() => consumed.promise);
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));
    const runtime = startShareEntryRuntime({
      consume,
      controller,
      enabled: true,
      linkSource: source,
    });

    initial.resolve('pinpop://expo-sharing/cold');
    await flushPromises();
    expect(consume).toHaveBeenCalledOnce();

    runtime.stop();
    consumed.resolve(accepted('https://fixture.test/stale-after-stop'));
    await flushPromises();
    expect(snapshots).toEqual([]);
  });

  it('keeps a rejected initial lookup silent while the warm listener remains active', async () => {
    const initial = deferred<string | null>();
    const source = createLinkSource(initial.promise);
    const consume = vi.fn(() => accepted('https://fixture.test/warm-after-reject'));
    const controller = createSharePreviewController(createCoordinator());
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => snapshots.push(snapshot));
    startShareEntryRuntime({ consume, controller, enabled: true, linkSource: source });

    initial.reject(new Error('private initial lookup details'));
    await flushPromises();
    expect(consume).not.toHaveBeenCalled();

    source.emit('pinpop://expo-sharing/warm');
    await flushPromises();
    expect(consume).toHaveBeenCalledOnce();
    expect(snapshots).toHaveLength(1);
  });

  it('treats rejected initial lookup and root stop as silent no-ops', async () => {
    const rejectedInitial = deferred<string | null>();
    const source = createLinkSource(rejectedInitial.promise);
    const consume = vi.fn(() => accepted('https://fixture.test/never'));
    const runtime = startShareEntryRuntime({
      consume,
      controller: createSharePreviewController(createCoordinator()),
      enabled: true,
      linkSource: source,
    });

    runtime.stop();
    rejectedInitial.reject(new Error('private native initial URL failure'));
    source.emit('pinpop://expo-sharing');
    await flushPromises();
    expect(consume).not.toHaveBeenCalled();
  });
});
