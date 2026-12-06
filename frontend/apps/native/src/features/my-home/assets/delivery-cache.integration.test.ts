import { beforeAll, describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { Buffer } from 'node:buffer';
import { readFile } from 'node:fs/promises';
import { createServer, type Server } from 'node:http';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  MyHomeArtworkCache,
  type ArtworkPorts,
  type ArtworkStore,
  type ArtworkResponse,
} from './delivery-cache';
import {
  MY_HOME_RELEASE,
  MANIFEST_LIMIT,
  readDeliveryManifest,
  assetRecord,
} from './delivery-manifest';
import type { MyHomeAssetConfig } from './delivery-config';

const repository = fileURLToPath(new URL('../../../../../../../', import.meta.url));
const toolManifest = new URL('scripts/my-home-assets/manifest.mjs', `file://${repository}/`).href;
const delivery = resolve(repository, 'frontend/apps/native/assets/my-home/delivery');
const config: MyHomeAssetConfig = { mode: 'local', origin: 'http://127.0.0.1:8787' };
const sha256 = async (bytes: Uint8Array) => createHash('sha256').update(bytes).digest('hex');
let manifestBytes: Uint8Array;
const objects = new Map<string, Uint8Array>();
let imageDimensions: (bytes: Uint8Array) => { width: number; height: number };
class MemoryFiles implements ArtworkStore {
  readonly files = new Map<string, Uint8Array>();
  readonly times = new Map<string, number>();
  readonly promoted: string[] = [];
  maxBytes = 0;
  failWrites = false;
  async read(path: string, limit: number) {
    const value = this.files.get(path);
    if (!value) return null;
    if (value.byteLength > limit) throw new Error('bounded read');
    return value.slice();
  }
  async begin(path: string) {
    if (this.failWrites) throw new Error('disk full');
    this.files.set(path, new Uint8Array());
    let closed = false;
    return {
      append: async (bytes: Uint8Array) => {
        if (closed || this.failWrites) throw new Error('disk full');
        const old = this.files.get(path)!;
        const next = new Uint8Array(old.length + bytes.length);
        next.set(old);
        next.set(bytes, old.length);
        this.files.set(path, next);
        this.maxBytes = Math.max(
          this.maxBytes,
          [...this.files.values()].reduce((n, b) => n + b.length, 0),
        );
      },
      close: async () => {
        closed = true;
      },
    };
  }
  async promote(part: string, path: string) {
    this.files.set(path, this.files.get(part)!);
    this.files.delete(part);
    this.promoted.push(path);
  }
  async remove(path: string) {
    this.files.delete(path);
  }
  async entries() {
    return [...this.files].map(([path, bytes]) => ({
      path,
      bytes: bytes.length,
      touched: this.times.get(path) ?? 0,
    }));
  }
  async touch(path: string, now: number) {
    this.times.set(path, now);
  }
  uri(path: string) {
    return `file:///public-artwork/${path}`;
  }
  path(uri: string) {
    return uri.slice('file:///public-artwork/'.length);
  }
}
function fixture(overrides: Partial<ArtworkPorts> = {}) {
  const store = new MemoryFiles();
  const calls: { url: string; init: Parameters<ArtworkPorts['fetch']>[1] }[] = [];
  let offline = false,
    peak = 0,
    active = 0,
    clock = 0;
  const ports: ArtworkPorts = {
    store,
    sha256,
    now: () => ++clock,
    dimensions: async (uri) => {
      const bytes = store.files.get(store.path(uri));
      if (!bytes) throw new Error('purged');
      return imageDimensions(bytes);
    },
    fetch: async (url, init) => {
      calls.push({ url, init });
      if (offline) throw new Error('offline');
      const path = new URL(url).pathname,
        bytes = objects.get(path);
      active++;
      peak = Math.max(peak, active);
      let ended = false;
      const end = () => {
        if (!ended) {
          ended = true;
          active--;
        }
      };
      let sent = false;
      return {
        status: bytes ? 200 : 404,
        url,
        redirected: false,
        headers: new Headers({
          'content-type': path.endsWith('manifest.json') ? 'application/json' : 'image/webp',
          'content-length': String(bytes?.length ?? 0),
        }),
        body: new ReadableStream<Uint8Array>({
          pull: async (controller) => {
            await new Promise((resolve) => setTimeout(resolve, 2));
            if (init.signal.aborted) {
              end();
              controller.error(new Error('aborted'));
              return;
            }
            if (!sent && bytes) {
              sent = true;
              controller.enqueue(bytes);
            } else {
              end();
              controller.close();
            }
          },
          cancel: end,
        }),
      };
    },
    ...overrides,
  };
  return {
    store,
    ports,
    calls,
    offline: () => {
      offline = true;
    },
    peak: () => peak,
    cache: (options?: { budget?: number; deadlineMs?: number }, cfg = config) =>
      new MyHomeArtworkCache(cfg, ports, options),
  };
}
let sources: Map<string, string>;
let v3ManifestBytes: Uint8Array;
/** No release package: the runtime manifest and each key map straight to the committed source bytes. */
beforeAll(async () => {
  const { webpDimensions } = await import(toolManifest);
  imageDimensions = (bytes) => {
    const [width, height] = webpDimensions(Buffer.from(bytes));
    return { width, height };
  };
  manifestBytes = await readFile(resolve(delivery, MY_HOME_RELEASE.releaseId, 'manifest.json'));
  v3ManifestBytes = await readFile(resolve(delivery, 'my-home-v3-r1', 'manifest.json'));
  expect(await sha256(manifestBytes)).toBe(MY_HOME_RELEASE.manifestSha256);
  const provenance = JSON.parse(
    await readFile(resolve(delivery, MY_HOME_RELEASE.releaseId, 'provenance.json'), 'utf8'),
  ) as { images: { id: string; scale: number; file: string }[]; reused: { id: string; scale: number; file: string }[] };
  sources = new Map([...provenance.images, ...provenance.reused].map((s) => [`${s.id}@${s.scale}`, s.file]));
  objects.set(`/my-home/${MY_HOME_RELEASE.releaseId}/manifest.json`, manifestBytes);
  for (const record of readDeliveryManifest(manifestBytes).assets)
    objects.set(
      `/my-home/${MY_HOME_RELEASE.releaseId}/${record.key}`,
      await readFile(resolve(repository, sources.get(`${record.id}@${record.scale}`)!)),
    );
});
/** Read-only loopback HTTP over the prepared objects; `corrupt` rewrites one image's bytes. */
async function serve(corrupt?: string) {
  const server: Server = createServer((request, response) => {
    const bytes = request.method === 'GET' ? objects.get(request.url ?? '') : undefined;
    if (!bytes) {
      response.writeHead(404, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
      response.end('{}');
      return;
    }
    const body = corrupt && request.url!.endsWith(`/${corrupt}`) ? Uint8Array.from(bytes, (b, i) => (i === 64 ? b ^ 0xff : b)) : bytes;
    response.writeHead(200, {
      'Content-Type': request.url!.endsWith('/manifest.json') ? 'application/json' : 'image/webp',
      'Content-Length': body.length,
      'Cache-Control': 'public,max-age=31536000,immutable',
      'X-Content-Type-Options': 'nosniff',
    });
    response.end(body);
  });
  await new Promise<void>((done) => server.listen(0, '127.0.0.1', done));
  return {
    origin: `http://127.0.0.1:${(server.address() as { port: number }).port}`,
    close: () => new Promise<void>((done) => { server.closeAllConnections(); server.close(() => done()); }),
  };
}

describe('production bounded artwork downloader with the actual 351-image v4 release', () => {
  it('serves the v4 manifest and committed source bytes over loopback and returns only hash-verified file sources', async () => {
    expect(objects.size).toBe(352);
    const server = await serve();
    try {
      const f = fixture({ fetch: (url, init) => fetch(url, init) });
      const cache = f.cache(undefined, { mode: 'local', origin: server.origin });
      const images = await Promise.all([
        cache.acquire('avatar.cookie-patches.clover-frog', 2),
        cache.acquire('theme.cozy.hero', 1),
        cache.acquire('avatar.acorn.honey-bee', 2),
        cache.acquire('outfit.honey-bee.thumbnail', 1),
      ]);
      expect(images.map((image) => [image.record.width, image.record.height])).toEqual([
        [1024, 1024],
        [863, 1823],
        [1024, 1024],
        [128, 128],
      ]);
      expect(sources.get('avatar.acorn.honey-bee@2')).toBe(
        'frontend/apps/native/assets/my-home/delivery/my-home-v4-r1/images/runtime/avatar.acorn.honey-bee@2x.webp');
      for (const image of images) {
        expect(image.uri).toMatch(/^file:\/\//);
        expect(image.uri).not.toContain(server.origin);
        expect(await sha256(f.store.files.get(f.store.path(image.uri))!)).toBe(image.record.sha256);
        image.release();
      }
      expect([...f.store.files.keys()].some((path) => path.endsWith('.part'))).toBe(false);
    } finally {
      await server.close();
    }
  });
  it('blocks a corrupted new-outfit image on an empty cache without promoting or retrying it', async () => {
    const record = assetRecord('avatar.acorn.honey-bee', 1);
    const server = await serve(record.key.split('/').at(-1));
    try {
      const requested: string[] = [];
      const f = fixture({ fetch: (url, init) => { requested.push(url); return fetch(url, init); } });
      expect(f.store.files.size).toBe(0);
      const cache = f.cache(undefined, { mode: 'local', origin: server.origin });
      await expect(cache.acquire('avatar.acorn.honey-bee', 1)).rejects.toMatchObject({ reason: 'hash' });
      expect(requested.filter((url) => url.endsWith(record.key))).toHaveLength(1);
      expect(f.store.promoted.some((path) => path.includes('avatar.acorn.honey-bee'))).toBe(false);
      expect([...f.store.files.keys()].some((path) => path.endsWith('.part'))).toBe(false);
      const healthy = await cache.acquire('avatar.acorn.peach-mochi', 1);
      expect(await sha256(f.store.files.get(f.store.path(healthy.uri))!)).toBe(healthy.record.sha256);
      healthy.release();
    } finally {
      await server.close();
    }
  });
  it('limits manifest plus images to two requests, deduplicates in-flight bytes and never sends credentials', async () => {
    const f = fixture(),
      cache = f.cache();
    const images = await Promise.all(
      ['clover-frog', 'forest-mushroom', 'butter-chick', 'clover-frog'].map((outfit) =>
        cache.acquire(`avatar.acorn.${outfit}`, 1),
      ),
    );
    expect(f.peak()).toBe(2);
    expect(f.calls).toHaveLength(4);
    for (const call of f.calls)
      expect(call.init).toMatchObject({
        redirect: 'error',
        credentials: 'omit',
        cache: 'no-store',
      });
    expect(images[0]!.uri).toBe(images[3]!.uri);
    const release = images[0]!.retain();
    images.forEach((file) => file.release());
    release();
    release();
    expect(f.store.promoted).toHaveLength(4);
  });
  it('revalidates warm bytes offline and isolates local origins and CDN namespaces', async () => {
    const f = fixture();
    const first = await f.cache().acquire('avatar.starry-night.butter-chick', 1);
    first.release();
    f.offline();
    const warm = await f.cache().acquire('avatar.starry-night.butter-chick', 1);
    expect(warm.uri).toBe(first.uri);
    warm.release();
    expect(f.calls).toHaveLength(2);
    await expect(
      f
        .cache(undefined, { mode: 'local', origin: 'http://127.0.0.1:8788' })
        .acquire('avatar.starry-night.butter-chick', 1),
    ).rejects.toThrow();
    await expect(
      f
        .cache(undefined, { mode: 'cdn', origin: 'https://d123.cloudfront.net' })
        .acquire('avatar.starry-night.butter-chick', 1),
    ).rejects.toThrow();
    expect(f.store.files.size).toBe(2);
  });
  it('treats corrupt cache and OS purge as misses and cleans orphan .part files on startup', async () => {
    const f = fixture();
    f.store.files.set('old/orphan.part', new Uint8Array(9));
    const cache = f.cache();
    const first = await cache.acquire('avatar.milk-cream.forest-mushroom', 1);
    first.release();
    expect(f.store.files.has('old/orphan.part')).toBe(false);
    f.store.files.set(f.store.path(first.uri), new Uint8Array(first.record.bytes));
    const repaired = await cache.acquire(first.record.id, 1);
    repaired.release();
    expect(f.calls).toHaveLength(3);
    f.store.files.delete(f.store.path(first.uri));
    const purged = await cache.acquire(first.record.id, 1);
    purged.release();
    expect(f.calls).toHaveLength(4);
    expect(await sha256(f.store.files.get(f.store.path(first.uri))!)).toBe(first.record.sha256);
  });
  it.each(['status', 'mime', 'hash', 'size', 'redirect', 'dimensions', 'storage'] as const)(
    'does not promote a %s failure or automatically retry it',
    async (reason) => {
      const f = fixture();
      const original = f.ports.fetch.bind(f.ports);
      f.ports.fetch = async (url, init) => {
        const response = await original(url, init);
        if (url.endsWith('manifest.json')) return response;
        if (reason === 'status') return { ...response, status: 404 };
        if (reason === 'redirect')
          return { ...response, redirected: true, url: 'https://outside.invalid/asset' };
        if (reason === 'mime')
          return { ...response, headers: new Headers({ 'content-type': 'text/html' }) };
        if (reason === 'hash' || reason === 'size') {
          const record = assetRecord('avatar.acorn.clover-frog', 1);
          return {
            ...response,
            headers: new Headers({ 'content-type': 'image/webp' }),
            body: new ReadableStream({
              start(controller) {
                controller.enqueue(new Uint8Array(record.bytes + (reason === 'size' ? 1 : 0)));
                controller.close();
              },
            }),
          };
        }
        return response;
      };
      if (reason === 'dimensions') f.ports.dimensions = async () => ({ width: 512, height: 511 });
      // Consume/verify the manifest first so the failure is exactly one image request.
      const cache = f.cache();
      if (reason === 'storage') {
        const warm = await cache.acquire('body.acorn.thumbnail', 1);
        warm.release();
        f.store.failWrites = true;
      }
      await expect(cache.acquire('avatar.acorn.clover-frog', 1)).rejects.toThrow();
      expect(f.calls.filter((c) => c.url.includes('avatar.acorn.clover-frog'))).toHaveLength(1);
      expect(f.store.promoted.some((path) => path.includes('avatar.acorn.clover-frog'))).toBe(
        false,
      );
      expect([...f.store.files.keys()].some((path) => path.endsWith('.part'))).toBe(false);
    },
  );
  it('aborts at the request deadline without retry and allows explicit retry', async () => {
    const f = fixture();
    const original = f.ports.fetch.bind(f.ports);
    let stalled = true;
    f.ports.fetch = async (url, init) => {
      if (!stalled) return original(url, init);
      f.calls.push({ url, init });
      return new Promise<ArtworkResponse>((_, reject) =>
        init.signal.addEventListener('abort', () => reject(new Error('aborted')), { once: true }),
      );
    };
    const cache = f.cache({ deadlineMs: 20 });
    await expect(cache.acquire('avatar.acorn.clover-frog', 1)).rejects.toMatchObject({
      reason: 'timeout',
    });
    expect(f.calls).toHaveLength(1);
    expect(f.calls[0]!.init.signal.aborted).toBe(true);
    stalled = false;
    const recovered = await cache.acquire('avatar.acorn.clover-frog', 1);
    recovered.release();
    expect(f.calls).toHaveLength(3);
  });
  it('reserves concurrent .part bytes within the disk budget and preserves current/next leases', async () => {
    const f = fixture(),
      budget = MANIFEST_LIMIT + 3 * 60_000;
    const cache = f.cache({ budget });
    const first = await cache.acquire('avatar.acorn.clover-frog', 1);
    const releaseGpu = first.retain();
    first.release();
    const others = await Promise.all(
      ['forest-mushroom', 'butter-chick', 'none', 'honey-bear'].map((outfit) =>
        cache.acquire(`avatar.acorn.${outfit}`, 1),
      ),
    );
    expect(f.store.files.has(f.store.path(first.uri))).toBe(true);
    expect(f.store.maxBytes).toBeLessThanOrEqual(budget);
    expect(
      (await f.store.entries()).reduce((sum, entry) => sum + entry.bytes, 0),
    ).toBeLessThanOrEqual(budget);
    others.forEach((file) => file.release());
    releaseGpu();
  });
  it('strictly rejects mixed versions and a missing, duplicate, extra, re-keyed or altered v4 record', async () => {
    type Record = ReturnType<typeof readDeliveryManifest>['assets'][number] & { [key: string]: unknown };
    const parsed = () => JSON.parse(new TextDecoder().decode(manifestBytes)) as {
      [key: string]: unknown; assets: Record[];
    };
    const encode = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
    expect(readDeliveryManifest(encode(parsed())).assets).toHaveLength(351);
    const honey = (m: ReturnType<typeof parsed>) => m.assets.findIndex((r) => r.id === 'avatar.acorn.honey-bee' && r.scale === 1);
    const cases: ((m: ReturnType<typeof parsed>) => void)[] = [
      (m) => { m['catalogVersion'] = 'my-home-v3'; },
      (m) => { m['releaseId'] = 'my-home-v3-r1'; },
      (m) => { m['geometryVersion'] = 'squirrel-motion-v2'; },
      (m) => { m['schemaVersion'] = 'pinpop-my-home-assets.v2'; },
      (m) => { m.assets.splice(honey(m), 1); },
      (m) => { m.assets[0] = { ...m.assets[honey(m)]! }; },
      (m) => { m.assets.push({ ...m.assets[honey(m)]! }); },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, key: m.assets[0]!.key }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, key: m.assets[honey(m)]!.key.replace('honey-bee', 'peach-mochi') }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, sha256: m.assets[0]!.sha256 }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, bytes: m.assets[honey(m)]!.bytes + 1 }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, scale: 2 }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, mime: 'image/png' as never }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, url: 'https://outside.invalid/a.webp' }; },
      (m) => { m.assets[honey(m)] = { ...m.assets[honey(m)]!, id: 'avatar.acorn.future-outfit' }; },
      (m) => { m['assets'] = m.assets.filter((r) => !r.id.startsWith('outfit.') || !r.id.endsWith('.thumbnail')); },
    ];
    for (const mutate of cases) {
      const value = parsed();
      mutate(value);
      expect(() => readDeliveryManifest(encode(value))).toThrow();
    }
    // The preserved v3-r1 runtime manifest is a different release and is never accepted by the v4 app.
    expect(() =>
      readDeliveryManifest(v3ManifestBytes),
    ).toThrow();
  });
  it('rejects a changed pin and strict duplicate/unknown/furniture inventory before an image is ready', async () => {
    expect(readDeliveryManifest(manifestBytes).assets).toHaveLength(351);
    for (const bytes of [
      new TextEncoder().encode('{"assets":[],"assets":[]}'),
      new Uint8Array(MANIFEST_LIMIT + 1),
      new TextEncoder().encode(
        new TextDecoder()
          .decode(manifestBytes)
          .replace('avatar.acorn.butter-chick', 'furniture.bed'),
      ),
    ])
      expect(() => readDeliveryManifest(bytes)).toThrow();
    const f = fixture({
      fetch: async (url) => ({
        status: 200,
        url,
        redirected: false,
        headers: new Headers({ 'content-type': 'application/json' }),
        body: new ReadableStream({
          start(c) {
            c.enqueue(new TextEncoder().encode('{}'));
            c.close();
          },
        }),
      }),
    });
    await expect(f.cache().acquire('avatar.acorn.clover-frog', 1)).rejects.toMatchObject({
      reason: 'hash',
    });
    expect(f.store.promoted).toHaveLength(0);
  });
});
