import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import { ActivityIndicator, Pressable, StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';


import { Button, Surface, Text } from '../../components/ui';
import type { ExtractionQueueState } from './extraction-job-model';
import { ExtractionIcon } from './extraction-icon';
import { FloatingIconButton } from '../../components/ui/floating-icon-button';
import { translateText } from '../../components/ui/localization';

const styles = StyleSheet.create({
  status: {
    gap: nativeLightTokens.spacing.sm,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingVertical: nativeLightTokens.spacing.md,
    borderRadius: 20,
  },
  row: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: nativeLightTokens.spacing.sm,
    justifyContent: 'space-between',
  },
  bell: {
    height: 44,
    width: 44,
    marginRight: -10,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 22,
  },
  badge: {
    position: 'absolute',
    right: 4,
    top: 4,
    minWidth: 16,
    height: 16,
    borderRadius: 8,
    backgroundColor: nativeLightTokens.color.navigationFab,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 3,
  },
  badgeText: {
    fontSize: 10,
    lineHeight: 14,
    color: nativeLightTokens.color.navigationOnFab,
    fontWeight: '700',
  },
});

function items(state: ExtractionQueueState): readonly ExtractionJob[] {
  return state.kind === 'ready' ? state.items : state.retained;
}

export function ExtractionHomeStatus({
  state,
  summary,
  pollingExhaustedJobIds = new Set(),
  onOpen,
}: Readonly<{
  state: ExtractionQueueState;
  summary: ExtractionNotificationSummary | null;
  pollingExhaustedJobIds?: ReadonlySet<string>;
  onOpen(): void;
}>) {
  const jobs = items(state).filter((job) => !job.dismissed);
  const exhausted = jobs.filter(
    (job) =>
      pollingExhaustedJobIds.has(job.jobId) &&
      (job.status === 'QUEUED' || job.status === 'PROCESSING'),
  ).length;
  const ready = summary?.readyCount ?? jobs.filter((job) => job.status === 'READY').length;
  const processing =
    summary === null
      ? jobs.filter(
          (job) =>
            (job.status === 'QUEUED' || job.status === 'PROCESSING') &&
            !pollingExhaustedJobIds.has(job.jobId),
        ).length
      : Math.max(0, summary.processingCount - exhausted);
  const attention =
    (summary?.attentionCount ??
      jobs.filter((job) => job.status === 'FAILED' || job.status === 'NO_CANDIDATE').length) +
    exhausted;
  if (ready + processing + attention === 0) return null;
  const copy =
    ready > 0
      ? `추출 완료 ${ready}건`
      : processing > 0
        ? `추출 진행 중 ${processing}건`
        : `확인 필요 ${attention}건`;
  return (
    <Surface style={styles.status} variant="canvas">
      <View style={styles.row}>
        <View>
          <Text textRole="label">{copy}</Text>
          {state.kind === 'loading' ? (
            <ActivityIndicator accessibilityLabel={translateText('추출 상태 갱신 중')} />
          ) : null}
        </View>
        <Button label={ready > 0 ? '결과 보기' : '전체 보기'} onPress={onOpen} />
      </View>
    </Surface>
  );
}

export function ExtractionNotificationBell({
  unreadCount,
  onOpen,
  selected = false,
  variant = 'header',
}: Readonly<{
  unreadCount: number;
  onOpen(): void;
  selected?: boolean;
  variant?: 'header' | 'floating';
}>) {
  const badge = unreadCount > 99 ? '99+' : String(unreadCount);
  const badgeView =
    unreadCount > 0 && !selected ? (
      <View style={styles.badge}>
        <Text style={styles.badgeText}>{badge}</Text>
      </View>
    ) : null;
  if (variant === 'floating') {
    return (
      <FloatingIconButton
        icon="bell"
        accessibilityLabel={translateText(selected ? '알림 닫기' : `추출 알림, 읽지 않은 알림 ${unreadCount}개`)}
        accessibilityState={{ selected }}
        onPress={onOpen}
      >
        {badgeView}
      </FloatingIconButton>
    );
  }
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText(selected ? '알림 닫기' : `추출 알림, 읽지 않은 알림 ${unreadCount}개`)}
      accessibilityState={{ selected }}
      style={styles.bell}
      onPress={onOpen}
    >
      <ExtractionIcon name="bell" />
      {badgeView}
    </Pressable>
  );
}
