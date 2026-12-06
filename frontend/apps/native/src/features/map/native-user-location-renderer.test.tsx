import { createElement, Fragment, type ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

const renderer = vi.hoisted(() => ({
  layers: [] as Record<string, unknown>[],
  userLocations: [] as Record<string, unknown>[],
}));

vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    AccessibilityInfo: {
      setAccessibilityFocus: vi.fn(),
    },
    Image: {
      ...actual.Image,
      resolveAssetSource: () => ({ uri: 'bundle://asset', width: 256, height: 256 }),
    },
    InteractionManager: {
      runAfterInteractions: (callback: () => void) => {
        callback();
        return { cancel: vi.fn() };
      },
    },
    findNodeHandle: () => 1,
  };
});

vi.mock('@maplibre/maplibre-react-native', () => ({
  Camera: () => null,
  GeoJSONSource: ({ children }: { readonly children?: ReactNode }) =>
    createElement(Fragment, null, children),
  Images: () => null,
  Layer: (props: Record<string, unknown>) => {
    renderer.layers.push(props);
    return null;
  },
  Map: ({ children }: { readonly children?: ReactNode }) => createElement(Fragment, null, children),
  Marker: ({ children }: { readonly children?: ReactNode }) =>
    createElement(Fragment, null, children),
  UserLocation: (props: Record<string, unknown>) => {
    renderer.userLocations.push(props);
    return createElement(Fragment, null, props.children as ReactNode);
  },
}));

import { MENTOR_DEMO_MAP_OVERLAY_PLACEMENT } from '@pinpop/shared';
import { NativeUserLocationSquirrelLayer } from './local-map-canvas';
import { NATIVE_USER_LOCATION_SQUIRREL_MANIFEST } from './native-user-location-asset';
import source from './local-map-canvas.tsx?raw';

describe('Native MapLibre current-location squirrel renderer', () => {
  it('uses UserLocation with the exact app-local sprite contract and no camera follow', () => {
    renderer.layers.length = 0;
    renderer.userLocations.length = 0;

    renderToStaticMarkup(<NativeUserLocationSquirrelLayer mounted />);

    expect(renderer.userLocations).toHaveLength(1);
    expect(renderer.userLocations[0]).toMatchObject({
      animated: false,
      accuracy: false,
      heading: false,
      minDisplacement: 0,
    });
    expect(renderer.layers).toEqual([
      expect.objectContaining({
        id: 'pinpop-native-current-location-squirrel',
        type: 'symbol',
        layout: {
          'icon-image': NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
          'icon-size': NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.zoomScale,
          'icon-anchor': 'bottom',
          'icon-offset': [...MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.iconOffset],
          'icon-allow-overlap': true,
          'icon-ignore-placement': true,
        },
      }),
    ]);

    const locationLayerSource = source.slice(
      source.indexOf('export function NativeUserLocationSquirrelLayer'),
      source.indexOf('export function LocalMapCanvas'),
    );
    expect(locationLayerSource).not.toContain('<Camera');
    expect(locationLayerSource).not.toContain('followUserLocation');
  });

  it('keeps interactive favorites in the native annotation plane and renders no squirrel when gated', () => {
    renderer.layers.length = 0;
    renderer.userLocations.length = 0;

    renderToStaticMarkup(<NativeUserLocationSquirrelLayer mounted={false} />);

    expect(renderer.userLocations).toHaveLength(0);
    expect(renderer.layers).toHaveLength(0);
    const favoriteSource = source.slice(
      source.indexOf('{favoritePins.map'),
      source.indexOf('<NativeUserLocationSquirrelLayer'),
    );
    expect(favoriteSource).toContain('<Marker');
    expect(source).toContain('<UserLocation');
    expect(source).toContain('type="symbol"');
    expect(source).toContain('entry.gate.onImageMissing');
    expect(source).not.toContain('onProviderFailure={squirrel');
    expect(source).toContain(
      'new NativeUserLocationSprites(Image.resolveAssetSource, rendererRevision)',
    );
    expect(source).not.toContain(
      'userLocationMounted ? createNativeUserLocationRegistrationId(rendererRevision)',
    );
  });
});
