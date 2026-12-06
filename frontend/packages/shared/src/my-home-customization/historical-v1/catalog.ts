// Frozen my-home-v1 receipt reader. Never use for live v2 state.
export const MY_HOME_CATALOG_VERSION = "my-home-v1" as const;
export const MY_HOME_FURNITURE_SLOTS = [
  "resting",
  "lighting",
  "greenery",
  "shelf",
  "floor",
] as const;
export type MyHomeFurnitureSlot = (typeof MY_HOME_FURNITURE_SLOTS)[number];
export type MyHomeCategory = "BODY" | "OUTFIT" | "FURNITURE" | "THEME";
export type MyHomeSlot = "body" | "outfit" | "theme" | MyHomeFurnitureSlot;

// Stable identity only: prices, ownership and server state belong to the economy contract.
export const MY_HOME_CATALOG = [
  { id: "body.acorn", category: "BODY", slot: "body", name: "도토리" },
  { id: "body.chestnut", category: "BODY", slot: "body", name: "밤톨" },
  { id: "body.milk-cream", category: "BODY", slot: "body", name: "우유크림" },
  { id: "body.black-sesame", category: "BODY", slot: "body", name: "흑임자" },
  {
    id: "body.cookie-patches",
    category: "BODY",
    slot: "body",
    name: "얼룩쿠키",
  },
  { id: "body.honey-butter", category: "BODY", slot: "body", name: "꿀버터" },
  {
    id: "body.strawberry-milk",
    category: "BODY",
    slot: "body",
    name: "딸기우유",
  },
  { id: "body.mint-choco", category: "BODY", slot: "body", name: "민트초코" },
  { id: "body.blueberry", category: "BODY", slot: "body", name: "블루베리" },
  { id: "body.matcha-forest", category: "BODY", slot: "body", name: "말차숲" },
  { id: "body.autumn-maple", category: "BODY", slot: "body", name: "단풍" },
  { id: "body.starry-night", category: "BODY", slot: "body", name: "별밤" },
  {
    id: "outfit.moonlight-pajamas",
    category: "OUTFIT",
    slot: "outfit",
    name: "달빛파자마",
  },
  {
    id: "outfit.honey-bear",
    category: "OUTFIT",
    slot: "outfit",
    name: "꿀곰후드잠옷",
  },
  {
    id: "outfit.cloud-bunny",
    category: "OUTFIT",
    slot: "outfit",
    name: "구름토끼후드잠옷",
  },
  {
    id: "furniture.lamp",
    category: "FURNITURE",
    slot: "lighting",
    name: "램프",
  },
  {
    id: "furniture.plant",
    category: "FURNITURE",
    slot: "greenery",
    name: "화분",
  },
  {
    id: "furniture.bookshelf",
    category: "FURNITURE",
    slot: "shelf",
    name: "책장",
  },
  { id: "furniture.bed", category: "FURNITURE", slot: "resting", name: "침대" },
  { id: "furniture.rug", category: "FURNITURE", slot: "floor", name: "러그" },
  {
    id: "furniture.hideaway",
    category: "FURNITURE",
    slot: "resting",
    name: "아지트",
  },
  { id: "theme.cozy", category: "THEME", slot: "theme", name: "포근한 내 집" },
  {
    id: "theme.sunny-forest",
    category: "THEME",
    slot: "theme",
    name: "햇살 숲",
  },
  {
    id: "theme.starry-forest",
    category: "THEME",
    slot: "theme",
    name: "별밤 숲",
  },
] as const;

export type MyHomeCatalogItem = (typeof MY_HOME_CATALOG)[number];
export type MyHomeItemId = MyHomeCatalogItem["id"];
type MyHomeSlotItemIds = {
  [S in MyHomeSlot]: Extract<MyHomeCatalogItem, { slot: S }>["id"];
};
export type MyHomeItemInSlot<S extends MyHomeSlot> = MyHomeSlotItemIds[S];
export type MyHomeBodyId = MyHomeItemInSlot<"body">;
export type MyHomeOutfitId = MyHomeItemInSlot<"outfit">;
export type MyHomeThemeId = MyHomeItemInSlot<"theme">;

export const MY_HOME_STARTER_ITEM_IDS = [
  "body.acorn",
  "theme.cozy",
  "furniture.bed",
  "furniture.lamp",
  "furniture.rug",
] as const satisfies readonly MyHomeItemId[];

const itemsById: ReadonlyMap<string, MyHomeCatalogItem> = new Map(
  MY_HOME_CATALOG.map((item) => [item.id, Object.freeze(item)]),
);
Object.freeze(MY_HOME_CATALOG);
Object.freeze(MY_HOME_STARTER_ITEM_IDS);
Object.freeze(MY_HOME_FURNITURE_SLOTS);

export const getMyHomeCatalogItem = (
  id: string,
): MyHomeCatalogItem | undefined => itemsById.get(id);
export const isMyHomeItemId = (value: unknown): value is MyHomeItemId =>
  typeof value === "string" && itemsById.has(value);
