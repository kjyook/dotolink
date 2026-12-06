import { useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  findNodeHandle,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  nativeLightTokens as tokens,
  nativePlaceCandidateTokens as colors,
} from '@pinpop/design-system/native';
import { PillAction, Text } from '../../components/ui';
import { AndroidSharePinPreview } from './android-share-pin-preview';
import { EducationVideo } from './education-video';
import { EducationModal } from './education-modal';
import type { EducationSnapshot } from './education-controller';
import { translateText } from '../../components/ui/localization';

export interface NotificationEducationSheetProps {
  readonly snapshot: EducationSnapshot;
  readonly reducedMotion?: boolean;
  readonly androidShareGuide?: boolean;
  readonly shareSheetHeight: number;
  readonly onSharePreviewReady: () => void;
  readonly onShare: () => void;
  readonly onDismiss: () => void;
  readonly onModalDismissed: () => void;
  readonly onNativePresentationRequested?: () => void;
  readonly onEnable: () => void;
  readonly onOpenSettings: () => void;
  readonly onRetryPermission: () => void;
}
export function NotificationEducationSheet(props: NotificationEducationSheetProps) {
  const { snapshot, reducedMotion = false } = props;
  const { width, height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const heading = useRef<View>(null);
  const latest = useRef(snapshot);
  latest.current = snapshot;
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const sharing = snapshot.step === 'share';
  const nativeNotificationSheet = !sharing && Platform.OS === 'ios';
  const androidShareGuide = sharing && props.androidShareGuide === true;
  const compact = sharing && !androidShareGuide && snapshot.sharePhase !== 'idle';
  const visible = snapshot.presentation !== null && (snapshot.visible || compact || (androidShareGuide && snapshot.sharePhase === 'presenting'));
  const compactVideoHeight = Math.max(
    0,
    Math.min(350, height - insets.top - insets.bottom - props.shareSheetHeight - 40),
  );
  const sheetWidth = Math.min(
    compact ? (compactVideoHeight * 720) / 920 : sharing ? 360 : 402,
    width - insets.left - insets.right - (sharing ? 40 : 0),
  );
  const checking = snapshot.permission === 'checking';
  const busy = snapshot.busy || snapshot.registration === 'registering' || checking;
  const permissionAllowed = ['authorized', 'provisional'].includes(snapshot.permission);
  const denied = snapshot.permission === 'denied';
  const unavailable =
    snapshot.permission === 'unavailable' ||
    snapshot.registration === 'unavailable' ||
    snapshot.registration === 'signed-out';
  const failed =
    snapshot.actionError || snapshot.registration === 'error' || snapshot.permission === 'error';
  const label = sharing
    ? '설정하기'
    : busy
      ? '알림 설정 확인 중'
      : unavailable
        ? '알림을 사용할 수 없어요'
        : snapshot.permission === 'error'
          ? '권한 상태 다시 확인'
          : denied
            ? '기기 설정 열기'
            : failed
              ? permissionAllowed
                ? '알림 연결 다시 시도'
                : '다시 시도'
              : '알림 켜기';
  const onPrimary = sharing
    ? props.onShare
    : snapshot.permission === 'error'
      ? props.onRetryPermission
      : denied
        ? props.onOpenSettings
        : props.onEnable;
  const disabled = sharing ? snapshot.sharePhase !== 'idle' : busy || unavailable;
  const status = sharing
    ? snapshot.shareError
      ? '공유 메뉴를 열지 못했어요. 다시 시도해 주세요.'
      : null
    : unavailable
      ? '현재 이 기기에서는 알림을 사용할 수 없어요.'
      : denied
        ? '기기 설정에서 알림을 허용한 뒤 돌아와 주세요.'
        : snapshot.permission === 'error'
          ? '기기 알림 권한을 확인하지 못했어요. 다시 확인해 주세요.'
          : failed
            ? permissionAllowed
              ? '기기 알림 권한은 허용됐어요. 알림 연결을 완료하지 못했어요.'
              : '설정을 완료하지 못했어요. 다시 시도해 주세요.'
            : null;
  const title = sharing ? '더 빠르게 저장해보세요' : '장소를 찾으면\n바로 알려드릴게요';
  const measurementWidth = Math.min(402, width - insets.left - insets.right - 16);
  const [notificationLayout, setNotificationLayout] = useState({
    presentation: null as number | null,
    width: 0,
    fontScale: 0,
    height: 0,
  });
  const measured =
    notificationLayout.presentation === snapshot.presentation && notificationLayout.height > 0;
  const nativeVisible = visible && (!nativeNotificationSheet || measured);
  const requested = useRef(props.onNativePresentationRequested);
  requested.current = props.onNativePresentationRequested;
  useEffect(() => {
    if (nativeVisible) requested.current?.();
  }, [nativeVisible, snapshot.presentation]);
  const recordHeight = (contentHeight: number) => {
    if (!Number.isFinite(contentHeight) || contentHeight <= 0) return;
    const next = {
      presentation: snapshot.presentation,
      width: measurementWidth,
      fontScale,
      height: Math.ceil(contentHeight),
    };
    setNotificationLayout((old) =>
      old.presentation === next.presentation &&
      old.width === next.width &&
      old.fontScale === next.fontScale &&
      old.height === next.height
        ? old
        : next,
    );
  };
  const contentStyle = [
    styles.content,
    sharing ? styles.shareContent : { paddingBottom: Math.max(24, insets.bottom) },
    nativeNotificationSheet ? styles.nativeNotificationContent : null,
    compact ? styles.compactContent : null,
  ];
  const renderContent = (measuring = false) => (
    <>
      <View style={[styles.headingBlock, compact ? styles.hidden : null]}>
        <View
          key={snapshot.step}
          ref={measuring ? undefined : heading}
          accessible
          accessibilityRole="header"
          accessibilityLabel={translateText(title)}
          accessibilityLiveRegion="polite"
        >
          <Text style={[styles.heading, sharing ? styles.shareHeading : null]}>{title}</Text>
        </View>
        <Text style={styles.description}>
          {sharing
            ? '공유 메뉴에 추가해 두면 더 빠르게 저장할 수 있어요.'
            : '링크만 보내고 다른 일을 해도 괜찮아요.\n추출이 끝나면 푸시로 알려드려요.'}
        </Text>
      </View>
      {androidShareGuide ? (
        <AndroidSharePinPreview
          active={snapshot.visible}
          measuring={measuring}
          reducedMotion={reducedMotion}
        />
      ) : sharing ? (
        <View
          accessible
          accessibilityLabel={translateText('공유 메뉴를 왼쪽으로 밀어 더보기, 편집, 도토링크의 추가 버튼, 완료를 차례로 눌러 주세요.')}
          style={[styles.shareVideo, compact ? { height: compactVideoHeight } : null]}
          onLayout={compact ? props.onSharePreviewReady : undefined}
          testID="share-education-preview"
        >
          {!measuring ? (
            <EducationVideo
              key="share"
              kind="share"
              active={snapshot.visible}
              reducedMotion={reducedMotion}
            />
          ) : null}
        </View>
      ) : (
        <View
          accessible
          accessibilityLabel={translateText(`실제 알림이 아닌 미리보기 예시. ${snapshot.example === 'processing' ? '장소를 추출하고 있어요.' : '추출이 완료됐어요. 장소 후보를 찾았어요.'}`)}
          accessibilityLiveRegion="polite"
          pointerEvents="none"
          style={styles.preview}
          testID="notification-education-preview"
        >
          <Text style={styles.previewLabel}>이렇게 알려드려요</Text>
          <View style={styles.notificationVideo}>
            {!measuring ? (
              <EducationVideo
                key="notification"
                kind="notification"
                active={snapshot.visible}
                reducedMotion={reducedMotion}
              />
            ) : null}
          </View>
          <Text style={styles.previewCaption}>
            공유한 링크의 추출 진행과 완료를 알림으로 확인할 수 있어요.
          </Text>
        </View>
      )}
      {!sharing ? <Text style={styles.hint}>알림은 설정에서 언제든 바꿀 수 있어요.</Text> : null}
      {status ? (
        <Text accessibilityLiveRegion="polite" style={styles.status}>
          {status}
        </Text>
      ) : null}
      <View style={[styles.actions, compact ? styles.hidden : null]}>
        <PillAction
          label={label}
          size={sharing ? 'lg' : 'md'}
          accessibilityLabel={translateText(label)}
          accessibilityState={{ disabled, busy: !sharing && busy }}
          disabled={disabled}
          onPress={onPrimary}
        />
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText(sharing && !androidShareGuide ? '나중에 할게요' : '닫기')}
          onPress={props.onDismiss}
          style={styles.later}
        >
          <Text style={styles.laterText}>{sharing && !androidShareGuide ? '나중에 할게요' : '닫기'}</Text>
        </Pressable>
      </View>
    </>
  );
  // The same player stays mounted and keeps its playback position above the system sheet.
  return (
    <>
      {!sharing && nativeNotificationSheet ? (
        <View
          key={`${snapshot.presentation}:${measurementWidth}:${fontScale}`}
          testID="notification-education-measurement"
          pointerEvents="none"
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          style={[styles.measurement, { width: measurementWidth }]}
        >
          <View
            style={contentStyle}
            onLayout={(event) => recordHeight(event.nativeEvent.layout.height)}
          >
            {renderContent(true)}
          </View>
        </View>
      ) : null}
      <EducationModal
        stage={snapshot.step}
        sheetHeight={Math.min(notificationLayout.height || 1, height - insets.top - 12)}
        reducedMotion={reducedMotion}
        visible={nativeVisible}
        statusBarTranslucent
        onRequestClose={props.onDismiss}
        onDismiss={props.onModalDismissed}
        onShow={() => {
          const tag = findNodeHandle(heading.current);
          if (
            mounted.current &&
            latest.current.visible &&
            latest.current.presentation === snapshot.presentation &&
            tag !== null
          )
            AccessibilityInfo.setAccessibilityFocus(tag);
        }}
      >
        <View
          style={[
            styles.overlay,
            nativeNotificationSheet ? styles.nativeOverlay : null,
            sharing ? styles.centered : null,
            compact ? { justifyContent: 'flex-start', paddingTop: insets.top + 12 } : null,
          ]}
          testID="notification-education-modal"
        >
          {!nativeNotificationSheet ? (
            <Pressable
              accessible={androidShareGuide ? false : undefined}
              importantForAccessibility={androidShareGuide ? 'no-hide-descendants' : undefined}
              accessibilityLabel={translateText(sharing ? '공유 설정 안내 건너뛰기' : '알림 안내 닫기')}
              accessibilityRole="button"
              style={StyleSheet.absoluteFill}
              disabled={compact}
              onPress={props.onDismiss}
            />
          ) : null}
          <View
            accessibilityViewIsModal
            onAccessibilityEscape={props.onDismiss}
            style={[
              styles.sheet,
              nativeNotificationSheet ? styles.nativeSheet : null,
              sharing ? styles.shareSheet : null,
              compact ? styles.compactSheet : null,
              {
                width: nativeNotificationSheet ? '100%' : sheetWidth,
                maxHeight: height - insets.top - (sharing ? insets.bottom + 24 : 12),
              },
            ]}
          >
            <ScrollView
              bounces={false}
              scrollEnabled={!compact}
              testID="notification-education-scroll"
              onContentSizeChange={
                !sharing ? (_width, contentHeight) => recordHeight(contentHeight) : undefined
              }
              contentContainerStyle={contentStyle}
            >
              {renderContent()}
            </ScrollView>
          </View>
          {compact ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText('공유 설정 닫기')}
              onPress={props.onDismiss}
              style={[styles.close, { top: insets.top }]}
            >
              <Text style={styles.closeText}>×</Text>
            </Pressable>
          ) : null}
        </View>
      </EducationModal>
    </>
  );
}
const styles = StyleSheet.create({
  overlay: {
    flex: 1,
    justifyContent: 'flex-end',
    alignItems: 'center',
    backgroundColor: 'rgba(0,0,0,0.42)',
  },
  centered: { justifyContent: 'center' },
  nativeOverlay: { justifyContent: 'flex-start', backgroundColor: tokens.color.canvas },
  nativeSheet: { flex: 1 },
  measurement: { position: 'absolute', left: 0, top: 0, opacity: 0 },
  sheet: {
    backgroundColor: tokens.color.canvas,
    borderTopLeftRadius: 30,
    borderTopRightRadius: 30,
    overflow: 'hidden',
  },
  shareSheet: { borderRadius: 24 },
  content: { alignItems: 'center', paddingTop: 12, paddingHorizontal: 24, gap: 16 },
  nativeNotificationContent: { paddingTop: 40 },
  compactSheet: { backgroundColor: tokens.color.canvas, borderRadius: 16 },
  compactContent: { paddingTop: 0, paddingBottom: 0, paddingHorizontal: 0, gap: 0 },
  hidden: { display: 'none' },
  close: {
    position: 'absolute',
    right: 12,
    minHeight: 44,
    minWidth: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  closeText: { fontSize: 30, lineHeight: 36, color: colors.textSecondary },
  shareContent: { paddingTop: 24, paddingBottom: 16 },
  headingBlock: { width: '100%', gap: 8 },
  heading: { fontSize: 26, lineHeight: 33, fontWeight: '700', color: colors.textPrimary },
  shareHeading: { fontSize: 24, lineHeight: 32 },
  description: { fontSize: 14, lineHeight: 21, color: colors.textSecondary },
  shareVideo: {
    width: '100%',
    height: 350,
    borderRadius: 16,
    overflow: 'hidden',
    backgroundColor: tokens.color.canvas,
  },
  preview: {
    width: '100%',
    minHeight: 210,
    padding: 16,
    gap: 16,
    justifyContent: 'center',
    borderRadius: 24,
    overflow: 'hidden',
    backgroundColor: tokens.color.surface,
  },
  previewLabel: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tokens.color.primary },
  notificationVideo: {
    width: '100%',
    aspectRatio: 1206 / 274,
    borderRadius: 12,
    overflow: 'hidden',
  },
  previewCaption: { fontSize: 12, lineHeight: 18, color: colors.textSecondary },
  hint: { fontSize: 12, lineHeight: 18, color: colors.textSecondary, textAlign: 'center' },
  status: { fontSize: 14, lineHeight: 21, color: colors.textPrimary, width: '100%' },
  actions: { width: '100%', gap: 8 },
  later: {
    minHeight: 44,
    minWidth: 44,
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 12,
  },
  laterText: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: colors.textSecondary },
});
