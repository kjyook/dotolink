import { createElement, useSyncExternalStore } from 'react';
import type { NativePage } from '../../components/layout/page-navigation';
import { BUILDING_SHEET_COPY } from './model/copy';
import type { PlaygroundSession, PlaygroundSnapshot } from './model/session';

export type { PlaygroundPort, PlaygroundWireRequest, PlaygroundWireResponse } from './model/client';
export type { PlaygroundSnapshot, PlaygroundPageId, PlaygroundSessionOptions } from './model/session';
export { PlaygroundSession, PLAYGROUND_BUILDING_INDEX, RANKING_BUILDING_INDEX } from './model/session';

/** Subscribes a component to one owner-epoch playground session. */
export function usePlaygroundSnapshot(session: PlaygroundSession): PlaygroundSnapshot {
  return useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
}

/** Building CTA sheet props for the open sheet (constants; no village fixture at runtime). */
export function playgroundBuildingSheetCopy(snapshot: PlaygroundSnapshot) {
  return snapshot.sheet ? BUILDING_SHEET_COPY[snapshot.sheet] : null;
}

/** Building CTA sheet over the village; null until a building first opens it. */
export function PlaygroundVillageEntry(props: import('./village-entry').PlaygroundVillageEntryProps) {
  if (!props.snapshot.sheetSeen) return null;
  const { PlaygroundVillageEntry: Entry } = require('./village-entry') as typeof import('./village-entry');
  return createElement(Entry, props);
}

/**
 * Pages to push over the community village. Renderers (Skia, gesture handler) load only when a
 * playground page is actually shown.
 */
export function playgroundPages(session: PlaygroundSession, snapshot: PlaygroundSnapshot, epoch: number): NativePage[] {
  return snapshot.pages.map((page) => ({
    id: `playground-${page}`,
    render: (navigation) => {
      const { PlaygroundPage } = require('./playground-pages') as typeof import('./playground-pages');
      return createElement(PlaygroundPage, { session, page, epoch, navigation });
    },
  }));
}

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
