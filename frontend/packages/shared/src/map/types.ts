export type PoiCategory = "cafe" | "restaurant" | "exhibition-popup";

export type GeoJsonPosition = [longitude: number, latitude: number];

export interface GeoJsonPolygonGeometry {
  readonly type: "Polygon";
  readonly coordinates: GeoJsonPosition[][];
}

export interface GeoJsonMultiPolygonGeometry {
  readonly type: "MultiPolygon";
  readonly coordinates: GeoJsonPosition[][][];
}

export type PoiBuildingGeometry =
  GeoJsonPolygonGeometry | GeoJsonMultiPolygonGeometry;

export interface MapViewport {
  readonly center: GeoJsonPosition;
  readonly zoom: number;
  readonly bearing: 0;
  readonly pitch: 0;
}

export interface MapSemanticStyle {
  readonly localCanvasBackground: string;
  readonly selectedFootprintFill: string;
  readonly selectedFootprintOutline: string;
  readonly fallbackMarker: string;
}

export type MapVisualStyleLayer = {
  readonly [key: string]: unknown;
  readonly id: string;
  readonly type: string;
  readonly paint?: unknown;
};

export type MapVisualStyleDocument = {
  readonly [key: string]: unknown;
  readonly version: 8;
  readonly layers: readonly MapVisualStyleLayer[];
};

export type MapVisualTheme = {
  readonly schemaVersion: 1;
  readonly themeId: "pinpop-provisional-v1";
  readonly maturity: "provisional";
  readonly paintByLayerType: {
    readonly background: { readonly "background-color": "#FFF4D6" };
    readonly fill: {
      readonly "fill-color": "#B7F0D4";
      readonly "fill-outline-color": "#6D28D9";
    };
    readonly line: { readonly "line-color": "#FF2D7A" };
    readonly symbol: {
      readonly "text-color": "#24123D";
      readonly "text-halo-color": "#FFFFFF";
    };
  };
  readonly overlay: {
    readonly localCanvasBackground: "#FFF4D6";
    readonly footprintFill: "#FFB000";
    readonly footprintFillOpacity: 0.48;
    readonly footprintOutline: "#6B2500";
    readonly markerSurface: "#5B21B6";
    readonly markerContent: "#FFFFFF";
    readonly markerOutline: "#FFFFFF";
  };
};

export type MapVisualThemePaintOperation = {
  readonly layerId: string;
  readonly property:
    | "background-color"
    | "fill-color"
    | "fill-outline-color"
    | "line-color"
    | "text-color"
    | "text-halo-color";
  readonly value: string;
};

export type MapVisualThemePatchResult =
  | {
      readonly kind: "patched";
      readonly style: MapVisualStyleDocument;
      readonly operations: readonly MapVisualThemePaintOperation[];
      readonly patchedLayerCount: number;
    }
  | {
      readonly kind: "rejected";
      readonly reason: "INVALID_STYLE_DOCUMENT" | "NO_PATCHABLE_LAYERS";
    };

export interface LocalMapStyleDocument {
  readonly version: 8;
  readonly sources: Record<string, never>;
  readonly layers: Array<{
    readonly id: string;
    readonly type: "background";
    readonly paint: {
      readonly "background-color": string;
    };
  }>;
}

export type MapRenderScenario =
  | "ready"
  | "loading"
  | "empty"
  | "error"
  | "retry"
  | "geometry-missing"
  | "anchor-missing";

export interface MapRendererCapabilities {
  readonly supportsBuildingFootprints: boolean;
}

export interface MockPoiBuildingFixture {
  readonly schemaVersion: 1;
  readonly origin: "repository-synthetic";
  readonly id: string;
  readonly name: string;
  readonly category: PoiCategory;
  readonly anchor: GeoJsonPosition;
  readonly geometry: PoiBuildingGeometry;
}

export interface PoiBuildingRenderInput {
  readonly id: string;
  readonly name: string;
  readonly category: PoiCategory;
  readonly anchor?: GeoJsonPosition | null;
  readonly geometry?: PoiBuildingGeometry | null;
}

export type MapFallbackResult =
  | {
      readonly kind: "footprint";
      readonly anchor: GeoJsonPosition;
      readonly geometry: PoiBuildingGeometry;
    }
  | {
      readonly kind: "marker";
      readonly anchor: GeoJsonPosition;
      readonly message: "건물 영역 정보 없음";
    }
  | {
      readonly kind: "empty";
      readonly reason: "missing-anchor";
    };

export type MapBasemapMode = "local" | "maptiler";

export type MapBasemapLifecycle =
  | "local"
  | "unconfigured"
  | "loading"
  | "ready"
  | "error"
  | "local-fallback";

export type MapBasemapFailureReason =
  | "UNCONFIGURED"
  | "INVALID_CONFIG"
  | "UNSAFE_RUNTIME"
  | "STYLE_LOAD_FAILED"
  | "RENDERER_FAILURE"
  | "ATTEMPT_TIMEOUT";

export interface MapBasemapAttribution {
  readonly provider: {
    readonly text: "© MapTiler";
    readonly href: "https://www.maptiler.com/copyright/";
  };
  readonly data: {
    readonly text: "© OpenStreetMap contributors";
    readonly href: "https://www.openstreetmap.org/copyright";
  };
  readonly logo: {
    readonly visibility: "always-when-provider-visible";
    readonly href: "https://www.maptiler.com/";
    readonly assetSource: "https://media.maptiler.com/old/mediakit/logo/maptiler-logo.png";
    readonly assetSha256: "71c6ac61e6b2a15c993876840b5b079851d0b90aa6d63d38c739f5ad13da4cdc";
    readonly pixelWidth: 812;
    readonly pixelHeight: 212;
  };
}

export interface MapBasemapDefinition {
  readonly providerId: "maptiler";
  readonly styleId: "streets-v4";
  readonly styleUrlTemplate: "https://api.maptiler.com/maps/{styleId}/style.json?key={apiKey}";
  readonly resourceHosts: readonly ["api.maptiler.com"];
  readonly requiresPublicApiKey: true;
  readonly attribution: MapBasemapAttribution;
}

export interface MapBasemapConfigInput {
  readonly rawMode: string | undefined;
  readonly publicApiKey: string | undefined;
  readonly providerRequestsAllowed: boolean;
}

export type MapBasemapConfigResolution =
  | {
      readonly kind: "local";
      readonly mode: "local";
      readonly lifecycle: "local";
    }
  | {
      readonly kind: "failure";
      readonly mode: "maptiler" | null;
      readonly lifecycle: "unconfigured";
      readonly reason: "UNCONFIGURED" | "INVALID_CONFIG" | "UNSAFE_RUNTIME";
    }
  | {
      readonly kind: "provider";
      readonly mode: "maptiler";
      readonly lifecycle: "loading";
      readonly definition: MapBasemapDefinition;
    };

export type MapBasemapFailureCategory = "DECISION" | "VALIDATION" | "RESOURCE";

export interface MapBasemapDiagnostic {
  readonly category: MapBasemapFailureCategory;
  readonly reason: MapBasemapFailureReason;
  readonly message: string;
}
