import { useMemo, useRef } from 'react';
import { parseSavedPlaceCardDetailV2Response } from '@pinpop/shared/saved-place-card-query';
import type { SavedPlaceLibraryFavoriteResponse } from '@pinpop/shared/saved-place-library-ux';
import {
  NativeSavedPlaceCardDetailSession,
  type NativeDetailAuthPort,
  type SavedPlaceCardDetailFeatureProps,
} from './saved-place-card-detail-feature';
import fixture from './map-sheet-review-detail.json';

/** Only composed by App in the existing MAP validation surface, with all external I/O disabled. */
export function SavedPlaceMapDetailPreview(props: SavedPlaceCardDetailFeatureProps) {
  const favorite = useRef(false);
  const revision = useRef(2);
  const keySequence = useRef(0);
  const committed = useRef(new Map<string, SavedPlaceLibraryFavoriteResponse>());
  const auth = useMemo<NativeDetailAuthPort>(
    () => ({
      state: { phase: 'authenticated', policyAcceptanceRequired: false },
      savedPlaceRuntimeActive: true,
      savedPlacePrincipalEpoch: props.initialPrincipalEpoch,
      savedPlaceForegroundResult: null,
      savedPlaceDetailAuthCleanupMarker: null,
      currentSavedPlacePrincipalEpoch: () => props.initialPrincipalEpoch,
      createSavedPlaceLibraryIdempotencyKey: async () => {
        keySequence.current += 1;
        return `20000000-0000-4000-8000-${String(keySequence.current).padStart(12, '0')}`;
      },
      requestSavedPlaceCardDetail: async () => ({
        kind: 'detail',
        result: {
          kind: 'DETAIL_RESPONSE',
          response: parseSavedPlaceCardDetailV2Response({
            ...fixture,
            card: { ...fixture.card, id: props.cardId },
          }),
        },
      }),
      requestSavedPlaceFavoriteState: async () => ({
        kind: 'success',
        value: {
          schemaVersion: 'pinpop-saved-place-library-favorite.v1',
          cardId: props.cardId as string,
          favorite: favorite.current,
          revision: revision.current,
        } as SavedPlaceLibraryFavoriteResponse,
      }),
      requestSavedPlaceFavorite: async (cardId, _expected, value, key) => {
        const previous = committed.current.get(key);
        if (previous) return { kind: 'success', value: previous };
        favorite.current = value;
        revision.current++;
        const response = {
          schemaVersion: 'pinpop-saved-place-library-favorite.v1',
          cardId,
          favorite: value,
          revision: revision.current,
        } as SavedPlaceLibraryFavoriteResponse;
        committed.current.set(key, response);
        return { kind: 'success', value: response };
      },
      requestSavedPlaceVisitState: async () => ({
        kind: 'success',
        value: {
          schemaVersion: 'pinpop-saved-place-visit-state.v1',
          executionStatus: 'PENDING',
          visitCount: 2,
          lastVisitedAt: null,
          nextPlannedForDate: null,
          activePlan: null,
        },
      }),
      refreshSavedPlaceSession: async () => 'not-started',
      reloadSavedPlaceSession: async () => 'not-started',
      confirmSavedPlaceSession: async () => 'not-started',
      login: async () => undefined,
      prepareSavedPlacePolicyConsent: async () => false,
    }),
    [props.cardId, props.initialPrincipalEpoch],
  );
  if (!__DEV__ || process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE !== 'MAP') return null;
  return (
    <NativeSavedPlaceCardDetailSession
      {...props}
      auth={auth}
      openExternal={async () => undefined}
    />
  );
}
