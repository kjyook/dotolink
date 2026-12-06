import { projectClientManualRows, confirmClientManualDraft, type ClientManualSearchResponse, type ClientManualSearchDraft as ManualSearchDraft, type ClientManualSearchEvent as ManualSearchDraftEvent, type ClientManualSelection as ManualPlaceSelection } from '@pinpop/shared';
import type { ClientPlaceRow as PlaceResolutionRowViewModel } from '@pinpop/shared';
import type {NativeAuthRuntime} from '../auth/auth-runtime';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { composeLiveSearchQuery, createLivePlaceSearch, reduceLivePlaceSearch, sourceAddressRegion, type LivePlaceSearchEvent, confirmManualSearchDraft, createManualSearchDraft, projectManualPlaceRows, reduceManualSearchDraft, type PlaceSelectionState } from '@pinpop/shared';
import {
  PlaceRecoveryRequestError,
  requestManualPlaceSearch, requestNeutralManualSearch,
  type RequestContext,
} from './recovery-request';

export type NativeManualPlaceSelection = ManualPlaceSelection & {readonly mapSearchId?: string};

export function useManualPlaceRecovery({
  generation,
  sourceContext,
  sourceUrl,
  rows,
  selections,
  requestContext,
  onConfirmed,
  createRowId,
  mapSearch,
}: {
  generation: string;
  sourceContext?: { jobId: string; resultRevision: number } | null;
  sourceUrl: string | null;
  rows: readonly PlaceResolutionRowViewModel[];
  selections: PlaceSelectionState;
  requestContext: () => RequestContext;
  onConfirmed: (rowKey: string, candidateId: string) => void;
  createRowId: () => string;
  mapSearch?: NativeAuthRuntime['requestMapPlaceSearch'];
}) {
  const [committed, setCommitted] = useState<{
    generation: string;
    values: readonly NativeManualPlaceSelection[];
  }>({ generation, values: [] });
  const [draft, setDraft] = useState<ManualSearchDraft | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [addressHint, setAddressHint] = useState<string | null>(null);
  const [region, setRegion] = useState<string | null>(null);
  const regionRef = useRef<string | null>(null);
  const request = useRef<AbortController | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const dispatchState = useRef(createLivePlaceSearch());
  const session = useRef(0);
  const activeGeneration = useRef(generation);
  const liveDraft = useRef(draft);
  const drive = useRef<(event: LivePlaceSearchEvent) => void>(() => undefined);
  const updateDraft = useCallback((next: ManualSearchDraft | null) => {
    liveDraft.current = next;
    setDraft(next);
  }, []);
  useLayoutEffect(() => { activeGeneration.current = generation; }, [generation]);
  const manualSelections = useMemo(
    () => (committed.generation === generation ? committed.values : []),
    [committed, generation],
  );
  const projectedRows = projectClientManualRows(rows, manualSelections);
  const visibleDraft = draft?.generation === generation ? draft : null;
  const stop = useCallback(() => {
    session.current++;
    if (timer.current !== null) clearTimeout(timer.current);
    timer.current = null;
    request.current?.abort();
    request.current = null;
    dispatchState.current = { ...createLivePlaceSearch(), cooldownUntil: dispatchState.current.cooldownUntil };
  }, []);
  useEffect(() => {
    stop();
    dispatchState.current = createLivePlaceSearch();
    // Synchronize cancellation of the external search session with its source/auth lease.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    updateDraft(null);
    setMessage(null);
    setAddressHint(null);
    setRegion(null);
    regionRef.current = null;
    return stop;
  }, [generation, stop, updateDraft]);
  const close = useCallback(() => {
    stop();
    updateDraft(null);
    setMessage(null);
  }, [stop, updateDraft]);

  useLayoutEffect(() => {
    drive.current = (input) => {
      if (sourceUrl === null || liveDraft.current?.generation !== activeGeneration.current) return;
      const transition = reduceLivePlaceSearch(dispatchState.current, input);
      dispatchState.current = transition.state;
      if (timer.current !== null) clearTimeout(timer.current);
      timer.current = null;
      if (transition.state.dueAt !== null && transition.state.inFlight === null) {
        timer.current = setTimeout(() => drive.current({ type: 'TICK', now: Date.now() }),
          Math.max(0, transition.state.dueAt - Date.now()));
      }
      if (transition.dispatch === null) return;
      const current = liveDraft.current;
      if (!current) return;
      const pending = reduceManualSearchDraft(current, { type: 'SUBMIT' });
      if (pending.status !== 'SEARCHING') {
        updateDraft(pending);
        dispatchState.current = reduceLivePlaceSearch(dispatchState.current, {
          type: 'SETTLED', revision: transition.dispatch.revision, now: Date.now(),
        }).state;
        return;
      }
      updateDraft(pending);
      const controller = new AbortController();
      request.current = controller;
      const token = session.current;
      const revision = transition.dispatch.revision;
      let retryAfterSeconds: number | undefined;
      const context = requestContext();
      const search = context.placeProfile === 'NAVER_V1' ? requestNeutralManualSearch : requestManualPlaceSearch;
      const result = context.youtubeResult
        ? mapSearch?.(transition.dispatch.query, controller.signal).then(response => {
            if (response.kind !== 'success' || response.value.schemaVersion !== 'map-search.v3' ||
                response.value.dataEpoch !== context.dataEpoch) throw new PlaceRecoveryRequestError('UNAVAILABLE');
            const map = response.value;
            const candidates = map.results.flatMap(candidate => 'candidateId' in candidate ? [candidate] : []);
            return {schemaVersion: 'manual-place-search.v2' as const, profile: map.profile, dataEpoch: map.dataEpoch,
              searchId: map.searchId, status: candidates.length ? 'FOUND' as const : 'NO_RESULTS' as const,
              candidates, searchProof: map.selectionProof, expiresAt: map.expiresAt};
          }) ?? Promise.reject(new PlaceRecoveryRequestError('UNAVAILABLE'))
        : search(sourceUrl, transition.dispatch.query, controller.signal, context);
      void result
        .then((result) => {
          if (controller.signal.aborted || session.current !== token) return;
          const latest = liveDraft.current;
          if (latest?.generation === activeGeneration.current && latest.rowKey === pending.rowKey) {
            updateDraft(reduceManualSearchDraft(latest, {
              type: 'RESULT', generation: pending.generation, revision: pending.requestRevision, result,
            }));
          }
        })
        .catch((error: unknown) => {
          if (controller.signal.aborted || session.current !== token) return;
          if (error instanceof PlaceRecoveryRequestError) {
            retryAfterSeconds = error.retryAfterSeconds;
            if (retryAfterSeconds !== undefined)
              setMessage('검색 요청이 많아요. 잠시 후 다시 검색해 주세요.');
          }
          const code: ManualSearchDraft['error'] = error instanceof PlaceRecoveryRequestError
            && error.code !== 'AUTH_REQUIRED' && error.code !== 'IDEMPOTENCY_CONFLICT'
            && error.code !== 'SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE'
            ? error.code : 'UNAVAILABLE';
          const latest = liveDraft.current;
          if (latest?.generation === activeGeneration.current && latest.rowKey === pending.rowKey) {
            updateDraft(reduceManualSearchDraft(latest, {
              type: 'FAILED', generation: pending.generation, revision: pending.requestRevision, code, retryable: error instanceof PlaceRecoveryRequestError ? error.retryable : false,
            }));
          }
        })
        .finally(() => {
          if (session.current !== token) return;
          if (request.current === controller) request.current = null;
          drive.current({ type: 'SETTLED', revision, now: Date.now(), retryAfterSeconds });
        });
    };
  }, [mapSearch, requestContext, sourceUrl, updateDraft]);

  const open = useCallback((row: PlaceResolutionRowViewModel | null) => {
    if (sourceUrl === null) return;
    stop();
    setMessage(null);
    const original = row === null ? null : rows.find((item) => item.placeContextId === row.placeContextId);
    const address = original?.addressHint ?? null;
    const nextRegion = sourceAddressRegion(address);
    setAddressHint(address);
    setRegion(nextRegion);
    regionRef.current = nextRegion;
    const next = createManualSearchDraft<ClientManualSearchResponse>(generation, row?.placeContextId ?? `manual-${createRowId()}`,
      original?.captionPlaceName === '상호명 없음' ? (address ?? '')
        : (original?.captionPlaceName ?? row?.captionPlaceName ?? ''));
    updateDraft(next);
    drive.current({ type: 'OPEN', input: next.query, query: composeLiveSearchQuery(next.query, nextRegion), now: Date.now() });
  }, [createRowId, generation, rows, sourceUrl, stop, updateDraft]);
  const event = useCallback((value: ManualSearchDraftEvent) => {
    setMessage(null);
    const current = liveDraft.current;
    if (current?.generation !== activeGeneration.current) return;
    const next = reduceManualSearchDraft(current, value);
    updateDraft(next);
    if (value.type === 'EDIT')
      drive.current({ type: 'EDIT', input: value.query, query: composeLiveSearchQuery(value.query, regionRef.current), now: Date.now() });
  }, [updateDraft]);
  const search = useCallback(() => {
    const current = liveDraft.current;
    if (current?.generation !== activeGeneration.current) return;
    setMessage(dispatchState.current.cooldownUntil > Date.now()
      ? '검색 요청이 많아요. 잠시 후 다시 검색해 주세요.' : null);
    drive.current({ type: 'SUBMIT', input: current.query, query: composeLiveSearchQuery(current.query, regionRef.current), now: Date.now() });
  }, []);
  const composition = useCallback((active: boolean) => {
    if (active && liveDraft.current) {
      updateDraft(reduceManualSearchDraft(liveDraft.current, { type: 'EDIT', query: liveDraft.current.query }));
    }
    drive.current({ type: 'COMPOSITION', active, now: Date.now() });
  }, [updateDraft]);
  const editRegion = useCallback((value: string) => {
    regionRef.current = value;
    setRegion(value);
    if (liveDraft.current) event({ type: 'EDIT', query: liveDraft.current.query });
  }, [event]);
  const clearRegion = useCallback(() => {
    regionRef.current = null;
    setRegion(null);
    if (liveDraft.current) event({ type: 'EDIT', query: liveDraft.current.query });
  }, [event]);
  const apply = useCallback(() => {
    if (!visibleDraft) return;
    const others = projectedRows
      .filter((row) => row.placeContextId !== visibleDraft.rowKey)
      .flatMap((row) =>
        row.candidates.filter(
          (candidate) => candidate.candidateId === selections[row.placeContextId],
        ),
      )
      .map((candidate) => candidate.provider === 'KAKAO'
        ? candidate.placeUrl.slice(candidate.placeUrl.lastIndexOf('/') + 1) : candidate.candidateId);
    const selected = confirmClientManualDraft(visibleDraft, Date.now(), others);
    if (!selected) {
      setMessage(
        others.length >= 10
          ? '한 번에 최대 10곳을 선택할 수 있어요.'
          : '이미 선택한 장소이거나 검색 시간이 지났어요. 다시 확인해 주세요.',
      );
      return;
    }
    setCommitted({
      generation,
      values: [...manualSelections.filter((item) => item.rowKey !== selected.rowKey), {
        ...selected,
        ...(requestContext().youtubeResult && visibleDraft.result?.schemaVersion === 'manual-place-search.v2'
          ? {mapSearchId: visibleDraft.result.searchId}
          : sourceContext && rows.some(row => row.placeContextId === selected.rowKey)
            ? {sourceContext: {...sourceContext, placeContextId: selected.rowKey}} : {}),
      }],
    });
    onConfirmed(selected.rowKey, selected.candidate.candidateId);
    close();
  }, [close, generation, manualSelections, onConfirmed, projectedRows, requestContext, rows, selections, sourceContext, visibleDraft]);
  return {
    manualSelections,
    rows: projectedRows,
    draft: visibleDraft,
    addressHint,
    region,
    clearRegion,
    editRegion,
    composition,
    message,
    replacing:
      visibleDraft !== null && rows.some((row) => row.placeContextId === visibleDraft.rowKey),
    open,
    close,
    event,
    search,
    apply,
  };
}
