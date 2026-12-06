import type { ClientLibraryItem, ClientLibraryResponse } from '@pinpop/shared';
import type { SavedPlaceLibraryKeywordsResponse } from '@pinpop/shared/saved-place-library-ux';
import type { PlaceImagesReadResult } from '@pinpop/shared/place-images';

export type NaverPublicationChannel = 'detail' | 'library' | 'images';
type CardVisibility = Readonly<{detail: number; library: number; images: number; detailHidden: boolean; imagesHidden: boolean; libraryKey: string | null}>;
export type NaverVisibilitySnapshot = Readonly<{context: string; cards: Readonly<Record<string, CardVisibility>>}>;
export type NaverPublication = Readonly<{context: string; channel: NaverPublicationChannel; generations: Readonly<Record<string, number>>}>;
export type NativePlaceImagesReadResult = PlaceImagesReadResult & {readonly publication?: NaverPublication};
const INITIAL: CardVisibility = Object.freeze({detail: 0, library: 0, images: 0, detailHidden: false, imagesHidden: false, libraryKey: null});
const card = (snapshot: NaverVisibilitySnapshot, id: string) => snapshot.cards[id] ?? INITIAL;
export function naverPublicationCurrent(snapshot: NaverVisibilitySnapshot | undefined, publication: NaverPublication | undefined, id: string): boolean {
  if (snapshot === undefined) return true;
  if (publication === undefined || publication.context !== snapshot.context) return false;
  const state = card(snapshot, id);
  return publication.generations[id] === state[publication.channel] &&
    !(publication.channel === 'detail' && state.detailHidden) && !(publication.channel === 'images' && state.imagesHidden);
}
export const withoutNaverLibraryKeywords = <T extends ClientLibraryItem>(item: T): T =>
  ({...item, displayKeywords: [], keywordCount: 0, hasAdditionalKeywords: false});
export const withoutNaverKeywords = (value: SavedPlaceLibraryKeywordsResponse): SavedPlaceLibraryKeywordsResponse =>
  ({...value, keywords: [], totalCount: 0});

/** Only Auth accepts publications. Consumers carry these immutable stamps, never re-stamp cached data. */
export class NaverDirectVisibility {
  private value: NaverVisibilitySnapshot = Object.freeze({context: '', cards: Object.freeze({})});
  constructor(private readonly changed: () => void) {}
  snapshot(context: string): NaverVisibilitySnapshot {
    if (this.value.context !== context) this.value = Object.freeze({context, cards: Object.freeze({})});
    return this.value;
  }
  private write(id: string, next: CardVisibility): void {
    this.value = Object.freeze({...this.value, cards: Object.freeze({...this.value.cards, [id]: Object.freeze(next)})});
    this.changed();
  }
  stamp(channel: NaverPublicationChannel, ids: readonly string[]): NaverPublication {
    return Object.freeze({context: this.value.context, channel,
      generations: Object.freeze(Object.fromEntries(ids.map(id => [id, card(this.value, id)[channel]])))});
  }
  accept(start: NaverVisibilitySnapshot, id: string, channel: 'detail' | 'images', hidden: boolean): boolean {
    if (start.context !== this.value.context) return false;
    const current = card(this.value, id), key = channel === 'detail' ? 'detailHidden' : 'imagesHidden';
    if (card(start, id)[channel] !== current[channel]) return false;
    if (hidden) {
      if (!current[key]) this.write(id, {...current, [key]: true, [channel]: current[channel] + 1,
        ...(channel === 'detail' ? {library: current.library + 1} : {})});
      return false;
    }
    if (current[key]) this.write(id, {...current, [key]: false});
    return true;
  }
  private acceptLibrary(start: NaverVisibilitySnapshot, id: string, keywords: readonly string[], count: number, fromList = false): boolean {
    const current = card(this.value, id);
    if (start.context !== this.value.context || card(start, id).library !== current.library) return false;
    // Compare the shared top-three/count projection, not a full keyword response to a list row.
    const libraryKey = JSON.stringify([keywords.slice(0, 3), count]);
    // A list cannot attest that hidden fourth-and-later keywords are unchanged.
    if (fromList || current.libraryKey !== libraryKey) this.write(id, {...current, library: current.library + 1, libraryKey});
    return true;
  }
  library(start: NaverVisibilitySnapshot, value: ClientLibraryResponse): ClientLibraryResponse {
    return {...value, items: value.items.map(item => this.acceptLibrary(start, item.cardId, item.displayKeywords, item.keywordCount, true) ? item : withoutNaverLibraryKeywords(item))} as ClientLibraryResponse;
  }
  keywords(start: NaverVisibilitySnapshot, value: SavedPlaceLibraryKeywordsResponse): SavedPlaceLibraryKeywordsResponse {
    return this.acceptLibrary(start, value.cardId, value.keywords, value.totalCount)
      ? value : withoutNaverKeywords(value);
  }
}
