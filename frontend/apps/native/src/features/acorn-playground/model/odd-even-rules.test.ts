import { describe, expect, it } from 'vitest';
import { oddEvenBlock, oddEvenStakeAllowed, stakeBlock } from './odd-even-rules';

const state = (net: number, status: 'OPEN' | 'CLOSED' = 'OPEN', balance = 100) => ({
  balance,
  oddEven: { status, closedReason: null, netToday: net, lossLimit: 60 as const, lossStreak: 0, openChain: null },
});

describe('odd-even admission mirror (R11 order)', () => {
  it('blocks in the server order: closed, balance, loss limit; never on profit', () => {
    expect(stakeBlock(state(0, 'CLOSED'), 5, 100)).toBe('ODD_EVEN_CLOSED');
    expect(stakeBlock(state(0), 20, 10)).toBe('INSUFFICIENT_BALANCE');
    expect(stakeBlock(state(-50), 20, 100)).toBe('DAILY_LOSS_LIMIT');
    expect(stakeBlock(state(-50), 10, 100)).toBeNull();
    // playground-v2: a day far above the old 30 still admits every stake.
    expect(stakeBlock(state(300), 20, 1000)).toBeNull();
  });

  it('reports whether any stake can start a round and why not', () => {
    expect(oddEvenStakeAllowed(state(300))).toBe(true);
    expect(oddEvenStakeAllowed(state(0, 'OPEN', 4))).toBe(false);
    expect(oddEvenBlock(state(0, 'OPEN', 4))).toBe('INSUFFICIENT_BALANCE');
    expect(oddEvenBlock(state(-56))).toBe('DAILY_LOSS_LIMIT');
  });
});
