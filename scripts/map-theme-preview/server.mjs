import { createHash } from "node:crypto";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { dirname, isAbsolute, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const SCRIPT_DIRECTORY = dirname(fileURLToPath(import.meta.url));
export const MAP_THEME_PREVIEW_REPOSITORY_ROOT = resolve(
  SCRIPT_DIRECTORY,
  "../..",
);
const CANDIDATE_PATH = resolve(
  MAP_THEME_PREVIEW_REPOSITORY_ROOT,
  "frontend/packages/shared/src/map/user-approved-map-theme-v2.json",
);
const STATION_FONT_SOURCE_PATH = resolve(
  SCRIPT_DIRECTORY,
  "assets/noto-sans-kr-bold-seongsu.woff2.base64",
);
const STATION_FONT_ROUTE = "/preview-fonts/noto-sans-kr-bold-seongsu.woff2";
const STATION_FONT_SHA256 =
  "08bea6b39ffa59742b31d2b2c26688c79470fefe187ab9e6390666bc97277ac4";
const STATION_FONT_ENCODED_BYTES = 3_900;
const PNG_SIGNATURE = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
const ALLOWED_PNG_CHUNKS = new Set([
  "IHDR",
  "PLTE",
  "IDAT",
  "IEND",
  "tRNS",
  "sRGB",
  "gAMA",
  "cHRM",
]);
const ALLOWED_ASSET_ROLES = new Set([
  "surface-background",
  "water-area",
  "road-walkway",
  "road-carriageway",
  "subway-track",
  "subway-station",
  "favorite-marker",
]);

function isInsideRepository(absolutePath) {
  const pathFromRoot = relative(
    MAP_THEME_PREVIEW_REPOSITORY_ROOT,
    absolutePath,
  );
  return (
    pathFromRoot !== "" &&
    pathFromRoot !== ".." &&
    !pathFromRoot.startsWith(
      `..${process.platform === "win32" ? "\\" : "/"}`,
    ) &&
    !isAbsolute(pathFromRoot)
  );
}

function assetRoute(logicalId) {
  return `/assets/${encodeURIComponent(logicalId)}.png`;
}

export async function registerRoadPatternsAtomically({
  candidate,
  renderer,
  loadImage,
}) {
  const registrations = candidate.roadPatterns.registrations;
  const registered = [];
  const attempted = [];

  try {
    const loaded = await Promise.all(
      registrations.map(async (registration) => {
        const asset = candidate.assets.find(
          (entry) => entry.logicalId === registration.assetId,
        );

        if (asset === undefined) {
          throw new Error(`ROAD_PATTERN_ASSET_MISSING:${registration.assetId}`);
        }

        return {
          registration,
          image: await loadImage(asset),
        };
      }),
    );

    for (const { registration } of loaded) {
      if (renderer.hasImage(registration.assetId)) {
        throw new Error(`IMAGE_COLLISION:${registration.assetId}`);
      }
    }

    for (const { registration, image } of loaded) {
      attempted.push(registration.assetId);
      renderer.addImage(registration.assetId, image, {
        pixelRatio: candidate.roadPatterns.pixelRatio,
      });
      registered.push(registration.assetId);
    }

    return { ready: true, error: null, ids: [...registered] };
  } catch (error) {
    for (const id of [...attempted].reverse()) {
      if (renderer.hasImage(id)) renderer.removeImage(id);
    }

    return {
      ready: false,
      error: error instanceof Error ? error.message : "unknown",
      ids: [],
    };
  }
}

export async function registerSubwayTrackPattern({
  candidate,
  renderer,
  loadImage,
}) {
  const { assetId } = candidate.subwayTrackPattern.registration;
  let registrationAttempted = false;

  try {
    const asset = candidate.assets.find((entry) => entry.logicalId === assetId);

    if (asset === undefined) {
      throw new Error(`SUBWAY_TRACK_ASSET_MISSING:${assetId}`);
    }

    const image = await loadImage(asset);

    if (renderer.hasImage(assetId)) {
      throw new Error(`IMAGE_COLLISION:${assetId}`);
    }

    registrationAttempted = true;
    renderer.addImage(assetId, image, {
      pixelRatio: candidate.subwayTrackPattern.pixelRatio,
    });
    return { ready: true, error: null, ids: [assetId] };
  } catch (error) {
    if (registrationAttempted && renderer.hasImage(assetId)) {
      renderer.removeImage(assetId);
    }

    return {
      ready: false,
      error: error instanceof Error ? error.message : "unknown",
      ids: [],
    };
  }
}

export function resolveSubwayStationLabel(properties, field) {
  const source =
    typeof properties === "object" && properties !== null ? properties : {};
  const priority = Array.isArray(field?.properties) ? field.properties : [];

  for (const property of priority) {
    if (
      typeof property === "string" &&
      Object.hasOwn(source, property) &&
      typeof source[property] === "string"
    ) {
      return { sourceProperty: property, text: source[property] };
    }
  }

  return {
    sourceProperty: null,
    text: typeof field?.fallback === "string" ? field.fallback : "",
  };
}

export function interpolateLinearStops(stops, zoom) {
  if (zoom <= stops[0][0]) return stops[0][1];
  if (zoom >= stops[stops.length - 1][0]) return stops[stops.length - 1][1];

  for (let index = 1; index < stops.length; index += 1) {
    const upper = stops[index];
    const lower = stops[index - 1];

    if (zoom > upper[0]) continue;

    const progress = (zoom - lower[0]) / (upper[0] - lower[0]);
    return Number(
      (lower[1] + (upper[1] - lower[1]) * progress).toFixed(6),
    );
  }

  return stops[stops.length - 1][1];
}

export function createMapLibreLineOffsetPath({ points, offset }) {
  if (
    !Array.isArray(points) ||
    points.length < 2 ||
    !Number.isFinite(offset) ||
    !points.every(
      (point) =>
        Array.isArray(point) &&
        point.length === 2 &&
        point.every(Number.isFinite),
    )
  ) {
    throw new Error("Line-offset projection input is invalid.");
  }

  const segmentNormals = [];

  for (let index = 1; index < points.length; index += 1) {
    const start = points[index - 1];
    const end = points[index];
    const deltaX = end[0] - start[0];
    const deltaY = end[1] - start[1];
    const length = Math.hypot(deltaX, deltaY);

    segmentNormals.push(
      length === 0 ? null : [-deltaY / length, deltaX / length],
    );
  }

  if (segmentNormals.every((normal) => normal === null)) {
    throw new Error("Line-offset path has no drawable segment.");
  }

  const nearestNormal = (index, direction) => {
    for (
      let cursor = index;
      cursor >= 0 && cursor < segmentNormals.length;
      cursor += direction
    ) {
      if (segmentNormals[cursor] !== null) return segmentNormals[cursor];
    }
    return null;
  };

  return points.map(([x, y], index) => {
    const before = nearestNormal(index - 1, -1);
    const after = nearestNormal(index, 1);

    if (before === null && after === null) {
      throw new Error("Line-offset point has no adjacent drawable segment.");
    }

    if (before === null || after === null) {
      const normal = before ?? after;
      return [x + normal[0] * offset, y + normal[1] * offset];
    }

    const sumX = before[0] + after[0];
    const sumY = before[1] + after[1];
    const sumLength = Math.hypot(sumX, sumY);

    if (sumLength < 1e-6) {
      return [x + after[0] * offset, y + after[1] * offset];
    }

    const miterX = sumX / sumLength;
    const miterY = sumY / sumLength;
    const denominator = miterX * after[0] + miterY * after[1];

    if (Math.abs(denominator) < 0.25) {
      return [x + after[0] * offset, y + after[1] * offset];
    }

    const maximumMiter = Math.abs(offset) * 4;
    const requestedMiter = offset / denominator;
    const boundedMiter = Math.max(
      -maximumMiter,
      Math.min(maximumMiter, requestedMiter),
    );

    return [x + miterX * boundedMiter, y + miterY * boundedMiter];
  });
}

export function createMapLibreLinePatternPlan({
  points,
  phasePoints = points,
  imageWidth,
  imageHeight,
  pixelRatio,
  lineWidth,
}) {
  if (
    !Array.isArray(points) ||
    points.length < 2 ||
    !Array.isArray(phasePoints) ||
    phasePoints.length !== points.length ||
    !Number.isFinite(imageWidth) ||
    imageWidth <= 0 ||
    !Number.isFinite(imageHeight) ||
    imageHeight <= 0 ||
    !Number.isFinite(pixelRatio) ||
    pixelRatio <= 0 ||
    !Number.isFinite(lineWidth) ||
    lineWidth <= 0
  ) {
    throw new Error("Line-pattern projection input is invalid.");
  }

  const displayWidth = imageWidth / pixelRatio;
  const displayHeight = imageHeight / pixelRatio;
  const patternLength = (displayWidth / displayHeight) * lineWidth;
  const segments = [];
  let lineDistance = 0;

  for (let index = 1; index < points.length; index += 1) {
    const start = points[index - 1];
    const end = points[index];
    const phaseStart = phasePoints[index - 1];
    const phaseEnd = phasePoints[index];

    if (
      !Array.isArray(start) ||
      start.length !== 2 ||
      !start.every(Number.isFinite) ||
      !Array.isArray(end) ||
      end.length !== 2 ||
      !end.every(Number.isFinite) ||
      !Array.isArray(phaseStart) ||
      phaseStart.length !== 2 ||
      !phaseStart.every(Number.isFinite) ||
      !Array.isArray(phaseEnd) ||
      phaseEnd.length !== 2 ||
      !phaseEnd.every(Number.isFinite)
    ) {
      throw new Error("Line-pattern point is invalid.");
    }

    const deltaX = end[0] - start[0];
    const deltaY = end[1] - start[1];
    const length = Math.hypot(deltaX, deltaY);
    const phaseLength = Math.hypot(
      phaseEnd[0] - phaseStart[0],
      phaseEnd[1] - phaseStart[1],
    );

    if (length === 0) {
      continue;
    }

    segments.push({
      startX: start[0],
      startY: start[1],
      angle: Math.atan2(deltaY, deltaX),
      length,
      lineDistance,
      phase: lineDistance % patternLength,
    });
    lineDistance += phaseLength;
  }

  if (segments.length === 0) {
    throw new Error("Line-pattern path has no drawable segment.");
  }

  return { patternLength, totalLength: lineDistance, segments };
}

function inspectCandidatePng(bytes) {
  if (
    bytes.length < PNG_SIGNATURE.length ||
    !bytes.subarray(0, PNG_SIGNATURE.length).equals(PNG_SIGNATURE)
  ) {
    throw new Error("Candidate asset is not a PNG.");
  }

  let offset = PNG_SIGNATURE.length;
  let width = 0;
  let height = 0;
  let colorType = null;
  const chunks = [];

  while (offset < bytes.length) {
    if (offset + 12 > bytes.length) {
      throw new Error("Candidate PNG chunk header is truncated.");
    }

    const length = bytes.readUInt32BE(offset);
    const type = bytes.toString("ascii", offset + 4, offset + 8);
    const dataStart = offset + 8;
    const dataEnd = dataStart + length;
    const nextOffset = dataEnd + 4;

    if (nextOffset > bytes.length || !ALLOWED_PNG_CHUNKS.has(type)) {
      throw new Error("Candidate PNG contains an invalid chunk.");
    }

    chunks.push(type);

    if (type === "IHDR") {
      if (chunks.length !== 1 || length !== 13) {
        throw new Error("Candidate PNG has an invalid IHDR.");
      }

      width = bytes.readUInt32BE(dataStart);
      height = bytes.readUInt32BE(dataStart + 4);
      colorType = bytes[dataStart + 9];

      if (
        bytes[dataStart + 8] !== 8 ||
        ![2, 6].includes(colorType) ||
        bytes[dataStart + 10] !== 0 ||
        bytes[dataStart + 11] !== 0 ||
        bytes[dataStart + 12] !== 0
      ) {
        throw new Error("Candidate PNG has an unsupported pixel format.");
      }
    }

    if (type === "IEND" && (length !== 0 || nextOffset !== bytes.length)) {
      throw new Error("Candidate PNG has an invalid IEND.");
    }

    offset = nextOffset;
  }

  if (
    offset !== bytes.length ||
    chunks.filter((chunk) => chunk === "IHDR").length !== 1 ||
    chunks.filter((chunk) => chunk === "IEND").length !== 1 ||
    !chunks.includes("IDAT") ||
    chunks.at(-1) !== "IEND"
  ) {
    throw new Error("Candidate PNG structure is incomplete.");
  }

  return { width, height, colorType };
}

export function verifyCandidateAssetSnapshot(asset, sourceBytes) {
  if (
    asset === null ||
    typeof asset !== "object" ||
    typeof asset.logicalId !== "string" ||
    typeof asset.role !== "string" ||
    !ALLOWED_ASSET_ROLES.has(asset.role) ||
    typeof asset.encodedBytes !== "number" ||
    typeof asset.sha256 !== "string" ||
    typeof asset.width !== "number" ||
    typeof asset.height !== "number"
  ) {
    throw new Error("Candidate asset manifest entry is invalid.");
  }

  const bytes = Buffer.from(sourceBytes);
  const sha256 = createHash("sha256").update(bytes).digest("hex");
  const png = inspectCandidatePng(bytes);
  const expectedColorType =
    asset.role === "subway-track" ||
    asset.role === "subway-station" ||
    asset.role === "favorite-marker"
      ? 6
      : 2;

  if (
    bytes.length !== asset.encodedBytes ||
    sha256 !== asset.sha256 ||
    png.width !== asset.width ||
    png.height !== asset.height ||
    png.colorType !== expectedColorType
  ) {
    throw new Error(`Candidate asset bytes do not match ${asset.logicalId}.`);
  }

  return {
    bytes,
    evidence: {
      logicalId: asset.logicalId,
      sha256,
      width: png.width,
      height: png.height,
      encodedBytes: bytes.length,
    },
  };
}

function htmlDocument(candidate, stationFont) {
  const serializedCandidate = JSON.stringify(candidate).replaceAll(
    "<",
    "\\u003c",
  );
  const serializedStationFont = JSON.stringify({
    family: stationFont.family,
    route: stationFont.route,
    sha256: stationFont.sha256,
    encodedBytes: stationFont.encodedBytes,
  }).replaceAll("<", "\\u003c");
  const serializedLinePatternPlanner =
    createMapLibreLinePatternPlan.toString();
  const serializedLineOffsetPlanner =
    createMapLibreLineOffsetPath.toString();
  const stationRule = candidate.rules.find(
    (rule) => rule.semanticRole === "subway-station",
  );
  const stationLabelFixture = resolveSubwayStationLabel(
    {
      "name:ko": "성수역",
      name_ko: "성수역 대체",
      name: "Seongsu",
      name_en: "Seongsu Station",
    },
    stationRule?.style?.label?.field,
  );
  const serializedStationLabelFixture = JSON.stringify(
    stationLabelFixture,
  ).replaceAll("<", "\\u003c");

  return `<!doctype html>
<html lang="ko">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <title>PinPop Honey Garden candidate</title>
    <style>
      * { box-sizing: border-box; }
      html, body { margin: 0; min-height: 100%; }
      body {
        background: #f4efe4;
        color: #38342d;
        font-family: ui-rounded, "SF Pro Rounded", "Apple SD Gothic Neo", sans-serif;
        padding: 24px 30px 40px;
      }
      header {
        align-items: end;
        display: flex;
        justify-content: space-between;
        margin: 0 auto 16px;
        max-width: ${candidate.previewFixture.viewportWidth}px;
      }
      h1 { font-size: 28px; letter-spacing: -0.04em; margin: 0 0 4px; }
      p { margin: 0; }
      .subtitle { color: #6b655b; font-size: 14px; }
      .preview-status {
        color: #5f755f;
        font-size: 12px;
        font-weight: 750;
        margin-top: 5px;
      }
      .identity {
        background: #ffffffcc;
        border: 1px solid #d9d0c0;
        border-radius: 14px;
        color: #6b655b;
        font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
        font-size: 11px;
        line-height: 1.5;
        max-width: 570px;
        padding: 10px 13px;
        text-align: right;
      }
      .preview-stage {
        background: #fffaf0;
        border: 1px solid #d7cbb8;
        border-radius: 28px;
        box-shadow: 0 24px 70px #5f4e3424;
        display: grid;
        gap: 14px;
        grid-template-columns: repeat(${Math.min(candidate.previewFixture.zooms.length, 3)}, 1fr);
        grid-template-rows: repeat(${Math.ceil(candidate.previewFixture.zooms.length / 3)}, minmax(0, 1fr));
        height: ${candidate.previewFixture.viewportHeight}px;
        margin: 0 auto;
        overflow: hidden;
        padding: 14px;
        width: ${candidate.previewFixture.viewportWidth}px;
      }
      .panel {
        background: #ffffff;
        border: 1px solid #d7cbb8;
        border-radius: 20px;
        display: grid;
        grid-template-rows: auto 1fr auto;
        min-width: 0;
        overflow: hidden;
      }
      .panel-heading {
        align-items: center;
        display: flex;
        justify-content: space-between;
        padding: 13px 15px 10px;
      }
      .zoom-name { font-size: 15px; font-weight: 750; }
      .zoom-value {
        background: #eee6d6;
        border-radius: 999px;
        color: #645e53;
        font-size: 12px;
        font-weight: 700;
        padding: 5px 9px;
      }
      canvas { display: block; height: 100%; width: 100%; }
      .panel-note {
        align-items: center;
        color: #6b655b;
        display: flex;
        font-size: 11px;
        justify-content: space-between;
        padding: 9px 13px 12px;
      }
      .legend-dot {
        background: currentColor;
        border-radius: 999px;
        display: inline-block;
        height: 7px;
        margin-right: 5px;
        width: 7px;
      }
      footer {
        color: #6b655b;
        font-size: 12px;
        margin: 14px auto 0;
        max-width: ${candidate.previewFixture.viewportWidth}px;
        text-align: center;
      }
    </style>
  </head>
  <body>
    <header>
      <div>
        <h1>Honey Garden</h1>
        <p class="subtitle">승인 선택 고정 · synthetic geometry · zero provider network</p>
        <p class="preview-status" data-testid="preview-status">READY · 도로·선로 재질 확인 중</p>
      </div>
      <div class="identity" data-testid="candidate-identity"></div>
    </header>
    <main class="preview-stage" data-testid="preview-stage"></main>
    <footer>Shared canonical recipe · repository-owned PNG · authoring preview only</footer>
    <script id="candidate" type="application/json">${serializedCandidate}</script>
    <script>
      (() => {
        "use strict";
        const candidate = JSON.parse(document.getElementById("candidate").textContent);
        const stationLabelFixture = ${serializedStationLabelFixture};
        const stationFont = ${serializedStationFont};
        const createMapLibreLinePatternPlan = ${serializedLinePatternPlanner};
        const createMapLibreLineOffsetPath = ${serializedLineOffsetPlanner};
        const stage = document.querySelector("[data-testid=preview-stage]");
        const identity = document.querySelector("[data-testid=candidate-identity]");
        const previewStatus = document.querySelector("[data-testid=preview-status]");
        const assetByRole = new Map(candidate.assets.map((asset) => [asset.role, asset]));
        const ruleByRole = new Map(candidate.rules.map((rule) => [rule.semanticRole, rule]));
        const selection = candidate.approvedSelection;
        const selectionId = [selection.theme, selection.tile, selection.road, selection.subwayStation].join("/");
        const assetUrl = (asset) => "/assets/" + encodeURIComponent(asset.logicalId) + ".png";

        identity.textContent = [
          candidate.candidateId,
          selectionId,
          candidate.manifestRevision,
          candidate.manifestDigest,
          candidate.previewHarnessRevision + " · " + candidate.previewFixture.id,
        ].join(" · ");

        const loadImage = (asset) => new Promise((resolveImage, rejectImage) => {
          const image = new Image();
          image.decoding = "sync";
          image.onload = () => resolveImage(image);
          image.onerror = () => rejectImage(new Error("Failed to load " + asset.logicalId));
          image.src = assetUrl(asset);
        });

        const loadStationFont = async () => {
          const face = new FontFace(
            stationFont.family,
            'url("' + stationFont.route + '") format("woff2")',
            { style: "normal", weight: "700" }
          );
          const loaded = await face.load();
          document.fonts.add(loaded);
          const resolved = await document.fonts.load(
            '700 16px "' + stationFont.family + '"',
            stationLabelFixture.text
          );
          if (loaded.status !== "loaded" || resolved.length !== 1) {
            throw new Error("Tracked station font did not resolve exactly.");
          }
          return stationFont;
        };

        const registerRoadPatterns = async (images) => {
          const registered = [];

          try {
            const loaded = await Promise.all(
              candidate.roadPatterns.registrations.map(async (registration) => {
                const asset = candidate.assets.find(
                  (entry) => entry.logicalId === registration.assetId
                );
                if (!asset) throw new Error("ROAD_PATTERN_ASSET_MISSING:" + registration.assetId);
                return { registration, image: await loadImage(asset) };
              })
            );

            for (const { registration } of loaded) {
              if (images.has(registration.assetId)) {
                throw new Error("IMAGE_COLLISION:" + registration.assetId);
              }
            }

            for (const { registration, image } of loaded) {
              images.set(registration.assetId, image);
              registered.push(registration.assetId);
            }

            return { ready: true, error: null, ids: registered.slice() };
          } catch (error) {
            for (const id of registered.reverse()) images.delete(id);
            return {
              ready: false,
              error: error instanceof Error ? error.message : "unknown",
              ids: [],
            };
          }
        };

        const registerSubwayTrackPattern = async (images) => {
          const assetId = candidate.subwayTrackPattern.registration.assetId;
          let registered = false;

          try {
            const asset = candidate.assets.find((entry) => entry.logicalId === assetId);
            if (!asset) throw new Error("SUBWAY_TRACK_ASSET_MISSING:" + assetId);
            const image = await loadImage(asset);
            if (images.has(assetId)) throw new Error("IMAGE_COLLISION:" + assetId);
            images.set(assetId, image);
            registered = true;
            return { ready: true, error: null, ids: [assetId] };
          } catch (error) {
            if (registered) images.delete(assetId);
            return {
              ready: false,
              error: error instanceof Error ? error.message : "unknown",
              ids: [],
            };
          }
        };

        const clamp = (value, minimum, maximum) => Math.max(minimum, Math.min(maximum, value));

        const interpolateNumber = (stops, zoom, base = 1) => {
          if (zoom <= stops[0][0]) return stops[0][1];
          if (zoom >= stops[stops.length - 1][0]) return stops[stops.length - 1][1];

          for (let index = 1; index < stops.length; index += 1) {
            const upper = stops[index];
            const lower = stops[index - 1];
            if (zoom > upper[0]) continue;
            const span = upper[0] - lower[0];
            const distance = zoom - lower[0];
            const progress = base === 1
              ? distance / span
              : (Math.pow(base, distance) - 1) / (Math.pow(base, span) - 1);
            return lower[1] + (upper[1] - lower[1]) * progress;
          }

          return stops[stops.length - 1][1];
        };

        const zoomValue = (value, zoom, base = 1) =>
          Array.isArray(value) ? interpolateNumber(value, zoom, base) : value;

        const hexChannels = (color) => [
          Number.parseInt(color.slice(1, 3), 16),
          Number.parseInt(color.slice(3, 5), 16),
          Number.parseInt(color.slice(5, 7), 16),
        ];

        const interpolateColor = (stops, zoom) => {
          if (zoom <= stops[0][0]) return stops[0][1];
          if (zoom >= stops[stops.length - 1][0]) return stops[stops.length - 1][1];
          for (let index = 1; index < stops.length; index += 1) {
            const upper = stops[index];
            const lower = stops[index - 1];
            if (zoom > upper[0]) continue;
            const progress = (zoom - lower[0]) / (upper[0] - lower[0]);
            const from = hexChannels(lower[1]);
            const to = hexChannels(upper[1]);
            return "rgb(" + from.map((channel, channelIndex) =>
              Math.round(channel + (to[channelIndex] - channel) * progress)
            ).join(",") + ")";
          }
          return stops[stops.length - 1][1];
        };

        const drawPath = (context, points, offsetX = 0, offsetY = 0) => {
          context.beginPath();
          points.forEach(([x, y], index) => {
            if (index === 0) context.moveTo(x + offsetX, y + offsetY);
            else context.lineTo(x + offsetX, y + offsetY);
          });
        };

        const applyLineLayout = (context, lineLayout) => {
          context.lineCap = lineLayout.cap;
          context.lineJoin = lineLayout.join;
        };

        const drawMapLibreLinePattern = ({
          context,
          canvas,
          points,
          phasePoints = points,
          image,
          pixelRatio,
          lineWidth,
          opacity,
          lineLayout,
        }) => {
          const cssWidth = canvas.clientWidth;
          const cssHeight = canvas.clientHeight;
          const pixelScale = canvas.width / cssWidth;
          const patternCanvas = document.createElement("canvas");
          const maskCanvas = document.createElement("canvas");
          patternCanvas.width = canvas.width;
          patternCanvas.height = canvas.height;
          maskCanvas.width = canvas.width;
          maskCanvas.height = canvas.height;
          const patternContext = patternCanvas.getContext("2d");
          const maskContext = maskCanvas.getContext("2d");
          patternContext.scale(pixelScale, pixelScale);
          maskContext.scale(pixelScale, pixelScale);
          patternContext.imageSmoothingEnabled = true;

          drawPath(maskContext, points);
          applyLineLayout(maskContext, lineLayout);
          maskContext.strokeStyle = "#000000";
          maskContext.lineWidth = lineWidth;
          maskContext.stroke();

          const plan = createMapLibreLinePatternPlan({
            points,
            phasePoints,
            imageWidth: image.width,
            imageHeight: image.height,
            pixelRatio,
            lineWidth,
          });
          const halfWidth = lineWidth / 2;

          for (const segment of plan.segments) {
            patternContext.save();
            patternContext.translate(segment.startX, segment.startY);
            patternContext.rotate(segment.angle);
            patternContext.beginPath();
            patternContext.rect(
              -halfWidth,
              -halfWidth,
              segment.length + lineWidth,
              lineWidth
            );
            patternContext.clip();

            let tileX = -segment.phase;
            while (tileX > -halfWidth) tileX -= plan.patternLength;
            for (
              ;
              tileX < segment.length + halfWidth;
              tileX += plan.patternLength
            ) {
              patternContext.drawImage(
                image,
                tileX,
                -halfWidth,
                plan.patternLength,
                lineWidth
              );
            }
            patternContext.restore();
          }

          patternContext.save();
          patternContext.setTransform(1, 0, 0, 1, 0, 0);
          patternContext.globalCompositeOperation = "destination-in";
          patternContext.drawImage(maskCanvas, 0, 0);
          patternContext.restore();

          context.save();
          context.globalAlpha = opacity;
          context.drawImage(patternCanvas, 0, 0, cssWidth, cssHeight);
          context.restore();
        };

        const lineSortValue = (feature, sortKey) => {
          const numericValue = Number(feature.properties?.[sortKey.property]);
          return Number.isFinite(numericValue) ? numericValue : sortKey.fallback;
        };

        const buildingShapes = (width, height) => [
          [[0.08, 0.12], [0.22, 0.11], [0.23, 0.2], [0.09, 0.21]],
          [[0.31, 0.08], [0.48, 0.09], [0.46, 0.19], [0.3, 0.18]],
          [[0.67, 0.15], [0.82, 0.13], [0.84, 0.24], [0.68, 0.25]],
          [[0.72, 0.72], [0.9, 0.7], [0.91, 0.8], [0.75, 0.82]],
          [[0.08, 0.82], [0.26, 0.8], [0.28, 0.9], [0.1, 0.91]],
        ].map((polygon) => polygon.map(([x, y]) => [x * width, y * height]));

        const tracePolygon = (context, points, offsetX = 0, offsetY = 0) => {
          context.beginPath();
          points.forEach(([x, y], index) => {
            if (index === 0) context.moveTo(x + offsetX, y + offsetY);
            else context.lineTo(x + offsetX, y + offsetY);
          });
          context.closePath();
        };

        const drawPanel = (canvas, zoom, images, roadPatterns, subwayTrackPattern) => {
          const pixelScale = window.devicePixelRatio || 1;
          const width = canvas.clientWidth;
          const height = canvas.clientHeight;
          canvas.width = Math.round(width * pixelScale);
          canvas.height = Math.round(height * pixelScale);
          const context = canvas.getContext("2d");
          context.scale(pixelScale, pixelScale);
          context.imageSmoothingEnabled = true;

          const groundPattern = context.createPattern(images.get("surface-background"), "repeat");
          const waterPattern = context.createPattern(images.get("water-area"), "repeat");
          const roadPatternImageById = new Map(
            candidate.roadPatterns.registrations.map((registration) => [
              registration.assetId,
              roadPatterns.ready ? images.get(registration.assetId) : null,
            ])
          );
          const subwayTrackAssetId = candidate.subwayTrackPattern.registration.assetId;
          const subwayTrackImage = subwayTrackPattern.ready
            ? images.get(subwayTrackAssetId)
            : null;
          const waterRule = ruleByRole.get("water-area");
          const waterwayRule = ruleByRole.get("waterway-line");
          const roadRule = ruleByRole.get("road-network");
          const buildingRule = ruleByRole.get("building-area");
          const subwayRouteRule = ruleByRole.get("subway-route");
          const stationRule = ruleByRole.get("subway-station");
          canvas.dataset.linePatternSemantics =
            "maplibre-line-distance-normal";

          // MapLibre line-offset uses CSS pixels; for polygon features a
          // positive value is an inset. This fixture applies the same inward
          // displacement to its upper, lower, left, and right shoreline sides.
          const waterPath = (lineOffset = 0) => {
            const upperY = lineOffset;
            const lowerY = -lineOffset;
            const leftX = -30 + lineOffset;
            const rightX = width + 30 - lineOffset;
            context.beginPath();
            context.moveTo(leftX, height * 0.2 + upperY);
            context.bezierCurveTo(width * 0.22, height * 0.1 + upperY, width * 0.14, height * 0.45 + upperY, width * 0.44, height * 0.46 + upperY);
            context.bezierCurveTo(width * 0.72, height * 0.46 + upperY, width * 0.7, height * 0.75 + upperY, rightX, height * 0.65 + upperY);
            context.lineTo(rightX, height * 0.82 + lowerY);
            context.bezierCurveTo(width * 0.68, height * 0.93 + lowerY, width * 0.7, height * 0.61 + lowerY, width * 0.43, height * 0.63 + lowerY);
            context.bezierCurveTo(width * 0.13, height * 0.62 + lowerY, width * 0.22, height * 0.29 + lowerY, leftX, height * 0.38 + lowerY);
            context.closePath();
          };

          const roadPaths = [
            { tier: "motorway", structure: "bridge", properties: { layer: 1 }, points: [[-20, height * 0.82], [width * 0.25, height * 0.7], [width * 0.52, height * 0.72], [width + 20, height * 0.88]] },
            { tier: "primary", structure: "ground", properties: { layer: 0 }, points: [[width * 0.18, -20], [width * 0.27, height * 0.28], [width * 0.5, height * 0.52], [width * 0.54, height + 20]] },
            { tier: "secondary", structure: "ground", properties: { layer: "0" }, points: [[width * 0.78, -20], [width * 0.69, height * 0.28], [width * 0.62, height * 0.58], [width * 0.76, height + 20]] },
            { tier: "tertiary", structure: "ground", properties: { layer: -1 }, points: [[-20, height * 0.28], [width * 0.22, height * 0.32], [width * 0.42, height * 0.23], [width * 0.64, height * 0.28]] },
            { tier: "minor", structure: "ground", properties: { layer: 0 }, points: [[width * 0.1, height * 0.58], [width * 0.3, height * 0.55], [width * 0.45, height * 0.65]] },
            { tier: "service", structure: "tunnel", properties: {}, points: [[width * 0.72, height * 0.44], [width * 0.88, height * 0.39], [width + 15, height * 0.44]] },
          ];
          const pathwayPaths = [
            { properties: { layer: -2 }, points: [[-15, height * 0.52], [width * 0.2, height * 0.46], [width * 0.4, height * 0.5], [width * 0.61, height * 0.42], [width + 15, height * 0.48]] },
            { properties: { layer: -1 }, points: [[width * 0.08, height + 15], [width * 0.2, height * 0.76], [width * 0.38, height * 0.69], [width * 0.49, height * 0.54]] },
          ];

          const drawRoadStructure = (structureId) => {
            const structure = roadRule.style.structures.find((entry) => entry.id === structureId);
            for (const tier of roadRule.style.tiers) {
              if (zoom < tier.minZoom) continue;
              const tierPaths = roadPaths
                .filter((entry) => entry.structure === structureId && entry.tier === tier.id)
                .sort((left, right) =>
                  lineSortValue(left, roadRule.style.lineLayout.sortKey) -
                  lineSortValue(right, roadRule.style.lineLayout.sortKey)
                );
              for (const road of tierPaths) {
                const base = roadRule.style.widthInterpolationBase;
                drawPath(context, road.points);
                applyLineLayout(context, roadRule.style.lineLayout);
                context.globalAlpha = zoomValue(tier.casingOpacity, zoom) * structure.opacity;
                context.strokeStyle = tier.casingColor;
                context.lineWidth = interpolateNumber(tier.casingWidthStops, zoom, base);
                context.stroke();
                drawPath(context, road.points);
                context.globalAlpha = zoomValue(tier.surfaceOpacity, zoom) * structure.opacity;
                context.strokeStyle = tier.surfaceColor;
                context.lineWidth = interpolateNumber(tier.surfaceWidthStops, zoom, base);
                context.stroke();
                const linePatternImage = roadPatternImageById.get(
                  tier.patternAssetId
                );
                if (
                  structure.patterns &&
                  roadPatterns.ready &&
                  zoom >= tier.patternMinZoom &&
                  linePatternImage != null
                ) {
                  drawMapLibreLinePattern({
                    context,
                    canvas,
                    points: road.points,
                    image: linePatternImage,
                    pixelRatio: candidate.roadPatterns.pixelRatio,
                    lineWidth: interpolateNumber(
                      tier.surfaceWidthStops,
                      zoom,
                      base
                    ),
                    opacity:
                      zoomValue(tier.patternOpacity, zoom) * structure.opacity,
                    lineLayout: roadRule.style.lineLayout,
                  });
                }
                if (
                  structure.highlights &&
                  tier.group === "carriageway" &&
                  tier.highlight !== null
                ) {
                  drawPath(context, road.points);
                  context.globalAlpha = interpolateNumber(tier.highlight.opacityStops, zoom) * structure.opacity;
                  context.strokeStyle = tier.highlight.color;
                  context.lineWidth = interpolateNumber(tier.highlight.widthStops, zoom, base);
                  context.shadowColor = tier.highlight.color;
                  context.shadowBlur = tier.highlight.blur;
                  context.stroke();
                  context.shadowBlur = 0;
                }
              }
            }

            if (structureId === "ground" && zoom >= roadRule.style.pathway.minZoom) {
              const pathway = roadRule.style.pathway;
              const sortedPathways = pathwayPaths.slice().sort((left, right) =>
                lineSortValue(left, pathway.lineLayout.sortKey) -
                lineSortValue(right, pathway.lineLayout.sortKey)
              );
              for (const path of sortedPathways) {
                drawPath(context, path.points);
                applyLineLayout(context, pathway.lineLayout);
                context.globalAlpha = interpolateNumber(pathway.casingOpacityStops, zoom);
                context.strokeStyle = pathway.casingColor;
                context.lineWidth = interpolateNumber(pathway.casingWidthStops, zoom);
                context.stroke();

                drawPath(context, path.points);
                context.globalAlpha = interpolateNumber(pathway.surfaceOpacityStops, zoom);
                context.strokeStyle = pathway.surfaceColor;
                context.lineWidth = interpolateNumber(pathway.surfaceWidthStops, zoom);
                context.stroke();

                const pathwayPatternImage = roadPatternImageById.get(
                  pathway.patternAssetId
                );
                if (
                  roadPatterns.ready &&
                  zoom >= pathway.patternMinZoom &&
                  pathwayPatternImage != null
                ) {
                  drawMapLibreLinePattern({
                    context,
                    canvas,
                    points: path.points,
                    image: pathwayPatternImage,
                    pixelRatio: candidate.roadPatterns.pixelRatio,
                    lineWidth: interpolateNumber(
                      pathway.surfaceWidthStops,
                      zoom
                    ),
                    opacity: interpolateNumber(
                      pathway.patternOpacityStops,
                      zoom
                    ),
                    lineLayout: pathway.lineLayout,
                  });
                }
              }
            }
            context.globalAlpha = 1;
            canvas.dataset.roadPatternsReady = String(roadPatterns.ready);
            canvas.dataset.roadPatternIds = roadPatterns.ids.join(",");
          };

          const shapes = buildingShapes(width, height);
          const drawBuildingPart = (part) => {
            const style = buildingRule.style[part];
            if (zoom < style.minZoom) return;
            for (const polygon of shapes) {
              if (part === "shadow") {
                tracePolygon(context, polygon, style.translate[0], style.translate[1]);
                context.globalAlpha = interpolateNumber(style.opacityStops, zoom);
                context.fillStyle = style.color;
                context.fill();
              } else if (part === "roof") {
                tracePolygon(context, polygon);
                context.globalAlpha = style.opacity;
                context.fillStyle = interpolateColor(style.colorStops, zoom);
                context.fill();
              } else {
                tracePolygon(context, polygon);
                context.globalAlpha = interpolateNumber(style.opacityStops, zoom);
                context.strokeStyle = style.color;
                context.lineWidth = interpolateNumber(style.widthStops, zoom);
                applyLineLayout(context, style.lineLayout);
                context.shadowColor = style.color;
                context.shadowBlur = style.blur;
                context.stroke();
                context.shadowBlur = 0;
              }
            }
            context.globalAlpha = 1;
          };

          const drawStation = () => {
            canvas.dataset.stationAsset = assetByRole.get("subway-station").logicalId;
            canvas.dataset.stationLabel = stationLabelFixture.text;
            canvas.dataset.stationLabelProperty = stationLabelFixture.sourceProperty || "";
            canvas.dataset.stationSymbolPlacement = stationRule.style.symbolPlacement;
            canvas.dataset.stationFontFamily = stationFont.family;
            canvas.dataset.stationFontSha256 = stationFont.sha256;
            canvas.dataset.stationFontReady = "true";
            canvas.dataset.stationLabelCoupled = String(
              stationRule.style.iconOptional === false &&
              stationRule.style.textOptional === false
            );
            canvas.dataset.stationLabelDrawn = "false";
            if (zoom < stationRule.minZoom) return;
            const style = stationRule.style;
            const label = style.label;
            const image = images.get("subway-station");
            const size = image.width / style.pixelRatio * interpolateNumber(style.sizeStops, zoom);
            const x = width * 0.83;
            const y = height * 0.3;
            const opacity = interpolateNumber(style.opacityStops, zoom);
            context.globalAlpha = opacity;
            context.drawImage(image, x - size / 2, y - size / 2, size, size);
            if (stationLabelFixture.text !== "") {
              const fontSize = interpolateNumber(label.sizeStops, zoom);
              const labelX = x + label.offset[0] * fontSize;
              const labelY = y + label.offset[1] * fontSize;
              context.font =
                '700 ' + fontSize + 'px "' + stationFont.family + '"';
              context.textAlign = "center";
              context.textBaseline = label.anchor;
              if ("letterSpacing" in context) {
                context.letterSpacing = label.letterSpacing + "em";
              }
              context.lineWidth = label.haloWidth * 2;
              context.strokeStyle = label.haloColor;
              context.shadowColor = label.haloColor;
              context.shadowBlur = label.haloBlur;
              context.strokeText(
                stationLabelFixture.text,
                labelX,
                labelY,
                label.maxWidth * fontSize
              );
              context.shadowBlur = 0;
              context.fillStyle = label.color;
              context.fillText(
                stationLabelFixture.text,
                labelX,
                labelY,
                label.maxWidth * fontSize
              );
              canvas.dataset.stationLabelDrawn = String(opacity > 0);
            }
            context.globalAlpha = 1;
          };

          const drawFavorites = () => {
            const image = images.get("favorite-marker");
            const baseSize = image.width / candidate.favorite.pixelRatio;
            const markers = [
              { x: width * 0.57, y: height * 0.59, selected: true },
              { x: width * 0.27, y: height * 0.72, selected: false },
              { x: width * 0.8, y: height * 0.64, selected: false },
            ];
            for (const marker of markers) {
              if (!marker.selected && zoom < 13) continue;
              const size = baseSize * (marker.selected ? candidate.favorite.selectedScale : candidate.favorite.defaultScale);
              context.drawImage(image, marker.x - size / 2, marker.y - size, size, size);
            }
            canvas.dataset.favoriteAsset = assetByRole.get("favorite-marker").logicalId;
          };

          const drawSubwayRoute = () => {
            const style = subwayRouteRule.style;
            const offsetIndex = candidate.previewFixture.subwayRouteOffsetIndex;
            const routeOffset = Number(
              (
                offsetIndex * interpolateNumber(style.offset.stops, zoom)
              ).toFixed(6)
            );
            canvas.dataset.subwayTrackPatternReady = String(subwayTrackPattern.ready);
            canvas.dataset.subwayTrackPatternIds = subwayTrackPattern.ids.join(",");
            canvas.dataset.subwayShadowTranslate = style.shadow.translate.join(",");
            canvas.dataset.subwayRouteOffsetProperty = style.offset.property;
            canvas.dataset.subwayRouteOffsetIndex = String(offsetIndex);
            canvas.dataset.subwayRouteOffset = String(routeOffset);
            canvas.dataset.subwayRouteOffsetSemantics =
              "maplibre-css-pixels-positive-feature-right";
            if (zoom < subwayRouteRule.minZoom) return;
            const route = [
              [-20, height * 0.13],
              [width * 0.18, height * 0.22],
              [width * 0.38, height * 0.42],
              [width * 0.63, height * 0.5],
              [width * 0.84, height * 0.33],
              [width + 20, height * 0.38],
            ];
            const offsetRoute = createMapLibreLineOffsetPath({
              points: route,
              offset: routeOffset,
            });
            applyLineLayout(context, style.lineLayout);

            drawPath(context, offsetRoute, style.shadow.translate[0], style.shadow.translate[1]);
            context.globalAlpha = interpolateNumber(style.shadow.opacityStops, zoom);
            context.strokeStyle = style.shadow.color;
            context.lineWidth = interpolateNumber(style.shadow.widthStops, zoom);
            context.shadowColor = style.shadow.color;
            context.shadowBlur = style.shadow.blur;
            context.stroke();
            context.shadowBlur = 0;

            drawPath(context, offsetRoute);
            context.globalAlpha = interpolateNumber(style.casing.opacityStops, zoom);
            context.strokeStyle = style.casing.color;
            context.lineWidth = interpolateNumber(style.casing.widthStops, zoom);
            context.stroke();

            drawPath(context, offsetRoute);
            context.globalAlpha = interpolateNumber(style.routeColor.opacityStops, zoom);
            context.strokeStyle = style.routeColor.fallback;
            context.lineWidth = interpolateNumber(style.routeColor.widthStops, zoom);
            context.stroke();

            if (
              subwayTrackPattern.ready &&
              zoom >= style.track.minZoom &&
              subwayTrackImage !== null
            ) {
              drawMapLibreLinePattern({
                context,
                canvas,
                points: offsetRoute,
                phasePoints: route,
                image: subwayTrackImage,
                pixelRatio: candidate.subwayTrackPattern.pixelRatio,
                lineWidth: interpolateNumber(style.track.widthStops, zoom),
                opacity: interpolateNumber(style.track.opacityStops, zoom),
                lineLayout: style.lineLayout,
              });
            }

            context.globalAlpha = 1;
          };

          const renderers = new Map([
            ["background", () => {
              context.fillStyle = candidate.background.color;
              context.fillRect(0, 0, width, height);
              if (zoom >= candidate.background.patternMinZoom && groundPattern !== null) {
                context.globalAlpha = interpolateNumber(candidate.background.patternOpacityStops, zoom);
                context.fillStyle = groundPattern;
                context.fillRect(0, 0, width, height);
                context.globalAlpha = 1;
              }
            }],
            ["land-convergence", () => {}],
            ["water-area", () => {
              waterPath();
              context.fillStyle = waterRule.style.color;
              context.globalAlpha = waterRule.style.opacity;
              context.fill();
              if (zoom >= waterRule.style.patternMinZoom && waterPattern !== null) {
                waterPath();
                context.fillStyle = waterPattern;
                context.fill();
              }
              if (zoom >= waterRule.style.outline.minZoom) {
                const outlineOffset = Number(
                  interpolateNumber(
                    waterRule.style.outline.offsetStops,
                    zoom
                  ).toFixed(6)
                );
                waterPath(outlineOffset);
                context.globalAlpha = interpolateNumber(waterRule.style.outline.opacityStops, zoom);
                context.strokeStyle = waterRule.style.outline.color;
                context.lineWidth = interpolateNumber(waterRule.style.outline.widthStops, zoom);
                applyLineLayout(context, waterRule.style.outline.lineLayout);
                context.shadowColor = waterRule.style.outline.color;
                context.shadowBlur = interpolateNumber(waterRule.style.outline.blurStops, zoom);
                context.stroke();
                context.shadowBlur = 0;
                canvas.dataset.waterOutlineOffset = String(outlineOffset);
                canvas.dataset.waterOutlineOffsetSemantics =
                  "maplibre-css-pixels-positive-polygon-inset";
              }
              context.globalAlpha = 1;
            }],
            ["waterway-line", () => {
              if (zoom < waterwayRule.minZoom) return;
              drawPath(context, [[width * 0.03, height * 0.14], [width * 0.22, height * 0.2], [width * 0.38, height * 0.36], [width * 0.46, height * 0.48]]);
              context.globalAlpha = waterwayRule.style.opacity;
              context.strokeStyle = waterwayRule.style.color;
              applyLineLayout(context, waterwayRule.style.lineLayout);
              context.lineWidth = interpolateNumber(waterwayRule.style.widthStops, zoom);
              context.stroke();
              context.globalAlpha = 1;
            }],
            ["road-network:tunnel", () => drawRoadStructure("tunnel")],
            ["building-area:shadow", () => drawBuildingPart("shadow")],
            ["building-area:roof", () => drawBuildingPart("roof")],
            ["building-area:outline", () => drawBuildingPart("outline")],
            ["road-network:ground", () => drawRoadStructure("ground")],
            ["road-network:bridge", () => drawRoadStructure("bridge")],
            ["subway-route", drawSubwayRoute],
            ["subway-station", drawStation],
            ["favorite-marker", drawFavorites],
          ]);

          for (const token of candidate.renderOrder) {
            const render = renderers.get(token);
            if (render === undefined) throw new Error("Unknown render token: " + token);
            render();
          }

          canvas.dataset.selection = selectionId;
        };

        const patternAssetRoles = new Set([
          "road-walkway",
          "road-carriageway",
          "subway-track",
        ]);
        Promise.all(
          candidate.assets
            .filter((asset) => !patternAssetRoles.has(asset.role))
            .map(async (asset) => [asset.role, await loadImage(asset)])
        )
          .then(async (entries) => {
            const images = new Map(entries);
            await loadStationFont();
            const roadPatterns = await registerRoadPatterns(images);
            const subwayTrackPattern = await registerSubwayTrackPattern(images);
            const roadStatus = roadPatterns.ready
              ? candidate.roadPatterns.diagnostics.readyText
              : candidate.roadPatterns.diagnostics.fallbackText +
                (roadPatterns.error ? " (" + roadPatterns.error + ")" : "");
            const subwayTrackStatus = subwayTrackPattern.ready
              ? candidate.subwayTrackPattern.diagnostics.readyText
              : candidate.subwayTrackPattern.diagnostics.fallbackText +
                (subwayTrackPattern.error ? " (" + subwayTrackPattern.error + ")" : "");
            previewStatus.textContent =
              "READY · 2종 배경 재질 ON · " + roadStatus + " · " + subwayTrackStatus;
            const names = ["저배율", "중배율", "전체", "동네", "세부"];
            candidate.previewFixture.zooms.forEach((zoom, index) => {
              const article = document.createElement("article");
              article.className = "panel";
              const heading = document.createElement("div");
              heading.className = "panel-heading";
              const title = document.createElement("span");
              title.className = "zoom-name";
              title.textContent = names[index] || "지도";
              const zoomLabel = document.createElement("span");
              zoomLabel.className = "zoom-value";
              zoomLabel.textContent = "z" + zoom;
              heading.append(title, zoomLabel);
              const canvas = document.createElement("canvas");
              canvas.setAttribute("aria-label", "Synthetic approved Honey Garden fixture at zoom " + zoom);
              canvas.dataset.zoom = String(zoom);
              const note = document.createElement("div");
              note.className = "panel-note";
              const hierarchy = document.createElement("span");
              hierarchy.innerHTML = '<span class="legend-dot"></span>' + selectionId + " · land merged";
              const network = document.createElement("span");
              network.textContent = "loopback only";
              note.append(hierarchy, network);
              article.append(heading, canvas, note);
              stage.append(article);
              drawPanel(canvas, zoom, images, roadPatterns, subwayTrackPattern);
            });
            document.body.dataset.previewReady = "true";
            document.body.dataset.selection = selectionId;
            document.body.dataset.roadPatternsReady = String(roadPatterns.ready);
            document.body.dataset.roadPatternError = roadPatterns.error || "";
            document.body.dataset.roadPatternIds = roadPatterns.ids.join(",");
            document.body.dataset.subwayTrackPatternReady = String(subwayTrackPattern.ready);
            document.body.dataset.subwayTrackPatternError = subwayTrackPattern.error || "";
            document.body.dataset.subwayTrackPatternIds = subwayTrackPattern.ids.join(",");
            document.body.dataset.stationFontReady = "true";
            document.body.dataset.stationFontFamily = stationFont.family;
            document.body.dataset.stationFontSha256 = stationFont.sha256;
          })
          .catch((error) => {
            document.body.dataset.previewReady = "error";
            document.body.dataset.previewError = error instanceof Error ? error.message : "unknown";
          });
      })();
    </script>
  </body>
</html>`;
}

async function loadCandidate() {
  const candidate = JSON.parse(await readFile(CANDIDATE_PATH, "utf8"));

  if (
    candidate?.schemaVersion !== 2 ||
    candidate?.provenance !== "pinpop-generated" ||
    candidate?.ownerGenerationAttested !== true ||
    !Array.isArray(candidate.assets) ||
    candidate.assets.length === 0
  ) {
    throw new Error("Canonical candidate document is invalid.");
  }

  const manifestDigest = createHash("sha256")
    .update(JSON.stringify(candidate.assets))
    .digest("hex");

  if (manifestDigest !== candidate.manifestDigest) {
    throw new Error("Canonical candidate manifest digest is invalid.");
  }

  const stationRule = candidate.rules.find(
    (rule) => rule.semanticRole === "subway-station",
  );
  const stationFontFamily = stationRule?.style?.label?.font?.[0];

  if (
    typeof stationFontFamily !== "string" ||
    stationFontFamily.trim() === ""
  ) {
    throw new Error("Canonical station font family is invalid.");
  }

  const stationFontBase64 = (
    await readFile(STATION_FONT_SOURCE_PATH, "utf8")
  ).trim();
  const stationFontBytes = Buffer.from(stationFontBase64, "base64");

  if (
    stationFontBytes.toString("base64") !== stationFontBase64 ||
    stationFontBytes.length !== STATION_FONT_ENCODED_BYTES ||
    createHash("sha256").update(stationFontBytes).digest("hex") !==
      STATION_FONT_SHA256
  ) {
    throw new Error("Tracked station font subset is invalid.");
  }

  const stationFont = {
    family: stationFontFamily,
    route: STATION_FONT_ROUTE,
    sha256: STATION_FONT_SHA256,
    encodedBytes: STATION_FONT_ENCODED_BYTES,
    bytes: stationFontBytes,
  };

  const assetsByRoute = new Map();
  const verifiedAssets = [];

  for (const asset of candidate.assets) {
    const absolutePath = resolve(
      MAP_THEME_PREVIEW_REPOSITORY_ROOT,
      asset.repositoryPath,
    );

    if (!isInsideRepository(absolutePath)) {
      throw new Error("Candidate asset escaped the repository root.");
    }

    const route = assetRoute(asset.logicalId);

    if (assetsByRoute.has(route)) {
      throw new Error("Candidate asset route is duplicated.");
    }

    const snapshot = verifyCandidateAssetSnapshot(
      asset,
      await readFile(absolutePath),
    );
    assetsByRoute.set(route, snapshot.bytes);
    verifiedAssets.push(snapshot.evidence);
  }

  return { candidate, assetsByRoute, verifiedAssets, stationFont };
}

export async function startMapThemePreview({ port = 0 } = {}) {
  if (!Number.isSafeInteger(port) || port < 0 || port > 65_535) {
    throw new Error("Preview port must be an integer from 0 through 65535.");
  }

  const { candidate, assetsByRoute, verifiedAssets, stationFont } =
    await loadCandidate();
  const html = htmlDocument(candidate, stationFont);
  const server = createServer(async (request, response) => {
    const requestUrl = new URL(request.url ?? "/", "http://127.0.0.1");
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader(
      "Content-Security-Policy",
      "default-src 'self'; connect-src 'none'; font-src 'self'; img-src 'self' data:; object-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'",
    );

    if (request.method !== "GET") {
      response.writeHead(405).end();
      return;
    }

    if (requestUrl.pathname === "/") {
      response.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
      response.end(html);
      return;
    }

    if (requestUrl.pathname === "/favicon.ico") {
      response.writeHead(204).end();
      return;
    }

    if (requestUrl.pathname === stationFont.route) {
      response.writeHead(200, { "Content-Type": "font/woff2" });
      response.end(stationFont.bytes);
      return;
    }

    const assetBytes = assetsByRoute.get(requestUrl.pathname);

    if (assetBytes !== undefined) {
      response.writeHead(200, { "Content-Type": "image/png" });
      response.end(assetBytes);
      return;
    }

    response.writeHead(404).end();
  });

  await new Promise((resolveListen, rejectListen) => {
    server.once("error", rejectListen);
    server.listen(port, "127.0.0.1", () => {
      server.off("error", rejectListen);
      resolveListen();
    });
  });

  const address = server.address();

  if (address === null || typeof address === "string") {
    server.close();
    throw new Error("Preview server did not expose a TCP address.");
  }

  return {
    candidate,
    verifiedAssets,
    stationFont: {
      family: stationFont.family,
      route: stationFont.route,
      sha256: stationFont.sha256,
      encodedBytes: stationFont.encodedBytes,
    },
    url: `http://127.0.0.1:${address.port}`,
    close: () =>
      new Promise((resolveClose, rejectClose) => {
        server.close((error) => {
          if (error === undefined) resolveClose();
          else rejectClose(error);
        });
      }),
  };
}

async function runCli() {
  const portIndex = process.argv.indexOf("--port");
  const requestedPort =
    portIndex === -1 ? 0 : Number(process.argv[portIndex + 1]);
  const preview = await startMapThemePreview({ port: requestedPort });
  process.stdout.write(
    `${JSON.stringify({
      kind: "ready",
      url: preview.url,
      candidateId: preview.candidate.candidateId,
      manifestDigest: preview.candidate.manifestDigest,
    })}\n`,
  );

  const stop = async () => {
    await preview.close();
    process.exitCode = 0;
  };
  process.once("SIGINT", stop);
  process.once("SIGTERM", stop);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  runCli().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : error}\n`);
    process.exitCode = 1;
  });
}
