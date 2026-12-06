/** One village day lasts 48 seconds so the light change is noticeable (approved prototype pace). */
export const VILLAGE_DAY_MS = 48_000;
/** Reduce Motion advances the static scene in 4-second steps (12 steps per day). */
export const VILLAGE_REDUCED_STEP_MS = 4_000;

export interface VillagePhase {
  readonly dark: number;
  readonly golden: number;
  readonly dawn: number;
  readonly sun: number;
  readonly lightOn: number;
}

export function clamp01(value: number) {
  'worklet';
  return Math.min(1, Math.max(0, value));
}

export function smoothstep(edge0: number, edge1: number, x: number) {
  'worklet';
  const t = clamp01((x - edge0) / (edge1 - edge0));
  return t * t * (3 - 2 * t);
}

/** τ ∈ [0,1) from the device wall clock; τ=0 is the prototype's morning start. */
export function villageTau(wallMs: number) {
  'worklet';
  if (!Number.isFinite(wallMs)) return 0;
  const offset = ((wallMs % VILLAGE_DAY_MS) + VILLAGE_DAY_MS) % VILLAGE_DAY_MS;
  return offset / VILLAGE_DAY_MS;
}

/** Wall time snapped to the Reduce Motion step so the static scene changes in discrete stages. */
export function reducedWallMs(wallMs: number) {
  'worklet';
  return Math.floor(wallMs / VILLAGE_REDUCED_STEP_MS) * VILLAGE_REDUCED_STEP_MS;
}

/**
 * Scene time on the UI thread: the wall-clock anchor plus frame time elapsed since the
 * anchor, so the day continues across tab visits instead of restarting.
 */
export function anchoredWallMs(wallAnchorMs: number, frameAnchorMs: number, frameMs: number) {
  'worklet';
  return wallAnchorMs + Math.max(0, frameMs - frameAnchorMs);
}

export function villagePhase(tau: number): VillagePhase {
  'worklet';
  const dark = smoothstep(0.46, 0.58, tau) * (1 - smoothstep(0.86, 0.97, tau));
  const golden = smoothstep(0.34, 0.46, tau) * (1 - smoothstep(0.5, 0.6, tau));
  const dawn = smoothstep(0.82, 0.9, tau) * (1 - smoothstep(0.93, 1, tau));
  const sun = clamp01(1 - smoothstep(0.42, 0.56, tau) + smoothstep(0.9, 1, tau));
  return { dark, golden, dawn, sun, lightOn: clamp01(dark * 1.15 + golden * 0.35) };
}
