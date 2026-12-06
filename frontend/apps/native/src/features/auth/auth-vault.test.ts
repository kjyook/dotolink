import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { NativeSessionTokens } from '@pinpop/shared';

import {
  NATIVE_AUTH_INSTALL_MARKER_KEY,
  NATIVE_AUTH_INSTALL_MARKER_VALUE,
  NATIVE_AUTH_VAULT_KEY,
  NativeAuthVault,
  NativeAuthVaultFailure,
  parseNativeAuthVault,
  type NativeInstallMarkerPort,
  type NativeSecureStorePort,
} from './auth-vault';

const OPAQUE = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const SECOND_OPAQUE = 'dGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const VERIFIER = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const TOKENS: NativeSessionTokens = {
  kind: 'session-issued',
  accessToken: `pp_at_v1.${OPAQUE}`,
  accessExpiresAt: '2026-08-15T07:45:00Z',
  refreshToken: `pp_rt_v1.${OPAQUE}`,
  refreshIdleExpiresAt: '2026-08-22T07:30:00Z',
  sessionAbsoluteExpiresAt: '2026-09-14T07:30:00Z',
};
const SECOND_TOKENS: NativeSessionTokens = {
  ...TOKENS,
  accessToken: `pp_at_v1.${SECOND_OPAQUE}`,
  refreshToken: `pp_rt_v1.${SECOND_OPAQUE}`,
};

function memoryPorts(initialMarker: string | null = null, initialVault: string | null = null) {
  const secure = new Map<string, string>();
  const marker = new Map<string, string>();
  if (initialVault !== null) secure.set(NATIVE_AUTH_VAULT_KEY, initialVault);
  if (initialMarker !== null) marker.set(NATIVE_AUTH_INSTALL_MARKER_KEY, initialMarker);
  const events: string[] = [];
  const secureStore: NativeSecureStorePort = {
    isAvailable: vi.fn(async () => true),
    read: vi.fn(async (key) => secure.get(key) ?? null),
    write: vi.fn(async (key, value) => {
      events.push(`secure-write:${key}`);
      secure.set(key, value);
    }),
    remove: vi.fn(async (key) => {
      events.push(`secure-remove:${key}`);
      secure.delete(key);
    }),
  };
  const installMarker: NativeInstallMarkerPort = {
    read: vi.fn(async (key) => marker.get(key) ?? null),
    write: vi.fn(async (key, value) => {
      events.push(`marker-write:${key}`);
      marker.set(key, value);
    }),
  };
  return { secure, marker, events, secureStore, installMarker };
}

describe('Native auth SecureStore vault', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('uses exactly one versioned credential record and writes no secret to the install marker', async () => {
    const ports = memoryPorts();
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vault.saveSignupHandoff(`pp_sc_v1.${OPAQUE}`, '2026-08-15T07:40:00Z', {
      verifier: VERIFIER,
      signupTicket: null,
    });

    expect([...ports.marker.entries()]).toEqual([
      [NATIVE_AUTH_INSTALL_MARKER_KEY, NATIVE_AUTH_INSTALL_MARKER_VALUE],
    ]);
    expect([...ports.secure.keys()]).toEqual([NATIVE_AUTH_VAULT_KEY]);
    expect(parseNativeAuthVault(ports.secure.get(NATIVE_AUTH_VAULT_KEY)!)).toEqual(
      vault.snapshot(),
    );
  });

  it('best-effort removes an iOS keychain survivor before creating a missing install marker', async () => {
    const raw = JSON.stringify({
      schemaVersion: '1',
      refresh: { refreshToken: `pp_rt_v1.${OPAQUE}`, pendingRequestId: null },
      handoff: null,
    });
    const ports = memoryPorts(null, raw);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);

    await expect(vault.initialize()).resolves.toEqual({
      schemaVersion: '1',
      refresh: null,
      handoff: null,
    });
    expect(ports.events).toEqual([
      `secure-remove:${NATIVE_AUTH_VAULT_KEY}`,
      `marker-write:${NATIVE_AUTH_INSTALL_MARKER_KEY}`,
    ]);
  });

  it('preserves a newer handoff when stale cleanup selects an older verifier', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await vault.saveLoginHandoff(newer, 'archive', '2026-08-15T07:31:00Z');

    await vault.clearSelectedHandoff({ verifier: VERIFIER, signupTicket: null });
    expect(vault.snapshot().handoff?.verifier).toBe(newer);
  });

  it('atomically installs a refresh successor while clearing only the selected handoff', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });

    expect(vault.snapshot()).toEqual({
      schemaVersion: '1',
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: null,
    });
  });

  it('does not write or replace refresh state for a stale handoff response', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await vault.saveLoginHandoff(newer, 'archive', '2026-08-15T07:31:00Z');
    const writes = vi.mocked(ports.secureStore.write).mock.calls.length;

    const result = await vault.saveIssuedSession(TOKENS, {
      verifier: VERIFIER,
      signupTicket: null,
    });

    expect(result.applied).toBe(false);
    expect(vi.mocked(ports.secureStore.write)).toHaveBeenCalledTimes(writes);
    expect(vault.snapshot()).toMatchObject({
      refresh: null,
      handoff: { verifier: newer, returnTarget: 'archive', signup: null },
    });
  });

  it('installs a refresh successor only for the exact durable request pair', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });
    const requestId = 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA';
    const selection = { refreshToken: TOKENS.refreshToken, pendingRequestId: requestId };
    await vault.markRefreshPending(requestId, {
      refreshToken: TOKENS.refreshToken,
      pendingRequestId: null,
    });

    expect((await vault.saveRefreshSuccessor(SECOND_TOKENS, selection)).applied).toBe(true);
    const writes = vi.mocked(ports.secureStore.write).mock.calls.length;
    expect((await vault.saveRefreshSuccessor(TOKENS, selection)).applied).toBe(false);
    expect(vi.mocked(ports.secureStore.write)).toHaveBeenCalledTimes(writes);
    expect(vault.snapshot().refresh).toEqual({
      refreshToken: SECOND_TOKENS.refreshToken,
      pendingRequestId: null,
    });
  });

  it('clears only operation-selected session components and preserves newer vault state', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });
    const selection = {
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: null,
    };
    const newer = 'BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA';
    await vault.saveLoginHandoff(newer, 'archive', '2026-08-15T07:31:00Z');

    expect((await vault.clearSelectedSession(selection)).applied).toBe(true);
    expect(vault.snapshot()).toMatchObject({
      refresh: null,
      handoff: { verifier: newer, returnTarget: 'archive' },
    });

    await vault.saveIssuedSession(SECOND_TOKENS, {
      verifier: newer,
      signupTicket: null,
    });
    const writes = vi.mocked(ports.secureStore.write).mock.calls.length;
    expect((await vault.clearSelectedSession(selection)).applied).toBe(false);
    expect(vi.mocked(ports.secureStore.write)).toHaveBeenCalledTimes(writes);
    expect(vault.snapshot().refresh?.refreshToken).toBe(SECOND_TOKENS.refreshToken);
  });

  it('does not let an old session cleanup use a matching handoff to clear a newer refresh', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });
    const oldSelection = {
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: { verifier: VERIFIER, signupTicket: null },
    };
    await vault.saveLoginHandoff(VERIFIER, 'archive', '2026-08-15T07:31:00Z');
    await vault.saveIssuedSession(SECOND_TOKENS, {
      verifier: VERIFIER,
      signupTicket: null,
    });
    await vault.saveLoginHandoff(VERIFIER, 'archive', '2026-08-15T07:32:00Z');
    const writes = vi.mocked(ports.secureStore.write).mock.calls.length;

    expect((await vault.clearSelectedSession(oldSelection)).applied).toBe(false);
    expect(vi.mocked(ports.secureStore.write)).toHaveBeenCalledTimes(writes);
    expect(vault.snapshot()).toMatchObject({
      refresh: { refreshToken: SECOND_TOKENS.refreshToken, pendingRequestId: null },
      handoff: { verifier: VERIFIER, returnTarget: 'archive' },
    });
  });

  it('keeps an independent handoff during refresh rotation and clears only refresh invalidation', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    await vault.saveLoginHandoff(VERIFIER, 'map', '2026-08-15T07:30:00Z');
    await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });
    await vault.saveLoginHandoff(VERIFIER, 'map', '2026-08-15T07:30:00Z');
    await vault.markRefreshPending('pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA', {
      refreshToken: TOKENS.refreshToken,
      pendingRequestId: null,
    });
    await vault.clearRefreshPending();

    expect(vault.snapshot().refresh).toBeNull();
    expect(vault.snapshot().handoff).toMatchObject({ verifier: VERIFIER, returnTarget: 'map' });
    expect(ports.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(NATIVE_AUTH_INSTALL_MARKER_VALUE);
  });

  it.each([
    '{"schemaVersion":"1","schemaVersion":"1","refresh":null,"handoff":null}',
    '{"schemaVersion":"1","refresh":null,"handoff":null,"extra":true}',
    '{"schemaVersion":"2","refresh":null,"handoff":null}',
    '{"schemaVersion":"1","refresh":null,"handoff":{"verifier":"secret","returnTarget":"me","createdAt":"2026-08-15T07:30:00Z","signup":null}}',
  ])('rejects corrupt, duplicate or widened vault JSON', (raw) => {
    expect(() => parseNativeAuthVault(raw)).toThrow(NativeAuthVaultFailure);
  });

  it('supports explicit local cleanup even when corrupt initialization never became loaded', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE, '{broken');
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await expect(vault.initialize()).rejects.toMatchObject({ kind: 'corrupt' });
    await expect(vault.clearAllLocal()).resolves.toEqual({
      schemaVersion: '1',
      refresh: null,
      handoff: null,
    });
    expect(ports.secure.has(NATIVE_AUTH_VAULT_KEY)).toBe(false);
  });

  it('linearizes explicit cleanup after an already queued credential write', async () => {
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE);
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    await vault.initialize();
    let releaseWrite!: () => void;
    vi.mocked(ports.secureStore.write).mockImplementationOnce(
      (key, value) =>
        new Promise<void>((resolve) => {
          releaseWrite = () => {
            ports.secure.set(key, value);
            resolve();
          };
        }),
    );

    const write = vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
    await vi.waitFor(() => expect(ports.secureStore.write).toHaveBeenCalledTimes(1));
    const clear = vault.clearAllLocal();
    expect(ports.secureStore.remove).not.toHaveBeenCalled();

    releaseWrite();
    await write;
    await clear;

    expect(ports.secure.has(NATIVE_AUTH_VAULT_KEY)).toBe(false);
    expect(vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
    expect(ports.marker.get(NATIVE_AUTH_INSTALL_MARKER_KEY)).toBe(NATIVE_AUTH_INSTALL_MARKER_VALUE);
  });

  it('linearizes explicit cleanup after a deferred initialization read', async () => {
    const raw = JSON.stringify({
      schemaVersion: '1',
      refresh: { refreshToken: TOKENS.refreshToken, pendingRequestId: null },
      handoff: null,
    });
    const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE, raw);
    let releaseRead!: () => void;
    vi.mocked(ports.secureStore.read).mockImplementationOnce(
      (key) =>
        new Promise<string | null>((resolve) => {
          releaseRead = () => resolve(ports.secure.get(key) ?? null);
        }),
    );
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);

    const initialize = vault.initialize();
    await vi.waitFor(() => expect(ports.secureStore.read).toHaveBeenCalledTimes(1));
    const clear = vault.clearAllLocal();
    releaseRead();
    await initialize;
    await clear;

    expect(ports.secure.has(NATIVE_AUTH_VAULT_KEY)).toBe(false);
    expect(vault.snapshot()).toEqual({ schemaVersion: '1', refresh: null, handoff: null });
  });
});

it('accepts only the exact Apple handoff extension and preserves legacy Kakao bytes', async () => {
  const ports = memoryPorts();
  const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
  await vault.initialize();
  await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
  const legacy = ports.secure.get(NATIVE_AUTH_VAULT_KEY)!;
  expect(legacy).toBe(
    JSON.stringify({
      schemaVersion: '1',
      refresh: null,
      handoff: {
        verifier: VERIFIER,
        returnTarget: 'me',
        createdAt: '2026-08-15T07:30:00Z',
        signup: null,
      },
    }),
  );
  expect(parseNativeAuthVault(legacy).handoff?.provider).toBeUndefined();
  await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z', 'apple');
  const apple = ports.secure.get(NATIVE_AUTH_VAULT_KEY)!;
  expect(parseNativeAuthVault(apple).handoff?.provider).toBe('apple');
  for (const extra of [
    { provider: 'kakao' },
    { provider: 'other' },
    { user: 'raw-user' },
    { identityToken: 'e30.e30.c2ln' },
    { nonce: VERIFIER },
  ]) {
    const record = JSON.parse(apple);
    Object.assign(record.handoff, extra);
    expect(() => parseNativeAuthVault(JSON.stringify(record))).toThrow(NativeAuthVaultFailure);
  }
});

it('fences the import binding before credential removal and completes logout if its projection fails', async () => {
  const ports = memoryPorts();
  const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
  const installationGeneration = '20000000-0000-4000-8000-000000000001';
  let revision = 1;
  let binding: string | null = null;
  const transition = vi.fn(async (_expected, next: string) => {
    const { state } = JSON.parse(next);
    ports.events.push(`import:${state}`);
    binding = next;
    return true;
  });
  vault.configureImportBinding({
    native: async () => ({
      prepareImportInstallation: async () => installationGeneration,
      readImportBinding: async () => binding === null ? null : { kind: 'current', bindingJson: binding },
      transitionImportBinding: transition,
      hasImportHandoff: async () => false,
      peekImportHandoff: async () => null,
      consumeImportHandoff: async () => false,
    }),
    now: Date.now,
    digest: async () => 'a'.repeat(64),
    createId: async () => `20000000-0000-4000-8000-${String(++revision).padStart(12, '0')}`,
  });
  await vault.initialize();
  await vault.confirmImportBinding('ANONYMOUS', () => true);
  await vault.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
  await vault.saveIssuedSession(TOKENS, { verifier: VERIFIER, signupTicket: null });
  await vault.confirmImportBinding('AUTHENTICATED', () => true);
  expect(JSON.parse(binding!).state).toBe('AUTHENTICATED');
  ports.events.length = 0;
  transition.mockImplementationOnce(async () => {
    ports.events.push('import:fence-failed');
    throw new Error('Synthetic local protection failure');
  });
  expect((await vault.clearAllLocal()).refresh).toBeNull();
  expect(ports.events[0]).toBe('import:fence-failed');
  expect(ports.events.indexOf('import:UNKNOWN')).toBeLessThan(ports.events.indexOf(`secure-remove:${NATIVE_AUTH_VAULT_KEY}`));
  expect(ports.secure.has(NATIVE_AUTH_VAULT_KEY)).toBe(false);
});

it('keeps extraction journal identity through credential rotation and restart, then separates a new login', async () => {
  const {createHash} = await import('node:crypto');
  const ports = memoryPorts(NATIVE_AUTH_INSTALL_MARKER_VALUE, JSON.stringify({
    schemaVersion: '1', refresh: {refreshToken: TOKENS.refreshToken, pendingRequestId: null}, handoff: null,
  }));
  const createId = vi.fn()
    .mockReturnValueOnce('19500000-0000-4000-8000-000000000021')
    .mockReturnValueOnce('19500000-0000-4000-8000-000000000022');
  const make = () => {
    const vault = new NativeAuthVault(ports.secureStore, ports.installMarker);
    vault.configureExtractionSessionScope({digest: async value => createHash('sha256').update(new TextEncoder().encode(value)).digest('hex'), createId});
    return vault;
  };
  const current = () => true;
  const active = make();
  await active.initialize();
  const owner = await active.extractionJournalOwner(current);
  await active.saveRefreshSuccessor(SECOND_TOKENS, {refreshToken: TOKENS.refreshToken, pendingRequestId: null});
  expect(await active.extractionJournalOwner(current)).toBe(owner);
  const restarted = make();
  await restarted.initialize();
  expect(await restarted.extractionJournalOwner(current)).toBe(owner);
  const key = 'pinpop.auth.extraction-scope.v1';
  const marker = ports.secure.get(key);
  expect(marker).not.toContain(SECOND_TOKENS.refreshToken);
  await restarted.clearAllLocal();
  expect(await restarted.extractionJournalOwner(current)).toBeNull();
  await restarted.saveLoginHandoff(VERIFIER, 'me', '2026-08-15T07:30:00Z');
  await restarted.saveIssuedSession(TOKENS, {verifier: VERIFIER, signupTicket: null});
  expect(await restarted.extractionJournalOwner(current)).toBe('19500000-0000-4000-8000-000000000022');
  expect(createId).toHaveBeenCalledTimes(2);
});
