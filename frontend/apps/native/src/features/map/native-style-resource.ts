import { rememberRegionalBinding } from './regional-vector/binding';
import { createProviderPlaceLabelLayers } from './provider-place-labels';
import {
  MAPTILER_BASEMAP_DEFINITION,
  buildMapTilerStyleUrl,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
  type MapThemeCompatibilityReason,
  type MapVisualStyleDocument,
} from '@pinpop/shared';
import { fetch as expoFetch } from 'expo/fetch';

import {
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
  selectNativeUserApprovedThemeAssets,
  type NativeUserApprovedThemeAssetRegistryEntry,
} from './native-user-approved-theme-assets';
import { createNativeMapTilerRuntimeStyleInput } from './native-maptiler-runtime-style-capabilities';
import { hasAvailableNativeV3ProbeNamespace } from './native-v3-cartography-style';
import { applyNativeUserApprovedTheme } from './native-user-approved-theme-style';

export const NATIVE_STYLE_MAX_UTF8_BYTES = 5_242_880;
export const NATIVE_STYLE_ACCEPT_HEADER = 'application/json';
export const NATIVE_STYLE_USER_AGENT = 'PinPopNativeMap/1';

type NativeStyleRequestInit = {
  readonly method: 'GET';
  readonly headers: Readonly<{
    readonly Accept: typeof NATIVE_STYLE_ACCEPT_HEADER;
    readonly 'User-Agent': typeof NATIVE_STYLE_USER_AGENT;
  }>;
  readonly credentials: 'omit';
  readonly redirect: 'error';
  readonly signal: AbortSignal;
};

export interface NativeStyleFetchResponse {
  readonly status: number;
  readonly url: string;
  readonly headers: {
    readonly get: (name: string) => string | null;
  };
  readonly text: () => Promise<string>;
}

export type NativeStyleFetch = (
  url: string,
  init: NativeStyleRequestInit,
) => Promise<NativeStyleFetchResponse>;

export type NativeStyleLoadResult =
  | {
      readonly kind: 'loaded';
      readonly style: MapVisualStyleDocument;
      readonly activeAssets: readonly NativeUserApprovedThemeAssetRegistryEntry[];
    }
  | {
      readonly kind: 'failed';
      readonly compatibilityReason?: MapThemeCompatibilityReason;
    };

type OwnData =
  | { readonly kind: 'absent' }
  | { readonly kind: 'data'; readonly value: unknown }
  | { readonly kind: 'invalid' };

const CONTENT_TYPE_PATTERN =
  /^[\t ]*application\/json(?:[\t ]*;[\t ]*charset[\t ]*=[\t ]*(?:utf-8|"utf-8"))?[\t ]*$/i;

const RESOURCE_HOSTS: ReadonlySet<string> = new Set(
  MAPTILER_BASEMAP_DEFINITION.resourceHosts.map((host) => host.toLowerCase()),
);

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

function isRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function containsForbiddenRawUrlCharacter(value: string): boolean {
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);

    if (code <= 0x20 || code === 0x7f) {
      return true;
    }
  }

  return value.includes('\\') || value.includes('#');
}

function decodeQueryComponent(value: string): string | null {
  try {
    return decodeURIComponent(value.replace(/\+/g, ' '));
  } catch {
    return null;
  }
}

/**
 * R14 raw-string policy. This deliberately does not use URL/URLSearchParams,
 * trim, rebase, canonicalize or reserialize the provider value.
 */
export function isAllowedNativeStyleResourceUrl(value: string, normalizedApiKey: string): boolean {
  if (
    normalizedApiKey.length === 0 ||
    containsForbiddenRawUrlCharacter(value) ||
    !value.startsWith('https://')
  ) {
    return false;
  }

  const afterScheme = value.slice('https://'.length);
  const pathStart = afterScheme.indexOf('/');

  if (pathStart <= 0) {
    return false;
  }

  const authority = afterScheme.slice(0, pathStart);

  if (
    authority.includes('@') ||
    authority.includes('%') ||
    authority.includes('[') ||
    authority.includes(']')
  ) {
    return false;
  }

  const colon = authority.lastIndexOf(':');
  let rawHostname = authority;

  if (colon >= 0) {
    if (authority.indexOf(':') !== colon || authority.slice(colon + 1) !== '443') {
      return false;
    }

    rawHostname = authority.slice(0, colon);
  }

  if (
    rawHostname.length === 0 ||
    rawHostname.endsWith('.') ||
    !RESOURCE_HOSTS.has(rawHostname.toLowerCase())
  ) {
    return false;
  }

  const pathAndQuery = afterScheme.slice(pathStart);
  const queryStart = pathAndQuery.indexOf('?');

  if (queryStart < 0) {
    return true;
  }

  const rawQuery = pathAndQuery.slice(queryStart + 1);
  const pairs = rawQuery.split('&');
  let keyCount = 0;

  for (const pair of pairs) {
    if (pair.length === 0) {
      return false;
    }

    const equals = pair.indexOf('=');
    const rawName = equals < 0 ? pair : pair.slice(0, equals);
    const rawValue = equals < 0 ? '' : pair.slice(equals + 1);
    const name = decodeQueryComponent(rawName);
    const queryValue = decodeQueryComponent(rawValue);

    if (name === null || queryValue === null) {
      return false;
    }

    if (name === 'key') {
      keyCount += 1;

      if (keyCount > 1 || queryValue !== normalizedApiKey) {
        return false;
      }
    }
  }

  return true;
}

function isAllowedOptionalResource(record: object, key: string, normalizedApiKey: string): boolean {
  const property = readOwnEnumerableData(record, key);

  return (
    property.kind === 'absent' ||
    (property.kind === 'data' &&
      typeof property.value === 'string' &&
      isAllowedNativeStyleResourceUrl(property.value, normalizedApiKey))
  );
}

function areAllowedSourceResources(source: unknown, normalizedApiKey: string): boolean {
  if (!isRecord(source)) {
    return false;
  }

  const type = readOwnEnumerableData(source, 'type');

  if (
    type.kind === 'invalid' ||
    (type.kind === 'data' && typeof type.value !== 'string') ||
    (type.kind === 'data' && type.value === 'video')
  ) {
    return false;
  }

  if (!isAllowedOptionalResource(source, 'url', normalizedApiKey)) {
    return false;
  }

  const tiles = readOwnEnumerableData(source, 'tiles');

  if (tiles.kind === 'invalid') {
    return false;
  }

  if (
    tiles.kind === 'data' &&
    (!Array.isArray(tiles.value) ||
      tiles.value.some(
        (tile) =>
          typeof tile !== 'string' || !isAllowedNativeStyleResourceUrl(tile, normalizedApiKey),
      ))
  ) {
    return false;
  }

  const data = readOwnEnumerableData(source, 'data');

  if (data.kind === 'invalid') {
    return false;
  }

  if (data.kind === 'data' && typeof data.value !== 'string' && !isRecord(data.value)) {
    return false;
  }

  return (
    data.kind !== 'data' ||
    typeof data.value !== 'string' ||
    isAllowedNativeStyleResourceUrl(data.value, normalizedApiKey)
  );
}

/**
 * Checks every direct Style JSON resource field in R14 without cloning or
 * mutating the patched object. A Pass therefore returns the exact input
 * reference for the renderer mount.
 */
export function guardNativeStyleResources(
  style: MapVisualStyleDocument,
  normalizedApiKey: string,
): MapVisualStyleDocument | null {
  const fontFaces = readOwnEnumerableData(style, 'font-faces');

  if (fontFaces.kind !== 'absent') {
    return null;
  }

  const sprite = readOwnEnumerableData(style, 'sprite');

  if (sprite.kind === 'invalid') {
    return null;
  }

  if (sprite.kind === 'data') {
    if (typeof sprite.value === 'string') {
      if (!isAllowedNativeStyleResourceUrl(sprite.value, normalizedApiKey)) {
        return null;
      }
    } else if (Array.isArray(sprite.value)) {
      for (const entry of sprite.value) {
        if (!isRecord(entry)) {
          return null;
        }

        const url = readOwnEnumerableData(entry, 'url');

        if (
          url.kind !== 'data' ||
          typeof url.value !== 'string' ||
          !isAllowedNativeStyleResourceUrl(url.value, normalizedApiKey)
        ) {
          return null;
        }
      }
    } else {
      return null;
    }
  }

  if (!isAllowedOptionalResource(style, 'glyphs', normalizedApiKey)) {
    return null;
  }

  const sources = readOwnEnumerableData(style, 'sources');

  if (sources.kind !== 'data' || !isRecord(sources.value)) {
    return null;
  }

  for (const sourceId of Object.keys(sources.value)) {
    const source = readOwnEnumerableData(sources.value, sourceId);

    if (source.kind !== 'data' || !areAllowedSourceResources(source.value, normalizedApiKey)) {
      return null;
    }
  }

  return style;
}

export function isAllowedNativeStyleContentType(value: string | null): boolean {
  if (value == null || /^[\t ]*$/.test(value)) {
    return false;
  }

  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);

    if ((code < 0x20 && code !== 0x09) || code === 0x7f || code === 0x2c) {
      return false;
    }
  }

  return CONTENT_TYPE_PATTERN.test(value);
}

export function utf8ByteLength(value: string): number {
  let bytes = 0;

  for (const character of value) {
    const codePoint = character.codePointAt(0);

    if (codePoint === undefined) {
      continue;
    }

    bytes += codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
  }

  return bytes;
}

/**
 * Performs the one app-owned Style JSON request for an exact provider attempt.
 * The result deliberately carries no URL, key, provider layer identifiers or
 * raw cause beyond this request-local stack. Only repository-owned active asset
 * bindings leave the loader with the guarded object style.
 */
export async function loadNativeMapVisualStyle(
  rawApiKey: string,
  signal: AbortSignal,
  transport: NativeStyleFetch = expoFetch as NativeStyleFetch,
): Promise<NativeStyleLoadResult> {
  const normalizedApiKey = rawApiKey.trim();
  const requestedUrl = buildMapTilerStyleUrl(normalizedApiKey);

  if (requestedUrl == null) {
    return { kind: 'failed' };
  }

  try {
    const response = await transport(requestedUrl, {
      method: 'GET',
      headers: {
        Accept: NATIVE_STYLE_ACCEPT_HEADER,
        'User-Agent': NATIVE_STYLE_USER_AGENT,
      },
      credentials: 'omit',
      redirect: 'error',
      signal,
    });

    if (
      response.status !== 200 ||
      response.url !== requestedUrl ||
      !isAllowedNativeStyleContentType(response.headers.get('content-type'))
    ) {
      return { kind: 'failed' };
    }

    const text = await response.text();

    if (utf8ByteLength(text) > NATIVE_STYLE_MAX_UTF8_BYTES) {
      return { kind: 'failed' };
    }

    let parsed: unknown;

    try {
      parsed = JSON.parse(text);
    } catch {
      return { kind: 'failed' };
    }

    // The direct-resource policy runs before any compatibility interpretation.
    const guardedProviderStyle = guardNativeStyleResources(
      parsed as MapVisualStyleDocument,
      normalizedApiKey,
    );

    if (guardedProviderStyle == null) {
      return { kind: 'failed' };
    }

    const projection = projectMapThemeRuntimeStyle(guardedProviderStyle);

    if (projection.kind === 'rejected') {
      return { kind: 'failed', compatibilityReason: projection.reason };
    }

    const runtimeInput = createNativeMapTilerRuntimeStyleInput(
      guardedProviderStyle,
      projection.styleProjection,
      normalizedApiKey,
    );

    if (runtimeInput.kind === 'rejected') {
      return { kind: 'failed', compatibilityReason: runtimeInput.reason };
    }

    const themeResult = mapMentorDemoUrbanRailwayRuntimeStyleTheme(runtimeInput.input);

    if (themeResult.kind !== 'mapped') {
      return { kind: 'failed', compatibilityReason: themeResult.reason };
    }

    const activeAssets = selectNativeUserApprovedThemeAssets(themeResult.activeCartographyAssets);

    if (
      activeAssets.kind !== 'resolved' ||
      activeAssets.entries.length !== NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.length ||
      activeAssets.entries.some(
        (entry, index) => entry.logicalId !== NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS[index],
      )
    ) {
      return { kind: 'failed', compatibilityReason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE' };
    }

    if (!hasAvailableNativeV3ProbeNamespace(guardedProviderStyle, activeAssets.entries.length)) {
      return { kind: 'failed', compatibilityReason: 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE' };
    }

    const themed = applyNativeUserApprovedTheme(guardedProviderStyle, themeResult);

    if (themed.kind !== 'applied') {
      return { kind: 'failed', compatibilityReason: themed.reason };
    }

    const labels = runtimeInput.input.vectorSourceCapabilities.flatMap((capability) =>
      capability.status === 'COMPLETE'
        ? createProviderPlaceLabelLayers(capability.sourceId, capability.sourceLayers)
        : [],
    );
    // Retain the approved provider station above contextual labels and all railway ordering.
    const layers = [...themed.style.layers];
    layers.splice(layers.length - 1, 0, ...labels.map((layer) => ({ ...layer })));
    const guardedTheme = guardNativeStyleResources({ ...themed.style, layers }, normalizedApiKey);

    if (guardedTheme !== null) {
      const capability = runtimeInput.input.vectorSourceCapabilities.find(
        (entry) => entry.status === 'COMPLETE',
      );
      if (capability?.status === 'COMPLETE') rememberRegionalBinding(guardedTheme, capability);
    }

    return guardedTheme == null
      ? { kind: 'failed', compatibilityReason: 'THEME_APPLICATION_FAILED' }
      : { kind: 'loaded', style: guardedTheme, activeAssets: activeAssets.entries };
  } catch {
    return { kind: 'failed' };
  }
}
