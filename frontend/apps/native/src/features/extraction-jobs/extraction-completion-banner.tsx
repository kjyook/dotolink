import type { CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import { useMemo, useState } from 'react';
import { PanResponder, Pressable, StyleSheet, View } from 'react-native';
import { nativeLightTokens as tokens, nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import type { CompletionClientNotificationItem as ExtractionNotificationItem } from '@pinpop/shared';
import { Image } from 'expo-image';
import selectionChevron from '../../../assets/map-home-ui/selection-chevron.svg';
import type { ExtractionQueueState } from './extraction-job-model';
import { Text } from '../../components/ui';
import { ExtractionIcon } from './extraction-icon';
import { ExtractionHomeStatus } from './extraction-home-status';
import {
  extractionReadyHighlight,
  extractionNotificationTime,
  type ExtractionNotificationRow,
} from './extraction-notification-model';
import { translateText } from '../../components/ui/localization';

// The summary may identify an older actionable result outside the loaded inbox page.
export function ExtractionSelectionBanner({
  state,
  notifications,
  summary,
  onOpenResult,
}: {
  readonly state: ExtractionQueueState;
  readonly notifications: readonly ExtractionNotificationItem[];
  readonly summary: ExtractionNotificationSummary | null;
  readonly onOpenResult: (jobId: string) => void;
}) {
  const row = extractionReadyHighlight(state, notifications, summary);
  if (!row) return null;
  const direct = row.status === 'NO_CANDIDATE' || row.status === 'FAILED';
  const message = direct ? '장소를 직접 찾아 저장하세요' : '장소 후보를 선택하고 저장하세요';
  return (
    <Pressable
      cssInterop={false}
      testID="extraction-selection-banner"
      accessibilityRole="button"
      accessibilityLabel={translateText(message)}
      accessibilityHint={translateText(direct ? '공유한 링크의 장소를 직접 찾는 화면으로 이동합니다.' : '공유한 링크의 장소 후보 선택 화면으로 이동합니다.')}
      onPress={() => onOpenResult(row.jobId)}
      style={({ pressed }) => [styles.selectionBanner, pressed && styles.pressed]}
    >
      <View style={styles.copy}>
        <Text style={styles.selectionTitle}>{message}</Text>
        <Text style={styles.selectionSubtitle}>공유한 링크가 기다리고 있어요</Text>
      </View>
      <Image
        source={selectionChevron}
        contentFit="contain"
        accessible={false}
        style={styles.selectionChevron}
      />
    </Pressable>
  );
}

export function useExtractionBannerDismissal(principalEpoch: number) {
  const [state, setState] = useState<{ epoch: number; keys: ReadonlySet<string> }>(() => ({
    epoch: principalEpoch,
    keys: new Set(),
  }));
  return {
    closed: state.epoch === principalEpoch ? state.keys : new Set<string>(),
    close(key: string) {
      setState((previous) => ({
        epoch: principalEpoch,
        keys: new Set([...(previous.epoch === principalEpoch ? previous.keys : []), key]),
      }));
    },
  };
}

export function ExtractionCompletionBanner({
  row,
  onOpen,
  onClose,
}: {
  readonly row: ExtractionNotificationRow;
  readonly onOpen: () => void;
  readonly onClose: () => void;
}) {
  const swipe = useMemo(
    () =>
      PanResponder.create({
        onMoveShouldSetPanResponder: (_event, gesture) =>
          gesture.dy < -12 && Math.abs(gesture.dy) > Math.abs(gesture.dx),
        onPanResponderRelease: (_event, gesture) => {
          if (gesture.dy < -24) onClose();
        },
        onPanResponderTerminationRequest: () => true,
      }),
    [onClose],
  );
  const time = extractionNotificationTime(row.occurredAt);
  return (
    <View style={styles.banner} testID="extraction-completion-banner" {...swipe.panHandlers}>
      <Pressable
        // Preserve the RN pressed-style callback instead of flattening it in NativeWind.
        cssInterop={false}
        accessibilityRole="button"
        accessibilityLabel={translateText(`${row.title}. 장소 선택하기`)}
        accessibilityHint={translateText('누르면 장소 후보 선택 화면으로 이동합니다. 위로 쓸어 배너를 닫을 수 있어요.')}
        accessibilityActions={[{ name: 'dismiss', label: translateText('추출 완료 배너 닫기') }]}
        onAccessibilityAction={({ nativeEvent }) => {
          if (nativeEvent.actionName === 'dismiss') onClose();
        }}
        onPress={onOpen}
        style={({ pressed }) => [styles.body, pressed && styles.pressed]}
      >
        <Text style={styles.meta}>추출 완료 · {time}</Text>
        <View style={styles.content}>
          <View style={styles.icon}>
            <ExtractionIcon name="check" />
          </View>
          <View style={styles.copy}>
            <Text style={styles.title}>{row.title}</Text>
            <Text style={styles.action}>지금 장소 선택하기 →</Text>
          </View>
        </View>
      </Pressable>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={translateText('추출 완료 배너 닫기')}
        onPress={onClose}
        style={styles.close}
      >
        <ExtractionIcon name="close" size={20} />
      </Pressable>
    </View>
  );
}

// Closing only hides this revision locally; it never dismisses the server job
// or marks an unseen notification as read. The owner keeps dismissal across tabs.
export function ExtractionHomeFeed({
  state,
  notifications,
  summary,
  pollingExhaustedJobIds,
  dismissal,
  onOpenNotifications,
  onOpenResult,
}: {
  readonly state: ExtractionQueueState;
  readonly notifications: readonly ExtractionNotificationItem[];
  readonly summary: ExtractionNotificationSummary | null;
  readonly pollingExhaustedJobIds: ReadonlySet<string>;
  readonly onOpenNotifications: () => void;
  readonly dismissal: ReturnType<typeof useExtractionBannerDismissal>;
  readonly onOpenResult: (jobId: string) => void;
}) {
  const row = extractionReadyHighlight(state, notifications, summary);
  const key = row
    ? `${row.jobId}:${row.job?.notificationRevision ?? row.notification?.notificationRevision}`
    : null;
  if (row && key && !dismissal.closed.has(key)) {
    return (
      <ExtractionCompletionBanner
        row={row}
        onOpen={() => onOpenResult(row.jobId)}
        onClose={() => dismissal.close(key)}
      />
    );
  }
  // Hide empty refreshes and locally closed completion banners, while preserving
  // progress and recovery for real outstanding work (including missed pushes).
  const jobs = (state.kind === 'ready' ? state.items : state.retained).filter(
    (job) => !job.dismissed && job.status !== 'READY',
  );
  const outstanding =
    jobs.length + (summary?.processingCount ?? 0) + (summary?.attentionCount ?? 0);
  if (outstanding === 0) return null;
  return (
    <ExtractionHomeStatus
      state={{ ...state, ...(state.kind === 'ready' ? { items: jobs } : { retained: jobs }) }}
      summary={summary ? { ...summary, readyCount: 0 } : null}
      pollingExhaustedJobIds={pollingExhaustedJobIds}
      onOpen={onOpenNotifications}
    />
  );
}

const styles = StyleSheet.create({
  selectionBanner: {
    backgroundColor: tokens.color.secondaryPressedSurface,
    borderRadius: 20,
    padding: tokens.spacing.lg,
    flexDirection: 'row',
    alignItems: 'center',
    gap: tokens.spacing.md,
    minHeight: 78,
  },
  selectionTitle: {
    color: tokens.color.primaryPressed,
    fontSize: 16,
    lineHeight: 24,
    fontWeight: '700',
  },
  selectionSubtitle: {
    color: tokens.color.primary,
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '400',
  },
  selectionChevron: { width: 20, height: 20, flexShrink: 0 },

  banner: {
    backgroundColor: c.surface,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: c.accent,
    shadowColor: c.textPrimary,
    shadowOffset: { width: 0, height: 2 },
    shadowOpacity: 0.06,
    shadowRadius: 8,
    elevation: 2,
  },
  body: {
    padding: 12,
    paddingRight: 56,
    minHeight: 96,
    gap: 8,
  },
  meta: {
    color: c.cta,
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '700',
  },
  content: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  icon: {
    width: 40,
    height: 40,
    borderRadius: 20,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.successSoft,
  },
  copy: { flex: 1, minWidth: 0, gap: 4 },
  title: {
    color: c.textPrimary,
    fontSize: 16,
    lineHeight: 20,
    fontWeight: '700',
  },
  action: { color: c.cta, fontSize: 12, lineHeight: 18, fontWeight: '700' },
  close: {
    position: 'absolute',
    right: 0,
    top: 0,
    width: 44,
    height: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  pressed: { opacity: 0.8 },
});
