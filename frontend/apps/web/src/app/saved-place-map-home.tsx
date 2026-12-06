'use client';

import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';

import { requestSavedPlaceMapPreview, useAuth } from '@/features/auth';
import {
  MapHomeScreen,
  createBrowserSavedPlaceWalkingRouteWebRuntime,
  createSavedPlaceMapPreviewRuntime,
  type MapPlaceSheetDetailProps,
} from '@/features/map';
import { SavedPlaceCardDetailSheetFeature } from '@/features/saved-place-card-detail';
import { useSavedPlaceDirectionsNavigation } from './saved-place-directions-navigation';
import { usePrimaryNavigationHidden } from '../components/layout/primary-navigation-presentation';

const renderSavedPlaceDetail = (props: MapPlaceSheetDetailProps) => (
  <SavedPlaceCardDetailSheetFeature {...props} />
);

type InitialMapSessionDecision = 'pending' | 'started' | 'closed';

function authResolutionInProgress(kind: string): boolean {
  return (
    kind === 'bootstrapping' ||
    kind === 'refreshing' ||
    kind === 'redirecting' ||
    kind === 'logging-out' ||
    kind === 'withdrawing'
  );
}

export function SavedPlaceMapHome() {
  const auth = useAuth();
  const directions = useSavedPlaceDirectionsNavigation();
  const directionsIntent = useSyncExternalStore(
    directions.subscribe,
    directions.snapshot,
    directions.snapshot,
  );
  const [sheetVisible, setSheetVisible] = useState(false);
  usePrimaryNavigationHidden(sheetVisible);
  const currentAuthenticatedPrincipalEpoch = auth.currentAuthenticatedPrincipalEpoch;
  const registerPrivatePrincipalCleanup = auth.registerPrivatePrincipalCleanup;
  const authState = auth.state;
  const detailPrincipalEpoch = currentAuthenticatedPrincipalEpoch();
  const directionsMounted = useRef(false);
  useEffect(() => {
    directionsMounted.current = true;
    return () => {
      directionsMounted.current = false;
    };
  }, []);
  const initialDecisionRef = useRef<InitialMapSessionDecision>('pending');
  const startedPrincipalEpochRef = useRef<number | null>(null);
  const mountEpochRef = useRef(0);
  const walkingRouteMountEpochRef = useRef(0);
  const runtime = useMemo(
    () =>
      createSavedPlaceMapPreviewRuntime({
        request: requestSavedPlaceMapPreview,
        currentAuthenticatedPrincipalEpoch,
      }),
    [currentAuthenticatedPrincipalEpoch],
  );
  const snapshot = useSyncExternalStore(runtime.subscribe, runtime.snapshot, runtime.snapshot);
  const walkingRouteRuntime = useMemo(
    () => createBrowserSavedPlaceWalkingRouteWebRuntime(auth.requestSavedPlaceWalkingRoute),
    [auth.requestSavedPlaceWalkingRoute],
  );
  const walkingRouteSnapshot = useSyncExternalStore(
    walkingRouteRuntime.subscribe,
    walkingRouteRuntime.snapshot,
    walkingRouteRuntime.snapshot,
  );

  useEffect(() => {
    const epoch = mountEpochRef.current + 1;
    mountEpochRef.current = epoch;
    return () => {
      queueMicrotask(() => {
        if (mountEpochRef.current === epoch) runtime.dispose();
      });
    };
  }, [runtime]);

  useEffect(() => {
    const epoch = walkingRouteMountEpochRef.current + 1;
    walkingRouteMountEpochRef.current = epoch;
    return () => {
      queueMicrotask(() => {
        if (walkingRouteMountEpochRef.current === epoch) {
          directions.clear();
          walkingRouteRuntime.dispose();
        }
      });
    };
  }, [directions, walkingRouteRuntime]);

  useEffect(() => {
    return registerPrivatePrincipalCleanup(runtime, () => {
      initialDecisionRef.current = 'closed';
      startedPrincipalEpochRef.current = null;
      runtime.clear('principal-change');
    });
  }, [registerPrivatePrincipalCleanup, runtime]);

  useEffect(
    () =>
      registerPrivatePrincipalCleanup(walkingRouteRuntime, () => {
        walkingRouteRuntime.clear('principal-change');
      }),
    [registerPrivatePrincipalCleanup, walkingRouteRuntime],
  );

  useEffect(() => {
    const handleVisibility = () => {
      if (document.visibilityState === 'hidden') walkingRouteRuntime.clear('web-hidden');
    };
    document.addEventListener('visibilitychange', handleVisibility);
    return () => document.removeEventListener('visibilitychange', handleVisibility);
  }, [walkingRouteRuntime]);

  useEffect(() => {
    const eligible =
      authState.kind === 'authenticated' && !authState.account.policyAcceptanceRequired;
    const resolving = authResolutionInProgress(authState.kind);
    const currentPrincipalEpoch = currentAuthenticatedPrincipalEpoch();

    if (initialDecisionRef.current === 'pending') {
      if (eligible && currentPrincipalEpoch !== null) {
        initialDecisionRef.current = 'started';
        startedPrincipalEpochRef.current = currentPrincipalEpoch;
        runtime.start(currentPrincipalEpoch);
      } else if (!resolving) {
        initialDecisionRef.current = 'closed';
        runtime.clear('logout');
      }
      return;
    }

    if (initialDecisionRef.current !== 'started' || resolving) return;
    if (
      !eligible ||
      currentPrincipalEpoch === null ||
      currentPrincipalEpoch !== startedPrincipalEpochRef.current
    ) {
      initialDecisionRef.current = 'closed';
      startedPrincipalEpochRef.current = null;
      runtime.clear('principal-change');
    }
  }, [authState, currentAuthenticatedPrincipalEpoch, runtime]);

  useEffect(() => {
    if (directionsIntent === null || directionsIntent.consumed) return;
    const cardId = directions.take(directionsIntent.generation);
    if (cardId !== null) {
      walkingRouteRuntime.clear('clear');
      walkingRouteRuntime.requestRoute(cardId);
    }
  }, [directions, directionsIntent, walkingRouteRuntime, authState]);

  return (
    <MapHomeScreen
      savedPlaceSnapshot={snapshot}
      onSheetVisibilityChange={setSheetVisible}
      renderSavedPlaceDetail={renderSavedPlaceDetail}
      detailDirectionsIntent={directionsIntent}
      onDetailWalkingRouteRequest={(cardId) => {
        if (directionsMounted.current) directions.admit(cardId, detailPrincipalEpoch, '/');
      }}
      walkingRouteSnapshot={walkingRouteSnapshot}
      onWalkingRouteRequest={walkingRouteRuntime.requestRoute}
      onWalkingRouteConfirmDisclosure={walkingRouteRuntime.confirmDisclosure}
      onWalkingRouteCancelDisclosure={() => {
        directions.clear();
        walkingRouteRuntime.cancelDisclosure();
      }}
      onWalkingRouteRetry={walkingRouteRuntime.retry}
      onWalkingRouteClear={() => {
        directions.clear();
        walkingRouteRuntime.clear('clear');
      }}
      onWalkingRouteDestinationChange={(cardId) => {
        directions.clear();
        walkingRouteRuntime.destinationChanged(cardId);
      }}
      onWalkingRouteRenderFailure={walkingRouteRuntime.renderFailed}
      onSavedPlaceRetry={() => {
        const principalEpoch = currentAuthenticatedPrincipalEpoch();
        if (principalEpoch !== null && principalEpoch === startedPrincipalEpochRef.current) {
          runtime.retry(principalEpoch);
        }
      }}
    />
  );
}
