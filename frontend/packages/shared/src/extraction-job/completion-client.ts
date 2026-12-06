/** App-facing unions retain the original wire version, including legacy pending requests. */
import type * as Legacy from '../place-resolution/client-types';
import { clientExtractionProgress as legacyProgress, decideClientExtractionPoll as legacyPoll } from '../place-resolution/client-types';
import { EXTRACTION_FAST_POLL_INTERVAL_MS, EXTRACTION_FAST_POLL_WINDOW_MS, EXTRACTION_SLOW_POLL_INTERVAL_MS, type ExtractionPollDecision } from './polling';
import type { HybridExtractionJob, HybridExtractionSelection, HybridNotificationItem,
  parseHybridExtractionJobList, parseHybridExtractionJobProgress, parseHybridNotificationList,
  parseHybridNotificationSummary, parseHybridNotificationResolution } from './completion';

export type CompletionClientExtractionJob = Legacy.ClientExtractionJob | HybridExtractionJob;
export type CompletionClientExtractionJobList = Legacy.ClientExtractionJobList | ReturnType<typeof parseHybridExtractionJobList>;
export type CompletionClientExtractionJobProgress = Legacy.ClientExtractionJobProgress | ReturnType<typeof parseHybridExtractionJobProgress>;
export type CompletionClientExtractionSelection = Legacy.ClientExtractionSelection | HybridExtractionSelection;
export type CompletionClientNotificationList = Legacy.ClientNotificationList | ReturnType<typeof parseHybridNotificationList>;
export type CompletionClientNotificationItem = CompletionClientNotificationList['items'][number];
export type CompletionClientNotificationSummary = Legacy.ClientNotificationSummary | ReturnType<typeof parseHybridNotificationSummary>;
export type CompletionClientNotificationResolution = Legacy.ClientNotificationResolution | ReturnType<typeof parseHybridNotificationResolution>;

export function completionClientExtractionProgress(job: CompletionClientExtractionJob): CompletionClientExtractionJobProgress {
  if (job.schemaVersion !== 'extraction-job.v3') return legacyProgress(job);
  return { schemaVersion: 'extraction-job-progress.v3', profile: job.profile, dataEpoch: job.dataEpoch, job,
    stage: job.status === 'QUEUED' ? 'QUEUED' : job.status === 'PROCESSING' ? 'UNKNOWN' : job.status === 'READY' ? 'COMPLETE' : 'TERMINAL' };
}

export function decideCompletionClientExtractionPoll(job: CompletionClientExtractionJob, now: number, finalReadCompleted: boolean): ExtractionPollDecision {
  if (job.schemaVersion !== 'extraction-job.v3') return legacyPoll(job, now, finalReadCompleted);
  if (job.status !== 'QUEUED' && job.status !== 'PROCESSING') return { kind: 'STOP_TERMINAL' };
  const created = Date.parse(job.createdAt), deadline = Date.parse(job.processingDeadlineAt);
  if (!Number.isSafeInteger(created) || !Number.isSafeInteger(deadline) || deadline < created || !Number.isSafeInteger(now) || now >= deadline)
    return { kind: finalReadCompleted ? 'STOP_TERMINAL' : 'FINAL_READ_NOW' };
  return { kind: 'WAIT', delayMs: Math.min(now < created + EXTRACTION_FAST_POLL_WINDOW_MS ? EXTRACTION_FAST_POLL_INTERVAL_MS : EXTRACTION_SLOW_POLL_INTERVAL_MS, deadline - now) };
}

export function hasExtractionCompletion(value: CompletionClientExtractionJob | CompletionClientNotificationItem): value is HybridExtractionJob | HybridNotificationItem {
  return 'completion' in value;
}
