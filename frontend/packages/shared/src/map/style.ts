import type {
  LocalMapStyleDocument,
  MapRenderScenario,
  MapSemanticStyle,
  MapViewport,
} from "./types";
import { PINPOP_PROVISIONAL_MAP_THEME } from "./visual-theme";

export const SEOUL_MAP_VIEWPORT: MapViewport = {
  center: [126.9784, 37.5665],
  zoom: 16,
  bearing: 0,
  pitch: 0,
};

function toRgba(hexColor: string, opacity: number): string {
  const channels = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(
    hexColor,
  );

  if (channels === null) {
    throw new TypeError("Map overlay color must use six-digit hex notation.");
  }

  const red = Number.parseInt(channels[1] ?? "", 16);
  const green = Number.parseInt(channels[2] ?? "", 16);
  const blue = Number.parseInt(channels[3] ?? "", 16);

  return `rgba(${red}, ${green}, ${blue}, ${opacity})`;
}

const PROVISIONAL_OVERLAY = PINPOP_PROVISIONAL_MAP_THEME.overlay;

/**
 * @deprecated Consume `PINPOP_PROVISIONAL_MAP_THEME.overlay` directly in new
 * Web and Native visual bindings.
 */
export const MAP_SEMANTIC_STYLE = {
  localCanvasBackground: PROVISIONAL_OVERLAY.localCanvasBackground,
  selectedFootprintFill: toRgba(
    PROVISIONAL_OVERLAY.footprintFill,
    PROVISIONAL_OVERLAY.footprintFillOpacity,
  ),
  selectedFootprintOutline: PROVISIONAL_OVERLAY.footprintOutline,
  fallbackMarker: PROVISIONAL_OVERLAY.markerSurface,
} as const satisfies MapSemanticStyle;

export const LOCAL_MAP_STYLE: LocalMapStyleDocument = {
  version: 8,
  sources: {},
  layers: [
    {
      id: "pinpop-local-background",
      type: "background",
      paint: {
        "background-color": MAP_SEMANTIC_STYLE.localCanvasBackground,
      },
    },
  ],
};

export const MAP_RENDER_SCENARIOS: readonly MapRenderScenario[] = [
  "ready",
  "loading",
  "empty",
  "error",
  "retry",
  "geometry-missing",
  "anchor-missing",
];
