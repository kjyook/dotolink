import { createHash } from 'node:crypto';
import { readdirSync, readFileSync, statSync } from 'node:fs';

import {
  MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES,
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

import {
  NATIVE_USER_LOCATION_SQUIRREL_MANIFEST,
  NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT,
  createNativeUserLocationImageRegistrationGate,
  createNativeUserLocationRegistrationId,
  createNativeUserLocationSquirrelImages,
  hasNativeUserLocationSquirrelImage,
} from './native-user-location-asset';

const ASSET_DIRECTORY = new URL('../../../assets/map-location/', import.meta.url);

function pngChunks(bytes: Uint8Array): readonly string[] {
  const chunks: string[] = [];
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let offset = 8;

  while (offset + 12 <= bytes.byteLength) {
    const length = view.getUint32(offset);
    const type = String.fromCharCode(...bytes.subarray(offset + 4, offset + 8));
    chunks.push(type);
    offset += 12 + length;
    if (type === 'IEND') break;
  }

  expect(offset).toBe(bytes.byteLength);
  return chunks;
}

function manifestCore() {
  const { manifestDigest: _manifestDigest, ...core } = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST;
  return core;
}

describe('Native app-local current-location squirrel asset', () => {
  it('uses only a verified file URI for a custom avatar and keeps pending artwork generic', () => {
    const avatar = {
      id: 'verified-public-hash',
      source: { uri: 'file:///cache/avatar.webp' },
      width: 512,
      height: 512,
      pixelRatio: 8,
    };
    const resolver = vi.fn();
    expect(createNativeUserLocationSquirrelImages(resolver, avatar, 'custom')).toEqual({
      custom: { source: { uri: avatar.source.uri, width: 512, height: 512, scale: 8 }, sdf: false },
    });
    expect(resolver).not.toHaveBeenCalled();
    expect(createNativeUserLocationSquirrelImages(resolver, null)).toEqual({});
    for (const uri of [
      'https://cdn.invalid/avatar.webp',
      'http://127.0.0.1/avatar.webp',
      'file:///cache/avatar.webp?token=x',
      'file:///cache/avatar.webp#x',
    ])
      expect(
        createNativeUserLocationSquirrelImages(resolver, { ...avatar, source: { uri } }),
      ).toEqual({});
  });
  it('freezes one active generated RGBA PNG within every overlay ceiling', () => {
    const { asset } = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST;
    const bytes = readFileSync(new URL(asset.filename, ASSET_DIRECTORY));
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const chunks = pngChunks(bytes);

    expect(readdirSync(ASSET_DIRECTORY)).toEqual([asset.filename]);
    expect(statSync(new URL(asset.filename, ASSET_DIRECTORY)).size).toBe(asset.encodedBytes);
    expect(bytes.byteLength).toBe(asset.encodedBytes);
    expect(bytes.byteLength).toBeLessThanOrEqual(1_048_576);
    expect(createHash('sha256').update(bytes).digest('hex')).toBe(asset.sha256);
    expect(Array.from(bytes.subarray(0, 8))).toEqual([137, 80, 78, 71, 13, 10, 26, 10]);
    expect({ width: view.getUint32(16), height: view.getUint32(20) }).toEqual({
      width: asset.width,
      height: asset.height,
    });
    expect(asset.width).toBe(asset.height);
    expect((asset.width & (asset.width - 1)) === 0).toBe(true);
    expect(asset.width).toBeLessThanOrEqual(512);
    expect(asset.width * asset.height).toBeLessThanOrEqual(262_144);
    expect(view.getUint8(25)).toBe(6); // PNG RGBA colour type.
    expect(chunks.filter((chunk) => chunk === 'IHDR')).toHaveLength(1);
    expect(chunks.filter((chunk) => chunk === 'IEND')).toHaveLength(1);
    expect(chunks).not.toContain('acTL');
    const allowedChunks = new Set<string>(MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES);
    expect(new Set(chunks)).toEqual(new Set(chunks.filter((chunk) => allowedChunks.has(chunk))));
    for (const required of MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES) {
      expect(chunks).toContain(required);
    }
  });

  it('binds the exact manifest digest, bottom anchor and bounded zoom scale', () => {
    const digest = createHash('sha256')
      .update(new TextEncoder().encode(JSON.stringify(manifestCore())))
      .digest('hex');

    expect(digest).toBe(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.manifestDigest);
    expect(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset).toMatchObject({
      provenance: 'pinpop-generated',
      metadataProfile: 'png-safe-v1',
      pixelRatio: 4,
      anchor: 'bottom',
    });
    expect(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.zoomScale).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      12,
      0.68,
      14,
      0.74,
      16,
      0.82,
      18,
      0.9,
      20,
      0.96,
    ]);
    expect(Object.keys(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST)).not.toContain('hotspot');
    expect(Object.keys(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST)).not.toContain('offset');
    expect(Object.keys(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset)).not.toContain('hotspot');
    expect(Object.keys(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset)).not.toContain('offset');
    expect(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite).toEqual({
      assetHotspot: [128, 232],
      logicalHotspot: [32, 58],
      outerPosition: { left: -4, top: -2 },
      transformOrigin: [32, 58],
    });
    expect(MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel).toEqual({
      assetHotspot: [128, 232],
      logicalHotspot: [32, 58],
      iconOffset: [0, 6],
    });
    expect(NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT['icon-offset']).toEqual(
      MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.iconOffset,
    );

    const { assetHotspot, iconOffset } = MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel;
    for (const scale of [0.1, 0.68, 0.82, 0.96, 2.5]) {
      expect((-32 + iconOffset[0] + assetHotspot[0] / 4) * scale).toBe(0);
      expect((-64 + iconOffset[1] + assetHotspot[1] / 4) * scale).toBe(0);
    }
  });

  it('registers the single bitmap at the declared pixel ratio', () => {
    const { asset } = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST;
    const images = createNativeUserLocationSquirrelImages(() => ({
      uri: 'bundle://squirrel',
      width: 256,
      height: 256,
    }));

    expect(images[asset.logicalId]).toEqual({
      source: { uri: 'bundle://squirrel', width: 256, height: 256, scale: 4 },
      sdf: false,
    });
  });

  it('registers a committed outfit at the same logical map size as the default sprite', () => {
    const resolve = vi.fn(() => ({ uri: 'bundle://equipped@2x', scale: 2 }));
    const images = createNativeUserLocationSquirrelImages(resolve, {
      id: 'avatar.blueberry.cloud-bunny',
      source: 42,
      width: 512,
      height: 512,
      pixelRatio: 8,
    });
    expect(resolve).toHaveBeenCalledWith(42);
    expect(images[NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId]).toEqual({
      source: { uri: 'bundle://equipped@2x', width: 512, height: 512, scale: 16 },
      sdf: false,
    });
  });

  it('turns resolver throws and invalid module resolution into decoration-only absence', () => {
    const thrown = createNativeUserLocationSquirrelImages(() => {
      throw new Error('synthetic resolver failure');
    });
    const invalid = createNativeUserLocationSquirrelImages(() => ({
      uri: '',
      width: 256,
      height: 256,
    }));

    expect(thrown).toEqual({});
    expect(invalid).toEqual({});
    expect(hasNativeUserLocationSquirrelImage(thrown)).toBe(false);
    expect(hasNativeUserLocationSquirrelImage(invalid)).toBe(false);
  });

  it('isolates malformed, failed and stale registration from the map/theme lifecycle', () => {
    const ready = vi.fn();
    const failed = vi.fn();
    let current = true;
    const registrationId = createNativeUserLocationRegistrationId(3)!;
    const gate = createNativeUserLocationImageRegistrationGate({
      imageId: NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
      registrationId,
      isCurrent: () => current,
      onReady: ready,
      onFailure: failed,
    });

    gate.onNativeRegistration({ registrationId, status: 'failed', requestedImageCount: 1 });
    gate.onNativeRegistration({ registrationId, status: 'ready', requestedImageCount: 1 });
    gate.onNativeRegistration({ registrationId, status: 'failed', requestedImageCount: 1 });
    expect(failed).toHaveBeenCalledTimes(1);
    expect(ready).not.toHaveBeenCalled();

    const staleReady = vi.fn();
    const staleFailure = vi.fn();
    const staleGate = createNativeUserLocationImageRegistrationGate({
      imageId: NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
      registrationId,
      isCurrent: () => current,
      onReady: staleReady,
      onFailure: staleFailure,
    });
    current = false;
    staleGate.onNativeRegistration({ registrationId, status: 'ready', requestedImageCount: 1 });
    expect(staleReady).not.toHaveBeenCalled();
    expect(staleFailure).not.toHaveBeenCalled();
  });

  it('ignores unrelated missing images and makes the current registration terminal once', () => {
    const ready = vi.fn();
    const failed = vi.fn();
    const registrationId = createNativeUserLocationRegistrationId(8)!;
    const gate = createNativeUserLocationImageRegistrationGate({
      imageId: NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
      registrationId,
      isCurrent: () => true,
      onReady: ready,
      onFailure: failed,
    });

    gate.onImageMissing('provider-owned-unrelated-image');
    expect(ready).not.toHaveBeenCalled();
    expect(failed).not.toHaveBeenCalled();

    gate.onNativeRegistration({ registrationId, status: 'ready', requestedImageCount: 1 });
    gate.onImageMissing(NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId);
    gate.onNativeRegistration({ registrationId, status: 'failed', requestedImageCount: 1 });

    expect(ready).toHaveBeenCalledTimes(1);
    expect(failed).not.toHaveBeenCalled();
  });
});
