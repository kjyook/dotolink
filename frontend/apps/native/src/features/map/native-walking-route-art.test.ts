import { describe, expect, it, vi } from 'vitest';
import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';

import {
  createNativeWalkingRoutePatternImages,
  NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT,
  NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT,
  NATIVE_WALKING_ROUTE_GROUND_PAINT,
  NATIVE_WALKING_ROUTE_PATTERN_ID,
  NativeWalkingRouteSprite,
} from './native-walking-route-art';

describe('Native walking route footprint sprite', () => {
  it('narrows the zoom-scaled soil path without changing footprint size or spacing', () => {
    expect(NATIVE_WALKING_ROUTE_GROUND_PAINT?.['line-width']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      8,
      16,
      14,
    ]);
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-size']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      0.5,
      16,
      1,
    ]);
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT?.['symbol-spacing']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      16,
      16,
      32,
    ]);
  });

  it('resolves a bundled transparent sprite with explicit 2x dimensions', () => {
    expect(createNativeWalkingRoutePatternImages(() => ({ uri: 'bundle://footprints' }))).toEqual({
      [NATIVE_WALKING_ROUTE_PATTERN_ID]: {
        source: { uri: 'bundle://footprints', width: 32, height: 32, scale: 2 },
        sdf: false,
      },
    });
    expect(NATIVE_WALKING_ROUTE_GROUND_PAINT?.['line-color']).toBe('#CFB897');
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-image']).toBe(
      NATIVE_WALKING_ROUTE_PATTERN_ID,
    );
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT?.['symbol-placement']).toBe('line');
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT?.['icon-ignore-placement']).toBe(true);
    expect(NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT?.['icon-opacity']).toBe(1);
  });

  it('does not register unresolved artwork', () => {
    expect(createNativeWalkingRoutePatternImages(() => ({ uri: '' }))).toEqual({});
    expect(
      createNativeWalkingRoutePatternImages(() => {
        throw new Error('missing');
      }),
    ).toEqual({});
  });

  it('re-resolves missing bundle artwork once for each later explicit route', () => {
    const resolve = vi.fn(() => ({ uri: '' }));
    const sprite = new NativeWalkingRouteSprite(resolve, 1);
    expect(sprite.snapshot().phase).toBe('failed');
    sprite.prepare(1);
    const failed = sprite.snapshot();
    sprite.prepare(1);
    expect(sprite.snapshot()).toBe(failed);
    expect(resolve).toHaveBeenCalledTimes(2);

    resolve.mockReturnValueOnce({ uri: 'bundle://recovered' });
    sprite.prepare(2);
    const recovered = sprite.snapshot();
    expect(recovered.phase).toBe('preparing');
    expect(recovered.imageId).not.toBe(failed.imageId);
    recovered.gate.onNativeRegistration({
      registrationId: recovered.registrationId,
      requestedImageCount: 1,
      status: 'ready',
    });
    expect(sprite.snapshot().phase).toBe('ready');
    sprite.prepare(3);
    expect(sprite.snapshot().images).toBe(recovered.images);
    expect(resolve).toHaveBeenCalledTimes(3);
    sprite.dispose();
  });

  it('does not automatically re-arm a failed attempt reused by a newer generation', () => {
    vi.useFakeTimers();
    const sprite = new NativeWalkingRouteSprite(() => ({ uri: 'bundle://footprints' }), 1);
    try {
      sprite.prepare(1);
      const pending = sprite.snapshot();
      sprite.prepare(2);
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      expect(sprite.snapshot().phase).toBe('failed');
      sprite.prepare(2);
      expect(sprite.snapshot().registrationId).toBe(pending.registrationId);
      sprite.prepare(3);
      const retry = sprite.snapshot();
      expect(retry.registrationId).not.toBe(pending.registrationId);
      expect(retry.phase).toBe('preparing');
      pending.gate.onNativeRegistration({
        registrationId: pending.registrationId,
        requestedImageCount: 1,
        status: 'ready',
      });
      expect(sprite.snapshot()).toBe(retry);
    } finally {
      sprite.dispose();
      vi.useRealTimers();
    }
  });

  it('cancels the deadline on route clear and rejects completions after disposal', () => {
    vi.useFakeTimers();
    const sprite = new NativeWalkingRouteSprite(() => ({ uri: 'bundle://footprints' }), 1);
    try {
      const listener = vi.fn();
      sprite.subscribe(listener);
      sprite.prepare(1);
      const pending = sprite.snapshot();
      sprite.pause();
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      expect(sprite.snapshot()).toBe(pending);
      sprite.prepare(2);
      expect(sprite.snapshot().registrationId).toBe(pending.registrationId);
      sprite.dispose();
      pending.gate.onNativeRegistration({
        registrationId: pending.registrationId,
        requestedImageCount: 1,
        status: 'ready',
      });
      vi.advanceTimersByTime(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS);
      expect(listener).not.toHaveBeenCalled();
      expect(sprite.snapshot()).toBe(pending);
    } finally {
      sprite.dispose();
      vi.useRealTimers();
    }
  });
});
