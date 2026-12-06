import {
  BlendMode,
  BlurStyle,
  PaintStyle,
  PathOp,
  Skia,
  StrokeJoin,
  TileMode,
  type SkCanvas,
  type SkFont,
  type SkImage,
  type SkPaint,
} from '@shopify/react-native-skia';
import { ART_HEIGHT, ART_WIDTH, BUNTING, COLORS, LAMPS, SIGN_FONT_SIZE, SIGNS, WINDOWS } from '../model/art';
import {
  beamAt, buntingControl, buntingPoint, dappleAt, fireflyAt, FIREFLIES, flagSway, leafAt,
  LEAF_COUNT, moonPosition, starOpacity, STARS, sunPosition, windOf,
} from '../model/ambient';
import { reducedWallMs, villagePhase, villageTau } from '../model/clock';
import type { Projection } from '../model/projection';
import {
  buildingGlow, fishParticles, flagImpulseAngle, fountainParticles, gustAt, lampFlare, letterParticle,
  reducedHighlight, sparkleParticles, type VillageReaction,
} from '../model/reactions';

export interface VillageFrame {
  readonly image: SkImage;
  readonly projection: Projection;
  /** Scene wall time in ms (drives the 48 s day and every reaction). */
  readonly wallMs: number;
  readonly reactions: readonly VillageReaction[];
  readonly reduced: boolean;
  /** Jua at `SIGN_FONT_SIZE`; signboards are skipped until it loads. */
  readonly signFont?: SkFont | null;
  /**
   * 표시 언어로 옮긴 간판 문구. `SIGNS`와 같은 순서다. worklet 안에서는 번역 함수를 부를 수 없어
   * 화면이 미리 옮겨 넘긴다. 없으면 원문을 그린다.
   */
  readonly signTexts?: readonly string[];
}

function paint(color: string, alpha: number, blend?: BlendMode): SkPaint {
  'worklet';
  const p = Skia.Paint();
  p.setAntiAlias(true);
  p.setColor(Skia.Color(color));
  p.setAlphaf(Math.max(0, Math.min(1, alpha)));
  if (blend !== undefined) p.setBlendMode(blend);
  return p;
}

function glowPaint(color: string, alpha: number, cx: number, cy: number, r: number) {
  'worklet';
  const p = paint('#FFFFFF', alpha, BlendMode.Screen);
  p.setShader(
    Skia.Shader.MakeRadialGradient(Skia.Point(cx, cy), r, [Skia.Color(color), Skia.Color(`${color}00`)], [0, 1], TileMode.Clamp),
  );
  return p;
}

function verticalGradient(top: string, bottom: string, y0: number, y1: number, alpha: number) {
  'worklet';
  const p = paint('#FFFFFF', alpha);
  p.setShader(
    Skia.Shader.MakeLinearGradient(Skia.Point(0, y0), Skia.Point(0, y1), [Skia.Color(top), Skia.Color(bottom)], [0, 1], TileMode.Clamp),
  );
  return p;
}

function sparklePath() {
  'worklet';
  const path = Skia.Path.Make();
  path.moveTo(0, -11);
  [[2.6, -2.6], [11, 0], [2.6, 2.6], [0, 11], [-2.6, 2.6], [-11, 0], [-2.6, -2.6]].forEach(([x, y]) => path.lineTo(x!, y!));
  path.close();
  return path;
}

function drawLight(canvas: SkCanvas, frame: VillageFrame, seconds: number, gust: number) {
  'worklet';
  const tau = villageTau(frame.reduced ? reducedWallMs(frame.wallMs) : frame.wallMs);
  const phase = villagePhase(tau), wind = windOf(gust);
  const [sx, sy] = sunPosition(tau);
  if (phase.sun > 0) {
    canvas.drawCircle(sx, sy, 300, glowPaint('#FFF2C4', phase.sun * 0.9, sx, sy, 300));
    for (let i = 0; i < 5; i++) {
      const beam = beamAt(i, phase.sun, frame.reduced ? 0 : seconds, frame.reduced ? 0 : wind);
      const path = Skia.Path.Make();
      path.moveTo(-beam.width * 0.25, 0);
      path.lineTo(beam.width * 0.25, 0);
      path.lineTo(beam.width, 2100);
      path.lineTo(-beam.width, 2100);
      path.close();
      const p = verticalGradient(COLORS.beam, `${COLORS.beam}00`, 0, 2100, beam.opacity);
      p.setBlendMode(BlendMode.Screen);
      canvas.save();
      canvas.translate(sx - 140, sy - 160);
      canvas.rotate(beam.angle, 0, 0);
      canvas.drawPath(path, p);
      canvas.restore();
    }
    const blur = Skia.MaskFilter.MakeBlur(BlurStyle.Normal, 16, true);
    for (let i = 0; i < 7; i++) {
      const d = dappleAt(i, phase.sun, frame.reduced ? 0 : seconds, wind);
      const p = paint(COLORS.dapple, d.opacity, BlendMode.Screen);
      p.setMaskFilter(blur);
      canvas.drawOval(Skia.XYWHRect(d.x - d.rx, d.y - d.ry, d.rx * 2, d.ry * 2), p);
    }
  }
  const full = Skia.XYWHRect(0, 0, ART_WIDTH, ART_HEIGHT);
  if (phase.golden > 0) {
    canvas.drawRect(full, paint(COLORS.golden, phase.golden * 0.8, BlendMode.SoftLight));
    canvas.drawRect(Skia.XYWHRect(0, 0, ART_WIDTH, 420), verticalGradient(COLORS.goldenSky, `${COLORS.goldenSky}00`, 0, 420, phase.golden * 0.9));
  }
  if (phase.dawn > 0) canvas.drawRect(full, paint(COLORS.dawn, phase.dawn * 0.55, BlendMode.SoftLight));
  if (phase.dark > 0) {
    canvas.drawRect(full, paint(COLORS.night, phase.dark * 0.78, BlendMode.Multiply));
    canvas.drawRect(Skia.XYWHRect(0, 0, ART_WIDTH, 380), verticalGradient(COLORS.nightSky, `${COLORS.nightSky}00`, 0, 380, phase.dark));
    for (const star of STARS) canvas.drawCircle(star.x, star.y, star.r, paint(COLORS.star, starOpacity(star, phase.dark, seconds, frame.reduced)));
    const [mx, my] = moonPosition(tau);
    canvas.drawCircle(mx, my, 90, glowPaint('#B9C6FF', phase.dark * 0.55, mx, my, 90));
    const outer = Skia.Path.Make(), bite = Skia.Path.Make();
    outer.addCircle(mx, my, 26);
    bite.addCircle(mx + 12, my - 8, 24);
    const crescent = Skia.Path.MakeFromOp(outer, bite, PathOp.Difference);
    if (crescent) canvas.drawPath(crescent, paint(COLORS.moon, phase.dark));
    if (!frame.reduced)
      for (const fly of FIREFLIES) {
        const f = fireflyAt(fly, phase.dark, seconds);
        canvas.drawCircle(f.x, f.y, 14, glowPaint('#F4F08A', f.opacity, f.x, f.y, 14));
        canvas.drawCircle(f.x, f.y, 2.6, paint('#FFFBD8', f.opacity));
      }
  }
  return phase.lightOn;
}

function drawLamps(canvas: SkCanvas, frame: VillageFrame, seconds: number, lightOn: number) {
  'worklet';
  WINDOWS.forEach(([x, y, r], i) => {
    const alpha = lightOn * (frame.reduced ? 0.82 : 0.82 + 0.06 * Math.sin(seconds * 1.7 + i));
    if (alpha > 0) canvas.drawCircle(x, y, r * 1.6, glowPaint(COLORS.window, alpha, x, y, r * 1.6));
  });
  LAMPS.forEach(([x, y], i) => {
    let flare = 0;
    if (!frame.reduced)
      for (const r of frame.reactions) if (r.kind === 'lamp' && r.index === i) flare = Math.max(flare, lampFlare(r, frame.wallMs));
    const flicker = frame.reduced ? 0.9 : 0.9 + 0.07 * Math.sin(seconds * 9 + i * 2.1) + 0.04 * Math.sin(seconds * 23 + i * 2.1);
    const alpha = Math.min(1, lightOn * flicker + flare), radius = 64 * (1 + flare * 0.8);
    if (alpha > 0) canvas.drawCircle(x, y, radius, glowPaint(COLORS.lamp, alpha, x, y, radius));
  });
}

function drawBunting(canvas: SkCanvas, frame: VillageFrame, seconds: number, gust: number) {
  'worklet';
  const wind = windOf(gust), still = frame.reduced;
  const control = buntingControl(still ? 0 : seconds, still ? 0 : wind);
  const rope = Skia.Path.Make();
  rope.moveTo(BUNTING.start[0], BUNTING.start[1]);
  rope.quadTo(control[0], control[1], BUNTING.end[0], BUNTING.end[1]);
  const ropePaint = paint(COLORS.outline, 1);
  ropePaint.setStyle(PaintStyle.Stroke);
  ropePaint.setStrokeWidth(3);
  canvas.drawPath(rope, ropePaint);
  const flag = Skia.Path.Make();
  flag.moveTo(-12, 0);
  flag.lineTo(12, 0);
  flag.lineTo(0, 28);
  flag.close();
  const outline = paint(COLORS.outline, 1);
  outline.setStyle(PaintStyle.Stroke);
  outline.setStrokeWidth(2.6);
  BUNTING.colors.forEach((color, i) => {
    const [x, y] = buntingPoint((i + 1) / (BUNTING.colors.length + 1), control);
    let angle = still ? 0 : flagSway(i, seconds, wind, gust);
    if (!still) for (const r of frame.reactions) if (r.kind === 'bunting') angle += flagImpulseAngle(r, i, frame.wallMs);
    canvas.save();
    canvas.translate(x, y);
    canvas.rotate(angle, 0, 0);
    canvas.drawPath(flag, paint(color, 1));
    canvas.drawPath(flag, outline);
    canvas.restore();
  });
}

/** Falling leaves are a daytime effect: they fade out with the sun. */
function drawLeaves(canvas: SkCanvas, seconds: number, gust: number, sun: number) {
  'worklet';
  const leaf = Skia.Path.Make();
  leaf.moveTo(0, -10);
  leaf.cubicTo(7, -6, 7, 6, 0, 10);
  leaf.cubicTo(-7, 6, -7, -6, 0, -10);
  leaf.close();
  for (let i = 0; i < LEAF_COUNT; i++) {
    const l = leafAt(i, seconds, gust);
    const opacity = l.opacity * sun;
    if (opacity <= 0) continue;
    canvas.save();
    canvas.translate(l.x, l.y);
    canvas.rotate(l.rotation, 0, 0);
    canvas.drawPath(leaf, paint(COLORS.leaves[l.color] ?? COLORS.leaves[0], opacity));
    canvas.restore();
  }
}

function drawReactions(canvas: SkCanvas, frame: VillageFrame) {
  'worklet';
  const now = frame.wallMs;
  if (frame.reduced) {
    for (const r of frame.reactions) {
      const alpha = reducedHighlight(r, now);
      if (alpha > 0) canvas.drawCircle(r.x, r.y, r.r, glowPaint('#FFF2C4', alpha, r.x, r.y, r.r));
    }
    return;
  }
  const star = sparklePath();
  const stroke = (color: string, width: number, alpha: number) => {
    'worklet';
    const p = paint(color, alpha);
    p.setStyle(PaintStyle.Stroke);
    p.setStrokeWidth(width);
    return p;
  };
  for (const r of frame.reactions) {
    if (r.kind === 'glow') {
      const g = buildingGlow(r, now);
      if (g) canvas.drawCircle(g.x, g.y, g.r, glowPaint('#FFF2C4', g.opacity, g.x, g.y, g.r));
    } else if (r.kind === 'fountain' || r.kind === 'stream') {
      const particles = r.kind === 'fountain' ? fountainParticles(r, now) : fishParticles(r, now);
      for (const p of particles) {
        if (p.shape === 'ripple') {
          canvas.drawOval(Skia.XYWHRect(p.x - p.r, p.y - p.r * 0.32, p.r * 2, p.r * 0.64), stroke(COLORS.ripple, 3, p.opacity));
        } else if (p.shape === 'fish') {
          canvas.save();
          canvas.translate(p.x, p.y);
          canvas.rotate(p.rotation, 0, 0);
          canvas.scale(p.scale, 1);
          canvas.drawOval(Skia.XYWHRect(-22, -11, 42, 22), paint(COLORS.fish, 1));
          canvas.drawOval(Skia.XYWHRect(-22, -11, 42, 22), stroke(COLORS.outline, 2.6, 1));
          canvas.drawCircle(-14, -2, 2, paint('#2D1C12', 1));
          canvas.restore();
        } else {
          canvas.drawCircle(p.x, p.y, p.r, paint(COLORS.water, p.opacity));
          canvas.drawCircle(p.x, p.y, p.r, stroke(COLORS.waterOutline, 1.5, p.opacity));
        }
      }
    } else if (r.kind === 'mailbox') {
      const p = letterParticle(r, now);
      if (!p) continue;
      canvas.save();
      canvas.translate(p.x, p.y);
      canvas.rotate(p.rotation, 0, 0);
      canvas.scale(p.scale, p.scale);
      const body = Skia.XYWHRect(-18, -12, 36, 24);
      canvas.drawRect(body, paint(COLORS.letter, p.opacity));
      canvas.drawRect(body, stroke(COLORS.letterInk, 2.5, p.opacity));
      const flap = Skia.Path.Make();
      flap.moveTo(-18, -12);
      flap.lineTo(0, 3);
      flap.lineTo(18, -12);
      canvas.drawPath(flap, stroke(COLORS.letterInk, 2.5, p.opacity));
      canvas.drawCircle(0, 2, 4, paint(COLORS.heart, p.opacity));
      canvas.restore();
    } else if (r.kind === 'sparkles') {
      for (const p of sparkleParticles(r, now)) {
        canvas.save();
        canvas.translate(p.x, p.y);
        canvas.rotate(p.rotation, 0, 0);
        canvas.scale(p.scale, p.scale);
        canvas.drawPath(star, paint(COLORS.spark, p.opacity));
        canvas.drawPath(star, stroke(COLORS.sparkOutline, 1.5, p.opacity));
        canvas.restore();
      }
    }
  }
}

/**
 * Signboard text. The day layer sits under the light so dusk tints and night darkens it like
 * the art; the night layer fades in over the darkness as a lamp-lit sign with a warm glow.
 */
function drawSigns(canvas: SkCanvas, font: SkFont, night: boolean, alpha: number, texts?: readonly string[]) {
  'worklet';
  if (alpha <= 0) return;
  const metrics = font.getMetrics();
  const baseline = -(metrics.ascent + metrics.descent) / 2;
  // Advance width from glyph widths: works on every Skia backend (measureText is native-only).
  const advance = (value: string) => font.getGlyphWidths(font.getGlyphIDs(value)).reduce((sum, w) => sum + w, 0);
  for (let index = 0; index < SIGNS.length; index++) {
    const sign = SIGNS[index]!;
    const text = texts?.[index] ?? sign.text;
    const width = advance(text);
    // 간판 그림은 원문 폭에 맞춰 그렸다. 옮긴 문구가 더 길면 그 폭(`fit`이 있으면 그 나무판 폭)에 들어가게 줄인다.
    const artWidth =
      text === sign.text ? width : Math.max(advance(sign.text), ((sign.fit ?? 0) * SIGN_FONT_SIZE) / sign.size);
    const scale = (sign.size / SIGN_FONT_SIZE) * (width > artWidth && width > 0 ? artWidth / width : 1);
    const x = -width / 2;
    canvas.save();
    canvas.translate(sign.cx, sign.cy);
    canvas.scale(scale, scale);
    if (night) {
      const glow = paint(COLORS.signGlow, alpha * 0.35);
      glow.setMaskFilter(Skia.MaskFilter.MakeBlur(BlurStyle.Normal, 11 / scale, true));
      canvas.drawText(text, x, baseline, glow, font);
    }
    const outline = paint(night ? COLORS.signNightOutline : COLORS.signOutline, alpha);
    outline.setStyle(PaintStyle.Stroke);
    outline.setStrokeJoin(StrokeJoin.Round);
    outline.setStrokeWidth((sign.stroke * 2) / scale);
    canvas.drawText(text, x, baseline, outline, font);
    canvas.drawText(text, x, baseline, paint(night ? COLORS.signNightText : COLORS.signText, alpha), font);
    canvas.restore();
  }
}

/** Draws one frame in art space, cover-cropped into the scene like the background image. */
export function drawVillageFrame(canvas: SkCanvas, frame: VillageFrame) {
  'worklet';
  const { projection: p } = frame;
  const seconds = frame.wallMs / 1000;
  const gust = frame.reduced ? 0 : gustAt(frame.reactions, frame.wallMs);
  canvas.save();
  canvas.translate(p.offsetX, p.offsetY);
  canvas.scale(p.scale, p.scale);
  canvas.drawImageRect(
    frame.image,
    Skia.XYWHRect(0, 0, frame.image.width(), frame.image.height()),
    Skia.XYWHRect(0, 0, ART_WIDTH, ART_HEIGHT),
    paint('#FFFFFF', 1),
  );
  drawBunting(canvas, frame, seconds, gust);
  if (!frame.reduced) drawLeaves(canvas, seconds, gust, villagePhase(villageTau(frame.wallMs)).sun);
  if (frame.signFont) drawSigns(canvas, frame.signFont, false, 1, frame.signTexts);
  const lightOn = drawLight(canvas, frame, seconds, gust);
  if (frame.signFont) {
    const dark = villagePhase(villageTau(frame.reduced ? reducedWallMs(frame.wallMs) : frame.wallMs)).dark;
    drawSigns(canvas, frame.signFont, true, dark, frame.signTexts);
  }
  drawLamps(canvas, frame, seconds, lightOn);
  drawReactions(canvas, frame);
  canvas.restore();
}
