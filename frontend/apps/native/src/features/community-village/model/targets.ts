import { LAMPS, type Shape } from './art';
import { toScreen, visibleFraction, type Projection } from './projection';

export type VillageTargetKind =
  | 'bush'
  | 'bunting'
  | 'fountain'
  | 'mailbox'
  | 'lamp'
  | 'stream'
  | 'building';

export interface VillageTarget {
  readonly id: string;
  readonly kind: VillageTargetKind;
  readonly label: string;
  readonly announcement: string;
  readonly shape: Shape;
  /** Squirrel spot, lamp or building index for the reaction. */
  readonly index: number;
  /** Building glow center and radius in art space. */
  readonly glow?: readonly [x: number, y: number, r: number];
}

const circle = (x: number, y: number, r: number): Shape => ({ kind: 'circle', x, y, r });
const rect = (x: number, y: number, w: number, h: number): Shape => ({ kind: 'rect', x, y, w, h });

const BUILDINGS: readonly [label: string, Shape, readonly [number, number, number]][] = [
  ['마을회관', rect(345, 270, 210, 320), [450, 450, 150]],
  ['공지사항', rect(25, 560, 235, 230), [140, 680, 120]],
  ['랭킹', rect(615, 560, 265, 235), [745, 680, 125]],
  ['놀이터', rect(650, 860, 237, 220), [770, 985, 120]],
  ['꾸미기상점', rect(5, 860, 255, 300), [140, 1020, 125]],
  ['명예의 전당', rect(565, 360, 175, 190), [640, 470, 100]],
];
export const PLAYGROUND_BUILDING_INDEX = 3;
/** Buildings whose sheet CTA leads to an existing app page (공지사항, 꾸미기상점). */
export const ANNOUNCEMENTS_BUILDING_INDEX = 1;
export const SHOP_BUILDING_INDEX = 4;

const BUSHES: readonly Shape[] = [
  circle(300, 1285, 58), circle(612, 1295, 58), circle(438, 1505, 56), circle(535, 945, 40),
];

/** Declaration order is the tie-breaker after the prop-first, smaller-area-first rule. */
export const VILLAGE_TARGETS: readonly VillageTarget[] = [
  ...BUSHES.map((shape, index) => ({
    id: `bush-${index}`, kind: 'bush' as const, label: '덤불', announcement: '다람쥐가 고개를 내밀었어요', shape, index,
  })),
  { id: 'bunting', kind: 'bunting', label: '깃발 줄', announcement: '깃발이 펄럭여요', shape: rect(300, 590, 330, 90), index: 0 },
  { id: 'fountain', kind: 'fountain', label: '분수', announcement: '분수가 퐁 튀어요', shape: circle(447, 958, 72), index: 0 },
  { id: 'mailbox', kind: 'mailbox', label: '우체통', announcement: '편지가 날아가요', shape: rect(28, 722, 72, 62), index: 0 },
  ...LAMPS.map(([x, y], index) => ({
    id: `lamp-${index}`, kind: 'lamp' as const, label: '가로등', announcement: '가로등이 환해져요', shape: circle(x, y, 30), index,
  })),
  { id: 'stream', kind: 'stream', label: '개울', announcement: '개울에서 물고기가 뛰어요', shape: rect(170, 1600, 330, 174), index: 0 },
  ...BUILDINGS.map(([label, shape, glow], index) => ({
    id: `building-${index}`, kind: 'building' as const, label, announcement: `${label} 건물이 빛나요`, shape, index, glow,
  })),
];

const area = (shape: Shape) => (shape.kind === 'circle' ? Math.PI * shape.r * shape.r : shape.w * shape.h);

/** Props win over buildings; among props the smaller art area wins; then declaration order. */
export const PRIORITIZED_TARGETS: readonly VillageTarget[] = VILLAGE_TARGETS.map((target, order) => ({
  target,
  order,
}))
  .sort((a, b) => {
    const building = Number(a.target.kind === 'building') - Number(b.target.kind === 'building');
    if (building !== 0) return building;
    if (a.target.kind !== 'building') {
      const size = area(a.target.shape) - area(b.target.shape);
      if (size !== 0) return size;
    }
    return a.order - b.order;
  })
  .map(({ target }) => target);

export const MIN_TOUCH = 44;

/** Screen-space touch box, expanded to at least 44pt without changing the drawn shape. */
export function touchArea(p: Projection, target: VillageTarget) {
  const s = target.shape;
  if (s.kind === 'circle') {
    const c = toScreen(p, s.x, s.y);
    return { kind: 'circle' as const, x: c.x, y: c.y, r: Math.max(s.r * p.scale, MIN_TOUCH / 2) };
  }
  const o = toScreen(p, s.x, s.y);
  const w = Math.max(s.w * p.scale, MIN_TOUCH), h = Math.max(s.h * p.scale, MIN_TOUCH);
  return { kind: 'rect' as const, x: o.x + (s.w * p.scale - w) / 2, y: o.y + (s.h * p.scale - h) / 2, w, h };
}

/** A target is reachable only when its center is on screen and at least half of it is visible. */
export function isTargetVisible(p: Projection, target: VillageTarget) {
  const s = target.shape;
  const cx = s.kind === 'circle' ? s.x : s.x + s.w / 2;
  const cy = s.kind === 'circle' ? s.y : s.y + s.h / 2;
  const c = toScreen(p, cx, cy);
  const centered = c.x >= 0 && c.x <= p.width && c.y >= 0 && c.y <= p.height;
  return centered && visibleFraction(p, s) >= 0.5;
}

export function visibleTargets(p: Projection) {
  return PRIORITIZED_TARGETS.filter((target) => isTargetVisible(p, target));
}

export function hitTest(p: Projection, x: number, y: number): VillageTarget | null {
  for (const target of visibleTargets(p)) {
    const a = touchArea(p, target);
    const inside =
      a.kind === 'circle'
        ? (x - a.x) ** 2 + (y - a.y) ** 2 <= a.r * a.r
        : x >= a.x && x <= a.x + a.w && y >= a.y && y <= a.y + a.h;
    if (inside) return target;
  }
  return null;
}
