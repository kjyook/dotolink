import { useEffect, useRef, type Ref } from 'react';
import {
  AccessibilityInfo,
  BackHandler,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { MapControlIcon } from './map-control-icon';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import { Button, Text } from '../../components/ui';
import { floatingActionShadow } from '../../components/ui/floating-action-shadow';
import { useMapModalPresentation } from './use-map-modal-presentation';
import { deferSheetFocus } from './defer-sheet-focus';
import type {
  NativeUserLocationPhase,
  NativeUserLocationSnapshot,
} from './native-user-location-session';
import { translateText } from '../../components/ui/localization';

export function selectNativeUserLocationSolicitation(phase: NativeUserLocationPhase) {
  if (
    phase === 'entry-solicitation-visible' ||
    phase === 'rationale-save-failed' ||
    phase === 'acknowledgment-saving'
  ) {
    return {
      title: '지도에서 내 위치 보기',
      message: '지도를 보는 동안 내 위치를 다람쥐로 표시해요.\n위치는 저장하거나 전송하지 않아요.',
      actionLabel: '위치 사용하기',
      dismissLabel: '지도 계속 보기',
    };
  }
  if (phase === 'denied-settings-required' || phase === 'restricted-settings-required') {
    return {
      title: '위치 권한이 꺼져 있어요',
      message:
        '내 위치를 보고 싶다면 설정에서 허용해 주세요.\n저장한 장소와 지도는 계속 볼 수 있어요.',
      actionLabel: '설정 열기',
      dismissLabel: '지도 계속 보기',
    };
  }
  if (phase === 'denied-requestable') {
    return {
      title: '위치를 표시하지 않았어요',
      message: '저장한 장소와 지도는 계속 볼 수 있어요.\n내 위치 버튼으로 다시 선택할 수 있어요.',
      actionLabel: null,
      dismissLabel: '지도 계속 보기',
    };
  }
  return null;
}

export function nativeUserLocationStatusLabel(phase: NativeUserLocationPhase): string {
  if (phase === 'rationale-save-failed')
    return '안내 확인을 저장하지 못했어요. 위치 사용하기를 다시 눌러 주세요.';
  if (phase === 'granted-waiting-fix' || phase === 'requesting') return '';
  if (phase === 'visible') return '현재 위치를 확인했어요.';
  if (phase === 'service-unavailable')
    return '현재 위치를 확인할 수 없지만 지도와 찜한 장소는 계속 사용할 수 있어요.';
  return '';
}

function focus(target: () => View | null): () => void {
  if (Platform.OS === 'web') {
    const frame = requestAnimationFrame(() => target()?.focus());
    return () => cancelAnimationFrame(frame);
  }
  return deferSheetFocus(target);
}

export function NativeUserLocationPresentation({
  snapshot,
  onDismiss,
  onPrimaryAction,
  onLocationControl,
  controlRef,
  active = true,
  bottomInset = 0,
  controlBottomOffset = 0,
  ControlPosition,
  onCoveredChange,
  onPresentationBusyChange,
}: {
  readonly snapshot: NativeUserLocationSnapshot;
  readonly onDismiss: () => void;
  readonly onPrimaryAction: () => void;
  readonly onLocationControl?: () => void;
  readonly controlRef?: Ref<View>;
  readonly active?: boolean;
  readonly onCoveredChange?: (covered: boolean) => void;
  readonly onPresentationBusyChange?: (busy: boolean) => void;
  readonly bottomInset?: number;
  readonly controlBottomOffset?: number;
  readonly ControlPosition?: import('../../components/layout/map-sheet-presentation').NativeMapControlPosition;
}) {
  const solicitation = active ? selectNativeUserLocationSolicitation(snapshot.phase) : null;
  const title = useRef<View>(null);
  const trigger = useRef<View>(null);
  const wasOpen = useRef(false);
  const cancelFocus = useRef<(() => void) | null>(null);
  const { height } = useWindowDimensions();
  const statusLabel = nativeUserLocationStatusLabel(snapshot.phase);
  const open = solicitation !== null;
  const presentation = useMapModalPresentation(open, onPresentationBusyChange);
  useEffect(() => {
    onCoveredChange?.(open);
    return () => onCoveredChange?.(false);
  }, [open, onCoveredChange]);
  const settingsRequired =
    snapshot.phase === 'denied-settings-required' ||
    snapshot.phase === 'restricted-settings-required';
  useEffect(() => {
    if (!open) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onDismiss();
      return true;
    });
    return () => subscription.remove();
  }, [onDismiss, open]);
  useEffect(() => {
    if (!active || (wasOpen.current && !open)) {
      cancelFocus.current?.();
      if (active) cancelFocus.current = focus(() => trigger.current);
    }
    wasOpen.current = open;
  }, [active, open]);
  useEffect(() => () => cancelFocus.current?.(), []);
  useEffect(() => {
    if (active && statusLabel) AccessibilityInfo.announceForAccessibility(translateText(statusLabel));
  }, [active, statusLabel]);
  const control =
    active && onLocationControl !== undefined ? (
      <Pressable
        ref={(node) => {
          trigger.current = node;
          if (typeof controlRef === 'function') controlRef(node);
          else if (controlRef) controlRef.current = node;
        }}
        accessibilityRole="button"
        accessibilityLabel={translateText('내 위치로 이동')}
        accessibilityState={{ disabled: snapshot.phase === 'requesting' }}
        disabled={snapshot.phase === 'requesting'}
        onPress={onLocationControl}
        style={[styles.control, { bottom: 12 + (ControlPosition ? 0 : controlBottomOffset) }]}
        testID="map-home-location-control"
      >
        <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          <MapControlIcon name="crosshair" />
        </View>
      </Pressable>
    ) : null;
  return (
    <>
      {control && ControlPosition ? <ControlPosition>{control}</ControlPosition> : control}
      <Modal
        visible={open}
        transparent
        animationType="none"
        onRequestClose={onDismiss}
        onDismiss={presentation.onDismiss}
        onShow={() => {
          presentation.onShow();
          cancelFocus.current?.();
          cancelFocus.current = focus(() => title.current);
        }}
      >
        {solicitation === null ? null : (
          <View style={styles.modal} testID="user-location-solicitation">
            <Pressable
              accessible={false}
              onPress={onDismiss}
              style={styles.scrim}
              testID="user-location-backdrop"
            />
            <ScrollView
              accessibilityViewIsModal
              style={[styles.sheet, { maxHeight: height * 0.9 }]}
              contentContainerStyle={[styles.sheetContent, { paddingBottom: 24 + bottomInset }]}
            >
              <View
                ref={title}
                accessible
                focusable
                accessibilityRole="header"
                accessibilityLabel={translateText(solicitation.title)}
              >
                <Text style={styles.title}>{solicitation.title}</Text>
              </View>
              <Text style={styles.message}>{solicitation.message}</Text>
              {settingsRequired ? (
                <Pressable accessibilityRole="button" onPress={onDismiss} style={styles.secondary}>
                  <Text style={styles.secondaryLabel}>{solicitation.dismissLabel}</Text>
                </Pressable>
              ) : null}
              {solicitation.actionLabel === null ? null : settingsRequired ? (
                <Pressable
                  accessibilityRole="button"
                  onPress={onPrimaryAction}
                  style={({ pressed }) => [
                    styles.secondary,
                    pressed && styles.pressed,
                  ]}
                >
                  <Text style={styles.settingsLabel}>
                    {solicitation.actionLabel}
                  </Text>
                </Pressable>
              ) : (
                <Button
                  label={solicitation.actionLabel}
                  disabled={snapshot.phase === 'acknowledgment-saving'}
                  onPress={onPrimaryAction}
                />
              )}
              {settingsRequired ? null : (
                <Pressable accessibilityRole="button" onPress={onDismiss} style={styles.secondary}>
                  <Text style={styles.secondaryLabel}>{solicitation.dismissLabel}</Text>
                </Pressable>
              )}
            </ScrollView>
          </View>
        )}
      </Modal>
      {active && statusLabel ? (
        <Text
          accessible
          accessibilityLabel={translateText(statusLabel)}
          accessibilityLiveRegion="polite"
          style={styles.status}
          testID="user-location-status"
        >
          {statusLabel}
        </Text>
      ) : null}
    </>
  );
}

const styles = StyleSheet.create({
  control: {
    position: 'absolute',
    right: 20,
    bottom: 12,
    width: 48,
    height: 48,
    borderRadius: 24,
    backgroundColor: tokens.surface,
    alignItems: 'center',
    justifyContent: 'center',
    ...floatingActionShadow,
  },
  modal: { flex: 1, justifyContent: 'flex-end' },
  scrim: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: 0,
    left: 0,
    backgroundColor: 'rgba(30,27,24,0.18)',
  },
  sheet: {
    flexGrow: 0,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    backgroundColor: tokens.page,
  },
  sheetContent: { padding: 24, gap: 12 },
  title: { fontSize: 22, lineHeight: 34, fontWeight: '700', color: tokens.textPrimary },
  message: { fontSize: 14, lineHeight: 22, color: tokens.textSecondary },
  pressed: { opacity: 0.9 },
  secondary: {
    minHeight: 44,
    paddingVertical: 10,
    paddingHorizontal: 24,
    alignItems: 'center',
    justifyContent: 'center',
  },
  secondaryLabel: { fontSize: 16, lineHeight: 24, color: tokens.brand },
  settingsLabel: { fontSize: 16, lineHeight: 24, color: tokens.textPrimary },
  status: {
    color: 'transparent',
    fontSize: 1,
    height: 1,
    left: 0,
    lineHeight: 1,
    overflow: 'hidden',
    position: 'absolute',
    top: 0,
    width: 1,
  },
});
