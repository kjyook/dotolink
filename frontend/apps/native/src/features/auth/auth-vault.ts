import {ExtractionSessionScope, type ExtractionSessionScopeOptions} from './extraction-session-scope';
import {
  AUTH_REFRESH_REQUEST_ID_PREFIX,
  AUTH_REFRESH_TOKEN_PREFIX,
  AUTH_RETURN_TARGETS,
  AUTH_SIGNUP_TICKET_PREFIX,
  AuthContractViolation,
  decodeAuthJson,
  type AuthReturnTarget,
  type NativeSessionTokens,
} from '@pinpop/shared';

import { parseCanonicalInstantEpochNanoseconds } from './auth-url';
import { NativeImportOwnerBindingStore, type NativeImportBindingOptions, type NativeImportHandoffResult } from './import-owner-binding-store';

export const NATIVE_AUTH_VAULT_KEY = 'pinpop.auth.v1';
export const NATIVE_AUTH_INSTALL_MARKER_KEY = 'pinpop.auth.install.v1';
export const NATIVE_AUTH_INSTALL_MARKER_VALUE = '1';

const MAX_VAULT_BYTES = 8 * 1_024;
const BASE64URL_32 = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const BASE64URL_16 = /^[A-Za-z0-9_-]{21}[AQgw]$/;

export interface NativeAuthVaultRefresh {
  readonly refreshToken: string;
  readonly pendingRequestId: string | null;
}

export interface NativeAuthVaultSignup {
  readonly ticket: string;
  readonly expiresAt: string;
}

export interface NativeAuthVaultHandoff {
  readonly provider?: 'apple';
  readonly verifier: string;
  readonly returnTarget: AuthReturnTarget;
  readonly createdAt: string;
  readonly signup: NativeAuthVaultSignup | null;
}

export interface NativeAuthVaultRecord {
  readonly schemaVersion: '1';
  readonly refresh: NativeAuthVaultRefresh | null;
  readonly handoff: NativeAuthVaultHandoff | null;
}

export interface NativeAuthHandoffSelection {
  readonly verifier: string;
  readonly signupTicket: string | null;
}

export interface NativeAuthRefreshSelection {
  readonly refreshToken: string;
  readonly pendingRequestId: string | null;
}

export interface NativeAuthVaultSessionSelection {
  readonly refresh: NativeAuthRefreshSelection | null;
  readonly handoff: NativeAuthHandoffSelection | null;
}

export interface NativeAuthVaultMutationResult {
  readonly record: NativeAuthVaultRecord;
  readonly applied: boolean;
}

export interface NativeSecureStorePort {
  isAvailable(): Promise<boolean>;
  read(key: string): Promise<string | null>;
  write(key: string, value: string): Promise<void>;
  remove(key: string): Promise<void>;
}

export interface NativeInstallMarkerPort {
  read(key: string): Promise<string | null>;
  write(key: string, value: string): Promise<void>;
}

export type NativeAuthVaultFailureKind = 'unavailable' | 'corrupt';

export class NativeAuthVaultFailure extends Error {
  constructor(readonly kind: NativeAuthVaultFailureKind) {
    super('Native authentication storage is unavailable');
    this.name = 'NativeAuthVaultFailure';
  }
}

function plainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function exactObject(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (!plainObject(value)) throw new NativeAuthVaultFailure('corrupt');
  const actual = Object.keys(value).sort();
  const expected = [...keys].sort();
  if (actual.length !== expected.length || actual.some((key, index) => key !== expected[index])) {
    throw new NativeAuthVaultFailure('corrupt');
  }
  return value;
}

function stringField(value: unknown): string {
  if (typeof value !== 'string' || value.length === 0) {
    throw new NativeAuthVaultFailure('corrupt');
  }
  return value;
}

function credential(value: unknown, prefix: string): string {
  const text = stringField(value);
  if (!text.startsWith(prefix) || !BASE64URL_32.test(text.slice(prefix.length))) {
    throw new NativeAuthVaultFailure('corrupt');
  }
  return text;
}

function parseRefresh(value: unknown): NativeAuthVaultRefresh | null {
  if (value === null) return null;
  const object = exactObject(value, ['refreshToken', 'pendingRequestId']);
  const pending = object.pendingRequestId;
  if (
    pending !== null &&
    (typeof pending !== 'string' ||
      !pending.startsWith(AUTH_REFRESH_REQUEST_ID_PREFIX) ||
      !BASE64URL_16.test(pending.slice(AUTH_REFRESH_REQUEST_ID_PREFIX.length)))
  ) {
    throw new NativeAuthVaultFailure('corrupt');
  }
  return {
    refreshToken: credential(object.refreshToken, AUTH_REFRESH_TOKEN_PREFIX),
    pendingRequestId: pending,
  };
}

function parseSignup(value: unknown): NativeAuthVaultSignup | null {
  if (value === null) return null;
  const object = exactObject(value, ['ticket', 'expiresAt']);
  const expiresAt = stringField(object.expiresAt);
  requireCanonicalInstant(expiresAt);
  return {
    ticket: credential(object.ticket, AUTH_SIGNUP_TICKET_PREFIX),
    expiresAt,
  };
}

function parseHandoff(value: unknown): NativeAuthVaultHandoff | null {
  if (value === null) return null;
  const apple = plainObject(value) && value.provider === 'apple';
  const object = exactObject(value, [
    'verifier',
    'returnTarget',
    'createdAt',
    'signup',
    ...(apple ? ['provider'] : []),
  ]);
  const verifier = stringField(object.verifier);
  if (!BASE64URL_32.test(verifier)) throw new NativeAuthVaultFailure('corrupt');
  const returnTarget = AUTH_RETURN_TARGETS.find((candidate) => candidate === object.returnTarget);
  if (returnTarget === undefined) throw new NativeAuthVaultFailure('corrupt');
  const createdAt = stringField(object.createdAt);
  requireCanonicalInstant(createdAt);
  return {
    ...(apple ? { provider: 'apple' as const } : {}),
    verifier,
    returnTarget,
    createdAt,
    signup: parseSignup(object.signup),
  };
}

function requireCanonicalInstant(value: string): void {
  try {
    parseCanonicalInstantEpochNanoseconds(value);
  } catch {
    throw new NativeAuthVaultFailure('corrupt');
  }
}

export function parseNativeAuthVault(raw: string): NativeAuthVaultRecord {
  if (new TextEncoder().encode(raw).byteLength > MAX_VAULT_BYTES) {
    throw new NativeAuthVaultFailure('corrupt');
  }
  let decoded: unknown;
  try {
    decoded = decodeAuthJson(new TextEncoder().encode(raw), 'success', 'Native auth vault');
  } catch (error) {
    if (error instanceof AuthContractViolation) throw new NativeAuthVaultFailure('corrupt');
    throw error;
  }
  const object = exactObject(decoded, ['schemaVersion', 'refresh', 'handoff']);
  if (object.schemaVersion !== '1') throw new NativeAuthVaultFailure('corrupt');
  return {
    schemaVersion: '1',
    refresh: parseRefresh(object.refresh),
    handoff: parseHandoff(object.handoff),
  };
}

function emptyVault(): NativeAuthVaultRecord {
  return { schemaVersion: '1', refresh: null, handoff: null };
}

function serialized(record: NativeAuthVaultRecord): string {
  return JSON.stringify(record);
}

function selectedHandoff(
  handoff: NativeAuthVaultHandoff | null,
  selection: NativeAuthHandoffSelection,
): boolean {
  return (
    handoff !== null &&
    handoff.verifier === selection.verifier &&
    (handoff.signup?.ticket ?? null) === selection.signupTicket
  );
}

export class NativeAuthVault {
  private current: NativeAuthVaultRecord = emptyVault();
  private loaded = false;
  private mutation: Promise<void> = Promise.resolve();
  private importBinding: NativeImportOwnerBindingStore | null = null;
  private extractionScope: ExtractionSessionScope | null = null;

  constructor(
    private readonly secureStore: NativeSecureStorePort,
    private readonly installMarker: NativeInstallMarkerPort,
  ) {}

  configureExtractionSessionScope(options: ExtractionSessionScopeOptions) {
    if (!this.loaded && !this.extractionScope) this.extractionScope = new ExtractionSessionScope(this.secureStore, options);
  }

  extractionJournalOwner(stillCurrent: () => boolean): Promise<string | null> {
    return this.enqueue(async () => {
      const refresh = this.current.refresh;
      if (!this.loaded || !refresh || !stillCurrent()) return null;
      const owner = await this.extractionScope?.owner(refresh.refreshToken);
      return stillCurrent() ? owner ?? null : null;
    });
  }

  configureImportBinding(options: NativeImportBindingOptions) {
    if (this.loaded || this.importBinding !== null) return;
    this.importBinding = new NativeImportOwnerBindingStore(this.secureStore, options);
  }

  confirmImportBinding(state: 'ANONYMOUS' | 'AUTHENTICATED', stillCurrent: () => boolean): Promise<void> {
    if (this.importBinding === null) return Promise.resolve();
    return this.enqueue(async () => {
      if (this.loaded && stillCurrent()) await this.importBinding?.confirm(state, this.current.refresh, stillCurrent);
    });
  }

  fenceImportBinding(): Promise<void> {
    if (this.importBinding === null) return Promise.resolve();
    return this.enqueue(async () => {
      if (this.loaded) await this.importBinding?.beforeMutation(this.current.refresh, this.current.refresh, 'clear');
    });
  }

  hasImportHandoff(): Promise<boolean> {
    if (this.importBinding === null) return Promise.resolve(false);
    return this.enqueue(async () => this.loaded && (await this.importBinding?.hasPending(this.current.refresh) ?? false));
  }

  consumeImportHandoff(stillOwner: () => boolean, canPresent: () => boolean): Promise<NativeImportHandoffResult | null> {
    if (this.importBinding === null) return Promise.resolve(null);
    return this.enqueue(async () => this.loaded && stillOwner() && canPresent()
      ? await this.importBinding?.consume(this.current.refresh, stillOwner, canPresent) ?? null : null);
  }

  private enqueue<T>(operation: () => Promise<T>): Promise<T> {
    const queued = this.mutation.then(operation);
    this.mutation = queued.then(
      () => undefined,
      () => undefined,
    );
    return queued;
  }

  initialize(): Promise<NativeAuthVaultRecord> {
    return this.enqueue(async () => {
      if (this.loaded) return this.current;
      try {
        if (!(await this.secureStore.isAvailable())) {
          throw new NativeAuthVaultFailure('unavailable');
        }
        const [marker, raw] = await Promise.all([
          this.installMarker.read(NATIVE_AUTH_INSTALL_MARKER_KEY),
          this.secureStore.read(NATIVE_AUTH_VAULT_KEY),
        ]);
        if (marker !== NATIVE_AUTH_INSTALL_MARKER_VALUE) {
          // iOS keychain data may survive uninstall. A missing non-secret marker proves this
          // installation did not create the credential, so remove it before creating the marker.
          if (raw !== null) await this.secureStore.remove(NATIVE_AUTH_VAULT_KEY);
          await this.installMarker.write(
            NATIVE_AUTH_INSTALL_MARKER_KEY,
            NATIVE_AUTH_INSTALL_MARKER_VALUE,
          );
          this.current = emptyVault();
          await this.extractionScope?.clear();
        } else {
          this.current = raw === null ? emptyVault() : parseNativeAuthVault(raw);
        }
        if (this.importBinding) {
          await this.importBinding.initialize(this.current.refresh, marker === NATIVE_AUTH_INSTALL_MARKER_VALUE);
        }
        this.loaded = true;
        return this.current;
      } catch (error) {
        if (error instanceof NativeAuthVaultFailure) throw error;
        throw new NativeAuthVaultFailure('unavailable');
      }
    });
  }

  snapshot(): NativeAuthVaultRecord {
    if (!this.loaded) throw new NativeAuthVaultFailure('unavailable');
    return this.current;
  }

  private async transact(
    update: (record: NativeAuthVaultRecord) => NativeAuthVaultMutationResult,
    kind: 'default' | 'refresh' = 'default',
  ): Promise<NativeAuthVaultMutationResult> {
    return this.enqueue(async () => {
      if (!this.loaded) throw new NativeAuthVaultFailure('unavailable');
      const decision = update(this.current);
      if (!decision.applied) {
        return { record: this.current, applied: false };
      }
      const next = decision.record;
      if (this.importBinding) await this.importBinding.beforeMutation(this.current.refresh, next.refresh, kind);
      const priorToken = this.current.refresh?.refreshToken ?? null;
      const nextToken = next.refresh?.refreshToken ?? null;
      if (kind === 'refresh') await this.extractionScope?.prepareRefresh(priorToken, nextToken);
      try {
        if (next.refresh === null && next.handoff === null) {
          await this.secureStore.remove(NATIVE_AUTH_VAULT_KEY);
        } else {
          await this.secureStore.write(NATIVE_AUTH_VAULT_KEY, serialized(next));
        }
      } catch {
        throw new NativeAuthVaultFailure('unavailable');
      }
      this.current = next;
      if (kind !== 'refresh' && priorToken !== nextToken) await this.extractionScope?.clear();
      if (this.importBinding) await this.importBinding.afterMutation(next.refresh);
      return { record: next, applied: true };
    });
  }

  private async replace(
    update: (record: NativeAuthVaultRecord) => NativeAuthVaultRecord,
  ): Promise<NativeAuthVaultRecord> {
    const result = await this.transact((record) => ({ record: update(record), applied: true }));
    return result.record;
  }

  saveLoginHandoff(
    verifier: string,
    returnTarget: AuthReturnTarget,
    createdAt: string,
    provider?: 'apple',
  ): Promise<NativeAuthVaultRecord> {
    if (!BASE64URL_32.test(verifier)) throw new NativeAuthVaultFailure('corrupt');
    requireCanonicalInstant(createdAt);
    return this.replace((record) => ({
      ...record,
      handoff: {
        verifier,
        returnTarget,
        createdAt,
        signup: null,
        ...(provider === 'apple' ? { provider } : {}),
      },
    }));
  }

  saveSignupHandoff(
    ticket: string,
    expiresAt: string,
    selection: NativeAuthHandoffSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    credential(ticket, AUTH_SIGNUP_TICKET_PREFIX);
    requireCanonicalInstant(expiresAt);
    return this.transact((record) => {
      if (!selectedHandoff(record.handoff, selection)) {
        return { record, applied: false };
      }
      return {
        record: {
          ...record,
          handoff: {
            ...record.handoff!,
            signup: { ticket, expiresAt },
          },
        },
        applied: true,
      };
    });
  }

  markRefreshPending(
    requestId: string,
    selection: NativeAuthRefreshSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    if (
      !requestId.startsWith(AUTH_REFRESH_REQUEST_ID_PREFIX) ||
      !BASE64URL_16.test(requestId.slice(AUTH_REFRESH_REQUEST_ID_PREFIX.length))
    ) {
      throw new NativeAuthVaultFailure('corrupt');
    }
    credential(selection.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    return this.transact((record) => {
      if (
        record.refresh === null ||
        record.refresh.refreshToken !== selection.refreshToken ||
        record.refresh.pendingRequestId !== selection.pendingRequestId
      ) {
        return { record, applied: false };
      }
      return {
        record: {
          ...record,
          refresh: { ...record.refresh, pendingRequestId: requestId },
        },
        applied: true,
      };
    }, 'refresh');
  }

  saveIssuedSession(
    tokens: NativeSessionTokens,
    clearSelectedHandoff: NativeAuthHandoffSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    credential(tokens.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    return this.transact((record) => {
      if (!selectedHandoff(record.handoff, clearSelectedHandoff)) {
        return { record, applied: false };
      }
      return {
        record: {
          ...record,
          refresh: { refreshToken: tokens.refreshToken, pendingRequestId: null },
          handoff: null,
        },
        applied: true,
      };
    });
  }

  saveRefreshSuccessor(
    tokens: NativeSessionTokens,
    selection: NativeAuthRefreshSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    credential(tokens.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    credential(selection.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    return this.transact((record) => {
      if (
        record.refresh === null ||
        record.refresh.refreshToken !== selection.refreshToken ||
        record.refresh.pendingRequestId !== selection.pendingRequestId
      ) {
        return { record, applied: false };
      }
      return {
        record: {
          ...record,
          refresh: { refreshToken: tokens.refreshToken, pendingRequestId: null },
        },
        applied: true,
      };
    }, 'refresh');
  }

  clearSelectedHandoff(
    selection: NativeAuthHandoffSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    return this.transact((record) => {
      if (!selectedHandoff(record.handoff, selection)) {
        return { record, applied: false };
      }
      return { record: { ...record, handoff: null }, applied: true };
    });
  }

  clearSelectedRefresh(
    selection: NativeAuthRefreshSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    credential(selection.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    return this.transact((record) => {
      if (
        record.refresh === null ||
        record.refresh.refreshToken !== selection.refreshToken ||
        record.refresh.pendingRequestId !== selection.pendingRequestId
      ) {
        return { record, applied: false };
      }
      return {
        record: { ...record, refresh: null },
        applied: true,
      };
    });
  }

  clearSelectedSession(
    selection: NativeAuthVaultSessionSelection,
  ): Promise<NativeAuthVaultMutationResult> {
    if (selection.refresh !== null) {
      credential(selection.refresh.refreshToken, AUTH_REFRESH_TOKEN_PREFIX);
    }
    return this.transact((record) => {
      const refreshMatches =
        selection.refresh !== null &&
        record.refresh !== null &&
        record.refresh.refreshToken === selection.refresh.refreshToken &&
        record.refresh.pendingRequestId === selection.refresh.pendingRequestId;
      const handoffMatches =
        selection.handoff !== null && selectedHandoff(record.handoff, selection.handoff);
      // A Native session is anchored by its exact refresh request pair. A matching old
      // handoff alone must never authorize cleanup after a newer refresh/session won.
      if (!refreshMatches) return { record, applied: false };
      return {
        record: {
          ...record,
          refresh: refreshMatches ? null : record.refresh,
          handoff: handoffMatches ? null : record.handoff,
        },
        applied: true,
      };
    });
  }

  clearRefreshPending(): Promise<NativeAuthVaultRecord> {
    return this.replace((record) => ({ ...record, refresh: null }));
  }

  clearAllLocal(): Promise<NativeAuthVaultRecord> {
    return this.enqueue(async () => {
      if (this.importBinding) await this.importBinding.beforeMutation(this.current.refresh, null, 'clear');
      try {
        await this.secureStore.remove(NATIVE_AUTH_VAULT_KEY);
        this.current = emptyVault();
        await this.extractionScope?.clear();
        this.loaded = true;
        if (this.importBinding) await this.importBinding.afterMutation(null);
        return this.current;
      } catch {
        throw new NativeAuthVaultFailure('unavailable');
      }
    });
  }
}
