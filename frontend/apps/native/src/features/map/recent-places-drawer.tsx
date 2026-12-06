import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  Animated,
  FlatList,
  Keyboard,
  PanResponder,
  Pressable,
  StyleSheet,
  TextInput,
  View,
  useWindowDimensions,
  type ViewToken,
} from 'react-native';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import type { SavedPlaceMapPreviewV2Collection } from '@pinpop/shared/saved-place-map-preview';
import type { PlaceImagesProjection } from '@pinpop/shared/place-images';
import { Text } from '../../components/ui';
import {
  NativeMapSheetList,
  NativeMapSheetInput,
} from '../../components/layout/native-map-scrollables';
import { ContentImage } from '../../components/ui/content-image';
import { translateText } from '../../components/ui/localization';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { displayCategory } from './display-content';

interface RecentPlaceImageContext {
  readonly sourcePreviewByCardId?: Readonly<Record<string, string>>;
  readonly loadingCardIds?: readonly string[];
}

export type RenderRecentPlaceImages = (options: {
  cardIds: readonly string[];
  generation: unknown;
  recoveryGeneration?: number;
  ownerEpoch?: number;
  active?: boolean;
  children: (
    images: PlaceImagesProjection,
    onDecodeFailure?: (cardId: string, imageId: string) => void,
    context?: RecentPlaceImageContext,
  ) => ReactNode;
}) => ReactNode;
export interface MapDrawerHistory {
  readonly selected: boolean;
  readonly select: (selected: boolean) => void;
  readonly render: (context: { nativeSheet: boolean; expanded: boolean; active: boolean; header?: ReactNode; onScroll(offset: number): void }) => ReactNode;
}

export const RECENT_PLACES_PEEK_HEIGHT = 182;
export const RECENT_PLACES_MINI_HEIGHT = 50;
export function recentPlaceIds(collection: SavedPlaceMapPreviewV2Collection, query: string) {
  const terms = query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
  return collection.orderedCardIds.filter((id) => {
    const item = collection.previewByCardId.get(id);
    return (
      item &&
      terms.every((term) =>
        [item.displayName, item.displayCategoryLabel, ...item.displayKeywords]
          .join(' ')
          .toLocaleLowerCase()
          .includes(term),
      )
    );
  });
}
export function recentPlacesSnap(expanded: boolean, dy: number, vy: number) {
  return dy < -48 || vy < -0.45 ? true : dy > 48 || vy > 0.45 ? false : expanded;
}
export function useMapSheetMotion() {
  const [reduceMotion, setReduceMotion] = useState(true);
  useEffect(() => {
    let current = true;
    void AccessibilityInfo.isReduceMotionEnabled()
      .then((value) => {
        if (current) setReduceMotion(value);
      })
      .catch(() => undefined);
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', setReduceMotion);
    return () => {
      current = false;
      subscription.remove();
    };
  }, []);
  return reduceMotion;
}

export function RecentPlacesDrawer({
  collection,
  expanded,
  mapTouching,
  onExpandedChange,
  onSelect,
  renderPlaceImages,
  ownerEpoch,
  generation,
  viewportHeight,
  handleRef,
  nativeSheet = false,
  active = true,
  onHeaderHeightChange,
  onSearchModeChange,
  history,
  unavailablePlaces,
}: {
  collection: SavedPlaceMapPreviewV2Collection | null;
  expanded: boolean;
  mapTouching: boolean;
  onExpandedChange: (expanded: boolean) => void;
  onSelect: (id: string) => void;
  renderPlaceImages?: RenderRecentPlaceImages;
  ownerEpoch?: number;
  generation: number;
  viewportHeight?: number | null;
  handleRef?: import('react').RefObject<View | null>;
  nativeSheet?: boolean;
  active?: boolean;
  onHeaderHeightChange?: (height: number) => void;
  onSearchModeChange?: (searching: boolean) => void;
  history?: MapDrawerHistory;
  unavailablePlaces?: ReactNode;
}) {
  const window = useWindowDimensions();
  const reduceMotion = useMapSheetMotion();
  const List = nativeSheet ? NativeMapSheetList : FlatList;
  const Input = nativeSheet ? NativeMapSheetInput : TextInput;
  const fullHeight = Math.max(RECENT_PLACES_PEEK_HEIGHT, (viewportHeight ?? window.height) * 0.74);
  const targetHeight = mapTouching
    ? RECENT_PLACES_MINI_HEIGHT
    : expanded
      ? fullHeight
      : RECENT_PLACES_PEEK_HEIGHT;
  const height = useRef(new Animated.Value(targetHeight)).current;
  const dragHeight = useRef(targetHeight);
  const scrollOffset = useRef(0);
  const dragging = useRef(false);
  const transition = useRef<Animated.CompositeAnimation | null>(null);
  const historySelected = history?.selected === true;
  const [searching, setSearching] = useState(false);
  const [query, setQuery] = useState('');
  useEffect(() => onSearchModeChange?.(searching), [searching, onSearchModeChange]);
  const searchProgress = useRef(new Animated.Value(0)).current;
  const [headerWidth, setHeaderWidth] = useState(300);
  const list = useRef<FlatList<string>>(null);
  const [visibleIds, setVisibleIds] = useState<readonly string[]>([]);
  const filtered = useMemo(() => collection === null ? [] : recentPlaceIds(collection, query), [collection, query]);
  const viewability = useRef(({ viewableItems }: { viewableItems: ViewToken<string>[] }) => {
    setVisibleIds(viewableItems.filter((item) => item.isViewable).map((item) => item.item));
  }).current;
  // Keep visible rows first; warm just the next two rows instead of revisiting the first page.
  const visible = visibleIds.filter(id => filtered.includes(id));
  const firstWindow = visible.length ? visible : filtered.slice(0, expanded ? 6 : 2);
  const lastVisible = Math.max(-1, ...firstWindow.map(id => filtered.indexOf(id)));
  const imageIds = !active || mapTouching || historySelected ? [] : [...new Set([
    ...firstWindow, ...filtered.slice(lastVisible + 1, lastVisible + 5),
  ])].slice(0, 20);

  useEffect(() => {
    if (nativeSheet) return;
    transition.current?.stop();
    const animation = Animated.timing(height, {
      toValue: targetHeight,
      duration: reduceMotion ? 0 : 280,
      useNativeDriver: false,
    });
    transition.current = animation;
    animation.start();
    return () => animation.stop();
  }, [height, targetHeight, reduceMotion, nativeSheet]);
  useEffect(() => {
    if (!expanded || mapTouching || historySelected) {
      setSearching(false);
      setQuery('');
      Keyboard.dismiss();
    }
  }, [expanded, mapTouching, historySelected]);
  useEffect(() => {
    const animation = Animated.timing(searchProgress, {
      toValue: searching ? 1 : 0,
      duration: reduceMotion ? 0 : 240,
      useNativeDriver: false,
    });
    animation.start();
    return () => animation.stop();
  }, [searching, searchProgress, reduceMotion]);
  const settle = useCallback(
    (next: boolean) => {
      dragging.current = false;
      if (!next) Keyboard.dismiss();
      onExpandedChange(next);
      if (nativeSheet) return;
      transition.current?.stop();
      const animation = Animated.timing(height, {
        toValue: next ? fullHeight : RECENT_PLACES_PEEK_HEIGHT,
        duration: reduceMotion ? 0 : 280,
        useNativeDriver: false,
      });
      transition.current = animation;
      animation.start();
    },
    [height, fullHeight, onExpandedChange, reduceMotion, nativeSheet],
  );
  const gesture = useMemo(
    () =>
      PanResponder.create({
        onMoveShouldSetPanResponder: (_, value) =>
          Math.abs(value.dy) > 8 && Math.abs(value.dy) > Math.abs(value.dx) * 1.3,
        onPanResponderGrant: () => {
          transition.current?.stop();
          dragging.current = true;
          height.stopAnimation((value) => {
            dragHeight.current = value;
          });
          Keyboard.dismiss();
        },
        onPanResponderMove: (_, value) => {
          if (dragging.current)
            height.setValue(
              Math.max(
                RECENT_PLACES_MINI_HEIGHT,
                Math.min(fullHeight, dragHeight.current - value.dy),
              ),
            );
        },
        onPanResponderRelease: (_, value) => settle(recentPlacesSnap(expanded, value.dy, value.vy)),
        onPanResponderTerminate: () => settle(expanded),
        onPanResponderTerminationRequest: () => false,
      }),
    [expanded, fullHeight, height, settle],
  );
  const bodyGesture = useMemo(
    () =>
      PanResponder.create({
        onMoveShouldSetPanResponderCapture: (_, value) =>
          Math.abs(value.dy) > 10 &&
          Math.abs(value.dy) > Math.abs(value.dx) * 1.3 &&
          (!expanded || (scrollOffset.current <= 0 && value.dy > 0)),
        onPanResponderGrant: () => {
          transition.current?.stop();
          dragging.current = true;
          height.stopAnimation((value) => {
            dragHeight.current = value;
          });
          Keyboard.dismiss();
        },
        onPanResponderMove: (_, value) => {
          if (dragging.current)
            height.setValue(
              Math.max(
                RECENT_PLACES_MINI_HEIGHT,
                Math.min(fullHeight, dragHeight.current - value.dy),
              ),
            );
        },
        onPanResponderRelease: (_, value) => settle(recentPlacesSnap(expanded, value.dy, value.vy)),
        onPanResponderTerminate: () => settle(expanded),
        onPanResponderTerminationRequest: () => false,
      }),
    [expanded, fullHeight, height, settle],
  );
  const dragHandle = (
    <View
      {...(nativeSheet ? {} : gesture.panHandlers)}
      ref={handleRef}
      focusable
      testID="recent-places-drag-handle"
      style={styles.dragArea}
      accessible
      accessibilityRole={nativeSheet ? 'header' : 'adjustable'}
      accessibilityLabel={translateText(nativeSheet ? '최근 저장한 장소' : '최근 저장한 장소 목록 높이')}
      accessibilityValue={{ text: translateText(expanded ? '펼침' : '접힘') }}
      accessibilityActions={
        nativeSheet
          ? undefined
          : [
              { name: 'increment', label: translateText('펼치기') },
              { name: 'decrement', label: translateText('접기') },
            ]
      }
      onAccessibilityAction={
        nativeSheet ? undefined : (event) => settle(event.nativeEvent.actionName === 'increment')
      }
    >
      {!nativeSheet ? <View style={styles.handle} /> : null}
    </View>
  );
  const tabs = history ? (
    <View accessibilityRole="tablist" style={styles.tabs}>
      {([
        { selected: false, label: '저장한 장소', id: 'saved-places' },
        { selected: true, label: '추출 기록', id: 'history' },
      ] as const).map(tab => {
        const selected = tab.selected === historySelected;
        return (
          <Pressable
            key={tab.id}
            testID={`map-drawer-tab-${tab.id}`}
            accessibilityRole="tab"
            accessibilityLabel={translateText(tab.label)}
            accessibilityState={{ selected }}
            style={styles.tab}
            onPress={() => {
              if (selected) return;
              Keyboard.dismiss();
              if (tab.selected) onExpandedChange(true);
              history.select(tab.selected);
            }}
          >
            {selected ? <View pointerEvents="none" style={styles.selectedTab} /> : null}
            <Text style={[styles.tabLabel, selected && styles.selectedTabLabel]}>{tab.label}</Text>
          </Pressable>
        );
      })}
    </View>
  ) : null;
  const heading = (
    <View
      style={[styles.heading, nativeSheet ? styles.nativeHeading : null]}
      onLayout={(event) => setHeaderWidth(event.nativeEvent.layout.width)}
    >
      <Animated.View
        pointerEvents={tabs && !searching ? 'auto' : 'none'}
        accessibilityElementsHidden={searching}
        importantForAccessibility={searching ? 'no-hide-descendants' : 'auto'}
        style={{
          flex: 1,
          opacity: searchProgress.interpolate({ inputRange: [0, 1], outputRange: [1, 0] }),
        }}
      >
        {tabs ?? <Text accessibilityRole="header" style={styles.title}>최근 저장한 장소</Text>}
      </Animated.View>
      {!searching && !historySelected && collection !== null ? (
        <Pressable
          testID="recent-places-search"
          accessibilityRole="button"
          accessibilityLabel={translateText('저장한 장소 검색')}
          style={styles.searchButton}
          onPress={() => {
            onExpandedChange(true);
            setSearching(true);
          }}
        >
          <SearchIcon />
        </Pressable>
      ) : null}
      <Animated.View
        pointerEvents={searching ? 'auto' : 'none'}
        accessibilityElementsHidden={!searching}
        importantForAccessibility={searching ? 'auto' : 'no-hide-descendants'}
        style={[
          styles.searchRow,
          {
            opacity: searchProgress,
            width: searchProgress.interpolate({
              inputRange: [0, 1],
              outputRange: [44, headerWidth],
            }),
          },
        ]}
      >
        {searching ? (
          <>
            <View style={styles.inputRow}>
              <SearchIcon />
              <Input
                autoFocus
                testID="recent-places-search-input"
                value={query}
                onChangeText={(value) => {
                  setQuery(value);
                  setVisibleIds([]);
                  list.current?.scrollToOffset({ offset: 0, animated: false });
                }}
                placeholder={translateText('저장한 장소 검색')}
                placeholderTextColor={tokens.textSecondary}
                accessibilityLabel={translateText('저장한 장소 검색어')}
                returnKeyType="search"
                onSubmitEditing={Keyboard.dismiss}
                style={styles.input}
              />
            </View>
            <Pressable
              style={styles.cancel}
              accessibilityRole="button"
              onPress={() => {
                setSearching(false);
                setQuery('');
                setVisibleIds([]);
                settle(false);
              }}
            >
              <Text style={styles.cancelText}>취소</Text>
            </Pressable>
          </>
        ) : null}
      </Animated.View>
    </View>
  );
  const nativeHeader = (
    <View onLayout={(event) => onHeaderHeightChange?.(event.nativeEvent.layout.height)}>
      {heading}
    </View>
  );
  const render = (
    images: PlaceImagesProjection = {},
    onDecodeFailure?: (cardId: string, imageId: string) => void,
    context?: RecentPlaceImageContext,
  ) => (
    <Animated.View
      testID="saved-place-list-sheet"
      style={[styles.sheet, nativeSheet ? styles.nativeSheet : { height }]}
    >
      {!nativeSheet ? dragHandle : null}
      <View
        pointerEvents={mapTouching ? 'none' : 'auto'}
        accessibilityElementsHidden={mapTouching}
        importantForAccessibility={mapTouching ? 'no-hide-descendants' : 'auto'}
        style={styles.body}
      >
        {!nativeSheet ? heading : null}
        <View
          style={{ flex: 1 }}
          {...(nativeSheet ? {} : bodyGesture.panHandlers)}
          testID="recent-places-list-gesture"
        >
          {historySelected && history ? history.render({
            nativeSheet,
            expanded,
            active: active && !mapTouching,
            header: nativeSheet ? nativeHeader : undefined,
            onScroll: (offset) => { scrollOffset.current = offset; },
          }) : (
          <List<string>
            // The library owns native list-edge and sheet gesture arbitration.
            ListHeaderComponent={nativeSheet ? nativeHeader : undefined}
            ListHeaderComponentStyle={nativeSheet ? styles.nativeHeader : undefined}
            stickyHeaderIndices={nativeSheet ? [0] : undefined}
            ref={list}
            data={filtered}
            numColumns={2}
            keyExtractor={(id) => id}
            scrollEnabled={nativeSheet || expanded}
            showsVerticalScrollIndicator={false}
            showsHorizontalScrollIndicator={false}
            keyboardShouldPersistTaps="handled"
            keyboardDismissMode="on-drag"
            onViewableItemsChanged={viewability}
            viewabilityConfig={{ itemVisiblePercentThreshold: 1 }}
            initialNumToRender={6}
            maxToRenderPerBatch={6}
            windowSize={3}
            onScroll={(event) => {
              scrollOffset.current = event.nativeEvent.contentOffset.y;
            }}
            scrollEventThrottle={16}
            contentContainerStyle={[styles.cards, nativeSheet ? styles.nativeCards : null]}
            columnWrapperStyle={[styles.columns, nativeSheet ? styles.nativeColumns : null]}
            ListEmptyComponent={collection === null ? <>{unavailablePlaces}</> : (
              <Text style={styles.empty} accessibilityLiveRegion="polite">
                {query.trim() ? '검색한 장소가 없어요.' : '아직 저장한 장소가 없어요.'}
              </Text>
            )}
            renderItem={({ item: id }) => {
              const item = collection?.previewByCardId.get(id);
              if (!item) return null;
              const photo = images[id]?.images[0];
              return (
                <Pressable
                  accessibilityRole="button"
                  testID={`recent-place-${id}`}
                  onPress={() => {
                    Keyboard.dismiss();
                    onSelect(id);
                  }}
                  style={styles.card}
                  accessibilityLabel={`${item.displayName}, ${displayCategory(item.displayCategoryLabel)}, ${item.displayKeywords.slice(0, 3).join(', ')}${collection?.dispositionByCardId.get(id) === 'ACCESSIBLE_LIST_ONLY' ? translateText(', 목록에서만 표시') : ''}`}
                >
                  <ContentImage
                    key={id}
                    uri={photo?.url ?? null}
                    fallbackUri={context?.sourcePreviewByCardId?.[id] ?? null}
                    pending={context?.loadingCardIds?.includes(id) ?? false}
                    fallbackMode="on-error"
                    label={photo?.label ?? '장소 사진'}
                    style={styles.photo}
                    accessible={false}
                    onError={() => { if (photo) onDecodeFailure?.(id, photo.id); }}
                  />
                  <Text numberOfLines={2} style={styles.name} translate={false}>
                    {item.displayName}
                  </Text>
                  <Text numberOfLines={1} style={styles.category} translate={false}>
                    {displayCategory(item.displayCategoryLabel)}
                  </Text>
                  <View style={styles.keywords}>
                    {item.displayKeywords.slice(0, 3).map((keyword) => (
                      <Text key={keyword} numberOfLines={1} style={styles.keyword} translate={false}>
                        #{keyword}
                      </Text>
                    ))}
                  </View>
                </Pressable>
              );
            }}
          />
          )}
        </View>
      </View>
    </Animated.View>
  );
  return (
    renderPlaceImages?.({
      cardIds: imageIds,
      generation,
      recoveryGeneration: generation,
      ownerEpoch,
      active: active && !mapTouching && !historySelected,
      children: render,
    }) ?? render()
  );
}
function SearchIcon() {
  const { Svg, Circle, Path } = require('react-native-svg') as typeof import('react-native-svg');
  return (
    <Svg width={22} height={22} viewBox="0 0 24 24" accessible={false}>
      <Circle
        cx={10.5}
        cy={10.5}
        r={6.5}
        stroke={tokens.textSecondary}
        strokeWidth={1.8}
        fill="none"
      />
      <Path
        d="m16 16 4.5 4.5"
        stroke={tokens.textSecondary}
        strokeWidth={1.8}
        strokeLinecap="round"
      />
    </Svg>
  );
}
const styles = StyleSheet.create({
  sheet: {
    position: 'absolute',
    bottom: 0,
    left: 0,
    right: 0,
    backgroundColor: tokens.page,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    overflow: 'hidden',
    boxShadow: '0px -2px 14px rgba(74, 61, 48, 0.08)',
  },
  nativeSheet: { position: 'relative', flex: 1 },
  dragArea: { height: 38, alignItems: 'center', justifyContent: 'center' },
  handle: { width: 36, height: 4, borderRadius: 2, backgroundColor: tokens.borderSubtle },
  body: { flex: 1, paddingHorizontal: 20 },
  nativeHeader: { backgroundColor: tokens.page },
  nativeCards: { gap: 0 },
  nativeColumns: { marginBottom: 22 },
  nativeHeading: { backgroundColor: tokens.page, height: 'auto', minHeight: 48 },
  heading: { minHeight: 48, marginBottom: 14, flexDirection: 'row', alignItems: 'center' },
  tabs: {
    flexDirection: 'row',
    alignSelf: 'flex-start',
    width: 216,
    maxWidth: '100%',
    paddingHorizontal: 4,
    borderRadius: 16,
    backgroundColor: myRoomColors.primarySoft,
  },
  tab: {
    flex: 1,
    minHeight: 44,
    paddingVertical: 12,
    paddingHorizontal: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  selectedTab: {
    position: 'absolute',
    top: 4,
    bottom: 4,
    left: 0,
    right: 0,
    borderRadius: 12,
    backgroundColor: myRoomColors.paper,
  },
  tabLabel: { color: tokens.textSecondary, fontSize: 13, lineHeight: 18, fontWeight: '700', textAlign: 'center' },
  selectedTabLabel: { color: myRoomColors.primary },
  title: { fontSize: 20, lineHeight: 30, fontWeight: '700', color: tokens.textPrimary },
  searchButton: { minHeight: 44, minWidth: 44, alignItems: 'center', justifyContent: 'center' },
  searchRow: { position: 'absolute', right: 0, flexDirection: 'row', alignItems: 'center', gap: 8 },
  inputRow: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    minHeight: 44,
    paddingHorizontal: 12,
    borderRadius: 14,
    backgroundColor: '#F1E7DC',
  },
  input: {
    flex: 1,
    color: tokens.textPrimary,
    fontFamily: 'KakaoOTFRegular',
    fontSize: 14,
    minWidth: 0,
    paddingVertical: 8,
  },
  cancel: { minHeight: 44, justifyContent: 'center' },
  cancelText: { color: tokens.textSecondary, fontSize: 14 },
  cards: { paddingBottom: 24, gap: 22 },
  columns: { gap: 12 },
  card: { width: '48%', flexGrow: 0, flexShrink: 1, gap: 5 },
  photo: {
    width: '100%',
    aspectRatio: 1,
    borderRadius: 14,
    backgroundColor: '#F1E7DC',
    overflow: 'hidden',
    justifyContent: 'center',
    alignItems: 'center',
  },
  photoImage: { width: '100%', height: '100%' },
  placeholder: { width: 56, height: 56 },
  name: {
    color: tokens.textPrimary,
    fontSize: 15,
    lineHeight: 22,
    fontWeight: '700',
    marginTop: 5,
  },
  category: { fontSize: 12, color: tokens.textSecondary },
  keywords: { flexDirection: 'row', flexWrap: 'wrap', gap: 4 },
  keyword: {
    maxWidth: '100%',
    fontSize: 10,
    lineHeight: 18,
    paddingHorizontal: 6,
    borderRadius: 6,
    color: tokens.textSecondary,
    backgroundColor: '#F1E7DC',
  },
  empty: { paddingVertical: 30, textAlign: 'center', color: tokens.textSecondary },
});
