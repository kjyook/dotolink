import { createElement } from 'react';
import type { CommunityVillageSceneProps } from './scene/community-village-scene';
import type { VillageBuildingSheetProps } from './building-sheet/building-sheet';
import type { VillageLinkEntryProps } from './link-entry';

export type { CommunityVillageSceneProps, VillageBuildingSheetProps, VillageLinkEntryProps };
export { villageLinkForBuilding, type VillageLink } from './model/links';
export type { SquirrelRenderer, SquirrelRendererProps } from './scene/squirrel-peek';

// Like My Home, the renderer modules load only when the village is actually shown, so
// importing the App does not initialize Skia/Reanimated for other routes.
export function CommunityVillageScene(props: CommunityVillageSceneProps) {
  const { CommunityVillageScene: Scene } =
    require('./scene/community-village-scene') as typeof import('./scene/community-village-scene');
  return createElement(Scene, props);
}

/** Building CTA sheet design component; not wired into the scene yet (a later spec owns it). */
export function VillageBuildingSheet(props: VillageBuildingSheetProps) {
  const { VillageBuildingSheet: Sheet } =
    require('./building-sheet/building-sheet') as typeof import('./building-sheet/building-sheet');
  return createElement(Sheet, props);
}

/** 공지사항·꾸미기상점 building sheet; its CTA opens the existing announcements or My Home shop page. */
export function VillageLinkEntry(props: VillageLinkEntryProps) {
  const { VillageLinkEntry: Entry } = require('./link-entry') as typeof import('./link-entry');
  return createElement(Entry, props);
}

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
