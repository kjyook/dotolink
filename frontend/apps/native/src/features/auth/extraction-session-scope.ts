import type {NativeSecureStorePort} from './auth-vault';

const KEY = 'pinpop.auth.extraction-scope.v1';
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const DIGEST = /^[0-9a-f]{64}$/;

export interface ExtractionSessionScopeOptions {
  digest(value: string): Promise<string>;
  createId(): string;
}

type Marker = Readonly<{id: string; digests: readonly string[]}>;

/** Companion to the auth vault; never exposes a provider ID or a refresh token. */
export class ExtractionSessionScope {
  private safe = true;

  constructor(private readonly store: NativeSecureStorePort, private readonly options: ExtractionSessionScopeOptions) {}

  private async read(): Promise<Marker | null> {
    const raw = await this.store.read(KEY);
    if (raw === null) return null;
    if (raw.length > 512) throw new Error('Invalid local scope');
    const marker: unknown = JSON.parse(raw);
    if (marker === null || typeof marker !== 'object' || Object.keys(marker).length !== 2 ||
        !('id' in marker) || typeof marker.id !== 'string' || !UUID_V4.test(marker.id) ||
        !('digests' in marker) || !Array.isArray(marker.digests) || marker.digests.length < 1 ||
        marker.digests.length > 2 || !marker.digests.every(d => typeof d === 'string' && DIGEST.test(d))) {
      throw new Error('Invalid local scope');
    }
    return {id: marker.id, digests: marker.digests};
  }

  private digest(token: string): Promise<string> {
    return this.options.digest('pinpop.extraction.session.v1:' + token);
  }

  async owner(token: string): Promise<string | null> {
    if (!this.safe) return null;
    try {
      const marker = await this.read();
      const digest = await this.digest(token);
      if (marker) return marker.digests.includes(digest) ? marker.id : null;
      const id = this.options.createId();
      if (!UUID_V4.test(id) || !DIGEST.test(digest)) return null;
      await this.store.write(KEY, JSON.stringify({id, digests: [digest]}));
      return id;
    } catch {this.safe = false; return null;}
  }

  async prepareRefresh(previous: string | null, next: string | null) {
    if (!this.safe || previous === next || previous === null || next === null) return;
    try {
      const marker = await this.read();
      if (!marker) return;
      const [prior, successor] = await Promise.all([this.digest(previous), this.digest(next)]);
      if (!marker.digests.includes(prior) || !DIGEST.test(successor)) throw new Error('Unbound refresh successor');
      // Both selections belong to the same authenticated lineage. Either may remain
      // durable if the process stops between this write and the vault write.
      await this.store.write(KEY, JSON.stringify({id: marker.id, digests: [prior, successor]}));
    } catch {this.safe = false;}
  }

  async clear() {
    try {await this.store.remove(KEY); this.safe = true;}
    catch {this.safe = false;}
  }
}
