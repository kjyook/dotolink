import type { NeutralMapPreview } from '@pinpop/shared/saved-place-map-preview';
import type { PageNavigation, PageStackComponent } from '../../components/layout/page-navigation';
import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from 'react';
import { BackHandler, Keyboard, StyleSheet, View } from 'react-native';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import type {
  SavedPlaceMapPreviewV2Collection,
  SavedPlaceMapPreviewRequest,
  SavedPlaceMapPreviewV2Response,
  SavedPlaceMapPreviewFailureReason,
} from '@pinpop/shared/saved-place-map-preview';
import { Text } from '../../components/ui';
import { deferSheetFocus } from './defer-sheet-focus';
import {
  RecentPlacesDrawer,
  RECENT_PLACES_PEEK_HEIGHT,
  type RenderRecentPlaceImages,
  type MapDrawerHistory,
} from './recent-places-drawer';
import { MapSummaryDismissSurface } from './summary-dismiss-surface';
import type {
  NativeSavedPlaceListFocusIntent,
  NativeSavedPlaceListFocusPresentation,
} from './native-saved-place-list-focus';
import { createSavedPlaceMapPreviewRuntime } from './saved-place-map-preview-runtime';
import { MapPlaceSheet, type RenderMapPlaceDetail } from './map-place-sheet';
import {
  NativeSavedPlaceWalkingRoutePanel,
  type NativeSavedPlaceWalkingRoutePanelLayout,
} from './saved-place-walking-route-panel';
import type { NativeSavedPlaceWalkingRouteOverlayLayout } from './saved-place-walking-route-layout';
import type {
  NativeSavedPlaceWalkingRouteRequestResult,
  NativeSavedPlaceWalkingRouteSnapshot,
} from './saved-place-walking-route-runtime';
import type { SavedPlaceWalkingRoutePosition } from '@pinpop/shared/saved-place-walking-route';
import type { NativeMapWalkingRoutePermissionPort } from './walking-route-permission/permission-port';

export interface NativeSavedPlaceMapPort {
  readonly settled: boolean;
  readonly authenticated: boolean;
  readonly active: boolean;
  readonly principalEpoch: number;
  readonly currentPrincipalEpoch: () => number | null;
  readonly walkingRoutePermission?: NativeMapWalkingRoutePermissionPort;
  readonly foreground: Readonly<
    | { generation: number; outcome: 'SAME'; principalEpoch: number }
    | { generation: number; outcome: 'CHANGED' | 'UNAVAILABLE' }
  > | null;
  readonly request: (
    request: SavedPlaceMapPreviewRequest,
    signal: AbortSignal,
  ) => Promise<
    | { kind: 'success'; response: SavedPlaceMapPreviewV2Response | NeutralMapPreview }
    | { kind: 'failure'; reason: SavedPlaceMapPreviewFailureReason }
  >;
  readonly requestWalkingRoute?: (
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlaceWalkingRouteRequestResult>;
}
export interface NativeSavedPlaceMapHostProps {
  readonly NativeSheet?: import('../../components/layout/map-sheet-presentation').NativeMapSheetComponent;
  readonly nativeSheetMode?: 'list-and-summary' | 'summary-only';
  readonly navigationFooter?: ReactNode;
  readonly renderPlaceImages?: RenderRecentPlaceImages;
  readonly history?: MapDrawerHistory;
  readonly PageStack?: PageStackComponent;
  readonly pageStackActive?: boolean;
  readonly secondaryPageCovered?: boolean;
  readonly renderListControlInMap?: boolean;
  readonly onLocationCoveredChange?: (covered: boolean, mapInteractive?: boolean) => void;
  readonly port?: NativeSavedPlaceMapPort;
  readonly renderSummary?: (props: {
    visible?: boolean;
    nativeSheet?: boolean;
    nativeSheetExpanded?: boolean;
    onPresentationCoveredChange?: (covered: boolean) => void;
    cardId: string;
    preview: import('@pinpop/shared/saved-place-map-preview').SavedPlaceMapPreviewText;
    onClose: () => void;
    onDetail: () => void;
    onExpand?: () => void;
    onWalking?: () => void;
    onVisibleHeightChange: (height: number) => void;
  }) => ReactNode;
  readonly invalidationGeneration?: number;
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly onSheetOpenChange?: (open: boolean) => void;
  readonly walkingRouteSnapshot?: NativeSavedPlaceWalkingRouteSnapshot;
  readonly detailDirectionsIntent?: Readonly<{ generation: number; cardId: string }> | null;
  readonly onDetailWalkingRouteRequest?: (cardId: string) => void;
  readonly mapFocusRef?: import('react').RefObject<View | null>;
  readonly onWalkingRouteRequest?: (cardId: string) => void;
  readonly onWalkingRouteConfirmDisclosure?: () => void;
  readonly onWalkingRouteCancelDisclosure?: () => void;
  readonly onWalkingRouteRetry?: () => void;
  readonly onWalkingRouteClear?: () => void;
  readonly onWalkingRouteDestinationChange?: (cardId: string) => void;
  readonly onWalkingRouteRenderFailure?: (generation: number) => void;
  readonly children: (
    collection: SavedPlaceMapPreviewV2Collection | null,
    onSelect: (cardId: string) => void,
    covered: boolean,
    walkingRouteSnapshot?: NativeSavedPlaceWalkingRouteSnapshot,
    onWalkingRouteRenderFailure?: (generation: number) => void,
    walkingRouteOverlayLayout?: NativeSavedPlaceWalkingRouteOverlayLayout,
    loadingPresentation?: NativeSavedPlaceLoadingPresentation,
    listFocus?: NativeSavedPlaceListFocusPresentation,
    onWalkingRouteFrameSpaceUnavailable?: (generation: number) => boolean,
    onMapViewportHeightChange?: (height: number) => void,
    listControl?: ReactNode,
    recentPlacesInteraction?: NativeRecentPlacesInteraction,
  ) => ReactNode;
}
export interface NativeRecentPlacesInteraction {
  readonly height: number;
  readonly allowsMapControls?: boolean;
  readonly ControlPosition?: import('../../components/layout/map-sheet-presentation').NativeMapControlPosition;
  readonly onOverlayCoveredChange?: (covered: boolean) => void;
  readonly onMapTouchChange: (touching: boolean) => void;
}
export interface NativeSavedPlaceLoadingPresentation {
  readonly loading: boolean;
  readonly failed: boolean;
  readonly onRetry: () => void;
  readonly notice?: string | null;
  readonly reloadAvailable?: boolean;
}
export function NativeSavedPlaceMapHost({
  PageStack,
  NativeSheet,
  nativeSheetMode = 'list-and-summary',
  navigationFooter,
  pageStackActive = true,
  secondaryPageCovered = false,
  port,
  children,
  renderListControlInMap = false,
  renderDetail,
  renderSummary,
  renderPlaceImages,
  history,
  invalidationGeneration,
  onExpandedChange,
  onSheetOpenChange,
  walkingRouteSnapshot,
  onWalkingRouteRequest,
  detailDirectionsIntent,
  onDetailWalkingRouteRequest,
  mapFocusRef,
  onWalkingRouteConfirmDisclosure,
  onWalkingRouteCancelDisclosure,
  onWalkingRouteRetry,
  onWalkingRouteClear,
  onWalkingRouteDestinationChange,
  onWalkingRouteRenderFailure,
  onLocationCoveredChange,
}: NativeSavedPlaceMapHostProps) {
  const summaryOnly = Boolean(NativeSheet) && nativeSheetMode === 'summary-only';
  const nativeListSheet = Boolean(NativeSheet) && !summaryOnly;
  const portRef = useRef(port);
  portRef.current = port;
  const [runtime] = useState(() =>
    createSavedPlaceMapPreviewRuntime({
      currentAuthenticatedPrincipalEpoch: () => {
        const current = portRef.current;
        return current?.authenticated && current.active ? current.currentPrincipalEpoch() : null;
      },
      request: (request, signal) =>
        portRef.current?.request(request, signal ?? new AbortController().signal) ??
        Promise.resolve({ kind: 'failure', reason: 'AUTH' }),
    }),
  );
  const snapshot = useSyncExternalStore(runtime.subscribe, runtime.snapshot, runtime.snapshot);
  const appliedMutation = useRef(invalidationGeneration);
  const mutationCollection = useRef<{
    epoch: number;
    collection: SavedPlaceMapPreviewV2Collection;
  } | null>(null);
  const initial = useRef(false);
  const resumeEpoch = useRef<number | null>(null);
  const last = useRef({
    epoch: port?.principalEpoch,
    active: port?.active,
    foreground: port?.foreground?.generation ?? 0,
  });
  useLayoutEffect(() => {
    const previous = last.current;
    const current = portRef.current;
    last.current = {
      epoch: current?.principalEpoch,
      active: current?.active,
      // Unsettled auth must not consume a foreground event before it can run.
      foreground: previous.foreground,
    };
    if (!current) {
      resumeEpoch.current = null;
      runtime.clear('principal-change');
      return;
    }
    if (!current.active) {
      if (previous.active && current.authenticated && previous.epoch === current.principalEpoch)
        resumeEpoch.current = current.principalEpoch;
      if (!current.authenticated || previous.epoch !== current.principalEpoch)
        resumeEpoch.current = null;
      runtime.clear('native-background');
      return;
    }
    if (initial.current && (!current.authenticated || previous.epoch !== current.principalEpoch)) {
      resumeEpoch.current = null;
      runtime.clear('principal-change');
    }
    if (!current.settled) return;
    last.current.foreground = current.foreground?.generation ?? previous.foreground;
    if (!initial.current) {
      initial.current = true;
      if (current.authenticated) runtime.start(current.principalEpoch);
      return;
    }
    if (current.foreground && current.foreground.generation > previous.foreground) {
      resumeEpoch.current = null;
      runtime.clear('principal-change');
      if (
        current.authenticated &&
        current.foreground.outcome === 'SAME' &&
        current.foreground.principalEpoch === current.principalEpoch
      )
        runtime.foreground(current.principalEpoch);
    } else if (current.authenticated && resumeEpoch.current === current.principalEpoch) {
      resumeEpoch.current = null;
      runtime.start(current.principalEpoch);
    }
  }, [
    port?.settled,
    port?.authenticated,
    port?.active,
    port?.principalEpoch,
    port?.foreground,
    runtime,
  ]);
  const runtimeMountEpoch = useRef(0);
  useLayoutEffect(() => {
    const epoch = ++runtimeMountEpoch.current;
    return () =>
      queueMicrotask(() => {
        if (runtimeMountEpoch.current === epoch) runtime.dispose();
      });
  }, [runtime]);
  const liveCollection =
    port?.authenticated && port.active && port.principalEpoch === snapshot.principalEpoch
      ? snapshot.collection
      : null;
  const retained = mutationCollection.current;
  const collection =
    liveCollection ??
    (port?.active && port.authenticated && retained?.epoch === port.principalEpoch
      ? retained.collection
      : null);
  useLayoutEffect(() => {
    if (appliedMutation.current === invalidationGeneration) return;
    appliedMutation.current = invalidationGeneration;
    const p = portRef.current;
    if (p?.active && p.authenticated) {
      if (collection) mutationCollection.current = { epoch: p.principalEpoch, collection };
      runtime.foreground(p.principalEpoch);
    }
  }, [invalidationGeneration, runtime, collection]);
  const [selection, setSelection] = useState<{
    id: string;
    generation: number;
    fromList: boolean;
  } | null>(null);
  useLayoutEffect(() => {
    if (
      !port?.active ||
      !port.authenticated ||
      mutationCollection.current?.epoch !== port.principalEpoch
    ) {
      mutationCollection.current = null;
      return;
    }
    if (liveCollection) {
      if (selection)
        setSelection(
          liveCollection.previewByCardId.has(selection.id)
            ? { ...selection, generation: snapshot.traversalGeneration }
            : null,
        );
      mutationCollection.current = null;
    }
  }, [
    liveCollection,
    port?.active,
    port?.authenticated,
    port?.principalEpoch,
    snapshot.traversalGeneration,
  ]);
  const [listIntent, setListIntent] = useState<NativeSavedPlaceListFocusIntent | null>(null);
  const nextListIntent = useRef(0);
  const [sheetSelectionRevision, setSheetSelectionRevision] = useState(0);
  const [nativePresentedIntent, setNativePresentedIntent] = useState<number | null>(null);
  const [nativeFocusLayout, setNativeFocusLayout] = useState<{
    intent: number;
    height: number;
  } | null>(null);
  const cancelledFocus = useRef<number | null>(null);
  const [listHeaderHeight, setListHeaderHeight] = useState(62);
  const focusContext = useRef({ selection, listIntent, expanded: false });
  const seenDirectionsGeneration = useRef<number | null>(null);
  const supplementarySelection = useRef<Readonly<{ generation: number; cardId: string }> | null>(
    null,
  );
  const [expanded, setExpanded] = useState(false);
  const [listOpen, setListOpen] = useState(false);
  const historySelected = history?.selected === true;
  const [listSearching, setListSearching] = useState(false);
  const lastListOwner = useRef<number | null>(null);
  const listOpenRef = useRef(listOpen);
  listOpenRef.current = listOpen;
  const [summaryOpen, setSummaryOpen] = useState(true);
  const [nativeSheetLayout, setNativeSheetLayout] = useState<{
    height: number;
    revision: number;
    generation: number;
    selected: boolean;
  } | null>(null);
  const sheetContext = useRef({ revision: sheetSelectionRevision, selected: false, active: false, covered: false });
  const [collapseRevision, setCollapseRevision] = useState(0);
  const [mapOverlay, setMapOverlay] = useState<{ epoch: number; covered: boolean } | null>(null);
  const [summaryOverlay, setSummaryOverlay] = useState<{
    epoch: number;
    revision: number;
    covered: boolean;
  } | null>(null);
  const mapOverlayCovered =
    mapOverlay?.epoch === port?.principalEpoch && mapOverlay?.covered === true;
  const summaryOverlayCovered =
    summaryOverlay?.epoch === port?.principalEpoch &&
    summaryOverlay?.revision === sheetSelectionRevision &&
    summaryOverlay?.covered === true;
  const onMapOverlayCoveredChange = useCallback(
    (covered: boolean) => {
      const epoch = port?.principalEpoch;
      if (epoch === undefined || portRef.current?.principalEpoch !== epoch) return;
      if (covered && focusContext.current.listIntent)
        cancelledFocus.current = focusContext.current.listIntent.id;
      setMapOverlay((old) =>
        old?.epoch === epoch && old.covered === covered ? old : { epoch, covered },
      );
    },
    [port?.principalEpoch],
  );
  const onSummaryOverlayCoveredChange = useCallback(
    (covered: boolean) => {
      const epoch = port?.principalEpoch;
      if (
        epoch === undefined ||
        portRef.current?.principalEpoch !== epoch ||
        sheetContext.current.revision !== sheetSelectionRevision
      )
        return;
      if (covered && focusContext.current.listIntent)
        cancelledFocus.current = focusContext.current.listIntent.id;
      setSummaryOverlay((old) =>
        old?.epoch === epoch && old.revision === sheetSelectionRevision && old.covered === covered
          ? old
          : { epoch, revision: sheetSelectionRevision, covered },
      );
    },
    [port?.principalEpoch, sheetSelectionRevision],
  );

  const mapContainer = useRef<View>(null);
  const walkingRouteTrigger = useRef<View>(null);
  const walkingRouteFocusFallback = useRef<View>(null);
  const walkingRouteFocusCleanup = useRef<(() => void) | null>(null);
  const [walkingRouteSheetLayout, setWalkingRouteSheetLayout] = useState<{
    readonly cardId: string;
    readonly height: number;
    readonly generation: number;
    readonly intentId: number | null;
  } | null>(null);
  const [walkingRoutePanelLayout, setWalkingRoutePanelLayout] =
    useState<NativeSavedPlaceWalkingRoutePanelLayout | null>(null);
  const [mapViewportHeight, setMapViewportHeight] = useState<number | null>(null);
  const recordMapViewportHeight = useCallback((height: number) => {
    if (!Number.isFinite(height) || height <= 0) return;
    setMapViewportHeight((current) => (current === height ? current : height));
  }, []);
  const restoreMapFocus = useRef(false);
  const sheetOpen = useRef(false);
  const publishSheetOpen = useCallback(
    (open: boolean) => {
      if (sheetOpen.current === open) return;
      sheetOpen.current = open;
      onSheetOpenChange?.(open);
    },
    [onSheetOpenChange],
  );
  const selectedId =
    (selection?.generation === snapshot.traversalGeneration ||
      mutationCollection.current !== null) &&
    selection &&
    collection?.previewByCardId.has(selection.id)
      ? selection.id
      : null;
  useEffect(() => {
    if (!collection || selectedId || !listOpen) setListSearching(false);
  }, [collection, selectedId, listOpen]);
  sheetContext.current = {
    revision: sheetSelectionRevision,
    selected: selectedId !== null,
    covered: mapOverlayCovered || summaryOverlayCovered,
    active:
      port?.active === true &&
      pageStackActive &&
      !expanded &&
      !walkingRouteSnapshot?.disclosureOpen,
  };
  const nativeSheetHeight =
    nativeSheetLayout?.revision === sheetSelectionRevision &&
    nativeSheetLayout.generation === snapshot.traversalGeneration &&
    nativeSheetLayout.selected === (selectedId !== null)
      ? nativeSheetLayout.height
      : null;
  const recordWalkingRouteSheetHeight = useCallback(
    (cardId: string, generation: number, height: number, intentId: number | null) => {
      if (runtime.snapshot().traversalGeneration !== generation) return;
      const context = focusContext.current;
      if (
        context.selection?.id !== cardId ||
        context.selection.generation !== generation ||
        (context.listIntent?.id ?? null) !== intentId
      )
        return;
      setWalkingRouteSheetLayout((current) =>
        current?.cardId === cardId &&
        current.generation === generation &&
        current.intentId === intentId &&
        current.height === height
          ? current
          : { cardId, generation, height, intentId },
      );
    },
    [runtime],
  );
  focusContext.current = { selection, listIntent, expanded };
  const isListFocusCurrent = useCallback(
    (intent: NativeSavedPlaceListFocusIntent) => {
      const current = portRef.current;
      const state = runtime.snapshot();
      const context = focusContext.current;
      return (
        current?.active === true &&
        current.authenticated &&
        current.currentPrincipalEpoch() === intent.principalEpoch &&
        current.principalEpoch === intent.principalEpoch &&
        state.principalEpoch === intent.principalEpoch &&
        state.traversalGeneration === intent.traversalGeneration &&
        state.collection === collection &&
        context.listIntent?.id === intent.id &&
        cancelledFocus.current !== intent.id &&
        context.selection?.id === intent.cardId &&
        context.selection.generation === intent.traversalGeneration &&
        !context.expanded
      );
    },
    [collection, runtime],
  );
  const onNativeSheetPresented = useCallback(
    (revision: number, height?: number) => {
      const intent = focusContext.current.listIntent;
      if (intent?.id !== revision || !isListFocusCurrent(intent)) return;
      if (height !== undefined && Number.isFinite(height) && height > 0)
        setNativeFocusLayout((old) =>
          old?.intent === revision ? old : { intent: revision, height },
        );
      setNativePresentedIntent(revision);
    },
    [isListFocusCurrent],
  );
  const listFocus = useMemo<NativeSavedPlaceListFocusPresentation>(
    () => ({
      intent: selectedId === listIntent?.cardId ? listIntent : null,
      presentationReady: !NativeSheet || nativePresentedIntent === listIntent?.id,
      summaryHeight:
        NativeSheet && nativeFocusLayout && nativeFocusLayout.intent === listIntent?.id
          ? nativeFocusLayout!.height
          : !expanded &&
              walkingRouteSheetLayout?.cardId === selectedId &&
              walkingRouteSheetLayout.generation === snapshot.traversalGeneration &&
              walkingRouteSheetLayout.intentId === (listIntent?.id ?? null)
            ? walkingRouteSheetLayout.height
            : null,
      isCurrent: isListFocusCurrent,
    }),
    [
      NativeSheet,
      nativePresentedIntent,
      nativeFocusLayout,
      expanded,
      isListFocusCurrent,
      listIntent,
      selectedId,
      snapshot.traversalGeneration,
      walkingRouteSheetLayout,
    ],
  );
  const recordWalkingRoutePanelLayout = useCallback(
    (layout: NativeSavedPlaceWalkingRoutePanelLayout) => {
      setWalkingRoutePanelLayout((current) =>
        current?.generation === layout.generation &&
        current.phase === layout.phase &&
        current.height === layout.height
          ? current
          : layout,
      );
    },
    [],
  );
  const walkingRouteOverlayLayout = useMemo<
    NativeSavedPlaceWalkingRouteOverlayLayout | undefined
  >(() => {
    const route = walkingRouteSnapshot?.route;
    if (
      route?.phase !== 'READY' ||
      walkingRoutePanelLayout?.generation !== route.generation ||
      walkingRoutePanelLayout.phase !== 'READY' ||
      walkingRoutePanelLayout.height <= 0
    ) {
      return undefined;
    }
    if (selectedId === null) {
      return { panelHeight: walkingRoutePanelLayout.height, sheetHeight: 0 };
    }
    if (
      route.cardId !== selectedId ||
      walkingRouteSheetLayout?.cardId !== selectedId ||
      walkingRouteSheetLayout.height <= 0
    ) {
      return undefined;
    }
    return {
      panelHeight: walkingRoutePanelLayout.height,
      sheetHeight: walkingRouteSheetLayout.height,
    };
  }, [selectedId, walkingRoutePanelLayout, walkingRouteSheetLayout, walkingRouteSnapshot?.route]);
  useLayoutEffect(() => {
    if (!detailDirectionsIntent) {
      supplementarySelection.current = null;
      return;
    }
    if (seenDirectionsGeneration.current !== detailDirectionsIntent.generation) {
      seenDirectionsGeneration.current = detailDirectionsIntent.generation;
      supplementarySelection.current = detailDirectionsIntent;
      setExpanded(false);
      setListOpen(false);
      if (selection?.id !== detailDirectionsIntent.cardId) setSelection(null);
    }
    const pending = supplementarySelection.current;
    if (pending && snapshot.phase === 'READY' && collection) {
      supplementarySelection.current = null;
      if (collection.previewByCardId.has(pending.cardId)) {
        setSelection({
          id: pending.cardId,
          generation: snapshot.traversalGeneration,
          fromList: false,
        });
        setListIntent(null);
      }
    }
  }, [
    detailDirectionsIntent,
    collection,
    snapshot.phase,
    snapshot.traversalGeneration,
    selection?.id,
  ]);
  const restoreWalkingRouteFocus = useCallback(() => {
    walkingRouteFocusCleanup.current?.();
    walkingRouteFocusCleanup.current = deferSheetFocus(
      () =>
        walkingRouteTrigger.current ??
        walkingRouteFocusFallback.current ??
        mapFocusRef?.current ??
        mapContainer.current,
    );
  }, [mapFocusRef]);
  const cancelWalkingRouteDisclosure = useCallback(() => {
    supplementarySelection.current = null;
    onWalkingRouteCancelDisclosure?.();
    restoreWalkingRouteFocus();
  }, [onWalkingRouteCancelDisclosure, restoreWalkingRouteFocus]);
  const clearWalkingRoute = useCallback(() => {
    supplementarySelection.current = null;
    onWalkingRouteClear?.();
    restoreWalkingRouteFocus();
  }, [onWalkingRouteClear, restoreWalkingRouteFocus]);
  useLayoutEffect(
    () => () => {
      walkingRouteFocusCleanup.current?.();
    },
    [],
  );
  const close = useCallback(() => {
    supplementarySelection.current = null;
    publishSheetOpen(false);
    restoreMapFocus.current = true;
    setSelection(null);
    setListIntent(null);
    setExpanded(false);
    setCollapseRevision((value) => value + 1);
  }, [publishSheetOpen]);
  const closeSheetForWalkingRouteFrame = useCallback(
    (generation: number): boolean => {
      if (
        walkingRouteSnapshot?.route.phase !== 'READY' ||
        walkingRouteSnapshot.route.generation !== generation ||
        selectedId === null
      )
        return false;
      publishSheetOpen(false);
      restoreMapFocus.current = true;
      setSelection(null);
      setListIntent(null);
      setExpanded(false);
      setWalkingRouteSheetLayout(null);
      return true;
    },
    [publishSheetOpen, selectedId, walkingRouteSnapshot?.route],
  );
  useLayoutEffect(() => {
    if (selectedId || listOpen || !collection || !restoreMapFocus.current) return;
    restoreMapFocus.current = false;
    return deferSheetFocus(() => mapContainer.current);
  }, [selectedId, listOpen, collection]);
  const closeList = useCallback(() => {
    restoreMapFocus.current = true;
    setListOpen(false);
    setCollapseRevision((value) => value + 1);
  }, []);
  useLayoutEffect(() => {
    if (!collection) {
      publishSheetOpen(false);
      setSelection(null);
      setListIntent(null);
      if (!historySelected) setListOpen(false);
      setSummaryOpen(true);
      setExpanded(false);
    }
  }, [collection, historySelected, publishSheetOpen]);
  useLayoutEffect(() => {
    onExpandedChange?.(selectedId !== null && expanded);
  }, [expanded, selectedId, onExpandedChange]);
  useLayoutEffect(() => () => onExpandedChange?.(false), [onExpandedChange]);
  useLayoutEffect(() => {
    publishSheetOpen(selectedId !== null);
  }, [publishSheetOpen, selectedId]);
  useLayoutEffect(() => () => publishSheetOpen(false), [publishSheetOpen]);
  useLayoutEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (summaryOnly && (!port?.active || !pageStackActive || mapOverlayCovered || summaryOverlayCovered))
        return false;
      if (walkingRouteSnapshot?.disclosureOpen) {
        cancelWalkingRouteDisclosure();
        return true;
      }
      if (listOpen) {
        closeList();
        return true;
      }
      if (
        walkingRouteSnapshot?.route.phase !== undefined &&
        walkingRouteSnapshot.route.phase !== 'IDLE'
      ) {
        clearWalkingRoute();
        return true;
      }
      if (selectedId && !expanded) {
        if (summaryOnly && summaryOpen) {
          setSummaryOpen(false);
          return true;
        }
        close();
        return true;
      }
      return false;
    });
    return () => subscription.remove();
  }, [
    close,
    closeList,
    expanded,
    listOpen,
    cancelWalkingRouteDisclosure,
    clearWalkingRoute,
    selectedId,
    walkingRouteSnapshot?.disclosureOpen,
    walkingRouteSnapshot?.route.phase,
    summaryOnly,
    summaryOpen,
    port?.active,
    pageStackActive,
    mapOverlayCovered,
    summaryOverlayCovered,
  ]);
  const select = (id: string, fromList = false) => {
    const current = portRef.current;
    const state = runtime.snapshot();
    if (
      !collection?.previewByCardId.has(id) ||
      state.collection !== collection ||
      !current?.active ||
      !current.authenticated ||
      current.currentPrincipalEpoch() !== state.principalEpoch
    )
      return;
    supplementarySelection.current = null;
    if (summaryOnly) sheetContext.current.active = false;
    setSheetSelectionRevision((value) => value + 1);
    onWalkingRouteDestinationChange?.(id);
    publishSheetOpen(true);
    setListOpen(false);
    setSummaryOpen(!summaryOnly);
    setExpanded(false);
    if (NativeSheet || selectedId !== id) setWalkingRouteSheetLayout(null);
    setSelection({ id, generation: snapshot.traversalGeneration, fromList });
    const intent =
      collection.dispositionByCardId.get(id) === 'MAP_PIN'
        ? {
            id: ++nextListIntent.current,
            cardId: id,
            principalEpoch: current.principalEpoch,
            traversalGeneration: snapshot.traversalGeneration,
          }
        : null;
    setListIntent(intent);
    if (!NativeSheet && selectedId === id)
      setWalkingRouteSheetLayout((layout) =>
        layout?.cardId === id && layout.generation === snapshot.traversalGeneration
          ? { ...layout, intentId: intent?.id ?? null }
          : null,
      );
  };
  const phase = !port?.authenticated ? 'NO_SESSION' : snapshot.phase;
  const notice =
    phase === 'NO_SESSION' && !port?.authenticated && port?.settled !== false
      ? '로그인하면 저장한 장소를 지도에서 볼 수 있어요.'
      : null;
  const locationCovered =
    Boolean(selectedId) || listOpen || walkingRouteSnapshot?.disclosureOpen === true;
  // This is the sheet geometry's ability to host map controls. Page activity
  // separately gates every control; a secondary cover must not retire layout.
  const mapInteractive =
    Boolean(NativeSheet) &&
    (!summaryOnly || selectedId !== null) &&
    !expanded &&
    walkingRouteSnapshot?.disclosureOpen !== true;
  useLayoutEffect(
    () => onLocationCoveredChange?.(locationCovered, mapInteractive),
    [locationCovered, mapInteractive, onLocationCoveredChange],
  );
  const retry = () => {
    const current = portRef.current;
    if (current?.authenticated && current.active) runtime.retry(current.principalEpoch);
  };
  const onMapTouchChange = (touching: boolean) => {
    const current = portRef.current;
    if (
      !current?.active ||
      !pageStackActive ||
      !collection ||
      runtime.snapshot().collection !== collection ||
      current.currentPrincipalEpoch() !== snapshot.principalEpoch
    )
      return;
    if (!touching) return;
    Keyboard.dismiss();
    const intent = focusContext.current.listIntent;
    if (intent) cancelledFocus.current = intent.id;
    if (!selectedId && listOpenRef.current) {
      listOpenRef.current = false;
      setListOpen(false);
      setCollapseRevision((value) => value + 1);
    }
  };
  const listControl =
    (collection || (history && port?.authenticated)) && !selectedId && !walkingRouteSnapshot?.disclosureOpen ? (
      <RecentPlacesDrawer
        key={history ? `list:${port?.principalEpoch}` : `${port?.principalEpoch}:${snapshot.traversalGeneration}`}
        collection={collection}
        history={history}
        unavailablePlaces={
          <Text style={{ paddingVertical: 14, color: tokens.textSecondary }} accessibilityLiveRegion="polite">
            {phase === 'ERROR' ? '저장한 장소를 불러오지 못했어요.' : '저장한 장소를 불러오는 중'}
          </Text>
        }
        expanded={listOpen}
        mapTouching={false}
        onExpandedChange={(value) => {
          setListOpen(value);
          if (!value) setCollapseRevision((revision) => revision + 1);
        }}
        onSelect={(id) => select(id, true)}
        renderPlaceImages={renderPlaceImages}
        ownerEpoch={port?.principalEpoch}
        generation={invalidationGeneration ?? 0}
        viewportHeight={mapViewportHeight}
        handleRef={mapContainer}
        active={
          !mapOverlayCovered &&
          !summaryOverlayCovered &&
          port?.active === true &&
          pageStackActive &&
          !expanded
        }
        nativeSheet={nativeListSheet}
        onSearchModeChange={setListSearching}
        onHeaderHeightChange={(height) => {
          if (Number.isFinite(height) && height > 0) setListHeaderHeight(height);
        }}
      />
    ) : null;
  const basePage = (
    <View style={styles.root}>
      <View
        accessibilityElementsHidden={walkingRouteSnapshot?.disclosureOpen === true}
        importantForAccessibility={
          walkingRouteSnapshot?.disclosureOpen === true ? 'no-hide-descendants' : 'auto'
        }
        pointerEvents={walkingRouteSnapshot?.disclosureOpen === true ? 'none' : 'auto'}
        style={styles.content}
      >
        {children(
          collection,
          select,
          expanded ||
            (Boolean(renderSummary) && selectedId !== null) ||
            listOpen ||
            walkingRouteSnapshot?.disclosureOpen === true,
          walkingRouteSnapshot,
          onWalkingRouteRenderFailure,
          walkingRouteOverlayLayout,
          {
            loading: phase === 'LOADING',
            failed: phase === 'ERROR' && port?.settled === true,
            onRetry: retry,
            notice,
            reloadAvailable:
              phase === 'NO_SESSION' && port?.authenticated === true && port.settled && port.active,
          },
          listFocus,
          closeSheetForWalkingRouteFrame,
          recordMapViewportHeight,
          renderListControlInMap && !nativeListSheet ? listControl : undefined,
          {
            height:
              NativeSheet && (!summaryOnly || selectedId !== null) && nativeSheetHeight !== null
                ? nativeSheetHeight
                : listControl
                  ? listOpen
                    ? (mapViewportHeight ?? 600) * 0.74
                    : RECENT_PLACES_PEEK_HEIGHT
                  : 0,
            allowsMapControls: mapInteractive,
            ControlPosition: summaryOnly && !selectedId ? undefined : NativeSheet?.ControlPosition,
            onOverlayCoveredChange: onMapOverlayCoveredChange,
            onMapTouchChange,
          },
        )}
        {!renderListControlInMap && !nativeListSheet ? listControl : null}
        {!NativeSheet && collection && selectedId && renderSummary && (!expanded || PageStack) ? (
          <MapSummaryDismissSurface visible={!expanded} onClose={close}>
            {renderSummary({
              visible: !expanded,
              cardId: selectedId,
              preview: collection.previewByCardId.get(selectedId)!,
              onClose: close,
              onDetail: () => setExpanded(true),
              onWalking: onWalkingRouteRequest
                ? () => onWalkingRouteRequest(selectedId)
                : undefined,
              onVisibleHeightChange: (height) =>
                recordWalkingRouteSheetHeight(
                  selectedId,
                  snapshot.traversalGeneration,
                  height,
                  listIntent?.id ?? null,
                ),
            })}
          </MapSummaryDismissSurface>
        ) : null}
        {collection && selectedId && !renderSummary ? (
          <MapPlaceSheet
            key={`${snapshot.traversalGeneration}:${selectedId}`}
            cardId={selectedId}
            preview={collection.previewByCardId.get(selectedId)!}
            onClose={close}
            onExpandedChange={setExpanded}
            accessibilityViewIsModal={
              walkingRouteSnapshot === undefined || walkingRouteSnapshot.route.phase === 'IDLE'
            }
            onVisibleHeightChange={(height) =>
              recordWalkingRouteSheetHeight(
                selectedId,
                snapshot.traversalGeneration,
                height,
                listIntent?.id ?? null,
              )
            }
            walkingRouteControlRef={walkingRouteTrigger}
            focusReturnRef={walkingRouteFocusFallback}
            onWalkingRouteRequest={
              onWalkingRouteRequest === undefined
                ? undefined
                : () => onWalkingRouteRequest(selectedId)
            }
            onDetailWalkingRouteRequest={onDetailWalkingRouteRequest}
            renderDetail={renderDetail}
          />
        ) : null}
        {selectedId &&
        selection?.fromList &&
        !expanded &&
        collection?.dispositionByCardId.get(selectedId) === 'ACCESSIBLE_LIST_ONLY' ? (
          <View
            style={[styles.listOnlyNotice, { bottom: (walkingRouteSheetLayout?.height ?? 0) + 12 }]}
            accessibilityLiveRegion="polite"
          >
            <Text style={styles.listOnlyNoticeText}>이 장소는 지도에 표시할 수 없어요</Text>
          </View>
        ) : null}
      </View>
      {walkingRouteSnapshot === undefined ||
      onWalkingRouteConfirmDisclosure === undefined ||
      onWalkingRouteCancelDisclosure === undefined ||
      onWalkingRouteRetry === undefined ||
      onWalkingRouteClear === undefined ? null : (
        <NativeSavedPlaceWalkingRoutePanel
          snapshot={walkingRouteSnapshot}
          onConfirmDisclosure={onWalkingRouteConfirmDisclosure}
          onCancelDisclosure={cancelWalkingRouteDisclosure}
          onRetry={onWalkingRouteRetry}
          onClear={clearWalkingRoute}
          onLayoutHeight={recordWalkingRoutePanelLayout}
          mapViewportHeight={mapViewportHeight}
        />
      )}
    </View>
  );
  const isCurrentSummary = () => {
    const current = portRef.current;
    return current?.active === true && current.authenticated && pageStackActive &&
      current.currentPrincipalEpoch() === snapshot.principalEpoch && current.principalEpoch === snapshot.principalEpoch &&
      runtime.snapshot().collection === collection &&
      runtime.snapshot().traversalGeneration === snapshot.traversalGeneration &&
      sheetContext.current.revision === sheetSelectionRevision &&
      sheetContext.current.selected && sheetContext.current.active && !sheetContext.current.covered &&
      !focusContext.current.expanded && !mapOverlayCovered && !summaryOverlayCovered;
  };
  const expandSummary = () => { if (isCurrentSummary()) setSummaryOpen(true); };
  const openSummaryDetail = () => { if (isCurrentSummary()) setExpanded(true); };
  const closeNativeSummary = () => { if (isCurrentSummary()) close(); };
  if (!port?.authenticated || lastListOwner.current !== port.principalEpoch)
    lastListOwner.current = null;
  if (nativeListSheet && listControl && port?.authenticated)
    lastListOwner.current = port.principalEpoch;
  // Preserve only the list's public loading shell across a same-owner resume.
  // Private collections still clear and reload through the existing runtime.
  const resumingList = nativeListSheet && port?.authenticated &&
    lastListOwner.current === port.principalEpoch &&
    port.currentPrincipalEpoch() === port.principalEpoch &&
    (!port.active || phase === 'LOADING' || resumeEpoch.current === port.principalEpoch);
  const resumeListContent = resumingList ? (
    <View testID="map-list-resume-loading" pointerEvents="none" style={{ minHeight: listHeaderHeight, padding: 16 }}>
      <Text accessibilityLiveRegion="polite" style={{ color: tokens.textSecondary, fontSize: 14, lineHeight: 20 }}>
        저장한 장소를 불러오는 중
      </Text>
    </View>
  ) : null;
  const nativeContent = !NativeSheet
    ? null
    : collection && selectedId && renderSummary
      ? renderSummary({
          visible: !expanded && !mapOverlayCovered && (!summaryOnly || sheetContext.current.active),
          nativeSheet: true,
          nativeSheetExpanded: summaryOpen,
          onPresentationCoveredChange: onSummaryOverlayCoveredChange,
          cardId: selectedId,
          preview: collection.previewByCardId.get(selectedId)!,
          onClose: summaryOnly ? closeNativeSummary : close,
          onDetail: summaryOnly ? openSummaryDetail : () => setExpanded(true),
          onExpand: summaryOnly ? expandSummary : undefined,
          onWalking: onWalkingRouteRequest ? () => onWalkingRouteRequest(selectedId) : undefined,
          // Native presentation reports its visible frame, not scroll content height.
          onVisibleHeightChange: () => undefined,
        })
      : summaryOnly ? null : listControl ?? resumeListContent;
  const rootPage = NativeSheet ? (
    <NativeSheet
      covered={mapOverlayCovered || summaryOverlayCovered}
      secondaryPageCovered={secondaryPageCovered && !expanded && !walkingRouteSnapshot?.disclosureOpen}
      minimumListHeight={listHeaderHeight}
      active={
        port?.active === true &&
        (!summaryOnly || selectedId !== null) &&
        pageStackActive &&
        !expanded &&
        !walkingRouteSnapshot?.disclosureOpen
      }
      content={nativeContent}
      selected={selectedId !== null}
      searching={!selectedId && listOpen && listSearching}
      presentationRevision={sheetSelectionRevision}
      focusRevision={listIntent?.id ?? null}
      onPresented={onNativeSheetPresented}
      expanded={selectedId ? summaryOpen : listOpen}
      collapseRevision={collapseRevision}
      onVisibleHeightChange={(height) => {
        const current = portRef.current;
        if (
          !Number.isFinite(height) ||
          height <= 0 ||
          !current?.active ||
          !sheetContext.current.active ||
          !current.authenticated ||
          !pageStackActive ||
          expanded ||
          runtime.snapshot().collection !== collection ||
          runtime.snapshot().traversalGeneration !== snapshot.traversalGeneration ||
          current.principalEpoch !== snapshot.principalEpoch ||
          current.currentPrincipalEpoch() !== snapshot.principalEpoch ||
          sheetContext.current.revision !== sheetSelectionRevision ||
          sheetContext.current.selected !== (selectedId !== null)
        )
          return;
        setNativeSheetLayout((old) =>
          old?.height === height &&
          old.revision === sheetSelectionRevision &&
          old.generation === snapshot.traversalGeneration &&
          old.selected === (selectedId !== null)
            ? old
            : {
                height,
                revision: sheetSelectionRevision,
                generation: snapshot.traversalGeneration,
                selected: selectedId !== null,
              },
        );
        if (selectedId)
          recordWalkingRouteSheetHeight(
            selectedId,
            snapshot.traversalGeneration,
            height,
            listIntent?.id ?? null,
          );
      }}
      onExpandedChange={summaryOnly
        ? (value) => { if (isCurrentSummary()) setSummaryOpen(value); }
        : selectedId ? setSummaryOpen : setListOpen}
      onClose={summaryOnly ? closeNativeSummary : close}
      footer={summaryOnly ? undefined : navigationFooter}
    >
      {basePage}
    </NativeSheet>
  ) : (
    basePage
  );
  const detailPage = (navigation?: PageNavigation) =>
    collection && selectedId
      ? renderDetail?.({
          navigation,
          cardId: selectedId,
          categoryLabel: collection.previewByCardId.get(selectedId)!.displayCategoryLabel,
          visible: true,
          onCollapse: () => setExpanded(false),
          onClose: () => setExpanded(false),
          onScrollOffset: () => undefined,
          onOverlayChange: () => undefined,
          onStartDirections: onDetailWalkingRouteRequest
            ? (cardId) => {
                setExpanded(false);
                onDetailWalkingRouteRequest(cardId);
              }
            : undefined,
        })
      : null;
  if (!PageStack)
    return (
      <View style={styles.root}>
        {rootPage}
        {renderSummary && expanded ? (
          <View style={StyleSheet.absoluteFill}>{detailPage()}</View>
        ) : null}
      </View>
    );
  return (
    <PageStack
      active={pageStackActive && !walkingRouteSnapshot?.disclosureOpen}
      pages={[
        { id: 'map', render: () => rootPage },
        ...(renderSummary && collection && selectedId && expanded
          ? [{ id: 'pin-detail', render: detailPage }]
          : []),
      ]}
    />
  );
}
const styles = StyleSheet.create({
  root: { flex: 1 },
  content: { flex: 1 },
  listOnlyNoticeText: { fontSize: 12, lineHeight: 22, color: tokens.textSecondary },
  listOnlyNotice: {
    position: 'absolute',
    left: 20,
    right: 20,
    padding: 12,
    borderRadius: 12,
    backgroundColor: tokens.surface,
  },
});
