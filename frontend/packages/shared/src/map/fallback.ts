import type {
  MapFallbackResult,
  MapRendererCapabilities,
  PoiBuildingRenderInput,
} from "./types";

export const MISSING_BUILDING_GEOMETRY_MESSAGE = "건물 영역 정보 없음" as const;

export function resolvePoiBuildingFallback(
  input: PoiBuildingRenderInput,
  capabilities: MapRendererCapabilities,
): MapFallbackResult {
  if (input.anchor == null) {
    return {
      kind: "empty",
      reason: "missing-anchor",
    };
  }

  if (input.geometry != null && capabilities.supportsBuildingFootprints) {
    return {
      kind: "footprint",
      anchor: input.anchor,
      geometry: input.geometry,
    };
  }

  return {
    kind: "marker",
    anchor: input.anchor,
    message: MISSING_BUILDING_GEOMETRY_MESSAGE,
  };
}
