/** Village artwork coordinates (887×1774). Every effect, hit area and squirrel spot uses this space. */
export const ART_WIDTH = 887;
export const ART_HEIGHT = 1774;

export type Point = readonly [x: number, y: number];
export type Circle = { readonly kind: 'circle'; readonly x: number; readonly y: number; readonly r: number };
export type Rect = {
  readonly kind: 'rect';
  readonly x: number;
  readonly y: number;
  readonly w: number;
  readonly h: number;
};
export type Shape = Circle | Rect;

export const WINDOWS: readonly (readonly [number, number, number])[] = [
  [447, 392, 60], [281, 438, 46], [630, 462, 46], [633, 562, 34], [447, 560, 32],
  [728, 470, 22], [160, 735, 30], [742, 605, 30], [165, 990, 44],
];
export const LAMPS: readonly Point[] = [
  [320, 642], [785, 492], [832, 730], [636, 737], [222, 1000], [270, 1073], [68, 1207], [818, 1242],
];
export const BUNTING = {
  start: [322, 622] as Point,
  end: [612, 600] as Point,
  sag: 90,
  colors: ['#E9A86B', '#F7F3EC', '#C96F4A', '#A9C784', '#F3D9A4', '#E9A86B', '#F7F3EC', '#C96F4A', '#A9C784'],
} as const;
export const SUN_BEAMS: readonly (readonly [angleDeg: number, width: number])[] = [
  [-16, 70], [-27, 46], [-37, 90], [-49, 40], [-60, 64],
];
export const DAPPLES: readonly (readonly [number, number, number, number])[] = [
  [450, 700, 70, 26], [380, 830, 56, 22], [540, 1130, 80, 30], [420, 1250, 60, 24],
  [570, 1390, 76, 28], [360, 1430, 52, 20], [480, 1580, 70, 26],
];
/**
 * Building signboards (Figma E · 간판 글씨): Jua text centred on the blank wooden plank.
 * `size` is the em size and `stroke` the outside outline width, both in art units. `fit` is the
 * plank width a translated text may fill when the Korean sign is much shorter than the plank.
 */
/** Size the sign font is loaded at; each sign scales it to its own `size`. */
export const SIGN_FONT_SIZE = 40;
export const SIGNS: readonly {
  readonly text: string;
  readonly cx: number;
  readonly cy: number;
  readonly size: number;
  readonly stroke: number;
  readonly fit?: number;
}[] = [
  { text: '커뮤니티', cx: 452, cy: 508, size: 39, stroke: 5.7 },
  { text: '미니게임', cx: 766, cy: 1064, size: 32, stroke: 4.5 },
  { text: '공지사항', cx: 166, cy: 694, size: 33, stroke: 4.8 },
  { text: '랭킹', cx: 729, cy: 741, size: 36, stroke: 5.2, fit: 128 },
  { text: '꾸미기상점', cx: 171, cy: 1077, size: 30, stroke: 4.4 },
];
export const TENT_STARS: readonly Point[] = [[770, 870], [668, 940], [858, 965], [668, 1062], [858, 1062]];
export const FOUNTAIN_SPOUT: Point = [447, 905];
export const FOUNTAIN_POOL: Point = [447, 978];
export const MAILBOX_LETTER: Point = [62, 740];

/** Squirrel peek spots: art position (feet) and the bush line below which the squirrel is hidden. */
export const SQUIRREL_SPOTS: readonly { readonly x: number; readonly y: number; readonly clipY: number }[] = [
  { x: 300, y: 1290, clipY: 1282 },
  { x: 612, y: 1300, clipY: 1292 },
  { x: 438, y: 1512, clipY: 1505 },
  { x: 530, y: 948, clipY: 942 },
];
/** Squirrel drawing size in art units. */
export const SQUIRREL_ART_SIZE = 128;

export const COLORS = {
  golden: '#FF8F4A',
  goldenSky: '#FF9E62',
  dawn: '#F3A0B8',
  night: '#1E2452',
  nightSky: '#18204A',
  sun: '#FFF2C4',
  beam: '#FFF7DA',
  dapple: '#FFF4CF',
  window: '#FFC266',
  lamp: '#FFD27A',
  star: '#FFF6DC',
  moon: '#FFF3CF',
  firefly: '#F4F08A',
  outline: '#5A3A24',
  water: '#D6F1FB',
  waterOutline: '#6FA4BC',
  ripple: '#F2FBFF',
  spark: '#FFE27A',
  sparkOutline: '#B9822E',
  letter: '#FFFAF0',
  letterInk: '#6B4632',
  heart: '#E06A5A',
  fish: '#F08A4B',
  leaves: ['#8FB35A', '#A9C784', '#D19A4E', '#C9773E'],
  /** Day/dusk sign: cream on dark brown, lit by the same light layers as the art. */
  signText: '#FFF7EC',
  signOutline: '#5A3A26',
  /** Night sign: warm lamp-lit cream with a soft orange glow, drawn over the darkness. */
  signNightText: '#E9CFA4',
  signNightOutline: '#3A2516',
  signGlow: '#FFB85C',
} as const;
