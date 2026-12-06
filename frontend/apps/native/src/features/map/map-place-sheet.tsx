import type { PageNavigation } from '../../components/layout/page-navigation';
import { PlaceSheetIcon } from './place-sheet-icon';
import { deferSheetFocus } from './defer-sheet-focus';
import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type RefObject,
  type ReactNode,
} from 'react';
import {
  AccessibilityInfo,
  Animated,
  Easing,
  PanResponder,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import type { SavedPlaceMapPreviewText } from '@pinpop/shared/saved-place-map-preview';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Text } from '../../components/ui';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { ContentImage } from '../../components/ui/content-image';
import { translateText } from '../../components/ui/localization';
import { displayCategory } from './display-content';

const SHEET_TRANSITION_MS = 280;

export interface RenderMapPlaceDetailProps {
  readonly navigation?: PageNavigation;
  readonly cardId: string;
  readonly categoryLabel: string;
  readonly visible: boolean;
  readonly onCollapse: () => void;
  readonly onClose: () => void;
  readonly onStartDirections?: (cardId: string) => void;
  readonly onScrollOffset: (offset: number) => void;
  readonly onOverlayChange: (open: boolean) => void;
}
export type RenderMapPlaceDetail = (props: RenderMapPlaceDetailProps) => ReactNode;

export function MapPlaceSheet({
  cardId,
  preview,
  onClose,
  onExpandedChange,
  onWalkingRouteRequest,
  onDetailWalkingRouteRequest,
  accessibilityViewIsModal = true,
  onVisibleHeightChange,
  walkingRouteControlRef,
  focusReturnRef,
  renderDetail,
}: {
  readonly cardId: string;
  readonly preview: SavedPlaceMapPreviewText;
  readonly onClose: () => void;
  readonly onExpandedChange: (expanded: boolean) => void;
  readonly onWalkingRouteRequest?: () => void;
  readonly onDetailWalkingRouteRequest?: (cardId: string) => void;
  readonly accessibilityViewIsModal?: boolean;
  readonly onVisibleHeightChange?: (height: number) => void;
  readonly walkingRouteControlRef?: RefObject<View | null>;
  readonly focusReturnRef?: RefObject<View | null>;
  readonly renderDetail?: RenderMapPlaceDetail;
}) {
  const [expanded, setExpanded] = useState(false);
  const source = useRef({ mounted: false, expanded, cardId });
  source.current.expanded = expanded;
  source.current.cardId = cardId;
  useLayoutEffect(() => {
    source.current.mounted = true;
    return () => {
      source.current.mounted = false;
    };
  }, []);
  const closeSourceSheet = useCallback(() => {
    source.current.expanded = false;
    source.current.mounted = false;
    onClose();
  }, [onClose]);
  const [opened, setOpened] = useState(false);
  const [height, setHeight] = useState(0);
  const [reduceMotion, setReduceMotion] = useState(true);
  const [summaryViewportHeight, setSummaryViewportHeight] = useState(0);
  const [summaryContentHeight, setSummaryContentHeight] = useState(0);
  const viewport = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const fullHeight = height || viewport.height;
  const summaryHeight = Math.min(
    fullHeight,
    Math.max(300, 270 * Math.min(viewport.fontScale, 2) + insets.bottom),
  );
  const animatedHeight = useRef(new Animated.Value(summaryHeight)).current;
  const surfaceProgress = useRef(new Animated.Value(0)).current;
  const currentHeight = useRef(summaryHeight);
  const dragStartHeight = useRef(summaryHeight);
  const dragging = useRef(false);
  const transition = useRef<Animated.CompositeAnimation | null>(null);
  const internalHandle = useRef<View>(null);
  const handle = focusReturnRef ?? internalHandle;
  const offsets = useRef({ detail: 0, summaryHeight: 0, summaryContent: 0, overlay: false });
  const summaryScrollable =
    summaryViewportHeight > 0 && summaryContentHeight > summaryViewportHeight + 1;
  const expand = useCallback(() => {
    dragging.current = false;
    setOpened(true);
    setExpanded(true);
  }, []);
  const collapse = useCallback(() => {
    dragging.current = false;
    setExpanded(false);
  }, []);
  const setVisibleHeight = useCallback(
    (value: number) => {
      currentHeight.current = value;
      animatedHeight.setValue(value);
    },
    [animatedHeight],
  );
  const settle = useCallback(
    (nextExpanded: boolean) => {
      transition.current?.stop();
      transition.current = null;
      const targetHeight = nextExpanded ? fullHeight : summaryHeight;
      const targetSurface = nextExpanded ? 1 : 0;
      if (reduceMotion || Math.abs(currentHeight.current - targetHeight) < 0.5) {
        setVisibleHeight(targetHeight);
        surfaceProgress.setValue(targetSurface);
        return;
      }
      const next = Animated.parallel([
        Animated.timing(animatedHeight, {
          toValue: targetHeight,
          duration: SHEET_TRANSITION_MS,
          easing: Easing.out(Easing.cubic),
          useNativeDriver: false,
        }),
        Animated.timing(surfaceProgress, {
          toValue: targetSurface,
          duration: SHEET_TRANSITION_MS,
          easing: Easing.out(Easing.cubic),
          useNativeDriver: false,
        }),
      ]);
      transition.current = next;
      next.start(({ finished }) => {
        if (transition.current === next) transition.current = null;
        if (finished) currentHeight.current = targetHeight;
      });
    },
    [animatedHeight, fullHeight, reduceMotion, setVisibleHeight, summaryHeight, surfaceProgress],
  );
  const scrollOffset = useCallback((value: number) => {
    offsets.current.detail = value;
  }, []);
  const overlayChange = useCallback((value: boolean) => {
    offsets.current.overlay = value;
  }, []);
  useLayoutEffect(() => {
    onExpandedChange(expanded);
  }, [expanded, onExpandedChange]);
  useLayoutEffect(() => {
    if (!dragging.current) settle(expanded);
  }, [expanded, fullHeight, settle, summaryHeight]);
  useEffect(() => {
    let mounted = true;
    const apply = (value: boolean) => {
      if (mounted) setReduceMotion(value);
    };
    void AccessibilityInfo.isReduceMotionEnabled().then(apply, () => apply(true));
    const subscription = AccessibilityInfo.addEventListener?.('reduceMotionChanged', apply);
    return () => {
      mounted = false;
      subscription?.remove?.();
    };
  }, []);
  useEffect(() => {
    const listener = animatedHeight.addListener(({ value }) => {
      currentHeight.current = value;
    });
    return () => {
      transition.current?.stop();
      animatedHeight.removeListener(listener);
    };
  }, [animatedHeight]);
  useEffect(() => {
    if (!expanded) return deferSheetFocus(() => handle.current);
  }, [expanded]);
  const gestures = useMemo(() => {
    const canDrag = (dy: number, dx: number, fromHandle: boolean) => {
      if (offsets.current.overlay) return false;
      // Capture intentional movement away from the handle's Pressable so a
      // horizontal or cancelled drag cannot finish as a button press.
      if (fromHandle) return Math.max(Math.abs(dy), Math.abs(dx)) >= 12;
      if (Math.abs(dy) < 12 || Math.abs(dy) <= Math.abs(dx) * 1.3) return false;
      if (expanded) return dy > 0 && offsets.current.detail <= 0;
      return offsets.current.summaryContent <= offsets.current.summaryHeight + 1;
    };
    const responder = (fromHandle: boolean) =>
      PanResponder.create({
        onMoveShouldSetPanResponder: (_event, gesture) =>
          canDrag(gesture.dy, gesture.dx, fromHandle),
        onMoveShouldSetPanResponderCapture: (_event, gesture) =>
          canDrag(gesture.dy, gesture.dx, fromHandle),
        onPanResponderGrant: () => {
          transition.current?.stop();
          transition.current = null;
          dragging.current = true;
          dragStartHeight.current = currentHeight.current;
        },
        onPanResponderMove: (_event, gesture) => {
          if (Math.abs(gesture.dy) <= Math.abs(gesture.dx) * 1.3) {
            setVisibleHeight(expanded ? fullHeight : summaryHeight);
            return;
          }
          if ((expanded && gesture.dy > 0) || (!expanded && gesture.dy < 0)) {
            setVisibleHeight(
              Math.max(summaryHeight, Math.min(fullHeight, dragStartHeight.current - gesture.dy)),
            );
          } else {
            setVisibleHeight(expanded ? fullHeight : summaryHeight);
          }
        },
        onPanResponderRelease: (_event, gesture) => {
          dragging.current = false;
          if (Math.abs(gesture.dy) < 36 || Math.abs(gesture.dy) <= Math.abs(gesture.dx) * 1.3) {
            settle(expanded);
            return;
          }
          if (expanded && gesture.dy > 0) collapse();
          else if (!expanded && gesture.dy < 0) expand();
          else settle(expanded);
        },
        // Once this responder has classified the movement as a sheet drag,
        // keep ownership through release. A nested ScrollView may otherwise
        // terminate the responder mid-gesture and snap the sheet back before
        // the partial-height detail transition can begin.
        onPanResponderTerminationRequest: () => false,
        onPanResponderTerminate: () => {
          dragging.current = false;
          settle(expanded);
        },
      });
    return { body: responder(false), handle: responder(true) };
  }, [collapse, expand, expanded, fullHeight, setVisibleHeight, settle, summaryHeight]);
  return (
    <View
      pointerEvents="box-none"
      style={StyleSheet.absoluteFill}
      onLayout={(event) => setHeight(event.nativeEvent.layout.height)}
    >
      <Animated.View
        accessibilityViewIsModal={accessibilityViewIsModal}
        accessibilityLabel={translateText(expanded ? '장소 상세' : '장소 요약')}
        onLayout={(event) => onVisibleHeightChange?.(event.nativeEvent.layout.height)}
        testID={expanded ? 'map-place-sheet-detail' : 'map-place-sheet-summary'}
        style={[
          styles.sheet,
          {
            backgroundColor: surfaceProgress.interpolate({
              inputRange: [0, 1],
              outputRange: ['#fff', '#f7f3ec'],
            }),
            height: animatedHeight,
          },
        ]}
      >
        <View {...gestures.handle.panHandlers}>
          <Pressable
            ref={handle}
            accessibilityRole="button"
            accessibilityLabel={translateText(expanded ? '장소 상세 접기' : '상세 펼치기')}
            accessibilityState={{ expanded }}
            onPress={expanded ? collapse : expand}
            style={styles.handle}
          >
            <View style={styles.pill} />
          </Pressable>
        </View>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('장소 시트 닫기')}
          style={styles.close}
          onPress={closeSourceSheet}
        >
          <PlaceSheetIcon name="close" size={18} />
        </Pressable>
        {!expanded ? (
          <View style={styles.summary} {...gestures.body.panHandlers}>
            <ScrollView
              scrollEnabled={summaryScrollable}
              onLayout={(event) => {
                const nextHeight = event.nativeEvent.layout.height;
                offsets.current.summaryHeight = nextHeight;
                setSummaryViewportHeight(nextHeight);
              }}
              onContentSizeChange={(_width, contentHeight) => {
                offsets.current.summaryContent = contentHeight;
                setSummaryContentHeight(contentHeight);
              }}
            >
              <View style={styles.identity}>
                <View style={styles.textColumn}>
                  <Text style={styles.secondary} translate={false}>{displayCategory(preview.displayCategoryLabel)}</Text>
                  <Text accessibilityRole="header" style={styles.name} translate={false}>
                    {preview.displayName}
                  </Text>
                  <Text style={styles.secondary}>내가 저장한 장소</Text>
                </View>
                <ContentImage uri={null} accessible={false} style={styles.thumbnail} />
              </View>
              <View style={styles.keywords}>
                {preview.displayKeywords.length === 0 ? (
                  <Text style={styles.secondary}>키워드 없음</Text>
                ) : null}
                {preview.displayKeywords.map((keyword) => (
                  <View key={keyword} style={styles.chip}>
                    <Text style={styles.keyword} translate={false}>
                      {keyword.startsWith('#') ? keyword : `#${keyword}`}
                    </Text>
                  </View>
                ))}
              </View>
            </ScrollView>
            {onWalkingRouteRequest === undefined ? null : (
              <Pressable
                ref={walkingRouteControlRef}
                accessibilityRole="button"
                accessibilityLabel={translateText('도보 길찾기')}
                accessibilityHint={translateText('현재 위치에서 이 저장 장소까지의 도보 경로를 찾습니다.')}
                onPress={onWalkingRouteRequest}
                style={styles.walkingRoute}
              >
                <Text style={styles.walkingRouteText}>도보 길찾기</Text>
              </Pressable>
            )}
            <Pressable accessibilityRole="button" onPress={expand} style={styles.expand}>
              <Text style={styles.expandText}>상세 펼치기</Text>
              <PlaceSheetIcon name="chevron-up" size={20} />
            </Pressable>
          </View>
        ) : null}
        {opened ? (
          <View
            style={expanded ? styles.detail : styles.hidden}
            pointerEvents={expanded ? 'auto' : 'none'}
            accessibilityElementsHidden={!expanded}
            importantForAccessibility={expanded ? 'auto' : 'no-hide-descendants'}
            {...gestures.body.panHandlers}
          >
            {renderDetail?.({
              cardId,
              categoryLabel: preview.displayCategoryLabel,
              visible: expanded,
              onCollapse: collapse,
              onClose: closeSourceSheet,
              onScrollOffset: scrollOffset,
              onOverlayChange: overlayChange,
              onStartDirections: onDetailWalkingRouteRequest
                ? (acceptedCardId) => {
                    const current = source.current;
                    if (
                      !current.mounted ||
                      !current.expanded ||
                      current.cardId !== cardId ||
                      acceptedCardId !== cardId
                    )
                      return;
                    current.expanded = false;
                    collapse();
                    onDetailWalkingRouteRequest(acceptedCardId);
                  }
                : undefined,
            })}
          </View>
        ) : null}
        {!expanded ? <View style={{ height: insets.bottom }} /> : null}
      </Animated.View>
    </View>
  );
}
const styles = StyleSheet.create({
  sheet: {
    position: 'absolute',
    bottom: 0,
    left: 0,
    right: 0,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    backgroundColor: '#fff',
    overflow: 'hidden',
    elevation: 12,
    shadowOpacity: 0.12,
    shadowRadius: 14,
    shadowOffset: { width: 0, height: -4 },
  },
  handle: { minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  pill: { width: 36, height: 4, borderRadius: 2, backgroundColor: '#dcd3c6' },
  close: {
    position: 'absolute',
    top: 0,
    right: 8,
    minWidth: 44,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  closeText: { fontSize: 26, color: '#6a635a' },
  summary: { flex: 1, paddingHorizontal: 20, paddingBottom: 12, gap: 12 },
  identity: { flexDirection: 'row', gap: 12 },
  textColumn: { flex: 1, minWidth: 0, gap: 2 },
  name: { color: '#1e1b18', fontSize: 26, lineHeight: 38, fontWeight: '700' },
  secondary: { color: '#6a635a', fontSize: 12, lineHeight: 17 },
  thumbnail: { width: 84, height: 84, borderRadius: 16, backgroundColor: '#f7f3ec' },
  keywords: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, paddingTop: 12 },
  chip: { paddingHorizontal: 10, paddingVertical: 5, borderRadius: 8, backgroundColor: '#effaf7' },
  keyword: { fontSize: 12, lineHeight: 17, color: '#2c8a7b' },
  walkingRoute: {
    minHeight: 48,
    borderRadius: 12,
    backgroundColor: nativeLightTokens.color.primary,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 16,
  },
  walkingRouteText: { color: '#fff', fontSize: 15, lineHeight: 22, fontWeight: '700' },
  expand: {
    flexDirection: 'row',
    gap: 6,
    minHeight: 48,
    borderRadius: 12,
    backgroundColor: '#effaf7',
    alignItems: 'center',
    justifyContent: 'center',
  },
  expandText: { color: '#2c8a7b', fontSize: 15, lineHeight: 22, fontWeight: '700' },
  detail: { flex: 1 },
  hidden: { display: 'none' },
});
