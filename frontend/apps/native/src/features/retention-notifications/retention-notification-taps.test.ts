import type { RetentionDestination } from '@pinpop/shared/retention-notification';
import { describe, expect, it, vi } from 'vitest';
import { RetentionNotificationTaps, parseNativeRetentionPush } from './index';

const locator = 'A'.repeat(43);
const cardId = '8d959f5c-e07b-45ca-a549-0818e653639a';
const payload = { aps: { alert: { title: '도토링크', body: '이번 주말에 방문 어때요?' } }, family: 'retention.v1', locator };

type Options = Parameters<RetentionNotificationTaps['update']>[0];

function setup(destination: RetentionDestination | null = { destination: 'APP_HOME' }) {
  const taps = new RetentionNotificationTaps();
  const resolve = vi.fn<Options['resolve']>(async () => destination);
  const onDestination = vi.fn<Options['onDestination']>();
  const options: Options = { enabled: true, session: 'owned', ready: true, owner: 5, binding: '1:1', resolve, onDestination };
  return { taps, resolve, onDestination, options };
}

describe('iOS retention notification taps', () => {
  it.each([
    { destination: 'CARD_DETAIL', cardId },
    { destination: 'LIBRARY' },
    { destination: 'APP_HOME' },
  ] as const)('resolves a cold tap after session restoration and ignores a duplicate warm tap for $destination', async destination => {
    const { taps, resolve, onDestination, options } = setup(destination);
    taps.update({ ...options, session: 'restoring', ready: false, owner: 0 });
    taps.consume('notification-1', payload);
    expect(resolve).not.toHaveBeenCalled();
    taps.update({ ...options, session: 'restoring', ready: false, owner: 1, binding: '1:2' });
    expect(resolve).not.toHaveBeenCalled();
    taps.update(options);
    taps.consume('notification-1', payload);

    await vi.waitFor(() => expect(onDestination).toHaveBeenCalledExactlyOnceWith(destination, expect.any(Function)));
    expect(resolve).toHaveBeenCalledExactlyOnceWith(5, locator, expect.any(AbortSignal));
  });

  it('checks the full APNs envelope and drops disabled, signed-out and unresolved taps', async () => {
    const { taps, resolve, onDestination, options } = setup(null);
    expect(parseNativeRetentionPush(payload)).toEqual({ family: 'retention.v1', locator });
    expect(parseNativeRetentionPush({ ...payload, cardId })).toBeNull();
    expect(parseNativeRetentionPush({ ...payload, family: 'retention.v2' })).toBeNull();
    expect(parseNativeRetentionPush({ ...payload, aps: { alert: { title: '제목', body: '내용', cardId } } })).toBeNull();

    taps.update({ ...options, enabled: false });
    taps.consume('off', payload);
    taps.update({ ...options, session: 'none', ready: false });
    taps.consume('old-account-notification', payload);
    taps.update(options);
    taps.consume('old-account-notification', payload);
    taps.consume('invalid', { ...payload, locator: 'raw-id' });
    expect(resolve).not.toHaveBeenCalled();

    taps.consume('expired', payload);
    await Promise.resolve();
    expect(resolve).toHaveBeenCalledOnce();
    expect(onDestination).not.toHaveBeenCalled();
  });

  it('cancels in-flight resolution on account change and suppresses a stale route callback', async () => {
    const { taps, resolve, onDestination, options } = setup();
    let finish!: (value: RetentionDestination) => void;
    resolve.mockImplementationOnce(() => new Promise(ok => { finish = ok; }));
    taps.update(options);
    taps.consume('account-a', payload);
    const signal = resolve.mock.calls[0]![2];
    taps.update({ ...options, owner: 6, binding: '2:1' });
    expect(signal.aborted).toBe(true);
    finish({ destination: 'CARD_DETAIL', cardId });
    await Promise.resolve();
    expect(onDestination).not.toHaveBeenCalled();

    taps.consume('account-b', payload);
    await vi.waitFor(() => expect(onDestination).toHaveBeenCalledOnce());
    const current = onDestination.mock.calls[0]![1];
    expect(current()).toBe(true);
    taps.update({ ...options, owner: 6, binding: '3:1' });
    expect(current()).toBe(false);
  });

  it('does not hand a tap received during warm refresh to a different account', async () => {
    const { taps, resolve, options } = setup();
    taps.update(options);
    taps.update({ ...options, session: 'restoring', ready: false });
    taps.consume('during-refresh', payload);
    taps.update({ ...options, owner: 6, binding: '2:1' });
    await Promise.resolve();
    expect(resolve).not.toHaveBeenCalled();
  });

  it('does not replay the stored iOS response when the primary content unmounts and returns', async () => {
    const { taps, resolve, onDestination, options } = setup();
    taps.update(options);
    taps.consume('already-opened', payload);
    await vi.waitFor(() => expect(onDestination).toHaveBeenCalledOnce());

    taps.stop();
    taps.update(options);
    taps.consume('already-opened', payload);
    expect(resolve).toHaveBeenCalledOnce();
    taps.consume('new-notification', payload);
    await vi.waitFor(() => expect(onDestination).toHaveBeenCalledTimes(2));
  });

  it('allows the newest warm tap to cancel the prior request in the same session', async () => {
    const { taps, resolve, onDestination, options } = setup({ destination: 'LIBRARY' });
    let finish!: (value: RetentionDestination) => void;
    resolve.mockImplementationOnce(() => new Promise(ok => { finish = ok; }));
    taps.update(options);
    taps.consume('first', payload);
    taps.consume('second', { ...payload, locator: 'E'.repeat(43) });
    finish({ destination: 'CARD_DETAIL', cardId });
    await vi.waitFor(() => expect(onDestination).toHaveBeenCalledExactlyOnceWith(
      { destination: 'LIBRARY' }, expect.any(Function),
    ));
    expect(resolve.mock.calls[0]![2].aborted).toBe(true);
  });
});
