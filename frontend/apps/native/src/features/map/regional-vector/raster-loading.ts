import {
  ART_CACHE_BYTES,
  ART_ORIGIN,
  ART_MIN_ZOOM,
  validateRelease,
  validateTileJSON,
  type ArtHistory,
  type ArtStatus,
  type ArtReason,
  type ArtView,
  type RasterPack,
} from './raster-pack';
import { artRegionCandidates, type ArtRegion } from './regions';
import type { ArtPreview } from './art-preview';

export interface RasterIO {
  fetch: typeof fetch;
  digest: (text: string) => Promise<string>;
  cache: (bytes: number) => Promise<void>;
  preview?: ArtPreview | null;
}
// Global ambient cache initialization is shared with provider resources. Its native
// promise cannot be cancelled: retain the slot until settlement, including timeout.
let cacheReady = false;
let cachePending: Promise<void> | null = null;
let observers = new WeakMap<ArtHistory, Promise<void>>();
export function resetRasterCacheForTests() {
  cacheReady = false;
  cachePending = null;
  observers = new WeakMap();
}
async function cache(io: RasterIO, history: ArtHistory, signal: AbortSignal) {
  if (cacheReady) return;
  if (!cachePending) {
    cachePending = Promise.resolve()
      .then(() => io.cache(ART_CACHE_BYTES))
      .then(() => {
        cacheReady = true;
      });
    const pending = cachePending;
    void pending
      .finally(() => {
        if (cachePending === pending) cachePending = null;
      })
      .catch(() => {});
  }
  const pending = cachePending;
  if (observers.get(history) !== pending) {
    observers.set(history, pending);
    history.probe.id = 'ambient-cache';
    history.probe.timedOut = false;
    void pending.finally(() => {
      if (observers.get(history) !== pending) return;
      observers.delete(history);
      history.probe.id = null;
      history.probe.timedOut = false;
      for (const listener of [...history.probe.listeners]) listener();
    }).catch(() => {});
  }
  await new Promise<void>((resolve, reject) => {
    const end = (error?: Error) => {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
      error ? reject(error) : resolve();
    };
    const abort = () => end(new Error('cancelled'));
    const timer = setTimeout(() => {
      history.probe.timedOut = true;
      end(new Error('ART_CACHE_UNAVAILABLE'));
    }, 3000);
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    void pending.then(
      () => end(),
      () => end(new Error('ART_CACHE_UNAVAILABLE')),
    );
  });
}
async function metadata(io: RasterIO, signal: AbortSignal, region: ArtRegion): Promise<RasterPack> {
  const origin = io.preview?.origin ?? ART_ORIGIN;
  const read = async (path: string) => {
    if (signal.aborted) throw new Error('cancelled');
    let response: Response;
    try {
      response = await io.fetch(origin + path, {
        signal,
        credentials: 'omit',
        redirect: 'error',
        cache: 'no-store',
      });
    } catch {
      throw new Error('ART_RELEASE_UNAVAILABLE');
    }
    if (!response.ok || (response.url && response.url !== origin + path))
      throw new Error('ART_RELEASE_UNAVAILABLE');
    const declared = response.headers.get('content-length');
    if (declared && (!/^\d+$/.test(declared) || Number(declared) > 16384))
      throw new Error('ART_RELEASE_INVALID');
    // RN fetch buffers text; reject above the closed encoded body budget before
    // JSON/digest. No decoded tiles or metadata files are retained.
    let raw: string;
    try {
      raw = await response.text();
    } catch {
      throw new Error('ART_RELEASE_UNAVAILABLE');
    }
    let bytes = 0;
    for (const c of raw) {
      const n = c.codePointAt(0)!;
      bytes += n < 128 ? 1 : n < 2048 ? 2 : n < 65536 ? 3 : 4;
    }
    if (bytes > 16384) throw new Error('ART_RELEASE_INVALID');
    if (signal.aborted) throw new Error('cancelled');
    return raw;
  };
  const release = validateRelease(JSON.parse(await read(region.release)), region);
  const part = async (role: 'base' | 'focus', ref: { path: string; sha256: string }) => {
    const raw = await read(ref.path);
    if ((await io.digest(raw)) !== ref.sha256) throw new Error('ART_RELEASE_INVALID');
    return validateTileJSON(JSON.parse(raw), release.revision, role, region);
  };
  const base = await part('base', release.base);
  const focus = release.focus ? await part('focus', release.focus) : undefined;
  if (signal.aborted) throw new Error('cancelled');
  // Validate production bytes/digests/templates first. Only final source props use LAN.
  const present = (config: typeof base) => !io.preview ? config : {
    ...config, tiles: config.tiles.map((url) => origin + url.slice(ART_ORIGIN.length)),
  };
  return { region: region.id, revision: release.revision, base: present(base),
    ...(focus ? { focus: present(focus) } : {}) };
}
export function createRasterLoader(options: {
  history: ArtHistory;
  io: RasterIO;
  pack: (pack: RasterPack | null) => void;
  status: (status: ArtStatus, region?: ArtRegion) => void;
  readonly regions?: readonly ArtRegion[];
  readonly minimumZoom?: number;
}) {
  let generation = 0,
    disposed = false,
    controller: AbortController | null = null;
  let preparing = false,
    visible = false;
  let active = '';
  const history = options.history;
  const prepared = (region: ArtRegion) => !history.failed.has(region.id) &&
    history.ready.has(region.id) ? history.packs.get(region.id) : undefined;
  const mount = (region: ArtRegion, pack: RasterPack) => {
    options.pack(pack);
    options.status('mounted', region);
  };
  const fail = (region: ArtRegion, error: unknown) => {
    const message = error instanceof Error ? error.message : '';
    history.reason = (
      ['ART_CACHE_UNAVAILABLE', 'ART_RELEASE_INVALID', 'ART_RELEASE_UNAVAILABLE'].includes(message)
        ? message : 'ART_RELEASE_INVALID'
    ) as ArtReason;
    history.reasons.set(region.id, history.reason);
    history.failed.add(region.id);
  };
  const cancel = () => {
    generation++;
    controller?.abort();
    controller = null;
    preparing = false;
  };
  return {
    update(view?: ArtView) {
      if (disposed) return;
      const candidates = view && Number.isFinite(view.zoom) && view.zoom >= (options.minimumZoom ?? ART_MIN_ZOOM)
        ? artRegionCandidates(view.bounds, options.regions ? [...options.regions] : undefined) : [];
      const next = candidates.map((region) => region.id).join('|');
      if (next !== active) { cancel(); options.pack(null); }
      active = next;
      visible = candidates.length > 0;
      if (!visible) {
        cancel();
        options.pack(null);
        options.status('off');
        return;
      }
      const region = candidates.find((r) => !history.failed.has(r.id));
      if (!region) {
        options.pack(null);
        options.status('fallback', candidates[0]);
        return;
      }
      const ready = prepared(region);
      if (ready) {
        mount(region, ready);
        return;
      }
      if (preparing) return;
      preparing = true;
      const token = ++generation;
      const current = new AbortController();
      controller = current;
      const cachedFallback = candidates.find((r) => prepared(r));
      if (cachedFallback) mount(cachedFallback, prepared(cachedFallback)!);
      else options.status('preparing', region);
      const currentCycle = () => !current.signal.aborted && !disposed && token === generation && visible;
      const fallback = () => {
        const cached = candidates.find((r) => prepared(r));
        if (cached) mount(cached, prepared(cached)!);
        else { options.pack(null); options.status('fallback', candidates[0]); }
      };
      let attempting = region;
      let deadlineExpired = false;
      void (async () => {
        const deadline = new AbortController();
        const abort = () => deadline.abort();
        current.signal.addEventListener('abort', abort, { once: true });
        if (current.signal.aborted) abort();
        let timer: ReturnType<typeof setTimeout> | undefined;
        try {
          const result = await Promise.race([
            new Promise<never>((_, reject) => {
              timer = setTimeout(() => {
                deadlineExpired = true;
                deadline.abort();
                reject(new Error('ART_RELEASE_UNAVAILABLE'));
              }, 8000);
            }),
            (async () => {
              await cache(options.io, history, deadline.signal);
              for (const candidate of candidates) {
                if (!currentCycle() || deadline.signal.aborted) return null;
                if (history.failed.has(candidate.id)) continue;
                attempting = candidate;
                const cached = prepared(candidate);
                if (cached) return { region: candidate, pack: cached };
                try {
                  const pack = await metadata(options.io, deadline.signal, candidate);
                  return { region: candidate, pack };
                } catch (error) {
                  if (!currentCycle() || deadline.signal.aborted) return null;
                  fail(candidate, error);
                }
              }
              return null;
            })(),
          ]);
          if (!currentCycle()) return;
          if (!result) { fallback(); return; }
          history.packs.set(result.region.id, result.pack);
          history.ready.add(result.region.id);
          history.reason = undefined;
          history.reasons.delete(result.region.id);
          mount(result.region, result.pack);
        } finally {
          if (timer) clearTimeout(timer);
          current.signal.removeEventListener('abort', abort);
        }
      })()
        .catch((error: unknown) => {
          if (!currentCycle()) return;
          fail(attempting, error);
          if (deadlineExpired) {
            for (const candidate of candidates) {
              if (!history.failed.has(candidate.id) && !prepared(candidate)) fail(candidate, error);
            }
          }
          fallback();
        })
        .finally(() => {
          if (token === generation) {
            preparing = false;
            controller = null;
          }
        });
    },
    dispose() {
      disposed = true;
      cancel();
    },
  };
}
