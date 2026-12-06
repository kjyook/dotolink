import { describe, expect, it } from 'vitest';
import { ART_HEIGHT, ART_WIDTH } from './art';
import { anchoredWallMs, reducedWallMs, villagePhase, villageTau, VILLAGE_DAY_MS } from './clock';
import { VILLAGE_LINK_COPY, villageLinkForBuilding } from './links';
import { coverProjection, toArt, toScreen } from './projection';
import { hitTest, isTargetVisible, PRIORITIZED_TARGETS, touchArea, VILLAGE_TARGETS } from './targets';
import {
  buildingGlow, fishParticles, flagImpulseAngle, fountainParticles, gustAt, letterParticle,
  MAX_REACTION_PRIMITIVES, MAX_REACTIONS, nextSquirrel, pushReaction, reactionPrimitives,
  reducedHighlight, sparkleParticles, squirrelPose, type VillageReaction,
} from './reactions';
import { FIREFLIES, leafAt, moonPosition, STARS, sunPosition } from './ambient';
import { reactionsForTarget } from './dispatch';

const reaction = (kind: VillageReaction['kind'], startMs = 0, extra: Partial<VillageReaction> = {}): VillageReaction => ({
  kind, startMs, seed: 42, index: 0, x: 0, y: 0, r: 0, ...extra,
});
const near = (value: number, expected: number) => expect(value).toBeCloseTo(expected, 2);

describe('48-second village day', () => {
  it('maps wall time onto a looping τ that continues instead of restarting', () => {
    expect(villageTau(0)).toBe(0);
    expect(villageTau(12_000)).toBe(0.25);
    expect(villageTau(VILLAGE_DAY_MS + 12_000)).toBe(0.25);
    expect(villageTau(-12_000)).toBe(0.75);
    expect(villageTau(Number.NaN)).toBe(0);
    expect(anchoredWallMs(1_000_000, 500, 2_500)).toBe(1_002_000);
    expect(anchoredWallMs(1_000_000, 500, 100)).toBe(1_000_000);
  });

  it('quantizes Reduce Motion to 4-second steps', () => {
    expect(reducedWallMs(7_999)).toBe(4_000);
    expect(reducedWallMs(8_000)).toBe(8_000);
    expect(new Set(Array.from({ length: 48 }, (_, s) => villageTau(reducedWallMs(s * 1000)))).size).toBe(12);
  });

  it('matches the approved phase formula at the reference points', () => {
    const morning = villagePhase(0), golden = villagePhase(0.479), night = villagePhase(0.667), dawn = villagePhase(0.917);
    expect([morning.sun, morning.dark]).toEqual([1, 0]);
    near(golden.golden, 1);
    expect([night.dark, night.golden]).toEqual([1, 0]);
    near(dawn.dawn, 1);
    expect(villagePhase(0.4).lightOn).toBeGreaterThan(0);
    expect(villagePhase(0.2).lightOn).toBe(0);
    near(night.lightOn, 1);
  });

  it('places the sun and moon on their prototype arcs', () => {
    expect(sunPosition(0)).toEqual([70, 90]);
    expect(sunPosition(0.5)).toEqual([590, 150]);
    expect(moonPosition(0.52)).toEqual([110, 290]);
    near(moonPosition(0.72)[1], 205);
  });
});

describe('cover-crop projection and hit testing', () => {
  const phone = coverProjection(390, 753);

  it('round-trips art and screen coordinates like the background image', () => {
    expect(phone.scale).toBeCloseTo(Math.max(390 / ART_WIDTH, 753 / ART_HEIGHT));
    const screen = toScreen(phone, 447, 958), art = toArt(phone, screen.x, screen.y);
    near(art.x, 447);
    near(art.y, 958);
    const center = toScreen(phone, ART_WIDTH / 2, ART_HEIGHT / 2);
    near(center.x, 195);
    near(center.y, 376.5);
  });

  it('prefers props over buildings and smaller props over larger ones', () => {
    const order = PRIORITIZED_TARGETS.map((t) => t.kind);
    expect(order.lastIndexOf('building')).toBe(order.length - 1);
    expect(order.indexOf('building')).toBeGreaterThan(order.lastIndexOf('stream'));
    const at = (x: number, y: number) => {
      const s = toScreen(phone, x, y);
      return hitTest(phone, s.x, s.y)?.id;
    };
    expect(at(64, 753)).toBe('mailbox');
    expect(at(636, 737)).toBe('lamp-3');
    expect(at(745, 650)).toBe('building-2');
    expect(at(447, 958)).toBe('fountain');
    expect(at(450, 300)).toBe('building-0');
  });

  it('expands small targets to 44pt and drops targets cropped off screen', () => {
    const lamp = VILLAGE_TARGETS.find((t) => t.id === 'lamp-0')!;
    const area = touchArea(phone, lamp);
    expect(area.kind === 'circle' && area.r).toBe(22);
    const narrow = coverProjection(200, 900);
    expect(isTargetVisible(narrow, VILLAGE_TARGETS.find((t) => t.id === 'mailbox')!)).toBe(false);
    expect(isTargetVisible(narrow, VILLAGE_TARGETS.find((t) => t.id === 'fountain')!)).toBe(true);
    const mailbox = toScreen(narrow, 64, 753);
    expect(hitTest(narrow, mailbox.x, mailbox.y)?.id).not.toBe('mailbox');
  });

  it('labels every target for accessibility', () => {
    expect(new Set(VILLAGE_TARGETS.map((t) => t.label))).toEqual(
      new Set(['덤불', '깃발 줄', '분수', '우체통', '가로등', '개울', '마을회관', '공지사항', '랭킹', '놀이터', '꾸미기상점', '명예의 전당']),
    );
    expect(VILLAGE_TARGETS.find((t) => t.id === 'building-3')!.announcement).toBe('놀이터 건물이 빛나요');
  });
});

describe('reactions', () => {
  it('keeps at most 8 reactions and 160 primitives, dropping the oldest', () => {
    let list: readonly VillageReaction[] = [];
    for (let i = 0; i < 12; i++) list = pushReaction(list, reaction('lamp', i, { seed: i }), i);
    expect(list).toHaveLength(MAX_REACTIONS);
    expect(list[0]!.seed).toBe(4);
    list = [];
    for (let i = 0; i < 10; i++) list = pushReaction(list, reaction('fountain', i, { seed: i }), i);
    expect(list.reduce((sum, r) => sum + reactionPrimitives(r), 0)).toBeLessThanOrEqual(MAX_REACTION_PRIMITIVES);
    expect(list.at(-1)!.seed).toBe(9);
    expect(pushReaction([reaction('glow', 0)], reaction('lamp', 5_000), 5_000)).toHaveLength(1);
  });

  it('derives identical trajectories from the same seed and ends on time', () => {
    const fountain = reaction('fountain');
    expect(fountainParticles(fountain, 300)).toEqual(fountainParticles(fountain, 300));
    expect(fountainParticles(fountain, 100).length).toBe(19);
    expect(fountainParticles(fountain, 1_300)).toHaveLength(0);
    expect(letterParticle(reaction('mailbox'), 1_000)!.y).toBeLessThan(740);
    expect(letterParticle(reaction('mailbox'), 2_200)).toBeNull();
    expect(sparkleParticles(reaction('sparkles'), 50).length).toBe(4);
    expect(sparkleParticles(reaction('sparkles'), 400).length).toBe(20);
    expect(sparkleParticles(reaction('sparkles', 0, { index: -1, x: 300, y: 1160 }), 10)).toHaveLength(3);
    expect(fishParticles(reaction('stream'), 500)[0]!.y).toBeLessThan(1700);
    expect(fishParticles(reaction('stream'), 2_000)).toHaveLength(0);
  });

  it('glows a building once and highlights in place under Reduce Motion', () => {
    const glow = reaction('glow', 0, { x: 450, y: 450, r: 150 });
    expect(buildingGlow(glow, 450)).toMatchObject({ x: 450, y: 450, r: 157.5, opacity: 0.9 });
    expect(buildingGlow(glow, 900)).toBeNull();
    expect(reducedHighlight(glow, 150)).toBeCloseTo(0.8);
    expect(reducedHighlight(glow, 300)).toBe(0);
  });

  it('flutters flags with staggered alternating springs and caps gusts', () => {
    const bunting = reaction('bunting');
    expect(flagImpulseAngle(bunting, 1, 30)).toBe(0);
    expect(Math.sign(flagImpulseAngle(bunting, 0, 100))).toBe(1);
    expect(Math.sign(flagImpulseAngle(bunting, 1, 145))).toBe(-1);
    expect(Math.abs(flagImpulseAngle(bunting, 0, 2_500))).toBeLessThan(1);
    expect(gustAt([bunting], 0)).toBe(1.5);
    expect(gustAt([bunting, bunting, bunting], 0)).toBe(3);
    expect(gustAt([bunting], 1_000)).toBeCloseTo(0.525);
  });

  it('runs the squirrel peek timeline and its retap rules', () => {
    expect(squirrelPose(0).lift).toBe(0);
    expect(squirrelPose(1_000)).toMatchObject({ visible: true, lift: 1 });
    expect(squirrelPose(2_950).visible).toBe(false);
    expect(squirrelPose(1_000, true)).toEqual({ visible: true, lift: 1, tilt: 0 });
    expect(squirrelPose(2_600, true).visible).toBe(false);
    expect(nextSquirrel({ spot: 1, startMs: 0 }, 1, 2_000)).toEqual({ spot: 1, startMs: 1_500 });
    expect(nextSquirrel({ spot: 1, startMs: 0 }, 2, 2_000)).toEqual({ spot: 2, startMs: 2_000 });
    expect(nextSquirrel({ spot: 1, startMs: 0 }, 1, 5_000)).toEqual({ spot: 1, startMs: 5_000 });
  });
});

describe('ambient', () => {
  it('uses the fixed counts and stays deterministic', () => {
    expect(STARS).toHaveLength(38);
    expect(FIREFLIES).toHaveLength(16);
    expect(STARS.every((s) => s.y >= 18 && s.y <= 280)).toBe(true);
    expect(leafAt(3, 12.5, 0)).toEqual(leafAt(3, 12.5, 0));
    expect(leafAt(3, 12.5, 2).x).not.toBe(leafAt(3, 12.5, 0).x);
  });
});

describe('tap dispatch', () => {
  const target = (id: string) => VILLAGE_TARGETS.find((t) => t.id === id)!;
  it('glows buildings only, sparkles the playground and delays the squirrel sparkle', () => {
    expect(reactionsForTarget(target('building-0'), 1_000, 1, false).map((r) => r.kind)).toEqual(['glow']);
    expect(reactionsForTarget(target('building-3'), 1_000, 1, false).map((r) => r.kind)).toEqual(['glow', 'sparkles']);
    const [sparkle] = reactionsForTarget(target('bush-0'), 1_000, 1, false);
    expect(sparkle).toMatchObject({ kind: 'sparkles', index: -1, startMs: 1_380, x: 330, y: 1180 });
    expect(reactionsForTarget(target('lamp-5'), 1_000, 1, false)[0]).toMatchObject({ kind: 'lamp', index: 5 });
  });
  it('replaces every reaction with one in-place highlight under Reduce Motion', () => {
    for (const t of VILLAGE_TARGETS) {
      const reactions = reactionsForTarget(t, 0, 1, true);
      expect(reactions).toHaveLength(1);
      expect(reactions[0]!.kind).toBe('highlight');
      expect(reactions[0]!.r).toBeGreaterThan(0);
    }
  });
});

describe('building glow', () => {
  const glow = (startMs: number, x: number) => reaction('glow', startMs, { x, y: 450, r: 150 });
  it('keeps only one building glow and restarts it on a new building tap', () => {
    let list = pushReaction([], glow(0, 450), 0);
    list = pushReaction(list, reaction('fountain', 100), 100);
    list = pushReaction(list, glow(300, 140), 300);
    expect(list.filter((r) => r.kind === 'glow')).toEqual([glow(300, 140)]);
    list = pushReaction(list, glow(500, 140), 500);
    expect(list.filter((r) => r.kind === 'glow').map((r) => r.startMs)).toEqual([500]);
    expect(list.map((r) => r.kind)).toEqual(['fountain', 'glow']);
  });
  it('lets Reduce Motion highlights coexist and expire after 300 ms', () => {
    let list = pushReaction([], reaction('highlight', 0), 0);
    list = pushReaction(list, reaction('highlight', 100), 100);
    expect(list).toHaveLength(2);
    expect(pushReaction(list, reaction('highlight', 450), 450)).toHaveLength(1);
  });
});

describe('village building links', () => {
  it('sends 공지사항 to announcements and 꾸미기상점 to the shop, and nothing else', () => {
    expect(VILLAGE_TARGETS.find((t) => t.id === 'building-1')!.label).toBe('공지사항');
    expect(VILLAGE_TARGETS.find((t) => t.id === 'building-4')!.label).toBe('꾸미기상점');
    expect(villageLinkForBuilding(1)).toBe('announcements');
    expect(villageLinkForBuilding(4)).toBe('shop');
    for (const index of [0, 2, 3, 5]) expect(villageLinkForBuilding(index)).toBeNull();
    expect(VILLAGE_LINK_COPY.shop.buildingLabel).toBe('꾸미기상점');
    expect(VILLAGE_LINK_COPY.announcements.buildingLabel).toBe('공지사항');
  });
});
