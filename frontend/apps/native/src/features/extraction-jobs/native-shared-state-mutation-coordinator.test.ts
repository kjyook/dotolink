import { describe, expect, it } from 'vitest';

import { enqueueNativeSharedStateMutation, withNativeSharedStateTransactions } from './native-shared-state-mutation-coordinator';

describe('native shared-state mutation coordinator', () => {
  it('finishes old cleanup before a new-login device mutation can enter the vault', async () => {
    const order: string[] = [];
    let finishCleanup!: () => void;
    const cleanupGate = new Promise<void>((resolve) => {
      finishCleanup = resolve;
    });

    const cleanup = enqueueNativeSharedStateMutation(async () => {
      order.push('cleanup-start');
      await cleanupGate;
      order.push('cleanup-finish');
    });
    const newDeviceMutation = enqueueNativeSharedStateMutation(async () => {
      order.push('new-device-mutation');
    });

    for (let index = 0; index < 10 && order.length === 0; index += 1) {
      await Promise.resolve();
    }
    expect(order).toEqual(['cleanup-start']);
    finishCleanup();
    await Promise.all([cleanup, newDeviceMutation]);
    expect(order).toEqual(['cleanup-start', 'cleanup-finish', 'new-device-mutation']);
  });

  it('continues the queue after a failed mutation', async () => {
    await expect(
      enqueueNativeSharedStateMutation(async () => {
        throw new Error('expected');
      }),
    ).rejects.toThrow('expected');
    await expect(
      enqueueNativeSharedStateMutation(async () => 'next'),
    ).resolves.toBe('next');
  });
  it('holds an already-started bridge write until it settles before logout clear', async () => {
    const events: string[] = [];
    let finish!: () => void;
    const controller = new AbortController();
    const module = withNativeSharedStateTransactions({ writeJournal: async () => {
      events.push('write-start');
      await new Promise<void>(resolve => { finish = resolve; });
      events.push('write-finish');
    } }, controller.signal);
    const write = module.writeJournal().catch(() => events.push('cancelled'));
    for (let n = 0; n < 10; n++) await Promise.resolve();
    controller.abort();
    const clear = enqueueNativeSharedStateMutation(async () => { events.push('clear'); });
    for (let n = 0; n < 10; n++) await Promise.resolve();
    expect(events).toEqual(['write-start']);
    finish();
    await Promise.all([write, clear]);
    expect(events.indexOf('write-finish')).toBeLessThan(events.indexOf('clear'));
    await expect(module.writeJournal()).rejects.toThrow('cancelled');
    expect(events.filter(event => event === 'write-start')).toHaveLength(1);
  });

});
