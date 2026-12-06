import { AUTH_ACCESS_TOKEN_PREFIX } from '@pinpop/shared/auth';
import { describe, expect, it, vi } from 'vitest';
import { NativeRetentionNotificationRequester } from './retention-notification-request';

const origin = 'https://api.pinpop.example';
const token = AUTH_ACCESS_TOKEN_PREFIX + 'A'.repeat(43);
const locator = 'A'.repeat(43);
const binding = {
  installationId: '8d959f5c-e07b-45ca-a549-0818e653639a',
  installationGeneration: '8d959f5c-e07b-45ca-a549-0818e653639b',
  deviceRegistrationId: '8d959f5c-e07b-45ca-a549-0818e653639c',
  clientGeneration: 2,
};
const cardId = '8d959f5c-e07b-45ca-a549-0818e653639d';
const responseHeaders = { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' };
const success = () => new Response(JSON.stringify({ destination: 'CARD_DETAIL', cardId }), { headers: responseHeaders });

function fixture() {
  const fetch = vi.fn(async () => success());
  const read = vi.fn<() => Promise<typeof binding | null>>(async () => binding);
  const requester = new NativeRetentionNotificationRequester({ apiOrigin: origin, fetch }, read);
  const signal = new AbortController().signal;
  return { fetch, read, requester, signal };
}

describe('Native retention resolver', () => {
  it('posts only the locator to the exact Bearer-only path with the current installation', async () => {
    const { fetch, read, requester, signal } = fixture();
    await expect(requester.resolve(token, locator, signal, () => true))
      .resolves.toEqual({ destination: 'CARD_DETAIL', cardId });
    expect(fetch).toHaveBeenCalledExactlyOnceWith(origin + '/api/v1/native-retention-notifications/resolve', expect.objectContaining({
      method: 'POST', body: JSON.stringify({ locator }), cache: 'no-store', credentials: 'omit', redirect: 'error',
      headers: {
        Authorization: 'Bearer ' + token, Accept: 'application/json',
        'Content-Type': 'application/json', 'X-PinPop-Installation-Id': binding.installationId,
      },
    }));
    expect(read).toHaveBeenCalledTimes(2);
  });

  it('does not send a malformed locator or a tap without a current registration or account', async () => {
    const { fetch, read, requester, signal } = fixture();
    await expect(requester.resolve(token, 'bad', signal, () => true)).resolves.toBeNull();
    await expect(requester.resolve(token, locator, signal, () => false)).resolves.toBeNull();
    read.mockResolvedValueOnce(null);
    await expect(requester.resolve(token, locator, signal, () => true)).resolves.toBeNull();
    expect(fetch).not.toHaveBeenCalled();
  });

  it('drops a successful response if the installation or generation changes while resolving', async () => {
    const { read, requester, signal } = fixture();
    read.mockResolvedValueOnce(binding).mockResolvedValueOnce({ ...binding, clientGeneration: 3 });
    await expect(requester.resolve(token, locator, signal, () => true)).resolves.toBeNull();
  });

  it('fails closed on a cross-account response, unknown shape, redirect and missing no-store', async () => {
    const { fetch, requester, signal } = fixture();
    const results = [
      new Response('{"code":"NOT_FOUND"}', { status: 404, headers: responseHeaders }),
      new Response('{"destination":"APP_HOME","cardId":"unexpected"}', { headers: responseHeaders }),
      new Response('{"destination":"APP_HOME","destination":"LIBRARY"}', { headers: responseHeaders }),
      Response.redirect('https://example.test/other'),
      new Response('{"destination":"APP_HOME"}', { headers: { 'Content-Type': 'application/json' } }),
    ];
    for (const reply of results) {
      fetch.mockResolvedValueOnce(reply);
      await expect(requester.resolve(token, locator, signal, () => true)).resolves.toBeNull();
    }
  });

  it('does not return a detail when the session ends before the response arrives', async () => {
    const { fetch, requester, signal } = fixture();
    let owns = true;
    fetch.mockImplementationOnce(async () => {
      owns = false;
      return success();
    });
    await expect(requester.resolve(token, locator, signal, () => owns)).resolves.toBeNull();
  });
});
