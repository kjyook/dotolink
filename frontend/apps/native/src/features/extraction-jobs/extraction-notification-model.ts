import { automaticSaveMessage } from '@pinpop/shared/extraction-job';
import type { CompletionClientNotificationItem as ExtractionNotificationItem } from '@pinpop/shared';
import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import type { ExtractionJobStatus } from '@pinpop/shared/extraction-job';
import { extractionJobStatusCopy, extractionSourceFailureTitle, type ExtractionQueueState } from './extraction-job-model';

export interface ExtractionNotificationRow {
  readonly jobId: string;
  readonly status: ExtractionJobStatus;
  readonly job?: ExtractionJob;
  readonly notification?: ExtractionNotificationItem;
  readonly unread: boolean;
  readonly occurredAt: string;
  readonly title: string;
  readonly detail: string;
  readonly label: string;
  readonly action: 'RESULT' | 'RETRY' | 'REFRESH' | 'NONE';
}

function canAdvanceNotificationKind(
  current: ExtractionNotificationItem['kind'],
  incoming: ExtractionNotificationItem['kind'],
): boolean {
  if (current === incoming) return true;
  if (incoming === 'EXPIRED') return true;
  if (current === 'EXPIRED') return false;
  if (current === 'PROCESSING') return true;
  return current === 'READY' && incoming !== 'PROCESSING';
}

export function latestExtractionNotification(
  current: ExtractionNotificationItem | undefined,
  incoming: ExtractionNotificationItem,
): ExtractionNotificationItem {
  if (current === undefined || incoming.notificationRevision > current.notificationRevision) {
    return incoming;
  }
  if (incoming.notificationRevision < current.notificationRevision) return current;

  const advancesKind = canAdvanceNotificationKind(current.kind, incoming.kind);
  const selected =
    advancesKind &&
    (current.kind !== incoming.kind ||
      Date.parse(incoming.occurredAt) >= Date.parse(current.occurredAt))
      ? incoming
      : current;

  // A read acknowledgement is a high-water mark for this exact revision. A stale page must not
  // resurrect it as unread even when that page carries a later terminal projection.
  return selected.unread === (current.unread && incoming.unread)
    ? selected
    : { ...selected, unread: current.unread && incoming.unread };
}

export function mergeExtractionNotifications(
  current: readonly ExtractionNotificationItem[],
  incoming: readonly ExtractionNotificationItem[],
): readonly ExtractionNotificationItem[] {
  const items = new Map(current.map((item) => [item.jobId, item]));
  for (const item of incoming) {
    const previous = items.get(item.jobId);
    items.set(item.jobId, latestExtractionNotification(previous, item));
  }
  return [...items.values()].sort(
    (a, b) => Date.parse(b.occurredAt) - Date.parse(a.occurredAt) || b.jobId.localeCompare(a.jobId),
  );
}

export function extractionNotificationRows(
  state: ExtractionQueueState,
  notifications: readonly ExtractionNotificationItem[],
  exhausted: ReadonlySet<string> = new Set(),
  unavailableResults: ReadonlySet<string> = new Set(),
): readonly ExtractionNotificationRow[] {
  const jobs = state.kind === 'ready' ? state.items : state.retained;
  const jobMap = new Map(jobs.map((job) => [job.jobId, job]));
  const rows = mergeExtractionNotifications([], notifications).map((notification) => {
    const known = jobMap.get(notification.jobId);
    const job =
      known && known.notificationRevision >= notification.notificationRevision ? known : undefined;
    // A later rights withdrawal / expiry must never retain a stale READY action.
    return notificationRow(
      job,
      notification,
      exhausted.has(notification.jobId),
      unavailableResults,
    );
  });
  for (const job of jobs) {
    if (!job.dismissed && !rows.some((row) => row.jobId === job.jobId)) {
      rows.push(notificationRow(job, undefined, exhausted.has(job.jobId), unavailableResults));
    }
  }
  return rows.filter((row) => !row.job?.dismissed);
}

function notificationRow(
  job: ExtractionJob | undefined,
  notification: ExtractionNotificationItem | undefined,
  exhausted: boolean,
  unavailableResults: ReadonlySet<string>,
): ExtractionNotificationRow {
  const status = notification?.kind === 'EXPIRED' ? 'EXPIRED' : (job?.status ?? notification!.kind);
  const base = {
    jobId: job?.jobId ?? notification!.jobId,
    job,
    notification,
    status,
    unread: status !== 'EXPIRED' && (notification?.unread ?? false),
    occurredAt:
      job && (!notification || job.notificationRevision > notification.notificationRevision)
        ? (job.completedAt ?? job.createdAt)
        : notification!.occurredAt,
  };
  const completion = job && 'completion' in job ? job.completion : notification && 'completion' in notification ? notification.completion : null;
  if (completion) {
    const saved = automaticSaveMessage(completion);
    if (saved && status !== 'EXPIRED') return { ...base, label: '저장 완료', title: saved, detail: '공유한 Instagram 링크', action: 'NONE' };
    if (completion.outcome === 'UNAVAILABLE' && (status !== 'FAILED' || job?.failureCode === 'RETENTION_NOT_AUTHORIZED')) return { ...base, label: '확인 불가', title: '추출 결과를 더 이상 이용할 수 없어요', detail: '링크를 다시 공유해 주세요', action: 'NONE' };
  }
  if ((status === 'PROCESSING' || status === 'QUEUED') && exhausted) {
    return {
      ...base,
      label: '상태 확인 필요',
      title: '작업 상태를 다시 확인해 주세요',
      detail: '자동 확인이 끝났어요. 새로고침으로 최신 상태를 확인할 수 있어요.',
      action: 'REFRESH',
    };
  }
  switch (status) {
    case 'READY':
      return {
        ...base,
        label: '추출 완료',
        title:
          job?.candidateCount != null
            ? `장소 후보 ${job.candidateCount}개를 찾았어요`
            : '장소 후보를 찾았어요',
        detail: '공유한 Instagram 링크',
        action: 'RESULT',
      };
    case 'PROCESSING':
      return {
        ...base,
        label: '추출 중',
        title: '공유한 링크에서 장소를 찾고 있어요',
        detail: '앱을 나가도 작업은 계속 진행돼요',
        action: 'NONE',
      };
    case 'QUEUED':
      return {
        ...base,
        label: '접수 완료',
        title: '링크를 받았어요',
        detail: '순서가 되면 장소 추출을 시작할게요',
        action: 'NONE',
      };
    case 'NO_CANDIDATE': {
      const available = !job || extractionJobStatusCopy(job, false, unavailableResults).action === 'RESULT';
      return {
        ...base,
        label: '후보 없음',
        title: '장소 후보를 찾지 못했어요',
        detail: available
          ? '직접 찾아서 맞는 장소를 선택해 주세요'
          : '이전 추출 결과를 열 수 없어요. 링크를 다시 공유해 주세요',
        action: available ? 'RESULT' : 'NONE',
      };
    }
    case 'EXPIRED':
      return {
        ...base,
        label: '기간 만료',
        title: '결과 보관 기간이 끝났어요',
        detail: '다시 확인하려면 링크를 새로 공유해 주세요',
        action: 'NONE',
      };
    case 'FAILED': {
      const copy = job ? extractionJobStatusCopy(job, false, unavailableResults)
        : completion?.outcome === 'ACTION_REQUIRED' && completion.reason === 'RECOVERY_REQUIRED' ? { action: 'RESULT' as const } : null;
      const failureTitle = extractionSourceFailureTitle(job);
      return {
        ...base,
        label: '확인 필요',
        title: failureTitle ?? '추출을 완료하지 못했어요',
        detail:
          copy?.action === 'RESULT'
            ? '게시글 정보는 남아 있어요. 장소를 직접 찾아 저장할 수 있어요'
            : job?.failureCode === 'RETENTION_NOT_AUTHORIZED'
              ? '이 결과는 더 이상 확인할 수 없어요'
              : job?.failureCode === 'PROVIDER_BUDGET_EXHAUSTED'
                ? '사용량이 초기화된 뒤 다시 시도해 주세요'
                : failureTitle && job?.failureCode !== 'EXTRACTION_UNAVAILABLE'
                  ? '다른 링크를 공유해 주세요'
                  : '잠시 후 다시 시도해 주세요',
        action:
          copy?.action === 'RESULT'
            ? 'RESULT'
            : copy?.action === 'RETRY'
              ? 'RETRY'
              : job
                ? 'NONE'
                : 'REFRESH',
      };
    }
  }
}

export function extractionReadyHighlight(
  state: ExtractionQueueState,
  notifications: readonly ExtractionNotificationItem[],
  summary: ExtractionNotificationSummary | null,
): ExtractionNotificationRow | null {
  const highlight = summary && 'actionRequiredHighlight' in summary ? summary.actionRequiredHighlight : summary?.highlight;
  const items = highlight ? mergeExtractionNotifications([highlight], notifications) : notifications;
  return (
    extractionNotificationRows(state, items).find((row) => row.unread && row.action === 'RESULT' &&
      (row.job && 'completion' in row.job ? row.job.completion.outcome === 'ACTION_REQUIRED' :
        row.notification && 'completion' in row.notification ? row.notification.completion.outcome === 'ACTION_REQUIRED' : true)) ??
    null
  );
}

export function extractionNotificationTime(value: string, now = Date.now()): string {
  const date = new Date(value);
  const minutes = Math.max(0, Math.floor((now - date.getTime()) / 60_000));
  if (!Number.isFinite(minutes)) return '';
  if (minutes < 1) return '방금';
  if (minutes < 60) return `${minutes}분 전`;
  if (minutes < 1440) return `${Math.floor(minutes / 60)}시간 전`;
  return `${date.getMonth() + 1}월 ${date.getDate()}일`;
}
