import { describe, expect, it } from "vitest";

import {
  MENTOR_DEMO_MAP_ASSET_PROVENANCE,
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK,
  MENTOR_DEMO_USER_APPROVED_THEME_PROVENANCE,
  mapMentorDemoUserApprovedTheme,
  validateMentorDemoUserApprovedThemeCandidate,
} from "./index";

function cloneCandidate(): Record<string, unknown> {
  return JSON.parse(
    JSON.stringify(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE),
  ) as Record<string, unknown>;
}

function providerStyle(): Record<string, unknown> {
  return {
    version: 8,
    sources: {
      requestLocalVector: {
        type: "vector",
        url: "maptiler://request-local-vector",
      },
      hillshade: { type: "raster-dem" },
    },
    layers: [
      {
        id: "provider-background",
        type: "background",
        paint: { "background-color": "#ffffff" },
      },
      {
        id: "provider-water-runtime-id",
        type: "fill",
        source: "requestLocalVector",
        "source-layer": "water",
      },
      {
        id: "provider-grass-runtime-id",
        type: "fill",
        source: "requestLocalVector",
        "source-layer": "grass",
      },
      {
        id: "provider-wood-runtime-id",
        type: "fill",
        source: "requestLocalVector",
        "source-layer": "wood",
      },
      {
        id: "provider-waterway-runtime-id",
        type: "line",
        source: "requestLocalVector",
        "source-layer": "waterway",
      },
      {
        id: "provider-road-runtime-id",
        type: "line",
        source: "requestLocalVector",
        "source-layer": "road",
      },
      {
        id: "provider-pathway-runtime-id",
        type: "line",
        source: "requestLocalVector",
        "source-layer": "pathway",
      },
      {
        id: "provider-building-runtime-id",
        type: "fill",
        source: "requestLocalVector",
        "source-layer": "building",
        minzoom: 13,
      },
      {
        id: "provider-subway-runtime-id",
        type: "line",
        source: "requestLocalVector",
        "source-layer": "subway",
      },
      {
        id: "provider-station-runtime-id",
        type: "symbol",
        source: "requestLocalVector",
        "source-layer": "poi_station",
        layout: { "icon-image": "provider-station" },
      },
      {
        id: "provider-poi-runtime-id",
        type: "symbol",
        source: "requestLocalVector",
        "source-layer": "poi_food",
        layout: { "icon-image": "provider-cafe" },
      },
    ],
  };
}

describe("mentor demo user-approved map theme", () => {
  it("publishes the exact approved T/T5/R3/S3 candidate and bounded assets", () => {
    const validation = validateMentorDemoUserApprovedThemeCandidate(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
    );

    expect(validation).toEqual({
      kind: "valid",
      candidate: MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
      stats: {
        activeAssetCount: 7,
        activeCartographyAssetCount: 6,
        activeOverlayAssetCount: 1,
        encodedBytes: 586_967,
        decodedPixels: 458_752,
      },
    });
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE).toMatchObject({
      candidateId: "pinpop-honey-garden-t5-r3-s3-v8",
      revision: "mentor-demo-user-approved-theme-v8",
      provenance: MENTOR_DEMO_USER_APPROVED_THEME_PROVENANCE,
      ownerGenerationAttested: true,
      approvedSelection: {
        theme: "T",
        tile: "T5",
        road: "R3",
        subwayStation: "S3",
      },
      manifestRevision: "pinpop-honey-garden-assets-v2",
      previewHarnessRevision: "map-theme-preview-v9",
      previewFixture: {
        id: "synthetic-honey-garden-road-transit-v7",
        viewportWidth: 1180,
        viewportHeight: 720,
        zooms: [8, 13, 15.7, 16.95, 18],
        subwayRouteOffsetIndex: 1,
      },
      limits: {
        maxOverlayAssetEncodedBytes: 1_048_576,
      },
      subwayTrackPattern: {
        pixelRatio: 8,
        fallback: "solid-route",
        registration: {
          assetId: "pinpop-v3-public-transit-subway-track-01",
        },
        diagnostics: {
          readyText: "지하철 선로 재질 1/1 ON",
          fallbackText: "지하철 선로 단색 fallback",
        },
      },
      favorite: {
        assetId: "pinpop-theme-favorite-acorn-painted-v3",
        primitiveFallback:
          MENTOR_DEMO_USER_APPROVED_THEME_PRIMITIVE_FALLBACK,
        pixelRatio: 4,
        anchor: "bottom",
        defaultScale: 0.48,
        selectedScale: 0.62,
      },
    });
    expect(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.map(
        (asset) => asset.role,
      ),
    ).toEqual([
      "surface-background",
      "water-area",
      "road-walkway",
      "road-carriageway",
      "subway-track",
      "subway-station",
      "favorite-marker",
    ]);

    // The prior PP-156 contract remains public and byte-independent.
    expect(MENTOR_DEMO_MAP_ASSET_PROVENANCE).toBe("pinpop-generated");
  });

  it("rejects an individual overlay larger than the 1 MiB ceiling", () => {
    const invalid = cloneCandidate();
    const favorite = (invalid.assets as Record<string, unknown>[]).find(
      (asset) => asset.role === "favorite-marker",
    );

    if (favorite === undefined) {
      throw new Error("Candidate favorite overlay was missing.");
    }

    favorite.encodedBytes = 1_048_577;

    expect(validateMentorDemoUserApprovedThemeCandidate(invalid)).toEqual({
      kind: "rejected",
      issues: ["ASSET_BUDGET_EXCEEDED"],
    });
  });

  it("resets provider layers and emits one provider-ID-independent canonical recipe", () => {
    const result = mapMentorDemoUserApprovedTheme(providerStyle());

    expect(result.kind).toBe("mapped");

    if (result.kind !== "mapped") {
      throw new Error("Expected the complete synthetic provider style to map.");
    }

    expect(result.candidateIdentity).toEqual({
      candidateId: "pinpop-honey-garden-t5-r3-s3-v8",
      revision: "mentor-demo-user-approved-theme-v8",
      manifestRevision: "pinpop-honey-garden-assets-v2",
      manifestDigest:
        "5186f27892e728c4c23ee63468a855eebcefa1bbf59c9173e14ac6a8da722fed",
      previewHarnessRevision: "map-theme-preview-v9",
      previewFixture: {
        id: "synthetic-honey-garden-road-transit-v7",
        viewportWidth: 1180,
        viewportHeight: 720,
        zooms: [8, 13, 15.7, 16.95, 18],
        subwayRouteOffsetIndex: 1,
      },
      approvedSelection: {
        theme: "T",
        tile: "T5",
        road: "R3",
        subwayStation: "S3",
      },
    });
    expect(result.coreCoverage).toEqual([
      "land-convergence",
      "water-area",
      "waterway-line",
      "road-network",
      "building-area",
      "subway-route",
      "subway-station",
    ]);

    const suppressions = result.operations.filter(
      (operation) => operation.kind === "suppress-provider-layer",
    );
    expect(suppressions).toHaveLength(11);
    expect(suppressions.map((operation) => operation.layerId)).toEqual(
      (providerStyle().layers as Record<string, unknown>[]).map(
        (layer) => layer.id,
      ),
    );
    expect(suppressions[0]).toEqual({
      kind: "suppress-provider-layer",
      layerId: "provider-background",
      sourceId: null,
      sourceLayer: null,
      sourceType: null,
      layerType: "background",
      visibility: "none",
      reason: "approved-theme-reset",
    });
    expect(
      suppressions.filter(
        (operation) => operation.reason === "generic-provider-symbol",
      ),
    ).toMatchObject([
      { sourceLayer: "poi_station", visibility: "none" },
      { sourceLayer: "poi_food", visibility: "none" },
    ]);

    const recipes = result.operations.filter(
      (operation) => operation.kind === "theme-recipe",
    );
    expect(recipes.map((operation) => operation.semanticRole)).toEqual(
      result.coreCoverage,
    );
    expect(
      recipes.every(
        (operation) => operation.sourceId === "requestLocalVector",
      ),
    ).toBe(true);
    expect(result.activeCartographyAssets).toHaveLength(6);
    expect(
      result.operations.filter(
        (operation) => operation.kind === "road-pattern-registration",
      ),
    ).toEqual([
      {
        kind: "road-pattern-registration",
        operationId: "__pinpop_road_patterns__",
        ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.roadPatterns,
      },
    ]);
    expect(
      result.operations.filter(
        (operation) =>
          operation.kind === "subway-track-pattern-registration",
      ),
    ).toEqual([
      {
        kind: "subway-track-pattern-registration",
        operationId: "__pinpop_subway_track_pattern__",
        ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.subwayTrackPattern,
      },
    ]);
    expect(result.subwayStationAsset.logicalId).toBe(
      "pinpop-theme-subway-station-acorn-gateway-s3-v1",
    );
    expect(result.favoriteAsset.logicalId).toBe(
      "pinpop-theme-favorite-acorn-painted-v3",
    );
    expect(result.favorite).toEqual(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite,
    );
    expect(result.primitiveFallback).toBe("legacy-platform-primitive");
  });

  it("freezes T5, R3 roads, five-sleeper subway routes, buildings and S3", () => {
    const candidate = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE;
    const rules = new Map(
      candidate.rules.map((rule) => [rule.semanticRole, rule] as const),
    );
    const water = rules.get("water-area");
    const waterway = rules.get("waterway-line");
    const road = rules.get("road-network");
    const building = rules.get("building-area");
    const subwayRoute = rules.get("subway-route");
    const station = rules.get("subway-station");

    expect(candidate.background).toEqual({
      color: "#F7E8C9",
      patternAssetId: "pinpop-theme-honey-ground-t5-v1",
      patternMinZoom: 8,
      patternOpacityStops: [
        [8, 0.78],
        [12, 0.82],
        [15, 0.88],
        [16.5, 0.92],
        [19, 0.96],
      ],
    });
    expect(rules.get("land-convergence")).toMatchObject({
      sourceLayers: [
        "grass",
        "wood",
        "forest",
        "vegetation",
        "farmland",
        "wetland",
        "landcover",
        "landuse",
      ],
      style: { kind: "converge-to-background" },
    });

    expect(road?.style.kind).toBe("road-network");
    if (road?.style.kind !== "road-network") {
      throw new Error("Expected the approved R3 road recipe.");
    }
    expect(road.sourceLayers).toEqual(["road", "pathway"]);
    expect(road.style.widthInterpolationBase).toBe(1.35);
    expect(road.style.lineLayout).toEqual({
      cap: "round",
      join: "round",
      sortKey: {
        kind: "coalesced-number-property",
        property: "layer",
        fallback: 0,
      },
    });
    expect(water?.style).toMatchObject({
      kind: "fill-pattern",
      outline: { lineLayout: { cap: "round", join: "round" } },
    });
    expect(waterway?.style).toMatchObject({
      kind: "line",
      lineLayout: { cap: "round", join: "round" },
    });
    expect(road.style.structures.map((structure) => structure.id)).toEqual([
      "tunnel",
      "ground",
      "bridge",
    ]);
    expect(
      road.style.structures.map(({ id, patterns, highlights }) => ({
        id,
        patterns,
        highlights,
      })),
    ).toEqual([
      { id: "tunnel", patterns: false, highlights: false },
      { id: "ground", patterns: true, highlights: true },
      { id: "bridge", patterns: true, highlights: true },
    ]);
    expect(road.style.tiers.map((tier) => tier.id)).toEqual([
      "service",
      "minor",
      "tertiary",
      "secondary",
      "primary",
      "motorway",
    ]);
    expect(road.style.tiers.flatMap((tier) => tier.classes)).toEqual([
      "service",
      "minor",
      "tertiary",
      "secondary",
      "primary",
      "motorway",
      "trunk",
    ]);
    expect(road.style.tiers.map((tier) => tier.group)).toEqual([
      "walkway",
      "walkway",
      "walkway",
      "carriageway",
      "carriageway",
      "carriageway",
    ]);
    expect(road.style.tiers.find((tier) => tier.id === "primary")).toEqual({
      id: "primary",
      classes: ["primary"],
      group: "carriageway",
      minZoom: 9,
      patternMinZoom: 14,
      patternAssetId: "pinpop-v3-road-carriageway-honey-clay-01",
      patternOpacity: [[14, 0], [14.5, 0.58], [15.3, 0.82], [19, 0.88]],
      surfaceColor: "#E6B567",
      surfaceOpacity: 1,
      surfaceWidthStops: [
        [9, 0.9],
        [12, 1.8],
        [14, 3.2],
        [15.5, 5.8],
        [16.5, 8],
        [17.5, 11],
        [19, 16],
      ],
      casingColor: "#80563E",
      casingOpacity: 0.76,
      casingWidthStops: [
        [9, 1.8],
        [12, 2.9],
        [14, 4.4],
        [15.5, 7.4],
        [16.5, 9.8],
        [17.5, 13],
        [19, 18.5],
      ],
      highlight: {
        color: "#FFF1C9",
        opacityStops: [[14, 0], [14.5, 0.14], [15.3, 0.23], [19, 0.28]],
        widthStops: [[14, 0.3], [15.5, 1.25], [16.5, 1.9], [17.5, 2.7], [19, 4]],
        blur: 0.3,
      },
    });
    expect(road.style.pathway).toMatchObject({
      sourceLayer: "pathway",
      classes: ["cycleway", "footway", "path", "pedestrian", "steps"],
      filter: {
        excludeAccess: "no",
        excludeConstruction: true,
        excludeIndoor: true,
      },
      group: "walkway",
      patternAssetId: "pinpop-v3-road-walkway-biscuit-01",
      surfaceWidthStops: [[15.5, 0.9], [16, 1.5], [17, 3], [18, 4.6], [19, 6.5]],
      casingWidthStops: [[15.5, 1.8], [16, 2.6], [17, 4.4], [18, 6.3], [19, 8.5]],
    });

    expect(building?.style).toEqual({
      kind: "building-footprint",
      filter: { excludeUnderground: true, minimumLayer: 0 },
      shadow: {
        minZoom: 16,
        color: "#725A42",
        opacityStops: [[15.8, 0], [16.2, 0.18], [17.2, 0.27], [19, 0.32]],
        translate: [3, 3],
        translateAnchor: "viewport",
        antialias: false,
      },
      roof: {
        minZoom: 13,
        colorStops: [[13, "#DFC092"], [18, "#D9B88B"]],
        opacity: 1,
        antialias: true,
      },
      outline: {
        minZoom: 16,
        color: "#9E7F5F",
        lineLayout: { cap: "round", join: "round" },
        opacityStops: [[15.8, 0.2], [17.2, 0.62], [19, 0.72]],
        widthStops: [[15.8, 0.45], [17.2, 1.05], [19, 1.35]],
        blur: 0.1,
      },
    });
    expect(subwayRoute).toMatchObject({
      sourceLayers: ["subway"],
      geometry: "line",
      minZoom: 10,
      style: {
        kind: "subway-route-pattern",
        filter: {
          requireMain: true,
          excludeConstruction: true,
          excludedServices: ["crossover", "siding", "spur", "yard"],
        },
        lineLayout: { cap: "round", join: "round" },
        track: {
          assetId: "pinpop-v3-public-transit-subway-track-01",
          minZoom: 12.5,
          widthStops: [[12.5, 8.1], [14, 9.8], [16, 13.2], [19, 17.8]],
        },
      },
    });
    expect(station).toMatchObject({
      sourceLayers: ["poi_station"],
      geometry: "point",
      minZoom: 13,
      style: {
        kind: "symbol-icon",
        assetId: "pinpop-theme-subway-station-acorn-gateway-s3-v1",
        propertyEquals: { class: "railway", subclass: "subway" },
        pixelRatio: 4,
        symbolPlacement: "point",
        anchor: "center",
        padding: 6,
        allowOverlap: false,
        ignorePlacement: false,
        iconOptional: false,
        textOptional: false,
        sizeStops: [
          [13, 0.2944],
          [14, 0.4048],
          [15, 0.552],
          [16, 0.6992],
          [17, 0.8832],
          [19, 0.9936],
        ],
        label: {
          field: {
            kind: "coalesce-properties",
            properties: ["name:ko", "name_ko", "name", "name_en"],
            fallback: "",
          },
          font: ["Noto Sans Bold"],
          sizeStops: [
            [13, 9],
            [15, 10.5],
            [17, 12],
            [19, 13.5],
          ],
          anchor: "top",
          offset: [0, 1.75],
          maxWidth: 8,
          letterSpacing: 0.01,
          padding: 4,
          allowOverlap: false,
          ignorePlacement: false,
          color: "#4B382B",
          haloColor: "rgba(255,248,225,.98)",
          haloWidth: 2,
          haloBlur: 0.35,
          opacityStops: [[13, 0], [13.35, 1]],
        },
      },
    });
  });

  it("rejects subway station labels that drift from the approved Korean fallback order or coupled placement", () => {
    const reordered = cloneCandidate();
    const reorderedStation = (reordered.rules as Record<string, unknown>[]).find(
      (rule) => rule.semanticRole === "subway-station",
    );
    const reorderedStyle = reorderedStation?.style as Record<string, unknown>;
    const reorderedLabel = reorderedStyle.label as Record<string, unknown>;
    const reorderedField = reorderedLabel.field as Record<string, unknown>;
    reorderedField.properties = ["name", "name:ko", "name_ko", "name_en"];

    expect(validateMentorDemoUserApprovedThemeCandidate(reordered)).toEqual({
      kind: "rejected",
      issues: ["INVALID_RECIPE"],
    });

    const decoupled = cloneCandidate();
    const decoupledStation = (decoupled.rules as Record<string, unknown>[]).find(
      (rule) => rule.semanticRole === "subway-station",
    );
    const decoupledStyle = decoupledStation?.style as Record<string, unknown>;
    decoupledStyle.textOptional = true;

    expect(validateMentorDemoUserApprovedThemeCandidate(decoupled)).toEqual({
      kind: "rejected",
      issues: ["INVALID_RECIPE"],
    });
  });

  it("drives a fake renderer with semantic road groups and independent solid fallbacks", () => {
    const result = mapMentorDemoUserApprovedTheme(providerStyle());

    if (result.kind !== "mapped") {
      throw new Error("Expected the complete synthetic provider style to map.");
    }

    const roadOperation = result.operations.find(
      (operation) =>
        operation.kind === "theme-recipe" &&
        operation.semanticRole === "road-network",
    );
    const subwayOperation = result.operations.find(
      (operation) =>
        operation.kind === "theme-recipe" &&
        operation.semanticRole === "subway-route",
    );

    if (
      roadOperation?.kind !== "theme-recipe" ||
      roadOperation.style.kind !== "road-network" ||
      subwayOperation?.kind !== "theme-recipe" ||
      subwayOperation.style.kind !== "subway-route-pattern"
    ) {
      throw new Error("Expected road and subway route recipes.");
    }
    const roadStyle = roadOperation.style;

    const render = (roadPatternsReady: boolean, subwayTrackReady: boolean) => {
      const layers = ["provider-label"];

      for (const structure of roadStyle.structures) {
        for (const tier of roadStyle.tiers) {
          layers.push(`${structure.id}:${tier.id}:casing`);
          layers.push(`${structure.id}:${tier.id}:solid`);

          if (roadPatternsReady && structure.patterns) {
            layers.push(`${structure.id}:${tier.id}:pattern:${tier.group}`);
          }

          if (
            structure.highlights &&
            tier.group === "carriageway" &&
            tier.highlight !== null
          ) {
            layers.push(`${structure.id}:${tier.id}:highlight`);
          }
        }

        if (structure.id === "ground") {
          layers.push("ground:pathway:casing", "ground:pathway:solid");
          if (roadPatternsReady) layers.push("ground:pathway:pattern:walkway");
        }
      }

      layers.push("subway-route:shadow", "subway-route:casing", "subway-route:solid");
      if (subwayTrackReady) layers.push("subway-route:track-pattern");
      layers.push("subway-station", "favorite-marker");
      return layers;
    };

    const patterned = render(true, true);
    const fallback = render(false, false);

    expect(patterned[0]).toBe("provider-label");
    expect(patterned).not.toContain("tunnel:service:pattern:walkway");
    expect(patterned).toContain("ground:service:pattern:walkway");
    expect(patterned).toContain("bridge:secondary:pattern:carriageway");
    expect(patterned).toContain("ground:pathway:pattern:walkway");
    expect(patterned).not.toContain("ground:tertiary:highlight");
    expect(patterned).toContain("ground:primary:highlight");
    expect(patterned).toContain("subway-route:track-pattern");
    expect(patterned.indexOf("subway-route:track-pattern")).toBeLessThan(
      patterned.indexOf("subway-station"),
    );
    expect(patterned.indexOf("subway-station")).toBeLessThan(
      patterned.indexOf("favorite-marker"),
    );
    expect(fallback.some((layer) => layer.includes(":pattern"))).toBe(false);
    expect(fallback).toContain("ground:pathway:solid");
    expect(fallback).toContain("subway-route:solid");
    expect(fallback[0]).toBe("provider-label");
  });

  it("rejects unapproved road classes instead of widening the selected R3 branch", () => {
    const invalid = cloneCandidate();
    const rules = invalid.rules as Record<string, unknown>[];
    const road = rules.find((rule) => rule.semanticRole === "road-network");

    if (road === undefined) {
      throw new Error("Candidate road recipe was missing.");
    }

    const style = road.style as Record<string, unknown>;
    const tiers = style.tiers as Record<string, unknown>[];
    tiers[0]!.classes = ["service", "spaceship-lane"];

    expect(validateMentorDemoUserApprovedThemeCandidate(invalid)).toEqual({
      kind: "rejected",
      issues: ["INVALID_RECIPE"],
    });
    expect(
      mapMentorDemoUserApprovedTheme(providerStyle(), invalid),
    ).toMatchObject({
      kind: "rejected",
      reason: "INVALID_CANDIDATE",
      fallback: "local",
    });
  });

  it("rejects preview-only or drifted line layout instead of hiding it in a consumer", () => {
    const invalid = cloneCandidate();
    const rules = invalid.rules as Record<string, unknown>[];
    const road = rules.find((rule) => rule.semanticRole === "road-network");

    if (road === undefined) {
      throw new Error("Candidate road recipe was missing.");
    }

    const style = road.style as Record<string, unknown>;
    const lineLayout = style.lineLayout as Record<string, unknown>;
    lineLayout.cap = "butt";

    expect(validateMentorDemoUserApprovedThemeCandidate(invalid)).toEqual({
      kind: "rejected",
      issues: ["INVALID_RECIPE"],
    });
  });

  it("fails closed for missing or ambiguous vector sources and core coverage", () => {
    const missing = providerStyle();
    missing.sources = { raster: { type: "raster" } };
    expect(mapMentorDemoUserApprovedTheme(missing)).toMatchObject({
      kind: "rejected",
      reason: "MISSING_VECTOR_SOURCE",
      fallback: "local",
    });

    const ambiguous = providerStyle();
    ambiguous.sources = {
      first: { type: "vector", url: "maptiler://first" },
      second: { type: "vector", tiles: ["https://example.invalid/{z}/{x}/{y}.pbf"] },
    };
    expect(mapMentorDemoUserApprovedTheme(ambiguous)).toMatchObject({
      kind: "rejected",
      reason: "AMBIGUOUS_VECTOR_SOURCE",
      fallback: "local",
    });

    for (const missingLayer of [
      "provider-road-runtime-id",
      "provider-building-runtime-id",
      "provider-station-runtime-id",
    ]) {
      const incomplete = providerStyle();
      incomplete.layers = (
        incomplete.layers as Record<string, unknown>[]
      ).filter((layer) => layer.id !== missingLayer);
      expect(mapMentorDemoUserApprovedTheme(incomplete)).toMatchObject({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }
  });

  it("requires an exact MapLibre Style Specification version 8 document", () => {
    for (const version of [undefined, 7, 9, "8", null]) {
      const invalid = providerStyle();

      if (version === undefined) {
        delete invalid.version;
      } else {
        invalid.version = version;
      }

      expect(mapMentorDemoUserApprovedTheme(invalid)).toMatchObject({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }

    expect(mapMentorDemoUserApprovedTheme(providerStyle())).toMatchObject({
      kind: "mapped",
    });
  });

  it("rejects vector sources without a usable URL or tile template", () => {
    for (const source of [
      { type: "vector" },
      { type: "vector", url: "" },
      { type: "vector", url: "   " },
      { type: "vector", tiles: [] },
      { type: "vector", tiles: [""] },
      { type: "vector", url: "maptiler://valid", tiles: [] },
    ]) {
      const unusable = providerStyle();
      (unusable.sources as Record<string, unknown>).requestLocalVector = source;

      expect(mapMentorDemoUserApprovedTheme(unusable)).toMatchObject({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }

    const tiled = providerStyle();
    (tiled.sources as Record<string, unknown>).requestLocalVector = {
      type: "vector",
      tiles: ["https://example.invalid/{z}/{x}/{y}.pbf"],
    };
    expect(mapMentorDemoUserApprovedTheme(tiled)).toMatchObject({
      kind: "mapped",
    });
  });

  it("accepts valid non-vector layers and rejects source-type mismatches", () => {
    const mixed = providerStyle();
    Object.assign(mixed.sources as Record<string, unknown>, {
      rasterOverlay: { type: "raster" },
      terrain: { type: "raster-dem" },
      geojsonOverlay: {
        type: "geojson",
        data: { type: "FeatureCollection", features: [] },
      },
      imageOverlay: { type: "image" },
      videoOverlay: { type: "video" },
      canvasOverlay: { type: "canvas" },
    });
    (mixed.layers as Record<string, unknown>[]).push(
      { id: "provider-raster", type: "raster", source: "rasterOverlay" },
      { id: "provider-hillshade", type: "hillshade", source: "terrain" },
      {
        id: "provider-color-relief",
        type: "color-relief",
        source: "terrain",
      },
      { id: "provider-geojson", type: "line", source: "geojsonOverlay" },
      { id: "provider-image", type: "raster", source: "imageOverlay" },
      { id: "provider-video", type: "raster", source: "videoOverlay" },
      { id: "provider-canvas", type: "raster", source: "canvasOverlay" },
    );

    const result = mapMentorDemoUserApprovedTheme(mixed);
    expect(result.kind).toBe("mapped");
    if (result.kind !== "mapped") {
      throw new Error("Expected compatible non-vector layers to be reset.");
    }
    const suppressions = result.operations.filter(
      (operation) => operation.kind === "suppress-provider-layer",
    );
    expect(suppressions).toHaveLength(
      (mixed.layers as Record<string, unknown>[]).length,
    );
    expect(
      suppressions.slice(-7).map((operation) => ({
        layerId: operation.layerId,
        sourceId: operation.sourceId,
        sourceLayer: operation.sourceLayer,
        sourceType: operation.sourceType,
        layerType: operation.layerType,
        visibility: operation.visibility,
      })),
    ).toEqual([
      {
        layerId: "provider-raster",
        sourceId: "rasterOverlay",
        sourceLayer: null,
        sourceType: "raster",
        layerType: "raster",
        visibility: "none",
      },
      {
        layerId: "provider-hillshade",
        sourceId: "terrain",
        sourceLayer: null,
        sourceType: "raster-dem",
        layerType: "hillshade",
        visibility: "none",
      },
      {
        layerId: "provider-color-relief",
        sourceId: "terrain",
        sourceLayer: null,
        sourceType: "raster-dem",
        layerType: "color-relief",
        visibility: "none",
      },
      {
        layerId: "provider-geojson",
        sourceId: "geojsonOverlay",
        sourceLayer: null,
        sourceType: "geojson",
        layerType: "line",
        visibility: "none",
      },
      {
        layerId: "provider-image",
        sourceId: "imageOverlay",
        sourceLayer: null,
        sourceType: "image",
        layerType: "raster",
        visibility: "none",
      },
      {
        layerId: "provider-video",
        sourceId: "videoOverlay",
        sourceLayer: null,
        sourceType: "video",
        layerType: "raster",
        visibility: "none",
      },
      {
        layerId: "provider-canvas",
        sourceId: "canvasOverlay",
        sourceLayer: null,
        sourceType: "canvas",
        layerType: "raster",
        visibility: "none",
      },
    ]);

    const incompatible = providerStyle();
    Object.assign(incompatible.sources as Record<string, unknown>, {
      rasterOverlay: { type: "raster" },
    });
    (incompatible.layers as Record<string, unknown>[]).push({
      id: "provider-invalid-raster",
      type: "line",
      source: "rasterOverlay",
    });

    expect(mapMentorDemoUserApprovedTheme(incompatible)).toMatchObject({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    const nonVectorWithSourceLayer = providerStyle();
    Object.assign(nonVectorWithSourceLayer.sources as Record<string, unknown>, {
      rasterOverlay: { type: "raster" },
    });
    (nonVectorWithSourceLayer.layers as Record<string, unknown>[]).push({
      id: "provider-invalid-source-layer",
      type: "raster",
      source: "rasterOverlay",
      "source-layer": "not-valid-for-raster",
    });
    expect(mapMentorDemoUserApprovedTheme(nonVectorWithSourceLayer)).toMatchObject(
      {
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      },
    );

    const backgroundWithSource = providerStyle();
    (backgroundWithSource.layers as Record<string, unknown>[])[0]!.source =
      "requestLocalVector";
    expect(mapMentorDemoUserApprovedTheme(backgroundWithSource)).toMatchObject({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
  });

  it("resets every compatible vector layer type and rejects vector mismatches", () => {
    const completeVectorStyle = providerStyle();
    (completeVectorStyle.layers as Record<string, unknown>[]).push(
      {
        id: "provider-circle",
        type: "circle",
        source: "requestLocalVector",
        "source-layer": "poi_circle",
      },
      {
        id: "provider-fill-extrusion",
        type: "fill-extrusion",
        source: "requestLocalVector",
        "source-layer": "building_3d",
      },
      {
        id: "provider-heatmap",
        type: "heatmap",
        source: "requestLocalVector",
        "source-layer": "density",
      },
    );

    const result = mapMentorDemoUserApprovedTheme(completeVectorStyle);
    expect(result.kind).toBe("mapped");
    if (result.kind !== "mapped") {
      throw new Error("Expected compatible vector layers to be reset.");
    }
    expect(
      result.operations
        .filter(
          (operation) => operation.kind === "suppress-provider-layer",
        )
        .slice(-3)
        .map((operation) => [
          operation.layerType,
          operation.sourceType,
          operation.sourceLayer,
        ]),
    ).toEqual([
      ["circle", "vector", "poi_circle"],
      ["fill-extrusion", "vector", "building_3d"],
      ["heatmap", "vector", "density"],
    ]);

    for (const layerType of [
      "raster",
      "hillshade",
      "color-relief",
      "unknown-provider-layer",
    ]) {
      const incompatible = providerStyle();
      (incompatible.layers as Record<string, unknown>[]).push({
        id: `provider-invalid-${layerType}`,
        type: layerType,
        source: "requestLocalVector",
        "source-layer": "unexpected",
      });
      expect(mapMentorDemoUserApprovedTheme(incompatible)).toMatchObject({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }
  });

  it("requires the automobile road source while keeping pathway optional", () => {
    const withoutPathway = providerStyle();
    withoutPathway.layers = (
      withoutPathway.layers as Record<string, unknown>[]
    ).filter((layer) => layer.id !== "provider-pathway-runtime-id");

    const result = mapMentorDemoUserApprovedTheme(withoutPathway);
    expect(result.kind).toBe("mapped");
    if (result.kind !== "mapped") {
      return;
    }

    expect(
      result.operations.find(
        (operation) =>
          operation.kind === "theme-recipe" &&
          operation.semanticRole === "road-network",
      ),
    ).toMatchObject({ matchedSourceLayers: ["road"] });
  });

  it("rejects dynamic provider images and the reserved PinPop namespace", () => {
    const dynamic = providerStyle();
    (dynamic.layers as Record<string, unknown>[])[1]!.paint = {
      "fill-pattern": ["get", "provider-image"],
    };
    expect(mapMentorDemoUserApprovedTheme(dynamic)).toMatchObject({
      kind: "rejected",
      reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
    });

    const collision = providerStyle();
    (collision.layers as Record<string, unknown>[])[1]!.paint = {
      "fill-pattern": "pinpop-theme-provider-collision",
    };
    expect(mapMentorDemoUserApprovedTheme(collision)).toMatchObject({
      kind: "rejected",
      reason: "PROVIDER_IMAGE_NAMESPACE_COLLISION",
    });

    const dynamicExtrusion = providerStyle();
    (dynamicExtrusion.layers as Record<string, unknown>[]).push({
      id: "provider-extrusion-pattern",
      type: "fill-extrusion",
      source: "requestLocalVector",
      "source-layer": "building_3d",
      paint: { "fill-extrusion-pattern": ["get", "provider-image"] },
    });
    expect(mapMentorDemoUserApprovedTheme(dynamicExtrusion)).toMatchObject({
      kind: "rejected",
      reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
    });

    const extrusionCollision = providerStyle();
    (extrusionCollision.layers as Record<string, unknown>[]).push({
      id: "provider-extrusion-pattern",
      type: "fill-extrusion",
      source: "requestLocalVector",
      "source-layer": "building_3d",
      paint: {
        "fill-extrusion-pattern": "pinpop-v3-road-provider-collision",
      },
    });
    expect(mapMentorDemoUserApprovedTheme(extrusionCollision)).toMatchObject({
      kind: "rejected",
      reason: "PROVIDER_IMAGE_NAMESPACE_COLLISION",
    });
  });

  it("rejects duplicate and mapper-owned provider layer IDs", () => {
    const duplicate = providerStyle();
    (duplicate.layers as Record<string, unknown>[])[1]!.id =
      "provider-background";
    expect(mapMentorDemoUserApprovedTheme(duplicate)).toMatchObject({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    for (const layerId of [
      "__pinpop_background__",
      "__pinpop_road_patterns__",
      "__pinpop_provider_owned__",
    ]) {
      const collision = providerStyle();
      (collision.layers as Record<string, unknown>[])[0]!.id = layerId;
      expect(mapMentorDemoUserApprovedTheme(collision)).toMatchObject({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }
  });

  it("rejects malformed or alternate-selection candidates", () => {
    const invalid = cloneCandidate();
    invalid.ownerGenerationAttested = false;

    expect(validateMentorDemoUserApprovedThemeCandidate(invalid)).toEqual({
      kind: "rejected",
      issues: ["INVALID_CANDIDATE_IDENTITY"],
    });

    const alternate = cloneCandidate();
    (alternate.approvedSelection as Record<string, unknown>).road =
      "UNAPPROVED";
    expect(validateMentorDemoUserApprovedThemeCandidate(alternate)).toEqual({
      kind: "rejected",
      issues: ["INVALID_CANDIDATE_IDENTITY"],
    });
  });

  it("rejects a structurally valid candidate that differs from the approved canonical document", () => {
    const unapproved = cloneCandidate();
    unapproved.candidateId = "pinpop-honey-garden-unapproved-v1";
    (unapproved.palette as Record<string, unknown>).background = "#000000";

    expect(
      validateMentorDemoUserApprovedThemeCandidate(unapproved),
    ).toMatchObject({
      kind: "valid",
    });
    expect(
      mapMentorDemoUserApprovedTheme(providerStyle(), unapproved),
    ).toMatchObject({
      kind: "rejected",
      reason: "INVALID_CANDIDATE",
      fallback: "local",
    });
  });

  it("deep-freezes the public candidate while keeping mapping anchored to a private pristine snapshot", () => {
    const queue: unknown[] = [MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE];

    while (queue.length > 0) {
      const value = queue.pop();

      if (value === null || typeof value !== "object") {
        continue;
      }

      expect(Object.isFrozen(value)).toBe(true);
      queue.push(...Object.values(value));
    }

    const background = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.background as
      unknown as Record<string, unknown>;
    expect(Reflect.set(background, "color", "#000000")).toBe(false);
    expect(background.color).toBe("#F7E8C9");
    expect(mapMentorDemoUserApprovedTheme(providerStyle())).toMatchObject({
      kind: "mapped",
      candidateIdentity: {
        candidateId: "pinpop-honey-garden-t5-r3-s3-v8",
      },
    });
  });

  it("does not invoke style or candidate accessors during validation", () => {
    let styleAccessorInvoked = false;
    const styleWithAccessor = {
      sources: { maptiler: { type: "vector" } },
    };
    Object.defineProperty(styleWithAccessor, "layers", {
      enumerable: true,
      get() {
        styleAccessorInvoked = true;
        return [];
      },
    });

    expect(mapMentorDemoUserApprovedTheme(styleWithAccessor)).toMatchObject({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
    });
    expect(styleAccessorInvoked).toBe(false);

    let candidateAccessorInvoked = false;
    const candidateWithAccessor = cloneCandidate();
    Object.defineProperty(candidateWithAccessor, "assets", {
      enumerable: true,
      get() {
        candidateAccessorInvoked = true;
        return [];
      },
    });

    expect(
      validateMentorDemoUserApprovedThemeCandidate(candidateWithAccessor),
    ).toEqual({
      kind: "rejected",
      issues: ["INVALID_CANDIDATE_DOCUMENT"],
    });
    expect(candidateAccessorInvoked).toBe(false);
  });
});
