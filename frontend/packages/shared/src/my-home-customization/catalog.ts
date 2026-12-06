export const MY_HOME_CATALOG_VERSION = 'my-home-v4' as const;
export const MY_HOME_FURNITURE_SLOTS = [
  'resting',
  'lighting',
  'greenery',
  'shelf',
  'floor',
] as const;
export type MyHomeFurnitureSlot = (typeof MY_HOME_FURNITURE_SLOTS)[number];
export type MyHomeCategory = 'BODY' | 'OUTFIT' | 'THEME';
export type MyHomeSlot = 'body' | 'outfit' | 'theme' | MyHomeFurnitureSlot;

// Stable identity only: prices, ownership and server state belong to the economy contract.
export const MY_HOME_CATALOG = [
  { id: 'body.acorn', category: 'BODY', slot: 'body', name: '도토리' },
  { id: 'body.chestnut', category: 'BODY', slot: 'body', name: '밤톨' },
  { id: 'body.milk-cream', category: 'BODY', slot: 'body', name: '우유크림' },
  { id: 'body.black-sesame', category: 'BODY', slot: 'body', name: '흑임자' },
  {
    id: 'body.cookie-patches',
    category: 'BODY',
    slot: 'body',
    name: '얼룩쿠키',
  },
  { id: 'body.honey-butter', category: 'BODY', slot: 'body', name: '꿀버터' },
  {
    id: 'body.strawberry-milk',
    category: 'BODY',
    slot: 'body',
    name: '딸기우유',
  },
  { id: 'body.mint-choco', category: 'BODY', slot: 'body', name: '민트초코' },
  { id: 'body.blueberry', category: 'BODY', slot: 'body', name: '블루베리' },
  { id: 'body.matcha-forest', category: 'BODY', slot: 'body', name: '말차숲' },
  { id: 'body.autumn-maple', category: 'BODY', slot: 'body', name: '단풍' },
  { id: 'body.starry-night', category: 'BODY', slot: 'body', name: '별밤' },
  {
    id: 'outfit.moonlight-pajamas',
    category: 'OUTFIT',
    slot: 'outfit',
    name: '달빛파자마',
  },
  {
    id: 'outfit.honey-bear',
    category: 'OUTFIT',
    slot: 'outfit',
    name: '꿀곰후드잠옷',
  },
  {
    id: 'outfit.cloud-bunny',
    category: 'OUTFIT',
    slot: 'outfit',
    name: '구름토끼후드잠옷',
  },
  { id: 'outfit.clover-frog', category: 'OUTFIT', slot: 'outfit', name: '연두 개구리' },
  { id: 'outfit.forest-mushroom', category: 'OUTFIT', slot: 'outfit', name: '숲속 버섯' },
  { id: 'outfit.butter-chick', category: 'OUTFIT', slot: 'outfit', name: '노랑 병아리' },
  { id: 'outfit.peach-mochi', category: 'OUTFIT', slot: 'outfit', name: '복숭아모찌후드' },
  { id: 'outfit.baby-dinosaur', category: 'OUTFIT', slot: 'outfit', name: '아기공룡한벌잠옷' },
  { id: 'outfit.honey-bee', category: 'OUTFIT', slot: 'outfit', name: '꿀벌포근잠옷' },
  { id: 'outfit.strawberry-mochi', category: 'OUTFIT', slot: 'outfit', name: '딸기찹쌀후드' },
  { id: 'outfit.baby-penguin', category: 'OUTFIT', slot: 'outfit', name: '아기펭귄한벌잠옷' },
  { id: 'outfit.lavender-lamb', category: 'OUTFIT', slot: 'outfit', name: '라벤더양후드잠옷' },
  { id: 'theme.cozy', category: 'THEME', slot: 'theme', name: '포근한 내 집' },
  {
    id: 'theme.sunny-forest',
    category: 'THEME',
    slot: 'theme',
    name: '햇살 숲',
  },
  {
    id: 'theme.starry-forest',
    category: 'THEME',
    slot: 'theme',
    name: '별밤 숲',
  },
  { id: 'theme.cozy-attic', category: 'THEME', slot: 'theme', name: '포근한 다락방' },
  { id: 'theme.rainy-bookroom', category: 'THEME', slot: 'theme', name: '빗소리 책방' },
] as const;

export type MyHomeCatalogItem = (typeof MY_HOME_CATALOG)[number];
export type MyHomeItemId = MyHomeCatalogItem['id'];
type MyHomeSlotItemIds = {
  [S in MyHomeSlot]: Extract<MyHomeCatalogItem, { slot: S }>['id'];
};
export type MyHomeItemInSlot<S extends MyHomeSlot> = MyHomeSlotItemIds[S];
export type MyHomeBodyId = MyHomeItemInSlot<'body'>;
export type MyHomeOutfitId = MyHomeItemInSlot<'outfit'>;
export type MyHomeThemeId = MyHomeItemInSlot<'theme'>;

export const MY_HOME_STARTER_ITEM_IDS = [
  'body.acorn',
  'theme.cozy',
] as const satisfies readonly MyHomeItemId[];

const itemsById: ReadonlyMap<string, MyHomeCatalogItem> = new Map(
  MY_HOME_CATALOG.map((item) => [item.id, Object.freeze(item)]),
);
Object.freeze(MY_HOME_CATALOG);
Object.freeze(MY_HOME_STARTER_ITEM_IDS);
Object.freeze(MY_HOME_FURNITURE_SLOTS);

export const getMyHomeCatalogItem = (id: string): MyHomeCatalogItem | undefined =>
  itemsById.get(id);
export const isMyHomeItemId = (value: unknown): value is MyHomeItemId =>
  typeof value === 'string' && itemsById.has(value);
