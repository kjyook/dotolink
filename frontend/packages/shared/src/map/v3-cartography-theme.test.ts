import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS,
} from "./v3-cartography-assets";
import {
  PINPOP_V3_PLANET_V4_SEMANTIC_RULES,
  mapPinpopV3CartographyTheme,
} from "./v3-cartography-theme";
import type {
  PinpopV3CartographyGeometry,
  PinpopV3CartographySemanticRule,
} from "./v3-cartography-theme";

function layerTypeFor(
  geometry: PinpopV3CartographyGeometry,
): "background" | "fill" | "line" | "symbol" {
  switch (geometry) {
    case "background":
      return "background";
    case "polygon":
      return "fill";
    case "line":
      return "line";
    case "point":
      return "symbol";
  }
}

function syntheticLayer(
  rule: PinpopV3CartographySemanticRule,
  sourceLayer: string | null,
  ordinal: number,
): Record<string, unknown> {
  const layer: Record<string, unknown> = {
    id: `synthetic-${rule.semanticRole}-${ordinal}`,
    type: layerTypeFor(rule.geometry),
    metadata: { retained: true },
    paint: { opacity: 0.75 },
  };

  if (sourceLayer !== null) {
    layer.source = "repository-synthetic";
    layer["source-layer"] = sourceLayer;
  }

  if (rule.acceptedClasses !== null) {
    layer.filter = [
      "all",
      ["==", "$type", rule.geometry === "polygon" ? "Polygon" : "LineString"],
      ["in", "class", rule.acceptedClasses[0], rule.acceptedClasses.at(-1)],
    ];
  }

  if (rule.geometry === "point") {
    layer.layout = {
      "text-field": ["get", "name"],
      "text-size": 12,
    };
  }

  return layer;
}

function completeSyntheticStyle(): {
  version: number;
  metadata: Record<string, unknown>;
  sources: Record<string, unknown>;
  layers: Record<string, unknown>[];
} {
  const layers: Record<string, unknown>[] = [];

  for (const rule of PINPOP_V3_PLANET_V4_SEMANTIC_RULES) {
    if (rule.geometry === "background") {
      layers.push(syntheticLayer(rule, null, layers.length));
      continue;
    }

    for (const sourceLayer of rule.sourceLayers) {
      layers.push(syntheticLayer(rule, sourceLayer, layers.length));
    }
  }

  layers.push(
    {
      id: "synthetic-water-label",
      type: "symbol",
      source: "repository-synthetic",
      "source-layer": "water_label",
      layout: { "text-field": ["get", "name"] },
    },
    {
      id: "synthetic-building-number",
      type: "symbol",
      source: "repository-synthetic",
      "source-layer": "building_number",
      layout: { "text-field": ["get", "housenumber"] },
    },
    {
      id: "synthetic-road-exit",
      type: "symbol",
      source: "repository-synthetic",
      "source-layer": "road_exit",
      layout: { "text-field": ["get", "ref"] },
    },
    {
      id: "synthetic-unknown-layer",
      type: "fill",
      source: "repository-synthetic",
      "source-layer": "unknown_planet_layer",
      paint: { "fill-color": "#123456" },
    },
  );

  return {
    version: 8,
    metadata: { origin: "repository-synthetic", retained: [1, 2, 3] },
    sources: {
      "repository-synthetic": {
        type: "vector",
        tiles: ["https://example.invalid/{z}/{x}/{y}.pbf"],
      },
    },
    layers,
  };
}

const CORE_SEMANTIC_ROLES = [
  "water-area",
  "waterway-line",
  "road-line",
  "vegetation-area",
  "building-area",
  "poi-symbol",
  "public-transit-symbol",
  "public-transit-line",
] as const;

function layersForSemanticRole(
  style: ReturnType<typeof completeSyntheticStyle>,
  semanticRole: (typeof CORE_SEMANTIC_ROLES)[number],
): Record<string, unknown>[] {
  const sourceLayers = new Set<string>(
    PINPOP_V3_PLANET_V4_SEMANTIC_RULES.filter(
      (rule) => rule.semanticRole === semanticRole,
    ).flatMap((rule) => [...rule.sourceLayers]),
  );

  return style.layers.filter((layer) => {
    const sourceLayer = layer["source-layer"];
    return typeof sourceLayer === "string" && sourceLayers.has(sourceLayer);
  });
}

function expressionFilterForSemanticLayer(
  layer: Record<string, unknown>,
  semanticRole: (typeof CORE_SEMANTIC_ROLES)[number],
  ...conditions: readonly unknown[]
): readonly unknown[] {
  const sourceLayer = layer["source-layer"];
  const rule = PINPOP_V3_PLANET_V4_SEMANTIC_RULES.find(
    (candidate) =>
      candidate.semanticRole === semanticRole &&
      typeof sourceLayer === "string" &&
      (candidate.sourceLayers as readonly string[]).includes(sourceLayer),
  );
  const geometry =
    layer.type === "fill"
      ? "Polygon"
      : layer.type === "line"
        ? "LineString"
        : "Point";
  const classCondition =
    rule?.acceptedClasses === null || rule === undefined
      ? []
      : [["==", ["get", "class"], rule.acceptedClasses[0]]];

  return [
    "all",
    ["==", ["geometry-type"], geometry],
    ...classCondition,
    ...conditions,
  ];
}

function setLayerProperty(
  layer: Record<string, unknown>,
  containerKey: "layout" | "paint",
  property: string,
  value: unknown,
): void {
  const existing = layer[containerKey];
  layer[containerKey] = {
    ...(typeof existing === "object" &&
    existing !== null &&
    !Array.isArray(existing)
      ? existing
      : {}),
    [property]: value,
  };
}

function requireMapped(
  result: ReturnType<typeof mapPinpopV3CartographyTheme>,
): Extract<ReturnType<typeof mapPinpopV3CartographyTheme>, { kind: "mapped" }> {
  expect(result.kind).toBe("mapped");

  if (result.kind !== "mapped") {
    throw new Error(`Expected mapped result, received ${result.reason}.`);
  }

  return result;
}

function cloneManifest(): {
  schemaVersion: number;
  revision: string;
  provenance: string;
  ownerGenerationAttested: boolean;
  assets: Array<{
    logicalId: string;
    filename: string;
    category: string;
    renderKind: string;
    semanticRole: string;
    width: number;
    height: number;
    encodedBytes: number;
    sha256: string;
  }>;
} {
  return JSON.parse(
    JSON.stringify(PINPOP_V3_CARTOGRAPHY_MANIFEST),
  ) as ReturnType<typeof cloneManifest>;
}

describe("PinPop V3 Planet v4 semantic mapper", () => {
  it("fixes the exact source-layer, class, geometry, role, and operation table", () => {
    expect(PINPOP_V3_PLANET_V4_SEMANTIC_RULES).toEqual([
      {
        sourceLayers: [],
        acceptedClasses: null,
        geometry: "background",
        semanticRole: "surface-background",
        property: "background-pattern",
      },
      {
        sourceLayers: ["water"],
        acceptedClasses: [
          "canal",
          "ditch",
          "dock",
          "drain",
          "lake",
          "ocean",
          "pond",
          "reef",
          "reservoir",
          "river",
          "stream",
          "swimming_pool",
        ],
        geometry: "polygon",
        semanticRole: "water-area",
        property: "fill-pattern",
      },
      {
        sourceLayers: ["waterway"],
        acceptedClasses: ["canal", "ditch", "drain", "river", "stream"],
        geometry: "line",
        semanticRole: "waterway-line",
        property: "line-pattern",
      },
      {
        sourceLayers: ["road"],
        acceptedClasses: [
          "bus_guideway",
          "busway",
          "minor",
          "motorway",
          "primary",
          "raceway",
          "secondary",
          "service",
          "tertiary",
          "trunk",
        ],
        geometry: "line",
        semanticRole: "road-line",
        property: "line-pattern",
      },
      {
        sourceLayers: ["pathway"],
        acceptedClasses: [
          "bridleway",
          "corridor",
          "cycleway",
          "footway",
          "path",
          "pedestrian",
          "platform",
          "steps",
          "track",
        ],
        geometry: "line",
        semanticRole: "road-line",
        property: "line-pattern",
      },
      {
        sourceLayers: ["pedestrian"],
        acceptedClasses: [
          "bridleway",
          "corridor",
          "cycleway",
          "footway",
          "path",
          "pedestrian",
          "platform",
          "steps",
          "track",
        ],
        geometry: "polygon",
        semanticRole: "road-area",
        property: "fill-pattern",
      },
      {
        sourceLayers: ["vegetation", "forest", "wood", "farmland", "wetland"],
        acceptedClasses: null,
        geometry: "polygon",
        semanticRole: "vegetation-area",
        property: "fill-pattern",
      },
      {
        sourceLayers: ["grass"],
        acceptedClasses: [
          "allotments",
          "fell",
          "garden",
          "golf_course",
          "grass",
          "grassland",
          "heath",
          "meadow",
          "park",
          "recreation_ground",
          "shrubbery",
          "tundra",
          "village_green",
        ],
        geometry: "polygon",
        semanticRole: "vegetation-area",
        property: "fill-pattern",
      },
      {
        sourceLayers: ["building"],
        acceptedClasses: null,
        geometry: "polygon",
        semanticRole: "building-area",
        property: "fill-pattern",
      },
      {
        sourceLayers: [
          "poi_accommodation",
          "poi_culture",
          "poi_education",
          "poi_food",
          "poi_healthcare",
          "poi_public",
          "poi_shopping",
          "poi_sport",
          "poi_tourism",
          "poi_transport",
        ],
        acceptedClasses: null,
        geometry: "point",
        semanticRole: "poi-symbol",
        property: "icon-image",
      },
      {
        sourceLayers: ["poi_station"],
        acceptedClasses: null,
        geometry: "point",
        semanticRole: "public-transit-symbol",
        property: "icon-image",
      },
      {
        sourceLayers: ["railway"],
        acceptedClasses: [
          "abandoned",
          "disused",
          "funicular",
          "light_rail",
          "miniature",
          "monorail",
          "narrow_gauge",
          "preserved",
          "rail",
          "roller_coaster",
          "tram",
          "turntable",
        ],
        geometry: "line",
        semanticRole: "public-transit-line",
        property: "line-pattern",
      },
      {
        sourceLayers: ["subway", "ferry"],
        acceptedClasses: null,
        geometry: "line",
        semanticRole: "public-transit-line",
        property: "line-pattern",
      },
      {
        sourceLayers: ["aerialway"],
        acceptedClasses: [
          "cable_car",
          "chair_lift",
          "drag_lift",
          "gondola",
          "goods",
          "j-bar",
          "magic_carpet",
          "mixed_lift",
          "platter",
          "rope_tow",
          "t-bar",
          "zip_line",
        ],
        geometry: "line",
        semanticRole: "public-transit-line",
        property: "line-pattern",
      },
    ]);
  });

  it("maps every exact table row, covers all core roles, and preserves input data", () => {
    const style = completeSyntheticStyle();
    const snapshot = JSON.stringify(style);
    const expectedSemanticLayerCount = style.layers.length - 4;

    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(result.operations).toHaveLength(expectedSemanticLayerCount);
    expect(result.coreCoverage).toEqual([
      "water-area",
      "waterway-line",
      "road-line",
      "vegetation-area",
      "building-area",
      "poi-symbol",
      "public-transit-symbol",
      "public-transit-line",
    ]);
    expect(result.activeAssets.map((asset) => asset.logicalId).sort()).toEqual(
      Object.values(PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS).sort(),
    );
    expect(result.activeStats).toEqual({
      activeAssetCount: 10,
      activeEncodedBytes: 1_109_897,
      activeDecodedPixels: 655_360,
    });
    expect(
      result.operations.map(({ semanticRole, property, assetId }) => ({
        semanticRole,
        property,
        assetId,
      })),
    ).toEqual(
      PINPOP_V3_PLANET_V4_SEMANTIC_RULES.flatMap((rule) =>
        Array.from(
          {
            length:
              rule.geometry === "background" ? 1 : rule.sourceLayers.length,
          },
          () => ({
            semanticRole: rule.semanticRole,
            property: rule.property,
            assetId: PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS[rule.semanticRole],
          }),
        ),
      ),
    );
    expect(result.operations.map((operation) => operation.layerId)).not.toEqual(
      expect.arrayContaining([
        "synthetic-water-label",
        "synthetic-building-number",
        "synthetic-road-exit",
        "synthetic-unknown-layer",
      ]),
    );
    expect(JSON.stringify(style)).toBe(snapshot);
  });

  it("supports finite legacy and expression class selectors", () => {
    const style = completeSyntheticStyle();
    const road = style.layers.find(
      (layer) => layer["source-layer"] === "road",
    )!;
    const water = style.layers.find(
      (layer) => layer["source-layer"] === "water",
    )!;
    const railway = style.layers.find(
      (layer) => layer["source-layer"] === "railway",
    )!;
    road.filter = [
      "all",
      ["==", ["geometry-type"], "LineString"],
      ["==", ["get", "class"], "primary"],
    ];
    water.filter = ["in", ["get", "class"], ["literal", ["lake", "river"]]];
    railway.filter = ["match", ["get", "class"], ["rail", "tram"], true, false];

    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(result.operations.map((operation) => operation.layerId)).toEqual(
      expect.arrayContaining([road.id, water.id, railway.id]),
    );

    const legacyStyle = completeSyntheticStyle();
    const legacyRoad = legacyStyle.layers.find(
      (layer) => layer["source-layer"] === "road",
    )!;
    legacyRoad.filter = [
      "all",
      ["==", "$type", "LineString"],
      ["in", "class", "primary", "secondary"],
    ];

    expect(
      requireMapped(mapPinpopV3CartographyTheme(legacyStyle)).operations.map(
        (operation) => operation.layerId,
      ),
    ).toContain(legacyRoad.id);
  });

  it("excludes provably unreachable class layers from core coverage", () => {
    const unreachableFilters: readonly unknown[] = [
      ["all", ["==", ["get", "class"], "primary"], false],
      ["all", ["==", ["get", "class"], "primary"], ["all", true, ["!", true]]],
      ["all", ["==", ["get", "class"], "primary"], ["==", 1, 2]],
      [
        "all",
        ["==", ["get", "class"], "primary"],
        ["==", ["get", "class"], "secondary"],
      ],
      ["match", ["get", "class"], "primary", false, false],
      ["in", ["get", "class"], ["literal", []]],
      ["in", "class"],
      ["any"],
      ["case", ["has", "kind"], false, false],
      ["step", ["get", "rank"], false, 1, false],
    ];

    for (const filter of unreachableFilters) {
      const style = completeSyntheticStyle();
      const road = style.layers.find(
        (layer) => layer["source-layer"] === "road",
      )!;
      const pathwayIndex = style.layers.findIndex(
        (layer) => layer["source-layer"] === "pathway",
      );
      road.filter = filter;
      style.layers.splice(pathwayIndex, 1);
      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }

    const classlessUnreachableLayers = [
      {
        sourceLayer: "building",
        filter: ["match", ["get", "kind"], "x", false, false],
      },
      { sourceLayer: "building", filter: ["in", "class"] },
      { sourceLayer: "building", filter: ["any"] },
      {
        sourceLayer: "building",
        filter: ["case", ["has", "kind"], false, false],
      },
      {
        sourceLayer: "poi_station",
        filter: ["step", ["get", "rank"], false, 1, false],
      },
    ] as const;

    for (const { sourceLayer, filter } of classlessUnreachableLayers) {
      const style = completeSyntheticStyle();
      const layer = style.layers.find(
        (candidate) => candidate["source-layer"] === sourceLayer,
      )!;
      layer.filter = filter;
      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }

    const coreRoles = [
      "water-area",
      "waterway-line",
      "road-line",
      "vegetation-area",
      "building-area",
      "poi-symbol",
      "public-transit-symbol",
      "public-transit-line",
    ] as const;

    for (const semanticRole of coreRoles) {
      const style = completeSyntheticStyle();
      const sourceLayers = new Set<string>(
        PINPOP_V3_PLANET_V4_SEMANTIC_RULES.filter(
          (rule) => rule.semanticRole === semanticRole,
        ).flatMap((rule) => [...rule.sourceLayers]),
      );

      for (const layer of style.layers) {
        const sourceLayer = layer["source-layer"];

        if (typeof sourceLayer === "string" && sourceLayers.has(sourceLayer)) {
          layer.filter = ["match", ["get", "kind"], "x", false, false];
        }
      }

      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }
  });

  it("treats constant-false coalesce filters as unreachable for every core role", () => {
    for (const semanticRole of CORE_SEMANTIC_ROLES) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        layer.filter =
          layer.filter === undefined
            ? ["coalesce", null, false]
            : ["all", layer.filter, ["coalesce", null, false]];
      }

      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }

    const reachableStyle = completeSyntheticStyle();
    const building = layersForSemanticRole(reachableStyle, "building-area")[0]!;
    building.filter = ["coalesce", null, true];

    expect(mapPinpopV3CartographyTheme(reachableStyle).kind).toBe("mapped");
  });

  it("does not use unsupported dynamic filters as the sole coverage witness", () => {
    const style = completeSyntheticStyle();
    const building = layersForSemanticRole(style, "building-area")[0]!;
    building.filter = ["coalesce", ["get", "visible"], false];
    const snapshot = JSON.stringify(style);

    expect(mapPinpopV3CartographyTheme(style)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
    expect(JSON.stringify(style)).toBe(snapshot);

    const peer = {
      ...building,
      id: `${building.id}-static-peer`,
      filter: undefined,
    };
    style.layers.push(peer);
    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(result.operations.map((operation) => operation.layerId)).toEqual(
      expect.arrayContaining([building.id, peer.id]),
    );
  });

  it("requires the layer and filter zoom ranges to overlap for every core role", () => {
    for (const semanticRole of CORE_SEMANTIC_ROLES) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        layer.minzoom = 12;
        layer.maxzoom = 24;
        layer.filter = expressionFilterForSemanticLayer(layer, semanticRole, [
          "<",
          ["zoom"],
          5,
        ]);
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    const overlappingStyle = completeSyntheticStyle();
    const building = layersForSemanticRole(
      overlappingStyle,
      "building-area",
    )[0]!;
    building.minzoom = 12;
    building.maxzoom = 24;
    building.filter = expressionFilterForSemanticLayer(
      building,
      "building-area",
      [">=", ["zoom"], 12],
      ["<", ["zoom"], 13],
    );

    expect(mapPinpopV3CartographyTheme(overlappingStyle).kind).toBe("mapped");

    const exclusiveBoundaryStyle = completeSyntheticStyle();
    const boundaryBuilding = layersForSemanticRole(
      exclusiveBoundaryStyle,
      "building-area",
    )[0]!;
    boundaryBuilding.maxzoom = 12;
    boundaryBuilding.filter = expressionFilterForSemanticLayer(
      boundaryBuilding,
      "building-area",
      ["==", ["zoom"], 12],
    );

    expect(mapPinpopV3CartographyTheme(exclusiveBoundaryStyle)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
  });

  it("requires filter geometry to match the semantic layer geometry", () => {
    for (const semanticRole of CORE_SEMANTIC_ROLES) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        const incompatibleGeometry =
          layer.type === "fill" ? "LineString" : "Polygon";
        const sourceLayer = layer["source-layer"];
        const rule = PINPOP_V3_PLANET_V4_SEMANTIC_RULES.find(
          (candidate) =>
            candidate.semanticRole === semanticRole &&
            typeof sourceLayer === "string" &&
            (candidate.sourceLayers as readonly string[]).includes(sourceLayer),
        );
        const classCondition =
          rule?.acceptedClasses === null || rule === undefined
            ? []
            : [["==", ["get", "class"], rule.acceptedClasses[0]]];
        layer.filter = [
          "all",
          ["==", ["geometry-type"], incompatibleGeometry],
          ...classCondition,
        ];
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    const matchingStyle = completeSyntheticStyle();

    for (const layer of layersForSemanticRole(matchingStyle, "poi-symbol")) {
      layer.filter = expressionFilterForSemanticLayer(layer, "poi-symbol");
    }

    expect(mapPinpopV3CartographyTheme(matchingStyle).kind).toBe("mapped");
  });

  it("requires point placement for point semantic operations and core coverage", () => {
    for (const semanticRole of [
      "poi-symbol",
      "public-transit-symbol",
    ] as const) {
      for (const placement of ["line", "line-center"] as const) {
        const style = completeSyntheticStyle();

        for (const layer of layersForSemanticRole(style, semanticRole)) {
          setLayerProperty(layer, "layout", "symbol-placement", placement);
        }

        const snapshot = JSON.stringify(style);

        expect(mapPinpopV3CartographyTheme(style)).toEqual({
          kind: "rejected",
          reason: "INSUFFICIENT_CORE_COVERAGE",
          fallback: "local",
        });
        expect(JSON.stringify(style)).toBe(snapshot);
      }
    }
  });

  it("uses the same point-placement decision for operations and coverage", () => {
    for (const semanticRole of [
      "poi-symbol",
      "public-transit-symbol",
    ] as const) {
      const style = completeSyntheticStyle();
      const linePlacedLayers = layersForSemanticRole(style, semanticRole);

      for (const [index, layer] of linePlacedLayers.entries()) {
        setLayerProperty(
          layer,
          "layout",
          "symbol-placement",
          index % 2 === 0 ? "line" : "line-center",
        );
      }

      const pointPeer = {
        ...linePlacedLayers[0]!,
        id: `${String(linePlacedLayers[0]!.id)}-point-peer`,
      };
      setLayerProperty(pointPeer, "layout", "symbol-placement", "point");
      style.layers.push(pointPeer);

      const snapshot = JSON.stringify(style);
      const result = requireMapped(mapPinpopV3CartographyTheme(style));
      const operationLayerIds = result.operations.map(
        (operation) => operation.layerId,
      );

      expect(operationLayerIds).toContain(pointPeer.id);
      for (const linePlacedLayer of linePlacedLayers) {
        expect(operationLayerIds).not.toContain(linePlacedLayer.id);
      }
      expect(result.coreCoverage).toContain(semanticRole);
      expect(JSON.stringify(style)).toBe(snapshot);
    }

    const explicitPointStyle = completeSyntheticStyle();

    for (const semanticRole of [
      "poi-symbol",
      "public-transit-symbol",
    ] as const) {
      for (const layer of layersForSemanticRole(
        explicitPointStyle,
        semanticRole,
      )) {
        setLayerProperty(layer, "layout", "symbol-placement", "point");
      }
    }

    expect(mapPinpopV3CartographyTheme(explicitPointStyle).kind).toBe(
      "mapped",
    );
  });

  it("preserves valid line-placed labels without treating them as point operations", () => {
    const style = completeSyntheticStyle();
    const label = style.layers.find(
      (layer) => layer.id === "synthetic-water-label",
    )!;
    setLayerProperty(label, "layout", "symbol-placement", "line");
    const snapshot = JSON.stringify(style);
    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(
      result.operations.map((operation) => operation.layerId),
    ).not.toContain(label.id);
    expect(JSON.stringify(style)).toBe(snapshot);
  });

  it("rejects invalid or data-driven symbol placement without invoking accessors", () => {
    for (const placement of [
      "curve",
      null,
      1,
      ["get", "placement"],
    ] as const) {
      const style = completeSyntheticStyle();
      const poi = layersForSemanticRole(style, "poi-symbol")[0]!;
      setLayerProperty(poi, "layout", "symbol-placement", placement);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }

    let getterCalls = 0;
    const accessorStyle = completeSyntheticStyle();
    const poi = layersForSemanticRole(accessorStyle, "poi-symbol")[0]!;
    const layout = poi.layout as Record<string, unknown>;
    Object.defineProperty(layout, "symbol-placement", {
      enumerable: true,
      get() {
        getterCalls += 1;
        return "point";
      },
    });

    expect(mapPinpopV3CartographyTheme(accessorStyle)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
    expect(getterCalls).toBe(0);
  });

  it("intersects positive and negative class constraints before counting coverage", () => {
    for (const semanticRole of [
      "vegetation-area",
      "building-area",
      "poi-symbol",
      "public-transit-symbol",
      "public-transit-line",
    ] as const) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        layer.filter = expressionFilterForSemanticLayer(
          layer,
          semanticRole,
          ["==", ["get", "class"], "primary"],
          ["!=", ["get", "class"], "primary"],
        );
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    const compatibleStyle = completeSyntheticStyle();
    const building = layersForSemanticRole(
      compatibleStyle,
      "building-area",
    )[0]!;
    building.filter = expressionFilterForSemanticLayer(
      building,
      "building-area",
      ["==", ["get", "class"], "primary"],
      ["!=", ["get", "class"], "secondary"],
    );

    expect(mapPinpopV3CartographyTheme(compatibleStyle).kind).toBe("mapped");
  });

  it("excludes statically non-rendering layers from operations and coverage", () => {
    const primaryGates = {
      "water-area": ["paint", "fill-opacity"],
      "waterway-line": ["paint", "line-opacity"],
      "road-line": ["paint", "line-opacity"],
      "vegetation-area": ["paint", "fill-opacity"],
      "building-area": ["paint", "fill-opacity"],
      "poi-symbol": ["paint", "icon-opacity"],
      "public-transit-symbol": ["paint", "icon-opacity"],
      "public-transit-line": ["paint", "line-opacity"],
    } as const;

    for (const semanticRole of CORE_SEMANTIC_ROLES) {
      const style = completeSyntheticStyle();
      const [containerKey, property] = primaryGates[semanticRole];

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        setLayerProperty(layer, containerKey, property, 0);
      }

      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }

    for (const [semanticRole, containerKey, property, value] of [
      ["building-area", "paint", "fill-layer-opacity", 0],
      ["road-line", "paint", "line-layer-opacity", 0],
      ["road-line", "paint", "line-width", 0],
      ["poi-symbol", "layout", "icon-size", 0],
      [
        "building-area",
        "paint",
        "fill-opacity",
        ["case", ["has", "visible"], 0, 0],
      ],
    ] as const) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        setLayerProperty(layer, containerKey, property, value);
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    for (const semanticRole of CORE_SEMANTIC_ROLES) {
      const style = completeSyntheticStyle();

      for (const layer of layersForSemanticRole(style, semanticRole)) {
        layer.minzoom = 12;
        layer.maxzoom = 12;
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    const peerStyle = completeSyntheticStyle();
    const transparentBuilding = layersForSemanticRole(
      peerStyle,
      "building-area",
    )[0]!;
    setLayerProperty(transparentBuilding, "paint", "fill-opacity", 0);
    const visibleBuilding = {
      ...transparentBuilding,
      id: `${transparentBuilding.id}-visible-peer`,
      paint: { "fill-opacity": 0.5 },
    };
    peerStyle.layers.push(visibleBuilding);
    const peerResult = requireMapped(mapPinpopV3CartographyTheme(peerStyle));

    expect(
      peerResult.operations.map((operation) => operation.layerId),
    ).toContain(visibleBuilding.id);
    expect(
      peerResult.operations.map((operation) => operation.layerId),
    ).not.toContain(transparentBuilding.id);
  });

  it("requires a statically rendering peer when render contribution is dynamic", () => {
    const style = completeSyntheticStyle();
    const building = layersForSemanticRole(style, "building-area")[0]!;
    setLayerProperty(building, "paint", "fill-opacity", ["get", "opacity"]);

    expect(mapPinpopV3CartographyTheme(style)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });

    const peer = {
      ...building,
      id: `${building.id}-positive-peer`,
      paint: { "fill-opacity": 0.5 },
    };
    style.layers.push(peer);
    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(result.operations.map((operation) => operation.layerId)).toEqual(
      expect.arrayContaining([building.id, peer.id]),
    );
  });

  it("preserves reachable finite selectors while reducing static branches", () => {
    const reachableFilters: readonly unknown[] = [
      ["any", false, ["==", ["get", "class"], "primary"]],
      ["all", true, ["==", ["get", "class"], "primary"]],
      ["all", ["!", false], ["==", ["get", "class"], "primary"]],
    ];

    for (const filter of reachableFilters) {
      const style = completeSyntheticStyle();
      const road = style.layers.find(
        (layer) => layer["source-layer"] === "road",
      )!;
      road.filter = filter;

      expect(
        requireMapped(mapPinpopV3CartographyTheme(style)).operations.map(
          (operation) => operation.layerId,
        ),
      ).toContain(road.id);
    }

    const unconstrainedStyle = completeSyntheticStyle();
    const unconstrainedRoad = unconstrainedStyle.layers.find(
      (layer) => layer["source-layer"] === "road",
    )!;
    const pathwayIndex = unconstrainedStyle.layers.findIndex(
      (layer) => layer["source-layer"] === "pathway",
    );
    unconstrainedRoad.filter = [
      "any",
      true,
      ["==", ["get", "class"], "primary"],
    ];
    unconstrainedStyle.layers.splice(pathwayIndex, 1);

    expect(mapPinpopV3CartographyTheme(unconstrainedStyle)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
  });

  it("fails closed for substring, reversed, mixed, and non-finite class filters", () => {
    const unsafeFilters: readonly unknown[] = [
      ["in", ["get", "class"], "primary"],
      ["in", "primary", ["get", "class"]],
      [
        "all",
        ["==", "$type", "LineString"],
        ["==", ["get", "class"], "primary"],
      ],
      [
        "all",
        ["==", ["geometry-type"], "LineString"],
        [
          "any",
          ["in", "class", "primary"],
          ["==", ["get", "class"], "secondary"],
        ],
      ],
      ["!=", ["get", "class"], "primary"],
      ["!in", "class", "primary"],
      ["none", ["in", "class", "primary"]],
      ["none", ["==", ["get", "class"], "primary"]],
      ["all", ["==", ["get", "class"], "primary"], ["!has", "name"]],
      ["all", ["has", "name", ["literal", {}]], ["in", "class", "primary"]],
      [
        "all",
        ["has", "name", ["get", "class"]],
        ["==", ["get", "class"], "primary"],
      ],
      ["all", ["has", ["get", "class"]], ["==", ["get", "class"], "primary"]],
      ["all", ["!has", "name", "unexpected"], ["in", "class", "primary"]],
      ["match", ["get", "class"], "primary", true, "secondary", false],
      ["match", ["get", "class"], "primary", false, "primary", true, false],
      ["match", ["get", "class"], [], true, false],
      ["match", ["get", "class"], ["primary", "primary"], true, false],
      ["case", ["==", ["get", "class"], "primary"], true, false],
      ["==", ["literal", "class"], "primary"],
    ];

    for (const filter of unsafeFilters) {
      const style = completeSyntheticStyle();
      const road = style.layers.find(
        (layer) => layer["source-layer"] === "road",
      )!;
      const pathwayIndex = style.layers.findIndex(
        (layer) => layer["source-layer"] === "pathway",
      );
      road.filter = filter;
      style.layers.splice(pathwayIndex, 1);
      const snapshot = JSON.stringify(style);

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
      expect(JSON.stringify(style)).toBe(snapshot);
    }
  });

  it("preserves unknown or mixed classes and closes when core coverage is incomplete", () => {
    const style = completeSyntheticStyle();
    const road = style.layers.find(
      (layer) => layer["source-layer"] === "road",
    )!;
    const pathwayIndex = style.layers.findIndex(
      (layer) => layer["source-layer"] === "pathway",
    );
    road.filter = ["in", "class", "primary", "residential"];
    style.layers.splice(pathwayIndex, 1);

    expect(mapPinpopV3CartographyTheme(style)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
  });

  it("rejects missing selected assets and invalid manifests without partial output", () => {
    const missingAssetManifest = cloneManifest();
    missingAssetManifest.assets = missingAssetManifest.assets.filter(
      (asset) => asset.semanticRole !== "building-area",
    );

    expect(
      mapPinpopV3CartographyTheme(
        completeSyntheticStyle(),
        missingAssetManifest,
      ),
    ).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });

    const invalidManifest = cloneManifest();
    invalidManifest.assets[0]!.sha256 = "invalid";
    expect(
      mapPinpopV3CartographyTheme(completeSyntheticStyle(), invalidManifest),
    ).toEqual({
      kind: "rejected",
      reason: "INVALID_MANIFEST",
      fallback: "local",
    });
  });

  it("rejects dynamic provider image references and reserved namespace collisions", () => {
    const dynamicStyle = completeSyntheticStyle();
    dynamicStyle.layers.at(-1)!.paint = {
      "fill-pattern": ["match", ["get", "class"], "provider-pattern"],
    };
    expect(mapPinpopV3CartographyTheme(dynamicStyle)).toEqual({
      kind: "rejected",
      reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
      fallback: "local",
    });

    const collisionStyle = completeSyntheticStyle();
    collisionStyle.layers.at(-1)!.layout = {
      "icon-image": "pinpop-v3-provider-collision",
    };
    expect(mapPinpopV3CartographyTheme(collisionStyle)).toEqual({
      kind: "rejected",
      reason: "PROVIDER_IMAGE_NAMESPACE_COLLISION",
      fallback: "local",
    });

    for (const tokenizedReference of [
      "{icon}",
      "poi-{icon}",
      "{category}-{icon}",
      "{{icon}}",
      "pinpop-v3-{icon}",
    ]) {
      const tokenizedStyle = completeSyntheticStyle();
      tokenizedStyle.layers.at(-1)!.layout = {
        "icon-image": tokenizedReference,
      };

      expect(mapPinpopV3CartographyTheme(tokenizedStyle)).toEqual({
        kind: "rejected",
        reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
        fallback: "local",
      });
    }
  });

  it("accepts unrelated static provider image names without token false positives", () => {
    for (const staticIconReference of [
      "provider-icon",
      "provider-{}",
      "provider-{",
      "provider-}",
    ]) {
      const style = completeSyntheticStyle();
      style.layers.at(-1)!.layout = { "icon-image": staticIconReference };

      expect(mapPinpopV3CartographyTheme(style).kind).toBe("mapped");
    }

    const patternStyle = completeSyntheticStyle();
    patternStyle.layers.at(-1)!.paint = { "fill-pattern": "{pattern}" };

    expect(mapPinpopV3CartographyTheme(patternStyle).kind).toBe("mapped");
  });

  it("preserves hidden layers but excludes them from operations and core coverage", () => {
    const hiddenStyle = completeSyntheticStyle();
    const hiddenWater = hiddenStyle.layers.find(
      (layer) => layer["source-layer"] === "water",
    )!;
    hiddenWater.layout = { visibility: "none" };
    const hiddenSnapshot = JSON.stringify(hiddenStyle);

    expect(mapPinpopV3CartographyTheme(hiddenStyle)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
    expect(JSON.stringify(hiddenStyle)).toBe(hiddenSnapshot);

    const visiblePeerStyle = completeSyntheticStyle();
    const hiddenPeer = visiblePeerStyle.layers.find(
      (layer) => layer["source-layer"] === "water",
    )!;
    hiddenPeer.layout = { visibility: "none" };
    const visiblePeer = {
      ...hiddenPeer,
      id: `${hiddenPeer.id}-visible-peer`,
      layout: { visibility: "visible" },
    };
    visiblePeerStyle.layers.push(visiblePeer);
    const peerResult = requireMapped(
      mapPinpopV3CartographyTheme(visiblePeerStyle),
    );

    expect(
      peerResult.operations.map((operation) => operation.layerId),
    ).toContain(visiblePeer.id);
    expect(
      peerResult.operations.map((operation) => operation.layerId),
    ).not.toContain(hiddenPeer.id);

    const hiddenBackgroundStyle = completeSyntheticStyle();
    const background = hiddenBackgroundStyle.layers.find(
      (layer) => layer.type === "background",
    )!;
    background.layout = { visibility: "none" };
    const backgroundResult = requireMapped(
      mapPinpopV3CartographyTheme(hiddenBackgroundStyle),
    );
    expect(
      backgroundResult.operations.map((operation) => operation.layerId),
    ).not.toContain(background.id);

    for (const visibility of [
      null,
      "unexpected",
      ["case", ["boolean", ["feature-state", "visible"]], "visible", "none"],
    ]) {
      const dynamicVisibilityStyle = completeSyntheticStyle();
      const dynamicWater = dynamicVisibilityStyle.layers.find(
        (layer) => layer["source-layer"] === "water",
      )!;
      dynamicWater.layout = { visibility };

      expect(mapPinpopV3CartographyTheme(dynamicVisibilityStyle)).toEqual({
        kind: "rejected",
        reason: "INSUFFICIENT_CORE_COVERAGE",
        fallback: "local",
      });
    }

    const nullLayoutStyle = completeSyntheticStyle();
    const nullLayoutWater = nullLayoutStyle.layers.find(
      (layer) => layer["source-layer"] === "water",
    )!;
    nullLayoutWater.layout = null;
    expect(mapPinpopV3CartographyTheme(nullLayoutStyle)).toEqual({
      kind: "rejected",
      reason: "INSUFFICIENT_CORE_COVERAGE",
      fallback: "local",
    });
  });

  it("preflights provider image safety even when a layer is hidden", () => {
    const hiddenTokenStyle = completeSyntheticStyle();
    hiddenTokenStyle.layers.at(-1)!.layout = {
      visibility: "none",
      "icon-image": "poi-{icon}",
    };
    expect(mapPinpopV3CartographyTheme(hiddenTokenStyle)).toEqual({
      kind: "rejected",
      reason: "DYNAMIC_PROVIDER_IMAGE_REFERENCE",
      fallback: "local",
    });

    const hiddenCollisionStyle = completeSyntheticStyle();
    hiddenCollisionStyle.layers.at(-1)!.layout = {
      visibility: "none",
      "icon-image": "pinpop-v3-provider-collision",
    };
    expect(mapPinpopV3CartographyTheme(hiddenCollisionStyle)).toEqual({
      kind: "rejected",
      reason: "PROVIDER_IMAGE_NAMESPACE_COLLISION",
      fallback: "local",
    });
  });

  it("rejects missing, dangling, and non-vector semantic source bindings", () => {
    const missingSources = completeSyntheticStyle();
    delete (missingSources as { sources?: unknown }).sources;
    expect(mapPinpopV3CartographyTheme(missingSources)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    for (const source of [undefined, 42, "missing-source"] as const) {
      const style = completeSyntheticStyle();
      const building = layersForSemanticRole(style, "building-area")[0]!;

      if (source === undefined) {
        delete building.source;
      } else {
        building.source = source;
      }

      expect(mapPinpopV3CartographyTheme(style)).toEqual({
        kind: "rejected",
        reason: "INVALID_STYLE_DOCUMENT",
        fallback: "local",
      });
    }

    const nonVector = completeSyntheticStyle();
    nonVector.sources["repository-synthetic"] = {
      type: "geojson",
      data: { type: "FeatureCollection", features: [] },
    };
    expect(mapPinpopV3CartographyTheme(nonVector)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    const unusableVector = completeSyntheticStyle();
    unusableVector.sources["repository-synthetic"] = { type: "vector" };
    expect(mapPinpopV3CartographyTheme(unusableVector)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    const sourcedBackground = completeSyntheticStyle();
    sourcedBackground.layers.find(
      (layer) => layer.type === "background",
    )!.source = "repository-synthetic";
    expect(mapPinpopV3CartographyTheme(sourcedBackground)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
  });

  it("preserves valid unrelated non-vector sources and layers", () => {
    const style = completeSyntheticStyle();
    style.sources["repository-geojson"] = {
      type: "geojson",
      data: { type: "FeatureCollection", features: [] },
    };
    style.layers.push({
      id: "repository-unmatched-geojson",
      type: "circle",
      source: "repository-geojson",
      paint: { "circle-radius": 4 },
    });
    style.layers.push({
      id: "provider-future-layer",
      type: "provider-future-type",
      metadata: { retained: true },
    });
    const snapshot = JSON.stringify(style);
    const result = requireMapped(mapPinpopV3CartographyTheme(style));

    expect(
      result.operations.map((operation) => operation.layerId),
    ).not.toContain("repository-unmatched-geojson");
    expect(
      result.operations.map((operation) => operation.layerId),
    ).not.toContain("provider-future-layer");
    expect(JSON.stringify(style)).toBe(snapshot);
  });

  it("validates source bindings without invoking accessors", () => {
    let sourceGetterCalls = 0;
    const accessorLayerStyle = completeSyntheticStyle();
    const building = layersForSemanticRole(
      accessorLayerStyle,
      "building-area",
    )[0]!;
    Object.defineProperty(building, "source", {
      enumerable: true,
      get() {
        sourceGetterCalls += 1;
        return "repository-synthetic";
      },
    });

    expect(mapPinpopV3CartographyTheme(accessorLayerStyle)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
    expect(sourceGetterCalls).toBe(0);

    const accessorSourceStyle = completeSyntheticStyle();
    Object.defineProperty(accessorSourceStyle.sources, "repository-synthetic", {
      enumerable: true,
      get() {
        sourceGetterCalls += 1;
        return { type: "vector", tiles: ["https://example.invalid"] };
      },
    });

    expect(mapPinpopV3CartographyTheme(accessorSourceStyle)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
    expect(sourceGetterCalls).toBe(0);
  });

  it("rejects invalid and duplicate style layers without invoking accessors", () => {
    const duplicateStyle = completeSyntheticStyle();
    duplicateStyle.layers[1]!.id = duplicateStyle.layers[0]!.id;
    expect(mapPinpopV3CartographyTheme(duplicateStyle)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });

    let getterCalls = 0;
    const accessorStyle = completeSyntheticStyle();
    Object.defineProperty(accessorStyle.layers[0]!, "id", {
      enumerable: true,
      get() {
        getterCalls += 1;
        return "accessor-id";
      },
    });
    expect(mapPinpopV3CartographyTheme(accessorStyle)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
      fallback: "local",
    });
    expect(getterCalls).toBe(0);
  });

  it("enforces the active encoded-byte ceiling after semantic selection", () => {
    const manifest = cloneManifest();

    for (const asset of manifest.assets) {
      asset.encodedBytes = 450_000;
    }

    expect(
      mapPinpopV3CartographyTheme(completeSyntheticStyle(), manifest),
    ).toEqual({
      kind: "rejected",
      reason: "ACTIVE_ASSET_BUDGET_EXCEEDED",
      fallback: "local",
    });
  });

  it("treats dangerous keys as inert input and never pollutes prototypes", () => {
    const style = JSON.parse(JSON.stringify(completeSyntheticStyle())) as {
      version: number;
      layers: Record<string, unknown>[];
    } & Record<string, unknown>;
    Object.defineProperty(style, "__proto__", {
      value: { pp158Polluted: true },
      enumerable: true,
      configurable: true,
    });
    const unrelatedPrototype = { retained: true };
    const unrelated = Object.create(unrelatedPrototype) as object;

    expect(mapPinpopV3CartographyTheme(style).kind).toBe("mapped");
    expect(Object.prototype).not.toHaveProperty("pp158Polluted");
    expect(Object.getPrototypeOf(unrelated)).toBe(unrelatedPrototype);
  });

  it("has no SDK, runtime configuration, storage, filesystem, or network dependency", () => {
    const themeSource = readFileSync(
      new URL("./v3-cartography-theme.ts", import.meta.url),
      { encoding: "utf8" },
    );
    const manifestSource = readFileSync(
      new URL("./v3-cartography-assets.ts", import.meta.url),
      { encoding: "utf8" },
    );
    const productionSource = `${themeSource}\n${manifestSource}`;

    expect(productionSource).not.toMatch(
      /(?:maplibre|maptiler|react|node:fs|process\.env|globalThis|localStorage|sessionStorage|indexedDB|\bfetch\s*\(|XMLHttpRequest|WebSocket)/i,
    );
    expect(
      [...themeSource.matchAll(/from\s+"([^"]+)"/g)].map((match) => match[1]),
    ).toEqual(["./v3-cartography-assets", "./v3-cartography-assets"]);
  });
});
