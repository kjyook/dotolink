import {withNativeSourcePreview, type NativeSourcePreview} from './source-preview';
import {SharedEnrichmentQuery} from '../auth/shared-enrichment-query';
import {DeferredEnrichmentControls, SharedEnrichmentControls} from './shared-enrichment-controls';
import {projectNaverDirectInformation, projectNaverDirectSelectedPost} from './naver-direct-presentation';
import {openNativeNaverMap} from '../map';
import type { PlaceImage } from '@pinpop/shared/place-images';
import { SavedPlaceImagesQuery } from '../auth';
import type { PageNavigation } from '../../components/layout/page-navigation';
import type { NativeLocationVisitSession } from './location-visit-controller';
import { useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { AccessibilityInfo, AppState, BackHandler, Linking } from 'react-native';

import { useNativeAuth, type NativeSavedPlaceDetailRequestOwner } from '../auth';
import { NativeVisitRecordSession } from './visit-record-controller';
import { copyNativeSavedPlaceAddress } from './native-detail-clipboard';
import {
  NativeDetailActionsController,
  type NativeDetailActionsPort,
} from './saved-place-card-detail-actions';
import {
  NativeSavedPlaceCardDetailController,
  type NativeSavedPlaceCardDetailRuntimePort,
} from './saved-place-card-detail-controller';
import { SavedPlaceCardDetailScreen } from './saved-place-card-detail-screen';
import type { NativeDetailSheetPresentation } from './saved-place-card-detail-sheet-screen';

export interface SavedPlaceCardDetailFeatureProps {
  readonly navigation?: PageNavigation;
  readonly active?: boolean;
  readonly returnTarget?: 'map' | 'archive';
  readonly sheet?: NativeDetailSheetPresentation;
  readonly cardId: unknown;
  readonly sourcePreview?: NativeSourcePreview;
  readonly initialPrincipalEpoch: number;
  readonly onClose: () => void;
  readonly onReconfirmPlace?: (name: string) => void;
  readonly onStartDirections?: (cardId: string) => void;
  readonly onDirectionsRequested?: () => void;
  readonly onOpenArchiveAuth: () => void;
  /** Optional composition-owned auth destination for retained non-archive parents. */
  readonly onRequestAuth?: (policyConsent: boolean, principalEpoch: number) => void | Promise<void>;
  readonly onFavoriteChanged?: () => void;
  readonly onVisitChanged?: () => void;
  readonly visitSession?: NativeVisitRecordSession | NativeLocationVisitSession;
  /**
   * R22: when supplied (community flag on), SHARE opens the community share sheet instead of the placeholder notice.
   * MORE and CALENDAR keep the placeholder. Values come from what the detail already shows; no request is made here.
   */
  readonly onShareToCommunity?: (card: SavedPlaceCommunityShareCard) => void;
}

export type SavedPlaceCommunityShareCard = Readonly<{ cardId: string; name: string; categoryLabel: string | null; regionLabel: string | null }>;

export type NativeDetailAuthPort = {readonly placeProfile?: import('@pinpop/shared').PlaceEffectiveProfile} & Pick<
  ReturnType<typeof useNativeAuth>,
  | 'sharedEnrichment'
  | 'enrichmentIntents'
  | 'placeProjectionContext'
  | 'currentPlaceProjectionContext'
  | 'naverVisibility'
  | 'currentNaverVisibility'
  | 'state'
  | 'savedPlaceRuntimeActive'
  | 'savedPlacePrincipalEpoch'
  | 'savedPlaceForegroundResult'
  | 'savedPlaceDetailAuthCleanupMarker'
  | 'placeImagesEnabled'
  | 'requestSavedPlaceImages'
  | 'requestSavedPlaceCardDetail'
  | 'refreshSavedPlaceSession'
  | 'reloadSavedPlaceSession'
  | 'confirmSavedPlaceSession'
  | 'login'
  | 'prepareSavedPlacePolicyConsent'
  | 'requestSavedPlaceFavoriteState'
  | 'requestSavedPlaceFavorite'
  | 'requestSavedPlaceVisitState'
  | 'createSavedPlaceLibraryIdempotencyKey'
  | 'currentSavedPlacePrincipalEpoch'
>;

export function SavedPlaceCardDetailFeature(props: SavedPlaceCardDetailFeatureProps) {
  const auth = useNativeAuth();
  return <NativeSavedPlaceCardDetailSession {...props} auth={auth} />;
}

// Linking.openURL uses its receiver internally; do not pass the unbound method.
const openNativeExternalUrl = (url: string): Promise<void> => Linking.openURL(url);

/** Internal session shared by the product entry and the explicitly gated zero-provider fixture. */
export function NativeSavedPlaceCardDetailSession({
  sheet,
  cardId,
  sourcePreview,
  initialPrincipalEpoch,
  onClose,
  onStartDirections,
  onDirectionsRequested,
  onReconfirmPlace,
  onOpenArchiveAuth,
  onRequestAuth,
  onFavoriteChanged,
  onVisitChanged,
  visitSession,
  onShareToCommunity,
  active = true,
  navigation,
  returnTarget,
  auth,
  openExternal = openNativeExternalUrl,
}: SavedPlaceCardDetailFeatureProps & {
  readonly auth: NativeDetailAuthPort;
  readonly openExternal?: (url: string) => Promise<unknown>;
}) {
  const [reduceMotion, setReduceMotion] = useState(true);
  const [motionResolved, setMotionResolved] = useState(false);
  const activeRef = useRef(auth.savedPlaceRuntimeActive);
  const sourceRef = useRef({ mounted: false, visible: !sheet || sheet.visible, auth });
  sourceRef.current.visible = !sheet || sheet.visible;
  sourceRef.current.auth = auth;
  useLayoutEffect(() => {
    sourceRef.current.mounted = true;
    return () => {
      sourceRef.current.mounted = false;
    };
  }, []);
  const foregroundGenerationRef = useRef(0);
  const requestOwnerRef = useRef<NativeSavedPlaceDetailRequestOwner | null>(null);

  const port = useMemo<NativeSavedPlaceCardDetailRuntimePort>(
    () => ({
      request: (dispatch, signal) => {
        const owner = Object.freeze(Object.create(null)) as NativeSavedPlaceDetailRequestOwner;
        requestOwnerRef.current = owner;
        return auth.requestSavedPlaceCardDetail(
          dispatch.path,
          dispatch.fence.cardId,
          signal,
          owner,
        );
      },
      recoverAuth: (intent, expectedPrincipalEpoch) =>
        intent.operation === 'refresh'
          ? auth.refreshSavedPlaceSession(expectedPrincipalEpoch)
          : auth.reloadSavedPlaceSession(expectedPrincipalEpoch),
      confirmSession: auth.confirmSavedPlaceSession,
      handoffAuth: async (intent, expectedPrincipalEpoch) => {
        if (onRequestAuth) {
          await onRequestAuth(intent.type !== 'LOGIN', expectedPrincipalEpoch);
          return;
        }
        if (intent.type === 'LOGIN') {
          onOpenArchiveAuth();
          await auth.login(returnTarget ?? (sheet ? 'map' : 'archive'));
          return;
        }
        onOpenArchiveAuth();
        await auth.prepareSavedPlacePolicyConsent(
          expectedPrincipalEpoch,
          returnTarget ?? (sheet ? 'map' : 'archive'),
        );
      },
      openExternal: async (url) => {
        const body = controller.snapshot().presentation;
        const action = [body?.providerMapAction, body?.directionsAction?.id === 'OPEN_NAVER_MAP' ? body.directionsAction : undefined]
          .find(candidate => candidate?.naver && candidate.url === url);
        const owner = controller.snapshot().principalEpoch;
        const isCurrent = () => sourceRef.current.mounted && sourceRef.current.visible && AppState.currentState === 'active'
          && sourceRef.current.auth.savedPlaceRuntimeActive && sourceRef.current.auth.currentSavedPlacePrincipalEpoch() === owner;
        if (!isCurrent()) return;
        if (action?.naver && action.url === url) await openNativeNaverMap({action: action.naver, name: body?.hero.title ?? '', address: body?.hero.location ?? '',
          isCurrent, canOpen: value => Linking.canOpenURL(value), open: openExternal});
        else await openExternal(url);
      },
      currentPlaceProjectionContext: auth.currentPlaceProjectionContext,
      currentNaverVisibility: auth.currentNaverVisibility,
      monotonicNow: () => performance.now(),
      now: Date.now,
      setTimeout: (callback, delayMs) => globalThis.setTimeout(callback, delayMs),
      clearTimeout: (handle) => globalThis.clearTimeout(handle),
      onBackToArchive: onClose,
      onDirectionsRequested,
      onPrincipalUnavailable: onClose,
    }),
    [auth, onClose, onOpenArchiveAuth, onRequestAuth, openExternal, sheet, returnTarget, onDirectionsRequested],
  );

  const [controller] = useState(
    () => new NativeSavedPlaceCardDetailController(initialPrincipalEpoch, cardId, port, true, auth.placeProfile),
  );
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const sourceDetails = controller.presentationDetails();
  const details = sourceDetails?.naverDirect == null ? sourceDetails : {...sourceDetails,
    naverDirect: projectNaverDirectSelectedPost(sourceDetails.naverDirect, state.presentation?.sourceInformation ?? [])};
  const projectionContext = useRef(auth.placeProjectionContext);
  useLayoutEffect(() => {
    if (projectionContext.current !== auth.placeProjectionContext) {
      projectionContext.current = auth.placeProjectionContext;
      controller.back();
    }
    if (auth.naverVisibility !== undefined) controller.applyNaverVisibility();
  }, [controller, auth.placeProjectionContext, auth.naverVisibility]);

  useLayoutEffect(() => {
    controller.updatePort(port);
    controller.updateReduceMotion(reduceMotion);
  }, [controller, port, reduceMotion]);

  useEffect(() => {
    let mounted = true;
    const apply = (value: boolean) => {
      if (!mounted) return;
      setReduceMotion(value);
      setMotionResolved(true);
    };
    void AccessibilityInfo.isReduceMotionEnabled().then(apply, () => apply(true));
    const subscription = AccessibilityInfo.addEventListener?.('reduceMotionChanged', apply);
    return () => {
      mounted = false;
      subscription?.remove?.();
    };
  }, []);

  useEffect(() => {
    if (
      motionResolved &&
      auth.savedPlaceRuntimeActive &&
      auth.state.phase === 'authenticated' &&
      !auth.state.policyAcceptanceRequired
    ) {
      controller.start(auth.savedPlacePrincipalEpoch);
    }
  }, [
    auth.savedPlacePrincipalEpoch,
    auth.savedPlaceRuntimeActive,
    auth.state,
    controller,
    motionResolved,
  ]);

  useLayoutEffect(() => {
    const wasActive = activeRef.current;
    const isActive = auth.savedPlaceRuntimeActive;
    activeRef.current = isActive;
    if (wasActive && !isActive) {
      controller.background(auth.savedPlacePrincipalEpoch);
      return;
    }
    if (!isActive) {
      if (controller.snapshot().principalEpoch !== auth.savedPlacePrincipalEpoch) {
        controller.background(auth.savedPlacePrincipalEpoch);
      }
      return;
    }
    const foreground = auth.savedPlaceForegroundResult;
    if (
      !wasActive &&
      foreground !== null &&
      foreground.generation > foregroundGenerationRef.current
    ) {
      if (!motionResolved) {
        activeRef.current = false;
        return;
      }
      foregroundGenerationRef.current = foreground.generation;
      controller.foreground(foreground, auth.savedPlacePrincipalEpoch);
      return;
    }
    const snapshot = state;
    if (wasActive && snapshot.principalEpoch !== auth.savedPlacePrincipalEpoch) {
      const cleanupMarker = auth.savedPlaceDetailAuthCleanupMarker;
      const currentRequestOwnsCleanup =
        cleanupMarker !== null &&
        cleanupMarker.owner === requestOwnerRef.current &&
        cleanupMarker.principalEpoch === auth.savedPlacePrincipalEpoch &&
        cleanupMarker.previousPrincipalEpoch === snapshot.principalEpoch &&
        snapshot.activeRequest?.fence.principalEpoch === snapshot.principalEpoch &&
        snapshot.canonicalCardId === snapshot.activeRequest.fence.cardId &&
        Object.is(cardId, snapshot.canonicalCardId);
      if (currentRequestOwnsCleanup) {
        controller.applyCurrentAuthCleanup(cleanupMarker);
        return;
      }
      controller.updatePrincipalEpoch(auth.savedPlacePrincipalEpoch);
      return;
    }
    controller.replaceCard(cardId, auth.savedPlacePrincipalEpoch);
  }, [
    auth.savedPlaceForegroundResult,
    auth.savedPlaceDetailAuthCleanupMarker,
    auth.savedPlacePrincipalEpoch,
    auth.savedPlaceRuntimeActive,
    cardId,
    controller,
    motionResolved,
    state,
  ]);

  const actionsPort = useMemo<NativeDetailActionsPort>(
    () => ({
      readFavorite: auth.requestSavedPlaceFavoriteState,
      writeFavorite: auth.requestSavedPlaceFavorite,
      readVisit: auth.requestSavedPlaceVisitState,
      currentPrincipalEpoch: auth.currentSavedPlacePrincipalEpoch,
      newIdempotencyKey: auth.createSavedPlaceLibraryIdempotencyKey,
      onFavoriteChanged,
    }),
    [auth, onFavoriteChanged],
  );
  const [actions] = useState(
    () =>
      new NativeDetailActionsController(
        typeof cardId === 'string' ? cardId : '',
        initialPrincipalEpoch,
        actionsPort,
      ),
  );
  actions.updatePort(actionsPort);
  const [visitRecorder] = useState(() =>
    visitSession?.forCard(typeof cardId === 'string' ? cardId : ''),
  );
  const visitRecord = useSyncExternalStore(
    visitRecorder?.subscribe ?? (() => () => undefined),
    visitRecorder?.snapshot ?? (() => undefined),
    visitRecorder?.snapshot ?? (() => undefined),
  );
  const privateActions = useSyncExternalStore(
    actions.subscribe,
    actions.snapshot,
    actions.snapshot,
  );
  const visitRecorderAllowed = state.presentation?.origin !== 'NAVER' || visitRecord?.locationVisit === true;
  const auxiliaryReady =
    active &&
    (auth.state.phase === 'authenticated' || auth.state.phase === 'refreshing') &&
    auth.savedPlaceRuntimeActive &&
    details !== null &&
    state.presentation !== null &&
    state.auth === null;
  const foreground = auth.savedPlaceForegroundResult;
  const acceptedAuxiliaryPrincipalEpoch =
    state.principalEpoch === auth.savedPlacePrincipalEpoch &&
    (auth.savedPlacePrincipalEpoch === initialPrincipalEpoch ||
      (foreground?.outcome === 'SAME' &&
        foreground.principalEpoch === auth.savedPlacePrincipalEpoch))
      ? auth.savedPlacePrincipalEpoch
      : null;
  const auxiliaryActionsEnabled =
    auth.state.phase === 'authenticated' &&
    auxiliaryReady &&
    acceptedAuxiliaryPrincipalEpoch !== null;
  useLayoutEffect(() => {
    if (!auxiliaryReady || acceptedAuxiliaryPrincipalEpoch === null) {
      actions.pause();
      return;
    }
    actions.rebindPrincipalEpoch(acceptedAuxiliaryPrincipalEpoch);
    actions.start();
  }, [acceptedAuxiliaryPrincipalEpoch, actions, auxiliaryReady]);
  const actionsMountEpoch = useRef(0);
  useLayoutEffect(() => {
    const epoch = ++actionsMountEpoch.current;
    return () =>
      queueMicrotask(() => {
        if (actionsMountEpoch.current === epoch) actions.dispose();
      });
  }, [actions]);
  useLayoutEffect(() => {
    visitRecorder?.activate(auxiliaryActionsEnabled && visitRecorderAllowed, () => {
      actions.retryVisit();
      onVisitChanged?.();
    });
    return () => visitRecorder?.activate(false);
  }, [actions, auxiliaryActionsEnabled, visitRecorderAllowed, onVisitChanged, visitRecorder]);

  useLayoutEffect(() => {
    if (sheet || navigation || !active) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      controller.back();
      return true;
    });
    return () => subscription.remove();
  }, [active, controller, navigation, sheet]);

  const controllerMountEpoch = useRef(0);
  useLayoutEffect(() => {
    const epoch = ++controllerMountEpoch.current;
    return () =>
      queueMicrotask(() => {
        if (controllerMountEpoch.current !== epoch) return;
        const dispose = () => controller.dispose();
        if (navigation?.disposeAfterPop) navigation.disposeAfterPop(dispose);
        else dispose();
      });
  }, [controller, navigation]);

  const render = (placeImages?: readonly PlaceImage[], shared?: import('@pinpop/shared').SharedEnrichmentItem) => {
    const onReconfirm = () => { controller.back(); onReconfirmPlace?.(state.presentation?.hero.title ?? ''); };
    const legacyEnrichmentControls = auth.sharedEnrichment && typeof cardId === 'string'
      ? <SharedEnrichmentControls client={auth.sharedEnrichment} cardId={cardId} item={shared}
          createKey={auth.createSavedPlaceLibraryIdempotencyKey} onReconfirm={onReconfirm} /> : undefined;
    const shownDetails = auth.sharedEnrichment && details ? {...details, naverDirect: shared?.enrichment ? projectNaverDirectInformation({enrichment: shared.enrichment.graph, freshness: shared.enrichment.freshness, fieldSummaries: 'fieldSummaries' in shared.enrichment ? shared.enrichment.fieldSummaries : undefined, practicalDetails: 'practicalDetails' in shared.enrichment ? shared.enrichment.practicalDetails : undefined}, Date.parse(shared.enrichment.freshness.evaluatedAt), false, shared.cacheState === 'STALE', state.presentation?.sourceInformation ?? []) : null} : details;
    const information = shownDetails?.naverDirect;
    const hasInformation = information != null && (information.description !== null
      || information.keywords.length > 0
      || information.fields.some(field => field.values.length > 0 || field.alternatives.length > 0
        || field.summary != null || field.empty === '해당 없음'));
    // DETAIL always carries an explicit graph or null. A SUMMARY cannot establish an empty result.
    const confirmedDetail = typeof cardId === 'string' && auth.sharedEnrichment?.hasCurrentDetail(cardId)
      && shared?.cardId === cardId && shared?.enrichment !== undefined
      && shared.cacheState !== 'REFRESHING' && (shared.enrichment === null || details !== null);
    const hasPhoto = placeImages?.some(image => image.url !== '') ?? false;
    const detailResult = confirmedDetail && typeof cardId === 'string' && auth.enrichmentIntents
      ? hasInformation || hasPhoto ? 'available'
        : auth.sharedEnrichment?.photoFallbackCardIds([cardId]).includes(cardId) ? 'empty' : undefined
      : undefined;
    const screenProps = {
      placeImages,
      informationLoading: auth.sharedEnrichment && typeof cardId === 'string'
        ? active && (!sheet || sheet.visible) && auth.sharedEnrichment.informationLoading(cardId)
        : undefined,
      informationEmpty: confirmedDetail && shared?.textStatus === 'EMPTY' && shared.textValidity === null,
      onImageDecodeFailure: auth.sharedEnrichment && typeof cardId === "string" ? (id: string) => auth.sharedEnrichment!.decodedFailed(cardId,id) : undefined,
      onImageSelectionChange: auth.sharedEnrichment && typeof cardId === "string" ? (id: string) => auth.sharedEnrichment!.selectImage(cardId,id) : undefined,
      placeImagesRevision: shared ? `${shared.incarnationId}:${shared.publicationRevision}` : undefined,
      sharedEnrichmentControls: auth.enrichmentIntents && typeof cardId === 'string'
        ? <DeferredEnrichmentControls client={auth.enrichmentIntents} cardId={cardId} ownerEpoch={auth.savedPlacePrincipalEpoch}
            active={auxiliaryReady && (!sheet || sheet.visible)} fallback={legacyEnrichmentControls}
            detailResult={detailResult} onReconfirm={onReconfirm} />
        : legacyEnrichmentControls,
      navigation,
      onAuthAction: () => controller.activateAuth(),
      onBack: () => controller.back(),
      onDirections: onStartDirections
        ? () => {
            const source = sourceRef.current;
            if (
              !source.mounted ||
              !source.visible ||
              AppState.currentState !== 'active' ||
              !source.auth.savedPlaceRuntimeActive ||
              source.auth.state.phase !== 'authenticated' ||
              source.auth.state.policyAcceptanceRequired ||
              source.auth.currentSavedPlacePrincipalEpoch() !== state.principalEpoch
            )
              return;
            const accepted = controller.directions(state);
            if (accepted !== null) onStartDirections(accepted);
          }
        : undefined,
      onExternal: (action: Parameters<typeof controller.activateExternal>[0]) =>
        controller.activateExternal(action),
      onPlaceholder: (controlId: Parameters<typeof controller.activatePlaceholder>[0]) => {
        const name = state.presentation?.hero.title;
        if (controlId === 'SHARE' && onShareToCommunity && typeof cardId === 'string' && name)
          onShareToCommunity({ cardId, name, categoryLabel: details?.categoryLabel ?? null, regionLabel: null });
        else controller.activatePlaceholder(controlId);
      },
      onRetry: () => controller.retry(),
      onToggle: (target: Parameters<typeof controller.toggle>[0]) => controller.toggle(target),
      reduceMotion,
      state: withNativeSourcePreview(state, sourcePreview, auth.currentSavedPlacePrincipalEpoch(),
        active && auth.savedPlaceRuntimeActive && auth.state.phase === 'authenticated' && (!sheet || sheet.visible)),
    };
    if (sheet) {
      const { SavedPlaceCardDetailSheetScreen } =
        require('./saved-place-card-detail-sheet-screen') as typeof import('./saved-place-card-detail-sheet-screen');
      return (
        <SavedPlaceCardDetailSheetScreen
          {...screenProps}
          auxiliaryActionsEnabled={auxiliaryActionsEnabled}
          details={shownDetails}
          sheet={sheet}
          favorite={privateActions.favorite}
          visit={privateActions.visit}
          visitRecord={visitRecorderAllowed ? visitRecord : undefined}
          onRecordVisit={visitRecorderAllowed ? visitRecorder?.record : undefined}
          onVisitSettings={
            'openSettings' in (visitRecorder ?? {})
              ? (visitRecorder as import('./location-visit-controller').NativeLocationVisitRecorder)
                  .openSettings
              : undefined
          }
          onLocationVisitRetry={
            'refresh' in (visitRecorder ?? {})
              ? (visitRecorder as import('./location-visit-controller').NativeLocationVisitRecorder)
                  .refresh
              : undefined
          }
          onCopyAddress={copyNativeSavedPlaceAddress}
          onFavorite={actions.activateFavorite}
          onVisitRetry={actions.retryVisit}
        />
      );
    }
    return (
      <SavedPlaceCardDetailScreen
        {...screenProps}
        auxiliaryActionsEnabled={auxiliaryActionsEnabled}
        details={shownDetails}
        favorite={privateActions.favorite}
        onCopyAddress={copyNativeSavedPlaceAddress}
        onFavorite={actions.activateFavorite}
        onVisitRetry={actions.retryVisit}
        visit={privateActions.visit}
        visitRecord={visitRecorderAllowed ? visitRecord : undefined}
        onRecordVisit={visitRecorderAllowed ? visitRecorder?.record : undefined}
        onVisitSettings={
          'openSettings' in (visitRecorder ?? {})
            ? (visitRecorder as import('./location-visit-controller').NativeLocationVisitRecorder)
                .openSettings
            : undefined
        }
        onLocationVisitRetry={
          'refresh' in (visitRecorder ?? {})
            ? (visitRecorder as import('./location-visit-controller').NativeLocationVisitRecorder)
                .refresh
            : undefined
        }
      />
    );
  };
  if (auth.sharedEnrichment) return <SharedEnrichmentQuery client={auth.sharedEnrichment} cardIds={typeof cardId === 'string' ? [cardId] : []} projection="DETAIL"
    active={active && (!sheet || sheet.visible) && auth.savedPlaceRuntimeActive && auth.state.phase === 'authenticated' && !auth.state.policyAcceptanceRequired}>
    {(photos, snapshot) => render(typeof cardId === 'string' ? photos[cardId]?.images ?? [] : [], typeof cardId === 'string' ? snapshot[cardId] : undefined)}
  </SharedEnrichmentQuery>;
  return auth.placeImagesEnabled === true ? (
    <SavedPlaceImagesQuery
      cardIds={typeof cardId === 'string' ? [cardId] : []}
      generation={cardId}
      ownerEpoch={state.principalEpoch}
      active={active && (!sheet || sheet.visible)}
      port={{
        ownerEpoch: auth.savedPlacePrincipalEpoch,
        ready:
          auth.savedPlaceRuntimeActive &&
          auth.state.phase === 'authenticated' &&
          !auth.state.policyAcceptanceRequired,
        currentOwner: () =>
          auth.savedPlaceRuntimeActive ? auth.currentSavedPlacePrincipalEpoch() : null,
        request: auth.requestSavedPlaceImages,
      }}
    >
      {(images) => render(typeof cardId === 'string' ? (images[cardId]?.images ?? []) : [])}
    </SavedPlaceImagesQuery>
  ) : (
    render()
  );
}
