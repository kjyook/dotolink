import { SelectionFeedback } from '../../components/ui/selection-feedback';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { ContentImage } from '../../components/ui/content-image';
import {PlaceInformationSources} from './place-information-sources';
import {collectNativeInformationSources} from './native-detail-presentation';
import {NaverDirectInformation} from './naver-direct-information';
import {selectNativeDetailVisibleInformation} from './naver-direct-presentation';
import { PlaceImageGallery } from './place-image-gallery';
import { DetailConfirmationValue } from './saved-place-card-detail-confirmation-value';
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import {
  ActivityIndicator,
  BackHandler,
  Image,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { isSavedPlaceCardDetailCellVisible } from '@pinpop/shared/saved-place-card-detail-client';
import type { SavedPlaceCardDetailDisclosureTarget } from '@pinpop/shared/saved-place-card-detail-client';
import { Text } from '../../components/ui';
import { deferSheetFocus } from './defer-sheet-focus';
import type { SavedPlaceCardDetailScreenProps } from './saved-place-card-detail-screen';
import type { FavoritePresentation, VisitPresentation } from './saved-place-card-detail-actions';
import { collectNativeServerTextCells, projectNativeSignatureWebInformation } from './native-detail-presentation';
import { PlaceSheetIcon, type PlaceSheetIconName } from './place-sheet-icon';
import { SavedPlaceCardDetailIcon } from './saved-place-card-detail-icons';
import { translateText } from '../../components/ui/localization';
import {
  displayAddress,
  displayCategoryLine,
  displayHoursLine,
  displayInformationLine,
} from './display-content';

export interface NativeDetailSheetPresentation {
  readonly visible: boolean;
  readonly categoryLabel: string;
  readonly onCollapse: () => void;
  readonly onScrollOffset: (offset: number) => void;
  readonly onOverlayChange: (open: boolean) => void;
}
interface Props extends Omit<
  SavedPlaceCardDetailScreenProps,
  'favorite' | 'visit' | 'onFavorite' | 'onVisitRetry'
> {
  readonly sheet: NativeDetailSheetPresentation;
  readonly favorite: FavoritePresentation;
  readonly visit: VisitPresentation;
  readonly onFavorite: () => void;
  readonly onVisitRetry: () => void;
}
const ROWS = [
  ['BUSINESS_HOURS', '운영시간', 'clock'],
  ['REPRESENTATIVE_MENU', '대표 메뉴', 'menu'],
  ['PRICE_RANGE', '가격대', 'wallet'],
  ['PARKING', '주차', 'car'],
] as const satisfies readonly (readonly [string, string, PlaceSheetIconName])[];
export function SavedPlaceCardDetailSheetScreen({
  placeImages,
  placeImagesRevision,
  onImageDecodeFailure,
  onImageSelectionChange,
  sharedEnrichmentControls,
  state,
  details: sourceDetails,
  auxiliaryActionsEnabled,
  reduceMotion,
  sheet,
  favorite,
  visit,
  onFavorite,
  onVisitRetry,
  onCopyAddress,
  onRetry,
  onAuthAction,
  onToggle,
  onPlaceholder,
  onExternal,
  onDirections,
}: Props) {
  const body = state.presentation;
  const details = selectNativeDetailVisibleInformation(sourceDetails, body?.showMenuAndPrice);
  const directions = body?.providerMapAction ?? body?.directionsAction;
  const directionsLabel = directions?.id === 'OPEN_NAVER_MAP' ? '네이버 지도 보기' : directions?.label;
  const insets = useSafeAreaInsets();
  const previousSheetVisible = useRef(false);
  const fieldClose = useRef<View>(null);
  const previousExpanded = useRef<SavedPlaceCardDetailDisclosureTarget | null>(null);
  const title = useRef<View>(null);
  const rowRefs = useRef(new Map<string, View | null>());
  const [copyNotice, setCopyNotice] = useState<string | null>(null);
  const copyTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const reviewContext = JSON.stringify([state.canonicalCardId, state.principalEpoch, state.detailGeneration,
    details?.contractKey, details?.naverDirect?.snapshotKey, details?.naverDirect?.status,
    state.auth !== null, state.phase === 'DETAIL_GET_FAILED', state.presentation !== null,
    details?.naverDirect?.fields.filter(f => f.values.length > 0).map(f => f.label)]);
  const [reviewDisclosure, setReviewDisclosure] = useState<{context: string; field: string} | null>(null);
  const reviewExpanded = sheet.visible && reviewDisclosure?.context === reviewContext ? reviewDisclosure.field : null;
  const previousReview = useRef<{context: string; field: string} | null>(null);
  const reviewRows = useRef(new Map<string, View | null>());
  const toggleReview = (field: string) => setReviewDisclosure(reviewExpanded === field ? null : {context: reviewContext, field});
  useLayoutEffect(() => {
    if (!sheet.visible || reviewDisclosure?.context !== reviewContext) setReviewDisclosure(null);
  }, [reviewContext, sheet.visible]);
  useEffect(() => {
    const prior = previousReview.current;
    previousReview.current = reviewExpanded === null ? null : {context: reviewContext, field: reviewExpanded};
    if (sheet.visible && prior?.context === reviewContext && reviewExpanded === null)
      return deferSheetFocus(() => reviewRows.current.get(prior.field) ?? null);
    return undefined;
  }, [reviewExpanded, reviewContext, sheet.visible]);
  const expanded = body?.expandedDetail ?? null;
  const expandedCell =
    expanded === null
      ? null
      : (body?.infoGrid.find((cell) => cell.disclosure?.target === expanded) ?? null);
  const expandedDisclosure = expandedCell?.disclosure ?? null;
  const expandedLabel = expanded === 'BUSINESS_HOURS' ? '운영시간' : '대표 메뉴';
  // 카카오맵·웹 출처의 영업시간 줄은 Shared가 만든 문구이고, 그 밖의 줄은 서버가 준 문장이다.
  const generatedHours =
    expanded === 'BUSINESS_HOURS' &&
    (body?.businessHours.kind === 'KAKAO' || body?.businessHours.kind === 'WEB');
  const overlayOpen = expanded !== null;
  // 이 시트의 정보 칸은 Shared 표시 모델의 값 그대로다. 서버가 문장으로 준 값은 번역하지 않는다.
  const serverTextCells = body === null ? null : collectNativeServerTextCells(body, details);
  const web = body === null ? null : projectNativeSignatureWebInformation(body, details);
  useLayoutEffect(() => {
    if (sheet.visible) return;
    // The outer map-sheet handle can hide this still-mounted detail without
    // going through the detail header's collapse button. Clear only transient
    // disclosures so re-expansion keeps the session but cannot resurrect an
    // overlay that also blocks summary-sheet dragging.
    if (expanded !== null) onToggle(expanded);
  }, [expanded, onToggle, sheet.visible]);
  useLayoutEffect(() => {
    sheet.onOverlayChange(sheet.visible && expanded !== null);
  }, [expanded, sheet.onOverlayChange, sheet.visible]);
  useLayoutEffect(
    () => () => {
      sheet.onOverlayChange(false);
    },
    [sheet.onOverlayChange],
  );
  useEffect(() => {
    if (!sheet.visible) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (reviewExpanded !== null) setReviewDisclosure(null);
      else if (expanded !== null) onToggle(expanded);
      else sheet.onCollapse();
      return true;
    });
    return () => subscription.remove();
  }, [expanded, reviewExpanded, onToggle, sheet.onCollapse, sheet.visible]);
  useEffect(() => {
    const becameVisible = !previousSheetVisible.current && sheet.visible;
    previousSheetVisible.current = sheet.visible;
    return becameVisible && expanded === null ? deferSheetFocus(() => title.current) : undefined;
  }, [expanded, sheet.visible]);
  useEffect(() => {
    const prior = previousExpanded.current;
    previousExpanded.current = expanded;
    if (!sheet.visible) return;
    if (expanded !== null) return deferSheetFocus(() => fieldClose.current);
    if (prior !== null && state.focusTarget === null) {
      const rowId = prior === 'BUSINESS_HOURS' ? 'BUSINESS_HOURS' : 'REPRESENTATIVE_MENU';
      return deferSheetFocus(() => rowRefs.current.get(rowId) ?? null);
    }
    return undefined;
  }, [expanded, sheet.visible, state.focusTarget]);
  useEffect(() => {
    if (!sheet.visible) return;
    const id =
      state.focusTarget === 'BUSINESS_HOURS_CELL'
        ? 'BUSINESS_HOURS'
        : state.focusTarget === 'REPRESENTATIVE_MENU_CELL'
          ? 'REPRESENTATIVE_MENU'
          : null;
    if (!id) return;
    return deferSheetFocus(() => rowRefs.current.get(id) ?? null);
  }, [sheet.visible, state.focusTarget]);
  useEffect(
    () => () => {
      if (copyTimer.current) clearTimeout(copyTimer.current);
    },
    [],
  );
  const failure = state.phase === 'DETAIL_GET_FAILED' || state.auth !== null;
  const media = body?.hero.media;
  const favoriteValue = favorite.phase === 'loading' ? false : favorite.value;
  const favoriteLabel =
    favorite.phase === 'unknown'
      ? '찜 변경 결과 다시 확인'
      : favorite.phase === 'failed'
        ? '찜 상태 다시 불러오기'
        : favorite.phase === 'saving'
          ? '찜 변경 중'
          : favoriteValue
            ? '찜 해제'
            : '찜하기';
  const collapse = () => {
    setReviewDisclosure(null);
    if (expanded) onToggle(expanded);
    sheet.onCollapse();
  };
  return (
    <View style={styles.root}>
      <View
        style={styles.header}
        accessibilityElementsHidden={overlayOpen}
        importantForAccessibility={overlayOpen ? 'no-hide-descendants' : 'auto'}
        pointerEvents={overlayOpen ? 'none' : 'auto'}
      >
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('장소 상세 접기')}
          style={styles.collapse}
          onPress={collapse}
        >
          <SavedPlaceCardDetailIcon name="back" size={18} color="#505964" />
          <Text>접기</Text>
        </Pressable>
        <View
          ref={title}
          accessible
          accessibilityRole="header"
          accessibilityLabel={translateText('장소 상세')}
          style={styles.headerTitle}
        >
          <Text style={styles.headerText}>장소 상세</Text>
        </View>
        <View style={{ width: 72 }} />
      </View>
      {failure ? (
        <ScrollView
          accessibilityLiveRegion="assertive"
          accessibilityRole="alert"
          contentContainerStyle={[styles.failure, { paddingBottom: Math.max(insets.bottom, 24) }]}
          showsVerticalScrollIndicator={false}
        >
          <Text style={styles.heading}>
            {state.auth?.copy.title ?? '카드 정보를 불러오지 못했어요'}
          </Text>
          <Text>{state.auth?.copy.body ?? '잠시 후 다시 시도해 주세요.'}</Text>
          {state.auth === null || state.auth.copy.actionLabel !== null ? (
            <Pressable
              accessibilityRole="button"
              style={styles.button}
              onPress={state.auth === null ? onRetry : onAuthAction}
            >
              <Text>{state.auth?.copy.actionLabel ?? '다시 시도'}</Text>
            </Pressable>
          ) : null}
        </ScrollView>
      ) : !body ? (
        <View style={styles.loading} accessibilityLiveRegion="polite">
          <View
            testID="map-place-detail-hero-placeholder"
            accessibilityElementsHidden
            importantForAccessibility="no-hide-descendants"
            style={styles.hero}
          >
            <PendingHeroImage reduceMotion={reduceMotion} />
          </View>
          <View style={styles.loadingMessage}>
            <ActivityIndicator animating={!reduceMotion} />
            <Text>카드 정보를 불러오고 있어요</Text>
          </View>
        </View>
      ) : (
        <>
          <ScrollView
            testID="map-place-detail-scroll"
            onScroll={(event) => sheet.onScrollOffset(event.nativeEvent.contentOffset.y)}
            scrollEventThrottle={16}
            bounces={false}
            removeClippedSubviews={false}
            showsVerticalScrollIndicator={false}
            contentContainerStyle={styles.content}
            accessibilityElementsHidden={overlayOpen}
            importantForAccessibility={overlayOpen ? 'no-hide-descendants' : 'auto'}
            pointerEvents={overlayOpen ? 'none' : 'auto'}
          >
            {placeImages !== undefined ? (
              <PlaceImageGallery fallbackUri={media?.kind === 'REMOTE' ? media.url : null} images={placeImages} revision={placeImagesRevision} onDecodeFailure={onImageDecodeFailure} onSelectionChange={onImageSelectionChange} />
            ) : (
              <ContentImage
                uri={media?.kind === 'REMOTE' ? media.url : null}
                label="게시글 썸네일"
                style={styles.hero}
              />
            )}
            <View style={styles.identity}>
              <Text style={styles.secondary} translate={false}>
                {body.origin === 'USER_CONFIRMED'
                  ? translateText('직접 등록')
                  : sheet.categoryLabel && displayCategoryLine(sheet.categoryLabel)}
              </Text>
              <View style={styles.titleRow}>
                <Text accessibilityRole="header" style={styles.name} translate={false}>
                  {body.hero.title}
                </Text>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={translateText(favoriteLabel)}
                  accessibilityState={{
                    selected: !!favoriteValue,
                    disabled:
                      !auxiliaryActionsEnabled ||
                      favorite.phase === 'loading' ||
                      favorite.phase === 'saving',
                  }}
                  disabled={
                    !auxiliaryActionsEnabled ||
                    favorite.phase === 'loading' ||
                    favorite.phase === 'saving'
                  }
                  style={[styles.iconButton]}
                  onPress={onFavorite}
                >
                  <SelectionFeedback selected={!!favoriteValue} ready={favorite.phase !== 'loading'}>
                    <SavedPlaceCardDetailIcon
                      name={favoriteValue ? 'heartSelected' : 'heart'}
                      color={favoriteValue ? '#D94A5C' : '#727B85'}
                      size={22}
                    />
                  </SelectionFeedback>
                </Pressable>
              </View>
              {favorite.phase === 'unknown' || favorite.phase === 'failed' ? (
                <Text accessibilityLiveRegion="polite" style={styles.secondary}>
                  {favorite.phase === 'unknown'
                    ? '변경 결과 확인이 필요해요.'
                    : '다시 눌러 찜 상태를 확인해 주세요.'}
                </Text>
              ) : null}
              <Pressable
                accessibilityRole={details?.addressCopyValue == null ? undefined : 'button'}
                accessibilityLabel={details?.addressCopyValue == null ? undefined : translateText('주소 복사')}
                disabled={details?.addressCopyValue == null}
                style={styles.address}
                onPress={() => {
                  const address = details?.addressCopyValue ?? null;
                  if (address === null) return;
                  if (copyTimer.current) clearTimeout(copyTimer.current);
                  setCopyNotice(
                    onCopyAddress(address) ? '주소를 복사했어요' : '주소를 복사하지 못했어요',
                  );
                  copyTimer.current = setTimeout(() => setCopyNotice(null), 1600);
                }}
              >
                <PlaceSheetIcon name="pin" size={15} />
                <Text style={styles.addressText} translate={false}>{displayAddress(body.hero.location)}</Text>
                {details?.addressCopyValue == null ? null : (
                  <PlaceSheetIcon name="copy" size={16} />
                )}
              </Pressable>
              {copyNotice ? <Text accessibilityLiveRegion="polite">{copyNotice}</Text> : null}
              <View style={styles.citations}>
                {(['SHARE', 'MORE'] as const).map((control) => (
                  <Pressable
                    key={control}
                    accessibilityRole="button"
                    accessibilityLabel={translateText(control === 'SHARE' ? '공유' : '더보기')}
                    onPress={() => onPlaceholder(control)}
                    style={styles.smallAction}
                  >
                    <SavedPlaceCardDetailIcon
                      name={control === 'SHARE' ? 'share' : 'more'}
                      size={20}
                      color="#505964"
                    />
                    <Text>{control === 'SHARE' ? '공유' : '더보기'}</Text>
                  </Pressable>
                ))}
              </View>
              {body.hero.keywords.length > 0 ? (
                <View style={styles.keywords}>
                  {body.hero.keywords.map((word, index) => (
                    <View key={`${index}:${word}`} style={styles.chip}>
                      <Text style={styles.keyword} translate={false}>{word.startsWith('#') ? word : `#${word}`}</Text>
                    </View>
                  ))}
                </View>
              ) : null}
            </View>
            {details?.naverDirect != null ? <NaverDirectInformation value={details.naverDirect} expandedField={reviewExpanded} onToggleField={toggleReview} rowRef={(field, node) => reviewRows.current.set(field, node)} /> : null}
            {details?.naverDirect == null && body.statusMessage ? (
              <View accessibilityLiveRegion="polite" style={styles.section}>
                <Text style={styles.heading}>{body.statusMessage.title}</Text>
                <Text style={styles.body}>{body.statusMessage.body}</Text>
                {body.phase === 'PREPARING' ? (
                  <ActivityIndicator animating={!reduceMotion} />
                ) : null}
              </View>
            ) : null}
            {details?.naverDirect == null && body.origin !== 'USER_CONFIRMED' && (
              <View style={[styles.section, styles.visit]}>
                <Text accessibilityRole="header" style={styles.heading}>
                  방문 전에 확인해요
                </Text>
                {ROWS.map(([id, label, icon]) => {
                  if (!isSavedPlaceCardDetailCellVisible(body, id)) return null;
                  const cell = body.infoGrid.find((value) => value.id === id);
                  if (cell === undefined) return null;
                  const disclosure = cell.disclosure;
                  return (
                    <View key={id} style={styles.row}>
                      <View style={styles.rowLabel}>
                        <PlaceSheetIcon name={icon} size={16} />
                        <Text style={[styles.secondary, { flexShrink: 1 }]}>{label}</Text>
                      </View>
                      <View style={styles.rowValue}>
                        {disclosure ? (
                          <Pressable
                            ref={(node) => {
                              rowRefs.current.set(id, node);
                            }}
                            accessibilityRole="button"
                            accessibilityLabel={translateText(disclosure.accessibilityLabel)}
                            accessibilityState={{ expanded: disclosure.expanded }}
                            onPress={() => onToggle(disclosure.target)}
                            style={styles.valueControl}
                          >
                            <DetailConfirmationValue cell={cell} serverText={serverTextCells?.has(id) ?? true} style={styles.body} />
                            {id === 'BUSINESS_HOURS' && body.businessHours.exceptionNotice ? (
                              <Text style={styles.secondary}>
                                {body.businessHours.exceptionNotice}
                              </Text>
                            ) : null}
                          </Pressable>
                        ) : (
                          <DetailConfirmationValue cell={cell} serverText={serverTextCells?.has(id) ?? true} style={styles.body} />
                        )}
                        {cell.notice ? <Text style={styles.secondary}>{cell.notice}</Text> : null}
                        {cell.unresolvedAlternatives?.map((value, index) => (
                          <Text style={styles.secondary} key={index} translate={false}>
                            {displayInformationLine(`미해결 후보: ${value}`)}
                          </Text>
                        ))}
                      </View>
                    </View>
                  );
                })}
              </View>
            )}
            {body.captionProvenance ? (
              <View style={styles.section}>
                <Text style={styles.heading}>{body.captionProvenance.heading}</Text>
                <Text style={styles.body}>{body.captionProvenance.warning}</Text>
              </View>
            ) : null}
            {body.sourceInformation.length > 0 && body.sourceInformationHeading !== null || body.origin !== 'USER_CONFIRMED' && !body.representativeSourceAction.originalUnavailable ? (
              <View style={styles.section}>
                <Text accessibilityRole="header" style={styles.heading}>
                  {body.origin === 'USER_CONFIRMED' ? '장소 메모' : '게시글 속 이곳'}
                </Text>
                {body.sourceInformation.length === 0 || body.sourceInformationHeading === null ? (
                  <Text style={styles.body}>이 게시글에서 확인된 장소별 설명이 없어요.</Text>
                ) : body.sourceInformation.map((block, index) => (
                  <View key={index} style={styles.gap}>
                    {block.summary !== null ? (
                      <Text style={styles.body} translate={false}>{block.summary}</Text>
                    ) : null}
                    {block.keywordLine ? (
                      <Text style={styles.brand} translate={false}>{block.keywordLine}</Text>
                    ) : null}
                  </View>
                ))}
              </View>
            ) : null}
            {details?.naverDirect == null && body.origin !== 'USER_CONFIRMED' && body.naturalDescription != null ? (
              <View style={styles.section}>
                <View accessible accessibilityLabel={translateText('장소 설명')} accessibilityRole="header">
                  <Text accessible={false} style={styles.heading}>장소 설명</Text>
                </View>
                <Text dataDetectorType="none" style={styles.body} translate={false}>{body.naturalDescription}</Text>
              </View>
            ) : null}
            {details?.naverDirect == null && body.origin !== 'USER_CONFIRMED' &&
              web?.kind !== 'EMPTY' &&
              web?.kind !== 'ABSENT' && (
                <View style={styles.section}>
                  <View style={styles.titleRow}>
                    <View
                      accessible
                      accessibilityLabel={translateText('웹에서 찾은 정보')}
                      accessibilityRole="header"
                    >
                      <Text accessible={false} style={styles.heading}>
                        웹에서 찾은 정보
                      </Text>
                    </View>
                    {web?.badge ? <Text style={styles.secondary}>{web.badge}</Text> : null}
                  </View>
                  {web?.kind === 'LOADING' ? (
                    <Text accessibilityLiveRegion="polite">웹 정보 확인 중</Text>
                  ) : null}
                  {web?.title ? <Text style={styles.heading}>{web.title}</Text> : null}
                  {web?.body ? <Text style={styles.body}>{web.body}</Text> : null}
                  {(web?.units ?? []).map((unit, index) => (
                    <View key={index}>
                      <Text style={styles.body} translate={false}>{unit.text}</Text>
                    </View>
                  ))}
                  <Text style={styles.fine}>
                    웹 출처의 소개·후기를 모았어요.{'\n'}운영 정보는 방문 전에 확인해 주세요.
                  </Text>
                </View>
              )}
            {sharedEnrichmentControls}
            <View style={[styles.section, styles.record]}>
              <View>
                <Text style={styles.secondary}>
                  내 방문{' '}
                  {visit.phase === 'ready'
                    ? `${visit.value}회`
                    : visit.phase === 'loading'
                      ? '불러오는 중'
                      : '미확인'}
                </Text>
                {visit.phase === 'failed' ? (
                  <Pressable
                    accessibilityRole="button"
                    accessibilityState={{ disabled: !auxiliaryActionsEnabled }}
                    disabled={!auxiliaryActionsEnabled}
                    style={[styles.valueControl, !auxiliaryActionsEnabled ? styles.disabled : null]}
                    onPress={onVisitRetry}
                  >
                    <Text style={styles.brand}>방문 횟수 다시 불러오기</Text>
                  </Pressable>
                ) : null}
              </View>
              <Text style={styles.fine}>{body.hero.savedLabel}</Text>
            </View>
            {sheet.visible ? <PlaceInformationSources sources={collectNativeInformationSources(body, details)}
              contextKey={JSON.stringify([state.canonicalCardId, state.principalEpoch, state.detailGeneration, details?.contractKey, details?.naverDirect === undefined ? 'legacy' : 'naver-direct'])} /> : null}
          </ScrollView>
          <View
            style={[styles.footer, { paddingBottom: Math.max(insets.bottom, 8) }]}
            accessibilityElementsHidden={overlayOpen}
            importantForAccessibility={overlayOpen ? 'no-hide-descendants' : 'auto'}
            pointerEvents={overlayOpen ? 'none' : 'auto'}
          >
            <Pressable
              accessibilityRole="link"
              accessibilityLabel={translateText(body.representativeSourceAction.label)}
              onPress={() => onExternal(body.representativeSourceAction)}
              style={[styles.button, styles.original]}
            >
              <Text style={styles.buttonText}>{body.representativeSourceAction.label}</Text>
              <PlaceSheetIcon name="external" size={17} />
            </Pressable>
            {directions && <Pressable
              accessibilityRole={
                directions.id !== 'START_SAVED_PLACE_WALKING_ROUTE' ? 'link' : 'button'
              }
              accessibilityLabel={directionsLabel === undefined ? undefined : translateText(directionsLabel)}
              disabled={
                !sheet.visible ||
                (directions.id === 'START_SAVED_PLACE_WALKING_ROUTE' && !onDirections)
              }
              onPress={
                directions.id === 'START_SAVED_PLACE_WALKING_ROUTE'
                  ? onDirections
                  : () => onExternal(directions)
              }
              style={[styles.button, styles.directions]}
            >
              <PlaceSheetIcon name="navigation" size={17} />
              <Text style={[styles.buttonText, { color: '#fff' }]}>
                {directionsLabel}
              </Text>
            </Pressable>}
          </View>
        </>
      )}
      {state.notice ? (
        <View style={styles.notice} pointerEvents="none" accessibilityLiveRegion="polite">
          <Text>{state.notice.message}</Text>
        </View>
      ) : null}
      {expanded !== null && expandedDisclosure !== null ? (
        <View
          accessibilityLabel={translateText(expanded === 'BUSINESS_HOURS' ? '운영시간 상세' : '대표 메뉴 상세')}
          accessibilityViewIsModal
          style={[styles.detailOverlay, { paddingBottom: Math.max(insets.bottom, 24) }]}
        >
          <View style={styles.titleRow}>
            <Text accessibilityRole="header" style={styles.heading}>
              {expandedLabel}
            </Text>
            <Pressable
              ref={fieldClose}
              accessibilityRole="button"
              accessibilityLabel={translateText(expanded === 'BUSINESS_HOURS' ? '운영시간 닫기' : '대표 메뉴 닫기')}
              style={styles.iconButton}
              onPress={() => onToggle(expandedDisclosure.target)}
            >
              <PlaceSheetIcon name="close" />
            </Pressable>
          </View>
          <ScrollView
            contentContainerStyle={styles.detailOverlayContent}
            nestedScrollEnabled
            showsVerticalScrollIndicator={false}
          >
            {expandedDisclosure.overlayLines.map((line, index) => (
              <Text key={index} style={styles.body} translate={false}>
                {generatedHours ? displayHoursLine(line) : displayInformationLine(line)}
              </Text>
            ))}
          </ScrollView>
        </View>
      ) : null}
    </View>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#f7f3ec' },
  header: {
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 12,
  },
  collapse: { minWidth: 72, minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 4 },
  headerTitle: { flex: 1 },
  headerText: { textAlign: 'center', fontSize: 15, fontWeight: '700', color: '#20252c' },
  content: { paddingBottom: 8 },
  hero: { width: '100%', height: 266, backgroundColor: '#f0eee9' },
  fallback: { justifyContent: 'center', alignItems: 'center' },
  identity: { paddingHorizontal: 24, paddingTop: 24, paddingBottom: 24, gap: 4 },
  name: {
    flex: 1,
    fontSize: 29,
    lineHeight: 35,
    fontWeight: '700',
    color: '#20252c',
    letterSpacing: -1,
  },
  titleRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  iconButton: { minHeight: 44, minWidth: 44, justifyContent: 'center', alignItems: 'center' },
  disabled: { opacity: 0.45 },
  secondary: { color: '#727b85', fontSize: 13, lineHeight: 20 },
  address: { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 6 },
  addressText: { flex: 1, color: '#727b85', fontSize: 13, lineHeight: 20 },
  keywords: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, paddingTop: 8 },
  chip: { borderRadius: 8, backgroundColor: '#effaf7', paddingHorizontal: 8, paddingVertical: 4 },
  keyword: { color: '#2c8a7b', fontSize: 12, lineHeight: 20 },
  section: { padding: 24, gap: 12, borderTopWidth: 1, borderTopColor: '#e6e5e2' },
  visit: { borderTopWidth: 7, borderTopColor: '#f0eee9', paddingTop: 25 },
  heading: { color: '#20252c', fontSize: 17, fontWeight: '700', lineHeight: 25 },
  body: { color: '#626a74', fontSize: 14, lineHeight: 24 },
  gap: { gap: 8 },
  row: { flexDirection: 'row', alignItems: 'center', minHeight: 44, gap: 12 },
  rowLabel: { width: 96, flexDirection: 'row', alignItems: 'center', gap: 9 },
  rowValue: { flex: 1, minWidth: 0 },
  valueControl: { minHeight: 44, justifyContent: 'center' },
  citations: { flexDirection: 'row', flexWrap: 'wrap', gap: 4 },
  brand: { color: '#2c8a7b', fontSize: 13, lineHeight: 22 },
  smallAction: {
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    paddingRight: 16,
  },
  fine: { color: '#949ca6', fontSize: 11, lineHeight: 17 },
  record: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'space-between' },
  footer: { paddingTop: 16, paddingHorizontal: 20, flexDirection: 'row', gap: 8 },
  button: {
    minHeight: 52,
    padding: 8,
    borderRadius: 12,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 7,
  },
  original: { flex: 144, backgroundColor: '#f3f4f5' },
  directions: { flex: 198, backgroundColor: '#38a897' },
  buttonText: {
    flexShrink: 1,
    textAlign: 'center',
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    color: '#505964',
  },
  loading: { flex: 1 },
  loadingMessage: {
    flex: 1,
    minHeight: 120,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 16,
  },
  failure: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: 24, gap: 16 },
  notice: {
    position: 'absolute',
    bottom: 112,
    left: 24,
    right: 24,
    padding: 12,
    borderRadius: 12,
    backgroundColor: '#fff',
  },
  detailOverlay: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    top: 44,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    backgroundColor: '#f7f3ec',
    padding: 24,
  },
  detailOverlayContent: { gap: 10, paddingBottom: 8 },
});

function PendingHeroImage({ reduceMotion }: { readonly reduceMotion: boolean }) {
  const progress = useSkeletonMotion(reduceMotion);
  return <SkeletonBlock width="100%" height={240} radius={0} progress={progress} sweepWidth={480} />;
}
