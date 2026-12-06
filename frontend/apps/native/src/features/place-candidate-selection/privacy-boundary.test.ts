import { readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

const productionFiles = [
  './index.ts',
  './logging-sink.ts',
  './resolution-model.ts',
  './resolution-request.ts',
  './selection-state.ts',
] as const;

function source(path: (typeof productionFiles)[number]): string {
  return readFileSync(new URL(path, import.meta.url), 'utf8');
}

describe('Native place resolution privacy boundary', () => {
  it('keeps submitted URL, response and selection state out of persistence and navigation state', () => {
    const combined = productionFiles.map(source).join('\n');

    expect(combined).not.toMatch(
      /AsyncStorage|SecureStore|expo-file-system|localStorage|sessionStorage|indexedDB|useQuery|queryKey|document\.cookie|history\.|location\.(?:search|hash)|sendBeacon|analytics/,
    );
    expect(combined).not.toContain('react-navigation');
    expect(combined).not.toContain('primary-route');
  });

  it('does not log provider identity, coordinates, caption text or URLs', () => {
    const loggingSource = source('./logging-sink.ts');

    expect(loggingSource).not.toMatch(
      /providerPlaceId|longitude|latitude|captionPlaceName|normalizedUrl|placeUrl/,
    );
    expect(loggingSource).toContain("typeof __DEV__ === 'undefined'");
  });

  it('does not import another feature implementation', () => {
    const combined = productionFiles.map(source).join('\n');

    expect(combined).not.toContain('features/url-preview');
    expect(combined).not.toContain('../url-preview');
    expect(combined).not.toContain('features/share-intent');
    expect(combined).not.toContain('features/map');
  });
});
