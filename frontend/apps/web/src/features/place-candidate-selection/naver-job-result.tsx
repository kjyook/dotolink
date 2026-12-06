'use client';

import { useEffect, useMemo, useRef, useState, type Ref } from 'react';
import {
  deriveCandidateChoiceCounts,
  naverMapActionLabel,
  projectNaverCandidate,
  projectNaverPlaceRow,
  toggleCandidateChoice,
  type ClientPlaceRow,
  type NeutralCandidate,
  type PlaceSelectionState,
} from '@pinpop/shared';
import {
  estimateExtractionServerNow,
  type ExtractionServerClockAnchor,
  type NeutralExtractionSelection,
} from '@pinpop/shared/extraction-job';
import {
  parseNeutralSaveBatchRequest,
  type NeutralSaveBatchRequest,
  type SourceInformationDecision,
} from '@pinpop/shared/saved-place-card';
import { ProductSheet } from '../../components/layout/product-sheet';
import { Button } from '../../components/ui';
import {
  compareNaverPlaces,
  NaverJobRequestError,
  saveNaverPlaces,
  searchNaverAddress,
  searchNaverPlaces,
  type NaverPlaceComparison,
  type NeutralComposedProof,
} from './naver-job-request';
import {
  PlaceCandidateSelectionScreen,
  PlaceResolutionFailureScreen,
} from './place-candidate-selection-screen';
import type { WebSavedPlaceSaveSnapshot } from './saved-place-save-controller';
import { SourceInformationChoiceSheet } from './source-information-choice-sheet';
import { naverJobErrorCopy } from './use-naver-extraction-jobs';

type Manual = { candidate: NeutralCandidate; searchProof: string; expiresAt: string };
type Comparison = { comparison: NaverPlaceComparison; proof: NeutralComposedProof };
type SearchTarget = { row: ClientPlaceRow | null; query: string };
const IDLE_SAVE: WebSavedPlaceSaveSnapshot = {
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  outcomeCounts: null,
  phase: 'idle',
  tone: 'neutral',
};
const BUSY_SAVE: WebSavedPlaceSaveSnapshot = {
  ...IDLE_SAVE,
  busy: true,
  buttonLabel: '저장 중…',
  phase: 'saving',
};

export function NaverJobResult({
  result,
  clock,
  owner,
  isCurrent,
  acceptEpoch,
  onEpochExpired,
  headingRef,
  onClose,
  onOpenUrl,
}: {
  readonly result: NeutralExtractionSelection;
  readonly clock: ExtractionServerClockAnchor;
  readonly owner: number;
  readonly isCurrent: () => boolean;
  readonly acceptEpoch: (owner: number, epoch: string) => boolean;
  readonly onEpochExpired: () => void;
  readonly headingRef: Ref<HTMLHeadingElement>;
  readonly onClose: () => void;
  readonly onOpenUrl: () => void;
}) {
  const { source, dataEpoch } = result;
  const [selections, setSelections] = useState<PlaceSelectionState>({});
  const [manual, setManual] = useState<Readonly<Record<string, Manual>>>({});
  const [search, setSearch] = useState<SearchTarget | null>(null);
  const [comparison, setComparison] = useState<Comparison | null>(null);
  const [decisions, setDecisions] = useState<
    Readonly<Record<string, Exclude<SourceInformationDecision, 'AUTO'>>>
  >({});
  const [save, setSave] = useState(IDLE_SAVE);
  const [expired, setExpired] = useState(false);
  const active = useRef<AbortController | null>(null);
  const attempt = useRef<NeutralSaveBatchRequest | null>(null);
  const comparisonFocus = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const now = estimateExtractionServerNow(clock, performance.now());
    const delay = now === null ? 0 : Math.max(0, Date.parse(result.expiresAt) - now);
    const timeout = setTimeout(() => {
      active.current?.abort();
      attempt.current = null;
      setExpired(true);
    }, delay);
    return () => {
      clearTimeout(timeout);
      active.current?.abort();
    };
  }, [clock, result.expiresAt]);

  const rows = useMemo(() => {
    const original = result.places.map(projectNaverPlaceRow);
    const project = (key: string, selection: Manual): ClientPlaceRow => ({
      placeContextId: key,
      captionPlaceName: selection.candidate.name,
      addressHint: null,
      state: 'SINGLE_CANDIDATE',
      retryable: false,
      candidates: [projectNaverCandidate(selection.candidate)],
    });
    return [
      ...original.map((row) =>
        manual[row.placeContextId] ? project(row.placeContextId, manual[row.placeContextId]!) : row,
      ),
      ...Object.entries(manual).flatMap(([key, selection]) =>
        original.some((row) => row.placeContextId === key) ? [] : [project(key, selection)],
      ),
    ];
  }, [manual, result.places]);
  const counts = deriveCandidateChoiceCounts(rows, selections);
  const now = () =>
    estimateExtractionServerNow(clock, performance.now()) ?? Number.POSITIVE_INFINITY;
  const current = () => isCurrent() && now() < Date.parse(result.expiresAt);
  const savingLocked = save.busy || save.selectionFrozen === true || save.phase === 'succeeded';

  function reportFailure(error: unknown) {
    const code = error instanceof NaverJobRequestError ? error.code : '';
    if (code === 'PLACE_DATA_EPOCH_EXPIRED') {
      onEpochExpired();
      return;
    }
    const message =
      code === 'SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE'
        ? '저장된 정보가 바뀌었어요. 다시 비교해 주세요.'
        : code === 'PROOF_EXPIRED'
          ? '선택 확인 시간이 지났어요. 최근 분석에서 결과를 다시 열어 주세요.'
          : naverJobErrorCopy(code);
    setSave({ ...IDLE_SAVE, message, tone: 'error' });
  }

  function saveBatch(context: Comparison, choices: typeof decisions) {
    try {
      if (!current() || active.current !== null) return;
      if (now() >= Date.parse(context.proof.expiresAt))
        throw new NaverJobRequestError('PROOF_EXPIRED');
      const request = parseNeutralSaveBatchRequest({
        url: source.normalizedUrl,
        saveProof: context.proof.saveProof,
        idempotencyKey: crypto.randomUUID(),
        selections: context.comparison.items.map((item) => ({
          origin: 'NAVER_VERIFIED',
          candidateId: item.candidateId,
          sourceInformationChoice: {
            expectedCardId: item.expectedCardId,
            expectedRevision: item.expectedRevision,
            decision: item.action === 'CHOOSE' ? choices[item.candidateId] : 'AUTO',
          },
        })),
      });
      setComparison(null);
      attempt.current = request;
      dispatchSave(request);
    } catch (error) {
      setComparison(null);
      reportFailure(error);
    }
  }

  function dispatchSave(request: NeutralSaveBatchRequest) {
    if (!current() || active.current !== null || attempt.current !== request) return;
    const controller = new AbortController();
    active.current = controller;
    setSave(BUSY_SAVE);
    void saveNaverPlaces(request, dataEpoch, controller.signal)
      .then(
        ({ value }) => {
          if (controller.signal.aborted || !current()) return;
          attempt.current = null;
          setSave({
            ...IDLE_SAVE,
            buttonLabel: '저장 완료',
            phase: 'succeeded',
            tone: 'success',
            outcomeCounts: {
              total: value.items.length,
              created: value.items.filter((item) => item.outcome === 'CREATED').length,
              sourceAttached: value.items.filter((item) => item.outcome === 'SOURCE_ATTACHED')
                .length,
              alreadySaved: value.items.filter((item) => item.outcome === 'ALREADY_SAVED').length,
            },
          });
        },
        (error) => {
          if (controller.signal.aborted || !current()) return;
          if (
            error instanceof NaverJobRequestError &&
            (error.outcomeUnknown || error.code === 'UNAVAILABLE')
          ) {
            setSave({
              ...IDLE_SAVE,
              action: 'retry',
              selectionFrozen: true,
              phase: 'retryable-failed',
              tone: 'error',
              message: '저장 응답을 확인하지 못했어요. 같은 요청으로 저장 상태를 확인할 수 있어요.',
            });
          } else {
            attempt.current = null;
            reportFailure(error);
          }
        },
      )
      .finally(() => {
        if (active.current === controller) active.current = null;
      });
  }

  async function commit() {
    if (!current() || active.current !== null || savingLocked || counts.selected === 0) return;
    const controller = new AbortController();
    active.current = controller;
    comparisonFocus.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    setDecisions({});
    setSave(BUSY_SAVE);
    let ready: Comparison | null = null;
    try {
      const chosen = rows.flatMap((row) => {
        const candidate = row.candidates.find(
          (item) => item.candidateId === selections[row.placeContextId],
        );
        if (candidate?.provider !== 'NAVER') return [];
        const replacement = manual[row.placeContextId];
        if (replacement && now() >= Date.parse(replacement.expiresAt))
          throw new NaverJobRequestError('PROOF_EXPIRED');
        return [
          {
            candidateId: candidate.candidateId,
            sourceEntryId: row.placeContextId,
            origin: replacement ? 'MANUAL' : 'AUTO',
            searchProof: replacement?.searchProof,
          },
        ];
      });
      const useBaseProof = chosen.some((item) => item.origin === 'AUTO');
      if (
        useBaseProof &&
        (result.saveProofExpiresAt === null || now() >= Date.parse(result.saveProofExpiresAt))
      )
        throw new NaverJobRequestError('PROOF_EXPIRED');
      ready = await compareNaverPlaces(
        {
          selectionContext: {
            kind: 'SOURCE_RESULT',
            jobId: result.jobId,
            resultRevision: result.resultRevision,
          },
          url: source.normalizedUrl,
          baseSaveProof: useBaseProof ? result.saveProof : null,
          manualSearchProofs: [
            ...new Set(chosen.flatMap((item) => (item.searchProof ? [item.searchProof] : []))),
          ],
          selections: chosen.map((item) => ({
            candidateId: item.candidateId,
            sourceEntryId: item.sourceEntryId,
            origin: item.origin,
          })),
        },
        dataEpoch,
        controller.signal,
        current,
      );
    } catch (error) {
      if (!controller.signal.aborted && current()) reportFailure(error);
    } finally {
      if (active.current === controller) active.current = null;
    }
    if (controller.signal.aborted || !current() || ready === null) return;
    if (ready.comparison.items.some((item) => item.action === 'CHOOSE')) {
      setSave(IDLE_SAVE);
      setComparison(ready);
    } else saveBatch(ready, {});
  }

  function applyManual(selection: Manual) {
    if (!search || !current() || !acceptEpoch(owner, selection.candidate.dataEpoch)) return;
    const key =
      search.row?.placeContextId ??
      Array.from({ length: 10 }, (_, index) => `pc-${index + 1}`).find(
        (id) => !rows.some((row) => row.placeContextId === id),
      );
    if (!key) return;
    setManual((value) => ({ ...value, [key]: selection }));
    setSelections((value) => ({ ...value, [key]: selection.candidate.candidateId }));
    setSearch(null);
  }

  if (expired)
    return (
      <PlaceResolutionFailureScreen
        canRetry={false}
        headingRef={headingRef}
        message={naverJobErrorCopy('RESULT_EXPIRED')}
        onOpenUrlModal={onOpenUrl}
        onRetry={() => undefined}
        onReturnToPrimary={onClose}
      />
    );

  const conflicts = comparison?.comparison.items.filter((item) => item.action === 'CHOOSE') ?? [];
  const choice = conflicts.find((item) => !(item.candidateId in decisions));
  const candidate = rows
    .flatMap((row) => row.candidates)
    .find((value) => value.candidateId === choice?.candidateId);
  return (
    <>
      <div inert={search !== null || comparison !== null ? true : undefined}>
        <PlaceCandidateSelectionScreen
          headingRef={headingRef}
          principalEpoch={owner}
          provider="NAVER"
          selections={selections}
          notice={result.job.status === 'FAILED' ? naverJobErrorCopy('RESULT_FAILED') : undefined}
          presentation={{
            actions: [],
            canCommit: counts.selected > 0,
            counts,
            view: {
              state: counts.selectable > 0 ? 'READY' : 'NO_PLACES',
              rows,
              retryable: false,
              countMismatch: null,
            },
          }}
          savePresentation={save}
          summary={{
            category: null,
            contentType: source.resolvedContentType,
            placeCount: result.places.length,
            previewImageUrl: source.previewImageUrl,
            region: null,
            sourceUrl: source.normalizedUrl,
            titleExcerpt: source.title,
          }}
          onCommit={() => {
            void commit();
          }}
          onOpenUrlModal={onOpenUrl}
          onRetry={() => undefined}
          onReturnToPrimary={onClose}
          onSaveAction={() => {
            if (attempt.current) dispatchSave(attempt.current);
          }}
          onToggle={(row, id) => {
            if (!savingLocked && current())
              setSelections((value) => toggleCandidateChoice(rows, value, row, id));
          }}
          onDirectFind={(row) => {
            if (!savingLocked && current())
              setSearch({ row, query: row?.addressHint ?? row?.captionPlaceName ?? '' });
          }}
        />
      </div>
      {search && (
        <NaverDirectFind
          sourceUrl={source.normalizedUrl}
          initialQuery={search.query}
          checkEpoch={(epoch) => current() && acceptEpoch(owner, epoch)}
          onEpochExpired={() => {
            if (current()) onEpochExpired();
          }}
          onPick={applyManual}
          onClose={() => setSearch(null)}
        />
      )}
      {comparison && choice && candidate && (
        <NaverInformationChoice
          key={choice.candidateId}
          item={choice}
          name={candidate.providerPlaceName}
          address={candidate.displayAddress}
          total={conflicts.length}
          position={conflicts.indexOf(choice) + 1}
          returnFocus={comparisonFocus}
          onClose={() => setComparison(null)}
          onApply={(decision) => {
            const next = { ...decisions, [choice.candidateId]: decision };
            if (conflicts.every((item) => item.candidateId in next)) saveBatch(comparison, next);
            else setDecisions(next);
          }}
          onApplyAll={() =>
            saveBatch(
              comparison,
              Object.fromEntries(
                conflicts.map((item) => [item.candidateId, 'USE_INCOMING' as const]),
              ),
            )
          }
        />
      )}
    </>
  );
}

function NaverInformationChoice({
  item,
  name,
  address,
  total,
  position,
  returnFocus,
  onApply,
  onApplyAll,
  onClose,
}: {
  item: NaverPlaceComparison['items'][number];
  name: string;
  address: string;
  total: number;
  position: number;
  returnFocus: React.RefObject<HTMLElement | null>;
  onApply: (choice: Exclude<SourceInformationDecision, 'AUTO'>) => void;
  onApplyAll: () => void;
  onClose: () => void;
}) {
  const [choice, setChoice] = useState<Exclude<SourceInformationDecision, 'AUTO'> | null>(null);
  return (
    <SourceInformationChoiceSheet
      item={item}
      placeName={name}
      address={address}
      selected={choice}
      position={position}
      total={total}
      returnFocus={returnFocus}
      onSelect={setChoice}
      onApply={() => {
        if (choice !== null) onApply(choice);
      }}
      onApplyAllIncoming={onApplyAll}
      onClose={onClose}
    />
  );
}

function NaverDirectFind({
  sourceUrl,
  initialQuery,
  checkEpoch,
  onEpochExpired,
  onPick,
  onClose,
}: {
  sourceUrl: string;
  initialQuery: string;
  checkEpoch: (epoch: string) => boolean;
  onEpochExpired: () => void;
  onPick: (selection: Manual) => void;
  onClose: () => void;
}) {
  const [query, setQuery] = useState(initialQuery);
  const [matches, setMatches] = useState<readonly Manual[]>([]);
  const [addresses, setAddresses] = useState<readonly string[]>([]);
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const active = useRef<AbortController | null>(null);
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => () => active.current?.abort(), []);

  async function run(kind: 'name' | 'address', inputValue = query) {
    active.current?.abort();
    const controller = new AbortController();
    active.current = controller;
    setMatches([]);
    setAddresses([]);
    setNotice('');
    setBusy(true);
    try {
      if (kind === 'address') {
        const { value } = await searchNaverAddress(sourceUrl, inputValue, controller.signal);
        if (!controller.signal.aborted && checkEpoch(value.dataEpoch)) {
          setAddresses(value.locations.map((location) => location.address));
          if (value.locations.length === 0) setNotice('일치하는 주소를 찾지 못했어요.');
        }
      } else {
        const { value } = await searchNaverPlaces(sourceUrl, inputValue, controller.signal);
        if (!controller.signal.aborted && checkEpoch(value.dataEpoch)) {
          if (value.searchProof && value.expiresAt) {
            const { searchProof, expiresAt } = value;
            setMatches(
              value.candidates.map((candidate) => ({ candidate, searchProof, expiresAt })),
            );
          } else setNotice('일치하는 장소를 찾지 못했어요.');
        }
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        const code = error instanceof NaverJobRequestError ? error.code : '';
        if (code === 'PLACE_DATA_EPOCH_EXPIRED') onEpochExpired();
        else setNotice(naverJobErrorCopy(code));
      }
    } finally {
      if (active.current === controller) {
        active.current = null;
        setBusy(false);
      }
    }
  }

  return (
    <ProductSheet label="직접 찾기" onClose={onClose} blockBackground>
      <div className="mb-4 flex items-center justify-between">
        <h2 className="text-lg font-bold">직접 찾기</h2>
        <Button type="button" variant="tertiary" onClick={onClose}>
          닫기
        </Button>
      </div>
      <form
        className="grid gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          void run('name');
        }}
      >
        <label className="grid gap-2">
          장소 이름 또는 주소
          <input
            ref={input}
            value={query}
            autoComplete="off"
            className="min-h-11 rounded-lg border px-3"
            onChange={(event) => {
              active.current?.abort();
              active.current = null;
              setBusy(false);
              setQuery(event.target.value);
              setMatches([]);
              setAddresses([]);
              setNotice('');
            }}
          />
        </label>
        <div className="flex gap-2">
          <Button type="submit" disabled={busy}>
            장소 검색
          </Button>
          <Button
            type="button"
            variant="secondary"
            disabled={busy}
            onClick={() => {
              void run('address');
            }}
          >
            주소 확인
          </Button>
        </div>
      </form>
      {busy && <p role="status">검색 중…</p>}
      {notice && <p role="status">{notice}</p>}
      <ul className="grid gap-3 py-3">
        {addresses.map((address) => (
          <li key={address}>
            <button
              type="button"
              onClick={() => {
                setQuery(address);
                void run('name', address);
              }}
            >
              {address}에서 장소 찾기
            </button>
          </li>
        ))}
        {matches.map((match) => (
          <li key={match.candidate.candidateId} className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              className="grid min-h-11 flex-1 text-left"
              onClick={() => onPick(match)}
            >
              <strong>{match.candidate.name}</strong>
              <span>{match.candidate.roadAddress ?? match.candidate.lotAddress}</span>
            </button>
            <a
              href={match.candidate.mapAction.url}
              referrerPolicy="no-referrer"
              rel="noopener noreferrer"
              target="_blank"
            >
              {naverMapActionLabel(match.candidate.mapAction)}
            </a>
          </li>
        ))}
      </ul>
    </ProductSheet>
  );
}
