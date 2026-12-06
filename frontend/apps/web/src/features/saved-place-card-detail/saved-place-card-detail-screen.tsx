'use client';
import type { PlaceImage } from '@pinpop/shared/place-images';
import { PlaceImageGallery } from './place-image-gallery';

/* eslint-disable @next/next/no-img-element -- original Figma SVGs and validated direct media URLs. */

import { DetailConfirmationProgress } from './saved-place-card-detail-confirmation-progress';
import { useEffect, useRef, useState } from 'react';
import { isSavedPlaceCardDetailCellVisible } from '@pinpop/shared/saved-place-card-detail-client';
import type {
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailClientState,
  SavedPlaceCardDetailDisclosureTarget,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailPlaceholderControlId,
} from '@pinpop/shared/saved-place-card-detail-client';
import { useHeaderTitleRow } from '../../components/layout/use-header-title-row';
import { LoadingSpinner } from '../../components/layout/loading-spinner';
import { ProductSheet } from '../../components/layout/product-sheet';
import { NaturalPlaceDescription } from './natural-place-description';
import {
  projectSignatureWebInformation,
  type WebDetailPresentation,
} from './web-detail-presentation';

export interface SavedPlaceCardDetailScreenProps {
  readonly placeImages?: readonly PlaceImage[];
  readonly state: SavedPlaceCardDetailClientState;
  readonly details?: WebDetailPresentation | null;
  readonly onBack: () => void;
  readonly onRetry: () => void;
  readonly onAuthAction: () => void;
  readonly onToggle: (target: SavedPlaceCardDetailDisclosureTarget) => void;
  readonly onPlaceholder: (controlId: SavedPlaceCardDetailPlaceholderControlId) => void;
  readonly favorite:
    | { readonly phase: 'loading' }
    | { readonly phase: 'failed'; readonly action: 'retry-read'; readonly value: boolean | null }
    | { readonly phase: 'saving' | 'unknown'; readonly value: boolean }
    | { readonly phase: 'ready'; readonly value: boolean; readonly revision: number };
  readonly onFavorite: () => void;
  readonly visit:
    | { readonly phase: 'loading' }
    | { readonly phase: 'failed' }
    | { readonly phase: 'ready'; readonly value: number };
  readonly onVisitRetry: () => void;
  readonly onDirections?: () => void;
}

const ASSETS = '/product-experience/detail';
const ACTION =
  'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#2c8a7b]';

function Icon({ name, size }: { readonly name: string; readonly size: number }) {
  return (
    <img
      alt=""
      aria-hidden
      className="shrink-0 object-contain"
      src={`${ASSETS}/${name}.svg`}
      style={{ width: size, height: size }}
    />
  );
}

function AppBar({
  onBack,
  onPlaceholder,
  bodyVisible,
}: {
  readonly onBack: () => void;
  readonly onPlaceholder: SavedPlaceCardDetailScreenProps['onPlaceholder'];
  readonly bodyVisible: boolean;
}) {
  const { headerRef, measurementRef, expanded } = useHeaderTitleRow(116);
  return (
    <header
      ref={headerRef}
      className={`relative z-30 flex shrink-0 flex-wrap items-end justify-between bg-[#f7f3ec] px-5 pt-[env(safe-area-inset-top)] ${expanded ? 'min-h-[calc(64px+env(safe-area-inset-top))] gap-y-2 pb-4' : 'h-[calc(64px+env(safe-area-inset-top))]'}`}
    >
      <span
        ref={measurementRef}
        aria-hidden="true"
        className="pointer-events-none invisible absolute w-max text-[22px] leading-6 font-bold tracking-normal whitespace-nowrap"
      >
        장소 상세
      </span>
      <button
        aria-label="뒤로"
        className={`flex h-12 w-11 items-center justify-center ${ACTION}`}
        onClick={onBack}
        type="button"
      >
        <Icon name="back" size={20} />
      </button>
      <h1
        className={`pointer-events-none text-center text-[22px] leading-6 font-bold tracking-normal ${expanded ? 'order-3 w-full break-words' : 'absolute inset-x-0 bottom-4'}`}
      >
        장소 상세
      </h1>
      <div className="relative flex h-12 items-center gap-2">
        {bodyVisible ? (
          <>
            <button
              aria-label="공유"
              className={`grid h-12 w-11 place-items-center ${ACTION}`}
              onClick={() => onPlaceholder('SHARE')}
              type="button"
            >
              <Icon name="share" size={20} />
            </button>
            <button
              aria-label="더보기"
              className={`grid h-12 w-11 place-items-center ${ACTION}`}
              onClick={() => onPlaceholder('MORE')}
              type="button"
            >
              <Icon name="more" size={20} />
            </button>
          </>
        ) : null}
      </div>
    </header>
  );
}

function Favorite({
  favorite,
  onFavorite,
}: Pick<SavedPlaceCardDetailScreenProps, 'favorite' | 'onFavorite'>) {
  const value = favorite.phase === 'loading' ? null : favorite.value;
  const label =
    favorite.phase === 'failed'
      ? '찜 상태 다시 불러오기'
      : favorite.phase === 'unknown'
        ? '찜 변경 결과 다시 확인하기'
        : value
          ? '찜 해제'
          : '찜하기';
  return (
    <button
      aria-label={label}
      aria-pressed={value ?? undefined}
      className={`grid size-11 shrink-0 place-items-center disabled:opacity-40 ${ACTION}`}
      disabled={favorite.phase === 'loading' || favorite.phase === 'saving'}
      onClick={onFavorite}
      type="button"
    >
      <Icon name={value ? 'heart-selected' : 'heart'} size={22} />
    </button>
  );
}

function Hero({
  placeImages,
  body,
  details,
  favorite,
  onFavorite,
}: Pick<SavedPlaceCardDetailScreenProps, 'placeImages' | 'details' | 'favorite' | 'onFavorite'> & {
  readonly body: SavedPlaceCardDetailBodyPresentation;
}) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const remote = body.hero.media.kind === 'REMOTE' && body.hero.media.url !== failedUrl;
  const [copyFeedback, setCopyFeedback] = useState<'idle' | 'copied' | 'failed'>('idle');
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      if (timer.current !== null) clearTimeout(timer.current);
    };
  }, []);
  const copyAddress = async () => {
    if (details?.addressCopyValue == null) return;
    try {
      await navigator.clipboard.writeText(details.addressCopyValue);
      if (mounted.current) setCopyFeedback('copied');
    } catch {
      if (mounted.current) setCopyFeedback('failed');
    }
    if (!mounted.current) return;
    if (timer.current !== null) clearTimeout(timer.current);
    timer.current = setTimeout(() => setCopyFeedback('idle'), 1_600);
  };
  return (
    <section>
      {placeImages !== undefined &&
      (placeImages.length > 0 ||
        body.hero.media.kind !== 'REMOTE' ||
        body.representativeSourceAction?.label !== 'TikTok 원본 게시물 열기') ? (
        <PlaceImageGallery images={placeImages} />
      ) : (
        <div className="flex h-[266px] w-full items-center justify-center overflow-hidden bg-[#ded8ce]">
          {remote && body.hero.media.kind === 'REMOTE' ? (
            <img
              alt={body.hero.media.accessibilityLabel}
              className="size-full object-cover"
              onError={() =>
                setFailedUrl(body.hero.media.kind === 'REMOTE' ? body.hero.media.url : null)
              }
              referrerPolicy="no-referrer"
              src={body.hero.media.url}
            />
          ) : (
            <span aria-label="대표 이미지 없음" role="img">
              <Icon name="location" size={34} />
            </span>
          )}
        </div>
      )}
      <div className="p-6">
        {body.origin === 'USER_CONFIRMED' ? (
          <p className="text-[13px] leading-5 text-[#727b85]">직접 등록</p>
        ) : details?.categoryLabel ? (
          <p className="text-[13px] leading-5 text-[#727b85]">{details.categoryLabel}</p>
        ) : null}
        <div className="flex min-h-11 items-center justify-between gap-3">
          <h2 className="min-w-0 flex-1 text-[29px] leading-[35px] font-bold tracking-[-1px] break-words whitespace-pre-wrap">
            {body.hero.title}
          </h2>
          {body.origin !== 'NAVER' && <Favorite favorite={favorite} onFavorite={onFavorite} />}
        </div>
        {body.origin !== 'NAVER' &&
        (favorite.phase === 'failed' || favorite.phase === 'unknown') ? (
          <p role="status" className="text-right text-[11px] leading-[17px] text-[#727b85]">
            {favorite.phase === 'failed'
              ? '하트를 눌러 찜 상태를 다시 확인해 주세요.'
              : '하트를 눌러 변경 결과를 확인해 주세요.'}
          </p>
        ) : null}
        <div className="relative flex min-h-11 items-center gap-1 text-[13px] leading-5 text-[#727b85]">
          <Icon name="location" size={15} />
          <p className="min-w-0 flex-1 break-words whitespace-pre-wrap">{body.hero.location}</p>
          {details?.addressCopyValue != null ? (
            <button
              aria-label="주소 복사"
              className={`relative grid h-11 w-8 shrink-0 place-items-center after:absolute after:size-11 ${ACTION}`}
              onClick={() => void copyAddress()}
              type="button"
            >
              <Icon name="copy" size={14} />
            </button>
          ) : null}
          {copyFeedback !== 'idle' ? (
            <span
              role="status"
              className="absolute top-full right-0 z-10 rounded-lg bg-[#20252c] px-3 py-2 text-[11px] text-white"
            >
              {copyFeedback === 'copied' ? '주소를 복사했어요' : '주소를 복사하지 못했어요'}
            </span>
          ) : null}
        </div>
        {body.hero.keywords.length ? (
          <div aria-label="키워드" className="flex flex-wrap gap-2 pt-2">
            {body.hero.keywords.map((value, index) => (
              <span
                key={`${index}-${value}`}
                className="max-w-full rounded-lg bg-[#effaf7] px-2 py-1 text-xs leading-5 font-medium break-words text-[#2c8a7b]"
              >
                {value.startsWith('#') ? value : `#${value}`}
              </span>
            ))}
          </div>
        ) : null}
      </div>
    </section>
  );
}

const VISIT_ROWS = [
  ['BUSINESS_HOURS', 'clock', '운영시간'],
  ['REPRESENTATIVE_MENU', 'menu', '대표 메뉴'],
  ['PRICE_RANGE', 'wallet', '가격대'],
  ['PARKING', 'car', '주차'],
] as const;

function InformationRow({
  cell,
  focusTarget,
  icon,
  label,
  onToggle,
}: {
  readonly cell: SavedPlaceCardDetailGridCell;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
  readonly icon: string;
  readonly label: string;
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
}) {
  const disclosureControl = useRef<HTMLButtonElement>(null);
  const compactRow = useRef<HTMLDivElement>(null);
  const shouldRestoreFocus =
    (focusTarget === 'BUSINESS_HOURS_CELL' && cell.id === 'BUSINESS_HOURS') ||
    (focusTarget === 'REPRESENTATIVE_MENU_CELL' && cell.id === 'REPRESENTATIVE_MENU');
  useEffect(() => {
    if (shouldRestoreFocus) {
      (disclosureControl.current ?? compactRow.current)?.focus();
    }
  }, [shouldRestoreFocus]);
  const content = (
    <>
      <span className="flex w-24 shrink-0 items-center gap-[9px] text-[13px] leading-5 text-[#727b85]">
        <Icon name={icon} size={16} />
        {label}
      </span>
      <span
        className={`min-w-0 flex-1 text-sm leading-[21px] font-medium break-words whitespace-pre-wrap text-[#505964] ${cell.activity === 'SHIMMER' ? 'motion-safe:animate-pulse' : ''}`}
      >
        <DetailConfirmationProgress cell={cell} />
        {cell.notice ? (
          <span role="note" className="block text-xs font-normal">
            {cell.notice}
          </span>
        ) : null}
        {cell.unresolvedAlternatives?.map((value, index) => (
          <span className="block text-xs font-normal" key={index}>
            미해결 후보: {value}
          </span>
        ))}
      </span>
    </>
  );
  return cell.disclosure ? (
    <button
      ref={disclosureControl}
      aria-controls={cell.disclosure.panelId}
      aria-expanded={cell.disclosure.expanded}
      aria-label={cell.disclosure.accessibilityLabel}
      className={`flex min-h-11 w-full items-center gap-3 py-2 text-left ${ACTION}`}
      onClick={() => onToggle(cell.disclosure!.target)}
      type="button"
    >
      {content}
    </button>
  ) : (
    <div
      ref={compactRow}
      className="flex min-h-11 items-center gap-3 py-2 focus:outline-none"
      tabIndex={shouldRestoreFocus ? -1 : undefined}
    >
      {content}
    </div>
  );
}

function InformationGrid({
  body,
  focusTarget,
  onToggle,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
}) {
  return (
    <section
      aria-label="장소 상세 정보"
      className="border-t-[7px] border-[#f0eee9] px-6 pt-[25px] pb-6"
    >
      <h2 className="text-[17px] leading-[25px] font-bold">방문 전에 확인해요</h2>
      <div className="pt-3">
        {VISIT_ROWS.map(([id, icon, label]) => {
          if (!isSavedPlaceCardDetailCellVisible(body, id)) return null;
          const cell = body.infoGrid.find((entry) => entry.id === id);
          return cell ? (
            <InformationRow
              key={id}
              cell={cell}
              focusTarget={focusTarget}
              icon={icon}
              label={label}
              onToggle={onToggle}
            />
          ) : null;
        })}
      </div>
      {body.captionProvenance ? (
        <p className="mt-3 text-[11px] leading-[19px] text-[#727b85]">
          {body.captionProvenance.warning}
        </p>
      ) : null}
    </section>
  );
}

function SourceInformation({
  body,
  platform,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly platform?: 'TikTok' | 'Instagram';
}) {
  if (body.sourceInformation.length === 0 || body.sourceInformationHeading === null) return null;
  return (
    <section className="flex flex-col gap-3 border-t border-[#e6e5e2] p-6">
      <div className="flex items-center justify-between gap-2">
        <h2 className="text-[17px] leading-[25px] font-bold">
          {body.origin === 'USER_CONFIRMED' ? '장소 메모' : '게시글 속 이곳'}
        </h2>
        <span className="text-[11px] leading-[17px] text-[#949ca6]">
          {platform ? platform + ' 게시글 요약' : '게시글 요약'}
        </span>
      </div>
      {body.sourceInformation.map((block, index) => (
        <div
          className="grid max-w-full min-w-0 gap-3"
          data-testid="saved-place-detail-source-information"
          key={index}
        >
          {block.summary !== null ? (
            <p className="min-w-0 text-sm leading-6 [overflow-wrap:anywhere] whitespace-pre-wrap text-[#626a74]">
              {block.summary}
            </p>
          ) : null}
          {block.keywordLine ? (
            <p className="min-w-0 text-xs leading-5 font-medium [overflow-wrap:anywhere] text-[#2c8a7b]">
              {block.keywordLine}
            </p>
          ) : null}
        </div>
      ))}
    </section>
  );
}

function WebInformation({
  web,
  statusMessage,
}: {
  readonly web: SavedPlaceCardDetailBodyPresentation['webInformation'];
  readonly statusMessage: SavedPlaceCardDetailBodyPresentation['statusMessage'];
}) {
  if (web.kind === 'EMPTY' || web.kind === 'ABSENT') return null;
  return (
    <section className="flex min-w-0 flex-col gap-4 border-t border-[#e6e5e2] p-6">
      <div className="flex items-center justify-between gap-2">
        <h2 className="text-[17px] leading-[25px] font-bold">웹에서 찾은 정보</h2>
        <span className="text-[11px] leading-[17px] text-[#949ca6]">
          {web.kind === 'LOADING'
            ? 'AI 검색 중'
            : web.kind === 'FAILED'
              ? '웹 조사 실패'
              : '출처 요약'}
        </span>
      </div>
      {web.kind === 'LOADING' ? (
        <div aria-label="웹 정보 확인 중" className="grid gap-3 py-1">
          {[100, 88, 68].map((width) => (
            <div
              key={width}
              className={`h-3 rounded bg-[#e6e5e2] ${web.activity === 'SHIMMER' ? 'motion-safe:animate-pulse' : ''}`}
              style={{ width: `${width}%` }}
            />
          ))}
        </div>
      ) : null}
      {statusMessage ? (
        <div role="status" className="grid gap-1 text-sm leading-6 text-[#727b85]">
          <strong className="font-medium">{statusMessage.title}</strong>
          <p>{statusMessage.body}</p>
        </div>
      ) : null}
      {web.units.map((unit, index) => (
        <p
          className="text-sm leading-6 [overflow-wrap:anywhere] whitespace-pre-wrap text-[#626a74]"
          data-testid="saved-place-detail-web-unit"
          key={index}
        >
          {unit.text}
        </p>
      ))}
      {!web.units.length && web.kind !== 'LOADING' && statusMessage === null ? (
        <p className="text-sm leading-6 text-[#727b85]">
          {web.body ?? '웹 출처에서 표시할 정보를 찾지 못했어요.'}
        </p>
      ) : null}
      <p className="text-[11px] leading-[17px] text-[#949ca6]">
        웹 출처의 소개·후기를 모았어요.
        <br />
        운영 정보는 방문 전에 확인해 주세요.
      </p>
    </section>
  );
}

function DisclosureSheet({
  body,
  onToggle,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly onToggle: SavedPlaceCardDetailScreenProps['onToggle'];
}) {
  const cell = body.infoGrid.find((entry) => entry.disclosure?.expanded);
  if (!cell?.disclosure) return null;
  const disclosure = cell.disclosure;
  const hours = disclosure.target === 'BUSINESS_HOURS';
  const title = hours ? '운영시간' : '대표 메뉴';
  return (
    <ProductSheet label={title} onClose={() => onToggle(disclosure.target)}>
      <div id={disclosure.panelId} className="flex flex-col gap-4">
        <h2 className="text-[17px] leading-[25px] font-bold text-[#303030]">{title}</h2>
        <div className={`text-sm text-[#303030] ${hours ? 'leading-8' : 'leading-10'}`}>
          {disclosure.overlayLines.map((line, index) => {
            const day = hours ? /^([월화수목금토일])(?:요일)?\s+(.*)$/.exec(line) : null;
            return day ? (
              <p className="grid grid-cols-[80px_minmax(0,1fr)] gap-6" key={index}>
                <span className="text-[#5a5a5a]">{day[1]}요일</span>
                <span className="whitespace-pre-wrap">{day[2]}</span>
              </p>
            ) : (
              <p className="whitespace-pre-wrap" key={index}>
                {line}
              </p>
            );
          })}
        </div>
        {!hours ? (
          <p className="text-[11px] leading-[19px] text-[#5a5a5a]">
            게시글과 웹 출처에서 확인한 메뉴예요.
          </p>
        ) : null}
        <button
          className={`min-h-11 text-sm text-[#2c8a7b] ${ACTION}`}
          onClick={() => onToggle(disclosure.target)}
          type="button"
        >
          닫기
        </button>
      </div>
    </ProductSheet>
  );
}

function DetailFooter({
  body,
  onDirections,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly onDirections?: () => void;
}) {
  return (
    <footer className="z-40 flex shrink-0 gap-2 border-t border-[#e6e5e2] bg-[#f7f3ec] px-5 pt-4 pb-[max(8px,env(safe-area-inset-bottom))]">
      <a
        aria-label={body.representativeSourceAction.label}
        className={`flex min-h-[52px] w-[41.1429%] items-center justify-center gap-[7px] rounded-xl bg-[#f3f4f5] px-2 text-[15px] leading-[23px] font-bold text-[#505964] no-underline ${ACTION}`}
        href={body.representativeSourceAction.url}
        referrerPolicy="no-referrer"
        rel="noopener noreferrer"
        target="_blank"
      >
        {body.representativeSourceAction.label}
        <Icon name="external" size={17} />
      </a>
      {body.origin === 'NAVER' ? null : body.directionsAction.id ===
        'START_SAVED_PLACE_WALKING_ROUTE' ? (
        <button
          type="button"
          onClick={onDirections}
          disabled={!onDirections}
          aria-label={body.directionsAction.label}
          className={`flex min-h-[52px] flex-1 items-center justify-center gap-[7px] rounded-xl bg-[#38a897] px-2 text-[15px] leading-[23px] font-bold text-white ${ACTION}`}
        >
          <Icon name="navigation" size={17} />
          {body.directionsAction.label}
        </button>
      ) : (
        <a
          aria-label={body.directionsAction.label}
          href={body.directionsAction.url}
          className={`flex min-h-[52px] flex-1 items-center justify-center gap-[7px] rounded-xl bg-[#38a897] px-2 text-[15px] leading-[23px] font-bold text-white no-underline ${ACTION}`}
          referrerPolicy="no-referrer"
          rel="noopener noreferrer"
          target="_blank"
        >
          <Icon name="navigation" size={17} />
          {body.directionsAction.label}
        </a>
      )}
    </footer>
  );
}

function Body({
  placeImages,
  body,
  details,
  favorite,
  focusTarget,
  onFavorite,
  visit,
  onVisitRetry,
  onDirections,
  onToggle,
}: Pick<
  SavedPlaceCardDetailScreenProps,
  | 'placeImages'
  | 'details'
  | 'favorite'
  | 'onFavorite'
  | 'visit'
  | 'onVisitRetry'
  | 'onToggle'
  | 'onDirections'
> & {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
}) {
  const summaryWebInformation = projectSignatureWebInformation(body, details);
  return (
    <>
      <main
        id="main-content"
        className="min-h-0 flex-1 [scrollbar-width:none] overflow-x-hidden overflow-y-auto [&::-webkit-scrollbar]:hidden"
      >
        <Hero
          placeImages={placeImages}
          body={body}
          details={details}
          favorite={favorite}
          onFavorite={onFavorite}
        />
        {body.origin !== 'USER_CONFIRMED' && (
          <InformationGrid body={body} focusTarget={focusTarget} onToggle={onToggle} />
        )}
        <SourceInformation body={body} platform={details?.sourceInformationPlatform} />
        {body.origin !== 'USER_CONFIRMED' ? (
          <NaturalPlaceDescription text={body.naturalDescription} />
        ) : null}
        {(summaryWebInformation.kind === 'EMPTY' || summaryWebInformation.kind === 'ABSENT') &&
        body.statusMessage !== null ? (
          <div
            role="status"
            className="grid gap-1 border-t border-[#e6e5e2] p-6 text-sm leading-6 text-[#727b85]"
          >
            <strong className="font-medium">{body.statusMessage.title}</strong>
            <p>{body.statusMessage.body}</p>
          </div>
        ) : null}
        {body.origin !== 'USER_CONFIRMED' && (
          <WebInformation web={summaryWebInformation} statusMessage={body.statusMessage} />
        )}
        <section
          aria-label="내 방문과 저장일"
          className="flex items-center justify-between gap-3 border-t border-[#e6e5e2] px-6 pt-5 pb-6"
        >
          {body.origin === 'NAVER' ? null : visit.phase === 'failed' ? (
            <button
              aria-label="방문 횟수 다시 시도"
              className={`min-h-11 text-left text-[13px] leading-5 text-[#727b85] ${ACTION}`}
              onClick={onVisitRetry}
              type="button"
            >
              내 방문 횟수 미확인 · 다시 시도
            </button>
          ) : (
            <p
              aria-live={visit.phase === 'loading' ? 'polite' : undefined}
              className="text-[13px] leading-5 text-[#727b85]"
              role={visit.phase === 'loading' ? 'status' : undefined}
            >
              {visit.phase === 'loading' ? '내 방문 횟수 확인 중' : `내 방문 ${visit.value}회`}
            </p>
          )}
          <p className="text-[11px] leading-[17px] text-[#949ca6]">{body.hero.savedLabel}</p>
        </section>
      </main>
      <DetailFooter body={body} onDirections={onDirections} />
      <DisclosureSheet body={body} onToggle={onToggle} />
    </>
  );
}

function Failure({
  state,
  onAction,
}: {
  readonly state: SavedPlaceCardDetailClientState;
  readonly onAction: () => void;
}) {
  const copy = state.auth?.copy ?? {
    title: '카드를 불러오지 못했어요',
    body: '잠시 후 다시 시도해 주세요.',
    actionLabel: '다시 시도',
  };
  return (
    <main
      id="main-content"
      role="alert"
      className="flex min-h-0 flex-1 flex-col items-center justify-center gap-3 px-6 text-center"
    >
      {copy.title ? <h2 className="text-[17px] leading-[25px] font-bold">{copy.title}</h2> : null}
      {copy.body ? <p className="text-sm leading-6 text-[#727b85]">{copy.body}</p> : null}
      {copy.actionLabel ? (
        <button
          className={`mt-3 min-h-[52px] rounded-2xl bg-[#38a897] px-6 text-[15px] font-bold text-white ${ACTION}`}
          onClick={onAction}
          type="button"
        >
          {copy.actionLabel}
        </button>
      ) : null}
    </main>
  );
}

export function SavedPlaceCardDetailScreen({
  placeImages,
  state,
  details,
  onBack,
  onRetry,
  onAuthAction,
  onToggle,
  onPlaceholder,
  favorite,
  onFavorite,
  visit,
  onVisitRetry,
  onDirections,
}: SavedPlaceCardDetailScreenProps) {
  const body = state.presentation;
  return (
    <div
      className="relative mx-auto flex min-h-0 w-full max-w-[480px] flex-col overflow-hidden bg-[#f7f3ec] tracking-[-.35px] text-[#20252c]"
      style={{
        height: 'calc(100dvh - var(--pp-navigation-reservation, 0px))',
      }}
    >
      <AppBar bodyVisible={body !== null} onBack={onBack} onPlaceholder={onPlaceholder} />
      {state.phase === 'DETAIL_GET_FAILED' || state.auth !== null ? (
        <Failure state={state} onAction={state.auth ? onAuthAction : onRetry} />
      ) : body === null ? (
        <main
          id="main-content"
          role="status"
          className="flex min-h-0 flex-1 flex-col items-center justify-center gap-3 p-6 text-sm leading-6 text-[#727b85]"
        >
          <LoadingSpinner size="small" />
          카드 정보를 불러오고 있어요
        </main>
      ) : (
        <Body
          placeImages={placeImages}
          body={body}
          details={details}
          favorite={favorite}
          focusTarget={state.focusTarget}
          onFavorite={onFavorite}
          visit={visit}
          onDirections={onDirections}
          onVisitRetry={onVisitRetry}
          onToggle={onToggle}
        />
      )}
      {state.notice ? (
        <div
          role="status"
          className="absolute inset-x-6 bottom-[112px] z-[110] mx-auto w-fit max-w-[calc(100%-48px)] rounded-full bg-[#20252c] px-4 py-3 text-center text-[13px] leading-5 text-white"
        >
          {state.notice.message}
        </div>
      ) : null}
    </div>
  );
}
