import { describe, expect, it } from "vitest";

import {
  MAP_THEME_COMPATIBILITY_REASONS,
  MAP_THEME_REQUIRED_SOURCE_LAYERS,
  MAP_THEME_RUNTIME_STYLE_LIMITS,
  MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
  mapMentorDemoRuntimeStyleTheme,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
} from "./runtime-style-theme";
import type {
  MapThemeRuntimeStyleInput,
  MapThemeStyleProjection,
  MapThemeVectorSourceCapability,
} from "./runtime-style-theme";
import { MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2 } from "./urban-railway-supplement";
import { MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE } from "./user-approved-map-theme";
import { PINPOP_V3_PLANET_V4_SEMANTIC_RULES } from "./v3-cartography-theme";

const PRIMARY_SOURCE = "synthetic-primary";
const AUXILIARY_SOURCE = "synthetic-auxiliary";

function cloneJson<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

function runtimeProvenance() {
  return {
    kind: "RUNTIME_METADATA",
    authority: "maplibre-gl.Source.vectorLayerIds",
    sdkName: "maplibre-gl",
    sdkVersion: "5.24.0",
    adapterRevision: "vector-layer-ids-v1",
  } as const;
}

function schemaProvenance() {
  return {
    kind: "APPROVED_SCHEMA",
    authority: "maptiler-versioned-source-url",
    provider: "maptiler",
    tileset: "planet",
    schemaMajor: 4,
    profileRevision: "maptiler-planet-v4-schema-v1",
  } as const;
}

function completeCapability(
  sourceId = PRIMARY_SOURCE,
  sourceLayers: readonly string[] = [
    ...MAP_THEME_REQUIRED_SOURCE_LAYERS,
    "pathway",
  ],
  provenance: ReturnType<typeof runtimeProvenance> | ReturnType<typeof schemaProvenance> =
    runtimeProvenance(),
): MapThemeVectorSourceCapability {
  return {
    sourceId,
    sourceType: "vector",
    status: "COMPLETE",
    sourceLayers: sourceLayers as [string, ...string[]],
    provenance,
  };
}

function unavailableCapability(
  sourceId = AUXILIARY_SOURCE,
): MapThemeVectorSourceCapability {
  return {
    sourceId,
    sourceType: "vector",
    status: "UNAVAILABLE",
    sourceLayers: [],
  };
}

function providerStyle(options?: {
  includeAuxiliary?: boolean;
  layerCount?: number;
  ignoredRootValue?: unknown;
  transportProbe?: () => void;
}) {
  const includeAuxiliary = options?.includeAuxiliary ?? true;
  const layerCount = options?.layerCount ?? 5;
  const sources: Record<string, unknown> = {
    [PRIMARY_SOURCE]: {
      type: "vector",
      metadata: { ignored: true },
    },
  };

  if (includeAuxiliary) {
    sources[AUXILIARY_SOURCE] = { type: "vector" };
  }

  const seedLayers: Record<string, unknown>[] = [
    {
      id: "synthetic-background",
      type: "background",
      paint: { "background-pattern": "provider-safe-background" },
    },
    {
      id: "synthetic-water",
      type: "fill",
      source: PRIMARY_SOURCE,
      "source-layer": "water",
      paint: { "fill-pattern": "provider-safe-water" },
    },
    {
      id: "synthetic-road",
      type: "line",
      source: PRIMARY_SOURCE,
      "source-layer": "road",
      paint: { "line-pattern": ["get", "private-expression-token"] },
    },
    {
      id: "synthetic-station",
      type: "symbol",
      source: PRIMARY_SOURCE,
      "source-layer": "poi_station",
      layout: {
        visibility: "none",
        "icon-image": {
          type: "identity",
          property: "private-runtime-image-selector",
        },
      },
    },
    {
      id: "synthetic-building",
      type: "fill-extrusion",
      source: PRIMARY_SOURCE,
      "source-layer": "building",
      paint: {
        "fill-extrusion-pattern": ["get", "private-building-token"],
      },
    },
  ];
  const layers = Array.from({ length: layerCount }, (_, index) => {
    if (index < seedLayers.length) return seedLayers[index]!;

    return {
      id: `synthetic-runtime-layer-${index}`,
      type: index % 2 === 0 ? "fill" : "line",
      source: PRIMARY_SOURCE,
      "source-layer": index % 2 === 0 ? "landuse" : "road",
      minzoom: 0,
      maxzoom: 24,
      metadata: {
        ignored: Array.from({ length: 180 }, (_, entry) => ({ entry })),
      },
    };
  });

  return {
    version: 8,
    sources,
    layers,
    metadata:
      options?.ignoredRootValue ??
      Array.from({ length: 22_500 }, (_, index) => ({
        ignoredRuntimeNode: index,
      })),
    transport: options?.transportProbe,
  };
}

function projectedInput(
  style: unknown = providerStyle(),
  capabilities?: readonly MapThemeVectorSourceCapability[],
): MapThemeRuntimeStyleInput {
  const projection = projectMapThemeRuntimeStyle(style);

  if (projection.kind !== "projected") {
    throw new Error(`Expected projection, received ${projection.reason}.`);
  }

  return {
    styleProjection: projection.styleProjection,
    vectorSourceCapabilities:
      capabilities ?? [
        completeCapability(),
        unavailableCapability(),
      ],
  };
}

function backgroundStyle(extra: Record<string, unknown> = {}) {
  return {
    version: 8,
    sources: {},
    layers: [{ id: "background", type: "background" }],
    ...extra,
  };
}

function imageExpressionStyle(expression: unknown) {
  return {
    version: 8,
    sources: { [PRIMARY_SOURCE]: { type: "vector" } },
    layers: [
      {
        id: "expression-layer",
        type: "line",
        source: PRIMARY_SOURCE,
        "source-layer": "road",
        paint: { "line-pattern": expression },
      },
    ],
  };
}

function objectIconStyle(
  expression: unknown,
  options?: {
    layerType?: string;
    bindSource?: boolean;
    visibility?: "visible" | "none";
    transportProbe?: () => void;
  },
) {
  const bindSource = options?.bindSource ?? true;
  const layer: Record<string, unknown> = {
    id: "object-image-layer",
    type: options?.layerType ?? "symbol",
    layout: {
      ...(options?.visibility === undefined
        ? {}
        : { visibility: options.visibility }),
      "icon-image": expression,
    },
  };

  if (bindSource) {
    layer.source = PRIMARY_SOURCE;
    layer["source-layer"] = "poi_station";
  }

  return {
    version: 8,
    sources: { [PRIMARY_SOURCE]: { type: "vector" } },
    layers: [layer],
    transport: options?.transportProbe,
  };
}

function nestedExpression(arrayDepth: number): unknown {
  let output: unknown = "literal";

  for (let index = 0; index < arrayDepth; index += 1) {
    output = [output];
  }

  return output;
}

function nestedObjectExpression(objectDepth: number): unknown {
  let output: unknown = "literal";

  for (let index = 0; index < objectDepth; index += 1) {
    output = { next: output };
  }

  return output;
}

function nodeBoundaryStyle(selectedExpressionNodes: number) {
  const layers = Array.from({ length: 64 }, (_, index) => {
    const remainingAfterPrevious = Math.max(
      0,
      selectedExpressionNodes - index * 512,
    );
    const expressionLength = Math.min(512, remainingAfterPrevious);

    return {
      id: `node-layer-${index}`,
      type: "line",
      source: PRIMARY_SOURCE,
      "source-layer": "road",
      paint: {
        "line-pattern": Array.from(
          { length: expressionLength },
          () => "x",
        ),
      },
    };
  });

  return {
    version: 8,
    sources: { [PRIMARY_SOURCE]: { type: "vector" } },
    layers,
  };
}

function objectImageNodeBoundaryStyle(totalNodes: number) {
  // Root/source/layer/layout envelopes plus 64 object-and-array image values
  // consume 518 nodes before the selected array entries are visited.
  const selectedArrayEntries = totalNodes - 518;
  const layers = Array.from({ length: 64 }, (_, index) => {
    const remainingAfterPrevious = Math.max(
      0,
      selectedArrayEntries - index * 512,
    );
    const expressionLength = Math.min(512, remainingAfterPrevious);

    return {
      id: `object-node-layer-${index}`,
      type: "symbol",
      source: PRIMARY_SOURCE,
      "source-layer": "poi_station",
      layout: {
        "icon-image": {
          stops: Array.from({ length: expressionLength }, () => "x"),
        },
      },
    };
  });

  return {
    version: 8,
    sources: { [PRIMARY_SOURCE]: { type: "vector" } },
    layers,
  };
}

function utf8Bytes(value: string): number {
  let bytes = 0;

  for (let index = 0; index < value.length; index += 1) {
    const codeUnit = value.charCodeAt(index);

    if (codeUnit <= 0x7f) bytes += 1;
    else if (codeUnit <= 0x7ff) bytes += 2;
    else if (
      codeUnit >= 0xd800 &&
      codeUnit <= 0xdbff &&
      index + 1 < value.length &&
      value.charCodeAt(index + 1) >= 0xdc00 &&
      value.charCodeAt(index + 1) <= 0xdfff
    ) {
      bytes += 4;
      index += 1;
    } else bytes += 3;
  }

  return bytes;
}

function aggregateStringBoundaryStyle(targetBytes: number) {
  const layers: Record<string, unknown>[] = Array.from(
    { length: 17 },
    (_, index) => ({ id: `b${index}`, type: "background" }),
  );
  const style = { version: 8, sources: {}, layers };
  let current =
    ["version", "sources", "layers"].reduce(
      (total, value) => total + utf8Bytes(value),
      0,
    ) +
    Reflect.ownKeys(layers).reduce(
      (total, value) => total + utf8Bytes(String(value)),
      0,
    );

  for (const layer of layers) {
    current += utf8Bytes("id") + utf8Bytes("type");
    current += utf8Bytes(layer.id as string) + utf8Bytes("background");
  }

  let remaining = targetBytes - current;

  if (remaining < 0) throw new Error("Target is below the fixture baseline.");

  for (let layerIndex = 0; layerIndex < layers.length; layerIndex += 1) {
    for (let slot = 0; slot < 62 && remaining > 0; slot += 1) {
      const prefix = `k${String(layerIndex).padStart(2, "0")}${String(slot).padStart(2, "0")}_`;
      let length = Math.min(MAP_THEME_RUNTIME_STYLE_LIMITS.stringBytes, remaining);

      if (length < prefix.length) {
        const previousLayer = layers[layerIndex === 0 ? 0 : layerIndex - 1]!;
        const previousKey = Object.keys(previousLayer).at(-1);

        if (previousKey === undefined || previousKey === "type") {
          throw new Error("Unable to tune the aggregate string fixture.");
        }

        const previousValue = previousLayer[previousKey];
        delete previousLayer[previousKey];
        const shrink = prefix.length - length;
        const shortened = previousKey.slice(0, -shrink);
        previousLayer[shortened] = previousValue;
        remaining += shrink;
        length = prefix.length;
      }

      const key = prefix + "a".repeat(length - prefix.length);
      layers[layerIndex]![key] = { ignored: "not-counted" };
      remaining -= length;
    }
  }

  if (remaining !== 0) {
    throw new Error(`Unable to allocate ${remaining} aggregate bytes.`);
  }

  return style;
}

describe("runtime style bounded projection", () => {
  it("projects a 160-layer runtime-normalized style while ignoring more than 20,000 unselected nodes", () => {
    let transportInvocations = 0;
    const input = providerStyle({
      layerCount: 160,
      transportProbe: () => {
        transportInvocations += 1;
      },
    });
    const before = cloneJson({
      version: input.version,
      sources: input.sources,
      layers: input.layers,
    });
    const result = projectMapThemeRuntimeStyle(input);

    expect(result.kind).toBe("projected");
    expect(transportInvocations).toBe(0);
    expect({
      version: input.version,
      sources: input.sources,
      layers: input.layers,
    }).toEqual(before);

    if (result.kind !== "projected") return;

    expect(result.styleProjection.version).toBe(8);
    expect(result.styleProjection.vectorSources).toEqual([
      { sourceId: PRIMARY_SOURCE, sourceType: "vector" },
      { sourceId: AUXILIARY_SOURCE, sourceType: "vector" },
    ]);
    expect(result.styleProjection.providerLayers).toHaveLength(160);
    expect(result.styleProjection.providerLayers.slice(0, 5)).toEqual([
      {
        id: "synthetic-background",
        type: "background",
        imageReferences: [
          {
            property: "background-pattern",
            kind: "literal",
            literalId: "provider-safe-background",
          },
        ],
      },
      {
        id: "synthetic-water",
        type: "fill",
        sourceId: PRIMARY_SOURCE,
        sourceLayer: "water",
        imageReferences: [
          {
            property: "fill-pattern",
            kind: "literal",
            literalId: "provider-safe-water",
          },
        ],
      },
      {
        id: "synthetic-road",
        type: "line",
        sourceId: PRIMARY_SOURCE,
        sourceLayer: "road",
        imageReferences: [{ property: "line-pattern", kind: "dynamic" }],
      },
      {
        id: "synthetic-station",
        type: "symbol",
        sourceId: PRIMARY_SOURCE,
        sourceLayer: "poi_station",
        visibility: "none",
        imageReferences: [{ property: "icon-image", kind: "dynamic" }],
      },
      {
        id: "synthetic-building",
        type: "fill-extrusion",
        sourceId: PRIMARY_SOURCE,
        sourceLayer: "building",
        imageReferences: [
          { property: "fill-extrusion-pattern", kind: "dynamic" },
        ],
      },
    ]);
    expect(JSON.stringify(result)).not.toContain("ignoredRuntimeNode");
    expect(JSON.stringify(result)).not.toContain("private-expression-token");
    expect(JSON.stringify(result)).not.toContain(
      "private-runtime-image-selector",
    );
    expect(JSON.stringify(result)).not.toContain("metadata");
    expect(JSON.stringify(result)).not.toContain("transport");
    expect(Object.isFrozen(result)).toBe(true);
    expect(Object.isFrozen(result.styleProjection.providerLayers)).toBe(true);

    const mapping = mapMentorDemoRuntimeStyleTheme({
      styleProjection: result.styleProjection,
      vectorSourceCapabilities: [
        completeCapability(),
        unavailableCapability(),
      ],
    });

    expect(mapping).toMatchObject({ kind: "mapped" });
    if (mapping.kind !== "mapped") return;

    expect(mapping.providerLayerSuppressions).toHaveLength(160);
    expect(JSON.stringify(mapping)).not.toContain(
      "private-runtime-image-selector",
    );
    expect(transportInvocations).toBe(0);
  });

  it.each([
    [
      "plain",
      {
        type: "categorical",
        property: "private-object-selector",
        stops: [["private-object-choice", "private-object-image"]],
        default: "private-object-default",
      },
    ],
    [
      "null-prototype",
      Object.assign(Object.create(null), {
        type: "categorical",
        property: "private-object-selector",
        stops: [["private-object-choice", "private-object-image"]],
        default: "private-object-default",
      }),
    ],
  ] as const)(
    "classifies a valid %s object-shaped icon-image as dynamic without retaining raw payload",
    (_shape, imageValue) => {
      let transportInvocations = 0;
      const projection = projectMapThemeRuntimeStyle(
        objectIconStyle(imageValue, {
          transportProbe: () => {
            transportInvocations += 1;
          },
        }),
      );

      expect(projection).toMatchObject({
        kind: "projected",
        styleProjection: {
          providerLayers: [
            {
              id: "object-image-layer",
              imageReferences: [{ property: "icon-image", kind: "dynamic" }],
            },
          ],
        },
      });
      expect(transportInvocations).toBe(0);
      expect(JSON.stringify(projection)).not.toContain(
        "private-object-selector",
      );
      expect(JSON.stringify(projection)).not.toContain("private-object-image");

      if (projection.kind !== "projected") return;

      const mapping = mapMentorDemoRuntimeStyleTheme({
        styleProjection: projection.styleProjection,
        vectorSourceCapabilities: [completeCapability()],
      });

      expect(mapping).toMatchObject({
        kind: "mapped",
        providerLayerSuppressions: [
          {
            layerId: "object-image-layer",
            phase: "suppress-before-registry",
            visibility: "none",
          },
        ],
      });
      expect(JSON.stringify(mapping)).not.toContain("private-object-selector");
      expect(JSON.stringify(mapping)).not.toContain("private-object-image");
    },
  );

  it("does not require url or tiles on runtime-normalized vector sources", () => {
    const result = projectMapThemeRuntimeStyle(providerStyle());

    expect(result).toMatchObject({ kind: "projected" });
    expect(JSON.stringify(result)).not.toContain("url");
    expect(JSON.stringify(result)).not.toContain("tiles");
  });

  it.each([63, 64] as const)("accepts %s own root keys", (keyCount) => {
    const extra = Object.fromEntries(
      Array.from({ length: keyCount - 3 }, (_, index) => [
        `ignored-${index}`,
        index,
      ]),
    );

    expect(projectMapThemeRuntimeStyle(backgroundStyle(extra))).toMatchObject({
      kind: "projected",
    });
  });

  it("rejects 65 own root keys and counts ignored keys", () => {
    const extra = Object.fromEntries(
      Array.from({ length: 62 }, (_, index) => [`ignored-${index}`, index]),
    );

    expect(projectMapThemeRuntimeStyle(backgroundStyle(extra))).toEqual({
      kind: "rejected",
      reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
    });
  });

  it.each([63, 64, 65] as const)("enforces the source ceiling at %s", (count) => {
    const sources = Object.fromEntries(
      Array.from({ length: count }, (_, index) => [
        `source-${index}`,
        { type: "vector" },
      ]),
    );
    const result = projectMapThemeRuntimeStyle({
      version: 8,
      sources,
      layers: [],
    });

    expect(result).toMatchObject(
      count <= 64
        ? { kind: "projected" }
        : {
            kind: "rejected",
            reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
          },
    );
  });

  it.each([511, 512, 513] as const)("enforces the layer ceiling at %s", (count) => {
    const result = projectMapThemeRuntimeStyle({
      version: 8,
      sources: {},
      layers: Array.from({ length: count }, (_, index) => ({
        id: `background-${index}`,
        type: "background",
      })),
    });

    expect(result).toMatchObject(
      count <= 512
        ? { kind: "projected" }
        : {
            kind: "rejected",
            reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
          },
    );
  });

  it.each([511, 512, 513] as const)(
    "enforces the selected expression array ceiling at %s",
    (count) => {
      const result = projectMapThemeRuntimeStyle(
        imageExpressionStyle(Array.from({ length: count }, () => "x")),
      );

      expect(result).toMatchObject(
        count <= 512
          ? { kind: "projected" }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it.each([511, 512, 513] as const)(
    "enforces the selected array ceiling inside an object-shaped icon-image at %s",
    (count) => {
      const result = projectMapThemeRuntimeStyle(
        objectIconStyle({
          stops: Array.from({ length: count }, () => "x"),
        }),
      );

      expect(result).toMatchObject(
        count <= 512
          ? { kind: "projected" }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it.each([11, 12, 13] as const)("enforces selected depth at %s nested arrays", (depth) => {
    const result = projectMapThemeRuntimeStyle(
      imageExpressionStyle(nestedExpression(depth)),
    );

    expect(result).toMatchObject(
      depth <= 12
        ? { kind: "projected" }
        : {
            kind: "rejected",
            reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
          },
    );
  });

  it.each([11, 12, 13] as const)(
    "enforces selected depth at %s nested object values",
    (depth) => {
      const result = projectMapThemeRuntimeStyle(
        objectIconStyle(nestedObjectExpression(depth)),
      );

      expect(result).toMatchObject(
        depth <= 12
          ? { kind: "projected" }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it.each([63, 64, 65] as const)(
    "enforces the own-key ceiling for an object-shaped icon-image at %s",
    (count) => {
      const imageValue = Object.fromEntries(
        Array.from({ length: count }, (_, index) => [`key-${index}`, true]),
      );
      const result = projectMapThemeRuntimeStyle(objectIconStyle(imageValue));

      expect(result).toMatchObject(
        count <= 64
          ? { kind: "projected" }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it.each([
    [32_767, "projected"],
    [32_768, "projected"],
    [32_769, "rejected"],
  ] as const)("enforces exact selected-node total %s", (total, kind) => {
    const selectedExpressionNodes = total - 454;
    const result = projectMapThemeRuntimeStyle(
      nodeBoundaryStyle(selectedExpressionNodes),
    );

    expect(result.kind).toBe(kind);
    if (kind === "rejected") {
      expect(result).toMatchObject({
        reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
      });
    }
  });

  it.each([
    [32_767, "projected"],
    [32_768, "projected"],
    [32_769, "rejected"],
  ] as const)(
    "enforces exact selected-node total %s with object-shaped icon-images",
    (total, kind) => {
      const result = projectMapThemeRuntimeStyle(
        objectImageNodeBoundaryStyle(total),
      );

      expect(result.kind).toBe(kind);
      if (kind === "rejected") {
        expect(result).toMatchObject({
          reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
        });
      }
    },
  );

  it.each([
    ["가".repeat(341), "projected"],
    [`a${"가".repeat(341)}`, "projected"],
    [`aa${"가".repeat(341)}`, "rejected"],
  ] as const)("enforces key UTF-8 bytes for a %s-byte key", (key, kind) => {
    expect(utf8Bytes(key)).toBe(
      kind === "rejected" ? 1_025 : key.startsWith("a") ? 1_024 : 1_023,
    );
    const result = projectMapThemeRuntimeStyle(backgroundStyle({ [key]: 1 }));

    expect(result.kind).toBe(kind);
  });

  it.each([
    ["가".repeat(341), "projected"],
    [`a${"가".repeat(341)}`, "projected"],
    [`aa${"가".repeat(341)}`, "rejected"],
  ] as const)(
    "enforces value UTF-8 bytes inside an object-shaped icon-image at %s bytes",
    (value, kind) => {
      expect(utf8Bytes(value)).toBe(
        kind === "rejected" ? 1_025 : value.startsWith("a") ? 1_024 : 1_023,
      );
      const result = projectMapThemeRuntimeStyle(
        objectIconStyle({ default: value }),
      );

      expect(result.kind).toBe(kind);
      if (kind === "rejected") {
        expect(result).toMatchObject({
          reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
        });
      }
    },
  );

  it.each([
    [1_048_575, "projected"],
    [1_048_576, "projected"],
    [1_048_577, "rejected"],
  ] as const)("enforces exact aggregate string bytes %s", (bytes, kind) => {
    const result = projectMapThemeRuntimeStyle(
      aggregateStringBoundaryStyle(bytes),
    );

    expect(result.kind).toBe(kind);
    if (kind === "rejected") {
      expect(result).toMatchObject({
        reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
      });
    }
  });

  it("rejects selected and ignored accessors without invoking them", () => {
    let calls = 0;
    const ignoredAccessor = backgroundStyle();
    Object.defineProperty(ignoredAccessor, "metadata", {
      enumerable: true,
      get() {
        calls += 1;
        return "private";
      },
    });
    const selectedAccessor = backgroundStyle();
    Object.defineProperty(selectedAccessor, "version", {
      enumerable: true,
      get() {
        calls += 1;
        return 8;
      },
    });

    expect(projectMapThemeRuntimeStyle(ignoredAccessor)).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
    expect(projectMapThemeRuntimeStyle(selectedAccessor)).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
    expect(calls).toBe(0);
  });

  it("rejects symbols, holes, non-plain selected values, invalid numbers and selected cycles", () => {
    const symbol = backgroundStyle({ [Symbol("unsafe")]: true });
    const holes = backgroundStyle();
    holes.layers = new Array(1);
    const selectedCycle: unknown[] = [];
    selectedCycle.push(selectedCycle);

    for (const value of [
      symbol,
      holes,
      { version: 8, sources: new Date(), layers: [] },
      {
        version: 8,
        sources: {},
        layers: [{ id: "bad", type: "background", minzoom: Number.NaN }],
      },
      imageExpressionStyle(selectedCycle),
    ]) {
      expect(projectMapThemeRuntimeStyle(value)).toMatchObject({
        kind: "rejected",
        reason: "STYLE_PROJECTION_INVALID",
      });
    }
  });

  it("rejects hostile object-shaped icon-images without invoking accessors", () => {
    class SdkLikeImageValue {
      readonly kind = "private-sdk-image";
    }

    let accessorInvocations = 0;
    const accessorValue = {};
    Object.defineProperty(accessorValue, "stops", {
      enumerable: true,
      get() {
        accessorInvocations += 1;
        return [];
      },
    });
    const symbolValue = { [Symbol("private-image")]: "private" };
    const cycle: Record<string, unknown> = {};
    cycle.self = cycle;

    for (const imageValue of [
      null,
      new Date(),
      new Map([["private", "image"]]),
      new SdkLikeImageValue(),
      accessorValue,
      symbolValue,
      cycle,
      { default: Number.NaN },
    ]) {
      expect(
        projectMapThemeRuntimeStyle(objectIconStyle(imageValue)),
      ).toMatchObject({
        kind: "rejected",
        reason: "STYLE_PROJECTION_INVALID",
      });
    }

    expect(accessorInvocations).toBe(0);
  });

  it("inspects a selected object-shaped icon-image own-key set exactly once", () => {
    let ownKeysInvocations = 0;
    const imageValue = new Proxy(
      {
        type: "identity",
        property: "private-object-selector",
      },
      {
        ownKeys(target) {
          ownKeysInvocations += 1;
          return Reflect.ownKeys(target);
        },
      },
    );

    expect(
      projectMapThemeRuntimeStyle(objectIconStyle(imageValue)),
    ).toMatchObject({ kind: "projected" });
    expect(ownKeysInvocations).toBe(1);
  });

  it("does not traverse huge, cyclic or non-plain ignored data values", () => {
    const cycle: Record<string, unknown> = {};
    cycle.self = cycle;
    const result = projectMapThemeRuntimeStyle(
      backgroundStyle({
        ignoredCycle: cycle,
        ignoredHuge: Array.from({ length: 100_000 }, () => ({ value: 1 })),
        ignoredNonPlain: new Date(),
      }),
    );

    expect(result).toMatchObject({ kind: "projected" });
  });

  it("calls Reflect.ownKeys exactly once for every inspected envelope object", () => {
    const ownKeysCalls = new Map<string, number>();
    const tracked = <T extends object>(name: string, value: T): T =>
      new Proxy(value, {
        ownKeys(target) {
          ownKeysCalls.set(name, (ownKeysCalls.get(name) ?? 0) + 1);
          return Reflect.ownKeys(target);
        },
      });
    const layout = tracked("layout", { "icon-image": "safe" });
    const paint = tracked("paint", { "line-pattern": "safe" });
    const source = tracked("source", { type: "vector", ignored: cycleValue() });
    const sources = tracked("sources", { [PRIMARY_SOURCE]: source });
    const layer = tracked("layer", {
      id: "tracked-layer",
      type: "line",
      source: PRIMARY_SOURCE,
      "source-layer": "road",
      layout,
      paint,
    });
    const root = tracked("root", { version: 8, sources, layers: [layer] });

    expect(projectMapThemeRuntimeStyle(root)).toMatchObject({
      kind: "projected",
    });
    expect(Object.fromEntries(ownKeysCalls)).toEqual({
      root: 1,
      sources: 1,
      source: 1,
      layer: 1,
      layout: 1,
      paint: 1,
    });
  });

  it("accepts null-prototype provider envelopes", () => {
    const layout = Object.assign(Object.create(null), {
      "icon-image": "safe-image",
    });
    const paint = Object.assign(Object.create(null), {
      "line-pattern": ["get", "synthetic-token"],
    });
    const source = Object.assign(Object.create(null), { type: "vector" });
    const sources = Object.assign(Object.create(null), {
      [PRIMARY_SOURCE]: source,
    });
    const layer = Object.assign(Object.create(null), {
      id: "null-prototype-layer",
      type: "line",
      source: PRIMARY_SOURCE,
      "source-layer": "road",
      layout,
      paint,
    });
    const root = Object.assign(Object.create(null), {
      version: 8,
      sources,
      layers: [layer],
    });

    expect(projectMapThemeRuntimeStyle(root)).toMatchObject({
      kind: "projected",
    });
  });
});

function cycleValue() {
  const value: Record<string, unknown> = {};
  value.self = value;
  return value;
}

describe("runtime style capability mapping", () => {
  it.each([63, 64, 65] as const)(
    "enforces the capability-entry ceiling at %s",
    (count) => {
      const vectorSources = Array.from({ length: count }, (_, index) => ({
        sourceId: `source-${index}`,
        sourceType: "vector" as const,
      }));
      const vectorSourceCapabilities = vectorSources.map(({ sourceId }) => ({
        sourceId,
        sourceType: "vector" as const,
        status: "UNAVAILABLE" as const,
        sourceLayers: [] as const,
      }));
      const result = mapMentorDemoRuntimeStyleTheme({
        styleProjection: {
          version: 8,
          vectorSources,
          providerLayers: [],
        },
        vectorSourceCapabilities,
      });

      expect(result).toMatchObject(
        count <= 64
          ? {
              kind: "rejected",
              reason: "SOURCE_CAPABILITY_MISSING",
            }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it("selects the one eligible source and binds railway and subway separately", () => {
    const input = projectedInput();
    const before = cloneJson(input);
    const candidateBefore = cloneJson(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
    );
    const result = mapMentorDemoRuntimeStyleTheme(input);

    expect(input).toEqual(before);
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE).toEqual(candidateBefore);
    expect(result.kind).toBe("mapped");

    if (result.kind !== "mapped") return;

    expect(result.semanticSourceRecipes).toEqual({
      railway: { sourceId: PRIMARY_SOURCE, sourceLayer: "railway" },
      subway: { sourceId: PRIMARY_SOURCE, sourceLayer: "subway" },
    });
    expect(result.semanticSourceRecipes.subway).not.toHaveProperty("filter");
    expect(result.railwayPresentation).toEqual({
      revision: "pp159-railway-subway-route-bridge-v1",
      sourceId: PRIMARY_SOURCE,
      sourceLayer: "railway",
      geometry: "line",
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
      visualRecipeRole: "subway-route",
      order: "before-subway",
    });
    expect(result.railwayPresentation.sourceId).toBe(
      result.semanticSourceRecipes.railway.sourceId,
    );
    expect(result.railwayPresentation.sourceId).toBe(
      result.semanticSourceRecipes.subway.sourceId,
    );
    expect(result.railwayPresentation.sourceLayer).not.toBe(
      result.semanticSourceRecipes.subway.sourceLayer,
    );
    const canonicalRailwayRule = PINPOP_V3_PLANET_V4_SEMANTIC_RULES.find(
      (rule) =>
        rule.semanticRole === "public-transit-line" &&
        rule.sourceLayers.length === 1 &&
        rule.sourceLayers[0] === "railway",
    );
    expect(canonicalRailwayRule).toBeDefined();
    expect(result.railwayPresentation.acceptedClasses).toEqual(
      canonicalRailwayRule?.acceptedClasses,
    );
    expect(Object.keys(result.railwayPresentation).sort()).toEqual([
      "acceptedClasses",
      "geometry",
      "order",
      "revision",
      "sourceId",
      "sourceLayer",
      "visualRecipeRole",
    ]);
    expect(result.operations).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          kind: "theme-recipe",
          semanticRole: "subway-route",
          sourceId: PRIMARY_SOURCE,
          matchedSourceLayers: ["subway"],
        }),
      ]),
    );
    expect(
      input.styleProjection.providerLayers.some(
        (layer) => layer.sourceLayer === "subway",
      ),
    ).toBe(false);
    expect(result.imageRegistryPreflight).toMatchObject({
      required: true,
      phase: "before-registration",
    });
    expect(result.imageRegistryPreflight.activeImageIds).toHaveLength(7);
    expect(result.imageRegistryPreflight.activeImageIds).toEqual([
      "pinpop-theme-honey-ground-t5-v1",
      "pinpop-theme-honey-water-t5-v1",
      "pinpop-v3-road-walkway-biscuit-01",
      "pinpop-v3-road-carriageway-honey-clay-01",
      "pinpop-v3-public-transit-subway-track-01",
      "pinpop-theme-subway-station-acorn-gateway-s3-v1",
      "pinpop-theme-favorite-acorn-painted-v3",
    ]);
    expect(result.candidateIdentity).toMatchObject({
      candidateId: "pinpop-honey-garden-t5-r3-s3-v8",
      revision: "mentor-demo-user-approved-theme-v8",
      manifestRevision: "pinpop-honey-garden-assets-v2",
      manifestDigest:
        "5186f27892e728c4c23ee63468a855eebcefa1bbf59c9173e14ac6a8da722fed",
      previewHarnessRevision: "map-theme-preview-v9",
    });
    expect(result.providerLayerSuppressions).toHaveLength(
      input.styleProjection.providerLayers.length,
    );
    expect(
      result.providerLayerSuppressions.every(
        (entry) => entry.phase === "suppress-before-registry",
      ),
    ).toBe(true);
    expect(JSON.stringify(result)).not.toContain("private-expression-token");
    expect(Object.isFrozen(result)).toBe(true);
    expect(Object.isFrozen(result.operations)).toBe(true);
    expect(Object.isFrozen(result.semanticSourceRecipes.railway)).toBe(true);
    expect(Object.isFrozen(result.railwayPresentation)).toBe(true);
    expect(Object.isFrozen(result.railwayPresentation.acceptedClasses)).toBe(
      true,
    );
  });

  it("maps the additive urban-railway successor from the exact six capabilities without a Planet railway binding", () => {
    const input = projectedInput(providerStyle({ includeAuxiliary: false }), [
      completeCapability(PRIMARY_SOURCE, [
        ...MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
        "pathway",
      ]),
    ]);
    const before = cloneJson(input);
    const candidateBefore = cloneJson(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
    );
    const legacyResult = mapMentorDemoRuntimeStyleTheme(input);
    const result = mapMentorDemoUrbanRailwayRuntimeStyleTheme(input);

    expect(legacyResult).toMatchObject({
      kind: "rejected",
      reason: "REQUIRED_SOURCE_LAYER_MISSING",
    });
    expect(input).toEqual(before);
    expect(MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE).toEqual(candidateBefore);
    expect(result.kind).toBe("mapped");

    if (result.kind !== "mapped") return;

    expect(result.semanticSourceRecipes).toEqual({
      subway: { sourceId: PRIMARY_SOURCE, sourceLayer: "subway" },
    });
    expect(result.semanticSourceRecipes).not.toHaveProperty("railway");
    expect(result).not.toHaveProperty("railwayPresentation");
    expect(result.urbanRailwayPresentation).toBe(
      MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2,
    );
    expect(result.urbanRailwayPresentation).toMatchObject({
      revision: "kr-capital-urban-railway-route-relation-v2",
      geometry: "line",
      visualRecipeRole: "subway-route",
      order: "before-subway",
      source: {
        id: "pinpop-urban-railway-routes-v2",
        type: "geojson",
      },
    });
    expect(
      result.operations.some(
        (operation) =>
          operation.kind === "theme-recipe" &&
          operation.matchedSourceLayers.includes("railway"),
      ),
    ).toBe(false);
    expect(
      new Set(
        result.urbanRailwayPresentation.routes.map((route) => route.colour),
      ).size,
    ).toBe(11);
    expect(
      result.urbanRailwayPresentation.routes.map((route) => route.colour),
    ).not.toContain("#159BC6");
    expect(Object.isFrozen(result)).toBe(true);
    expect(Object.isFrozen(result.semanticSourceRecipes)).toBe(true);
    expect(Object.isFrozen(result.urbanRailwayPresentation)).toBe(true);
    expect(Object.isFrozen(result.urbanRailwayPresentation.routes)).toBe(true);
    expect(Object.isFrozen(result.urbanRailwayPresentation.source.data)).toBe(
      true,
    );
  });

  it.each(MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS)(
    "fails the urban-railway successor closed when required capability %s is omitted",
    (omitted) => {
      const sourceLayers =
        MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS.filter(
          (entry) => entry !== omitted,
        );
      const result = mapMentorDemoUrbanRailwayRuntimeStyleTheme(
        projectedInput(providerStyle({ includeAuxiliary: false }), [
          completeCapability(PRIMARY_SOURCE, sourceLayers),
        ]),
      );

      expect(result).toEqual({
        kind: "rejected",
        reason: "REQUIRED_SOURCE_LAYER_MISSING",
        fallback: "local",
        primitiveFavoriteFallback: "legacy-platform-primitive",
      });
    },
  );

  it("preserves rejection shape and ambiguity behavior in the urban-railway successor", () => {
    expect(mapMentorDemoUrbanRailwayRuntimeStyleTheme(null)).toEqual(
      mapMentorDemoRuntimeStyleTheme(null),
    );

    const ambiguous = mapMentorDemoUrbanRailwayRuntimeStyleTheme(
      projectedInput(providerStyle(), [
        completeCapability(
          PRIMARY_SOURCE,
          MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
        ),
        completeCapability(
          AUXILIARY_SOURCE,
          MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
        ),
      ]),
    );

    expect(ambiguous).toEqual({
      kind: "rejected",
      reason: "SOURCE_CAPABILITY_AMBIGUOUS",
      fallback: "local",
      primitiveFavoriteFallback: "legacy-platform-primitive",
    });
  });

  it.each([
    ["RUNTIME_METADATA", runtimeProvenance()],
    ["APPROVED_SCHEMA", schemaProvenance()],
  ] as const)("accepts the exact %s provenance tuple", (_kind, provenance) => {
    const result = mapMentorDemoRuntimeStyleTheme(
      projectedInput(providerStyle({ includeAuxiliary: false }), [
        completeCapability(PRIMARY_SOURCE, undefined, provenance),
      ]),
    );

    expect(result).toMatchObject({ kind: "mapped" });
  });

  it.each(MAP_THEME_REQUIRED_SOURCE_LAYERS)(
    "fails closed when required capability %s is omitted",
    (omitted) => {
      const sourceLayers = MAP_THEME_REQUIRED_SOURCE_LAYERS.filter(
        (entry) => entry !== omitted,
      );
      const result = mapMentorDemoRuntimeStyleTheme(
        projectedInput(providerStyle({ includeAuxiliary: false }), [
          completeCapability(PRIMARY_SOURCE, sourceLayers),
        ]),
      );

      expect(result).toMatchObject({
        kind: "rejected",
        reason: "REQUIRED_SOURCE_LAYER_MISSING",
      });
    },
  );

  it("ignores unavailable and complete-but-ineligible auxiliary sources", () => {
    const waterwayMissing = MAP_THEME_REQUIRED_SOURCE_LAYERS.filter(
      (entry) => entry !== "waterway",
    );
    const input = projectedInput(providerStyle(), [
      completeCapability(),
      completeCapability(AUXILIARY_SOURCE, waterwayMissing),
    ]);

    expect(mapMentorDemoRuntimeStyleTheme(input)).toMatchObject({
      kind: "mapped",
      semanticSourceRecipes: {
        railway: { sourceId: PRIMARY_SOURCE },
      },
    });

    expect(
      mapMentorDemoRuntimeStyleTheme(
        projectedInput(providerStyle(), [
          completeCapability(),
          unavailableCapability(),
        ]),
      ),
    ).toMatchObject({ kind: "mapped" });
  });

  it("keeps pathway optional while preserving the required road recipe", () => {
    const withoutPathway = mapMentorDemoRuntimeStyleTheme(
      projectedInput(providerStyle({ includeAuxiliary: false }), [
        completeCapability(PRIMARY_SOURCE, MAP_THEME_REQUIRED_SOURCE_LAYERS),
      ]),
    );
    const withPathway = mapMentorDemoRuntimeStyleTheme(
      projectedInput(providerStyle({ includeAuxiliary: false }), [
        completeCapability(),
      ]),
    );

    expect(withoutPathway).toMatchObject({ kind: "mapped" });
    expect(withPathway).toMatchObject({ kind: "mapped" });

    if (withoutPathway.kind !== "mapped" || withPathway.kind !== "mapped") {
      return;
    }

    const withoutRoad = withoutPathway.operations.find(
      (operation) =>
        operation.kind === "theme-recipe" &&
        operation.semanticRole === "road-network",
    );
    const withRoad = withPathway.operations.find(
      (operation) =>
        operation.kind === "theme-recipe" &&
        operation.semanticRole === "road-network",
    );

    expect(withoutRoad).toMatchObject({ matchedSourceLayers: ["road"] });
    expect(withRoad).toMatchObject({
      matchedSourceLayers: ["road", "pathway"],
    });
  });

  it.each([
    [
      "no complete capability",
      [unavailableCapability(PRIMARY_SOURCE)],
      "SOURCE_CAPABILITY_MISSING",
    ],
    [
      "no eligible capability",
      [completeCapability(PRIMARY_SOURCE, ["water"])],
      "REQUIRED_SOURCE_LAYER_MISSING",
    ],
  ] as const)("returns the closed reason for %s", (_name, capabilities, reason) => {
    const result = mapMentorDemoRuntimeStyleTheme(
      projectedInput(providerStyle({ includeAuxiliary: false }), capabilities),
    );

    expect(result).toMatchObject({ kind: "rejected", reason });
    expect(Object.keys(result).sort()).toEqual([
      "fallback",
      "kind",
      "primitiveFavoriteFallback",
      "reason",
    ]);
  });

  it("rejects multiple eligible sources", () => {
    const result = mapMentorDemoRuntimeStyleTheme(
      projectedInput(providerStyle(), [
        completeCapability(),
        completeCapability(AUXILIARY_SOURCE),
      ]),
    );

    expect(result).toMatchObject({
      kind: "rejected",
      reason: "SOURCE_CAPABILITY_AMBIGUOUS",
    });
  });

  it("accepts dynamic references only when their whole layer has a suppression plan", () => {
    expect(mapMentorDemoRuntimeStyleTheme(projectedInput())).toMatchObject({
      kind: "mapped",
    });
    expect(
      mapMentorDemoRuntimeStyleTheme(
        projectedInput(
          {
            version: 8,
            sources: { [PRIMARY_SOURCE]: { type: "vector" } },
            layers: [
              {
                id: "tokenized-symbol-layer",
                type: "symbol",
                source: PRIMARY_SOURCE,
                "source-layer": "poi_station",
                layout: { "icon-image": "{synthetic-token}" },
              },
            ],
          },
          [completeCapability()],
        ),
      ),
    ).toMatchObject({ kind: "mapped" });

    const input = projectedInput();
    const forged: MapThemeRuntimeStyleInput = {
      ...input,
      styleProjection: {
        ...input.styleProjection,
        providerLayers: [
          {
            id: "unknown-layer",
            type: "future-unknown-type",
            imageReferences: [
              { property: "icon-image", kind: "dynamic" },
            ],
          },
        ],
      },
    };

    expect(mapMentorDemoRuntimeStyleTheme(forged)).toMatchObject({
      kind: "rejected",
      reason: "DYNAMIC_IMAGE_POLICY_VIOLATION",
    });
  });

  it("rejects a visible unknown layer with an object-shaped dynamic image reference", () => {
    const input = projectedInput(
      objectIconStyle(
        {
          type: "identity",
          property: "private-unknown-layer-selector",
        },
        {
          layerType: "future-unknown-type",
          bindSource: false,
          visibility: "visible",
        },
      ),
      [completeCapability()],
    );

    expect(input.styleProjection.providerLayers).toEqual([
      {
        id: "object-image-layer",
        type: "future-unknown-type",
        visibility: "visible",
        imageReferences: [{ property: "icon-image", kind: "dynamic" }],
      },
    ]);
    expect(mapMentorDemoRuntimeStyleTheme(input)).toMatchObject({
      kind: "rejected",
      reason: "DYNAMIC_IMAGE_POLICY_VIOLATION",
    });
  });

  it.each([
    "pinpop-theme-shadowed-provider-id",
    "pinpop-v3-road-provider-id",
    "pinpop-v3-public-transit-provider-id",
    MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.assetId,
  ])("rejects provider literal image collision %s", (literalId) => {
    const projection = projectMapThemeRuntimeStyle({
      version: 8,
      sources: { [PRIMARY_SOURCE]: { type: "vector" } },
      layers: [
        {
          id: "collision-layer",
          type: "symbol",
          source: PRIMARY_SOURCE,
          "source-layer": "poi_station",
          layout: { "icon-image": literalId },
        },
      ],
    });

    expect(projection.kind).toBe("projected");
    if (projection.kind !== "projected") return;

    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: projection.styleProjection,
        vectorSourceCapabilities: [completeCapability()],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE",
    });
  });

  it("rejects duplicate candidate image IDs and non-approved candidate drift", () => {
    const duplicate = {
      ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
      assets: [
        ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets,
        MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets[0]!,
      ],
    };
    const drift = {
      ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
      palette: {
        ...MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.palette,
        ink: "#000000",
      },
    };

    expect(mapMentorDemoRuntimeStyleTheme(projectedInput(), duplicate)).toMatchObject({
      kind: "rejected",
      reason: "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE",
    });
    expect(mapMentorDemoRuntimeStyleTheme(projectedInput(), drift)).toMatchObject({
      kind: "rejected",
      reason: "THEME_PLAN_FAILED",
    });
  });

  it.each([
    "wrong runtime revision",
    "wrong runtime SDK version",
    "wrong schema revision",
    "malformed schema provenance",
    "arbitrary provenance kind",
    "missing complete provenance",
    "provenance on unavailable",
    "non-empty unavailable layers",
    "empty complete layers",
    "duplicate source layer",
  ] as const)("rejects malformed capability contract: %s", (variant) => {
    const input = projectedInput(providerStyle({ includeAuxiliary: false }), [
      completeCapability(),
    ]) as unknown as {
      styleProjection: MapThemeStyleProjection;
      vectorSourceCapabilities: Record<string, unknown>[];
    };
    const capability = cloneJson(
      input.vectorSourceCapabilities[0]!,
    ) as Record<string, unknown>;

    if (variant === "wrong runtime revision") {
      (capability.provenance as Record<string, unknown>).adapterRevision =
        "arbitrary-revision";
    } else if (variant === "wrong runtime SDK version") {
      (capability.provenance as Record<string, unknown>).sdkVersion = "5.24.1";
    } else if (variant === "wrong schema revision") {
      capability.provenance = {
        ...schemaProvenance(),
        profileRevision: "arbitrary-revision",
      };
    } else if (variant === "malformed schema provenance") {
      const provenance = { ...schemaProvenance() } as Record<string, unknown>;
      delete provenance.provider;
      capability.provenance = provenance;
    } else if (variant === "arbitrary provenance kind") {
      capability.provenance = { kind: "PRIVATE_RUNTIME_CONTEXT" };
    } else if (variant === "missing complete provenance") {
      delete capability.provenance;
    } else if (variant === "provenance on unavailable") {
      capability.status = "UNAVAILABLE";
      capability.sourceLayers = [];
    } else if (variant === "non-empty unavailable layers") {
      capability.status = "UNAVAILABLE";
      capability.sourceLayers = ["water"];
      delete capability.provenance;
    } else if (variant === "empty complete layers") {
      capability.sourceLayers = [];
    } else {
      capability.sourceLayers = [
        ...MAP_THEME_REQUIRED_SOURCE_LAYERS,
        "water",
      ];
    }

    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: input.styleProjection,
        vectorSourceCapabilities: [capability],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
  });

  it("requires unique capabilities with an exact projected-vector-source join", () => {
    const singleSource = projectedInput(
      providerStyle({ includeAuxiliary: false }),
      [completeCapability()],
    );

    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: singleSource.styleProjection,
        vectorSourceCapabilities: [
          completeCapability(),
          completeCapability(),
        ],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: singleSource.styleProjection,
        vectorSourceCapabilities: [completeCapability("undeclared-source")],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: projectedInput().styleProjection,
        vectorSourceCapabilities: [completeCapability()],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
  });

  it("calls Reflect.ownKeys exactly once for capability and provenance envelopes", () => {
    const ownKeysCalls = new Map<string, number>();
    const tracked = <T extends object>(name: string, value: T): T =>
      new Proxy(value, {
        ownKeys(target) {
          ownKeysCalls.set(name, (ownKeysCalls.get(name) ?? 0) + 1);
          return Reflect.ownKeys(target);
        },
      });
    const provenance = tracked(
      "provenance",
      Object.assign(Object.create(null), runtimeProvenance()),
    );
    const capability = tracked(
      "capability",
      Object.assign(Object.create(null), {
        ...completeCapability(),
        provenance,
      }),
    );
    const vectorSource = tracked("vector-source", {
      sourceId: PRIMARY_SOURCE,
      sourceType: "vector",
    });
    const imageReference = tracked("image-reference", {
      property: "line-pattern",
      kind: "dynamic",
    });
    const providerLayer = tracked("provider-layer", {
      id: "tracked-provider-layer",
      type: "line",
      sourceId: PRIMARY_SOURCE,
      sourceLayer: "road",
      imageReferences: [imageReference],
    });
    const styleProjection = tracked("style-projection", {
      version: 8,
      vectorSources: [vectorSource],
      providerLayers: [providerLayer],
    });
    const input = tracked("input", {
      styleProjection,
      vectorSourceCapabilities: [capability],
    });

    expect(mapMentorDemoRuntimeStyleTheme(input)).toMatchObject({
      kind: "mapped",
    });
    expect(Object.fromEntries(ownKeysCalls)).toEqual({
      input: 1,
      "style-projection": 1,
      "vector-source": 1,
      "provider-layer": 1,
      "image-reference": 1,
      capability: 1,
      provenance: 1,
    });
  });

  it.each([511, 512, 513] as const)(
    "enforces capability source-layer ceiling at %s",
    (count) => {
      const sourceLayers = [
        ...MAP_THEME_REQUIRED_SOURCE_LAYERS,
        ...Array.from(
          { length: count - MAP_THEME_REQUIRED_SOURCE_LAYERS.length },
          (_, index) => `optional-${index}`,
        ),
      ];
      const result = mapMentorDemoRuntimeStyleTheme(
        projectedInput(providerStyle({ includeAuxiliary: false }), [
          completeCapability(PRIMARY_SOURCE, sourceLayers),
        ]),
      );

      expect(result).toMatchObject(
        count <= 512
          ? { kind: "mapped" }
          : {
              kind: "rejected",
              reason: "STYLE_PROJECTION_LIMIT_EXCEEDED",
            },
      );
    },
  );

  it("rejects ignored capability accessors and symbols without reading private context", () => {
    let calls = 0;
    const capability = completeCapability() as unknown as Record<
      string | symbol,
      unknown
    >;
    Object.defineProperty(capability, "privateContext", {
      configurable: true,
      enumerable: true,
      get() {
        calls += 1;
        return "raw-provider-context";
      },
    });

    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: projectedInput(
          providerStyle({ includeAuxiliary: false }),
          [completeCapability()],
        ).styleProjection,
        vectorSourceCapabilities: [capability],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
    expect(calls).toBe(0);

    delete capability.privateContext;
    capability[Symbol("private")] = "raw-provider-context";
    expect(
      mapMentorDemoRuntimeStyleTheme({
        styleProjection: projectedInput(
          providerStyle({ includeAuxiliary: false }),
          [completeCapability()],
        ).styleProjection,
        vectorSourceCapabilities: [capability],
      }),
    ).toMatchObject({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
    });
  });

  it("exposes only the closed low-cardinality rejection taxonomy", () => {
    expect(MAP_THEME_COMPATIBILITY_REASONS).toEqual([
      "STYLE_PROJECTION_INVALID",
      "STYLE_PROJECTION_LIMIT_EXCEEDED",
      "RUNTIME_SOURCE_UNSUPPORTED",
      "SOURCE_CAPABILITY_MISSING",
      "SOURCE_CAPABILITY_AMBIGUOUS",
      "REQUIRED_SOURCE_LAYER_MISSING",
      "DYNAMIC_IMAGE_POLICY_VIOLATION",
      "IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE",
      "THEME_PLAN_FAILED",
      "THEME_APPLICATION_FAILED",
    ]);

    const rejection = mapMentorDemoRuntimeStyleTheme({
      privateInputContext: "sensitive-marker",
      rawSdkError: new Error("private-sdk-context"),
    });

    expect(rejection).toEqual({
      kind: "rejected",
      reason: "STYLE_PROJECTION_INVALID",
      fallback: "local",
      primitiveFavoriteFallback: "legacy-platform-primitive",
    });
    expect(JSON.stringify(rejection)).not.toContain("private");
  });
});
