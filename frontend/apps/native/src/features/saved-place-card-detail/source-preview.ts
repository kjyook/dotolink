import type {SavedPlaceCardDetailClientState} from '@pinpop/shared/saved-place-card-detail-client';

/** A private library thumbnail travels with its card and principal, never as a place fact. */
export interface NativeSourcePreview {
  readonly cardId: string;
  readonly principalEpoch: number;
  readonly url: string;
}
export function withNativeSourcePreview(
  state: SavedPlaceCardDetailClientState,
  preview: NativeSourcePreview | undefined,
  currentPrincipalEpoch: number,
  active: boolean,
): SavedPlaceCardDetailClientState {
  if (!active || !preview || state.auth !== null || !state.presentation ||
      state.presentation.hero.media.kind === 'REMOTE' ||
      state.canonicalCardId !== preview.cardId ||
      state.principalEpoch !== preview.principalEpoch ||
      currentPrincipalEpoch !== preview.principalEpoch) return state;
  return {...state, presentation: {...state.presentation, hero: {...state.presentation.hero,
    media: {kind: 'REMOTE', url: preview.url, accessibilityLabel: '게시글 썸네일', fallbackAccessibilityLabel: '대표 이미지 없음'},
  }}};
}
