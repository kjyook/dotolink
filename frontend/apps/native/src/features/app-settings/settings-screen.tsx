import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  AppState,
  BackHandler,
  findNodeHandle,
  InteractionManager,
  Pressable,
  ScrollView,
  StyleSheet,
  useWindowDimensions,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Button, Surface, Text } from '../../components/ui';
import { FeatureHeader } from '../../components/layout/feature-header';
import { DpIcon } from '../../components/ui/dp-icon';
import { myRoomColors } from '../../components/ui/my-room-colors';
import {
  createPermissionSettingsController,
  type PermissionSettingsPort,
} from './permission-settings-controller';
import { translateText } from '../../components/ui/localization';
interface ExtractionNotificationPort {
  readonly status:
    | 'unavailable'
    | 'signed-out'
    | 'not-determined'
    | 'denied'
    | 'registering'
    | 'enabled'
    | 'error';
  readonly syncPending?: boolean;
  readonly enable: () => void;
  readonly disable: () => void;
}
export interface NativeAppSettingsScreenProps {
  readonly navigation?: PageNavigation;
  readonly extraction: ExtractionNotificationPort;
  readonly shareReadiness?: ReactNode;
  readonly permissions: PermissionSettingsPort;
  readonly onClose: () => void;
  readonly initialSection?: 'location';
  /** Optional section composed by App after the location rows (e.g. the pet on/off switch). */
  readonly extraSection?: ReactNode;
}
const pushLabels = {
  checking: '확인 중',
  authorized: '허용됨',
  provisional: '임시 허용',
  denied: '허용 안 됨',
  'not-determined': '아직 선택하지 않음',
  unavailable: '이 기기에서 지원하지 않음',
  error: '확인 실패',
};
const locationLabels = {
  checking: '확인 중',
  granted: '허용됨',
  requestable: '아직 허용하지 않음',
  'denied-settings-required': '허용 안 됨',
  'restricted-settings-required': '사용 제한됨',
  'services-disabled': '기기의 위치 서비스 꺼짐',
  'service-unavailable': '확인할 수 없음',
  indeterminate: '확인할 수 없음',
  error: '확인 실패',
};
export function NativeAppSettingsScreen({
  extraction,
  shareReadiness,
  permissions,
  onClose,
  navigation,
  initialSection,
  extraSection,
}: NativeAppSettingsScreenProps) {
  const back = usePageBack(navigation, { onBack: onClose });
  const [controller] = useState(() => createPermissionSettingsController(permissions));
  const os = useSyncExternalStore(
    controller.subscribe,
    controller.getSnapshot,
    controller.getSnapshot,
  );
  const insets = useSafeAreaInsets();
  const { fontScale } = useWindowDimensions();
  const title = useRef<View>(null);
  const locationHeading = useRef<View>(null);
  const scroll = useRef<ScrollView>(null);
  const locationOffset = useRef(0);
  const roomy = fontScale > 1.3;
  useEffect(() => {
    controller.setForeground(AppState.currentState === 'active');
    const subscription = AppState.addEventListener('change', (state) =>
      controller.setForeground(state === 'active'),
    );
    const focus = InteractionManager.runAfterInteractions(() => {
      if (AppState.currentState !== 'active') return;
      if (initialSection === 'location')
        scroll.current?.scrollTo?.({ y: locationOffset.current, animated: false });
      const handle = findNodeHandle(
        initialSection === 'location' ? locationHeading.current : title.current,
      );
      if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
    });
    return () => {
      focus.cancel();
      subscription.remove();
      controller.dispose();
    };
  }, [controller, initialSection]);
  useEffect(() => {
    if (navigation) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onClose();
      return true;
    });
    return () => subscription.remove();
  }, [navigation, onClose]);
  const extractionBusy = extraction.status === 'registering';
  const extractionUnavailable =
    extraction.status === 'unavailable' || extraction.status === 'signed-out';
  const pushAllowed = os.push === 'authorized' || os.push === 'provisional';
  const canConnect =
    !extractionUnavailable &&
    !(extraction.status === 'enabled' && pushAllowed) &&
    (pushAllowed || os.push === 'not-determined');
  const extractionCopy =
    extraction.status === 'unavailable'
      ? '이 기기 또는 현재 앱에서 추출 알림을 지원하지 않아요.'
      : extraction.status === 'signed-out'
        ? '로그인하면 추출 알림을 설정할 수 있어요.'
        : os.push === 'denied'
          ? '기기 설정에서 알림을 허용해 주세요.'
          : extractionBusy
            ? '알림 연결을 확인하고 있어요.'
            : extraction.status === 'error' && pushAllowed
              ? '기기 알림 권한은 허용됐어요. 알림 연결을 완료하지 못했어요.'
              : extraction.status === 'error'
                ? '알림 연결을 완료하지 못했어요. 연결 상태를 확인하고 다시 시도해 주세요.'
                : extraction.status === 'enabled' && pushAllowed
                  ? extraction.syncPending
                    ? '알림은 허용돼 있어요. 기기 연결을 다시 확인하고 있어요.'
                    : '앱을 닫아도 진행과 완료 소식을 받아요.'
                  : '알림을 연결하면 앱을 닫아도 진행과 완료 소식을 받을 수 있어요.';
  const settingsBusy = os.settingsBusy;
  const locationUnknown = ['error', 'indeterminate', 'service-unavailable'].includes(os.location);
  const locationActionLabel = permissions.requestLocationPermission
    ? os.location === 'requestable' ? '위치 권한 허용하기'
      : locationUnknown ? '위치 권한 다시 확인' : '위치 권한 · 기기 설정에서 변경'
    : '위치 권한 · 기기 설정에서 확인';
  return (
    <Surface variant="canvas" style={styles.root} testID="native-app-settings">
      <FeatureHeader
        title="알림 및 권한 설정"
        appearance="my-room"
        leading={
          <Pressable
            onPress={back}
            accessibilityRole="button"
            accessibilityLabel={translateText('이전 화면으로')}
            style={styles.back}
          >
            <DpIcon name="back" />
          </Pressable>
        }
      />
      <ScrollView
        ref={scroll}
        contentContainerStyle={[styles.content, { paddingBottom: 20 + insets.bottom }]}
      >
        <View
          ref={title}
          accessible
          accessibilityRole="header"
          accessibilityLabel={translateText('내게 맞게, 편안하게')}
        >
          <Text style={styles.heading}>내게 맞게, 편안하게</Text>
        </View>
        <Text style={styles.intro}>알림과 위치 사용을 한곳에서 관리해요.</Text>
        {shareReadiness}
        <Surface style={styles.card}>
          <View style={[styles.row, roomy && styles.stacked]}>
            <DpIcon name="bell" size={20} />
            <Text style={styles.label}>추출 진행·완료 알림</Text>
          </View>
          <Text style={styles.copy}>
            {extractionCopy}
            {'\n'}푸시 알림 없이도 추출 결과는 앱에서 확인할 수 있어요.
          </Text>
          {canConnect && (
            <Button
              label={
                extractionBusy
                  ? '알림 연결 확인 중'
                  : extraction.status === 'error'
                    ? '알림 연결 다시 시도'
                    : '알림 연결하기'
              }
              disabled={extractionBusy}
              onPress={extraction.enable}
            />
          )}
          <View style={styles.divider} />
          <View style={[styles.row, roomy && styles.stacked]}>
            <Text style={[styles.copy, { flex: 1, color: myRoomColors.ink }]}>푸시 알림 권한</Text>
            <Text style={styles.status} testID="settings-os-push-state">
              {pushLabels[os.push]}
            </Text>
          </View>
          <SettingsLink
            label="기기 설정에서 변경"
            disabled={settingsBusy}
            busy={settingsBusy}
            onPress={controller.openPushSettings}
          />
          {os.push === 'error' && (
            <Button label="권한 상태 다시 확인" variant="secondary" onPress={controller.refresh} />
          )}
        </Surface>
        <Surface
          style={styles.card}
          onLayout={(event) => {
            locationOffset.current = event.nativeEvent.layout.y;
            if (initialSection === 'location')
              scroll.current?.scrollTo?.({ y: locationOffset.current, animated: false });
          }}
        >
          <View
            ref={locationHeading}
            accessible
            accessibilityLabel={translateText('알림 및 권한, 위치 권한')}
            style={[styles.row, roomy && styles.stacked]}
          >
            <DpIcon name="location" size={20} />
            <Text style={styles.label}>위치 권한</Text>
          </View>
          <Text style={styles.copy}>
            내 위치 보기, 도보 길찾기와 방문 도장에 사용해요.{'\n'}위치 권한은 기기 설정에서 변경할
            수 있어요.
          </Text>
          <View style={styles.divider} />
          <View style={[styles.row, roomy && styles.stacked]}>
            <Text style={[styles.copy, { flex: 1, color: myRoomColors.ink }]}>기기 위치 권한</Text>
            <Text style={styles.status} testID="settings-os-location-state">
              {locationLabels[os.location]}
            </Text>
          </View>
          {os.location === 'services-disabled' && (
            <Text style={styles.copy}>
              기기 설정의 개인정보 보호 및 보안 → 위치 서비스에서 전체 위치 서비스를 켜 주세요. 앱
              설정만으로는 전체 위치 서비스를 켤 수 없어요.
            </Text>
          )}
          {os.location === 'restricted-settings-required' && (
            <Text style={styles.copy}>
              스크린 타임이나 기기 관리 설정에서 위치 사용이 제한될 수 있어요. 앱 설정에서 변경할 수
              없다면 해당 제한을 확인해 주세요.
            </Text>
          )}
          <SettingsLink
            label={locationActionLabel}
            disabled={settingsBusy || os.location === 'checking'}
            busy={settingsBusy}
            onPress={controller.openLocationSettings}
          />
          {locationUnknown && !permissions.requestLocationPermission && (
            <Button label="권한 상태 다시 확인" variant="secondary" onPress={controller.refresh} />
          )}
        </Surface>
        {os.locationActionError && (
          <Text accessibilityLiveRegion="polite" style={styles.copy}>
            위치 권한을 확인하거나 요청하지 못했어요. 위치 권한 버튼으로 다시 시도해 주세요.
          </Text>
        )}
        {os.settingsError && (
          <Text accessibilityLiveRegion="polite" style={styles.copy}>
            기기 설정을 열지 못했어요. 설정 열기 버튼으로 다시 시도해 주세요.
          </Text>
        )}
        <View style={styles.footnoteRow}>
          <DpIcon name="shield" size={16} />
          <Text style={styles.footnote}>
            기기에서 허용한 위치 권한을 따라요.{'\n'}이 화면에서는 현재 위치를 가져오지 않아요.
          </Text>
        </View>
        {extraSection}
      </ScrollView>
    </Surface>
  );
}
function SettingsLink({
  label,
  disabled,
  busy,
  onPress,
}: {
  label: string;
  disabled: boolean;
  busy?: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      accessibilityState={{ disabled, busy }}
      disabled={disabled}
      onPress={onPress}
      style={[styles.settingsLink, disabled && { opacity: 0.5 }]}
    >
      <Text style={[styles.copy, { flex: 1 }]}>{label}</Text>
      <DpIcon name="external" size={16} />
    </Pressable>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: myRoomColors.paper },
  content: { paddingHorizontal: 24, paddingTop: 24, gap: 16 },
  heading: { fontSize: 24, lineHeight: 34, fontWeight: '700', color: myRoomColors.ink },
  intro: {
    marginTop: -8,
    marginBottom: 8,
    fontSize: 14,
    lineHeight: 20,
    color: myRoomColors.muted,
  },
  card: {
    backgroundColor: myRoomColors.paper,
    borderWidth: 1,
    borderColor: myRoomColors.line,
    padding: 20,
    borderRadius: 20,
    gap: 12,
  },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  stacked: { flexDirection: 'column', alignItems: 'flex-start' },
  label: {
    flex: 1,
    flexShrink: 1,
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    color: myRoomColors.ink,
    letterSpacing: -0.35,
  },
  status: {
    flexShrink: 1,
    fontSize: 12,
    lineHeight: 18,
    color: myRoomColors.primary,
    backgroundColor: myRoomColors.primarySoft,
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 8,
  },
  copy: { fontSize: 13, lineHeight: 20, color: myRoomColors.muted, letterSpacing: -0.35 },
  footnote: { flex: 1, fontSize: 12, lineHeight: 18, color: myRoomColors.muted },
  footnoteRow: { flexDirection: 'row', alignItems: 'flex-start', gap: 8, marginTop: 8 },
  divider: { height: 1, backgroundColor: myRoomColors.line },
  settingsLink: { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 8 },
  back: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
});
