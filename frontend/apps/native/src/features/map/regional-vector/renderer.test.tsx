import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createHash } from 'node:crypto';
import { elements, hooks } from '../native-sheet-test-support';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { ViewState } from '@maplibre/maplibre-react-native';
vi.mock('react', async (original) => {
  const runtime = await original<typeof import('react')>();
  const { hooks: h } = await import('../native-sheet-test-support');
  return {
    ...runtime,
    useState: h.useState.bind(h),
    useRef: h.useRef.bind(h),
    useMemo: h.useMemo.bind(h),
    useEffect: h.useEffect.bind(h),
    useCallback: (fn: unknown, deps: unknown[]) => h.useMemo(() => fn, deps),
  };
});
const native = vi.hoisted(() => ({
  change: null as ((state: string) => void) | null,
  state: 'active' as string | null,
  activateOnSubscribe: false,
}));
vi.mock('react-native', () => ({
  Image: { resolveAssetSource: () => ({ uri: 'bundle://regional', width: 256, height: 256 }) },
  AppState: {
    get currentState() {
      return native.state;
    },
    addEventListener: (_: string, fn: (state: string) => void) => {
      native.change = fn;
      if (native.activateOnSubscribe) native.state = 'active';
      return {
        remove: () => {
          native.change = null;
        },
      };
    },
  },
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  GeoJSONSource: 'Source',
  Images: 'Images',
  Layer: 'Layer',
}));
import { RegionalDecoration, type RegionalIdleBridge } from './decoration';
import { prepareRegionalStyle, rememberRegionalBinding } from './binding';
import { RegionalSession, type RegionalFrame, type RegionalPilotInput } from './session';
import { createRegionalRetryBudget } from './lifecycle';
import { DETAIL_SOURCE_ID } from './model';
import { FOREST_SOURCE } from './forest-pack';
import { ART_MANIFEST, artWithinBudget, type ArtPage } from './art-pack';
import { createArtLoader } from './art-loading';
import { createRasterLoader, resetRasterCacheForTests } from './raster-loading';
import { artRegion } from './regions';
const style: MapVisualStyleDocument = {
  version: 8,
  sources: { provider: { type: 'vector', tiles: ['fixture://tiles'] } },
  layers: [
    { id: 'pinpop-theme-background-base', type: 'background' },
    { id: 'pinpop-theme-background-pattern', type: 'background' },
    { id: 'pinpop-theme-water-base', type: 'fill', source: 'provider', 'source-layer': 'water' },
    { id: 'pinpop-theme-water-pattern', type: 'fill', source: 'provider', 'source-layer': 'water' },
    {
      id: 'pinpop-theme-building-roof',
      type: 'fill',
      source: 'provider',
      'source-layer': 'building',
    },
    {
      id: 'pinpop-theme-building-outline',
      type: 'line',
      source: 'provider',
      'source-layer': 'building',
    },
    {
      id: 'pinpop-theme-road-ground-major-surface',
      type: 'line',
      source: 'provider',
      'source-layer': 'road',
    },
    {
      id: 'pinpop-theme-railway-shadow',
      type: 'line',
      source: 'provider',
      'source-layer': 'railway',
    },
    { id: 'labels', type: 'symbol' },
  ],
};
const binding = { sourceId: 'provider', sourceLayers: ['water', 'road', 'building', 'grass'] };
const view: ViewState = {
  center: [127.04, 37.545],
  zoom: 18.1,
  bearing: 0,
  pitch: 0,
  bounds: [127.0298, 37.537448, 127.0642, 37.5526],
};
beforeEach(() => {
  hooks.reset();
  native.state = 'active';
  native.activateOnSubscribe = false;
  rememberRegionalBinding(style, binding);
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
});
describe('regional native renderer', () => {
  it('registers v2 after the v1 ACK, keeps one bounded source per profile and returns to v1 on optional failure', async () => {
    const fail = vi.fn(),
      queryBuildings = vi.fn(async () => []);
    const green: GeoJSON.Feature = {
      type: 'Feature',
      properties: {},
      geometry: {
        type: 'Polygon',
        coordinates: [
          [
            [127.02, 37.53],
            [127.07, 37.53],
            [127.07, 37.56],
            [127.02, 37.56],
            [127.02, 37.53],
          ],
        ],
      },
    };
    const queryCoverage = vi.fn(async () => ({ buildings: [], green: [green], water: [] }));
    const idle: RegionalIdleBridge = { current: null, last: view };
    const render = () =>
      hooks.render(() =>
        RegionalDecoration({
          original: style,
          epoch: 11,
          idle,
          queryBuildings,
          queryCoverage,
          onFailure: fail,
        }),
      );
    let tree = render();
    const base = elements(tree, (n) => n.type === 'Images')[0]!;
    expect(elements(tree, (n) => n.type === 'Images')).toHaveLength(1);
    base.props.onImageRegistration({
      nativeEvent: {
        registrationId: base.props.registrationId,
        requestedImageCount: 4,
        status: 'ready',
      },
    });
    tree = render();
    const optional = elements(tree, (n) => n.type === 'Images')[1]!;
    expect(elements(tree, (n) => n.props.source === FOREST_SOURCE)).toHaveLength(0);
    optional.props.onImageRegistration({
      nativeEvent: {
        registrationId: optional.props.registrationId,
        requestedImageCount: 4,
        status: 'ready',
      },
    });
    render();
    await vi.waitFor(() => expect(queryCoverage).toHaveBeenCalledTimes(1));
    await vi.waitFor(() => expect(hooks.dirty).toBe(true));
    tree = render();
    const sources = elements(tree, (n) => n.type === 'Source');
    expect(sources.some((n) => n.props.id === FOREST_SOURCE)).toBe(true);
    expect(sources.length).toBeLessThanOrEqual(2);
    const roofPlanes = elements(tree, (n) => n.props.id === 'dotolink-forest-roof-planes')[0]!;
    const roofGrain = elements(tree, (n) => n.props.id === 'dotolink-forest-roof-surface')[0]!;
    // Both use the stable provider anchor. Referencing the late v1 grain can
    // insert the roof planes below the v1 flat face in the native renderer.
    expect(roofPlanes.props.beforeId).toBe('pinpop-theme-building-outline');
    expect(roofGrain.props.beforeId).toBe(roofPlanes.props.beforeId);
    const orderedLayers = elements(tree, (n) => n.type === 'Layer');
    expect(orderedLayers.indexOf(roofGrain)).toBeGreaterThan(orderedLayers.indexOf(roofPlanes));
    const current = sources.find((n) => n.props.id === FOREST_SOURCE)!.props.data;
    idle.current!(view);
    tree = render();
    expect(elements(tree, (n) => n.props.id === FOREST_SOURCE)[0]!.props.data).toBe(current);
    optional.props.onImageMissing({ nativeEvent: { image: 'dotolink-forest-canopy-dark-v2' } });
    tree = render();
    await vi.waitFor(() => expect(hooks.dirty).toBe(true));
    tree = render();
    expect(elements(tree, (n) => n.props.id === FOREST_SOURCE)).toHaveLength(0);
    expect(elements(tree, (n) => n.props.id === DETAIL_SOURCE_ID)).toHaveLength(1);
    expect(fail).not.toHaveBeenCalled();
    optional.props.onImageRegistration({
      nativeEvent: {
        registrationId: optional.props.registrationId,
        requestedImageCount: 4,
        status: 'ready',
      },
    });
    tree = render();
    expect(elements(tree, (n) => n.props.id === FOREST_SOURCE)).toHaveLength(0);
  });
  it('keeps request-local sources, rejects missing capability/collisions, never installs image references early', () => {
    const prepared = prepareRegionalStyle(style, 'enhanced');
    expect(prepared.failure).toBeNull();
    expect(prepared.style.sources).toBe(style.sources);
    expect(JSON.stringify(prepared.style)).not.toContain('dotolink-regional-paper-v1');
    expect(prepareRegionalStyle(style, 'baseline').style).toBe(style);
    expect(prepareRegionalStyle({ ...style }, 'enhanced').failure).toBe('CAPABILITY_MISSING');
    const collision = {
      ...style,
      sources: { ...(style.sources as object), [DETAIL_SOURCE_ID]: {} },
    };
    rememberRegionalBinding(collision, binding);
    expect(prepareRegionalStyle(collision, 'enhanced').failure).toBe('NAMESPACE_COLLISION');
  });
  it('gates layers on native ACK, sets a capped source once per changed idle set, and removes it outside region', async () => {
    const fail = vi.fn(),
      status = vi.fn();
    const queryBuildings = vi.fn(async () => []);
    const idle: RegionalIdleBridge = { current: null, last: view };
    const render = () =>
      hooks.render(() =>
        RegionalDecoration({
          original: style,
          epoch: 8,
          idle,
          queryBuildings,
          onFailure: fail,
          onStatus: status,
        }),
      );
    let tree = render();
    expect(elements(tree, (n) => n.type === 'Layer')).toHaveLength(0);
    expect(elements(tree, (n) => n.type === 'Images')).toHaveLength(1);
    const images = elements(tree, (n) => n.type === 'Images')[0]!;
    images.props.onImageRegistration({
      nativeEvent: {
        registrationId: images.props.registrationId,
        requestedImageCount: 4,
        status: 'ready',
      },
    });
    tree = render();
    await vi.waitFor(() => expect(hooks.dirty).toBe(true));
    tree = render();
    const source = elements(tree, (n) => n.type === 'Source')[0]!;
    expect(source.props.data.features.length).toBeGreaterThan(0);
    expect(source.props.data.features.length).toBeLessThanOrEqual(1800);
    const sameData = source.props.data;
    idle.current!(view);
    tree = render();
    expect(elements(tree, (n) => n.type === 'Source')[0]!.props.data).toBe(sameData);
    expect(queryBuildings).toHaveBeenCalledTimes(1);
    const layers = elements(tree, (n) => n.type === 'Layer');
    expect(layers.find((n) => n.props.id === 'dotolink-regional-tree-sparse')?.props.beforeId).toBe(
      'pinpop-theme-railway-shadow',
    );
    expect(layers.find((n) => n.props.id === 'dotolink-regional-parapet')?.props.beforeId).toBe(
      'pinpop-theme-road-ground-major-surface',
    );
    expect(layers.some((n) => n.props.id === 'pinpop-theme-water-pattern')).toBe(false);
    expect(
      layers.find((n) => n.props.id === 'dotolink-regional-water-texture')?.props.beforeId,
    ).toBe('pinpop-theme-water-pattern');
    expect(
      layers.find((n) => n.props.id === 'dotolink-regional-background-texture')?.props.beforeId,
    ).toBe('dotolink-regional-grass');
    idle.current!({ ...view, bounds: [129, 35, 129.1, 35.1] });
    tree = render();
    expect(elements(tree, (n) => n.type === 'Source')).toHaveLength(0);
    expect(elements(tree, (n) => n.props.source === DETAIL_SOURCE_ID)).toHaveLength(0);
    hooks.reset();
    expect(idle.current).toBeNull();
    expect(fail).not.toHaveBeenCalled();
  });
  it('preserves camera across epochs, ignores stale failures, cleans background and bounds explicit retry', async () => {
    let frame!: RegionalFrame;
    let pilot: RegionalPilotInput = {
      mode: 'baseline',
      retry: 0,
      retryBudget: createRegionalRetryBudget(),
    };
    const render = () =>
      hooks.render(() =>
        RegionalSession({
          pilot,
          children: (value) => {
            frame = value;
            return null;
          },
        }),
      );
    render();
    frame.attachView(async () => view);
    const old = frame;
    pilot = { ...pilot, mode: 'enhanced' };
    render();
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.mode).toBe('enhanced');
    expect(frame.initialView).toEqual(view);
    expect(frame.epoch).not.toBe(old.epoch);
    old.onFailure('TIMEOUT');
    render();
    expect(frame.blocked).toBeNull();
    frame.onFailure('IMAGE_REGISTRATION');
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.blocked).toBe('IMAGE_REGISTRATION');
    pilot = { ...pilot, retry: 1 };
    render();
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.blocked).toBeNull();
    frame.onFailure('TIMEOUT');
    await Promise.resolve();
    await Promise.resolve();
    render();
    pilot = { ...pilot, retry: 2 };
    render();
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.blocked).toBe('TIMEOUT');
    native.change!('background');
    render();
    expect(frame.mode).toBe('baseline');
    hooks.reset();
    expect(native.change).toBeNull();
  });
  it('binds camera capture to its applied intent and preserves last idle view on background', async () => {
    let frame!: RegionalFrame;
    let resolve!: (value: ViewState) => void;
    let pilot: RegionalPilotInput = {
      mode: 'baseline',
      retry: 0,
      retryBudget: createRegionalRetryBudget(),
    };
    const render = () =>
      hooks.render(() =>
        RegionalSession({
          pilot,
          children: (value) => {
            frame = value;
            return null;
          },
        }),
      );
    render();
    frame.onCameraIntent(1);
    frame.onIdle(view);
    frame.attachView(
      () =>
        new Promise<ViewState>((r) => {
          resolve = r;
        }),
    );
    pilot = { ...pilot, mode: 'enhanced' };
    render();
    frame.onCameraIntent(2);
    pilot = { ...pilot, cameraIntent: { id: 2, center: [129.05, 35.16], zoom: 17 } };
    render();
    resolve(view);
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.cameraIntentId).toBe(1); // New intent 2 is replayed by the replacement canvas.
    expect(frame.initialView).toEqual(view);
    const panned = { ...view, center: [127.05, 37.55] as [number, number], zoom: 17.2 };
    frame.onCameraIntent(2);
    frame.onIdle(panned);
    native.change!('background');
    render();
    expect(frame.initialView).toEqual(panned);
    expect(frame.cameraIntentId).toBe(2);
  });
  it.each(['timeout', 'rejection'] as const)(
    'replays a newer intent after camera %s falls back to the last idle view',
    async (failure) => {
      vi.useFakeTimers();
      let frame!: RegionalFrame;
      let pilot: RegionalPilotInput = {
        mode: 'baseline',
        retry: 0,
        retryBudget: createRegionalRetryBudget(),
      };
      const render = () =>
        hooks.render(() =>
          RegionalSession({
            pilot,
            children: (value) => {
              frame = value;
              return null;
            },
          }),
        );
      render();
      frame.onCameraIntent(1);
      frame.onIdle(view);
      frame.onCameraIntent(2);
      frame.attachView(() =>
        failure === 'timeout'
          ? new Promise<ViewState>(() => {})
          : Promise.reject(new Error('unmounted native view')),
      );
      pilot = { ...pilot, mode: 'enhanced' };
      render();
      await vi.advanceTimersByTimeAsync(251);
      render();
      expect(frame.initialView).toEqual(view);
      expect(frame.cameraIntentId).toBe(1);
    },
  );
});

it('keeps optional art failure across mode/background epochs and permits only the existing explicit retry', async () => {
  let frame!: RegionalFrame;
  let pilot: RegionalPilotInput = {
    mode: 'illustrated',
    retry: 0,
    retryBudget: createRegionalRetryBudget(),
  };
  const render = () =>
    hooks.render(() =>
      RegionalSession({
        pilot,
        children: (value) => {
          frame = value;
          return null;
        },
      }),
    );
  const flush = async () => {
    await Promise.resolve();
    await Promise.resolve();
    render();
  };
  render();
  frame.onIdle(view);
  const old = frame;
  frame.onArtFailure?.();
  render();
  expect(frame.artBlocked).toBe(true);
  expect(frame.blocked).toBe(null);
  pilot = { ...pilot, mode: 'baseline' };
  render();
  await flush();
  pilot = { ...pilot, mode: 'illustrated' };
  render();
  await flush();
  expect(frame.artBlocked).toBe(true);
  expect(frame.initialView).toEqual(view);
  const presentationEpoch=frame.epoch;
  native.change!('background');
  render();
  expect(frame.mode).toBe('geometry');
  expect(frame.epoch).toBe(presentationEpoch);
  native.change!('active');
  render();
  await flush();
  expect(frame.artBlocked).toBe(true);
  expect(frame.epoch).toBe(presentationEpoch);
  pilot = { ...pilot, retry: 1 };
  render();
  await flush();
  expect(frame.artBlocked).toBe(false);
  old.onArtFailure?.();
  render();
  expect(frame.artBlocked).toBe(false);
  frame.onArtFailure?.();
  render();
  pilot = { ...pilot, retry: 2 };
  render();
  await flush();
  expect(frame.artBlocked).toBe(true);
});

it('reconciles AppState activation between render and effect, and a batched inactive/active pair', async () => {
  native.state = null;
  native.activateOnSubscribe = true;
  let frame!: RegionalFrame;
  const pilot: RegionalPilotInput = {
    mode: 'illustrated',
    retry: 0,
    retryBudget: createRegionalRetryBudget(),
  };
  const render = () =>
    hooks.render(() =>
      RegionalSession({
        pilot,
        children: (value) => {
          frame = value;
          return null;
        },
      }),
    );
  render();
  await Promise.resolve();
  await Promise.resolve();
  render();
  expect(frame.mode).toBe('illustrated');
  frame.onIdle(view);
  native.change!('inactive');
  native.change!('active');
  render();
  await Promise.resolve();
  await Promise.resolve();
  render();
  expect(frame.mode).toBe('illustrated');
  expect(frame.initialView).toEqual(view);
});

it('keeps illustrated selection, renderer epoch, initial camera and history across zoom-only idles', () => {
  let frame!: RegionalFrame;
  const pilot: RegionalPilotInput = {
    mode: 'illustrated',
    retry: 0,
    retryBudget: createRegionalRetryBudget(),
  };
  const render = () =>
    hooks.render(() =>
      RegionalSession({
        pilot,
        children: (value) => {
          frame = value;
          return null;
        },
      }),
    );
  render();
  const epoch = frame.epoch,
    initial = frame.initialView,
    history = frame.artHistory;
  for (const zoom of [18.3, 16, 14.5, 13, 12, 17.2]) {
    frame.onIdle({ ...view, zoom });
    render();
    expect(frame.mode).toBe('illustrated');
    expect(frame.epoch).toBe(epoch);
    expect(frame.initialView).toBe(initial);
    expect(frame.artHistory).toBe(history);
  }
});

it('toggles artwork and retries its failure without replacing the renderer or recapturing camera', async () => {
  let frame!: RegionalFrame;
  let pilot: RegionalPilotInput = {
    mode: 'geometry', retry: 0, retryBudget: createRegionalRetryBudget(),
  };
  const render = () => hooks.render(() => RegionalSession({
    pilot, children: (value) => { frame = value; return null; },
  }));
  const read = vi.fn(async () => view);
  render();
  frame.attachView(read);
  frame.onCameraIntent(1);
  frame.onIdle(view);
  const initial = frame;
  for (const mode of ['illustrated', 'geometry', 'illustrated'] as const) {
    pilot = { ...pilot, mode };
    render();
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.mode).toBe(mode);
    expect(frame.epoch).toBe(initial.epoch);
    expect(frame.initialView).toBe(initial.initialView);
    expect(frame.artHistory).toBe(initial.artHistory);
    expect(read).not.toHaveBeenCalled();
  }
  const retiredArt = frame;
  frame.onArtFailure?.();
  render();
  expect(frame.artBlocked).toBe(true);
  expect(frame.epoch).toBe(initial.epoch);
  pilot = { ...pilot, retry: 1 };
  render();
  expect(frame.artBlocked).toBe(false);
  expect(frame.epoch).toBe(initial.epoch);
  retiredArt.onArtFailure?.();
  render();
  expect(frame.artBlocked).toBe(false);
  frame.onArtFailure?.();
  render();
  pilot = { ...pilot, retry: 2 };
  render();
  expect(frame.artBlocked).toBe(true);
  expect(frame.epoch).toBe(initial.epoch);
  expect(read).not.toHaveBeenCalled();
  frame.onStyleReload();
  await Promise.resolve();
  await Promise.resolve();
  render();
  expect(frame.epoch).not.toBe(initial.epoch);
  expect(frame.initialView).toEqual(view);
});

it.each(['success', 'failure', 'off', 'background', 'unmount', 'never'] as const)(
  'preserves the requested retry behind a timed-out native probe: %s',
  async (scenario) => {
    vi.useFakeTimers();
    let frame!: RegionalFrame;
    const budget = createRegionalRetryBudget();
    const consume = vi.spyOn(budget, 'consume');
    let pilot: RegionalPilotInput = { mode: 'illustrated', retry: 0, retryBudget: budget };
    const render = () => hooks.render(() => RegionalSession({
      pilot, children: (value) => { frame = value; return null; },
    }));
    render();
    frame.onIdle(view);
    const epoch = frame.epoch;
    const history = frame.artHistory!;
    const pending: { success: () => void; failure: () => void }[] = [];
    const publish = vi.fn<(pages: readonly ArtPage[]) => void>();
    const status = vi.fn();
    const measure = vi.fn((uri: string, ok: (w: number, h: number) => void, fail: () => void) => {
      const entry = ART_MANIFEST.entries.find((page) => uri.endsWith(page.file))!;
      pending.push({ success: () => ok(entry.width, entry.height), failure: fail });
    });
    const mountArt = () => {
      const owner = frame;
      const loader = createArtLoader({
        history,
        resolve: (module) => {
          const entry = ART_MANIFEST.entries.find((page) => String(module).endsWith(page.file))!;
          return { uri: `file:///bundle/${entry.file}`, width: entry.width, height: entry.height };
        },
        measure, pages: publish,
        status: (next) => {
          status(next);
          if (next === 'fallback') owner.onArtFailure?.();
        },
      });
      loader.update(view);
      return loader;
    };
    const old = mountArt();
    vi.advanceTimersByTime(3001);
    render();
    expect(frame.artBlocked).toBe(true);
    expect(status).toHaveBeenLastCalledWith('fallback');
    old.dispose(); // The real session removes the failed decoration.
    pilot = { ...pilot, retry: 1 }; // The sole request emitted by the retry button.
    render();
    expect(consume).not.toHaveBeenCalled();
    expect(frame.artBlocked).toBe(true);
    expect(measure).toHaveBeenCalledTimes(1);
    expect(frame.epoch).toBe(epoch);

    if (scenario === 'off') {
      pilot = { ...pilot, mode: 'geometry' };
      render();
    } else if (scenario === 'background') {
      native.change!('background');
      // The native callback can race ahead of React's effect cleanup.
    } else if (scenario === 'unmount') hooks.reset();
    else if (scenario === 'never') {
      vi.advanceTimersByTime(60_000);
      render();
      expect(consume).not.toHaveBeenCalled();
      expect(measure).toHaveBeenCalledTimes(1);
      expect(frame.artBlocked).toBe(true);
      hooks.reset();
    }

    const late = pending.shift()!;
    late[scenario === 'failure' ? 'failure' : 'success']();
    expect(history.probe.id).toBeNull();
    expect(publish).not.toHaveBeenCalled();
    if (scenario === 'unmount' || scenario === 'never') {
      expect(consume).not.toHaveBeenCalled();
      expect(history.probe.listeners.size).toBe(0);
      return;
    }
    if (scenario === 'off' || scenario === 'background') {
      expect(consume).not.toHaveBeenCalled();
      expect(measure).toHaveBeenCalledTimes(1);
      if (scenario === 'off') pilot = { ...pilot, mode: 'illustrated' };
      else {
        render();
        await Promise.resolve();
        await Promise.resolve();
        render();
        native.change!('active');
      }
    }
    render();
    await Promise.resolve();
    await Promise.resolve();
    render();
    expect(frame.artBlocked).toBe(false);
    expect(consume).toHaveBeenCalledTimes(1);
    if (scenario !== 'background') expect(frame.epoch).toBe(epoch);
    const current = mountArt();
    // A duplicate late callback cannot release the fresh probe or retry twice.
    const currentProbe = history.probe.id;
    late.success(); late.failure();
    expect(history.probe.id).toBe(currentProbe);
    while (pending.length) pending.shift()!.success();
    expect(status).toHaveBeenLastCalledWith('mounted');
    expect(artWithinBudget(publish.mock.calls.at(-1)![0])).toBe(true);
    expect(consume).toHaveBeenCalledTimes(1);
    current.dispose();
    // A subsequent real failure cannot obtain a second actual retry.
    frame.onArtFailure?.(); render();
    pilot = { ...pilot, retry: 2 }; render();
    expect(frame.artBlocked).toBe(true);
    hooks.reset();
    expect(history.probe.listeners.size).toBe(0);
    expect(vi.getTimerCount()).toBe(0);
  },
);

it('moves between regions without remounting and retries only the current failed region', async () => {
  const { ART_REGIONS } = await import('./regions');
  const profiles = ART_REGIONS as readonly {id:string; bounds:readonly number[]; available:boolean}[];
  const previous = profiles.map((r) => r.available); profiles.forEach((r) => {r.available=!r.id.endsWith('-city');});
  try {
    let frame!: RegionalFrame;
    let pilot: RegionalPilotInput = {mode:'illustrated',retry:0,retryBudget:createRegionalRetryBudget()};
    const render = () => hooks.render(() => RegionalSession({pilot,children:(next) => {frame=next;return null;}}));
    render(); const epoch=frame.epoch;
    const cityView = (index:number) => ({...view,bounds:[...profiles[index]!.bounds] as ViewState['bounds']});
    frame.onIdle(cityView(1)); render(); frame.onArtFailure?.('busan-seomyeon-jeonpo'); render();
    expect(frame.artBlocked).toBe(true);
    const history=frame.artHistory!;
    history.ready.add('seongsu'); history.failed.add('seongsu');
    frame.onIdle(cityView(2)); render();
    expect(frame.artBlocked).toBe(false); expect(frame.epoch).toBe(epoch);
    frame.onArtFailure?.('busan-seomyeon-jeonpo'); render(); expect(frame.artBlocked).toBe(false);
    frame.onArtFailure?.('daegu-central'); render();
    pilot={...pilot,retry:1}; render();
    expect(history.failed.has('daegu-central')).toBe(false);
    expect(history.failed.has('busan-seomyeon-jeonpo')).toBe(true);
    expect(history.failed.has('seongsu')).toBe(true); expect(history.ready.has('seongsu')).toBe(true);
    expect(frame.epoch).toBe(epoch);
  } finally { profiles.forEach((r,i) => {r.available=previous[i]!;}); }
});

it('reads a later city publication in a new session while retaining the neighborhood in the current session', async () => {
  resetRasterCacheForTests();
  const city = artRegion('busan-city'), neighborhood = artRegion('busan-seomyeon-jeonpo');
  const revision = 'b'.repeat(64), values: Record<string, string> = {};
  const digest = async (raw: string) => createHash('sha256').update(new TextEncoder().encode(raw)).digest('hex');
  for (const region of [city, neighborhood]) {
    const path = `/maps/${region.id}/${revision}/base/tilejson.json`;
    const raw = JSON.stringify({ tilejson: '3.0.0', scheme: 'xyz', tileSize: 512,
      bounds: region.bounds, minzoom: 14, maxzoom: region.maxzoom, attribution: region.attribution,
      tiles: [`https://dev.dotolink.example/maps/${region.id}/${revision}/base/tiles/{z}/{x}/{y}`] });
    values[path] = raw;
    values[region.release] = JSON.stringify({ schemaVersion: 1, region: region.id,
      bounds: region.bounds, revision, base: { path, sha256: await digest(raw) } });
  }
  let published = false;
  const fetcher = vi.fn(async (url: unknown) => {
    const path = String(url).slice('https://dev.dotolink.example'.length);
    return !published && path === city.release
      ? new Response('', { status: 404 }) : new Response(values[path]);
  });
  let frame!: RegionalFrame;
  let pilot: RegionalPilotInput = { mode: 'illustrated', retry: 0, retryBudget: createRegionalRetryBudget() };
  const render = () => hooks.render(() => RegionalSession({ pilot, children: (next) => { frame = next; return null; } }));
  const within = { ...view, bounds: [...neighborhood.bounds] as ViewState['bounds'] };
  const pack = vi.fn();
  const loaderForFrame = () => {
    const owner = frame;
    return createRasterLoader({ history: owner.artHistory!, io: { fetch: fetcher as typeof fetch,
      digest, cache: async () => {} }, pack, status: (status, region) => owner.onArtStatus?.(status, region?.id) });
  };
  const flush = async () => { for (let i = 0; i < 100; i++) await Promise.resolve(); render(); };
  render(); frame.onIdle(within); render();
  const epoch = frame.epoch;
  let loader = loaderForFrame(); loader.update(within); await flush();
  expect(frame.activeArtRegion).toBe(neighborhood.id);
  expect(frame.artBlocked).toBe(false);
  frame.onArtFailure?.(city.id); render();
  expect(frame.artBlocked).toBe(false); // A retired city's error cannot block the mounted neighborhood.
  published = true;
  loader.update({ ...within, zoom: 18.2 }); await flush(); loader.dispose();
  pilot = { ...pilot, mode: 'geometry' }; render();
  pilot = { ...pilot, mode: 'illustrated' }; render(); render();
  native.change!('background'); render(); native.change!('active'); render(); render();
  loader = loaderForFrame(); loader.update(within); await flush(); loader.dispose();
  expect(frame.epoch).toBe(epoch);
  expect(pack.mock.calls.at(-1)![0].region).toBe(neighborhood.id);
  expect(fetcher.mock.calls.filter(([url]) => String(url).endsWith(city.release))).toHaveLength(1);
  const oldHistory = frame.artHistory;
  hooks.reset();
  pilot = { mode: 'illustrated', retry: 0, retryBudget: createRegionalRetryBudget() };
  render(); frame.onIdle(within); render();
  loader = loaderForFrame(); loader.update(within); await flush();
  expect(frame.artHistory).not.toBe(oldHistory);
  expect(frame.activeArtRegion).toBe(city.id);
  expect(pack.mock.calls.at(-1)![0].region).toBe(city.id);
  expect(fetcher.mock.calls.filter(([url]) => String(url).endsWith(city.release))).toHaveLength(2);
  const mountedOwner = frame, nextEpoch = frame.epoch;
  frame.onArtFailure?.(city.id); render(); loader.dispose();
  loader = loaderForFrame(); loader.update(within); await flush();
  expect(frame.activeArtRegion).toBe(neighborhood.id);
  expect(frame.artBlocked).toBe(false);
  expect(frame.epoch).toBe(nextEpoch);
  mountedOwner.onArtStatus?.('fallback', city.id);
  mountedOwner.onArtStatus?.('mounted', city.id); render();
  expect(frame.activeArtRegion).toBe(neighborhood.id);
  expect(frame.artBlocked).toBe(false);
  loader.dispose();
});

it('retries only the failed city-neighborhood pair once and rejects the retired status callback', () => {
  let frame!: RegionalFrame;
  let pilot: RegionalPilotInput = { mode: 'illustrated', retry: 0, retryBudget: createRegionalRetryBudget() };
  const render = () => hooks.render(() => RegionalSession({ pilot, children: (next) => { frame = next; return null; } }));
  render();
  const history = frame.artHistory!;
  for (const id of ['busan-city', 'busan-seomyeon-jeonpo', 'daegu-city']) history.failed.add(id);
  frame.onIdle({ ...view, bounds: [...artRegion('busan-seomyeon-jeonpo').bounds] as ViewState['bounds'] }); render();
  expect(frame.artBlocked).toBe(true);
  const retired = frame;
  pilot = { ...pilot, retry: 1 }; render(); render();
  expect(history.failed.has('busan-city')).toBe(false);
  expect(history.failed.has('busan-seomyeon-jeonpo')).toBe(false);
  expect(history.failed.has('daegu-city')).toBe(true);
  expect(frame.artBlocked).toBe(false);
  retired.onArtStatus?.('fallback', 'busan-city'); render();
  expect(frame.artBlocked).toBe(false);
  frame.onArtFailure?.(); render();
  pilot = { ...pilot, retry: 2 }; render(); render();
  expect(frame.artBlocked).toBe(true);
});


it.each(['failure', 'style-reload', 'retry'] as const)(
  'uses the last settled camera without reading a retiring native map on %s',
  async (reason) => {
    let frame!: RegionalFrame;
    let pilot: RegionalPilotInput = {
      mode: 'enhanced', retry: 0, retryBudget: createRegionalRetryBudget(),
    };
    const render = () => hooks.render(() => RegionalSession({
      pilot, children: (value) => { frame = value; return null; },
    }));
    render();
    frame.onCameraIntent(1);
    frame.onIdle(view);
    frame.onCameraIntent(2); // New intent has not reached an idle camera yet.
    const read = vi.fn(() => { throw new Error('native camera has been destroyed'); });
    frame.attachView(read);
    const oldEpoch = frame.epoch;
    if (reason === 'style-reload') frame.onStyleReload();
    else frame.onFailure('TIMEOUT');
    await Promise.resolve();
    render();
    if (reason === 'retry') {
      pilot = { ...pilot, retry: 1 };
      render();
      await Promise.resolve();
      render();
      expect(frame.blocked).toBeNull();
    }
    expect(frame.epoch).not.toBe(oldEpoch);
    expect(frame.initialView).toEqual(view);
    expect(frame.cameraIntentId).toBe(1);
    expect(read).not.toHaveBeenCalled();
  },
);

it('keeps the default camera when a preparing renderer fails before its first idle', async () => {
  let frame!: RegionalFrame;
  let pilot: RegionalPilotInput = {
    mode: 'geometry', retry: 0, retryBudget: createRegionalRetryBudget(),
  };
  const render = () => hooks.render(() => RegionalSession({
    pilot, children: (value) => { frame = value; return null; },
  }));
  render();
  frame.onCameraIntent(1);
  const read = vi.fn(() => { throw new Error('native camera not initialized'); });
  frame.attachView(read);
  frame.onFailure('TIMEOUT');
  render();
  pilot = { ...pilot, retry: 1 };
  render();
  await Promise.resolve();
  render();
  expect(frame.initialView).toBeUndefined();
  expect(frame.cameraIntentId).toBe(0);
  expect(read).not.toHaveBeenCalled();
});
