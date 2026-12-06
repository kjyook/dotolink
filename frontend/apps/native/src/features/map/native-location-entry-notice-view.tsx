import { useEffect, useRef, type RefObject } from 'react';
import {
  AppState,
  BackHandler,
  Modal,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { useMapModalPresentation } from './use-map-modal-presentation';
import { deferSheetFocus } from './defer-sheet-focus';
import type { NativeLocationEntryNoticeSnapshot } from './native-location-entry-notice';
import { translateText } from '../../components/ui/localization';

export function nativeLocationEntryNoticeCopy(snapshot: NativeLocationEntryNoticeSnapshot) {
  if (snapshot.kind === 'app-off')
    return {
      title: '앱에서 위치 사용이 꺼져 있어요',
      message:
        '내 위치와 도보 길찾기를 사용하려면 알림 및 권한에서 위치 사용을 켜 주세요.\n' +
        (['denied-settings-required', 'restricted-settings-required', 'services-disabled'].includes(
          snapshot.permission,
        )
          ? '기기의 위치 사용도 허용되지 않아 기기 설정을 함께 확인해야 해요.\n'
          : '') +
        '저장한 장소와 지도는 계속 볼 수 있어요.',
      action: '알림 및 권한 열기',
    };
  if (snapshot.kind === 'denied')
    return {
      title: '위치 권한이 꺼져 있어요',
      message:
        '내 위치를 보고 싶다면 기기 설정에서 위치 권한을 허용해 주세요.\n저장한 장소와 지도는 계속 볼 수 있어요.',
      action: '기기 설정 열기',
    };
  if (snapshot.kind === 'restricted')
    return {
      title: '위치 사용이 제한돼 있어요',
      message:
        '스크린 타임이나 기기 관리 설정에서 제한될 수 있어요. 앱 설정에서 변경할 수 없다면 해당 제한을 확인해 주세요.\n지도와 저장한 장소는 계속 볼 수 있어요.',
      action: '기기 설정 확인',
    };
  if (snapshot.kind === 'services-disabled')
    return {
      title: '기기의 위치 서비스가 꺼져 있어요',
      message:
        '설정 → 개인정보 보호 및 보안 → 위치 서비스에서 전체 위치 서비스를 켜 주세요.\n앱 설정만으로는 켤 수 없어요. 지도와 저장한 장소는 계속 볼 수 있어요.',
      action: '앱 설정 확인',
    };
  return null;
}
export function NativeLocationEntryNoticeView({
  snapshot,
  active,
  onDismiss,
  onPrimaryAction,
  onManualSettings,
  onReadRetry,
  returnFocusRef,
  onPresentationBusyChange,
}: {
  readonly snapshot: NativeLocationEntryNoticeSnapshot;
  readonly onPresentationBusyChange?: (busy: boolean) => void;
  readonly active: boolean;
  readonly onDismiss: () => void;
  readonly onPrimaryAction: () => void;
  readonly onManualSettings: () => void;
  readonly onReadRetry: () => void;
  readonly returnFocusRef?: RefObject<View | null>;
}) {
  const copy = active ? nativeLocationEntryNoticeCopy(snapshot) : null;
  const open = copy !== null;
  const presentation = useMapModalPresentation(open, onPresentationBusyChange);
  const current = useRef({ active, open });
  current.current = { active, open };
  const title = useRef<View>(null);
  const wasOpen = useRef(false);
  const cancelFocus = useRef<(() => void) | null>(null);
  const { height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  useEffect(() => {
    cancelFocus.current?.();
    if (wasOpen.current && !open && active)
      cancelFocus.current = deferSheetFocus(() =>
        current.current.active && AppState.currentState === 'active'
          ? (returnFocusRef?.current ?? null)
          : null,
      );
    wasOpen.current = open;
  }, [active, open, returnFocusRef]);
  useEffect(() => {
    if (!open) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onDismiss();
      return true;
    });
    return () => subscription.remove();
  }, [open, onDismiss]);
  useEffect(() => () => cancelFocus.current?.(), []);
  const unavailable =
    active &&
    snapshot.observed &&
    copy === null &&
    (snapshot.permission === 'indeterminate' || snapshot.permission === 'service-unavailable');
  return (
    <>
      {unavailable && (
        <View style={[styles.notice, { bottom: insets.bottom + 88 }]} testID="map-location-unknown">
          <Text style={styles.message}>위치 권한 상태를 확인하지 못했어요.</Text>
          <View style={[styles.actions, fontScale > 1.3 && styles.stacked]}>
            <Pressable
              accessibilityRole="button"
              disabled={snapshot.settingsBusy}
              onPress={onManualSettings}
              style={styles.secondary}
            >
              <Text style={styles.secondaryLabel}>기기 설정 확인</Text>
            </Pressable>
            <Pressable
              accessibilityRole="button"
              disabled={snapshot.settingsBusy}
              onPress={onReadRetry}
              style={styles.secondary}
            >
              <Text style={styles.secondaryLabel}>다시 확인</Text>
            </Pressable>
          </View>
          {snapshot.settingsError && (
            <Text accessibilityLiveRegion="polite" style={styles.message}>
              기기 설정을 열지 못했어요. 다시 시도해 주세요.
            </Text>
          )}
        </View>
      )}
      <Modal
        visible={open}
        transparent
        animationType="none"
        onRequestClose={onDismiss}
        onDismiss={presentation.onDismiss}
        onShow={() => {
          presentation.onShow();
          cancelFocus.current?.();
          if (current.current.active && current.current.open)
            cancelFocus.current = deferSheetFocus(() =>
              current.current.active && current.current.open && AppState.currentState === 'active'
                ? title.current
                : null,
            );
        }}
      >
        {copy !== null && (
          <View style={styles.modal} testID="map-location-entry-notice">
            <Pressable
              accessible={false}
              onPress={onDismiss}
              style={styles.scrim}
              testID="map-location-notice-backdrop"
            />
            <ScrollView
              accessibilityViewIsModal
              style={[styles.sheet, { maxHeight: height * 0.9 }]}
              contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}
            >
              <View
                ref={title}
                accessible
                focusable
                accessibilityRole="header"
                accessibilityLabel={translateText(copy.title)}
              >
                <Text style={styles.title}>{copy.title}</Text>
              </View>
              <Text style={styles.message}>{copy.message}</Text>
              {snapshot.settingsError && (
                <Text accessibilityLiveRegion="polite" style={styles.message}>
                  설정을 열지 못했어요. 아래 버튼으로 다시 시도해 주세요.
                </Text>
              )}
              <Pressable
                accessibilityRole="button"
                disabled={snapshot.settingsBusy}
                accessibilityState={{
                  disabled: snapshot.settingsBusy,
                  busy: snapshot.settingsBusy,
                }}
                onPress={onPrimaryAction}
                style={styles.primary}
              >
                <Text style={styles.primaryLabel}>{copy.action}</Text>
              </Pressable>
              <Pressable accessibilityRole="button" onPress={onDismiss} style={styles.secondary}>
                <Text style={styles.secondaryLabel}>지도 계속 보기</Text>
              </Pressable>
            </ScrollView>
          </View>
        )}
      </Modal>
    </>
  );
}
const styles = StyleSheet.create({
  modal: { flex: 1, justifyContent: 'flex-end' },
  scrim: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
    backgroundColor: 'rgba(30,27,24,0.18)',
  },
  sheet: {
    flexGrow: 0,
    backgroundColor: tokens.page,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
  },
  content: { padding: 24, gap: 12 },
  title: { color: tokens.textPrimary, fontSize: 22, lineHeight: 34, fontWeight: '700' },
  message: { color: tokens.textSecondary, fontSize: 14, lineHeight: 22 },
  primary: {
    minHeight: 52,
    borderRadius: 999,
    paddingHorizontal: 24,
    paddingVertical: 14,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: tokens.cta,
  },
  primaryLabel: { color: tokens.onCta, fontSize: 16, lineHeight: 24 },
  secondary: {
    minHeight: 44,
    paddingHorizontal: 12,
    paddingVertical: 10,
    alignItems: 'center',
    justifyContent: 'center',
  },
  secondaryLabel: { color: tokens.brand, fontSize: 16, lineHeight: 24 },
  notice: {
    position: 'absolute',
    left: 20,
    right: 20,
    padding: 16,
    borderRadius: 20,
    backgroundColor: tokens.surface,
    borderWidth: 1,
    borderColor: tokens.borderSubtle,
  },
  actions: { flexDirection: 'row', flexWrap: 'wrap' },
  stacked: { flexDirection: 'column' },
});
