import { communicationUtf8, decodeCommunicationJson, exact } from '@pinpop/shared/support';
import { parsePublication, publicationKey, type AnnouncementPublication } from './publication';

export const ANNOUNCEMENT_CONFIRMATIONS_KEY = 'pinpop.native.announcement-confirmations.v1';
export const ANNOUNCEMENT_CONFIRMATIONS_MAX_RECORDS = 500;
export const ANNOUNCEMENT_CONFIRMATIONS_MAX_BYTES = 64 * 1024;

export interface AnnouncementConfirmationStorage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
}

export type ConfirmationStoreSnapshot = Readonly<{
  phase: 'loading' | 'ready' | 'read-error' | 'write-error';
  readable: boolean;
  confirmed: readonly AnnouncementPublication[];
}>;

export class AnnouncementConfirmationError extends Error {
  constructor(readonly reason: 'unavailable' | 'capacity' | 'write') {
    super('Announcement confirmation unavailable');
    this.name = 'AnnouncementConfirmationError';
  }
}

function encode(records: readonly AnnouncementPublication[]): string {
  if (records.length > ANNOUNCEMENT_CONFIRMATIONS_MAX_RECORDS)
    throw new AnnouncementConfirmationError('capacity');
  const confirmed = [...records].sort((a, b) => publicationKey(a) < publicationKey(b) ? -1 : publicationKey(a) > publicationKey(b) ? 1 : 0);
  const raw = JSON.stringify({ schemaVersion: 1, confirmed });
  if (communicationUtf8(raw).length > ANNOUNCEMENT_CONFIRMATIONS_MAX_BYTES)
    throw new AnnouncementConfirmationError('capacity');
  return raw;
}

export function decodeAnnouncementConfirmations(raw: string | null): readonly AnnouncementPublication[] {
  if (raw === null) return [];
  if (communicationUtf8(raw).length > ANNOUNCEMENT_CONFIRMATIONS_MAX_BYTES) throw new Error('Invalid preference');
  const value = exact(decodeCommunicationJson(communicationUtf8(raw), ANNOUNCEMENT_CONFIRMATIONS_MAX_BYTES), ['schemaVersion', 'confirmed']);
  if (value.schemaVersion !== 1 || !Array.isArray(value.confirmed)
    || value.confirmed.length > ANNOUNCEMENT_CONFIRMATIONS_MAX_RECORDS) throw new Error('Invalid preference');
  const records = value.confirmed.map(parsePublication);
  if (new Set(records.map(publicationKey)).size !== records.length) throw new Error('Invalid preference');
  return records;
}

/** Installation preference, not account data. One App-owned instance is the only writer. */
export class AnnouncementConfirmationStore {
  private state: ConfirmationStoreSnapshot = { phase: 'loading', readable: false, confirmed: [] };
  private listeners = new Set<() => void>();
  private queue: Promise<unknown> = Promise.resolve();
  private initialized = false;
  private reading: Promise<void> | null = null;
  private uncertainConfirmations: readonly AnnouncementPublication[] = [];

  constructor(private readonly storage: AnnouncementConfirmationStorage) {}
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  has = (publication: AnnouncementPublication) =>
    this.state.confirmed.some(record => publicationKey(record) === publicationKey(publication));

  private publish(patch: Partial<ConfirmationStoreSnapshot>) {
    this.state = Object.freeze({ ...this.state, ...patch });
    this.listeners.forEach(listener => listener());
  }
  private serial<T>(operation: () => Promise<T>): Promise<T> {
    const result = this.queue.then(operation);
    this.queue = result.catch(() => undefined);
    return result;
  }
  private merged(disk: readonly AnnouncementPublication[]): readonly AnnouncementPublication[] {
    const diskKeys = new Set(disk.map(publicationKey));
    // A replacement may have reached disk while setItem rejected. Only a strict
    // read containing that exact pending publication proves its older same-ID
    // keys are superseded; reconcile them before enforcing the union capacity.
    const persisted = this.uncertainConfirmations.filter(record => diskKeys.has(publicationKey(record)));
    const memory = this.state.confirmed.filter(record => !persisted.some(pending =>
      record.id === pending.id && record.publishedAt < pending.publishedAt));
    const records = new Map(memory.map(record => [publicationKey(record), record]));
    disk.forEach(record => records.set(publicationKey(record), record));
    const result = [...records.values()];
    encode(result);
    this.uncertainConfirmations = this.uncertainConfirmations.filter(record => !diskKeys.has(publicationKey(record)));
    return result;
  }
  initialize = (): Promise<void> => {
    if (this.initialized) return this.reading ?? Promise.resolve();
    this.initialized = true;
    return this.reload();
  };
  reload = (): Promise<void> => {
    if (this.reading) return this.reading;
    this.initialized = true;
    this.publish({ phase: 'loading', readable: false });
    const result = this.serial(async () => {
      try {
        const records = this.merged(decodeAnnouncementConfirmations(await this.storage.getItem(ANNOUNCEMENT_CONFIRMATIONS_KEY)));
        this.publish({ phase: 'ready', readable: true, confirmed: records });
      } catch {
        this.publish({ phase: 'read-error', readable: false });
      }
    });
    this.reading = result.finally(() => { this.reading = null; });
    return this.reading;
  };
  foreground = () => {
    if (this.state.phase === 'read-error') return this.reload();
    return Promise.resolve();
  };

  confirm = (publication: AnnouncementPublication): Promise<void> => this.confirmAll([publication]);

  /** One queued write for the entire accepted entry snapshot. */
  confirmAll = (publications: readonly AnnouncementPublication[]): Promise<void> => {
    const accepted = [...new Map(publications.map(publication => {
      const record = parsePublication({ id: publication.id, publishedAt: publication.publishedAt });
      return [publicationKey(record), record] as const;
    })).values()];
    return this.serial(async () => {
      if (!this.state.readable) throw new AnnouncementConfirmationError('unavailable');
      // A rejected setItem may have reached disk. Reconcile before the explicit retry,
      // preserving every earlier acknowledged success and never trusting a failed read.
      if (this.state.phase === 'write-error') {
        try {
          const confirmed = this.merged(decodeAnnouncementConfirmations(await this.storage.getItem(ANNOUNCEMENT_CONFIRMATIONS_KEY)));
          this.publish({ confirmed });
        } catch { throw new AnnouncementConfirmationError('unavailable'); }
      }
      if (accepted.every(publication => this.has(publication))) {
        this.publish({ phase: 'ready' });
        return;
      }
      // A confirmed newer publication supersedes only the same ID's previous key.
      const next = [...this.state.confirmed.filter(record => !accepted.some(publication =>
        record.id === publication.id && record.publishedAt <= publication.publishedAt)), ...accepted];
      const raw = encode(next);
      try {
        await this.storage.setItem(ANNOUNCEMENT_CONFIRMATIONS_KEY, raw);
      } catch {
        this.uncertainConfirmations = accepted;
        this.publish({ phase: 'write-error' });
        throw new AnnouncementConfirmationError('write');
      }
      this.publish({ phase: 'ready', confirmed: next });
      this.uncertainConfirmations = [];
    });
  };

  /** Only a detail 404 grants authority to remove this exact publication. */
  forgetWithdrawn = (publication: AnnouncementPublication): Promise<void> => this.serial(async () => {
    if (!this.state.readable || !this.has(publication)) return;
    const next = this.state.confirmed.filter(record => publicationKey(record) !== publicationKey(publication));
    try { await this.storage.setItem(ANNOUNCEMENT_CONFIRMATIONS_KEY, encode(next)); }
    catch { this.publish({ phase: 'write-error' }); throw new AnnouncementConfirmationError('write'); }
    this.publish({ phase: 'ready', confirmed: next });
  });
}
