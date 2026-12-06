import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import { elements, hooks } from '../native-sheet-test-support';
import type { ViewState } from '@maplibre/maplibre-react-native';
import type { MapVisualStyleDocument } from '@pinpop/shared';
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
const io = vi.hoisted(() => ({
  measure: vi.fn(),
  bad: false,
  sizes: new Map<string, { width: number; height: number }>(),
}));
vi.mock('react-native', () => ({
  Image: {
    resolveAssetSource: (module: unknown) => {
      const file = String(module).split('/').pop()!;
      return {
        uri: io.bad ? 'https://fixture.test/bad.png' : `file:///bundle/${file}`,
        ...io.sizes.get(file),
      };
    },
    getSize: (uri: string, ok: (w: number, h: number) => void, fail: () => void) =>
      io.measure(uri, ok, fail),
  },
}));
vi.mock('@maplibre/maplibre-react-native', () => ({ ImageSource: 'ImageSource', Layer: 'Layer' }));
import {
  ART_MANIFEST,
  ART_MIN_ZOOM,
  ART_MIDDLE_ZOOM,
  ART_DETAIL_ZOOM,
  ART_BUDGET,
  artAnchor,
  isLocalArtUri,
  preflightArt,
  selectArtLod,
  validateArtManifest,
  resolveArtPage,
  selectArtPages,
  artWithinBudget,
  createArtHistory,
  artSelectionKey,
  type ArtEntry,
  type ArtPage,
  type ArtView,
} from './art-pack';
import { createArtLoader } from './art-loading';
import { RegionalArtDecoration } from './local-art-decoration.test-support';
import type { RegionalIdleBridge } from './decoration';
import { Image } from 'react-native';
import { forestLayers } from './forest-recipe';
import { createRegionalRecipe } from './recipe';
const style: MapVisualStyleDocument = {
  version: 8,
  sources: {},
  layers: [
    { id: 'suppressed-label', type: 'symbol', layout: { visibility: 'none' } },
    { id: 'land', type: 'fill' },
    { id: 'live-label', type: 'symbol' },
  ],
};
const view: ViewState = {
  center: [127.0405, 37.54675],
  zoom: 18.3,
  bearing: 0,
  pitch: 0,
  bounds: [127.039, 37.545, 127.042, 37.548],
};
const page = (e: ArtEntry): ArtPage => ({ ...e, uri: `file:///bundle/${e.file}` });
const size = (uri: string) => io.sizes.get(uri.split('/').pop()!)!;
const success = (uri: string, ok: (w: number, h: number) => void) => {
  const s = size(uri);
  ok(s.width, s.height);
};
beforeEach(() => {
  hooks.reset();
  vi.useFakeTimers();
  io.bad = false;
  io.measure.mockReset();
  for (const e of ART_MANIFEST.entries) io.sizes.set(e.file, e);
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
});
it('validates exact metadata, page dimensions/digests and namespace; resolves only local files', () => {
  expect(validateArtManifest(ART_MANIFEST)).toBe(true);
  for (const change of [
    { entries: ART_MANIFEST.entries.slice(1) },
    { bounds: [0, 0, 1, 1] },
    { entries: ART_MANIFEST.entries.map((e, i) => (i ? e : { ...e, sha256: '0'.repeat(64) })) },
    {
      entries: ART_MANIFEST.entries.map((e, i) =>
        i ? e : { ...e, corners: [...e.corners].reverse() },
      ),
    },
  ])
    expect(validateArtManifest({ ...ART_MANIFEST, ...change })).toBe(false);
  const entry = ART_MANIFEST.entries[0]!;
  expect(resolveArtPage(entry, Image.resolveAssetSource)).toMatchObject({ width: entry.width });
  io.bad = true;
  expect(resolveArtPage(entry, Image.resolveAssetSource)).toBe(null);
  expect(
    resolveArtPage(entry, () => {
      throw Error('missing');
    }),
  ).toBe(null);
  for (const uri of [
    'https://host/a.png',
    'http://localhost/a',
    'file://remote/a',
    '/relative.png',
    'file:///a.png?remote=1',
  ])
    expect(isLocalArtUri(uri)).toBe(false);
  expect(artAnchor(style)).toBe('live-label');
  expect(artAnchor({ ...style, sources: { 'dotolink-art-200m-overview': {} } })).toBe(null);
  expect(artAnchor({ ...style, layers: [style.layers[0]!] })).toBe(null);
});
it('selects fractional LODs, retains zoomed-out art and rejects malformed/outside views', () => {
  for (const [zoom, expected] of [
    [ART_MIN_ZOOM - 0.001, 'off'],
    [ART_MIN_ZOOM, 'overview'],
    [ART_MIDDLE_ZOOM - 0.001, 'overview'],
    [ART_MIDDLE_ZOOM, 'middle'],
    [ART_DETAIL_ZOOM - 0.001, 'middle'],
    [ART_DETAIL_ZOOM, 'detail'],
  ] as const)
    expect(selectArtLod({ ...view, zoom })).toBe(expected);
  for (const bounds of [
    [129, 35, 130, 36],
    [NaN, 0, 1, 1],
    [1, 1, 0, 0],
  ])
    expect(selectArtPages({ ...view, bounds: bounds as ViewState['bounds'] })).toEqual([]);
  expect(selectArtLod({ zoom: 18 } as ViewState)).toBe('off');
  expect(view.zoom).toBe(18.3);
});
it('covers the entire regional viewport at one complete LOD within active/transition union budgets', () => {
  let held: readonly ArtEntry[] = [];
  const [west, south, east, north] = ART_MANIFEST.bounds as [number, number, number, number];
  for (const zoom of [14.2, 15.7, 17, 18.5]) {
    for (let row = 0; row < 12; row++)
      for (let col = 0; col < 12; col++) {
        const x = west + ((east - west) * col) / 11,
          y = south + ((north - south) * row) / 11;
        const current = { zoom, bounds: [x - 0.003, y - 0.002, x + 0.003, y + 0.002] } as ArtView;
        let selected = selectArtPages(current, new Set(), held);
        if (!selected.length) {
          expect(artWithinBudget(held)).toBe(true);
          held = []; // Loader commits a nonfailure release before selecting again.
          selected = selectArtPages(current);
        }
        expect(artWithinBudget([...held, ...selected])).toBe(true);
        expect(selected[0]?.role).toBe('overview');
        const level = selected.find((p) => p.role !== 'overview' && p.role !== 'focus')?.role;
        if (level) {
          const needed = ART_MANIFEST.entries.filter(
            (p) =>
              p.role === level &&
              p.bounds[0]! < x + 0.003 &&
              p.bounds[2]! > x - 0.003 &&
              p.bounds[1]! < y + 0.002 &&
              p.bounds[3]! > y - 0.002,
          );
          expect(selected.filter((p) => p.role === level)).toEqual(needed);
        }
        held = selected;
      }
  }
  const all = selectArtPages({ zoom: 19, bounds: ART_MANIFEST.bounds as ViewState['bounds'] });
  expect(all).toEqual(
    ART_MANIFEST.entries.filter((p) => p.role === 'overview' || p.role === 'focus'),
  );
  const failed = new Set(
    selectArtPages(view)
      .filter((p) => p.role === 'detail')
      .map((p) => p.id),
  );
  expect(selectArtPages(view, failed).some((p) => p.role === 'middle')).toBe(true);
  failed.add(ART_MANIFEST.entries[0]!.id);
  expect(selectArtPages(view, failed)).toEqual([]);
});
it('bounds decode preflight; missing/corrupt/timeout/throw and retired callbacks never activate', () => {
  const pages = selectArtPages(view).map(page);
  for (const cause of ['missing', 'corrupt', 'timeout', 'throw', 'disposed']) {
    const ready = vi.fn(),
      fail = vi.fn(),
      callbacks: (() => void)[] = [];
    const dispose = preflightArt({
      pages,
      ready,
      fail,
      measure: (uri, ok, no) => {
        callbacks.push(() => success(uri, ok));
        if (cause === 'missing') no();
        if (cause === 'corrupt') ok(1, 1);
        if (cause === 'throw') throw Error('fixture');
      },
    });
    if (cause === 'disposed') dispose();
    vi.advanceTimersByTime(3001);
    callbacks.forEach((cb) => cb());
    expect(ready).not.toHaveBeenCalled();
    expect(fail).toHaveBeenCalledTimes(cause === 'disposed' ? 0 : 1);
  }
});
it('coalesces rapid pan to latest demand, keeps one pending batch and charges old pages through commit', () => {
  const history = createArtHistory(),
    publish = vi.fn(),
    status = vi.fn();
  const pending: (() => void)[] = [],
    measured: string[] = [];
  const loader = createArtLoader({
    history,
    resolve: Image.resolveAssetSource,
    pages: publish,
    status,
    measure: (uri, ok) => {
      measured.push(uri);
      pending.push(() => success(uri, ok));
    },
  });
  loader.update(view);
  const initialCount = pending.length;
  expect(initialCount).toBe(1);
  const final = { ...view, bounds: [127.058, 37.54, 127.061, 37.543] as ViewState['bounds'] };
  for (let i = 0; i < 20; i++) loader.update(i % 2 ? final : view);
  expect(pending).toHaveLength(initialCount);
  for (let i = 0; i < selectArtPages(view).length; i++) pending.shift()!();
  expect(publish).not.toHaveBeenCalled(); // Old viewport completion only primes ID history.
  while (pending.length) pending.shift()!();
  expect(publish).toHaveBeenCalledTimes(1);
  expect(artSelectionKey(publish.mock.calls[0]![0])).toBe(artSelectionKey(selectArtPages(final)));
  const shown = publish.mock.calls[0]![0] as ArtPage[];
  loader.commit(shown);
  loader.update(view);
  while (pending.length) pending.shift()!();
  const next = publish.mock.calls.at(-1)![0] as ArtPage[];
  expect(artWithinBudget([...shown, ...next])).toBe(true);
  loader.commit(next);
  expect(history.ready.size).toBeLessThanOrEqual(ART_MANIFEST.entries.length);
  expect(new Set(measured).size).toBe(measured.length); // Ready IDs are never preflighted again.
  loader.dispose();
  expect(vi.getTimerCount()).toBe(0);
});
it('downgrades failed detail to a whole parent and preserves failure history across loader epochs', () => {
  const history = createArtHistory(),
    publish = vi.fn();
  const measure = vi.fn((uri: string, ok: (w: number, h: number) => void, fail: () => void) => {
    if (uri.includes('detail')) fail();
    else success(uri, ok);
  });
  const options = {
    history,
    resolve: Image.resolveAssetSource,
    pages: publish,
    status: vi.fn(),
    measure,
  };
  let loader = createArtLoader(options);
  loader.update(view);
  const selected = publish.mock.calls.at(-1)![0] as ArtPage[];
  expect(selected.some((p) => p.role === 'middle')).toBe(true);
  expect(selected.some((p) => p.role === 'detail')).toBe(false);
  loader.commit(selected);
  loader.dispose();
  const count = measure.mock.calls.length;
  loader = createArtLoader(options);
  loader.update(view);
  expect(measure).toHaveBeenCalledTimes(count);
  loader.dispose();
});
it('off invalidates pending or queued pages; late completion/commit cannot restore them', () => {
  for (const finishFirst of [false, true]) {
    const pending: (() => void)[] = [],
      publish = vi.fn();
    const loader = createArtLoader({
      history: createArtHistory(),
      resolve: Image.resolveAssetSource,
      pages: publish,
      status: vi.fn(),
      measure: (uri, ok) => pending.push(() => success(uri, ok)),
    });
    loader.update(view);
    if (finishFirst) pending.forEach((f) => f());
    const stale = publish.mock.calls.at(-1)?.[0] as ArtPage[] | undefined;
    loader.update({ ...view, zoom: ART_MIN_ZOOM - 0.1 });
    pending.forEach((f) => f());
    if (stale) loader.commit(stale);
    expect(publish.mock.calls.at(-1)?.[0] ?? []).toEqual([]);
    loader.commit([]);
    loader.dispose();
    expect(vi.getTimerCount()).toBe(0);
  }
});
it('renders selected world pages below live labels, keeps history and releases on off/cleanup', () => {
  io.measure.mockImplementation(success);
  const idle: RegionalIdleBridge = { current: null, last: view },
    notify = vi.fn();
  const render = () =>
    hooks.render(() =>
      RegionalArtDecoration({ original: style, epoch: 1, idle, onStatus: notify }),
    );
  let tree = render();
  const count = selectArtPages(view).length;
  expect(io.measure).toHaveBeenCalledTimes(count);
  expect(elements(tree, (n) => n.type === 'ImageSource')).toHaveLength(count);
  for (const layer of elements(tree, (n) => n.type === 'Layer'))
    expect(layer.props.beforeId).toBe('live-label');
  idle.current?.({ ...view, zoom: 14.8 });
  tree = render();
  expect(elements(tree, (n) => n.type === 'ImageSource')).toHaveLength(
    selectArtPages({ ...view, zoom: 14.8 }).length,
  );
  idle.current?.({ ...view, zoom: 13.8 });
  expect(render()).toBe(null);
  idle.current?.(view);
  tree = render();
  expect(elements(tree, (n) => n.type === 'ImageSource')).toHaveLength(count);
  expect(io.measure).toHaveBeenCalledTimes(
    new Set([...selectArtPages(view), ...selectArtPages({ ...view, zoom: 14.8 })].map((p) => p.id))
      .size,
  );
  hooks.reset();
  expect(idle.current).toBe(null);
  expect(vi.getTimerCount()).toBe(0);
});
it('uses exactly geometry presentation underneath illustration and fits combined source/layer limits', () => {
  const binding = { sourceId: 'provider', sourceLayers: ['water', 'road', 'building', 'grass'] };
  const baseline = [
    { id: 'pinpop-theme-background-base', type: 'background' as const },
    { id: 'pinpop-theme-background-pattern', type: 'background' as const },
    { id: 'pinpop-theme-building-outline', type: 'line' as const },
    { id: 'pinpop-theme-railway-shadow', type: 'line' as const },
  ];
  expect(createRegionalRecipe(baseline, binding, 'illustrated', true, true)).toEqual(
    createRegionalRecipe(baseline, binding, 'geometry', false, false),
  );
  const added = createRegionalRecipe(baseline, binding, 'enhanced', true, true).filter(
    (l) => !baseline.some((b) => b.id === l.id),
  );
  expect(added.length + forestLayers().length + ART_BUDGET.layers).toBeLessThanOrEqual(37);
  expect(
    new Set(
      [...added, ...forestLayers().map((p) => p.layer)]
        .map((l) => l.source)
        .filter((s) => s && s !== 'provider'),
    ).size + ART_BUDGET.sources,
  ).toBeLessThanOrEqual(16);
});

it('retains one actual native measurement through timeout/off/epoch until settlement', () => {
  const history = createArtHistory(),
    pending: (() => void)[] = [];
  const measure = vi.fn((uri: string, ok: (w: number, h: number) => void) =>
    pending.push(() => success(uri, ok)),
  );
  const publish = vi.fn();
  const make = () =>
    createArtLoader({
      history,
      resolve: Image.resolveAssetSource,
      measure,
      pages: publish,
      status: vi.fn(),
    });
  let loader = make();
  loader.update(view);
  expect(measure).toHaveBeenCalledTimes(1);
  loader.update({ ...view, zoom: 13 });
  loader.update(view);
  expect(measure).toHaveBeenCalledTimes(1);
  loader.dispose();
  expect(history.probe.listeners.size).toBe(0);
  loader = make();
  loader.update(view);
  vi.advanceTimersByTime(3001);
  expect(measure).toHaveBeenCalledTimes(1);
  expect(publish).not.toHaveBeenCalled();
  // The actual stale completion only releases the shared slot; it cannot publish old art.
  pending.shift()!();
  expect(measure).toHaveBeenCalledTimes(1);
  // Timeout remains failed until the explicit retry clears its history.
  history.failed.clear();
  loader.update(view);
  expect(measure).toHaveBeenCalledTimes(2);
  expect(publish).not.toHaveBeenCalled();
  // Timeout retires this batch but leaves its uncancellable native measurement charged.
  vi.advanceTimersByTime(3001);
  expect(measure).toHaveBeenCalledTimes(2);
  loader.dispose();
  expect(history.probe.listeners.size).toBe(0);
  pending.shift()!();
  expect(history.probe.id).toBe(null);
  expect(vi.getTimerCount()).toBe(0);
});
it.each([false, true])('reports a hung probe as fallback, including retired loader: %s', (retire) => {
  const history = createArtHistory(), publish = vi.fn(), status = vi.fn();
  let settle!: () => void;
  const measure = vi.fn((uri: string, ok: (w: number, h: number) => void) => {
    settle = () => success(uri, ok);
  });
  const make = () => createArtLoader({
    history, resolve: Image.resolveAssetSource, measure, pages: publish, status,
  });
  let loader = make();
  loader.update(view);
  if (retire) { loader.dispose(); loader = make(); loader.update(view); }
  vi.advanceTimersByTime(3001);
  expect(status).toHaveBeenLastCalledWith('fallback');
  expect(publish).not.toHaveBeenCalled();
  expect(history.probe.id).not.toBeNull();
  for (let i = 0; i < 10; i++) loader.update(view);
  expect(measure).toHaveBeenCalledTimes(1);
  loader.dispose();
  // A new decoration cannot release an uncancellable native allocation.
  loader = make(); loader.update(view);
  expect(status).toHaveBeenLastCalledWith('fallback');
  expect(measure).toHaveBeenCalledTimes(1);
  loader.dispose();
  settle();
  expect(history.probe.id).toBeNull();
  expect(publish).not.toHaveBeenCalled();
  // Settlement releases memory, not the failure latch. Only explicit retry
  // clears the failed IDs before a fresh batch can succeed.
  loader = make(); loader.update(view);
  expect(status).toHaveBeenLastCalledWith('fallback');
  expect(measure).toHaveBeenCalledTimes(1);
  loader.dispose();
  history.failed.clear();
  measure.mockImplementation(success);
  loader = make(); loader.update(view);
  expect(status).toHaveBeenLastCalledWith('mounted');
  expect(artWithinBudget(publish.mock.calls.at(-1)![0])).toBe(true);
  loader.dispose();
  expect(vi.getTimerCount()).toBe(0);
});
it('holds a fully ready viewport until a retired native probe releases its memory', () => {
  const history = createArtHistory();
  const next = { zoom: 18, bounds: [127.0348, 37.54694728314701, 127.0408, 37.55094728314702] } as ArtView;
  const selected = selectArtPages(next);
  const foreign = ART_MANIFEST.entries.find((p) => p.role === 'detail' && !selected.some((s) => s.id === p.id))!;
  expect(artWithinBudget([...selected, foreign])).toBe(false);
  for (const page of ART_MANIFEST.entries) if (page.id !== foreign.id) history.ready.add(page.id);
  let finish!: () => void;
  const measure = vi.fn((uri: string, ok: (w: number, h: number) => void) => { finish = () => success(uri, ok); });
  const old = createArtLoader({ history, resolve: Image.resolveAssetSource, measure, pages: vi.fn(), status: vi.fn() });
  old.update({ zoom: 16, bounds: foreign.bounds } as ArtView);
  expect(history.probe.id).toBe(foreign.id);
  old.dispose();
  const publish = vi.fn();
  const current = createArtLoader({ history, resolve: Image.resolveAssetSource, measure, pages: publish, status: vi.fn() });
  current.update(next);
  expect(publish).not.toHaveBeenCalled();
  expect(measure).toHaveBeenCalledTimes(1);
  finish();
  expect(history.probe.id).toBe(null);
  expect(publish).toHaveBeenCalledTimes(1);
  expect(artWithinBudget(publish.mock.calls[0]![0])).toBe(true);
  current.dispose();
});
it('keeps native sources stable and reinstalls ordered layers with fresh IDs when selection changes', () => {
  io.measure.mockImplementation(success);
  const idle: RegionalIdleBridge = { current: null, last: view };
  const render = () =>
    hooks.render(() => RegionalArtDecoration({ original: style, epoch: 1, idle }));
  const firstTree = render();
  const initial = elements(firstTree, (n) => n.type === 'ImageSource');
  const initialLayers = elements(firstTree, (n) => n.type === 'Layer');
  expect(initial.at(-1)!.props.id).toContain('focus');
  idle.current?.({ ...view, bounds: [127.037, 37.544, 127.043, 37.548] });
  const movedTree = render();
  const moved = elements(movedTree, (n) => n.type === 'ImageSource');
  expect(moved[0]!.props.id).toContain('overview');
  expect(moved.at(-1)!.props.id).toContain('focus');
  for (const n of moved) {
    const previous = initial.find((p) => p.props.id === n.props.id);
    if (previous) expect((n as ReactElement).key).toBe((previous as ReactElement).key);
  }
  for (const layer of elements(movedTree, (n) => n.type === 'Layer'))
    expect(initialLayers.some((p) => p.props.id === layer.props.id)).toBe(false);
  idle.current?.({ ...view, bounds: [127.037, 37.544, 127.043, 37.548] });
  expect(
    elements(render(), (n) => n.type === 'ImageSource').map((n) => (n as ReactElement).key),
  ).toEqual(moved.map((n) => (n as ReactElement).key));
});

it('upgrades after releasing coarse textures instead of getting stuck at the coarse LOD', () => {
  const publish = vi.fn(),
    status = vi.fn();
  const loader = createArtLoader({
    history: createArtHistory(),
    resolve: Image.resolveAssetSource,
    measure: success,
    pages: publish,
    status,
  });
  const settle = () => {
    let consumed = 0;
    while (consumed < publish.mock.calls.length) {
      expect(consumed).toBeLessThan(12);
      loader.commit(publish.mock.calls[consumed++]![0]);
    }
  };
  let fixture: { a: ArtView; b: ArtView } | undefined;
  for (const x of [127.038, 127.042, 127.046, 127.05])
    for (const y of [37.541, 37.544, 37.547])
      for (const dx of [0.002, 0.003, 0.004])
        for (const dy of [0.002, 0.003, 0.004]) {
          const bounds: [number, number, number, number] = [x - dx, y - dy, x + dx, y + dy];
          const a = { zoom: 14.8, bounds },
            b = { zoom: 16.8, bounds };
          const held = selectArtPages(a),
            desired = selectArtPages(b);
          if (
            held.some((p) => p.role === 'middle') &&
            desired.some((p) => p.role === 'detail') &&
            artSelectionKey(selectArtPages(b, new Set(), held)) === artSelectionKey(held)
          )
            fixture = { a, b };
        }
  expect(fixture).toBeDefined();
  const { a, b } = fixture!;
  loader.update(a);
  settle();
  const old = publish.mock.calls.at(-1)![0] as ArtPage[];
  expect(old.some((p) => p.role === 'middle')).toBe(true);
  publish.mockClear();
  loader.update(b);
  settle();
  const last = publish.mock.calls.at(-1)![0] as ArtPage[];
  expect(last.map((p) => p.id)).toEqual(selectArtPages(b).map((p) => p.id));
  expect(last.some((p) => p.role === 'detail')).toBe(true);
  expect(
    publish.mock.calls.some(([pages]) => pages.every((p: ArtPage) => p.role === 'overview')),
  ).toBe(true);
  expect(status).not.toHaveBeenCalledWith('fallback');
  expect(artWithinBudget(last)).toBe(true);
  loader.dispose();
});
