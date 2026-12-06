import { useEffect, useRef } from 'react';
import {
  AccessibilityInfo,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  findNodeHandle,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import type { SavedPlaceWalkingRouteState } from '@pinpop/shared/saved-place-walking-route';

import { Text } from '../../components/ui';
import { deferSheetFocus } from './defer-sheet-focus';
import { getNativeSavedPlaceWalkingRoutePanelMaxHeight } from './saved-place-walking-route-layout';
import type { NativeSavedPlaceWalkingRouteSnapshot } from './saved-place-walking-route-runtime';
import { displayLocale, translateText } from '../../components/ui/localization';

export interface NativeSavedPlaceWalkingRoutePanelLayout {
  readonly generation: number;
  readonly phase: SavedPlaceWalkingRouteState['phase'];
  readonly height: number;
}

export function formatNativeWalkingRouteDistance(meters: number): string {
  if (meters < 1_000) return `${meters.toLocaleString(displayLocale())}m`;
  return `${(meters / 1_000).toLocaleString(displayLocale(), { maximumFractionDigits: 1 })}km`;
}

export function formatNativeWalkingRouteDuration(seconds: number): string {
  if (seconds === 0) return '약 0분';
  const minutes = Math.max(1, Math.round(seconds / 60));
  if (minutes < 60) return `약 ${minutes.toLocaleString(displayLocale())}분`;
  const hours = Math.floor(minutes / 60);
  const remainder = minutes % 60;
  return remainder === 0 ? `약 ${hours}시간` : `약 ${hours}시간 ${remainder}분`;
}

export function nativeWalkingRouteFailureMessage(route: SavedPlaceWalkingRouteState): string {
  if (route.phase === 'UNAVAILABLE') {
    return '현재 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.';
  }
  if (route.failure?.kind === 'LOCAL') {
    switch (route.failure.reason) {
      case 'PERMISSION_DENIED':
        return '현재 위치 권한이 필요해요. 기기 설정을 확인한 뒤 다시 시도해 주세요.';
      case 'POSITION_UNAVAILABLE':
        return '현재 위치를 확인하지 못했어요. 위치 서비스를 확인한 뒤 다시 시도해 주세요.';
      case 'ACQUISITION_DEADLINE':
        return '현재 위치 확인이 오래 걸리고 있어요. 준비되면 다시 시도해 주세요.';
      case 'REQUEST_DEADLINE':
        return '경로 계산이 오래 걸리고 있어요. 잠시 후 다시 시도해 주세요.';
      case 'NETWORK':
        return '네트워크 문제로 경로를 불러오지 못했어요.';
      case 'POSITION_INVALID':
      case 'INVALID_RESPONSE':
        return '경로 정보를 안전하게 확인하지 못했어요.';
    }
  }
  if (route.failure?.kind === 'PROVIDER') {
    switch (route.failure.code) {
      case 'WALKING_ROUTE_NO_PATH':
        return '현재 위치에서 이 장소까지 안내할 도보 경로를 찾지 못했어요.';
      case 'WALKING_ROUTE_NOT_FOUND':
        return '선택한 저장 장소를 찾지 못해 경로를 만들 수 없어요.';
      case 'WALKING_ROUTE_RATE_LIMITED':
        return '길찾기 요청이 많아요. 잠시 후 다시 시도해 주세요.';
      case 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED':
        return '현재 카카오맵 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.';
      case 'WALKING_ROUTE_TEMPORARILY_UNAVAILABLE':
        return '경로 제공자가 잠시 응답하지 않아요. 잠시 후 다시 시도해 주세요.';
      case 'WALKING_ROUTE_REQUEST_INVALID':
      case 'WALKING_ROUTE_INTERNAL_ERROR':
        return '도보 경로를 만들지 못했어요.';
    }
  }
  if (route.failure?.kind === 'RENDER') {
    return '경로를 지도에 표시하지 못했어요. 기존 지도와 저장 장소는 계속 볼 수 있습니다.';
  }
  return '인증을 다시 확인하고 있어요.';
}

export function nativeWalkingRouteAccessibilityLabel(route: SavedPlaceWalkingRouteState): string {
  if (route.phase === 'ACQUIRING') {
    return '현재 위치 확인 중. 도보 경로를 시작할 위치를 한 번 확인하고 있어요.';
  }
  if (route.phase === 'REQUESTING') {
    return '도보 경로 계산 중. 현재 위치에서 선택한 장소까지의 길을 찾고 있어요.';
  }
  if (route.phase === 'READY' && route.response !== null) {
    return [
      '도보 경로',
      formatNativeWalkingRouteDistance(route.response.route.distanceMeters),
      formatNativeWalkingRouteDuration(route.response.route.durationSeconds),
      route.response.route.attribution.displayText,
    ].join('. ');
  }
  return `도보 길찾기 안내. ${nativeWalkingRouteFailureMessage(route)}`;
}

/**
 * VoiceOver label을 표시 언어로 바꾼다. 준비된 경로의 label은 `nativeWalkingRouteAccessibilityLabel`과
 * 같은 조각을 `. `로 잇되, 서버가 준 출처 표기는 그대로 둔다.
 */
function displayedWalkingRouteLabel(route: SavedPlaceWalkingRouteState): string {
  if (route.phase === 'READY' && route.response !== null) {
    return [
      translateText('도보 경로'),
      formatNativeWalkingRouteDistance(route.response.route.distanceMeters),
      translateText(formatNativeWalkingRouteDuration(route.response.route.durationSeconds)),
      route.response.route.attribution.displayText,
    ].join('. ');
  }
  return translateText(nativeWalkingRouteAccessibilityLabel(route));
}

function WalkingRouteControl({
  label,
  primary = false,
  onPress,
}: {
  readonly label: string;
  readonly primary?: boolean;
  readonly onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      style={[styles.control, primary ? styles.primaryControl : styles.secondaryControl]}
      onPress={onPress}
    >
      <Text style={primary ? styles.primaryControlText : styles.secondaryControlText}>{label}</Text>
    </Pressable>
  );
}

function WalkingRouteDisclosure({
  storageFailed,
  onConfirm,
  onCancel,
}: {
  readonly storageFailed: boolean;
  readonly onConfirm: () => void;
  readonly onCancel: () => void;
}) {
  const insets = useSafeAreaInsets();
  const heading = useRef<View>(null);
  useEffect(() => {
    const handle = findNodeHandle(heading.current);
    if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
  }, []);

  return (
    <View
      accessibilityViewIsModal
      style={[
        styles.disclosureBackdrop,
        { paddingTop: insets.top + 16, paddingBottom: insets.bottom + 16 },
      ]}
      testID="native-walking-route-disclosure"
    >
      <ScrollView
        bounces={false}
        contentContainerStyle={styles.disclosureScroll}
        keyboardShouldPersistTaps="handled"
      >
        <View style={styles.disclosureCard}>
          <View ref={heading} accessible accessibilityRole="header">
            <Text textRole="title">현재 위치로 도보 길찾기</Text>
          </View>
          <Text color="contentSecondary" style={styles.disclosureParagraph} textRole="body">
            현재 위치와 선택한 장소 위치는 경로 계산을 위해 도토링크 서버와 카카오맵에
            전달됩니다.
          </Text>
          <Text color="contentSecondary" style={styles.disclosureParagraph} textRole="caption">
            원격 지도를 사용 중이면 경로에 맞춰 바뀐 화면 영역의 지도 타일 등 리소스 요청을 지도
            제공자가 받을 수 있습니다. 도토링크는 이 기능으로 현재 위치나 경로를 새로 저장하지 않으며,
            외부 제공자의 보관 정책은 해당 제공자 정책을 따릅니다.
          </Text>
          {storageFailed ? (
            <Text
              accessibilityLiveRegion="assertive"
              style={styles.disclosureError}
              textRole="caption"
            >
              안내 확인을 저장하지 못해 위치 권한을 요청하지 않았어요. 앱 저장 공간을 사용할 수
              있는지 확인한 뒤 다시 시도해 주세요.
            </Text>
          ) : null}
          <View style={styles.disclosureActions}>
            <WalkingRouteControl label="취소" onPress={onCancel} />
            <WalkingRouteControl label="확인하고 계속" primary onPress={onConfirm} />
          </View>
        </View>
      </ScrollView>
    </View>
  );
}

export function NativeSavedPlaceWalkingRoutePanel({
  snapshot,
  onConfirmDisclosure,
  onCancelDisclosure,
  onRetry,
  onClear,
  onLayoutHeight,
  mapViewportHeight = null,
}: {
  readonly snapshot: NativeSavedPlaceWalkingRouteSnapshot;
  readonly onConfirmDisclosure: () => void;
  readonly onCancelDisclosure: () => void;
  readonly onRetry: () => void;
  readonly onClear: () => void;
  readonly onLayoutHeight?: (layout: NativeSavedPlaceWalkingRoutePanelLayout) => void;
  readonly mapViewportHeight?: number | null;
}) {
  const insets = useSafeAreaInsets();
  const route = snapshot.route;
  const visible = route.phase !== 'IDLE';
  const busy = route.phase === 'ACQUIRING' || route.phase === 'REQUESTING';
  const status = useRef<View>(null);
  const statusFocusCleanup = useRef<(() => void) | null>(null);
  const statusFocusGeneration = useRef<number | null>(null);

  useEffect(() => {
    if (!visible || snapshot.disclosureOpen) {
      statusFocusCleanup.current?.();
      statusFocusCleanup.current = null;
      return;
    }
    if (statusFocusGeneration.current === route.generation) return;
    statusFocusGeneration.current = route.generation;
    statusFocusCleanup.current?.();
    statusFocusCleanup.current = deferSheetFocus(() => status.current);
  }, [route.generation, snapshot.disclosureOpen, visible]);
  useEffect(
    () => () => {
      statusFocusCleanup.current?.();
    },
    [],
  );

  return (
    <>
      {visible ? (
        <View
          key={`${route.generation}:${route.phase}`}
          onLayout={(event) =>
            onLayoutHeight?.({
              generation: route.generation,
              phase: route.phase,
              height: event.nativeEvent.layout.height,
            })
          }
          style={[
            styles.panel,
            {
              top: insets.top + 12,
              maxHeight: getNativeSavedPlaceWalkingRoutePanelMaxHeight(
                mapViewportHeight,
                insets.top,
              ),
            },
          ]}
          testID={`native-walking-route-${route.phase.toLowerCase()}`}
        >
          <ScrollView bounces={false} style={styles.panelDetails}>
            <View
              ref={status}
              accessible
              accessibilityLabel={displayedWalkingRouteLabel(route)}
              accessibilityLiveRegion="polite"
              accessibilityState={{ busy }}
            >
              {route.phase === 'ACQUIRING' ? (
                <>
                  <Text textRole="label">현재 위치 확인 중</Text>
                  <Text color="contentSecondary" style={styles.panelCopy} textRole="caption">
                    도보 경로를 시작할 위치를 한 번 확인하고 있어요.
                  </Text>
                </>
              ) : route.phase === 'REQUESTING' ? (
                <>
                  <Text textRole="label">도보 경로 계산 중</Text>
                  <Text color="contentSecondary" style={styles.panelCopy} textRole="caption">
                    현재 위치에서 선택한 장소까지의 길을 찾고 있어요.
                  </Text>
                </>
              ) : route.phase === 'READY' && route.response !== null ? (
                <>
                  <Text textRole="label">도보 경로</Text>
                  <Text style={styles.panelCopy} textRole="body">
                    {formatNativeWalkingRouteDistance(route.response.route.distanceMeters)} ·{' '}
                    {formatNativeWalkingRouteDuration(route.response.route.durationSeconds)}
                  </Text>
                  <Text color="contentSecondary" style={styles.panelCopy} textRole="caption" translate={false}>
                    {route.response.route.attribution.displayText}
                  </Text>
                </>
              ) : (
                <>
                  <Text textRole="label">도보 길찾기 안내</Text>
                  <Text color="contentSecondary" style={styles.panelCopy} textRole="caption">
                    {nativeWalkingRouteFailureMessage(route)}
                  </Text>
                </>
              )}
            </View>
          </ScrollView>
          <View style={styles.panelActions}>
            {route.canRetry ? (
              <WalkingRouteControl label="다시 시도" primary onPress={onRetry} />
            ) : null}
            <WalkingRouteControl label="길찾기 종료" onPress={onClear} />
          </View>
        </View>
      ) : null}
      {snapshot.disclosureOpen ? (
        <WalkingRouteDisclosure
          storageFailed={snapshot.disclosureStorageFailed}
          onConfirm={onConfirmDisclosure}
          onCancel={onCancelDisclosure}
        />
      ) : null}
    </>
  );
}

const styles = StyleSheet.create({
  panel: {
    position: 'absolute',
    left: 16,
    maxWidth: 352,
    right: 16,
    zIndex: 40,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    backgroundColor: nativeLightTokens.color.surface,
    padding: nativeLightTokens.spacing.md,
    elevation: 8,
    shadowColor: '#000',
    shadowOpacity: 0.12,
    shadowRadius: 10,
    shadowOffset: { width: 0, height: 4 },
  },
  panelDetails: { flexShrink: 1 },
  panelCopy: { marginTop: nativeLightTokens.spacing.xs },
  panelActions: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
    marginTop: nativeLightTokens.spacing.md,
  },
  control: {
    alignItems: 'center',
    justifyContent: 'center',
    minHeight: 48,
    minWidth: 96,
    borderRadius: nativeLightTokens.radius.md,
    borderWidth: 1,
    paddingHorizontal: nativeLightTokens.spacing.md,
    paddingVertical: nativeLightTokens.spacing.sm,
  },
  primaryControl: {
    backgroundColor: nativeLightTokens.color.primary,
    borderColor: nativeLightTokens.color.primary,
  },
  secondaryControl: {
    backgroundColor: nativeLightTokens.color.surface,
    borderColor: nativeLightTokens.color.borderSubtle,
  },
  primaryControlText: { color: nativeLightTokens.color.onPrimary, fontWeight: '700' },
  secondaryControlText: { color: nativeLightTokens.color.contentPrimary, fontWeight: '700' },
  disclosureBackdrop: {
    ...StyleSheet.absoluteFill,
    zIndex: 90,
    paddingHorizontal: 16,
    backgroundColor: 'rgba(0, 0, 0, 0.35)',
  },
  disclosureScroll: { flexGrow: 1, justifyContent: 'center' },
  disclosureCard: {
    alignSelf: 'center',
    width: '100%',
    maxWidth: 440,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    backgroundColor: nativeLightTokens.color.surface,
    padding: nativeLightTokens.spacing.xl,
  },
  disclosureParagraph: { marginTop: nativeLightTokens.spacing.md },
  disclosureError: {
    color: nativeLightTokens.color.errorContent,
    marginTop: nativeLightTokens.spacing.md,
  },
  disclosureActions: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'flex-end',
    gap: nativeLightTokens.spacing.sm,
    marginTop: nativeLightTokens.spacing.lg,
  },
});
