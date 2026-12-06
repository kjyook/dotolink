import type { MyHomeAssetConfig } from './delivery-config';
import {
  MY_HOME_RELEASE,
  MANIFEST_LIMIT,
  IMAGE_LIMIT,
  CACHE_LIMIT,
  assetRecord,
  assetFailure,
  MyHomeAssetFailure,
  readDeliveryManifest,
  type DeliveryRecord,
} from './delivery-manifest';

export interface ArtworkEntry {
  readonly path: string;
  readonly bytes: number;
  readonly touched: number;
}
export interface ArtworkStore {
  read(path: string, limit: number): Promise<Uint8Array | null>;
  begin(
    path: string,
  ): Promise<{ append(bytes: Uint8Array): Promise<void>; close(): Promise<void> }>;
  promote(part: string, path: string): Promise<void>;
  remove(path: string): Promise<void>;
  entries(): Promise<readonly ArtworkEntry[]>;
  touch(path: string, now: number): Promise<void>;
  uri(path: string): string;
}
export interface ArtworkResponse {
  readonly status: number;
  readonly url: string;
  readonly redirected: boolean;
  readonly headers: { get(name: string): string | null };
  readonly body: ReadableStream<Uint8Array> | null;
}
export interface ArtworkPorts {
  readonly store: ArtworkStore;
  fetch(
    url: string,
    init: {
      readonly signal: AbortSignal;
      readonly redirect: 'error';
      readonly credentials: 'omit';
      readonly cache: 'no-store';
    },
  ): Promise<ArtworkResponse>;
  sha256(bytes: Uint8Array): Promise<string>;
  dimensions(uri: string): Promise<{ readonly width: number; readonly height: number }>;
  now(): number;
}
export interface VerifiedArtwork {
  readonly uri: string;
  readonly key: string;
  readonly record: DeliveryRecord;
  /** Public byte lease, independent of account identity. Release after decoder/display commit. */
  release(): void;
  retain(): () => void;
}

/** Public bytes only. All consumers use this same bounded downloader and file cache. */
export class MyHomeArtworkCache {
  private active = 0;
  private readonly queue: (() => void)[] = [];
  private readonly leases = new Map<string, number>();
  private readonly reservations = new Map<string, number>();
  private readonly flights = new Map<string, Promise<void>>();
  private readonly verified = new Set<string>();
  private manifest: Promise<void> | null = null;
  private readonly initialize: Promise<string>;
  private pruning: Promise<void> = Promise.resolve();
  private sequence = 0;
  constructor(
    readonly config: MyHomeAssetConfig,
    private readonly ports: ArtworkPorts,
    private readonly options: { readonly budget?: number; readonly deadlineMs?: number } = {},
  ) {
    this.initialize = this.start();
    // Cache/storage failure is observed by acquire, never an unhandled startup rejection.
    void this.initialize.catch(() => undefined);
  }
  private async start() {
    const { store } = this.ports;
    for (const entry of await store.entries())
      if (entry.path.endsWith('.part')) await store.remove(entry.path);
    await this.prune();
    return `${MY_HOME_RELEASE.manifestSha256}/${
      this.config.mode === 'local'
        ? `local-${await this.ports.sha256(new TextEncoder().encode(this.config.origin))}`
        : 'cdn'
    }`;
  }
  private async slot() {
    if (this.active >= 2) await new Promise<void>((resolve) => this.queue.push(resolve));
    else this.active++;
    return () => {
      const next = this.queue.shift();
      if (next) next();
      else this.active--;
    };
  }
  private async request(
    path: string,
    relative: string,
    limit: number,
    mime: string,
    expectedBytes?: number,
  ) {
    const release = await this.slot();
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const deadline = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        controller.abort();
        reject(new MyHomeAssetFailure('timeout'));
      }, this.options.deadlineMs ?? 10_000);
    });
    const operation = (async () => {
      let writer: Awaited<ReturnType<ArtworkStore['begin']>> | undefined;
      let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
      try {
        const url = `${this.config.origin}/my-home/${MY_HOME_RELEASE.releaseId}/${relative}`;
        const response = await this.ports.fetch(url, {
          signal: controller.signal,
          redirect: 'error',
          credentials: 'omit',
          cache: 'no-store',
        });
        if (controller.signal.aborted) return assetFailure('timeout');
        if (
          response.redirected ||
          response.url !== url ||
          new URL(response.url).origin !== this.config.origin ||
          response.status !== 200
        )
          return assetFailure('status');
        if (response.headers.get('content-type') !== mime) return assetFailure('mime');
        const declared = response.headers.get('content-length');
        if (
          declared !== null &&
          (!/^[1-9][0-9]*$/.test(declared) ||
            Number(declared) > limit ||
            (expectedBytes !== undefined && Number(declared) !== expectedBytes))
        )
          return assetFailure('size');
        if (!response.body) return assetFailure('size');
        reader = response.body.getReader();
        writer = await this.ports.store.begin(path);
        let count = 0;
        while (true) {
          const chunk = await reader.read();
          if (controller.signal.aborted) return assetFailure('timeout');
          if (chunk.done) break;
          if (!(chunk.value instanceof Uint8Array) || chunk.value.byteLength > limit - count)
            return assetFailure('size');
          count += chunk.value.byteLength;
          await writer.append(chunk.value);
        }
        if (
          !count ||
          (expectedBytes !== undefined && count !== expectedBytes) ||
          (declared !== null && count !== Number(declared))
        )
          return assetFailure('size');
      } catch (error) {
        controller.abort();
        if (error instanceof MyHomeAssetFailure) throw error;
        return assetFailure('storage');
      } finally {
        if (reader) {
          try {
            await reader.cancel();
          } catch {
            /* The response may already be aborted. */
          }
          reader.releaseLock();
        }
        if (writer) await writer.close();
      }
    })().finally(() => {
      clearTimeout(timer!);
      release();
    });
    // A noncooperative adapter keeps its slot until it settles; late bytes cannot pass the abort fence.
    return Promise.race([operation, deadline]);
  }
  private lease(path: string) {
    this.leases.set(path, (this.leases.get(path) ?? 0) + 1);
  }
  private unlease(path: string) {
    const count = this.leases.get(path) ?? 0;
    if (count <= 1) this.leases.delete(path);
    else this.leases.set(path, count - 1);
  }
  private prune() {
    const task = this.pruning.then(async () => {
      const entries = await this.ports.store.entries();
      let total =
        entries.reduce((n, e) => n + (this.reservations.has(e.path) ? 0 : e.bytes), 0) +
        [...this.reservations.values()].reduce((n, bytes) => n + bytes, 0);
      const budget = this.options.budget ?? CACHE_LIMIT - 256 * 1024;
      for (const entry of [...entries].sort(
        (a, b) => a.touched - b.touched || a.path.localeCompare(b.path),
      )) {
        if (total <= budget) break;
        if (this.leases.has(entry.path) || this.reservations.has(entry.path)) continue;
        await this.ports.store.remove(entry.path);
        this.verified.delete(entry.path);
        total -= entry.bytes;
      }
      if (total > budget) return assetFailure('storage');
    });
    this.pruning = task.catch(() => undefined);
    return task;
  }
  private async manifestReady(namespace: string) {
    if (!this.manifest)
      this.manifest = this.loadManifest(namespace).catch((error) => {
        this.manifest = null;
        throw error;
      });
    return this.manifest;
  }
  private async loadManifest(namespace: string) {
    const path = `${namespace}/manifest.json`,
      part = `${path}.${++this.sequence}.part`;
    this.lease(path);
    this.lease(part);
    let installed = false;
    const validate = async (candidate: string) => {
      const bytes = await this.ports.store.read(candidate, MANIFEST_LIMIT);
      if (!bytes || (await this.ports.sha256(bytes)) !== MY_HOME_RELEASE.manifestSha256)
        return assetFailure('hash');
      readDeliveryManifest(bytes);
    };
    try {
      try {
        await validate(path);
        await this.ports.store.touch(path, this.ports.now());
        return;
      } catch {
        await this.ports.store.remove(path);
      }
      this.reservations.set(part, MANIFEST_LIMIT);
      await this.prune();
      await this.request(part, 'manifest.json', MANIFEST_LIMIT, 'application/json');
      await validate(part);
      await this.ports.store.promote(part, path);
      installed = true;
      this.reservations.delete(part);
      await this.ports.store.touch(path, this.ports.now());
      await this.prune();
    } catch (error) {
      if (installed) await this.ports.store.remove(path);
      throw error;
    } finally {
      this.reservations.delete(part);
      this.unlease(path);
      this.unlease(part);
      await this.ports.store.remove(part);
    }
  }
  private async validate(path: string, record: DeliveryRecord) {
    const bytes = await this.ports.store.read(path, IMAGE_LIMIT);
    if (!bytes || bytes.byteLength !== record.bytes) return assetFailure('size');
    if ((await this.ports.sha256(bytes)) !== record.sha256) return assetFailure('hash');
    const size = await this.ports.dimensions(this.ports.store.uri(path));
    if (size.width !== record.width || size.height !== record.height)
      return assetFailure('dimensions');
  }
  private async prepare(path: string, record: DeliveryRecord) {
    const part = `${path}.${++this.sequence}.part`;
    this.lease(part);
    let installed = false;
    try {
      try {
        await this.validate(path, record);
        await this.ports.store.touch(path, this.ports.now());
        this.verified.add(path);
        return;
      } catch {
        this.verified.delete(path);
        await this.ports.store.remove(path);
      }
      this.reservations.set(part, record.bytes);
      await this.prune();
      await this.request(part, record.key, record.bytes, record.mime, record.bytes);
      await this.validate(part, record);
      await this.ports.store.promote(part, path);
      installed = true;
      this.reservations.delete(part);
      await this.ports.store.touch(path, this.ports.now());
      this.verified.add(path);
      await this.prune();
    } catch (error) {
      this.verified.delete(path);
      if (installed) await this.ports.store.remove(path);
      if (error instanceof MyHomeAssetFailure) throw error;
      return assetFailure('storage');
    } finally {
      this.reservations.delete(part);
      this.unlease(part);
      await this.ports.store.remove(part);
    }
  }
  async acquire(id: string, scale: 1 | 2): Promise<VerifiedArtwork> {
    const record = assetRecord(id, scale),
      namespace = await this.initialize;
    await this.manifestReady(namespace);
    const path = `${namespace}/${record.sha256}/${record.id}${scale === 2 ? '@2x' : ''}.webp`;
    this.lease(path);
    try {
      let flight = this.flights.get(path);
      if (!flight) {
        flight = this.prepare(path, record).finally(() => this.flights.delete(path));
        this.flights.set(path, flight);
      }
      await flight;
      let released = false;
      return {
        record,
        uri: this.ports.store.uri(path),
        key: `${MY_HOME_RELEASE.releaseId}:${namespace}:${id}@${scale}:${record.sha256}`,
        retain: () => {
          this.lease(path);
          let done = false;
          return () => {
            if (!done) {
              done = true;
              this.unlease(path);
            }
          };
        },
        release: () => {
          if (!released) {
            released = true;
            this.unlease(path);
          }
        },
      };
    } catch (error) {
      this.unlease(path);
      throw error;
    }
  }
}
