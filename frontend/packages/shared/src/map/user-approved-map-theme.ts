import candidateDocument from "./user-approved-map-theme-v2.json";

export const MENTOR_DEMO_USER_APPROVED_THEME_PROVENANCE =
  "pinpop-generated" as const;

export const MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK =
  "legacy-platform-primitive" as const;

export type MentorDemoUserApprovedThemeAssetRole =
  | "surface-background"
  | "water-area"
  | "road-walkway"
  | "road-carriageway"
  | "subway-track"
  | "subway-station"
  | "favorite-marker";

export type MentorDemoUserApprovedThemeRenderKind =
  | "background-pattern"
  | "fill-pattern"
  | "line-pattern"
  | "symbol-icon";

export type MentorDemoUserApprovedThemeRoadPatternGroup =
  | "walkway"
  | "carriageway";

export type MentorDemoUserApprovedThemeSemanticRole =
  | "land-convergence"
  | "water-area"
  | "waterway-line"
  | "road-network"
  | "building-area"
  | "subway-route"
  | "subway-station";

export type MentorDemoUserApprovedThemeGeometry =
  | "polygon"
  | "line"
  | "point";

export type MentorDemoUserApprovedThemeProviderSourceType =
  | "vector"
  | "raster"
  | "image"
  | "video"
  | "canvas"
  | "raster-dem"
  | "geojson";

export interface MentorDemoUserApprovedThemeAsset {
  readonly logicalId: string;
  readonly role: MentorDemoUserApprovedThemeAssetRole;
  readonly renderKind: MentorDemoUserApprovedThemeRenderKind;
  readonly repositoryPath: string;
  readonly width: number;
  readonly height: number;
  readonly encodedBytes: number;
  readonly sha256: string;
  readonly active: true;
}

export type MentorDemoUserApprovedThemeNumberStops = readonly (
  readonly [number, number]
)[];

export type MentorDemoUserApprovedThemeColorStops = readonly (
  readonly [number, string]
)[];

export type MentorDemoUserApprovedThemeZoomValue =
  | number
  | MentorDemoUserApprovedThemeNumberStops;

export interface MentorDemoUserApprovedThemeLineLayout {
  readonly cap: "round";
  readonly join: "round";
}

export interface MentorDemoUserApprovedThemeRoadLineLayout
  extends MentorDemoUserApprovedThemeLineLayout {
  readonly sortKey: {
    readonly kind: "coalesced-number-property";
    readonly property: "layer";
    readonly fallback: 0;
  };
}

export type MentorDemoUserApprovedThemeRuleStyle =
  | {
      readonly kind: "converge-to-background";
    }
  | {
      readonly kind: "fill-pattern";
      readonly color: string;
      readonly patternAssetId: string;
      readonly opacity: number;
      readonly patternMinZoom: number;
      readonly outline: {
        readonly color: string;
        readonly minZoom: number;
        readonly lineLayout: MentorDemoUserApprovedThemeLineLayout;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly blurStops: MentorDemoUserApprovedThemeNumberStops;
        readonly offsetStops: MentorDemoUserApprovedThemeNumberStops;
      };
    }
  | {
      readonly kind: "line";
      readonly color: string;
      readonly opacity: number;
      readonly lineLayout: MentorDemoUserApprovedThemeLineLayout;
      readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
    }
  | {
      readonly kind: "road-network";
      readonly widthInterpolationBase: number;
      readonly lineLayout: MentorDemoUserApprovedThemeRoadLineLayout;
      readonly structures: readonly {
        readonly id: "tunnel" | "ground" | "bridge";
        readonly selector:
          | {
              readonly kind: "equals";
              readonly property: "brunnel";
              readonly value: "tunnel" | "bridge";
            }
          | {
              readonly kind: "not-in";
              readonly property: "brunnel";
              readonly values: readonly ["bridge", "tunnel"];
            };
        readonly opacity: number;
        readonly patterns: boolean;
        readonly highlights: boolean;
      }[];
      readonly tiers: readonly {
        readonly id:
          | "service"
          | "minor"
          | "tertiary"
          | "secondary"
          | "primary"
          | "motorway";
        readonly classes: readonly string[];
        readonly group: MentorDemoUserApprovedThemeRoadPatternGroup;
        readonly minZoom: number;
        readonly patternMinZoom: number;
        readonly patternAssetId: string;
        readonly patternOpacity: MentorDemoUserApprovedThemeZoomValue;
        readonly surfaceColor: string;
        readonly surfaceOpacity: MentorDemoUserApprovedThemeZoomValue;
        readonly surfaceWidthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly casingColor: string;
        readonly casingOpacity: MentorDemoUserApprovedThemeZoomValue;
        readonly casingWidthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly highlight: {
          readonly color: string;
          readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
          readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
          readonly blur: number;
        } | null;
      }[];
      readonly pathway: {
        readonly sourceLayer: "pathway";
        readonly classes: readonly [
          "cycleway",
          "footway",
          "path",
          "pedestrian",
          "steps",
        ];
        readonly filter: {
          readonly excludeAccess: "no";
          readonly excludeConstruction: true;
          readonly excludeIndoor: true;
        };
        readonly group: "walkway";
        readonly minZoom: number;
        readonly patternMinZoom: number;
        readonly patternAssetId: string;
        readonly lineLayout: MentorDemoUserApprovedThemeRoadLineLayout;
        readonly surfaceColor: string;
        readonly surfaceOpacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly surfaceWidthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly casingColor: string;
        readonly casingOpacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly casingWidthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly patternOpacityStops: MentorDemoUserApprovedThemeNumberStops;
      };
    }
  | {
      readonly kind: "subway-route-pattern";
      readonly filter: {
        readonly requireMain: true;
        readonly excludeConstruction: true;
        readonly excludedServices: readonly [
          "crossover",
          "siding",
          "spur",
          "yard",
        ];
      };
      readonly lineLayout: MentorDemoUserApprovedThemeLineLayout;
      readonly offset: {
        readonly property: "offset";
        readonly fallback: 0;
        readonly stops: MentorDemoUserApprovedThemeNumberStops;
      };
      readonly shadow: {
        readonly color: string;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly blur: number;
        readonly translate: readonly [number, number];
        readonly translateAnchor: "viewport";
      };
      readonly casing: {
        readonly color: string;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
      };
      readonly routeColor: {
        readonly property: "colour";
        readonly fallback: string;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
      };
      readonly track: {
        readonly assetId: string;
        readonly minZoom: 12.5;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
      };
    }
  | {
      readonly kind: "building-footprint";
      readonly filter: {
        readonly excludeUnderground: true;
        readonly minimumLayer: 0;
      };
      readonly shadow: {
        readonly minZoom: number;
        readonly color: string;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly translate: readonly [number, number];
        readonly translateAnchor: "viewport";
        readonly antialias: false;
      };
      readonly roof: {
        readonly minZoom: number;
        readonly colorStops: MentorDemoUserApprovedThemeColorStops;
        readonly opacity: number;
        readonly antialias: true;
      };
      readonly outline: {
        readonly minZoom: number;
        readonly color: string;
        readonly lineLayout: MentorDemoUserApprovedThemeLineLayout;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
        readonly widthStops: MentorDemoUserApprovedThemeNumberStops;
        readonly blur: number;
      };
    }
  | {
      readonly kind: "symbol-icon";
      readonly assetId: string;
      readonly propertyEquals: Readonly<Record<string, string>>;
      readonly pixelRatio: number;
      readonly symbolPlacement: "point";
      readonly anchor: "center";
      readonly padding: number;
      readonly allowOverlap: false;
      readonly ignorePlacement: false;
      readonly iconOptional: false;
      readonly textOptional: false;
      readonly sortKeyProperty: string;
      readonly sortKeyFallback: number;
      readonly sizeStops: MentorDemoUserApprovedThemeNumberStops;
      readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
      readonly label: {
        readonly field: {
          readonly kind: "coalesce-properties";
          readonly properties: readonly [
            "name:ko",
            "name_ko",
            "name",
            "name_en",
          ];
          readonly fallback: "";
        };
        readonly font: readonly ["Noto Sans Bold"];
        readonly sizeStops: MentorDemoUserApprovedThemeNumberStops;
        readonly anchor: "top";
        readonly offset: readonly [0, 1.75];
        readonly maxWidth: 8;
        readonly letterSpacing: 0.01;
        readonly padding: 4;
        readonly allowOverlap: false;
        readonly ignorePlacement: false;
        readonly color: "#4B382B";
        readonly haloColor: "rgba(255,248,225,.98)";
        readonly haloWidth: 2;
        readonly haloBlur: 0.35;
        readonly opacityStops: MentorDemoUserApprovedThemeNumberStops;
      };
    };

export interface MentorDemoUserApprovedThemeRule {
  readonly semanticRole: MentorDemoUserApprovedThemeSemanticRole;
  readonly sourceLayers: readonly string[];
  readonly geometry: MentorDemoUserApprovedThemeGeometry;
  readonly minZoom: number;
  readonly style: MentorDemoUserApprovedThemeRuleStyle;
}

export interface MentorDemoUserApprovedThemeCandidate {
  readonly schemaVersion: 2;
  readonly candidateId: string;
  readonly revision: string;
  readonly provenance: typeof MENTOR_DEMO_USER_APPROVED_THEME_PROVENANCE;
  readonly ownerGenerationAttested: true;
  readonly approvedSelection: {
    readonly theme: "T";
    readonly tile: "T5";
    readonly road: "R3";
    readonly subwayStation: "S3";
  };
  readonly manifestRevision: string;
  readonly manifestDigest: string;
  readonly previewHarnessRevision: string;
  readonly previewFixture: {
    readonly id: string;
    readonly viewportWidth: number;
    readonly viewportHeight: number;
    readonly zooms: readonly number[];
    readonly subwayRouteOffsetIndex: 1;
  };
  readonly limits: {
    readonly maxActiveCartographyAssets: number;
    readonly maxActiveAssetEncodedBytes: number;
    readonly maxActiveAssetDecodedPixels: number;
    readonly maxAssetDimension: number;
    readonly maxOverlayAssets: number;
    readonly maxOverlayAssetEncodedBytes: number;
    readonly maxOverlayEncodedBytes: number;
    readonly maxOverlayDecodedPixels: number;
  };
  readonly assets: readonly MentorDemoUserApprovedThemeAsset[];
  readonly palette: Readonly<Record<string, string>>;
  readonly background: {
    readonly color: string;
    readonly patternAssetId: string;
    readonly patternMinZoom: number;
    readonly patternOpacityStops: MentorDemoUserApprovedThemeNumberStops;
  };
  readonly roadPatterns: {
    readonly pixelRatio: 1;
    readonly atomic: true;
    readonly fallback: "solid";
    readonly registrations: readonly [
      {
        readonly group: "walkway";
        readonly assetId: string;
      },
      {
        readonly group: "carriageway";
        readonly assetId: string;
      },
    ];
    readonly diagnostics: {
      readonly readyText: "도로 재질 2/2 ON";
      readonly fallbackText: "도로 단색 fallback";
    };
  };
  readonly subwayTrackPattern: {
    readonly pixelRatio: 8;
    readonly fallback: "solid-route";
    readonly registration: {
      readonly assetId: string;
    };
    readonly diagnostics: {
      readonly readyText: "지하철 선로 재질 1/1 ON";
      readonly fallbackText: "지하철 선로 단색 fallback";
    };
  };
  readonly renderOrder: readonly string[];
  readonly rules: readonly MentorDemoUserApprovedThemeRule[];
  readonly requiredSemanticRoles: readonly (
    | "water-area"
    | "road-network"
    | "building-area"
    | "subway-route"
    | "subway-station"
  )[];
  readonly suppressedSymbolSourceLayers: readonly string[];
  readonly favorite: {
    readonly assetId: string;
    readonly primitiveFallback: typeof MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK;
    readonly pixelRatio: number;
    readonly anchor: "bottom";
    readonly defaultScale: number;
    readonly selectedScale: number;
    readonly allowOverlap: true;
    readonly ignorePlacement: true;
  };
}

export type MentorDemoUserApprovedThemeCandidateIssue =
  | "INVALID_CANDIDATE_DOCUMENT"
  | "INVALID_CANDIDATE_IDENTITY"
  | "INVALID_LIMITS"
  | "INVALID_ASSET"
  | "DUPLICATE_ASSET_ID"
  | "DUPLICATE_ASSET_PATH"
  | "INVALID_ACTIVE_ROLE_COUNT"
  | "ASSET_BUDGET_EXCEEDED"
  | "INVALID_RECIPE"
  | "INVALID_FAVORITE_CONTRACT";

export type MentorDemoUserApprovedThemeCandidateValidation =
  | {
      readonly kind: "valid";
      readonly candidate: MentorDemoUserApprovedThemeCandidate;
      readonly stats: {
        readonly activeAssetCount: number;
        readonly activeCartographyAssetCount: number;
        readonly activeOverlayAssetCount: number;
        readonly encodedBytes: number;
        readonly decodedPixels: number;
      };
    }
  | {
      readonly kind: "rejected";
      readonly issues: readonly MentorDemoUserApprovedThemeCandidateIssue[];
    };

export type MentorDemoUserApprovedThemeOperation =
  | {
      readonly kind: "road-pattern-registration";
      readonly operationId: "__pinpop_road_patterns__";
      readonly pixelRatio: 1;
      readonly atomic: true;
      readonly fallback: "solid";
      readonly registrations: MentorDemoUserApprovedThemeCandidate["roadPatterns"]["registrations"];
      readonly diagnostics: MentorDemoUserApprovedThemeCandidate["roadPatterns"]["diagnostics"];
    }
  | {
      readonly kind: "subway-track-pattern-registration";
      readonly operationId: "__pinpop_subway_track_pattern__";
      readonly pixelRatio: 8;
      readonly fallback: "solid-route";
      readonly registration: MentorDemoUserApprovedThemeCandidate["subwayTrackPattern"]["registration"];
      readonly diagnostics: MentorDemoUserApprovedThemeCandidate["subwayTrackPattern"]["diagnostics"];
    }
  | {
      readonly kind: "background";
      readonly layerId: "__pinpop_background__";
      readonly semanticRole: "surface-background";
      readonly color: string;
      readonly patternAssetId: string;
      readonly patternMinZoom: number;
      readonly patternOpacityStops: MentorDemoUserApprovedThemeNumberStops;
    }
  | {
      readonly kind: "theme-recipe";
      readonly operationId: string;
      /** Request-local vector source handle, never persisted. */
      readonly sourceId: string;
      readonly sourceLayers: readonly string[];
      readonly matchedSourceLayers: readonly string[];
      readonly semanticRole: MentorDemoUserApprovedThemeSemanticRole;
      readonly geometry: MentorDemoUserApprovedThemeGeometry;
      readonly minZoom: number;
      readonly style: MentorDemoUserApprovedThemeRuleStyle;
    }
  | {
      readonly kind: "suppress-provider-layer";
      /** Request-local renderer handle, never a durable provider key. */
      readonly layerId: string;
      /** Null only for source-less provider background layers. */
      readonly sourceId: string | null;
      /** Null for background and non-vector provider layers. */
      readonly sourceLayer: string | null;
      /** Null only for source-less provider background layers. */
      readonly sourceType: MentorDemoUserApprovedThemeProviderSourceType | null;
      readonly layerType: string;
      readonly visibility: "none";
      readonly reason: "approved-theme-reset" | "generic-provider-symbol";
    };

export type MentorDemoUserApprovedThemeRejectionReason =
  | "INVALID_CANDIDATE"
  | "INVALID_STYLE_DOCUMENT"
  | "MISSING_VECTOR_SOURCE"
  | "AMBIGUOUS_VECTOR_SOURCE"
  | "DYNAMIC_PROVIDER_IMAGE_REFERENCE"
  | "PROVIDER_IMAGE_NAMESPACE_COLLISION"
  | "AMBIGUOUS_SEMANTIC_MAPPING"
  | "INSUFFICIENT_CORE_COVERAGE";

export type MentorDemoUserApprovedThemeResult =
  | {
      readonly kind: "mapped";
      readonly candidateIdentity: {
        readonly candidateId: string;
        readonly revision: string;
        readonly manifestRevision: string;
        readonly manifestDigest: string;
        readonly previewHarnessRevision: string;
        readonly previewFixture: MentorDemoUserApprovedThemeCandidate["previewFixture"];
        readonly approvedSelection: MentorDemoUserApprovedThemeCandidate["approvedSelection"];
      };
      readonly operations: readonly MentorDemoUserApprovedThemeOperation[];
      readonly coreCoverage: readonly string[];
      readonly renderOrder: readonly string[];
      readonly activeCartographyAssets: readonly MentorDemoUserApprovedThemeAsset[];
      readonly subwayStationAsset: MentorDemoUserApprovedThemeAsset;
      readonly favoriteAsset: MentorDemoUserApprovedThemeAsset;
      readonly favorite: MentorDemoUserApprovedThemeCandidate["favorite"];
      readonly roadPatterns: MentorDemoUserApprovedThemeCandidate["roadPatterns"];
      readonly subwayTrackPattern: MentorDemoUserApprovedThemeCandidate["subwayTrackPattern"];
      readonly primitiveFallback: typeof MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK;
    }
  | {
      readonly kind: "rejected";
      readonly reason: MentorDemoUserApprovedThemeRejectionReason;
      readonly fallback: "local";
      readonly primitiveFavoriteFallback: typeof MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK;
    };

type SnapshotBudget = { remaining: number };
type SnapshotResult =
  | { readonly kind: "data"; readonly value: unknown }
  | { readonly kind: "invalid" };

type ParsedProviderLayer = {
  readonly id: string;
  readonly type: string;
  readonly sourceId: string | null;
  readonly sourceLayer: string | null;
  readonly sourceType: MentorDemoUserApprovedThemeProviderSourceType | null;
  readonly geometry: MentorDemoUserApprovedThemeGeometry | null;
  readonly filter: unknown;
  readonly minZoom: number;
  readonly maxZoom: number;
  readonly hidden: boolean;
  readonly paint: Readonly<Record<string, unknown>>;
  readonly layout: Readonly<Record<string, unknown>>;
};

type ParsedProviderStyle = {
  readonly vectorSourceId: string;
  readonly layers: readonly ParsedProviderLayer[];
};

type StyleParseResult =
  | { readonly kind: "valid"; readonly style: ParsedProviderStyle }
  | {
      readonly kind: "rejected";
      readonly reason: MentorDemoUserApprovedThemeRejectionReason;
    };

const INVALID_SNAPSHOT: SnapshotResult = { kind: "invalid" };
const COLOR_PATTERN = /^#[0-9A-F]{6}$/;
const SHA256_PATTERN = /^[a-f0-9]{64}$/;
const IDENTIFIER_PATTERN = /^[a-z0-9][a-z0-9-]{0,127}$/;
const MAX_OVERLAY_ASSET_ENCODED_BYTES = 1_048_576;
const REPOSITORY_ASSET_PATH_PATTERN =
  /^frontend\/packages\/shared\/src\/map\/user-approved-theme-assets\/v2\/[a-z0-9][a-z0-9._-]*\.png$/;
const RESERVED_IMAGE_PREFIXES = [
  "pinpop-theme-",
  "pinpop-v3-road-",
  "pinpop-v3-public-transit-",
] as const;
const PROVIDER_IMAGE_PROPERTIES = [
  "background-pattern",
  "fill-pattern",
  "fill-extrusion-pattern",
  "line-pattern",
  "icon-image",
] as const;
const MAPPER_OWNED_LAYER_PREFIX = "__pinpop_";
const CARTOGRAPHY_ROLES = new Set<MentorDemoUserApprovedThemeAssetRole>([
  "surface-background",
  "water-area",
  "road-walkway",
  "road-carriageway",
  "subway-track",
  "subway-station",
]);

function snapshotPlainData(
  value: unknown,
  depth = 0,
  budget: SnapshotBudget = { remaining: 20_000 },
): SnapshotResult {
  budget.remaining -= 1;

  if (budget.remaining < 0 || depth > 24) {
    return INVALID_SNAPSHOT;
  }

  if (
    value === null ||
    typeof value === "string" ||
    typeof value === "boolean"
  ) {
    return { kind: "data", value };
  }

  if (typeof value === "number") {
    return Number.isFinite(value)
      ? { kind: "data", value }
      : INVALID_SNAPSHOT;
  }

  if (Array.isArray(value)) {
    if (value.length > 2_000) {
      return INVALID_SNAPSHOT;
    }

    const output: unknown[] = [];

    for (let index = 0; index < value.length; index += 1) {
      const descriptor = Object.getOwnPropertyDescriptor(value, String(index));

      if (
        descriptor === undefined ||
        !descriptor.enumerable ||
        !("value" in descriptor)
      ) {
        return INVALID_SNAPSHOT;
      }

      const entry = snapshotPlainData(descriptor.value, depth + 1, budget);

      if (entry.kind === "invalid") {
        return entry;
      }

      output.push(entry.value);
    }

    return { kind: "data", value: output };
  }

  if (typeof value !== "object") {
    return INVALID_SNAPSHOT;
  }

  const prototype = Object.getPrototypeOf(value);

  if (prototype !== Object.prototype && prototype !== null) {
    return INVALID_SNAPSHOT;
  }

  const keys = Reflect.ownKeys(value);

  if (keys.length > 1_000 || keys.some((key) => typeof key !== "string")) {
    return INVALID_SNAPSHOT;
  }

  const output: Record<string, unknown> = Object.create(null);

  for (const key of keys as string[]) {
    const descriptor = Object.getOwnPropertyDescriptor(value, key);

    if (
      descriptor === undefined ||
      !descriptor.enumerable ||
      !("value" in descriptor)
    ) {
      return INVALID_SNAPSHOT;
    }

    const entry = snapshotPlainData(descriptor.value, depth + 1, budget);

    if (entry.kind === "invalid") {
      return entry;
    }

    output[key] = entry.value;
  }

  return { kind: "data", value: output };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function hasSamePlainData(left: unknown, right: unknown): boolean {
  if (Object.is(left, right)) {
    return true;
  }

  if (Array.isArray(left) || Array.isArray(right)) {
    return (
      Array.isArray(left) &&
      Array.isArray(right) &&
      left.length === right.length &&
      left.every((entry, index) => hasSamePlainData(entry, right[index]))
    );
  }

  if (!isRecord(left) || !isRecord(right)) {
    return false;
  }

  const leftKeys = Object.keys(left).sort();
  const rightKeys = Object.keys(right).sort();

  return (
    leftKeys.length === rightKeys.length &&
    leftKeys.every(
      (key, index) =>
        key === rightKeys[index] && hasSamePlainData(left[key], right[key]),
    )
  );
}

function deepFreezePlainData<T>(value: T): T {
  if (Array.isArray(value)) {
    for (const entry of value) {
      deepFreezePlainData(entry);
    }

    return Object.freeze(value) as T;
  }

  if (isRecord(value)) {
    for (const entry of Object.values(value)) {
      deepFreezePlainData(entry);
    }

    return Object.freeze(value) as T;
  }

  return value;
}

function frozenCandidateSnapshot(
  value: MentorDemoUserApprovedThemeCandidate,
): MentorDemoUserApprovedThemeCandidate {
  const snapshot = snapshotPlainData(value);

  if (snapshot.kind !== "data") {
    throw new Error("The repository-owned map theme candidate snapshot failed.");
  }

  return deepFreezePlainData(
    snapshot.value as MentorDemoUserApprovedThemeCandidate,
  );
}

function isPositiveInteger(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0;
}

function isNonNegativeFinite(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= 0;
}

function isNonEmptyString(value: unknown): value is string {
  return typeof value === "string" && value.trim() !== "";
}

function isNonEmptyStringArray(value: unknown): value is string[] {
  return (
    Array.isArray(value) &&
    value.length > 0 &&
    value.every((entry) => isNonEmptyString(entry))
  );
}

function isUsableVectorSourceDefinition(value: unknown): boolean {
  if (!isRecord(value) || value.type !== "vector") {
    return false;
  }

  if (value.url !== undefined && !isNonEmptyString(value.url)) {
    return false;
  }

  if (value.tiles !== undefined && !isNonEmptyStringArray(value.tiles)) {
    return false;
  }

  return value.url !== undefined || value.tiles !== undefined;
}

function isPowerOfTwo(value: number): boolean {
  return value > 0 && (value & (value - 1)) === 0;
}

function isUniqueStringArray(value: unknown): value is string[] {
  return (
    Array.isArray(value) &&
    value.length > 0 &&
    value.every((entry) => typeof entry === "string" && entry.length > 0) &&
    new Set(value).size === value.length
  );
}

function appendIssue(
  issues: MentorDemoUserApprovedThemeCandidateIssue[],
  issue: MentorDemoUserApprovedThemeCandidateIssue,
): void {
  if (!issues.includes(issue)) {
    issues.push(issue);
  }
}

function hasValidCandidateIdentity(
  value: Record<string, unknown>,
): boolean {
  const fixture = value.previewFixture;
  const selection = value.approvedSelection;

  return (
    value.schemaVersion === 2 &&
    typeof value.candidateId === "string" &&
    IDENTIFIER_PATTERN.test(value.candidateId) &&
    typeof value.revision === "string" &&
    IDENTIFIER_PATTERN.test(value.revision) &&
    value.provenance === MENTOR_DEMO_USER_APPROVED_THEME_PROVENANCE &&
    value.ownerGenerationAttested === true &&
    isRecord(selection) &&
    selection.theme === "T" &&
    selection.tile === "T5" &&
    selection.road === "R3" &&
    selection.subwayStation === "S3" &&
    typeof value.manifestRevision === "string" &&
    IDENTIFIER_PATTERN.test(value.manifestRevision) &&
    typeof value.manifestDigest === "string" &&
    SHA256_PATTERN.test(value.manifestDigest) &&
    typeof value.previewHarnessRevision === "string" &&
    IDENTIFIER_PATTERN.test(value.previewHarnessRevision) &&
    isRecord(fixture) &&
    typeof fixture.id === "string" &&
    IDENTIFIER_PATTERN.test(fixture.id) &&
    isPositiveInteger(fixture.viewportWidth) &&
    isPositiveInteger(fixture.viewportHeight) &&
    isUniqueStringArray(
      Array.isArray(fixture.zooms)
        ? fixture.zooms.map((zoom) => String(zoom))
        : fixture.zooms,
    ) &&
    (fixture.zooms as unknown[]).every(isNonNegativeFinite) &&
    fixture.subwayRouteOffsetIndex === 1
  );
}

function validateLimits(value: unknown): value is MentorDemoUserApprovedThemeCandidate["limits"] {
  if (!isRecord(value)) {
    return false;
  }

  return (
    value.maxActiveCartographyAssets === 16 &&
    value.maxActiveAssetEncodedBytes === 8_388_608 &&
    value.maxActiveAssetDecodedPixels === 4_194_304 &&
    value.maxAssetDimension === 512 &&
    value.maxOverlayAssets === 2 &&
    value.maxOverlayAssetEncodedBytes ===
      MAX_OVERLAY_ASSET_ENCODED_BYTES &&
    value.maxOverlayEncodedBytes === 2_097_152 &&
    value.maxOverlayDecodedPixels === 524_288
  );
}

function isColor(value: unknown): value is string {
  return typeof value === "string" && COLOR_PATTERN.test(value);
}

function isNumberStops(
  value: unknown,
  validOutput: (output: number) => boolean,
): value is MentorDemoUserApprovedThemeNumberStops {
  if (!Array.isArray(value) || value.length === 0) {
    return false;
  }

  let previousZoom = -1;

  for (const stop of value) {
    if (
      !Array.isArray(stop) ||
      stop.length !== 2 ||
      !isNonNegativeFinite(stop[0]) ||
      stop[0] <= previousZoom ||
      typeof stop[1] !== "number" ||
      !Number.isFinite(stop[1]) ||
      !validOutput(stop[1])
    ) {
      return false;
    }

    previousZoom = stop[0];
  }

  return true;
}

function isColorStops(
  value: unknown,
): value is MentorDemoUserApprovedThemeColorStops {
  if (!Array.isArray(value) || value.length === 0) {
    return false;
  }

  let previousZoom = -1;

  for (const stop of value) {
    if (
      !Array.isArray(stop) ||
      stop.length !== 2 ||
      !isNonNegativeFinite(stop[0]) ||
      stop[0] <= previousZoom ||
      !isColor(stop[1])
    ) {
      return false;
    }

    previousZoom = stop[0];
  }

  return true;
}

function isOpacity(value: unknown): value is number {
  return (
    typeof value === "number" &&
    Number.isFinite(value) &&
    value >= 0 &&
    value <= 1
  );
}

function isOpacityValue(
  value: unknown,
): value is MentorDemoUserApprovedThemeZoomValue {
  return isOpacity(value) || isNumberStops(value, isOpacity);
}

function isFiniteTuple(
  value: unknown,
): value is readonly [number, number] {
  return (
    Array.isArray(value) &&
    value.length === 2 &&
    value.every((entry) => typeof entry === "number" && Number.isFinite(entry))
  );
}

function isRoundLineLayout(
  value: unknown,
): value is MentorDemoUserApprovedThemeLineLayout {
  return isRecord(value) && value.cap === "round" && value.join === "round";
}

function isApprovedRoadLineLayout(
  value: unknown,
): value is MentorDemoUserApprovedThemeRoadLineLayout {
  if (!isRecord(value) || !isRoundLineLayout(value)) {
    return false;
  }

  const sortKey = (value as Record<string, unknown>).sortKey;

  return (
    isRecord(sortKey) &&
    sortKey.kind === "coalesced-number-property" &&
    sortKey.property === "layer" &&
    sortKey.fallback === 0
  );
}

function validateRoadStyle(
  style: Record<string, unknown>,
  assetIds: ReadonlySet<string>,
): boolean {
  const expectedStructures = [
    ["tunnel", false, false],
    ["ground", true, true],
    ["bridge", true, true],
  ] as const;
  const expectedTiers = [
    ["service", ["service"], "walkway"],
    ["minor", ["minor"], "walkway"],
    ["tertiary", ["tertiary"], "walkway"],
    ["secondary", ["secondary"], "carriageway"],
    ["primary", ["primary"], "carriageway"],
    ["motorway", ["motorway", "trunk"], "carriageway"],
  ] as const;

  if (
    style.kind !== "road-network" ||
    typeof style.widthInterpolationBase !== "number" ||
    !Number.isFinite(style.widthInterpolationBase) ||
    style.widthInterpolationBase <= 1 ||
    !isApprovedRoadLineLayout(style.lineLayout) ||
    !Array.isArray(style.structures) ||
    style.structures.length !== expectedStructures.length ||
    !Array.isArray(style.tiers) ||
    style.tiers.length !== expectedTiers.length ||
    !isRecord(style.pathway)
  ) {
    return false;
  }

  for (let index = 0; index < expectedStructures.length; index += 1) {
    const structure = style.structures[index];
    const [expectedId, expectedPatterns, expectedHighlights] =
      expectedStructures[index]!;

    if (
      !isRecord(structure) ||
      structure.id !== expectedId ||
      !isRecord(structure.selector) ||
      !isOpacity(structure.opacity) ||
      structure.patterns !== expectedPatterns ||
      structure.highlights !== expectedHighlights
    ) {
      return false;
    }

    if (expectedId === "ground") {
      if (
        structure.selector.kind !== "not-in" ||
        structure.selector.property !== "brunnel" ||
        !Array.isArray(structure.selector.values) ||
        structure.selector.values.length !== 2 ||
        structure.selector.values[0] !== "bridge" ||
        structure.selector.values[1] !== "tunnel" ||
        structure.patterns !== true ||
        structure.highlights !== true
      ) {
        return false;
      }
    } else if (
      structure.selector.kind !== "equals" ||
      structure.selector.property !== "brunnel" ||
      structure.selector.value !== expectedId ||
      structure.patterns !== expectedPatterns ||
      structure.highlights !== expectedHighlights
    ) {
      return false;
    }
  }

  for (let index = 0; index < expectedTiers.length; index += 1) {
    const tier = style.tiers[index];
    const [expectedId, expectedClasses, expectedGroup] = expectedTiers[index]!;

    if (
      !isRecord(tier) ||
      tier.id !== expectedId ||
      !Array.isArray(tier.classes) ||
      tier.classes.length !== expectedClasses.length ||
      !tier.classes.every((entry, classIndex) => entry === expectedClasses[classIndex]) ||
      tier.group !== expectedGroup ||
      !isNonNegativeFinite(tier.minZoom) ||
      !isNonNegativeFinite(tier.patternMinZoom) ||
      tier.patternMinZoom < tier.minZoom ||
      typeof tier.patternAssetId !== "string" ||
      !assetIds.has(tier.patternAssetId) ||
      !isOpacityValue(tier.patternOpacity) ||
      !isColor(tier.surfaceColor) ||
      !isOpacityValue(tier.surfaceOpacity) ||
      !isNumberStops(tier.surfaceWidthStops, (output) => output > 0) ||
      !isColor(tier.casingColor) ||
      !isOpacityValue(tier.casingOpacity) ||
      !isNumberStops(tier.casingWidthStops, (output) => output > 0)
    ) {
      return false;
    }

    if (expectedGroup === "walkway" && tier.highlight !== null) {
      return false;
    }

    if (expectedGroup === "carriageway") {
      if (
        !isRecord(tier.highlight) ||
        !isColor(tier.highlight.color) ||
        !isNumberStops(tier.highlight.opacityStops, isOpacity) ||
        !isNumberStops(tier.highlight.widthStops, (output) => output > 0) ||
        !isNonNegativeFinite(tier.highlight.blur)
      ) {
        return false;
      }
    }
  }

  const pathway = style.pathway;
  const expectedPathwayClasses = [
    "cycleway",
    "footway",
    "path",
    "pedestrian",
    "steps",
  ];

  if (
    pathway.sourceLayer !== "pathway" ||
    !Array.isArray(pathway.classes) ||
    pathway.classes.length !== expectedPathwayClasses.length ||
    !pathway.classes.every(
      (entry, index) => entry === expectedPathwayClasses[index],
    ) ||
    !isRecord(pathway.filter) ||
    pathway.filter.excludeAccess !== "no" ||
    pathway.filter.excludeConstruction !== true ||
    pathway.filter.excludeIndoor !== true ||
    pathway.group !== "walkway" ||
    !isNonNegativeFinite(pathway.minZoom) ||
    !isNonNegativeFinite(pathway.patternMinZoom) ||
    pathway.patternMinZoom < pathway.minZoom ||
    typeof pathway.patternAssetId !== "string" ||
    !assetIds.has(pathway.patternAssetId) ||
    !isApprovedRoadLineLayout(pathway.lineLayout) ||
    !isColor(pathway.surfaceColor) ||
    !isNumberStops(pathway.surfaceOpacityStops, isOpacity) ||
    !isNumberStops(pathway.surfaceWidthStops, (output) => output > 0) ||
    !isColor(pathway.casingColor) ||
    !isNumberStops(pathway.casingOpacityStops, isOpacity) ||
    !isNumberStops(pathway.casingWidthStops, (output) => output > 0) ||
    !isNumberStops(pathway.patternOpacityStops, isOpacity)
  ) {
    return false;
  }

  return true;
}

function validateSubwayRouteStyle(
  style: Record<string, unknown>,
  assetIds: ReadonlySet<string>,
): boolean {
  const excludedServices = ["crossover", "siding", "spur", "yard"];

  return (
    style.kind === "subway-route-pattern" &&
    isRecord(style.filter) &&
    style.filter.requireMain === true &&
    style.filter.excludeConstruction === true &&
    Array.isArray(style.filter.excludedServices) &&
    style.filter.excludedServices.length === excludedServices.length &&
    style.filter.excludedServices.every(
      (entry, index) => entry === excludedServices[index],
    ) &&
    isRoundLineLayout(style.lineLayout) &&
    isRecord(style.offset) &&
    style.offset.property === "offset" &&
    style.offset.fallback === 0 &&
    isNumberStops(style.offset.stops, (output) => output >= 0) &&
    isRecord(style.shadow) &&
    isColor(style.shadow.color) &&
    isNumberStops(style.shadow.opacityStops, isOpacity) &&
    isNumberStops(style.shadow.widthStops, (output) => output > 0) &&
    isNonNegativeFinite(style.shadow.blur) &&
    isFiniteTuple(style.shadow.translate) &&
    style.shadow.translateAnchor === "viewport" &&
    isRecord(style.casing) &&
    isColor(style.casing.color) &&
    isNumberStops(style.casing.opacityStops, isOpacity) &&
    isNumberStops(style.casing.widthStops, (output) => output > 0) &&
    isRecord(style.routeColor) &&
    style.routeColor.property === "colour" &&
    isColor(style.routeColor.fallback) &&
    isNumberStops(style.routeColor.opacityStops, isOpacity) &&
    isNumberStops(style.routeColor.widthStops, (output) => output > 0) &&
    isRecord(style.track) &&
    typeof style.track.assetId === "string" &&
    assetIds.has(style.track.assetId) &&
    style.track.minZoom === 12.5 &&
    isNumberStops(style.track.opacityStops, isOpacity) &&
    isNumberStops(style.track.widthStops, (output) => output > 0)
  );
}

function validateRule(
  value: unknown,
  assetIds: ReadonlySet<string>,
): value is MentorDemoUserApprovedThemeRule {
  if (
    !isRecord(value) ||
    !isRecord(value.style) ||
    !isUniqueStringArray(value.sourceLayers) ||
    !isNonNegativeFinite(value.minZoom)
  ) {
    return false;
  }

  const style = value.style;

  if (value.semanticRole === "land-convergence") {
    return value.geometry === "polygon" && style.kind === "converge-to-background";
  }

  if (value.semanticRole === "water-area") {
    return (
      value.geometry === "polygon" &&
      style.kind === "fill-pattern" &&
      isColor(style.color) &&
      typeof style.patternAssetId === "string" &&
      assetIds.has(style.patternAssetId) &&
      typeof style.opacity === "number" &&
      style.opacity > 0 &&
      style.opacity <= 1 &&
      isNonNegativeFinite(style.patternMinZoom) &&
      isRecord(style.outline) &&
      isColor(style.outline.color) &&
      isNonNegativeFinite(style.outline.minZoom) &&
      isRoundLineLayout(style.outline.lineLayout) &&
      isNumberStops(style.outline.opacityStops, isOpacity) &&
      isNumberStops(style.outline.widthStops, (output) => output > 0) &&
      isNumberStops(style.outline.blurStops, (output) => output >= 0) &&
      isNumberStops(style.outline.offsetStops, (output) => Number.isFinite(output))
    );
  }

  if (value.semanticRole === "waterway-line") {
    return (
      value.geometry === "line" &&
      style.kind === "line" &&
      isColor(style.color) &&
      typeof style.opacity === "number" &&
      style.opacity > 0 &&
      style.opacity <= 1 &&
      isRoundLineLayout(style.lineLayout) &&
      isNumberStops(style.widthStops, (output) => output > 0)
    );
  }

  if (value.semanticRole === "road-network") {
    return value.geometry === "line" && validateRoadStyle(style, assetIds);
  }

  if (value.semanticRole === "subway-route") {
    return (
      value.geometry === "line" && validateSubwayRouteStyle(style, assetIds)
    );
  }

  if (value.semanticRole === "building-area") {
    return (
      value.geometry === "polygon" &&
      style.kind === "building-footprint" &&
      isRecord(style.filter) &&
      style.filter.excludeUnderground === true &&
      style.filter.minimumLayer === 0 &&
      isRecord(style.shadow) &&
      isNonNegativeFinite(style.shadow.minZoom) &&
      isColor(style.shadow.color) &&
      isNumberStops(style.shadow.opacityStops, isOpacity) &&
      isFiniteTuple(style.shadow.translate) &&
      style.shadow.translateAnchor === "viewport" &&
      style.shadow.antialias === false &&
      isRecord(style.roof) &&
      isNonNegativeFinite(style.roof.minZoom) &&
      isColorStops(style.roof.colorStops) &&
      style.roof.opacity === 1 &&
      style.roof.antialias === true &&
      isRecord(style.outline) &&
      isNonNegativeFinite(style.outline.minZoom) &&
      isColor(style.outline.color) &&
      isRoundLineLayout(style.outline.lineLayout) &&
      isNumberStops(style.outline.opacityStops, isOpacity) &&
      isNumberStops(style.outline.widthStops, (output) => output > 0) &&
      isNonNegativeFinite(style.outline.blur)
    );
  }

  if (value.semanticRole === "subway-station") {
    const propertyEquals = style.propertyEquals;
    const label = style.label;
    const labelField = isRecord(label) ? label.field : null;
    const expectedLabelProperties = ["name:ko", "name_ko", "name", "name_en"];

    return (
      value.geometry === "point" &&
      style.kind === "symbol-icon" &&
      typeof style.assetId === "string" &&
      assetIds.has(style.assetId) &&
      isRecord(propertyEquals) &&
      Object.keys(propertyEquals).length === 2 &&
      propertyEquals.class === "railway" &&
      propertyEquals.subclass === "subway" &&
      style.pixelRatio === 4 &&
      style.symbolPlacement === "point" &&
      style.anchor === "center" &&
      style.padding === 6 &&
      style.allowOverlap === false &&
      style.ignorePlacement === false &&
      style.iconOptional === false &&
      style.textOptional === false &&
      style.sortKeyProperty === "rank" &&
      style.sortKeyFallback === 9999 &&
      isNumberStops(style.sizeStops, (output) => output > 0) &&
      isNumberStops(style.opacityStops, isOpacity) &&
      isRecord(label) &&
      isRecord(labelField) &&
      labelField.kind === "coalesce-properties" &&
      Array.isArray(labelField.properties) &&
      labelField.properties.length === expectedLabelProperties.length &&
      labelField.properties.every(
        (entry, index) => entry === expectedLabelProperties[index],
      ) &&
      labelField.fallback === "" &&
      Array.isArray(label.font) &&
      label.font.length === 1 &&
      label.font[0] === "Noto Sans Bold" &&
      isNumberStops(label.sizeStops, (output) => output > 0) &&
      label.anchor === "top" &&
      isFiniteTuple(label.offset) &&
      label.offset[0] === 0 &&
      label.offset[1] === 1.75 &&
      label.maxWidth === 8 &&
      label.letterSpacing === 0.01 &&
      label.padding === 4 &&
      label.allowOverlap === false &&
      label.ignorePlacement === false &&
      label.color === "#4B382B" &&
      label.haloColor === "rgba(255,248,225,.98)" &&
      label.haloWidth === 2 &&
      label.haloBlur === 0.35 &&
      isNumberStops(label.opacityStops, isOpacity)
    );
  }

  return false;
}

export function validateMentorDemoUserApprovedThemeCandidate(
  value: unknown,
): MentorDemoUserApprovedThemeCandidateValidation {
  const snapshot = snapshotPlainData(value);

  if (snapshot.kind === "invalid" || !isRecord(snapshot.value)) {
    return { kind: "rejected", issues: ["INVALID_CANDIDATE_DOCUMENT"] };
  }

  const candidate = snapshot.value;
  const issues: MentorDemoUserApprovedThemeCandidateIssue[] = [];

  if (!hasValidCandidateIdentity(candidate)) {
    appendIssue(issues, "INVALID_CANDIDATE_IDENTITY");
  }

  if (!validateLimits(candidate.limits)) {
    appendIssue(issues, "INVALID_LIMITS");
  }

  const assets = Array.isArray(candidate.assets) ? candidate.assets : [];
  const assetIds = new Set<string>();
  const assetPaths = new Set<string>();
  const roleCounts = new Map<string, number>();
  let activeCartographyAssetCount = 0;
  let activeOverlayAssetCount = 0;
  let encodedBytes = 0;
  let decodedPixels = 0;
  let overlayEncodedBytes = 0;
  let overlayDecodedPixels = 0;

  for (const asset of assets) {
    if (!isRecord(asset)) {
      appendIssue(issues, "INVALID_ASSET");
      continue;
    }

    const role = asset.role as MentorDemoUserApprovedThemeAssetRole;
    const renderKind = asset.renderKind as MentorDemoUserApprovedThemeRenderKind;
    const logicalId = asset.logicalId;
    const validBinding =
      (role === "surface-background" && renderKind === "background-pattern") ||
      (role === "water-area" && renderKind === "fill-pattern") ||
      ((role === "road-walkway" || role === "road-carriageway") &&
        renderKind === "line-pattern") ||
      (role === "subway-track" && renderKind === "line-pattern") ||
      ((role === "subway-station" || role === "favorite-marker") &&
        renderKind === "symbol-icon");

    if (
      typeof logicalId !== "string" ||
      !RESERVED_IMAGE_PREFIXES.some((prefix) =>
        logicalId.startsWith(prefix),
      ) ||
      !IDENTIFIER_PATTERN.test(logicalId) ||
      typeof asset.repositoryPath !== "string" ||
      !REPOSITORY_ASSET_PATH_PATTERN.test(asset.repositoryPath) ||
      !validBinding ||
      asset.active !== true ||
      !isPositiveInteger(asset.width) ||
      asset.width !== asset.height ||
      !isPowerOfTwo(asset.width) ||
      asset.width > 512 ||
      !isPositiveInteger(asset.encodedBytes) ||
      typeof asset.sha256 !== "string" ||
      !SHA256_PATTERN.test(asset.sha256)
    ) {
      appendIssue(issues, "INVALID_ASSET");
      continue;
    }

    if (assetIds.has(logicalId)) {
      appendIssue(issues, "DUPLICATE_ASSET_ID");
    }

    if (assetPaths.has(asset.repositoryPath)) {
      appendIssue(issues, "DUPLICATE_ASSET_PATH");
    }

    assetIds.add(logicalId);
    assetPaths.add(asset.repositoryPath);
    roleCounts.set(role, (roleCounts.get(role) ?? 0) + 1);
    encodedBytes += asset.encodedBytes;
    decodedPixels += asset.width * asset.height;

    if (CARTOGRAPHY_ROLES.has(role)) {
      activeCartographyAssetCount += 1;
    } else {
      activeOverlayAssetCount += 1;
      overlayEncodedBytes += asset.encodedBytes;
      overlayDecodedPixels += asset.width * asset.height;

      if (asset.encodedBytes > MAX_OVERLAY_ASSET_ENCODED_BYTES) {
        appendIssue(issues, "ASSET_BUDGET_EXCEEDED");
      }
    }
  }

  if (
    assets.length !== 7 ||
    roleCounts.get("surface-background") !== 1 ||
    roleCounts.get("water-area") !== 1 ||
    roleCounts.get("road-walkway") !== 1 ||
    roleCounts.get("road-carriageway") !== 1 ||
    roleCounts.get("subway-track") !== 1 ||
    roleCounts.get("subway-station") !== 1 ||
    roleCounts.get("favorite-marker") !== 1
  ) {
    appendIssue(issues, "INVALID_ACTIVE_ROLE_COUNT");
  }

  if (
    activeCartographyAssetCount > 16 ||
    activeOverlayAssetCount > 2 ||
    encodedBytes > 8_388_608 ||
    decodedPixels > 4_194_304 ||
    overlayEncodedBytes > 2_097_152 ||
    overlayDecodedPixels > 524_288
  ) {
    appendIssue(issues, "ASSET_BUDGET_EXCEEDED");
  }

  const rules = Array.isArray(candidate.rules) ? candidate.rules : [];
  const ruleRoles = rules.flatMap((rule) =>
    isRecord(rule) && typeof rule.semanticRole === "string"
      ? [rule.semanticRole]
      : [],
  );
  const expectedRuleRoles = [
    "land-convergence",
    "water-area",
    "waterway-line",
    "road-network",
    "building-area",
    "subway-route",
    "subway-station",
  ];
  const expectedRequiredRoles = [
    "water-area",
    "road-network",
    "building-area",
    "subway-route",
    "subway-station",
  ];
  const expectedRenderOrder = [
    "background",
    "land-convergence",
    "water-area",
    "waterway-line",
    "road-network:tunnel",
    "building-area:shadow",
    "building-area:roof",
    "building-area:outline",
    "road-network:ground",
    "road-network:bridge",
    "subway-route",
    "subway-station",
    "favorite-marker",
  ];
  const sameStrings = (value: unknown, expected: readonly string[]) =>
    Array.isArray(value) &&
    value.length === expected.length &&
    value.every((entry, index) => entry === expected[index]);
  const background = candidate.background;
  const roadRule = rules.find(
    (rule) => isRecord(rule) && rule.semanticRole === "road-network",
  );
  const roadStyle =
    isRecord(roadRule) && isRecord(roadRule.style) ? roadRule.style : null;
  const subwayRouteRule = rules.find(
    (rule) => isRecord(rule) && rule.semanticRole === "subway-route",
  );
  const subwayRouteStyle =
    isRecord(subwayRouteRule) && isRecord(subwayRouteRule.style)
      ? subwayRouteRule.style
      : null;
  const subwayStationRule = rules.find(
    (rule) => isRecord(rule) && rule.semanticRole === "subway-station",
  );
  const subwayStationStyle =
    isRecord(subwayStationRule) && isRecord(subwayStationRule.style)
      ? subwayStationRule.style
      : null;
  const assetRoleForId = (logicalId: unknown) =>
    assets.find(
      (asset) =>
        isRecord(asset) &&
        typeof logicalId === "string" &&
        asset.logicalId === logicalId,
    )?.role;
  const roadPatterns = candidate.roadPatterns;
  const roadPatternRegistrations =
    isRecord(roadPatterns) && Array.isArray(roadPatterns.registrations)
      ? roadPatterns.registrations
      : [];
  const walkwayRegistration = roadPatternRegistrations[0];
  const carriagewayRegistration = roadPatternRegistrations[1];
  const roadPatternContractValid =
    isRecord(roadPatterns) &&
    roadPatterns.pixelRatio === 1 &&
    roadPatterns.atomic === true &&
    roadPatterns.fallback === "solid" &&
    roadPatternRegistrations.length === 2 &&
    isRecord(walkwayRegistration) &&
    walkwayRegistration.group === "walkway" &&
    typeof walkwayRegistration.assetId === "string" &&
    assetRoleForId(walkwayRegistration.assetId) === "road-walkway" &&
    isRecord(carriagewayRegistration) &&
    carriagewayRegistration.group === "carriageway" &&
    typeof carriagewayRegistration.assetId === "string" &&
    assetRoleForId(carriagewayRegistration.assetId) === "road-carriageway" &&
    walkwayRegistration.assetId !== carriagewayRegistration.assetId &&
    isRecord(roadPatterns.diagnostics) &&
    roadPatterns.diagnostics.readyText === "도로 재질 2/2 ON" &&
    roadPatterns.diagnostics.fallbackText === "도로 단색 fallback";
  const roadPatternStyleValid =
    roadStyle !== null &&
    roadStyle.kind === "road-network" &&
    isRecord(walkwayRegistration) &&
    isRecord(carriagewayRegistration) &&
    Array.isArray(roadStyle.tiers) &&
    roadStyle.tiers.every(
      (tier) =>
        isRecord(tier) &&
        ((tier.group === "walkway" &&
          tier.patternAssetId === walkwayRegistration.assetId) ||
          (tier.group === "carriageway" &&
            tier.patternAssetId === carriagewayRegistration.assetId)),
    ) &&
    isRecord(roadStyle.pathway) &&
    roadStyle.pathway.patternAssetId === walkwayRegistration.assetId;
  const subwayTrackPattern = candidate.subwayTrackPattern;
  const subwayTrackPatternContractValid =
    isRecord(subwayTrackPattern) &&
    subwayTrackPattern.pixelRatio === 8 &&
    subwayTrackPattern.fallback === "solid-route" &&
    isRecord(subwayTrackPattern.registration) &&
    typeof subwayTrackPattern.registration.assetId === "string" &&
    assetRoleForId(subwayTrackPattern.registration.assetId) ===
      "subway-track" &&
    isRecord(subwayTrackPattern.diagnostics) &&
    subwayTrackPattern.diagnostics.readyText ===
      "지하철 선로 재질 1/1 ON" &&
    subwayTrackPattern.diagnostics.fallbackText ===
      "지하철 선로 단색 fallback" &&
    subwayRouteStyle !== null &&
    subwayRouteStyle.kind === "subway-route-pattern" &&
    isRecord(subwayRouteStyle.track) &&
    subwayRouteStyle.track.assetId ===
      subwayTrackPattern.registration.assetId;

  if (
    rules.length !== expectedRuleRoles.length ||
    !rules.every((rule) => validateRule(rule, assetIds)) ||
    !sameStrings(ruleRoles, expectedRuleRoles) ||
    !sameStrings(candidate.requiredSemanticRoles, expectedRequiredRoles) ||
    !sameStrings(candidate.renderOrder, expectedRenderOrder) ||
    !isUniqueStringArray(candidate.suppressedSymbolSourceLayers) ||
    !(candidate.suppressedSymbolSourceLayers as string[]).includes(
      "poi_station",
    ) ||
    !isRecord(candidate.palette) ||
    Object.keys(candidate.palette).length !== 8 ||
    !Object.values(candidate.palette).every(isColor) ||
    !isRecord(background) ||
    !isColor(background.color) ||
    typeof background.patternAssetId !== "string" ||
    !assetIds.has(background.patternAssetId) ||
    assetRoleForId(background.patternAssetId) !== "surface-background" ||
    background.patternMinZoom !== 8 ||
    !isNumberStops(background.patternOpacityStops, isOpacity) ||
    !roadPatternContractValid ||
    !roadPatternStyleValid ||
    !subwayTrackPatternContractValid ||
    subwayStationStyle === null ||
    subwayStationStyle.kind !== "symbol-icon" ||
    assetRoleForId(subwayStationStyle.assetId) !== "subway-station"
  ) {
    appendIssue(issues, "INVALID_RECIPE");
  }

  const favorite = candidate.favorite;

  if (
    !isRecord(favorite) ||
    typeof favorite.assetId !== "string" ||
    !assetIds.has(favorite.assetId) ||
    favorite.primitiveFallback !==
      MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK ||
    assetRoleForId(favorite.assetId) !== "favorite-marker" ||
    favorite.pixelRatio !== 4 ||
    favorite.anchor !== "bottom" ||
    favorite.defaultScale !== 0.48 ||
    favorite.selectedScale !== 0.62 ||
    favorite.allowOverlap !== true ||
    favorite.ignorePlacement !== true
  ) {
    appendIssue(issues, "INVALID_FAVORITE_CONTRACT");
  }

  if (issues.length > 0) {
    return { kind: "rejected", issues };
  }

  return {
    kind: "valid",
    candidate: candidate as unknown as MentorDemoUserApprovedThemeCandidate,
    stats: {
      activeAssetCount: assets.length,
      activeCartographyAssetCount,
      activeOverlayAssetCount,
      encodedBytes,
      decodedPixels,
    },
  };
}

const CANDIDATE_VALIDATION =
  validateMentorDemoUserApprovedThemeCandidate(candidateDocument);

if (CANDIDATE_VALIDATION.kind !== "valid") {
  throw new Error("The repository-owned map theme candidate is invalid.");
}

const APPROVED_THEME_CANDIDATE_SNAPSHOT = frozenCandidateSnapshot(
  CANDIDATE_VALIDATION.candidate,
);

export const MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE =
  frozenCandidateSnapshot(APPROVED_THEME_CANDIDATE_SNAPSHOT);

function reject(
  reason: MentorDemoUserApprovedThemeRejectionReason,
): MentorDemoUserApprovedThemeResult {
  return {
    kind: "rejected",
    reason,
    fallback: "local",
    primitiveFavoriteFallback:
      MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK,
  };
}

function geometryForLayerType(
  type: string,
): MentorDemoUserApprovedThemeGeometry | null {
  return type === "fill"
    ? "polygon"
    : type === "line"
      ? "line"
      : type === "symbol"
        ? "point"
        : null;
}

function compatibleNonVectorProviderSourceType(
  sourceType: string,
  layerType: string,
): Exclude<
  MentorDemoUserApprovedThemeProviderSourceType,
  "vector"
> | null {
  if (
    sourceType === "raster" ||
    sourceType === "image" ||
    sourceType === "video" ||
    sourceType === "canvas"
  ) {
    return layerType === "raster" ? sourceType : null;
  }

  if (sourceType === "raster-dem") {
    return layerType === "hillshade" || layerType === "color-relief"
      ? sourceType
      : null;
  }

  if (sourceType === "geojson") {
    return ["circle", "fill", "fill-extrusion", "heatmap", "line", "symbol"].includes(
      layerType,
    )
      ? sourceType
      : null;
  }

  return null;
}

function isCompatibleVectorProviderLayer(layerType: string): boolean {
  return [
    "fill",
    "line",
    "symbol",
    "circle",
    "fill-extrusion",
    "heatmap",
  ].includes(layerType);
}

function parseProviderStyle(value: unknown): StyleParseResult {
  const snapshot = snapshotPlainData(value);

  if (snapshot.kind === "invalid" || !isRecord(snapshot.value)) {
    return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
  }

  const style = snapshot.value;

  if (
    style.version !== 8 ||
    !isRecord(style.sources) ||
    !Array.isArray(style.layers)
  ) {
    return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
  }

  const vectorSources = Object.entries(style.sources).filter(
    ([, source]) => isRecord(source) && source.type === "vector",
  );

  if (
    vectorSources.some(([, source]) =>
      !isUsableVectorSourceDefinition(source),
    )
  ) {
    return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
  }

  const vectorSourceIds = vectorSources.map(([sourceId]) => sourceId);

  if (vectorSourceIds.length === 0) {
    return { kind: "rejected", reason: "MISSING_VECTOR_SOURCE" };
  }

  if (vectorSourceIds.length !== 1) {
    return { kind: "rejected", reason: "AMBIGUOUS_VECTOR_SOURCE" };
  }

  const vectorSourceId = vectorSourceIds[0]!;
  const parsedLayers: ParsedProviderLayer[] = [];
  const providerLayerIds = new Set<string>();

  for (const layer of style.layers) {
    if (!isRecord(layer)) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const paint = layer.paint === undefined ? Object.create(null) : layer.paint;
    const layout =
      layer.layout === undefined ? Object.create(null) : layer.layout;

    if (!isRecord(paint) || !isRecord(layout)) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    if (
      !isNonEmptyString(layer.id) ||
      layer.id.startsWith(MAPPER_OWNED_LAYER_PREFIX) ||
      providerLayerIds.has(layer.id)
    ) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }
    providerLayerIds.add(layer.id);

    for (const property of PROVIDER_IMAGE_PROPERTIES) {
      const imageReference =
        property === "icon-image" ? layout[property] : paint[property];

      if (imageReference === undefined) {
        continue;
      }

      if (typeof imageReference !== "string" || imageReference.includes("{")) {
        return {
          kind: "rejected",
          reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
        };
      }

      if (
        RESERVED_IMAGE_PREFIXES.some((prefix) =>
          imageReference.startsWith(prefix),
        )
      ) {
        return {
          kind: "rejected",
          reason: "PROVIDER_IMAGE_NAMESPACE_COLLISION",
        };
      }
    }

    if (
      typeof layer.type !== "string" ||
      (layer.minzoom !== undefined && !isNonNegativeFinite(layer.minzoom)) ||
      (layer.maxzoom !== undefined && !isNonNegativeFinite(layer.maxzoom)) ||
      (layout.visibility !== undefined &&
        layout.visibility !== "visible" &&
        layout.visibility !== "none")
    ) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const minZoom = (layer.minzoom as number | undefined) ?? 0;
    const maxZoom = (layer.maxzoom as number | undefined) ?? 24;

    if (minZoom >= maxZoom) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    if (layer.type === "background") {
      if (layer.source !== undefined || layer["source-layer"] !== undefined) {
        return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
      }

      parsedLayers.push({
        id: layer.id,
        type: layer.type,
        sourceId: null,
        sourceLayer: null,
        sourceType: null,
        geometry: null,
        filter: layer.filter,
        minZoom,
        maxZoom,
        hidden: layout.visibility === "none",
        paint,
        layout,
      });
      continue;
    }

    if (typeof layer.source !== "string") {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    const source = style.sources[layer.source];

    if (!isRecord(source) || typeof source.type !== "string") {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    if (source.type !== "vector") {
      const sourceType = compatibleNonVectorProviderSourceType(
        source.type,
        layer.type,
      );

      if (
        layer["source-layer"] !== undefined ||
        sourceType === null
      ) {
        return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
      }

      parsedLayers.push({
        id: layer.id,
        type: layer.type,
        sourceId: layer.source,
        sourceLayer: null,
        sourceType,
        geometry: null,
        filter: layer.filter,
        minZoom,
        maxZoom,
        hidden: layout.visibility === "none",
        paint,
        layout,
      });
      continue;
    }

    if (
      !isCompatibleVectorProviderLayer(layer.type) ||
      typeof layer["source-layer"] !== "string" ||
      layer["source-layer"].length === 0
    ) {
      return { kind: "rejected", reason: "INVALID_STYLE_DOCUMENT" };
    }

    parsedLayers.push({
      id: layer.id,
      type: layer.type,
      sourceId: layer.source,
      sourceLayer: layer["source-layer"],
      sourceType: "vector",
      geometry: geometryForLayerType(layer.type),
      filter: layer.filter,
      minZoom,
      maxZoom,
      hidden: layout.visibility === "none",
      paint,
      layout,
    });
  }

  return {
    kind: "valid",
    style: { vectorSourceId, layers: parsedLayers },
  };
}

function sourceLayersMatchingRule(
  rule: MentorDemoUserApprovedThemeRule,
  layers: readonly ParsedProviderLayer[],
  vectorSourceId: string,
): string[] {
  const matched = new Set<string>();

  for (const layer of layers) {
    if (
      layer.sourceId === vectorSourceId &&
      layer.geometry === rule.geometry &&
      layer.sourceLayer !== null &&
      rule.sourceLayers.includes(layer.sourceLayer)
    ) {
      matched.add(layer.sourceLayer);
    }
  }

  return rule.sourceLayers.filter((sourceLayer) => matched.has(sourceLayer));
}

export function mapMentorDemoUserApprovedTheme(
  style: unknown,
  candidate: unknown = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
): MentorDemoUserApprovedThemeResult {
  const candidateValidation =
    validateMentorDemoUserApprovedThemeCandidate(candidate);

  if (candidateValidation.kind !== "valid") {
    return reject("INVALID_CANDIDATE");
  }

  if (
    !hasSamePlainData(
      candidateValidation.candidate,
      APPROVED_THEME_CANDIDATE_SNAPSHOT,
    )
  ) {
    return reject("INVALID_CANDIDATE");
  }

  const styleValidation = parseProviderStyle(style);

  if (styleValidation.kind !== "valid") {
    return reject(styleValidation.reason);
  }

  const { candidate: validCandidate } = candidateValidation;
  const { vectorSourceId, layers } = styleValidation.style;
  const operations: MentorDemoUserApprovedThemeOperation[] = [
    {
      kind: "road-pattern-registration",
      operationId: "__pinpop_road_patterns__",
      pixelRatio: validCandidate.roadPatterns.pixelRatio,
      atomic: validCandidate.roadPatterns.atomic,
      fallback: validCandidate.roadPatterns.fallback,
      registrations: validCandidate.roadPatterns.registrations,
      diagnostics: validCandidate.roadPatterns.diagnostics,
    },
    {
      kind: "subway-track-pattern-registration",
      operationId: "__pinpop_subway_track_pattern__",
      pixelRatio: validCandidate.subwayTrackPattern.pixelRatio,
      fallback: validCandidate.subwayTrackPattern.fallback,
      registration: validCandidate.subwayTrackPattern.registration,
      diagnostics: validCandidate.subwayTrackPattern.diagnostics,
    },
    {
      kind: "background",
      layerId: "__pinpop_background__",
      semanticRole: "surface-background",
      color: validCandidate.background.color,
      patternAssetId: validCandidate.background.patternAssetId,
      patternMinZoom: validCandidate.background.patternMinZoom,
      patternOpacityStops: validCandidate.background.patternOpacityStops,
    },
  ];
  const coverage = new Set<string>();

  for (const layer of layers) {
    operations.push({
      kind: "suppress-provider-layer",
      layerId: layer.id,
      sourceId: layer.sourceId,
      sourceLayer: layer.sourceLayer,
      sourceType: layer.sourceType,
      layerType: layer.type,
      visibility: "none",
      reason:
        layer.type === "symbol" &&
        layer.sourceLayer !== null &&
        validCandidate.suppressedSymbolSourceLayers.includes(layer.sourceLayer)
          ? "generic-provider-symbol"
          : "approved-theme-reset",
    });
  }

  for (const rule of validCandidate.rules) {
    const matchedSourceLayers = sourceLayersMatchingRule(
      rule,
      layers,
      vectorSourceId,
    );

    if (matchedSourceLayers.length === 0) {
      continue;
    }

    operations.push({
      kind: "theme-recipe",
      operationId: `__pinpop_${rule.semanticRole.replaceAll("-", "_")}__`,
      sourceId: vectorSourceId,
      sourceLayers: rule.sourceLayers,
      matchedSourceLayers,
      semanticRole: rule.semanticRole,
      geometry: rule.geometry,
      minZoom: rule.minZoom,
      style: rule.style,
    });
    const hasRequiredSourceLayer =
      rule.semanticRole !== "road-network" ||
      matchedSourceLayers.includes("road");

    if (hasRequiredSourceLayer) {
      coverage.add(rule.semanticRole);
    }
  }

  if (
    validCandidate.requiredSemanticRoles.some((role) => !coverage.has(role))
  ) {
    return reject("INSUFFICIENT_CORE_COVERAGE");
  }

  const favoriteAsset = validCandidate.assets.find(
    (asset) => asset.logicalId === validCandidate.favorite.assetId,
  );
  const subwayStationAsset = validCandidate.assets.find(
    (asset) => asset.role === "subway-station",
  );

  if (favoriteAsset === undefined || subwayStationAsset === undefined) {
    return reject("INVALID_CANDIDATE");
  }

  return {
    kind: "mapped",
    candidateIdentity: {
      candidateId: validCandidate.candidateId,
      revision: validCandidate.revision,
      manifestRevision: validCandidate.manifestRevision,
      manifestDigest: validCandidate.manifestDigest,
      previewHarnessRevision: validCandidate.previewHarnessRevision,
      previewFixture: validCandidate.previewFixture,
      approvedSelection: validCandidate.approvedSelection,
    },
    operations,
    coreCoverage: [...coverage],
    renderOrder: validCandidate.renderOrder,
    activeCartographyAssets: validCandidate.assets.filter((asset) =>
      CARTOGRAPHY_ROLES.has(asset.role),
    ),
    subwayStationAsset,
    favoriteAsset,
    favorite: validCandidate.favorite,
    roadPatterns: validCandidate.roadPatterns,
    subwayTrackPattern: validCandidate.subwayTrackPattern,
    primitiveFallback: validCandidate.favorite.primitiveFallback,
  };
}
