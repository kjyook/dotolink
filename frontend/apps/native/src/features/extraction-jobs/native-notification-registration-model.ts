const MAX_SAFE_INTEGER = 9_007_199_254_740_991;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const SHA256_HEX = /^[0-9a-f]{64}$/;

export type NativeNotificationPermission =
  'AUTHORIZED' | 'PROVISIONAL' | 'DENIED' | 'NOT_DETERMINED';

export interface NativeNotificationPutBody {
  readonly platform: 'IOS';
  readonly token: string;
  readonly environment: 'SANDBOX' | 'PRODUCTION';
  readonly bundleId: string;
  readonly permission: 'AUTHORIZED' | 'PROVISIONAL';
}

export interface DeviceMutationJournal {
  readonly schemaVersion: 'native-notification-device-mutation.v2' | 'native-notification-device-mutation.v3';
  readonly completionPolicy?: 'hybrid-v1';
  readonly operation: 'PUT' | 'DELETE';
  readonly installationId: string;
  readonly installationGeneration: string;
  readonly clientGeneration: number;
  readonly bodyVerifier: string;
  readonly body: NativeNotificationPutBody | null;
}

function parsePutBody(value: unknown): NativeNotificationPutBody | null {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null;
  const body = value as Record<string, unknown>;
  const keys = Object.keys(body);
  if (
    keys.length !== 5 ||
    keys.some(
      (key) => !['platform', 'token', 'environment', 'bundleId', 'permission'].includes(key),
    ) ||
    body.platform !== 'IOS' ||
    typeof body.token !== 'string' ||
    normalizeApnsToken(body.token) !== body.token ||
    (body.environment !== 'SANDBOX' && body.environment !== 'PRODUCTION') ||
    typeof body.bundleId !== 'string' ||
    !/^[\x21-\x7e]{1,255}$/.test(body.bundleId) ||
    (body.permission !== 'AUTHORIZED' && body.permission !== 'PROVISIONAL')
  )
    return null;
  return {
    platform: 'IOS',
    token: body.token,
    environment: body.environment,
    bundleId: body.bundleId,
    permission: body.permission,
  };
}

export function normalizeApnsToken(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const normalized = value.trim().replace(/^<|>$/g, '').replace(/\s/g, '').toLowerCase();
  if (normalized.length < 2 || normalized.length > 512 || normalized.length % 2 !== 0) return null;
  return /^[0-9a-f]+$/.test(normalized) ? normalized : null;
}

export function parseDeviceMutationJournal(value: string | null): DeviceMutationJournal | null {
  if (value === null || value.length > 2_048) return null;
  let decoded: unknown;
  try {
    decoded = JSON.parse(value);
  } catch {
    return null;
  }
  if (typeof decoded !== 'object' || decoded === null || Array.isArray(decoded)) return null;
  const record = decoded as Record<string, unknown>;
  const allowed = [
    'schemaVersion',
    'operation',
    'installationId',
    'installationGeneration',
    'clientGeneration',
    'bodyVerifier',
    'body',
  ];
  if (record.schemaVersion === 'native-notification-device-mutation.v3') allowed.push('completionPolicy');
  const keys = Object.keys(record);
  if (keys.length !== allowed.length || keys.some((key) => !allowed.includes(key))) return null;
  if (
    !['native-notification-device-mutation.v2', 'native-notification-device-mutation.v3'].includes(record.schemaVersion as string) ||
    (record.schemaVersion === 'native-notification-device-mutation.v3' && (record.operation !== 'PUT' || record.completionPolicy !== 'hybrid-v1')) ||
    (record.operation !== 'PUT' && record.operation !== 'DELETE') ||
    typeof record.installationId !== 'string' ||
    !UUID_V4.test(record.installationId) ||
    typeof record.installationGeneration !== 'string' ||
    !UUID_V4.test(record.installationGeneration) ||
    !Number.isSafeInteger(record.clientGeneration) ||
    (record.clientGeneration as number) < 1 ||
    (record.clientGeneration as number) > MAX_SAFE_INTEGER ||
    typeof record.bodyVerifier !== 'string' ||
    !SHA256_HEX.test(record.bodyVerifier)
  )
    return null;
  const body = record.body === null ? null : parsePutBody(record.body);
  if ((record.operation === 'PUT') !== (body !== null)) return null;
  return {
    schemaVersion: record.schemaVersion as DeviceMutationJournal['schemaVersion'],
    ...(record.schemaVersion === 'native-notification-device-mutation.v3' ? { completionPolicy: 'hybrid-v1' as const } : {}),
    operation: record.operation,
    installationId: record.installationId,
    installationGeneration: record.installationGeneration,
    clientGeneration: record.clientGeneration as number,
    bodyVerifier: record.bodyVerifier,
    body,
  };
}

export function canonicalDeviceMutationJournal(value: DeviceMutationJournal): string {
  return JSON.stringify({
    schemaVersion: value.schemaVersion,
    ...(value.schemaVersion === 'native-notification-device-mutation.v3' ? { completionPolicy: value.completionPolicy } : {}),
    operation: value.operation,
    installationId: value.installationId,
    installationGeneration: value.installationGeneration,
    clientGeneration: value.clientGeneration,
    bodyVerifier: value.bodyVerifier,
    body: value.body,
  });
}
