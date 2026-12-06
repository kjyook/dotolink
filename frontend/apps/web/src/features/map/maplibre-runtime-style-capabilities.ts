import {
  MAP_THEME_RUNTIME_STYLE_LIMITS,
  projectMapThemeRuntimeStyle,
  type MapThemeCompatibilityReason,
  type MapThemeRuntimeStyleInput,
  type MapThemeVectorSourceCapability,
} from '@pinpop/shared';

export const WEB_MAPLIBRE_DECLARED_SPECIFIER = '^5.24.0' as const;
export const WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION = '5.24.0' as const;

const WEB_RUNTIME_METADATA_PROVENANCE = Object.freeze({
  kind: 'RUNTIME_METADATA' as const,
  authority: 'maplibre-gl.Source.vectorLayerIds' as const,
  sdkName: 'maplibre-gl' as const,
  sdkVersion: WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION,
  adapterRevision: 'vector-layer-ids-v1' as const,
});

export interface WebMapLibreRuntimeStyleMap {
  getStyle(): unknown;
  isSourceLoaded(sourceId: string): boolean;
  getSource(sourceId: string): unknown;
}

export type WebMapLibreRuntimeStyleResult =
  | Readonly<{
      kind: 'ready';
      input: MapThemeRuntimeStyleInput;
    }>
  | Readonly<{
      kind: 'rejected';
      reason: MapThemeCompatibilityReason;
    }>;

function rejected(reason: MapThemeCompatibilityReason): WebMapLibreRuntimeStyleResult {
  return Object.freeze({ kind: 'rejected', reason });
}

function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).byteLength;
}

function readVectorLayerIds(source: unknown): readonly string[] | null {
  if (typeof source !== 'object' || source === null || Array.isArray(source)) {
    return null;
  }

  const typeDescriptor = Object.getOwnPropertyDescriptor(source, 'type');

  if (
    typeDescriptor === undefined ||
    !('value' in typeDescriptor) ||
    typeDescriptor.value !== 'vector'
  ) {
    return null;
  }

  const metadataDescriptor = Object.getOwnPropertyDescriptor(source, 'vectorLayerIds');

  if (metadataDescriptor === undefined) {
    return Object.freeze([]);
  }

  if (!('value' in metadataDescriptor) || !Array.isArray(metadataDescriptor.value)) {
    return null;
  }

  const metadata = metadataDescriptor.value;
  const keys = Reflect.ownKeys(metadata);
  const lengthDescriptor = Object.getOwnPropertyDescriptor(metadata, 'length');

  if (
    lengthDescriptor === undefined ||
    !('value' in lengthDescriptor) ||
    !Number.isSafeInteger(lengthDescriptor.value) ||
    lengthDescriptor.value < 0 ||
    lengthDescriptor.value > MAP_THEME_RUNTIME_STYLE_LIMITS.sourceLayersPerCapability
  ) {
    return null;
  }

  const length = lengthDescriptor.value as number;
  const expectedKeys = new Set<string>(['length']);

  for (let index = 0; index < length; index += 1) {
    expectedKeys.add(String(index));
  }

  if (
    keys.length !== expectedKeys.size ||
    keys.some((key) => typeof key !== 'string' || !expectedKeys.has(key))
  ) {
    return null;
  }

  const sourceLayers: string[] = [];

  for (let index = 0; index < length; index += 1) {
    const descriptor = Object.getOwnPropertyDescriptor(metadata, String(index));

    if (
      descriptor === undefined ||
      !descriptor.enumerable ||
      !('value' in descriptor) ||
      typeof descriptor.value !== 'string' ||
      descriptor.value.length === 0 ||
      utf8ByteLength(descriptor.value) > MAP_THEME_RUNTIME_STYLE_LIMITS.stringBytes
    ) {
      return null;
    }

    sourceLayers.push(descriptor.value);
  }

  if (new Set(sourceLayers).size !== sourceLayers.length) {
    return null;
  }

  return Object.freeze(sourceLayers);
}

function unavailableCapability(sourceId: string): MapThemeVectorSourceCapability {
  return Object.freeze({
    sourceId,
    sourceType: 'vector' as const,
    status: 'UNAVAILABLE' as const,
    sourceLayers: Object.freeze([]) as readonly [],
  });
}

function runtimeCapability(
  sourceId: string,
  sourceLayers: readonly string[],
): MapThemeVectorSourceCapability {
  return Object.freeze({
    sourceId,
    sourceType: 'vector' as const,
    status: 'COMPLETE' as const,
    sourceLayers: sourceLayers as readonly [string, ...string[]],
    provenance: WEB_RUNTIME_METADATA_PROVENANCE,
  });
}

/**
 * Projects one already-loaded MapLibre style into the provider-neutral Shared
 * envelope. The caller supplies `getVersion` from the same dynamically imported
 * MapLibre module that constructed the map.
 */
export function createWebMapLibreRuntimeStyleInput(
  map: WebMapLibreRuntimeStyleMap,
  getMapLibreVersion: unknown,
): WebMapLibreRuntimeStyleResult {
  try {
    if (
      typeof getMapLibreVersion !== 'function' ||
      Reflect.apply(getMapLibreVersion, undefined, []) !== WEB_MAPLIBRE_SUPPORTED_RUNTIME_VERSION
    ) {
      return rejected('RUNTIME_SOURCE_UNSUPPORTED');
    }

    const projection = projectMapThemeRuntimeStyle(map.getStyle());

    if (projection.kind === 'rejected') {
      return rejected(projection.reason);
    }

    const capabilities: MapThemeVectorSourceCapability[] = [];

    for (const source of projection.styleProjection.vectorSources) {
      const loaded = map.isSourceLoaded(source.sourceId);

      if (loaded === false) {
        capabilities.push(unavailableCapability(source.sourceId));
        continue;
      }

      if (loaded !== true) {
        return rejected('RUNTIME_SOURCE_UNSUPPORTED');
      }

      const sourceLayers = readVectorLayerIds(map.getSource(source.sourceId));

      if (sourceLayers === null) {
        return rejected('RUNTIME_SOURCE_UNSUPPORTED');
      }

      capabilities.push(
        sourceLayers.length === 0
          ? unavailableCapability(source.sourceId)
          : runtimeCapability(source.sourceId, sourceLayers),
      );
    }

    return Object.freeze({
      kind: 'ready' as const,
      input: Object.freeze({
        styleProjection: projection.styleProjection,
        vectorSourceCapabilities: Object.freeze(capabilities),
      }),
    });
  } catch {
    return rejected('RUNTIME_SOURCE_UNSUPPORTED');
  }
}
