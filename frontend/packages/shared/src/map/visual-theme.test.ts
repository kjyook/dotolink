import { describe, expect, it } from "vitest";

import type { MapVisualThemePatchResult } from "./types";
import {
  PINPOP_PROVISIONAL_MAP_THEME,
  applyMapVisualTheme,
} from "./visual-theme";

function requirePatched(
  result: MapVisualThemePatchResult,
): Extract<MapVisualThemePatchResult, { readonly kind: "patched" }> {
  expect(result.kind).toBe("patched");

  if (result.kind !== "patched") {
    throw new Error("Expected a patched synthetic style.");
  }

  return result;
}

describe("shared provisional map visual theme", () => {
  it("fixes the exact provisional metadata, layer paint rules, and overlay roles", () => {
    expect(PINPOP_PROVISIONAL_MAP_THEME).toEqual({
      schemaVersion: 1,
      themeId: "pinpop-provisional-v1",
      maturity: "provisional",
      paintByLayerType: {
        background: {
          "background-color": "#FFF4D6",
        },
        fill: {
          "fill-color": "#B7F0D4",
          "fill-outline-color": "#6D28D9",
        },
        line: {
          "line-color": "#FF2D7A",
        },
        symbol: {
          "text-color": "#24123D",
          "text-halo-color": "#FFFFFF",
        },
      },
      overlay: {
        localCanvasBackground: "#FFF4D6",
        footprintFill: "#FFB000",
        footprintFillOpacity: 0.48,
        footprintOutline: "#6B2500",
        markerSurface: "#5B21B6",
        markerContent: "#FFFFFF",
        markerOutline: "#FFFFFF",
      },
    });
  });

  it("patches only the allowed properties in layer and property order", () => {
    const style = {
      version: 8,
      name: "repository synthetic visual theme contract",
      metadata: {
        origin: "repository-synthetic",
        nested: [{ retained: true }],
      },
      sources: {
        "synthetic-source": {
          type: "geojson",
          data: {
            type: "FeatureCollection",
            features: [],
          },
        },
      },
      layers: [
        {
          id: "synthetic-background",
          type: "background",
          paint: {
            "background-color": "#000000",
            "background-opacity": 0.75,
          },
        },
        {
          id: "synthetic-fill",
          type: "fill",
          source: "synthetic-source",
          "source-layer": "synthetic-fill-source",
          minzoom: 4,
          paint: {
            "fill-color": "#111111",
            "fill-opacity": 0.6,
          },
        },
        {
          id: "synthetic-line",
          type: "line",
          layout: {
            visibility: "visible",
          },
        },
        {
          id: "synthetic-symbol",
          type: "symbol",
          paint: {
            "text-color": "#222222",
            "text-opacity": 0.9,
          },
        },
        {
          id: "synthetic-circle",
          type: "circle",
          paint: null,
        },
      ],
    };
    const inputSnapshot = JSON.stringify(style);

    const result = requirePatched(
      applyMapVisualTheme(style, PINPOP_PROVISIONAL_MAP_THEME),
    );

    expect(result.operations).toEqual([
      {
        layerId: "synthetic-background",
        property: "background-color",
        value: "#FFF4D6",
      },
      {
        layerId: "synthetic-fill",
        property: "fill-color",
        value: "#B7F0D4",
      },
      {
        layerId: "synthetic-fill",
        property: "fill-outline-color",
        value: "#6D28D9",
      },
      {
        layerId: "synthetic-line",
        property: "line-color",
        value: "#FF2D7A",
      },
      {
        layerId: "synthetic-symbol",
        property: "text-color",
        value: "#24123D",
      },
      {
        layerId: "synthetic-symbol",
        property: "text-halo-color",
        value: "#FFFFFF",
      },
    ]);
    expect(result.patchedLayerCount).toBe(4);
    expect(result.style).toEqual({
      ...style,
      layers: [
        {
          ...style.layers[0],
          paint: {
            "background-color": "#FFF4D6",
            "background-opacity": 0.75,
          },
        },
        {
          ...style.layers[1],
          paint: {
            "fill-color": "#B7F0D4",
            "fill-opacity": 0.6,
            "fill-outline-color": "#6D28D9",
          },
        },
        {
          ...style.layers[2],
          paint: {
            "line-color": "#FF2D7A",
          },
        },
        {
          ...style.layers[3],
          paint: {
            "text-color": "#24123D",
            "text-opacity": 0.9,
            "text-halo-color": "#FFFFFF",
          },
        },
        style.layers[4],
      ],
    });
    expect(result.style.layers.map((layer) => layer.id)).toEqual(
      style.layers.map((layer) => layer.id),
    );
    expect(JSON.stringify(style)).toBe(inputSnapshot);
  });

  it("returns an independent deep clone without mutating the input", () => {
    const style = {
      version: 8,
      metadata: {
        flags: ["synthetic"],
      },
      layers: [
        {
          id: "synthetic-fill",
          type: "fill",
          paint: {
            "fill-translate": [1, 2],
          },
        },
      ],
    };

    const result = requirePatched(
      applyMapVisualTheme(style, PINPOP_PROVISIONAL_MAP_THEME),
    );
    const outputMetadata = result.style.metadata as {
      flags: string[];
    };

    expect(result.style).not.toBe(style);
    expect(result.style.layers).not.toBe(style.layers);
    expect(outputMetadata).not.toBe(style.metadata);
    expect(outputMetadata.flags).not.toBe(style.metadata.flags);

    outputMetadata.flags.push("output-only");

    expect(style.metadata.flags).toEqual(["synthetic"]);
    expect(result.style.metadata).toEqual({
      flags: ["synthetic", "output-only"],
    });
  });

  it("clones deeply nested JSON without consuming the JavaScript call stack", () => {
    const depth = 8_000;
    const nestedSource =
      '{"child":'.repeat(depth) + '{"leaf":true}' + "}".repeat(depth);
    const documentSource =
      '{"version":8,"metadata":' +
      nestedSource +
      ',"layers":[{"id":"synthetic-fill","type":"fill"}]}';
    const style = JSON.parse(documentSource) as Record<string, unknown>;

    expect(documentSource.length).toBeLessThan(5_242_880);

    const result = requirePatched(
      applyMapVisualTheme(style, PINPOP_PROVISIONAL_MAP_THEME),
    );
    let inputCursor = style.metadata;
    let outputCursor = result.style.metadata;
    let independentContainerCount = 0;

    for (let currentDepth = 0; currentDepth < depth; currentDepth += 1) {
      if (
        typeof inputCursor !== "object" ||
        inputCursor === null ||
        typeof outputCursor !== "object" ||
        outputCursor === null ||
        outputCursor === inputCursor
      ) {
        throw new Error(
          `Expected an independent cloned container at depth ${currentDepth}.`,
        );
      }

      independentContainerCount += 1;
      inputCursor = (inputCursor as Record<string, unknown>).child;
      outputCursor = (outputCursor as Record<string, unknown>).child;
    }

    expect(independentContainerCount).toBe(depth);
    expect(inputCursor).toEqual({ leaf: true });
    expect(outputCursor).toEqual({ leaf: true });
    expect(outputCursor).not.toBe(inputCursor);
    expect(result.style.layers[0]?.paint).toEqual({
      "fill-color": "#B7F0D4",
      "fill-outline-color": "#6D28D9",
    });
  });

  it.each([
    ["null", null],
    ["array top-level", []],
    ["missing version", { layers: [{ id: "synthetic", type: "fill" }] }],
    ["wrong version", { version: 7, layers: [{ id: "synthetic", type: "fill" }] }],
    ["missing layers", { version: 8 }],
    ["empty layers", { version: 8, layers: [] }],
    ["non-record layer", { version: 8, layers: [null] }],
    ["blank layer id", { version: 8, layers: [{ id: " ", type: "fill" }] }],
    ["non-string type", { version: 8, layers: [{ id: "synthetic", type: null }] }],
    [
      "null supported paint",
      {
        version: 8,
        layers: [{ id: "synthetic", type: "fill", paint: null }],
      },
    ],
    [
      "array supported paint",
      {
        version: 8,
        layers: [{ id: "synthetic", type: "line", paint: [] }],
      },
    ],
  ])("rejects invalid style structure: %s", (_label, style) => {
    expect(applyMapVisualTheme(style, PINPOP_PROVISIONAL_MAP_THEME)).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
    });
  });

  it("rejects atomically when a later supported layer has invalid paint", () => {
    const style = {
      version: 8,
      layers: [
        {
          id: "synthetic-valid-first",
          type: "background",
          paint: {
            "background-color": "#000000",
          },
        },
        {
          id: "synthetic-invalid-second",
          type: "fill",
          paint: "invalid",
        },
      ],
    };
    const inputSnapshot = JSON.stringify(style);

    const result = applyMapVisualTheme(
      style,
      PINPOP_PROVISIONAL_MAP_THEME,
    );

    expect(result).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
    });
    expect(Object.keys(result)).toEqual(["kind", "reason"]);
    expect(JSON.stringify(style)).toBe(inputSnapshot);
  });

  it("passes unsupported layer paint through but rejects styles with no patchable layer", () => {
    const result = applyMapVisualTheme(
      {
        version: 8,
        layers: [
          {
            id: "synthetic-circle",
            type: "circle",
            paint: null,
          },
          {
            id: "synthetic-heatmap",
            type: "heatmap",
            paint: ["repository", "synthetic"],
          },
        ],
      },
      PINPOP_PROVISIONAL_MAP_THEME,
    );

    expect(result).toEqual({
      kind: "rejected",
      reason: "NO_PATCHABLE_LAYERS",
    });
    expect(Object.keys(result)).toEqual(["kind", "reason"]);
  });

  it("preserves dangerous own keys as inert data without prototype pollution", () => {
    const style = JSON.parse(`{
      "version": 8,
      "__proto__": {"pp53RootPolluted": true},
      "constructor": {"prototype": {"pp53ConstructorPolluted": true}},
      "prototype": {"pp53PrototypePayload": true},
      "layers": [{
        "id": "synthetic-fill",
        "type": "fill",
        "paint": {
          "__proto__": {"pp53PaintPolluted": true},
          "constructor": {"prototype": {"pp53NestedPolluted": true}},
          "prototype": {"retained": true},
          "fill-opacity": 0.5
        }
      }]
    }`) as unknown;
    const unrelatedPrototype = { retained: "unchanged" };
    const unrelatedObject = Object.create(unrelatedPrototype) as object;

    const result = requirePatched(
      applyMapVisualTheme(style, PINPOP_PROVISIONAL_MAP_THEME),
    );
    const outputRecord = result.style as unknown as Record<string, unknown>;
    const outputPaint = result.style.layers[0]?.paint as Record<
      string,
      unknown
    >;

    expect(Object.prototype).not.toHaveProperty("pp53RootPolluted");
    expect(Object.prototype).not.toHaveProperty("pp53ConstructorPolluted");
    expect(Object.prototype).not.toHaveProperty("pp53PaintPolluted");
    expect(Object.prototype).not.toHaveProperty("pp53NestedPolluted");
    expect(Object.getPrototypeOf(unrelatedObject)).toBe(unrelatedPrototype);
    expect(Object.getPrototypeOf(result.style)).toBe(Object.prototype);
    expect(
      Object.getOwnPropertyDescriptor(outputRecord, "__proto__")?.value,
    ).toEqual({
      pp53RootPolluted: true,
    });
    expect(
      Object.getOwnPropertyDescriptor(outputPaint, "__proto__")?.value,
    ).toEqual({
      pp53PaintPolluted: true,
    });
    expect(outputRecord.constructor).toEqual({
      prototype: {
        pp53ConstructorPolluted: true,
      },
    });
    expect(outputRecord.prototype).toEqual({
      pp53PrototypePayload: true,
    });
    expect(outputPaint.constructor).toEqual({
      prototype: {
        pp53NestedPolluted: true,
      },
    });
    expect(outputPaint.prototype).toEqual({
      retained: true,
    });
    expect(outputPaint["fill-color"]).toBe("#B7F0D4");
    expect(outputPaint["fill-outline-color"]).toBe("#6D28D9");
  });

  it("rejects enumerable accessors without invoking them", () => {
    let getterCallCount = 0;
    const layer: Record<string, unknown> = {
      type: "fill",
    };

    Object.defineProperty(layer, "id", {
      enumerable: true,
      get() {
        getterCallCount += 1;
        return "synthetic-accessor";
      },
    });

    expect(
      applyMapVisualTheme(
        {
          version: 8,
          layers: [layer],
        },
        PINPOP_PROVISIONAL_MAP_THEME,
      ),
    ).toEqual({
      kind: "rejected",
      reason: "INVALID_STYLE_DOCUMENT",
    });
    expect(getterCallCount).toBe(0);
  });
});
