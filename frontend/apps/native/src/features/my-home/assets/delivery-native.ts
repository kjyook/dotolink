import Constants from 'expo-constants';
import { Directory, File, Paths } from 'expo-file-system';
import { fetch as expoFetch } from 'expo/fetch';
import { CryptoDigestAlgorithm, digest } from 'expo-crypto';
import { Image } from 'expo-image';
import { MyHomeArtworkCache, type ArtworkEntry, type ArtworkStore } from './delivery-cache';
import { myHomeAssetConfig } from './delivery-config';
import { assetFailure, MyHomeAssetFailure } from './delivery-manifest';

/** FileSystem SDK57 uses binary Crypto.digest, never SDK58's File.digest. */
export class ExpoArtworkStore implements ArtworkStore {
  private readonly root = new Directory(Paths.cache, 'my-home-assets');
  private readonly access = new Map<string, number>();
  constructor() {
    this.root.create({ intermediates: true, idempotent: true });
    const index = new File(this.root, 'lru.json');
    try {
      if (index.exists && index.size <= 256 * 1024) {
        const value: unknown = JSON.parse(index.textSync());
        if (value && typeof value === 'object' && !Array.isArray(value))
          for (const [key, time] of Object.entries(value))
            if (
              this.validPath(key) &&
              typeof time === 'number' &&
              Number.isFinite(time) &&
              time >= 0
            )
              this.access.set(key, time);
      }
    } catch {
      /* Corrupt LRU metadata falls back to native modification times. */
    }
  }
  private validPath(path: string) {
    return (
      /^(?:[a-z0-9][a-z0-9.@-]*\/)*[a-z0-9][a-z0-9.@-]*$/.test(path) &&
      !path.split('/').some((x) => x === '.' || x === '..')
    );
  }
  private file(path: string) {
    if (!this.validPath(path)) return assetFailure('storage');
    return new File(this.root, path);
  }
  async read(path: string, limit: number) {
    const file = this.file(path);
    if (!file.exists) return null;
    if (file.size <= 0 || file.size > limit) return assetFailure('size');
    const bytes = await file.bytes();
    if (bytes.byteLength > limit) return assetFailure('size');
    return bytes;
  }
  async begin(path: string) {
    const file = this.file(path);
    file.parentDirectory.create({ intermediates: true, idempotent: true });
    file.create({ overwrite: false });
    const handle = file.open();
    let closed = false;
    return {
      append: async (bytes: Uint8Array) => {
        if (closed) return assetFailure('storage');
        handle.writeBytes(bytes);
      },
      close: async () => {
        if (!closed) {
          closed = true;
          handle.close();
        }
      },
    };
  }
  async promote(part: string, path: string) {
    const destination = this.file(path);
    destination.parentDirectory.create({ intermediates: true, idempotent: true });
    // Both files are on the app cache filesystem; move is an atomic rename.
    await this.file(part).move(destination, { overwrite: true });
  }
  async remove(path: string) {
    const file = this.file(path);
    if (file.exists) file.delete();
    this.access.delete(path);
  }
  async entries() {
    const result: ArtworkEntry[] = [];
    const visit = (directory: Directory) => {
      if (!directory.exists) return;
      for (const child of directory.list()) {
        if (child instanceof Directory) visit(child);
        else {
          const path = child.uri.slice(this.root.uri.replace(/\/$/, '').length + 1);
          if (path === 'lru.json') continue;
          result.push({
            path,
            bytes: child.size,
            touched: this.access.get(path) ?? child.lastModified ?? 0,
          });
        }
      }
    };
    visit(this.root);
    return result;
  }
  async touch(path: string, now: number) {
    this.access.set(path, now);
    const values = [...this.access].sort((a, b) => b[1] - a[1]).slice(0, 1024);
    this.access.clear();
    for (const [key, time] of values) this.access.set(key, time);
    const text = JSON.stringify(Object.fromEntries(values));
    if (text.length > 256 * 1024) return assetFailure('storage');
    const part = new File(this.root, 'lru.json.part');
    part.write(text);
    part.moveSync(new File(this.root, 'lru.json'), { overwrite: true });
  }
  uri(path: string) {
    return this.file(path).uri;
  }
}
export async function artworkSha256(bytes: Uint8Array) {
  // Copy to a known ArrayBuffer-backed view; RN typed arrays may originate in a native stream.
  const hash = await digest(CryptoDigestAlgorithm.SHA256, new Uint8Array(bytes));
  return Array.from(new Uint8Array(hash), (byte) => byte.toString(16).padStart(2, '0')).join('');
}
export async function artworkDimensions(uri: string) {
  let expired = false,
    timer: ReturnType<typeof setTimeout>;
  const decode = Image.loadAsync({ uri }, { maxWidth: 2048, maxHeight: 2048 }).then((image) => {
    try {
      if (expired) return assetFailure('timeout');
      return { width: image.width, height: image.height };
    } finally {
      image.release();
    }
  });
  try {
    return await Promise.race([
      decode,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => {
          expired = true;
          reject(new MyHomeAssetFailure('timeout'));
        }, 10_000);
      }),
    ]);
  } finally {
    clearTimeout(timer!);
  }
}
let cache: MyHomeArtworkCache | undefined;
export function nativeMyHomeArtworkCache(): MyHomeArtworkCache {
  const config = myHomeAssetConfig(
    {
      EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED: process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED,
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE: process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE,
      EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL:
        process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL,
    },
    __DEV__ || Constants.expoConfig?.extra?.pinpopMyHomeLocalAssets === true,
  );
  if (!config) return assetFailure('configuration');
  if (!cache || cache.config.mode !== config.mode || cache.config.origin !== config.origin)
    cache = new MyHomeArtworkCache(config, {
      store: new ExpoArtworkStore(),
      fetch: expoFetch,
      sha256: artworkSha256,
      dimensions: artworkDimensions,
      now: Date.now,
    });
  return cache;
}
