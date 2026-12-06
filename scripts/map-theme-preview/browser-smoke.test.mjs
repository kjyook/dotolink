import assert from "node:assert/strict";
import {
  link,
  mkdtemp,
  readFile,
  rm,
  stat,
  symlink,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import test from "node:test";

import {
  outputPathFromArguments,
  runBrowserSmoke,
  writePreviewCapture,
} from "./browser-smoke.mjs";
import {
  createMapLibreLineOffsetPath,
  createMapLibreLinePatternPlan,
  interpolateLinearStops,
  MAP_THEME_PREVIEW_REPOSITORY_ROOT,
  registerRoadPatternsAtomically,
  registerSubwayTrackPattern,
  resolveSubwayStationLabel,
  verifyCandidateAssetSnapshot,
} from "./server.mjs";

async function readCandidate() {
  return JSON.parse(
    await readFile(
      resolve(
        MAP_THEME_PREVIEW_REPOSITORY_ROOT,
        "frontend/packages/shared/src/map/user-approved-map-theme-v2.json",
      ),
      "utf8",
    ),
  );
}

test("includes deterministic low, mid, and high zoom fixtures", async () => {
  const candidate = await readCandidate();

  assert.deepEqual(candidate.previewFixture.zooms, [8, 13, 15.7, 16.95, 18]);
});

test("interpolates the canonical MapLibre water outline offset at every fixture zoom", async () => {
  const candidate = await readCandidate();
  const waterRule = candidate.rules.find(
    (rule) => rule.semanticRole === "water-area",
  );

  assert.deepEqual(
    candidate.previewFixture.zooms.map((zoom) => [
      zoom,
      interpolateLinearStops(waterRule.style.outline.offsetStops, zoom),
    ]),
    [
      [8, 0.05],
      [13, 0.2],
      [15.7, 0.47],
      [16.95, 0.595],
      [18, 0.7],
    ],
  );
});

test("applies the canonical subway feature offset at every fixture zoom", async () => {
  const candidate = await readCandidate();
  const subwayRule = candidate.rules.find(
    (rule) => rule.semanticRole === "subway-route",
  );

  assert.equal(candidate.previewFixture.subwayRouteOffsetIndex, 1);
  assert.deepEqual(
    candidate.previewFixture.zooms.map((zoom) => [
      zoom,
      Number(
        (
          candidate.previewFixture.subwayRouteOffsetIndex *
          interpolateLinearStops(subwayRule.style.offset.stops, zoom)
        ).toFixed(6),
      ),
    ]),
    [
      [8, 0.45],
      [13, 0.75],
      [15.7, 1.11],
      [16.95, 1.260833],
      [18, 1.383333],
    ],
  );
});

test("resolves subway station labels in the approved Korean-first order", async () => {
  const candidate = await readCandidate();
  const stationRule = candidate.rules.find(
    (rule) => rule.semanticRole === "subway-station",
  );
  const field = stationRule.style.label.field;

  assert.deepEqual(
    resolveSubwayStationLabel(
      {
        "name:ko": "성수역",
        name_ko: "한글 대체",
        name: "Seongsu",
        name_en: "Seongsu Station",
      },
      field,
    ),
    { sourceProperty: "name:ko", text: "성수역" },
  );
  assert.deepEqual(
    resolveSubwayStationLabel(
      { name_ko: "뚝섬역", name: "Ttukseom", name_en: "Ttukseom Station" },
      field,
    ),
    { sourceProperty: "name_ko", text: "뚝섬역" },
  );
  assert.deepEqual(
    resolveSubwayStationLabel(
      { name: "Seoul Forest", name_en: "Seoul Forest Station" },
      field,
    ),
    { sourceProperty: "name", text: "Seoul Forest" },
  );
  assert.deepEqual(
    resolveSubwayStationLabel({ name_en: "Konkuk Univ." }, field),
    { sourceProperty: "name_en", text: "Konkuk Univ." },
  );
  assert.deepEqual(resolveSubwayStationLabel({}, field), {
    sourceProperty: null,
    text: "",
  });
});

test("uses the platform temporary directory when --output is omitted", () => {
  assert.equal(
    outputPathFromArguments(["node", "browser-smoke.mjs"]),
    resolve(join(tmpdir(), "pinpop-map-theme-preview.png")),
  );
});

test("rejects a repository-local output whose filename only starts with two dots", () => {
  const repositoryOutput = resolve(
    MAP_THEME_PREVIEW_REPOSITORY_ROOT,
    "..capture.png",
  );

  assert.throws(
    () =>
      outputPathFromArguments([
        "node",
        "browser-smoke.mjs",
        "--output",
        repositoryOutput,
      ]),
    /Preview captures must stay outside the repository/,
  );
});

test("accepts an output in the repository parent directory", () => {
  const outsideOutput = resolve(
    MAP_THEME_PREVIEW_REPOSITORY_ROOT,
    "..",
    "pinpop-map-theme-preview-test.png",
  );

  assert.equal(
    outputPathFromArguments([
      "node",
      "browser-smoke.mjs",
      "--output",
      outsideOutput,
    ]),
    outsideOutput,
  );
});

test("projects line patterns along line distance and the local normal", () => {
  const points = [
    [0, 0],
    [15, 0],
    [15, 8],
    [21, 12],
  ];
  const plan = createMapLibreLinePatternPlan({
    points,
    imageWidth: 256,
    imageHeight: 256,
    pixelRatio: 8,
    lineWidth: 10,
  });

  assert.equal(plan.patternLength, 10);
  assert.equal(plan.totalLength, 15 + 8 + Math.hypot(6, 4));
  assert.deepEqual(
    plan.segments.map(({ lineDistance, phase }) => [lineDistance, phase]),
    [
      [0, 0],
      [15, 5],
      [23, 3],
    ],
  );
  assert.equal(plan.segments[0].angle, 0);
  assert.equal(plan.segments[1].angle, Math.PI / 2);
  assert.equal(plan.segments[2].angle, Math.atan2(4, 6));

  const sameSquareScaleAtPixelRatioOne = createMapLibreLinePatternPlan({
    points,
    imageWidth: 256,
    imageHeight: 256,
    pixelRatio: 1,
    lineWidth: 10,
  });
  assert.equal(sameSquareScaleAtPixelRatioOne.patternLength, 10);
});

test("projects positive line offsets to feature-right without changing pattern phase", () => {
  const route = [
    [0, 0],
    [10, 0],
    [10, 10],
  ];
  const offsetRoute = createMapLibreLineOffsetPath({
    points: route,
    offset: 2,
  });

  assert.deepEqual(offsetRoute, [
    [0, 2],
    [8, 2],
    [8, 10],
  ]);
  assert.deepEqual(
    createMapLibreLineOffsetPath({ points: [...route].reverse(), offset: 2 }),
    [
      [12, 10],
      [12, -2],
      [0, -2],
    ],
  );
  assert.deepEqual(
    createMapLibreLineOffsetPath({ points: route, offset: 0 }),
    route,
  );

  const patternPlan = createMapLibreLinePatternPlan({
    points: offsetRoute,
    phasePoints: route,
    imageWidth: 256,
    imageHeight: 256,
    pixelRatio: 8,
    lineWidth: 10,
  });
  assert.deepEqual(
    patternPlan.segments.map(({ lineDistance, phase }) => [
      lineDistance,
      phase,
    ]),
    [
      [0, 0],
      [10, 0],
    ],
  );
});

test("rejects a capture symlink before it can overwrite a repository file", async (context) => {
  const temporaryDirectory = await mkdtemp(
    join(tmpdir(), "pinpop-map-preview-symlink-"),
  );
  context.after(() => rm(temporaryDirectory, { recursive: true, force: true }));
  const repositoryTarget = resolve(
    MAP_THEME_PREVIEW_REPOSITORY_ROOT,
    "package.json",
  );
  const before = await readFile(repositoryTarget);
  const outputLink = join(temporaryDirectory, "capture.png");
  await symlink(repositoryTarget, outputLink);

  await assert.rejects(
    () => writePreviewCapture(outputLink, Buffer.from("not-a-capture")),
    /must not be a symbolic link/,
  );
  assert.deepEqual(await readFile(repositoryTarget), before);
});

test("atomically replaces a hard-linked capture without truncating its peer", async (context) => {
  const temporaryDirectory = await mkdtemp(
    join(tmpdir(), "pinpop-map-preview-hard-link-"),
  );
  context.after(() => rm(temporaryDirectory, { recursive: true, force: true }));
  const protectedFile = join(temporaryDirectory, "protected.txt");
  const outputLink = join(temporaryDirectory, "capture.png");
  const protectedBytes = Buffer.from("protected repository-like bytes");
  const captureBytes = Buffer.from("new capture bytes");
  await writeFile(protectedFile, protectedBytes);
  await link(protectedFile, outputLink);
  const sharedInode = (await stat(protectedFile)).ino;

  await writePreviewCapture(outputLink, captureBytes);

  assert.deepEqual(await readFile(protectedFile), protectedBytes);
  assert.deepEqual(await readFile(outputLink), captureBytes);
  assert.equal((await stat(protectedFile)).ino, sharedInode);
  assert.notEqual((await stat(outputLink)).ino, sharedInode);
});

test("rejects an outside path whose physical parent resolves into the repository", async (context) => {
  const temporaryDirectory = await mkdtemp(
    join(tmpdir(), "pinpop-map-preview-parent-link-"),
  );
  context.after(() => rm(temporaryDirectory, { recursive: true, force: true }));
  const repositoryLink = join(temporaryDirectory, "repository-link");
  await symlink(MAP_THEME_PREVIEW_REPOSITORY_ROOT, repositoryLink, "dir");

  await assert.rejects(
    () =>
      writePreviewCapture(
        join(repositoryLink, "capture.png"),
        Buffer.from("not-a-capture"),
      ),
    /parent must resolve outside the repository/,
  );
});

test("closes the preview server when Chrome launch fails", async () => {
  const cleanup = [];

  await assert.rejects(
    () =>
      runBrowserSmoke({
        outputPath: join(tmpdir(), "pinpop-map-theme-preview-test.png"),
        startPreview: async () => ({
          close: async () => cleanup.push("preview"),
        }),
        launchBrowser: async () => {
          throw new Error("Chrome unavailable");
        },
      }),
    /Chrome unavailable/,
  );
  assert.deepEqual(cleanup, ["preview"]);
});

test("closes partially acquired browser resources in reverse order", async () => {
  const cleanup = [];

  await assert.rejects(
    () =>
      runBrowserSmoke({
        outputPath: join(tmpdir(), "pinpop-map-theme-preview-test.png"),
        startPreview: async () => ({
          close: async () => cleanup.push("preview"),
        }),
        launchBrowser: async () => ({
          newContext: async () => {
            throw new Error("Context unavailable");
          },
          close: async () => cleanup.push("browser"),
        }),
      }),
    /Context unavailable/,
  );
  assert.deepEqual(cleanup, ["browser", "preview"]);
});

test("reports verified PNG evidence and rejects bytes that drift from the manifest", async () => {
  const candidate = await readCandidate();
  const asset = candidate.assets[0];
  const bytes = await readFile(
    resolve(MAP_THEME_PREVIEW_REPOSITORY_ROOT, asset.repositoryPath),
  );
  const snapshot = verifyCandidateAssetSnapshot(asset, bytes);

  assert.deepEqual(snapshot.evidence, {
    logicalId: asset.logicalId,
    sha256: asset.sha256,
    width: asset.width,
    height: asset.height,
    encodedBytes: asset.encodedBytes,
  });

  const tampered = Buffer.from(bytes);
  tampered[Math.floor(tampered.length / 2)] ^= 1;
  assert.throws(
    () => verifyCandidateAssetSnapshot(asset, tampered),
    /Candidate asset bytes do not match/,
  );
});

test("registers walkway then carriageway at pixelRatio 1 and reports 2/2 ready", async () => {
  const candidate = await readCandidate();
  const images = new Map([["provider-label", { untouched: true }]]);
  const calls = [];
  const renderer = {
    hasImage: (id) => images.has(id),
    addImage: (id, image, options) => {
      calls.push(["add", id, options]);
      images.set(id, image);
    },
    removeImage: (id) => {
      calls.push(["remove", id]);
      images.delete(id);
    },
  };
  const result = await registerRoadPatternsAtomically({
    candidate,
    renderer,
    loadImage: async (asset) => ({ logicalId: asset.logicalId }),
  });
  const expectedIds = candidate.roadPatterns.registrations.map(
    (registration) => registration.assetId,
  );

  assert.deepEqual(result, { ready: true, error: null, ids: expectedIds });
  assert.deepEqual(
    calls,
    expectedIds.map((id) => ["add", id, { pixelRatio: 1 }]),
  );
  assert.equal(images.get("provider-label").untouched, true);
});

test("rolls back the first road pattern when the second registration fails", async () => {
  const candidate = await readCandidate();
  const images = new Map([["provider-label", { untouched: true }]]);
  const calls = [];
  const secondId = candidate.roadPatterns.registrations[1].assetId;
  const renderer = {
    hasImage: (id) => images.has(id),
    addImage: (id, image) => {
      calls.push(["add", id]);
      if (id === secondId) throw new Error("SECOND_PATTERN_FAILED");
      images.set(id, image);
    },
    removeImage: (id) => {
      calls.push(["remove", id]);
      images.delete(id);
    },
  };
  const result = await registerRoadPatternsAtomically({
    candidate,
    renderer,
    loadImage: async (asset) => ({ logicalId: asset.logicalId }),
  });

  assert.deepEqual(result, {
    ready: false,
    error: "SECOND_PATTERN_FAILED",
    ids: [],
  });
  assert.deepEqual(
    [...images.keys()],
    ["provider-label"],
  );
  assert.deepEqual(calls.at(-1), [
    "remove",
    candidate.roadPatterns.registrations[0].assetId,
  ]);
});

test("rolls back both road patterns when the second add mutates before throwing", async () => {
  const candidate = await readCandidate();
  const images = new Map([["provider-label", { untouched: true }]]);
  const secondId = candidate.roadPatterns.registrations[1].assetId;
  const renderer = {
    hasImage: (id) => images.has(id),
    addImage: (id, image) => {
      images.set(id, image);
      if (id === secondId) throw new Error("SECOND_PATTERN_PARTIAL_FAILURE");
    },
    removeImage: (id) => images.delete(id),
  };
  const result = await registerRoadPatternsAtomically({
    candidate,
    renderer,
    loadImage: async (asset) => ({ logicalId: asset.logicalId }),
  });

  assert.deepEqual(result, {
    ready: false,
    error: "SECOND_PATTERN_PARTIAL_FAILURE",
    ids: [],
  });
  assert.deepEqual([...images.keys()], ["provider-label"]);
});

test("registers the approved subway track at pixelRatio 8 without touching provider images", async () => {
  const candidate = await readCandidate();
  const images = new Map([["provider-label", { untouched: true }]]);
  const calls = [];
  const renderer = {
    hasImage: (id) => images.has(id),
    addImage: (id, image, options) => {
      calls.push(["add", id, options]);
      images.set(id, image);
    },
    removeImage: (id) => {
      calls.push(["remove", id]);
      images.delete(id);
    },
  };
  const result = await registerSubwayTrackPattern({
    candidate,
    renderer,
    loadImage: async (asset) => ({ logicalId: asset.logicalId }),
  });
  const trackId = candidate.subwayTrackPattern.registration.assetId;

  assert.deepEqual(result, { ready: true, error: null, ids: [trackId] });
  assert.deepEqual(calls, [["add", trackId, { pixelRatio: 8 }]]);
  assert.equal(images.get("provider-label").untouched, true);
});

test("removes a partially registered subway track and keeps the solid-route fallback", async () => {
  const candidate = await readCandidate();
  const images = new Map([["provider-label", { untouched: true }]]);
  const calls = [];
  const trackId = candidate.subwayTrackPattern.registration.assetId;
  const renderer = {
    hasImage: (id) => images.has(id),
    addImage: (id, image) => {
      calls.push(["add", id]);
      images.set(id, image);
      throw new Error("TRACK_PATTERN_FAILED");
    },
    removeImage: (id) => {
      calls.push(["remove", id]);
      images.delete(id);
    },
  };
  const result = await registerSubwayTrackPattern({
    candidate,
    renderer,
    loadImage: async (asset) => ({ logicalId: asset.logicalId }),
  });

  assert.deepEqual(result, {
    ready: false,
    error: "TRACK_PATTERN_FAILED",
    ids: [],
  });
  assert.deepEqual([...images.keys()], ["provider-label"]);
  assert.deepEqual(calls, [
    ["add", trackId],
    ["remove", trackId],
  ]);
});
