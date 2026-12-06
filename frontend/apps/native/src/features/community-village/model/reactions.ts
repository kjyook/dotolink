import { FOUNTAIN_POOL, FOUNTAIN_SPOUT, LAMPS, MAILBOX_LETTER, TENT_STARS, type Point } from './art';
import { smoothstep } from './clock';
import { between, seededRandom } from './random';

/** `glow` is a building glow (one at a time); `highlight` is the Reduce Motion in-place emphasis. */
export type ReactionKind = 'bunting' | 'fountain' | 'mailbox' | 'lamp' | 'stream' | 'glow' | 'highlight' | 'sparkles';

/** One tap reaction recorded on the UI thread; everything drawn is derived from it and time. */
export interface VillageReaction {
  readonly kind: ReactionKind;
  readonly startMs: number;
  readonly seed: number;
  /** Lamp index, or building glow center/radius for `glow`. */
  readonly index: number;
  readonly x: number;
  readonly y: number;
  readonly r: number;
}

export const MAX_REACTIONS = 8;
export const MAX_REACTION_PRIMITIVES = 160;
export const REDUCED_REACTION_MS = 300;

const DROPS = 18;
const SPARKS_PER_EMITTER = 4;

export function reactionPrimitives(reaction: VillageReaction) {
  'worklet';
  switch (reaction.kind) {
    case 'fountain': return DROPS + 2;
    case 'stream': return 3;
    case 'sparkles': return reaction.index === -1 ? 3 : TENT_STARS.length * SPARKS_PER_EMITTER;
    case 'bunting': return 0;
    default: return 1;
  }
}

export function reactionDurationMs(reaction: VillageReaction, reduced = false) {
  'worklet';
  if (reduced || reaction.kind === 'highlight') return REDUCED_REACTION_MS;
  switch (reaction.kind) {
    case 'fountain': return 1_250;
    case 'mailbox': return 2_200;
    case 'sparkles': return 1_500;
    case 'stream': return 2_000;
    case 'lamp': return 3_000;
    case 'glow': return 900;
    case 'bunting': return 2_500;
  }
}

/**
 * Ring buffer: keep at most 8 reactions and 160 primitives, discarding the oldest first.
 * Only one building glow lives at a time; a new building tap restarts it.
 */
export function pushReaction(list: readonly VillageReaction[], next: VillageReaction, nowMs: number) {
  'worklet';
  const live = list.filter(
    (r) => nowMs - r.startMs < reactionDurationMs(r) && !(next.kind === 'glow' && r.kind === 'glow'),
  );
  const result = [...live, next];
  let total = 0;
  for (const r of result) total += reactionPrimitives(r);
  while (result.length > MAX_REACTIONS || total > MAX_REACTION_PRIMITIVES) {
    total -= reactionPrimitives(result.shift()!);
  }
  return result;
}

export type ParticleShape = 'drop' | 'ripple' | 'letter' | 'spark' | 'fish';

export interface Particle {
  readonly shape: ParticleShape;
  readonly x: number;
  readonly y: number;
  readonly r: number;
  readonly opacity: number;
  readonly rotation: number;
  readonly scale: number;
}

function ripples(center: Point, size: number, t: number, delays: readonly number[], out: Particle[]) {
  'worklet';
  for (const delay of delays) {
    const k = t - delay;
    if (k < 0 || k >= 1) continue;
    out.push({ shape: 'ripple', x: center[0], y: center[1], r: 6 + k * size, opacity: 1 - k, rotation: 0, scale: 0.32 });
  }
}

export function fountainParticles(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const t = (nowMs - reaction.startMs) / 1000, random = seededRandom(reaction.seed);
  const out: Particle[] = [];
  for (let i = 0; i < DROPS; i++) {
    const x0 = FOUNTAIN_SPOUT[0] + between(random, -14, 14), vx = between(random, -110, 110);
    const vy = between(random, -420, -240), life = between(random, 0.6, 0.9), r = between(random, 3, 6);
    if (t < 0 || t >= life) continue;
    out.push({ shape: 'drop', x: x0 + vx * t, y: FOUNTAIN_SPOUT[1] + vy * t + 450 * t * t, r, opacity: 1 - smoothstep(0.55, 1, t / life), rotation: 0, scale: 1 });
  }
  ripples(FOUNTAIN_POOL, 110, t, [0, 0.25], out);
  return out;
}

export function letterParticle(reaction: VillageReaction, nowMs: number): Particle | null {
  'worklet';
  const t = (nowMs - reaction.startMs) / 1000, k = t / 2.2;
  if (k < 0 || k >= 1) return null;
  const random = seededRandom(reaction.seed), vx = between(random, -20, 20), phase = between(random, 0, 6);
  return {
    shape: 'letter',
    x: MAILBOX_LETTER[0] + vx * t + 10 * Math.sin(3 * t + phase),
    y: MAILBOX_LETTER[1] - 120 * t,
    r: 18,
    opacity: 1 - smoothstep(0.6, 1, k),
    rotation: Math.sin(3 * t + phase) * 12,
    scale: 1 + k * 0.3,
  };
}

/** Tent sparkles (index ≥ 0, 90ms stagger per star) or the squirrel's three sparkles (index −1). */
export function sparkleParticles(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const random = seededRandom(reaction.seed), out: Particle[] = [];
  const emitters: Point[] = reaction.index === -1 ? [[reaction.x, reaction.y]] : [...TENT_STARS];
  const count = reaction.index === -1 ? 3 : SPARKS_PER_EMITTER;
  emitters.forEach((emitter, e) => {
    for (let i = 0; i < count; i++) {
      const angle = between(random, 0, Math.PI * 2), speed = between(random, 60, 150);
      const life = between(random, 0.7, 1.1), spin = between(random, -200, 200);
      const t = (nowMs - reaction.startMs) / 1000 - (reaction.index === -1 ? 0 : e * 0.09);
      if (t < 0 || t >= life) continue;
      const k = t / life;
      out.push({
        shape: 'spark',
        x: emitter[0] + Math.cos(angle) * speed * t,
        y: emitter[1] + (Math.sin(angle) * speed - 40) * t + 30 * t * t,
        r: 11, opacity: 1 - smoothstep(0.55, 1, k), rotation: spin * t, scale: 1 - k * 0.6,
      });
    }
  });
  return out;
}

export function fishParticles(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const t = (nowMs - reaction.startMs) / 1000, random = seededRandom(reaction.seed);
  const x0 = between(random, 220, 330), y0 = 1700, dir = x0 < 330 ? 1 : -1;
  const out: Particle[] = [];
  const k = t / 1.05;
  if (k >= 0 && k < 1) {
    const angle = (Math.atan2(-Math.cos(k * Math.PI) * 110 * Math.PI, dir * 120) * 180) / Math.PI;
    out.push({ shape: 'fish', x: x0 + dir * 120 * k, y: y0 - Math.sin(k * Math.PI) * 110, r: 22, opacity: 1, rotation: angle, scale: dir });
  }
  ripples([x0, y0 + 8], 60, t, [0], out);
  ripples([x0 + dir * 120, y0 + 8], 60, t, [1], out);
  return out;
}

/** Lamp flare strength (0–1), decaying to a quarter each second. */
export function lampFlare(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const t = (nowMs - reaction.startMs) / 1000;
  return t < 0 ? 0 : Math.pow(0.25, t);
}

export function lampPoint(index: number): Point {
  'worklet';
  return LAMPS[index] ?? LAMPS[0]!;
}

/** Building glow: radius ×(0.8→1.3) and opacity sin(kπ)·0.9 over 0.9 s. */
export function buildingGlow(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const k = (nowMs - reaction.startMs) / 900;
  if (k < 0 || k >= 1) return null;
  return { x: reaction.x, y: reaction.y, r: reaction.r * (0.8 + k * 0.5), opacity: Math.sin(k * Math.PI) * 0.9 };
}

/** Reduce Motion replacement: an in-place highlight that never moves and lasts ≤300 ms. */
export function reducedHighlight(reaction: VillageReaction, nowMs: number) {
  'worklet';
  const k = (nowMs - reaction.startMs) / REDUCED_REACTION_MS;
  if (k < 0 || k >= 1) return 0;
  return Math.sin(k * Math.PI) * 0.8;
}

const SPRING_K = 70, SPRING_C = 5, FLAG_STAGGER_S = 0.045;
const OMEGA = Math.sqrt(SPRING_K), ZETA = SPRING_C / (2 * OMEGA), DAMPED = OMEGA * Math.sqrt(1 - ZETA * ZETA);

/** Closed-form damped spring response of flag `i` to a bunting tap impulse (degrees). */
export function flagImpulseAngle(reaction: VillageReaction, flag: number, nowMs: number) {
  'worklet';
  const t = (nowMs - reaction.startMs) / 1000 - flag * FLAG_STAGGER_S;
  if (t < 0) return 0;
  const random = seededRandom(reaction.seed + flag * 7919);
  const velocity = (flag % 2 ? -1 : 1) * between(random, 260, 380);
  return (velocity / DAMPED) * Math.exp(-ZETA * OMEGA * t) * Math.sin(DAMPED * t);
}

/** Wind gust from bunting taps: +1.5 each, capped at 3, keeping 35% per second. */
export function gustAt(reactions: readonly VillageReaction[], nowMs: number) {
  'worklet';
  let gust = 0;
  for (const r of reactions) {
    if (r.kind !== 'bunting') continue;
    const t = (nowMs - r.startMs) / 1000;
    if (t >= 0) gust += 1.5 * Math.pow(0.35, t);
  }
  return Math.min(3, gust);
}

/** Squirrel peek timeline: rise 0–0.45 s with overshoot, look around until 2.6 s, hide by 2.95 s. */
export const SQUIRREL_VISIBLE_MS = 2_950;
export const SQUIRREL_HOLD_MS = 500;
export function squirrelPose(elapsedMs: number, reduced = false) {
  'worklet';
  const t = elapsedMs / 1000;
  if (t < 0 || t >= (reduced ? 2.6 : 2.95)) return { visible: false, lift: 0, tilt: 0 };
  if (reduced) return { visible: true, lift: 1, tilt: 0 };
  let lift = 1;
  if (t < 0.45) {
    const k = t / 0.45;
    lift = Math.min(1.12, Math.max(0, 1 + 0.12 * Math.sin(k * Math.PI) - (1 - k) ** 3));
  } else if (t >= 2.6) lift = 1 - smoothstep(2.6, 2.95, t);
  const tilt = t > 0.5 && t < 2.5 ? Math.sin((t - 0.5) * 3.2) * 7 : 0;
  return { visible: true, lift, tilt };
}

/** Same bush while visible → back to the hold point; another bush → restart there. */
export function nextSquirrel(
  current: { readonly spot: number; readonly startMs: number } | null,
  spot: number,
  nowMs: number,
) {
  'worklet';
  const showing = current !== null && nowMs - current.startMs < SQUIRREL_VISIBLE_MS;
  if (showing && current.spot === spot) return { spot, startMs: nowMs - SQUIRREL_HOLD_MS };
  return { spot, startMs: nowMs };
}
