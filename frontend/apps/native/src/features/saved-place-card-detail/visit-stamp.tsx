import { AccessibilityInfo, Alert, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import type { PlaceImage } from '@pinpop/shared/place-images';
import { PlaceImageGallery } from './place-image-gallery';
import { NativeMapSheetHorizontalScrollView, NativeMapSheetScrollView } from '../../components/layout/native-map-scrollables';
import { NativeMapSheetFixedFooter } from '../../components/layout/native-map-sheet-footer';
import { Text } from '../../components/ui';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { getSquirrelPawSource } from '../my-home';
import type { VisitRecordPresentation } from './visit-record-controller';
import type { NativeLocationVisitSession } from './location-visit-controller';
import { DetailNoticeToast } from './notice-toast';
import { translateText } from '../../components/ui/localization';
import { displayAddress, displayCategoryLine } from './display-content';

export function VisitCountBadge({ count }: { count: number }) {
  const { Image } = require('expo-image') as typeof import('expo-image');
  return (
    <View style={styles.badge} accessibilityLabel={translateText(`내 발자국 ${count}회`)}>
      <Image
        source={getSquirrelPawSource()}
        contentFit="contain"
        accessible={false}
        style={{ width: 21, height: 21, transform: [{ rotate: '-8deg' }] }}
      />
      <Text style={styles.count}>{count}회</Text>
    </View>
  );
}
export function VisitStampAction({
  state,
  enabled,
  onRecord,
  onConfirmationChange,
}: {
  state: VisitRecordPresentation;
  enabled: boolean;
  onRecord: () => void;
  onConfirmationChange?: (open: boolean) => void;
}) {
  const { Image } = require('expo-image') as typeof import('expo-image');
  const pending = state.phase === 'pending',
    complete = state.visitState?.todayRecorded === true;
  return (
    <Pressable
      testID="visit-stamp-action"
      accessibilityRole="button"
      accessibilityLabel={translateText(
        state.phase === 'retry'
          ? '방문 기록 확인'
          : complete
            ? '방문 도장 찍기, 오늘 방문 완료'
            : '방문 도장 찍기',
      )}
      accessibilityHint={translateText('하루 한 번, 장소에서 200m 이내에서 기록할 수 있어요.')}
      accessibilityState={{ disabled: !enabled || pending, busy: pending }}
      disabled={!enabled || pending}
      onPress={() => {
        if (complete || state.phase === 'retry') {
          onRecord();
          return;
        }
        onConfirmationChange?.(true);
        Alert.alert(translateText('이 장소에 방문 도장을 찍을까요?'), translateText('하루 한 번 · 장소에서 200m 이내'), [
          { text: translateText('취소'), style: 'cancel', onPress: () => onConfirmationChange?.(false) },
          {
            text: translateText('도장 찍기'),
            onPress: () => {
              onConfirmationChange?.(false);
              onRecord();
            },
          },
        ]);
      }}
      style={({ pressed }) => [
        styles.stamp,
        !enabled && styles.stampDisabled,
        pressed && styles.stampPressed,
      ]}
    >
      <View
        pointerEvents="none"
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        style={[styles.stampArtwork, complete && styles.stampVisited]}
      >
        <Image
          source={complete
            ? require('./visit-assets/visit-seal-sage.svg')
            : require('./visit-assets/visit-seal-navy.svg')}
          contentFit="contain"
          accessible={false}
          style={styles.stampImage}
        />
        <View style={styles.stampRibbon}>
          {complete ? (
            <Image
              source={require('./visit-assets/visited-wordmark.svg')}
              contentFit="contain"
              accessible={false}
              style={styles.visitedWordmark}
            />
          ) : (
            <Text accessible={false} allowFontScaling={false} style={styles.stampLabel}>
              {pending ? '기록 중' : state.phase === 'retry' ? '기록 확인' : '방문도장'}
            </Text>
          )}
        </View>
      </View>
    </Pressable>
  );
}

function VisitStampPhotoOverlay({ children }: { children: ReactNode }) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  return (
    <View pointerEvents="box-none" style={StyleSheet.absoluteFill}>
      <View pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={styles.photoShade}>
        <SvgXml width="100%" height={76} xml={'<svg xmlns="http://www.w3.org/2000/svg" width="100%" height="76"><defs><linearGradient id="visit-shade" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#201A14" stop-opacity="0"/><stop offset="1" stop-color="#201A14" stop-opacity="0.45"/></linearGradient></defs><rect width="100%" height="76" fill="url(#visit-shade)"/></svg>'} />
      </View>
      <View pointerEvents="box-none" style={styles.photoStamp}>{children}</View>
    </View>
  );
}
export function VisitStampFeedback({
  state,
  onRetry,
  onSettings,
}: {
  state: VisitRecordPresentation;
  onRetry?: () => void;
  onSettings?: () => void;
}) {
  useEffect(() => {
    if (state.message) AccessibilityInfo.announceForAccessibility(translateText(state.message));
  }, [state.message, state.noticeRevision]);
  return (
    <View style={{ gap: 4 }}>
      {state.visitState?.todayRecorded ? (
        <Text accessibilityLiveRegion="polite" style={styles.helper}>
          ✓ 오늘 방문 완료
        </Text>
      ) : null}
      {state.message && state.phase === 'pending' && (
        <Text accessibilityLiveRegion="polite" style={styles.helper}>
          {state.message}
        </Text>
      )}

      {state.readPhase === 'failed' && (
        <Pressable accessibilityRole="button" onPress={onRetry} style={styles.retry}>
          <Text>방문 기록을 불러오지 못했어요 · 다시 확인</Text>
        </Pressable>
      )}
      {state.settingsTarget && (
        <Pressable accessibilityRole="button" onPress={onSettings} style={styles.retry}>
          <Text>설정으로 가기</Text>
        </Pressable>
      )}
    </View>
  );
}
/** Visit feedback is presented from the map summary that owns the stamp action. */
export function VisitStampNotice({
  state,
}: {
  state: VisitRecordPresentation;
}) {
  return (
      <DetailNoticeToast
        message={state.phase === 'pending' ? null : state.message}
        revision={state.noticeRevision}
        tone={
          state.phase === 'error' || state.phase === 'retry'
            ? 'error'
            : state.phase === 'success' || state.visitState?.todayRecorded
              ? 'success'
              : 'error'
        }
      />
  );
}

export function SavedPlacePinSummary({
  cardId,
  name,
  category,
  address,
  session,
  active,
  onDetail,
  onExpand,
  onWalking,
  onClose,
  onVisibleHeightChange,
  nativeSheet = false,
  nativeSheetExpanded = true,
  keywords = [],
  bottomInset = 0,
  renderImages,
  sourcePreviewUri,
  onPresentationCoveredChange,
}: {
  cardId: string;
  sourcePreviewUri?: string;
  name: string;
  category: string;
  address: string | null;
  session: NativeLocationVisitSession | null;
  active: boolean;
  onDetail: () => void;
  onExpand?: () => void;
  onWalking?: () => void;
  onClose: () => void;
  onVisibleHeightChange?: (height: number) => void;
  nativeSheet?: boolean;
  nativeSheetExpanded?: boolean;
  keywords?: readonly string[];
  bottomInset?: number;
  onPresentationCoveredChange?: (covered: boolean) => void;
  renderImages?: (props: {
    active: boolean;
    children: (value: {
      images: readonly PlaceImage[];
      revision?: string;
      onDecodeFailure?: (id: string) => void;
      onSelectionChange?: (id: string) => void;
    }) => ReactNode;
  }) => ReactNode;
}) {
  const scroll = useRef<ScrollView>(null);
  const [footerHeight, setFooterHeight] = useState(84 + bottomInset);
  const [contentHeight, setContentHeight] = useState<number | undefined>(undefined);
  const [headerHeight, setHeaderHeight] = useState<number | undefined>(undefined);
  const [compactFooterHeight, setCompactFooterHeight] = useState<number | undefined>(undefined);
  const [confirming, setConfirming] = useState(false);
  const expanded = !nativeSheet || nativeSheetExpanded;
  const imagesActive = active && expanded && !confirming;
  useEffect(() => () => onPresentationCoveredChange?.(false), [onPresentationCoveredChange]);
  useEffect(() => {
    if (nativeSheet && !nativeSheetExpanded) scroll.current?.scrollTo?.({ y: 0, animated: false });
  }, [nativeSheet, nativeSheetExpanded]);
  const record = session?.forCard(cardId);
  const state = useSyncExternalStore(
    record?.subscribe ?? (() => () => undefined),
    record?.snapshot ?? (() => undefined),
    record?.snapshot ?? (() => undefined),
  );
  useEffect(() => {
    record?.activate(active);
    return () => record?.activate(false);
  }, [record, active]);
  const closeControl = (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText('장소 요약 닫기')}
      onPress={onClose}
      style={[styles.close, nativeSheet && styles.nativeClose]}
    >
      <Text
        allowFontScaling={false}
        style={{ fontSize: nativeSheet ? 32 : 22, lineHeight: 36, color: '#1E1B18' }}
      >
        ×
      </Text>
    </Pressable>
  );
  const header = (
    <>
      {!nativeSheet ? (
        <>
          <View style={styles.handle} />
          {closeControl}
          <Text style={[styles.meta, styles.category]} translate={false}>{translateText('내가 저장한 장소')} · {displayCategoryLine(category)}</Text>
        </>
      ) : null}
      <View style={[styles.identity, nativeSheet && { paddingRight: 56 }]}>
        <Text accessibilityRole="header" style={styles.name} numberOfLines={2} translate={false}>
          {name}
        </Text>
        {state?.readPhase === 'ready' && state.visitState && (
          <VisitCountBadge count={state.visitState.visitCount} />
        )}
      </View>
      {address && <Text style={styles.meta} translate={false}>{displayAddress(address)}</Text>}
      {nativeSheet && keywords.length > 0 ? (
        <View style={styles.keywords}>
          {keywords.slice(0, 3).map((keyword) => (
            <Text key={keyword} numberOfLines={1} style={styles.keyword} translate={false}>
              #{keyword}
            </Text>
          ))}
        </View>
      ) : null}
    </>
  );
  const actions = (
    <>
      <View style={styles.actions}>
        <Pressable accessibilityRole="button" onPress={onDetail} style={styles.detail}>
          <Text style={styles.buttonText}>{onExpand ? '전체 상세 보기' : '상세 보기'}</Text>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          onPress={onWalking}
          disabled={!onWalking}
          style={styles.walk}
        >
          <Text style={[styles.buttonText, { color: nativeLightTokens.color.onPrimary }]}>도보 길찾기</Text>
        </Pressable>
        {!nativeSheet && state && record && (
          <VisitStampAction
            state={state}
            enabled={active && expanded}
            onRecord={record.record}
          />
        )}
      </View>
      {!nativeSheet && state && (
        <VisitStampFeedback
          state={state}
          onRetry={record?.refresh}
          onSettings={record?.openSettings}
        />
      )}
    </>
  );
  if (!nativeSheet)
    return (
      <View
        testID="map-compact-place-summary"
        style={styles.summary}
        onLayout={(event) => onVisibleHeightChange?.(event.nativeEvent.layout.height)}
      >
        {state && <VisitStampNotice state={state} />}
        {header}
        {actions}
      </View>
    );
  const renderGallery = (value: {
    images: readonly PlaceImage[];
    revision?: string;
    onDecodeFailure?: (id: string) => void;
    onSelectionChange?: (id: string) => void;
  }) => <PlaceImageGallery {...value} fallbackUri={sourcePreviewUri} active={imagesActive} aspectRatio={3 / 2}
    ScrollComponent={onExpand ? NativeMapSheetHorizontalScrollView : undefined}
    overlay={state && record ? (
      <VisitStampPhotoOverlay>
        <VisitStampAction
          state={state}
          enabled={active && expanded}
          onRecord={record.record}
          onConfirmationChange={(open) => {
            setConfirming(open);
            onPresentationCoveredChange?.(open);
          }}
        />
      </VisitStampPhotoOverlay>
    ) : undefined}
  />;
  return (
    <View testID="map-compact-place-summary" style={styles.nativeRoot}>
      <NativeMapSheetScrollView
        testID="map-summary-scroll"
        ref={scroll}
        style={styles.nativeRoot}
        contentContainerStyle={[styles.nativeContent, { paddingBottom: footerHeight + 16 }]}
        onContentSizeChange={(_width, height) => {
          if ((!onExpand || expanded) && Number.isFinite(height) && height > 0) setContentHeight(height);
        }}
        contentInsetAdjustmentBehavior="never"
        keyboardShouldPersistTaps="handled"
        scrollEnabled={(nativeSheetExpanded || Boolean(onExpand)) && !confirming}
        showsVerticalScrollIndicator={false}
        bounces={false}
      >
        {onExpand ? <View testID="map-summary-identity" style={{ gap: 8 }} onLayout={event => setHeaderHeight(event.nativeEvent.layout.height)}>{header}</View> : header}
        <View
          testID="map-summary-expanded-body"
          pointerEvents={imagesActive ? 'auto' : 'none'}
          accessibilityElementsHidden={!imagesActive}
          importantForAccessibility={imagesActive ? 'auto' : 'no-hide-descendants'}
          style={[styles.summaryBody, { opacity: nativeSheetExpanded ? 1 : 0 }, onExpand && !expanded ? { display: 'none' } : undefined]}
        >
          {renderImages?.({ active: imagesActive, children: renderGallery }) ??
            renderGallery({ images: [] })}
          {state && (
            <VisitStampFeedback
              state={state}
              onRetry={record?.refresh}
              onSettings={record?.openSettings}
            />
          )}
        </View>
      </NativeMapSheetScrollView>
      {closeControl}
      <NativeMapSheetFixedFooter contentHeight={contentHeight} minimumContentHeight={onExpand && headerHeight !== undefined && compactFooterHeight !== undefined
        ? headerHeight + compactFooterHeight + 16 : undefined}>
        <View
          testID="map-summary-action-footer"
          pointerEvents={imagesActive || (onExpand && active && !confirming) ? 'auto' : 'none'}
          accessibilityElementsHidden={!(imagesActive || (onExpand && active && !confirming))}
          importantForAccessibility={imagesActive || (onExpand && active && !confirming) ? 'auto' : 'no-hide-descendants'}
          onLayout={(event) => {
            setFooterHeight(event.nativeEvent.layout.height);
            if (onExpand && !expanded) setCompactFooterHeight(event.nativeEvent.layout.height);
          }}
          style={[
            styles.nativeFooter,
            { paddingBottom: 16 + bottomInset, opacity: nativeSheetExpanded || onExpand ? 1 : 0 },
          ]}
        >
          {onExpand && !expanded ? <Pressable accessibilityRole="button" accessibilityLabel={translateText('상세 보기')}
            accessibilityHint={translateText('같은 장소 요약 창을 위로 펼칩니다.')} accessibilityState={{ expanded: false }}
            style={[styles.detail, { minHeight: 52 }]} onPress={onExpand}>
            <Text style={styles.buttonText}>상세 보기</Text>
          </Pressable> : actions}
          {(!onExpand || expanded) && state && <VisitStampNotice state={state} />}
        </View>
      </NativeMapSheetFixedFooter>
    </View>
  );
}
const styles = StyleSheet.create({
  stamp: { width: 106, height: 92, flexShrink: 0, alignItems: 'center', justifyContent: 'center' },
  stampDisabled: { opacity: 0.6 },
  stampPressed: { transform: [{ scale: 0.96 }] },
  stampArtwork: { width: 94, height: 80 },
  stampVisited: { transform: [{ rotate: '-7deg' }] },
  stampImage: { width: 94, height: 80 },
  stampRibbon: { position: 'absolute', left: 8, top: 29, width: 78, height: 22, alignItems: 'center', justifyContent: 'center' },
  stampLabel: { color: '#21485B', fontSize: 13.5, lineHeight: 20, fontWeight: '700', letterSpacing: 0.35 },
  visitedWordmark: { width: 67, height: 23 },
  photoStamp: { position: 'absolute', right: 8, bottom: 6 },
  photoShade: { position: 'absolute', left: 0, right: 0, bottom: 0, height: 76 },
  badge: {
    alignSelf: 'flex-start',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    borderRadius: 999,
    backgroundColor: '#FFEEDC',
    paddingHorizontal: 8,
    minHeight: 32,
  },
  count: { fontSize: 13, fontWeight: '700', color: '#4A2E1B' },
  helper: { color: '#6A635A', fontSize: 11, lineHeight: 17 },
  retry: { minHeight: 44, justifyContent: 'center' },
  summaryBody: { gap: 8 },
  nativeRoot: { flex: 1 },
  nativeClose: {
    top: 8,
    right: 16,
    width: 48,
    height: 48,
    borderRadius: 24,
    backgroundColor: '#fff',
    zIndex: 2,
  },
  nativeFooter: {
    zIndex: 2,
    paddingHorizontal: 20,
    paddingTop: 12,
    backgroundColor: '#F7F3EC',
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: '#EDE6DC',
    gap: 4,
  },
  nativeContent: { paddingTop: 16, paddingHorizontal: 20, paddingBottom: 40, gap: 8 },
  category: { paddingRight: 40 },
  keywords: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  keyword: {
    maxWidth: '100%',
    color: '#6A635A',
    backgroundColor: '#F1E7DC',
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 8,
    fontSize: 11,
    lineHeight: 16,
  },
  photoPlaceholder: {
    marginTop: 8,
    width: '100%',
    aspectRatio: 16 / 9,
    backgroundColor: '#F1E7DC',
    borderRadius: 16,
  },
  summary: {
    position: 'absolute',
    bottom: 0,
    left: 0,
    right: 0,
    backgroundColor: '#F7F3EC',
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    paddingHorizontal: 20,
    paddingTop: 32,
    paddingBottom: 20,
    gap: 8,
  },
  handle: {
    position: 'absolute',
    top: 16,
    left: '45%',
    width: 36,
    height: 4,
    backgroundColor: '#DCD3C6',
  },
  close: {
    position: 'absolute',
    top: 8,
    right: 12,
    minWidth: 44,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  meta: { fontSize: 12, lineHeight: 18, color: '#6A635A' },
  identity: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  name: { flex: 1, fontSize: 26, lineHeight: 35, color: '#1E1B18', fontWeight: '700' },
  actions: { flexDirection: 'row', gap: 8, alignItems: 'center', marginTop: 4 },
  detail: {
    flex: 1,
    minHeight: 52,
    paddingHorizontal: 4,
    borderRadius: 16,
    backgroundColor: '#fff',
    borderWidth: 1,
    borderColor: '#EDE6DC',
    alignItems: 'center',
    justifyContent: 'center',
  },
  walk: {
    flex: 1,
    minHeight: 52,
    paddingHorizontal: 4,
    borderRadius: 16,
    backgroundColor: nativeLightTokens.color.primary,
    alignItems: 'center',
    justifyContent: 'center',
  },
  buttonText: { fontSize: 13, lineHeight: 20, color: '#1E1B18', fontWeight: '700' },
});
