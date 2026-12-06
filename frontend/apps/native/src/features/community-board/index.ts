import { createElement } from 'react';
import type { NativePage } from '../../components/layout/page-navigation';
import type { CommunitySession, CommunitySnapshot } from './model/session';

export type { CommunityPort, CommunityWireRequest, CommunityWireResponse } from './model/client';
export type { CommunitySnapshot, CommunityPageId, CommunitySessionOptions, ShareCard } from './model/session';
export { CommunitySession, COMMUNITY_BUILDING_INDEX } from './model/session';
import { useCommunitySnapshot } from './model/use-snapshot';
export { useCommunitySnapshot };

/** R1: the board opens only when the client flag is exactly `1` and the My Home client flag is on. */
export const communityBoardEnabled = (flag: string | undefined, myHomeEnabled: boolean): boolean => flag === '1' && myHomeEnabled;

/** 마을회관 CTA sheet over the village; null until the building first opens it. */
export function CommunityVillageEntry(props: import('./village-entry').CommunityVillageEntryProps) {
  if (!props.snapshot.sheetSeen) return null;
  const { CommunityVillageEntry: Entry } = require('./village-entry') as typeof import('./village-entry');
  return createElement(Entry, props);
}

/** S1 share sheet and board notices, mounted once above the app's page stacks. */
export function CommunityOverlay(props: import('./share-entry').CommunityOverlayProps) {
  const snapshot = useCommunitySnapshot(props.session);
  if (!snapshot.share && !snapshot.notice) return null;
  const { CommunityOverlay: Overlay } = require('./share-entry') as typeof import('./share-entry');
  return createElement(Overlay, props);
}

/** Whether the board home replaces the village in the community tab (the tab bar stays, like Figma A–C). */
export const communityHomeOpen = (snapshot: CommunitySnapshot): boolean => snapshot.pages[0] === 'home';

/** The board home inside the community tab, above the tab bar. */
export function CommunityBoardHome({ session, epoch }: { session: CommunitySession; epoch: number }) {
  const { CommunityPage } = require('./ui/pages') as typeof import('./ui/pages');
  return createElement(CommunityPage, { session, page: 'home', epoch, bottomInset: 24 });
}

/** Detail and composer pages pushed on the root page stack (no tab bar); screens load only when shown. */
export function communityPages(session: CommunitySession, snapshot: CommunitySnapshot, epoch: number): NativePage[] {
  return snapshot.pages.filter(page => page !== 'home').map(page => ({
    id: `community-${page}`,
    render: navigation => {
      const { CommunityPage } = require('./ui/pages') as typeof import('./ui/pages');
      return createElement(CommunityPage, { session, page, epoch, navigation });
    },
  }));
}

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
