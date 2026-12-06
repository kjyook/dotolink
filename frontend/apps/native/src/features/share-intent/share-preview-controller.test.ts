import { describe, expect, it, vi } from 'vitest';

import type { PreviewRequestCoordinator } from '../url-preview/preview-request';
import { createSharePreviewController } from './share-preview-controller';

function createCoordinator() {
  return {
    begin: vi.fn<PreviewRequestCoordinator['begin']>(),
    canCommit: vi.fn<PreviewRequestCoordinator['canCommit']>(),
    invalidate: vi.fn<PreviewRequestCoordinator['invalidate']>(),
  } satisfies PreviewRequestCoordinator;
}

describe('share preview root controller', () => {
  it('invalidates request ownership before publishing a new atomic screen revision', () => {
    const order: string[] = [];
    const coordinator = createCoordinator();
    coordinator.invalidate.mockImplementation(() => order.push('invalidate'));
    const controller = createSharePreviewController(coordinator);
    const snapshots: unknown[] = [];
    controller.subscribe((snapshot) => {
      order.push('publish');
      snapshots.push(snapshot);
    });

    const lease = controller.beginMatchingWarm();
    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      }),
    ).toBe(true);

    expect(order).toEqual(['invalidate', 'publish']);
    expect(snapshots).toEqual([
      {
        initial: {
          kind: 'ACCEPTED_URL',
          url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
        },
        revision: 1,
      },
    ]);
  });

  it('makes manual open, close and MAP selection fresh empty revisions', () => {
    const controller = createSharePreviewController(createCoordinator());

    expect(controller.openManualPreview()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 1,
    });
    expect(controller.closePreview()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 2,
    });
    expect(controller.selectMap()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 3,
    });
  });

  it('separates cold eligibility from future warm generations', () => {
    const controller = createSharePreviewController(createCoordinator());
    const cold = controller.captureColdInitial();
    controller.invalidateColdInitial();

    expect(controller.isColdInitialEligible(cold)).toBe(false);
    expect(controller.beginMatchingCold(cold)).toBeNull();

    const warm = controller.beginMatchingWarm();
    expect(warm).not.toBeNull();
    expect(
      controller.publishOutcome(warm!, {
        kind: 'REJECTED',
        reason: 'EMPTY_PAYLOAD',
      }),
    ).toBe(true);
  });

  it('releases a share-bearing snapshot without remounting or invalidating request ownership', () => {
    const coordinator = createCoordinator();
    const controller = createSharePreviewController(coordinator);
    const lease = controller.beginMatchingWarm();

    expect(
      controller.publishOutcome(lease!, {
        kind: 'ACCEPTED_URL',
        url: 'https://www.instagram.com/p/pinpop_share_fixture_01/',
      }),
    ).toBe(true);
    expect(coordinator.invalidate).toHaveBeenCalledTimes(1);

    expect(controller.releaseShareSnapshot()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 1,
    });
    expect(controller.getCurrentSnapshot()).toEqual({
      initial: { kind: 'MANUAL_EMPTY' },
      revision: 1,
    });
    expect(coordinator.invalidate).toHaveBeenCalledTimes(1);
  });

  it('rejects stale generations and every outcome after root disposal', () => {
    const controller = createSharePreviewController(createCoordinator());
    const first = controller.beginMatchingWarm();
    const second = controller.beginMatchingWarm();

    expect(
      controller.publishOutcome(first!, {
        kind: 'REJECTED',
        reason: 'READ_FAILED',
      }),
    ).toBe(false);
    expect(
      controller.publishOutcome(second!, {
        kind: 'REJECTED',
        reason: 'EMPTY_PAYLOAD',
      }),
    ).toBe(true);

    const after = controller.beginMatchingWarm();
    controller.dispose();
    expect(
      controller.publishOutcome(after!, {
        kind: 'REJECTED',
        reason: 'EMPTY_PAYLOAD',
      }),
    ).toBe(false);
    expect(controller.beginMatchingWarm()).toBeNull();
  });

  it('can start a fresh lifecycle after a development StrictMode effect cleanup', () => {
    const controller = createSharePreviewController(createCoordinator());
    const staleCapture = controller.captureColdInitial();
    controller.dispose();
    controller.activate();

    expect(controller.isColdInitialEligible(staleCapture)).toBe(false);
    const freshCapture = controller.captureColdInitial();
    expect(controller.isColdInitialEligible(freshCapture)).toBe(true);
    expect(controller.beginMatchingWarm()).not.toBeNull();
  });
});
