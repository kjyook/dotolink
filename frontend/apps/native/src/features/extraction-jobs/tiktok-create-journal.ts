import {parseTikTokPostUrl, parseYoutubeVideoUrl} from '@pinpop/shared';
import {SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT} from '@pinpop/shared/extraction-job';
import type {NativeSecureStorePort} from '../auth/auth-vault';

export type TikTokCreateBody = Readonly<{url: string; clientRequestId: string; deviceRegistrationId: string | null}>;
export type TikTokCreateAttempt = Readonly<{
  epoch: string;
  createdAt: number;
  sourceContract: typeof TIKTOK_SOURCE_CONTRACT | typeof SOCIAL_SOURCE_CONTRACT;
  completionMode: 'MANUAL' | 'HYBRID';
  body: TikTokCreateBody;
}>;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CAP = 4;
// The server retains request tombstones for 48 hours. Include dispatch time.
const LIFETIME_MS = 48 * 60 * 60_000 + 60_000;
const KEY_LIMIT = 2_048;
const object = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

function decode(raw: string | null, contract: TikTokCreateAttempt['sourceContract']): readonly TikTokCreateAttempt[] {
  if (raw === null) return [];
  if (raw.length > KEY_LIMIT) throw new Error('Invalid local journal');
  const entries: unknown = JSON.parse(raw);
  if (!Array.isArray(entries) || entries.length > CAP) throw new Error('Invalid local journal');
  return entries.map(entry => {
    if (!object(entry) || Object.keys(entry).length !== 5 || typeof entry.epoch !== 'string' || !UUID.test(entry.epoch) ||
        !Number.isSafeInteger(entry.createdAt) || entry.sourceContract !== contract ||
        (entry.completionMode !== 'MANUAL' && entry.completionMode !== 'HYBRID') ||
        !object(entry.body) || Object.keys(entry.body).length !== 3 ||
        typeof entry.body.url !== 'string' || !(contract === SOCIAL_SOURCE_CONTRACT
          ? parseYoutubeVideoUrl(entry.body.url) !== null
          : parseTikTokPostUrl(entry.body.url)?.normalizedUrl === entry.body.url) ||
        typeof entry.body.clientRequestId !== 'string' || !UUID.test(entry.body.clientRequestId) ||
        (entry.body.deviceRegistrationId !== null &&
         (typeof entry.body.deviceRegistrationId !== 'string' || !UUID.test(entry.body.deviceRegistrationId)))) {
      throw new Error('Invalid local journal');
    }
    return {
      epoch: entry.epoch,
      createdAt: entry.createdAt as number,
      sourceContract: contract,
      completionMode: entry.completionMode,
      body: {url: entry.body.url, clientRequestId: entry.body.clientRequestId, deviceRegistrationId: entry.body.deviceRegistrationId},
    };
  });
}

export class NativeTikTokCreateJournal {
  private tail: Promise<void> = Promise.resolve();

  constructor(
    private readonly storage: Pick<NativeSecureStorePort, 'read' | 'write' | 'remove'>,
    private readonly key: (scope: string) => Promise<string>,
    private readonly now: () => number = Date.now,
    private readonly sourceContract: TikTokCreateAttempt['sourceContract'] = TIKTOK_SOURCE_CONTRACT,
  ) {}

  run<T>(
    owner: string,
    epoch: string,
    body: TikTokCreateBody,
    completionMode: TikTokCreateAttempt['completionMode'],
    current: () => boolean,
    send: (attempt: TikTokCreateAttempt) => Promise<T>,
    keep: (result: T, existing: boolean) => boolean,
    allowNew: () => boolean = () => true,
  ): Promise<T | null> {
    const perform = async (): Promise<T | null> => {
      if (!current() || !UUID.test(owner) || !UUID.test(epoch)) return null;
      const key = await this.key(owner + '.' + epoch);
      const entries = decode(await this.storage.read(key), this.sourceContract);
      if (!current()) return null;
      const now = this.now();
      const active = entries.filter(entry => entry.epoch === epoch && now - entry.createdAt < LIFETIME_MS);
      const existing = active.find(entry => entry.epoch === epoch && entry.body.url === body.url);
      if (!existing && (!allowNew() || active.length >= CAP)) return null;
      const attempt: TikTokCreateAttempt = existing ? this.sourceContract === SOCIAL_SOURCE_CONTRACT
        ? existing : {...existing, createdAt: Math.max(now, existing.createdAt)}
        : {epoch, body, createdAt: now, completionMode, sourceContract: this.sourceContract};
      const next = [...active.filter(entry => entry !== existing), attempt];
      const encoded = JSON.stringify(next);
      // Never send a new attempt until its exact bytes and selector are durable.
      if (encoded.length > KEY_LIMIT) return null;
      await this.storage.write(key, encoded);
      if (!current() || !existing && !allowNew()) return null;
      const result = await send(attempt);
      if (!keep(result, existing !== undefined)) {
        const remaining = next.filter(entry => entry !== attempt);
        try {
          if (remaining.length === 0) await this.storage.remove(key);
          else await this.storage.write(key, JSON.stringify(remaining));
        } catch { /* Keep the committed key as the safe recovery if cleanup fails. */ }
      }
      return result;
    };
    const next = this.tail.then(perform).catch(() => null);
    this.tail = next.then(() => undefined);
    return next;
  }
}
