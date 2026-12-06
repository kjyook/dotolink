import { afterEach, describe, expect, it, vi } from "vitest";

import {
  SAVED_PLACE_MAP_PREVIEW_ENDPOINT,
  SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  createSavedPlaceMapPreviewController,
  settleSavedPlaceMapPreviewWithinDeadline,
  type SavedPlaceMapPreviewController,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewResponse,
} from "./index";

const cardId = (index: number): string =>
  `20000000-0000-4000-8000-${index.toString().padStart(12, "0")}`;

const item = (index: number): SavedPlaceMapPreviewItem => ({
  cardId: cardId(index),
  displayName: `저장 장소 ${index}`,
  longitude: "127.000000000000000",
  latitude: "37.500000000000000",
  libraryCategory: index % 2 === 0 ? "CAFE" : "FOOD",
  displayCategoryLabel: index % 2 === 0 ? "카페" : "한식",
  displayKeywords: index % 3 === 0 ? [] : [`키워드 ${index}`],
});

const page = (
  start: number,
  count: number,
  nextCursor: string | null,
): SavedPlaceMapPreviewResponse => ({
  schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  items: Array.from({ length: count }, (_, offset) => item(start + offset)),
  page: { limit: 100, nextCursor },
});

const begin = (
  controller: SavedPlaceMapPreviewController,
  principalEpoch = 7,
) => {
  const transition = controller.start(principalEpoch);
  expect(transition.snapshot.phase).toBe("LOADING");
  expect(transition.dispatch?.request.path).toBe(SAVED_PLACE_MAP_PREVIEW_ENDPOINT);
  return transition.dispatch!;
};

afterEach(() => {
  vi.useRealTimers();
});

describe("saved-place map preview atomic traversal", () => {
  it.each([
    [0, [0]],
    [99, [99]],
    [100, [100]],
    [101, [100, 1]],
    [201, [100, 100, 1]],
  ] as const)("collects %i items in fixed pages", (total, counts) => {
    const controller = createSavedPlaceMapPreviewController();
    let dispatch = begin(controller);
    let start = 0;
    counts.forEach((count, pageIndex) => {
      const nextCursor = pageIndex === counts.length - 1
        ? null
        : `cursor-${pageIndex + 1}`;
      const transition = controller.completePage(
        dispatch.fence,
        page(start, count, nextCursor),
        7,
      );
      start += count;
      if (nextCursor === null) {
        expect(transition.dispatch).toBeNull();
        expect(transition.snapshot.phase).toBe(total === 0 ? "EMPTY" : "READY");
        expect(transition.snapshot.collection?.orderedCardIds).toHaveLength(total);
      } else {
        expect(transition.snapshot.phase).toBe("LOADING");
        expect(transition.snapshot.collection).toBeNull();
        expect(transition.dispatch?.fence.pageIndex).toBe(pageIndex + 1);
        expect(transition.dispatch?.request.path).toBe(
          `${SAVED_PLACE_MAP_PREVIEW_ENDPOINT}?cursor=${nextCursor}`,
        );
        dispatch = transition.dispatch!;
      }
    });
  });

  it("publishes no partial collection before the terminal page", () => {
    const controller = createSavedPlaceMapPreviewController();
    const first = begin(controller);
    const second = controller.completePage(first.fence, page(0, 100, "next"), 7);
    expect(second.snapshot).toMatchObject({
      phase: "LOADING",
      collection: null,
      failureReason: null,
    });
    expect(second.dispatch?.request.path).toBe(
      `${SAVED_PLACE_MAP_PREVIEW_ENDPOINT}?cursor=next`,
    );

    const done = controller.completePage(second.dispatch!.fence, page(100, 1, null), 7);
    expect(done.snapshot.phase).toBe("READY");
    expect(done.snapshot.collection?.orderedCardIds).toEqual(
      Array.from({ length: 101 }, (_, index) => cardId(index)),
    );
  });

  it("purges later-page failures and retries from a new bare first page", () => {
    const controller = createSavedPlaceMapPreviewController();
    const first = begin(controller);
    const second = controller.completePage(first.fence, page(0, 100, "next"), 7);
    const generation = second.dispatch!.fence.traversalGeneration;
    const failed = controller.failPage(second.dispatch!.fence, "HTTP", 7);

    expect(failed.snapshot).toMatchObject({
      phase: "ERROR",
      collection: null,
      failureReason: "HTTP",
      canRetry: true,
    });
    const retry = controller.retry(7);
    expect(retry.dispatch?.cause).toBe("error-retry");
    expect(retry.dispatch?.request.path).toBe(SAVED_PLACE_MAP_PREVIEW_ENDPOINT);
    expect(retry.dispatch?.fence.pageIndex).toBe(0);
    expect(retry.dispatch?.fence.traversalGeneration).toBeGreaterThan(generation);
    expect(retry.snapshot.collection).toBeNull();
  });

  it.each(["DEADLINE", "NETWORK", "AUTH"] as const)(
    "purges a staged page after a later-page %s failure",
    (reason) => {
      const controller = createSavedPlaceMapPreviewController();
      const first = begin(controller);
      const second = controller.completePage(first.fence, page(0, 100, "next"), 7);
      const failed = controller.failPage(second.dispatch!.fence, reason, 7);
      expect(failed.snapshot).toMatchObject({
        phase: "ERROR",
        collection: null,
        failureReason: reason,
        canRetry: true,
      });
    },
  );

  it("fails the whole traversal on repeated cursors", () => {
    const controller = createSavedPlaceMapPreviewController();
    const first = begin(controller);
    const second = controller.completePage(first.fence, page(0, 100, "same"), 7);
    const failed = controller.completePage(
      second.dispatch!.fence,
      page(100, 100, "same"),
      7,
    );
    expect(failed.snapshot).toMatchObject({
      phase: "ERROR",
      failureReason: "INVARIANT",
      collection: null,
    });
    expect(failed.dispatch).toBeNull();
  });

  it("fails the whole traversal on duplicate cross-page card IDs", () => {
    const controller = createSavedPlaceMapPreviewController();
    const first = begin(controller);
    const second = controller.completePage(first.fence, page(0, 100, "next"), 7);
    const duplicatePage: SavedPlaceMapPreviewResponse = {
      ...page(100, 100, null),
      items: [item(0), ...page(101, 99, null).items],
    };
    const failed = controller.completePage(second.dispatch!.fence, duplicatePage, 7);
    expect(failed.snapshot).toMatchObject({
      phase: "ERROR",
      failureReason: "INVARIANT",
      collection: null,
    });
  });

  it("maps an untyped malformed later page to INVALID_RESPONSE without publishing", () => {
    const controller = createSavedPlaceMapPreviewController();
    const first = begin(controller);
    const second = controller.completePage(first.fence, page(0, 100, "next"), 7);
    const malformed = {
      ...page(100, 1, null),
      page: { limit: 99, nextCursor: null },
    };
    const failed = controller.completePage(
      second.dispatch!.fence,
      malformed as never,
      7,
    );
    expect(failed.snapshot).toMatchObject({
      phase: "ERROR",
      failureReason: "INVALID_RESPONSE",
      collection: null,
    });
  });
});

describe("saved-place map preview session and generation fence", () => {
  it("starts with NO_SESSION and never dispatches until explicitly started", () => {
    const controller = createSavedPlaceMapPreviewController();
    expect(controller.snapshot()).toEqual({
      phase: "NO_SESSION",
      principalEpoch: null,
      traversalGeneration: 0,
      activeRequest: null,
      collection: null,
      failureReason: null,
      canRetry: false,
    });
    expect(controller.retry(7).dispatch).toBeNull();
  });

  it.each([
    "logout",
    "principal-change",
    "unmount",
    "native-background",
  ] as const)("clears on %s and ignores the late success", (reason) => {
    const controller = createSavedPlaceMapPreviewController();
    const active = begin(controller);
    const cleared = controller.clear(reason);
    expect(cleared.abort).toEqual(active.fence);
    expect(cleared.snapshot).toMatchObject({
      phase: "NO_SESSION",
      principalEpoch: null,
      collection: null,
    });
    const late = controller.completePage(active.fence, page(0, 1, null), 7);
    expect(late.snapshot).toMatchObject({
      phase: "NO_SESSION",
      collection: null,
      failureReason: null,
    });
  });

  it("ignores completion for a different current principal", () => {
    const controller = createSavedPlaceMapPreviewController();
    const active = begin(controller, 7);
    const ignored = controller.completePage(active.fence, page(0, 1, null), 8);
    expect(ignored.snapshot.phase).toBe("LOADING");
    expect(ignored.snapshot.collection).toBeNull();
    expect(ignored.dispatch).toBeNull();
  });

  it("aborts an old generation on explicit refresh and ignores its completion", () => {
    const controller = createSavedPlaceMapPreviewController();
    const old = begin(controller);
    const refreshed = controller.start(7, "explicit-refresh");
    expect(refreshed.abort).toEqual(old.fence);
    expect(refreshed.dispatch?.fence.traversalGeneration)
      .toBeGreaterThan(old.fence.traversalGeneration);
    const late = controller.failPage(old.fence, "NETWORK", 7);
    expect(late.snapshot.phase).toBe("LOADING");
    expect(late.snapshot.failureReason).toBeNull();
  });

  it("deduplicates an initial mount and concurrent Native active event", () => {
    const controller = createSavedPlaceMapPreviewController();
    const active = begin(controller);
    expect(controller.start(7, "initial-mount").dispatch).toBeNull();
    expect(controller.start(7, "native-foreground").dispatch).toBeNull();
    expect(controller.snapshot().activeRequest).toEqual(active.fence);

    controller.completePage(active.fence, page(0, 1, null), 7);
    const foreground = controller.start(7, "native-foreground");
    expect(foreground.dispatch?.request.path).toBe(SAVED_PLACE_MAP_PREVIEW_ENDPOINT);
    expect(controller.start(7, "native-foreground").dispatch).toBeNull();
  });
});

describe("saved-place map preview exact request deadline", () => {
  it("returns successful and failed operation outcomes before the deadline", async () => {
    expect(await settleSavedPlaceMapPreviewWithinDeadline(
      async () => "done",
      vi.fn(),
    )).toEqual({ kind: "SUCCESS", value: "done" });
    expect(await settleSavedPlaceMapPreviewWithinDeadline(
      async () => { throw new Error("network detail"); },
      vi.fn(),
    )).toEqual({ kind: "FAILED" });
  });

  it.each([
    [7_999, { kind: "SUCCESS", value: "parsed" }, 0],
    [8_000, { kind: "DEADLINE" }, 1],
  ] as const)(
    "uses elapsed time after synchronous parsing at %ims",
    async (elapsedMs, expected, expectedAbortCount) => {
      let nowMs = 0;
      const abort = vi.fn();
      const cancel = vi.fn();
      const pending = settleSavedPlaceMapPreviewWithinDeadline(
        async () => {
          nowMs = elapsedMs;
          return "parsed";
        },
        abort,
        {
          now: () => nowMs,
          schedule: vi.fn(() => Symbol("deadline")),
          cancel,
        },
      );

      await expect(pending).resolves.toEqual(expected);
      expect(abort).toHaveBeenCalledTimes(expectedAbortCount);
      expect(cancel).toHaveBeenCalledTimes(1);
    },
  );

  it.each(["fetch", "body"] as const)(
    "settles at 8,000ms and aborts when %s ignores cancellation",
    async (stage) => {
      vi.useFakeTimers();
      const abort = vi.fn();
      const never = new Promise<never>(() => undefined);
      const operation = stage === "fetch"
        ? async () => await never
        : async () => {
            await Promise.resolve({ status: 200 });
            return await never;
          };
      const pending = settleSavedPlaceMapPreviewWithinDeadline(operation, abort);

      await vi.advanceTimersByTimeAsync(7_999);
      expect(abort).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);
      await expect(pending).resolves.toEqual({ kind: "DEADLINE" });
      expect(abort).toHaveBeenCalledTimes(1);
    },
  );

  it("still settles DEADLINE when the best-effort abort callback throws", async () => {
    vi.useFakeTimers();
    const pending = settleSavedPlaceMapPreviewWithinDeadline(
      async () => await new Promise<never>(() => undefined),
      () => { throw new Error("abort failed"); },
    );
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(pending).resolves.toEqual({ kind: "DEADLINE" });
  });
});
