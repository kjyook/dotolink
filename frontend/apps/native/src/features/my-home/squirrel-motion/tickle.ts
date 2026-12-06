export const SQUIRREL_TICKLE_SECONDS = 1.8;

export const STILL_SQUIRREL_TICKLE = {
  eyes: 0,
  head: 0,
  tuck: 0,
  shoulder: 0,
  tail: 0,
};

const tracks = {
  eyes: [
    [0, 0],
    [0.18, 0.95],
    [0.32, 1],
    [1.1, 1],
    [1.8, 0],
  ],
  head: [
    [0, 0],
    [0.14, -0.006],
    [0.34, 0.02],
    [0.51, 0.012],
    [0.68, 0.021],
    [1.05, 0.014],
    [1.8, 0],
  ],
  tuck: [
    [0, 0],
    [0.15, 0.6],
    [0.34, 2.8],
    [0.51, 1.8],
    [0.68, 2.6],
    [1.03, 1.2],
    [1.8, 0],
  ],
  shoulder: [
    [0, 0],
    [0.34, 1.6],
    [0.51, 0.8],
    [0.68, 1.2],
    [1.1, 0.4],
    [1.8, 0],
  ],
  tail: [
    [0, 0],
    [0.18, 0],
    [0.7, 5.5],
    [1.8, 0],
  ],
} as const;

function sampleTrack(keys: readonly (readonly [number, number])[], seconds: number) {
  'worklet';
  if (seconds <= 0 || seconds >= SQUIRREL_TICKLE_SECONDS) return 0;
  for (let i = 1; i < keys.length; i++) {
    const a = keys[i - 1]!,
      b = keys[i]!;
    if (seconds <= b[0]) {
      const x = (seconds - a[0]) / (b[0] - a[0]);
      // Zero velocity and acceleration at each authored pose, without a looping shake.
      const eased = x * x * x * (x * (x * 6 - 15) + 10);
      return a[1] + (b[1] - a[1]) * eased;
    }
  }
  return 0;
}

/** The approved mouth-free reaction, shared by every palette and costume geometry. */
export function squirrelTickleAt(seconds: number) {
  'worklet';
  return {
    eyes: sampleTrack(tracks.eyes, seconds),
    head: sampleTrack(tracks.head, seconds),
    tuck: sampleTrack(tracks.tuck, seconds),
    shoulder: sampleTrack(tracks.shoulder, seconds),
    tail: sampleTrack(tracks.tail, seconds),
  };
}
