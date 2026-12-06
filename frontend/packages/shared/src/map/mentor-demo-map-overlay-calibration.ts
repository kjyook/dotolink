import { MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION } from "./mentor-demo-map-overlay-calibration-selection";

export type MapOverlayAssetHotspot = readonly [x: number, y: number];

export type MapOverlayCalibrationSelection = Readonly<{
  favorite: MapOverlayAssetHotspot;
  squirrel: MapOverlayAssetHotspot;
}>;

export type MapOverlayPlacement = Readonly<{
  favorite: Readonly<{
    assetHotspot: MapOverlayAssetHotspot;
    logicalHotspot: readonly [number, number];
    outerPosition: Readonly<{ left: number; top: number }>;
    transformOrigin: readonly [number, number];
  }>;
  squirrel: Readonly<{
    assetHotspot: MapOverlayAssetHotspot;
    logicalHotspot: readonly [number, number];
    iconOffset: readonly [number, number];
  }>;
}>;

export const MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT = Object.freeze({
  width: 256,
  height: 256,
  pixelRatio: 4,
  favoriteOuterSize: 56,
});

export const MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS = Object.freeze({
  x: Object.freeze([112, 144] as const),
  y: Object.freeze([216, 248] as const),
});

export const MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SEED = Object.freeze({
  favorite: Object.freeze([128, 232] as const),
  squirrel: Object.freeze([128, 232] as const),
}) satisfies MapOverlayCalibrationSelection;

export type MapOverlayCalibrationValidation =
  | Readonly<{
      kind: "valid";
      selection: MapOverlayCalibrationSelection;
    }>
  | Readonly<{
      kind: "rejected";
      reason: "INVALID_OVERLAY_CALIBRATION_SELECTION";
    }>;

function ownDataEntries(
  value: unknown,
): ReadonlyMap<string, PropertyDescriptor> | null {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return null;
  }

  const prototype = Object.getPrototypeOf(value);

  if (prototype !== Object.prototype && prototype !== null) {
    return null;
  }

  const keys = Reflect.ownKeys(value);

  if (keys.some((key) => typeof key !== "string")) {
    return null;
  }

  const descriptors = new Map<string, PropertyDescriptor>();

  for (const key of keys as string[]) {
    const descriptor = Object.getOwnPropertyDescriptor(value, key);

    if (
      descriptor === undefined ||
      !descriptor.enumerable ||
      !("value" in descriptor)
    ) {
      return null;
    }

    descriptors.set(key, descriptor);
  }

  return descriptors;
}

function readHotspot(value: unknown): MapOverlayAssetHotspot | null {
  if (!Array.isArray(value)) {
    return null;
  }

  const keys = Reflect.ownKeys(value);

  if (
    keys.length !== 3 ||
    keys[0] !== "0" ||
    keys[1] !== "1" ||
    keys[2] !== "length"
  ) {
    return null;
  }

  const xDescriptor = Object.getOwnPropertyDescriptor(value, "0");
  const yDescriptor = Object.getOwnPropertyDescriptor(value, "1");
  const lengthDescriptor = Object.getOwnPropertyDescriptor(value, "length");

  if (
    xDescriptor === undefined ||
    yDescriptor === undefined ||
    lengthDescriptor === undefined ||
    !xDescriptor.enumerable ||
    !yDescriptor.enumerable ||
    !("value" in lengthDescriptor) ||
    lengthDescriptor.value !== 2 ||
    !("value" in xDescriptor) ||
    !("value" in yDescriptor)
  ) {
    return null;
  }

  const x = xDescriptor.value;
  const y = yDescriptor.value;

  if (
    typeof x === "number" &&
    Number.isSafeInteger(x) &&
    x >= MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS.x[0] &&
    x <= MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS.x[1] &&
    typeof y === "number" &&
    Number.isSafeInteger(y) &&
    y >= MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS.y[0] &&
    y <= MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_BOUNDS.y[1]
  ) {
    return Object.freeze([x, y] as const);
  }

  return null;
}

export function validateMapOverlayCalibrationSelection(
  value: unknown,
): MapOverlayCalibrationValidation {
  try {
    const descriptors = ownDataEntries(value);

    if (
      descriptors === null ||
      descriptors.size !== 2 ||
      !descriptors.has("favorite") ||
      !descriptors.has("squirrel")
    ) {
      return {
        kind: "rejected",
        reason: "INVALID_OVERLAY_CALIBRATION_SELECTION",
      };
    }

    const favorite = readHotspot(descriptors.get("favorite")!.value);
    const squirrel = readHotspot(descriptors.get("squirrel")!.value);

    if (favorite === null || squirrel === null) {
      return {
        kind: "rejected",
        reason: "INVALID_OVERLAY_CALIBRATION_SELECTION",
      };
    }

    return Object.freeze({
      kind: "valid",
      selection: Object.freeze({
        favorite,
        squirrel,
      }),
    });
  } catch {
    return {
      kind: "rejected",
      reason: "INVALID_OVERLAY_CALIBRATION_SELECTION",
    };
  }
}

export function deriveMapOverlayPlacement(
  value: unknown,
): MapOverlayPlacement | null {
  const validation = validateMapOverlayCalibrationSelection(value);

  if (validation.kind !== "valid") {
    return null;
  }

  const [favoriteX, favoriteY] = validation.selection.favorite;
  const [squirrelX, squirrelY] = validation.selection.squirrel;
  const favoriteAssetHotspot = Object.freeze([
    favoriteX,
    favoriteY,
  ] as const);
  const squirrelAssetHotspot = Object.freeze([
    squirrelX,
    squirrelY,
  ] as const);

  return Object.freeze({
    favorite: Object.freeze({
      assetHotspot: favoriteAssetHotspot,
      logicalHotspot: Object.freeze([
        favoriteX / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
        favoriteY / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
      ] as const),
      outerPosition: Object.freeze({
        left:
          MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.favoriteOuterSize / 2 -
          favoriteX / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
        top:
          MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.favoriteOuterSize -
          favoriteY / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
      }),
      transformOrigin: Object.freeze([
        favoriteX / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
        favoriteY / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
      ] as const),
    }),
    squirrel: Object.freeze({
      assetHotspot: squirrelAssetHotspot,
      logicalHotspot: Object.freeze([
        squirrelX / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
        squirrelY / MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
      ] as const),
      iconOffset: Object.freeze([
        (MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.width / 2 - squirrelX) /
          MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
        (MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.height - squirrelY) /
          MENTOR_DEMO_MAP_OVERLAY_ASSET_CONTRACT.pixelRatio,
      ] as const),
    }),
  });
}

const INITIAL_PLACEMENT = deriveMapOverlayPlacement(
  MENTOR_DEMO_MAP_OVERLAY_CALIBRATION_SELECTION,
);

if (INITIAL_PLACEMENT === null) {
  throw new Error("The repository-owned overlay calibration is invalid.");
}

export const MENTOR_DEMO_MAP_OVERLAY_PLACEMENT = INITIAL_PLACEMENT;
