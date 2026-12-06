import { describe, expect, it } from 'vitest';
import {
  blendSquirrelPose,
  squirrelMotionPhase,
  squirrelPoseAt,
  STILL_SQUIRREL_POSE,
} from './pose';
import { squirrelGeometry } from './geometry';

describe('the production local idle routine', () => {
  it('starts with open eyes and visits bounded breath, sleep and wake phases', () => {
    expect(squirrelPoseAt(0)).toEqual(STILL_SQUIRREL_POSE);
    expect(squirrelMotionPhase(11.999)).toBe('idle');
    expect(squirrelMotionPhase(12)).toBe('breath');
    expect(squirrelPoseAt(13.9).breath).toBeCloseTo(1);
    expect(squirrelMotionPhase(15.8)).toBe('idle');
    expect(squirrelPoseAt(15.8).breath).toBe(0);
    expect(squirrelMotionPhase(30)).toBe('drowsy');
    expect(squirrelPoseAt(32).closed).toBe(1);
    expect(squirrelPoseAt(35.999).drowsy).toBeLessThan(0.001);
    expect(squirrelMotionPhase(36)).toBe('idle');
    expect(squirrelPoseAt(36).tailX).toBeCloseTo(0);
    expect(squirrelPoseAt(36).tailY).toBeCloseTo(0);
  });
  it('blinks for 240ms at five second intervals without breathing in default', () => {
    for (const start of [3.8, 8.8, 18.8, 23.8]) {
      expect(squirrelPoseAt(start - 0.001).closed).toBe(0);
      expect(squirrelPoseAt(start + 0.08).closed).toBe(1);
      expect(squirrelPoseAt(start + 0.23).closed).toBeGreaterThan(0);
      expect(squirrelPoseAt(start + 0.241).closed).toBe(0);
      expect(squirrelPoseAt(start + 0.08).breath).toBe(0);
    }
  });
  it('bounds all poses, weakens the tail during sleep and keeps the tail clock continuous over routine repeats', () => {
    for (const start of [38.8, 43.8, 73.8, 78.8, 108.8, 113.8]) {
      const sample = (seconds: number) => squirrelPoseAt(seconds % 36, seconds % 4.8, seconds % 5);
      expect(sample(start - 0.001).closed).toBe(0);
      expect(sample(start + 0.08).closed).toBe(1);
      expect(sample(start + 0.241).closed).toBe(0);
      expect(squirrelPoseAt(start + 0.08).closed).toBe(1);
    }
    for (let ms = 0; ms < 72000; ms += 17) {
      const t = ms / 1000,
        pose = squirrelPoseAt(t, t % 4.8);
      expect(pose.breath).toBeGreaterThanOrEqual(0);
      expect(pose.breath).toBeLessThanOrEqual(1);
      expect(pose.closed).toBeGreaterThanOrEqual(0);
      expect(pose.closed).toBeLessThanOrEqual(1);
      const strength = squirrelMotionPhase(t) === 'drowsy' ? 0.2 : 1;
      expect(Math.abs(pose.tailX)).toBeLessThanOrEqual(13 * strength);
      expect(Math.abs(pose.tailY)).toBeLessThanOrEqual(3 * strength);
    }
    for (const boundary of [30, 36, 66, 72]) {
      const a = squirrelPoseAt(boundary - 0.0001, (boundary - 0.0001) % 4.8);
      const b = squirrelPoseAt(boundary + 0.0001, (boundary + 0.0001) % 4.8);
      expect(Math.abs(a.tailX - b.tailX)).toBeLessThan(0.005);
    }
  });
  it('recovers from any sleep pose to the fresh default without changing the artwork geometry', () => {
    const sleep = squirrelPoseAt(32.4);
    expect(blendSquirrelPose(sleep, STILL_SQUIRREL_POSE, 1)).toEqual(sleep);
    expect(blendSquirrelPose(sleep, STILL_SQUIRREL_POSE, 0)).toEqual(STILL_SQUIRREL_POSE);
    for (const outfit of [
      null,
      'outfit.cloud-bunny',
      'outfit.moonlight-pajamas',
      'outfit.honey-bear',
    ] as const) {
      const geometry = squirrelGeometry(outfit);
      expect(geometry.tail).toHaveLength(24);
      expect(geometry.tailCount).toBeLessThanOrEqual(24);
      expect(geometry.tail.flat().every((n) => Number.isFinite(n) && n >= 0 && n <= 512)).toBe(
        true,
      );
    }
  });
});
