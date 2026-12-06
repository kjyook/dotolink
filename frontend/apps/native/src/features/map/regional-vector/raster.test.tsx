import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { createHash } from 'node:crypto';
import { elements, hooks } from '../native-sheet-test-support';
import type { RegionalIdleBridge } from './decoration';
import type { ViewState } from '@maplibre/maplibre-react-native';
const density = vi.hoisted(() => ({ value: 3, platform: 'ios' }));
vi.mock('react-native', () => ({ Platform: { get OS() { return density.platform; } }, PixelRatio: { get: () => density.value } }));
vi.mock('react', async (original) => {
  const r = await original<typeof import('react')>();
  const { hooks: h } = await import('../native-sheet-test-support');
  return {
    ...r,
    useState: h.useState.bind(h),
    useRef: h.useRef.bind(h),
    useMemo: h.useMemo.bind(h),
    useEffect: h.useEffect.bind(h),
  };
});
const native = vi.hoisted(() => ({ cache: vi.fn(() => Promise.resolve()) }));
vi.mock('@maplibre/maplibre-react-native', () => ({
  RasterSource: 'RasterSource',
  Layer: 'Layer',
  OfflineManager: { setMaximumAmbientCacheSize: native.cache },
}));
vi.mock('expo-crypto', () => ({
  CryptoDigestAlgorithm: { SHA256: 'SHA256' },
  digestStringAsync: async (_: unknown, raw: string) =>
    createHash('sha256').update(new TextEncoder().encode(raw)).digest('hex'),
}));
import {
  artLogicalTileSize,
  ART_ORIGIN,
  ART_REGION,
  ART_CACHE_BYTES,
  createArtHistory,
  validateRelease,
  validateTileJSON,
} from './raster-pack';
import { createRasterLoader, resetRasterCacheForTests, type RasterIO } from './raster-loading';
import { RegionalArtDecoration } from './art-decoration';
import { ART_REGIONS } from './regions';
// Legacy two-source cases explicitly exercise the pre-city fallback catalog.
const catalogAvailability = ART_REGIONS.map((region) => region.available);
const mutableCatalog = ART_REGIONS as readonly { id: string; available: boolean }[];
const revision = 'a'.repeat(64);
const digest = async (raw: string) =>
  createHash('sha256').update(new TextEncoder().encode(raw)).digest('hex');
const tile = (role: 'base' | 'focus') => ({
  tilejson: '3.0.0',
  scheme: 'xyz',
  tileSize: 512,
  bounds: role === 'base' ? ART_REGION.bounds : ART_REGION.focusBounds,
  minzoom: role === 'base' ? 14 : 17,
  maxzoom: role === 'base' ? 18 : 19,
  tiles: [`${ART_ORIGIN}/maps/seongsu/${revision}/${role}/tiles/{z}/{x}/{y}`],
  attribution: '© OpenStreetMap contributors · ODbL',
});
async function responses() {
  const base = JSON.stringify(tile('base')),
    focus = JSON.stringify(tile('focus'));
  const release = {
    schemaVersion: 1,
    region: 'seongsu',
    bounds: ART_REGION.bounds,
    revision,
    base: { path: `/maps/seongsu/${revision}/base/tilejson.json`, sha256: await digest(base) },
    focus: { path: `/maps/seongsu/${revision}/focus/tilejson.json`, sha256: await digest(focus) },
  };
  return {
    [ART_ORIGIN + ART_REGION.release]: JSON.stringify(release),
    [ART_ORIGIN + release.base.path]: base,
    [ART_ORIGIN + release.focus.path]: focus,
  };
}
const view: ViewState = {
  center: [127.0405, 37.54675],
  bounds: [127.039, 37.545, 127.042, 37.548],
  zoom: 18,
  bearing: 0,
  pitch: 0,
};
const flush = async () => {
  for (let i = 0; i < 100; i++) await Promise.resolve();
  await vi.dynamicImportSettled();
  for (let i = 0; i < 100; i++) await Promise.resolve();
};
async function setup() {
  const values = await responses();
  const fetcher = vi.fn(
    async (url: unknown) =>
      new Response(values[String(url)], { headers: { 'content-type': 'application/json' } }),
  );
  const io: RasterIO = { fetch: fetcher as typeof fetch, digest, cache: native.cache };
  const history = createArtHistory(),
    pack = vi.fn(),
    status = vi.fn();
  const loader = createRasterLoader({ history, io, pack, status });
  return { values, fetcher, io, history, pack, status, loader };
}
beforeEach(() => {
  mutableCatalog.forEach((region) => { region.available = !region.id.endsWith('-city'); });
  hooks.reset();
  density.value = 3;
  density.platform = 'ios';
  vi.useFakeTimers();
  resetRasterCacheForTests();
  native.cache.mockReset().mockResolvedValue(undefined);
});
afterEach(() => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  hooks.reset();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});
it('validates closed release/TileJSON origin, revision, digest references, bounds and props', async () => {
  const values = await responses(),
    release = JSON.parse(values[ART_ORIGIN + ART_REGION.release]!);
  expect(validateRelease(release).revision).toBe(revision);
  for (const ref of ['https://evil.test/a', '/maps/seongsu/../a', '/maps/seongsu/release.json?q=1'])
    expect(() => validateRelease({ ...release, base: { ...release.base, path: ref } })).toThrow();
  for (const tiles of [
    [`${ART_ORIGIN}@evil.test/{z}/{x}/{y}`],
    [tile('base').tiles[0] + '?key=bad'],
    ['http://dev.dotolink.example/a'],
  ])
    expect(() => validateTileJSON({ ...tile('base'), tiles }, revision, 'base')).toThrow();
  expect(() =>
    validateTileJSON({ ...tile('base'), bounds: [0, 0, 1, 1] }, revision, 'base'),
  ).toThrow();
  expect(validateTileJSON(tile('base'), revision, 'base')).not.toHaveProperty('url');
});
it('configures the shared encoded cache once and reuses one metadata preparation across viewport/remount', async () => {
  const s = await setup();
  s.loader.update(view);
  await flush();
  expect(native.cache).toHaveBeenCalledExactlyOnceWith(ART_CACHE_BYTES);
  expect(s.fetcher).toHaveBeenCalledTimes(3);
  expect(s.status).toHaveBeenLastCalledWith('mounted', expect.objectContaining({ id: 'seongsu' }));
  s.loader.update({ ...view, zoom: 13 });
  expect(s.pack).toHaveBeenLastCalledWith(null);
  s.loader.update(view);
  await flush();
  expect(s.fetcher).toHaveBeenCalledTimes(3);
  s.loader.dispose();
  const resumed = createRasterLoader({ ...s, io: s.io });
  resumed.update(view);
  await flush();
  expect(s.fetcher).toHaveBeenCalledTimes(3);
  resumed.dispose();
  for (const [, options] of s.fetcher.mock.calls as unknown as [unknown, RequestInit][]) {
    expect(options.credentials).toBe('omit');
    expect(options.headers).toBeUndefined();
    expect(options.redirect).toBe('error');
  }
});
it.each(['digest', 'body', 'bounds', 'missing'])(
  'falls back only artwork for invalid %s without cached publication',
  async (kind) => {
    const s = await setup();
    s.io.fetch = vi.fn(async (url) => {
      let raw = s.values[String(url)]!;
      if (String(url).endsWith('/base/tilejson.json'))
        raw =
          kind === 'body'
            ? ' '.repeat(16385)
            : kind === 'bounds'
              ? JSON.stringify({ ...tile('base'), bounds: [0, 0, 1, 1] })
              : raw + ' ';
      return new Response(raw, { status: kind === 'missing' ? 404 : 200 });
    }) as typeof fetch;
    const loader = createRasterLoader({ ...s, io: s.io });
    loader.update(view);
    await flush();
    expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
    expect(s.pack).toHaveBeenLastCalledWith(null);
    expect(s.history.ready.size).toBe(0);
    loader.dispose();
  },
);
it('aborts stale metadata when leaving coverage, turning off/unmounting, and respects one whole eight-second deadline', async () => {
  const s = await setup();
  const signals: AbortSignal[] = [];
  s.io.fetch = vi.fn((_url, options) => {
    signals.push(options!.signal!);
    return new Promise(() => {});
  }) as typeof fetch;
  const loader = createRasterLoader({ ...s, io: s.io });
  loader.update(view);
  await flush();
  loader.update({ ...view, bounds: [0, 0, 1, 1] });
  expect(signals[0]!.aborted).toBe(true);
  expect(s.history.failed.size).toBe(0);
  loader.update(view);
  await flush();
  await vi.advanceTimersByTimeAsync(8000);
  await flush();
  expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
  expect(signals[1]!.aborted).toBe(true);
  loader.dispose();
});
it.each(['dispose', 'off', 'coverage'] as const)(
  'does not start metadata after immediate %s with the process cache already ready',
  async (action) => {
    const warm = await setup();
    warm.loader.update(view);
    await flush();
    expect(warm.status).toHaveBeenLastCalledWith('mounted', expect.objectContaining({ id: 'seongsu' }));
    warm.loader.dispose();
    const current = await setup();
    current.loader.update(view);
    if (action === 'dispose') current.loader.dispose();
    else current.loader.update(action === 'off' ? undefined : { ...view, bounds: [0, 0, 1, 1] });
    await flush();
    expect(native.cache).toHaveBeenCalledTimes(1);
    expect(current.fetcher).not.toHaveBeenCalled();
    expect(current.history.ready.size).toBe(0);
    expect(current.history.failed.size).toBe(0);
    expect(current.status).not.toHaveBeenCalledWith('mounted', expect.objectContaining({ id: 'seongsu' }));
    expect(current.status).not.toHaveBeenCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
    current.loader.dispose();
  },
);
it('includes slow cache setup in the whole eight-second preparation deadline', async () => {
  const s = await setup();
  let settle!: () => void;
  native.cache.mockReturnValueOnce(
    new Promise<void>((r) => {
      settle = r;
    }),
  );
  const signals: AbortSignal[] = [];
  s.io.fetch = vi.fn((_url, options) => {
    signals.push(options!.signal!);
    return new Promise(() => {});
  }) as typeof fetch;
  s.loader.update(view);
  await flush();
  await vi.advanceTimersByTimeAsync(2900);
  settle();
  await flush();
  expect(signals).toHaveLength(1);
  await vi.advanceTimersByTimeAsync(5099);
  expect(s.status).toHaveBeenLastCalledWith('preparing', expect.objectContaining({ id: 'seongsu' }));
  await vi.advanceTimersByTimeAsync(1);
  await flush();
  expect(signals[0]!.aborted).toBe(true);
  expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
  expect(s.history.reason).toBe('ART_RELEASE_UNAVAILABLE');
  s.loader.dispose();
});
it.each(['fetch', 'body'] as const)(
  'classifies failed %s transport as unavailable',
  async (kind) => {
    const s = await setup();
    s.io.fetch = vi.fn(async () => {
      if (kind === 'fetch') throw new TypeError('Network request failed');
      const response = new Response('{}');
      response.text = async () => {
        throw new TypeError('Connection reset');
      };
      return response;
    }) as typeof fetch;
    s.loader.update(view);
    await flush();
    expect(s.history.reason).toBe('ART_RELEASE_UNAVAILABLE');
    expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
    s.loader.dispose();
  },
);
it('retains an uncancellable timed-out native cache slot until settlement; pending retry can then recover', async () => {
  const s = await setup();
  let settle!: () => void;
  native.cache.mockReturnValueOnce(
    new Promise<void>((r) => {
      settle = r;
    }),
  );
  s.loader.update(view);
  await flush();
  await vi.advanceTimersByTimeAsync(3000);
  await flush();
  expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'seongsu' }));
  expect(s.history.probe.id).toBe('ambient-cache');
  expect(s.fetcher).not.toHaveBeenCalled();
  const resume = vi.fn(() => {
    s.history.failed.clear();
    s.loader.dispose();
    createRasterLoader({ ...s, io: s.io }).update(view);
  });
  s.history.probe.listeners.add(resume);
  settle();
  await flush();
  expect(resume).toHaveBeenCalledTimes(1);
  expect(s.history.probe.id).toBe(null);
  expect(native.cache).toHaveBeenCalledTimes(1);
  expect(s.status).toHaveBeenLastCalledWith('mounted', expect.objectContaining({ id: 'seongsu' }));
});
it.each([
  ['ios', 1], ['ios', 2], ['ios', 3],
  ['android', 1], ['android', 2], ['android', 3],
] as const)('%s DPR%i keeps validated XYZ, fractional/maxzoom props and source identity', async (platform, pixelRatio) => {
  density.platform = platform;
  density.value = pixelRatio;
  const logicalSize = pixelRatio >= 2 ? 256 : 512;
  const s = await setup();
  vi.stubGlobal('fetch', s.fetcher);
  const idle: RegionalIdleBridge = { current: null, last: view };
  const original = {
    version: 8 as const,
    sources: {},
    layers: [
      { id: 'land', type: 'background' as const },
      { id: 'live-label', type: 'symbol' as const },
    ],
  };
  const render = () =>
    hooks.render(() => RegionalArtDecoration({ original, epoch: 3, idle, history: s.history }));
  render();
  await flush();
  let tree = render();
  let sources = elements(tree, (n) => n.type === 'RasterSource');
  expect(sources).toHaveLength(2);
  expect(
    sources.every(
      (n) => !('url' in n.props) && n.props.tileSize === logicalSize && n.props.scheme === 'xyz',
    ),
  ).toBe(true);
  expect(
    elements(tree, (n) => n.type === 'Layer').every(
      (n) => n.props.beforeId === 'live-label' && n.props.paint['raster-fade-duration'] === 0,
    ),
  ).toBe(true);
  const id = sources[0]!.props.id;
  density.value = pixelRatio === 1 ? 3 : 1; // Idle cannot replace the mount's density.
  idle.current!({ ...view, zoom: 16.4 });
  tree = render();
  sources = elements(tree, (n) => n.type === 'RasterSource');
  expect(sources).toHaveLength(1);
  expect(sources[0]!.props.id).toBe(id);
  expect(sources[0]!.props.tileSize).toBe(logicalSize);
  expect(sources[0]!.props.maxzoom).toBe(18);
  expect(sources[0]!.props.tiles).toEqual(tile('base').tiles);
  for (const zoom of [17.3, 18, 18.8, 19, 20.25]) {
    idle.current!({ ...view, zoom });
    sources = elements(render(), (n) => n.type === 'RasterSource');
    expect(sources).toHaveLength(2);
    expect(sources[0]!.props.id).toBe(id);
    expect(sources.map((n) => n.props.tileSize)).toEqual([logicalSize, logicalSize]);
    expect(sources.map((n) => n.props.maxzoom)).toEqual([18, 19]);
    expect(sources[1]!.props.tiles).toEqual(tile('focus').tiles);
  }
  idle.current!({ ...view, zoom: (pixelRatio >= 2 ? 13 : 14) - 0.01 });
  expect(render()).toBe(null);
  idle.current!({ ...view, zoom: pixelRatio >= 2 ? 13 : 14 });
  sources = elements(render(), (n) => n.type === 'RasterSource');
  expect(sources).toHaveLength(1);
  expect(sources[0]!.props.id).toBe(id);
  idle.current!({ ...view, bounds: [0, 0, 1, 1] });
  expect(render()).toBe(null);
  expect(s.fetcher).toHaveBeenCalledTimes(3);
});

async function cityResponses(id: 'busan-seomyeon-jeonpo' | 'daegu-central' | 'seoul-city' | 'daegu-city' | 'busan-city') {
  const { artRegion } = await import('./regions');
  const region = artRegion(id);
  const raw = JSON.stringify({...tile('base'),bounds:region.bounds,maxzoom:19,attribution:region.attribution,
    tiles:[`${ART_ORIGIN}/maps/${id}/${revision}/base/tiles/{z}/{x}/{y}`]});
  const ref = {path:`/maps/${id}/${revision}/base/tilejson.json`,sha256:await digest(raw)};
  return {region, values:{[ART_ORIGIN+region.release]:JSON.stringify({schemaVersion:1,region:id,
    bounds:region.bounds,revision,base:ref}),[ART_ORIGIN+ref.path]:raw}};
}
it.each([
  ['daegu-city', 'daegu-central'], ['busan-city', 'busan-seomyeon-jeonpo'],
] as const)('keeps %s unpublished without hiding its neighborhood or repeatedly fetching it', async (cityId, neighborhoodId) => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const city = await cityResponses(cityId), neighborhood = await cityResponses(neighborhoodId);
  const s = await setup();
  const fetcher = vi.fn(async (url: unknown) => {
    const raw = neighborhood.values[String(url)];
    return new Response(raw, { status: raw ? 200 : 404 });
  });
  s.io.fetch = fetcher as typeof fetch;
  s.loader.update({ ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] });
  await flush();
  expect(s.pack.mock.calls.at(-1)![0].region).toBe(neighborhoodId);
  expect(s.status).not.toHaveBeenCalledWith('fallback', expect.anything());
  expect(s.history.failed.has(cityId)).toBe(true);
  expect(s.history.ready.has(cityId)).toBe(false);
  expect(fetcher.mock.calls.map(([url]) => String(url))).toEqual([
    ART_ORIGIN + city.region.release, ...Object.keys(neighborhood.values),
  ]);
  for (let i = 0; i < 3; i++) {
    s.loader.update({ ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'], zoom: 17 + i / 10 });
  }
  s.loader.dispose();
  const restored = createRasterLoader({ ...s, io: s.io });
  restored.update({ ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] });
  await flush();
  expect(fetcher).toHaveBeenCalledTimes(3);
  expect(s.pack.mock.calls.at(-1)![0].region).toBe(neighborhoodId);
  restored.dispose();
});
it('uses geometry after invalid city metadata and a missing neighborhood, without a third candidate', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const city = await cityResponses('daegu-city'), neighborhood = await cityResponses('daegu-central');
  const s = await setup();
  const fetcher = vi.fn(async (url: unknown) => {
    const raw = city.values[String(url)];
    return new Response(raw ? (String(url).endsWith('tilejson.json') ? raw + ' ' : raw) : '',
      { status: raw ? 200 : 404 });
  });
  s.io.fetch = fetcher as typeof fetch;
  s.loader.update({ ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] });
  await flush();
  expect(s.pack).toHaveBeenLastCalledWith(null);
  expect(s.status).toHaveBeenLastCalledWith('fallback', expect.objectContaining({ id: 'daegu-city' }));
  expect(s.history.reasons.get('daegu-city')).toBe('ART_RELEASE_INVALID');
  expect([...s.history.failed]).toEqual(['daegu-city', 'daegu-central']);
  expect(fetcher).toHaveBeenCalledTimes(3);
  s.loader.dispose();
});
it('shares the original eight-second deadline between city and neighborhood and ignores a late response', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const neighborhood = await cityResponses('daegu-central');
  const s = await setup();
  let finish!: (response: Response) => void;
  let signal!: AbortSignal;
  const fetcher = vi.fn((url: unknown, options?: RequestInit) => {
    if (String(url).includes('/daegu-city/')) return new Promise<Response>((resolve) => {
      setTimeout(() => resolve(new Response('', { status: 404 })), 7000);
    });
    signal = options!.signal!;
    return new Promise<Response>((resolve) => { finish = resolve; });
  });
  s.io.fetch = fetcher as typeof fetch;
  s.loader.update({ ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] });
  await flush();
  await vi.advanceTimersByTimeAsync(7000); await flush();
  expect(fetcher).toHaveBeenCalledTimes(2);
  await vi.advanceTimersByTimeAsync(1000); await flush();
  expect(signal.aborted).toBe(true);
  expect(s.pack).toHaveBeenLastCalledWith(null);
  expect(s.status).toHaveBeenLastCalledWith('fallback', expect.anything());
  finish(new Response(neighborhood.values[ART_ORIGIN + neighborhood.region.release])); await flush();
  expect(s.history.ready.size).toBe(0);
  expect(fetcher).toHaveBeenCalledTimes(2);
  s.loader.dispose();
});
it('keeps a validated neighborhood cache while the city times out and never mounts an out-of-view fallback', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const neighborhood = await cityResponses('busan-seomyeon-jeonpo');
  const s = await setup();
  s.io.fetch = vi.fn(async (url) => new Response(neighborhood.values[String(url)])) as typeof fetch;
  const warm = createRasterLoader({ ...s, regions: [neighborhood.region] });
  const within = { ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] };
  warm.update(within); await flush(); warm.dispose();
  const fetcher = vi.fn(() => new Promise<Response>(() => {}));
  s.io.fetch = fetcher as typeof fetch;
  s.loader.update(within); await flush();
  expect(s.pack.mock.calls.at(-1)![0].region).toBe(neighborhood.region.id);
  await vi.advanceTimersByTimeAsync(8000); await flush();
  expect(s.pack.mock.calls.at(-1)![0].region).toBe(neighborhood.region.id);
  expect(s.history.ready.has(neighborhood.region.id)).toBe(true);
  expect(fetcher).toHaveBeenCalledTimes(1);
  s.loader.update({ ...view, bounds: [129.1, 35.2, 129.11, 35.21] });
  expect(s.pack).toHaveBeenLastCalledWith(null);
  expect(fetcher).toHaveBeenCalledTimes(1);
  s.loader.dispose();
});
it('preserves deadline exhaustion across decoration recreation and allows the explicit retry', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const city = await cityResponses('busan-city'), neighborhood = await cityResponses('busan-seomyeon-jeonpo');
  const s = await setup();
  const fetcher = vi.fn((_url: unknown) => new Promise<Response>(() => {}));
  vi.stubGlobal('fetch', fetcher);
  const idle: RegionalIdleBridge = { current: null,
    last: { ...view, bounds: [...neighborhood.region.bounds] as ViewState['bounds'] } };
  const original = { version: 8 as const, sources: {}, layers: [{ id: 'live-label', type: 'symbol' as const }] };
  let blockedRegion: 'busan-city' | undefined;
  const render = () => hooks.render(() => RegionalArtDecoration({ original, epoch: 7, idle,
    history: s.history, blockedRegion, onStatus: (status, region) => {
      if (status === 'fallback' && region === 'busan-city') blockedRegion = region;
    } }));
  render(); await flush();
  await vi.advanceTimersByTimeAsync(8000); await flush();
  expect(blockedRegion).toBe('busan-city');
  render(); await flush(); // The production blockedRegion change recreates the loader.
  expect(fetcher).toHaveBeenCalledTimes(1);
  expect([...s.history.failed]).toEqual(['busan-city', 'busan-seomyeon-jeonpo']);
  await vi.advanceTimersByTimeAsync(8000); await flush();
  expect(fetcher).toHaveBeenCalledTimes(1);
  expect(render()).toBe(null);
  // Existing RegionalSession's sole explicit retry clears this pair.
  for (const region of [city.region, neighborhood.region]) s.history.failed.delete(region.id);
  fetcher.mockImplementation(async (url) => new Response(city.values[String(url)]));
  blockedRegion = undefined;
  render(); await flush();
  const sources = elements(render(), (node) => node.type === 'RasterSource');
  expect(sources).toHaveLength(1);
  expect(sources[0]!.props.id).toContain('busan-city');
  hooks.reset();
});
it('cancels a pending municipal lookup when moving to another city', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const busan = await cityResponses('busan-city'), daegu = await cityResponses('daegu-city');
  const s = await setup();
  let finish!: (response: Response) => void;
  s.io.fetch = vi.fn((url) => String(url).includes('/busan-city/')
    ? new Promise<Response>((resolve) => { finish = resolve; })
    : Promise.resolve(new Response(daegu.values[String(url)]))) as typeof fetch;
  s.loader.update({ ...view, bounds: [...busan.region.bounds] as ViewState['bounds'] }); await flush();
  s.loader.update({ ...view, bounds: [...daegu.region.bounds] as ViewState['bounds'] }); await flush();
  expect(s.pack.mock.calls.at(-1)![0].region).toBe('daegu-city');
  finish(new Response('invalid late body')); await flush();
  expect(s.history.failed.size).toBe(0);
  expect(s.pack.mock.calls.at(-1)![0].region).toBe('daegu-city');
  s.loader.dispose();
});
it('cancels a late city response and isolates a city failure from other ready packs', async () => {
  const { ART_REGIONS } = await import('./regions');
  const busan = await cityResponses('busan-seomyeon-jeonpo'), daegu = await cityResponses('daegu-central');
  const s = await setup();
  let finish!: (response: Response) => void;
  let busanSignal!: AbortSignal;
  s.io.fetch = vi.fn((url,options) => {
    if (String(url).includes('/busan-seomyeon-jeonpo/')) {
      busanSignal = options!.signal!;
      return new Promise<Response>((r) => { finish = r; });
    }
    return Promise.resolve(new Response(daegu.values[String(url)]));
  }) as typeof fetch;
  const loader = createRasterLoader({...s,io:s.io,regions:ART_REGIONS});
  loader.update({...view,bounds:[...busan.region.bounds] as ViewState['bounds']}); await flush();
  loader.update({...view,bounds:[...daegu.region.bounds] as ViewState['bounds']}); await flush();
  expect(busanSignal.aborted).toBe(true);
  expect(s.pack.mock.calls.at(-1)![0].region).toBe('daegu-central');
  finish(new Response('invalid late body')); await flush();
  expect(s.history.failed.size).toBe(0);
  loader.update({...view,bounds:[...busan.region.bounds] as ViewState['bounds']}); await flush();
  await vi.advanceTimersByTimeAsync(8000); await flush();
  expect(s.history.failed.has('busan-seomyeon-jeonpo')).toBe(true);
  loader.update({...view,bounds:[...daegu.region.bounds] as ViewState['bounds']}); await flush();
  expect(s.pack.mock.calls.at(-1)![0].region).toBe('daegu-central');
  expect(s.history.ready.has('daegu-central')).toBe(true);
  loader.dispose();
});
it.each(['valid','redirect','wrong-template'])('validates production metadata before LAN tile props: %s', async (kind) => {
  const { ART_REGIONS } = await import('./regions');
  const c = await cityResponses('busan-seomyeon-jeonpo');
  const s = await setup(), origin = 'http://review-mac.local:53211';
  const values = c.values;
  if (kind === 'wrong-template') {
    const key = Object.keys(values).find((k) => k.endsWith('/base/tilejson.json'))!;
    const raw = JSON.stringify({...JSON.parse(values[key]!),tiles:[`${origin}/maps/busan-seomyeon-jeonpo/${revision}/base/tiles/{z}/{x}/{y}`]});
    values[key] = raw;
    const releaseKey = ART_ORIGIN + c.region.release;
    const release = JSON.parse(values[releaseKey]!); release.base.sha256 = await digest(raw);
    values[releaseKey] = JSON.stringify(release);
  }
  s.io.preview = {origin,start:'busan-seomyeon-jeonpo'};
  s.io.fetch = vi.fn(async (url) => {
    expect(String(url).startsWith(origin+'/maps/')).toBe(true);
    const response = new Response(values[ART_ORIGIN+String(url).slice(origin.length)]);
    Object.defineProperty(response,'url',{value:kind === 'redirect' ? 'http://other.local:53211/a' : String(url)});
    return response;
  }) as typeof fetch;
  const loader = createRasterLoader({...s,io:s.io,regions:ART_REGIONS});
  loader.update({...view,bounds:[...c.region.bounds] as ViewState['bounds']}); await flush();
  if (kind === 'valid') {
    expect(s.pack.mock.calls.at(-1)![0].base.tiles).toEqual([`${origin}/maps/busan-seomyeon-jeonpo/${revision}/base/tiles/{z}/{x}/{y}`]);
    expect(s.history.ready.has(c.region.id)).toBe(true);
  } else { expect(s.pack).toHaveBeenLastCalledWith(null); expect(s.history.failed.has(c.region.id)).toBe(true); }
  loader.dispose();
});

it('removes a failed native city source while keeping the decoration ready for another city', async () => {
  const { ART_REGIONS } = await import('./regions');
  const profiles = ART_REGIONS as readonly { id: string; available: boolean }[];
  const previous = profiles.map((p) => p.available);
  profiles.forEach((p) => { p.available = !p.id.endsWith('-city'); });
  try {
    const busan = await cityResponses('busan-seomyeon-jeonpo');
    const daegu = await cityResponses('daegu-central');
    const s = await setup();
    const values = { ...busan.values, ...daegu.values };
    vi.stubGlobal('fetch', vi.fn(async (url: unknown) => new Response(values[String(url)])));
    const idle: RegionalIdleBridge = { current: null, last: { ...view, bounds: [...busan.region.bounds] as ViewState['bounds'] } };
    const original = { version: 8 as const, sources: {}, layers: [{ id: 'live-label', type: 'symbol' as const }] };
    let blockedRegion: 'busan-seomyeon-jeonpo' | undefined;
    const render = () => hooks.render(() => RegionalArtDecoration({ original, epoch: 7, idle, history: s.history, blockedRegion }));
    render(); await flush();
    expect(elements(render(), (n) => n.type === 'RasterSource')).toHaveLength(1);
    s.history.failed.add('busan-seomyeon-jeonpo'); blockedRegion = 'busan-seomyeon-jeonpo';
    render(); await flush();
    expect(elements(render(), (n) => n.type === 'RasterSource')).toHaveLength(0);
    idle.current!({ ...view, bounds: [...daegu.region.bounds] as ViewState['bounds'] }); await flush();
    const sources = elements(render(), (n) => n.type === 'RasterSource');
    expect(sources).toHaveLength(1);
    expect(sources[0]!.props.id).toContain('daegu-central');
    expect(s.history.failed.has('busan-seomyeon-jeonpo')).toBe(true);
  } finally { profiles.forEach((p, i) => { p.available = previous[i]!; }); }
});

it('separates closed logical density from the validated stored image dimensions', () => {
  for (const ratio of [1, 1.5, 0, -1, NaN, Infinity]) expect(artLogicalTileSize(ratio)).toBe(512);
  for (const ratio of [2, 2.75, 3, 4]) expect(artLogicalTileSize(ratio)).toBe(256);
  expect(() => validateTileJSON({...tile('base'), tileSize:256}, revision, 'base')).toThrow();
  expect(validateTileJSON(tile('base'), revision, 'base').tileSize).toBe(512);
});


it('mounts completed Seoul as one city source over Seongsu and preserves it across zoom', async () => {
  mutableCatalog.forEach((region, i) => { region.available = catalogAvailability[i]!; });
  const city = await cityResponses('seoul-city');
  const s = await setup();
  const fetcher = vi.fn(async (url: unknown) => new Response(city.values[String(url)]));
  vi.stubGlobal('fetch', fetcher);
  const idle: RegionalIdleBridge = { current: null, last: view };
  const original = { version: 8 as const, sources: {}, layers: [{ id: 'live-label', type: 'symbol' as const }] };
  const render = () => hooks.render(() => RegionalArtDecoration({ original, epoch: 3, idle, history: s.history }));
  render(); await flush();
  const initial = elements(render(), (n) => n.type === 'RasterSource');
  expect(initial).toHaveLength(1);
  expect(initial[0]!.props.id).toContain('seoul-city');
  expect(initial[0]!.props.maxzoom).toBe(19);
  for (const zoom of [14, 16.4, 18.8, 20.25]) {
    idle.current!({ ...view, zoom });
    const sources = elements(render(), (n) => n.type === 'RasterSource');
    expect(sources).toHaveLength(1);
    expect(sources[0]!.props.id).toBe(initial[0]!.props.id);
  }
  expect(fetcher).toHaveBeenCalledTimes(2);
  expect(s.history.ready.has('seoul-city')).toBe(true);
  expect(s.history.ready.has('seongsu')).toBe(false);
});
