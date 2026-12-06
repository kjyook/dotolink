import {
  ODD_EVEN_LOSS_LIMIT,
  ODD_EVEN_STAKES,
  type PlaygroundState,
} from '@pinpop/shared/acorn-playground';

export type StakeBlock = 'ODD_EVEN_CLOSED' | 'INSUFFICIENT_BALANCE' | 'DAILY_LOSS_LIMIT';

/**
 * Display mirror of the server's R11 admission order for a new round (playground-v2 has no profit
 * cap). The server stays the authority; this only keeps buttons honest (the wallet BALANCE_LIMIT
 * check stays server-side).
 */
export function stakeBlock(
  state: Pick<PlaygroundState, 'oddEven'>,
  stake: number,
  balance: number,
  netToday = state.oddEven.netToday,
): StakeBlock | null {
  if (state.oddEven.status === 'CLOSED') return 'ODD_EVEN_CLOSED';
  if (stake > balance) return 'INSUFFICIENT_BALANCE';
  if (-netToday + stake > ODD_EVEN_LOSS_LIMIT) return 'DAILY_LOSS_LIMIT';
  return null;
}

/** True when at least one stake can start a new round today. */
export function oddEvenStakeAllowed(state: Pick<PlaygroundState, 'oddEven' | 'balance'>): boolean {
  return oddEvenBlock(state) === null;
}

/** Why no stake can start a round (the smallest stake's block), or null when one can. */
export function oddEvenBlock(state: Pick<PlaygroundState, 'oddEven' | 'balance'>): StakeBlock | null {
  return stakeBlock(state, ODD_EVEN_STAKES[0], state.balance);
}
