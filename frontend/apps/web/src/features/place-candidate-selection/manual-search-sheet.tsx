'use client';

import { useEffect, useLayoutEffect, useId, useRef, type ReactNode } from 'react';
import type { ManualSearchDraft, ManualSearchDraftEvent } from '@pinpop/shared';
import { CandidateV2Icon } from './candidate-v2-icon';
import { CandidateMap } from './candidate-map';

export interface ManualSearchSheetProps {
  readonly draft: ManualSearchDraft;
  readonly addressHint: string | null;
  readonly replacing: boolean;
  readonly message?: string | null;
  readonly map?: ReactNode;
  readonly region?: string | null;
  readonly onClearRegion?: () => void;
  readonly onEditRegion?: (value: string) => void;
  readonly onComposition?: (active: boolean) => void;
  readonly onEvent: (event: ManualSearchDraftEvent) => void;
  readonly onSearch: () => void;
  readonly onApply: () => void;
  readonly onClose: () => void;
}

export function ManualSearchSheet({
  draft,
  addressHint,
  replacing,
  message,
  map,
  region,
  onClearRegion,
  onEditRegion,
  onComposition,
  onEvent,
  onSearch,
  onApply,
  onClose,
}: ManualSearchSheetProps) {
  const resultsId = useId();
  const composing = useRef(false);
  const root = useRef<HTMLDivElement>(null);
  const actions = useRef({ onClose, onEvent, status: draft.status });
  useLayoutEffect(() => {
    actions.current = { onClose, onEvent, status: draft.status };
  }, [onClose, onEvent, draft.status]);
  const confirming = draft.status === 'CONFIRMING';
  const showingResults = draft.status === 'RESULTS' || confirming;
  const selected = draft.result?.candidates.find(
    (candidate) => candidate.candidateId === draft.selectedCandidateId,
  );
  useEffect(() => {
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const overflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    root.current?.querySelector<HTMLInputElement>('input')?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        if (actions.current.status === 'CONFIRMING')
          actions.current.onEvent({ type: 'BACK_TO_RESULTS' });
        else actions.current.onClose();
      }
      if (event.key !== 'Tab') return;
      const elements = [
        ...(root.current?.querySelectorAll<HTMLElement>(
          'button:not(:disabled), input:not(:disabled), a[href]',
        ) ?? []),
      ].filter((element) => element.closest('[inert]') === null);
      const first = elements[0];
      const last = elements.at(-1);
      if (!first || !last) {
        event.preventDefault();
        return;
      }
      if (
        event.shiftKey &&
        (document.activeElement === first || document.activeElement === root.current)
      ) {
        event.preventDefault();
        last.focus();
      } else if (
        !event.shiftKey &&
        (document.activeElement === last || document.activeElement === root.current)
      ) {
        event.preventDefault();
        first.focus();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      document.body.style.overflow = overflow;
      if (previous?.isConnected) previous.focus();
    };
  }, []);
  useEffect(() => {
    if (confirming) root.current?.querySelector<HTMLElement>('[data-confirm-heading]')?.focus();
  }, [confirming]);

  return (
    <div
      ref={root}
      tabIndex={-1}
      role="dialog"
      aria-modal="true"
      aria-label={confirming ? '선택한 장소 확인' : '직접 찾기'}
      className="fixed inset-0 z-[110] mx-auto flex max-w-[480px] items-end justify-center bg-[#1e1b18]/26 outline-none"
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        inert={confirming}
        aria-hidden={confirming || undefined}
        className={`flex w-full max-w-[390px] flex-col overflow-hidden rounded-t-[28px] bg-white pt-3 text-[#1e1b18] ${showingResults ? 'h-[min(790px,calc(100dvh-54px))]' : 'h-[min(480px,90dvh)]'}`}
      >
        <div className="flex h-3 shrink-0 justify-center">
          <span className="h-1 w-8 rounded-full bg-[#dcd3c6]" />
        </div>
        <div className="flex h-14 shrink-0 items-center justify-between pr-3 pl-5">
          <h2 className="text-[22px] leading-6 font-bold">직접 찾기</h2>
          <button
            type="button"
            aria-label="직접 찾기 닫기"
            onClick={onClose}
            className="flex size-11 items-center justify-center"
          >
            <CandidateV2Icon name="close" />
          </button>
        </div>
        <form
          className="flex h-[68px] shrink-0 gap-3 px-5 pb-4"
          onSubmit={(event) => {
            event.preventDefault();
            if (!composing.current) onSearch();
          }}
        >
          <label className="flex h-[52px] min-w-0 flex-1 items-center gap-2 rounded-xl border border-[#dcd3c6] pr-1 pl-3">
            <CandidateV2Icon name="search" />
            <input
              role="combobox"
              aria-autocomplete="list"
              aria-controls={showingResults ? resultsId : undefined}
              aria-expanded={showingResults}
              aria-activedescendant={selected ? `${resultsId}-${selected.candidateId}` : undefined}
              aria-label="상호명 또는 주소"
              onCompositionStart={() => { composing.current = true; onComposition?.(true); }}
              onCompositionEnd={(event) => {
                composing.current = false;
                onEvent({ type: 'EDIT', query: event.currentTarget.value });
                onComposition?.(false);
              }}
              onKeyDown={(event) => {
                if (composing.current || (event.key !== 'ArrowDown' && event.key !== 'ArrowUp')) return;
                const candidates = draft.result?.candidates ?? [];
                if (!candidates.length) return;
                event.preventDefault();
                const current = candidates.findIndex((candidate) => candidate.candidateId === draft.selectedCandidateId);
                const index = (current + (event.key === 'ArrowDown' ? 1 : -1) + candidates.length) % candidates.length;
                onEvent({ type: 'SELECT', candidateId: candidates[index]!.candidateId });
              }}
              value={draft.query}
              autoComplete="off"
              enterKeyHint="search"
              className="min-w-0 flex-1 bg-transparent text-sm leading-5 outline-none placeholder:text-[#9b9185]"
              placeholder="상호명이나 주소 검색"
              onChange={(event) => onEvent({ type: 'EDIT', query: event.target.value })}
            />
            {draft.query.length > 0 && (
              <button
                aria-label="검색어 지우기"
                type="button"
                onClick={() => onEvent({ type: 'EDIT', query: '' })}
                className="flex size-11 shrink-0 items-center justify-center"
              >
                <CandidateV2Icon name="close" />
              </button>
            )}
          </label>
          <button
            type="submit"
            disabled={draft.status === 'SEARCHING'}
            className="h-[52px] w-16 shrink-0 rounded-xl bg-[#effaf7] text-base font-bold text-[#246e62] disabled:opacity-50"
          >
            검색
          </button>
        </form>
        {region != null && <div className="px-5 pb-2">
          <div className="inline-flex items-center rounded-full bg-[#effaf7] pl-3 text-xs text-[#246e62]">
            <input aria-label="검색 지역 조건" value={region} placeholder="지역 입력"
              onChange={(event) => onEditRegion?.(event.target.value)}
              onCompositionStart={() => { composing.current = true; onComposition?.(true); }}
              onCompositionEnd={(event) => {
                onEditRegion?.(event.currentTarget.value);
                composing.current = false; onComposition?.(false);
              }}
              className="h-11 w-28 min-w-0 bg-transparent outline-none" />
            <button type="button" onClick={onClearRegion} aria-label="지역 조건 지우기"
              className="flex size-11 items-center justify-center">×</button>
          </div>
        </div>}
        {showingResults ? (
          <>
            {selected && <div className="relative h-[min(220px,25dvh)] min-h-[160px] shrink-0 overflow-hidden bg-[#efe9df]">
              {map ?? (
                <CandidateMap
                  draft={draft}
                  onSelect={(candidateId) => onEvent({ type: 'SELECT', candidateId })}
                />
              )}
            </div>}
            <div className="flex min-h-0 flex-1 flex-col gap-1 px-5 pt-5 pb-2">
              <div className="flex h-7 shrink-0 justify-between text-xs leading-[18px]">
                <strong>검색 결과 {draft.result?.candidates.length ?? 0}</strong>
                <span className="text-[#6a635a]">카카오맵</span>
              </div>
              <div
                id={resultsId}
                role="listbox"
                aria-label="직접 찾기 검색 결과"
                className="min-h-0 [scrollbar-width:none] overflow-y-auto"
              >
                {draft.result?.candidates.map((candidate, index) => {
                  const active = draft.selectedCandidateId === candidate.candidateId;
                  return (
                    <button
                      key={candidate.candidateId}
                      type="button"
                      id={`${resultsId}-${candidate.candidateId}`}
                      role="option"
                      aria-selected={active}
                      onClick={() =>
                        onEvent({ type: 'SELECT', candidateId: candidate.candidateId })
                      }
                      className={`flex min-h-20 w-full items-center gap-3 rounded-xl p-3 text-left ${active ? 'bg-[#effaf7]' : 'bg-white'}`}
                    >
                      <span
                        className={`flex size-7 shrink-0 items-center justify-center rounded-full text-xs font-bold ${active ? 'bg-[#246e62] text-white' : 'bg-[#efe9df] text-[#6a635a]'}`}
                      >
                        {index + 1}
                      </span>
                      <span className="flex min-w-0 flex-1 flex-col gap-1">
                        <strong className="truncate text-base leading-6">
                          {candidate.placeName}
                        </strong>
                        <span className="text-[13px] leading-[18px] text-[#6a635a]">
                          {candidate.roadAddressName ?? candidate.addressName}
                        </span>
                      </span>
                      <span
                        className={`flex size-6 shrink-0 items-center justify-center rounded-full ${active ? 'bg-[#246e62]' : 'border-[1.5px] border-[#dcd3c6]'}`}
                      >
                        {active && <CandidateV2Icon name="check" />}
                      </span>
                    </button>
                  );
                })}
              </div>
            </div>
            <div className="shrink-0 px-5 pt-[22px] pb-[max(34px,env(safe-area-inset-bottom))]">
              <button
                type="button"
                disabled={!selected}
                onClick={() => onEvent({ type: 'CONFIRM' })}
                className="h-[52px] w-full rounded-2xl bg-[#246e62] text-base font-bold text-white disabled:bg-[#ede6dc] disabled:text-[#b7ada0]"
              >
                {selected ? '이 장소 선택하기' : '장소를 선택해 주세요'}
              </button>
            </div>
          </>
        ) : (
          <div className="min-h-0 flex-1 overflow-y-auto px-5 pt-6 pb-[max(34px,env(safe-area-inset-bottom))]">
            {draft.status === 'SEARCHING' ? (
              <p role="status" className="py-8 text-sm text-[#6a635a]">
                장소를 찾고 있어요…
              </p>
            ) : (
              <>
                {(draft.status === 'EMPTY' || draft.status === 'ERROR') && (
                  <div className="mb-4 flex size-10 items-center justify-center rounded-xl bg-[#f7f3ec]">
                    <CandidateV2Icon name="search" />
                  </div>
                )}
                <h3 className="mb-2 text-lg leading-[26px] font-bold whitespace-pre-line">
                  {draft.status === 'EMPTY'
                    ? '검색 결과가 없어요'
                    : draft.status === 'ERROR'
                      ? '검색을 완료하지 못했어요'
                      : '상호명으로 안 나오면\n주소로 찾아보세요'}
                </h3>
                <p className="text-[13px] leading-5 text-[#6a635a]">
                  {draft.status === 'EMPTY'
                    ? '상호명이나 주소를 조금 바꿔서 검색해 보세요.'
                    : draft.status === 'ERROR'
                      ? draft.error === 'SEARCH_RESULT_TOO_LARGE'
                        ? '검색 결과가 너무 커요. 상호명에 지역을 더해 다시 검색해 주세요.'
                        : draft.error === 'SEARCH_DISABLED'
                          ? '지금은 직접 찾기를 사용할 수 없어요.'
                          : '검색어는 그대로 있어요. 잠시 후 다시 시도해 주세요.'
                      : '게시글에 나온 주소를 참고해 검색할 수 있어요.'}
                </p>
                {addressHint && draft.status !== 'ERROR' && (
                  <div className="mt-6 flex flex-col gap-2 rounded-2xl bg-[#f7f3ec] p-4">
                    <span className="text-xs leading-[18px] text-[#6a635a]">
                      게시글에 나온 주소
                    </span>
                    <span className="text-sm leading-5">{addressHint}</span>
                  </div>
                )}
                {draft.status === 'ERROR' &&
                  draft.error !== 'SEARCH_DISABLED' &&
                  draft.error !== 'SEARCH_RESULT_TOO_LARGE' && (
                    <button
                      type="button"
                      onClick={onSearch}
                      className="mt-5 h-12 w-full rounded-xl bg-[#effaf7] text-sm font-bold text-[#246e62]"
                    >
                      다시 시도
                    </button>
                  )}
              </>
            )}
            {draft.error === 'INVALID_QUERY' && (
              <p role="alert" className="mt-4 text-sm text-[#a33b2b]">
                상호명이나 주소를 512바이트 이내로 입력해 주세요.
              </p>
            )}
          </div>
        )}
      </div>
      {confirming && selected && (
        <div className="absolute inset-0 flex items-end justify-center bg-[#1e1b18]/32">
          <div className="flex min-h-[352px] w-full max-w-[390px] flex-col gap-5 rounded-t-[28px] bg-white px-6 pt-6 pb-[max(34px,env(safe-area-inset-bottom))]">
            <h2
              data-confirm-heading
              tabIndex={-1}
              className="text-[22px] leading-6 font-bold outline-none"
            >
              {replacing ? '이 장소로 바꿀까요?' : '이 장소를 선택할까요?'}
            </h2>
            <div className="flex flex-col gap-1">
              <strong className="text-lg leading-6">{selected.placeName}</strong>
              <span className="text-sm leading-5 text-[#6a635a]">
                {selected.roadAddressName ?? selected.addressName}
              </span>
            </div>
            <p className="rounded-xl bg-[#efe9df] p-3 text-xs leading-[18px] text-[#6a635a]">
              직접 찾은 장소에는 게시글 속 소개가 자동으로 연결되지 않아요.
            </p>
            {message && (
              <p role="alert" className="text-xs text-[#a33b2b]">
                {message}
              </p>
            )}
            <div className="mt-auto flex gap-3 pt-3">
              <button
                type="button"
                className="h-[52px] w-32 shrink-0 rounded-2xl border border-[#dcd3c6] text-sm font-bold"
                onClick={() => onEvent({ type: 'BACK_TO_RESULTS' })}
              >
                다시 고르기
              </button>
              <button
                type="button"
                className="h-[52px] min-w-0 flex-1 rounded-2xl bg-[#246e62] text-base font-bold text-white"
                onClick={onApply}
              >
                {replacing ? '이 장소로 바꾸기' : '이 장소 선택하기'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
