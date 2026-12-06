'use client';

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { collectRecoverySelections, createPlaceSelectionProofRequest,
  type ManualPlaceSelection, type PlaceResolutionRowViewModel, type PlaceSelectionState } from '@pinpop/shared';
import { createSourceInformationComparisonRequest, completeSourceInformationChoices, parseMixedSavedPlaceCardBatchRequest,
  type MixedSavedPlaceCardBatchRequest, type MixedSavedPlaceSelection, type SourceInformationComparison,
  type SourceInformationDecision } from '@pinpop/shared/saved-place-card';
import { requestPlaceSelectionProof, requestSourceInformationComparison, PlaceRecoveryRequestError,
  SourceInformationRequestError, type RequestContext } from './recovery-request';

type PreparedSave = Omit<MixedSavedPlaceCardBatchRequest, 'idempotencyKey'>;
type SelectedRow = { rowKey: string; candidateId: string; placeName: string; address: string };
type Pending = { lease: number; key: string; url: string; proof: string; comparison: SourceInformationComparison;
  rows: readonly SelectedRow[]; decisions: Readonly<Record<string, SourceInformationDecision>>; position: number };

function requestFor(value: Pending): PreparedSave | null {
  const choices = completeSourceInformationChoices(value.comparison, value.decisions);
  if (!choices) return null;
  let ordinal = 0;
  const selections = value.rows.map((row): MixedSavedPlaceSelection => {
    const item = value.comparison.items[ordinal];
    const sourceInformationChoice = choices[ordinal++];
    if (!item || item.candidateId !== row.candidateId || !sourceInformationChoice) throw new Error('Incomplete source comparison');
    return { origin: 'KAKAO_VERIFIED', candidateId: item.candidateId, sourceInformationChoice };
  });
  // Validate and copy now; the final save controller supplies its one idempotency key later.
  const parsed = parseMixedSavedPlaceCardBatchRequest({ url: value.url, saveProof: value.proof,
    selections, idempotencyKey: '00000000-0000-4000-8000-000000000210' });
  return { url: parsed.url, saveProof: parsed.saveProof, selections: parsed.selections };
}

/** The initial save owns one intent; the final comparison or all-new action submits it once. */
export function useSourceInformationSave({ generation, sourceUrl, rows, selections, manualSelections,
  automaticIds, baseSaveProof, requestContext, onSave }: {
  generation: string; sourceUrl: string | null; rows: readonly PlaceResolutionRowViewModel[]; selections: PlaceSelectionState;
  manualSelections: readonly ManualPlaceSelection[];
  automaticIds: Readonly<Record<string, string>>; baseSaveProof: string | null;
  requestContext: () => RequestContext; onSave: (request: PreparedSave) => void;
}) {
  const key = JSON.stringify([generation, sourceUrl, baseSaveProof, selections, manualSelections]);
  const liveKey = useRef(key);
  const intentSequence = useRef(0);
  const active = useRef<AbortController | null>(null);
  const cooldown = useRef(0);
  const submitted = useRef<string | null>(null);
  const [busyKey, setBusyKey] = useState<string | null>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  useLayoutEffect(() => { liveKey.current = key; }, [key]);
  const invalidate = useCallback(() => { intentSequence.current++; active.current?.abort(); active.current = null; setBusyKey(null); setPending(null); submitted.current = null; setMessage(null); }, []);
  // Synchronize cancellation of external proof/comparison requests with their source/auth lease.
  // eslint-disable-next-line react-hooks/set-state-in-effect
  useEffect(() => { invalidate(); return () => active.current?.abort(); }, [key, invalidate]);
  useEffect(() => { cooldown.current = 0; }, [generation]);
  const cancel = useCallback(() => { intentSequence.current++; active.current?.abort(); active.current = null; setBusyKey(null); setPending(null); setMessage(null); }, []);
  const submit = useCallback((request: PreparedSave, intentKey: string, lease: number) => {
    // Acquire submission synchronously, before controller/transport work or a React rerender.
    if (liveKey.current !== intentKey || intentSequence.current !== lease || submitted.current === intentKey) return;
    submitted.current = intentKey;
    setPending(null); setMessage(null);
    onSave(request);
  }, [onSave]);
  const begin = useCallback(async () => {
    if (!sourceUrl || active.current !== null || pending?.key === key || submitted.current === key) return;
    if (Date.now() < cooldown.current) { setMessage('요청이 많아요. 잠시 후 정보를 다시 확인해 주세요.'); return; }
    const lease = ++intentSequence.current;
    const selectedRows = rows.flatMap(row => {
      const candidate = row.candidates.find(candidate => candidate.candidateId === selections[row.placeContextId]);
      return candidate ? [{ rowKey: row.placeContextId, candidateId: automaticIds[candidate.candidateId] ?? candidate.candidateId, placeName: candidate.providerPlaceName, address: candidate.displayAddress }] : [];
    });
    if (selectedRows.length === 0 || selectedRows.length > 10) return;
    const ordered = collectRecoverySelections(rows, selections, manualSelections, automaticIds);
    if (ordered.length !== selectedRows.length) { setMessage('선택한 장소를 다시 확인해 주세요.'); return; }
    const controller = new AbortController(); active.current = controller; setBusyKey(key); setMessage(null);
    const current = () => !controller.signal.aborted && liveKey.current === key && intentSequence.current === lease;
    try {
      const request = createPlaceSelectionProofRequest(sourceUrl, ordered.some(item => item.origin === 'AUTO') ? baseSaveProof : null, ordered);
      const proof = await requestPlaceSelectionProof(request, controller.signal, requestContext());
      if (!current()) return;
      const comparison = await requestSourceInformationComparison(createSourceInformationComparisonRequest(sourceUrl, proof.saveProof, proof.selectedCandidateIds), controller.signal, requestContext());
      if (!current()) return;
      const value: Pending = { lease, key, url: sourceUrl, proof: proof.saveProof, comparison, rows: selectedRows, decisions: {}, position: 0 };
      if (comparison.items.some(item => item.action === 'CHOOSE')) setPending(value);
      else { const request = requestFor(value); if (request) submit(request, key, lease); }
    } catch (error) {
      if (!current()) return;
      if ((error instanceof PlaceRecoveryRequestError || error instanceof SourceInformationRequestError) && error.retryAfterSeconds !== undefined) {
        cooldown.current = Date.now() + error.retryAfterSeconds * 1000;
        setMessage('요청이 많아요. 잠시 후 정보를 다시 확인해 주세요.');
      } else setMessage('저장할 정보를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.');
    } finally { if (active.current === controller) active.current = null; if (current()) setBusyKey(null); }
  }, [sourceUrl, key, pending, submit, rows, selections, manualSelections, automaticIds, baseSaveProof, requestContext]);
  const visible = pending?.key === key ? pending : null;
  const choices = useMemo(() => visible?.comparison.items.filter(item => item.action === 'CHOOSE') ?? [], [visible]);
  const item = visible ? choices[visible.position] ?? null : null;
  const select = useCallback((decision: Exclude<SourceInformationDecision, 'AUTO'>) => {
    setPending(current => {
      if (!visible || !current || current.key !== liveKey.current || current.lease !== intentSequence.current || current.lease !== visible.lease || current.position !== visible.position) return current;
      const item = current.comparison.items.filter(item => item.action === 'CHOOSE')[current.position];
      return item ? { ...current, decisions: { ...current.decisions, [item.candidateId]: decision } } : current;
    });
  }, [visible]);
  const apply = useCallback(() => {
    if (!visible || visible.key !== liveKey.current || visible.lease !== intentSequence.current || submitted.current === key || !item || !visible.decisions[item.candidateId]) return;
    if (visible.position + 1 < choices.length) { setPending({ ...visible, position: visible.position + 1 }); return; }
    const request = requestFor(visible);
    if (!request) return;
    submit(request, key, visible.lease);
  }, [visible, item, choices.length, key, submit]);
  const applyAllIncoming = useCallback(() => {
    if (!visible || visible.key !== liveKey.current || visible.lease !== intentSequence.current || choices.length < 2 || submitted.current === key) return;
    // All conflicts, including earlier KEEP decisions, are deliberately replaced.
    const decisions = Object.fromEntries(choices.map(value => [value.candidateId, 'USE_INCOMING' as const]));
    const request = requestFor({ ...visible, decisions });
    if (request) submit(request, key, visible.lease);
  }, [visible, choices, key, submit]);
  const providerRows = visible?.rows ?? [];
  const label = item && visible ? providerRows[visible.comparison.items.findIndex(value => value.candidateId === item.candidateId)] : null;
  return { busy: busyKey === key, message, begin, invalidate, cancel, select, apply, applyAllIncoming,
    comparison: item && visible && label ? { item, placeName: label.placeName, address: label.address,
      selected: (visible.decisions[item.candidateId] ?? null) as Exclude<SourceInformationDecision, 'AUTO'> | null,
      position: visible.position + 1, total: choices.length } : null };
}
