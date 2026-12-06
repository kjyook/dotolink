'use client';

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import {
  warningDisplayKey,
  type ExtractionPreviewResponse,
  type PlaceCandidate,
  type PlaceCandidateField,
  type StageOutcome,
} from '@pinpop/shared';

import { Button, Surface, Text } from '@/components/ui';
import { useAuth } from '../auth';

import {
  CANDIDATE_LIMIT_NOTICE,
  PUBLIC_PROCESSING_NOTICE,
  createPreviewPresentation,
  createStagePresentation,
  diagnosticMessage,
} from './preview-model';
import {
  PreviewTransportError,
  createPreviewRequestCoordinator,
  isAbortError,
  requestExtractionPreview,
} from './preview-request';

const CANDIDATE_FIELDS: readonly Readonly<{
  key: 'placeName' | 'address' | 'businessHours' | 'description';
  label: string;
}>[] = [
  { key: 'placeName', label: '장소명' },
  { key: 'address', label: '주소' },
  { key: 'businessHours', label: '영업시간' },
  { key: 'description', label: '설명' },
];

function StageCard({
  label,
  outcome,
}: {
  readonly label: string;
  readonly outcome: StageOutcome<string>;
}) {
  const presentation = createStagePresentation(outcome);

  return (
    <Surface
      as="section"
      className="rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <Text as="h3" textRole="label">
          {label}
        </Text>
        <Text
          as="span"
          className="rounded-full bg-[var(--pp-color-canvas)] px-3 py-1 text-[var(--pp-color-focus-ring)]"
          textRole="caption"
        >
          {presentation.status}
        </Text>
      </div>
      {presentation.reason === null ? null : (
        <Text as="p" className="mt-3 text-[var(--pp-color-content-secondary)]" textRole="body">
          {presentation.reason}
        </Text>
      )}
      {presentation.warnings.map((warning) => (
        <Text
          key={warning}
          as="p"
          className="mt-2 text-[var(--pp-color-error-content)]"
          textRole="caption"
        >
          {warning}
        </Text>
      ))}
    </Surface>
  );
}

function CandidateField({
  field,
  label,
}: {
  readonly field: PlaceCandidateField;
  readonly label: string;
}) {
  return (
    <div className="border-t border-[var(--pp-color-border-subtle)] py-4 first:border-t-0 first:pt-0">
      <Text as="p" className="text-[var(--pp-color-content-secondary)]" textRole="caption">
        {label}
      </Text>
      {field.value === null ? (
        <Text as="p" className="mt-1 text-[var(--pp-color-content-secondary)]" textRole="body">
          표시할 근거가 없어 비워 두었습니다.
        </Text>
      ) : (
        <>
          <Text as="p" className="mt-1 break-words" textRole="body">
            {field.value}
          </Text>
          {field.evidence === null ? null : (
            <Text
              as="p"
              className="mt-2 rounded-[var(--pp-radius-sm)] bg-[var(--pp-color-canvas)] p-3 break-words text-[var(--pp-color-content-secondary)]"
              textRole="caption"
            >
              Caption 근거: “{field.evidence.quote}”
            </Text>
          )}
        </>
      )}
      {field.warningCodes.map((warning) => (
        <Text
          key={warning}
          as="p"
          className="mt-2 text-[var(--pp-color-error-content)]"
          textRole="caption"
        >
          {diagnosticMessage(warningDisplayKey(warning))}
        </Text>
      ))}
    </div>
  );
}

function CandidateCard({
  candidate,
  index,
}: {
  readonly candidate: PlaceCandidate;
  readonly index: number;
}) {
  return (
    <Surface
      as="article"
      className="rounded-[var(--pp-radius-lg)] border border-[var(--pp-color-border-subtle)] p-5"
    >
      <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
        <div>
          <Text
            as="p"
            className="tracking-[0.12em] text-[var(--pp-color-focus-ring)] uppercase"
            textRole="caption"
          >
            검증되지 않은 초안
          </Text>
          <Text as="h3" className="mt-1" textRole="title">
            장소 후보 {index + 1}
          </Text>
        </div>
        <Text
          as="span"
          className="rounded-full bg-[var(--pp-color-canvas)] px-3 py-1 text-[var(--pp-color-content-secondary)]"
          textRole="caption"
        >
          {candidate.candidateId}
        </Text>
      </div>

      {CANDIDATE_FIELDS.map(({ key, label }) => (
        <CandidateField key={key} field={candidate[key]} label={label} />
      ))}
    </Surface>
  );
}

function ResponseDetails({ response }: { readonly response: ExtractionPreviewResponse }) {
  const caption = response.document?.caption ?? null;
  const resolvedType = response.document?.resolvedContentType ?? '확인 전';

  return (
    <div className="mt-6 grid gap-5">
      <Surface
        as="section"
        className="rounded-[var(--pp-radius-lg)] border border-[var(--pp-color-border-subtle)] p-5"
      >
        <div className="grid gap-4">
          <div>
            <Text as="p" className="text-[var(--pp-color-content-secondary)]" textRole="caption">
              입력 경로
            </Text>
            <Text as="p" className="mt-1" textRole="label">
              {response.input.inputRouteKind}
            </Text>
          </div>
          <div>
            <Text as="p" className="text-[var(--pp-color-content-secondary)]" textRole="caption">
              획득된 콘텐츠 유형
            </Text>
            <Text as="p" className="mt-1" textRole="label">
              {resolvedType}
            </Text>
          </div>
        </div>
      </Surface>

      <section className="grid gap-3" aria-label="처리 단계 상태">
        <StageCard label="획득" outcome={response.acquisition} />
        <StageCard label="정리" outcome={response.cleanup} />
        <StageCard label="추출" outcome={response.extraction} />
      </section>

      <Surface
        as="section"
        className="rounded-[var(--pp-radius-lg)] border border-[var(--pp-color-border-subtle)] p-5"
      >
        <div className="flex flex-wrap items-center justify-between gap-2">
          <Text as="h3" textRole="title">
            원본 Caption
          </Text>
          <Text
            as="span"
            className="rounded-full bg-[var(--pp-color-canvas)] px-3 py-1 text-[var(--pp-color-content-secondary)]"
            textRole="caption"
          >
            {caption?.status ?? 'NOT_COLLECTED'}
          </Text>
        </div>
        {caption?.text == null ? (
          <Text as="p" className="mt-4 text-[var(--pp-color-content-secondary)]" textRole="body">
            Caption을 표시할 수 없습니다.
          </Text>
        ) : (
          <Text
            as="p"
            className="mt-4 max-h-[30rem] overflow-auto rounded-[var(--pp-radius-md)] bg-[var(--pp-color-canvas)] p-4 break-words whitespace-pre-wrap"
            textRole="body"
          >
            {caption.text}
          </Text>
        )}
      </Surface>

      {response.warningCodes.map((warning) => (
        <Surface
          key={warning}
          as="aside"
          className="rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] p-4"
        >
          <Text as="p" textRole="body">
            {diagnosticMessage(warningDisplayKey(warning))}
          </Text>
        </Surface>
      ))}

      {response.places.length === 0 ? null : (
        <section className="grid gap-4" aria-label="장소 후보">
          {response.places.map((candidate, index) => (
            <CandidateCard
              key={`${response.requestId}:${candidate.candidateId}`}
              candidate={candidate}
              index={index}
            />
          ))}
        </section>
      )}
    </div>
  );
}

export function UrlPreviewScreen() {
  const router = useRouter();
  const auth = useAuth();
  const coordinatorRef = useRef<ReturnType<typeof createPreviewRequestCoordinator> | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const resultHeadingRef = useRef<HTMLHeadingElement>(null);
  const [rawUrl, setRawUrl] = useState('');
  const [localState, setLocalState] = useState<'EMPTY' | 'LOADING' | 'SOURCE_FAILED'>('EMPTY');
  const [response, setResponse] = useState<ExtractionPreviewResponse | null>(null);
  const [transportErrorKey, setTransportErrorKey] = useState<string | null>(null);
  const [transportRetryable, setTransportRetryable] = useState(false);

  if (coordinatorRef.current === null) {
    coordinatorRef.current = createPreviewRequestCoordinator();
  }

  const presentation = useMemo(
    () => createPreviewPresentation(localState, response, transportErrorKey, transportRetryable),
    [localState, response, transportErrorKey, transportRetryable],
  );

  useEffect(() => {
    if (presentation.state === 'EMPTY' || presentation.state === 'LOADING') {
      return;
    }
    resultHeadingRef.current?.focus();
  }, [presentation.state, response, transportErrorKey]);

  useEffect(
    () => () => {
      coordinatorRef.current?.invalidate();
    },
    [],
  );

  const clearPreview = useCallback(() => {
    coordinatorRef.current?.invalidate();
    setRawUrl('');
    setResponse(null);
    setTransportErrorKey(null);
    setTransportRetryable(false);
    setLocalState('EMPTY');
  }, []);

  const submit = useCallback(
    async (submittedUrl: string) => {
      if (submittedUrl.trim().length === 0) {
        return;
      }

      const coordinator = coordinatorRef.current!;
      const lease = coordinator.begin();
      const principalEpoch = auth.currentPrincipalEpoch();
      setResponse(null);
      setTransportErrorKey(null);
      setTransportRetryable(false);
      setLocalState('LOADING');

      try {
        const nextResponse = await requestExtractionPreview(submittedUrl, lease.signal);

        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentPrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearPreview();
          return;
        }
        if (!requestIsCurrent) {
          return;
        }
        setResponse(nextResponse);
        setRawUrl('');
        setLocalState('EMPTY');
      } catch (error) {
        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentPrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearPreview();
          return;
        }
        if (isAbortError(error) || !requestIsCurrent) {
          return;
        }
        setResponse(null);
        setTransportErrorKey(
          error instanceof PreviewTransportError ? error.displayKey : 'UNKNOWN_DIAGNOSTIC',
        );
        setTransportRetryable(error instanceof PreviewTransportError ? error.retryable : true);
        setLocalState('SOURCE_FAILED');
      }
    },
    [auth, clearPreview],
  );

  const handleSubmit = useCallback(() => {
    void submit(rawUrl);
  }, [rawUrl, submit]);

  const handleRetry = useCallback(() => {
    const retryUrl = response?.input.normalizedUrl ?? rawUrl;
    if (retryUrl == null) {
      return;
    }
    void submit(retryUrl);
  }, [rawUrl, response, submit]);

  const handleChangeUrl = useCallback(() => {
    clearPreview();
    requestAnimationFrame(() => inputRef.current?.focus());
  }, [clearPreview]);

  const handleClose = useCallback(() => {
    clearPreview();
    router.push('/');
  }, [clearPreview, router]);

  const responseActions = new Set(presentation.actions);
  const isLoading = presentation.state === 'LOADING';
  const terminal = !['EMPTY', 'LOADING'].includes(presentation.state);

  return (
    <main
      id="main-content"
      className="flex-1 bg-[var(--pp-color-canvas)] px-4 py-5 text-[var(--pp-color-content-primary)]"
    >
      <div className="w-full">
        <Surface as="header" className="pp-chrome-panel rounded-[var(--pp-radius-lg)] p-5 sm:p-7">
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div>
              <Text
                as="p"
                className="tracking-[0.16em] text-[var(--pp-color-focus-ring)] uppercase"
                textRole="caption"
              >
                PinPop URL Preview
              </Text>
              <Text as="h1" className="mt-2 tracking-[-0.04em]" textRole="title">
                Instagram 장소 후보 Preview
              </Text>
            </div>
            <Link
              href="/"
              className="inline-flex min-h-11 min-w-11 items-center justify-center rounded-[var(--pp-radius-md)] border border-[var(--pp-color-focus-ring)] px-4 font-bold text-[var(--pp-color-focus-ring)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
            >
              지도 화면
            </Link>
          </div>

          <Surface
            as="aside"
            className="mt-6 rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-success-surface)] p-4"
          >
            <Text as="p" textRole="label">
              제출 전 공개 처리 안내
            </Text>
            <Text as="p" className="mt-2 text-[var(--pp-color-content-secondary)]" textRole="body">
              {PUBLIC_PROCESSING_NOTICE}
            </Text>
          </Surface>

          <form
            className="mt-6 grid gap-4"
            onSubmit={(event) => {
              event.preventDefault();
              handleSubmit();
            }}
          >
            <label className="grid gap-2" htmlFor="url-preview-input">
              <Text as="span" textRole="label">
                공개 Instagram 게시물 또는 릴스 URL
              </Text>
              <input
                ref={inputRef}
                id="url-preview-input"
                type="url"
                inputMode="url"
                autoComplete="off"
                required
                value={rawUrl}
                placeholder="https://www.instagram.com/reel/..."
                className="min-h-12 w-full rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-surface)] px-4 text-base text-[var(--pp-color-content-primary)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                onChange={(event) => setRawUrl(event.target.value)}
              />
            </label>

            <div className="flex flex-wrap gap-3">
              <Button type="submit" size="lg" variant="primary">
                {isLoading ? '새 URL로 다시 요청' : '장소 후보 보기'}
              </Button>
              <Button type="button" size="lg" variant="tertiary" onClick={handleClose}>
                닫기
              </Button>
            </div>
          </form>
        </Surface>

        <p className="sr-only" role="status" aria-live="polite" aria-atomic="true">
          {isLoading ? `${presentation.title}. ${presentation.message}` : ''}
        </p>

        <section className="mt-5" aria-busy={isLoading}>
          <Surface className="pp-chrome-panel rounded-[var(--pp-radius-lg)] p-5 sm:p-7">
            <h2
              ref={resultHeadingRef}
              tabIndex={terminal ? -1 : undefined}
              className="pp-text pp-text--title"
            >
              {presentation.title}
            </h2>
            <Text as="p" className="mt-3 text-[var(--pp-color-content-secondary)]" textRole="body">
              {presentation.message}
            </Text>

            {transportErrorKey === null ? null : (
              <Text
                as="p"
                className="mt-4 rounded-[var(--pp-radius-md)] bg-[var(--pp-color-error-surface)] p-4 text-[var(--pp-color-error-content)]"
                textRole="body"
              >
                {diagnosticMessage(transportErrorKey)}
              </Text>
            )}

            {presentation.limitReached ? (
              <Text
                as="p"
                className="mt-4 rounded-[var(--pp-radius-md)] bg-[var(--pp-color-success-surface)] p-4"
                textRole="body"
              >
                {CANDIDATE_LIMIT_NOTICE}
              </Text>
            ) : null}

            {response === null ? null : <ResponseDetails response={response} />}

            {terminal ? (
              <div className="mt-6 flex flex-wrap gap-3" aria-label="Preview 동작" role="group">
                {responseActions.has('RETRY') ? (
                  <Button type="button" variant="primary" onClick={handleRetry}>
                    다시 시도
                  </Button>
                ) : null}
                {responseActions.has('CHANGE_URL') ? (
                  <Button type="button" variant="secondary" onClick={handleChangeUrl}>
                    URL 바꾸기
                  </Button>
                ) : null}
                {responseActions.has('OPEN_SOURCE') && response !== null ? (
                  <a
                    href={response.input.normalizedUrl}
                    target="_blank"
                    rel="noreferrer noopener"
                    className="inline-flex min-h-11 min-w-11 items-center justify-center rounded-[var(--pp-radius-md)] border border-[var(--pp-color-focus-ring)] px-4 font-bold text-[var(--pp-color-focus-ring)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                  >
                    원본 열기
                  </a>
                ) : null}
                <Button type="button" variant="tertiary" onClick={handleClose}>
                  닫기
                </Button>
              </div>
            ) : null}
          </Surface>
        </section>
      </div>
    </main>
  );
}
