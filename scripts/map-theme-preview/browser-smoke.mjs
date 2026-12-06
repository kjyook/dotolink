import { createHash, randomBytes } from "node:crypto";
import { constants } from "node:fs";
import {
  lstat,
  mkdir,
  open,
  realpath,
  rename,
  unlink,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import playwrightTest from "../../frontend/apps/web/node_modules/@playwright/test/index.js";

import {
  interpolateLinearStops,
  MAP_THEME_PREVIEW_REPOSITORY_ROOT,
  startMapThemePreview,
} from "./server.mjs";

const { chromium } = playwrightTest;

function isOutsideDirectory(directory, target) {
  const pathFromDirectory = relative(directory, target);
  return (
    pathFromDirectory === ".." ||
    pathFromDirectory.startsWith(`..${sep}`) ||
    isAbsolute(pathFromDirectory)
  );
}

function assertLexicalOutputOutsideRepository(outputPath) {
  if (
    outputPath === MAP_THEME_PREVIEW_REPOSITORY_ROOT ||
    !isOutsideDirectory(MAP_THEME_PREVIEW_REPOSITORY_ROOT, outputPath)
  ) {
    throw new Error("Preview captures must stay outside the repository.");
  }
}

async function nearestExistingPhysicalAncestor(path) {
  let current = path;

  while (true) {
    try {
      return await realpath(current);
    } catch (error) {
      if (error?.code !== "ENOENT") throw error;
    }

    const parent = dirname(current);
    if (parent === current) throw new Error("Preview output parent is missing.");
    current = parent;
  }
}

async function openExclusiveCaptureTemporaryFile(outputDirectory) {
  const noFollow =
    typeof constants.O_NOFOLLOW === "number" ? constants.O_NOFOLLOW : 0;

  for (let attempt = 0; attempt < 16; attempt += 1) {
    const temporaryPath = join(
      outputDirectory,
      `.pinpop-map-theme-preview-${process.pid}-${randomBytes(12).toString("hex")}.tmp`,
    );

    try {
      return {
        handle: await open(
          temporaryPath,
          constants.O_WRONLY |
            constants.O_CREAT |
            constants.O_EXCL |
            noFollow,
          0o600,
        ),
        path: temporaryPath,
      };
    } catch (error) {
      if (error?.code !== "EEXIST") throw error;
    }
  }

  throw new Error("Could not allocate a unique preview capture file.");
}

export function outputPathFromArguments(arguments_ = process.argv) {
  const outputIndex = arguments_.indexOf("--output");
  const requested =
    outputIndex === -1
      ? join(tmpdir(), "pinpop-map-theme-preview.png")
      : arguments_[outputIndex + 1];

  if (typeof requested !== "string" || requested.trim() === "") {
    throw new Error("--output requires a non-empty path.");
  }

  const absoluteOutput = resolve(requested);
  assertLexicalOutputOutsideRepository(absoluteOutput);

  return absoluteOutput;
}

export async function writePreviewCapture(outputPath, bytes) {
  const absoluteOutput = resolve(outputPath);
  assertLexicalOutputOutsideRepository(absoluteOutput);

  const physicalRepositoryRoot = await realpath(
    MAP_THEME_PREVIEW_REPOSITORY_ROOT,
  );
  const outputDirectory = dirname(absoluteOutput);
  const physicalAncestor = await nearestExistingPhysicalAncestor(
    outputDirectory,
  );

  if (!isOutsideDirectory(physicalRepositoryRoot, physicalAncestor)) {
    throw new Error(
      "Preview capture parent must resolve outside the repository.",
    );
  }

  await mkdir(outputDirectory, { recursive: true });
  const physicalOutputDirectory = await realpath(outputDirectory);

  if (!isOutsideDirectory(physicalRepositoryRoot, physicalOutputDirectory)) {
    throw new Error(
      "Preview capture parent must resolve outside the repository.",
    );
  }

  try {
    const outputStats = await lstat(absoluteOutput);
    if (outputStats.isSymbolicLink()) {
      throw new Error("Preview capture output must not be a symbolic link.");
    }
  } catch (error) {
    if (error?.code !== "ENOENT") throw error;
  }

  const temporary = await openExclusiveCaptureTemporaryFile(outputDirectory);
  let temporaryClosed = false;
  let replaced = false;

  try {
    await temporary.handle.writeFile(bytes);
    await temporary.handle.sync();
    await temporary.handle.close();
    temporaryClosed = true;
    await rename(temporary.path, absoluteOutput);
    replaced = true;
  } finally {
    if (!temporaryClosed) {
      await temporary.handle.close().catch(() => {});
    }
    if (!replaced) {
      await unlink(temporary.path).catch((error) => {
        if (error?.code !== "ENOENT") throw error;
      });
    }
  }

  return absoluteOutput;
}

export async function runBrowserSmoke({
  outputPath = outputPathFromArguments(),
  startPreview = startMapThemePreview,
  launchBrowser = () => chromium.launch({ channel: "chrome", headless: true }),
  writeOutput = (value) => process.stdout.write(value),
} = {}) {
  let preview;
  let browser;
  let context;
  let operationError;

  try {
    preview = await startPreview();
    browser = await launchBrowser();
    context = await browser.newContext({
      viewport: { width: 1240, height: 900 },
      deviceScaleFactor: 1,
    });
    const requests = [];
    const nonLoopbackRequests = [];
    const pageErrors = [];

    await context.route("**/*", async (route) => {
      const requestUrl = new URL(route.request().url());
      requests.push(requestUrl.href);

      if (requestUrl.hostname !== "127.0.0.1") {
        nonLoopbackRequests.push(requestUrl.href);
        await route.abort("blockedbyclient");
        return;
      }

      await route.continue();
    });

    const page = await context.newPage();
    page.on("pageerror", (error) => pageErrors.push(error.message));

    await page.goto(preview.url, { waitUntil: "networkidle" });
    await page.locator('body[data-preview-ready="true"]').waitFor();

    const stage = page.locator('[data-testid="preview-stage"]');
    const bounds = await stage.boundingBox();

    if (
      bounds === null ||
      Math.round(bounds.width) !==
        preview.candidate.previewFixture.viewportWidth ||
      Math.round(bounds.height) !==
        preview.candidate.previewFixture.viewportHeight
    ) {
      throw new Error(
        "Actual-browser fixture viewport did not match the candidate identity.",
      );
    }

    if (
      (await page.locator("canvas").count()) !==
      preview.candidate.previewFixture.zooms.length
    ) {
      throw new Error(
        "Preview did not render every deterministic zoom fixture.",
      );
    }

    const expectedSelection = [
      preview.candidate.approvedSelection.theme,
      preview.candidate.approvedSelection.tile,
      preview.candidate.approvedSelection.road,
      preview.candidate.approvedSelection.subwayStation,
    ].join("/");
    const canvasIdentities = await page
      .locator("canvas")
      .evaluateAll((canvases) =>
        canvases.map((canvas) => ({
          zoom: Number(canvas.dataset.zoom),
          selection: canvas.dataset.selection,
          favoriteAsset: canvas.dataset.favoriteAsset,
          stationAsset: canvas.dataset.stationAsset,
          stationLabel: canvas.dataset.stationLabel,
          stationLabelProperty: canvas.dataset.stationLabelProperty,
          stationSymbolPlacement: canvas.dataset.stationSymbolPlacement,
          stationLabelCoupled: canvas.dataset.stationLabelCoupled,
          stationLabelDrawn: canvas.dataset.stationLabelDrawn,
          stationFontFamily: canvas.dataset.stationFontFamily,
          stationFontSha256: canvas.dataset.stationFontSha256,
          stationFontReady: canvas.dataset.stationFontReady,
          linePatternSemantics: canvas.dataset.linePatternSemantics,
          roadPatternsReady: canvas.dataset.roadPatternsReady,
          roadPatternIds: canvas.dataset.roadPatternIds,
          subwayTrackPatternReady: canvas.dataset.subwayTrackPatternReady,
          subwayTrackPatternIds: canvas.dataset.subwayTrackPatternIds,
          subwayShadowTranslate: canvas.dataset.subwayShadowTranslate,
          subwayRouteOffsetProperty:
            canvas.dataset.subwayRouteOffsetProperty,
          subwayRouteOffsetIndex: Number(
            canvas.dataset.subwayRouteOffsetIndex,
          ),
          subwayRouteOffset: Number(canvas.dataset.subwayRouteOffset),
          subwayRouteOffsetSemantics:
            canvas.dataset.subwayRouteOffsetSemantics,
          waterOutlineOffset: Number(canvas.dataset.waterOutlineOffset),
          waterOutlineOffsetSemantics:
            canvas.dataset.waterOutlineOffsetSemantics,
        })),
      );
    const canvasRenderDigest = createHash("sha256")
      .update(
        JSON.stringify(
          await page
            .locator("canvas")
            .evaluateAll((canvases) =>
              canvases.map((canvas) => canvas.toDataURL("image/png")),
            ),
        ),
      )
      .digest("hex");
    const favoriteAsset = preview.candidate.assets.find(
      (asset) => asset.role === "favorite-marker",
    );
    const stationAsset = preview.candidate.assets.find(
      (asset) => asset.role === "subway-station",
    );
    const expectedRoadPatternIds = preview.candidate.roadPatterns.registrations.map(
      (registration) => registration.assetId,
    );
    const expectedSubwayTrackPatternIds = [
      preview.candidate.subwayTrackPattern.registration.assetId,
    ];
    const subwayRouteRule = preview.candidate.rules.find(
      (rule) => rule.semanticRole === "subway-route",
    );
    const subwayStationRule = preview.candidate.rules.find(
      (rule) => rule.semanticRole === "subway-station",
    );

    if (subwayRouteRule === undefined || subwayStationRule === undefined) {
      throw new Error("Candidate subway recipe was missing.");
    }

    const expectedSubwayShadowTranslate =
      subwayRouteRule.style.shadow.translate.join(",");
    const expectedSubwayRouteOffset = {
      property: subwayRouteRule.style.offset.property,
      featureValue: preview.candidate.previewFixture.subwayRouteOffsetIndex,
      fallback: subwayRouteRule.style.offset.fallback,
      semantics: "maplibre-css-pixels-positive-feature-right",
      offsets: preview.candidate.previewFixture.zooms.map((zoom) => ({
        zoom,
        cssPixels: Number(
          (
            preview.candidate.previewFixture.subwayRouteOffsetIndex *
            interpolateLinearStops(subwayRouteRule.style.offset.stops, zoom)
          ).toFixed(6),
        ),
      })),
    };
    const waterRule = preview.candidate.rules.find(
      (rule) => rule.semanticRole === "water-area",
    );

    if (waterRule === undefined) {
      throw new Error("Candidate water recipe was missing.");
    }

    const expectedWaterOutline = {
      semantics: "maplibre-css-pixels-positive-polygon-inset",
      offsets: preview.candidate.previewFixture.zooms.map((zoom) => ({
        zoom,
        offset: interpolateLinearStops(
          waterRule.style.outline.offsetStops,
          zoom,
        ),
      })),
    };
    const expectedStationLabel = {
      sourceProperty: "name:ko",
      text: "성수역",
      symbolPlacement: subwayStationRule.style.symbolPlacement,
      coupled:
        subwayStationRule.style.iconOptional === false &&
        subwayStationRule.style.textOptional === false,
      drawnZooms: preview.candidate.previewFixture.zooms.filter(
        (zoom) => zoom > subwayStationRule.minZoom,
      ),
    };
    const expectedStationFont = preview.stationFont;
    const linePatternSemantics = "maplibre-line-distance-normal";
    const roadPatterns = {
      ready:
        (await page.locator("body").getAttribute("data-road-patterns-ready")) ===
        "true",
      error:
        (await page.locator("body").getAttribute("data-road-pattern-error")) ||
        null,
      ids: (
        (await page.locator("body").getAttribute("data-road-pattern-ids")) || ""
      )
        .split(",")
        .filter(Boolean),
    };
    const subwayTrackPattern = {
      ready:
        (await page
          .locator("body")
          .getAttribute("data-subway-track-pattern-ready")) === "true",
      error:
        (await page
          .locator("body")
          .getAttribute("data-subway-track-pattern-error")) || null,
      ids: (
        (await page
          .locator("body")
          .getAttribute("data-subway-track-pattern-ids")) || ""
      )
        .split(",")
        .filter(Boolean),
    };
    const previewStatus = await page
      .locator('[data-testid="preview-status"]')
      .textContent();

    if (
      (await page.locator("body").getAttribute("data-selection")) !==
        expectedSelection ||
      favoriteAsset === undefined ||
      stationAsset === undefined ||
      !roadPatterns.ready ||
      roadPatterns.error !== null ||
      JSON.stringify(roadPatterns.ids) !== JSON.stringify(expectedRoadPatternIds) ||
      !subwayTrackPattern.ready ||
      subwayTrackPattern.error !== null ||
      JSON.stringify(subwayTrackPattern.ids) !==
        JSON.stringify(expectedSubwayTrackPatternIds) ||
      previewStatus === null ||
      !previewStatus.startsWith("READY ·") ||
      !previewStatus.includes(
        preview.candidate.roadPatterns.diagnostics.readyText,
      ) ||
      !previewStatus.includes(
        preview.candidate.subwayTrackPattern.diagnostics.readyText,
      ) ||
      (await page.locator("body").getAttribute("data-station-font-ready")) !==
        "true" ||
      (await page.locator("body").getAttribute("data-station-font-family")) !==
        expectedStationFont.family ||
      (await page.locator("body").getAttribute("data-station-font-sha256")) !==
        expectedStationFont.sha256 ||
      canvasIdentities.some(
        (identity) =>
          identity.selection !== expectedSelection ||
          identity.favoriteAsset !== favoriteAsset.logicalId ||
          identity.stationAsset !== stationAsset.logicalId ||
          identity.stationLabel !== expectedStationLabel.text ||
          identity.stationLabelProperty !== expectedStationLabel.sourceProperty ||
          identity.stationSymbolPlacement !== expectedStationLabel.symbolPlacement ||
          identity.stationLabelCoupled !== String(expectedStationLabel.coupled) ||
          identity.stationLabelDrawn !==
            String(expectedStationLabel.drawnZooms.includes(identity.zoom)) ||
          identity.stationFontReady !== "true" ||
          identity.stationFontFamily !== expectedStationFont.family ||
          identity.stationFontSha256 !== expectedStationFont.sha256 ||
          identity.linePatternSemantics !== linePatternSemantics ||
          identity.roadPatternsReady !== "true" ||
          identity.roadPatternIds !== expectedRoadPatternIds.join(",") ||
          identity.subwayTrackPatternReady !== "true" ||
          identity.subwayTrackPatternIds !==
            expectedSubwayTrackPatternIds.join(",") ||
          identity.subwayShadowTranslate !== expectedSubwayShadowTranslate ||
          identity.subwayRouteOffsetProperty !==
            expectedSubwayRouteOffset.property ||
          identity.subwayRouteOffsetIndex !==
            expectedSubwayRouteOffset.featureValue ||
          identity.subwayRouteOffset !==
            expectedSubwayRouteOffset.offsets.find(
              ({ zoom }) => zoom === identity.zoom,
            )?.cssPixels ||
          identity.subwayRouteOffsetSemantics !==
            expectedSubwayRouteOffset.semantics ||
          identity.waterOutlineOffset !==
            expectedWaterOutline.offsets.find(
              ({ zoom }) => zoom === identity.zoom,
            )?.offset ||
          identity.waterOutlineOffsetSemantics !==
            expectedWaterOutline.semantics,
      )
    ) {
      throw new Error(
        "Preview did not bind every fixture to the approved selection and assets.",
      );
    }

    if (pageErrors.length > 0) {
      throw new Error(`Preview page error: ${pageErrors.join(" | ")}`);
    }

    if (nonLoopbackRequests.length > 0) {
      throw new Error("Preview attempted a non-loopback request.");
    }

    const screenshot = await page.screenshot({ fullPage: true });
    const captureOutputPath = await writePreviewCapture(
      outputPath,
      screenshot,
    );
    const result = {
      kind: "pass",
      candidateId: preview.candidate.candidateId,
      approvedSelection: preview.candidate.approvedSelection,
      manifestRevision: preview.candidate.manifestRevision,
      manifestDigest: preview.candidate.manifestDigest,
      previewHarnessRevision: preview.candidate.previewHarnessRevision,
      fixture: preview.candidate.previewFixture,
      assets: preview.verifiedAssets,
      roadPatterns,
      subwayTrackPattern,
      subwayShadowTranslate: expectedSubwayShadowTranslate,
      subwayRouteOffset: expectedSubwayRouteOffset,
      waterOutline: expectedWaterOutline,
      stationLabel: expectedStationLabel,
      stationFont: expectedStationFont,
      linePatternSemantics,
      previewStatus,
      requestCount: requests.length,
      nonLoopbackRequestCount: nonLoopbackRequests.length,
      canvasRenderDigest,
      outputPath: captureOutputPath,
    };
    writeOutput(`${JSON.stringify(result)}\n`);
    return result;
  } catch (error) {
    operationError = error;
    throw error;
  } finally {
    const cleanupErrors = [];

    for (const resource of [context, browser, preview]) {
      if (resource === undefined) {
        continue;
      }

      try {
        await resource.close();
      } catch (error) {
        cleanupErrors.push(error);
      }
    }

    if (operationError === undefined && cleanupErrors.length > 0) {
      throw new AggregateError(
        cleanupErrors,
        "Map theme browser smoke cleanup failed.",
      );
    }
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  runBrowserSmoke().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.stack : error}\n`);
    process.exitCode = 1;
  });
}
