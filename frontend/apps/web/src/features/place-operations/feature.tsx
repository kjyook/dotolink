'use client';

import Link from 'next/link';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  useAuth,
  type CommunicationOwner,
  type CommunicationQuery,
  type WebCommunicationPort,
  type WebCommunicationResult,
} from '../auth';
import {
  CommunicationEmpty,
  CommunicationError,
  communicationButton,
  communicationField,
  communicationPrimary,
  communicationSecondary,
} from '../support';
import {
  BATCH_KEY,
  PLACE_FILTERS,
  type PlaceBatch,
  type PlaceDetail,
  type PlaceFilter,
  type PlacePage,
  type PlaceRow,
} from './wire';

const filtersLabel: Readonly<Record<PlaceFilter, string>> = {
  ALL: '전체',
  IMAGE_ONLY_FAILED: '사진만 실패',
  TEXT_FAILED: '정보 보강 실패',
  BOTH_FAILED: '정보·사진 모두 실패',
  WAITING: '대기 중',
  RUNNING: '처리 중',
  EMPTY: '결과 없음',
  NOT_REQUESTED: '보존된 실행 이력 없음',
  COMPLETE: '완료',
};
const statusLabel: Readonly<Record<string, string>> = {
  PENDING: '대기',
  PROCESSING: '처리 중',
  RETRY_WAIT: '다시 확인 대기',
  READY: '완료',
  PARTIAL: '일부 완료',
  EMPTY: '결과 없음',
  FAILED: '실패',
  SKIPPED: '건너뜀',
  WAITING: '대기 중',
  ADMITTED: '처리 접수',
  SATISFIED: '처리 완료',
  BLOCKED: '재시도 불가',
  CANCELLED: '취소됨',
  UNKNOWN: '결과 미확정',
  UNAVAILABLE: '조회 불가',
};
const reasons: Readonly<Record<string, string>> = {
  ALREADY_COMPLETE: '이미 사용할 수 있는 정보와 사진이 있어요.',
  ALREADY_QUEUED: '이미 처리 중인 작업에 합쳤어요.',
  STALE_SELECTION: '장소 상태가 바뀌었어요. 목록을 다시 불러와 선택해 주세요.',
  SOURCE_NOT_ALLOWED: '지금 사용할 수 있는 장소 정보가 없어요.',
  RIGHTS_REVOKED: '장소 정보 사용 권한이 바뀌었어요.',
  UNKNOWN_EXECUTION: '이전 실행 결과가 확인되지 않아 다시 접수할 수 없어요.',
  COOLDOWN: '다시 접수할 수 있는 시간이 아직 되지 않았어요.',
  OPERATOR_BACKLOG_FULL: '운영자 대기열 20건이 찼어요. 처리 완료 후 다시 선택해 주세요.',
  ADMISSION_PAUSED: '새 작업 시작이 잠시 보류됐어요.',
  WORKER_UNAVAILABLE: '처리 준비가 되면 다시 확인해요.',
  GLOBAL_CAPACITY: '처리 자리가 날 때까지 기다려요.',
  GLOBAL_QUOTA: '처리 한도가 다시 열릴 때까지 기다려요.',
  EPOCH_CHANGED: '장소 데이터가 갱신됐어요.',
  OPERATOR_REVOKED: '접수한 운영자의 권한이 철회됐어요.',
  MISSING: '이 요청의 현재 진행 상태를 확인할 수 없어요.',
  SOURCE_INCOMPLETE: '원본 정보가 충분하지 않아요.',
  IDENTITY_UNVERIFIED: '같은 장소인지 확인할 수 없어요.',
  ACCESS_BLOCKED: '원본에 접근할 수 없어요.',
  PROVIDER_UNAVAILABLE: '외부 서비스에서 응답을 받지 못했어요.',
  BUDGET_EXHAUSTED: '이 작업의 호출 한도에 도달했어요.',
  DEADLINE: '처리 가능 시간이 끝났어요.',
  INTERNAL_FAILURE: '처리 중 문제가 발생했어요.',
  ATTEMPT_EXHAUSTED: '이 작업에서 가능한 시도를 모두 사용했어요.',
  RESULT_TOO_LARGE: '결과가 너무 커서 저장하지 못했어요.',
  CAPABILITY_EXPIRED: '장소 정보 사용 기간이 끝났어요.',
  STALE_TARGET: '처리 중 장소 정보가 바뀌었어요.',
};
type Filters = Readonly<{
  q: string;
  status: PlaceFilter;
  retryableOnly: boolean;
  from: string;
  to: string;
}>;
const initial: Filters = { q: '', status: 'ALL', retryableOnly: false, from: '', to: '' };
type Pending = Readonly<{ key: string; id: string; body: string }>;
const empty: PlacePage = { items: [], nextCursor: null };

function query(filters: Filters, cursor: string | null): CommunicationQuery {
  const values: [string, string][] = [['status', filters.status]];
  if (filters.q.trim()) values.push(['q', filters.q.trim()]);
  if (filters.retryableOnly) values.push(['retryableOnly', 'true']);
  if (filters.from) values.push(['updatedFrom', filters.from + 'T00:00:00Z']);
  if (filters.to)
    values.push([
      'updatedTo',
      new Date(Date.parse(filters.to + 'T00:00:00Z') + 86_400_000).toISOString(),
    ]);
  if (cursor) values.push(['cursor', cursor]);
  return values;
}
const text = (row: PlaceRow) =>
  row.name ?? '현재 표시 가능한 장소 정보 없음 · ' + row.publicPlaceId;
const mode = (row: PlaceRow) =>
  row.expectedMode === 'PHOTO_REPAIR' ? '사진만 다시 가져오기' : '정보와 사진 다시 보강';
const status = (value: string | null) => (value === null ? '—' : (statusLabel[value] ?? '—'));
const reason = (value: string | null) =>
  value === null ? '' : (reasons[value] ?? '상태를 다시 확인해 주세요.');
const time = (value: string | null) =>
  value === null ? '—' : new Date(value).toLocaleString('ko-KR');
function errorMessage(result: WebCommunicationResult): string {
  if (result.kind === 'auth') return '로그인 상태를 확인해 주세요.';
  if (result.kind === 'response') {
    if (
      result.status === 400 &&
      typeof result.body === 'object' &&
      result.body !== null &&
      'code' in result.body &&
      result.body.code === 'INVALID_CURSOR'
    )
      return '조회 기준이 변경됐어요. 조회를 눌러 첫 페이지부터 다시 불러와 주세요.';
    if (result.status === 403) return '이 계정에는 장소 관리 권한이 없어요.';
    if (result.status === 404) return '장소 관리 기능이나 접수 결과를 찾을 수 없어요.';
    if (result.status === 409)
      return '접수 번호를 다시 사용할 수 없어요. 목록을 새로 불러와 주세요.';
  }
  return '정보를 불러오지 못했어요. 잠시 후 다시 확인해 주세요.';
}

export function PlaceOperationsScreen() {
  const auth = useAuth();
  const port = auth.communication;
  const ready =
    auth.state.kind === 'authenticated' &&
    !auth.state.account.policyAcceptanceRequired &&
    !auth.pendingLoginTutorial;
  const owner = useRef<CommunicationOwner | null>(null);
  const listCall = useRef<AbortController | null>(null);
  const detailCall = useRef<AbortController | null>(null);
  const batchCall = useRef<AbortController | null>(null);
  const busy = useRef(false);
  const pending = useRef<Pending | null>(null);
  const [page, setPage] = useState<PlacePage>(empty);
  const [continued, setContinued] = useState(false);
  const [filters, setFilters] = useState(initial);
  const [applied, setApplied] = useState(initial);
  const [selected, setSelected] = useState<PlaceRow[]>([]);
  const [confirmation, setConfirmation] = useState<PlaceRow[] | null>(null);
  const [detail, setDetail] = useState<PlaceDetail | null>(null);
  const [batch, setBatch] = useState<PlaceBatch | null>(null);
  const [unknown, setUnknown] = useState<Pending | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [sending, setSending] = useState(false);
  const confirmationHeading = useRef<HTMLHeadingElement>(null);

  const owns = useCallback(
    (transport: WebCommunicationPort, current: CommunicationOwner) =>
      owner.current === current && transport.checkOwner(current),
    [],
  );
  const load = useCallback(
    async (
      transport: WebCommunicationPort,
      current: CommunicationOwner,
      filter: Filters,
      cursor: string | null,
    ) => {
      listCall.current?.abort();
      const controller = new AbortController();
      listCall.current = controller;
      setLoading(true);
      setError(null);
      try {
        const result = await transport.request(
          { kind: 'operator-places', query: query(filter, cursor) },
          controller.signal,
          current,
        );
        if (controller.signal.aborted || !owns(transport, current)) return;
        if (result.kind === 'response' && result.status === 200) {
          setPage(result.body as PlacePage);
          setContinued(cursor !== null);
          setApplied(filter);
        } else {
          setPage(empty);
          setSelected([]);
          setError(errorMessage(result));
        }
      } catch {
        if (!controller.signal.aborted && owns(transport, current))
          setError('조회 범위와 검색어를 다시 확인해 주세요.');
      } finally {
        if (listCall.current === controller && owns(transport, current)) setLoading(false);
      }
    },
    [owns],
  );

  useEffect(() => {
    let active = true;
    const reset = () => {
      owner.current = null;
      listCall.current?.abort();
      detailCall.current?.abort();
      batchCall.current?.abort();
      busy.current = false;
      pending.current = null;
      setPage(empty);
      setContinued(false);
      setSelected([]);
      setConfirmation(null);
      setDetail(null);
      setBatch(null);
      setUnknown(null);
      setLoading(false);
      setSending(false);
      setError(null);
      setFilters(initial);
      setApplied(initial);
    };
    reset();
    if (!ready || !port) return;
    const unregister = port.registerCleanup({}, reset);
    const preparation = Promise.resolve().then(() => {
      if (!active) return null;
      setLoading(true);
      return port.prepare();
    });
    void preparation.then(
      (current) => {
        if (!active) return;
        if (current === null || !port.checkOwner(current)) {
          setLoading(false);
          setError('로그인 상태를 확인하지 못했어요.');
          return;
        }
        owner.current = current;
        void load(port, current, initial, null);
      },
      () => {
        if (active) {
          setLoading(false);
          setError('로그인 상태를 확인하지 못했어요.');
        }
      },
    );
    return () => {
      active = false;
      unregister();
      owner.current = null;
      listCall.current?.abort();
      detailCall.current?.abort();
      batchCall.current?.abort();
    };
  }, [auth.principalEpoch, load, port, ready]);
  useEffect(() => {
    if (confirmation) confirmationHeading.current?.focus();
  }, [confirmation]);

  function change<K extends keyof Filters>(key: K, value: Filters[K]) {
    setFilters((current) => ({ ...current, [key]: value }));
    setSelected([]);
    setConfirmation(null);
  }

  async function openDetail(row: PlaceRow) {
    const current = owner.current;
    if (!port || !current || !owns(port, current)) return;
    detailCall.current?.abort();
    const controller = new AbortController();
    detailCall.current = controller;
    setDetail(null);
    const result = await port.request(
      { kind: 'operator-place', id: row.publicPlaceId },
      controller.signal,
      current,
    );
    if (controller.signal.aborted || !owns(port, current)) return;
    if (result.kind === 'response' && result.status === 200) setDetail(result.body as PlaceDetail);
    else setError(errorMessage(result));
  }

  async function runBatch(action: 'submit' | 'same' | 'status') {
    const current = owner.current;
    if (!port || !current || !owns(port, current) || busy.current) return;
    busy.current = true;
    setSending(true);
    setError(null);
    const controller = new AbortController();
    batchCall.current = controller;
    const live = () => !controller.signal.aborted && owns(port, current);
    const accept = (value: PlaceBatch) => {
      setBatch(value);
      setConfirmation(null);
      setSelected([]);
      pending.current = null;
      setUnknown(null);
    };
    try {
      if (action === 'submit') {
        if (pending.current || !confirmation?.length) return;
        const key = (await port.createKey(current)).replace(/^support-v1\./u, 'ops-enrich-v1.');
        if (!live()) return;
        if (!BATCH_KEY.test(key)) throw new Error('Invalid operation key');
        const body = JSON.stringify({
          selections: confirmation.map(({ publicPlaceId, selectionVersion }) => ({
            publicPlaceId,
            selectionVersion,
          })),
        });
        pending.current = { key, id: key.slice(-36), body };
      }
      const saved = pending.current;
      const id = saved?.id ?? batch?.batchId;
      if (!id) return;
      const read = () =>
        port.request({ kind: 'operator-enrichment-batch', id }, controller.signal, current);
      let result =
        action === 'status'
          ? await read()
          : saved
            ? await port.request(
                { kind: 'operator-enrichment-submit', body: saved.body, key: saved.key },
                controller.signal,
                current,
              )
            : null;
      if (result === null || !live()) return;
      const unclear =
        action !== 'status' &&
        ((result.kind === 'transport' && result.outcomeUnknown) ||
          (result.kind === 'response' && result.status >= 500));
      if (unclear) {
        result = await read(); // read the preassigned batch ID; never automatically POST again
        if (!live()) return;
      }
      if (result.kind === 'response' && result.status === 200) {
        accept(result.body as PlaceBatch);
      } else if (saved && (unclear || action === 'status')) {
        setUnknown(saved);
        setConfirmation(null);
        setError('접수 여부를 아직 확인하지 못했어요. 같은 접수 번호로 다시 확인해 주세요.');
      } else {
        pending.current = null;
        setUnknown(null);
        setConfirmation(null);
        setError(errorMessage(result));
      }
    } catch {
      if (!live()) return;
      if (pending.current) setUnknown(pending.current);
      setConfirmation(null);
      setError('요청을 확인하지 못했어요. 접수 번호가 있으면 같은 번호로 다시 확인해 주세요.');
    } finally {
      if (batchCall.current === controller && live()) {
        busy.current = false;
        setSending(false);
      }
    }
  }

  return (
    <main
      id="main-content"
      className="mx-auto grid w-full max-w-5xl content-start gap-4 px-4 pt-3 pb-10 text-[#1e1b18]"
    >
      <header className="flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-xl font-bold">장소 관리</h1>
        <Link className={communicationButton} prefetch={false} href="/ops/support">
          문의·공지 운영함
        </Link>
      </header>
      {!ready ? <CommunicationEmpty>운영 계정으로 로그인해 주세요.</CommunicationEmpty> : null}
      {error ? <CommunicationError>{error}</CommunicationError> : null}
      {loading ? <p role="status">장소를 불러오는 중이에요.</p> : null}
      {ready ? (
        <>
          <form
            onSubmit={(event) => {
              event.preventDefault();
              const current = owner.current;
              if (port && current && !busy.current) {
                setSelected([]);
                setDetail(null);
                void load(port, current, filters, null);
              }
            }}
          >
            <fieldset
              disabled={sending || confirmation !== null}
              className="grid gap-3 rounded-2xl bg-white p-4 sm:grid-cols-2"
            >
              <legend className="font-bold">조회 조건</legend>
              <label className="grid gap-1 text-sm">
                이름 또는 주소
                <input
                  className={communicationField}
                  value={filters.q}
                  maxLength={100}
                  onChange={(event) => change('q', event.target.value)}
                />
              </label>
              <label className="grid gap-1 text-sm">
                상태
                <select
                  aria-label="상태"
                  className={communicationField}
                  value={filters.status}
                  onChange={(event) => change('status', event.target.value as PlaceFilter)}
                >
                  {PLACE_FILTERS.map((value) => (
                    <option key={value} value={value}>
                      {filtersLabel[value]}
                    </option>
                  ))}
                </select>
              </label>
              <label className="grid gap-1 text-sm">
                변경 시작일 (UTC)
                <input
                  className={communicationField}
                  type="date"
                  value={filters.from}
                  onChange={(event) => change('from', event.target.value)}
                />
              </label>
              <label className="grid gap-1 text-sm">
                변경 종료일 (UTC)
                <input
                  className={communicationField}
                  type="date"
                  value={filters.to}
                  onChange={(event) => change('to', event.target.value)}
                />
              </label>
              <label className="flex items-center gap-2 text-sm">
                <input
                  type="checkbox"
                  checked={filters.retryableOnly}
                  onChange={(event) => change('retryableOnly', event.target.checked)}
                />{' '}
                재시도 가능한 장소만
              </label>
              <button type="submit" className={communicationSecondary} disabled={loading}>
                조회
              </button>
            </fieldset>
          </form>
          <p className="text-sm text-slate-600">
            ‘보존된 실행 이력 없음’은 처음 실행하지 않은 장소와 과거 이력이 정리된 장소를 구분하지
            않아요.
          </p>
          <section aria-label="장소 목록" className="grid gap-3">
            {!loading && !error && page.items.length === 0 ? (
              <CommunicationEmpty>
                {continued ? '마지막 페이지입니다.' : '조건에 맞는 장소 없음'}
              </CommunicationEmpty>
            ) : null}
            <ul className="grid gap-2">
              {page.items.map((row) => {
                const checked = selected.some((item) => item.publicPlaceId === row.publicPlaceId);
                return (
                  <li className="grid gap-1 rounded-xl bg-white p-3" key={row.publicPlaceId}>
                    <div className="flex flex-wrap items-center gap-2">
                      <input
                        type="checkbox"
                        aria-label={text(row) + ' 재시도 선택'}
                        checked={checked}
                        disabled={
                          !row.retryEligible ||
                          (!checked && selected.length >= 10) ||
                          sending ||
                          confirmation !== null ||
                          unknown !== null
                        }
                        onChange={(event) => {
                          const on = event.target.checked;
                          setSelected((items) =>
                            on
                              ? items.length < 10 &&
                                !items.some((item) => item.publicPlaceId === row.publicPlaceId)
                                ? [...items, row]
                                : items
                              : items.filter((item) => item.publicPlaceId !== row.publicPlaceId),
                          );
                        }}
                      />
                      <button
                        type="button"
                        className="text-left font-bold underline"
                        onClick={() => void openDetail(row)}
                      >
                        {text(row)}
                      </button>
                      <span className="text-sm">
                        {row.status === 'ALL' ? '기타 상태' : filtersLabel[row.status]}
                      </span>
                    </div>
                    {row.address ? <p className="text-sm">{row.address}</p> : null}
                    <p className="text-sm">
                      정보 {status(row.textStatus)} · 사진 {status(row.imageStatus)} · 표시 사진{' '}
                      {row.displayableImageCount}장
                    </p>
                    {row.retryEligible ? (
                      <p className="text-sm">{mode(row)}</p>
                    ) : (
                      <p className="text-sm">{reason(row.retryBlockedReason)}</p>
                    )}
                    {row.retryAfter ? (
                      <p className="text-sm">다시 접수 가능: {time(row.retryAfter)}</p>
                    ) : null}
                  </li>
                );
              })}
            </ul>
            {page.nextCursor ? (
              <button
                type="button"
                className={communicationSecondary}
                disabled={loading || sending || confirmation !== null}
                onClick={() => {
                  const current = owner.current;
                  if (port && current) void load(port, current, applied, page.nextCursor);
                }}
              >
                다음 페이지
              </button>
            ) : null}
            <p role="status">{selected.length}/10곳 선택</p>
            <button
              type="button"
              className={communicationPrimary}
              disabled={!selected.length || sending || unknown !== null || confirmation !== null}
              onClick={() => setConfirmation([...selected])}
            >
              선택한 장소 재시도
            </button>
          </section>
          {confirmation ? (
            <section
              className="grid gap-3 rounded-2xl bg-white p-4"
              aria-labelledby="place-confirm"
            >
              <h2 id="place-confirm" ref={confirmationHeading} tabIndex={-1} className="font-bold">
                재시도할 장소 확인
              </h2>
              <p>아래 작업을 다시 접수하면 외부 서비스 호출 비용이 발생할 수 있어요.</p>
              <ul>
                {confirmation.map((row) => (
                  <li key={row.publicPlaceId}>
                    {text(row)} · {mode(row)}
                    {row.name ? <span className="block text-sm">{row.publicPlaceId}</span> : null}
                  </li>
                ))}
              </ul>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  className={communicationSecondary}
                  disabled={sending}
                  onClick={() => setConfirmation(null)}
                >
                  취소
                </button>
                <button
                  type="button"
                  className={communicationPrimary}
                  disabled={sending}
                  onClick={() => void runBatch('submit')}
                >
                  재시도 접수
                </button>
              </div>
            </section>
          ) : null}
          {unknown ? (
            <section className="grid gap-2 rounded-2xl bg-white p-4" aria-label="접수 확인">
              <p>접수 번호: {unknown.id}</p>
              <button
                type="button"
                className={communicationSecondary}
                disabled={sending}
                onClick={() => void runBatch('status')}
              >
                접수 결과 확인
              </button>
              <button
                type="button"
                className={communicationSecondary}
                disabled={sending}
                onClick={() => void runBatch('same')}
              >
                같은 번호로 다시 접수
              </button>
            </section>
          ) : null}
          {batch ? (
            <section className="grid gap-2 rounded-2xl bg-white p-4" aria-label="배치 결과">
              <h2 className="font-bold">접수 결과</h2>
              <p>접수 번호: {batch.batchId}</p>
              <ul className="grid gap-2">
                {batch.acceptance.map((item) => {
                  const progress = batch.currentProgress.find(
                    (row) => row.publicPlaceId === item.publicPlaceId,
                  );
                  return (
                    <li key={item.publicPlaceId} className="break-all">
                      {item.publicPlaceId}:{' '}
                      {item.status === 'ACCEPTED'
                        ? '접수됨'
                        : item.status === 'ALREADY_QUEUED'
                          ? '기존 작업에 합침'
                          : '건너뜀'}
                      {item.reason ? ' · ' + reason(item.reason) : ''}
                      {progress
                        ? ' · ' +
                          status(progress.state) +
                          (progress.reason ? ' · ' + reason(progress.reason) : '')
                        : ''}
                    </li>
                  );
                })}
              </ul>
              <button
                type="button"
                className={communicationSecondary}
                disabled={sending || unknown !== null}
                onClick={() => void runBatch('status')}
              >
                진행 상태 새로고침
              </button>
            </section>
          ) : null}
          {detail ? (
            <section className="grid gap-2 rounded-2xl bg-white p-4" aria-label="보강 상세">
              <h2 className="font-bold">{text(detail.current)} 보강 상태</h2>
              <p>
                현재: 정보 {status(detail.current.textStatus)} · 사진{' '}
                {status(detail.current.imageStatus)}
              </p>
              <p>
                접수 {time(detail.current.queuedAt)} · 시작 {time(detail.current.startedAt)} · 사진
                게시 {time(detail.current.imagePublishedAt)}
              </p>
              {detail.lastTerminalSummary ? (
                <p>
                  최근 종료: {time(detail.lastTerminalSummary.terminalAt)} · 정보{' '}
                  {status(detail.lastTerminalSummary.textStatus)} · 사진{' '}
                  {status(detail.lastTerminalSummary.imageStatus)}{' '}
                  {reason(detail.lastTerminalSummary.terminalReason)}
                </p>
              ) : null}
              {detail.traceAvailable ? <p>운영 로그 연계 가능</p> : null}
              <button
                type="button"
                className={communicationSecondary}
                onClick={() => setDetail(null)}
              >
                상세 닫기
              </button>
            </section>
          ) : null}
        </>
      ) : null}
    </main>
  );
}
