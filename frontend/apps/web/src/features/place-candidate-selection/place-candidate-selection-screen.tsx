'use client';

import Image, { type StaticImageData } from 'next/image';
import { useEffect, useRef, useState, type ReactNode, type Ref, type RefObject } from 'react';
import {
  isPlaceResolutionSourcePreviewUrl,
  parseCanonicalInstagramUrl,
  naverMapActionLabel,
  type ClientPlaceCandidate,
  type ClientPlaceRow,
  type ClientPlaceView,
} from '@pinpop/shared';

import { LoadingSpinner } from '../../components/layout/loading-spinner';
import { ProductSheet } from '../../components/layout/product-sheet';
import { Button, Text } from '../../components/ui';

import { RESOLUTION_STATE_COPY, type PlaceCandidateSelectionPresentation } from './selection-model';
import type { SavedPlaceSavePresentation } from './saved-place-save-controller';
import type { PlaceSelectionState } from './selection-state';
import {
  createSourceHeroPresentation,
  type PlaceResolutionSourceSummary,
  type WebSavedPlaceSaveOutcomeCounts,
} from './place-candidate-selection-v3-presentation';
import cafeIcon from './assets/category-cafe.png';
import popupIcon from './assets/category-popup.png';
import { CandidateV2Icon } from './candidate-v2-icon';
import checkIcon from './assets/check.png';
import emptyPlaceSquirrel from './assets/empty-place-squirrel.png';
import errorIcon from './assets/error.png';
import foodIcon from './assets/category-restaurant.png';
import heroGradient from './assets/hero-gradient.png';
import loadingIcon from './assets/loading.png';
import mapBrandIcon from './assets/map-brand.png';
import mapIcon from './assets/map.png';
import radioIcon from './assets/radio.png';

export { createPlaceResolutionSourceSummary } from './place-candidate-selection-v3-presentation';
export type { PlaceResolutionSourceSummary } from './place-candidate-selection-v3-presentation';

type StagedWebSavedPlaceSavePresentation = SavedPlaceSavePresentation & {
  readonly outcomeCounts?: WebSavedPlaceSaveOutcomeCounts | null;
};

type CandidateChoiceSession = Readonly<{
  instance: number;
  membershipKey: string;
  principalEpoch: number;
  row: ClientPlaceRow;
  saveSnapshot: SavedPlaceSavePresentation;
}>;

const FOCUSABLE_SELECTOR = [
  'button:not([disabled])',
  'a[href]',
  'input:not([disabled])',
  'select:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
].join(',');

export function isVerifiedKakaoPlaceUrl(placeUrl: string): boolean {
  try {
    const parsed = new URL(placeUrl);
    return (
      parsed.protocol === 'https:' &&
      parsed.hostname === 'place.map.kakao.com' &&
      parsed.port.length === 0 &&
      parsed.username.length === 0 &&
      parsed.password.length === 0 &&
      parsed.search.length === 0 &&
      parsed.hash.length === 0 &&
      /^\/[0-9]+$/.test(parsed.pathname)
    );
  } catch {
    return false;
  }
}

export type SourcePreviewLoadPhase = 'LOADING' | 'LOADED' | 'ERROR';

export interface SourcePreviewLoadState {
  readonly phase: SourcePreviewLoadPhase;
  readonly url: string | null;
}

export type HeroMediaState = 'VALID_PREVIEW' | 'PLACEHOLDER';

export function resolveHeroMediaState(
  previewImageUrl: string | null,
  loadState: SourcePreviewLoadState,
): HeroMediaState {
  return isPlaceResolutionSourcePreviewUrl(previewImageUrl) &&
    loadState.url === previewImageUrl &&
    loadState.phase === 'LOADED'
    ? 'VALID_PREVIEW'
    : 'PLACEHOLDER';
}

const HERO_FRAME_CLASS =
  'relative flex min-h-[196px] min-w-0 w-full flex-col justify-between overflow-hidden rounded-[20px] p-4 text-white';

function SourceSummaryHeroMedia({
  badge,
  previewImageUrl,
  title,
}: {
  readonly badge: string;
  readonly previewImageUrl: string | null;
  readonly title: string;
}) {
  const [loadState, setLoadState] = useState<SourcePreviewLoadState>({
    phase: 'LOADING',
    url: previewImageUrl,
  });
  const mediaState = resolveHeroMediaState(previewImageUrl, loadState);

  return (
    <>
      <span
        aria-hidden="true"
        className="absolute inset-0 bg-[var(--pp-place-candidate-hero-end)] bg-cover bg-center"
        data-hero-media-state={mediaState}
        style={{ backgroundImage: `url(${heroGradient.src})` }}
      />
      {previewImageUrl === null ? null : (
        // eslint-disable-next-line @next/next/no-img-element -- PP-147 forbids the Next image optimizer for signed Meta CDN URLs.
        <img
          alt=""
          aria-hidden="true"
          className={`absolute inset-0 h-full w-full object-cover ${
            mediaState === 'VALID_PREVIEW' ? 'opacity-100' : 'opacity-0'
          }`}
          referrerPolicy="no-referrer"
          src={previewImageUrl}
          onError={() => setLoadState({ phase: 'ERROR', url: previewImageUrl })}
          onLoad={() => setLoadState({ phase: 'LOADED', url: previewImageUrl })}
        />
      )}
      {mediaState === 'VALID_PREVIEW' ? (
        <span aria-hidden="true" className="absolute inset-0 bg-[rgba(0,0,0,0.28)]" />
      ) : null}
      <div
        className="relative z-10 flex items-center gap-2 text-xs leading-[18px]"
        aria-label={`출처 유형, ${badge}`}
        role="group"
      >
        <span aria-hidden="true">▶</span>
        <span>{badge}</span>
      </div>
      <h2 className="relative z-10 m-0 max-w-full text-[17px] leading-6 font-bold tracking-[-0.17px] [overflow-wrap:anywhere] whitespace-pre-wrap">
        {title}
      </h2>
    </>
  );
}

export function SourceSummaryHero({ summary }: { readonly summary: PlaceResolutionSourceSummary }) {
  const previewImageUrl = isPlaceResolutionSourcePreviewUrl(summary.previewImageUrl)
    ? summary.previewImageUrl
    : null;
  const sourceUrl =
    parseCanonicalInstagramUrl(summary.sourceUrl) === null ? null : summary.sourceUrl;
  const source = createSourceHeroPresentation(summary);

  return (
    <section aria-label="원본 요약" className="grid grid-cols-1 gap-5">
      <div className={`${HERO_FRAME_CLASS} col-start-1 row-start-1`}>
        <SourceSummaryHeroMedia
          key={previewImageUrl ?? 'placeholder'}
          badge={source.badge}
          previewImageUrl={previewImageUrl}
          title={source.title}
        />
      </div>
      {source.tags.length === 0 ? null : (
        <div
          aria-label={`출처 태그, ${source.tags.map((tag) => tag.text).join(', ')}`}
          className="col-start-1 row-start-2 flex flex-wrap items-center gap-2"
          role="list"
        >
          {source.tags.map((tag, index) => (
            <span
              key={`${index}:${tag.type}:${tag.text}`}
              className={`max-w-full rounded-[var(--pp-radius-full)] px-3 py-1 text-xs leading-[18px] font-bold break-words ${
                tag.type === 'CATEGORY'
                  ? 'bg-[var(--pp-category-cafe-soft)] text-[var(--pp-place-candidate-text-secondary)]'
                  : 'bg-[var(--pp-place-candidate-disabled-surface)] text-[var(--pp-place-candidate-text-secondary)]'
              }`}
              role="listitem"
            >
              {tag.text}
            </span>
          ))}
        </div>
      )}
      {sourceUrl === null ? null : (
        <a
          aria-label="Instagram 원본 게시물 열기"
          className="z-20 col-start-1 row-start-1 rounded-[20px] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)]"
          href={sourceUrl}
          referrerPolicy="no-referrer"
          rel="noopener noreferrer"
          target="_blank"
        />
      )}
    </section>
  );
}

function rowStateLabel(row: ClientPlaceRow, selected: boolean): string {
  if (row.state === 'SINGLE_CANDIDATE') return '후보 1곳';
  if (selected) return '선택 완료';
  if (row.state === 'NEEDS_CHOICE') return `후보 ${row.candidates.length}곳 · 선택 필요`;
  if (row.state === 'LOOKUP_FAILED') return '조회 실패';
  return '후보 없음';
}

/** Presentation only; category never changes candidate identity or selection. */
function categoryThumbnail(categoryName: string | null | undefined): StaticImageData {
  const segments = (categoryName ?? '').split('>').map((value) => value.trim());
  if (
    segments.some((value) =>
      /^(팝업|팝업스토어|팝업 스토어|전시|전시관|전시장|전시회)$/.test(value),
    )
  )
    return popupIcon;
  if (segments.some((value) => /^(카페|커피전문점|커피숍|디저트카페|카페,디저트)$/.test(value)))
    return cafeIcon;
  if (segments.some((value) => /^(음식점|식당|맛집|푸드|술집|주점)$/.test(value))) return foodIcon;
  return mapIcon;
}

function RowThumbnail({
  categoryName,
  selected,
}: {
  readonly categoryName: string | null | undefined;
  readonly selected: boolean;
}) {
  const source = categoryThumbnail(categoryName);
  const size = source === mapIcon ? 20 : 30;
  return (
    <span
      aria-hidden="true"
      className={`flex size-10 shrink-0 items-center justify-center overflow-hidden rounded-[14px] ${selected ? 'bg-[var(--pp-place-candidate-surface)]' : 'bg-[var(--pp-place-candidate-page)]'}`}
    >
      <Image
        alt=""
        src={source}
        width={size}
        height={size}
        style={{ width: size, height: size }}
        className="object-contain"
      />
    </span>
  );
}

function DirectFindAffordance({
  compact = false,
  onClick,
  label = '직접 찾기',
}: {
  readonly compact?: boolean;
  readonly onClick?: () => void;
  readonly label?: string;
}) {
  return (
    <button
      aria-label={label}
      disabled={onClick === undefined}
      onClick={onClick}
      type="button"
      className={`${compact ? '-my-2 min-w-16' : 'w-full'} inline-flex min-h-11 shrink-0 items-center justify-start rounded-full text-xs leading-[18px] font-bold text-[var(--pp-place-candidate-cta)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)] disabled:cursor-not-allowed disabled:opacity-50`}
    >
      <span className="rounded-[9px] bg-[var(--pp-place-candidate-accent-soft)] px-2.5 py-[5px]">
        {label}
      </span>
    </button>
  );
}

function NaverProviderLink({
  candidate,
}: {
  readonly candidate: Extract<ClientPlaceCandidate, { provider: 'NAVER' }>;
}) {
  const { mapAction } = candidate.neutral;
  const label = naverMapActionLabel(mapAction);
  return (
    <a
      href={mapAction.url}
      target="_blank"
      rel="noopener noreferrer"
      referrerPolicy="no-referrer"
      aria-label={`${candidate.providerPlaceName} ${label}`}
      className="ml-auto inline-flex min-h-11 shrink-0 items-center rounded-full px-2 text-xs text-[var(--pp-place-candidate-cta)]"
    >
      {label}
    </a>
  );
}

function ProviderLink({
  candidate,
  selected = false,
}: {
  readonly candidate: ClientPlaceCandidate;
  readonly selected?: boolean;
}) {
  if (candidate.provider === 'NAVER') return <NaverProviderLink candidate={candidate} />;
  if (candidate.provider !== 'KAKAO' || !isVerifiedKakaoPlaceUrl(candidate.placeUrl)) return null;
  return (
    <a
      aria-label={`${candidate.providerPlaceName} 카카오맵에서 보기`}
      href={candidate.placeUrl}
      referrerPolicy="no-referrer"
      rel="noopener noreferrer"
      target="_blank"
      className="-my-2 ml-auto inline-flex min-h-11 shrink-0 items-center justify-end rounded-full text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)]"
    >
      <span
        className={`rounded-[9px] px-2.5 py-[5px] ${selected ? 'bg-[var(--pp-place-candidate-surface)]' : 'bg-[var(--pp-place-candidate-page)]'}`}
      >
        카카오맵에서 보기
      </span>
    </a>
  );
}

function ProviderIconLink({ candidate }: { readonly candidate: ClientPlaceCandidate }) {
  if (candidate.provider === 'NAVER') return <NaverProviderLink candidate={candidate} />;
  if (candidate.provider !== 'KAKAO' || !isVerifiedKakaoPlaceUrl(candidate.placeUrl)) return null;
  return (
    <a
      aria-label={`${candidate.providerPlaceName} 카카오맵에서 보기`}
      href={candidate.placeUrl}
      referrerPolicy="no-referrer"
      rel="noopener noreferrer"
      target="_blank"
      className="flex h-11 w-11 shrink-0 items-center justify-center self-center rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)]"
    >
      <span className="flex h-7 w-7 items-center justify-center rounded-full bg-[var(--pp-place-candidate-accent-soft)]">
        <Image
          aria-hidden="true"
          alt=""
          src={mapBrandIcon}
          width={15}
          height={15}
          className="h-[15px] w-[15px] object-contain"
        />
      </span>
    </a>
  );
}

function CandidateChoice({
  candidate,
  captionPlaceName,
  onToggle,
  selected,
}: {
  readonly candidate: ClientPlaceCandidate;
  readonly captionPlaceName: string;
  readonly onToggle: () => void;
  readonly selected: boolean;
}) {
  return (
    <div
      className={`flex min-h-[72px] w-full min-w-0 items-center overflow-hidden rounded-[16px] ${
        selected
          ? 'border-[1.5px] border-[var(--pp-place-candidate-accent)] bg-[var(--pp-place-candidate-accent-soft)]'
          : 'border border-[var(--pp-place-candidate-border-subtle)] bg-[var(--pp-place-candidate-surface)]'
      }`}
    >
      <button
        aria-label={`${captionPlaceName} 후보 ${candidate.providerPlaceName}`}
        aria-pressed={selected}
        type="button"
        className="flex min-h-[72px] min-w-0 flex-1 items-center gap-2 px-3 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-[var(--pp-place-candidate-brand)]"
        onClick={onToggle}
      >
        <span
          aria-hidden="true"
          className={`order-3 flex h-6 w-6 shrink-0 items-center justify-center overflow-hidden rounded-full border-[1.5px] ${selected ? 'border-[var(--pp-place-candidate-brand)] bg-[var(--pp-place-candidate-brand)]' : 'border-[var(--pp-place-candidate-border)]'}`}
        >
          <Image
            alt=""
            src={selected ? checkIcon : radioIcon}
            width={14}
            height={14}
            className={selected ? 'h-[14px] w-[14px] object-contain' : 'hidden'}
          />
        </span>
        <span className="min-w-0 flex-1">
          <span className="block text-[15px] leading-[22px] font-bold break-words">
            {candidate.providerPlaceName}
          </span>
          <span className="mt-1 block text-xs leading-[18px] break-words text-[var(--pp-place-candidate-text-secondary)]">
            {candidate.displayAddress}
          </span>
        </span>
      </button>
      <ProviderIconLink candidate={candidate} />
    </div>
  );
}

export function PlaceCandidateRowView({
  expanded,
  onExpandedChange,
  onRetry,
  onToggle,
  onDirectFind,
  row,
  selections,
  provider = 'KAKAO',
}: {
  readonly expanded: boolean;
  readonly onExpandedChange: (expanded: boolean) => void;
  readonly onRetry?: () => void;
  readonly onToggle: (placeContextId: string, candidateId: string) => void;
  readonly onDirectFind?: () => void;
  readonly row: ClientPlaceRow;
  readonly selections: PlaceSelectionState;
  readonly provider?: 'KAKAO' | 'NAVER';
}) {
  const selectedCandidate = row.candidates.find(
    (candidate) => candidate.candidateId === selections[row.placeContextId],
  );
  const selected = selectedCandidate !== undefined;
  const singleCandidate = row.state === 'SINGLE_CANDIDATE' ? row.candidates[0] : undefined;
  const displayedCandidate = selectedCandidate ?? singleCandidate;
  const privatePlace = displayedCandidate?.provider === 'USER_CONFIRMED';
  const manual = privatePlace || displayedCandidate?.candidateId.startsWith('ms:') === true;
  const title = displayedCandidate?.providerPlaceName ?? row.captionPlaceName;
  const address =
    displayedCandidate?.displayAddress ??
    row.addressHint ??
    row.candidates[0]?.displayAddress ??
    (row.state === 'LOOKUP_FAILED'
      ? `${provider === 'NAVER' ? '네이버' : '카카오'} 조회에 실패했어요`
      : row.state === 'UNRESOLVED'
        ? '일치하는 장소를 찾지 못했어요'
        : '주소 정보 없음');
  const badgeClass = selected
    ? 'bg-[#d2f0e9] text-[var(--pp-place-candidate-cta)]'
    : row.state === 'LOOKUP_FAILED'
      ? 'bg-[var(--pp-place-candidate-error-soft)] text-[var(--pp-place-candidate-error-ink)]'
      : row.state === 'NEEDS_CHOICE'
        ? 'bg-[var(--pp-place-candidate-warning-soft)] text-[var(--pp-place-candidate-warning-ink)]'
        : 'bg-[var(--pp-place-candidate-page)] text-[var(--pp-place-candidate-text-secondary)]';
  return (
    <article
      aria-label={`${row.captionPlaceName} 후보 그룹`}
      role="listitem"
      className={`flex min-h-24 w-full min-w-0 flex-col gap-2 rounded-[20px] border px-3 py-[7px] ${selected ? 'border-[#a6e1d4] bg-[var(--pp-place-candidate-accent-soft)]' : 'border-[var(--pp-place-candidate-border-subtle)] bg-[var(--pp-place-candidate-surface)]'}`}
    >
      <div className="flex min-h-11 items-center gap-3">
        <RowThumbnail
          categoryName={displayedCandidate?.categoryName ?? row.candidates[0]?.categoryName}
          selected={selected}
        />
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          <span className="truncate text-[17px] leading-6 font-bold tracking-[-0.25px]">
            {title}
          </span>
          <span className="truncate text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">
            {address}
          </span>
        </div>
        {row.state === 'NEEDS_CHOICE' ? (
          <button
            aria-expanded={expanded}
            aria-label={`${row.captionPlaceName} 후보 비교하기`}
            onClick={() => onExpandedChange(true)}
            type="button"
            className="flex size-11 shrink-0 items-center justify-center rounded-full"
          >
            {selected ? (
              <span className="flex size-[22px] items-center justify-center rounded-full bg-[var(--pp-place-candidate-brand)]">
                <CandidateV2Icon name="check" />
              </span>
            ) : (
              <CandidateV2Icon name="chevron" />
            )}
          </button>
        ) : singleCandidate === undefined ? null : (
          <button
            aria-label={`${row.captionPlaceName} 후보 ${selected ? '선택 해제' : '선택'}`}
            aria-pressed={selected}
            onClick={() => onToggle(row.placeContextId, singleCandidate.candidateId)}
            type="button"
            className="flex size-11 shrink-0 items-center justify-center rounded-full"
          >
            <span
              aria-hidden="true"
              className={`flex size-[22px] items-center justify-center rounded-full border-[1.5px] ${selected ? 'border-[var(--pp-place-candidate-brand)] bg-[var(--pp-place-candidate-brand)]' : 'border-[var(--pp-place-candidate-border)]'}`}
            >
              {selected ? <CandidateV2Icon name="check" /> : null}
            </span>
          </button>
        )}
      </div>
      <div className="flex min-h-7 flex-wrap items-center justify-between gap-x-2 gap-y-2">
        <div className="flex min-h-7 items-center gap-2">
          <span className={`rounded-[7px] px-2 py-[3px] text-[11px] leading-4 ${badgeClass}`}>
            {privatePlace ? '직접 등록' : manual ? '직접 선택' : rowStateLabel(row, selected)}
          </span>
          <DirectFindAffordance
            compact
            onClick={onDirectFind}
            label={manual ? '장소 변경' : '직접 찾기'}
          />
        </div>
        {displayedCandidate !== undefined ? (
          <ProviderLink candidate={displayedCandidate} selected={selected} />
        ) : row.state === 'NEEDS_CHOICE' ? (
          <button
            aria-label={`${row.captionPlaceName} 후보 선택`}
            type="button"
            onClick={() => onExpandedChange(true)}
            className="-my-2 ml-auto inline-flex min-h-11 items-center text-xs leading-[18px] font-bold text-[var(--pp-place-candidate-cta)]"
          >
            <span className="rounded-[9px] bg-[var(--pp-place-candidate-accent-soft)] px-2.5 py-[5px]">
              후보 선택
            </span>
          </button>
        ) : row.state === 'LOOKUP_FAILED' && row.retryable && onRetry !== undefined ? (
          <button
            aria-label="전체 다시 시도"
            type="button"
            onClick={onRetry}
            className="-my-2 ml-auto inline-flex min-h-11 items-center text-xs leading-[18px] font-bold text-[var(--pp-place-candidate-cta)]"
          >
            <span className="rounded-[9px] bg-[var(--pp-place-candidate-accent-soft)] px-2.5 py-[5px]">
              다시 시도
            </span>
          </button>
        ) : null}
      </div>
    </article>
  );
}

function PlaceCandidateRow({
  onOpenChoice,
  onDirectFind,
  onRetry,
  onToggle,
  row,
  selections,
  provider,
}: {
  readonly provider: 'KAKAO' | 'NAVER';
  readonly onRetry?: () => void;
  readonly onDirectFind?: () => void;
  readonly onOpenChoice: (row: ClientPlaceRow) => void;
  readonly onToggle: (placeContextId: string, candidateId: string) => void;
  readonly row: ClientPlaceRow;
  readonly selections: PlaceSelectionState;
}) {
  return (
    <PlaceCandidateRowView
      expanded={false}
      provider={provider}
      row={row}
      selections={selections}
      onExpandedChange={() => onOpenChoice(row)}
      onRetry={onRetry}
      onDirectFind={onDirectFind}
      onToggle={onToggle}
    />
  );
}

export interface WebSaveCtaPresentation {
  readonly enabled: boolean;
  readonly label: string;
  readonly useSaveAction: boolean;
}

export function createWebSaveCtaPresentation(
  savePresentation: StagedWebSavedPlaceSavePresentation,
  canCommit: boolean,
  selected: number,
): WebSaveCtaPresentation {
  const actionLabel =
    savePresentation.action === 'compare-again'
      ? '정보 다시 비교'
      : savePresentation.action === 'retry'
      ? '다시 시도'
      : savePresentation.action === 'recheck'
        ? '장소 다시 확인'
        : savePresentation.action === 'login'
          ? '로그인'
          : savePresentation.action === 'policy'
            ? '약관 확인'
            : savePresentation.action === 'reload'
              ? '로그인 상태 확인'
              : null;
  if (savePresentation.phase === 'idle') {
    return {
      enabled: selected > 0 && canCommit,
      label: selected === 0 ? '장소를 선택해주세요' : `${selected}곳 저장하기`,
      useSaveAction: false,
    };
  }
  if (savePresentation.phase === 'saving') {
    return { enabled: false, label: '저장 중…', useSaveAction: false };
  }
  if (savePresentation.phase === 'succeeded') {
    return { enabled: false, label: '저장 완료', useSaveAction: false };
  }
  if (savePresentation.phase === 'retryable-failed') {
    return {
      enabled: savePresentation.action !== null && !savePresentation.busy,
      label: actionLabel ?? '다시 시도',
      useSaveAction: true,
    };
  }
  return {
    enabled: savePresentation.action !== null && !savePresentation.busy,
    label: actionLabel ?? savePresentation.buttonLabel,
    useSaveAction: true,
  };
}

function SaveFeedback({
  saveFeedbackRef,
  savePresentation,
}: {
  readonly saveFeedbackRef: Ref<HTMLDivElement>;
  readonly savePresentation: StagedWebSavedPlaceSavePresentation;
}) {
  if (savePresentation.phase === 'succeeded') {
    const counts = savePresentation.outcomeCounts;
    if (counts == null || counts.total === 0) return null;
    return (
      <div
        ref={saveFeedbackRef}
        aria-label={`${counts.total}곳이 저장되었어요. 새 카드 ${counts.created}곳 · 출처 추가 ${counts.sourceAttached}곳 · 이미 저장됨 ${counts.alreadySaved}곳`}
        aria-live="polite"
        className="absolute bottom-[calc(100%+24px)] left-1/2 flex min-h-12 max-w-[calc(100%_-_40px)] -translate-x-1/2 items-center gap-[10px] rounded-[var(--pp-radius-full)] border border-[var(--pp-place-candidate-border-subtle)] bg-[var(--pp-place-candidate-surface)] py-3 pr-4 pl-[14px] text-center text-[13px] leading-5 font-bold break-words text-[var(--pp-place-candidate-text-primary)] shadow-[0_8px_12px_rgba(30,27,24,0.08)] outline-none"
        role="status"
        tabIndex={-1}
      >
        <span
          aria-hidden="true"
          className="flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-[var(--pp-place-candidate-success-fill)]"
        >
          <Image alt="" src={checkIcon} width={14} height={14} />
        </span>
        <span>{counts.total}곳이 저장되었어요</span>
      </div>
    );
  }
  if (savePresentation.message === null) return null;
  const isError = savePresentation.tone === 'error';
  return (
    <div
      ref={saveFeedbackRef}
      aria-live={isError ? 'assertive' : 'polite'}
      className="absolute right-5 bottom-[calc(100%+20px)] left-5 mx-auto flex min-h-16 max-w-[350px] items-center gap-[10px] rounded-[18px] border border-[var(--pp-place-candidate-border-subtle)] bg-[var(--pp-place-candidate-surface)] px-[14px] py-3 text-[13px] leading-5 font-bold text-[var(--pp-place-candidate-text-primary)] shadow-[0_8px_12px_rgba(30,27,24,0.08)] outline-none"
      role={isError ? 'alert' : 'status'}
      tabIndex={-1}
    >
      {isError ? <Image aria-hidden="true" alt="" src={errorIcon} width={24} height={24} /> : null}
      <span>{savePresentation.message}</span>
    </div>
  );
}

function ConfirmationBar({
  canCommit,
  onCommit,
  onHeightChange,
  onSaveAction,
  saveFeedbackRef,
  savePresentation,
  selectable,
  selected,
}: {
  readonly canCommit: boolean;
  readonly onCommit: () => void;
  readonly onHeightChange: (height: number) => void;
  readonly onSaveAction: () => void;
  readonly saveFeedbackRef: Ref<HTMLDivElement>;
  readonly savePresentation: StagedWebSavedPlaceSavePresentation;
  readonly selectable: number;
  readonly selected: number;
}) {
  const barRef = useRef<HTMLDivElement>(null);
  const cta = createWebSaveCtaPresentation(savePresentation, canCommit, selected);
  useEffect(() => {
    const bar = barRef.current;
    if (bar === null) return;
    const measure = () => {
      const height = bar.getBoundingClientRect().height;
      if (height > 0) onHeightChange(height);
    };
    measure();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(bar);
    return () => observer.disconnect();
  }, [onHeightChange]);

  return (
    <div
      ref={barRef}
      data-testid="place-selection-confirmation-bar"
      className="fixed inset-x-0 bottom-0 z-30 mx-auto flex min-h-[106px] w-full max-w-[390px] flex-col items-center justify-start gap-2 bg-[var(--pp-place-candidate-page)] px-5 pt-3 pb-[max(24px,env(safe-area-inset-bottom))]"
    >
      <button
        aria-busy={savePresentation.busy}
        aria-label={`선택 ${selected}곳, 선택 가능 ${selectable}곳, ${cta.label}`}
        className="flex min-h-[52px] w-full max-w-[350px] items-center justify-center gap-2 rounded-full bg-[var(--pp-place-candidate-cta)] px-6 py-2 text-[15px] leading-6 font-bold text-[var(--pp-place-candidate-on-cta)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)] disabled:cursor-not-allowed disabled:bg-[var(--pp-place-candidate-disabled-surface)] disabled:text-[var(--pp-place-candidate-disabled-content)]"
        disabled={!cta.enabled}
        type="button"
        onClick={cta.useSaveAction ? onSaveAction : onCommit}
      >
        {savePresentation.phase === 'saving' ? (
          <Image
            aria-hidden="true"
            alt=""
            src={loadingIcon}
            width={18}
            height={18}
            className="h-[18px] w-[18px] animate-spin"
          />
        ) : null}
        <span>{cta.label}</span>
      </button>
      <p className="m-0 text-center text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">
        선택한 장소만 보관함에 저장돼요
      </p>
      <SaveFeedback saveFeedbackRef={saveFeedbackRef} savePresentation={savePresentation} />
    </div>
  );
}

export function PlaceCandidateSelectionScreen<Row extends ClientPlaceRow>({
  headingRef,
  notice,
  onCommit,
  onDirectFind,
  onRetry,
  onSaveAction,
  onReturnToPrimary,
  onToggle,
  principalEpoch,
  presentation,
  provider = 'KAKAO',
  savePresentation,
  selections,
  summary,
}: {
  readonly headingRef: Ref<HTMLHeadingElement>;
  readonly notice?: string;
  readonly onCommit: () => void;
  readonly onDirectFind?: (row: Row | null) => void;
  readonly onOpenUrlModal: () => void;
  readonly onRetry: () => void;
  readonly onSaveAction: () => void;
  readonly onReturnToPrimary: () => void;
  readonly onToggle: (placeContextId: string, candidateId: string) => void;
  readonly principalEpoch: number;
  readonly presentation: Pick<PlaceCandidateSelectionPresentation, 'actions' | 'counts' | 'canCommit'> & {
    readonly view: Omit<ClientPlaceView, 'rows'> & { readonly rows: readonly Row[] };
  };
  readonly provider?: 'KAKAO' | 'NAVER';
  readonly savePresentation: StagedWebSavedPlaceSavePresentation;
  readonly selections: PlaceSelectionState;
  readonly summary: PlaceResolutionSourceSummary;
}) {
  const saveFeedbackRef = useRef<HTMLDivElement>(null);
  const [confirmationBarHeight, setConfirmationBarHeight] = useState(106);
  const [choiceSession, setChoiceSession] = useState<CandidateChoiceSession | null>(null);
  const [choiceDraft, setChoiceDraft] = useState<string | null>(null);
  const nextChoiceInstanceRef = useRef(0);
  const choiceFocusRestoreRequestedRef = useRef(false);
  const previousSavePhaseRef = useRef(savePresentation.phase);
  useEffect(() => {
    const previous = previousSavePhaseRef.current;
    previousSavePhaseRef.current = savePresentation.phase;
    if (
      previous === savePresentation.phase ||
      savePresentation.phase === 'idle' ||
      savePresentation.phase === 'saving'
    )
      return;
    window.requestAnimationFrame(() => saveFeedbackRef.current?.focus());
  }, [savePresentation.phase]);
  const showBar =
    (presentation.view.state === 'READY' || presentation.view.state === 'PARTIAL') &&
    presentation.counts.selectable > 0;
  const canRetry = presentation.actions.includes('RETRY');
  const selectionLocked =
    savePresentation.selectionFrozen === true ||
    savePresentation.busy ||
    savePresentation.phase === 'succeeded' ||
    savePresentation.phase === 'terminal-failed';
  const choiceMembershipKey = presentation.view.rows
    .map(
      (row) =>
        `${row.placeContextId}:${row.candidates.map(({ candidateId }) => candidateId).join(',')}`,
    )
    .join('|');
  const choiceRow =
    choiceSession !== null &&
    !selectionLocked &&
    choiceSession.principalEpoch === principalEpoch &&
    choiceSession.saveSnapshot === savePresentation &&
    choiceSession.membershipKey === choiceMembershipKey
      ? (presentation.view.rows.find((row) => row === choiceSession.row) ?? null)
      : null;
  const closeChoice = () => {
    choiceFocusRestoreRequestedRef.current = true;
    setChoiceSession(null);
    setChoiceDraft(null);
  };
  const openChoice = (row: ClientPlaceRow) => {
    if (selectionLocked || row.state !== 'NEEDS_CHOICE') return;
    choiceFocusRestoreRequestedRef.current = false;
    const instance = ++nextChoiceInstanceRef.current;
    setChoiceSession({
      instance,
      membershipKey: choiceMembershipKey,
      principalEpoch,
      row,
      saveSnapshot: savePresentation,
    });
    setChoiceDraft(selections[row.placeContextId] ?? null);
  };
  const confirmChoice = () => {
    if (choiceRow === null || choiceDraft === null || selectionLocked) return;
    const candidate = choiceRow.candidates.find(({ candidateId }) => candidateId === choiceDraft);
    if (candidate === undefined) return;
    if (selections[choiceRow.placeContextId] !== candidate.candidateId) {
      onToggle(choiceRow.placeContextId, candidate.candidateId);
    }
    closeChoice();
  };

  return (
    <>
      <main
        aria-hidden={choiceRow === null ? undefined : true}
        id="main-content"
        inert={choiceRow === null ? undefined : true}
        className={`min-h-dvh w-full bg-[var(--pp-place-candidate-page)] text-[var(--pp-place-candidate-text-primary)] ${showBar ? '' : 'pb-8'}`}
        style={showBar ? { paddingBottom: `calc(${confirmationBarHeight}px + 8px)` } : undefined}
      >
        <div className="mx-auto w-full max-w-[390px]">
          <div aria-hidden="true" className="h-[max(44px,env(safe-area-inset-top))]" />
          <header className="flex min-h-[72px] items-center justify-between px-5">
            <div>
              <h1
                ref={headingRef}
                tabIndex={-1}
                className="m-0 text-[22px] leading-7 font-bold tracking-[-0.22px] outline-none"
              >
                추출 결과
              </h1>
              <p className="mt-1 text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">
                링크가 자동으로 정리되었어요
              </p>
            </div>
            <button
              aria-label="추출 결과 닫기"
              type="button"
              className="flex h-11 w-11 items-center justify-center rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-place-candidate-brand)]"
              onClick={onReturnToPrimary}
            >
              <CandidateV2Icon name="close" />
            </button>
          </header>

          <div className="grid gap-5 px-5 pb-2">
            <SourceSummaryHero summary={summary} />
            {notice && (
              <p
                role="alert"
                className="rounded-[var(--pp-radius-md)] bg-[var(--pp-place-candidate-error-soft)] p-3 text-sm text-[var(--pp-place-candidate-error-ink)]"
              >
                {notice}
              </p>
            )}
            {presentation.view.countMismatch === null ? null : (
              <p
                role="status"
                className="rounded-[var(--pp-radius-md)] bg-[var(--pp-place-candidate-error-soft)] p-3 text-sm text-[var(--pp-place-candidate-error-ink)]"
              >
                게시물 표기 {presentation.view.countMismatch.declared}곳 중 현재{' '}
                {presentation.view.countMismatch.extracted}곳을 확인했어요.
              </p>
            )}

            <section
              aria-labelledby="place-candidate-section-title"
              className="grid gap-3"
              inert={
                savePresentation.busy ||
                savePresentation.phase === 'succeeded' ||
                savePresentation.phase === 'terminal-failed'
                  ? true
                  : undefined
              }
            >
              <div className="flex min-h-6 items-center justify-between gap-2">
                <h2
                  id="place-candidate-section-title"
                  className="m-0 text-xs leading-[18px] font-bold"
                >
                  추출된 장소{' '}
                  <span className="ml-2 text-[var(--pp-place-candidate-cta)]">
                    {presentation.view.rows.length}
                  </span>
                </h2>
                <span className="text-xs leading-[18px] text-[var(--pp-place-candidate-brand)]">
                  {presentation.counts.selected}곳 선택
                </span>
              </div>
              {presentation.view.state === 'NO_PLACES' && presentation.view.rows.length === 0 ? (
                <div className="grid min-h-[220px] gap-3 rounded-[16px] border border-[var(--pp-place-candidate-border-subtle)] p-[14px]">
                  <div className="flex min-h-[148px] flex-col items-center justify-center gap-[5px] rounded-[16px] bg-[var(--pp-place-candidate-surface)] px-4 py-6 text-center">
                    <Image
                      aria-hidden="true"
                      alt=""
                      src={emptyPlaceSquirrel}
                      width={60}
                      height={60}
                    />
                    <h3 className="m-0 text-[14px] leading-[17px] font-bold">
                      일치하는 장소를 찾지 못했어요
                    </h3>
                    <p className="m-0 max-w-[286px] text-[12px] leading-[15px] text-[var(--pp-place-candidate-text-tertiary)]">
                      {RESOLUTION_STATE_COPY.NO_PLACES.message}
                    </p>
                  </div>
                  <DirectFindAffordance
                    onClick={onDirectFind ? () => onDirectFind(null) : undefined}
                  />
                </div>
              ) : (
                <div className="grid gap-3" role="list">
                  {presentation.view.rows.map((row) => (
                    <PlaceCandidateRow
                      key={row.placeContextId}
                      row={row}
                      provider={provider}
                      selections={selections}
                      onOpenChoice={openChoice}
                      onDirectFind={onDirectFind ? () => onDirectFind(row) : undefined}
                      onRetry={canRetry ? onRetry : undefined}
                      onToggle={onToggle}
                    />
                  ))}
                </div>
              )}
            </section>
          </div>
        </div>
        {showBar ? (
          <ConfirmationBar
            canCommit={presentation.canCommit}
            onHeightChange={setConfirmationBarHeight}
            onSaveAction={onSaveAction}
            saveFeedbackRef={saveFeedbackRef}
            savePresentation={savePresentation}
            selectable={presentation.counts.selectable}
            selected={presentation.counts.selected}
            onCommit={onCommit}
          />
        ) : null}
      </main>
      {choiceRow === null ? null : (
        <ProductSheet
          geometry="candidate"
          label="정확한 장소를 골라주세요"
          onClose={closeChoice}
          restoreFocusWhen={() => choiceFocusRestoreRequestedRef.current}
        >
          <span
            aria-hidden="true"
            className="mx-auto h-1 w-8 shrink-0 rounded-full bg-[var(--pp-place-candidate-border)]"
          />
          <div className="flex min-h-11 items-center justify-between gap-2">
            <h2 className="text-[18px] leading-6 font-bold">정확한 장소를 골라주세요</h2>
            <button
              aria-label="후보 선택 닫기"
              className="flex h-11 w-11 items-center justify-center rounded-full text-xl"
              onClick={closeChoice}
              type="button"
            >
              ×
            </button>
          </div>
          <p className="text-xs leading-[18px] text-[var(--pp-place-candidate-text-secondary)]">
            저장하고자 하는 정확한 장소를 골라 주세요.
          </p>
          <div
            className="grid min-h-0 flex-1 [scrollbar-width:none] gap-2 overflow-y-auto [&::-webkit-scrollbar]:hidden"
            role="list"
          >
            {choiceRow.candidates.map((candidate) => (
              <div key={candidate.candidateId} role="listitem">
                <CandidateChoice
                  candidate={candidate}
                  captionPlaceName={choiceRow.captionPlaceName}
                  selected={choiceDraft === candidate.candidateId}
                  onToggle={() => setChoiceDraft(candidate.candidateId)}
                />
              </div>
            ))}
          </div>
          <DirectFindAffordance
            onClick={
              onDirectFind
                ? () => {
                    closeChoice();
                    onDirectFind(choiceRow);
                  }
                : undefined
            }
          />
          <button
            className="min-h-[52px] shrink-0 rounded-[14px] bg-[var(--pp-action-cta,#246e62)] px-6 text-[15px] leading-6 font-bold text-white disabled:bg-[var(--pp-place-candidate-disabled-surface)] disabled:text-[var(--pp-place-candidate-disabled-content)]"
            disabled={choiceDraft === null}
            onClick={confirmChoice}
            type="button"
          >
            {choiceDraft === null ? '장소를 선택해주세요' : '이 장소 선택하기'}
          </button>
        </ProductSheet>
      )}
    </>
  );
}

export function PlaceResolutionLoadingScreen({
  onCancel,
  queued,
}: {
  readonly onCancel: () => void;
  readonly queued?: boolean;
}) {
  const copy = RESOLUTION_STATE_COPY.LOADING;
  return (
    <main
      id="main-content"
      className="flex min-h-dvh flex-col items-center justify-center gap-6 bg-[var(--pp-color-canvas)] px-6 text-center"
    >
      <LoadingSpinner />
      <div role="status" aria-live="polite" className="grid gap-2">
        <h1 className="m-0 text-xl font-bold">{queued ? '분석 요청을 접수했어요' : copy.title}</h1>
        <Text className="text-[var(--pp-color-content-secondary)]">
          {queued
            ? '화면을 닫아도 분석은 계속돼요. 최근 분석에서 다시 확인할 수 있어요.'
            : copy.message}
        </Text>
      </div>
      <Button variant="secondary" onClick={onCancel}>
        {queued ? '닫기' : '취소'}
      </Button>
    </main>
  );
}

export function PlaceResolutionFailureScreen({
  canRetry,
  headingRef,
  message,
  onOpenUrlModal,
  onDirectFind,
  onRetry,
  onReturnToPrimary,
  retryLabel = '다시 시도',
}: {
  readonly canRetry: boolean;
  readonly headingRef: Ref<HTMLHeadingElement>;
  readonly message: string;
  readonly onOpenUrlModal: () => void;
  readonly onDirectFind?: () => void;
  readonly onRetry: () => void;
  readonly onReturnToPrimary: () => void;
  readonly retryLabel?: string;
}) {
  return (
    <main
      id="main-content"
      className="flex min-h-dvh flex-col justify-center gap-6 bg-[var(--pp-color-canvas)] p-6"
    >
      <h1 ref={headingRef} tabIndex={-1} className="m-0 text-xl font-bold outline-none">
        {RESOLUTION_STATE_COPY.FAILED.title}
      </h1>
      <p
        role="alert"
        className="rounded-[var(--pp-radius-md)] bg-[var(--pp-color-error-surface)] p-4 text-[var(--pp-color-error-content)]"
      >
        {message}
      </p>
      <div className="grid gap-2">
        {onDirectFind && <DirectFindAffordance onClick={onDirectFind} />}
        {canRetry ? <Button onClick={onRetry}>{retryLabel}</Button> : null}
        <Button variant="secondary" onClick={onOpenUrlModal}>
          새 URL 입력
        </Button>
        <Button variant="tertiary" onClick={onReturnToPrimary}>
          이전 화면
        </Button>
      </div>
    </main>
  );
}

export interface UrlEntryBottomSheetProps {
  readonly draft: string;
  readonly inlineError: string | null;
  readonly inputRef: RefObject<HTMLInputElement | null>;
  readonly visible: boolean;
  readonly recentJobs?: ReactNode;
  readonly onChangeDraft: (value: string) => void;
  readonly onDismiss: () => void;
  readonly onSubmit: () => void;
}

export function UrlEntryBottomSheet({
  draft,
  inlineError,
  inputRef,
  visible,
  recentJobs,
  onChangeDraft,
  onDismiss,
  onSubmit,
}: UrlEntryBottomSheetProps) {
  const dialogRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!visible) return;
    const frame = requestAnimationFrame(() => inputRef.current?.focus());
    return () => cancelAnimationFrame(frame);
  }, [inputRef, visible]);

  if (!visible) return null;
  return (
    <div className="fixed inset-0 z-50 mx-auto flex w-full max-w-[480px] items-end bg-[color-mix(in_srgb,var(--pp-color-content-primary)_42%,transparent)]">
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="place-url-dialog-title"
        className="w-full rounded-t-[var(--pp-radius-lg)] bg-[var(--pp-color-canvas)] px-5 pt-2 pb-[max(20px,env(safe-area-inset-bottom))] shadow-2xl"
        onKeyDown={(event) => {
          if (event.key === 'Escape') {
            event.preventDefault();
            onDismiss();
            return;
          }
          if (event.key !== 'Tab') return;
          const controls = [
            ...(dialogRef.current?.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR) ?? []),
          ];
          if (controls.length === 0) return;
          const first = controls[0]!;
          const last = controls.at(-1)!;
          if (event.shiftKey && document.activeElement === first) {
            event.preventDefault();
            last.focus();
          } else if (!event.shiftKey && document.activeElement === last) {
            event.preventDefault();
            first.focus();
          }
        }}
      >
        <div
          aria-hidden="true"
          className="mx-auto mb-4 h-1 w-12 rounded-full bg-[var(--pp-color-border-subtle)]"
        />
        <div className="flex items-start justify-between gap-4">
          <div>
            <h2 id="place-url-dialog-title" className="m-0 text-xl font-bold">
              정보 추출
            </h2>
            <Text className="mt-1 text-[var(--pp-color-content-secondary)]" textRole="caption">
              공개 Instagram 게시물 또는 릴스 URL을 입력해 주세요.
            </Text>
          </div>
          <button
            aria-label="URL 입력 닫기"
            type="button"
            className="flex h-11 w-11 items-center justify-center rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
            onClick={onDismiss}
          >
            ✕
          </button>
        </div>
        <form
          className="mt-5 grid gap-3"
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            onSubmit();
          }}
        >
          <label htmlFor="place-resolution-url" className="grid gap-2 text-sm font-bold">
            Instagram URL
            <input
              ref={inputRef}
              id="place-resolution-url"
              type="url"
              inputMode="url"
              autoComplete="off"
              value={draft}
              placeholder="https://www.instagram.com/p/..."
              className="min-h-12 w-full rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-surface)] px-4 text-base font-normal focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
              onChange={(event) => onChangeDraft(event.target.value)}
            />
          </label>
          {inlineError === null ? null : (
            <p
              role="alert"
              className="rounded-[var(--pp-radius-sm)] bg-[var(--pp-color-error-surface)] p-3 text-sm text-[var(--pp-color-error-content)]"
            >
              {inlineError}
            </p>
          )}
          <Button type="submit" size="lg" className="mt-1 w-full rounded-[var(--pp-radius-full)]">
            추출하기
          </Button>
        </form>
        {recentJobs}
      </div>
    </div>
  );
}
