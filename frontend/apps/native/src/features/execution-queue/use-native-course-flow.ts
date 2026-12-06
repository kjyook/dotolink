import { emptyNativeDay } from './day-itinerary-controller';
import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { NEUTRAL_PLACE_CONTRACT } from '@pinpop/shared';
import { useNativeAuth, type NativeSavedPlaceLibraryAuthMode } from '../auth';
import { nativeCourseToday } from './course-controller';
import { nativeDayRecommendationAvailable } from './day-recommendation-availability';
import { emptyCoursePreference } from './course-preference';
import { NativeCourseController, emptyNativeCourseState, type NativeCourseState } from './course-controller';

export type NativeCourseFlow = Readonly<{
  controller: NativeCourseController;
  state: NativeCourseState;
  authMode: NativeSavedPlaceLibraryAuthMode;
  available: boolean;
  visible?: boolean;
}>;

/** Root composition keeps this instance alive while the queue screen changes. */
export function useNativeCourseFlow({ visible, selected = visible }: Readonly<{ visible: boolean; selected?: boolean }>): NativeCourseFlow {
  const auth = useNativeAuth();
  const current = useRef({ auth, visible });
  current.current = { auth, visible };
  const [controller] = useState(() => new NativeCourseController({
    day: {
      enabled: () => nativeDayRecommendationAvailable(current.current.auth),
      owner: () => String(current.current.auth.currentCourseOwnerGeneration()),
      requestEpoch: () => current.current.auth.currentSavedPlacePrincipalEpoch(),
      epoch: () => current.current.auth.currentPlaceDataEpoch?.() ?? null,
      available: () => current.current.visible && current.current.auth.savedPlaceRuntimeActive && current.current.auth.savedPlaceLibraryAuthMode === 'authenticated',
      now: Date.now, today: () => nativeCourseToday(Date.now()),
      recommend: (input, signal) => current.current.auth.requestDayRecommendation?.(input, signal) ?? Promise.resolve({kind: 'unavailable'} as const),
      read: (id, signal) => current.current.auth.requestDayItineraryDetail?.(id, signal) ?? Promise.resolve({kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const),
      mutate: (snapshot, signal, dispatched) => current.current.auth.mutateDayItinerary?.(snapshot, signal, dispatched) ?? Promise.resolve({kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const),
      search: (query, signal) => current.current.auth.requestMapPlaceSearch(query, signal),
      proof: (body, signal) => current.current.auth.requestMapPlaceSelectionProof(body, signal),
      save: (body, key, signal) => current.current.auth.requestMapPlaceSave(body, key, signal),
      key: () => current.current.auth.createCourseMutationKey(),
    },
    ownerGeneration: () => current.current.auth.currentCourseOwnerGeneration(),
    principalEpoch: () => current.current.auth.currentSavedPlacePrincipalEpoch(),
    recommendationPlaceContract: () => current.current.auth.placeProfile === 'NAVER_V1' ? NEUTRAL_PLACE_CONTRACT : null,
    preference: (request, signal, onDispatched) => current.current.auth.requestRecommendationPreference?.(request, signal, onDispatched) ?? Promise.resolve({ kind: 'auth-required' }),
    recommend: (input, signal) => current.current.auth.requestRecommendation?.(input, signal) ?? Promise.resolve({ kind: 'auth-required' }),
    isAvailable: () => current.current.visible && current.current.auth.savedPlaceRuntimeActive &&
      current.current.auth.savedPlaceLibraryAuthMode === 'authenticated',
    now: Date.now,
    read: (request, signal) => current.current.auth.requestSavedPlaceCourse(request, signal),
    mutate: (snapshot, signal, onDispatched) => current.current.auth.mutateSavedPlaceCourse(snapshot, signal, onDispatched),
    key: () => current.current.auth.createCourseMutationKey(),
    library: async (query, signal) => {
      const auth = current.current.auth;
      const owner = auth.currentCourseOwnerGeneration(), epoch = auth.currentSavedPlacePrincipalEpoch();
      const owns = () => !signal.aborted && current.current.visible && current.current.auth.savedPlaceRuntimeActive &&
        current.current.auth.currentCourseOwnerGeneration() === owner && current.current.auth.currentSavedPlacePrincipalEpoch() === epoch;
      const stale = { kind: 'transport', outcomeUnknown: false } as const;
      if (!owns()) return stale;
      let result = await auth.requestSavedPlaceLibrary(query, false, signal);
      if (!owns()) return stale;
      if (result.kind === 'auth' && result.projection.result === 'auto-auth-once') {
        const recovered = await (result.projection.operation === 'refresh'
          ? auth.refreshSavedPlaceSession(epoch) : auth.reloadSavedPlaceSession(epoch));
        if (!owns()) return stale;
        if (recovered !== 'completed') return result;
        result = await auth.requestSavedPlaceLibrary(query, true, signal);
        if (!owns()) return stale;
      }
      return result;
    },
  }));
  const state = useSyncExternalStore(controller.subscribe, controller.getSnapshot, controller.getSnapshot);
  const owner = auth.currentCourseOwnerGeneration();
  const epoch = auth.currentSavedPlacePrincipalEpoch();
  const available = auth.savedPlaceRuntimeActive && auth.savedPlaceLibraryAuthMode === 'authenticated';
  const empty = useMemo(() => emptyNativeCourseState(owner, Date.now()), [owner]);
  useEffect(() => { controller.setContext(owner, available, visible, selected, epoch); }, [controller, owner, available, visible, selected, epoch]);
  useEffect(() => () => controller.dispose(), [controller]);
  // Auth can invalidate synchronously before an effect. Never render the previous owner.
  const owned = state.ownerGeneration === owner ? state : empty;
  const preferenceOwned = owned.preference.ownerEpoch !== null && owned.preference.ownerEpoch !== epoch ? { ...owned, preference: emptyCoursePreference() } : owned;
  const masked = preferenceOwned.view.kind.startsWith('recommendation') && owned.recommendation.ownerEpoch !== null && owned.recommendation.ownerEpoch !== epoch
    ? { ...preferenceOwned, view: { kind: 'recommendation' as const }, recommendation: { ...owned.recommendation, phase: 'input' as const, value: null } } : preferenceOwned;
  return { controller, state: masked.day.owner && masked.day.owner !== String(owner) ? {...masked, day: emptyNativeDay(String(owner))} : masked, authMode: auth.savedPlaceLibraryAuthMode, available, visible };
}
