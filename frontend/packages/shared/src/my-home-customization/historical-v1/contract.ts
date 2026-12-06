// Frozen my-home-v1 receipt reader. Never use for live v2 state.
import {
  MY_HOME_CATALOG_VERSION,
  getMyHomeCatalogItem,
  isMyHomeItemId,
} from "./catalog";
import type {
  MyHomeBodyId,
  MyHomeFurnitureSlot,
  MyHomeItemId,
  MyHomeItemInSlot,
  MyHomeOutfitId,
  MyHomeSlot,
  MyHomeThemeId,
} from "./catalog";
import { decodeMyHomeJson } from "../json";
import { MyHomeContractViolation, MyHomeUnsupportedCatalog } from "../error";

export type MyHomeFurniture = {
  readonly [S in MyHomeFurnitureSlot]: MyHomeItemInSlot<S> | null;
};
export interface MyHomeSelection {
  readonly bodyId: MyHomeBodyId;
  readonly outfitId: MyHomeOutfitId | null;
  readonly home: {
    readonly themeId: MyHomeThemeId;
    readonly slots: MyHomeFurniture;
  };
}
export interface MyHomeCustomization {
  readonly revision: number;
  readonly selection: MyHomeSelection;
}
export interface MyHomeCustomizationRequest {
  readonly requestId: string;
  readonly catalogVersion: typeof MY_HOME_CATALOG_VERSION;
  readonly expectedRevision: number;
  readonly selection: MyHomeSelection;
}
export interface MyHomeCustomizationResponse {
  readonly requestId: string;
  readonly outcome: "SAVED";
  readonly customization: MyHomeCustomization;
}

const fail = (message: string): never => {
  throw new MyHomeContractViolation(message);
};
const exact = (
  value: unknown,
  keys: readonly string[],
): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value))
    return fail("Expected an object");
  const present = Object.keys(value);
  if (
    present.length !== keys.length ||
    !keys.every((key) => Object.hasOwn(value, key))
  ) {
    return fail("Missing or unknown object fields");
  }
  return value as Record<string, unknown>;
};

export const readMyHomeCatalogVersion = (
  value: unknown,
): typeof MY_HOME_CATALOG_VERSION => {
  if (value !== MY_HOME_CATALOG_VERSION) throw new MyHomeUnsupportedCatalog();
  return value;
};
export const readMyHomeRequestId = (value: unknown): string => {
  if (
    typeof value !== "string" ||
    !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
      value,
    )
  ) {
    return fail("requestId must be a UUID v4");
  }
  return value;
};
export const readMyHomeRevision = (value: unknown): number => {
  if (
    typeof value !== "number" ||
    !Number.isSafeInteger(value) ||
    value < 0 ||
    Object.is(value, -0)
  ) {
    return fail("revision must be a nonnegative safe integer");
  }
  return value;
};
export const readMyHomeItemId = (value: unknown): MyHomeItemId => {
  if (!isMyHomeItemId(value)) return fail("Unknown catalog item");
  return value;
};
const itemInSlot = <S extends MyHomeSlot>(
  value: unknown,
  slot: S,
): MyHomeItemInSlot<S> => {
  const id = readMyHomeItemId(value);
  if (getMyHomeCatalogItem(id)?.slot !== slot)
    return fail("Item does not belong to this slot");
  return id as MyHomeItemInSlot<S>;
};
const optionalItem = <S extends MyHomeSlot>(
  value: unknown,
  slot: S,
): MyHomeItemInSlot<S> | null =>
  value === null ? null : itemInSlot<S>(value, slot);

export const readMyHomeSelection = (value: unknown): MyHomeSelection => {
  const selection = exact(value, ["bodyId", "outfitId", "home"]);
  const home = exact(selection["home"], ["themeId", "slots"]);
  const slots = exact(home["slots"], [
    "resting",
    "lighting",
    "greenery",
    "shelf",
    "floor",
  ]);
  return {
    bodyId: itemInSlot(selection["bodyId"], "body"),
    outfitId: optionalItem(selection["outfitId"], "outfit"),
    home: {
      themeId: itemInSlot(home["themeId"], "theme"),
      slots: {
        resting: optionalItem(slots["resting"], "resting"),
        lighting: optionalItem(slots["lighting"], "lighting"),
        greenery: optionalItem(slots["greenery"], "greenery"),
        shelf: optionalItem(slots["shelf"], "shelf"),
        floor: optionalItem(slots["floor"], "floor"),
      },
    },
  };
};

// A factory avoids cross-account mutation of a shared nested default object.
export const createDefaultMyHomeSelection = (): MyHomeSelection => ({
  bodyId: "body.acorn",
  outfitId: null,
  home: {
    themeId: "theme.cozy",
    slots: {
      resting: "furniture.bed",
      lighting: "furniture.lamp",
      greenery: null,
      shelf: null,
      floor: "furniture.rug",
    },
  },
});
export const readMyHomeCustomization = (
  value: unknown,
): MyHomeCustomization => {
  const record = exact(value, ["revision", "selection"]);
  return {
    revision: readMyHomeRevision(record["revision"]),
    selection: readMyHomeSelection(record["selection"]),
  };
};
export const readMyHomeOwnedItemIds = (
  value: unknown,
): readonly MyHomeItemId[] => {
  if (!Array.isArray(value) || value.length > 24)
    return fail("ownedItemIds must be a bounded list");
  const ids = value.map(readMyHomeItemId);
  if (new Set(ids).size !== ids.length) return fail("Duplicate owned item");
  return ids;
};
export const getMyHomeSelectedItemIds = (
  selection: MyHomeSelection,
): readonly MyHomeItemId[] => {
  const parsed = readMyHomeSelection(selection);
  return [
    parsed.bodyId,
    parsed.outfitId,
    parsed.home.themeId,
    ...Object.values(parsed.home.slots),
  ].filter((id): id is MyHomeItemId => id !== null);
};
// Preview may contain unowned items. Call this only at the committed/save boundary.
export const requireMyHomeSelectionOwned = (
  selection: MyHomeSelection,
  owned: readonly MyHomeItemId[],
): void => {
  const inventory = new Set(readMyHomeOwnedItemIds(owned));
  if (getMyHomeSelectedItemIds(selection).some((id) => !inventory.has(id)))
    return fail("Selection contains an unowned item");
};
export const readMyHomeCustomizationRequest = (
  value: unknown,
): MyHomeCustomizationRequest => {
  const record = exact(value, [
    "requestId",
    "catalogVersion",
    "expectedRevision",
    "selection",
  ]);
  return {
    requestId: readMyHomeRequestId(record["requestId"]),
    catalogVersion: readMyHomeCatalogVersion(record["catalogVersion"]),
    expectedRevision: readMyHomeRevision(record["expectedRevision"]),
    selection: readMyHomeSelection(record["selection"]),
  };
};
export const readMyHomeCustomizationResponse = (
  value: unknown,
  expectedRequestId: string,
): MyHomeCustomizationResponse => {
  const record = exact(value, ["requestId", "outcome", "customization"]);
  const requestId = readMyHomeRequestId(record["requestId"]);
  if (
    requestId !== readMyHomeRequestId(expectedRequestId) ||
    record["outcome"] !== "SAVED"
  ) {
    return fail("Customization outcome does not match the request");
  }
  return {
    requestId,
    outcome: "SAVED",
    customization: readMyHomeCustomization(record["customization"]),
  };
};
export const parseMyHomeCustomizationRequest = (
  bytes: Uint8Array,
): MyHomeCustomizationRequest =>
  readMyHomeCustomizationRequest(decodeMyHomeJson(bytes));
export const parseMyHomeCustomizationResponse = (
  bytes: Uint8Array,
  expectedRequestId: string,
): MyHomeCustomizationResponse =>
  readMyHomeCustomizationResponse(decodeMyHomeJson(bytes), expectedRequestId);
