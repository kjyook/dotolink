import { withNativeSharedStateTransactions } from './native-shared-state-mutation-coordinator';

export const SHARE_GRANT_BINDING_HINT_KEY = 'pinpop.native.share-grant-binding.v1';
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

export interface ShareDeviceBinding {
  readonly deviceRegistrationId: string | null;
  readonly deviceClientGeneration: number | null;
}
export interface ShareBindingIntent extends ShareDeviceBinding {
  readonly clientRequestId: string;
  readonly expectedGrantGeneration: number;
}
export interface ShareBindingCommit extends ShareDeviceBinding {
  readonly grantGeneration: number;
}
export interface ShareGrantBindingHint {
  readonly schemaVersion: 'native-share-grant-binding-hint.v1';
  readonly installationId: string;
  readonly installationGeneration: string;
  readonly intent: ShareBindingIntent | null;
  readonly committed: ShareBindingCommit | null;
}

function objectWithKeys(value: unknown, keys: readonly string[]): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value) &&
    Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}
function uuid(value: unknown): value is string { return typeof value === 'string' && UUID.test(value); }
function integer(value: unknown, minimum: number): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= minimum;
}
function binding(value: Record<string, unknown>): boolean {
  return value.deviceRegistrationId === null
    ? value.deviceClientGeneration === null
    : uuid(value.deviceRegistrationId) && integer(value.deviceClientGeneration, 1);
}

/** Malformed content is an unproven hint; storage I/O failures must propagate. */
export function parseShareGrantBindingHint(text: string | null): ShareGrantBindingHint | null {
  if (text === null || text.length > 2048) return null;
  let value: unknown;
  try { value = JSON.parse(text); } catch { return null; }
  // Our storage is canonical JSON. This also rejects duplicate keys and
  // noncanonical numeric encodings instead of silently accepting ambiguity.
  if (JSON.stringify(value) !== text || !objectWithKeys(value,
    ['schemaVersion', 'installationId', 'installationGeneration', 'intent', 'committed']) ||
    value.schemaVersion !== 'native-share-grant-binding-hint.v1' ||
    !uuid(value.installationId) || !uuid(value.installationGeneration)) return null;
  if (value.intent !== null && (!objectWithKeys(value.intent,
    ['clientRequestId', 'expectedGrantGeneration', 'deviceRegistrationId', 'deviceClientGeneration']) ||
    !uuid(value.intent.clientRequestId) || !integer(value.intent.expectedGrantGeneration, 0) || !binding(value.intent))) return null;
  if (value.committed !== null && (!objectWithKeys(value.committed,
    ['grantGeneration', 'deviceRegistrationId', 'deviceClientGeneration']) ||
    !integer(value.committed.grantGeneration, 1) || !binding(value.committed))) return null;
  return value as unknown as ShareGrantBindingHint;
}

export function sameShareDeviceBinding(left: ShareDeviceBinding | undefined, right: ShareDeviceBinding | undefined): boolean {
  return left !== undefined && right !== undefined && left.deviceRegistrationId === right.deviceRegistrationId &&
    left.deviceClientGeneration === right.deviceClientGeneration;
}

export function matchingShareBindingIntent(hint: ShareGrantBindingHint, journal: {
  readonly clientRequestId: string; readonly expectedGrantGeneration: number; readonly deviceRegistrationId: string | null;
}): ShareBindingIntent | null {
  const intent = hint.intent;
  return intent !== null && intent.clientRequestId === journal.clientRequestId &&
    intent.expectedGrantGeneration === journal.expectedGrantGeneration && intent.deviceRegistrationId === journal.deviceRegistrationId
    ? intent : null;
}

export function emptyShareGrantBindingHint(installation: {
  readonly installationId: string; readonly installationGeneration: string;
}): ShareGrantBindingHint {
  return { schemaVersion: 'native-share-grant-binding-hint.v1', ...installation, intent: null, committed: null };
}

export async function loadShareGrantBindingHintStore(signal: AbortSignal) {
  const { default: storage } = await import('@react-native-async-storage/async-storage');
  return withNativeSharedStateTransactions({
    async readHint() { return parseShareGrantBindingHint(await storage.getItem(SHARE_GRANT_BINDING_HINT_KEY)); },
    async writeHint(value: ShareGrantBindingHint) {
      const text = JSON.stringify(value);
      if (parseShareGrantBindingHint(text) === null) throw new Error('Invalid share binding hint');
      await storage.setItem(SHARE_GRANT_BINDING_HINT_KEY, text);
    },
  }, signal);
}

/** Called inside the admitted logout transaction, after native credential clear. */
export async function removeShareGrantBindingHint(): Promise<void> {
  const { default: storage } = await import('@react-native-async-storage/async-storage');
  await storage.removeItem(SHARE_GRANT_BINDING_HINT_KEY);
}
