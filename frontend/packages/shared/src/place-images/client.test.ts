import { describe, expect, it } from "vitest";
import { PlaceImagesBatchPlan, placeImagesDisplayConfig } from "./client";
import { PLACE_IMAGES_SCHEMA, type PlaceImagesItem } from "./types";
const id = (n: number) =>
  `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const item = (
  n: number,
  status: PlaceImagesItem["status"] = "EMPTY",
): PlaceImagesItem => ({ cardId: id(n), status, images: [] });
const success = (...items: PlaceImagesItem[]) => ({
  kind: "success" as const,
  response: { schemaVersion: PLACE_IMAGES_SCHEMA, items },
});
describe("place image batch plan", () => {
  it("queries a page in batches of at most 50 and only new appended IDs", () => {
    const plan = new PlaceImagesBatchPlan();
    const ids = Array.from({ length: 101 }, (_, i) => id(i + 1));
    plan.add(ids);
    for (const length of [50, 50, 1]) {
      const dispatch = plan.take(0)!;
      expect(dispatch.cardIds).toHaveLength(length);
      expect(plan.take(0)).toBeNull();
      plan.settle(
        dispatch,
        success(
          ...dispatch.cardIds.map((cardId): PlaceImagesItem => ({
            cardId,
            status: "EMPTY",
            images: [],
          })),
        ),
        1,
      );
    }
    plan.add([...ids, id(102), id(102)]);
    expect(plan.take(2)?.cardIds).toEqual([id(102)]);
  });
  it("polls only pending cards and stops after six logical requests", () => {
    const plan = new PlaceImagesBatchPlan();
    plan.add([id(1), id(2)]);
    const first = plan.take(0)!;
    plan.settle(first, success(item(1, "PENDING"), item(2)), 0);
    expect(plan.take(1999)).toBeNull();
    for (let count = 1; count < 6; count++) {
      const dispatch = plan.take(count * 2000)!;
      expect(dispatch.cardIds).toEqual([id(1)]);
      plan.settle(dispatch, success(item(1, "PENDING")), count * 2000);
    }
    expect(plan.take(12000)).toBeNull();
    expect(plan.delay(12000)).toBeNull();
    expect(plan.snapshot()[id(2)]?.status).toBe("EMPTY");
  });
  it("clamps a slow last request to the original 12-second ceiling", () => {
    const plan = new PlaceImagesBatchPlan();
    plan.add([id(1)]);
    const first = plan.take(0)!;
    expect(first.deadlineMs).toBe(8000);
    plan.settle(first, success(item(1, "PENDING")), 7000);
    const second = plan.take(9000)!;
    expect(second.deadlineMs).toBe(3000);
    expect(plan.settle(second, success(item(1)), 12000)).toBe(false);
    expect(plan.snapshot()[id(1)]?.status).toBe("PENDING");
    expect(plan.take(12001)).toBeNull();
  });
  it("cancels stale completion and preserves the suspended route budget", () => {
    const plan = new PlaceImagesBatchPlan();
    plan.add([id(1)]);
    const first = plan.take(0)!;
    plan.cancel(first, 100);
    expect(plan.settle(first, success(item(1)), 200)).toBe(false);
    const second = plan.take(2100)!;
    plan.cancel(second, 2200);
    expect(plan.take(12000)).toBeNull();
    expect(plan.snapshot()).toEqual({});
  });
  it("stops on unavailable without retry or discarding previously shown photos", () => {
    const plan = new PlaceImagesBatchPlan();
    plan.add([id(1)]);
    const pending = {
      ...item(1, "PENDING"),
      images: [
        {
          id: id(9),
          url: "https://images.example.test/place-images/v1/" + id(9) + ".webp",
          order: 1,
          width: 48,
          height: 48,
          label: "장소 사진 1",
        },
      ],
    };
    plan.settle(plan.take(0)!, success(pending), 0);
    plan.settle(plan.take(2000)!, { kind: "unavailable" }, 2001);
    expect(plan.delay(4000)).toBeNull();
    expect(plan.snapshot()[id(1)]).toEqual(pending);
  });
  it("requires exact display opt-in and keeps invalid origin on local fallback", () => {
    expect(
      placeImagesDisplayConfig(undefined, "https://images.example.test"),
    ).toEqual({ enabled: false, origin: null });
    expect(
      placeImagesDisplayConfig("true", "https://images.example.test").enabled,
    ).toBe(false);
    expect(
      placeImagesDisplayConfig("1", "https://evil.test/?credential=x"),
    ).toEqual({ enabled: true, origin: null });
    expect(
      placeImagesDisplayConfig("1", "https://images.example.test"),
    ).toEqual({ enabled: true, origin: "https://images.example.test" });
  });
});
