import type {
  MapThemeCompatibilityReason,
  MapThemeRuntimeStyleInput,
  MapThemeStyleProjection,
  MapThemeVectorSourceCapability,
  MapVisualStyleDocument,
} from '@pinpop/shared';

export const NATIVE_MAPTILER_PLANET_V4_SCHEMA_PROFILE_REVISION =
  'maptiler-planet-v4-schema-v1' as const;

export const NATIVE_MAPTILER_PLANET_V4_SOURCE_TARGET =
  'https://api.maptiler.com/tiles/v4/tiles.json' as const;

export const NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS = Object.freeze([
  'building',
  'farmland',
  'forest',
  'grass',
  'landcover',
  'landuse',
  'pathway',
  'poi_station',
  'poi_food',
  'poi_shopping',
  'poi_public',
  'poi_healthcare',
  'poi_education',
  'state_label',
  'city_label',
  'town_label',
  'place_label',
  'water_centroid',
  'water_label',
  'road_label',
  'pathway_label',
  'pedestrian_label',
  'bridge_label',
  'railway',
  'road',
  'subway',
  'vegetation',
  'water',
  'waterway',
  'wetland',
  'wood',
] as const);

export const NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS = Object.freeze([
  'water',
  'waterway',
  'road',
  'building',
  'poi_station',
] as const);

export const NATIVE_MAPTILER_PLANET_V4_PROVENANCE = Object.freeze({
  kind: 'APPROVED_SCHEMA' as const,
  authority: 'maptiler-versioned-source-url' as const,
  provider: 'maptiler' as const,
  tileset: 'planet' as const,
  schemaMajor: 4 as const,
  profileRevision: NATIVE_MAPTILER_PLANET_V4_SCHEMA_PROFILE_REVISION,
});

type OwnData =
  | { readonly kind: 'absent' }
  | { readonly kind: 'data'; readonly value: unknown }
  | { readonly kind: 'invalid' };

export type NativeMapTilerRuntimeStyleResult =
  | Readonly<{
      kind: 'ready';
      input: MapThemeRuntimeStyleInput;
    }>
  | Readonly<{
      kind: 'rejected';
      reason: MapThemeCompatibilityReason;
    }>;

function rejected(reason: MapThemeCompatibilityReason): NativeMapTilerRuntimeStyleResult {
  return Object.freeze({ kind: 'rejected', reason });
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function readOwnEnumerableData(record: object, key: string): OwnData {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);

  if (descriptor === undefined || !descriptor.enumerable) {
    return { kind: 'absent' };
  }

  if (!('value' in descriptor)) {
    return { kind: 'invalid' };
  }

  return { kind: 'data', value: descriptor.value };
}

function hasForbiddenRawUrlCharacter(value: string): boolean {
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);

    if (code <= 0x20 || code === 0x7f) {
      return true;
    }
  }

  return value.includes('\\') || value.includes('#');
}

/**
 * Exact R15 identity check. The raw URL is inspected in place and is never
 * normalized, reserialized or returned from this module.
 */
export function isExactNativeMapTilerPlanetV4SourceUrl(
  value: string,
  normalizedApiKey: string,
): boolean {
  if (normalizedApiKey.length === 0 || hasForbiddenRawUrlCharacter(value)) {
    return false;
  }

  const queryPrefix = `${NATIVE_MAPTILER_PLANET_V4_SOURCE_TARGET}?key=`;

  if (!value.startsWith(queryPrefix)) {
    return false;
  }

  const rawValue = value.slice(queryPrefix.length);

  if (rawValue.length === 0 || rawValue.includes('&') || rawValue.includes('=')) {
    return false;
  }

  try {
    return decodeURIComponent(rawValue.replace(/\+/g, ' ')) === normalizedApiKey;
  } catch {
    return false;
  }
}

function unavailableCapability(sourceId: string): MapThemeVectorSourceCapability {
  return Object.freeze({
    sourceId,
    sourceType: 'vector' as const,
    status: 'UNAVAILABLE' as const,
    sourceLayers: Object.freeze([]) as readonly [],
  });
}

function approvedSchemaCapability(sourceId: string): MapThemeVectorSourceCapability {
  return Object.freeze({
    sourceId,
    sourceType: 'vector' as const,
    status: 'COMPLETE' as const,
    sourceLayers: NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
    provenance: NATIVE_MAPTILER_PLANET_V4_PROVENANCE,
  });
}

/**
 * Binds the immutable Planet v4 profile to exactly one request-local vector
 * source. Style anchors prove only that the verified source is the one used by
 * the current style; the capability itself comes from the versioned URL and
 * approved offline profile.
 */
export function createNativeMapTilerRuntimeStyleInput(
  style: MapVisualStyleDocument,
  styleProjection: MapThemeStyleProjection,
  normalizedApiKey: string,
): NativeMapTilerRuntimeStyleResult {
  try {
    const sources = readOwnEnumerableData(style, 'sources');

    if (sources.kind !== 'data' || !isPlainRecord(sources.value)) {
      return rejected('RUNTIME_SOURCE_UNSUPPORTED');
    }

    const identitySourceIds: string[] = [];

    for (const projectedSource of styleProjection.vectorSources) {
      const source = readOwnEnumerableData(sources.value, projectedSource.sourceId);

      if (source.kind !== 'data' || !isPlainRecord(source.value)) {
        return rejected('RUNTIME_SOURCE_UNSUPPORTED');
      }

      const sourceType = readOwnEnumerableData(source.value, 'type');

      if (sourceType.kind !== 'data' || sourceType.value !== 'vector') {
        return rejected('RUNTIME_SOURCE_UNSUPPORTED');
      }

      const url = readOwnEnumerableData(source.value, 'url');

      if (url.kind === 'invalid') {
        return rejected('RUNTIME_SOURCE_UNSUPPORTED');
      }

      if (url.kind === 'data') {
        if (typeof url.value !== 'string') {
          return rejected('RUNTIME_SOURCE_UNSUPPORTED');
        }

        if (isExactNativeMapTilerPlanetV4SourceUrl(url.value, normalizedApiKey)) {
          identitySourceIds.push(projectedSource.sourceId);
        }
      }
    }

    if (identitySourceIds.length === 0) {
      return rejected('SOURCE_CAPABILITY_MISSING');
    }

    if (identitySourceIds.length > 1) {
      return rejected('SOURCE_CAPABILITY_AMBIGUOUS');
    }

    const identitySourceId = identitySourceIds[0]!;

    for (const anchor of NATIVE_MAPTILER_PLANET_V4_BINDING_ANCHORS) {
      const references = styleProjection.providerLayers.filter(
        (layer) => layer.sourceLayer === anchor,
      );

      if (
        references.length === 0 ||
        references.some((layer) => layer.sourceId !== identitySourceId)
      ) {
        return rejected('REQUIRED_SOURCE_LAYER_MISSING');
      }
    }

    const vectorSourceCapabilities = Object.freeze(
      styleProjection.vectorSources.map((source) =>
        source.sourceId === identitySourceId
          ? approvedSchemaCapability(source.sourceId)
          : unavailableCapability(source.sourceId),
      ),
    );

    return Object.freeze({
      kind: 'ready' as const,
      input: Object.freeze({
        styleProjection,
        vectorSourceCapabilities,
      }),
    });
  } catch {
    return rejected('RUNTIME_SOURCE_UNSUPPORTED');
  }
}
