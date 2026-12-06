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
import { Pressable, StyleSheet, View } from 'react-native';
import { GestureHandlerRootView, State } from 'react-native-gesture-handler';
import BottomSheet, {
  BottomSheetFooter,
  useGestureEventsHandlersDefault,
  type BottomSheetFooterProps,
} from '@gorhom/bottom-sheet';
import Animated, {
  ReduceMotion,
  runOnJS,
  useAnimatedStyle,
  useSharedValue,
  type SharedValue,
} from 'react-native-reanimated';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import type { NativeMapSheetProps } from '../components/layout/map-sheet-presentation';
import { androidMapSummaryGeometry } from '../components/layout/map-sheet-geometry';
import {
  NativeMapSheetFooterContent,
  NativeMapSheetFooterSlot,
  type NativeMapFooterSlot,
} from '../components/layout/native-map-sheet-footer';

const MotionContext = createContext<{
  position: SharedValue<number>;
  height: SharedValue<number>;
} | null>(null);
export function AndroidNativeMapControlPosition({ children }: { children: ReactNode }) {
  const motion = useContext(MotionContext);
  const style = useAnimatedStyle(() => ({
    transform: [
      { translateY: motion ? -Math.max(0, motion.height.value - motion.position.value) : 0 },
    ],
  }));
  return (
    <Animated.View pointerEvents="box-none" style={[StyleSheet.absoluteFill, style]}>
      {children}
    </Animated.View>
  );
}
function FixedFooter(props: BottomSheetFooterProps) {
  const content = useContext(NativeMapSheetFooterContent);
  return <BottomSheetFooter {...props}>{content}</BottomSheetFooter>;
}

/** Android retains its map/list/footer. Only the selected summary uses this local sheet. */
export function AndroidNativeMapSheet({
  children,
  content,
  active,
  covered = false,
  selected,
  expanded,
  presentationRevision,
  focusRevision,
  onPresented,
  onVisibleHeightChange,
  onExpandedChange,
  onClose,
}: NativeMapSheetProps) {
  const insets = useSafeAreaInsets();
  const [frame, setFrame] = useState<{ width: number; height: number } | null>(null);
  const [footer, setFooter] = useState<{
    owner: string;
    content: ReactNode;
    contentHeight?: number;
    minimumContentHeight?: number;
    revision: number;
  } | null>(null);
  const sheetRef = useRef<BottomSheet>(null);
  const position = useSharedValue(0);
  const height = useSharedValue(0);
  const currentFooter = footer?.revision === presentationRevision ? footer : null;
  const footerSlot = useCallback<NativeMapFooterSlot>(
    (owner, value, contentHeight, minimumContentHeight) => {
      setFooter((old) =>
        value === null
          ? old?.owner === owner && old.revision === presentationRevision
            ? null
            : old
          : old?.owner === owner &&
              old.content === value &&
              old.contentHeight === contentHeight &&
              old.minimumContentHeight === minimumContentHeight &&
              old.revision === presentationRevision
            ? old
            : {
                owner,
                content: value,
                contentHeight,
                minimumContentHeight,
                revision: presentationRevision,
              },
      );
    },
    [presentationRevision],
  );
  const points = useMemo(
    () =>
      androidMapSummaryGeometry({
        width: Math.max(1, (frame?.width ?? 390) - insets.left - insets.right),
        height: frame?.height ?? 600,
        bottomInset: insets.bottom,
        contentHeight: currentFooter?.contentHeight,
        minimumContentHeight: currentFooter?.minimumContentHeight,
      }),
    [
      frame,
      insets.left,
      insets.right,
      insets.bottom,
      currentFooter?.contentHeight,
      currentFooter?.minimumContentHeight,
    ],
  );
  const visible = active && selected && content !== null && frame !== null;
  const interactive = visible && !covered;
  const index = expanded ? 1 : 0;
  const live = useRef({
    interactive,
    revision: presentationRevision,
    index,
    points,
    height: frame?.height ?? 600,
    gesture: false,
    released: false,
    target: null as number | null,
  });
  const sameRevision =
    live.current.revision === presentationRevision && live.current.interactive === interactive;
  live.current = {
    interactive,
    revision: presentationRevision,
    index,
    points,
    height: frame?.height ?? 600,
    gesture: sameRevision && live.current.gesture,
    released: sameRevision && live.current.released,
    target: sameRevision ? live.current.target : null,
  };
  const presented = useRef<number | null>(null);
  const closed = useRef<number | null>(null);
  const start = useCallback(() => {
    const now = live.current;
    if (!now.interactive || now.revision !== presentationRevision) return;
    now.gesture = true;
    now.released = false;
    now.target = null;
  }, [presentationRevision]);
  const release = useCallback(() => {
    if (live.current.revision === presentationRevision && live.current.interactive)
      live.current.released = true;
  }, [presentationRevision]);
  const cancel = useCallback(() => {
    const now = live.current;
    if (now.revision !== presentationRevision || !now.interactive) return;
    now.gesture = false;
    now.released = false;
    now.target = null;
    sheetRef.current?.snapToIndex(now.index);
  }, [presentationRevision]);
  // The library still owns pan physics and scroll arbitration. Observe only completed input.
  const useObservedGestures = useCallback(() => {
    const handlers = useGestureEventsHandlersDefault();
    const onStart = handlers.handleOnStart,
      onEnd = handlers.handleOnEnd,
      onFinalize = handlers.handleOnFinalize;
    return {
      ...handlers,
      handleOnStart: (
        source: Parameters<typeof onStart>[0],
        event: Parameters<typeof onStart>[1],
      ) => {
        'worklet';
        onStart(source, event);
        runOnJS(start)();
      },
      handleOnEnd: (source: Parameters<typeof onEnd>[0], event: Parameters<typeof onEnd>[1]) => {
        'worklet';
        if (event.state === State.CANCELLED || event.state === State.FAILED) {
          onFinalize(source, event);
          runOnJS(cancel)();
        } else {
          runOnJS(release)();
          onEnd(source, event);
        }
      },
      handleOnFinalize: (
        source: Parameters<typeof onFinalize>[0],
        event: Parameters<typeof onFinalize>[1],
      ) => {
        'worklet';
        onFinalize(source, event);
        runOnJS(cancel)();
      },
    };
  }, [start, release, cancel]);
  useEffect(() => {
    height.value = frame?.height ?? 0;
    if (!visible) position.value = frame?.height ?? 0;
  }, [frame, visible, height, position]);
  useEffect(() => {
    if (visible) onVisibleHeightChange(points[index]!);
  }, [visible, points, index, onVisibleHeightChange]);
  useEffect(() => {
    if (
      !interactive ||
      focusRevision === null ||
      currentFooter?.minimumContentHeight === undefined ||
      presented.current === focusRevision
    )
      return;
    presented.current = focusRevision;
    onPresented(focusRevision, points[0]!);
  }, [interactive, focusRevision, currentFooter?.minimumContentHeight, points, onPresented]);
  useEffect(
    () => () => {
      live.current.interactive = false;
    },
    [],
  );
  const motion = useMemo(() => ({ height, position }), [height, position]);
  return (
    <GestureHandlerRootView style={styles.root}>
      <MotionContext.Provider value={motion}>
        <NativeMapSheetFooterSlot.Provider value={footerSlot}>
          <NativeMapSheetFooterContent.Provider value={currentFooter?.content ?? null}>
            <View
              style={styles.root}
              testID="android-map-sheet-frame"
              onLayout={(event) => {
                const { width, height } = event.nativeEvent.layout;
                if (width > 0 && height > 0)
                  setFrame((old) =>
                    old?.width === width && old.height === height ? old : { width, height },
                  );
              }}
            >
              {children}
            </View>
            <View
              testID="android-map-summary-window"
              style={[StyleSheet.absoluteFill, { opacity: visible ? 1 : 0 }]}
              pointerEvents={interactive ? 'box-none' : 'none'}
              accessibilityElementsHidden={!interactive}
              importantForAccessibility={interactive ? 'auto' : 'no-hide-descendants'}
            >
              <BottomSheet
                ref={sheetRef}
                index={visible ? index : -1}
                snapPoints={points}
                animatedPosition={position}
                animateOnMount={false}
                enableDynamicSizing={false}
                enableOverDrag={false}
                enablePanDownToClose={!expanded}
                enableContentPanningGesture={interactive}
                enableHandlePanningGesture={interactive}
                overrideReduceMotion={ReduceMotion.System}
                gestureEventsHandlersHook={useObservedGestures}
                footerComponent={FixedFooter}
                backgroundStyle={styles.background}
                handleComponent={() => (
                  <Pressable
                    testID="android-map-summary-handle"
                    accessibilityRole="button"
                    accessibilityLabel={expanded ? '장소 요약 접기' : '장소 요약 펼치기'}
                    accessibilityState={{ expanded }}
                    style={styles.handle}
                    onPress={() => {
                      if (
                        live.current.interactive &&
                        live.current.revision === presentationRevision
                      )
                        onExpandedChange(!expanded);
                    }}
                  >
                    <View style={styles.indicator} />
                  </Pressable>
                )}
                onAnimate={(_from, to) => {
                  const now = live.current;
                  if (
                    now.interactive &&
                    now.revision === presentationRevision &&
                    now.gesture &&
                    now.released
                  )
                    now.target = to;
                }}
                onChange={(next, nextPosition) => {
                  const now = live.current;
                  if (!now.interactive || now.revision !== presentationRevision) return;
                  if (
                    next >= 0 &&
                    (now.points[next] === undefined ||
                      Math.abs(nextPosition - (now.height - now.points[next]!)) > 2)
                  )
                    return;
                  if (next !== now.index && (!now.released || now.target !== next)) {
                    sheetRef.current?.snapToIndex(now.index);
                    return;
                  }
                  now.gesture = false;
                  now.released = false;
                  now.target = null;
                  if (next < 0) {
                    if (now.index > 0) {
                      onExpandedChange(false);
                      sheetRef.current?.snapToIndex(0);
                    } else if (closed.current !== presentationRevision) {
                      closed.current = presentationRevision;
                      onClose();
                    }
                  } else onExpandedChange(next > 0);
                }}
              >
                <View style={[styles.root, { marginLeft: insets.left, marginRight: insets.right }]}>
                  {selected ? content : null}
                </View>
              </BottomSheet>
            </View>
          </NativeMapSheetFooterContent.Provider>
        </NativeMapSheetFooterSlot.Provider>
      </MotionContext.Provider>
    </GestureHandlerRootView>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1 },
  background: {
    backgroundColor: nativeLightTokens.color.canvas,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
  },
  handle: { minHeight: 44, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 44 },
  indicator: { width: 36, height: 4, borderRadius: 2, backgroundColor: '#DCD3C6' },
});
