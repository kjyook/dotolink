import { FOUNTAIN_POOL, LAMPS, SQUIRREL_SPOTS } from './art';
import type { VillageReaction } from './reactions';
import { PLAYGROUND_BUILDING_INDEX, type VillageTarget } from './targets';

/** The squirrel's head sparkles appear 0.38 s after the tap, beside its head. */
const SQUIRREL_SPARKLE_DELAY_MS = 380;

/** Center and radius used for the in-place Reduce Motion highlight of a target. */
function highlightOf(target: VillageTarget): readonly [number, number, number] {
  if (target.glow) return target.glow;
  if (target.kind === 'lamp') return [LAMPS[target.index]![0], LAMPS[target.index]![1], 64];
  if (target.kind === 'fountain') return [FOUNTAIN_POOL[0], 958, 90];
  const s = target.shape;
  return s.kind === 'circle' ? [s.x, s.y, s.r * 1.4] : [s.x + s.w / 2, s.y + s.h / 2, Math.max(s.w, s.h) * 0.6];
}

/**
 * Reactions a tap records. Buildings only glow (the playground also sparkles); nothing
 * navigates or opens the CTA sheet. Under Reduce Motion every target gets one in-place
 * highlight instead of moving effects.
 */
export function reactionsForTarget(target: VillageTarget, nowMs: number, seed: number, reduced: boolean): VillageReaction[] {
  const [x, y, r] = highlightOf(target);
  const base = { startMs: nowMs, seed, index: target.index, x, y, r };
  if (reduced) return [{ ...base, kind: 'highlight' }];
  switch (target.kind) {
    case 'bush': {
      const spot = SQUIRREL_SPOTS[target.index]!;
      return [{ ...base, kind: 'sparkles', index: -1, startMs: nowMs + SQUIRREL_SPARKLE_DELAY_MS, x: spot.x + 30, y: spot.y - 110 }];
    }
    case 'building':
      return target.index === PLAYGROUND_BUILDING_INDEX
        ? [{ ...base, kind: 'glow' }, { ...base, kind: 'sparkles', index: 0, seed: seed + 1 }]
        : [{ ...base, kind: 'glow' }];
    default:
      return [{ ...base, kind: target.kind }];
  }
}
