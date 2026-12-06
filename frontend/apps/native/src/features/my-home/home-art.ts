import type { MyHomeThemeId, MyHomeCatalogItem } from '@pinpop/shared/my-home-customization';

/** Five room artworks; existing three IDs retain their ownership and selection. */
export const roomThemeNames: Record<MyHomeThemeId, string> = {
  'theme.cozy': '도토리 오두막',
  'theme.sunny-forest': '숲속 온실',
  'theme.starry-forest': '달빛 침실',
  'theme.cozy-attic': '포근한 다락방',
  'theme.rainy-bookroom': '빗소리 책방',
};
export const roomItemName = (item: MyHomeCatalogItem) =>
  item.category === 'THEME' ? roomThemeNames[item.id] : item.name;
export function getRoomBackground(theme: MyHomeThemeId, immersive = false): string {
  return `${theme}.${immersive ? 'hero' : 'preview'}`;
}
