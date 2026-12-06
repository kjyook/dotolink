import { describe, expect, it } from "vitest";

import * as publicSharedApi from "../index";
import {
  LOCAL_MAP_STYLE,
  MAP_BASEMAP_ACTION_LABEL,
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MAP_BASEMAP_FAILURE_CATEGORY,
  MAP_BASEMAP_FAILURE_COPY,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAP_RENDER_SCENARIOS,
  MAP_SEMANTIC_STYLE,
  MAPTILER_BASEMAP_DEFINITION,
  MAP_THEME_RUNTIME_STYLE_LIMITS,
  MAX_PROVIDER_RETRIES_PER_SESSION,
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  MOCK_POI_BUILDING_FIXTURES,
  MOCK_POI_BUILDING_RENDER_INPUTS,
  PINPOP_PROVISIONAL_MAP_THEME,
  SEOUL_MAP_VIEWPORT,
  applyMapVisualTheme,
  buildMapTilerStyleUrl,
  deriveMapOverlayPlacement,
  mapMentorDemoRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
  resolveMapBasemapConfig,
  resolvePoiBuildingFallback,
  sanitizeMapBasemapDiagnostic,
  toPoiBuildingRenderInput,
  validateMapOverlayCalibrationSelection,
} from "../index";
import type {
  MapBasemapAttribution,
  MapBasemapConfigInput,
  MapBasemapConfigResolution,
  MapBasemapDefinition,
  MapBasemapDiagnostic,
  MapBasemapFailureCategory,
  MapBasemapFailureReason,
  MapBasemapLifecycle,
  MapBasemapMode,
  MapOverlayPlacement,
  MapThemeRuntimeStyleInput,
  MapVisualStyleDocument,
  MapVisualStyleLayer,
  MapVisualTheme,
  MapVisualThemePaintOperation,
  MapVisualThemePatchResult,
} from "../index";

describe("shared map public API", () => {
  it("re-exports the provider-neutral contract values and pure helpers", () => {
    expect(LOCAL_MAP_STYLE.version).toBe(8);
    expect(MAP_RENDER_SCENARIOS).toContain("retry");
    expect(MAP_SEMANTIC_STYLE.fallbackMarker).toBe("#5B21B6");
    expect(SEOUL_MAP_VIEWPORT.pitch).toBe(0);
    expect(MOCK_POI_BUILDING_FIXTURES).toHaveLength(3);
    expect(MOCK_POI_BUILDING_RENDER_INPUTS).toEqual(
      MOCK_POI_BUILDING_FIXTURES.map(toPoiBuildingRenderInput),
    );
    expect(resolvePoiBuildingFallback).toBeTypeOf("function");
  });

  it("re-exports the MapTiler basemap contract values and pure helpers", () => {
    expect(MAPTILER_BASEMAP_DEFINITION.styleId).toBe("streets-v4");
    expect(MAP_BASEMAP_FAILURE_COPY.UNCONFIGURED).toBe(
      "MapTiler 설정이 없어 로컬 지도를 표시합니다.",
    );
    expect(MAP_BASEMAP_FAILURE_CATEGORY.UNSAFE_RUNTIME).toBe("DECISION");
    expect(MAP_BASEMAP_LIFECYCLE_COPY.loading).toBe(
      "MapTiler 지도 배경을 불러오는 중입니다.",
    );
    expect(MAP_BASEMAP_ACTION_LABEL.providerRetry).toBe("지도 배경 다시 시도");
    expect(MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeCaption).toBe(
      "MapTiler basemap preview",
    );
    expect(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS).toBe(15000);
    expect(MAX_PROVIDER_RETRIES_PER_SESSION).toBe(1);
    expect(resolveMapBasemapConfig).toBeTypeOf("function");
    expect(buildMapTilerStyleUrl).toBeTypeOf("function");
    expect(sanitizeMapBasemapDiagnostic).toBeTypeOf("function");
    expect(MAP_BASEMAP_LIFECYCLE_COPY.ready).toBe(
      "MapTiler 지도 배경을 표시하고 있습니다. 도입 검토용 임시 preview입니다.",
    );
  });

  it("re-exports the pure provisional visual theme contract", () => {
    const theme: MapVisualTheme = PINPOP_PROVISIONAL_MAP_THEME;
    const layer: MapVisualStyleLayer = {
      id: "synthetic-public-layer",
      type: "line",
    };
    const style: MapVisualStyleDocument = {
      version: 8,
      layers: [layer],
    };
    const result: MapVisualThemePatchResult = applyMapVisualTheme(style, theme);

    expect(PINPOP_PROVISIONAL_MAP_THEME.themeId).toBe(
      "pinpop-provisional-v1",
    );
    expect(applyMapVisualTheme).toBeTypeOf("function");
    expect(result.kind).toBe("patched");

    if (result.kind === "patched") {
      const operation: MapVisualThemePaintOperation | undefined =
        result.operations[0];

      expect(operation).toEqual({
        layerId: "synthetic-public-layer",
        property: "line-color",
        value: "#FF2D7A",
      });
    }
  });

  it("re-exports the additive runtime-style and overlay placement contracts", () => {
    const placement: MapOverlayPlacement =
      MENTOR_DEMO_MAP_OVERLAY_PLACEMENT;
    const input: MapThemeRuntimeStyleInput = {
      styleProjection: {
        version: 8,
        vectorSources: [],
        providerLayers: [],
      },
      vectorSourceCapabilities: [],
    };

    expect(MAP_THEME_RUNTIME_STYLE_LIMITS.selectedNodes).toBe(32_768);
    const currentSelection = {
      favorite: placement.favorite.assetHotspot,
      squirrel: placement.squirrel.assetHotspot,
    };

    expect(validateMapOverlayCalibrationSelection(currentSelection)).toMatchObject({
      kind: "valid",
    });
    expect(deriveMapOverlayPlacement(currentSelection)).toEqual(placement);
    expect(Object.isFrozen(placement)).toBe(true);
    expect(Object.isFrozen(placement.favorite.assetHotspot)).toBe(true);
    expect("MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION" in publicSharedApi).toBe(false);
    expect("MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED" in publicSharedApi).toBe(false);
    expect(projectMapThemeRuntimeStyle).toBeTypeOf("function");
    expect(mapMentorDemoRuntimeStyleTheme(input)).toMatchObject({
      kind: "rejected",
      reason: "SOURCE_CAPABILITY_MISSING",
    });
  });

  it("re-exports the basemap types consumers bind to", () => {
    const mode: MapBasemapMode = "maptiler";
    const lifecycle: MapBasemapLifecycle = "local-fallback";
    const reason: MapBasemapFailureReason = "ATTEMPT_TIMEOUT";
    const category: MapBasemapFailureCategory = "RESOURCE";
    const attribution: MapBasemapAttribution =
      MAPTILER_BASEMAP_DEFINITION.attribution;
    const definition: MapBasemapDefinition = MAPTILER_BASEMAP_DEFINITION;
    const input: MapBasemapConfigInput = {
      rawMode: mode,
      publicApiKey: undefined,
      providerRequestsAllowed: true,
    };
    const resolution: MapBasemapConfigResolution =
      resolveMapBasemapConfig(input);
    const diagnostic: MapBasemapDiagnostic = sanitizeMapBasemapDiagnostic(
      reason,
      undefined,
    );

    expect(lifecycle).toBe("local-fallback");
    expect(category).toBe(MAP_BASEMAP_FAILURE_CATEGORY[reason]);
    expect(attribution.provider.text).toBe("© MapTiler");
    expect(definition.resourceHosts).toEqual(["api.maptiler.com"]);
    expect(resolution).toEqual({
      kind: "failure",
      mode: "maptiler",
      lifecycle: "unconfigured",
      reason: "UNCONFIGURED",
    });
    expect(diagnostic.category).toBe("RESOURCE");
  });
});
