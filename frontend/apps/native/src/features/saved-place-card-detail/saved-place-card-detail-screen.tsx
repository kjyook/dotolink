import { FeedbackModal as Modal, FeedbackPanel } from '../../components/ui/feedback-modal';
import { SelectionFeedback } from '../../components/ui/selection-feedback';
import { ContentImage } from '../../components/ui/content-image';
import {PlaceInformationSources} from './place-information-sources';
import {collectNativeInformationSources, collectNativeServerTextCells} from './native-detail-presentation';
import {informationListLines} from './information-list';
import {selectNativeDetailVisibleInformation, type NaverDirectInformationView} from './naver-direct-presentation';
import type { PlaceImage } from '@pinpop/shared/place-images';
import { PlaceImageGallery } from './place-image-gallery';
import { DetailConfirmationValue } from './saved-place-card-detail-confirmation-value';
import { VisitCountBadge } from './visit-stamp';
import { DetailNoticeToast } from './notice-toast';
import { useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import {
  AccessibilityInfo,
  Image,
  InteractionManager,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  findNodeHandle,
  useWindowDimensions,
  type GestureResponderEvent,
  type PressableProps,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { placeCandidateTokens } from '@pinpop/design-system/tokens';
import { isSavedPlaceCardDetailCellVisible } from '@pinpop/shared/saved-place-card-detail-client';
import type {
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailClientState,
  SavedPlaceCardDetailDisclosureTarget,
  SavedPlaceCardDetailExternalAction,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailPlaceholderControlId,
  SavedPlaceCardDetailWebInformationPresentation,
} from '@pinpop/shared/saved-place-card-detail-client';

import { Text } from '../../components/ui';
import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import type { VisitRecordPresentation } from './visit-record-controller';
import { SavedPlaceCardDetailSkeleton } from './saved-place-card-detail-skeleton';
import { InformationSkeleton } from './information-skeleton';
import {
  projectNativeSignatureWebInformation,
  projectNativeV22Information,
  type NativeDetailPresentation,
} from './native-detail-presentation';
import {
  SavedPlaceCardDetailIcon,
  type SavedPlaceCardDetailIconName,
} from './saved-place-card-detail-icons';
import { translateText } from '../../components/ui/localization';
import {
  displayAddress,
  displayCategoryLine,
  displayCellValue,
  displayDay,
  displayHoursLine,
  displayInformationLine,
} from './display-content';

const COLORS = {
  brand: nativeLightTokens.color.navigationSelected,
  onCta: nativeLightTokens.color.navigationOnFab,
  sourceActionContent: '#5E3C25',
  textPrimary: nativeLightTokens.color.headerContent,
  textSecondary: nativeLightTokens.color.navigationLabel,
  textTertiary: nativeLightTokens.color.navigationContent,
} as const;

export interface SavedPlaceCardDetailScreenProps {
  readonly informationLoading?: boolean;
  readonly informationEmpty?: boolean;
  readonly sharedEnrichmentControls?: import('react').ReactNode;
  readonly placeImages?: readonly PlaceImage[];
  readonly placeImagesRevision?: string;
  readonly onImageDecodeFailure?: (imageId: string) => void;
  readonly onImageSelectionChange?: (imageId: string) => void;
  readonly navigation?: PageNavigation;
  readonly state: SavedPlaceCardDetailClientState;
  readonly details?: NativeDetailPresentation | null;
  readonly reduceMotion: boolean;
  readonly onBack: () => void;
  readonly onRetry: () => void;
  readonly onAuthAction: () => void;
  readonly onToggle: (target: SavedPlaceCardDetailDisclosureTarget) => void;
  readonly onPlaceholder: (controlId: SavedPlaceCardDetailPlaceholderControlId) => void;
  readonly onExternal: (action: SavedPlaceCardDetailExternalAction) => void;
  readonly onDirections?: () => void;
  readonly auxiliaryActionsEnabled: boolean;
  readonly favorite:
    | { readonly phase: 'loading' }
    | { readonly phase: 'failed'; readonly action: 'retry-read'; readonly value: boolean | null }
    | { readonly phase: 'saving' | 'unknown'; readonly value: boolean }
    | { readonly phase: 'ready'; readonly value: boolean; readonly revision: number };
  readonly onFavorite: () => void;
  readonly visit:
    | { readonly phase: 'loading' }
    | { readonly phase: 'failed' }
    | { readonly phase: 'ready'; readonly value: number };
  readonly onVisitRetry: () => void;
  readonly visitRecord?: VisitRecordPresentation;
  readonly onVisitSettings?: () => void;
  readonly onLocationVisitRetry?: () => void;
  readonly onRecordVisit?: () => void;
  readonly onCopyAddress: (address: string | null) => boolean;
}

interface FeedbackPressableProps extends Omit<PressableProps, 'style'> {
  readonly style: StyleProp<ViewStyle>;
}

function FeedbackPressable({ onPressIn, onPressOut, style, ...props }: FeedbackPressableProps) {
  const [pressed, setPressed] = useState(false);
  return (
    <Pressable
      {...props}
      onPressIn={(event) => {
        setPressed(true);
        onPressIn?.(event);
      }}
      onPressOut={(event) => {
        setPressed(false);
        onPressOut?.(event);
      }}
      style={[style, pressed ? styles.pressed : null]}
    />
  );
}

function IconButton({
  accessibilityLabel,
  icon,
  onPress,
  disabled = false,
  selected,
}: {
  readonly accessibilityLabel: string;
  readonly icon: SavedPlaceCardDetailIconName;
  readonly onPress: () => void;
  readonly disabled?: boolean;
  readonly selected?: boolean;
}) {
  return (
    <FeedbackPressable
      accessibilityLabel={accessibilityLabel}
      accessibilityRole="button"
      accessibilityState={{ disabled, selected }}
      disabled={disabled}
      hitSlop={2}
      onPress={onPress}
      style={[
        styles.iconButton,
        disabled && icon !== 'heart' && icon !== 'heartSelected' ? styles.disabled : null,
      ]}
    >
      <SelectionFeedback selected={icon === 'heartSelected'} ready={selected !== undefined}>
        <SavedPlaceCardDetailIcon
          color={icon === 'heartSelected' ? '#D94A5C' : COLORS.textPrimary}
          name={icon}
          size={22}
        />
      </SelectionFeedback>
    </FeedbackPressable>
  );
}

function AppBar({
  bodyVisible,
  onBack,
  onPlaceholder,
}: Pick<SavedPlaceCardDetailScreenProps, 'onBack' | 'onPlaceholder'> & {
  readonly bodyVisible: boolean;
}) {
  const { fontScale } = useWindowDimensions();
  const stackedTitle = fontScale > 1.3;
  const titleSpace = Math.ceil(24 * fontScale) + 12;
  return (
    <View
      style={[
        styles.appBar,
        stackedTitle && { height: 56 + titleSpace, paddingBottom: titleSpace },
      ]}
    >
      <IconButton accessibilityLabel={translateText('뒤로')} icon="back" onPress={onBack} />
      <Text
        accessibilityRole="header"
        style={[styles.appBarTitle, stackedTitle && { left: 20, right: 20, top: 56 }]}
      >
        장소 상세
      </Text>
      <View style={styles.appBarActions}>
        {bodyVisible ? (
          <>
            <IconButton
              accessibilityLabel={translateText('공유')}
              icon="share"
              onPress={() => onPlaceholder('SHARE')}
            />
            <IconButton
              accessibilityLabel={translateText('더보기')}
              icon="more"
              onPress={() => onPlaceholder('MORE')}
            />
          </>
        ) : null}
      </View>
    </View>
  );
}

function HeroMedia({ hero }: { readonly hero: SavedPlaceCardDetailBodyPresentation['hero'] }) {
  return <ContentImage
    uri={hero.media.kind === 'REMOTE' ? hero.media.url : null}
    label="게시글 썸네일"
    style={styles.heroMedia}
  />;
}

function FavoriteControl({
  auxiliaryActionsEnabled,
  favorite,
  onFavorite,
}: Pick<SavedPlaceCardDetailScreenProps, 'auxiliaryActionsEnabled' | 'favorite' | 'onFavorite'>) {
  const value = favorite.phase === 'loading' ? null : favorite.value;
  const label =
    favorite.phase === 'failed'
      ? '찜 상태 다시 불러오기'
      : favorite.phase === 'unknown'
        ? '찜 변경 결과 다시 확인하기'
        : value
          ? '찜 해제'
          : '찜하기';
  return (
    <IconButton
      accessibilityLabel={translateText(label)}
      disabled={
        !auxiliaryActionsEnabled || favorite.phase === 'loading' || favorite.phase === 'saving'
      }
      icon={value ? 'heartSelected' : 'heart'}
      onPress={onFavorite}
      selected={value ?? undefined}
    />
  );
}

function Hero({
  placeImages,
  placeImagesRevision,
  onImageDecodeFailure,
  onImageSelectionChange,
  auxiliaryActionsEnabled,
  body,
  details,
  favorite,
  onCopyAddress,
  onFavorite,
}: Pick<
  SavedPlaceCardDetailScreenProps,
  | 'placeImages'
  | 'placeImagesRevision'
  | 'onImageDecodeFailure'
  | 'onImageSelectionChange'
  | 'auxiliaryActionsEnabled'
  | 'details'
  | 'favorite'
  | 'onCopyAddress'
  | 'onFavorite'
> & { readonly body: SavedPlaceCardDetailBodyPresentation }) {
  const [copyFeedback, setCopyFeedback] = useState<'copied' | 'failed' | null>(null);
  const copyTimer = useRef<ReturnType<typeof globalThis.setTimeout> | null>(null);
  useEffect(
    () => () => {
      if (copyTimer.current !== null) globalThis.clearTimeout(copyTimer.current);
    },
    [],
  );
  const copyAddress = () => {
    const address = details?.addressCopyValue ?? null;
    if (address === null) return;
    setCopyFeedback(onCopyAddress(address) ? 'copied' : 'failed');
    if (copyTimer.current !== null) globalThis.clearTimeout(copyTimer.current);
    copyTimer.current = globalThis.setTimeout(() => setCopyFeedback(null), 1_600);
  };
  return (
    <View>
      {placeImages !== undefined ? (
        <PlaceImageGallery fallbackUri={body.hero.media.kind === 'REMOTE' ? body.hero.media.url : null} images={placeImages} revision={placeImagesRevision} onDecodeFailure={onImageDecodeFailure} onSelectionChange={onImageSelectionChange} />
      ) : (
        <HeroMedia hero={body.hero} />
      )}
      <View style={styles.heroCopy}>
        {body.origin === 'USER_CONFIRMED' ? (
          <Text style={styles.category}>직접 등록</Text>
        ) : details?.categoryLabel ? (
          <Text style={styles.category} translate={false}>{displayCategoryLine(details.categoryLabel)}</Text>
        ) : null}
        <View style={styles.titleRow}>
          <Text accessibilityRole="header" style={styles.heroTitle} translate={false}>
            {body.hero.title}
          </Text>
          <FavoriteControl
            auxiliaryActionsEnabled={auxiliaryActionsEnabled}
            favorite={favorite}
            onFavorite={onFavorite}
          />
        </View>
        {favorite.phase === 'failed' || favorite.phase === 'unknown' ? (
          <Text accessibilityLiveRegion="polite" style={styles.favoriteHelp}>
            {favorite.phase === 'failed'
              ? '하트를 눌러 찜 상태를 다시 확인해 주세요.'
              : '하트를 눌러 변경 결과를 확인해 주세요.'}
          </Text>
        ) : null}
        <View style={styles.addressRow}>
          <SavedPlaceCardDetailIcon color={COLORS.textTertiary} name="place" size={15} />
          <Text style={styles.address} translate={false}>{displayAddress(body.hero.location)}</Text>
          {details?.addressCopyValue == null ? null : (
            <IconButton accessibilityLabel={translateText('주소 복사')} icon="copy" onPress={copyAddress} />
          )}
          {copyFeedback === null ? null : (
            <View accessibilityLiveRegion="polite" style={styles.copyFeedback}>
              <Text style={styles.copyFeedbackText}>
                {copyFeedback === 'copied' ? '주소를 복사했어요' : '주소를 복사하지 못했어요'}
              </Text>
            </View>
          )}
        </View>
        {body.hero.keywords.length === 0 ? null : (
          <View accessibilityLabel={translateText('키워드')} style={styles.keywordWrap}>
            {body.hero.keywords.map((keyword, index) => (
              <View key={`${index}-${keyword}`} style={styles.keywordChip}>
                <Text style={styles.keywordText} translate={false}>
                  {keyword.startsWith('#') ? keyword : `#${keyword}`}
                </Text>
              </View>
            ))}
          </View>
        )}
      </View>
    </View>
  );
}

const NO_CELLS: ReadonlySet<SavedPlaceCardDetailGridCell['id']> = new Set();
const INFORMATION_ROWS = [
  ['BUSINESS_HOURS', 'clock', '운영시간'],
  ['REPRESENTATIVE_MENU', 'menu', '대표 메뉴'],
  ['PRICE_RANGE', 'price', '가격대'],
  ['PARKING', 'parking', '주차'],
] as const;

function focusRef(ref: RefObject<View | null>) {
  const handle = findNodeHandle(ref.current);
  if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
}

function InformationRow({
  cell,
  singleLine = false,
  serverText,
  focusTarget,
  icon,
  label,
  onSheetOrigin,
  onToggle,
  priceDisclosure,
}: {
  readonly cell: SavedPlaceCardDetailGridCell;
  readonly singleLine?: boolean;
  /** 값이 서버가 준 문장이면 참. 그런 값은 표시 언어로 바꾸지 않는다. */
  readonly serverText: boolean;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
  readonly icon: SavedPlaceCardDetailIconName;
  readonly label: string;
  readonly onSheetOrigin: (event: GestureResponderEvent) => void;
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
  readonly priceDisclosure?: { readonly expanded: boolean; readonly toggle: () => void };
}) {
  const rowRef = useRef<View | null>(null);
  const [pressed, setPressed] = useState(false);
  const shouldRestoreFocus =
    (focusTarget === 'BUSINESS_HOURS_CELL' && cell.id === 'BUSINESS_HOURS') ||
    (focusTarget === 'REPRESENTATIVE_MENU_CELL' && cell.id === 'REPRESENTATIVE_MENU');
  useEffect(() => {
    if (shouldRestoreFocus) focusRef(rowRef);
  }, [shouldRestoreFocus]);
  const content = (
    <>
      <View style={styles.informationLabel}>
        <SavedPlaceCardDetailIcon color={COLORS.textTertiary} name={icon} size={16} />
        <Text style={styles.informationLabelText}>{label}</Text>
      </View>
      {cell.confirmationProgress === null ? (
        <View style={styles.informationValues}>
          <Text numberOfLines={singleLine || cell.disclosure !== null || priceDisclosure ? 1 : undefined} ellipsizeMode="tail" style={styles.informationValue} translate={false}>{displayCellValue(cell.value, serverText)}</Text>
          {cell.notice ? <Text style={styles.informationValue}>{cell.notice}</Text> : null}
          {cell.unresolvedAlternatives?.map((value, index) => <Text key={index} style={styles.informationValue} translate={false}>{displayInformationLine(`미해결 후보: ${value}`)}</Text>)}
        </View>
      ) : (
        <DetailConfirmationValue
          cell={cell}
          serverText={serverText}
          style={styles.informationValue}
          containerStyle={{ flex: 1, minWidth: 0 }}
        />
      )}
      {cell.disclosure === null && !priceDisclosure ? null : (
        <SavedPlaceCardDetailIcon color={COLORS.textTertiary} name="chevron" size={17} />
      )}
    </>
  );
  if (cell.disclosure !== null || priceDisclosure) {
    return (
      <Pressable
        accessibilityLabel={translateText(priceDisclosure ? '가격 정보 펼치기' : cell.disclosure!.accessibilityLabel)}
        accessibilityRole="button"
        accessibilityState={{ expanded: priceDisclosure?.expanded ?? cell.disclosure!.expanded }}
        onPress={(event) => {
          onSheetOrigin(event);
          if (priceDisclosure) priceDisclosure.toggle();
          else onToggle(cell.disclosure!.target);
        }}
        onPressIn={() => setPressed(true)}
        onPressOut={() => setPressed(false)}
        ref={rowRef}
        style={[styles.informationRow, pressed ? styles.pressed : null]}
      >
        {content}
      </Pressable>
    );
  }
  return (
    <View accessible={shouldRestoreFocus} ref={rowRef} style={styles.informationRow}>
      {content}
    </View>
  );
}

function Information({
  information,
  loading,
  empty,
  reduceMotion,
  body,
  serverTextCells,
  focusTarget,
  onSheetOrigin,
  onToggle,
  priceDisclosure,
}: {
  readonly information?: NaverDirectInformationView | null;
  readonly loading: boolean;
  readonly empty: boolean;
  readonly reduceMotion: boolean;
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly serverTextCells: ReadonlySet<SavedPlaceCardDetailGridCell['id']>;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
  readonly onSheetOrigin: (event: GestureResponderEvent) => void;
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
  readonly priceDisclosure?: { readonly expanded: boolean; readonly toggle: () => void };
}) {
  return (
    <View testID={information == null ? undefined : "naver-direct-information"} accessibilityLabel={translateText('장소 상세 정보')} style={styles.informationSection}>
      <Text accessibilityRole="header" style={styles.sectionTitle}>
        방문 전에 확인해요
      </Text>
      {loading ? <InformationSkeleton kind="practical" reduceMotion={reduceMotion} showMenuAndPrice={body.showMenuAndPrice} /> : empty ? (
        <Text accessibilityLiveRegion="polite" style={styles.sectionBody}>정보 없음</Text>
      ) : (
        <>
          {information?.message ? <Text accessibilityLiveRegion="polite" style={styles.sectionBody}>{information.message}</Text> : null}
          {information == null || information.status === 'READY' || information.status === 'PARTIAL' ? <View style={styles.informationRows}>
            {INFORMATION_ROWS.map(([id, icon, label]) => {
              if (!isSavedPlaceCardDetailCellVisible(body, id)) return null;
              const cell = body.infoGrid.find((entry) => entry.id === id);
              return cell === undefined ? null : (
                <InformationRow
                  cell={cell}
                  serverText={serverTextCells.has(id)}
                  singleLine={information != null}
                  focusTarget={focusTarget}
                  icon={icon}
                  key={id}
                  label={label}
                  onSheetOrigin={onSheetOrigin}
                  onToggle={onToggle}
                  priceDisclosure={id === 'PRICE_RANGE' ? priceDisclosure : undefined}
                />
              );
            })}
          </View> : null}
          {information && ['READY', 'PARTIAL'].includes(information.status) ? (
            <Text style={styles.caption}>
              {body.showMenuAndPrice ? '가격·주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.' : '주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.'}
            </Text>
          ) : null}
          {body.captionProvenance === null ? null : (
            <Text style={styles.caption}>{body.captionProvenance.warning}</Text>
          )}
        </>
      )}
    </View>
  );
}

function SourceInformation({ body }: { readonly body: SavedPlaceCardDetailBodyPresentation }) {
  const hasInformation = body.sourceInformation.length > 0 && body.sourceInformationHeading !== null;
  if (!hasInformation && (body.origin === 'USER_CONFIRMED' || body.representativeSourceAction.originalUnavailable)) return null;
  return (
    <View style={styles.section}>
      <View style={styles.sectionHeadingRow}>
        <Text accessibilityRole="header" style={styles.sectionTitle}>
          {body.origin === 'USER_CONFIRMED' ? '장소 메모' : '게시글 속 이곳'}
        </Text>
        <Text style={styles.sectionMeta}>게시글 요약</Text>
      </View>
      {!hasInformation ? <Text style={styles.sectionBody}>이 게시글에서 확인된 장소별 설명이 없어요.</Text> : body.sourceInformation.map((block, index) => (
        <View key={`${index}-${block.summary}`} style={styles.sourceBlock}>
          {block.summary !== null ? <Text style={styles.sectionBody} translate={false}>{block.summary}</Text> : null}
          {block.keywordLine === null ? null : (
            <Text style={styles.keywordLine} translate={false}>{block.keywordLine}</Text>
          )}
        </View>
      ))}
    </View>
  );
}

function WebInformation({
  body,
  web,
  information,
  loading,
  empty,
  reduceMotion,
}: {
  readonly information?: NaverDirectInformationView | null;
  readonly loading: boolean;
  readonly empty: boolean;
  readonly reduceMotion: boolean;
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly web: SavedPlaceCardDetailWebInformationPresentation;
}) {
  if (loading) return (
    <View style={[styles.section, styles.webSection]}>
      <Text accessibilityRole="header" style={styles.sectionTitle}>웹에서 찾은 정보</Text>
      <InformationSkeleton kind="web" reduceMotion={reduceMotion} />
    </View>
  );
  if (empty) return (
    <View style={[styles.section, styles.webSection]}>
      <Text accessibilityRole="header" style={styles.sectionTitle}>웹에서 찾은 정보</Text>
      <Text accessibilityLiveRegion="polite" style={styles.sectionBody}>정보 없음</Text>
    </View>
  );
  if (information != null) {
    if (!['READY', 'PARTIAL'].includes(information.status) || (!information.description && !information.keywords.length)) return null;
    return <View style={[styles.section, styles.webSection]}>
      <View accessible accessibilityLabel={translateText('웹에서 찾은 정보')} accessibilityRole="header"><Text accessible={false} style={styles.sectionTitle}>웹에서 찾은 정보</Text></View>
      {information.description ? <>
        <Text dataDetectorType="none" style={styles.sectionBody} translate={false}>{information.description.text}</Text>
        {information.description.stale ? <Text style={styles.caption}>오래된 정보일 수 있어요</Text> : null}
      </> : null}
      {information.keywords.length ? <Text dataDetectorType="none" style={styles.keywordLine} translate={false}>{information.keywords.slice(0, 3).map(value => value.text.startsWith('#') ? value.text : `#${value.text}`).join(' · ')}</Text> : null}
    </View>;
  }
  if (body.naturalDescription !== undefined) return body.naturalDescription === null ? null : (
    <View style={[styles.section, styles.webSection]}>
      <View accessible accessibilityLabel={translateText('장소 설명')} accessibilityRole="header">
        <Text accessible={false} style={styles.sectionTitle}>장소 설명</Text>
      </View>
      <Text dataDetectorType="none" style={styles.sectionBody} translate={false}>{body.naturalDescription}</Text>
    </View>
  );
  if (web.kind === 'EMPTY' || web.kind === 'ABSENT') return null;
  return (
    <View style={[styles.section, styles.webSection]}>
      <View style={styles.sectionHeadingRow}>
        <View accessible accessibilityLabel={translateText('웹에서 찾은 정보')} accessibilityRole="header">
          <Text accessible={false} style={styles.sectionTitle}>
            웹에서 찾은 정보
          </Text>
        </View>
        <Text style={styles.sectionMeta}>
          {web.kind === 'LOADING'
            ? 'AI 검색 중'
            : web.kind === 'FAILED'
              ? '웹 조사 실패'
              : '출처 요약'}
        </Text>
      </View>
      {web.kind === 'LOADING' ? <InformationSkeleton kind="web" reduceMotion={reduceMotion} /> : null}
      {body.statusMessage === null ? null : (
        <View accessibilityLiveRegion="polite" style={styles.statusCopy}>
          <Text style={styles.statusTitle}>{body.statusMessage.title}</Text>
          <Text style={styles.sectionBody}>{body.statusMessage.body}</Text>
        </View>
      )}
      {web.units.map((unit, index) => (
        <View key={`${index}-${unit.text}`} style={styles.webUnit}>
          <Text style={styles.sectionBody} translate={false}>{unit.text}</Text>
        </View>
      ))}
      {web.units.length === 0 && web.kind !== 'LOADING' && body.statusMessage === null ? (
        <Text style={styles.sectionBody}>
          {web.body ?? '웹 출처에서 표시할 정보를 찾지 못했어요.'}
        </Text>
      ) : null}
      <Text style={styles.caption}>
        웹 출처의 소개·후기를 모았어요.{`\n`}운영 정보는 방문 전에 확인해 주세요.
      </Text>
    </View>
  );
}

function VisitInformation({
  auxiliaryActionsEnabled,
  body,
  visit,
  onVisitRetry,
  visitRecord,
}: Pick<
  SavedPlaceCardDetailScreenProps,
  'auxiliaryActionsEnabled' | 'visit' | 'onVisitRetry' | 'visitRecord'
> & {
  readonly body: SavedPlaceCardDetailBodyPresentation;
}) {
  return (
    <View accessibilityLabel={translateText('내 방문과 저장일')} style={styles.visitSection}>
      {visitRecord?.locationVisit ? (
        <View style={{ gap: 8, width: '100%' }}>
          <Text accessibilityRole="header" style={{ fontSize: 17, fontWeight: '700' }}>
            내 발자국
          </Text>
          {visitRecord.readPhase === 'ready' && visitRecord.visitState ? (
            <>
              <VisitCountBadge count={visitRecord.visitState.visitCount} />
              <Text style={styles.savedLabel}>
                {visitRecord.visitState.lastVisitedAt
                  ? `최근 방문 · ${new Date(Date.parse(visitRecord.visitState.lastVisitedAt) + 9 * 3600000).toISOString().slice(0, 10).replaceAll('-', '.')}`
                  : '아직 발자국이 없어요'}
              </Text>
            </>
          ) : (
            <Text style={styles.savedLabel}>
              {visitRecord.readPhase === 'failed'
                ? '방문 기록을 불러오지 못했어요'
                : '방문 기록 확인 중'}
            </Text>
          )}
        </View>
      ) : null}
      {!visitRecord?.locationVisit && (
        <>
          {visit.phase === 'failed' ? (
            <FeedbackPressable
              accessibilityLabel={translateText('방문 횟수 다시 시도')}
              accessibilityRole="button"
              accessibilityState={{ disabled: !auxiliaryActionsEnabled }}
              disabled={!auxiliaryActionsEnabled}
              onPress={onVisitRetry}
              style={[styles.visitRetry, !auxiliaryActionsEnabled ? styles.disabled : null]}
            >
              <Text style={styles.visitText}>내 방문 횟수 미확인 · 다시 시도</Text>
            </FeedbackPressable>
          ) : (
            <Text
              accessibilityLiveRegion={visit.phase === 'loading' ? 'polite' : undefined}
              style={styles.visitText}
            >
              {visit.phase === 'loading' ? '내 방문 횟수 확인 중' : `내 방문 ${visit.value}회`}
            </Text>
          )}
          <Text style={styles.savedLabel}>{body.hero.savedLabel}</Text>
        </>
      )}
    </View>
  );
}

function Sheet({
  label,
  onClose,
  onDismiss,
  visible,
  children,
}: {
  readonly label: string;
  readonly onClose: () => void;
  readonly onDismiss: () => void;
  readonly visible: boolean;
  readonly children: React.ReactNode;
}) {
  const headingRef = useRef<View | null>(null);
  useEffect(() => {
    if (!visible) return;
    const task = InteractionManager.runAfterInteractions(() => focusRef(headingRef));
    return () => task.cancel();
  }, [visible]);
  return (
    <Modal
      accessibilityViewIsModal
      motion="sheet"
      onRequestClose={onClose}
      onDismiss={onDismiss}
      statusBarTranslucent
      transparent
      visible={visible}
    >
      <View style={styles.sheetRoot}>
        <Pressable accessible={false} onPress={onClose} style={styles.scrim} />
        <FeedbackPanel accessibilityLabel={translateText(label)} accessibilityViewIsModal style={styles.sheet}>
          <View style={styles.sheetHandle} />
          <ScrollView
            contentContainerStyle={styles.sheetContent}
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
          >
            <View ref={headingRef} accessible accessibilityLabel={translateText(label)} accessibilityRole="header">
              <Text accessible={false} style={styles.sheetTitle}>
                {label}
              </Text>
            </View>
            {children}
          </ScrollView>
        </FeedbackPanel>
      </View>
    </Modal>
  );
}

function DisclosureSheet({
  body,
  onToggle,
  onDismiss,
  preserveRows = false,
  price,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
  readonly onDismiss: () => void;
  readonly preserveRows?: boolean;
  /** `serverText`는 값 줄이 서버가 준 문장이면 참이다. Shared가 만든 가격 형식이면 거짓이다. */
  readonly price?: {readonly lines: readonly string[]; readonly serverText: boolean; readonly close: () => void};
}) {
  const cell = body.infoGrid.find((entry) => entry.disclosure?.expanded);
  const disclosure = cell?.disclosure;
  const visible = Boolean(price || disclosure);
  const close = price?.close ?? (() => { if (disclosure) onToggle(disclosure.target); });
  const hours = !price && disclosure?.target === 'BUSINESS_HOURS';
  const isPrice = Boolean(price) || disclosure?.target === 'PRICE_RANGE';
  const parking = !price && disclosure?.target === 'PARKING';
  const title = price ? '가격대' : hours ? '운영시간' : isPrice ? '가격' : parking ? '주차' : '대표 메뉴';
  const lines = price ? informationListLines(price.lines)
    : hours || preserveRows ? disclosure?.overlayLines ?? [] : informationListLines(disclosure?.overlayLines ?? []);
  const weekdayHours =
    hours && (body.businessHours.kind === 'KAKAO' || body.businessHours.kind === 'WEB');
  // Shared puts seven weekday rows before exception schedules and source notices.
  const tableLines = weekdayHours ? lines.slice(0, 7) : lines;
  const additionalLines = weekdayHours ? lines.slice(7) : [];
  return (
    <Sheet label={title} onClose={close} onDismiss={onDismiss} visible={visible}>
      <View style={styles.disclosureTable}>
        <View style={[styles.tableRow, styles.tableHeader]}>
          {weekdayHours ? (
            <Text accessibilityRole="header" style={[styles.tableDay, styles.tableHeading]}>
              요일
            </Text>
          ) : null}
          <Text accessibilityRole="header" style={[styles.tableValue, styles.tableHeading]}>
            {isPrice ? '메뉴·가격' : hours ? '운영시간' : parking ? '주차 안내' : '메뉴명'}
          </Text>
        </View>
        {tableLines.map((line, index) => {
          const separator = weekdayHours ? line.indexOf(' ') : -1;
          // 요일 행은 Shared가 만든 줄이고, 그 밖의 행은 서버가 준 문장이나 앱이 붙인 안내다.
          const shown = weekdayHours ? displayHoursLine(line) : displayInformationLine(line, price?.serverText ?? true);
          return (
            <View
              accessible
              accessibilityLabel={shown}
              key={`${index}-${line}`}
              style={[styles.tableRow, styles.tableBodyRow]}
            >
              {weekdayHours ? (
                <Text accessible={false} style={styles.tableDay} translate={false}>
                  {displayDay(line.slice(0, separator))}
                </Text>
              ) : null}
              <Text accessible={false} style={styles.tableValue} translate={false}>
                {weekdayHours ? displayCellValue(line.slice(separator + 1), false) : shown}
              </Text>
            </View>
          );
        })}
      </View>
      {additionalLines.length === 0 ? null : (
        <View style={styles.sheetLines}>
          {additionalLines.map((line, index) => (
            <Text key={`${index}-${line}`} style={styles.sheetLine} translate={false}>
              {displayHoursLine(line)}
            </Text>
          ))}
        </View>
      )}
      {hours ? null : <Text style={styles.caption}>{isPrice ? '가격은 달라질 수 있으니 방문 전에 확인해 주세요.' : parking ? '주차 안내는 방문 전에 확인해 주세요.' : '게시글과 웹 출처에서 확인한 메뉴예요.'}</Text>}
      <FeedbackPressable
        accessibilityRole="button"
        onPress={close}
        style={styles.sheetClose}
      >
        <Text style={styles.sheetCloseText}>닫기</Text>
      </FeedbackPressable>
    </Sheet>
  );
}

function DetailFooter({
  bottomInset,
  body,
  onExternal,
  onDirections,
}: {
  readonly bottomInset: number;
  readonly body: SavedPlaceCardDetailBodyPresentation | null;
  readonly onExternal: SavedPlaceCardDetailScreenProps['onExternal'];
  readonly onDirections?: () => void;
}) {
  const source = body?.representativeSourceAction;
  const directions = body?.providerMapAction ?? body?.directionsAction;
  const directionsLabel = directions?.id === 'OPEN_NAVER_MAP' ? '네이버 지도 보기' : directions?.label ?? '길찾기';
  const disabled = body === null;
  const disabledColor = placeCandidateTokens.disabledContent;
  const { fontScale } = useWindowDimensions();
  const largeText = fontScale > 1.3;
  return (
    <View
      testID="saved-place-detail-action-footer"
      style={[styles.footer, { paddingBottom: Math.max(8, bottomInset), flexDirection: 'column' }]}
    >
      <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}>
        <FeedbackPressable
          accessibilityLabel={translateText(source?.label ?? '원본 보기')}
          accessibilityRole={disabled || source?.originalUnavailable ? 'button' : 'link'}
          accessibilityState={{ disabled }}
          disabled={disabled}
          onPress={source === undefined ? undefined : () => onExternal(source)}
          style={[
            styles.sourceAction,
            disabled ? styles.disabledAction : null,
          ]}
        >
          <Text
            style={[
              styles.sourceActionText,
              disabled ? styles.disabledActionText : null,
            ]}
          >
            원본 보기
          </Text>
          {!largeText && (
            <SavedPlaceCardDetailIcon
              color={disabled ? disabledColor : COLORS.sourceActionContent}
              name="external"
              size={17}
            />
          )}
        </FeedbackPressable>
        <FeedbackPressable
          accessibilityLabel={translateText(directionsLabel)}
          accessibilityRole={directions && directions.id !== 'START_SAVED_PLACE_WALKING_ROUTE' ? 'link' : 'button'}
          accessibilityState={{ disabled }}
          disabled={
            disabled || (directions?.id === 'START_SAVED_PLACE_WALKING_ROUTE' && !onDirections)
          }
          onPress={
            directions === undefined
              ? undefined
              : directions.id === 'START_SAVED_PLACE_WALKING_ROUTE'
                ? onDirections
                : () => onExternal(directions)
          }
          style={[styles.directionsAction, disabled ? styles.disabledAction : null]}
        >
          {!largeText && (
            <SavedPlaceCardDetailIcon
              color={disabled ? disabledColor : COLORS.onCta}
              name="navigation"
              size={17}
            />
          )}
          <Text
            style={[
              styles.directionsActionText,
              disabled ? styles.disabledActionText : null,
            ]}
          >
            {directionsLabel}
          </Text>
        </FeedbackPressable>
      </View>
    </View>
  );
}

function Failure({
  state,
  onAction,
}: {
  readonly state: SavedPlaceCardDetailClientState;
  readonly onAction: () => void;
}) {
  const copy = state.auth?.copy ?? {
    title: '카드를 불러오지 못했어요',
    body: '잠시 후 다시 시도해 주세요.',
    actionLabel: '다시 시도',
  };
  return (
    <ScrollView
      accessibilityLiveRegion="assertive"
      accessibilityRole="alert"
      contentContainerStyle={styles.failure}
      showsVerticalScrollIndicator={false}
      style={styles.failureScroll}
    >
      {copy.title === null ? null : <Text style={styles.failureTitle}>{copy.title}</Text>}
      {copy.body === null ? null : <Text style={styles.failureBody}>{copy.body}</Text>}
      {copy.actionLabel === null ? null : (
        <FeedbackPressable
          accessibilityRole="button"
          onPress={onAction}
          style={styles.failureButton}
        >
          <Text style={styles.failureButtonText}>{copy.actionLabel}</Text>
        </FeedbackPressable>
      )}
    </ScrollView>
  );
}

export function SavedPlaceCardDetailScreen({
  informationLoading,
  informationEmpty = false,
  placeImages,
  placeImagesRevision,
  onImageDecodeFailure,
  onImageSelectionChange,
  sharedEnrichmentControls,
  state,
  details: sourceDetails,
  auxiliaryActionsEnabled,
  reduceMotion,
  navigation,
  onBack,
  onRetry,
  onAuthAction,
  onToggle,
  onPlaceholder,
  onExternal,
  onDirections,
  favorite,
  onFavorite,
  visit,
  onVisitRetry,
  visitRecord,
  onCopyAddress,
}: SavedPlaceCardDetailScreenProps) {
  const showMenuAndPrice = state.presentation?.showMenuAndPrice;
  const details = useMemo(() => selectNativeDetailVisibleInformation(sourceDetails, showMenuAndPrice),
    [sourceDetails, showMenuAndPrice]);
  const { bottom: bottomInset } = useSafeAreaInsets();
  useEffect(() => {
    if (state.notice) AccessibilityInfo.announceForAccessibility(translateText(state.notice.message));
  }, [state.notice?.generation, state.notice?.message]);
  const [nativeDisclosure, setNativeDisclosure] = useState<{context: string; target: SavedPlaceCardDetailDisclosureTarget | 'PRICE_RANGE'} | null>(null);
  const disclosureContext = JSON.stringify([
    state.canonicalCardId, state.principalEpoch, state.detailGeneration, details?.contractKey,
    state.auth !== null, state.phase === 'DETAIL_GET_FAILED', state.presentation !== null,
    details?.naverDirect?.status, details?.naverDirect?.snapshotKey,
    details?.naverDirect?.fields.filter(field => ['운영시간', '메뉴', '가격', '주차'].includes(field.label) && field.values.length > 0).map(field => field.label),
  ]);
  const nativeExpanded = nativeDisclosure?.context === disclosureContext ? nativeDisclosure.target : null;
  useEffect(() => {
    setNativeDisclosure(current => current?.context === disclosureContext ? current : null);
  }, [disclosureContext]);
  const body = useMemo(() => state.presentation === null ? null : projectNativeV22Information(state.presentation, details?.naverDirect, nativeExpanded),
    [state.presentation, details?.naverDirect, nativeExpanded]);
  const pendingInformation = informationLoading ?? (details?.naverDirect != null
    ? ['PENDING', 'PROCESSING', 'RETRY_WAIT'].includes(details.naverDirect.status)
    : state.phase === 'PREPARING' || state.phase === 'PREPARING_DELAYED');
  const information = details?.naverDirect;
  const informationReady = information != null && ['READY', 'PARTIAL'].includes(information.status);
  const practicalEmpty = informationReady
    ? !information.fields.some(field => field.values.length > 0 || field.alternatives.length > 0 || field.empty === '해당 없음')
    : informationEmpty;
  const webEmpty = informationReady
    ? !information.description && information.keywords.length === 0
    : informationEmpty;
  const toggleInformation = (target: SavedPlaceCardDetailDisclosureTarget) => {
    if (details?.naverDirect == null) {
      if (nativeExpanded === 'PRICE_RANGE') setNativeDisclosure(null);
      onToggle(target);
      return;
    }
    setNativeDisclosure(current => current?.context === disclosureContext && current.target === target ? null : {context: disclosureContext, target});
  };
  const previousFailureRef = useRef<string | null>(null);
  const sheetOriginTag = useRef<number | null>(null);
  useEffect(() => {
    const message =
      state.auth?.copy.title ??
      (state.phase === 'DETAIL_GET_FAILED' ? '카드를 불러오지 못했어요' : null);
    if (message !== null && message !== previousFailureRef.current) {
      previousFailureRef.current = message;
      AccessibilityInfo.announceForAccessibility(translateText(message));
    }
    if (message === null) previousFailureRef.current = null;
  }, [state.auth?.copy.title, state.phase]);
  const web = useMemo(
    () => (body === null ? null : projectNativeSignatureWebInformation(body, details)),
    [body, details],
  );
  // 서버가 문장으로 준 값이 든 칸. Shared가 만든 값과 글자가 같아도 번역하지 않는다.
  const serverTextCells = useMemo(
    () => (body === null ? NO_CELLS : collectNativeServerTextCells(body, details, details?.naverDirect)),
    [body, details],
  );
  const detailReady =
    state.phase !== 'DETAIL_GET_FAILED' && state.auth === null && body !== null && web !== null;
  const priceCell = body?.infoGrid.find(cell => cell.id === 'PRICE_RANGE');
  const priceField = details?.naverDirect?.fields.find(field => field.label === '가격');
  const priceAvailable = body?.showMenuAndPrice === true && priceCell?.disclosure == null && (details?.naverDirect != null
    ? ['READY', 'PARTIAL'].includes(details.naverDirect.status) && Boolean(priceField?.values.length)
    : priceCell?.confirmationProgress === null && /\d/.test(priceCell.value));
  const priceOpen = priceAvailable && nativeExpanded === 'PRICE_RANGE';
  const sheetOpen = detailReady && (body.expandedDetail !== null || priceOpen);
  const back = usePageBack(navigation, { onBack, disabled: sheetOpen });
  const captureSheetOrigin = (event: GestureResponderEvent) => {
    sheetOriginTag.current = findNodeHandle(event.currentTarget as never);
  };
  const restoreSheetFocus = () => {
    const target = sheetOriginTag.current;
    sheetOriginTag.current = null;
    if (target !== null && detailReady && !sheetOpen) AccessibilityInfo.setAccessibilityFocus(target);
  };
  return (
    <View style={styles.root} onAccessibilityEscape={back}>
      <View
        accessibilityElementsHidden={sheetOpen}
        importantForAccessibility={sheetOpen ? 'no-hide-descendants' : 'auto'}
        pointerEvents={sheetOpen ? 'none' : 'auto'}
        style={styles.contentRegion}
      >
        <AppBar bodyVisible={body !== null} onBack={back} onPlaceholder={onPlaceholder} />
        {state.phase === 'DETAIL_GET_FAILED' || state.auth !== null ? (
          <Failure onAction={state.auth === null ? onRetry : onAuthAction} state={state} />
        ) : body === null || web === null ? (
          <>
            <SavedPlaceCardDetailSkeleton reduceMotion={reduceMotion} />
            <DetailFooter
              bottomInset={bottomInset}
              body={null}
              onExternal={onExternal}
              onDirections={onDirections}
            />
          </>
        ) : (
          <>
            <ScrollView
              contentContainerStyle={styles.content}
              keyboardShouldPersistTaps="handled"
              showsVerticalScrollIndicator={false}
            >
              <Hero
                placeImages={placeImages}
                placeImagesRevision={placeImagesRevision}
                onImageDecodeFailure={onImageDecodeFailure}
                onImageSelectionChange={onImageSelectionChange}
                auxiliaryActionsEnabled={auxiliaryActionsEnabled}
                body={body}
                details={details}
                favorite={favorite}
                onCopyAddress={onCopyAddress}
                onFavorite={onFavorite}
              />
              {(pendingInformation || practicalEmpty || details?.naverDirect != null || body.origin !== 'USER_CONFIRMED') && (
                <Information
                  information={details?.naverDirect}
                  loading={pendingInformation}
                  empty={practicalEmpty}
                  reduceMotion={reduceMotion}
                  body={body}
                  serverTextCells={serverTextCells}
                  focusTarget={state.focusTarget}
                  onSheetOrigin={captureSheetOrigin}
                  onToggle={toggleInformation}
                  priceDisclosure={priceAvailable ? {expanded: priceOpen, toggle: () => {
                    if (body.expandedDetail !== null) toggleInformation(body.expandedDetail);
                    setNativeDisclosure(priceOpen ? null : {context: disclosureContext, target: 'PRICE_RANGE'});
                  }} : undefined}
                />
              )}
              <SourceInformation body={body} />
              {!pendingInformation && !informationEmpty && details?.naverDirect == null && (web.kind === 'EMPTY' || web.kind === 'ABSENT') && body.statusMessage !== null ? (
                <View accessibilityLiveRegion="polite" style={[styles.section, styles.statusCopy]}>
                  <Text style={styles.statusTitle}>{body.statusMessage.title}</Text>
                  <Text style={styles.sectionBody}>{body.statusMessage.body}</Text>
                </View>
              ) : null}
              {(pendingInformation || webEmpty || details?.naverDirect != null || body.origin !== 'USER_CONFIRMED') && <WebInformation body={body} web={web} information={details?.naverDirect} loading={pendingInformation} empty={webEmpty} reduceMotion={reduceMotion} />}
              {sharedEnrichmentControls}
              <VisitInformation
                auxiliaryActionsEnabled={auxiliaryActionsEnabled}
                body={body}
                onVisitRetry={onVisitRetry}
                visitRecord={visitRecord}
                visit={visit}
              />
              <PlaceInformationSources sources={collectNativeInformationSources(body, details)}
                contextKey={JSON.stringify([state.canonicalCardId, state.principalEpoch, state.detailGeneration, details?.contractKey, details?.naverDirect === undefined ? 'legacy' : 'naver-direct'])} />
            </ScrollView>
            <DetailFooter
              bottomInset={bottomInset}
              body={body}
              onExternal={onExternal}
              onDirections={onDirections}
            />
          </>
        )}
      </View>
      {detailReady ? <DisclosureSheet key={disclosureContext} body={body} onToggle={toggleInformation} onDismiss={restoreSheetFocus} preserveRows={details?.naverDirect != null} price={priceOpen ? {
        lines: [...(priceField?.values.map(value => value.text) ?? [priceCell!.value]),
          ...(priceCell?.notice ? [priceCell.notice] : []),
          ...(priceCell?.unresolvedAlternatives ?? []).map(value => `미해결 후보: ${value}`)],
        serverText: priceField !== undefined || serverTextCells.has('PRICE_RANGE'),
        close: () => setNativeDisclosure(null),
      } : undefined} /> : null}
      {state.notice === null ? null : (
        <DetailNoticeToast
          message={state.notice.message}
          revision={state.notice.generation}
          transient={false}
          tone={state.notice.message === '링크를 열지 못했어요.' ? 'error' : 'success'}
        />
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  root: {
    alignSelf: 'center',
    backgroundColor: '#F7F3EC',
    flex: 1,
    maxWidth: 480,
    overflow: 'hidden',
    width: '100%',
  },
  contentRegion: { flex: 1 },
  appBar: {
    alignItems: 'center',
    backgroundColor: '#F7F3EC',
    flexDirection: 'row',
    height: 56,
    justifyContent: 'space-between',
    paddingHorizontal: 20,
  },
  appBarTitle: {
    color: COLORS.textPrimary,
    fontSize: 22,
    fontWeight: '700',
    left: 108,
    lineHeight: 24,
    position: 'absolute',
    right: 108,
    textAlign: 'center',
  },
  appBarActions: { alignItems: 'center', flexDirection: 'row', minWidth: 88 },
  iconButton: { alignItems: 'center', height: 44, justifyContent: 'center', width: 44 },
  pressed: { opacity: 0.58 },
  disabled: { opacity: 0.38 },
  content: { paddingBottom: 0 },
  heroMedia: { backgroundColor: '#DED8CE', height: 266, width: '100%' },
  heroFallback: { alignItems: 'center', justifyContent: 'center' },
  heroCopy: { padding: 24 },
  category: { color: COLORS.textTertiary, fontSize: 13, lineHeight: 20 },
  titleRow: { alignItems: 'center', flexDirection: 'row', gap: 12, minHeight: 44 },
  heroTitle: {
    color: COLORS.textPrimary,
    flex: 1,
    fontSize: 29,
    fontWeight: '700',
    letterSpacing: -1,
    lineHeight: 35,
  },
  favoriteHelp: { color: COLORS.textTertiary, fontSize: 11, lineHeight: 17, textAlign: 'right' },
  addressRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 4,
    minHeight: 44,
    position: 'relative',
  },
  address: { color: COLORS.textTertiary, flex: 1, fontSize: 13, lineHeight: 20 },
  copyFeedback: {
    backgroundColor: COLORS.textPrimary,
    borderRadius: 8,
    paddingHorizontal: 12,
    paddingVertical: 8,
    position: 'absolute',
    right: 0,
    top: 44,
    zIndex: 4,
  },
  copyFeedbackText: { color: COLORS.onCta, fontSize: 11, lineHeight: 17 },
  keywordWrap: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, paddingTop: 8 },
  keywordChip: {
    backgroundColor: '#F3E9E0',
    borderRadius: 8,
    paddingHorizontal: 8,
    paddingVertical: 4,
  },
  keywordText: { color: '#5E3C25', fontSize: 12, fontWeight: '400', lineHeight: 20 },
  informationSection: {
    borderTopColor: '#F0EEE9',
    borderTopWidth: 7,
    padding: 24,
    paddingTop: 25,
  },
  sectionTitle: { color: COLORS.textPrimary, fontSize: 17, fontWeight: '700', lineHeight: 25 },
  informationRows: { paddingTop: 12 },
  informationRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 12,
    minHeight: 44,
    paddingVertical: 8,
  },
  informationLabel: { alignItems: 'center', flexDirection: 'row', gap: 9, width: 96 },
  informationLabelText: { color: COLORS.textTertiary, flexShrink: 1, fontSize: 13, lineHeight: 20 },
  informationValues: { flex: 1, minWidth: 0 },
  informationValue: { color: COLORS.textSecondary, fontSize: 14, lineHeight: 21 },
  caption: { color: COLORS.textTertiary, fontSize: 11, lineHeight: 17, marginTop: 12 },
  section: { borderTopColor: '#E6E5E2', borderTopWidth: 1, gap: 12, padding: 24 },
  webSection: { gap: 16 },
  sectionHeadingRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 8,
    justifyContent: 'space-between',
  },
  sectionMeta: { color: '#949CA6', fontSize: 11, lineHeight: 17 },
  sectionBody: { color: '#626A74', fontSize: 14, lineHeight: 24 },
  sourceBlock: { gap: 8 },
  keywordLine: { color: COLORS.brand, fontSize: 12, lineHeight: 20 },
  statusCopy: { gap: 4 },
  statusTitle: { color: COLORS.textSecondary, fontSize: 14, fontWeight: '700', lineHeight: 24 },
  webUnit: { alignItems: 'flex-start', flexDirection: 'row', flexWrap: 'wrap' },
  visitSection: {
    alignItems: 'center',
    borderTopColor: '#E6E5E2',
    borderTopWidth: 1,
    flexDirection: 'row',
    gap: 12,
    justifyContent: 'space-between',
    paddingBottom: 24,
    paddingHorizontal: 24,
    paddingTop: 20,
  },
  visitRetry: { justifyContent: 'center', minHeight: 44 },
  visitText: { color: COLORS.textTertiary, fontSize: 13, lineHeight: 20 },
  savedLabel: { color: '#949CA6', fontSize: 11, lineHeight: 17 },
  footer: {
    backgroundColor: '#F7F3EC',
    borderTopColor: '#E6E5E2',
    borderTopWidth: 1,
    flexDirection: 'row',
    gap: 8,
    paddingHorizontal: 20,
    paddingTop: 16,
  },
  sourceAction: {
    alignItems: 'center',
    backgroundColor: '#DCC0A6',
    borderRadius: 12,
    flexDirection: 'row',
    gap: 7,
    justifyContent: 'center',
    minHeight: 52,
    flex: 1,
  },
  sourceActionText: {
    flexShrink: 1,
    color: COLORS.sourceActionContent,
    fontSize: 15,
    fontWeight: '700',
    lineHeight: 23,
  },
  directionsAction: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: 12,
    flex: 1,
    flexDirection: 'row',
    gap: 7,
    justifyContent: 'center',
    minHeight: 52,
  },
  directionsActionText: { flexShrink: 1, color: COLORS.onCta, fontSize: 15, fontWeight: '700', lineHeight: 23 },
  disabledAction: { backgroundColor: placeCandidateTokens.disabledSurface },
  disabledActionText: { color: placeCandidateTokens.disabledContent },
  failure: { alignItems: 'center', flexGrow: 1, gap: 12, justifyContent: 'center', padding: 24 },
  failureScroll: { flex: 1 },
  failureTitle: {
    color: COLORS.textPrimary,
    fontSize: 17,
    fontWeight: '700',
    lineHeight: 25,
    textAlign: 'center',
  },
  failureBody: { color: COLORS.textTertiary, fontSize: 14, lineHeight: 24, textAlign: 'center' },
  failureButton: {
    alignItems: 'center',
    backgroundColor: '#38A897',
    borderRadius: 16,
    justifyContent: 'center',
    marginTop: 12,
    minHeight: 52,
    paddingHorizontal: 24,
  },
  failureButtonText: { color: COLORS.onCta, fontSize: 15, fontWeight: '700', lineHeight: 23 },
  sheetRoot: { flex: 1, justifyContent: 'flex-end' },
  scrim: {
    backgroundColor: 'rgba(32, 37, 44, 0.42)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  sheet: {
    backgroundColor: '#F7F3EC',
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    maxHeight: '82%',
    overflow: 'hidden',
    paddingTop: 10,
  },
  sheetHandle: {
    alignSelf: 'center',
    backgroundColor: '#C9C5BE',
    borderRadius: 2,
    height: 4,
    width: 36,
  },
  sheetContent: { gap: 12, padding: 24, paddingBottom: 32 },
  sheetTitle: { color: COLORS.textPrimary, fontSize: 17, fontWeight: '700', lineHeight: 25 },
  disclosureTable: {
    backgroundColor: '#FFFFFF',
    borderColor: '#EDE6DC',
    borderRadius: 12,
    borderWidth: 1,
    overflow: 'hidden',
  },
  tableRow: {
    alignItems: 'center',
    flexDirection: 'row',
    minHeight: 44,
    paddingHorizontal: 16,
    paddingVertical: 12,
  },
  tableHeader: { backgroundColor: '#FDFBF8', minHeight: 40, paddingVertical: 10 },
  tableBodyRow: { borderTopColor: '#EDE6DC', borderTopWidth: 1 },
  tableDay: { color: COLORS.textSecondary, fontSize: 14, lineHeight: 21, width: 96 },
  tableValue: { color: COLORS.textPrimary, flex: 1, fontSize: 14, lineHeight: 21 },
  tableHeading: { color: COLORS.textTertiary, fontSize: 13, fontWeight: '700', lineHeight: 20 },
  sheetLines: { gap: 8 },
  sheetLine: { color: COLORS.textPrimary, flex: 1, fontSize: 14, lineHeight: 24 },
  sheetClose: { alignItems: 'center', justifyContent: 'center', minHeight: 44 },
  sheetCloseText: { color: COLORS.brand, fontSize: 14, lineHeight: 21 },
});
