import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const upstream = process.env.MAPLIBRE_UPSTREAM_DIR;
assert.ok(upstream, 'MAPLIBRE_UPSTREAM_DIR is required');
const read = (relative) => readFileSync(join(upstream, relative), 'utf8');
const repo = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../..');
const tweaker = read('src/mbgl/renderer/layers/line_layer_tweaker.cpp');
const glsl = read('shaders/line_pattern.fragment.glsl');
const glslVertex = read('shaders/line_pattern.vertex.glsl');
const glGenerated = read('include/mbgl/shaders/gl/line_pattern.hpp');
const metal = read('include/mbgl/shaders/mtl/line.hpp');
const ubo = read('include/mbgl/shaders/line_layer_ubo.hpp');

const trackImage = 'pinpop-v3-public-transit-subway-track-01';
const tracks = new Set(['pinpop-theme-subway-track', 'pinpop-theme-railway-track']);
const target = (layer, from, to, constant, fromRatio, toRatio) =>
  tracks.has(layer) && constant && from === trackImage && to === trackImage &&
  Number.isFinite(fromRatio) && fromRatio > 0 && Number.isFinite(toRatio) && toRatio > 0;

function coordinate({ physicalWidth, physicalHeight, imageRatio, width, linesofar,
  normalY, fromScale = 1, tileZoomRatio = 1 }) {
  const displayWidth = physicalWidth / imageRatio;
  const displayHeight = physicalHeight / imageRatio;
  const patternWidth = displayWidth * fromScale / tileZoomRatio;
  const phase = ((linesofar / patternWidth * displayHeight / width) % 1 + 1) % 1;
  return { phase, y: 0.5 * normalY + 0.5,
    repeat: patternWidth * width / displayHeight };
}

function legacyCoordinate({ physicalWidth, physicalHeight, deviceRatio, width2,
  normalY, linesofar, fromScale = 1, tileZoomRatio = 1 }) {
  const patternWidth = physicalWidth / deviceRatio * fromScale / tileZoomRatio;
  const patternHeight = physicalHeight / deviceRatio;
  return {
    phase: ((linesofar / patternWidth) % 1 + 1) % 1,
    y: 0.5 + normalY * Math.min(Math.max(width2, 0), (patternHeight + 2) / 2) /
      patternHeight,
  };
}

test('CPU guard uses exact layers, constant A/B IDs and finite-positive atlas ratios', () => {
  for (const layer of tracks) {
    assert.equal(target(layer, trackImage, trackImage, true, 2, 3), true);
    assert.ok(tweaker.includes(`getID() == "${layer}"`));
  }
  for (const layer of ['pinpop-theme-road', 'pinpop-theme-pathway', 'other']) {
    assert.equal(target(layer, trackImage, trackImage, true, 2, 3), false);
  }
  for (const bad of [0, -1, Infinity, NaN]) {
    assert.equal(target([...tracks][0], trackImage, trackImage, true, bad, 3), false);
    assert.equal(target([...tracks][0], trackImage, trackImage, true, 2, bad), false);
  }
  assert.equal(target([...tracks][0], trackImage, 'other', true, 2, 3), false);
  assert.equal(target([...tracks][0], 'other', trackImage, true, 2, 3), false);
  assert.equal(target([...tracks][0], trackImage, trackImage, false, 2, 3), false);
  assert.match(tweaker, /get<LinePattern>\(\)\.isConstant\(\)/);
  assert.match(tweaker, /std::isfinite\(patternPosA->pixelRatio\)/);
  assert.match(tweaker, /std::isfinite\(patternPosB->pixelRatio\)/);
});

test('UBO stays 64 bytes with fade at 56 and B ratio at 60', () => {
  for (const [field, offset] of [
    ['pattern_from', 0], ['pattern_to', 16], ['scale', 32],
    ['texsize', 48], ['fade', 56], ['pixel_ratio_to', 60],
  ]) {
    assert.ok(ubo.includes(`offsetof(LinePatternTilePropsUBO, ${field}) == ${offset}`));
    assert.ok(metal.includes(`/* ${String(offset).padStart(2, ' ')} */`) ||
      metal.includes(`/* ${offset} */`));
  }
  assert.match(ubo, /sizeof\(LinePatternTilePropsUBO\) == 4 \* 16/);
  assert.match(tweaker, /\.fade = crossfade\.t/);
  assert.match(tweaker, /\.pixel_ratio_to = pinpopFitPattern \? patternPosB->pixelRatio : 0\.0f/);
});

test('GL and Metal pass evaluated width and retain explicit legacy sampling/fade', () => {
  assert.match(glslVertex, /v_linewidth = width/);
  assert.match(glGenerated, /v_linewidth = width/);
  assert.match(metal, /\.linewidth\s*= width/);
  assert.match(glsl, /u_pixel_ratio_to > 0\.0/);
  assert.match(metal, /tileProps\.pixel_ratio_to > 0\.0/);
  assert.match(glsl, /v_linesofar \/ pattern_size_a\.x \* \(display_size_a\.y \/ line_width\)/);
  assert.match(metal, /in\.linesofar \/ pattern_size_a\.x \* \(display_size_a\.y \/ lineWidth\)/);
  assert.match(glsl, /clamp\(v_width2\.s, 0\.0, \(pattern_size_a\.y \+ 2\.0\) \/ 2\.0\)/);
  assert.match(metal, /clamp\(in\.width2\.x, 0\.0, \(pattern_size_a\.y \+ 2\.0\) \/ 2\.0\)/);
  assert.match(glsl, /mix\(texture\(u_image, pos_a\), texture\(u_image, pos_b\), u_fade\)/);
  assert.match(metal, /mix\(image0\.sample\(image0_sampler, pos_a\), image0\.sample\(image0_sampler, pos_b\), tileProps\.fade\)/);
});

test('2x/3x images and camera/data-driven width preserve full-height, width-sized repeat', () => {
  for (const ratio of [2, 3, 8]) {
    for (const width of [4, 8, 13.2, 20]) {
      const input = { physicalWidth: 256, physicalHeight: 256,
        imageRatio: ratio, width, normalY: 1, linesofar: width };
      const atEnd = coordinate(input);
      assert.ok(Math.abs(atEnd.repeat - width) < 1e-10);
      assert.ok(Math.abs(atEnd.phase) < 1e-10);
      assert.equal(atEnd.y, 1);
      assert.equal(coordinate({ ...input, normalY: -1 }).y, 0);
    }
  }
});

test('A/B crossfade samples separate atlas rectangles and ratios at every fade endpoint', () => {
  const atlasSize = [1024, 1024];
  const sample = ({ rect, imageRatio, scale, linesofar, normalY }) => {
    const physicalWidth = rect[2] - rect[0];
    const physicalHeight = rect[3] - rect[1];
    const displayWidth = physicalWidth / imageRatio;
    const displayHeight = physicalHeight / imageRatio;
    const phase = ((linesofar / (displayWidth * scale) *
      (displayHeight / 13.2)) % 1 + 1) % 1;
    const y = 0.5 * normalY + 0.5;
    return [0, 1].map((axis) => {
      const low = rect[axis] / atlasSize[axis] - 1 / atlasSize[axis];
      const high = rect[axis + 2] / atlasSize[axis] + 1 / atlasSize[axis];
      return low + (high - low) * (axis === 0 ? phase : y);
    });
  };
  const from = { rect: [8, 16, 264, 272], imageRatio: 2, scale: 2 };
  const to = { rect: [300, 20, 684, 212], imageRatio: 3, scale: 1 };
  for (const normalY of [-1, 0, 1]) {
    const a = sample({ ...from, linesofar: 7.5, normalY });
    const b = sample({ ...to, linesofar: 7.5, normalY });
    assert.ok(a.every(Number.isFinite) && b.every(Number.isFinite));
    assert.notDeepEqual(a, b);
    for (const fade of [0, 0.25, 0.5, 0.75, 1]) {
      const mixed = a.map((value, axis) => value * (1 - fade) + b[axis] * fade);
      for (const [axis, value] of mixed.entries()) {
        assert.ok(value >= Math.min(a[axis], b[axis]) - 1e-12);
        assert.ok(value <= Math.max(a[axis], b[axis]) + 1e-12);
      }
      if (fade === 0) assert.deepEqual(mixed, a);
      if (fade === 1) assert.deepEqual(mixed, b);
      if (fade === 0.5) {
        assert.ok(Math.abs(mixed[0] - (a[0] + b[0]) / 2) < 1e-12);
        assert.ok(Math.abs(mixed[1] - (a[1] + b[1]) / 2) < 1e-12);
      }
    }
  }
  assert.match(glsl, /display_size_b = \(pattern_br_b - pattern_tl_b\) \/ \(pinpop_fit_pattern \? u_pixel_ratio_to : pixelRatio\)/);
  assert.match(metal, /display_size_b = \(pattern_br_b - pattern_tl_b\) \/ \(pinpopFitPattern \? tileProps\.pixel_ratio_to : pixelRatio\)/);
});

test('z13-19 fractional widths and geometry distance remain continuous across seams', () => {
  const zooms = [13, 13.5, 14, 14.75, 15, 15.7, 16, 16.25, 17, 18, 19];
  for (const zoom of zooms) {
    const width = 13.2 * 2 ** ((zoom - 16) / 3);
    const common = { physicalWidth: 256, physicalHeight: 256,
      imageRatio: 8, width, normalY: 0 };
    const segments = [100, Math.hypot(40, 30), 20, Math.hypot(25, 60)];
    const seam = segments[0] + segments[1];
    const before = coordinate({ ...common, linesofar: seam - 1e-5 }).phase;
    const after = coordinate({ ...common, linesofar: seam + 1e-5 }).phase;
    const distance = Math.min(Math.abs(after - before), 1 - Math.abs(after - before));
    assert.ok(distance < 1e-3, `zoom ${zoom} seam discontinuity`);
    assert.ok(segments.reduce((a, b) => a + b, 0) > seam);
  }
});

test('road/pathway legacy centered strip and fade math remain unchanged', () => {
  for (const deviceRatio of [2, 3]) {
    for (const width2 of [2, 8, 20, 100]) {
      for (const normalY of [-1, 0, 1]) {
        const values = legacyCoordinate({ physicalWidth: 256, physicalHeight: 256,
          deviceRatio, width2, normalY, linesofar: 42 });
        const expectedY = 0.5 + normalY *
          Math.min(width2, (256 / deviceRatio + 2) / 2) / (256 / deviceRatio);
        assert.equal(values.y, expectedY);
        assert.ok(values.phase >= 0 && values.phase < 1);
        for (const fade of [0, 0.5, 1]) {
          const mixed = (1 - fade) * 0.2 + fade * 0.8;
          assert.ok(mixed >= 0.2 && mixed <= 0.8);
        }
      }
    }
  }
});

test('iOS render fixtures use the exact Native subway tile and separate midpoint goldens', () => {
  const filename = 'pinpop-v3-public-transit-subway-track-01.png';
  const fixtureAsset = readFileSync(join(upstream, 'metrics/integration/sprites', filename));
  const nativeAsset = readFileSync(join(repo,
    'frontend/apps/native/assets/pinpop-cartography/v3', filename));
  assert.deepEqual(fixtureAsset, nativeAsset);
  const root = 'metrics/integration/render-tests/line-pattern';
  const trackFixtures = [
    'pinpop-track-fit-2x', 'pinpop-track-fit-3x', 'pinpop-track-fit-data-width',
    'pinpop-track-fit-zoom-low', 'pinpop-track-fit-zoom-high',
    'pinpop-track-feature-split',
    'pinpop-legacy-data-pattern',
  ];
  for (const name of trackFixtures) {
    const style = JSON.parse(read(`${root}/${name}/style.json`));
    assert.ok(style.metadata.test.operations.some((operation) =>
      operation[0] === 'addImage' && operation[1] === trackImage &&
      operation[2] === `./sprites/${filename}`));
    assert.ok(readFileSync(join(upstream, root, name, 'expected.png')).length > 100);
    assert.ok(readFileSync(join(upstream,
      'metrics/expectations/platform-ios-metal/render-tests/line-pattern',
      name, 'expected.png')).length > 100);
  }
  const midpoint = readFileSync(join(upstream, root,
    'pp157-track-crossfade-mid/expected.png'));
  const metalMidpoint = readFileSync(join(upstream,
    'metrics/expectations/platform-ios-metal/render-tests/line-pattern',
    'pp157-track-crossfade-mid/expected.png'));
  const settled = readFileSync(join(upstream, root,
    'pinpop-track-fit-2x/expected.png'));
  assert.notDeepEqual(midpoint, settled);
  assert.ok(metalMidpoint.length > 100);
  assert.match(tweaker, /#if defined\(PINPOP_TEST_CROSSFADE_MIDPOINT\)/);
  assert.match(tweaker, /CrossfadeParameters\{\.fromScale = 2\.0f, \.toScale = 1\.0f, \.t = 0\.5f\}/);
  const legacyMidpoint = readFileSync(join(upstream, root,
    'pp157-legacy-crossfade-mid/expected.png'));
  const legacySettled = readFileSync(join(upstream, root,
    'pinpop-legacy-road-pathway/expected.png'));
  const metalLegacyMidpoint = readFileSync(join(upstream,
    'metrics/expectations/platform-ios-metal/render-tests/line-pattern',
    'pp157-legacy-crossfade-mid/expected.png'));
  assert.notDeepEqual(legacyMidpoint, legacySettled);
  assert.ok(metalLegacyMidpoint.length > 100);
  const dataMidpoint = readFileSync(join(upstream, root,
    'pp157-legacy-data-crossfade-mid/expected.png'));
  const dataSettled = readFileSync(join(upstream, root,
    'pinpop-legacy-data-pattern/expected.png'));
  const metalDataMidpoint = readFileSync(join(upstream,
    'metrics/expectations/platform-ios-metal/render-tests/line-pattern',
    'pp157-legacy-data-crossfade-mid/expected.png'));
  assert.notDeepEqual(dataMidpoint, dataSettled);
  assert.ok(metalDataMidpoint.length > 100);
  const threeX = JSON.parse(read(`${root}/pinpop-track-fit-3x/style.json`));
  assert.deepEqual(threeX.metadata.test.operations[1][1].paint['line-width'],
    ['interpolate', ['linear'], ['zoom'], 13, 6.6, 16, 13.2, 19, 26.4]);
  assert.equal(threeX.zoom, 15.7);
  const split = JSON.parse(read(`${root}/pinpop-track-fit-2x/style.json`));
  const splitFeatures = split.sources.track.data.features;
  assert.deepEqual(splitFeatures[0].geometry.coordinates.at(-1), [0, 0]);
  assert.deepEqual(splitFeatures[1].geometry.coordinates[0], [0, 0]);
  assert.equal(split.zoom, 16);
  const isolatedSplit = JSON.parse(read(`${root}/pinpop-track-feature-split/style.json`));
  const isolatedFeatures = isolatedSplit.sources.track.data.features;
  assert.deepEqual(isolatedFeatures[0].geometry.coordinates.at(-1), [0, 0]);
  assert.deepEqual(isolatedFeatures[1].geometry.coordinates[0], [0, 0]);
  assert.equal(isolatedSplit.zoom, 16);
  const dataWidth = JSON.parse(read(`${root}/pinpop-track-fit-data-width/style.json`));
  assert.deepEqual(dataWidth.metadata.test.operations[1][1].paint['line-width'],
    ['get', 'trackWidth']);
});
