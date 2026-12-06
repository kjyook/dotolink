import type { ScratchPrize } from '@pinpop/shared/acorn-playground';

/** Presentation symbols: prize symbols plus a blank tile used only for a losing ticket. */
export type ScratchSymbol = 'acorn5' | 'acorn10' | 'acorn30' | 'trophy100' | 'blank';
export const PRIZE_SYMBOL: Readonly<Record<Exclude<ScratchPrize, 0>, ScratchSymbol>> = {
  5: 'acorn5',
  10: 'acorn10',
  30: 'acorn30',
  100: 'trophy100',
};
const PRIZE_SYMBOLS: readonly ScratchSymbol[] = ['acorn5', 'acorn10', 'acorn30', 'trophy100'];

/** FNV-1a seeded xorshift so the same ticket always shows the same board. */
function random(seed: string): () => number {
  let h = 0x811c9dc5;
  for (let i = 0; i < seed.length; i += 1) h = Math.imul(h ^ seed.charCodeAt(i), 0x01000193) >>> 0;
  let x = h || 1;
  return () => {
    x ^= x << 13;
    x >>>= 0;
    x ^= x >>> 17;
    x ^= x << 5;
    x >>>= 0;
    return x / 0x1_0000_0000;
  };
}

/**
 * 3×3 board for a server-decided prize: a win shows its symbol exactly three times and every
 * other symbol twice; a loss shows each prize symbol twice and one blank. Display only.
 */
export function scratchLayout(ticketId: string, prize: ScratchPrize): readonly ScratchSymbol[] {
  const cells: ScratchSymbol[] = [];
  if (prize === 0) {
    for (const symbol of PRIZE_SYMBOLS) cells.push(symbol, symbol);
    cells.push('blank');
  } else {
    const winner = PRIZE_SYMBOL[prize];
    cells.push(winner, winner, winner);
    for (const symbol of PRIZE_SYMBOLS) if (symbol !== winner) cells.push(symbol, symbol);
  }
  const next = random(ticketId);
  for (let i = cells.length - 1; i > 0; i -= 1) {
    const j = Math.floor(next() * (i + 1));
    [cells[i], cells[j]] = [cells[j]!, cells[i]!];
  }
  return cells;
}

/** Share of the 9 cells the finger has touched before the whole ticket reveals itself. */
export const SCRATCH_AUTO_REVEAL_CELLS = 6;
