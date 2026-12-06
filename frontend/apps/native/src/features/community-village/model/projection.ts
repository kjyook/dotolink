import { ART_HEIGHT, ART_WIDTH, type Shape } from './art';

/** Cover-crop (xMidYMid slice) of the artwork into a W×H scene, same as the background image. */
export interface Projection {
  readonly scale: number;
  readonly offsetX: number;
  readonly offsetY: number;
  readonly width: number;
  readonly height: number;
}

export function coverProjection(width: number, height: number): Projection {
  'worklet';
  const scale = Math.max(width / ART_WIDTH, height / ART_HEIGHT);
  return {
    scale,
    offsetX: (width - ART_WIDTH * scale) / 2,
    offsetY: (height - ART_HEIGHT * scale) / 2,
    width,
    height,
  };
}

export function toScreen(p: Projection, x: number, y: number) {
  'worklet';
  return { x: p.offsetX + x * p.scale, y: p.offsetY + y * p.scale };
}

export function toArt(p: Projection, x: number, y: number) {
  'worklet';
  return { x: (x - p.offsetX) / p.scale, y: (y - p.offsetY) / p.scale };
}

/** Art-space bounding box of a shape. */
export function shapeBounds(shape: Shape) {
  return shape.kind === 'circle'
    ? { x: shape.x - shape.r, y: shape.y - shape.r, w: shape.r * 2, h: shape.r * 2 }
    : { x: shape.x, y: shape.y, w: shape.w, h: shape.h };
}

/** Fraction (0–1) of a shape's bounding box that is visible on screen after the cover crop. */
export function visibleFraction(p: Projection, shape: Shape) {
  const b = shapeBounds(shape);
  const left = toArt(p, 0, 0), right = toArt(p, p.width, p.height);
  const w = Math.max(0, Math.min(b.x + b.w, right.x) - Math.max(b.x, left.x));
  const h = Math.max(0, Math.min(b.y + b.h, right.y) - Math.max(b.y, left.y));
  return (w * h) / (b.w * b.h);
}
