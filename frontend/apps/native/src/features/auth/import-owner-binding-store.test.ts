import { createHash } from 'node:crypto';
import { expect, it, vi } from 'vitest';
import { NativeImportOwnerBindingStore, type NativeImportHandoffPort } from './import-owner-binding-store';
import type { NativeAuthVaultRefresh } from './auth-vault';

const at = Date.parse('2026-11-09T00:00:00Z');
const id = (n: number) => `20000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const credential = (refreshToken: string, pendingRequestId: string | null = null): NativeAuthVaultRefresh => ({ refreshToken, pendingRequestId });

function fixture() {
  const privateValues = new Map<string, string>();
  const storage = { isAvailable: async () => true, read: async (key: string) => privateValues.get(key) ?? null,
    write: vi.fn(async (key: string, value: string) => { privateValues.set(key, value); }),
    remove: vi.fn(async (key: string) => { privateValues.delete(key); }) };
  let published: string | null = null;
  let installation = id(1);
  let extractionInstallation = installation;
  let keys = 10;
  let slot: Record<string, unknown> | null = null;
  const native: NativeImportHandoffPort & {
    prepareInstallation(): Promise<{ installationGeneration: string }>;
  } = {
    prepareInstallation: async () => ({ installationGeneration: extractionInstallation }),
    prepareImportInstallation: async () => installation,
    readImportBinding: vi.fn(async () => published === null ? null : { kind: 'current' as const, bindingJson: published }),
    transitionImportBinding: vi.fn(async (expected, next, mode) => {
      if (expected !== null && JSON.stringify(JSON.parse(expected)) !== JSON.stringify(JSON.parse(published ?? 'null'))) return false;
      if (expected === null && published !== null) return false;
      const binding = JSON.parse(next);
      if (mode === 'drop') slot = null;
      else if (slot !== null) slot = { ...slot, senderBinding: binding.bindingId, revision: binding.revision,
        senderState: mode === 'claimAnonymous' ? 'AUTHENTICATED' : slot.senderState };
      published = next;
      return true;
    }),
    hasImportHandoff: async (binding) => slot !== null && binding === published,
    peekImportHandoff: vi.fn(async (binding) => slot !== null && binding === published
      ? { kind: 'pending' as const, slotJson: JSON.stringify(slot) } : null),
    consumeImportHandoff: vi.fn(async (handoffId, binding) => {
      if (slot?.handoffId !== handoffId || binding !== published) return false;
      slot = null;
      return true;
    }),
  };
  const make = () => new NativeImportOwnerBindingStore(storage, {
    native: async () => native, now: () => at,
    digest: async (value) => createHash('sha256').update(new TextEncoder().encode(value)).digest('hex'), createId: async () => id(++keys),
  });
  const share = () => {
    const binding = JSON.parse(published ?? 'null');
    slot = { handoffId: id(++keys), installationGeneration: binding.installationGeneration,
      senderBinding: binding.bindingId, senderState: binding.state, revision: binding.revision,
      createdAt: at, expiresAt: at + 900_000, url: 'https://naver.me/abcdefgh' };
  };
  return { store: make(), make, native, storage, share, published: () => published!,
    corrupt: () => {
      published = null;
      slot = null;
      vi.mocked(native.readImportBinding).mockResolvedValueOnce({ kind: 'corrupt' });
    },
    clearExtractionState: () => { extractionInstallation = id(3); },
    installAgain: () => { installation = extractionInstallation = id(2); } };
}

it('claims a confirmed anonymous share once and projects only opaque binding metadata', async () => {
  const f = fixture();
  await f.store.initialize(null, false);
  await f.store.confirm('ANONYMOUS', null, () => true);
  f.share();
  const next = credential('private refresh credential');
  await f.store.beforeMutation(null, next, 'default');
  expect(JSON.parse(f.published()).state).toBe('UNKNOWN');
  await f.store.afterMutation(next);
  await f.store.confirm('AUTHENTICATED', next, () => true);
  expect(Object.keys(JSON.parse(f.published())).sort()).toEqual(['bindingId', 'installationGeneration', 'revision', 'state']);
  expect(f.published()).not.toContain('private refresh credential');
  expect(await f.store.consume(next, () => true)).toEqual({
    kind: 'ready', url: 'https://naver.me/abcdefgh', createdAt: at, expiresAt: at + 900_000,
  });
  expect(await f.store.consume(next, () => true)).toBeNull();
});

it('restores a matching lineage through pending refresh and rotation, then clears its slot on logout', async () => {
  const f = fixture();
  const original = credential('first');
  await f.store.initialize(original, false);
  await f.store.confirm('AUTHENTICATED', original, () => true);
  const originalId = JSON.parse(f.published()).bindingId;
  f.share();
  const cold = f.make();
  await cold.initialize(original, true);
  const pending = credential('first', 'pending');
  const next = credential('rotated');
  await cold.beforeMutation(original, pending, 'refresh');
  await cold.afterMutation(pending);
  await cold.beforeMutation(pending, next, 'refresh');
  await cold.afterMutation(next);
  await cold.confirm('AUTHENTICATED', next, () => true);
  expect(JSON.parse(f.published()).bindingId).toBe(originalId);
  expect(await cold.hasPending(next)).toBe(true);
  await cold.beforeMutation(next, null, 'clear');
  await cold.afterMutation(null);
  await cold.confirm('ANONYMOUS', null, () => true);
  expect(await cold.hasPending(null)).toBe(false);
});

it('restores a fresh share after extraction clears its installation on logout', async () => {
  const f = fixture();
  const previous = credential('first owner');
  await f.store.initialize(previous, false);
  await f.store.confirm('AUTHENTICATED', previous, () => true);
  f.share();

  await f.store.beforeMutation(previous, null, 'clear');
  await f.store.afterMutation(null);
  await f.store.confirm('ANONYMOUS', null, () => true);
  f.clearExtractionState();
  expect(await f.store.hasPending(null)).toBe(false);

  const next = credential('second owner');
  await f.store.beforeMutation(null, next, 'default');
  await f.store.afterMutation(next);
  await f.store.confirm('AUTHENTICATED', next, () => true);
  f.share();

  const restarted = f.make();
  await restarted.initialize(next, true);
  await restarted.confirm('AUTHENTICATED', next, () => true);
  expect(await restarted.consume(next, () => true)).toMatchObject({ kind: 'ready', url: 'https://naver.me/abcdefgh' });
  expect(await restarted.consume(next, () => true)).toBeNull();
});

it.each(['split write', 'reinstall'])('drops prior shares after %s', async (failure) => {
  const f = fixture();
  const original = credential('first');
  await f.store.initialize(original, false);
  await f.store.confirm('AUTHENTICATED', original, () => true);
  f.share();
  const cold = f.make();
  if (failure === 'reinstall') f.installAgain();
  const next = failure === 'split write' ? credential('changed before binding commit') : original;
  await cold.initialize(next, true);
  await cold.confirm('AUTHENTICATED', next, () => true);
  expect(await cold.consume(next, () => true)).toBeNull();
});

it.each([true, false])('reports a wholly corrupt record only with the prior private lineage proof (%s)', async (same) => {
  const f = fixture();
  const prior = credential('first');
  await f.store.initialize(prior, false);
  await f.store.confirm('AUTHENTICATED', prior, () => true);
  f.share();
  f.corrupt();
  const next = same ? prior : credential('different owner');
  const cold = f.make();
  await cold.initialize(next, true);
  await cold.confirm('AUTHENTICATED', next, () => true);
  expect(await cold.consume(next, () => true)).toEqual(same ? { kind: 'reshare' } : null);
  expect(await cold.consume(next, () => true)).toBeNull();
  expect(f.native.consumeImportHandoff).not.toHaveBeenCalled();
});

it('shows a redacted reshare result only for an eligible current session after a rejected inbox read', async () => {
  const f = fixture();
  const current = credential('private refresh credential');
  await f.store.initialize(current, false);
  await f.store.confirm('AUTHENTICATED', current, () => true);
  vi.mocked(f.native.peekImportHandoff).mockResolvedValueOnce({ kind: 'reshare' });
  expect(await f.store.consume(current, () => true)).toEqual({ kind: 'reshare' });
  expect(f.native.consumeImportHandoff).not.toHaveBeenCalled();
  vi.mocked(f.native.peekImportHandoff).mockImplementationOnce(async () => {
    eligible = false;
    return { kind: 'reshare' };
  });
  let eligible = true;
  expect(await f.store.consume(current, () => eligible)).toBeNull();
  vi.mocked(f.native.peekImportHandoff).mockRejectedValueOnce(new Error('Synthetic unavailable storage'));
  expect(await f.store.consume(current, () => true)).toBeNull();
});

it('preserves an acknowledged share across a temporary presentation block, but never across owner change', async () => {
  const f = fixture();
  const current = credential('private refresh credential');
  await f.store.initialize(current, false);
  await f.store.confirm('AUTHENTICATED', current, () => true);
  f.share();
  let presenting = true;
  vi.mocked(f.native.consumeImportHandoff).mockImplementationOnce(async () => {
    presenting = false;
    return true;
  });
  expect(await f.store.consume(current, () => true, () => presenting)).toMatchObject({ kind: 'ready' });
  let owns = true;
  vi.mocked(f.native.consumeImportHandoff).mockImplementationOnce(async () => {
    owns = false;
    return true;
  });
  expect(await f.store.consume(current, () => owns)).toBeNull();
});
