'use client';

import { useEffect, useLayoutEffect, useRef } from 'react';
import type { SourceInformationComparisonItem, SourceInformationDecision } from '@pinpop/shared/saved-place-card';
import { CandidateV2Icon } from './candidate-v2-icon';

export interface SourceInformationChoiceSheetProps {
  readonly item: SourceInformationComparisonItem;
  readonly placeName: string;
  readonly address: string;
  readonly selected: Exclude<SourceInformationDecision, 'AUTO'> | null;
  readonly position: number;
  readonly total: number;
  readonly onSelect: (value: Exclude<SourceInformationDecision, 'AUTO'>) => void;
  readonly onApply: () => void;
  readonly onApplyAllIncoming: () => void;
  readonly onClose: () => void;
  readonly returnFocus?: React.RefObject<HTMLElement | null>;
}

/** Figma 3095:15611 / 3117:16456. Final actions share one guarded batch submission. */
export function SourceInformationChoiceSheet({ item, placeName, address, selected, position, total, onSelect, onApply, onApplyAllIncoming, onClose, returnFocus }: SourceInformationChoiceSheetProps) {
  const root = useRef<HTMLDivElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const close = useRef(onClose);
  useLayoutEffect(() => { close.current = onClose; }, [onClose]);
  useEffect(() => {
    const previous = returnFocus?.current ?? (document.activeElement instanceof HTMLElement ? document.activeElement : null);
    const overflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const key = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { event.preventDefault(); close.current(); return; }
      if (event.key !== 'Tab') return;
      const controls = [...(root.current?.querySelectorAll<HTMLElement>('button:not(:disabled),a[href]') ?? [])];
      const first = controls[0], last = controls.at(-1);
      if (event.shiftKey && (document.activeElement === first || document.activeElement === heading.current)) { event.preventDefault(); last?.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
    };
    document.addEventListener('keydown', key);
    return () => { document.removeEventListener('keydown', key); document.body.style.overflow = overflow; if (previous?.isConnected) previous.focus(); };
  }, [returnFocus]);
  useEffect(() => { heading.current?.focus(); root.current?.querySelector('[data-comparison-scroll]')?.scrollTo?.(0, 0); }, [item.candidateId]);
  if (item.action !== 'CHOOSE' || item.existingInformation === null || item.incomingInformation === null) return null;
  const cards = [
    { value: 'KEEP_EXISTING' as const, label: '기존 게시글', information: item.existingInformation },
    { value: 'USE_INCOMING' as const, label: '새 게시글', information: item.incomingInformation },
  ];
  return <div ref={root} role="dialog" aria-modal="true" aria-label="게시글 정보 선택" className="fixed inset-0 z-[130] flex justify-center bg-black/30 text-[var(--pp-place-candidate-text-primary)] sm:items-center">
    <div className="flex h-full max-h-[100dvh] w-full max-w-[480px] flex-col bg-[var(--pp-place-candidate-page)] sm:h-[844px] sm:max-h-[95dvh] sm:rounded-[20px]">
      <header className="flex min-h-14 shrink-0 items-center justify-between gap-2 px-5 pt-[env(safe-area-inset-top)]">
        <h2 className="text-lg leading-6 font-bold">게시글 정보 선택</h2>
        <button type="button" aria-label="정보 선택 취소" onClick={onClose} className="flex size-11 shrink-0 items-center justify-center rounded-full"><CandidateV2Icon name="close" /></button>
      </header>
      <div data-comparison-scroll className="flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto px-5 pt-5 pb-6">
        <h3 ref={heading} tabIndex={-1} className="text-2xl leading-9 font-bold outline-none">어떤 정보를 남길까요?</h3>
        <p className="text-sm leading-[22px] text-[var(--pp-place-candidate-text-secondary)]">이미 저장한 장소예요.<br />카드에 보여줄 정보를 골라 주세요.</p>
        <div className="space-y-1"><p className="text-lg leading-6 font-bold [overflow-wrap:anywhere]">{placeName}</p><p className="text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)] [overflow-wrap:anywhere]">{address}</p></div>
        {total > 1 && <p role="status" className="text-xs text-[var(--pp-place-candidate-text-secondary)]">정보 선택 {position} / {total}</p>}
        <div role="radiogroup" aria-label={`${placeName} 게시글 정보 비교`} className="grid grid-cols-2 items-stretch gap-3">
          {cards.map((card, index) => {
            const active = selected === card.value;
            return <article key={card.value} className={`flex min-h-[388px] min-w-0 flex-col gap-3 rounded-2xl border p-3 ${active ? 'border-[var(--pp-place-candidate-accent)] bg-[var(--pp-place-candidate-accent-soft)]' : 'border-[var(--pp-place-candidate-border)] bg-[var(--pp-place-candidate-surface)]'}`}>
              <button type="button" role="radio" aria-label={`${card.label} 속 정보 선택`} aria-checked={active} onClick={() => onSelect(card.value)}
                onKeyDown={event => { if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(event.key)) { event.preventDefault(); onSelect(cards[1 - index]!.value); const radios = root.current?.querySelectorAll<HTMLButtonElement>('[role=radio]'); radios?.[1 - index]?.focus(); } }}
                className="flex min-h-11 flex-1 flex-col gap-3 text-left [overflow-wrap:anywhere]">
                <span className="flex min-h-10 w-full items-center justify-between gap-1"><strong className="text-xs leading-[18px]">{card.label}<br />속 정보</strong><span aria-hidden="true" className={`flex size-5 shrink-0 items-center justify-center rounded-full border ${active ? 'border-[var(--pp-place-candidate-accent)] bg-[var(--pp-place-candidate-accent)]' : 'border-[var(--pp-place-candidate-border)]'}`}>{active && <CandidateV2Icon name="check" />}</span></span>
                {card.information.summary !== null && <span className="whitespace-pre-wrap text-sm leading-[22px]">{card.information.summary}</span>}
                <span className="flex flex-col gap-1 text-xs leading-5 text-[var(--pp-place-candidate-text-secondary)]">{card.information.displayTexts.map(text => <span key={text} className="whitespace-pre-wrap">{text}</span>)}</span>
              </button>
              <a href={card.information.sourceUrl} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" aria-label={`${card.label} 보기`} className="flex min-h-11 items-center justify-center text-center text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">게시글 보기 ↗</a>
              <button type="button" onClick={() => onSelect(card.value)} aria-label={`${card.label} 정보 ${active ? '선택됨' : '선택'}`} className={`min-h-11 rounded-xl px-1 text-xs leading-[18px] font-bold ${active ? 'bg-[var(--pp-place-candidate-accent-soft)] text-[var(--pp-place-candidate-brand)]' : 'bg-[#efe9df] text-[var(--pp-place-candidate-text-secondary)]'}`}>{active ? '선택됨' : '이 정보 선택'}</button>
            </article>;
          })}
        </div>
      </div>
      <footer className="shrink-0 space-y-2 px-5 pt-3 pb-[max(26px,env(safe-area-inset-bottom))]">
        <button type="button" onClick={onApply} disabled={selected === null} className="min-h-[52px] w-full rounded-full bg-[var(--pp-place-candidate-cta)] px-6 text-base leading-6 font-bold text-white disabled:bg-[var(--pp-place-candidate-disabled-surface)] disabled:text-[var(--pp-place-candidate-disabled-content)]">{position < total ? '적용하고 다음' : '선택한 정보로 저장'}</button>
        {total > 1 && <button type="button" onClick={onApplyAllIncoming} aria-describedby="all-incoming-impact" className="min-h-[52px] w-full rounded-full border border-[var(--pp-place-candidate-border)] bg-[var(--pp-place-candidate-surface)] px-6 text-base leading-6 font-bold">모두 새 정보로 저장</button>}
        <p id="all-incoming-impact" className="text-center text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">{total > 1 ? <>앞서 고른 기존 정보도 포함해<br />충돌 {total}곳을 모두 새 정보로 저장해요</> : '선택을 마치면 바로 저장돼요'}</p>
      </footer>
    </div>
  </div>;
}
