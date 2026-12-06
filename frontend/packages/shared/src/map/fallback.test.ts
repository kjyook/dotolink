import { describe, expect, it } from "vitest";

import { resolvePoiBuildingFallback } from "./fallback";
import { MOCK_POI_BUILDING_RENDER_INPUTS } from "./fixtures";
import type { PoiBuildingRenderInput } from "./types";

const supportsFootprints = {
  supportsBuildingFootprints: true,
} as const;

const firstRenderInput = MOCK_POI_BUILDING_RENDER_INPUTS[0];

if (firstRenderInput == null) {
  throw new Error("Expected at least one canonical render input fixture");
}

describe("POI building fallback", () => {
  it("uses the footprint when geometry and renderer capability are available", () => {
    expect(
      resolvePoiBuildingFallback(firstRenderInput, supportsFootprints),
    ).toEqual({
      kind: "footprint",
      anchor: firstRenderInput.anchor,
      geometry: firstRenderInput.geometry,
    });
  });

  it.each([
    {
      label: "geometry is missing",
      input: {
        ...firstRenderInput,
        geometry: null,
      } satisfies PoiBuildingRenderInput,
      capabilities: supportsFootprints,
    },
    {
      label: "the renderer cannot draw footprints",
      input: firstRenderInput,
      capabilities: {
        supportsBuildingFootprints: false,
      },
    },
  ])("uses the shared marker when $label", ({ input, capabilities }) => {
    expect(resolvePoiBuildingFallback(input, capabilities)).toEqual({
      kind: "marker",
      anchor: input.anchor,
      message: "건물 영역 정보 없음",
    });
  });

  it.each([undefined, null])("returns empty when anchor is %s", (anchor) => {
    const input: PoiBuildingRenderInput = {
      ...firstRenderInput,
      anchor,
    };

    expect(resolvePoiBuildingFallback(input, supportsFootprints)).toEqual({
      kind: "empty",
      reason: "missing-anchor",
    });
  });
});
