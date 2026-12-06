import type { NativeExtractionSelection as AnyExtractionJobSelection } from './extraction-job-request';
import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientExtractionJobProgress as ExtractionJobProgress } from '@pinpop/shared';
import type { ExtractionProgressStage } from '@pinpop/shared/extraction-job';
import { canOpenExtractionResult } from './extraction-job-model';

export const extractionStagePosition: Record<ExtractionProgressStage, number> = {
  QUEUED: 0,
  UNKNOWN: 0,
  COLLECTING_SOURCE: 0.25,
  ORGANIZING_PLACES: 0.6,
  CHECKING_LOCATIONS: 0.9,
  COMPLETE: 1,
  TERMINAL: 0,
};
export const extractionStageCopy: Record<ExtractionProgressStage, string> = {
  QUEUED: '차례가 되면 바로 시작할게요',
  COLLECTING_SOURCE: '링크 속 단서를 모으고 있어요',
  ORGANIZING_PLACES: '장소 정보를 정리하고 있어요',
  CHECKING_LOCATIONS: '지도에서 위치를 맞추고 있어요',
  UNKNOWN: '장소를 찾고 있어요',
  COMPLETE: '장소 후보가 준비됐어요',
  TERMINAL: '작업 상태를 확인해 주세요',
};
export type ExtractionLoadingState = Readonly<{
  generation: number;
  jobId: string;
  job: ExtractionJob | null;
  stage: ExtractionProgressStage;
  position: number;
  phase:
    | 'checking'
    | 'waiting'
    | 'transferring'
    | 'complete'
    | 'error'
    | 'projection-invalid'
    | 'terminal';
}>;
type Intent = {
  generation: number;
  jobId: string;
  job: ExtractionJob | null;
  stage: ExtractionProgressStage;
  position: number;
  phase: ExtractionLoadingState['phase'];
  sawNonterminal: boolean;
  routed: boolean;
  anchor: { server: number; receipt: number } | null;
};

/** One selected lifetime. Queue polling supplies observations; this class never polls or mutates a job. */
export class SelectedExtractionFlow {
  private serial = 0;
  private intent: Intent | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  constructor(
    private readonly publish: (state: ExtractionLoadingState | null) => void,
    private readonly now: () => number,
  ) {}

  select(jobId: string): number {
    this.clearTimer();
    this.intent = {
      generation: ++this.serial,
      jobId,
      job: null,
      stage: 'UNKNOWN',
      position: 0,
      phase: 'checking',
      sawNonterminal: false,
      routed: false,
      anchor: null,
    };
    this.emit();
    return this.serial;
  }
  get generation(): number {
    return this.intent?.generation ?? -1;
  }
  get jobId(): string | null {
    return this.intent?.jobId ?? null;
  }
  get routed(): boolean {
    return this.intent?.routed ?? false;
  }
  current(generation: number): boolean {
    return this.intent?.generation === generation;
  }
  close(): void {
    this.clearTimer();
    this.intent = null;
    this.publish(null);
  }
  private clearTimer(): void {
    if (this.timer !== null) clearTimeout(this.timer);
    this.timer = null;
  }
  private emit(): void {
    const i = this.intent;
    this.publish(
      i === null || i.routed
        ? null
        : {
            generation: i.generation,
            jobId: i.jobId,
            job: i.job,
            stage: i.stage,
            position: i.position,
            phase: i.phase,
          },
    );
  }
  private updateServerAnchor(i: Intent, server: number): void {
    const receipt = this.now();
    const elapsed = i.anchor ? receipt - i.anchor.receipt : 0;
    // Late responses cannot rewind the expiry clock. An invalid local clock
    // remains invalid for this intent instead of making an old result fresh.
    i.anchor = {
      server:
        Number.isFinite(server) && Number.isFinite(receipt) && Number.isFinite(elapsed) && elapsed >= 0
          ? Math.max(server, i.anchor ? i.anchor.server + elapsed : server)
          : NaN,
      receipt,
    };
  }
  observe(progress: ExtractionJobProgress, server?: number): void {
    const i = this.intent,
      job = progress.job;
    if (!i || i.routed || job.jobId !== i.jobId) return;
    const previous = i.job;
    if (
      previous &&
      (job.revision < previous.revision ||
        (job.revision === previous.revision &&
          (job.notificationRevision < previous.notificationRevision ||
            previous.status === 'EXPIRED' ||
            (!['QUEUED', 'PROCESSING'].includes(previous.status) &&
              ['QUEUED', 'PROCESSING'].includes(job.status)))))
    )
      return;
    i.job = job;
    if (server !== undefined) this.updateServerAnchor(i, server);
    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      i.sawNonterminal = true;
      const position = extractionStagePosition[progress.stage];
      if (position >= i.position && (position > 0 || i.position === 0)) {
        i.position = position;
        i.stage = progress.stage;
      }
      if (i.phase === 'checking' || i.phase === 'waiting') i.phase = 'waiting';
    } else if (job.status !== 'READY') {
      this.clearTimer();
      i.phase = 'terminal';
      i.stage = 'TERMINAL';
      i.position = Math.min(i.position, 0.9);
    }
    this.emit();
  }
  transfer(): void {
    if (this.intent && !this.intent.routed) {
      this.intent.phase = 'transferring';
      this.emit();
    }
  }
  fail(sticky = false): void {
    this.clearTimer();
    if (this.intent && !this.intent.routed) {
      if (this.intent.stage === 'COMPLETE') this.intent.stage = 'UNKNOWN';
      this.intent.position = Math.min(this.intent.position, 0.9);
      this.intent.phase = sticky ? 'projection-invalid' : 'error';
      this.emit();
    }
  }
  complete(
    selection: AnyExtractionJobSelection,
    server: number,
    requestedJob: ExtractionJob,
    eligible: () => boolean,
    deliver: () => void,
  ): boolean {
    const i = this.intent;
    if (!i || !i.job || i.routed || this.timer !== null) return false;
    if (
      selection.jobId !== i.jobId ||
      requestedJob.jobId !== i.jobId ||
      !canOpenExtractionResult(requestedJob) ||
      !Number.isSafeInteger(selection.resultRevision) ||
      selection.resultRevision < 1 ||
      !Number.isFinite(server) ||
      !Number.isFinite(Date.parse(selection.expiresAt)) ||
      Date.parse(selection.expiresAt) <= server
    ) {
      this.fail();
      return false;
    }
    // Bind completion to the openable Job that started the request, independently of Result revision.
    this.updateServerAnchor(i, server);
    const valid = () => {
      if (this.intent !== i || i.routed || !eligible() || !i.job || !i.anchor) return false;
      const elapsed = this.now() - i.anchor.receipt;
      return (
        Number.isFinite(elapsed) &&
        elapsed >= 0 &&
        i.anchor.server + elapsed < Date.parse(i.job.expiresAt) &&
        i.anchor.server + elapsed < Date.parse(selection.expiresAt) &&
        canOpenExtractionResult(i.job) &&
        i.job.revision === requestedJob.revision &&
        i.job.notificationRevision === requestedJob.notificationRevision &&
        i.job.status === requestedJob.status &&
        i.job.failureCode === requestedJob.failureCode
      );
    };
    const route = () => {
      this.timer = null;
      if (!valid()) {
        if (this.intent === i && !i.routed) this.fail();
        return;
      }
      i.routed = true;
      this.emit();
      deliver();
    };
    if (!valid()) {
      this.fail();
      return false;
    }
    if (i.sawNonterminal && i.job.status === 'READY') {
      i.phase = 'complete';
      i.stage = 'COMPLETE';
      i.position = 1;
      this.emit();
      this.timer = setTimeout(route, 1_100);
    } else route();
    return true;
  }
}
