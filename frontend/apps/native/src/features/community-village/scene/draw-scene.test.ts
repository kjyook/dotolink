import { describe, expect, it, vi } from 'vitest';

vi.mock('@shopify/react-native-skia', () => {
  const path = () => {
    const p = { ops: 0, moveTo: () => p, lineTo: () => p, quadTo: () => p, cubicTo: () => p, close: () => p, addCircle: () => p };
    return p;
  };
  return {
    BlendMode: { Screen: 'screen', Multiply: 'multiply', SoftLight: 'soft-light' },
    BlurStyle: { Normal: 'normal' },
    PaintStyle: { Stroke: 'stroke' },
    PathOp: { Difference: 'difference' },
    StrokeJoin: { Round: 'round' },
    TileMode: { Clamp: 'clamp' },
    Skia: {
      Paint: () => {
        const paint: Record<string, unknown> = {};
        return Object.assign(paint, {
          setAntiAlias: () => undefined,
          setColor: (c: string) => { paint.color = c; },
          setAlphaf: (a: number) => { paint.alpha = a; },
          setBlendMode: (b: string) => { paint.blend = b; },
          setShader: (s: unknown) => { paint.shader = s; },
          setMaskFilter: () => undefined,
          setStyle: (s: string) => { paint.style = s; },
          setStrokeWidth: (w: number) => { paint.strokeWidth = w; },
          setStrokeJoin: () => undefined,
        });
      },
      Color: (c: string) => c,
      Point: (x: number, y: number) => ({ x, y }),
      XYWHRect: (x: number, y: number, width: number, height: number) => ({ x, y, width, height }),
      Shader: { MakeRadialGradient: (_c: unknown, _r: number, colors: string[]) => ({ colors }), MakeLinearGradient: (_a: unknown, _b: unknown, colors: string[]) => ({ colors }) },
      MaskFilter: { MakeBlur: () => ({}) },
      Path: { Make: path, MakeFromOp: () => path() },
    },
  };
});

import { BUNTING, COLORS, SIGN_FONT_SIZE, SIGNS } from '../model/art';
import { coverProjection } from '../model/projection';
import type { VillageReaction } from '../model/reactions';
import { drawVillageFrame } from './draw-scene';

type Draw = {
  op: string; color?: unknown; alpha?: unknown; blend?: unknown; shader?: { colors: string[] }; r?: number;
  text?: string; x?: number; y?: number; style?: unknown;
};
/** Fake Jua: every glyph advances 30, ascent -36 / descent 8. */
const signFont = {
  getGlyphIDs: (text: string) => [...text].map((_, i) => i),
  getGlyphWidths: (glyphs: number[]) => glyphs.map(() => 30),
  getMetrics: () => ({ ascent: -36, descent: 8 }),
};
function record(wallMs: number, reduced = false, reactions: VillageReaction[] = [], font: unknown = null) {
  const draws: Draw[] = [];
  const add = (op: string) => (...args: unknown[]) => {
    const paint = args.at(-1) as Record<string, unknown>;
    draws.push({ op, color: paint?.color, alpha: paint?.alpha, blend: paint?.blend, shader: paint?.shader as Draw['shader'], r: op === 'circle' ? (args[2] as number) : undefined });
  };
  const text = (str: string, x: number, y: number, paint: Record<string, unknown>) =>
    draws.push({ op: 'text', text: str, x, y, color: paint.color, alpha: paint.alpha, style: paint.style });
  const canvas = {
    save: () => undefined, restore: () => undefined, translate: () => undefined, scale: () => undefined, rotate: () => undefined,
    drawImageRect: add('image'), drawCircle: add('circle'), drawOval: add('oval'), drawRect: add('rect'), drawPath: add('path'), drawText: text,
  };
  const image = { width: () => 887, height: () => 1774 };
  drawVillageFrame(canvas as never, { image: image as never, projection: coverProjection(390, 753), wallMs, reactions, reduced, signFont: font as never });
  return draws;
}
const count = (draws: Draw[], color: string) => draws.filter((d) => d.color === color).length;
/** Leaf paths, excluding bunting flags that share a leaf color. */
const leaves = (draws: Draw[]) =>
  draws.filter((d) => d.op === 'path' && COLORS.leaves.includes(d.color as never)).length -
  BUNTING.colors.filter((c) => COLORS.leaves.includes(c as never)).length;
const shaded = (draws: Draw[], color: string) => draws.filter((d) => d.shader?.colors[0] === color);

describe('drawVillageFrame', () => {
  it('draws the morning light and nothing of the night', () => {
    const draws = record(0);
    expect(draws[0]!.op).toBe('image');
    expect(shaded(draws, COLORS.beam)).toHaveLength(5);
    expect(count(draws, COLORS.dapple)).toBe(7);
    expect(draws.filter((d) => d.blend === 'multiply')).toHaveLength(0);
    expect(count(draws, COLORS.star)).toBe(0);
    expect(leaves(draws)).toBeGreaterThan(0);
    expect(leaves(draws)).toBeLessThanOrEqual(10);
    expect(count(draws, COLORS.outline)).toBeGreaterThanOrEqual(10);
  });

  it('draws the dusk tint and lights the windows from golden hour', () => {
    const draws = record(0.479 * 48_000);
    expect(draws.find((d) => d.blend === 'soft-light' && d.color === COLORS.golden)!.alpha).toBeCloseTo(0.8);
    expect(shaded(draws, COLORS.window).length).toBe(9);
  });

  it('draws the night sky with fixed star, firefly, window and lamp counts', () => {
    const draws = record(0.667 * 48_000);
    expect(draws.find((d) => d.blend === 'multiply')!.alpha).toBeCloseTo(0.78);
    expect(count(draws, COLORS.star)).toBe(38);
    expect(shaded(draws, '#F4F08A')).toHaveLength(16);
    expect(shaded(draws, COLORS.window)).toHaveLength(9);
    expect(shaded(draws, COLORS.lamp)).toHaveLength(8);
    expect(count(draws, COLORS.moon)).toBe(1);
  });

  it('keeps Reduce Motion static: no leaves, fireflies or moving reactions, only in-place highlights', () => {
    const fountain: VillageReaction = { kind: 'fountain', startMs: 32_000, seed: 3, index: 0, x: 447, y: 958, r: 90 };
    const draws = record(0.667 * 48_000 + 100, true, [fountain]);
    expect(shaded(draws, '#F4F08A')).toHaveLength(0);
    expect(count(draws, COLORS.water)).toBe(0);
    expect(shaded(draws, '#FFF2C4').some((d) => d.r === 90)).toBe(true);
    expect(leaves(draws)).toBe(0);
  });

  it('draws reaction particles and the lamp flare', () => {
    const reactions: VillageReaction[] = [
      { kind: 'fountain', startMs: 0, seed: 3, index: 0, x: 447, y: 958, r: 90 },
      { kind: 'lamp', startMs: 0, seed: 4, index: 2, x: 832, y: 730, r: 64 },
    ];
    const draws = record(100, false, reactions);
    expect(count(draws, COLORS.water)).toBe(18);
    expect(shaded(draws, COLORS.lamp).some((d) => (d.r ?? 0) > 64)).toBe(true);
  });
});

describe('drawVillageFrame static rules', () => {
  it('keeps window light still under Reduce Motion within one 4-second step', () => {
    const alphas = (wallMs: number) => shaded(record(wallMs, true), COLORS.window).map((d) => d.alpha);
    expect(alphas(0.667 * 48_000)).toEqual(alphas(0.667 * 48_000 + 1_500));
  });
  it('drops falling leaves at night', () => {
    expect(leaves(record(0.667 * 48_000))).toBe(0);
  });
});

describe('drawVillageFrame signboards', () => {
  const texts = (draws: Draw[]) => draws.filter((d) => d.op === 'text');
  const indexOf = (draws: Draw[], match: (d: Draw) => boolean) => draws.findIndex(match);

  it('skips the signboards until the font loads', () => {
    expect(texts(record(0))).toHaveLength(0);
  });

  it('draws both signs by day under the light, centred on each plank with an outline below the fill', () => {
    const draws = record(0, false, [], signFont);
    const day = texts(draws);
    expect(SIGNS.map((s) => s.text)).toEqual(['커뮤니티', '미니게임', '공지사항', '랭킹', '꾸미기상점']);
    expect(day.map((d) => d.text)).toEqual(SIGNS.flatMap((s) => [s.text, s.text]));
    expect(day.map((d) => [d.color, d.style])).toEqual(
      SIGNS.flatMap(() => [[COLORS.signOutline, 'stroke'], [COLORS.signText, undefined]]),
    );
    // The fake font is 30 wide per glyph; every sign is centred on its plank.
    expect(day.every((d) => d.alpha === 1 && d.x === -(30 * [...d.text!].length) / 2 && d.y === 14)).toBe(true);
    expect(indexOf(draws, (d) => d.op === 'text')).toBeLessThan(indexOf(draws, (d) => d.shader?.colors[0] === COLORS.beam));
    expect(count(draws, COLORS.signNightText)).toBe(0);
  });

  it('puts the day signs under the dusk tint so they share its colour', () => {
    const draws = record(0.479 * 48_000, false, [], signFont);
    const lastDay = draws.findLastIndex((d) => d.color === COLORS.signText);
    expect(lastDay).toBeGreaterThan(-1);
    expect(lastDay).toBeLessThan(indexOf(draws, (d) => d.blend === 'soft-light'));
  });

  it('fades the lamp-lit night signs in over the darkness', () => {
    const draws = record(0.667 * 48_000, false, [], signFont);
    const darkness = indexOf(draws, (d) => d.blend === 'multiply');
    const night = draws.filter((d, i) => d.op === 'text' && i > darkness);
    expect(night.map((d) => d.color)).toEqual(
      SIGNS.flatMap(() => [COLORS.signGlow, COLORS.signNightOutline, COLORS.signNightText]),
    );
    expect(night.find((d) => d.color === COLORS.signNightText)!.alpha).toBeCloseTo(1);
    expect(night.find((d) => d.color === COLORS.signGlow)!.alpha).toBeCloseTo(0.35);
    expect(texts(draws).filter((d, i) => draws.indexOf(d) < darkness && d.color === COLORS.signText)).toHaveLength(SIGNS.length);
    expect(SIGN_FONT_SIZE).toBeGreaterThanOrEqual(Math.max(...SIGNS.map((s) => s.size)));
  });

  it('keeps the night signs on the Reduce Motion step', () => {
    const alphas = (wallMs: number) =>
      texts(record(wallMs, true, [], signFont)).filter((d) => d.color === COLORS.signNightText).map((d) => d.alpha);
    expect(alphas(0.5 * 48_000)).toEqual(alphas(0.5 * 48_000 + 1_500));
  });
});

describe('signboard text in the display language', () => {
  /** 간판 글자를 그린 호출과 그때의 배율. */
  function signs(signTexts?: readonly string[]) {
    const texts: { text: string; x: number }[] = [];
    const scales: number[] = [];
    const none = () => undefined;
    const canvas = {
      save: none, restore: none, translate: none, rotate: none, scale: (value: number) => void scales.push(value),
      drawImageRect: none, drawCircle: none, drawOval: none, drawRect: none, drawPath: none,
      drawText: (text: string, x: number) => void texts.push({ text, x }),
    };
    drawVillageFrame(canvas as never, {
      image: { width: () => 887, height: () => 1774 } as never, projection: coverProjection(390, 753), wallMs: 0,
      reactions: [], reduced: false, signFont: signFont as never, signTexts,
    });
    return { texts, scales };
  }

  it('draws the Korean signs when no translated text is passed', () => {
    expect(signs().texts.map((draw) => draw.text)).toEqual(SIGNS.flatMap((sign) => [sign.text, sign.text]));
    expect(signs(SIGNS.map((sign) => sign.text))).toEqual(signs());
  });

  it('draws the translated signs, centred, and shrinks a longer text to the width of the painted plank', () => {
    const korean = signs();
    const english = signs(['Community', 'Mini games']);

    expect(english.texts.map((draw) => draw.text).slice(0, 4)).toEqual(['Community', 'Community', 'Mini games', 'Mini games']);
    // 가짜 글꼴은 글자마다 폭이 30이다. `커뮤니티`는 120, `Community`는 270이다.
    expect(english.texts[0]!.x).toBe(-135);
    expect(korean.scales).toContain(SIGNS[0]!.size / SIGN_FONT_SIZE);
    expect(english.scales).toContain((SIGNS[0]!.size / SIGN_FONT_SIZE) * (120 / 270));
    expect(english.scales).toContain((SIGNS[1]!.size / SIGN_FONT_SIZE) * (120 / 300));
    expect(english.scales).not.toContain(SIGNS[0]!.size / SIGN_FONT_SIZE);
  });

  it('lets a translated short sign fill its wider plank before shrinking', () => {
    const ranking = SIGNS.findIndex((sign) => sign.text === '랭킹');
    const texts = SIGNS.map((sign) => sign.text);
    texts[ranking] = 'Rankings';
    const fit = (SIGNS[ranking]!.fit! * SIGN_FONT_SIZE) / SIGNS[ranking]!.size;
    // `랭킹` is 60 wide, `Rankings` 240: it shrinks to the plank's fit width, not to the two Korean glyphs.
    expect(signs(texts).scales).toContain((SIGNS[ranking]!.size / SIGN_FONT_SIZE) * (fit / 240));
    expect(fit).toBeGreaterThan(60);
  });
});
