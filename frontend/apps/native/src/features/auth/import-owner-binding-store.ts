import { naverBookmarkImportContract } from '@pinpop/shared';
import type { NativeAuthVaultRefresh, NativeSecureStorePort } from './auth-vault';

const PRIVATE_MARKER = 'pinpop.auth.naver-import.binding.v1';
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;
type State = 'UNKNOWN' | 'ANONYMOUS' | 'AUTHENTICATED';
type Retention = 'drop' | 'keep' | 'claimAnonymous';

interface Projection {
  readonly installationGeneration: string;
  readonly bindingId: string;
  readonly state: State;
  readonly revision: number;
}
interface Marker extends Projection { readonly authSelectionDigest: string | null }

export interface NativeImportHandoffPort {
  prepareImportInstallation(): Promise<string>;
  readImportBinding(): Promise<{ kind: 'current'; bindingJson: string } | { kind: 'corrupt' } | null>;
  transitionImportBinding(expected: string | null, next: string, mode: Retention): Promise<boolean>;
  hasImportHandoff(binding: string): Promise<boolean>;
  peekImportHandoff(binding: string): Promise<{ kind: 'pending'; slotJson: string } | { kind: 'reshare' } | null>;
  consumeImportHandoff(id: string, binding: string): Promise<boolean>;
}

export type NativeImportHandoffResult =
  | { readonly kind: 'ready'; readonly url: string; readonly createdAt: number; readonly expiresAt: number }
  | { readonly kind: 'reshare' };

export interface NativeImportBindingOptions {
  native(): Promise<NativeImportHandoffPort>;
  digest(value: string): Promise<string>;
  createId(): Promise<string>;
  now(): number;
}

function projection(marker: Projection): Projection {
  return {
    installationGeneration: marker.installationGeneration, bindingId: marker.bindingId,
    state: marker.state, revision: marker.revision,
  };
}

function parseRecord(raw: string | null): Record<string, unknown> | null {
  if (raw === null || raw.length > 8192) return null;
  try {
    const value: unknown = JSON.parse(raw);
    return value !== null && typeof value === 'object' && !Array.isArray(value)
      ? value as Record<string, unknown> : null;
  } catch { return null; }
}

function isProjection(value: Record<string, unknown> | null): value is Record<string, unknown> & Projection {
  return value !== null && typeof value.installationGeneration === 'string' && UUID_V4.test(value.installationGeneration) &&
    typeof value.bindingId === 'string' && UUID_V4.test(value.bindingId) &&
    ['UNKNOWN', 'ANONYMOUS', 'AUTHENTICATED'].includes(String(value.state)) &&
    typeof value.revision === 'number' && Number.isSafeInteger(value.revision) && value.revision > 0;
}

function equalProjection(a: Projection, b: Projection) {
  return a.installationGeneration === b.installationGeneration && a.bindingId === b.bindingId &&
    a.state === b.state && a.revision === b.revision;
}

/** Called only inside NativeAuthVault's mutation queue. The group sees the projection, never the digest. */
export class NativeImportOwnerBindingStore {
  private marker: Marker | null = null;
  private claimAnonymous = false;
  private rejectedBindingId: string | null = null;

  constructor(private readonly storage: NativeSecureStorePort, private readonly options: NativeImportBindingOptions) {}

  private digest(refresh: NativeAuthVaultRefresh | null): Promise<string | null> {
    return refresh === null ? Promise.resolve(null)
      : this.options.digest(JSON.stringify([refresh.refreshToken, refresh.pendingRequestId]));
  }

  private async write(next: Marker, expected: Projection | null, mode: Retention) {
    const native = await this.options.native();
    const changed = await native.transitionImportBinding(
      expected === null ? null : JSON.stringify(expected), JSON.stringify(projection(next)), mode,
    );
    if (!changed) throw new Error('Import binding changed');
    await this.storage.write(PRIVATE_MARKER, JSON.stringify(next));
    this.marker = next;
  }

  private async failClosed() {
    this.marker = null;
    this.claimAnonymous = false;
    this.rejectedBindingId = null;
    // This key is independent from the auth vault and its lifecycle must never undo logout.
    try { await this.storage.remove(PRIVATE_MARKER); } catch { /* unavailable */ }
    try {
      const native = await this.options.native();
      const publicBinding = await native.readImportBinding();
      const current = publicBinding?.kind === 'current' ? parseRecord(publicBinding.bindingJson) : null;
      if (isProjection(current)) {
        const next = { ...projection(current), state: 'UNKNOWN', revision: current.revision + 1 };
        await native.transitionImportBinding(JSON.stringify(projection(current)), JSON.stringify(next), 'drop');
      }
    } catch { /* The host has no confirmed private marker. */ }
  }

  private async projectUnknown(digest: string | null, allowReuse: boolean) {
    const native = await this.options.native();
    const installationGeneration = await native.prepareImportInstallation();
    if (!UUID_V4.test(installationGeneration)) throw new Error('Invalid import installation');
    const publicBinding = await native.readImportBinding();
    const publicRecord = publicBinding?.kind === 'current' ? parseRecord(publicBinding.bindingJson) : null;
    const current = isProjection(publicRecord) ? publicRecord : null;
    const previous = parseRecord(await this.storage.read(PRIVATE_MARKER));
    const matchingPrivateMarker = allowReuse && isProjection(previous) &&
      previous.installationGeneration === installationGeneration &&
      previous.authSelectionDigest === digest && (digest !== null || previous.state === 'ANONYMOUS');
    const reuse = matchingPrivateMarker && current !== null && equalProjection(previous, current);
    const bindingId = reuse ? previous.bindingId : await this.options.createId();
    this.claimAnonymous = false;
    this.rejectedBindingId = null;
    await this.write({
      installationGeneration,
      bindingId,
      state: 'UNKNOWN', revision: (current?.revision ?? 0) + 1, authSelectionDigest: digest,
    }, current, reuse ? 'keep' : 'drop');
    if (publicBinding?.kind === 'corrupt' && matchingPrivateMarker && digest !== null) {
      this.rejectedBindingId = bindingId;
    }
  }

  async initialize(refresh: NativeAuthVaultRefresh | null, sameInstallation: boolean) {
    try { await this.projectUnknown(await this.digest(refresh), sameInstallation); }
    catch { await this.failClosed(); }
  }

  async beforeMutation(previous: NativeAuthVaultRefresh | null, next: NativeAuthVaultRefresh | null,
    kind: 'default' | 'refresh' | 'clear') {
    try {
      const oldDigest = await this.digest(previous);
      const newDigest = await this.digest(next);
      if (oldDigest === newDigest && kind !== 'clear') return;
      const current = this.marker;
      const matched = current !== null && current.authSelectionDigest === oldDigest;
      const claim = matched && previous === null && next !== null && current.state === 'ANONYMOUS' && kind === 'default';
      const retain = matched && (claim || (kind === 'refresh' && previous !== null && next !== null));
      if (!retain) this.rejectedBindingId = null;
      if (!matched) {
        await this.projectUnknown(oldDigest, false);
        return;
      }
      await this.write({
        ...current, state: 'UNKNOWN', revision: current.revision + 1,
        bindingId: retain ? current.bindingId : await this.options.createId(),
      }, projection(current), retain ? 'keep' : 'drop');
      this.claimAnonymous = claim || (retain && this.claimAnonymous);
    } catch { await this.failClosed(); }
  }

  async afterMutation(refresh: NativeAuthVaultRefresh | null) {
    try {
      const digest = await this.digest(refresh);
      const current = this.marker;
      if (current === null || current.authSelectionDigest === digest) return;
      if (current.state !== 'UNKNOWN') { await this.failClosed(); return; }
      const next = { ...current, authSelectionDigest: digest };
      await this.storage.write(PRIVATE_MARKER, JSON.stringify(next));
      this.marker = next;
    } catch { await this.failClosed(); }
  }

  async confirm(state: 'ANONYMOUS' | 'AUTHENTICATED', refresh: NativeAuthVaultRefresh | null,
    stillCurrent: () => boolean) {
    try {
      const digest = await this.digest(refresh);
      if ((state === 'ANONYMOUS') !== (digest === null) || !stillCurrent()) return;
      if (this.marker?.authSelectionDigest !== digest) await this.projectUnknown(digest, false);
      const current = this.marker;
      if (!current || !stillCurrent() || current.state === state) return;
      const claim = this.claimAnonymous && state === 'AUTHENTICATED';
      const id = claim ? await this.options.createId() : current.bindingId;
      if (!stillCurrent()) return;
      await this.write({ ...current, bindingId: id, state, revision: current.revision + 1 },
        projection(current), claim ? 'claimAnonymous' : 'keep');
      this.claimAnonymous = false;
    } catch { await this.failClosed(); }
  }

  private async confirmed(refresh: NativeAuthVaultRefresh | null): Promise<Marker | null> {
    const current = this.marker;
    if (current === null || current.state === 'UNKNOWN' || current.authSelectionDigest !== await this.digest(refresh)) return null;
    const persisted = parseRecord(await this.storage.read(PRIVATE_MARKER));
    return isProjection(persisted) && equalProjection(persisted, current) &&
      persisted.authSelectionDigest === current.authSelectionDigest ? current : null;
  }

  async hasPending(refresh: NativeAuthVaultRefresh | null): Promise<boolean> {
    try {
      const current = await this.confirmed(refresh);
      return current !== null && await (await this.options.native()).hasImportHandoff(JSON.stringify(projection(current)));
    } catch { return false; }
  }

  async consume(refresh: NativeAuthVaultRefresh | null, stillOwner: () => boolean,
    canPresent: () => boolean = () => true): Promise<NativeImportHandoffResult | null> {
    const reshare = () => stillOwner() ? { kind: 'reshare' as const } : null;
    try {
      const current = await this.confirmed(refresh);
      if (!stillOwner() || !canPresent() || current?.state !== 'AUTHENTICATED') return null;
      const native = await this.options.native();
      const binding = JSON.stringify(projection(current));
      for (let attempt = 0; attempt < 2 && stillOwner() && canPresent(); attempt++) {
        const pending = await native.peekImportHandoff(binding);
        if (!stillOwner()) return null;
        if (pending === null) {
          if (this.rejectedBindingId !== current.bindingId) return null;
          this.rejectedBindingId = null;
          return reshare();
        }
        if (pending.kind === 'reshare') {
          this.rejectedBindingId = null;
          return reshare();
        }
        if (!canPresent()) return null;
        const slot = parseRecord(pending.slotJson);
        const now = this.options.now();
        if (slot === null || typeof slot.handoffId !== 'string' || !UUID_V4.test(slot.handoffId) ||
            slot.installationGeneration !== current.installationGeneration || slot.senderBinding !== current.bindingId ||
            slot.senderState !== 'AUTHENTICATED' || slot.revision !== current.revision ||
            typeof slot.createdAt !== 'number' || typeof slot.expiresAt !== 'number' ||
            slot.createdAt > now || slot.expiresAt <= now || slot.expiresAt - slot.createdAt !== 900_000) return reshare();
        const url = naverBookmarkImportContract.naverBookmarkUrl(slot.url);
        if (await native.consumeImportHandoff(slot.handoffId, binding)) {
          this.rejectedBindingId = null;
          return stillOwner() ? { kind: 'ready', url, createdAt: slot.createdAt, expiresAt: slot.expiresAt } : null;
        }
      }
      return null;
    } catch { return null; }
  }
}
