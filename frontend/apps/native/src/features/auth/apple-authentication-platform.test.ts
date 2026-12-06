import { beforeEach, describe, expect, it, vi } from 'vitest';
const os = vi.hoisted(() => ({
  isAvailableAsync: vi.fn(),
  signInAsync: vi.fn(),
  getCredentialStateAsync: vi.fn(),
  addRevokeListener: vi.fn(),
  remove: vi.fn(),
}));
vi.mock('expo-apple-authentication', () => ({
  ...os,
  AppleAuthenticationScope: { EMAIL: 0, FULL_NAME: 1 },
  AppleAuthenticationCredentialState: { REVOKED: 0, AUTHORIZED: 1, NOT_FOUND: 2, TRANSFERRED: 3 },
}));
import { createAppleAuthenticationPort } from './apple-authentication-platform';
const proof = {
  authorizationCode: 'synthetic-code',
  identityToken: 'e30.e30.c2ln',
  state: 'state',
  user: 'private-os-user',
  email: 'private@email.invalid',
  fullName: { givenName: 'private' },
};
describe('Apple OS port', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    os.signInAsync.mockResolvedValue(proof);
    os.getCredentialStateAsync.mockResolvedValue(1);
    os.addRevokeListener.mockReturnValue({ remove: os.remove });
  });
  it('has no Android or Web entry and requests EMAIL only with exact server nonce/state', async () => {
    expect(createAppleAuthenticationPort('android')).toBeUndefined();
    expect(createAppleAuthenticationPort('web')).toBeUndefined();
    const port = createAppleAuthenticationPort('ios')!;
    const result = await port.authenticate({ state: 'state', nonce: 'nonce' });
    expect(os.signInAsync).toHaveBeenCalledExactlyOnceWith({
      requestedScopes: [0],
      state: 'state',
      nonce: 'nonce',
    });
    expect(result).toEqual({
      kind: 'credential',
      state: 'state',
      authorizationCode: proof.authorizationCode,
      identityToken: proof.identityToken,
    });
    expect(JSON.stringify(result)).not.toContain('private');
  });
  it.each([0, 2, 3])('projects confirmed OS credential state %s as revocation', async (state) => {
    os.getCredentialStateAsync.mockResolvedValue(state);
    expect(
      await createAppleAuthenticationPort('ios')!.authenticate({ state: 'state', nonce: 'nonce' }),
    ).toEqual({ kind: 'revoked' });
  });
  it('does not confuse lookup errors with revoke and redacts OS failure messages', async () => {
    os.getCredentialStateAsync.mockRejectedValue(new Error('simulator unavailable'));
    expect(
      (await createAppleAuthenticationPort('ios')!.authenticate({ state: 'state', nonce: 'nonce' }))
        .kind,
    ).toBe('credential');
    os.signInAsync.mockRejectedValueOnce({ code: 'ERR_REQUEST_CANCELED', private: 'sensitive' });
    expect(
      await createAppleAuthenticationPort('ios')!.authenticate({ state: 'state', nonce: 'nonce' }),
    ).toEqual({ kind: 'cancelled' });
    os.signInAsync.mockRejectedValueOnce(new Error('private OS details'));
    await expect(
      createAppleAuthenticationPort('ios')!.authenticate({ state: 'state', nonce: 'nonce' }),
    ).rejects.toThrow('Apple authentication unavailable');
  });
  it('registers and removes the revoke listener without retaining OS identity', () => {
    const listener = vi.fn();
    const remove = createAppleAuthenticationPort('ios')!.subscribeRevocation(listener);
    os.addRevokeListener.mock.calls[0]![0]();
    expect(listener).toHaveBeenCalledOnce();
    remove();
    expect(os.remove).toHaveBeenCalledOnce();
  });
});
