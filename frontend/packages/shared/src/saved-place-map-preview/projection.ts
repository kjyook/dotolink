import {
  SavedPlaceMapPreviewContractViolation,
  compareSavedPlaceMapPreviewCoordinates,
  validateSavedPlaceMapPreviewCoordinate,
  validateSavedPlaceMapPreviewItem,
  validateSavedPlaceMapPreviewV2Item,
} from "./contract";
import {
  SAVED_PLACE_MAP_PREVIEW_CATEGORY_MODES,
  SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS,
  type SavedPlaceMapPreviewCategoryMode,
  type SavedPlaceMapPreviewCategoryPresentation,
  type SavedPlaceMapPreviewCollection,
  type SavedPlaceMapPreviewCoordinateDisposition,
  type SavedPlaceMapPreviewDisplayKeywords,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewKeywordPresentation,
  type SavedPlaceMapPreviewPointFeature,
  type SavedPlaceMapPreviewPresentationPolicy,
  type SavedPlaceMapPreviewPresentationSlot,
  type SavedPlaceMapPreviewText,
  type SavedPlaceMapPreviewV2Collection,
  type SavedPlaceMapPreviewV2Item,
  type SavedPlaceMapPreviewV2Text,
} from "./types";

export const SAVED_PLACE_MAP_PREVIEW_MIN_RENDERABLE_LATITUDE =
  "-85.051128779806600";
export const SAVED_PLACE_MAP_PREVIEW_MAX_RENDERABLE_LATITUDE =
  "85.051128779806600";

const fail = (message: string): never => {
  throw new SavedPlaceMapPreviewContractViolation(message);
};

export const classifySavedPlaceMapPreviewCoordinate = (
  longitude: unknown,
  latitude: unknown,
): SavedPlaceMapPreviewCoordinateDisposition => {
  validateSavedPlaceMapPreviewCoordinate(longitude, "longitude");
  const canonicalLatitude = validateSavedPlaceMapPreviewCoordinate(
    latitude,
    "latitude",
  );
  return compareSavedPlaceMapPreviewCoordinates(
    canonicalLatitude,
    SAVED_PLACE_MAP_PREVIEW_MIN_RENDERABLE_LATITUDE,
  ) >= 0 &&
    compareSavedPlaceMapPreviewCoordinates(
      canonicalLatitude,
      SAVED_PLACE_MAP_PREVIEW_MAX_RENDERABLE_LATITUDE,
    ) <= 0
    ? "MAP_PIN"
    : "ACCESSIBLE_LIST_ONLY";
};

const previewText = (item: SavedPlaceMapPreviewItem): SavedPlaceMapPreviewText =>
  Object.freeze({
    displayName: item.displayName,
    libraryCategory: item.libraryCategory,
    displayCategoryLabel: item.displayCategoryLabel,
    displayKeywords: Object.freeze([...item.displayKeywords]) as
      SavedPlaceMapPreviewDisplayKeywords,
  });

const pointFeature = (
  item: SavedPlaceMapPreviewItem,
): SavedPlaceMapPreviewPointFeature =>
  Object.freeze({
    type: "Feature",
    geometry: Object.freeze({
      type: "Point",
      coordinates: Object.freeze([
        Number(item.longitude),
        Number(item.latitude),
      ]) as readonly [number, number],
    }),
    properties: Object.freeze({ cardId: item.cardId }),
  });

export const buildSavedPlaceMapPreviewCollection = (
  items: readonly SavedPlaceMapPreviewItem[],
): SavedPlaceMapPreviewCollection => {
  if (!Array.isArray(items)) return fail("items must be an array");
  const orderedCardIds: string[] = [];
  const mapPinCardIds: string[] = [];
  const accessibleListOnlyCardIds: string[] = [];
  const dispositionByCardId = new Map<
    string,
    SavedPlaceMapPreviewCoordinateDisposition
  >();
  const previewByCardId = new Map<string, SavedPlaceMapPreviewText>();
  const features: SavedPlaceMapPreviewPointFeature[] = [];

  for (const candidate of items) {
    const item = validateSavedPlaceMapPreviewItem(candidate);
    if (previewByCardId.has(item.cardId)) {
      return fail("collection contains a duplicate cardId");
    }
    const disposition = classifySavedPlaceMapPreviewCoordinate(
      item.longitude,
      item.latitude,
    );
    orderedCardIds.push(item.cardId);
    dispositionByCardId.set(item.cardId, disposition);
    previewByCardId.set(item.cardId, previewText(item));
    if (disposition === "MAP_PIN") {
      mapPinCardIds.push(item.cardId);
      features.push(pointFeature(item));
    } else {
      accessibleListOnlyCardIds.push(item.cardId);
    }
  }

  return Object.freeze({
    orderedCardIds: Object.freeze(orderedCardIds),
    mapPinCardIds: Object.freeze(mapPinCardIds),
    accessibleListOnlyCardIds: Object.freeze(accessibleListOnlyCardIds),
    dispositionByCardId: dispositionByCardId as ReadonlyMap<
      string,
      SavedPlaceMapPreviewCoordinateDisposition
    >,
    previewByCardId: previewByCardId as ReadonlyMap<
      string,
      SavedPlaceMapPreviewText
    >,
    geoJson: Object.freeze({
      type: "FeatureCollection",
      features: Object.freeze(features),
    }),
  });
};

export const buildSavedPlaceMapPreviewV2Collection = (
  items: readonly SavedPlaceMapPreviewV2Item[],
): SavedPlaceMapPreviewV2Collection => {
  if (!Array.isArray(items)) return fail("items must be an array");
  const validated = items.map(validateSavedPlaceMapPreviewV2Item);
  const legacy = buildSavedPlaceMapPreviewCollection(validated.map((item) => {
    const { displayAddress: _address, ...base } = item;
    return base;
  }));
  const previewByCardId = new Map<string, SavedPlaceMapPreviewV2Text>();
  for (const item of validated) {
    previewByCardId.set(item.cardId, Object.freeze({
      ...previewText(item), displayAddress: item.displayAddress,
    }));
  }
  return Object.freeze({ ...legacy, previewByCardId });
};

const presentationSlots = (
  value: readonly SavedPlaceMapPreviewPresentationSlot[] | undefined,
): readonly SavedPlaceMapPreviewPresentationSlot[] => {
  const slots = value ?? SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS;
  if (
    !Array.isArray(slots) ||
    slots.length !== SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS.length ||
    new Set(slots).size !== SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS.length ||
    SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS.some(
      (slot) => !slots.includes(slot),
    )
  ) {
    return fail("presentation slots must contain NAME, CATEGORY and KEYWORDS once");
  }
  return Object.freeze([...slots]);
};

const categoryMode = (
  value: SavedPlaceMapPreviewCategoryMode | undefined,
): SavedPlaceMapPreviewCategoryMode => {
  const mode = value ?? "TEXT";
  return SAVED_PLACE_MAP_PREVIEW_CATEGORY_MODES.includes(mode)
    ? mode
    : fail("category mode is outside the closed contract");
};

export const createSavedPlaceMapPreviewPresentationPolicy = (input: {
  readonly slots?: readonly SavedPlaceMapPreviewPresentationSlot[];
  readonly categoryMode?: SavedPlaceMapPreviewCategoryMode;
} = {}): SavedPlaceMapPreviewPresentationPolicy =>
  Object.freeze({
    slots: presentationSlots(input.slots),
    categoryMode: categoryMode(input.categoryMode),
  });

export const resolveSavedPlaceMapPreviewCategoryPresentation = (
  requestedMode: SavedPlaceMapPreviewCategoryMode,
  iconAvailable: boolean,
): SavedPlaceMapPreviewCategoryPresentation => {
  const mode = categoryMode(requestedMode);
  if (!iconAvailable || mode === "TEXT") {
    return Object.freeze({ mode: "TEXT", showIcon: false, showText: true });
  }
  return mode === "ICON"
    ? Object.freeze({ mode, showIcon: true, showText: false })
    : Object.freeze({ mode, showIcon: true, showText: true });
};

export const projectSavedPlaceMapPreviewKeywords = (
  keywords: SavedPlaceMapPreviewDisplayKeywords,
): SavedPlaceMapPreviewKeywordPresentation =>
  keywords.length === 0
    ? Object.freeze({ kind: "EMPTY" })
    : Object.freeze({
        kind: "VALUES",
        values: Object.freeze([...keywords]) as SavedPlaceMapPreviewDisplayKeywords,
      });
