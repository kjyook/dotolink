import { BUNTING, DAPPLES, SUN_BEAMS, type Point } from './art';
import { clamp01, smoothstep } from './clock';
import { between, seededRandom } from './random';

export const STAR_COUNT = 38;
export const FIREFLY_COUNT = 16;
export const LEAF_COUNT = 10;

export interface Star { readonly x: number; readonly y: number; readonly r: number; readonly phase: number; readonly speed: number }
export interface Firefly { readonly x: number; readonly y: number; readonly a: number; readonly b: number; readonly phase: number }

const starRandom = seededRandom(0x5eed01);
export const STARS: readonly Star[] = Array.from({ length: STAR_COUNT }, () => ({
  x: between(starRandom, 10, 877), y: between(starRandom, 18, 280), r: between(starRandom, 1.2, 2.8),
  phase: between(starRandom, 0, Math.PI * 2), speed: between(starRandom, 1, 3),
}));
const flyRandom = seededRandom(0x5eed02);
export const FIREFLIES: readonly Firefly[] = Array.from({ length: FIREFLY_COUNT }, () => ({
  x: between(flyRandom, 60, 830), y: between(flyRandom, 680, 1650), a: between(flyRandom, 0.3, 0.7),
  b: between(flyRandom, 0.3, 0.7), phase: between(flyRandom, 0, Math.PI * 2),
}));

/** Ambient wind: 1 at rest, raised by bunting gusts. */
export function windOf(gust: number) {
  'worklet';
  return 1 + gust;
}

export function sunPosition(tau: number): Point {
  'worklet';
  return [70 + 520 * clamp01(tau / 0.5), 90 + 60 * smoothstep(0.3, 0.5, tau)];
}

export function moonPosition(tau: number): Point {
  'worklet';
  const nt = clamp01((tau - 0.52) / 0.4);
  return [110 + nt * 660, 290 - Math.sin(nt * Math.PI) * 85];
}

export function starOpacity(star: Star, dark: number, seconds: number, reduced: boolean) {
  'worklet';
  return reduced ? dark * 0.75 : dark * (0.45 + 0.55 * Math.abs(Math.sin(seconds * star.speed * 0.5 + star.phase)));
}

export function fireflyAt(fly: Firefly, dark: number, seconds: number) {
  'worklet';
  return {
    x: fly.x + Math.sin(seconds * fly.a + fly.phase) * 40,
    y: fly.y + Math.cos(seconds * fly.b + fly.phase * 1.3) * 26,
    opacity: dark * (0.25 + 0.75 * Math.max(0, Math.sin(seconds * 1.8 + fly.phase))),
  };
}

export function beamAt(index: number, sun: number, seconds: number, wind: number) {
  'worklet';
  const [angle, width] = SUN_BEAMS[index]!;
  const phase = index * 1.7;
  return {
    angle: angle + Math.sin(seconds * 0.35 + phase) * 1.6 * wind,
    width,
    opacity: sun * (0.32 + 0.18 * Math.sin(seconds * 0.6 + phase)),
  };
}

export function dappleAt(index: number, sun: number, seconds: number, wind: number) {
  'worklet';
  const [x, y, rx, ry] = DAPPLES[index]!;
  const phase = index * 1.3;
  return {
    x: x + Math.sin(seconds * 0.5 + phase) * 10 * wind, y, rx, ry,
    opacity: sun * (0.32 + 0.22 * Math.sin(seconds * 0.8 + phase)),
  };
}

/**
 * Leaf `i` falls through repeating cycles; each cycle's start, speed and spin come from a seed
 * of (leaf, cycle), so the position is a pure function of time.
 */
export function leafAt(index: number, seconds: number, gust: number) {
  'worklet';
  const CYCLE_S = 26;
  const shifted = seconds + index * 2.6;
  const cycle = Math.floor(shifted / CYCLE_S), t = shifted - cycle * CYCLE_S;
  const random = seededRandom(index * 104729 + cycle * 7919 + 17);
  const x0 = between(random, 0, 887), y0 = between(random, 60, 260), vy = between(random, 26, 44);
  const spin = between(random, -90, 90), phase = between(random, 0, Math.PI * 2), end = between(random, 780, 1300);
  const color = Math.floor(random() * 4);
  const y = y0 + vy * t;
  return {
    x: x0 + Math.sin(seconds * 1.4 + phase) * 24 + gust * 30 * t,
    y,
    rotation: spin * t * (1 + gust * 0.5),
    opacity: y > end ? 0 : 1 - smoothstep(end - 120, end, y),
    color,
  };
}

/** Bunting rope control point; the rope sags 90 art units and breathes with the wind. */
export function buntingControl(seconds: number, wind: number): Point {
  'worklet';
  const [x0, y0] = BUNTING.start, [x1, y1] = BUNTING.end;
  return [(x0 + x1) / 2, (y0 + y1) / 2 + BUNTING.sag + Math.sin(seconds * 1.2) * 6 * wind];
}

export function buntingPoint(s: number, control: Point): Point {
  'worklet';
  const [x0, y0] = BUNTING.start, [x1, y1] = BUNTING.end, [cx, cy] = control;
  const u = 1 - s;
  return [u * u * x0 + 2 * u * s * cx + s * s * x1, u * u * y0 + 2 * u * s * cy + s * s * y1];
}

/** Resting flag sway in degrees; tap impulses are added separately. */
export function flagSway(flag: number, seconds: number, wind: number, gust: number) {
  'worklet';
  return Math.sin(seconds * 2.1 + flag * 0.7) * 5 * wind + gust * 4;
}
