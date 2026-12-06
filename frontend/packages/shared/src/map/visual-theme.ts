import type {
  MapVisualStyleDocument,
  MapVisualTheme,
  MapVisualThemePaintOperation,
  MapVisualThemePatchResult,
} from "./types";

type JsonCloneResult =
  | { readonly kind: "cloned"; readonly value: unknown }
  | { readonly kind: "invalid" };

type JsonCloneNode =
  | { readonly kind: "primitive"; readonly value: unknown }
  | {
      readonly kind: "container";
      readonly source: object;
      readonly clone: unknown[] | Record<string, unknown>;
    }
  | { readonly kind: "invalid" };

type JsonCloneFrame = {
  readonly source: object;
  readonly clone: unknown[] | Record<string, unknown>;
  readonly keys: readonly string[];
  nextKeyIndex: number;
};

type OwnDataResult =
  | { readonly kind: "absent" }
  | { readonly kind: "data"; readonly value: unknown }
  | { readonly kind: "invalid" };

type ValidatedLayer = {
  readonly id: string;
  readonly type: string;
};

type PaintRule = readonly [
  property: MapVisualThemePaintOperation["property"],
  value: string,
];

const INVALID_CLONE: JsonCloneResult = { kind: "invalid" };

export const PINPOP_PROVISIONAL_MAP_THEME = {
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
} as const satisfies MapVisualTheme;

function isJsonRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function readOwnEnumerableData(
  record: object,
  key: string,
): OwnDataResult {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);

  if (descriptor === undefined || !descriptor.enumerable) {
    return { kind: "absent" };
  }

  if (!("value" in descriptor)) {
    return { kind: "invalid" };
  }

  return { kind: "data", value: descriptor.value };
}

function defineOwnData(record: object, key: string, value: unknown): void {
  Object.defineProperty(record, key, {
    value,
    enumerable: true,
    configurable: true,
    writable: true,
  });
}

function rejectInvalidStyle(): MapVisualThemePatchResult {
  return {
    kind: "rejected",
    reason: "INVALID_STYLE_DOCUMENT",
  };
}

function createJsonCloneNode(value: unknown): JsonCloneNode {
  if (
    value === null ||
    typeof value === "string" ||
    typeof value === "boolean"
  ) {
    return { kind: "primitive", value };
  }

  if (typeof value === "number") {
    return Number.isFinite(value)
      ? { kind: "primitive", value }
      : { kind: "invalid" };
  }

  if (typeof value !== "object") {
    return { kind: "invalid" };
  }

  const isArray = Array.isArray(value);

  if (!isArray && !isJsonRecord(value)) {
    return { kind: "invalid" };
  }

  return {
    kind: "container",
    source: value,
    clone: isArray ? new Array(value.length) : {},
  };
}

function cloneJsonValue(value: unknown): JsonCloneResult {
  const root = createJsonCloneNode(value);

  if (root.kind === "invalid") {
    return INVALID_CLONE;
  }

  if (root.kind === "primitive") {
    return { kind: "cloned", value: root.value };
  }

  const activeObjects = new Set<object>([root.source]);
  const frames: JsonCloneFrame[] = [
    {
      source: root.source,
      clone: root.clone,
      keys: Object.keys(root.source),
      nextKeyIndex: 0,
    },
  ];

  while (frames.length > 0) {
    const frame = frames[frames.length - 1];

    if (frame === undefined) {
      return INVALID_CLONE;
    }

    if (frame.nextKeyIndex >= frame.keys.length) {
      activeObjects.delete(frame.source);
      frames.pop();
      continue;
    }

    const key = frame.keys[frame.nextKeyIndex];
    frame.nextKeyIndex += 1;

    if (key === undefined) {
      return INVALID_CLONE;
    }

    const property = readOwnEnumerableData(frame.source, key);

    if (property.kind !== "data") {
      return INVALID_CLONE;
    }

    const clonedProperty = createJsonCloneNode(property.value);

    if (clonedProperty.kind === "invalid") {
      return INVALID_CLONE;
    }

    if (clonedProperty.kind === "primitive") {
      defineOwnData(frame.clone, key, clonedProperty.value);
      continue;
    }

    if (activeObjects.has(clonedProperty.source)) {
      return INVALID_CLONE;
    }

    defineOwnData(frame.clone, key, clonedProperty.clone);
    activeObjects.add(clonedProperty.source);
    frames.push({
      source: clonedProperty.source,
      clone: clonedProperty.clone,
      keys: Object.keys(clonedProperty.source),
      nextKeyIndex: 0,
    });
  }

  return { kind: "cloned", value: root.clone };
}

function validateLayers(
  style: Record<string, unknown>,
): readonly ValidatedLayer[] | null {
  const version = readOwnEnumerableData(style, "version");
  const layers = readOwnEnumerableData(style, "layers");

  if (
    version.kind !== "data" ||
    version.value !== 8 ||
    layers.kind !== "data" ||
    !Array.isArray(layers.value) ||
    layers.value.length === 0
  ) {
    return null;
  }

  const validatedLayers: ValidatedLayer[] = [];

  for (const layer of layers.value) {
    if (!isJsonRecord(layer)) {
      return null;
    }

    const id = readOwnEnumerableData(layer, "id");
    const type = readOwnEnumerableData(layer, "type");

    if (
      id.kind !== "data" ||
      typeof id.value !== "string" ||
      id.value.trim() === "" ||
      type.kind !== "data" ||
      typeof type.value !== "string"
    ) {
      return null;
    }

    if (
      type.value === "background" ||
      type.value === "fill" ||
      type.value === "line" ||
      type.value === "symbol"
    ) {
      const paint = readOwnEnumerableData(layer, "paint");

      if (
        paint.kind === "invalid" ||
        (paint.kind === "data" && !isJsonRecord(paint.value))
      ) {
        return null;
      }
    }

    validatedLayers.push({ id: id.value, type: type.value });
  }

  return validatedLayers;
}

function paintRulesFor(
  type: string,
  theme: MapVisualTheme,
): readonly PaintRule[] | null {
  switch (type) {
    case "background":
      return [
        [
          "background-color",
          theme.paintByLayerType.background["background-color"],
        ],
      ];
    case "fill":
      return [
        ["fill-color", theme.paintByLayerType.fill["fill-color"]],
        [
          "fill-outline-color",
          theme.paintByLayerType.fill["fill-outline-color"],
        ],
      ];
    case "line":
      return [["line-color", theme.paintByLayerType.line["line-color"]]];
    case "symbol":
      return [
        ["text-color", theme.paintByLayerType.symbol["text-color"]],
        [
          "text-halo-color",
          theme.paintByLayerType.symbol["text-halo-color"],
        ],
      ];
    default:
      return null;
  }
}

export function applyMapVisualTheme(
  style: unknown,
  theme: MapVisualTheme,
): MapVisualThemePatchResult {
  if (!isJsonRecord(style)) {
    return rejectInvalidStyle();
  }

  const validatedLayers = validateLayers(style);

  if (validatedLayers === null) {
    return rejectInvalidStyle();
  }

  const clonedStyle = cloneJsonValue(style);

  if (clonedStyle.kind === "invalid" || !isJsonRecord(clonedStyle.value)) {
    return rejectInvalidStyle();
  }

  const clonedLayers = readOwnEnumerableData(clonedStyle.value, "layers");

  if (clonedLayers.kind !== "data" || !Array.isArray(clonedLayers.value)) {
    return rejectInvalidStyle();
  }

  const operations: MapVisualThemePaintOperation[] = [];
  let patchedLayerCount = 0;

  for (const [index, validatedLayer] of validatedLayers.entries()) {
    const rules = paintRulesFor(validatedLayer.type, theme);

    if (rules === null) {
      continue;
    }

    const clonedLayer = clonedLayers.value[index];

    if (!isJsonRecord(clonedLayer)) {
      return rejectInvalidStyle();
    }

    const clonedPaint = readOwnEnumerableData(clonedLayer, "paint");
    let paint: Record<string, unknown>;

    if (clonedPaint.kind === "absent") {
      paint = {};
      defineOwnData(clonedLayer, "paint", paint);
    } else if (
      clonedPaint.kind === "data" &&
      isJsonRecord(clonedPaint.value)
    ) {
      paint = clonedPaint.value;
    } else {
      return rejectInvalidStyle();
    }

    for (const [property, value] of rules) {
      defineOwnData(paint, property, value);
      operations.push({
        layerId: validatedLayer.id,
        property,
        value,
      });
    }

    patchedLayerCount += 1;
  }

  if (patchedLayerCount === 0) {
    return {
      kind: "rejected",
      reason: "NO_PATCHABLE_LAYERS",
    };
  }

  return {
    kind: "patched",
    style: clonedStyle.value as MapVisualStyleDocument,
    operations,
    patchedLayerCount,
  };
}
