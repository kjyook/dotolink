import { describe, expect, it, vi } from 'vitest';

vi.mock('expo-sharing', () => ({
  clearSharedPayloads: vi.fn(),
  getSharedPayloads: vi.fn(),
}));

import { discardAndroidShareSetupPractice, consumeSharedPayloads, type ExpoSharingPort } from './expo-sharing-port';

const ACCEPTED_URL = 'https://www.instagram.com/p/pinpop_share_fixture_01/';

function createPort({
  clear = () => {},
  read = () => [{ shareType: 'url', value: ACCEPTED_URL }],
}: {
  clear?: () => void;
  read?: ExpoSharingPort['getSharedPayloads'];
} = {}): ExpoSharingPort {
  return {
    clearSharedPayloads: clear,
    getSharedPayloads: read,
  };
}

describe('Expo sharing raw port consumer', () => {
  it('reads once, clears exactly once and publishes only after clear succeeds', () => {
    const order: string[] = [];
    const result = consumeSharedPayloads(
      createPort({
        clear: () => order.push('clear'),
        read: () => {
          order.push('read');
          return [{ shareType: 'url', value: ACCEPTED_URL }];
        },
      }),
    );

    expect(order).toEqual(['read', 'clear']);
    expect(result).toEqual({ kind: 'ACCEPTED_URL', url: ACCEPTED_URL });
  });

  it('clears exactly once after a read error and returns a closed safe reason', () => {
    const clear = vi.fn();
    const nativeError = new Error('private native read details');

    expect(
      consumeSharedPayloads(
        createPort({
          clear,
          read: () => {
            throw nativeError;
          },
        }),
      ),
    ).toEqual({ kind: 'REJECTED', reason: 'READ_FAILED' });
    expect(clear).toHaveBeenCalledOnce();
  });

  it('gives clear failure precedence and discards an accepted URL', () => {
    const result = consumeSharedPayloads(
      createPort({
        clear: () => {
          throw new Error('private native clear details');
        },
      }),
    );

    expect(result).toEqual({ kind: 'REJECTED', reason: 'CLEAR_FAILED' });
    expect(JSON.stringify(result)).not.toContain(ACCEPTED_URL);
  });
});

it('discards only the exact single Android practice text before product intake', () => {
  const practice = { shareType: 'text', mimeType: 'text/plain', value: '도토링크 공유 설정 연습' };
  const clear = vi.fn();
  expect(discardAndroidShareSetupPractice(createPort({ clear, read: () => [practice] }))).toBe(true);
  expect(clear).toHaveBeenCalledOnce();
  expect(discardAndroidShareSetupPractice(createPort({
    clear,
    read: () => [practice, { shareType: 'url', value: ACCEPTED_URL }],
  }))).toBe(false);
  expect(discardAndroidShareSetupPractice(createPort({ clear }))).toBe(false);
  expect(clear).toHaveBeenCalledOnce();
});
