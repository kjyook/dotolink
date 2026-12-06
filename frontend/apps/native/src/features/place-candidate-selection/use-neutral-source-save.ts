import {useCallback, useEffect, useLayoutEffect, useRef, useState} from 'react';
import type {ClientPlaceRow, PlaceSelectionState, NeutralIdentityChoice, NeutralSelectionContext, NeutralCandidate} from '@pinpop/shared';
import type {NeutralSaveBatchRequest, SourceInformationComparisonItem, SourceInformationDecision} from '@pinpop/shared/saved-place-card';
import type {NeutralComposedProof} from '@pinpop/shared/saved-place-card-client';
import {collectNeutralSourceRows, composeNeutralSource, neutralSourceBatch, buildNeutralSourceComparisonRequest, buildTikTokSourceComparisonRequest,
  buildSocialSourceComparisonRequest, mapRecoveryChoice, type MapRecoveryChoice, type NeutralSourceRow} from './neutral-source-save';
import type {NativeManualPlaceSelection} from './use-manual-place-recovery';
import {requestNeutralSelectionProof, requestNeutralSourceComparison, PlaceRecoveryRequestError, type RequestContext} from './recovery-request';

type Pending = {key: string; lease: number; url: string; context: RequestContext; rows: readonly NeutralSourceRow[];
  identities: Readonly<Record<string, NeutralIdentityChoice>>; identityPosition: number; proof: NeutralComposedProof | null;
  items: readonly SourceInformationComparisonItem[] | null; decisions: Readonly<Record<string, SourceInformationDecision>>; position: number};
export function useNeutralSourceSave(input: {enabled: boolean; generation: string; sourceUrl: string | null;
  selectionContext: NeutralSelectionContext | null; baseSaveProof: string | null; rows: readonly ClientPlaceRow[];
  selections: PlaceSelectionState; manualSelections: readonly NativeManualPlaceSelection[];
  requestContext: () => RequestContext;
  onSave: (request: Omit<NeutralSaveBatchRequest, 'idempotencyKey'> | null, mapPlaces: readonly MapRecoveryChoice[]) => void}) {
  const key = JSON.stringify([input.generation, input.sourceUrl, input.baseSaveProof, input.selectionContext, input.selections, input.manualSelections]);
  const live = useRef(key), sequence = useRef(0), active = useRef<AbortController | null>(null), submitted = useRef<string | null>(null);
  const [pending, setPending] = useState<Pending | null>(null), [busy, setBusy] = useState(false), [message, setMessage] = useState<string | null>(null);
  useLayoutEffect(() => {live.current = key;}, [key]);
  const invalidate = useCallback(() => {sequence.current++; active.current?.abort(); active.current = null; submitted.current = null; setPending(null); setBusy(false); setMessage(null);}, []);
  useEffect(() => {invalidate(); return () => active.current?.abort();}, [key, invalidate]);
  const current = (value: Pending) => input.enabled && live.current === value.key && sequence.current === value.lease && submitted.current !== value.key;
  const sourceRows = (value: Pending) => value.context.youtubeResult ? value.rows.filter(row => row.origin === 'AUTO') : value.rows;
  const submit = (value: Pending, decisions = value.decisions) => {
    if (!current(value) || value.items === null) return;
    try {
      const source = sourceRows(value);
      const request = source.length ? neutralSourceBatch(value.url, source, value.proof, value.items, value.identities, decisions,
        Boolean(value.context.tiktokResult), value.context.youtubeResult) : null;
      const maps = value.context.youtubeResult ? value.rows.filter(row => row.origin === 'MANUAL')
        .map(row => mapRecoveryChoice(row, value.identities[row.candidate.candidateId])) : [];
      submitted.current = value.key; setPending(null); input.onSave(request, maps);
    } catch {
      setMessage('선택한 장소를 다시 확인해 주세요.');
    }
  };
  const prepare = async (value: Pending) => {
    if (!current(value) || active.current) return;
    const source = sourceRows(value);
    if (!value.context.dataEpoch || source.length && !input.selectionContext) {setMessage('장소 결과를 다시 열어 주세요.'); setPending(null); return;}
    if (!source.length || !input.selectionContext) {submit({...value, items: []}); return;}
    const controller = new AbortController(); active.current = controller; setBusy(true); setPending(null);
    try {
      const composition = composeNeutralSource(value.url, input.selectionContext, input.baseSaveProof, source, value.identities,
        Boolean(value.context.tiktokResult), value.context.youtubeResult);
      const proof = await requestNeutralSelectionProof(composition, controller.signal, value.context);
      if (!current(value) || controller.signal.aborted) return;
      const request = (value.context.youtubeResult ? buildSocialSourceComparisonRequest
        : value.context.tiktokResult ? buildTikTokSourceComparisonRequest : buildNeutralSourceComparisonRequest)(composition, proof);
      const comparison = await requestNeutralSourceComparison(request, value.context.dataEpoch, controller.signal, value.context);
      if (!current(value) || controller.signal.aborted) return;
      const next = {...value, proof, items: comparison.items};
      if (comparison.items.some(item => item.action === 'CHOOSE')) setPending(next); else submit(next);
    } catch (error) {
      if (current(value) && !controller.signal.aborted) setMessage(error instanceof PlaceRecoveryRequestError && error.code === 'IDENTITY_CONFLICT' ? '같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.' : '장소와 저장 정보를 다시 확인해 주세요.');
    } finally {if (active.current === controller) {active.current = null; setBusy(false);}}
  };
  const begin = async () => {
    if (!input.enabled || !input.sourceUrl || active.current || pending || submitted.current === key) return;
    setMessage(null);
    try {
      const value: Pending = {key, lease: ++sequence.current, url: input.sourceUrl, context: input.requestContext(),
        rows: collectNeutralSourceRows(input.rows, input.selections, input.manualSelections), identities: {}, identityPosition: 0,
        proof: null, items: null, decisions: {}, position: 0};
      if (value.rows.some(row => 'candidate' in row && row.candidate.identitySelection === 'CHOOSE_EXISTING_OR_NEW')) setPending(value);
      else await prepare(value);
    } catch {setMessage('선택한 장소를 다시 확인해 주세요.');}
  };
  const visible = pending?.key === key ? pending : null;
  const identityRows = visible?.rows.filter((row): row is Extract<NeutralSourceRow, {candidate: NeutralCandidate}> => 'candidate' in row && row.candidate.identitySelection === 'CHOOSE_EXISTING_OR_NEW') ?? [];
  const identity = visible?.items === null ? identityRows[visible.identityPosition]?.candidate ?? null : null;
  const chooseIdentity = (choice: NeutralIdentityChoice) => {
    if (!visible || !identity || !current(visible)) return;
    const next = {...visible, identities: {...visible.identities, [identity.candidateId]: choice}, identityPosition: visible.identityPosition + 1};
    if (next.identityPosition < identityRows.length) setPending(next); else void prepare(next);
  };
  const choices = visible?.items?.filter(item => item.action === 'CHOOSE') ?? [];
  const item = visible ? choices[visible.position] ?? null : null;
  const label = item ? visible?.rows.find(row => 'candidate' in row && row.candidate.candidateId === item.candidateId) : null;
  const select = (decision: Exclude<SourceInformationDecision, 'AUTO'>) => {if (visible && item && current(visible)) setPending({...visible, decisions: {...visible.decisions, [item.candidateId]: decision}});};
  const apply = () => {if (!visible || !item || !current(visible) || !visible.decisions[item.candidateId]) return;
    if (visible.position + 1 < choices.length) setPending({...visible, position: visible.position + 1}); else submit(visible);};
  const applyAllIncoming = () => {if (visible && choices.length > 1) submit(visible, Object.fromEntries(choices.map(item => [item.candidateId, 'USE_INCOMING' as const])));};
  return {busy, message, begin, invalidate, cancel: invalidate, identity, chooseIdentity,
    select, apply, applyAllIncoming, comparison: visible && item && label && 'candidate' in label ? {item, placeName: label.candidate.name,
      address: label.candidate.roadAddress ?? label.candidate.lotAddress ?? '', selected: (visible.decisions[item.candidateId] ?? null) as Exclude<SourceInformationDecision, 'AUTO'> | null,
      position: visible.position + 1, total: choices.length} : null};
}
