import { automaticSaveMessage } from '@pinpop/shared/extraction-job';
import {NEUTRAL_PLACE_CONTRACT} from '@pinpop/shared';
import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientExtractionJobList as ExtractionJobList } from '@pinpop/shared';


export type ExtractionQueueState =
  | { readonly kind: 'loading'; readonly retained: readonly ExtractionJob[] }
  | {
      readonly kind: 'ready';
      readonly items: readonly ExtractionJob[];
      readonly nextCursor: string | null;
    }
  | {
      readonly kind: 'error';
      readonly retained: readonly ExtractionJob[];
      readonly append: boolean;
    };

export type ExtractionResultState =
  | { readonly kind: 'closed' }
  | { readonly kind: 'waiting'; readonly job: ExtractionJob }
  | { readonly kind: 'loading'; readonly job: ExtractionJob }
  | { readonly kind: 'transient-error'; readonly job: ExtractionJob }
  | { readonly kind: 'projection-invalid'; readonly job: ExtractionJob }
  | { readonly kind: 'manual-search'; readonly job: ExtractionJob; readonly instagramAgeRestricted?: true };

export function mergeExtractionJobPage(
  current: readonly ExtractionJob[],
  page: { readonly items: readonly ExtractionJob[]; readonly nextCursor: string | null; readonly schemaVersion: ExtractionJobList['schemaVersion'] },
  append: boolean,
): readonly ExtractionJob[] {
  const byId = new Map<string, ExtractionJob>();
  if (append) for (const item of current) byId.set(item.jobId, item);
  for (const item of page.items) {
    const previous = byId.get(item.jobId);
    if (
      previous === undefined ||
      item.revision > previous.revision ||
      (item.revision === previous.revision &&
        item.notificationRevision >= previous.notificationRevision)
    ) {
      byId.set(item.jobId, item);
    }
  }
  return [...byId.values()].sort(
    (left, right) =>
      right.createdAt.localeCompare(left.createdAt) || right.jobId.localeCompare(left.jobId),
  );
}

export function extractionResultKey(job: ExtractionJob): string {
  return 'dataEpoch' in job?`${job.profile}:${NEUTRAL_PLACE_CONTRACT}:${job.dataEpoch}:${job.jobId}:${String(job.revision)}`:`${job.jobId}:${String(job.revision)}`;
}

export function canManuallyRecoverExtractionJob(job: ExtractionJob): boolean {
  if ('completion' in job && ['AUTO_SAVED', 'PENDING'].includes(job.completion.outcome)) return false;
  return job.notificationRevision === 2 && (job.status === 'NO_CANDIDATE' ||
    (job.status === 'FAILED' && job.failureCode !== 'RETENTION_NOT_AUTHORIZED'));
}

export function canOpenExtractionResult(
  job: ExtractionJob,
  unavailable: ReadonlySet<string> = new Set(),
): boolean {
  if ('completion' in job && job.completion.outcome !== 'ACTION_REQUIRED') return false;
  const resultAvailable = !unavailable.has(extractionResultKey(job));
  if ('completion' in job && job.completion.reason === 'RECOVERY_REQUIRED' && job.status === 'FAILED' && job.failureCode !== 'RETENTION_NOT_AUTHORIZED') return resultAvailable;
  return (
    job.status === 'READY' ||
    (job.status === 'NO_CANDIDATE' && resultAvailable) ||
    (((job.schemaVersion === 'extraction-job.v2' || job.schemaVersion === 'extraction-job.v3') || process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true') &&
      job.status === 'FAILED' &&
      job.failureCode === 'PLACE_PROVIDER_UNAVAILABLE' &&
      resultAvailable)
  );
}

export function extractionSourceFailureTitle(job: ExtractionJob | undefined): string | null {
  if (!job || job.schemaVersion === 'extraction-job.v1' || job.status !== 'FAILED') return null;
  switch (job.failureCode) {
    case 'SOURCE_UNAVAILABLE': return '이 링크에서는 장소를 추출할 수 없어요';
    case 'RESULT_INVALID': return '장소를 추출할 만큼 내용이 충분하지 않아요';
    case 'EXTRACTION_UNAVAILABLE': return '지금은 추출 기능을 이용할 수 없어요';
    default: return null;
  }
}

export function extractionJobStatusCopy(
  job: ExtractionJob,
  pollingExhausted = false,
  unavailable: ReadonlySet<string> = new Set(),
): Readonly<{
  title: string;
  action: 'RESULT' | 'RETRY' | 'REFRESH' | 'NONE';
}> {
  if ('completion' in job) {
    const saved = automaticSaveMessage(job.completion);
    if (saved) return { title: saved, action: 'NONE' };
    if (job.completion.outcome === 'UNAVAILABLE' && (job.status !== 'FAILED' || job.failureCode === 'RETENTION_NOT_AUTHORIZED')) return { title: '추출 결과를 더 이상 이용할 수 없어요', action: 'NONE' };
  }
  if ((job.status === 'QUEUED' || job.status === 'PROCESSING') && pollingExhausted) {
    return {
      title: '자동 상태 확인이 끝났어요. 현재 상태를 다시 확인해 주세요',
      action: 'REFRESH',
    };
  }
  switch (job.status) {
    case 'QUEUED':
    case 'PROCESSING':
      return { title: '추출 진행 중이에요', action: 'NONE' };
    case 'READY':
      return { title: `장소 후보 ${String(job.candidateCount)}개가 준비됐어요`, action: 'RESULT' };
    case 'NO_CANDIDATE':
      return canOpenExtractionResult(job, unavailable)
        ? { title: '장소를 직접 찾아 저장할 수 있어요', action: 'RESULT' }
        : { title: '장소 후보를 찾지 못했어요', action: 'NONE' };
    case 'EXPIRED':
      return { title: '추출 결과의 보관 기간이 끝났어요', action: 'NONE' };
    case 'FAILED':
      if (canOpenExtractionResult(job, unavailable))
        return { title: '장소 조회가 지연됐어요. 직접 찾아 저장할 수 있어요', action: 'RESULT' };
      return job.failureCode === 'RETENTION_NOT_AUTHORIZED'
        ? { title: '추출 결과를 더 이상 이용할 수 없어요', action: 'NONE' }
        : job.failureCode === 'PROVIDER_BUDGET_EXHAUSTED'
          ? { title: '현재 추출 사용량이 가득 찼어요', action: 'RETRY' }
          : { title: extractionSourceFailureTitle(job) ?? '추출을 완료하지 못했어요', action: job.retryable ? 'RETRY' : 'NONE' };
  }
}
