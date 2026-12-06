import { readFileSync } from 'node:fs';

import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { readWebBasemapConfig, readWebMapTilerStyleUrl } from './basemap-env';

/**
 * Never a real credential. The assertions below prove this exact value cannot
 * escape into a resolution, copy or snapshot.
 */
const SENTINEL_KEY = 'pinpop-web-fake-sentinel-key';

const envExample = readFileSync(new URL('../../../.env.example', import.meta.url), 'utf8');
const gitignore = readFileSync(new URL('../../../.gitignore', import.meta.url), 'utf8');

afterEach(() => {
  vi.unstubAllEnvs();
});

function stubEnv(mode: string | undefined, key: string | undefined): void {
  vi.stubEnv('NEXT_PUBLIC_PINPOP_BASEMAP', mode);
  vi.stubEnv('NEXT_PUBLIC_MAPTILER_API_KEY', key);
}

describe('Web basemap environment adapter', () => {
  it('defaults to the local canvas when the mode is absent or blank', () => {
    for (const mode of [undefined, '', '   ']) {
      stubEnv(mode, SENTINEL_KEY);

      expect(readWebBasemapConfig()).toEqual({
        kind: 'local',
        mode: 'local',
        lifecycle: 'local',
      });
    }
  });

  it('closes to unconfigured when the mode asks for MapTiler without a key', () => {
    stubEnv('maptiler', undefined);

    expect(readWebBasemapConfig()).toEqual({
      kind: 'failure',
      mode: 'maptiler',
      lifecycle: 'unconfigured',
      reason: 'UNCONFIGURED',
    });
  });

  it('reports an invalid mode without leaking the raw value', () => {
    stubEnv('maptiler-preview', SENTINEL_KEY);

    const resolution = readWebBasemapConfig();

    expect(resolution).toEqual({
      kind: 'failure',
      mode: null,
      lifecycle: 'unconfigured',
      reason: 'INVALID_CONFIG',
    });
    expect(JSON.stringify(resolution)).not.toContain('maptiler-preview');
  });

  it('returns a provider candidate for a valid configuration', () => {
    stubEnv('maptiler', SENTINEL_KEY);

    const resolution = readWebBasemapConfig();

    expect(resolution.kind).toBe('provider');
    expect(resolution.lifecycle).toBe('loading');
    expect(JSON.stringify(resolution)).not.toContain(SENTINEL_KEY);
  });
});

describe('Web MapTiler style URL gating', () => {
  it('builds the keyed URL only after a provider resolution', () => {
    stubEnv('maptiler', SENTINEL_KEY);

    expect(readWebMapTilerStyleUrl(readWebBasemapConfig())).toBe(
      `https://api.maptiler.com/maps/streets-v4/style.json?key=${SENTINEL_KEY}`,
    );
  });

  it('returns no URL for local, unconfigured and invalid configurations', () => {
    for (const [mode, key] of [
      [undefined, undefined],
      ['local', SENTINEL_KEY],
      ['maptiler', undefined],
      ['maptiler', '   '],
      ['maptiler-preview', SENTINEL_KEY],
    ] as const) {
      stubEnv(mode, key);

      const resolution = readWebBasemapConfig();

      expect(resolution.kind).not.toBe('provider');
      expect(readWebMapTilerStyleUrl(resolution)).toBeNull();
    }
  });

  it('refuses to build a URL even when a stale provider resolution carries a blank key', () => {
    stubEnv('maptiler', '');

    expect(
      readWebMapTilerStyleUrl({
        kind: 'provider',
        mode: 'maptiler',
        lifecycle: 'loading',
        definition: MAPTILER_BASEMAP_DEFINITION,
      }),
    ).toBeNull();
  });
});

describe('Web basemap environment examples', () => {
  it('tracks the example with the local default and a blank key', () => {
    expect(envExample).toContain('NEXT_PUBLIC_PINPOP_BASEMAP=local');
    expect(envExample).toMatch(/^NEXT_PUBLIC_MAPTILER_API_KEY=$/m);
    expect(envExample).not.toMatch(/NEXT_PUBLIC_MAPTILER_API_KEY=.+/);
  });

  it('opts the example in while keeping every other env file ignored', () => {
    expect(gitignore).toMatch(/^\.env\*$/m);
    expect(gitignore).toMatch(/^!\.env\.example$/m);
  });
});
