import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

import { MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE } from "./user-approved-map-theme";

const SHARED_SOURCE = new URL("./user-approved-map-theme.ts", import.meta.url);
const MAP_PUBLIC_INDEX = new URL("./index.ts", import.meta.url);
const PREVIEW_SERVER = new URL(
  "../../../../../scripts/map-theme-preview/server.mjs",
  import.meta.url,
);
const PREVIEW_SMOKE = new URL(
  "../../../../../scripts/map-theme-preview/browser-smoke.mjs",
  import.meta.url,
);
const PREVIEW_HARNESS_TEST = new URL(
  "../../../../../scripts/map-theme-preview/browser-smoke.test.mjs",
  import.meta.url,
);

describe("user-approved map theme production and authoring boundaries", () => {
  it("keeps Shared production code pure and exports no preview launcher", () => {
    const source = readFileSync(SHARED_SOURCE, { encoding: "utf8" });
    const publicIndex = readFileSync(MAP_PUBLIC_INDEX, { encoding: "utf8" });

    for (const forbidden of [
      "node:",
      "react",
      "document.",
      "window.",
      "localStorage",
      "sessionStorage",
      "fetch(",
      "XMLHttpRequest",
      "process.env",
      "scripts/map-theme-preview",
    ]) {
      expect(source).not.toContain(forbidden);
    }

    expect(publicIndex).toContain('export * from "./user-approved-map-theme";');
    expect(publicIndex).not.toContain("map-theme-preview");
    expect(publicIndex).not.toContain("startMapThemePreview");
  });

  it("makes the repository harness consume canonical design inputs without copying palette constants", () => {
    const server = readFileSync(PREVIEW_SERVER, { encoding: "utf8" });
    const smoke = readFileSync(PREVIEW_SMOKE, { encoding: "utf8" });

    expect(server).toContain("user-approved-map-theme-v2.json");
    expect(server).toContain('server.listen(port, "127.0.0.1"');
    expect(server).toContain("connect-src 'none'");
    expect(smoke).toContain('requestUrl.hostname !== "127.0.0.1"');
    expect(smoke).toContain("requests.push(requestUrl.href);");
    expect(smoke).toContain("nonLoopbackRequests.push(requestUrl.href);");
    expect(smoke).toContain(
      "nonLoopbackRequestCount: nonLoopbackRequests.length",
    );
    expect(smoke).not.toContain("nonLoopbackRequestCount: 0");
    expect(smoke).toContain("Preview captures must stay outside the repository.");
    expect(server).toContain(
      "applyLineLayout(context, roadRule.style.lineLayout);",
    );
    expect(server).toContain(
      "lineSortValue(left, roadRule.style.lineLayout.sortKey)",
    );
    expect(server).toContain("registerSubwayTrackPattern");
    expect(server).toContain('subwayTrackPattern.ready');
    expect(server).toContain("createMapLibreLinePatternPlan");
    expect(server).toContain('"maplibre-line-distance-normal"');
    expect(server).not.toContain("context.strokeStyle = linePattern");
    expect(server).toContain(
      "drawPath(context, offsetRoute, style.shadow.translate[0], style.shadow.translate[1]);",
    );
    expect(server).toContain("createMapLibreLineOffsetPath");
    expect(server).toContain("phasePoints: route");
    expect(server).toContain("const face = new FontFace(");
    expect(server).toContain("Tracked station font did not resolve exactly.");
    expect(smoke).toContain("data-station-font-ready");
    expect(smoke).toContain("constants.O_NOFOLLOW");
    expect(smoke).toContain("constants.O_EXCL");
    expect(smoke).toContain("await rename(temporary.path, absoluteOutput);");
    expect(smoke).not.toContain("constants.O_TRUNC");
    expect(smoke).toContain("data-subway-track-pattern-ready");
    expect(smoke).toContain("subwayShadowTranslate");
    expect(server).not.toContain('context.lineCap = "round"');
    expect(server).not.toContain('context.lineJoin = "round"');

    for (const paletteValue of Object.values(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.palette,
    )) {
      expect(server).not.toContain(paletteValue);
      expect(smoke).not.toContain(paletteValue);
    }

    expect(server).not.toContain("EXPO_PUBLIC_MAPTILER_API_KEY");
    expect(smoke).not.toContain("EXPO_PUBLIC_MAPTILER_API_KEY");

    for (const explorationOnlyInput of [
      "honey-garden.html",
      "theme-switcher",
      "tile-switcher",
      "road-switcher",
      "subway-switcher",
      "api.maptiler.com",
      "__PINPOP_MAPTILER_PUBLIC_KEY__",
      "config.js",
    ]) {
      expect(server).not.toContain(explorationOnlyInput);
      expect(smoke).not.toContain(explorationOnlyInput);
    }
  });

  it("runs the preview harness resource, path and asset-witness regressions", () => {
    const output = execFileSync(
      process.execPath,
      ["--test", fileURLToPath(PREVIEW_HARNESS_TEST)],
      { encoding: "utf8" },
    );

    expect(output).toMatch(/(?:#|ℹ) pass 20/);
    expect(output).toMatch(/(?:#|ℹ) fail 0/);
  });
});
