import { describe, expect, it } from 'vitest';

import originSource from './saved-place-walking-route-origin.ts?raw';
import platformSource from './saved-place-walking-route-platform.ts?raw';
import rendererSource from './saved-place-walking-route-renderer.ts?raw';
import runtimeSource from './saved-place-walking-route-runtime.ts?raw';
import generalLocationSource from './native-user-location-platform.ts?raw';
import authRuntimeTestSource from '../auth/auth-runtime.test.ts?raw';
import requestTestSource from '../auth/saved-place-walking-route-request.test.ts?raw';
import originTestSource from './saved-place-walking-route-origin.test.ts?raw';
import panelTestSource from './saved-place-walking-route-panel.test.tsx?raw';
import rendererTestSource from './saved-place-walking-route-renderer.test.ts?raw';
import runtimeTestSource from './saved-place-walking-route-runtime.test.ts?raw';

const SYNTHETIC_NON_USER_FIXTURE_MARKER =
  'Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.';

describe('Native saved-place walking-route privacy boundary', () => {
  it('persists only the versioned disclosure marker in non-secret local settings', () => {
    expect(platformSource).toContain("from '@react-native-async-storage/async-storage'");
    expect(platformSource).toContain('AsyncStorage.getItem(key)');
    expect(platformSource).toContain('AsyncStorage.setItem(key, value)');
    expect(runtimeSource).toContain("'pinpop.saved-place-walking-route.disclosure-version'");
    expect(runtimeSource).toContain('SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION');
    expect(runtimeSource).not.toContain('JSON.stringify');
    expect(originSource).not.toContain('AsyncStorage');
    expect(rendererSource).not.toContain('AsyncStorage');
  });

  it('keeps route data out of logs, analytics and direct basemap requests', () => {
    const routeSources = `${originSource}\n${platformSource}\n${rendererSource}\n${runtimeSource}`;
    expect(routeSources).not.toMatch(/console\.|analytics|breadcrumb|telemetry|SecureStore/i);
    expect(rendererSource).not.toMatch(/fetch\s*\(|XMLHttpRequest|https?:\/\//i);
    expect(rendererSource).toContain('properties: {}');
  });

  it('leaves the general current-location adapter coordinate-free and network-free', () => {
    expect(generalLocationSource).not.toContain('SavedPlaceWalkingRoute');
    expect(generalLocationSource).not.toMatch(/\bfetch\s*\(|XMLHttpRequest|AsyncStorage/);
    expect(generalLocationSource).toContain('const listener = (_position: unknown) => onFix()');
  });

  it('labels every retained route fixture as repository-fixed synthetic non-user data', () => {
    const retainedFixtureSources = [
      authRuntimeTestSource,
      requestTestSource,
      originTestSource,
      panelTestSource,
      rendererTestSource,
      runtimeTestSource,
    ];
    expect(retainedFixtureSources).toHaveLength(6);
    for (const fixtureSource of retainedFixtureSources) {
      expect(fixtureSource).toContain(SYNTHETIC_NON_USER_FIXTURE_MARKER);
    }
  });
});
