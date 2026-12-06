import { describe, expect, it } from "vitest";

import {
  LOCAL_MAP_STYLE,
  MAP_RENDER_SCENARIOS,
  MAP_SEMANTIC_STYLE,
  SEOUL_MAP_VIEWPORT,
} from "./style";
import { PINPOP_PROVISIONAL_MAP_THEME } from "./visual-theme";

describe("shared local map style", () => {
  it("provides a source-less Style Specification v8 document", () => {
    expect(LOCAL_MAP_STYLE.version).toBe(8);
    expect(LOCAL_MAP_STYLE.sources).toEqual({});
    expect(LOCAL_MAP_STYLE.layers).toEqual([
      {
        id: "pinpop-local-background",
        type: "background",
        paint: {
          "background-color": MAP_SEMANTIC_STYLE.localCanvasBackground,
        },
      },
    ]);

    const serializedStyle = JSON.stringify(LOCAL_MAP_STYLE);

    expect(serializedStyle).not.toMatch(/https?:\/\//i);
    expect(serializedStyle).not.toMatch(/"(?:url|sprite|glyphs|tiles)"\s*:/i);
  });

  it("fixes the shared semantic colors and non-rotated Seoul viewport", () => {
    expect(MAP_SEMANTIC_STYLE).toEqual({
      localCanvasBackground: "#FFF4D6",
      selectedFootprintFill: "rgba(255, 176, 0, 0.48)",
      selectedFootprintOutline: "#6B2500",
      fallbackMarker: "#5B21B6",
    });
    expect(MAP_SEMANTIC_STYLE.localCanvasBackground).toBe(
      PINPOP_PROVISIONAL_MAP_THEME.overlay.localCanvasBackground,
    );
    expect(MAP_SEMANTIC_STYLE.selectedFootprintOutline).toBe(
      PINPOP_PROVISIONAL_MAP_THEME.overlay.footprintOutline,
    );
    expect(MAP_SEMANTIC_STYLE.fallbackMarker).toBe(
      PINPOP_PROVISIONAL_MAP_THEME.overlay.markerSurface,
    );
    expect(SEOUL_MAP_VIEWPORT).toEqual({
      center: [126.9784, 37.5665],
      zoom: 16,
      bearing: 0,
      pitch: 0,
    });
  });

  it("exports every deterministic local render scenario", () => {
    expect(MAP_RENDER_SCENARIOS).toEqual([
      "ready",
      "loading",
      "empty",
      "error",
      "retry",
      "geometry-missing",
      "anchor-missing",
    ]);
  });
});
