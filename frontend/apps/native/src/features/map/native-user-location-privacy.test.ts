import { readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

import {
  NativeUserLocationSession,
  type NativeUserLocationRuntimePort,
} from './native-user-location-session';
import platformSource from './native-user-location-platform.ts?raw';
import sessionSource from './native-user-location-session.ts?raw';
import focusSource from './native-user-location-focus.ts?raw';
import rationaleSource from './native-location-rationale.ts?raw';

const nativePackage = JSON.parse(
  readFileSync(new URL('../../../package.json', import.meta.url), 'utf8'),
) as {
  readonly dependencies?: Readonly<Record<string, string>>;
  readonly devDependencies?: Readonly<Record<string, string>>;
};

function unavailablePort(): NativeUserLocationRuntimePort {
  return {
    inspectPermission: async () => 'service-unavailable',
    inspectPermissionAfterSettings: async () => 'service-unavailable',
    requestPermission: async () => 'service-unavailable',
    openSettings: async () => undefined,
    hasCurrentFix: async () => false,
    observeFix: () => () => undefined,
  };
}

describe('Native current-location privacy and dependency boundary', () => {
  it('keeps public session state coordinate-free', async () => {
    const session = new NativeUserLocationSession(unavailablePort());
    session.setContext({ entryEpoch: 1, foreground: true, mounted: true });
    await Promise.resolve();

    const serialized = JSON.stringify(session.getSnapshot());
    expect(serialized).not.toMatch(
      /coordinate|latitude|longitude|heading|speed|altitude|accuracy/i,
    );
    expect(Object.keys(session.getSnapshot()).sort()).toEqual([
      'entryEpoch',
      'focusRequestId',
      'permission',
      'phase',
      'shouldMountUserLocation',
      'shouldRenderSquirrel',
    ]);
  });

  it('uses only the installed MapLibre and React Native foreground adapters', () => {
    const dependencies = {
      ...nativePackage.dependencies,
      ...nativePackage.devDependencies,
    };

    expect(dependencies).not.toHaveProperty('expo-location');
    expect(platformSource).toContain("from '@maplibre/maplibre-react-native'");
    expect(platformSource).toContain("from 'react-native'");
    expect(platformSource).not.toContain('expo-location');
  });

  it('keeps coordinates out of persistence, network, logging and background paths', () => {
    const locationSource = `${sessionSource}\n${platformSource}\n${focusSource}`;

    expect(locationSource).not.toMatch(
      /\bfetch\s*\(|XMLHttpRequest|AsyncStorage|SecureStore|console\.|analytics|geofence|background task|background service/i,
    );
    expect(locationSource).not.toContain('ACCESS_BACKGROUND_LOCATION');
    expect(locationSource).not.toContain('requestAlwaysAuthorization');
    expect(rationaleSource).not.toMatch(
      /coordinate|latitude|longitude|timestamp|principal|\bfetch\s*\(|console\.|analytics/i,
    );
  });
});
