import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK,
  validateMentorDemoUserApprovedThemeCandidate,
} from "./user-approved-map-theme";
import type {
  MentorDemoUserApprovedThemeAsset,
  MentorDemoUserApprovedThemeCandidate,
  MentorDemoUserApprovedThemeOperation,
  MentorDemoUserApprovedThemeRule,
} from "./user-approved-map-theme";
import { MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2 } from "./urban-railway-supplement";
import type { MapThemeUrbanRailwayPresentationV2 } from "./urban-railway-supplement";
import { PINPOP_V3_PLANET_V4_SEMANTIC_RULES } from "./v3-cartography-theme";

export const MAP_THEME_RUNTIME_STYLE_LIMITS = Object.freeze({
  sources: 64,
  capabilityEntries: 64,
  layers: 512,
  sourceLayersPerCapability: 512,
  ownStringKeysPerObject: 64,
  selectedDepth: 16,
  selectedExpressionArrayLength: 512,
  selectedNodes: 32_768,
  stringBytes: 1_024,
  aggregateStringBytes: 1_048_576,
});

export const MAP_THEME_REQUIRED_SOURCE_LAYERS = Object.freeze([
  "water",
  "waterway",
  "road",
  "building",
  "poi_station",
  "railway",
  "subway",
] as const);

export const MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS = Object.freeze([
  "water",
  "waterway",
  "road",
  "building",
  "poi_station",
  "subway",
] as const);

export const MAP_THEME_COMPATIBILITY_REASONS = Object.freeze([
  "STYLE_PROJECTION_INVALID",
  "STYLE_PROJECTION_LIMIT_EXCEEDED",
  "RUNTIME_SOURCE_UNSUPPORTED",
  "SOURCE_CAPABILITY_MISSING",
  "SOURCE_CAPABILITY_AMBIGUOUS",
  "REQUIRED_SOURCE_LAYER_MISSING",
  "DYNAMIC_IMAGE_POLICY_VIOLATION",
  "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE",
  "THEME_PLAN_FAILED",
  "THEME_APPLICATION_FAILED",
] as const);

export type MapThemeCompatibilityReason =
  (typeof MAP_THEME_COMPATIBILITY_REASONS)[number];

export type MapThemeCapabilityProvenance =
  | Readonly<{
      kind: "RUNTIME_METADATA";
      authority: "maplibre-gl.Source.vectorLayerIds";
      sdkName: "maplibre-gl";
      sdkVersion: "5.24.0";
      adapterRevision: "vector-layer-ids-v1";
    }>
  | Readonly<{
      kind: "APPROVED_SCHEMA";
      authority: "maptiler-versioned-source-url";
      provider: "maptiler";
      tileset: "planet";
      schemaMajor: 4;
      profileRevision: "maptiler-planet-v4-schema-v1";
    }>;

export type MapThemeImageReference = Readonly<{
  property:
    | "icon-image"
    | "background-pattern"
    | "fill-pattern"
    | "fill-extrusion-pattern"
    | "line-pattern";
  kind: "literal" | "dynamic";
  literalId?: string;
}>;

export type MapThemeStyleProjection = Readonly<{
  version: 8;
  vectorSources: readonly Readonly<{
    sourceId: string;
    sourceType: "vector";
  }>[];
  providerLayers: readonly Readonly<{
    id: string;
    type: string;
    sourceId?: string;
    sourceLayer?: string;
    minzoom?: number;
    maxzoom?: number;
    visibility?: "visible" | "none";
    imageReferences: readonly MapThemeImageReference[];
  }>[];
}>;

export type MapThemeVectorSourceCapability =
  | Readonly<{
      sourceId: string;
      sourceType: "vector";
      status: "COMPLETE";
      sourceLayers: readonly [string, ...string[]];
      provenance: MapThemeCapabilityProvenance;
    }>
  | Readonly<{
      sourceId: string;
      sourceType: "vector";
      status: "UNAVAILABLE";
      sourceLayers: readonly [];
      provenance?: never;
    }>;

export type MapThemeRuntimeStyleInput = Readonly<{
  styleProjection: MapThemeStyleProjection;
  vectorSourceCapabilities: readonly MapThemeVectorSourceCapability[];
}>;

export type MapThemeStyleProjectionResult =
  | Readonly<{
      kind: "projected";
      styleProjection: MapThemeStyleProjection;
    }>
  | Readonly<{
      kind: "rejected";
      reason:
        | "STYLE_PROJECTION_INVALID"
        | "STYLE_PROJECTION_LIMIT_EXCEEDED";
    }>;

export type MapThemeProviderLayerSuppression = Readonly<{
  layerId: string;
  phase: "suppress-before-registry";
  visibility: "none";
  reason: "approved-theme-reset" | "generic-provider-symbol";
}>;

export type MapThemeSemanticSourceRecipes = Readonly<{
  railway: Readonly<{ sourceId: string; sourceLayer: "railway" }>;
  subway: Readonly<{ sourceId: string; sourceLayer: "subway" }>;
}>;

export type MapThemeUrbanRailwaySemanticSourceRecipes = Readonly<{
  subway: Readonly<{ sourceId: string; sourceLayer: "subway" }>;
}>;

type MapThemeRailwayPresentationSemanticRule = Extract<
  (typeof PINPOP_V3_PLANET_V4_SEMANTIC_RULES)[number],
  {
    readonly sourceLayers: readonly ["railway"];
    readonly geometry: "line";
    readonly semanticRole: "public-transit-line";
  }
>;

export type MapThemeRailwayPresentation = Readonly<{
  revision: "pp159-railway-subway-route-bridge-v1";
  sourceId: string;
  sourceLayer: "railway";
  geometry: MapThemeRailwayPresentationSemanticRule["geometry"];
  acceptedClasses: MapThemeRailwayPresentationSemanticRule["acceptedClasses"];
  visualRecipeRole: "subway-route";
  order: "before-subway";
}>;

export type MentorDemoRuntimeStyleThemeOperation = Exclude<
  MentorDemoUserApprovedThemeOperation,
  { readonly kind: "suppress-provider-layer" }
>;

export type MentorDemoRuntimeStyleThemeResult =
  | Readonly<{
      kind: "mapped";
      candidateIdentity: Readonly<{
        candidateId: string;
        revision: string;
        manifestRevision: string;
        manifestDigest: string;
        previewHarnessRevision: string;
        previewFixture: MentorDemoUserApprovedThemeCandidate["previewFixture"];
        approvedSelection: MentorDemoUserApprovedThemeCandidate["approvedSelection"];
      }>;
      semanticSourceRecipes: MapThemeSemanticSourceRecipes;
      railwayPresentation: MapThemeRailwayPresentation;
      providerLayerSuppressions: readonly MapThemeProviderLayerSuppression[];
      imageRegistryPreflight: Readonly<{
        required: true;
        phase: "before-registration";
        activeImageIds: readonly string[];
      }>;
      operations: readonly MentorDemoRuntimeStyleThemeOperation[];
      coreCoverage: readonly string[];
      renderOrder: readonly string[];
      activeCartographyAssets: readonly MentorDemoUserApprovedThemeAsset[];
      subwayStationAsset: MentorDemoUserApprovedThemeAsset;
      favoriteAsset: MentorDemoUserApprovedThemeAsset;
      favorite: MentorDemoUserApprovedThemeCandidate["favorite"];
      roadPatterns: MentorDemoUserApprovedThemeCandidate["roadPatterns"];
      subwayTrackPattern: MentorDemoUserApprovedThemeCandidate["subwayTrackPattern"];
      primitiveFallback: typeof MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK;
    }>
  | Readonly<{
      kind: "rejected";
      reason: MapThemeCompatibilityReason;
      fallback: "local";
      primitiveFavoriteFallback: typeof MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK;
    }>;

export type MentorDemoUrbanRailwayRuntimeStyleThemeResult =
  | Readonly<
      Omit<
        Extract<MentorDemoRuntimeStyleThemeResult, { kind: "mapped" }>,
        "semanticSourceRecipes" | "railwayPresentation"
      > & {
        semanticSourceRecipes: MapThemeUrbanRailwaySemanticSourceRecipes;
        urbanRailwayPresentation: MapThemeUrbanRailwayPresentationV2;
      }
    >
  | Extract<MentorDemoRuntimeStyleThemeResult, { kind: "rejected" }>;

type FailureKind = "invalid" | "limit";

class ContractReadFailure {
  readonly kind: FailureKind;

  constructor(kind: FailureKind) {
    this.kind = kind;
  }
}

type ReadBudget = {
  nodes: number;
  stringBytes: number;
  readonly ancestors: WeakSet<object>;
};

type OwnDataDescriptors = ReadonlyMap<string, PropertyDescriptor>;

type ParsedSource = Readonly<{ sourceId: string; sourceType: string }>;

const MAPPER_OWNED_LAYER_PREFIX = "__pinpop_";
const RESERVED_IMAGE_PREFIXES = Object.freeze([
  "pinpop-theme-",
  "pinpop-v3-road-",
  "pinpop-v3-public-transit-",
] as const);
const IMAGE_PROPERTIES = Object.freeze([
  ["layout", "icon-image"],
  ["paint", "background-pattern"],
  ["paint", "fill-pattern"],
  ["paint", "fill-extrusion-pattern"],
  ["paint", "line-pattern"],
] as const);
const SUPPRESSIBLE_PROVIDER_LAYER_TYPES = new Set([
  "background",
  "circle",
  "clip",
  "color-relief",
  "fill",
  "fill-extrusion",
  "heatmap",
  "hillshade",
  "line",
  "model",
  "raster",
  "raster-particle",
  "sky",
  "slot",
  "symbol",
]);
const VECTOR_LAYER_TYPES = new Set([
  "circle",
  "fill",
  "fill-extrusion",
  "heatmap",
  "line",
  "symbol",
]);
const CARTOGRAPHY_ROLES = new Set([
  "surface-background",
  "water-area",
  "road-walkway",
  "road-carriageway",
  "subway-track",
  "subway-station",
]);

function isRailwayPresentationSemanticRule(
  rule: (typeof PINPOP_V3_PLANET_V4_SEMANTIC_RULES)[number],
): rule is MapThemeRailwayPresentationSemanticRule {
  return (
    rule.sourceLayers.length === 1 &&
    rule.sourceLayers[0] === "railway" &&
    rule.geometry === "line" &&
    rule.semanticRole === "public-transit-line" &&
    rule.property === "line-pattern"
  );
}

function fail(kind: FailureKind): never {
  throw new ContractReadFailure(kind);
}

function newBudget(): ReadBudget {
  return { nodes: 0, stringBytes: 0, ancestors: new WeakSet<object>() };
}

function consumeNode(budget: ReadBudget, depth: number): void {
  if (depth > MAP_THEME_RUNTIME_STYLE_LIMITS.selectedDepth) {
    fail("limit");
  }

  budget.nodes += 1;

  if (budget.nodes > MAP_THEME_RUNTIME_STYLE_LIMITS.selectedNodes) {
    fail("limit");
  }
}

function consumeString(budget: ReadBudget, value: string): void {
  let bytes = 0;

  for (let index = 0; index < value.length; index += 1) {
    const codeUnit = value.charCodeAt(index);

    if (codeUnit <= 0x7f) {
      bytes += 1;
    } else if (codeUnit <= 0x7ff) {
      bytes += 2;
    } else if (
      codeUnit >= 0xd800 &&
      codeUnit <= 0xdbff &&
      index + 1 < value.length
    ) {
      const next = value.charCodeAt(index + 1);

      if (next >= 0xdc00 && next <= 0xdfff) {
        bytes += 4;
        index += 1;
      } else {
        bytes += 3;
      }
    } else {
      bytes += 3;
    }
  }

  if (bytes > MAP_THEME_RUNTIME_STYLE_LIMITS.stringBytes) {
    fail("limit");
  }

  budget.stringBytes += bytes;

  if (
    budget.stringBytes > MAP_THEME_RUNTIME_STYLE_LIMITS.aggregateStringBytes
  ) {
    fail("limit");
  }
}

function withPlainObject<T>(
  value: unknown,
  depth: number,
  budget: ReadBudget,
  reader: (descriptors: OwnDataDescriptors) => T,
): T {
  consumeNode(budget, depth);

  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    fail("invalid");
  }

  const prototype = Object.getPrototypeOf(value);

  if (prototype !== Object.prototype && prototype !== null) {
    fail("invalid");
  }

  if (budget.ancestors.has(value)) {
    fail("invalid");
  }

  const keys = Reflect.ownKeys(value);

  if (keys.some((key) => typeof key !== "string")) {
    fail("invalid");
  }

  if (keys.length > MAP_THEME_RUNTIME_STYLE_LIMITS.ownStringKeysPerObject) {
    fail("limit");
  }

  const descriptors = new Map<string, PropertyDescriptor>();

  for (const key of keys as string[]) {
    consumeString(budget, key);
    const descriptor = Object.getOwnPropertyDescriptor(value, key);

    if (
      descriptor === undefined ||
      !descriptor.enumerable ||
      !("value" in descriptor)
    ) {
      fail("invalid");
    }

    descriptors.set(key, descriptor);
  }

  budget.ancestors.add(value);

  try {
    return reader(descriptors);
  } finally {
    budget.ancestors.delete(value);
  }
}

function withArray<T>(
  value: unknown,
  depth: number,
  budget: ReadBudget,
  maximumLength: number,
  reader: (descriptors: readonly PropertyDescriptor[]) => T,
): T {
  consumeNode(budget, depth);

  if (!Array.isArray(value)) {
    fail("invalid");
  }

  if (budget.ancestors.has(value)) {
    fail("invalid");
  }

  const keys = Reflect.ownKeys(value);

  if (keys.some((key) => typeof key !== "string")) {
    fail("invalid");
  }

  for (const key of keys as string[]) {
    consumeString(budget, key);
  }

  const lengthDescriptor = Object.getOwnPropertyDescriptor(value, "length");

  if (
    lengthDescriptor === undefined ||
    !("value" in lengthDescriptor) ||
    typeof lengthDescriptor.value !== "number" ||
    !Number.isSafeInteger(lengthDescriptor.value) ||
    lengthDescriptor.value < 0
  ) {
    fail("invalid");
  }

  const length = lengthDescriptor.value;

  if (length > maximumLength) {
    fail("limit");
  }

  if (keys.length !== length + 1 || !keys.includes("length")) {
    fail("invalid");
  }

  const descriptors: PropertyDescriptor[] = [];

  for (let index = 0; index < length; index += 1) {
    const key = String(index);

    if (!keys.includes(key)) {
      fail("invalid");
    }

    const descriptor = Object.getOwnPropertyDescriptor(value, key);

    if (
      descriptor === undefined ||
      !descriptor.enumerable ||
      !("value" in descriptor)
    ) {
      fail("invalid");
    }

    descriptors.push(descriptor);
  }

  budget.ancestors.add(value);

  try {
    return reader(descriptors);
  } finally {
    budget.ancestors.delete(value);
  }
}

function readString(
  value: unknown,
  depth: number,
  budget: ReadBudget,
  allowEmpty = false,
): string {
  consumeNode(budget, depth);

  if (typeof value !== "string" || (!allowEmpty && value.length === 0)) {
    fail("invalid");
  }

  consumeString(budget, value);
  return value;
}

function readNumber(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): number {
  consumeNode(budget, depth);

  if (typeof value !== "number" || !Number.isFinite(value)) {
    fail("invalid");
  }

  return value;
}

function readLiteral<T extends string | number | boolean>(
  value: unknown,
  expected: T,
  depth: number,
  budget: ReadBudget,
): T {
  if (typeof expected === "string") {
    const output = readString(value, depth, budget, expected.length === 0);

    if (output !== expected) {
      fail("invalid");
    }
  } else {
    consumeNode(budget, depth);

    if (value !== expected) {
      fail("invalid");
    }
  }

  return expected;
}

function validateSelectedExpression(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): void {
  if (value === null) {
    consumeNode(budget, depth);
    return;
  }

  if (typeof value === "string") {
    readString(value, depth, budget, true);
    return;
  }

  if (typeof value === "number") {
    readNumber(value, depth, budget);
    return;
  }

  if (typeof value === "boolean") {
    consumeNode(budget, depth);
    return;
  }

  if (Array.isArray(value)) {
    withArray(
      value,
      depth,
      budget,
      MAP_THEME_RUNTIME_STYLE_LIMITS.selectedExpressionArrayLength,
      (descriptors) => {
        for (const descriptor of descriptors) {
          validateSelectedExpression(descriptor.value, depth + 1, budget);
        }
      },
    );
    return;
  }

  withPlainObject(value, depth, budget, (descriptors) => {
    for (const descriptor of descriptors.values()) {
      validateSelectedExpression(descriptor.value, depth + 1, budget);
    }
  });
}

function deepFreezePlainData<T>(value: T): T {
  if (Array.isArray(value)) {
    for (const entry of value) {
      deepFreezePlainData(entry);
    }

    return Object.freeze(value) as T;
  }

  if (typeof value === "object" && value !== null) {
    for (const entry of Object.values(value)) {
      deepFreezePlainData(entry);
    }

    return Object.freeze(value) as T;
  }

  return value;
}

function descriptorValue(
  descriptors: OwnDataDescriptors,
  key: string,
): unknown {
  return descriptors.get(key)?.value;
}

function hasDescriptor(
  descriptors: OwnDataDescriptors,
  key: string,
): boolean {
  return descriptors.has(key);
}

function readOptionalString(
  descriptors: OwnDataDescriptors,
  key: string,
  depth: number,
  budget: ReadBudget,
): string | undefined {
  if (!hasDescriptor(descriptors, key)) {
    return undefined;
  }

  return readString(descriptorValue(descriptors, key), depth, budget);
}

function readOptionalNumber(
  descriptors: OwnDataDescriptors,
  key: string,
  depth: number,
  budget: ReadBudget,
): number | undefined {
  if (!hasDescriptor(descriptors, key)) {
    return undefined;
  }

  return readNumber(descriptorValue(descriptors, key), depth, budget);
}

function readSourceDefinitions(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): readonly ParsedSource[] {
  return withPlainObject(value, depth, budget, (descriptors) => {
    if (descriptors.size > MAP_THEME_RUNTIME_STYLE_LIMITS.sources) {
      fail("limit");
    }

    const sources: ParsedSource[] = [];

    for (const [sourceId, descriptor] of descriptors) {
      if (sourceId.length === 0) {
        fail("invalid");
      }

      const sourceType = withPlainObject(
        descriptor.value,
        depth + 1,
        budget,
        (sourceDescriptors) =>
          readString(
            descriptorValue(sourceDescriptors, "type"),
            depth + 2,
            budget,
          ),
      );

      sources.push({ sourceId, sourceType });
    }

    return sources;
  });
}

function classifyImageReference(
  property: MapThemeImageReference["property"],
  value: unknown,
  depth: number,
  budget: ReadBudget,
): MapThemeImageReference {
  if (typeof value === "string") {
    const literal = readString(value, depth, budget);

    if (literal.includes("{")) {
      return { property, kind: "dynamic" };
    }

    return { property, kind: "literal", literalId: literal };
  }

  if (Array.isArray(value) || (typeof value === "object" && value !== null)) {
    validateSelectedExpression(value, depth, budget);
    return { property, kind: "dynamic" };
  }

  fail("invalid");
}

function readLayerPropertyContainer(
  value: unknown,
  container: "layout" | "paint",
  depth: number,
  budget: ReadBudget,
): Readonly<{
  visibility?: "visible" | "none";
  imageReferences: readonly MapThemeImageReference[];
}> {
  return withPlainObject(value, depth, budget, (descriptors) => {
    let visibility: "visible" | "none" | undefined;

    if (container === "layout" && hasDescriptor(descriptors, "visibility")) {
      const output = readString(
        descriptorValue(descriptors, "visibility"),
        depth + 1,
        budget,
      );

      if (output !== "visible" && output !== "none") {
        fail("invalid");
      }

      visibility = output;
    }

    const imageReferences: MapThemeImageReference[] = [];

    for (const [expectedContainer, property] of IMAGE_PROPERTIES) {
      if (container !== expectedContainer || !hasDescriptor(descriptors, property)) {
        continue;
      }

      imageReferences.push(
        classifyImageReference(
          property,
          descriptorValue(descriptors, property),
          depth + 1,
          budget,
        ),
      );
    }

    return { visibility, imageReferences };
  });
}

function readProviderLayers(
  value: unknown,
  depth: number,
  budget: ReadBudget,
  sources: readonly ParsedSource[],
): readonly MapThemeStyleProjection["providerLayers"][number][] {
  const sourceTypes = new Map(
    sources.map((source) => [source.sourceId, source.sourceType] as const),
  );

  return withArray(
    value,
    depth,
    budget,
    MAP_THEME_RUNTIME_STYLE_LIMITS.layers,
    (layerDescriptors) => {
      const providerLayers: MapThemeStyleProjection["providerLayers"][number][] = [];
      const layerIds = new Set<string>();

      for (const layerDescriptor of layerDescriptors) {
        const layer = withPlainObject(
          layerDescriptor.value,
          depth + 1,
          budget,
          (descriptors) => {
            const id = readString(
              descriptorValue(descriptors, "id"),
              depth + 2,
              budget,
            );
            const type = readString(
              descriptorValue(descriptors, "type"),
              depth + 2,
              budget,
            );
            const sourceId = readOptionalString(
              descriptors,
              "source",
              depth + 2,
              budget,
            );
            const sourceLayer = readOptionalString(
              descriptors,
              "source-layer",
              depth + 2,
              budget,
            );
            const minzoom = readOptionalNumber(
              descriptors,
              "minzoom",
              depth + 2,
              budget,
            );
            const maxzoom = readOptionalNumber(
              descriptors,
              "maxzoom",
              depth + 2,
              budget,
            );

            if (
              id.startsWith(MAPPER_OWNED_LAYER_PREFIX) ||
              layerIds.has(id) ||
              (minzoom !== undefined && minzoom < 0) ||
              (maxzoom !== undefined && maxzoom < 0) ||
              (minzoom !== undefined &&
                maxzoom !== undefined &&
                minzoom >= maxzoom)
            ) {
              fail("invalid");
            }

            layerIds.add(id);

            if (type === "background") {
              if (sourceId !== undefined || sourceLayer !== undefined) {
                fail("invalid");
              }
            } else if (sourceId === undefined) {
              if (sourceLayer !== undefined) {
                fail("invalid");
              }
            } else {
              const sourceType = sourceTypes.get(sourceId);

              if (sourceType === undefined) {
                fail("invalid");
              }

              if (sourceType === "vector") {
                if (
                  sourceLayer === undefined ||
                  !VECTOR_LAYER_TYPES.has(type)
                ) {
                  fail("invalid");
                }
              } else if (sourceLayer !== undefined) {
                fail("invalid");
              }
            }

            const layout = hasDescriptor(descriptors, "layout")
              ? readLayerPropertyContainer(
                  descriptorValue(descriptors, "layout"),
                  "layout",
                  depth + 2,
                  budget,
                )
              : { imageReferences: [] as readonly MapThemeImageReference[] };
            const paint = hasDescriptor(descriptors, "paint")
              ? readLayerPropertyContainer(
                  descriptorValue(descriptors, "paint"),
                  "paint",
                  depth + 2,
                  budget,
                )
              : { imageReferences: [] as readonly MapThemeImageReference[] };
            const output: {
              id: string;
              type: string;
              sourceId?: string;
              sourceLayer?: string;
              minzoom?: number;
              maxzoom?: number;
              visibility?: "visible" | "none";
              imageReferences: readonly MapThemeImageReference[];
            } = {
              id,
              type,
              imageReferences: [
                ...layout.imageReferences,
                ...paint.imageReferences,
              ],
            };

            if (sourceId !== undefined) output.sourceId = sourceId;
            if (sourceLayer !== undefined) output.sourceLayer = sourceLayer;
            if (minzoom !== undefined) output.minzoom = minzoom;
            if (maxzoom !== undefined) output.maxzoom = maxzoom;
            if (layout.visibility !== undefined) {
              output.visibility = layout.visibility;
            }

            return output;
          },
        );

        providerLayers.push(layer);
      }

      return providerLayers;
    },
  );
}

export function projectMapThemeRuntimeStyle(
  value: unknown,
): MapThemeStyleProjectionResult {
  const budget = newBudget();

  try {
    const styleProjection = withPlainObject(value, 0, budget, (descriptors) => {
      readLiteral(descriptorValue(descriptors, "version"), 8, 1, budget);
      const sources = readSourceDefinitions(
        descriptorValue(descriptors, "sources"),
        1,
        budget,
      );
      const providerLayers = readProviderLayers(
        descriptorValue(descriptors, "layers"),
        1,
        budget,
        sources,
      );
      const vectorSources = sources
        .filter((source) => source.sourceType === "vector")
        .map((source) => ({
          sourceId: source.sourceId,
          sourceType: "vector" as const,
        }));

      return {
        version: 8 as const,
        vectorSources,
        providerLayers,
      };
    });

    return deepFreezePlainData({ kind: "projected", styleProjection });
  } catch (error) {
    return Object.freeze({
      kind: "rejected",
      reason:
        error instanceof ContractReadFailure && error.kind === "limit"
          ? "STYLE_PROJECTION_LIMIT_EXCEEDED"
          : "STYLE_PROJECTION_INVALID",
    });
  }
}

function assertExactKeys(
  descriptors: OwnDataDescriptors,
  expected: readonly string[],
): void {
  if (
    descriptors.size !== expected.length ||
    expected.some((key) => !descriptors.has(key))
  ) {
    fail("invalid");
  }
}

function readProjectionImageReference(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): MapThemeImageReference {
  return withPlainObject(value, depth, budget, (descriptors) => {
    const property = readString(
      descriptorValue(descriptors, "property"),
      depth + 1,
      budget,
    );
    const kind = readString(
      descriptorValue(descriptors, "kind"),
      depth + 1,
      budget,
    );

    if (!IMAGE_PROPERTIES.some(([, candidate]) => candidate === property)) {
      fail("invalid");
    }

    if (kind === "literal") {
      const literalId = readString(
        descriptorValue(descriptors, "literalId"),
        depth + 1,
        budget,
      );
      assertExactKeys(descriptors, ["property", "kind", "literalId"]);
      return {
        property: property as MapThemeImageReference["property"],
        kind,
        literalId,
      };
    }

    if (kind === "dynamic") {
      assertExactKeys(descriptors, ["property", "kind"]);
      return {
        property: property as MapThemeImageReference["property"],
        kind,
      };
    }

    fail("invalid");
  });
}

function readStyleProjection(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): MapThemeStyleProjection {
  return withPlainObject(value, depth, budget, (descriptors) => {
    readLiteral(descriptorValue(descriptors, "version"), 8, depth + 1, budget);
    const vectorSources = withArray(
      descriptorValue(descriptors, "vectorSources"),
      depth + 1,
      budget,
      MAP_THEME_RUNTIME_STYLE_LIMITS.sources,
      (sourceDescriptors) => {
        const output: { sourceId: string; sourceType: "vector" }[] = [];
        const ids = new Set<string>();

        for (const descriptor of sourceDescriptors) {
          const source = withPlainObject(
            descriptor.value,
            depth + 2,
            budget,
            (entry) => {
              const sourceId = readString(
                descriptorValue(entry, "sourceId"),
                depth + 3,
                budget,
              );
              readLiteral(
                descriptorValue(entry, "sourceType"),
                "vector",
                depth + 3,
                budget,
              );
              assertExactKeys(entry, ["sourceId", "sourceType"]);
              return { sourceId, sourceType: "vector" as const };
            },
          );

          if (ids.has(source.sourceId)) fail("invalid");
          ids.add(source.sourceId);
          output.push(source);
        }

        return output;
      },
    );
    const vectorIds = new Set(vectorSources.map((source) => source.sourceId));
    const providerLayers = withArray(
      descriptorValue(descriptors, "providerLayers"),
      depth + 1,
      budget,
      MAP_THEME_RUNTIME_STYLE_LIMITS.layers,
      (layerDescriptors) => {
        const output: MapThemeStyleProjection["providerLayers"][number][] = [];
        const ids = new Set<string>();

        for (const descriptor of layerDescriptors) {
          const layer = withPlainObject(
            descriptor.value,
            depth + 2,
            budget,
            (entry) => {
              const id = readString(
                descriptorValue(entry, "id"),
                depth + 3,
                budget,
              );
              const type = readString(
                descriptorValue(entry, "type"),
                depth + 3,
                budget,
              );
              const sourceId = readOptionalString(
                entry,
                "sourceId",
                depth + 3,
                budget,
              );
              const sourceLayer = readOptionalString(
                entry,
                "sourceLayer",
                depth + 3,
                budget,
              );
              const minzoom = readOptionalNumber(
                entry,
                "minzoom",
                depth + 3,
                budget,
              );
              const maxzoom = readOptionalNumber(
                entry,
                "maxzoom",
                depth + 3,
                budget,
              );
              let visibility: "visible" | "none" | undefined;

              if (hasDescriptor(entry, "visibility")) {
                const candidate = readString(
                  descriptorValue(entry, "visibility"),
                  depth + 3,
                  budget,
                );

                if (candidate !== "visible" && candidate !== "none") {
                  fail("invalid");
                }
                visibility = candidate;
              }

              const imageReferences = withArray(
                descriptorValue(entry, "imageReferences"),
                depth + 3,
                budget,
                IMAGE_PROPERTIES.length,
                (references) =>
                  references.map((reference) =>
                    readProjectionImageReference(
                      reference.value,
                      depth + 4,
                      budget,
                    ),
                  ),
              );
              const imageProperties = imageReferences.map(
                (reference) => reference.property,
              );
              const hasInvalidSourceBinding =
                type === "background"
                  ? sourceId !== undefined || sourceLayer !== undefined
                  : sourceId === undefined
                    ? sourceLayer !== undefined
                    : vectorIds.has(sourceId)
                      ? sourceLayer === undefined ||
                        !VECTOR_LAYER_TYPES.has(type)
                      : sourceLayer !== undefined;

              if (
                id.startsWith(MAPPER_OWNED_LAYER_PREFIX) ||
                hasInvalidSourceBinding ||
                new Set(imageProperties).size !== imageProperties.length ||
                (minzoom !== undefined && minzoom < 0) ||
                (maxzoom !== undefined && maxzoom < 0) ||
                (minzoom !== undefined &&
                  maxzoom !== undefined &&
                  minzoom >= maxzoom)
              ) {
                fail("invalid");
              }

              const layerOutput: {
                id: string;
                type: string;
                sourceId?: string;
                sourceLayer?: string;
                minzoom?: number;
                maxzoom?: number;
                visibility?: "visible" | "none";
                imageReferences: readonly MapThemeImageReference[];
              } = { id, type, imageReferences };

              if (sourceId !== undefined) layerOutput.sourceId = sourceId;
              if (sourceLayer !== undefined) {
                layerOutput.sourceLayer = sourceLayer;
              }
              if (minzoom !== undefined) layerOutput.minzoom = minzoom;
              if (maxzoom !== undefined) layerOutput.maxzoom = maxzoom;
              if (visibility !== undefined) layerOutput.visibility = visibility;

              return layerOutput;
            },
          );

          if (ids.has(layer.id)) fail("invalid");
          ids.add(layer.id);
          output.push(layer);
        }

        return output;
      },
    );

    return { version: 8, vectorSources, providerLayers };
  });
}

function readProvenance(
  value: unknown,
  depth: number,
  budget: ReadBudget,
): MapThemeCapabilityProvenance {
  return withPlainObject(value, depth, budget, (descriptors) => {
    const kind = readString(
      descriptorValue(descriptors, "kind"),
      depth + 1,
      budget,
    );

    if (kind === "RUNTIME_METADATA") {
      assertExactKeys(descriptors, [
        "kind",
        "authority",
        "sdkName",
        "sdkVersion",
        "adapterRevision",
      ]);
      readLiteral(
        descriptorValue(descriptors, "authority"),
        "maplibre-gl.Source.vectorLayerIds",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "sdkName"),
        "maplibre-gl",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "sdkVersion"),
        "5.24.0",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "adapterRevision"),
        "vector-layer-ids-v1",
        depth + 1,
        budget,
      );
      return {
        kind,
        authority: "maplibre-gl.Source.vectorLayerIds",
        sdkName: "maplibre-gl",
        sdkVersion: "5.24.0",
        adapterRevision: "vector-layer-ids-v1",
      };
    }

    if (kind === "APPROVED_SCHEMA") {
      assertExactKeys(descriptors, [
        "kind",
        "authority",
        "provider",
        "tileset",
        "schemaMajor",
        "profileRevision",
      ]);
      readLiteral(
        descriptorValue(descriptors, "authority"),
        "maptiler-versioned-source-url",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "provider"),
        "maptiler",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "tileset"),
        "planet",
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "schemaMajor"),
        4,
        depth + 1,
        budget,
      );
      readLiteral(
        descriptorValue(descriptors, "profileRevision"),
        "maptiler-planet-v4-schema-v1",
        depth + 1,
        budget,
      );
      return {
        kind,
        authority: "maptiler-versioned-source-url",
        provider: "maptiler",
        tileset: "planet",
        schemaMajor: 4,
        profileRevision: "maptiler-planet-v4-schema-v1",
      };
    }

    fail("invalid");
  });
}

function readCapabilities(
  value: unknown,
  depth: number,
  budget: ReadBudget,
  vectorSourceIds: ReadonlySet<string>,
): readonly MapThemeVectorSourceCapability[] {
  return withArray(
    value,
    depth,
    budget,
    MAP_THEME_RUNTIME_STYLE_LIMITS.capabilityEntries,
    (capabilityDescriptors) => {
      const capabilities: MapThemeVectorSourceCapability[] = [];
      const ids = new Set<string>();

      for (const descriptor of capabilityDescriptors) {
        const capability = withPlainObject(
          descriptor.value,
          depth + 1,
          budget,
          (entry) => {
            const sourceId = readString(
              descriptorValue(entry, "sourceId"),
              depth + 2,
              budget,
            );
            readLiteral(
              descriptorValue(entry, "sourceType"),
              "vector",
              depth + 2,
              budget,
            );
            const status = readString(
              descriptorValue(entry, "status"),
              depth + 2,
              budget,
            );
            const sourceLayers = withArray(
              descriptorValue(entry, "sourceLayers"),
              depth + 2,
              budget,
              MAP_THEME_RUNTIME_STYLE_LIMITS.sourceLayersPerCapability,
              (layerDescriptors) =>
                layerDescriptors.map((layerDescriptor) =>
                  readString(layerDescriptor.value, depth + 3, budget),
                ),
            );

            if (new Set(sourceLayers).size !== sourceLayers.length) {
              fail("invalid");
            }

            if (status === "COMPLETE") {
              if (sourceLayers.length === 0) fail("invalid");
              const provenance = readProvenance(
                descriptorValue(entry, "provenance"),
                depth + 2,
                budget,
              );
              assertExactKeys(entry, [
                "sourceId",
                "sourceType",
                "status",
                "sourceLayers",
                "provenance",
              ]);
              return {
                sourceId,
                sourceType: "vector" as const,
                status: "COMPLETE" as const,
                sourceLayers: sourceLayers as [string, ...string[]],
                provenance,
              };
            }

            if (status === "UNAVAILABLE") {
              if (sourceLayers.length !== 0 || entry.has("provenance")) {
                fail("invalid");
              }
              assertExactKeys(entry, [
                "sourceId",
                "sourceType",
                "status",
                "sourceLayers",
              ]);
              return {
                sourceId,
                sourceType: "vector" as const,
                status: "UNAVAILABLE" as const,
                sourceLayers: [] as const,
              };
            }

            fail("invalid");
          },
        );

        if (
          ids.has(capability.sourceId) ||
          !vectorSourceIds.has(capability.sourceId)
        ) {
          fail("invalid");
        }

        ids.add(capability.sourceId);
        capabilities.push(capability);
      }

      if (
        ids.size !== vectorSourceIds.size ||
        [...vectorSourceIds].some((sourceId) => !ids.has(sourceId))
      ) {
        fail("invalid");
      }

      return capabilities;
    },
  );
}

function readRuntimeStyleInput(value: unknown): MapThemeRuntimeStyleInput {
  const budget = newBudget();

  return withPlainObject(value, 0, budget, (descriptors) => {
    const styleProjection = readStyleProjection(
      descriptorValue(descriptors, "styleProjection"),
      1,
      budget,
    );
    const vectorSourceIds = new Set(
      styleProjection.vectorSources.map((source) => source.sourceId),
    );
    const vectorSourceCapabilities = readCapabilities(
      descriptorValue(descriptors, "vectorSourceCapabilities"),
      1,
      budget,
      vectorSourceIds,
    );

    assertExactKeys(descriptors, [
      "styleProjection",
      "vectorSourceCapabilities",
    ]);

    return deepFreezePlainData({
      styleProjection,
      vectorSourceCapabilities,
    });
  });
}

function samePlainData(left: unknown, right: unknown): boolean {
  if (Object.is(left, right)) return true;

  if (Array.isArray(left) || Array.isArray(right)) {
    return (
      Array.isArray(left) &&
      Array.isArray(right) &&
      left.length === right.length &&
      left.every((entry, index) => samePlainData(entry, right[index]))
    );
  }

  if (
    typeof left !== "object" ||
    left === null ||
    typeof right !== "object" ||
    right === null
  ) {
    return false;
  }

  const leftRecord = left as Record<string, unknown>;
  const rightRecord = right as Record<string, unknown>;
  const leftKeys = Object.keys(leftRecord).sort();
  const rightKeys = Object.keys(rightRecord).sort();

  return (
    leftKeys.length === rightKeys.length &&
    leftKeys.every(
      (key, index) =>
        key === rightKeys[index] &&
        samePlainData(leftRecord[key], rightRecord[key]),
    )
  );
}

function rejectRuntimeTheme(
  reason: MapThemeCompatibilityReason,
): Extract<MentorDemoRuntimeStyleThemeResult, { kind: "rejected" }> {
  return Object.freeze({
    kind: "rejected",
    reason,
    fallback: "local",
    primitiveFavoriteFallback:
      MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK,
  });
}

function matchedSourceLayers(
  rule: MentorDemoUserApprovedThemeRule,
  sourceLayers: ReadonlySet<string>,
): string[] {
  return rule.sourceLayers.filter((sourceLayer) =>
    sourceLayers.has(sourceLayer),
  );
}

function buildThemeOperations(
  candidate: MentorDemoUserApprovedThemeCandidate,
  sourceId: string,
  sourceLayers: ReadonlySet<string>,
): Readonly<{
  operations: readonly MentorDemoRuntimeStyleThemeOperation[];
  coreCoverage: readonly string[];
}> | null {
  const operations: MentorDemoRuntimeStyleThemeOperation[] = [
    {
      kind: "road-pattern-registration",
      operationId: "__pinpop_road_patterns__",
      pixelRatio: candidate.roadPatterns.pixelRatio,
      atomic: candidate.roadPatterns.atomic,
      fallback: candidate.roadPatterns.fallback,
      registrations: candidate.roadPatterns.registrations,
      diagnostics: candidate.roadPatterns.diagnostics,
    },
    {
      kind: "subway-track-pattern-registration",
      operationId: "__pinpop_subway_track_pattern__",
      pixelRatio: candidate.subwayTrackPattern.pixelRatio,
      fallback: candidate.subwayTrackPattern.fallback,
      registration: candidate.subwayTrackPattern.registration,
      diagnostics: candidate.subwayTrackPattern.diagnostics,
    },
    {
      kind: "background",
      layerId: "__pinpop_background__",
      semanticRole: "surface-background",
      color: candidate.background.color,
      patternAssetId: candidate.background.patternAssetId,
      patternMinZoom: candidate.background.patternMinZoom,
      patternOpacityStops: candidate.background.patternOpacityStops,
    },
  ];
  const coverage = new Set<string>();

  for (const rule of candidate.rules) {
    const matched = matchedSourceLayers(rule, sourceLayers);

    if (matched.length === 0) continue;

    operations.push({
      kind: "theme-recipe",
      operationId: `__pinpop_${rule.semanticRole.replaceAll("-", "_")}__`,
      sourceId,
      sourceLayers: rule.sourceLayers,
      matchedSourceLayers: matched,
      semanticRole: rule.semanticRole,
      geometry: rule.geometry,
      minZoom: rule.minZoom,
      style: rule.style,
    });

    if (
      rule.semanticRole !== "road-network" ||
      matched.includes("road")
    ) {
      coverage.add(rule.semanticRole);
    }
  }

  if (candidate.requiredSemanticRoles.some((role) => !coverage.has(role))) {
    return null;
  }

  return { operations, coreCoverage: [...coverage] };
}

export function mapMentorDemoRuntimeStyleTheme(
  value: unknown,
  candidate: unknown = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
): MentorDemoRuntimeStyleThemeResult {
  const candidateValidation =
    validateMentorDemoUserApprovedThemeCandidate(candidate);

  if (candidateValidation.kind !== "valid") {
    return rejectRuntimeTheme(
      candidateValidation.issues.includes("DUPLICATE_ASSET_ID")
        ? "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE"
        : "THEME_PLAN_FAILED",
    );
  }

  if (
    !samePlainData(
      candidateValidation.candidate,
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
    )
  ) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  let input: MapThemeRuntimeStyleInput;

  try {
    input = readRuntimeStyleInput(value);
  } catch (error) {
    return rejectRuntimeTheme(
      error instanceof ContractReadFailure && error.kind === "limit"
        ? "STYLE_PROJECTION_LIMIT_EXCEEDED"
        : "STYLE_PROJECTION_INVALID",
    );
  }

  const completeCapabilities = input.vectorSourceCapabilities.filter(
    (capability) => capability.status === "COMPLETE",
  );

  if (completeCapabilities.length === 0) {
    return rejectRuntimeTheme("SOURCE_CAPABILITY_MISSING");
  }

  const eligibleCapabilities = completeCapabilities.filter((capability) => {
    const sourceLayers = new Set(capability.sourceLayers);
    return MAP_THEME_REQUIRED_SOURCE_LAYERS.every((sourceLayer) =>
      sourceLayers.has(sourceLayer),
    );
  });

  if (eligibleCapabilities.length === 0) {
    return rejectRuntimeTheme("REQUIRED_SOURCE_LAYER_MISSING");
  }

  if (eligibleCapabilities.length > 1) {
    return rejectRuntimeTheme("SOURCE_CAPABILITY_AMBIGUOUS");
  }

  const selectedCapability = eligibleCapabilities[0]!;
  const selectedSourceLayers = new Set(selectedCapability.sourceLayers);
  const railwayPresentationSemanticRule =
    PINPOP_V3_PLANET_V4_SEMANTIC_RULES.find(
      isRailwayPresentationSemanticRule,
    );

  if (railwayPresentationSemanticRule === undefined) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  const activeImageIds = candidateValidation.candidate.assets.map(
    (asset) => asset.logicalId,
  );
  const activeImageIdSet = new Set(activeImageIds);

  if (activeImageIdSet.size !== activeImageIds.length) {
    return rejectRuntimeTheme("IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE");
  }

  const suppressions: MapThemeProviderLayerSuppression[] = [];

  for (const layer of input.styleProjection.providerLayers) {
    const dynamic = layer.imageReferences.some(
      (reference) => reference.kind === "dynamic",
    );

    if (!SUPPRESSIBLE_PROVIDER_LAYER_TYPES.has(layer.type)) {
      return rejectRuntimeTheme(
        dynamic
          ? "DYNAMIC_IMAGE_POLICY_VIOLATION"
          : "THEME_PLAN_FAILED",
      );
    }

    for (const reference of layer.imageReferences) {
      if (
        reference.kind === "literal" &&
        reference.literalId !== undefined &&
        (activeImageIdSet.has(reference.literalId) ||
          RESERVED_IMAGE_PREFIXES.some((prefix) =>
            reference.literalId!.startsWith(prefix),
          ))
      ) {
        return rejectRuntimeTheme("IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE");
      }
    }

    suppressions.push({
      layerId: layer.id,
      phase: "suppress-before-registry",
      visibility: "none",
      reason:
        layer.type === "symbol" &&
        layer.sourceLayer !== undefined &&
        candidateValidation.candidate.suppressedSymbolSourceLayers.includes(
          layer.sourceLayer,
        )
          ? "generic-provider-symbol"
          : "approved-theme-reset",
    });
  }

  const theme = buildThemeOperations(
    candidateValidation.candidate,
    selectedCapability.sourceId,
    selectedSourceLayers,
  );

  if (theme === null) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  const favoriteAsset = candidateValidation.candidate.assets.find(
    (asset) => asset.logicalId === candidateValidation.candidate.favorite.assetId,
  );
  const subwayStationAsset = candidateValidation.candidate.assets.find(
    (asset) => asset.role === "subway-station",
  );

  if (favoriteAsset === undefined || subwayStationAsset === undefined) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  return deepFreezePlainData({
    kind: "mapped",
    candidateIdentity: {
      candidateId: candidateValidation.candidate.candidateId,
      revision: candidateValidation.candidate.revision,
      manifestRevision: candidateValidation.candidate.manifestRevision,
      manifestDigest: candidateValidation.candidate.manifestDigest,
      previewHarnessRevision:
        candidateValidation.candidate.previewHarnessRevision,
      previewFixture: candidateValidation.candidate.previewFixture,
      approvedSelection: candidateValidation.candidate.approvedSelection,
    },
    semanticSourceRecipes: {
      railway: {
        sourceId: selectedCapability.sourceId,
        sourceLayer: "railway",
      },
      subway: {
        sourceId: selectedCapability.sourceId,
        sourceLayer: "subway",
      },
    },
    railwayPresentation: {
      revision: "pp159-railway-subway-route-bridge-v1",
      sourceId: selectedCapability.sourceId,
      sourceLayer: railwayPresentationSemanticRule.sourceLayers[0],
      geometry: railwayPresentationSemanticRule.geometry,
      acceptedClasses: [...railwayPresentationSemanticRule.acceptedClasses],
      visualRecipeRole: "subway-route",
      order: "before-subway",
    },
    providerLayerSuppressions: suppressions,
    imageRegistryPreflight: {
      required: true,
      phase: "before-registration",
      activeImageIds,
    },
    operations: theme.operations,
    coreCoverage: theme.coreCoverage,
    renderOrder: candidateValidation.candidate.renderOrder,
    activeCartographyAssets: candidateValidation.candidate.assets.filter(
      (asset) => CARTOGRAPHY_ROLES.has(asset.role),
    ),
    subwayStationAsset,
    favoriteAsset,
    favorite: candidateValidation.candidate.favorite,
    roadPatterns: candidateValidation.candidate.roadPatterns,
    subwayTrackPattern: candidateValidation.candidate.subwayTrackPattern,
    primitiveFallback: candidateValidation.candidate.favorite.primitiveFallback,
  });
}

export function mapMentorDemoUrbanRailwayRuntimeStyleTheme(
  value: unknown,
  candidate: unknown = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
): MentorDemoUrbanRailwayRuntimeStyleThemeResult {
  const candidateValidation =
    validateMentorDemoUserApprovedThemeCandidate(candidate);

  if (candidateValidation.kind !== "valid") {
    return rejectRuntimeTheme(
      candidateValidation.issues.includes("DUPLICATE_ASSET_ID")
        ? "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE"
        : "THEME_PLAN_FAILED",
    );
  }

  if (
    !samePlainData(
      candidateValidation.candidate,
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
    )
  ) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  let input: MapThemeRuntimeStyleInput;

  try {
    input = readRuntimeStyleInput(value);
  } catch (error) {
    return rejectRuntimeTheme(
      error instanceof ContractReadFailure && error.kind === "limit"
        ? "STYLE_PROJECTION_LIMIT_EXCEEDED"
        : "STYLE_PROJECTION_INVALID",
    );
  }

  const completeCapabilities = input.vectorSourceCapabilities.filter(
    (capability) => capability.status === "COMPLETE",
  );

  if (completeCapabilities.length === 0) {
    return rejectRuntimeTheme("SOURCE_CAPABILITY_MISSING");
  }

  const eligibleCapabilities = completeCapabilities.filter((capability) => {
    const sourceLayers = new Set(capability.sourceLayers);
    return MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS.every((sourceLayer) =>
      sourceLayers.has(sourceLayer),
    );
  });

  if (eligibleCapabilities.length === 0) {
    return rejectRuntimeTheme("REQUIRED_SOURCE_LAYER_MISSING");
  }

  if (eligibleCapabilities.length > 1) {
    return rejectRuntimeTheme("SOURCE_CAPABILITY_AMBIGUOUS");
  }

  const selectedCapability = eligibleCapabilities[0]!;
  const selectedSourceLayers = new Set(selectedCapability.sourceLayers);
  const activeImageIds = candidateValidation.candidate.assets.map(
    (asset) => asset.logicalId,
  );
  const activeImageIdSet = new Set(activeImageIds);

  if (activeImageIdSet.size !== activeImageIds.length) {
    return rejectRuntimeTheme("IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE");
  }

  const suppressions: MapThemeProviderLayerSuppression[] = [];

  for (const layer of input.styleProjection.providerLayers) {
    const dynamic = layer.imageReferences.some(
      (reference) => reference.kind === "dynamic",
    );

    if (!SUPPRESSIBLE_PROVIDER_LAYER_TYPES.has(layer.type)) {
      return rejectRuntimeTheme(
        dynamic ? "DYNAMIC_IMAGE_POLICY_VIOLATION" : "THEME_PLAN_FAILED",
      );
    }

    for (const reference of layer.imageReferences) {
      if (
        reference.kind === "literal" &&
        reference.literalId !== undefined &&
        (activeImageIdSet.has(reference.literalId) ||
          RESERVED_IMAGE_PREFIXES.some((prefix) =>
            reference.literalId!.startsWith(prefix),
          ))
      ) {
        return rejectRuntimeTheme("IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE");
      }
    }

    suppressions.push({
      layerId: layer.id,
      phase: "suppress-before-registry",
      visibility: "none",
      reason:
        layer.type === "symbol" &&
        layer.sourceLayer !== undefined &&
        candidateValidation.candidate.suppressedSymbolSourceLayers.includes(
          layer.sourceLayer,
        )
          ? "generic-provider-symbol"
          : "approved-theme-reset",
    });
  }

  const theme = buildThemeOperations(
    candidateValidation.candidate,
    selectedCapability.sourceId,
    selectedSourceLayers,
  );

  if (theme === null) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  const favoriteAsset = candidateValidation.candidate.assets.find(
    (asset) =>
      asset.logicalId === candidateValidation.candidate.favorite.assetId,
  );
  const subwayStationAsset = candidateValidation.candidate.assets.find(
    (asset) => asset.role === "subway-station",
  );

  if (favoriteAsset === undefined || subwayStationAsset === undefined) {
    return rejectRuntimeTheme("THEME_PLAN_FAILED");
  }

  return deepFreezePlainData({
    kind: "mapped",
    candidateIdentity: {
      candidateId: candidateValidation.candidate.candidateId,
      revision: candidateValidation.candidate.revision,
      manifestRevision: candidateValidation.candidate.manifestRevision,
      manifestDigest: candidateValidation.candidate.manifestDigest,
      previewHarnessRevision:
        candidateValidation.candidate.previewHarnessRevision,
      previewFixture: candidateValidation.candidate.previewFixture,
      approvedSelection: candidateValidation.candidate.approvedSelection,
    },
    semanticSourceRecipes: {
      subway: {
        sourceId: selectedCapability.sourceId,
        sourceLayer: "subway",
      },
    },
    urbanRailwayPresentation: MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2,
    providerLayerSuppressions: suppressions,
    imageRegistryPreflight: {
      required: true,
      phase: "before-registration",
      activeImageIds,
    },
    operations: theme.operations,
    coreCoverage: theme.coreCoverage,
    renderOrder: candidateValidation.candidate.renderOrder,
    activeCartographyAssets: candidateValidation.candidate.assets.filter(
      (asset) => CARTOGRAPHY_ROLES.has(asset.role),
    ),
    subwayStationAsset,
    favoriteAsset,
    favorite: candidateValidation.candidate.favorite,
    roadPatterns: candidateValidation.candidate.roadPatterns,
    subwayTrackPattern: candidateValidation.candidate.subwayTrackPattern,
    primitiveFallback: candidateValidation.candidate.favorite.primitiveFallback,
  });
}
