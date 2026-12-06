import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { Platform, StyleSheet, View, useWindowDimensions } from 'react-native';
import { AppOverlayPortal } from '../components/layout/app-overlay-layer';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import BottomSheet, {
  BottomSheetFooter,
  type BottomSheetFooterProps,
  useGestureEventsHandlersDefault,
} from '@gorhom/bottom-sheet';
import {
  NativeMapSheetFooterSlot,
  NativeMapSheetFooterContent,
} from '../components/layout/native-map-sheet-footer';
import Animated, {
  FadeIn,
  ReduceMotion,
  runOnJS,
  useAnimatedStyle,
  useSharedValue,
  type SharedValue,
} from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import type { NativeMapSheetProps } from '../components/layout/map-sheet-presentation';
import { mapSheetGeometry } from '../components/layout/map-sheet-geometry';

const MotionContext = createContext<{
  position: SharedValue<number>;
  mapHeight: SharedValue<number>;
} | null>(null);
/** Visual motion stays on the UI thread, separate from MapLibre's frozen focus inset. */
export function IOSNativeMapControlPosition({ children }: { children: ReactNode }) {
  const motion = useContext(MotionContext);
  const style = useAnimatedStyle(() => ({
    transform: [
      { translateY: motion ? -Math.max(0, motion.mapHeight.value - motion.position.value) : 0 },
    ],
  }));
  return (
    <Animated.View pointerEvents="box-none" style={[StyleSheet.absoluteFill, style]}>
      {children}
    </Animated.View>
  );
}

function IOSFixedSheetFooter(props: BottomSheetFooterProps) {
  const content = useContext(NativeMapSheetFooterContent);
  return <BottomSheetFooter {...props}>{content}</BottomSheetFooter>;
}

/** A single library sheet survives list/summary and selection changes for this owner. */
export function IOSNativeMapSheet({
  children,
  content,
  footer,
  active,
  secondaryPageCovered = false,
  covered = false,
  selected,
  searching = false,
  expanded,
  presentationRevision,
  focusRevision,
  onPresented,
  onVisibleHeightChange,
  minimumListHeight = 62,
  onExpandedChange,
  onClose,
}: NativeMapSheetProps) {
  const window = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const [footerHeight, setFooterHeight] = useState(0);
  const [mapHeight, setMapHeight] = useState<number | null>(null);
  const sheetRef = useRef<BottomSheet>(null);
  const [fixedFooter, setFixedFooter] = useState<{
    owner: string;
    content: ReactNode;
    contentHeight?: number;
    revision: number;
  } | null>(null);
  const footerSlot = useCallback(
    (owner: string, value: ReactNode | null, contentHeight?: number) => {
      setFixedFooter((old) =>
        value === null
          ? old?.owner === owner
            ? null
            : old
          : old?.owner === owner &&
              old.content === value &&
              old.contentHeight === contentHeight &&
              old.revision === presentationRevision
            ? old
            : { owner, content: value, contentHeight, revision: presentationRevision },
      );
    },
    [presentationRevision],
  );
  const position = useSharedValue(window.height);
  const mapBottom = useSharedValue(0);
  const geometry = useMemo(
    () =>
      mapSheetGeometry({
        height: window.height,
        width: window.width - insets.left - insets.right,
        bottomInset: insets.bottom,
        summaryContentHeight:
          selected && fixedFooter?.revision === presentationRevision
            ? fixedFooter.contentHeight
            : undefined,
        mapHeight: mapHeight ?? window.height,
        footerHeight,
        headerHeight: minimumListHeight,
        topInset: insets.top,
      }),
    [
      window.height,
      window.width,
      mapHeight,
      footerHeight,
      minimumListHeight,
      insets.top,
      insets.bottom,
      insets.left,
      insets.right,
      selected,
      fixedFooter?.contentHeight,
      fixedFooter?.revision,
      presentationRevision,
    ],
  );
  const snapPoints = selected ? geometry.summary : searching ? geometry.search : geometry.list;
  const index = expanded ? 1 : 0;
  const presented = active || secondaryPageCovered;
  const visible = presented && content !== null;
  const interactive = active && content !== null && !covered;
  const windowInteractive = active && !covered;
  const closedRevision = useRef<number | null>(null);
  const mode = `${presentationRevision}:${selected}:${searching}`;
  const current = useRef({
    visible: interactive,
    selected,
    presentationRevision,
    mode,
    gestureActive: false,
    gestureTarget: null as number | null,
    targetIndex: index,
    height: window.height,
    snapPoints,
  });
  current.current = {
    visible: interactive,
    selected,
    presentationRevision,
    mode,
    gestureActive: current.current.mode === mode && current.current.gestureActive,
    gestureTarget: current.current.mode === mode ? current.current.gestureTarget : null,
    targetIndex: index,
    height: window.height,
    snapPoints,
  };
  const markPanStart = useCallback(() => {
    if (current.current.mode !== mode || !current.current.visible) return;
    current.current.gestureActive = true;
    current.current.gestureTarget = null;
  }, [mode]);
  const markPanFinish = useCallback(() => {
    if (current.current.mode === mode) current.current.gestureActive = false;
  }, [mode]);
  // Only observe the installed library's lifecycle: movement, snapping and
  // gesture arbitration remain in its unchanged default handlers.
  const useObservedSheetGestures = useCallback(() => {
    const handlers = useGestureEventsHandlersDefault();
    const start = handlers.handleOnStart,
      finish = handlers.handleOnFinalize;
    return {
      ...handlers,
      handleOnStart: (
        source: Parameters<typeof start>[0],
        payload: Parameters<typeof start>[1],
      ) => {
        'worklet';
        runOnJS(markPanStart)();
        start(source, payload);
      },
      handleOnFinalize: (
        source: Parameters<typeof finish>[0],
        payload: Parameters<typeof finish>[1],
      ) => {
        'worklet';
        finish(source, payload);
        runOnJS(markPanFinish)();
      },
    };
  }, [markPanStart, markPanFinish]);
  useEffect(() => {
    mapBottom.value = mapHeight ?? 0;
  }, [mapHeight, mapBottom]);
  useEffect(() => {
    if (visible && mapHeight !== null)
      onVisibleHeightChange(geometry.occlusion(snapPoints[index]!));
  }, [visible, mapHeight, geometry, snapPoints, index, onVisibleHeightChange]);
  useEffect(() => {
    if (interactive && selected && mapHeight !== null && focusRevision !== null)
      onPresented(focusRevision, geometry.occlusion(geometry.summary[1]!));
  }, [
    interactive,
    selected,
    mapHeight,
    focusRevision,
    presentationRevision,
    geometry,
    onPresented,
  ]);
  useEffect(() => {
    current.current.visible = interactive;
    return () => {
      current.current.visible = false;
    };
  }, [interactive]);
  const motion = useMemo(() => ({ position, mapHeight: mapBottom }), [position, mapBottom]);
  if (Platform.OS !== 'ios')
    return (
      <View style={styles.root}>
        {children}
        {content}
        {footer}
      </View>
    );
  return (
    <MotionContext.Provider value={motion}>
      <NativeMapSheetFooterSlot.Provider value={footerSlot}>
        <NativeMapSheetFooterContent.Provider
          value={selected ? (fixedFooter?.content ?? null) : null}
        >
          <View
            style={styles.root}
            testID="native-map-sheet-map-frame"
            onLayout={(event) => {
              const value = event.nativeEvent.layout.height;
              if (Number.isFinite(value) && value > 0) setMapHeight(value);
            }}
          >
            {children}
          </View>
          {footer ? (
            <View
              testID="map-footer-layout-reservation"
              pointerEvents="none"
              accessibilityElementsHidden
              importantForAccessibility="no-hide-descendants"
              style={{ opacity: 0 }}
            >
              {footer}
            </View>
          ) : null}
          <AppOverlayPortal>
            <MotionContext.Provider value={{ position, mapHeight: mapBottom }}>
              <NativeMapSheetFooterSlot.Provider value={footerSlot}>
                <NativeMapSheetFooterContent.Provider
                  value={selected ? (fixedFooter?.content ?? null) : null}
                >
                  <GestureHandlerRootView
                    testID="native-map-sheet-window"
                    collapsable={false}
                    pointerEvents={windowInteractive ? 'box-none' : 'none'}
                    accessibilityElementsHidden={!windowInteractive}
                    importantForAccessibility={windowInteractive ? 'auto' : 'no-hide-descendants'}
                    style={[StyleSheet.absoluteFill, { opacity: presented && !covered ? 1 : 0 }]}
                  >
                    <BottomSheet
                      ref={sheetRef}
                      footerComponent={selected ? IOSFixedSheetFooter : undefined}
                      gestureEventsHandlersHook={useObservedSheetGestures}
                      onAnimate={(_from, to) => {
                        const now = current.current;
                        if (!now.visible || now.mode !== mode) return;
                        now.gestureTarget = now.gestureActive ? to : null;
                      }}
                      // The hidden overlay owns visibility. Closing the library sheet here
                      // would animate it back in after every secondary-page return.
                      index={content !== null ? index : -1}
                      snapPoints={snapPoints}
                      animateOnMount={false}
                      animatedPosition={position}
                      topInset={0}
                      containerStyle={{ zIndex: 1 }}
                      enableDynamicSizing={false}
                      enableOverDrag={false}
                      enableContentPanningGesture={windowInteractive}
                      enableHandlePanningGesture={windowInteractive}
                      enablePanDownToClose={selected}
                      overrideReduceMotion={ReduceMotion.System}
                      keyboardBehavior="extend"
                      keyboardBlurBehavior="restore"
                      enableBlurKeyboardOnGesture
                      backgroundStyle={styles.background}
                      handleIndicatorStyle={styles.indicator}
                      onChange={(next, nextPosition) => {
                        const now = current.current;
                        if (
                          !now.visible ||
                          now.mode !== mode ||
                          now.presentationRevision !== presentationRevision ||
                          now.selected !== selected
                        )
                          return;
                        // Match the current window geometry, not a replaced callback's snapshot.
                        if (
                          next >= 0 &&
                          (now.snapPoints[next] === undefined ||
                            Math.abs(nextPosition - (now.height - now.snapPoints[next]!)) > 2)
                        )
                          return;
                        // Layout/keyboard animations cannot become a user snap intent.
                        if (next !== now.targetIndex && now.gestureTarget !== next) {
                          sheetRef.current?.snapToIndex(now.targetIndex);
                          return;
                        }
                        now.gestureTarget = null;
                        if (next < 0) {
                          if (selected && closedRevision.current !== presentationRevision) {
                            closedRevision.current = presentationRevision;
                            onClose();
                          }
                        } else onExpandedChange(next > 0);
                      }}
                    >
                      <Animated.View
                        key={selected ? 'summary' : 'list'}
                        style={[
                          styles.root,
                          {
                            paddingBottom: selected || searching ? 0 : footerHeight,
                            marginLeft: insets.left,
                            marginRight: insets.right,
                          },
                        ]}
                        entering={FadeIn.duration(120).reduceMotion(ReduceMotion.System)}
                      >
                        {visible ? content : null}
                      </Animated.View>
                    </BottomSheet>
                    {footer ? (
                      <View
                        testID="native-map-sheet-footer"
                        collapsable={false}
                        pointerEvents={
                          selected || searching || !windowInteractive ? 'none' : 'auto'
                        }
                        accessibilityElementsHidden={selected || searching || !windowInteractive}
                        importantForAccessibility={
                          selected || searching || !windowInteractive
                            ? 'no-hide-descendants'
                            : 'auto'
                        }
                        style={[
                          styles.footer,
                          { zIndex: selected ? 0 : 2, opacity: searching ? 0 : 1 },
                        ]}
                        onLayout={(event) => setFooterHeight(event.nativeEvent.layout.height)}
                      >
                        {footer}
                      </View>
                    ) : null}
                  </GestureHandlerRootView>
                </NativeMapSheetFooterContent.Provider>
              </NativeMapSheetFooterSlot.Provider>
            </MotionContext.Provider>
          </AppOverlayPortal>
        </NativeMapSheetFooterContent.Provider>
      </NativeMapSheetFooterSlot.Provider>
    </MotionContext.Provider>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1 },
  background: {
    backgroundColor: nativeLightTokens.color.canvas,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
  },
  indicator: { width: 36, backgroundColor: '#DCD3C6' },
  footer: { position: 'absolute', bottom: 0, left: 0, right: 0 },
});
