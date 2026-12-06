import type { MapVisualStyleDocument, PinpopV3CartographyThemeOperation } from '@pinpop/shared';

export const NATIVE_V3_COLLISION_PROBE_SOURCE_ID = 'pinpop-native-v3-image-probe';
export const NATIVE_V3_COLLISION_PROBE_LAYER_PREFIX = 'pinpop-native-v3-image-probe-';
export const NATIVE_V3_SYMBOL_SCALE = 0.18;

type JsonRecord = Record<string, unknown>;

export type NativeV3CartographyLayerStyle = Readonly<{
  paint?: Readonly<Record<string, string | number>>;
  layout?: Readonly<Record<string, string | number>>;
}>;

export type NativeV3CartographyStyleApplication =
  | { readonly kind: 'applied'; readonly style: MapVisualStyleDocument }
  | { readonly kind: 'rejected' };

function isJsonRecord(value: unknown): value is JsonRecord {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function cloneDataRecord(value: unknown): JsonRecord | null {
  if (!isJsonRecord(value)) {
    return null;
  }

  const clone: JsonRecord = {};

  for (const key of Object.keys(value)) {
    const descriptor = Object.getOwnPropertyDescriptor(value, key);

    if (descriptor === undefined || !descriptor.enumerable || !('value' in descriptor)) {
      return null;
    }

    Object.defineProperty(clone, key, {
      value: descriptor.value,
      enumerable: true,
      configurable: true,
      writable: true,
    });
  }

  return clone;
}

export function createNativeV3CartographyLayerStyle(
  operation: Pick<PinpopV3CartographyThemeOperation, 'property' | 'assetId'>,
): NativeV3CartographyLayerStyle {
  if (operation.property === 'icon-image') {
    return Object.freeze({
      layout: Object.freeze({
        [operation.property]: operation.assetId,
        'icon-size': NATIVE_V3_SYMBOL_SCALE,
      }),
    });
  }

  return Object.freeze({
    paint: Object.freeze({ [operation.property]: operation.assetId }),
  });
}

function operationMatchesLayerType(
  operation: PinpopV3CartographyThemeOperation,
  layerType: string,
): boolean {
  return (
    (operation.property === 'background-pattern' && layerType === 'background') ||
    (operation.property === 'fill-pattern' && layerType === 'fill') ||
    (operation.property === 'line-pattern' && layerType === 'line') ||
    (operation.property === 'icon-image' && layerType === 'symbol')
  );
}

/**
 * Interprets Shared semantic operations against a JSON-cloned provider style.
 * Only the selected image property changes; provider text, data, filters,
 * ordering and every unmatched layer retain their original references.
 */
export function applyNativeV3CartographyOperations(
  style: MapVisualStyleDocument,
  operations: readonly PinpopV3CartographyThemeOperation[],
): NativeV3CartographyStyleApplication {
  if (operations.length === 0) {
    return { kind: 'rejected' };
  }

  const operationsByLayer = new Map<string, PinpopV3CartographyThemeOperation[]>();

  for (const operation of operations) {
    const layerOperations = operationsByLayer.get(operation.layerId) ?? [];

    if (layerOperations.some((current) => current.property === operation.property)) {
      return { kind: 'rejected' };
    }

    layerOperations.push(operation);
    operationsByLayer.set(operation.layerId, layerOperations);
  }

  let appliedCount = 0;
  const patchedLayers = style.layers.map((layer) => {
    const layerOperations = operationsByLayer.get(layer.id);

    if (layerOperations === undefined) {
      return layer;
    }

    const patchedLayer = cloneDataRecord(layer);

    if (patchedLayer === null) {
      return null;
    }

    const paint = patchedLayer.paint === undefined ? {} : cloneDataRecord(patchedLayer.paint);
    const layout = patchedLayer.layout === undefined ? {} : cloneDataRecord(patchedLayer.layout);

    if (paint === null || layout === null) {
      return null;
    }

    for (const operation of layerOperations) {
      if (!operationMatchesLayerType(operation, layer.type)) {
        return null;
      }

      if (operation.property === 'icon-image') {
        layout[operation.property] = operation.assetId;
        layout['icon-size'] = NATIVE_V3_SYMBOL_SCALE;
      } else {
        paint[operation.property] = operation.assetId;
      }

      appliedCount += 1;
    }

    if (layerOperations.some((operation) => operation.property === 'icon-image')) {
      patchedLayer.layout = layout;
    }

    if (layerOperations.some((operation) => operation.property !== 'icon-image')) {
      patchedLayer.paint = paint;
    }

    return patchedLayer;
  });

  if (patchedLayers.some((layer) => layer === null) || appliedCount !== operations.length) {
    return { kind: 'rejected' };
  }

  const patchedStyle = cloneDataRecord(style);

  if (patchedStyle === null) {
    return { kind: 'rejected' };
  }

  patchedStyle.layers = patchedLayers;

  return {
    kind: 'applied',
    style: patchedStyle as MapVisualStyleDocument,
  };
}

export function nativeV3ProbeLayerId(index: number): string {
  return `${NATIVE_V3_COLLISION_PROBE_LAYER_PREFIX}${index}`;
}

/** Rejects provider source/layer IDs that would shadow the local probe. */
export function hasAvailableNativeV3ProbeNamespace(
  style: MapVisualStyleDocument,
  activeAssetCount: number,
): boolean {
  const sources = style.sources;

  if (
    !isJsonRecord(sources) ||
    Object.prototype.hasOwnProperty.call(sources, NATIVE_V3_COLLISION_PROBE_SOURCE_ID)
  ) {
    return false;
  }

  const providerLayerIds = new Set(style.layers.map((layer) => layer.id));

  for (let index = 0; index < activeAssetCount; index += 1) {
    if (providerLayerIds.has(nativeV3ProbeLayerId(index))) {
      return false;
    }
  }

  return true;
}
