import { describe, expect, it } from 'vitest';
import { createDefaultMyHomeSelection, MY_HOME_CATALOG } from '@pinpop/shared/my-home-customization';
import { resolveMyHomeScene } from '../assets/recipe';
import { squirrelGeometry } from './geometry';
import { squirrelPoseAt, STILL_SQUIRREL_POSE } from './pose';
import { SQUIRREL_MOTION_SHADER } from './shader';
import { squirrelTickleAt, STILL_SQUIRREL_TICKLE } from './tickle';
import { squirrelUniforms } from './uniforms';

const NEW = MY_HOME_CATALOG.filter((item) => item.category === 'OUTFIT').slice(6).map((item) => item.id);
type Point = readonly [number, number];
/** The shader's even-odd test against the closed 24-point tail outline (tailLast -> tail[0..23]). */
function insideTail(tail: readonly Point[], p: Point) {
  let inside = false;
  let a = tail[tail.length - 1]!;
  for (const b of tail) {
    if (a[1] > p[1] !== b[1] > p[1] && p[0] < ((b[0] - a[0]) * (p[1] - a[1])) / (b[1] - a[1]) + a[0]) inside = !inside;
    a = b;
  }
  return inside;
}
const area = (tail: readonly Point[]) =>
  Math.abs(tail.reduce((sum, p, i) => sum + p[0] * tail[(i + 1) % tail.length]![1] - tail[(i + 1) % tail.length]![0] * p[1], 0)) / 2;
// Representative frames of the production clocks: neutral, blink, tail swing, breath, drowsy and a tap tickle.
const frames = {
  neutral: { pose: STILL_SQUIRREL_POSE, tickle: STILL_SQUIRREL_TICKLE },
  blink: { pose: squirrelPoseAt(3.9, 0, 3.9), tickle: STILL_SQUIRREL_TICKLE },
  tail: { pose: squirrelPoseAt(1.2, 1.2, 0), tickle: STILL_SQUIRREL_TICKLE },
  breath: { pose: squirrelPoseAt(13.9, 0, 0), tickle: STILL_SQUIRREL_TICKLE },
  drowsy: { pose: squirrelPoseAt(33, 0, 0), tickle: STILL_SQUIRREL_TICKLE },
  tickle: { pose: STILL_SQUIRREL_POSE, tickle: squirrelTickleAt(0.6) },
} as const;

describe('acorn x six v4 outfits x two densities: the twelve motion inputs', () => {
  const inputs = NEW.flatMap((outfitId) => ([1, 2] as const).map((scale) => ({ outfitId, scale })));
  it('enumerates exactly twelve full textures bound to their own outfit geometry', () => {
    expect(inputs).toHaveLength(12);
    for (const { outfitId, scale } of inputs) {
      const avatar = resolveMyHomeScene({ ...createDefaultMyHomeSelection(), outfitId }).avatar[0];
      expect(avatar.id).toBe(`avatar.acorn.${outfitId.slice('outfit.'.length)}`);
      const file = avatar.asset.files.find((record) => record.scale === scale)!;
      expect([file.width, file.height]).toEqual([512 * scale, 512 * scale]);
    }
    expect(SQUIRREL_MOTION_SHADER).toContain('float2 p = xy/canvas*512.0;');
    expect(SQUIRREL_MOTION_SHADER).toContain('float groundLock = 1.0-smoothstep(400.0,478.0,p.y);');
  });
  it.each(inputs)('$outfitId at density $scale keeps eyes/head out of the tail, a fixed bottom and every pose bounded', ({ outfitId, scale }) => {
    const geometry = squirrelGeometry(outfitId);
    const size = 512 * scale;
    expect(geometry.tailCount).toBe(24);
    const tail = geometry.tail as readonly Point[];
    for (const point of [...tail, geometry.cream, geometry.pivot] as Point[])
      expect(point.every((v) => v >= 0 && v <= 512)).toBe(true);
    expect(area(tail)).toBeGreaterThan(5000);
    for (const eye of [geometry.leftEye, geometry.rightEye]) {
      const [x, y, rx, ry] = eye;
      expect(rx).toBeGreaterThan(10);
      expect(ry).toBeGreaterThan(10);
      // The whole lid window, including its 6px feather, lies on the head above headBottom and outside the tail.
      for (const corner of [[x - rx - 6, y - ry - 6], [x + rx + 6, y - ry - 6], [x - rx - 6, y + ry + 6], [x + rx + 6, y + ry + 6]] as Point[]) {
        expect(corner.every((v) => v >= 0 && v <= 512)).toBe(true);
        expect(insideTail(tail, corner)).toBe(false);
      }
      expect(y + ry + 6).toBeLessThan(geometry.headBottom);
    }
    expect(geometry.leftEye[0]).toBeLessThan(geometry.rightEye[0]);
    expect(insideTail(tail, geometry.cream)).toBe(false);
    expect(insideTail(tail, geometry.pivot)).toBe(false);
    expect(Math.abs(geometry.pivot[1] - geometry.headBottom)).toBeLessThan(20);
    // Every head/tail anchor stays above the ground-locked band, so feet and the bottom never move.
    expect(Math.max(geometry.headBottom + 43, ...tail.map((p) => p[1]).filter((y) => y < 400))).toBeLessThan(478);
    for (const [name, frame] of Object.entries(frames)) {
      const uniforms = squirrelUniforms(geometry, frame.pose, size, size, frame.tickle);
      expect(uniforms.canvas).toEqual([size, size]);
      expect(uniforms.tail).toHaveLength(24);
      expect(uniforms.tailLast).toEqual([...tail[23]!]);
      expect(uniforms.leftEye).toEqual([...geometry.leftEye]);
      const [breath, drowsy, closed] = uniforms.pose as number[];
      const still = breath === 0 && drowsy === 0 && closed === 0 && uniforms.tailOffset[0] === 0 && uniforms.tailOffset[1] === 0;
      if (name === 'neutral') expect(still && uniforms.reaction.every((v) => v === 0)).toBe(true);
      else expect(still && uniforms.reaction.every((v) => v === 0)).toBe(false);
      if (name === 'blink') expect(closed).toBeGreaterThan(0.9);
      if (name === 'tail') expect(Math.abs(uniforms.tailOffset[0]!)).toBeGreaterThan(5);
      if (name === 'breath') expect(breath).toBeGreaterThan(0.4);
      if (name === 'drowsy') expect(drowsy).toBeGreaterThan(0.9);
      if (name === 'tickle') expect(uniforms.reaction.some((v) => v !== 0)).toBe(true);
      expect(Math.abs(uniforms.tailOffset[0]!)).toBeLessThanOrEqual(13 + 5.5);
      expect(Math.abs(uniforms.tailOffset[1]!)).toBeLessThanOrEqual(2.3);
      expect(Math.max(...(uniforms.pose as number[]))).toBeLessThanOrEqual(1);
    }
  });
});
