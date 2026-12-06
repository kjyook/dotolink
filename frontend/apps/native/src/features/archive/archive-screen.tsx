import { FeedbackModal as Modal, FeedbackPanel } from '../../components/ui/feedback-modal';
import { SelectionFeedback } from '../../components/ui/selection-feedback';
import { ContentImage } from '../../components/ui/content-image';
import type {ClientLibraryItem} from '@pinpop/shared';
import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore, type ReactNode, type Ref } from 'react';
import {
  AccessibilityInfo,
  ActivityIndicator,
  FlatList,
  Image,
  InteractionManager,
  Platform,
  Pressable,
  RefreshControl,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
  findNodeHandle,
  useWindowDimensions,
  type GestureResponderEvent,
  type FlatListProps,
  type NativeScrollEvent,
  type NativeSyntheticEvent,
} from 'react-native';
import { Image as ExpoImage } from 'expo-image';
import Svg, { Circle, Path } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import {
  openSavedPlaceLibraryCard,
  type SavedPlaceLibraryNavigationIntent,
} from '@pinpop/shared/saved-place-card-library-list-client';
import {
  normalizeSavedPlaceLibrarySearch,
} from '@pinpop/shared/saved-place-library-ux';

import type { PlaceImage, PlaceImagesProjection } from '@pinpop/shared/place-images';

import { ImageScrim } from '../../components/ui/image-scrim';
import { Button, Surface, Text } from '../../components/ui';
import { Toast } from '../../components/ui/toast';
import importDownloadIcon from '../../../assets/naver-bookmark-import/download.svg';
import archiveAcorn from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';
import archiveSquirrelDisappointed from '../../../assets/placeholders/squirrel-acorn-disappointed.png';
import { ArchiveSkeleton } from './archive-skeleton';
import { ArchiveIcon } from './archive-icon';
import {
  createNativeArchiveFilterLayout,
  createNativeArchiveResponsiveMetrics,
  type NativeArchiveResponsiveMetrics,
} from './archive-layout';
import { translateText } from '../../components/ui/localization';
export { createNativeArchiveResponsiveMetrics, type NativeArchiveResponsiveMetrics } from './archive-layout';
import {
  NativeArchiveListController,
  applyNativeArchiveSearch,
  selectOrphanedNativeArchiveMutations,
  type ArchivePrimaryFilter,
  type FrozenMutation,
  type NativeArchiveAuthRecovery,
  type NativeArchiveQueryState,
  type NativeArchiveSheet,
  type NativeArchiveState,
} from './archive-controller';

export type NativeArchiveAuthMode = 'loading' | 'authenticated' | 'login' | 'policy' | 'terminal';

export interface ArchiveScreenProps {
  readonly renderPlaceImages?: (options: {
    readonly cardIds: readonly string[];
    readonly generation: unknown;
    readonly recoveryGeneration?: number;
    readonly retainLoadedPhotos?: boolean;
    readonly ownerEpoch?: number;
    readonly active?: boolean;
    readonly children: (images: PlaceImagesProjection, onDecodeFailure?: (cardId: string, imageId: string) => void, context?: { readonly displayScope?: string; readonly displayActive?: boolean; readonly loadingCardIds?: readonly string[]; readonly fallbackCardIds?: readonly string[] }) => ReactNode;
  }) => ReactNode;
  readonly authMode: NativeArchiveAuthMode;
  readonly controller: NativeArchiveListController;
  readonly visible?: boolean;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
  readonly onTutorial: () => void;
  readonly onOpenCardDetail: (intent: SavedPlaceLibraryNavigationIntent) => void;
  readonly tutorialEntryRef?: Ref<View>;
  readonly enrichment?: {
    readonly onVisible: (cardIds: readonly string[]) => void;
    readonly onRefresh: () => void;
    readonly labelFor: (cardId: string) => string | null;
  };
  readonly importAction?: {
    readonly onPress: () => void;
    readonly buttonRef: Ref<View>;
    readonly blocked: boolean;
  };
}

const IMPORT_BUTTON_SIZE = 52;
const IMPORT_BUTTON_BOTTOM = 8;

const COLORS = {
  page: '#F7F3EC',
  card: '#FFFFFF',
  border: '#EDE6DC',
  text: '#1E1B18',
  secondary: '#6A635A',
  tertiary: '#8B8377',
  brand: nativeLightTokens.color.primary,
  brandBright: nativeLightTokens.color.primary,
  selected: nativeLightTokens.color.primary,
};


const font = (weight: '400' | '700') =>
  resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', weight);

const styles = StyleSheet.create({
  root: { backgroundColor: COLORS.page, flex: 1 },
  content: { flex: 1 },
  searchRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 8,
    paddingVertical: 8,
    paddingHorizontal: 16,
  },
  searchBox: {
    alignItems: 'center',
    backgroundColor: COLORS.card,
    borderRadius: 8,
    flex: 1,
    flexDirection: 'row',
    height: 44,
    paddingHorizontal: 12,
  },
  searchInput: {
    color: COLORS.text,
    flex: 1,
    fontFamily: font('400'),
    fontSize: 14,
    lineHeight: 20,
    marginLeft: 8,
    minWidth: 0,
    paddingVertical: 0,
  },
  iconButton: { alignItems: 'center', height: 44, justifyContent: 'center', width: 44 },
  filtersStrip: {
    borderBottomColor: COLORS.border,
    borderBottomWidth: 1,
    flexGrow: 0,
    width: '100%',
  },
  filter: {
    alignItems: 'center',
    borderBottomWidth: 2,
    borderBottomColor: 'transparent',
    height: 44,
    justifyContent: 'center',
    paddingHorizontal: 4,
  },
  filterSelected: { borderBottomColor: COLORS.selected },
  filterText: { color: COLORS.brand, opacity: 0.72, fontFamily: font('400'), fontSize: 14, lineHeight: 20 },
  filterTextSelected: { opacity: 1, fontWeight: '700' },
  summary: {
    alignItems: 'center',
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingHorizontal: 16,
  },
  summaryText: { color: COLORS.secondary, fontFamily: font('400'), fontSize: 12, lineHeight: 18 },
  listContent: { gap: 12, paddingBottom: 28, paddingHorizontal: 16 },
  listContentWithImport: { paddingBottom: 28 + IMPORT_BUTTON_SIZE + IMPORT_BUTTON_BOTTOM },
  importAction: {
    position: 'absolute', right: 16, bottom: IMPORT_BUTTON_BOTTOM, zIndex: 1,
    width: IMPORT_BUTTON_SIZE, height: IMPORT_BUTTON_SIZE,
    alignItems: 'center', justifyContent: 'center',
  },
  importActionBackground: {
    position: 'absolute', top: 0, right: 0, bottom: 0, left: 0,
    backgroundColor: nativeLightTokens.color.primary,
    borderColor: 'rgba(255, 255, 255, 0.45)',
    borderWidth: 1,
    borderRadius: IMPORT_BUTTON_SIZE / 2,
    opacity: 0.86,
    boxShadow: '0px 3px 10px 0px rgba(31, 20, 13, 0.14)',
  },
  importActionIcon: { width: 24, height: 24 },
  columns: { gap: 12 },
  card: {
    backgroundColor: COLORS.card,
    borderRadius: 8,
    boxShadow: '0px 2px 4px 0px rgba(0, 0, 0, 0.25)',
  },
  cardPressed: { opacity: 0.78 },
  cardBody: { flex: 1, borderRadius: 8, overflow: 'hidden' },
  photo: {
    backgroundColor: '#EFE9DF',
    overflow: 'hidden',
  },
  cardCopy: { bottom: 10, left: 12, position: 'absolute', right: 12 },
  categoryBadge: {
    backgroundColor: 'rgba(255,255,255,0.82)',
    borderRadius: 6,
    maxWidth: '70%',
    alignSelf: 'flex-end',
    paddingHorizontal: 8,
    paddingVertical: 4,
    position: 'absolute',
    right: 12,
    top: 17,
  },
  category: {
    color: COLORS.brand,
    fontFamily: font('700'),
    fontWeight: '700',
    fontSize: 11,
    lineHeight: 14,
  },
  cardTitle: {
    color: '#FFFFFF',
    fontFamily: font('700'),
    fontWeight: '700',
    fontSize: 15,
    lineHeight: 22,
    paddingRight: 24,
  },
  address: {
    color: '#FFFFFF',
    opacity: 0.9,
    fontFamily: font('400'),
    fontSize: 11,
    lineHeight: 16,
  },
  keywordBox: { paddingHorizontal: 10, paddingVertical: 8 },
  keywords: {
    color: COLORS.secondary,
    fontFamily: font('400'),
    fontSize: 11,
    lineHeight: 16,
  },
  favoriteAction: { position: 'absolute', left: 1, top: 6 },
  moreAction: { position: 'absolute', right: 0 },
  panel: { alignItems: 'center', flex: 1, gap: 10, justifyContent: 'center', padding: 24 },
  searchGuidanceIcon: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.secondaryPressedSurface,
    borderRadius: 32,
    height: 80,
    justifyContent: 'center',
    marginBottom: 8,
    width: 80,
  },
  panelScroll: { flex: 1 },
  panelScrollableContent: { flexGrow: 1 },
  panelTitle: {
    color: COLORS.text,
    fontFamily: font('700'),
    fontSize: 18,
    lineHeight: 24,
    textAlign: 'center',
  },
  panelCopy: {
    color: COLORS.secondary,
    fontFamily: font('400'),
    fontSize: 14,
    lineHeight: 21,
    maxWidth: 290,
    textAlign: 'center',
  },
  footer: { alignItems: 'center', gap: 8, padding: 18 },
  frozenRecovery: {
    backgroundColor: '#FFF4E3',
    borderColor: '#E7D5B9',
    borderRadius: 16,
    borderWidth: 1,
    gap: 12,
    maxHeight: 196,
    marginBottom: 8,
    marginHorizontal: 20,
    padding: 14,
  },
  frozenRecoveryItem: { gap: 8 },
  frozenRecoveryScroll: { flexShrink: 1 },
  frozenRecoveryScrollContent: { gap: 12, paddingBottom: 2 },
  frozenRecoveryTitle: {
    color: COLORS.text,
    fontFamily: font('700'),
    fontSize: 14,
    lineHeight: 20,
  },
  frozenRecoveryCopy: {
    color: COLORS.secondary,
    fontFamily: font('400'),
    fontSize: 13,
    lineHeight: 19,
  },
  listFocusTarget: { height: 1, width: 1, position: 'absolute' },
  sheetRoot: { flex: 1, justifyContent: 'flex-end' },
  sheetBackdrop: {
    backgroundColor: 'rgba(30,27,24,0.38)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  sheet: {
    backgroundColor: COLORS.card,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    gap: 12,
    maxHeight: '78%',
    paddingBottom: 28,
    paddingHorizontal: 20,
    paddingTop: 12,
  },
  sheetHandle: {
    alignSelf: 'center',
    backgroundColor: '#DCD3C6',
    borderRadius: 2,
    height: 4,
    width: 32,
  },
  sheetHeader: {
    alignItems: 'center',
    flexDirection: 'row',
    justifyContent: 'space-between',
    minHeight: 44,
  },
  sheetTitle: { color: COLORS.text, fontFamily: font('700'), fontSize: 18, lineHeight: 24 },
  sheetAction: {
    alignItems: 'center',
    borderBottomColor: COLORS.border,
    borderBottomWidth: 1,
    flexDirection: 'row',
    minHeight: 52,
  },
  sheetActionText: { color: COLORS.text, fontFamily: font('400'), fontSize: 15, lineHeight: 22 },
  sheetScroll: { flexGrow: 0, flexShrink: 1 },
  sheetScrollContent: { gap: 12, paddingBottom: 4 },
  danger: { color: '#6E2020' },
});

function Icon({
  name,
  color = COLORS.secondary,
  size = 20,
}: {
  readonly name: 'search' | 'heart' | 'heartSelected' | 'close' | 'check';
  readonly color?: string;
  readonly size?: number;
}) {
  if (name === 'heart' || name === 'heartSelected') {
    return (
      <Svg accessibilityElementsHidden height={size} viewBox="0 0 22 22" width={size}>
        <Path
          d="M19.1036 4.22604C18.6354 3.75763 18.0795 3.38605 17.4677 3.13254C16.8558 2.87902 16.2001 2.74854 15.5378 2.74854C14.8755 2.74854 14.2197 2.87902 13.6079 3.13254C12.996 3.38605 12.4401 3.75763 11.9719 4.22604L11.0003 5.19771L10.0286 4.22604C9.08289 3.28032 7.80022 2.74903 6.46277 2.74903C5.12532 2.74903 3.84266 3.28032 2.89694 4.22604C1.95122 5.17176 1.41992 6.45443 1.41992 7.79188C1.41992 9.12932 1.95122 10.412 2.89694 11.3577L11.0003 19.461L19.1036 11.3577C19.572 10.8895 19.9436 10.3336 20.1971 9.72178C20.4506 9.10995 20.5811 8.45416 20.5811 7.79188C20.5811 7.1296 20.4506 6.4738 20.1971 5.86197C19.9436 5.25013 19.572 4.69424 19.1036 4.22604Z"
          fill={name === 'heartSelected' ? '#D94A5C' : 'none'}
          stroke="#D94A5C"
          strokeLinecap="round"
          strokeLinejoin="round"
          strokeWidth={1.5125}
        />
      </Svg>
    );
  }
  const common = {
    fill: 'none',
    stroke: color,
    strokeLinecap: 'round' as const,
    strokeLinejoin: 'round' as const,
    strokeWidth: 2,
  };
  return (
    <Svg accessibilityElementsHidden height={size} viewBox="0 0 24 24" width={size}>
      {name === 'search' ? (
        <>
          <Circle {...common} cx={11} cy={11} r={7} />
          <Path {...common} d="m20 20-4-4" />
        </>
      ) : null}
      {name === 'close' ? <Path {...common} d="m6 6 12 12M18 6 6 18" /> : null}
      {name === 'check' ? <Path {...common} d="m5 12 4 4L19 6" /> : null}
    </Svg>
  );
}

export function ArchiveCard({
  item,
  placeImage,
  placeImagePending = false,
  imageDisplayScope,
  imageDisplayActive = true,
  placeImageFallbackAllowed = true,
  enrichmentStatus,
  onImageDecodeFailure,
  controller,
  responsiveMetrics,
  onOpen,
  onOpenSheet,
}: {
  readonly item: ClientLibraryItem;
  readonly placeImage?: PlaceImage | null;
  readonly placeImagePending?: boolean;
  readonly imageDisplayScope?: string;
  readonly imageDisplayActive?: boolean;
  readonly placeImageFallbackAllowed?: boolean;
  readonly enrichmentStatus?: string | null;
  readonly onImageDecodeFailure?: (cardId: string, imageId: string) => void;
  readonly controller: NativeArchiveListController;
  readonly responsiveMetrics: NativeArchiveResponsiveMetrics;
  readonly onOpen: ArchiveScreenProps['onOpenCardDetail'];
  readonly onOpenSheet: (sheet: NativeArchiveSheet, event: GestureResponderEvent) => void;
}) {
  const [pressed, setPressed] = useState(false);
  const optimisticFavorite = controller.snapshot().optimisticFavorites?.[item.cardId];
  const favoriteValue = optimisticFavorite ?? item.favorite;
  const pending =
    controller.snapshot().pendingCardIds.includes(item.cardId) || optimisticFavorite !== undefined;
  const frozenMutation = controller
    .snapshot()
    .frozenMutations.find(({ cardId }) => cardId === item.cardId);
  const frozenFavorite = frozenMutation?.action === 'favorite';
  const frozenRemoval = frozenMutation?.action === 'remove';
  // 주소는 콘텐츠라서 그대로 두고, 주소가 없을 때의 안내만 표시 언어로 바꾼다.
  const address = item.address.displayLabel ?? translateText('주소 정보 없음');
  const source = 'primarySource' in item ? item.primarySource : null;
  const tiktok = typeof source === 'object' && source !== null && 'platform' in source && source.platform === 'TIKTOK';
  const youtube = typeof source === 'object' && source !== null && 'platform' in source && source.platform === 'YOUTUBE';
  return (
    <View style={[styles.card, { height: responsiveMetrics.cardHeight, width: responsiveMetrics.cardWidth }]}>
      <Pressable
        accessibilityLabel={item.displayName + ", " + address + (youtube ? ", YouTube" : tiktok ? ", TikTok" : "") + " " + translateText('상세 보기')}
        accessibilityRole="button"
        onPress={() => onOpen(openSavedPlaceLibraryCard(item.cardId))}
        onPressIn={() => setPressed(true)}
        onPressOut={() => setPressed(false)}
        style={[styles.cardBody, pressed ? styles.cardPressed : null]}
      >
        <View style={[styles.photo, { height: responsiveMetrics.photoHeight }]}>
          <ContentImage
            key={JSON.stringify([controller.principalEpoch, item.cardId, imageDisplayScope])}
            style={StyleSheet.absoluteFill}
            uri={placeImage?.url ?? null}
            fallbackUri={item.thumbnail?.url ?? null}
            pending={placeImagePending}
            retainDuringRefresh
            active={imageDisplayActive}
            fallbackMode="on-error"
            fallbackAllowed={placeImageFallbackAllowed}
            translate={false}
            label={placeImage ? translateText(placeImage.label) : `${item.displayName} ${translateText('장소 사진')}`}
            fallbackLabel={`${item.displayName} ${translateText(youtube ? 'YouTube 영상 썸네일' : tiktok ? 'TikTok 썸네일' : '게시글 썸네일')}`}
            accessible={false}
            onError={() => { if (placeImage) onImageDecodeFailure?.(item.cardId, placeImage.id); }}
          />
          <ImageScrim variant="archive" />
          <View style={styles.categoryBadge}>
            <Text numberOfLines={responsiveMetrics.textLines} style={styles.category} translate={false}>
              {displayCategory(item.displayCategoryLabel)}
            </Text>
          </View>
          <View style={styles.cardCopy}>
            <Text numberOfLines={responsiveMetrics.textLines} style={[styles.cardTitle, { height: responsiveMetrics.titleRowHeight }]} translate={false}>
              {item.displayName}
            </Text>
            <Text numberOfLines={responsiveMetrics.textLines} style={[styles.address, { height: responsiveMetrics.addressRowHeight }]} translate={false}>
              {address}
            </Text>
          </View>
        </View>
        <View style={[styles.keywordBox, { height: responsiveMetrics.cardCopyHeight }]}>
          <Text numberOfLines={2} style={styles.keywords} translate={false}>
            {item.displayKeywords.length
              ? `${item.displayKeywords.map((value) => `#${value}`).join(' ')}${item.hasAdditionalKeywords ? ' …' : ''}`
              : translateText('키워드 없음')}
          </Text>
        </View>
        {enrichmentStatus ? <Text style={[styles.keywords, { paddingHorizontal: 10, paddingBottom: 8 }]}>{enrichmentStatus}</Text> : null}
      </Pressable>
      <Pressable
        accessibilityLabel={
          frozenFavorite
            ? translateText('찜 변경 결과 다시 시도')
            : frozenRemoval
              ? translateText('삭제 결과를 먼저 확인해 주세요')
              : `${item.displayName} ${translateText(favoriteValue ? '찜 해제' : '찜')}`
        }
        accessibilityRole="button"
        accessibilityState={{
          busy: pending,
          disabled: pending || frozenRemoval,
          selected: favoriteValue,
        }}
        disabled={pending || frozenRemoval}
        style={[styles.iconButton, styles.favoriteAction]}
        onPress={() => {
          frozenFavorite
            ? controller.retryFrozenFavorite(item.cardId)
            : void controller.favorite(item);
        }}
      >
        <SelectionFeedback selected={favoriteValue}><Icon name={favoriteValue ? 'heartSelected' : 'heart'} size={22} /></SelectionFeedback>
      </Pressable>
      <Pressable
        accessibilityLabel={`${item.displayName} ${translateText('더보기')}`}
        accessibilityRole="button"
        style={[
          styles.iconButton,
          styles.moreAction,
          { top: responsiveMetrics.photoHeight - 10 - responsiveMetrics.addressRowHeight - responsiveMetrics.titleRowHeight / 2 - 22 },
        ]}
        onPress={(event) => {
          onOpenSheet({ kind: 'more', cardId: item.cardId }, event);
        }}
      >
        <ArchiveIcon name="more" />
      </Pressable>
    </View>
  );
}

export function isNativeArchiveAppendEndzone({
  contentHeight,
  scrollOffset,
  viewportHeight,
}: {
  readonly contentHeight: number;
  readonly scrollOffset: number;
  readonly viewportHeight: number;
}): boolean {
  const distanceFromEnd = contentHeight - viewportHeight - scrollOffset;
  return Number.isFinite(distanceFromEnd) && distanceFromEnd <= 240;
}

export function isNativeArchiveWholeEmpty(
  state: Pick<NativeArchiveState, 'phase' | 'query' | 'response'>,
): boolean {
  return (
    state.phase !== 'idle' &&
    state.response !== null &&
    state.response.library.activeTotal === 0 &&
    state.query.q === null &&
    state.query.primary === 'ALL' &&
    state.query.execution === 'ALL'
  );
}

/**
 * 카테고리 원문이 없을 때 Shared가 넣는 다섯 가지 표시 값. 카테고리 표시 값은 provider가 준 원문의
 * 마지막 조각일 수도 있어 이 값일 때만 번역하고 그 밖의 원문(`호텔`, `한식` 등)은 그대로 둔다.
 */
const FIXED_CATEGORY_LABELS: ReadonlySet<string> = new Set(['카페', '맛집', '전시', '팝업', '기타']);
const displayCategory = (label: string) => (FIXED_CATEGORY_LABELS.has(label) ? translateText(label) : label);

const PRIMARY: readonly [ArchivePrimaryFilter, string][] = [
  ['ALL', '전체'],
  ['FAVORITE', '찜'],
  ['CAFE', '카페'],
  ['FOOD', '맛집'],
  ['EXHIBITION', '전시'],
  ['POPUP', '팝업'],
];
const PRIMARY_WITH_VENUES: readonly [ArchivePrimaryFilter, string][] = [
  ...PRIMARY,
  ['HOTEL', '호텔'],
  ['LEISURE', '여가'],
];

export interface NativeArchiveAuthRecoveryPresentation {
  readonly actionLabel: string | null;
  readonly body: string;
  readonly title: string;
}

export function projectNativeArchiveAuthRecoveryPresentation(
  recovery: NativeArchiveAuthRecovery,
): NativeArchiveAuthRecoveryPresentation {
  const { projection } = recovery;
  if (projection.result === 'retryable' && projection.action === 'confirm-session') {
    return {
      actionLabel: '세션 확인',
      body: '계속하려면 현재 로그인 세션을 확인해 주세요.',
      title: '세션 확인이 필요해요',
    };
  }
  if (projection.result === 'retryable') {
    return {
      actionLabel: '다시 시도',
      body:
        projection.retryNotBeforeEpochMs === null
          ? '네트워크 상태를 확인한 뒤 다시 시도해 주세요.'
          : '요청이 많아요. 잠시 후 다시 시도해 주세요.',
      title: '잠시 후 다시 시도해 주세요',
    };
  }
  if (projection.result === 'auth-required' && projection.action === 'login') {
    return {
      actionLabel: '로그인',
      body: '저장한 장소를 보려면 다시 로그인해 주세요.',
      title: '로그인이 필요해요',
    };
  }
  if (projection.result === 'auth-required') {
    return {
      actionLabel: '약관 확인',
      body: '보관함을 계속 사용하려면 약관을 확인해 주세요.',
      title: '약관 확인이 필요해요',
    };
  }
  return {
    actionLabel: null,
    body: '인증 상태를 확인할 수 없어요. 잠시 후 다시 이용해 주세요.',
    title: '보관함을 표시할 수 없어요',
  };
}

function ArchiveAuthRecoveryPanel({
  recovery,
  onAction,
  scrollable = false,
}: {
  readonly recovery: NativeArchiveAuthRecovery;
  readonly onAction: (key: string) => void;
  readonly scrollable?: boolean;
}) {
  const presentation = projectNativeArchiveAuthRecoveryPresentation(recovery);
  const content = (
    <View accessibilityLiveRegion="polite" style={styles.panel}>
      <Text style={styles.panelTitle}>{presentation.title}</Text>
      <Text style={styles.panelCopy}>{presentation.body}</Text>
      {presentation.actionLabel === null ? null : (
        <Button label={presentation.actionLabel} onPress={() => onAction(recovery.key)} />
      )}
    </View>
  );
  return scrollable ? (
    <ScrollView
      contentContainerStyle={styles.panelScrollableContent}
      showsVerticalScrollIndicator={false}
      style={styles.panelScroll}
    >
      {content}
    </ScrollView>
  ) : (
    content
  );
}

function AuthPanel({
  mode,
  active,
  onLogin,
  onPolicy,
}: {
  readonly mode: Exclude<NativeArchiveAuthMode, 'authenticated'>;
  readonly active: boolean;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
}) {
  if (mode === 'loading') return <ArchiveSkeleton active={active} />;
  const login = mode === 'login';
  const policy = mode === 'policy';
  return (
    <ScrollView
      contentContainerStyle={styles.panelScrollableContent}
      showsVerticalScrollIndicator={false}
      style={styles.panelScroll}
    >
      <View style={styles.panel}>
        <Text style={styles.panelTitle}>
          {login
            ? '로그인이 필요해요'
            : policy
              ? '약관 확인이 필요해요'
              : '보관함을 표시할 수 없어요'}
        </Text>
        <Text style={styles.panelCopy}>
          {login
            ? '저장한 장소를 보려면 로그인해 주세요.'
            : policy
              ? '보관함을 사용하려면 약관을 확인해 주세요.'
              : '잠시 후 다시 이용해 주세요.'}
        </Text>
        {login || policy ? (
          <Button label={login ? '로그인' : '약관 확인'} onPress={login ? onLogin : onPolicy} />
        ) : null}
      </View>
    </ScrollView>
  );
}

export function ArchiveFrozenMutationRecovery({
  attempts,
  authRecoveries = [],
  pendingCardIds,
  onRetry,
}: {
  readonly attempts: readonly FrozenMutation[];
  readonly authRecoveries?: readonly NativeArchiveAuthRecovery[];
  readonly pendingCardIds: readonly string[];
  readonly onRetry: (cardId: string) => void;
}) {
  if (attempts.length === 0) return null;
  return (
    <View accessibilityLiveRegion="polite" style={styles.frozenRecovery}>
      <Text style={styles.frozenRecoveryTitle}>처리 결과를 다시 확인해 주세요</Text>
      <ScrollView
        contentContainerStyle={styles.frozenRecoveryScrollContent}
        nestedScrollEnabled
        showsVerticalScrollIndicator={false}
        style={styles.frozenRecoveryScroll}
      >
        {attempts.map((attempt) => {
          const pending = pendingCardIds.includes(attempt.cardId);
          const favorite = attempt.action === 'favorite';
          const authRecovery = authRecoveries.find(
            ({ target }) => target.kind === 'mutation' && target.attempt.cardId === attempt.cardId,
          );
          const authPresentation =
            authRecovery === undefined
              ? null
              : projectNativeArchiveAuthRecoveryPresentation(authRecovery);
          return (
            <View key={attempt.cardId} style={styles.frozenRecoveryItem}>
              <Text style={styles.frozenRecoveryCopy} translate={false}>
                {attempt.displayName}
                {translateText(favorite ? '의 찜 변경 결과를 확인하지 못했어요.' : '의 삭제 결과를 확인하지 못했어요.')}
              </Text>
              <Button
                accessibilityLabel={`${attempt.displayName} ${translateText(favorite ? '찜 변경 결과 다시 확인' : '삭제 결과 다시 확인')}`}
                accessibilityState={{ busy: pending }}
                disabled={pending || authPresentation?.actionLabel === null}
                label={pending ? '확인 중…' : (authPresentation?.actionLabel ?? '결과 다시 확인')}
                variant="secondary"
                onPress={() => onRetry(attempt.cardId)}
              />
            </View>
          );
        })}
      </ScrollView>
    </View>
  );
}

/** A retained position is an initial value, never a controlled scroll position. */
export function ArchiveScrollList({
  initialScrollOffset,
  listRef,
  ...props
}: Omit<FlatListProps<ClientLibraryItem>, 'contentOffset'> & {
  readonly initialScrollOffset: number;
  readonly listRef: Ref<FlatList<ClientLibraryItem>>;
}) {
  const initialOffset = useRef({ x: 0, y: initialScrollOffset });
  return <FlatList {...props} ref={listRef} contentOffset={initialOffset.current} />;
}

function searchGuidance(draft: string): string {
  const length = [...draft.normalize('NFC').trim()].length;
  if (length < 2) return '두 글자 이상 입력해주세요.';
  if (length > 64) return '검색어를 64자 이내로 입력해주세요.';
  return '검색어를 다시 확인해주세요.';
}

export function ArchiveScreen({
  renderPlaceImages,
  authMode,
  controller,
  visible = true,
  onLogin,
  onPolicy,
  onTutorial,
  onOpenCardDetail,
  tutorialEntryRef,
  importAction,
  enrichment,
}: ArchiveScreenProps) {
  const insets = useSafeAreaInsets();
  const { fontScale, width } = useWindowDimensions();
  const responsiveMetrics = createNativeArchiveResponsiveMetrics(fontScale, width);
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const primaryFilters = state.venueFilters ? PRIMARY_WITH_VENUES : PRIMARY;
  const filterLayout = createNativeArchiveFilterLayout(fontScale, width, primaryFilters.length);
  const [draft, setDraft] = useState(state.query.q ?? '');
  const [searchHint, setSearchHint] = useState<string | null>(null);
  const [searchActive, setSearchActive] = useState(false);
  const list = useRef<FlatList<ClientLibraryItem>>(null);
  const [visibleCardIds, setVisibleCardIds] = useState<readonly string[]>([]);
  const enrichmentVisible = visible && authMode === 'authenticated' && state.sheet === null && !importAction?.blocked;
  const enrichmentConfigured = useRef(enrichment !== undefined);
  enrichmentConfigured.current = enrichment !== undefined;
  const [onViewableItemsChanged] = useState(() => ((info: { viewableItems: Array<{ item: ClientLibraryItem; isViewable: boolean }> }) => {
    if (enrichmentConfigured.current) {
      setVisibleCardIds(info.viewableItems.filter((entry) => entry.isViewable).slice(0, 50).map((entry) => entry.item.cardId));
    }
  }));
  const observeVisibleCards = enrichment?.onVisible;
  useEffect(() => {
    observeVisibleCards?.(enrichmentVisible ? visibleCardIds : []);
  }, [enrichmentVisible, visibleCardIds, observeVisibleCards, controller.principalEpoch]);
  useEffect(() => () => observeVisibleCards?.([]), [observeVisibleCards]);
  const listScrollOffset = useRef(state.scrollOffset);
  const listContentHeight = useRef<number | null>(null);
  const listViewportHeight = useRef<number | null>(null);
  const appliedScrollReset = useRef(state.scrollResetGeneration);
  useLayoutEffect(() => {
    if (appliedScrollReset.current === state.scrollResetGeneration) return;
    appliedScrollReset.current = state.scrollResetGeneration;
    listScrollOffset.current = 0;
    listContentHeight.current = null;
    list.current?.scrollToOffset({animated: false, offset: 0});
  }, [state.scrollResetGeneration]);
  const search = useRef<TextInput>(null);
  const listFocusTarget = useRef<View | null>(null);
  const sheetOriginTag = useRef<number | null>(null);
  const previousSheet = useRef<NativeArchiveSheet>(null);

  useEffect(() => {
    controller.setVisible(visible && authMode === 'authenticated');
    return () => {
      controller.setScrollOffset(listScrollOffset.current);
      controller.setVisible(false);
    };
  }, [authMode, controller, visible]);

  useEffect(() => {
    if (!visible || authMode !== 'authenticated') return;
    let q: string;
    try {
      q = normalizeSavedPlaceLibrarySearch(draft);
    } catch {
      const timeout = globalThis.setTimeout(() => {
        setSearchHint(searchGuidance(draft));
      }, 1_000);
      return () => globalThis.clearTimeout(timeout);
    }
    const timeout = globalThis.setTimeout(() => {
      setSearchHint(null);
      if ((state.query.q ?? '') !== q) {
        listScrollOffset.current = 0;
        list.current?.scrollToOffset({ animated: false, offset: 0 });
        controller.setQuery(applyNativeArchiveSearch(state.query, q || null));
      }
    }, 300);
    return () => globalThis.clearTimeout(timeout);
  }, [authMode, controller, draft, state.query, visible]);

  useEffect(() => {
    const prior = previousSheet.current;
    previousSheet.current = state.sheet;
    if (prior !== null && state.sheet === null) {
      const removedOrigin =
        'cardId' in prior && !state.items.some(({ cardId }) => cardId === prior.cardId);
      const target = removedOrigin
        ? findNodeHandle(listFocusTarget.current)
        : sheetOriginTag.current;
      sheetOriginTag.current = null;
      if (target !== null) {
        const task = InteractionManager.runAfterInteractions(() => {
          AccessibilityInfo.setAccessibilityFocus(target);
        });
        return () => task.cancel();
      }
    }
    return undefined;
  }, [state.items, state.sheet]);

  useEffect(() => {
    if (state.notice === null) return;
    const id = state.notice.id;
    const timeout = globalThis.setTimeout(() => controller.clearNotice(id), 2_000);
    return () => globalThis.clearTimeout(timeout);
  }, [controller, state.notice]);

  const applySearch = () => {
    try {
      const q = normalizeSavedPlaceLibrarySearch(draft);
      setSearchHint(null);
      setQuery(applyNativeArchiveSearch(state.query, q || null));
      setSearchActive(false);
      search.current?.blur();
    } catch {
      setSearchHint(searchGuidance(draft));
    }
  };
  const setQuery = (query: NativeArchiveQueryState) => {
    listScrollOffset.current = 0;
    list.current?.scrollToOffset({ animated: false, offset: 0 });
    controller.setQuery(query);
  };
  const rememberSettledScroll = (event: NativeSyntheticEvent<NativeScrollEvent>) => {
    const offset = event.nativeEvent.contentOffset.y;
    if (!Number.isFinite(offset)) return;
    listScrollOffset.current = Math.max(0, offset);
    controller.setScrollOffset(listScrollOffset.current);
  };
  const openCardDetail = (intent: SavedPlaceLibraryNavigationIntent) => {
    controller.setScrollOffset(listScrollOffset.current);
    onOpenCardDetail(intent);
  };
  const openSheet = (sheet: NativeArchiveSheet, event: GestureResponderEvent) => {
    sheetOriginTag.current = findNodeHandle(event.currentTarget as never);
    controller.openSheet(sheet);
  };
  const appendIfInEndzone = (scrollOffset: number) => {
    if (listContentHeight.current === null || listViewportHeight.current === null) return;
    if (
      isNativeArchiveAppendEndzone({
        contentHeight: listContentHeight.current,
        scrollOffset,
        viewportHeight: listViewportHeight.current,
      })
    ) {
      void controller.append();
    }
  };
  let normalizedDraft: string | null = null;
  let draftIsValid = true;
  try {
    normalizedDraft = normalizeSavedPlaceLibrarySearch(draft) || null;
  } catch {
    draftIsValid = false;
  }
  const searchPresentationPending = !draftIsValid || normalizedDraft !== (state.query.q ?? null);
  const selectedId = state.sheet !== null && 'cardId' in state.sheet ? state.sheet.cardId : null;
  const selected = state.items.find(({ cardId }) => cardId === selectedId) ?? null;
  const selectedMutationPending = selectedId !== null && state.pendingCardIds.includes(selectedId);
  const wholeEmpty = isNativeArchiveWholeEmpty(state);
  const filteredEmpty = state.items.length === 0 &&
    (state.phase === 'loaded' || state.response !== null);
  const orphanedMutations = selectOrphanedNativeArchiveMutations(state);
  const initialAuthRecovery = state.authRecoveries.find(({ target }) => target.kind === 'initial');
  const appendAuthRecovery = state.authRecoveries.find(({ target }) => target.kind === 'append');
  const keywordAuthRecovery = state.authRecoveries.find(
    ({ target }) => target.kind === 'keywords' && target.cardId === selectedId,
  );
  const refreshFailure = state.phase === 'error' ? (
    initialAuthRecovery === undefined ? (
      <View style={styles.footer}>
        <Text accessibilityRole="alert" style={styles.panelCopy}>최신 보관함 정보를 확인하지 못했어요.</Text>
        <Button label="다시 시도" onPress={() => controller.retryInitial()} />
      </View>
    ) : (
      <ArchiveAuthRecoveryPanel
        recovery={initialAuthRecovery}
        onAction={(key) => controller.activateAuthRecovery(key)}
      />
    )
  ) : null;

  const render = (photos?: PlaceImagesProjection, onDecodeFailure?: (cardId: string, imageId: string) => void, context?: { readonly displayScope?: string; readonly displayActive?: boolean; readonly loadingCardIds?: readonly string[]; readonly fallbackCardIds?: readonly string[] }) => (
    <Surface style={styles.root} variant="canvas">
      <View
        accessibilityElementsHidden={state.sheet !== null}
        importantForAccessibility={state.sheet !== null ? 'no-hide-descendants' : 'auto'}
        pointerEvents={state.sheet !== null ? 'none' : 'auto'}
        style={styles.content}
      >
        {authMode !== 'authenticated' ? (
          <AuthPanel active={visible} mode={authMode} onLogin={onLogin} onPolicy={onPolicy} />
        ) : (
          <>
            <View style={styles.searchRow}>
              <View style={[styles.searchBox, { height: responsiveMetrics.searchHeight }]}>
                <ArchiveIcon name="search" />
                <TextInput
                  ref={search}
                  accessibilityLabel={translateText('장소명, 주소, 키워드 검색')}
                  placeholder={translateText('장소명, 주소, 키워드 검색')}
                  placeholderTextColor={COLORS.tertiary}
                  returnKeyType="search"
                  style={styles.searchInput}
                  value={draft}
                  onChangeText={(value) => {
                    setSearchHint(null);
                    setDraft(value);
                  }}
                  onFocus={() => {
                    setSearchActive(true);
                    if (state.query.execution !== 'ALL') {
                      setQuery(applyNativeArchiveSearch(state.query, state.query.q));
                    }
                  }}
                  onSubmitEditing={applySearch}
                />
                {searchActive ? (
                  <Pressable
                    accessibilityLabel={translateText('검색 취소')}
                    accessibilityRole="button"
                    style={styles.iconButton}
                    onPress={() => {
                      setDraft('');
                      setSearchHint(null);
                      setQuery(applyNativeArchiveSearch(state.query, null));
                      setSearchActive(false);
                      search.current?.blur();
                    }}
                  >
                    <Icon name="close" size={18} />
                  </Pressable>
                ) : draft.length > 0 ? (
                  <Pressable
                    accessibilityLabel={translateText('검색 지우기')}
                    accessibilityRole="button"
                    style={styles.iconButton}
                    onPress={() => {
                      setDraft('');
                      setSearchHint(null);
                      setQuery(applyNativeArchiveSearch(state.query, null));
                    }}
                  >
                    <Icon name="close" size={18} />
                  </Pressable>
                ) : null}
              </View>
              <Pressable
                accessibilityLabel={translateText('정렬')}
                accessibilityRole="button"
                style={styles.iconButton}
                onPress={(event) => openSheet({ kind: 'sort' }, event)}
              >
                <ArchiveIcon name="sort" />
              </Pressable>
            </View>
            <ScrollView
              testID="archive-primary-filters"
              horizontal
              alwaysBounceHorizontal={false}
              showsHorizontalScrollIndicator={false}
              keyboardShouldPersistTaps="handled"
              style={[styles.filtersStrip, { height: responsiveMetrics.filterHeight }]}
              contentContainerStyle={{
                columnGap: filterLayout.gap,
                paddingHorizontal: filterLayout.paddingHorizontal,
              }}
            >
              {primaryFilters.map(([value, label]) => {
                const selectedFilter = state.query.primary === value;
                return (
                  <Pressable
                    key={value}
                    accessibilityRole="button"
                    accessibilityState={{ selected: selectedFilter }}
                    style={[
                      styles.filter,
                      { height: responsiveMetrics.filterHeight, width: filterLayout.tabWidth },
                      selectedFilter ? styles.filterSelected : null,
                    ]}
                    onPress={() => setQuery({ ...state.query, primary: value })}
                  >
                    <Text
                      numberOfLines={1}
                      style={[styles.filterText, selectedFilter ? styles.filterTextSelected : null]}
                    >
                      {label}
                    </Text>
                  </Pressable>
                );
              })}
            </ScrollView>
            <View style={[styles.summary, { minHeight: responsiveMetrics.summaryHeight }]}>
              <Text style={styles.summaryText}>저장한 장소 {state.response?.library.activeTotal ?? '—'}</Text>
              <Text style={styles.summaryText}>{state.query.sort === 'NAME' ? '이름순' : '최신순'}</Text>
            </View>
            <View
              ref={listFocusTarget}
              accessible
              accessibilityLabel={translateText('보관함 목록')}
              style={styles.listFocusTarget}
            />
            <ArchiveFrozenMutationRecovery
              attempts={orphanedMutations}
              authRecoveries={state.authRecoveries}
              pendingCardIds={state.pendingCardIds}
              onRetry={(cardId) => controller.retryFrozen(cardId)}
            />
            {searchPresentationPending ? (
              draftIsValid ? (
                <ArchiveSkeleton active={visible} label="검색 결과를 확인하고 있어요" />
              ) : (
                <ScrollView
                  contentContainerStyle={styles.panelScrollableContent}
                  keyboardShouldPersistTaps="handled"
                  showsVerticalScrollIndicator={false}
                  style={styles.panelScroll}
                >
                  <View style={styles.panel}>
                    {searchHint ? (
                      <View
                        accessibilityLiveRegion="polite"
                        style={{ alignItems: 'center', gap: 10 }}
                      >
                        <View accessible={false} style={styles.searchGuidanceIcon}>
                          <Icon color={COLORS.brandBright} name="search" size={28} />
                        </View>
                        <Text accessibilityRole="alert" style={styles.panelTitle}>
                          {searchHint}
                        </Text>
                        <Text style={styles.panelCopy}>
                          장소명, 주소, 키워드로{'\n'}찾고 싶은 장소를 검색해 보세요.
                        </Text>
                      </View>
                    ) : null}
                  </View>
                </ScrollView>
              )
            ) : (state.phase === 'idle' || state.phase === 'loading') && state.items.length === 0 && state.response === null ? (
              <ArchiveSkeleton active={visible} />
            ) : state.phase === 'error' && state.response === null && state.items.length === 0 ? (
              initialAuthRecovery === undefined ? (
                <ScrollView
                  contentContainerStyle={styles.panelScrollableContent}
                  showsVerticalScrollIndicator={false}
                  style={styles.panelScroll}
                >
                  <View style={styles.panel}>
                    <Text style={styles.panelTitle}>보관함을 불러오지 못했어요</Text>
                    <Text style={styles.panelCopy}>
                      네트워크 상태를 확인한 뒤 다시 시도해 주세요.
                    </Text>
                    <Button label="다시 시도" onPress={() => controller.retryInitial()} />
                  </View>
                </ScrollView>
              ) : (
                <ArchiveAuthRecoveryPanel
                  recovery={initialAuthRecovery}
                  scrollable
                  onAction={(key) => controller.activateAuthRecovery(key)}
                />
              )
            ) : filteredEmpty ? (
              <ScrollView
                alwaysBounceVertical
                refreshControl={<RefreshControl refreshing={state.phase === 'loading'} onRefresh={() => controller.refresh()} />}
                contentContainerStyle={styles.panelScrollableContent}
                showsVerticalScrollIndicator={false}
                style={styles.panelScroll}
              >
                <View style={styles.panel}>
                  <Image
                    accessible={false}
                    resizeMode="contain"
                    source={wholeEmpty ? archiveAcorn : archiveSquirrelDisappointed}
                    style={{ height: wholeEmpty ? 72 : 112, width: wholeEmpty ? 72 : 112 }}
                  />
                  <Text style={styles.panelTitle}>
                    {wholeEmpty
                      ? '아직 저장한 장소가 없어요'
                      : state.query.q
                        ? '검색 결과가 없어요'
                        : '조건에 맞는 장소가 없어요'}
                  </Text>
                  <Text style={styles.panelCopy}>
                    {wholeEmpty
                      ? '인스타그램 링크에서 장소를 찾아 보관함에 저장해 보세요.'
                      : state.query.q
                        ? '검색어를 바꾸거나 전체 장소를 확인해 보세요.'
                        : '필터를 바꾸거나 전체 장소를 확인해 보세요.'}
                  </Text>
                  <Button
                    buttonRef={wholeEmpty ? tutorialEntryRef : undefined}
                    label={wholeEmpty ? '가져오는 방법 보기' : '전체 보기'}
                    onPress={
                      wholeEmpty
                        ? onTutorial
                        : () => {
                            setDraft('');
                            setQuery({
                              q: null,
                              primary: 'ALL',
                              execution: 'ALL',
                              sort: state.query.sort,
                            });
                          }
                    }
                  />
                </View>
                {refreshFailure}
              </ScrollView>
            ) : (
              <ArchiveScrollList
                key={responsiveMetrics.columns}
                numColumns={responsiveMetrics.columns}
                columnWrapperStyle={responsiveMetrics.columns === 2 ? styles.columns : undefined}
                onRefresh={() => { controller.refresh(); enrichment?.onRefresh(); }}
                refreshing={state.phase === 'loading'}
                listRef={list}
                initialScrollOffset={listScrollOffset.current}
                data={state.items}
                keyExtractor={({ cardId }) => cardId}
                onViewableItemsChanged={onViewableItemsChanged}
                contentContainerStyle={[styles.listContent, importAction && styles.listContentWithImport]}
                showsVerticalScrollIndicator={false}
                onContentSizeChange={(_width, height) => {
                  listContentHeight.current = height;
                  appendIfInEndzone(listScrollOffset.current);
                }}
                onLayout={(event) => {
                  listViewportHeight.current = event.nativeEvent.layout.height;
                  appendIfInEndzone(listScrollOffset.current);
                }}
                renderItem={({ item }) => (
                  <ArchiveCard
                    onImageDecodeFailure={onDecodeFailure}
                    controller={controller}
                    item={item}
                    enrichmentStatus={enrichmentVisible ? enrichment?.labelFor(item.cardId) : undefined}
                    placeImage={
                      photos === undefined ? undefined : (photos[item.cardId]?.images[0] ?? null)
                    }
                    imageDisplayScope={context?.displayScope}
                    imageDisplayActive={context?.displayActive ?? (visible && authMode === 'authenticated')}
                    placeImagePending={context?.loadingCardIds?.includes(item.cardId) ?? false}
                    placeImageFallbackAllowed={context?.fallbackCardIds?.includes(item.cardId) ?? true}
                    onOpen={openCardDetail}
                    onOpenSheet={openSheet}
                    responsiveMetrics={responsiveMetrics}
                  />
                )}
                onScroll={(event: NativeSyntheticEvent<NativeScrollEvent>) => {
                  const { contentOffset, contentSize, layoutMeasurement } = event.nativeEvent;
                  if (!Number.isFinite(contentOffset.y)) return;
                  listContentHeight.current = contentSize.height;
                  listViewportHeight.current = layoutMeasurement.height;
                  listScrollOffset.current = Math.max(0, contentOffset.y);
                  appendIfInEndzone(contentOffset.y);
                }}
                onScrollEndDrag={rememberSettledScroll}
                onMomentumScrollEnd={rememberSettledScroll}
                scrollEventThrottle={120}
                ListFooterComponent={
                  refreshFailure ?? (state.append === 'loading' ? (
                    <ArchiveSkeleton active={visible} append label="다음 장소를 불러오고 있어요" />
                  ) : state.append === 'error' ? (
                    appendAuthRecovery === undefined ? (
                      <View style={styles.footer}>
                        <Text style={styles.panelCopy}>다음 장소를 불러오지 못했어요.</Text>
                        <Button label="다시 시도" onPress={() => void controller.append()} />
                      </View>
                    ) : (
                      <ArchiveAuthRecoveryPanel
                        recovery={appendAuthRecovery}
                        onAction={(key) => controller.activateAuthRecovery(key)}
                      />
                    )
                  ) : state.append === 'refresh' ? (
                    <View style={styles.footer}>
                      <Text style={styles.panelCopy}>목록이 변경되었어요.</Text>
                      <Button label="새로고침" onPress={() => controller.refresh()} />
                    </View>
                  ) : null)
                }
              />
            )}
          </>
        )}
      </View>
      {importAction && visible && authMode === 'authenticated' && state.sheet === null && !importAction.blocked ? (
        <Pressable
          cssInterop={false}
          ref={importAction.buttonRef}
          accessibilityRole="button"
          accessibilityLabel={translateText('장소 가져오기')}
          onPress={importAction.onPress}
          style={({ pressed }) => [styles.importAction, pressed && styles.cardPressed]}
        >
          <View pointerEvents="none" accessible={false} style={styles.importActionBackground} />
          <ExpoImage accessible={false} source={importDownloadIcon} style={styles.importActionIcon} />
        </Pressable>
      ) : null}
      <Modal
        active={visible}
        motion="sheet"
        onRequestClose={() => controller.closeSheet()}
        transparent
        visible={state.sheet !== null}
      >
        <View style={styles.sheetRoot}>
          <Pressable
            accessible={false}
            style={styles.sheetBackdrop}
            onPress={() => controller.closeSheet()}
          />
          <FeedbackPanel
            accessibilityViewIsModal
            style={[styles.sheet, { paddingBottom: Math.max(insets.bottom, 28) }]}
          >
            <View style={styles.sheetHandle} />
            <View style={styles.sheetHeader}>
              <Text style={styles.sheetTitle}>
                {state.sheet?.kind === 'sort'
                  ? '정렬'
                  : state.sheet?.kind === 'keywords'
                    ? '전체 키워드'
                    : state.sheet?.kind === 'delete'
                      ? '보관함에서 삭제'
                      : '장소 관리'}
              </Text>
              <Pressable
                accessibilityLabel={translateText('닫기')}
                accessibilityRole="button"
                style={styles.iconButton}
                onPress={() => controller.closeSheet()}
              >
                <Icon name="close" />
              </Pressable>
            </View>
            <ScrollView
              contentContainerStyle={styles.sheetScrollContent}
              keyboardShouldPersistTaps="handled"
              showsVerticalScrollIndicator={false}
              style={styles.sheetScroll}
            >
              {state.sheet?.kind === 'sort' ? (
                <>
                  {(
                    [
                      ['RECENT', '최근 저장순'],
                      ['NAME', '장소 이름순'],
                    ] as const
                  ).map(([sort, label]) => (
                    <Pressable
                      accessibilityLabel={translateText(label)}
                      accessibilityRole="button"
                      accessibilityState={{ selected: state.query.sort === sort }}
                      key={sort}
                      style={styles.sheetAction}
                      onPress={() => {
                        controller.closeSheet();
                        setQuery({ ...state.query, sort });
                      }}
                    >
                      <Icon
                        color={state.query.sort === sort ? COLORS.brand : 'transparent'}
                        name="check"
                      />
                      <Text style={styles.sheetActionText}>{label}</Text>
                    </Pressable>
                  ))}
                </>
              ) : null}
              {state.sheet?.kind === 'more' && selected ? (
                <>
                  <Pressable
                    accessibilityLabel={translateText('전체 키워드 보기')}
                    accessibilityRole="button"
                    style={styles.sheetAction}
                    onPress={() => void controller.openKeywords(selected.cardId)}
                  >
                    <Text style={styles.sheetActionText}>
                      전체 키워드 보기 ({selected.keywordCount})
                    </Text>
                  </Pressable>
                  <Pressable
                    accessibilityLabel={translateText('보관함에서 삭제')}
                    accessibilityRole="button"
                    style={styles.sheetAction}
                    onPress={() =>
                      controller.openSheet({ kind: 'delete', cardId: selected.cardId })
                    }
                  >
                    <Text style={[styles.sheetActionText, styles.danger]}>보관함에서 삭제</Text>
                  </Pressable>
                </>
              ) : null}
              {state.sheet?.kind === 'keywords' ? (
                state.keywords === 'loading' ? (
                  <ActivityIndicator color={COLORS.brand} />
                ) : state.keywords === 'error' ? (
                  keywordAuthRecovery === undefined ? (
                    <>
                      <Text style={styles.panelCopy}>키워드를 불러오지 못했어요.</Text>
                      {selectedId ? (
                        <Button
                          label="다시 시도"
                          onPress={() => void controller.openKeywords(selectedId)}
                        />
                      ) : null}
                    </>
                  ) : (
                    <ArchiveAuthRecoveryPanel
                      recovery={keywordAuthRecovery}
                      onAction={(key) => controller.activateAuthRecovery(key)}
                    />
                  )
                ) : state.keywords === 'idle' ? null : (
                  <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 8 }}>
                    {state.keywords.keywords.map((keyword) => (
                      <Text key={keyword} style={styles.keywords} translate={false}>
                        #{keyword}
                      </Text>
                    ))}
                  </View>
                )
              ) : null}
              {state.sheet?.kind === 'delete' && selected ? (
                <>
                  <Text style={styles.panelCopy}>
                    이 장소를 개인 보관함에서 삭제할까요? 저장 관계만 제거되며 취소할 수 없어요.
                  </Text>
                  <Button
                    accessibilityState={{ busy: selectedMutationPending }}
                    disabled={selectedMutationPending}
                    label={
                      selectedMutationPending
                        ? '삭제 중…'
                        : state.frozenMutations.some(
                              ({ action, cardId }) =>
                                action === 'remove' && cardId === selected.cardId,
                            )
                          ? '결과 다시 확인'
                          : '삭제'
                    }
                    variant="secondary"
                    onPress={() => {
                      const frozen = state.frozenMutations.some(
                        ({ action, cardId }) => action === 'remove' && cardId === selected.cardId,
                      );
                      frozen
                        ? controller.retryFrozen(selected.cardId)
                        : void controller.remove(selected);
                    }}
                  />
                </>
              ) : null}
            </ScrollView>
          </FeedbackPanel>
        </View>
      </Modal>
      {state.notice ? (
        <Toast
          message={state.notice.message}
          tone={
            state.notice.tone === 'success' || state.notice.message === '최신 상태를 유지했어요.'
              ? 'success'
              : 'error'
          }
        />
      ) : null}
    </Surface>
  );
  return process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED === '1' || process.env.EXPO_PUBLIC_PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED === '1'
    ? (renderPlaceImages?.({
        // Retained cards still need their photos while the list is revalidating or retrying.
        cardIds: state.items.map((item) => item.cardId),
        generation: state.imageGeneration ?? 0,
        recoveryGeneration: state.imageRecoveryGeneration ?? 0,
        retainLoadedPhotos: true,
        ownerEpoch: controller.principalEpoch,
        active: visible && authMode === 'authenticated',
        children: render,
      }) ?? render({}))
    : render();
}
