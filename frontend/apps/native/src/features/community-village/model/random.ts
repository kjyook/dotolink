/** Deterministic PRNG (mulberry32) so every trajectory is a pure function of seed and time. */
export function seededRandom(seed: number) {
  'worklet';
  let state = seed >>> 0;
  return () => {
    'worklet';
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function between(random: () => number, min: number, max: number) {
  'worklet';
  return min + random() * (max - min);
}
