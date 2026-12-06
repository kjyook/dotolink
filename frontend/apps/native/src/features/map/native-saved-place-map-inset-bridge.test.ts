import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const sdk = (relative: string) =>
  readFileSync(
    new URL(`../../../node_modules/@maplibre/maplibre-react-native/${relative}`, import.meta.url),
    'utf8',
  );

describe('installed Native MapLibre viewport inset bridge boundary', () => {
  it('documents the Android camera-only reset trap and uses the supported map inset setter', () => {
    const camera = sdk(
      'android/src/main/java/org/maplibre/reactnative/components/camera/CameraStop.kt',
    );
    const center = camera.indexOf('if (center != null)');
    const bounds = camera.indexOf('else if (bounds != null)');
    const zoom = camera.indexOf('if (zoom != null && !hasSetZoom)');
    expect(camera.slice(center, bounds)).toContain('builder.padding(');
    expect(camera.slice(bounds, zoom)).toContain('builder.padding(boundsCamera.padding)');
    expect(camera.slice(zoom, camera.indexOf('companion object'))).not.toContain(
      'builder.padding(',
    );
    const view = sdk(
      'android/src/main/java/org/maplibre/reactnative/components/mapview/MLRNMapView.kt',
    );
    const setter = view.slice(
      view.indexOf('fun setReactContentInset'),
      view.indexOf('fun setReactPreferredFramesPerSecond'),
    );
    expect(setter).toContain('if (value != null)');
    expect(setter).toContain('updateInsets()');
    const update = view.slice(
      view.indexOf('private fun updateInsets()'),
      view.indexOf('private fun setLifecycleListeners()'),
    );
    expect(update).toContain('mapLibreMap!!.setPadding(');
    expect(update).not.toMatch(/moveCamera|easeCamera|animateCamera/);
  });
  it('forwards iOS map insets directly and confirms camera padding is additional', () => {
    const view = sdk('ios/components/map-view/MLRNMapView.m');
    const setter = view.slice(
      view.indexOf('- (void)setReactContentInset:'),
      view.indexOf('- (void)setReactPreferredFramesPerSecond:'),
    );
    expect(setter).toContain('self.contentInset =');
    expect(setter).not.toContain('setCamera:');
    const component = sdk('ios/components/map-view/MLRNMapViewComponentView.mm');
    expect(component).toContain('[_view setReactContentInset:contentInset]');
    const camera = sdk(
      'android/src/main/java/org/maplibre/reactnative/components/camera/CameraStop.kt',
    );
    expect(camera).toContain('val contentInset = mapView.contentInset');
    expect(camera).toContain('contentInset[3].toInt() + paddingBottom');
  });
});
