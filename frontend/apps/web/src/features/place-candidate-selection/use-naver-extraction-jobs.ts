'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { decideClientExtractionPoll } from '@pinpop/shared';
import {
  estimateExtractionServerNow,
  type ExtractionServerClockAnchor,
  type NeutralExtractionJob,
  type NeutralExtractionSelection,
} from '@pinpop/shared/extraction-job';
import { useAuth } from '../auth';
import {
  createNaverJob,
  getNaverJob,
  getNaverJobResult,
  listNaverJobs,
  NaverJobRequestError,
} from './naver-job-request';

const IDLE = { kind: 'idle' } as const;
type Attempt = Readonly<{ owner: number; url: string; id: string }>;
type View =
  | typeof IDLE
  | { kind: 'submitting'; owner: number }
  | {
      kind: 'tracking';
      owner: number;
      job: NeutralExtractionJob;
      clock: ExtractionServerClockAnchor;
    }
  | {
      kind: 'result';
      owner: number;
      run: number;
      result: NeutralExtractionSelection;
      clock: ExtractionServerClockAnchor;
    }
  | { kind: 'error'; owner: number; code: string; confirm: boolean };
type Recent =
  | { kind: 'idle' | 'loading' | 'error' }
  | {
      kind: 'ready';
      owner: number;
      jobs: readonly NeutralExtractionJob[];
      clock: ExtractionServerClockAnchor;
    };

export const naverJobStatusLabel = {
  QUEUED: '처리 대기 중',
  PROCESSING: '분석 중',
  READY: '결과 보기',
  NO_CANDIDATE: '장소를 찾지 못했어요',
  FAILED: '분석 실패',
  EXPIRED: '만료됨',
} as const satisfies Record<NeutralExtractionJob['status'], string>;

export function naverJobErrorCopy(code: string) {
  switch (code) {
    case 'RESPONSE_UNKNOWN':
      return '접수 또는 조회 응답을 확인하지 못했어요.';
    case 'REQUEST_INVALID':
    case 'REQUEST_TOO_LARGE':
      return '공개 Instagram 링크를 다시 확인해 주세요.';
    case 'AUTH_REQUIRED':
      return '로그인 상태를 다시 확인해 주세요.';
    case 'RESULT_EXPIRED':
    case 'NOT_FOUND':
      return '분석 결과가 만료되었거나 더 이상 열 수 없어요.';
    case 'RESULT_EMPTY':
      return '게시글에서 선택할 장소를 찾지 못했어요.';
    case 'RESULT_FAILED':
      return '게시글 분석을 완료하지 못했어요.';
    case 'CONTEXT_CHANGED':
    case 'PLACE_DATA_EPOCH_EXPIRED':
      return '계정의 장소 데이터가 바뀌었어요. 최근 분석을 다시 열어 주세요.';
    case 'FEATURE_UNAVAILABLE':
    case 'PLACE_CAPABILITY_UNAVAILABLE':
    case 'PLACE_CONTRACT_REQUIRED':
      return '지금은 이 방식으로 게시글을 분석할 수 없어요.';
    case 'RATE_LIMITED':
      return '잠시 후 최근 분석에서 작업 상태를 확인해 주세요.';
    case 'DEADLINE':
      return '처리 기한이 지났어요. 최근 분석에서 상태를 확인해 주세요.';
    default:
      return '지금은 분석 결과를 확인할 수 없어요.';
  }
}

function codeOf(error: unknown) {
  return error instanceof NaverJobRequestError ? error.code : 'RESPONSE_UNKNOWN';
}

export function useNaverExtractionJobs(
  enabled: boolean,
  modalOpen: boolean,
  resolutionVisible: boolean,
) {
  const {
    principalEpoch,
    currentAuthenticatedPrincipalEpoch,
    registerPrivatePrincipalCleanup,
    state: authState,
  } = useAuth();
  const owner = enabled && authState.kind === 'authenticated' ? principalEpoch : null;
  const [view, setView] = useState<View>(IDLE);
  const [recent, setRecent] = useState<Recent>(IDLE);
  const attempt = useRef<Attempt | null>(null);
  const submit = useRef<AbortController | null>(null);
  const data = useRef<{ owner: number; epoch: string } | null>(null);
  const generation = useRef(0);
  const finalReadRun = useRef<number | null>(null);
  const cleanupOwner = useRef({});
  const prepareRecent = useCallback(() => setRecent({ kind: 'loading' }), []);

  const clear = useCallback(() => {
    generation.current += 1;
    submit.current?.abort();
    submit.current = null;
    setView(IDLE);
  }, []);

  useEffect(() => {
    if (!enabled) return;
    return registerPrivatePrincipalCleanup(cleanupOwner.current, () => {
      attempt.current = null;
      data.current = null;
      setRecent(IDLE);
      clear();
    });
  }, [clear, enabled, registerPrivatePrincipalCleanup]);

  useEffect(
    () => () => {
      generation.current += 1;
      submit.current?.abort();
    },
    [],
  );

  const isOwner = useCallback(
    (expected: number) => currentAuthenticatedPrincipalEpoch() === expected,
    [currentAuthenticatedPrincipalEpoch],
  );
  const isCurrentResult = useCallback(
    (expected: number, epoch: string, run: number) =>
      isOwner(expected) &&
      data.current?.owner === expected &&
      data.current.epoch === epoch &&
      generation.current === run,
    [isOwner],
  );
  const invalidateEpoch = useCallback(
    (expected: number) => {
      if (!isOwner(expected)) return;
      attempt.current = null;
      data.current = null;
      setRecent({ kind: 'error' });
      clear();
      setView({ kind: 'error', owner: expected, code: 'PLACE_DATA_EPOCH_EXPIRED', confirm: false });
    },
    [clear, isOwner],
  );
  const acceptEpoch = useCallback(
    (expected: number, epoch: string) => {
      if (!isOwner(expected)) return false;
      const previous = data.current;
      data.current = { owner: expected, epoch };
      if (previous === null || previous.owner !== expected || previous.epoch === epoch) return true;
      invalidateEpoch(expected);
      return false;
    },
    [invalidateEpoch, isOwner],
  );

  const dispatch = useCallback(
    (input: Attempt) => {
      if (submit.current !== null || !isOwner(input.owner)) return false;
      const controller = new AbortController();
      const run = ++generation.current;
      submit.current = controller;
      attempt.current = input;
      setView({ kind: 'submitting', owner: input.owner });
      const current = () =>
        !controller.signal.aborted && run === generation.current && isOwner(input.owner);
      void (async () => {
        try {
          const { value: job, clock } = await createNaverJob(
            input.url,
            input.id,
            controller.signal,
          );
          if (!current()) return;
          attempt.current = null;
          if (!acceptEpoch(input.owner, job.dataEpoch)) return;
          if (clock === null) throw new NaverJobRequestError('CLOCK_UNAVAILABLE');
          setView({ kind: 'tracking', owner: input.owner, job, clock });
        } catch (error) {
          if (!current()) return;
          const code = codeOf(error);
          if (code === 'PLACE_DATA_EPOCH_EXPIRED') {
            invalidateEpoch(input.owner);
            return;
          }
          const confirm = error instanceof NaverJobRequestError && error.outcomeUnknown;
          if (!confirm) attempt.current = null;
          setView({ kind: 'error', owner: input.owner, code, confirm });
        } finally {
          if (submit.current === controller) submit.current = null;
        }
      })();
      return true;
    },
    [acceptEpoch, invalidateEpoch, isOwner],
  );

  const begin = useCallback(
    (url: string) => {
      if (owner === null) return false;
      const pending = attempt.current;
      return dispatch(
        pending?.owner === owner && pending.url === url
          ? pending
          : { owner, url, id: crypto.randomUUID() },
      );
    },
    [dispatch, owner],
  );

  const confirm = useCallback(() => {
    const pending = attempt.current;
    if (pending !== null && pending.owner === owner) dispatch(pending);
  }, [dispatch, owner]);

  useEffect(() => {
    if (!modalOpen || owner === null) return;
    const controller = new AbortController();
    const run = generation.current;
    const current = () =>
      !controller.signal.aborted && run === generation.current && isOwner(owner);
    void listNaverJobs(controller.signal).then(
      ({ value, clock }) => {
        if (!current() || !acceptEpoch(owner, value.dataEpoch)) return;
        if (clock === null) {
          setRecent({ kind: 'error' });
          return;
        }
        setRecent({ kind: 'ready', owner, jobs: value.items.slice(0, 10), clock });
      },
      (error) => {
        if (!current()) return;
        if (codeOf(error) === 'PLACE_DATA_EPOCH_EXPIRED') invalidateEpoch(owner);
        else setRecent({ kind: 'error' });
      },
    );
    return () => controller.abort();
  }, [acceptEpoch, invalidateEpoch, isOwner, modalOpen, owner]);

  const openRecent = useCallback(
    (jobId: string) => {
      if (
        owner === null ||
        recent.kind !== 'ready' ||
        recent.owner !== owner ||
        !isOwner(owner) ||
        submit.current !== null
      )
        return false;
      const job = recent.jobs.find((item) => item.jobId === jobId);
      if (!job || data.current?.epoch !== job.dataEpoch) return false;
      generation.current += 1;
      setView({ kind: 'tracking', owner, job, clock: recent.clock });
      return true;
    },
    [isOwner, owner, recent],
  );

  useEffect(() => {
    if (modalOpen || !resolutionVisible || view.kind !== 'tracking' || view.owner !== owner) return;
    const { job, clock } = view;
    const run = generation.current;
    let disposed = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let request: AbortController | undefined;
    let committed = false;
    const visible = () => document.visibilityState === 'visible';
    const current = () => !disposed && run === generation.current && isOwner(owner);
    const fail = (code: string) => {
      committed = true;
      setView({ kind: 'error', owner, code, confirm: false });
    };
    const read = async (terminal: boolean, final: boolean) => {
      if (!current() || !visible() || request !== undefined) return;
      const controller = new AbortController();
      request = controller;
      if (final) finalReadRun.current = run;
      try {
        if (terminal) {
          const response = await getNaverJobResult(job.jobId, controller.signal);
          if (!current() || controller.signal.aborted || !visible()) return;
          const result = response.value;
          if (result.jobId !== job.jobId || result.job.revision < job.revision) {
            fail('CONTEXT_CHANGED');
            return;
          }
          if (!acceptEpoch(owner, result.dataEpoch)) return;
          committed = true;
          setView({ kind: 'result', owner, run, result, clock: response.clock ?? clock });
        } else {
          const response = await getNaverJob(job.jobId, controller.signal);
          if (!current() || controller.signal.aborted || !visible()) return;
          const latest = response.value;
          if (latest.jobId !== job.jobId || latest.revision < job.revision) {
            fail('CONTEXT_CHANGED');
            return;
          }
          if (!acceptEpoch(owner, latest.dataEpoch)) return;
          if (response.clock === null) {
            fail('CLOCK_UNAVAILABLE');
            return;
          }
          committed = true;
          setView({ kind: 'tracking', owner, job: latest, clock: response.clock });
        }
      } catch (error) {
        if (current() && !controller.signal.aborted && visible()) {
          const code = codeOf(error);
          if (code === 'PLACE_DATA_EPOCH_EXPIRED') invalidateEpoch(owner);
          else fail(code);
        }
      } finally {
        request = undefined;
        if (!committed && current()) schedule();
      }
    };
    const schedule = () => {
      clearTimeout(timer);
      if (committed || !current() || !visible() || request !== undefined) return;
      if (job.status === 'EXPIRED') {
        fail('RESULT_EXPIRED');
        return;
      }
      const serverNow = estimateExtractionServerNow(clock, performance.now());
      if (serverNow === null) {
        fail('CLOCK_UNAVAILABLE');
        return;
      }
      if (serverNow >= Date.parse(job.expiresAt)) {
        fail('RESULT_EXPIRED');
        return;
      }
      if (job.status !== 'QUEUED' && job.status !== 'PROCESSING') {
        void read(true, false);
        return;
      }
      if (finalReadRun.current === run) {
        fail('DEADLINE');
        return;
      }
      const poll = decideClientExtractionPoll(job, serverNow, false);
      if (poll.kind === 'FINAL_READ_NOW') void read(false, true);
      else if (poll.kind === 'WAIT') {
        const original = decideClientExtractionPoll(job, clock.serverTimeMs, false);
        const elapsed = serverNow - clock.serverTimeMs;
        const remaining = original.kind === 'WAIT' ? Math.max(0, original.delayMs - elapsed) : 0;
        timer = setTimeout(
          () => {
            const now = estimateExtractionServerNow(clock, performance.now());
            if (now === null) {
              if (current() && visible()) fail('CLOCK_UNAVAILABLE');
              return;
            }
            void read(false, now >= Date.parse(job.processingDeadlineAt));
          },
          Math.min(poll.delayMs, remaining),
        );
      }
    };
    const onVisibility = () => {
      if (visible()) schedule();
      else {
        clearTimeout(timer);
        request?.abort();
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    schedule();
    return () => {
      disposed = true;
      document.removeEventListener('visibilitychange', onVisibility);
      clearTimeout(timer);
      request?.abort();
    };
  }, [acceptEpoch, invalidateEpoch, isOwner, modalOpen, owner, resolutionVisible, view]);

  const currentView = view.kind !== 'idle' && view.owner === owner ? view : IDLE;
  const currentRecent = recent.kind === 'ready' && recent.owner !== owner ? IDLE : recent;
  return {
    view: currentView,
    recent: currentRecent,
    begin,
    clear,
    confirm,
    openRecent,
    prepareRecent,
    isCurrentResult,
    acceptEpoch,
    invalidateEpoch,
  };
}
