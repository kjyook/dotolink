import {
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  PINPOP_V3_CARTOGRAPHY_REVISION,
  PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS,
  validatePinpopV3CartographyBudget,
  validatePinpopV3CartographyManifest,
} from "./v3-cartography-assets";
import type {
  PinpopV3CartographyAsset,
  PinpopV3CartographyManifest,
  PinpopV3CartographySemanticRole,
} from "./v3-cartography-assets";

export type PinpopV3CartographyGeometry =
  "background" | "polygon" | "line" | "point";

export type PinpopV3CartographyOperationProperty =
  "background-pattern" | "fill-pattern" | "line-pattern" | "icon-image";

export interface PinpopV3CartographySemanticRule {
  readonly sourceLayers: readonly string[];
  readonly acceptedClasses: readonly string[] | null;
  readonly geometry: PinpopV3CartographyGeometry;
  readonly semanticRole: PinpopV3CartographySemanticRole;
  readonly property: PinpopV3CartographyOperationProperty;
}

export interface PinpopV3CartographyThemeOperation {
  /** A request-local renderer handle, never a durable provider contract key. */
  readonly layerId: string;
  readonly semanticRole: PinpopV3CartographySemanticRole;
  readonly property: PinpopV3CartographyOperationProperty;
  readonly assetId: string;
}

export type PinpopV3CartographyThemeRejectionReason =
  | "INVALID_MANIFEST"
  | "INVALID_STYLE_DOCUMENT"
  | "DYNAMIC_PROVIDER_IMAGE_REFERENCE"
  | "PROVIDER_IMAGE_NAMESPACE_COLLISION"
  | "INSUFFICIENT_CORE_COVERAGE"
  | "ACTIVE_ASSET_BUDGET_EXCEEDED";

export type PinpopV3CartographyThemeResult =
  | {
      readonly kind: "mapped";
      readonly revision: typeof PINPOP_V3_CARTOGRAPHY_REVISION;
      readonly operations: readonly PinpopV3CartographyThemeOperation[];
      readonly coreCoverage: readonly PinpopV3CartographySemanticRole[];
      readonly activeAssets: readonly PinpopV3CartographyAsset[];
      readonly activeStats: {
        readonly activeAssetCount: number;
        readonly activeEncodedBytes: number;
        readonly activeDecodedPixels: number;
      };
    }
  | {
      readonly kind: "rejected";
      readonly reason: PinpopV3CartographyThemeRejectionReason;
      readonly fallback: "local";
    };

type OwnDataResult =
  | { readonly kind: "absent" }
  | { readonly kind: "data"; readonly value: unknown }
  | { readonly kind: "invalid" };

type StaticClassSelector =
  | { readonly kind: "absent" }
  | { readonly kind: "never" }
  | { readonly kind: "finite"; readonly values: ReadonlySet<string> }
  | { readonly kind: "unsafe" };

type StaticFilterTruth = "always-true" | "always-false" | "unknown";

type StaticPrimitive =
  | {
      readonly kind: "known";
      readonly value: boolean | number | string | null;
    }
  | { readonly kind: "unknown" };

type FilterDialect = "neutral" | "legacy" | "expression" | "mixed" | "unsafe";

type LayerVisibility = "visible" | "hidden" | "dynamic";

type LayerRenderContribution = "positive" | "none" | "unknown";

type LayerSymbolPlacement = "point" | "line" | "line-center" | null;

type ProviderFeatureGeometry = "Point" | "LineString" | "Polygon";

type NumericBound = {
  readonly value: number;
  readonly inclusive: boolean;
};

type ZoomInterval = {
  readonly minimum: NumericBound;
  readonly maximum: NumericBound;
};

type ClassConstraint = {
  readonly allowed: ReadonlySet<string> | null;
  readonly excluded: ReadonlySet<string>;
};

type FilterConstraintBranch = {
  readonly zoom: ZoomInterval;
  readonly geometries: ReadonlySet<ProviderFeatureGeometry>;
  readonly classes: ClassConstraint;
  /** False means a dynamic predicate still has to succeed at runtime. */
  readonly proven: boolean;
};

type FilterSatisfiability = "satisfiable" | "unsatisfiable" | "unknown";

type ValidatedStyleLayer = {
  readonly id: string;
  readonly type: string;
  readonly sourceLayer: string | null;
  readonly filter: unknown;
  readonly visibility: LayerVisibility;
  readonly renderContribution: LayerRenderContribution;
  /** Null for non-symbol layers. Missing symbol-placement resolves to point. */
  readonly symbolPlacement: LayerSymbolPlacement;
  readonly zoomRange: ZoomInterval;
};

type ValidatedStyle = {
  readonly layers: readonly ValidatedStyleLayer[];
};

type CartographyOperationCandidate = {
  readonly operation: PinpopV3CartographyThemeOperation;
  readonly coverageEligible: boolean;
};

const PROVIDER_IMAGE_PROPERTIES = {
  paint: ["background-pattern", "fill-pattern", "line-pattern"],
  layout: ["icon-image"],
} as const;

const LEGACY_IMAGE_TOKEN_PATTERN = /\{[^{}]+\}/;

const CORE_SEMANTIC_ROLES = [
  "water-area",
  "waterway-line",
  "road-line",
  "vegetation-area",
  "building-area",
  "poi-symbol",
  "public-transit-symbol",
  "public-transit-line",
] as const satisfies readonly PinpopV3CartographySemanticRole[];

const WATER_CLASSES = [
  "canal",
  "ditch",
  "dock",
  "drain",
  "lake",
  "ocean",
  "pond",
  "reef",
  "reservoir",
  "river",
  "stream",
  "swimming_pool",
] as const;

const WATERWAY_CLASSES = [
  "canal",
  "ditch",
  "drain",
  "river",
  "stream",
] as const;

const ROAD_CLASSES = [
  "bus_guideway",
  "busway",
  "minor",
  "motorway",
  "primary",
  "raceway",
  "secondary",
  "service",
  "tertiary",
  "trunk",
] as const;

const PATHWAY_CLASSES = [
  "bridleway",
  "corridor",
  "cycleway",
  "footway",
  "path",
  "pedestrian",
  "platform",
  "steps",
  "track",
] as const;

const GRASS_CLASSES = [
  "allotments",
  "fell",
  "garden",
  "golf_course",
  "grass",
  "grassland",
  "heath",
  "meadow",
  "park",
  "recreation_ground",
  "shrubbery",
  "tundra",
  "village_green",
] as const;

const RAILWAY_CLASSES = [
  "abandoned",
  "disused",
  "funicular",
  "light_rail",
  "miniature",
  "monorail",
  "narrow_gauge",
  "preserved",
  "rail",
  "roller_coaster",
  "tram",
  "turntable",
] as const;

const AERIALWAY_CLASSES = [
  "cable_car",
  "chair_lift",
  "drag_lift",
  "gondola",
  "goods",
  "j-bar",
  "magic_carpet",
  "mixed_lift",
  "platter",
  "rope_tow",
  "t-bar",
  "zip_line",
] as const;

export const PINPOP_V3_PLANET_V4_SEMANTIC_RULES = [
  {
    sourceLayers: [],
    acceptedClasses: null,
    geometry: "background",
    semanticRole: "surface-background",
    property: "background-pattern",
  },
  {
    sourceLayers: ["water"],
    acceptedClasses: WATER_CLASSES,
    geometry: "polygon",
    semanticRole: "water-area",
    property: "fill-pattern",
  },
  {
    sourceLayers: ["waterway"],
    acceptedClasses: WATERWAY_CLASSES,
    geometry: "line",
    semanticRole: "waterway-line",
    property: "line-pattern",
  },
  {
    sourceLayers: ["road"],
    acceptedClasses: ROAD_CLASSES,
    geometry: "line",
    semanticRole: "road-line",
    property: "line-pattern",
  },
  {
    sourceLayers: ["pathway"],
    acceptedClasses: PATHWAY_CLASSES,
    geometry: "line",
    semanticRole: "road-line",
    property: "line-pattern",
  },
  {
    sourceLayers: ["pedestrian"],
    acceptedClasses: PATHWAY_CLASSES,
    geometry: "polygon",
    semanticRole: "road-area",
    property: "fill-pattern",
  },
  {
    sourceLayers: ["vegetation", "forest", "wood", "farmland", "wetland"],
    acceptedClasses: null,
    geometry: "polygon",
    semanticRole: "vegetation-area",
    property: "fill-pattern",
  },
  {
    sourceLayers: ["grass"],
    acceptedClasses: GRASS_CLASSES,
    geometry: "polygon",
    semanticRole: "vegetation-area",
    property: "fill-pattern",
  },
  {
    sourceLayers: ["building"],
    acceptedClasses: null,
    geometry: "polygon",
    semanticRole: "building-area",
    property: "fill-pattern",
  },
  {
    sourceLayers: [
      "poi_accommodation",
      "poi_culture",
      "poi_education",
      "poi_food",
      "poi_healthcare",
      "poi_public",
      "poi_shopping",
      "poi_sport",
      "poi_tourism",
      "poi_transport",
    ],
    acceptedClasses: null,
    geometry: "point",
    semanticRole: "poi-symbol",
    property: "icon-image",
  },
  {
    sourceLayers: ["poi_station"],
    acceptedClasses: null,
    geometry: "point",
    semanticRole: "public-transit-symbol",
    property: "icon-image",
  },
  {
    sourceLayers: ["railway"],
    acceptedClasses: RAILWAY_CLASSES,
    geometry: "line",
    semanticRole: "public-transit-line",
    property: "line-pattern",
  },
  {
    sourceLayers: ["subway", "ferry"],
    acceptedClasses: null,
    geometry: "line",
    semanticRole: "public-transit-line",
    property: "line-pattern",
  },
  {
    sourceLayers: ["aerialway"],
    acceptedClasses: AERIALWAY_CLASSES,
    geometry: "line",
    semanticRole: "public-transit-line",
    property: "line-pattern",
  },
] as const satisfies readonly PinpopV3CartographySemanticRule[];

function isJsonRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function readOwnEnumerableData(record: object, key: string): OwnDataResult {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);

  if (descriptor === undefined || !descriptor.enumerable) {
    return { kind: "absent" };
  }

  if (!("value" in descriptor)) {
    return { kind: "invalid" };
  }

  return { kind: "data", value: descriptor.value };
}

function readArrayValue(
  values: readonly unknown[],
  index: number,
): OwnDataResult {
  return readOwnEnumerableData(values, String(index));
}

function reject(
  reason: PinpopV3CartographyThemeRejectionReason,
): PinpopV3CartographyThemeResult {
  return { kind: "rejected", reason, fallback: "local" };
}

function isLabelSourceLayer(sourceLayer: string): boolean {
  return (
    sourceLayer.endsWith("_label") ||
    sourceLayer === "building_number" ||
    sourceLayer === "road_exit"
  );
}

function validateProviderImageReferences(
  layer: Record<string, unknown>,
): PinpopV3CartographyThemeRejectionReason | null {
  for (const [containerKey, properties] of Object.entries(
    PROVIDER_IMAGE_PROPERTIES,
  )) {
    const container = readOwnEnumerableData(layer, containerKey);

    if (container.kind === "invalid") {
      return "INVALID_STYLE_DOCUMENT";
    }

    if (container.kind === "absent" || container.value === null) {
      continue;
    }

    if (!isJsonRecord(container.value)) {
      return "INVALID_STYLE_DOCUMENT";
    }

    for (const property of properties) {
      const reference = readOwnEnumerableData(container.value, property);

      if (reference.kind === "invalid") {
        return "INVALID_STYLE_DOCUMENT";
      }

      if (reference.kind === "absent" || reference.value === null) {
        continue;
      }

      if (Array.isArray(reference.value)) {
        return "DYNAMIC_PROVIDER_IMAGE_REFERENCE";
      }

      if (typeof reference.value !== "string") {
        return "INVALID_STYLE_DOCUMENT";
      }

      if (
        property === "icon-image" &&
        LEGACY_IMAGE_TOKEN_PATTERN.test(reference.value)
      ) {
        return "DYNAMIC_PROVIDER_IMAGE_REFERENCE";
      }

      if (reference.value.startsWith("pinpop-v3-")) {
        return "PROVIDER_IMAGE_NAMESPACE_COLLISION";
      }
    }
  }

  return null;
}

function readLayerVisibility(
  layer: Record<string, unknown>,
): LayerVisibility | null {
  const layout = readOwnEnumerableData(layer, "layout");

  if (layout.kind === "invalid") {
    return null;
  }

  if (layout.kind === "absent") {
    return "visible";
  }

  if (layout.value === null) {
    return "dynamic";
  }

  if (!isJsonRecord(layout.value)) {
    return null;
  }

  const visibility = readOwnEnumerableData(layout.value, "visibility");

  if (visibility.kind === "invalid") {
    return null;
  }

  if (visibility.kind === "absent" || visibility.value === "visible") {
    return "visible";
  }

  return visibility.value === "none" ? "hidden" : "dynamic";
}

function readLayerSymbolPlacement(
  layer: Record<string, unknown>,
  layerType: string,
): LayerSymbolPlacement | undefined {
  if (layerType !== "symbol") {
    return null;
  }

  const layout = readOwnEnumerableData(layer, "layout");

  if (layout.kind === "absent") {
    return "point";
  }

  if (
    layout.kind === "invalid" ||
    layout.value === null ||
    !isJsonRecord(layout.value)
  ) {
    return undefined;
  }

  const placement = readOwnEnumerableData(layout.value, "symbol-placement");

  if (placement.kind === "absent") {
    return "point";
  }

  if (
    placement.kind !== "data" ||
    (placement.value !== "point" &&
      placement.value !== "line" &&
      placement.value !== "line-center")
  ) {
    return undefined;
  }

  return placement.value;
}

function isNonEmptyString(value: unknown): value is string {
  return typeof value === "string" && value.trim() !== "";
}

function isNonEmptyStringArray(value: unknown): boolean {
  if (!Array.isArray(value) || value.length === 0) {
    return false;
  }

  for (let index = 0; index < value.length; index += 1) {
    const item = readArrayValue(value, index);

    if (item.kind !== "data" || !isNonEmptyString(item.value)) {
      return false;
    }
  }

  return true;
}

function isUsableVectorSourceDefinition(value: unknown): boolean {
  if (!isJsonRecord(value)) {
    return false;
  }

  const type = readOwnEnumerableData(value, "type");
  const url = readOwnEnumerableData(value, "url");
  const tiles = readOwnEnumerableData(value, "tiles");

  if (
    type.kind !== "data" ||
    type.value !== "vector" ||
    url.kind === "invalid" ||
    tiles.kind === "invalid" ||
    (url.kind === "data" && !isNonEmptyString(url.value)) ||
    (tiles.kind === "data" && !isNonEmptyStringArray(tiles.value))
  ) {
    return false;
  }

  return url.kind === "data" || tiles.kind === "data";
}

function hasValidLayerSourceBinding(
  layerType: string,
  source: OwnDataResult,
  sourceLayer: OwnDataResult,
  sources: Record<string, unknown>,
): boolean {
  if (source.kind === "invalid" || sourceLayer.kind === "invalid") {
    return false;
  }

  if (layerType === "background") {
    return source.kind === "absent" && sourceLayer.kind === "absent";
  }

  if (
    ![
      "circle",
      "color-relief",
      "fill",
      "fill-extrusion",
      "heatmap",
      "hillshade",
      "line",
      "raster",
      "symbol",
    ].includes(layerType)
  ) {
    return (
      (source.kind === "absent" ||
        (source.kind === "data" && isNonEmptyString(source.value))) &&
      (sourceLayer.kind === "absent" ||
        (sourceLayer.kind === "data" && isNonEmptyString(sourceLayer.value)))
    );
  }

  if (source.kind !== "data" || !isNonEmptyString(source.value)) {
    return false;
  }

  const sourceDefinition = readOwnEnumerableData(sources, source.value);

  if (
    sourceDefinition.kind !== "data" ||
    !isJsonRecord(sourceDefinition.value)
  ) {
    return false;
  }

  const sourceType = readOwnEnumerableData(sourceDefinition.value, "type");

  if (sourceType.kind !== "data" || !isNonEmptyString(sourceType.value)) {
    return false;
  }

  if (sourceLayer.kind === "data") {
    return (
      isNonEmptyString(sourceLayer.value) &&
      sourceType.value === "vector" &&
      isUsableVectorSourceDefinition(sourceDefinition.value)
    );
  }

  return sourceLayer.kind === "absent" && sourceType.value !== "vector";
}

function readStaticNumericGate(
  layer: Record<string, unknown>,
  containerKey: "layout" | "paint",
  property: string,
  maximum: number,
): LayerRenderContribution | null {
  const container = readOwnEnumerableData(layer, containerKey);

  if (container.kind === "invalid") {
    return null;
  }

  if (container.kind === "absent") {
    return "positive";
  }

  if (container.value === null) {
    return "unknown";
  }

  if (!isJsonRecord(container.value)) {
    return null;
  }

  const propertyValue = readOwnEnumerableData(container.value, property);

  if (propertyValue.kind === "invalid") {
    return null;
  }

  if (propertyValue.kind === "absent") {
    return "positive";
  }

  const staticValue = readStaticPrimitive(propertyValue.value);

  if (staticValue.kind === "unknown") {
    return Array.isArray(propertyValue.value) || propertyValue.value === null
      ? "unknown"
      : null;
  }

  if (
    typeof staticValue.value !== "number" ||
    !Number.isFinite(staticValue.value) ||
    staticValue.value < 0 ||
    staticValue.value > maximum
  ) {
    return null;
  }

  return staticValue.value === 0 ? "none" : "positive";
}

function readLayerZoomRange(
  layer: Record<string, unknown>,
): ZoomInterval | null {
  const minzoom = readOwnEnumerableData(layer, "minzoom");
  const maxzoom = readOwnEnumerableData(layer, "maxzoom");

  if (minzoom.kind === "invalid" || maxzoom.kind === "invalid") {
    return null;
  }

  const minimum = minzoom.kind === "absent" ? 0 : minzoom.value;
  const maximum = maxzoom.kind === "absent" ? 24 : maxzoom.value;

  if (
    typeof minimum !== "number" ||
    !Number.isFinite(minimum) ||
    minimum < 0 ||
    minimum > 24 ||
    typeof maximum !== "number" ||
    !Number.isFinite(maximum) ||
    maximum < 0 ||
    maximum > 24
  ) {
    return null;
  }

  return {
    minimum: { value: minimum, inclusive: true },
    maximum: { value: maximum, inclusive: false },
  };
}

function readLayerRenderContribution(
  layer: Record<string, unknown>,
  layerType: string,
  zoomRange: ZoomInterval,
): LayerRenderContribution | null {
  if (!isNonEmptyZoomInterval(zoomRange)) {
    return "none";
  }

  const gateSpecs: readonly (readonly ["layout" | "paint", string, number])[] =
    layerType === "background"
      ? [["paint", "background-opacity", 1]]
      : layerType === "fill"
        ? [
            ["paint", "fill-opacity", 1],
            ["paint", "fill-layer-opacity", 1],
          ]
        : layerType === "line"
          ? [
              ["paint", "line-opacity", 1],
              ["paint", "line-layer-opacity", 1],
              ["paint", "line-width", Number.POSITIVE_INFINITY],
            ]
          : layerType === "symbol"
            ? [
                ["paint", "icon-opacity", 1],
                ["layout", "icon-size", Number.POSITIVE_INFINITY],
              ]
            : [];
  let sawUnknown = false;

  for (const [containerKey, property, maximum] of gateSpecs) {
    const gate = readStaticNumericGate(layer, containerKey, property, maximum);

    if (gate === null || gate === "none") {
      return gate;
    }

    if (gate === "unknown") {
      sawUnknown = true;
    }
  }

  return sawUnknown ? "unknown" : "positive";
}

function validateStyle(style: unknown):
  | { readonly kind: "valid"; readonly style: ValidatedStyle }
  | {
      readonly kind: "rejected";
      readonly reason: PinpopV3CartographyThemeRejectionReason;
    } {
  if (!isJsonRecord(style)) {
    return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
  }

  const version = readOwnEnumerableData(style, "version");
  const sources = readOwnEnumerableData(style, "sources");
  const layers = readOwnEnumerableData(style, "layers");

  if (
    version.kind !== "data" ||
    version.value !== 8 ||
    sources.kind !== "data" ||
    !isJsonRecord(sources.value) ||
    layers.kind !== "data" ||
    !Array.isArray(layers.value) ||
    layers.value.length === 0
  ) {
    return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
  }

  const validatedLayers: ValidatedStyleLayer[] = [];
  const layerIds = new Set<string>();

  for (let index = 0; index < layers.value.length; index += 1) {
    const layerValue = readArrayValue(layers.value, index);

    if (layerValue.kind !== "data" || !isJsonRecord(layerValue.value)) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const imageReferenceIssue = validateProviderImageReferences(
      layerValue.value,
    );

    if (imageReferenceIssue !== null) {
      return { kind: "rejected", reason: imageReferenceIssue };
    }

    const id = readOwnEnumerableData(layerValue.value, "id");
    const type = readOwnEnumerableData(layerValue.value, "type");
    const source = readOwnEnumerableData(layerValue.value, "source");
    const sourceLayer = readOwnEnumerableData(layerValue.value, "source-layer");
    const filter = readOwnEnumerableData(layerValue.value, "filter");
    const visibility = readLayerVisibility(layerValue.value);

    if (
      id.kind !== "data" ||
      !isNonEmptyString(id.value) ||
      type.kind !== "data" ||
      !isNonEmptyString(type.value) ||
      filter.kind === "invalid" ||
      visibility === null ||
      !hasValidLayerSourceBinding(
        type.value,
        source,
        sourceLayer,
        sources.value,
      )
    ) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const zoomRange = readLayerZoomRange(layerValue.value);
    const symbolPlacement = readLayerSymbolPlacement(
      layerValue.value,
      type.value,
    );

    if (zoomRange === null || symbolPlacement === undefined) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const renderContribution = readLayerRenderContribution(
      layerValue.value,
      type.value,
      zoomRange,
    );

    if (renderContribution === null) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    if (layerIds.has(id.value)) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }
    layerIds.add(id.value);

    validatedLayers.push({
      id: id.value,
      type: type.value,
      sourceLayer:
        sourceLayer.kind === "data" && typeof sourceLayer.value === "string"
          ? sourceLayer.value
          : null,
      filter: filter.kind === "data" ? filter.value : undefined,
      visibility,
      renderContribution,
      symbolPlacement,
      zoomRange,
    });
  }

  return { kind: "valid", style: { layers: validatedLayers } };
}

function isExpressionClassGetter(value: unknown): boolean {
  if (!Array.isArray(value) || value.length !== 2) {
    return false;
  }

  const operator = readArrayValue(value, 0);
  const property = readArrayValue(value, 1);

  return (
    operator.kind === "data" &&
    operator.value === "get" &&
    property.kind === "data" &&
    property.value === "class"
  );
}

function readStringArray(value: unknown): readonly string[] | null {
  if (!Array.isArray(value)) {
    return null;
  }

  const values: string[] = [];

  for (let index = 0; index < value.length; index += 1) {
    const item = readArrayValue(value, index);

    if (item.kind !== "data" || typeof item.value !== "string") {
      return null;
    }
    values.push(item.value);
  }

  return values;
}

function mergeFilterDialects(
  left: FilterDialect,
  right: FilterDialect,
): FilterDialect {
  if (left === "unsafe" || right === "unsafe") {
    return "unsafe";
  }

  if (left === "mixed" || right === "mixed") {
    return "mixed";
  }

  if (left === "neutral") {
    return right;
  }

  if (right === "neutral" || left === right) {
    return left;
  }

  return "mixed";
}

function classifyFilterDialect(filter: unknown, depth = 0): FilterDialect {
  if (depth > 64) {
    return "unsafe";
  }

  if (!Array.isArray(filter) || filter.length === 0) {
    return "expression";
  }

  const operator = readArrayValue(filter, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return "unsafe";
  }

  if (operator.value === "all" || operator.value === "any") {
    let dialect: FilterDialect = "neutral";

    for (let index = 1; index < filter.length; index += 1) {
      const child = readArrayValue(filter, index);

      if (child.kind !== "data") {
        return "unsafe";
      }

      dialect = mergeFilterDialects(
        dialect,
        classifyFilterDialect(child.value, depth + 1),
      );
    }

    return dialect;
  }

  if (operator.value === "none") {
    let dialect: FilterDialect = "legacy";

    for (let index = 1; index < filter.length; index += 1) {
      const child = readArrayValue(filter, index);

      if (child.kind !== "data") {
        return "unsafe";
      }

      dialect = mergeFilterDialects(
        dialect,
        classifyFilterDialect(child.value, depth + 1),
      );
    }

    return dialect;
  }

  if (
    operator.value === "==" ||
    operator.value === "!=" ||
    operator.value === "<" ||
    operator.value === "<=" ||
    operator.value === ">" ||
    operator.value === ">="
  ) {
    const left = readArrayValue(filter, 1);
    const right = readArrayValue(filter, 2);

    if (left.kind !== "data" || right.kind !== "data") {
      return "unsafe";
    }

    return Array.isArray(left.value) || Array.isArray(right.value)
      ? "expression"
      : "legacy";
  }

  if (operator.value === "in") {
    const input = readArrayValue(filter, 1);

    if (input.kind !== "data" || filter.length < 3) {
      return "unsafe";
    }

    let isLegacyShape = typeof input.value === "string";

    for (let index = 2; index < filter.length; index += 1) {
      const item = readArrayValue(filter, index);

      if (item.kind !== "data") {
        return "unsafe";
      }

      if (Array.isArray(item.value)) {
        isLegacyShape = false;
      }
    }

    return isLegacyShape ? "legacy" : "expression";
  }

  if (operator.value === "!in") {
    const input = readArrayValue(filter, 1);

    if (
      filter.length < 3 ||
      input.kind !== "data" ||
      typeof input.value !== "string"
    ) {
      return "unsafe";
    }

    for (let index = 2; index < filter.length; index += 1) {
      const item = readArrayValue(filter, index);

      if (item.kind !== "data" || Array.isArray(item.value)) {
        return "unsafe";
      }
    }

    return "legacy";
  }

  if (operator.value === "has") {
    const property = readArrayValue(filter, 1);

    if (property.kind !== "data" || typeof property.value !== "string") {
      return "unsafe";
    }

    if (filter.length === 2) {
      return "neutral";
    }

    return filter.length === 3 && readArrayValue(filter, 2).kind === "data"
      ? "expression"
      : "unsafe";
  }

  if (operator.value === "!has") {
    const property = readArrayValue(filter, 1);
    return filter.length === 2 &&
      property.kind === "data" &&
      typeof property.value === "string"
      ? "legacy"
      : "unsafe";
  }

  return "expression";
}

function expressionContainsClass(value: unknown, depth = 0): boolean {
  if (depth > 64) {
    return true;
  }

  if (isExpressionClassGetter(value)) {
    return true;
  }

  if (!Array.isArray(value)) {
    return false;
  }

  for (let index = 0; index < value.length; index += 1) {
    const item = readArrayValue(value, index);

    if (
      item.kind !== "data" ||
      expressionContainsClass(item.value, depth + 1)
    ) {
      return true;
    }
  }

  return false;
}

function legacyFilterContainsClass(value: unknown, depth = 0): boolean {
  if (depth > 64) {
    return true;
  }

  if (!Array.isArray(value) || value.length === 0) {
    return false;
  }

  const operator = readArrayValue(value, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return true;
  }

  if (
    operator.value === "all" ||
    operator.value === "any" ||
    operator.value === "none"
  ) {
    for (let index = 1; index < value.length; index += 1) {
      const child = readArrayValue(value, index);

      if (
        child.kind !== "data" ||
        legacyFilterContainsClass(child.value, depth + 1)
      ) {
        return true;
      }
    }

    return false;
  }

  if (
    operator.value === "==" ||
    operator.value === "!=" ||
    operator.value === "<" ||
    operator.value === "<=" ||
    operator.value === ">" ||
    operator.value === ">=" ||
    operator.value === "in" ||
    operator.value === "!in" ||
    operator.value === "has" ||
    operator.value === "!has"
  ) {
    const property = readArrayValue(value, 1);
    return property.kind !== "data" || property.value === "class";
  }

  return false;
}

function filterContainsClass(
  filter: unknown,
  dialect: Exclude<FilterDialect, "neutral" | "mixed" | "unsafe">,
): boolean {
  return dialect === "legacy"
    ? legacyFilterContainsClass(filter)
    : expressionContainsClass(filter);
}

function areEqualStaticPrimitiveValues(
  left: StaticPrimitive,
  right: StaticPrimitive,
): boolean {
  return (
    left.kind === "known" &&
    right.kind === "known" &&
    Object.is(left.value, right.value)
  );
}

function readUniformBranchPrimitive(
  expression: readonly unknown[],
  operator: "case" | "match" | "step" | "interpolate",
  depth: number,
): StaticPrimitive {
  const outputIndexes: number[] = [];

  if (operator === "case") {
    if (expression.length < 4 || expression.length % 2 !== 0) {
      return { kind: "unknown" };
    }

    for (let index = 2; index < expression.length - 1; index += 2) {
      outputIndexes.push(index);
    }
    outputIndexes.push(expression.length - 1);
  } else if (operator === "match") {
    if (expression.length < 5 || expression.length % 2 === 0) {
      return { kind: "unknown" };
    }

    for (let index = 3; index < expression.length - 1; index += 2) {
      outputIndexes.push(index);
    }
    outputIndexes.push(expression.length - 1);
  } else if (operator === "step") {
    if (expression.length < 3 || expression.length % 2 === 0) {
      return { kind: "unknown" };
    }

    for (let index = 2; index < expression.length; index += 2) {
      outputIndexes.push(index);
    }
  } else {
    if (expression.length < 7 || expression.length % 2 === 0) {
      return { kind: "unknown" };
    }

    for (let index = 4; index < expression.length; index += 2) {
      outputIndexes.push(index);
    }
  }

  let uniform: StaticPrimitive | null = null;

  for (const index of outputIndexes) {
    const output = readArrayValue(expression, index);

    if (output.kind !== "data") {
      return { kind: "unknown" };
    }

    const primitive = readStaticPrimitive(output.value, depth + 1);

    if (primitive.kind === "unknown") {
      return primitive;
    }

    if (uniform === null) {
      uniform = primitive;
    } else if (!areEqualStaticPrimitiveValues(uniform, primitive)) {
      return { kind: "unknown" };
    }
  }

  return uniform ?? { kind: "unknown" };
}

function readStaticPrimitive(value: unknown, depth = 0): StaticPrimitive {
  // String operands are ambiguous with legacy property filters such as
  // ["==", "class", "primary"], so only unambiguous literals are folded.
  if (
    value === null ||
    typeof value === "boolean" ||
    (typeof value === "number" && Number.isFinite(value))
  ) {
    return { kind: "known", value };
  }

  if (!Array.isArray(value) || value.length === 0 || depth > 64) {
    return { kind: "unknown" };
  }

  const operator = readArrayValue(value, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return { kind: "unknown" };
  }

  if (operator.value === "literal" && value.length === 2) {
    const literal = readArrayValue(value, 1);

    if (
      literal.kind === "data" &&
      (literal.value === null ||
        typeof literal.value === "boolean" ||
        typeof literal.value === "string" ||
        (typeof literal.value === "number" && Number.isFinite(literal.value)))
    ) {
      return { kind: "known", value: literal.value };
    }

    return { kind: "unknown" };
  }

  if (operator.value === "coalesce" && value.length >= 2) {
    for (let index = 1; index < value.length; index += 1) {
      const input = readArrayValue(value, index);

      if (input.kind !== "data") {
        return { kind: "unknown" };
      }

      const primitive = readStaticPrimitive(input.value, depth + 1);

      if (primitive.kind === "unknown") {
        return primitive;
      }

      if (primitive.value !== null) {
        return primitive;
      }
    }

    return { kind: "known", value: null };
  }

  if (
    operator.value === "boolean" ||
    operator.value === "number" ||
    operator.value === "string"
  ) {
    for (let index = 1; index < value.length; index += 1) {
      const input = readArrayValue(value, index);

      if (input.kind !== "data") {
        return { kind: "unknown" };
      }

      const primitive = readStaticPrimitive(input.value, depth + 1);

      if (primitive.kind === "unknown") {
        return primitive;
      }

      if (typeof primitive.value === operator.value) {
        return primitive;
      }
    }

    return { kind: "unknown" };
  }

  if (
    operator.value === "case" ||
    operator.value === "match" ||
    operator.value === "step" ||
    operator.value === "interpolate"
  ) {
    return readUniformBranchPrimitive(value, operator.value, depth);
  }

  if (
    operator.value === "!" ||
    operator.value === "all" ||
    operator.value === "any" ||
    operator.value === "==" ||
    operator.value === "!=" ||
    operator.value === "<" ||
    operator.value === "<=" ||
    operator.value === ">" ||
    operator.value === ">="
  ) {
    const truth = evaluateStaticFilterTruth(value, depth + 1);

    return truth === "always-true"
      ? { kind: "known", value: true }
      : truth === "always-false"
        ? { kind: "known", value: false }
        : { kind: "unknown" };
  }

  return { kind: "unknown" };
}

function evaluateStaticComparison(
  filter: readonly unknown[],
  operator: "==" | "!=" | "<" | "<=" | ">" | ">=",
): StaticFilterTruth {
  if (filter.length !== 3) {
    return "unknown";
  }

  const left = readArrayValue(filter, 1);
  const right = readArrayValue(filter, 2);

  if (left.kind !== "data" || right.kind !== "data") {
    return "unknown";
  }

  const leftPrimitive = readStaticPrimitive(left.value);
  const rightPrimitive = readStaticPrimitive(right.value);

  if (
    leftPrimitive.kind !== "known" ||
    rightPrimitive.kind !== "known" ||
    typeof leftPrimitive.value !== typeof rightPrimitive.value
  ) {
    return "unknown";
  }

  let result: boolean;

  switch (operator) {
    case "==":
      result = leftPrimitive.value === rightPrimitive.value;
      break;
    case "!=":
      result = leftPrimitive.value !== rightPrimitive.value;
      break;
    case "<":
    case "<=":
    case ">":
    case ">=": {
      if (!(
        typeof leftPrimitive.value === "number" &&
        typeof rightPrimitive.value === "number"
      )) {
        return "unknown";
      }

      result =
        operator === "<"
          ? leftPrimitive.value < rightPrimitive.value
          : operator === "<="
            ? leftPrimitive.value <= rightPrimitive.value
            : operator === ">"
              ? leftPrimitive.value > rightPrimitive.value
              : leftPrimitive.value >= rightPrimitive.value;
      break;
    }
  }

  return result ? "always-true" : "always-false";
}

function isEmptyLiteralArray(value: unknown): boolean {
  if (!Array.isArray(value) || value.length !== 2) {
    return false;
  }

  const operator = readArrayValue(value, 0);
  const literal = readArrayValue(value, 1);

  return (
    operator.kind === "data" &&
    operator.value === "literal" &&
    literal.kind === "data" &&
    Array.isArray(literal.value) &&
    literal.value.length === 0
  );
}

function evaluateUnconditionallyFalseBranches(
  filter: readonly unknown[],
  operator: "case" | "match" | "step",
  depth: number,
): StaticFilterTruth {
  const isValidShape =
    operator === "case"
      ? filter.length >= 4 && filter.length % 2 === 0
      : filter.length >= 5 && filter.length % 2 === 1;

  if (!isValidShape) {
    return "unknown";
  }

  const firstOutput = operator === "match" ? 3 : 2;

  for (let index = firstOutput; index < filter.length - 1; index += 2) {
    const output = readArrayValue(filter, index);

    if (
      output.kind !== "data" ||
      evaluateStaticFilterTruth(output.value, depth + 1) !== "always-false"
    ) {
      return "unknown";
    }
  }

  const fallback = readArrayValue(filter, filter.length - 1);

  return fallback.kind === "data" &&
    evaluateStaticFilterTruth(fallback.value, depth + 1) === "always-false"
    ? "always-false"
    : "unknown";
}

function evaluateStaticFilterTruth(
  filter: unknown,
  depth = 0,
): StaticFilterTruth {
  if (typeof filter === "boolean") {
    return filter ? "always-true" : "always-false";
  }

  if (!Array.isArray(filter) || filter.length === 0 || depth > 64) {
    return "unknown";
  }

  const operator = readArrayValue(filter, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return "unknown";
  }

  if (
    operator.value === "coalesce" ||
    operator.value === "literal" ||
    operator.value === "boolean" ||
    operator.value === "case" ||
    operator.value === "match" ||
    operator.value === "step"
  ) {
    const primitive = readStaticPrimitive(filter, depth + 1);

    if (primitive.kind === "known" && typeof primitive.value === "boolean") {
      return primitive.value ? "always-true" : "always-false";
    }
  }

  if (operator.value === "all" || operator.value === "any") {
    let sawUnknown = false;

    for (let index = 1; index < filter.length; index += 1) {
      const child = readArrayValue(filter, index);

      if (child.kind !== "data") {
        return "unknown";
      }

      const truth = evaluateStaticFilterTruth(child.value, depth + 1);

      if (
        (operator.value === "all" && truth === "always-false") ||
        (operator.value === "any" && truth === "always-true")
      ) {
        return truth;
      }

      if (truth === "unknown") {
        sawUnknown = true;
      }
    }

    if (sawUnknown) {
      return "unknown";
    }

    return operator.value === "all" ? "always-true" : "always-false";
  }

  if (operator.value === "!") {
    if (filter.length !== 2) {
      return "unknown";
    }

    const input = readArrayValue(filter, 1);

    if (input.kind !== "data") {
      return "unknown";
    }

    const truth = evaluateStaticFilterTruth(input.value, depth + 1);

    return truth === "always-true"
      ? "always-false"
      : truth === "always-false"
        ? "always-true"
        : "unknown";
  }

  if (operator.value === "in") {
    if (filter.length === 2) {
      const property = readArrayValue(filter, 1);

      return property.kind === "data" && typeof property.value === "string"
        ? "always-false"
        : "unknown";
    }

    if (filter.length === 3) {
      const haystack = readArrayValue(filter, 2);

      if (haystack.kind === "data" && isEmptyLiteralArray(haystack.value)) {
        return "always-false";
      }
    }
  }

  if (operator.value === "!in" && filter.length === 2) {
    const property = readArrayValue(filter, 1);

    return property.kind === "data" && typeof property.value === "string"
      ? "always-true"
      : "unknown";
  }

  if (
    operator.value === "case" ||
    operator.value === "match" ||
    operator.value === "step"
  ) {
    return evaluateUnconditionallyFalseBranches(filter, operator.value, depth);
  }

  if (
    operator.value === "==" ||
    operator.value === "!=" ||
    operator.value === "<" ||
    operator.value === "<=" ||
    operator.value === ">" ||
    operator.value === ">="
  ) {
    return evaluateStaticComparison(filter, operator.value);
  }

  return "unknown";
}

function isDataDrivenFilterOperand(value: unknown): boolean {
  if (!Array.isArray(value) || value.length === 0) {
    return false;
  }

  const operator = readArrayValue(value, 0);

  return (
    operator.kind === "data" &&
    typeof operator.value === "string" &&
    [
      "feature-state",
      "geometry-type",
      "get",
      "global-state",
      "id",
      "line-progress",
      "properties",
      "raster-particle-speed",
      "raster-value",
      "zoom",
    ].includes(operator.value)
  );
}

const PROVIDER_FEATURE_GEOMETRIES = [
  "Point",
  "LineString",
  "Polygon",
] as const satisfies readonly ProviderFeatureGeometry[];

const MAX_FILTER_CONSTRAINT_BRANCHES = 128;

function universalZoomInterval(): ZoomInterval {
  return {
    minimum: { value: Number.NEGATIVE_INFINITY, inclusive: false },
    maximum: { value: Number.POSITIVE_INFINITY, inclusive: false },
  };
}

function universalConstraintBranch(proven: boolean): FilterConstraintBranch {
  return {
    zoom: universalZoomInterval(),
    geometries: new Set(PROVIDER_FEATURE_GEOMETRIES),
    classes: { allowed: null, excluded: new Set() },
    proven,
  };
}

function isNonEmptyZoomInterval(interval: ZoomInterval): boolean {
  if (interval.minimum.value < interval.maximum.value) {
    return true;
  }

  return (
    interval.minimum.value === interval.maximum.value &&
    interval.minimum.inclusive &&
    interval.maximum.inclusive
  );
}

function intersectZoomIntervals(
  left: ZoomInterval,
  right: ZoomInterval,
): ZoomInterval | null {
  const minimum =
    left.minimum.value > right.minimum.value
      ? left.minimum
      : right.minimum.value > left.minimum.value
        ? right.minimum
        : {
            value: left.minimum.value,
            inclusive: left.minimum.inclusive && right.minimum.inclusive,
          };
  const maximum =
    left.maximum.value < right.maximum.value
      ? left.maximum
      : right.maximum.value < left.maximum.value
        ? right.maximum
        : {
            value: left.maximum.value,
            inclusive: left.maximum.inclusive && right.maximum.inclusive,
          };
  const intersection = { minimum, maximum };

  return isNonEmptyZoomInterval(intersection) ? intersection : null;
}

function intersectClassConstraints(
  left: ClassConstraint,
  right: ClassConstraint,
): ClassConstraint | null {
  const excluded = new Set([...left.excluded, ...right.excluded]);
  let allowed: ReadonlySet<string> | null;

  if (left.allowed === null) {
    allowed = right.allowed;
  } else if (right.allowed === null) {
    allowed = left.allowed;
  } else {
    allowed = intersectSets(left.allowed, right.allowed);
  }

  if (allowed !== null) {
    allowed = new Set([...allowed].filter((value) => !excluded.has(value)));

    if (allowed.size === 0) {
      return null;
    }
  }

  return { allowed, excluded };
}

function mergeConstraintBranches(
  left: FilterConstraintBranch,
  right: FilterConstraintBranch,
): FilterConstraintBranch | null {
  const zoom = intersectZoomIntervals(left.zoom, right.zoom);
  const geometries = intersectSets(left.geometries, right.geometries);
  const classes = intersectClassConstraints(left.classes, right.classes);

  if (zoom === null || geometries.size === 0 || classes === null) {
    return null;
  }

  return {
    zoom,
    geometries,
    classes,
    proven: left.proven && right.proven,
  };
}

function combineConstraintConjunction(
  left: readonly FilterConstraintBranch[],
  right: readonly FilterConstraintBranch[],
): readonly FilterConstraintBranch[] {
  if (left.length === 0 || right.length === 0) {
    return [];
  }

  if (left.length * right.length > MAX_FILTER_CONSTRAINT_BRANCHES) {
    return [universalConstraintBranch(false)];
  }

  const combined: FilterConstraintBranch[] = [];

  for (const leftBranch of left) {
    for (const rightBranch of right) {
      const merged = mergeConstraintBranches(leftBranch, rightBranch);

      if (merged !== null) {
        combined.push(merged);
      }
    }
  }

  return combined;
}

function combineConstraintDisjunction(
  branches: readonly FilterConstraintBranch[],
  next: readonly FilterConstraintBranch[],
): readonly FilterConstraintBranch[] {
  if (branches.length + next.length > MAX_FILTER_CONSTRAINT_BRANCHES) {
    return [universalConstraintBranch(false)];
  }

  return [...branches, ...next];
}

type FilterConstraintDimension = "class" | "geometry" | "zoom" | "other";

type FilterConstraintOperand =
  | {
      readonly kind: "dimension";
      readonly dimension: FilterConstraintDimension;
    }
  | {
      readonly kind: "literal";
      readonly value: boolean | number | string | null;
    }
  | { readonly kind: "invalid" };

function readFilterLiteral(value: unknown): FilterConstraintOperand {
  if (
    value === null ||
    typeof value === "string" ||
    typeof value === "boolean" ||
    (typeof value === "number" && Number.isFinite(value))
  ) {
    return { kind: "literal", value };
  }

  if (!Array.isArray(value) || value.length !== 2) {
    return { kind: "invalid" };
  }

  const operator = readArrayValue(value, 0);
  const literal = readArrayValue(value, 1);

  return operator.kind === "data" &&
    operator.value === "literal" &&
    literal.kind === "data" &&
    (literal.value === null ||
      typeof literal.value === "string" ||
      typeof literal.value === "boolean" ||
      (typeof literal.value === "number" && Number.isFinite(literal.value)))
    ? { kind: "literal", value: literal.value }
    : { kind: "invalid" };
}

function readLegacyFilterDimension(value: unknown): FilterConstraintOperand {
  if (!isNonEmptyString(value)) {
    return { kind: "invalid" };
  }

  return {
    kind: "dimension",
    dimension:
      value === "class" ? "class" : value === "$type" ? "geometry" : "other",
  };
}

function readExpressionFilterOperand(value: unknown): FilterConstraintOperand {
  const literal = readFilterLiteral(value);

  if (literal.kind === "literal") {
    return literal;
  }

  if (!Array.isArray(value) || value.length === 0) {
    return { kind: "invalid" };
  }

  if (isExpressionClassGetter(value)) {
    return { kind: "dimension", dimension: "class" };
  }

  const operator = readArrayValue(value, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return { kind: "invalid" };
  }

  if (operator.value === "geometry-type" && value.length === 1) {
    return { kind: "dimension", dimension: "geometry" };
  }

  if (operator.value === "zoom" && value.length === 1) {
    return { kind: "dimension", dimension: "zoom" };
  }

  return isDataDrivenFilterOperand(value)
    ? { kind: "dimension", dimension: "other" }
    : { kind: "invalid" };
}

type ComparisonOperator = "==" | "!=" | "<" | "<=" | ">" | ">=";

function reverseComparisonOperator(
  operator: ComparisonOperator,
): ComparisonOperator {
  switch (operator) {
    case "<":
      return ">";
    case "<=":
      return ">=";
    case ">":
      return "<";
    case ">=":
      return "<=";
    default:
      return operator;
  }
}

function negateComparisonOperator(
  operator: ComparisonOperator,
): ComparisonOperator {
  switch (operator) {
    case "==":
      return "!=";
    case "!=":
      return "==";
    case "<":
      return ">=";
    case "<=":
      return ">";
    case ">":
      return "<=";
    case ">=":
      return "<";
  }
}

function zoomConstraintBranches(
  operator: ComparisonOperator,
  value: number,
): readonly FilterConstraintBranch[] {
  const branch = universalConstraintBranch(true);
  const below: ZoomInterval = {
    minimum: { value: Number.NEGATIVE_INFINITY, inclusive: false },
    maximum: {
      value,
      inclusive: operator === "<=" || operator === "!=",
    },
  };
  const above: ZoomInterval = {
    minimum: {
      value,
      inclusive: operator === ">=" || operator === "!=",
    },
    maximum: { value: Number.POSITIVE_INFINITY, inclusive: false },
  };

  switch (operator) {
    case "==":
      return [
        {
          ...branch,
          zoom: {
            minimum: { value, inclusive: true },
            maximum: { value, inclusive: true },
          },
        },
      ];
    case "!=":
      return [
        {
          ...branch,
          zoom: { ...below, maximum: { value, inclusive: false } },
        },
        {
          ...branch,
          zoom: { ...above, minimum: { value, inclusive: false } },
        },
      ];
    case "<":
    case "<=":
      return [{ ...branch, zoom: below }];
    case ">":
    case ">=":
      return [{ ...branch, zoom: above }];
  }
}

function classConstraintBranches(
  operator: ComparisonOperator,
  value: unknown,
): readonly FilterConstraintBranch[] {
  if (typeof value !== "string") {
    return [universalConstraintBranch(false)];
  }

  const branch = universalConstraintBranch(true);

  if (operator === "==") {
    return [
      {
        ...branch,
        classes: { allowed: new Set([value]), excluded: new Set() },
      },
    ];
  }

  if (operator === "!=") {
    return [
      {
        ...branch,
        classes: { allowed: null, excluded: new Set([value]) },
      },
    ];
  }

  return [universalConstraintBranch(false)];
}

function geometryConstraintBranches(
  operator: ComparisonOperator,
  value: unknown,
): readonly FilterConstraintBranch[] {
  if (
    typeof value !== "string" ||
    !PROVIDER_FEATURE_GEOMETRIES.includes(value as ProviderFeatureGeometry)
  ) {
    return operator === "!="
      ? [universalConstraintBranch(true)]
      : operator === "=="
        ? []
        : [universalConstraintBranch(false)];
  }

  const geometry = value as ProviderFeatureGeometry;
  const branch = universalConstraintBranch(true);

  if (operator === "==") {
    return [{ ...branch, geometries: new Set([geometry]) }];
  }

  if (operator === "!=") {
    return [
      {
        ...branch,
        geometries: new Set(
          PROVIDER_FEATURE_GEOMETRIES.filter(
            (candidate) => candidate !== geometry,
          ),
        ),
      },
    ];
  }

  return [universalConstraintBranch(false)];
}

function evaluateLiteralComparison(
  operator: ComparisonOperator,
  left: boolean | number | string | null,
  right: boolean | number | string | null,
): boolean | null {
  if (operator === "==" || operator === "!=") {
    return operator === "==" ? Object.is(left, right) : !Object.is(left, right);
  }

  if (
    typeof left !== typeof right ||
    !(
      (typeof left === "number" && typeof right === "number") ||
      (typeof left === "string" && typeof right === "string")
    )
  ) {
    return null;
  }

  return operator === "<"
    ? left < right
    : operator === "<="
      ? left <= right
      : operator === ">"
        ? left > right
        : left >= right;
}

function analyzeComparisonConstraints(
  filter: readonly unknown[],
  operator: ComparisonOperator,
  dialect: Exclude<FilterDialect, "mixed" | "unsafe">,
): readonly FilterConstraintBranch[] {
  if (filter.length !== 3) {
    return [universalConstraintBranch(false)];
  }

  const leftValue = readArrayValue(filter, 1);
  const rightValue = readArrayValue(filter, 2);

  if (leftValue.kind !== "data" || rightValue.kind !== "data") {
    return [universalConstraintBranch(false)];
  }

  let left: FilterConstraintOperand;
  let right: FilterConstraintOperand;

  if (dialect === "legacy") {
    left = readLegacyFilterDimension(leftValue.value);
    right = readFilterLiteral(rightValue.value);
  } else {
    left = readExpressionFilterOperand(leftValue.value);
    right = readExpressionFilterOperand(rightValue.value);
  }

  if (left.kind === "literal" && right.kind === "literal") {
    const result = evaluateLiteralComparison(operator, left.value, right.value);

    return result === null
      ? [universalConstraintBranch(false)]
      : result
        ? [universalConstraintBranch(true)]
        : [];
  }

  if (left.kind === "literal" && right.kind === "dimension") {
    return analyzeDimensionComparison(
      right.dimension,
      reverseComparisonOperator(operator),
      left.value,
    );
  }

  if (left.kind === "dimension" && right.kind === "literal") {
    return analyzeDimensionComparison(left.dimension, operator, right.value);
  }

  return [universalConstraintBranch(false)];
}

function analyzeDimensionComparison(
  dimension: FilterConstraintDimension,
  operator: ComparisonOperator,
  value: boolean | number | string | null,
): readonly FilterConstraintBranch[] {
  if (dimension === "zoom") {
    return typeof value === "number"
      ? zoomConstraintBranches(operator, value)
      : [universalConstraintBranch(false)];
  }

  if (dimension === "geometry") {
    return geometryConstraintBranches(operator, value);
  }

  if (dimension === "class") {
    return classConstraintBranches(operator, value);
  }

  return [universalConstraintBranch(false)];
}

function readLiteralArray(value: unknown): readonly unknown[] | null {
  if (!Array.isArray(value) || value.length !== 2) {
    return null;
  }

  const operator = readArrayValue(value, 0);
  const literal = readArrayValue(value, 1);

  return operator.kind === "data" &&
    operator.value === "literal" &&
    literal.kind === "data" &&
    Array.isArray(literal.value)
    ? literal.value
    : null;
}

function constraintBranchesForMembership(
  dimension: FilterConstraintDimension,
  values: readonly unknown[],
  negated: boolean,
): readonly FilterConstraintBranch[] {
  if (dimension === "other") {
    if (values.length === 0) {
      return negated ? [universalConstraintBranch(true)] : [];
    }

    return [universalConstraintBranch(false)];
  }

  if (dimension === "class") {
    if (values.some((value) => typeof value !== "string")) {
      return [universalConstraintBranch(false)];
    }

    const classes = new Set(values as readonly string[]);

    if (classes.size === 0) {
      return negated ? [universalConstraintBranch(true)] : [];
    }

    const branch = universalConstraintBranch(true);
    return [
      {
        ...branch,
        classes: negated
          ? { allowed: null, excluded: classes }
          : { allowed: classes, excluded: new Set() },
      },
    ];
  }

  if (dimension === "geometry") {
    if (values.some((value) => typeof value !== "string")) {
      return [universalConstraintBranch(false)];
    }

    const included = new Set(
      (values as readonly string[]).filter((value) =>
        PROVIDER_FEATURE_GEOMETRIES.includes(value as ProviderFeatureGeometry),
      ) as readonly ProviderFeatureGeometry[],
    );
    const geometries = negated
      ? new Set(
          PROVIDER_FEATURE_GEOMETRIES.filter(
            (geometry) => !included.has(geometry),
          ),
        )
      : included;

    return geometries.size === 0
      ? []
      : [
          {
            ...universalConstraintBranch(true),
            geometries,
          },
        ];
  }

  if (values.some((value) => typeof value !== "number")) {
    return [universalConstraintBranch(false)];
  }

  if (negated) {
    let branches: readonly FilterConstraintBranch[] = [
      universalConstraintBranch(true),
    ];

    for (const value of new Set(values as readonly number[])) {
      branches = combineConstraintConjunction(
        branches,
        zoomConstraintBranches("!=", value),
      );
    }

    return branches;
  }

  return [...new Set(values as readonly number[])].flatMap((value) =>
    zoomConstraintBranches("==", value),
  );
}

function analyzeMembershipConstraints(
  filter: readonly unknown[],
  dialect: Exclude<FilterDialect, "mixed" | "unsafe">,
  negated: boolean,
): readonly FilterConstraintBranch[] {
  const input = readArrayValue(filter, 1);

  if (input.kind !== "data") {
    return [universalConstraintBranch(false)];
  }

  if (dialect === "legacy") {
    const dimension = readLegacyFilterDimension(input.value);

    if (dimension.kind !== "dimension") {
      return [universalConstraintBranch(false)];
    }

    const values: unknown[] = [];

    for (let index = 2; index < filter.length; index += 1) {
      const item = readArrayValue(filter, index);
      const literal =
        item.kind === "data" ? readFilterLiteral(item.value) : null;

      if (literal === null || literal.kind !== "literal") {
        return [universalConstraintBranch(false)];
      }
      values.push(literal.value);
    }

    return constraintBranchesForMembership(
      dimension.dimension,
      values,
      negated,
    );
  }

  if (filter.length !== 3) {
    return [universalConstraintBranch(false)];
  }

  const dimension = readExpressionFilterOperand(input.value);
  const haystack = readArrayValue(filter, 2);
  const values =
    haystack.kind === "data" ? readLiteralArray(haystack.value) : null;

  return dimension.kind === "dimension" && values !== null
    ? constraintBranchesForMembership(dimension.dimension, values, negated)
    : [universalConstraintBranch(false)];
}

function analyzeFilterConstraintBranches(
  filter: unknown,
  dialect: Exclude<FilterDialect, "mixed" | "unsafe">,
  depth = 0,
): readonly FilterConstraintBranch[] {
  if (filter === undefined || filter === null) {
    return [universalConstraintBranch(true)];
  }

  const truth = evaluateStaticFilterTruth(filter, depth);

  if (truth === "always-true") {
    return [universalConstraintBranch(true)];
  }

  if (truth === "always-false") {
    return [];
  }

  if (!Array.isArray(filter) || filter.length === 0 || depth > 64) {
    return [universalConstraintBranch(false)];
  }

  const operator = readArrayValue(filter, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return [universalConstraintBranch(false)];
  }

  if (operator.value === "all" || operator.value === "any") {
    let branches: readonly FilterConstraintBranch[] =
      operator.value === "all" ? [universalConstraintBranch(true)] : [];

    for (let index = 1; index < filter.length; index += 1) {
      const child = readArrayValue(filter, index);

      if (child.kind !== "data") {
        return [universalConstraintBranch(false)];
      }

      const childBranches = analyzeFilterConstraintBranches(
        child.value,
        dialect,
        depth + 1,
      );
      branches =
        operator.value === "all"
          ? combineConstraintConjunction(branches, childBranches)
          : combineConstraintDisjunction(branches, childBranches);
    }

    return branches;
  }

  if (
    operator.value === "==" ||
    operator.value === "!=" ||
    operator.value === "<" ||
    operator.value === "<=" ||
    operator.value === ">" ||
    operator.value === ">="
  ) {
    return analyzeComparisonConstraints(filter, operator.value, dialect);
  }

  if (operator.value === "in" || operator.value === "!in") {
    return analyzeMembershipConstraints(
      filter,
      dialect,
      operator.value === "!in",
    );
  }

  if (operator.value === "!" && filter.length === 2) {
    const child = readArrayValue(filter, 1);

    if (child.kind === "data" && Array.isArray(child.value)) {
      const childOperator = readArrayValue(child.value, 0);

      if (
        childOperator.kind === "data" &&
        (childOperator.value === "==" ||
          childOperator.value === "!=" ||
          childOperator.value === "<" ||
          childOperator.value === "<=" ||
          childOperator.value === ">" ||
          childOperator.value === ">=")
      ) {
        return analyzeComparisonConstraints(
          child.value,
          negateComparisonOperator(childOperator.value),
          dialect,
        );
      }
    }

    return [universalConstraintBranch(false)];
  }

  if (operator.value === "match" && dialect === "expression") {
    const selector = parseMatchSelector(filter);

    if (selector.kind === "never") {
      return [];
    }

    if (selector.kind === "finite") {
      return constraintBranchesForMembership(
        "class",
        [...selector.values],
        false,
      );
    }
  }

  if (operator.value === "has") {
    const property = readArrayValue(filter, 1);
    const object = readArrayValue(filter, 2);

    if (
      property.kind === "data" &&
      isNonEmptyString(property.value) &&
      (filter.length === 2 ||
        (filter.length === 3 &&
          object.kind === "data" &&
          isDataDrivenFilterOperand(object.value)))
    ) {
      return [universalConstraintBranch(false)];
    }
  }

  return [universalConstraintBranch(false)];
}

function evaluateFilterSatisfiability(
  filter: unknown,
  layer: Pick<ValidatedStyleLayer, "zoomRange">,
  geometry: PinpopV3CartographyGeometry,
): FilterSatisfiability {
  const truth = evaluateStaticFilterTruth(filter);
  let filterBranches: readonly FilterConstraintBranch[];

  if (truth === "always-true" || filter === undefined || filter === null) {
    filterBranches = [universalConstraintBranch(true)];
  } else if (truth === "always-false") {
    filterBranches = [];
  } else {
    const dialect = classifyFilterDialect(filter);
    filterBranches =
      dialect === "mixed" || dialect === "unsafe"
        ? [universalConstraintBranch(false)]
        : analyzeFilterConstraintBranches(filter, dialect);
  }

  const providerGeometry: ProviderFeatureGeometry | null =
    geometry === "polygon"
      ? "Polygon"
      : geometry === "line"
        ? "LineString"
        : geometry === "point"
          ? "Point"
          : null;
  const layerBranch: FilterConstraintBranch = {
    ...universalConstraintBranch(true),
    zoom: layer.zoomRange,
    geometries:
      providerGeometry === null
        ? new Set(PROVIDER_FEATURE_GEOMETRIES)
        : new Set([providerGeometry]),
  };
  const constrained = combineConstraintConjunction(
    [layerBranch],
    filterBranches,
  );

  if (constrained.length === 0) {
    return "unsatisfiable";
  }

  return constrained.some((branch) => branch.proven)
    ? "satisfiable"
    : "unknown";
}

function semanticGeometryForLayer(
  layer: Pick<ValidatedStyleLayer, "type" | "symbolPlacement">,
): PinpopV3CartographyGeometry | null {
  if (layer.type === "background") {
    return "background";
  }

  if (layer.type === "fill") {
    return "polygon";
  }

  if (layer.type === "line") {
    return "line";
  }

  if (layer.type === "symbol" && layer.symbolPlacement === "point") {
    return "point";
  }

  return null;
}

function intersectSets<T>(
  left: ReadonlySet<T>,
  right: ReadonlySet<T>,
): ReadonlySet<T> {
  return new Set([...left].filter((value) => right.has(value)));
}

function parseEqualitySelector(
  filter: readonly unknown[],
  dialect: Exclude<FilterDialect, "neutral" | "mixed" | "unsafe">,
): StaticClassSelector {
  if (filter.length !== 3) {
    return { kind: "unsafe" };
  }

  const left = readArrayValue(filter, 1);
  const right = readArrayValue(filter, 2);

  if (left.kind !== "data" || right.kind !== "data") {
    return { kind: "unsafe" };
  }

  if (
    dialect === "legacy" &&
    left.value === "class" &&
    typeof right.value === "string"
  ) {
    return { kind: "finite", values: new Set([right.value]) };
  }

  if (
    dialect === "expression" &&
    isExpressionClassGetter(left.value) &&
    typeof right.value === "string"
  ) {
    return { kind: "finite", values: new Set([right.value]) };
  }

  if (
    dialect === "expression" &&
    isExpressionClassGetter(right.value) &&
    typeof left.value === "string"
  ) {
    return { kind: "finite", values: new Set([left.value]) };
  }

  return filterContainsClass(filter, dialect)
    ? { kind: "unsafe" }
    : { kind: "absent" };
}

function parseInSelector(
  filter: readonly unknown[],
  dialect: Exclude<FilterDialect, "neutral" | "mixed" | "unsafe">,
): StaticClassSelector {
  const input = readArrayValue(filter, 1);

  if (input.kind !== "data") {
    return { kind: "unsafe" };
  }

  const isClassInput =
    dialect === "legacy"
      ? input.value === "class"
      : isExpressionClassGetter(input.value);

  if (!isClassInput) {
    return filterContainsClass(filter, dialect)
      ? { kind: "unsafe" }
      : { kind: "absent" };
  }

  if (dialect === "expression") {
    if (filter.length !== 3) {
      return { kind: "unsafe" };
    }

    const haystack = readArrayValue(filter, 2);

    if (haystack.kind !== "data") {
      return { kind: "unsafe" };
    }

    if (Array.isArray(haystack.value) && haystack.value.length === 2) {
      const literalOperator = readArrayValue(haystack.value, 0);
      const literalValues = readArrayValue(haystack.value, 1);

      if (
        literalOperator.kind === "data" &&
        literalOperator.value === "literal" &&
        literalValues.kind === "data"
      ) {
        const strings = readStringArray(literalValues.value);

        return strings === null
          ? { kind: "unsafe" }
          : strings.length === 0
            ? { kind: "never" }
            : { kind: "finite", values: new Set(strings) };
      }
    }

    return { kind: "unsafe" };
  }

  const values: string[] = [];

  for (let index = 2; index < filter.length; index += 1) {
    const item = readArrayValue(filter, index);

    if (item.kind !== "data" || typeof item.value !== "string") {
      return { kind: "unsafe" };
    }
    values.push(item.value);
  }

  return values.length > 0
    ? { kind: "finite", values: new Set(values) }
    : { kind: "unsafe" };
}

function parseMatchSelector(filter: readonly unknown[]): StaticClassSelector {
  if (filter.length < 5 || filter.length % 2 === 0) {
    return { kind: "unsafe" };
  }

  const input = readArrayValue(filter, 1);

  if (input.kind !== "data" || !isExpressionClassGetter(input.value)) {
    return expressionContainsClass(filter)
      ? { kind: "unsafe" }
      : { kind: "absent" };
  }

  const fallback = readArrayValue(filter, filter.length - 1);

  if (fallback.kind !== "data" || fallback.value !== false) {
    return { kind: "unsafe" };
  }

  const accepted = new Set<string>();
  const seenLabels = new Set<string>();

  for (let index = 2; index < filter.length - 1; index += 2) {
    const labels = readArrayValue(filter, index);
    const output = readArrayValue(filter, index + 1);

    if (labels.kind !== "data" || output.kind !== "data") {
      return { kind: "unsafe" };
    }

    const labelValues =
      typeof labels.value === "string"
        ? [labels.value]
        : readStringArray(labels.value);

    if (
      labelValues === null ||
      labelValues.length === 0 ||
      new Set(labelValues).size !== labelValues.length ||
      typeof output.value !== "boolean" ||
      labelValues.some((label) => seenLabels.has(label))
    ) {
      return { kind: "unsafe" };
    }

    for (const label of labelValues) {
      seenLabels.add(label);

      if (output.value) {
        accepted.add(label);
      }
    }
  }

  return accepted.size > 0
    ? { kind: "finite", values: accepted }
    : { kind: "never" };
}

function parseCompoundSelector(
  filter: readonly unknown[],
  operator: "all" | "any",
  dialect: Exclude<FilterDialect, "neutral" | "mixed" | "unsafe">,
  depth: number,
): StaticClassSelector {
  let accumulated: ReadonlySet<string> | null = null;
  let sawReachableBranch = false;

  for (let index = 1; index < filter.length; index += 1) {
    const child = readArrayValue(filter, index);

    if (child.kind !== "data") {
      return { kind: "unsafe" };
    }

    const selector = parseStaticClassSelectorForDialect(
      child.value,
      dialect,
      depth + 1,
    );

    if (selector.kind === "unsafe") {
      return selector;
    }

    if (selector.kind === "never") {
      if (operator === "all") {
        return selector;
      }
      continue;
    }

    sawReachableBranch = true;

    if (selector.kind === "absent") {
      if (operator === "any") {
        return filterContainsClass(filter, dialect)
          ? { kind: "unsafe" }
          : { kind: "absent" };
      }
      continue;
    }

    if (accumulated === null) {
      accumulated = selector.values;
    } else if (operator === "all") {
      accumulated = intersectSets(accumulated, selector.values);

      if (accumulated.size === 0) {
        return { kind: "never" };
      }
    } else {
      accumulated = new Set([...accumulated, ...selector.values]);
    }
  }

  if (operator === "any" && !sawReachableBranch) {
    return { kind: "never" };
  }

  return accumulated === null
    ? { kind: "absent" }
    : { kind: "finite", values: accumulated };
}

function parseStaticClassSelectorForDialect(
  filter: unknown,
  dialect: Exclude<FilterDialect, "neutral" | "mixed" | "unsafe">,
  depth: number,
): StaticClassSelector {
  const truth = evaluateStaticFilterTruth(filter, depth);

  if (truth === "always-false") {
    return { kind: "never" };
  }

  if (truth === "always-true") {
    return { kind: "absent" };
  }

  if (filter === undefined || filter === null) {
    return { kind: "absent" };
  }

  if (!Array.isArray(filter) || depth > 64 || filter.length === 0) {
    return filterContainsClass(filter, dialect)
      ? { kind: "unsafe" }
      : { kind: "absent" };
  }

  const operator = readArrayValue(filter, 0);

  if (operator.kind !== "data" || typeof operator.value !== "string") {
    return { kind: "unsafe" };
  }

  switch (operator.value) {
    case "==":
      return parseEqualitySelector(filter, dialect);
    case "in":
      return parseInSelector(filter, dialect);
    case "match":
      return dialect === "expression"
        ? parseMatchSelector(filter)
        : { kind: "absent" };
    case "has":
      return dialect === "expression" && expressionContainsClass(filter)
        ? { kind: "unsafe" }
        : { kind: "absent" };
    case "all":
    case "any":
      return parseCompoundSelector(filter, operator.value, dialect, depth);
    default:
      return filterContainsClass(filter, dialect)
        ? { kind: "unsafe" }
        : { kind: "absent" };
  }
}

function parseStaticClassSelector(filter: unknown): StaticClassSelector {
  const truth = evaluateStaticFilterTruth(filter);

  if (truth === "always-false") {
    return { kind: "never" };
  }

  if (truth === "always-true") {
    return { kind: "absent" };
  }

  if (filter === undefined || filter === null) {
    return { kind: "absent" };
  }

  const dialect = classifyFilterDialect(filter);

  if (dialect === "mixed" || dialect === "unsafe") {
    return { kind: "unsafe" };
  }

  if (dialect === "neutral") {
    return { kind: "absent" };
  }

  return parseStaticClassSelectorForDialect(filter, dialect, 0);
}

function operationForLayer(
  layer: ValidatedStyleLayer,
  assetsByRole: ReadonlyMap<
    PinpopV3CartographySemanticRole,
    PinpopV3CartographyAsset
  >,
): CartographyOperationCandidate | null {
  if (layer.visibility !== "visible" || layer.renderContribution === "none") {
    return null;
  }

  const geometry = semanticGeometryForLayer(layer);

  if (geometry === null) {
    return null;
  }

  const selector = parseStaticClassSelector(layer.filter);
  const filterSatisfiability = evaluateFilterSatisfiability(
    layer.filter,
    layer,
    geometry,
  );

  if (selector.kind === "never" || filterSatisfiability === "unsatisfiable") {
    return null;
  }

  const coverageEligible =
    layer.renderContribution === "positive" &&
    filterSatisfiability === "satisfiable";

  for (const rule of PINPOP_V3_PLANET_V4_SEMANTIC_RULES) {
    if (rule.geometry !== geometry) {
      continue;
    }

    if (geometry === "background") {
      const asset = assetsByRole.get(rule.semanticRole);

      return asset === undefined
        ? null
        : {
            operation: {
              layerId: layer.id,
              semanticRole: rule.semanticRole,
              property: rule.property,
              assetId: asset.logicalId,
            },
            coverageEligible,
          };
    }

    if (
      layer.sourceLayer === null ||
      isLabelSourceLayer(layer.sourceLayer) ||
      !(rule.sourceLayers as readonly string[]).includes(layer.sourceLayer)
    ) {
      continue;
    }

    if (rule.acceptedClasses !== null) {
      if (
        selector.kind !== "finite" ||
        selector.values.size === 0 ||
        [...selector.values].some(
          (className) =>
            !(rule.acceptedClasses as readonly string[]).includes(className),
        )
      ) {
        continue;
      }
    }

    const asset = assetsByRole.get(rule.semanticRole);

    return asset === undefined
      ? null
      : {
          operation: {
            layerId: layer.id,
            semanticRole: rule.semanticRole,
            property: rule.property,
            assetId: asset.logicalId,
          },
          coverageEligible,
        };
  }

  return null;
}

export function mapPinpopV3CartographyTheme(
  style: unknown,
  manifest: unknown = PINPOP_V3_CARTOGRAPHY_MANIFEST,
): PinpopV3CartographyThemeResult {
  const manifestValidation = validatePinpopV3CartographyManifest(manifest);

  if (manifestValidation.kind === "rejected") {
    return reject("INVALID_MANIFEST");
  }

  const styleValidation = validateStyle(style);

  if (styleValidation.kind === "rejected") {
    return reject(styleValidation.reason);
  }

  const assetsByRole = new Map<
    PinpopV3CartographySemanticRole,
    PinpopV3CartographyAsset
  >();

  for (const asset of manifestValidation.manifest.assets) {
    if (
      PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS[asset.semanticRole] ===
      asset.logicalId
    ) {
      assetsByRole.set(asset.semanticRole, asset);
    }
  }
  const candidates = styleValidation.style.layers.flatMap((layer) => {
    const candidate = operationForLayer(layer, assetsByRole);
    return candidate === null ? [] : [candidate];
  });
  const operations = candidates.map((candidate) => candidate.operation);
  const operationRoles = new Set(
    candidates
      .filter((candidate) => candidate.coverageEligible)
      .map((candidate) => candidate.operation.semanticRole),
  );

  if (CORE_SEMANTIC_ROLES.some((role) => !operationRoles.has(role))) {
    return reject("INSUFFICIENT_CORE_COVERAGE");
  }

  const activeAssetIds = [
    ...new Set(operations.map((operation) => operation.assetId)),
  ];
  const budget = validatePinpopV3CartographyBudget(
    manifestValidation.manifest,
    activeAssetIds,
  );

  if (budget.kind === "rejected") {
    return reject("ACTIVE_ASSET_BUDGET_EXCEEDED");
  }

  return {
    kind: "mapped",
    revision: PINPOP_V3_CARTOGRAPHY_REVISION,
    operations,
    coreCoverage: CORE_SEMANTIC_ROLES,
    activeAssets: budget.activeAssets,
    activeStats: budget.stats,
  };
}

export function isPinpopV3CartographyManifest(
  value: unknown,
): value is PinpopV3CartographyManifest {
  return validatePinpopV3CartographyManifest(value).kind === "valid";
}
