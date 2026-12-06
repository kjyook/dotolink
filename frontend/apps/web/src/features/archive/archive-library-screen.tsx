'use client';

import { isTikTokPreviewUrl } from '@pinpop/shared';
import { useEffect, useRef, useState, type FormEvent, type ReactNode, type RefObject } from 'react';
import { isPlaceResolutionSourcePreviewUrl } from '@pinpop/shared';
import type {
  SavedPlaceLibraryExecution,
  SavedPlaceLibrarySort,
} from '@pinpop/shared/saved-place-library-ux';
import { normalizeSavedPlaceLibrarySearch } from '@pinpop/shared/saved-place-library-ux';
import { validateSavedPlaceCardDetailCardId } from '@pinpop/shared/saved-place-card-query';

import type { PlaceImage, PlaceImagesProjection } from '@pinpop/shared/place-images';

import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import {
  useArchiveLibraryController,
  isArchiveCardMutationBlocked,
  isNaverArchiveItem,
  type ArchiveLibraryPort,
  type ArchiveLibraryItem,
  type ArchiveLibraryNotice,
  type ArchiveLibraryNoticeTone,
  type ArchivePrimaryFilter,
  type ArchiveQueryState,
} from './library-ux-controller';

export type ArchiveLibraryAuthMode = 'loading' | 'authenticated' | 'login' | 'policy' | 'terminal';

export interface ArchiveLibraryScreenProps {
  readonly renderPlaceImages?: (options: {
    readonly cardIds: readonly string[];
    readonly generation: unknown;
    readonly ownerEpoch?: number;
    readonly active?: boolean;
    readonly children: (images: PlaceImagesProjection) => ReactNode;
  }) => ReactNode;
  readonly authMode: ArchiveLibraryAuthMode;
  readonly principalEpoch: number;
  readonly port: ArchiveLibraryPort;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
  readonly onTutorial: () => void;
}

const FILTERS: readonly Readonly<{ value: ArchivePrimaryFilter; label: string }>[] = [
  { value: 'ALL', label: '전체' },
  { value: 'FAVORITE', label: '찜' },
  { value: 'CAFE', label: '카페' },
  { value: 'FOOD', label: '맛집' },
  { value: 'EXHIBITION', label: '전시' },
  { value: 'POPUP', label: '팝업' },
];

const EXECUTIONS: readonly Readonly<{
  value: Exclude<SavedPlaceLibraryExecution, 'ALL'>;
  label: string;
  count: 'pending' | 'thisWeek' | 'visited';
}>[] = [
  { value: 'PENDING', label: '실행 대기', count: 'pending' },
  { value: 'THIS_WEEK', label: '이번 주', count: 'thisWeek' },
  { value: 'VISITED', label: '방문한 곳', count: 'visited' },
];

export const buildArchiveLibraryCardDetailHref = (cardId: string): string =>
  `/archive/${encodeURIComponent(validateSavedPlaceCardDetailCardId(cardId))}`;

export function archiveSearchEntryQuery(query: ArchiveQueryState): ArchiveQueryState {
  return query.execution === 'ALL' ? query : { ...query, execution: 'ALL' };
}

function Icon({
  children,
  className = 'h-5 w-5',
}: {
  readonly children: ReactNode;
  readonly className?: string;
}) {
  return (
    <svg aria-hidden="true" className={className} fill="none" viewBox="0 0 24 24">
      {children}
    </svg>
  );
}

function BellIcon() {
  return (
    <Icon>
      <path
        d="M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9ZM10 21h4"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth="1.7"
      />
    </Icon>
  );
}

function ArchiveV3Icon({
  name,
  className,
}: {
  readonly name: 'search' | 'sliders' | 'heart-on' | 'heart-off' | 'more' | 'map-pin';
  readonly className: string;
}) {
  return (
    // eslint-disable-next-line @next/next/no-img-element
    <img alt="" aria-hidden="true" className={className} src={`/archive-v3/${name}.svg`} />
  );
}

function CloseIcon() {
  return (
    <Icon>
      <path
        d="m6 6 12 12M18 6 6 18"
        stroke="currentColor"
        strokeLinecap="round"
        strokeWidth="1.8"
      />
    </Icon>
  );
}

const LOCAL_NOTICE_DURATION_MS = 2_000;

function LocalNotice({
  message,
  tone,
}: {
  readonly message: string;
  readonly tone: ArchiveLibraryNoticeTone;
}) {
  const iconClass = {
    success: 'bg-[#A9DCC4] text-[#1E4536]',
    neutral: 'bg-[#EEE9E1] text-[#5E5850]',
    error: 'bg-[#F7D8D2] text-[#8F3324]',
  }[tone];
  return (
    <div
      aria-live={tone === 'error' ? 'assertive' : 'polite'}
      className="fixed bottom-[calc(90px+env(safe-area-inset-bottom))] left-1/2 z-[100] flex h-[48px] max-w-[calc(100%-40px)] -translate-x-1/2 items-center gap-[10px] overflow-hidden rounded-full bg-white py-[12px] pr-[16px] pl-[14px] text-[13px] leading-[20px] font-bold whitespace-nowrap text-[#1E1B18] shadow-[0_8px_24px_-8px_rgba(0,0,0,0.08)] ring-1 ring-[#EDE6DC] ring-inset"
      role={tone === 'error' ? 'alert' : 'status'}
    >
      <span
        className={`flex size-[24px] shrink-0 items-center justify-center rounded-full ${iconClass}`}
      >
        <Icon className="size-[14px]">
          {tone === 'success' ? (
            <path
              d="m5 12 4 4L19 6"
              stroke="currentColor"
              strokeLinecap="round"
              strokeLinejoin="round"
              strokeWidth="2"
            />
          ) : tone === 'error' ? (
            <path
              d="m7 7 10 10M17 7 7 17"
              stroke="currentColor"
              strokeLinecap="round"
              strokeWidth="2"
            />
          ) : (
            <path
              d="M12 10v7M12 7h.01"
              stroke="currentColor"
              strokeLinecap="round"
              strokeWidth="2"
            />
          )}
        </Icon>
      </span>
      <span className="min-w-0 truncate">{message}</span>
    </div>
  );
}

export function shouldRenderArchiveThumbnail(
  thumbnailUrl: string | null,
  failedThumbnailUrl: string | null,
): boolean {
  return thumbnailUrl !== null && failedThumbnailUrl !== thumbnailUrl;
}

function Thumbnail({
  item,
  placeImage,
}: {
  readonly item: ArchiveLibraryItem;
  readonly placeImage?: PlaceImage | null;
}) {
  const [failedThumbnailUrl, setFailedThumbnailUrl] = useState<string | null>(null);
  const sourceThumbnail = item.thumbnail?.url ?? null;
  const thumbnailUrl =
    'primarySource' in item && item.primarySource?.platform === 'TIKTOK'
      ? isTikTokPreviewUrl(sourceThumbnail)
        ? sourceThumbnail
        : null
      : isNaverArchiveItem(item)
        ? isPlaceResolutionSourcePreviewUrl(sourceThumbnail)
          ? sourceThumbnail
          : null
        : placeImage === undefined
          ? sourceThumbnail
          : (placeImage?.url ?? null);
  return (
    <span className="flex size-[96px] shrink-0 items-center justify-center overflow-hidden rounded-[12px] bg-[#F1EEE7]">
      {shouldRenderArchiveThumbnail(thumbnailUrl, failedThumbnailUrl) ? (
        // eslint-disable-next-line @next/next/no-img-element
        <img
          alt=""
          className="h-full w-full object-cover"
          referrerPolicy="no-referrer"
          loading="lazy"
          decoding="async"
          src={thumbnailUrl ?? undefined}
          onError={() => setFailedThumbnailUrl(thumbnailUrl)}
        />
      ) : (
        // eslint-disable-next-line @next/next/no-img-element
        <img alt="" height="34" src="/placeholders/acorn.png" width="34" />
      )}
    </span>
  );
}

function ArchiveCard({
  item,
  placeImage,
  mutationBlocked,
  onFavorite,
  onMore,
}: {
  readonly item: ArchiveLibraryItem;
  readonly placeImage?: PlaceImage | null;
  readonly mutationBlocked: boolean;
  readonly onFavorite: () => void;
  readonly onMore: (trigger: HTMLButtonElement) => void;
}) {
  const address = item.address.displayLabel ?? '주소 정보 없음';
  const tiktok = 'primarySource' in item && item.primarySource?.platform === 'TIKTOK';
  const categoryClass = {
    CAFE: 'bg-[var(--pp-category-cafe-soft)] text-[var(--pp-category-cafe-ink)]',
    FOOD: 'bg-[var(--pp-category-food-soft)] text-[var(--pp-category-food-ink)]',
    EXHIBITION: 'bg-[#E9DDF8] text-[#6F4E96]',
    POPUP: 'bg-[#D9F2ED] text-[#28766B]',
    OTHER: 'border border-[#EDE6DC] bg-white text-[#6A635A]',
  }[item.libraryCategory];
  const keywords = item.displayKeywords.map((keyword) => `#${keyword}`).join(' ');
  return (
    <article className="relative flex h-[120px] w-full items-center overflow-hidden rounded-[20px] border-[0.7px] border-[#EDE6DC] bg-white p-[12px]">
      <a
        aria-label={`${item.displayName}, ${address} 상세 보기`}
        aria-describedby={tiktok ? 'archive-source-' + item.cardId : undefined}
        className="flex h-[96px] min-w-0 flex-1 items-center gap-[12px] rounded-[12px] no-underline outline-none focus-visible:ring-2 focus-visible:ring-[#2C8A7B]"
        href={buildArchiveLibraryCardDetailHref(item.cardId)}
      >
        <Thumbnail item={item} placeImage={placeImage} />
        <span className="flex h-[96px] min-w-0 flex-1 flex-col items-start gap-[4px]">
          <span className="flex h-[24px] w-full shrink-0 items-center pr-[88px]">
            <span
              className={`max-w-full truncate rounded-full px-[12px] py-[4px] text-[11px] leading-[16px] ${categoryClass}`}
            >
              {item.displayCategoryLabel}
            </span>
            {tiktok && (
              <span
                id={'archive-source-' + item.cardId}
                className="ml-2 text-[11px] text-[#6A635A]"
              >
                TikTok
              </span>
            )}
          </span>
          <strong className="block h-[24px] w-full shrink-0 truncate pr-[88px] text-[18px] leading-[24px] font-bold text-[#1E1B18]">
            {item.displayName}
          </strong>
          <span className="flex h-[18px] w-full min-w-0 shrink-0 items-center gap-[4px] overflow-hidden text-[12px] leading-[18px] text-[#6A635A]">
            <ArchiveV3Icon className="size-[14px] shrink-0" name="map-pin" />
            <span className="block min-w-0 flex-1 overflow-hidden text-ellipsis whitespace-nowrap">
              {address}
            </span>
          </span>
          <span
            className={`block h-[16px] w-full shrink-0 overflow-hidden text-[11px] leading-[16px] text-ellipsis whitespace-nowrap ${keywords ? 'text-[#246E62]' : 'text-[#8B8377]'}`}
          >
            {keywords ? `${keywords}${item.hasAdditionalKeywords ? ' …' : ''}` : '키워드 준비 중'}
          </span>
        </span>
      </a>
      {!isNaverArchiveItem(item) && (
        <div className="absolute top-[2px] right-[12px] flex overflow-hidden">
          <button
            aria-label={item.favorite ? `${item.displayName} 찜 해제` : `${item.displayName} 찜`}
            aria-pressed={item.favorite}
            className="flex size-[44px] items-center justify-center rounded-full outline-none focus-visible:ring-2 focus-visible:ring-[#2C8A7B] disabled:opacity-45"
            disabled={mutationBlocked}
            type="button"
            onClick={onFavorite}
          >
            <ArchiveV3Icon
              className="size-[20px]"
              name={item.favorite ? 'heart-on' : 'heart-off'}
            />
          </button>
          <button
            aria-label={`${item.displayName} 더보기`}
            className="flex size-[44px] items-center justify-center rounded-full outline-none focus-visible:ring-2 focus-visible:ring-[#2C8A7B]"
            type="button"
            onClick={(event) => onMore(event.currentTarget)}
          >
            <ArchiveV3Icon className="size-[20px]" name="more" />
          </button>
        </div>
      )}
    </article>
  );
}

function Skeleton() {
  return (
    <div aria-label="보관함을 불러오는 중" className="grid gap-[12px]" role="status">
      {[0, 1, 2].map((key) => (
        <div
          key={key}
          className="flex h-[120px] animate-pulse gap-[12px] rounded-[20px] bg-white p-[12px]"
        >
          <span className="size-[96px] rounded-[12px] bg-[#ECE8E0]" />
          <span className="grid flex-1 content-center gap-[8px]">
            <span className="h-[20px] w-[56px] rounded-full bg-[#ECE8E0]" />
            <span className="h-[24px] w-2/3 rounded bg-[#ECE8E0]" />
            <span className="h-[16px] w-4/5 rounded bg-[#ECE8E0]" />
          </span>
        </div>
      ))}
    </div>
  );
}

function EmptyState({
  search,
  whole,
  onAll,
  onImport,
}: {
  readonly search: boolean;
  readonly whole: boolean;
  readonly onAll: () => void;
  readonly onImport: () => void;
}) {
  return (
    <section className="flex min-h-[330px] flex-col items-center justify-center px-5 text-center">
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        alt=""
        className="mb-5 h-20 w-20 object-contain opacity-90"
        src="/placeholders/acorn.png"
      />
      <h2 className="text-[18px] leading-6 font-bold">
        {whole
          ? '아직 저장한 장소가 없어요'
          : search
            ? '검색 결과가 없어요'
            : '조건에 맞는 장소가 없어요'}
      </h2>
      <p className="mt-2 max-w-[280px] text-[14px] leading-5 text-[#817B73]">
        {whole
          ? '인스타그램 링크에서 장소를 찾아 보관함에 저장해 보세요.'
          : search
            ? '다른 장소명, 주소 또는 키워드로 검색해 보세요.'
            : '필터를 바꾸거나 전체 장소를 확인해 보세요.'}
      </p>
      <button
        className="mt-5 min-h-11 rounded-full bg-[#2F8B82] px-5 text-sm font-bold text-white"
        data-share-tutorial-entry={whole ? 'MANUAL_ARCHIVE' : undefined}
        type="button"
        onClick={() => (whole ? onImport() : onAll())}
      >
        {whole ? '가져오는 방법 보기' : '전체 보기'}
      </button>
    </section>
  );
}

function BottomSheet({
  identity,
  title,
  children,
  onClose,
  restore,
  fallback,
}: {
  readonly identity: string;
  readonly title: string;
  readonly children: ReactNode;
  readonly onClose: () => void;
  readonly restore: HTMLElement | null;
  readonly fallback: RefObject<HTMLElement | null>;
}) {
  const sheet = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const node = sheet.current;
    const fallbackNode = fallback.current;
    const first = node?.querySelector<HTMLElement>('button, a, [tabindex="0"]');
    first?.focus();
    const keydown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
      if (event.key !== 'Tab' || node === null) return;
      const focusable = [
        ...node.querySelectorAll<HTMLElement>('button:not(:disabled), a[href], [tabindex="0"]'),
      ];
      const head = focusable[0];
      const tail = focusable.at(-1);
      if (event.shiftKey && document.activeElement === head) {
        event.preventDefault();
        tail?.focus();
      } else if (!event.shiftKey && document.activeElement === tail) {
        event.preventDefault();
        head?.focus();
      }
    };
    document.addEventListener('keydown', keydown);
    return () => {
      document.removeEventListener('keydown', keydown);
      restoreArchiveSheetFocus(restore, fallbackNode);
    };
  }, [fallback, identity, onClose, restore]);
  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-black/35"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        ref={sheet}
        aria-labelledby="archive-sheet-title"
        aria-modal="true"
        className="max-h-[78vh] w-full max-w-[480px] overflow-y-auto rounded-t-[28px] bg-white px-5 pt-3 pb-[calc(24px+env(safe-area-inset-bottom))] shadow-[0_-12px_50px_rgba(0,0,0,0.18)]"
        role="dialog"
      >
        <div className="mx-auto mb-4 h-1 w-10 rounded-full bg-[#D6D0C7]" />
        <div className="mb-4 flex items-center justify-between">
          <h2 id="archive-sheet-title" className="text-[18px] leading-6 font-bold">
            {title}
          </h2>
          <button
            aria-label="닫기"
            className="flex h-11 w-11 items-center justify-center rounded-full"
            type="button"
            onClick={onClose}
          >
            <CloseIcon />
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}

export function restoreArchiveSheetFocus(
  restore: Pick<HTMLElement, 'focus' | 'isConnected'> | null,
  fallback: Pick<HTMLElement, 'focus' | 'isConnected'> | null,
): void {
  if (restore?.isConnected) {
    restore.focus();
    return;
  }
  if (fallback?.isConnected) fallback.focus();
}

function AuthBoundary({
  mode,
  onLogin,
  onPolicy,
}: {
  readonly mode: Exclude<ArchiveLibraryAuthMode, 'authenticated'>;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
}) {
  if (mode === 'loading')
    return (
      <main id="main-content" className="px-5 py-4">
        <Skeleton />
      </main>
    );
  const policy = mode === 'policy';
  const login = mode === 'login';
  return (
    <main
      id="main-content"
      className="flex min-h-[420px] flex-col items-center justify-center px-6 text-center"
    >
      <h2 className="text-lg font-bold">
        {login
          ? '로그인이 필요해요'
          : policy
            ? '약관 확인이 필요해요'
            : '보관함을 표시할 수 없어요'}
      </h2>
      <p className="mt-2 text-sm text-[#817B73]">
        {login
          ? '저장한 장소를 보려면 로그인해 주세요.'
          : policy
            ? '보관함을 사용하려면 약관을 확인해 주세요.'
            : '잠시 후 다시 이용해 주세요.'}
      </p>
      {login || policy ? (
        <button
          className="mt-5 min-h-11 rounded-full bg-[#2F8B82] px-6 font-bold text-white"
          type="button"
          onClick={login ? onLogin : onPolicy}
        >
          {login ? '로그인' : '약관 확인'}
        </button>
      ) : null}
    </main>
  );
}

function AuthenticatedArchive({
  renderPlaceImages,
  headerNotice,
  principalEpoch,
  port,
  onTutorial,
}: {
  readonly renderPlaceImages: ArchiveLibraryScreenProps['renderPlaceImages'];
  readonly headerNotice: ArchiveLibraryNotice | null;
  readonly principalEpoch: number;
  readonly port: ArchiveLibraryPort;
  readonly onTutorial: () => void;
}) {
  const controller = useArchiveLibraryController(principalEpoch, port);
  const { clearToast, state } = controller;
  const renderCards = (photos?: PlaceImagesProjection) =>
    state.items.map((item) => (
      <ArchiveCard
        key={item.cardId}
        item={item}
        placeImage={photos === undefined ? undefined : (photos[item.cardId]?.images[0] ?? null)}
        mutationBlocked={isArchiveCardMutationBlocked(
          state.pendingCardIds,
          state.frozenMutations,
          item.cardId,
        )}
        onFavorite={() => controller.favorite(item)}
        onMore={(trigger) => {
          setRestoreFocus(trigger);
          controller.openSheet({ kind: 'more', cardId: item.cardId });
        }}
      />
    ));

  const [draft, setDraft] = useState('');
  const [searchOpen, setSearchOpen] = useState(false);
  const [searchHint, setSearchHint] = useState<string | null>(null);
  const [compositionEpoch, setCompositionEpoch] = useState(0);
  const composing = useRef(false);
  const [restoreFocus, setRestoreFocus] = useState<HTMLElement | null>(null);
  const listTop = useRef<HTMLDivElement>(null);
  const sentinel = useRef<HTMLDivElement>(null);

  const validatedSearch = (candidate: string): string | null => {
    try {
      return normalizeSavedPlaceLibrarySearch(candidate);
    } catch {
      let normalized = candidate;
      try {
        normalized = candidate.normalize('NFKC').trim();
      } catch {
        /* invalid scalar */
      }
      setSearchHint(
        [...normalized].length === 1
          ? '두 글자 이상 입력해 주세요.'
          : '검색어는 64자까지 입력할 수 있어요.',
      );
      return null;
    }
  };

  const scrollToListStart = () => {
    window.requestAnimationFrame(() => listTop.current?.scrollIntoView({ block: 'start' }));
  };

  useEffect(() => {
    if (!searchOpen || composing.current) return;
    const timeout = window.setTimeout(() => {
      if (composing.current) return;
      const value = validatedSearch(draft);
      if (value === null) return;
      setSearchHint(null);
      if ((state.query.q ?? '') !== value) {
        scrollToListStart();
        controller.setQuery({ ...state.query, q: value || null, execution: 'ALL' });
      }
    }, 300);
    return () => window.clearTimeout(timeout);
  }, [compositionEpoch, controller, draft, searchOpen, state.query]);

  useEffect(() => {
    const node = sentinel.current;
    if (
      node === null ||
      state.append !== 'idle' ||
      state.phase !== 'loaded' ||
      typeof IntersectionObserver === 'undefined'
    )
      return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry?.isIntersecting) void controller.append();
      },
      { rootMargin: '0px 0px 220px 0px' },
    );
    observer.observe(node);
    return () => observer.disconnect();
  }, [controller, state.append, state.phase]);

  useEffect(() => {
    if (state.toast === null) return;
    const noticeId = state.toast.id;
    const timeout = window.setTimeout(() => {
      clearToast(noticeId);
    }, LOCAL_NOTICE_DURATION_MS);
    return () => window.clearTimeout(timeout);
  }, [clearToast, state.toast]);

  const commitSearch = (event?: FormEvent) => {
    event?.preventDefault();
    if (composing.current) return;
    const value = validatedSearch(draft);
    if (value === null) return;
    setSearchHint(null);
    scrollToListStart();
    controller.setQuery({ ...state.query, q: value || null, execution: 'ALL' });
  };
  const showAll = () => {
    setDraft('');
    setSearchOpen(false);
    setSearchHint(null);
    controller.setQuery({ q: null, primary: 'ALL', execution: 'ALL', sort: state.query.sort });
  };
  const selectedCardId =
    state.sheet !== null && 'cardId' in state.sheet ? state.sheet.cardId : null;
  const selected =
    selectedCardId === null
      ? null
      : (state.items.find((item) => item.cardId === selectedCardId && !isNaverArchiveItem(item)) ??
        null);
  const wholeEmpty = state.phase === 'loaded' && (state.response?.library.activeTotal ?? 0) === 0;
  const empty = state.phase === 'loaded' && state.items.length === 0;
  const firstFrozenMutation = state.frozenMutations[0] ?? null;
  const activeNotice = selectArchiveNotice(state.toast, headerNotice);

  return (
    <main id="main-content" className="flex flex-1 flex-col bg-[#F7F3EC] text-[#1E1B18]">
      <div className="sticky top-0 z-20 bg-[#F7F3EC]/95 backdrop-blur">
        {!wholeEmpty ? (
          <>
            <div className="px-[20px] pb-[16px]">
              <div className="flex items-center gap-[10px]">
                <form className="relative min-w-0 flex-1" role="search" onSubmit={commitSearch}>
                  <input
                    aria-describedby={searchHint === null ? undefined : 'archive-search-hint'}
                    aria-label="보관함 검색"
                    className="h-[46px] w-full rounded-full border border-[#EDE6DC] bg-white pr-[44px] pl-[42px] text-[14px] leading-[20px] text-[#1E1B18] outline-none placeholder:text-[#8B8377] focus:border-[#2C8A7B] focus:ring-2 focus:ring-[#2C8A7B]/20"
                    placeholder="장소명, 주소, 키워드 검색"
                    value={draft}
                    onChange={(event) => {
                      setDraft(event.target.value);
                      setSearchOpen(true);
                    }}
                    onCompositionStart={() => {
                      composing.current = true;
                    }}
                    onCompositionEnd={(event) => {
                      composing.current = false;
                      setDraft(event.currentTarget.value);
                      setCompositionEpoch((value) => value + 1);
                    }}
                    onFocus={() => {
                      setSearchOpen(true);
                      if (state.query.execution !== 'ALL') {
                        scrollToListStart();
                        controller.setQuery(archiveSearchEntryQuery(state.query));
                      }
                    }}
                  />
                  <span className="pointer-events-none absolute top-1/2 left-[16px] -translate-y-1/2">
                    <ArchiveV3Icon className="size-[18px]" name="search" />
                  </span>
                  {draft ? (
                    <button
                      aria-label="검색어 지우기"
                      className="absolute top-0 right-0 flex h-[46px] w-[44px] items-center justify-center text-[#6A635A]"
                      type="button"
                      onClick={() => {
                        setDraft('');
                        setSearchHint(null);
                        scrollToListStart();
                        controller.setQuery({ ...state.query, q: null, execution: 'ALL' });
                      }}
                    >
                      <CloseIcon />
                    </button>
                  ) : null}
                </form>
                {searchOpen ? (
                  <button
                    className="flex size-[44px] shrink-0 items-center justify-center text-[13px] font-bold text-[#2C8A7B]"
                    type="button"
                    onClick={() => {
                      setDraft('');
                      setSearchOpen(false);
                      setSearchHint(null);
                      scrollToListStart();
                      controller.setQuery({ ...state.query, q: null, execution: 'ALL' });
                    }}
                  >
                    취소
                  </button>
                ) : (
                  <button
                    aria-label={`정렬 선택: ${state.query.sort === 'RECENT' ? '최근 저장순' : '장소 이름순'}`}
                    className="flex size-[44px] shrink-0 items-center justify-center rounded-full border border-[#EDE6DC] bg-white outline-none focus-visible:ring-2 focus-visible:ring-[#2C8A7B]"
                    type="button"
                    onClick={(event) => {
                      setRestoreFocus(event.currentTarget);
                      controller.openSheet({ kind: 'sort' });
                    }}
                  >
                    <ArchiveV3Icon className="size-[24px]" name="sliders" />
                  </button>
                )}
              </div>
              {searchHint === null ? null : (
                <p
                  id="archive-search-hint"
                  className="mt-[4px] pl-[4px] text-[12px] text-[#B05543]"
                >
                  {searchHint}
                </p>
              )}
            </div>
            <div className="flex h-[52px] w-full items-center gap-[10px] px-[20px] pb-[8px]">
              {FILTERS.map((filter) => (
                <button
                  key={filter.value}
                  aria-pressed={state.query.primary === filter.value}
                  className={`h-[44px] min-w-0 flex-1 rounded-full px-[8px] text-[14px] leading-[20px] ${state.query.primary === filter.value ? 'bg-[#1E4536] font-bold text-white' : 'bg-white font-normal text-[#6A635A]'}`}
                  type="button"
                  onClick={() =>
                    controller.setQuery({
                      ...state.query,
                      primary: filter.value,
                      execution: 'ALL',
                    })
                  }
                >
                  {filter.label}
                </button>
              ))}
            </div>
          </>
        ) : null}
      </div>

      {!wholeEmpty && !searchOpen && state.response !== null ? (
        <section
          aria-label="방문 상태 필터"
          className="mb-[8px] h-[72px] w-full px-[20px] py-[8px]"
        >
          <div className="flex h-[56px] w-full overflow-hidden rounded-[16px] bg-white">
            {EXECUTIONS.map((filter) => (
              <button
                key={filter.value}
                aria-pressed={state.query.execution === filter.value}
                className={`flex h-[56px] min-w-0 flex-1 flex-col items-center gap-[2px] rounded-[16px] py-[8px] ${state.query.execution === filter.value ? 'bg-[#EFFAF7]' : 'bg-white'}`}
                type="button"
                onClick={() =>
                  controller.setQuery({
                    ...state.query,
                    execution: state.query.execution === filter.value ? 'ALL' : filter.value,
                  })
                }
              >
                <span className="block text-[11px] leading-[16px] text-[#6A635A]">
                  {filter.label}
                </span>
                <strong className="block text-[18px] leading-[22px] font-bold tracking-[-0.015em] text-[#1E1B18]">
                  {state.response?.counts[filter.count] ?? 0}
                </strong>
              </button>
            ))}
          </div>
        </section>
      ) : null}

      <div
        ref={listTop}
        aria-label="보관함 목록"
        className="flex-1 scroll-mt-40 px-[20px] pb-[24px] outline-none"
        tabIndex={-1}
      >
        {state.phase === 'loading' && state.items.length === 0 ? <Skeleton /> : null}
        {state.phase === 'error' && state.items.length === 0 ? (
          <section className="flex min-h-[330px] flex-col items-center justify-center text-center">
            <h2 className="text-lg font-bold">보관함을 불러오지 못했어요</h2>
            <p className="mt-2 text-sm text-[#817B73]">잠시 후 다시 시도해 주세요.</p>
            <button
              className="mt-5 min-h-11 rounded-full bg-[#2F8B82] px-5 font-bold text-white"
              type="button"
              onClick={controller.retryInitial}
            >
              다시 시도
            </button>
          </section>
        ) : null}
        {empty ? (
          <EmptyState
            search={state.query.q !== null}
            whole={wholeEmpty}
            onAll={showAll}
            onImport={() => onTutorial()}
          />
        ) : null}
        {state.items.length > 0 ? (
          <section aria-label="저장한 장소" className="grid w-full gap-[12px]">
            {process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED === '1'
              ? (renderPlaceImages?.({
                  cardIds:
                    state.phase === 'loaded'
                      ? state.items
                          .filter((item) => !isNaverArchiveItem(item))
                          .map((item) => item.cardId)
                      : [],
                  generation: state.imageGeneration ?? 0,
                  ownerEpoch: principalEpoch,
                  children: renderCards,
                }) ?? renderCards({}))
              : renderCards()}
            {state.phase === 'loading' ? (
              <p aria-live="polite" className="py-3 text-center text-sm text-[#817B73]">
                목록을 새로고침하고 있어요…
              </p>
            ) : null}
            {state.phase === 'error' ? (
              <div className="py-3 text-center">
                <p className="text-sm text-[#817B73]">최신 목록을 불러오지 못했어요.</p>
                <button
                  className="mt-2 min-h-11 rounded-full border border-[#2F8B82] px-5 text-sm font-bold text-[#2F8B82]"
                  type="button"
                  onClick={controller.refresh}
                >
                  새로고침
                </button>
              </div>
            ) : null}
            {state.append === 'loading' ? (
              <p aria-live="polite" className="py-4 text-center text-sm text-[#817B73]">
                장소를 더 불러오는 중…
              </p>
            ) : null}
            {state.append === 'error' ? (
              <div className="py-4 text-center">
                <p className="text-sm text-[#817B73]">목록을 더 불러오지 못했어요.</p>
                <button
                  className="mt-2 min-h-11 rounded-full border border-[#2F8B82] px-5 text-sm font-bold text-[#2F8B82]"
                  type="button"
                  onClick={() => void controller.append()}
                >
                  다시 시도
                </button>
              </div>
            ) : null}
            {state.append === 'refresh' ? (
              <div className="py-4 text-center">
                <p className="text-sm text-[#817B73]">
                  목록이 갱신되어 처음부터 다시 불러와야 해요.
                </p>
                <button
                  className="mt-2 min-h-11 rounded-full border border-[#2F8B82] px-5 text-sm font-bold text-[#2F8B82]"
                  type="button"
                  onClick={controller.refresh}
                >
                  목록 새로고침
                </button>
              </div>
            ) : null}
            {state.append === 'end' ? (
              <p className="py-5 text-center text-[12px] text-[#9A9389]">
                저장한 장소를 모두 확인했어요.
              </p>
            ) : null}
            <div ref={sentinel} aria-hidden="true" className="h-px" />
          </section>
        ) : null}
        {firstFrozenMutation !== null ? (
          <aside className="sticky bottom-3 mt-3 flex items-center justify-between gap-3 rounded-[16px] bg-[#37332E] px-4 py-3 text-sm text-white shadow-lg">
            <span>
              {state.frozenMutations.length > 1
                ? `결과를 확인할 요청이 ${String(state.frozenMutations.length)}개 있어요.`
                : '결과를 확인하지 못했어요.'}
            </span>
            <button
              className="min-h-9 shrink-0 rounded-full bg-white px-3 font-bold text-[#37332E]"
              type="button"
              onClick={() => controller.retryFrozen(firstFrozenMutation.cardId)}
            >
              같은 요청 재시도
            </button>
          </aside>
        ) : null}
      </div>

      {state.sheet?.kind === 'more' && selected !== null ? (
        <BottomSheet
          fallback={listTop}
          identity={`more:${selected.cardId}`}
          title={selected.displayName}
          restore={restoreFocus}
          onClose={controller.closeSheet}
        >
          <div className="grid gap-2">
            <button
              className="min-h-12 rounded-[15px] bg-[#F4F1EB] px-4 text-left font-bold"
              type="button"
              onClick={() => void controller.openKeywords(selected.cardId)}
            >
              키워드 전체 보기 <span className="text-[#2F8B82]">{selected.keywordCount}</span>
            </button>
            <button
              className="min-h-12 rounded-[15px] bg-[#FFF0EC] px-4 text-left font-bold text-[#B34C38]"
              type="button"
              onClick={() => controller.openSheet({ kind: 'delete', cardId: selected.cardId })}
            >
              보관함에서 삭제
            </button>
            <button
              className="min-h-12 rounded-[15px] px-4 font-bold"
              type="button"
              onClick={controller.closeSheet}
            >
              닫기
            </button>
          </div>
        </BottomSheet>
      ) : null}
      {state.sheet?.kind === 'keywords' && selected !== null ? (
        <BottomSheet
          fallback={listTop}
          identity={`keywords:${selected.cardId}`}
          title="전체 키워드"
          restore={restoreFocus}
          onClose={controller.closeSheet}
        >
          <p className="mb-4 truncate text-sm text-[#817B73]">{selected.displayName}</p>
          {state.keywords === 'loading' ? (
            <p className="py-8 text-center text-sm">키워드를 불러오는 중…</p>
          ) : state.keywords === 'error' ? (
            <div className="py-6 text-center">
              <p className="text-sm text-[#817B73]">키워드를 불러오지 못했어요.</p>
              <button
                className="mt-3 min-h-11 rounded-full border border-[#2F8B82] px-5 font-bold text-[#2F8B82]"
                type="button"
                onClick={() => void controller.openKeywords(selected.cardId)}
              >
                다시 시도
              </button>
            </div>
          ) : state.keywords === 'idle' ? null : state.keywords.keywords.length === 0 ? (
            <p className="py-8 text-center text-sm text-[#817B73]">표시할 키워드가 없어요.</p>
          ) : (
            <div className="flex flex-wrap gap-2">
              {state.keywords.keywords.map((keyword, index) => (
                <span
                  key={`${keyword}:${String(index)}`}
                  className="max-w-full rounded-full bg-[#E0F2EF] px-3 py-2 text-[13px] break-words text-[#287B72]"
                >
                  #{keyword}
                </span>
              ))}
            </div>
          )}
        </BottomSheet>
      ) : null}
      {state.sheet?.kind === 'delete' && selected !== null ? (
        <BottomSheet
          fallback={listTop}
          identity={`delete:${selected.cardId}`}
          title={`${selected.displayName}을 삭제할까요?`}
          restore={restoreFocus}
          onClose={controller.closeSheet}
        >
          <p className="text-sm leading-5 text-[#817B73]">
            이 장소의 저장 기록이 보관함에서 삭제돼요.
          </p>
          <div className="mt-6 grid grid-cols-2 gap-2">
            <button
              className="min-h-12 rounded-[15px] bg-[#F2EFE9] font-bold"
              type="button"
              onClick={controller.closeSheet}
            >
              취소
            </button>
            <button
              className="min-h-12 rounded-[15px] bg-[#C95743] font-bold text-white disabled:opacity-50"
              disabled={isArchiveCardMutationBlocked(
                state.pendingCardIds,
                state.frozenMutations,
                selected.cardId,
              )}
              type="button"
              onClick={() => {
                setRestoreFocus(null);
                controller.remove(selected);
              }}
            >
              삭제하기
            </button>
          </div>
        </BottomSheet>
      ) : null}
      {state.sheet?.kind === 'sort' ? (
        <BottomSheet
          fallback={listTop}
          identity="sort"
          title="정렬"
          restore={restoreFocus}
          onClose={controller.closeSheet}
        >
          <div className="grid gap-2">
            {(
              [
                ['RECENT', '최근 저장순'],
                ['NAME', '장소 이름순'],
              ] as const
            ).map(([value, label]) => (
              <button
                key={value}
                aria-pressed={state.query.sort === value}
                className={`flex min-h-12 items-center justify-between rounded-[15px] px-4 text-left font-bold ${state.query.sort === value ? 'bg-[#E0F2EF] text-[#287B72]' : 'bg-[#F5F2ED]'}`}
                type="button"
                onClick={() => {
                  controller.closeSheet();
                  controller.setQuery({ ...state.query, sort: value as SavedPlaceLibrarySort });
                }}
              >
                {label}
                <span aria-hidden="true">{state.query.sort === value ? '✓' : ''}</span>
              </button>
            ))}
          </div>
        </BottomSheet>
      ) : null}
      {activeNotice === null ? null : (
        <LocalNotice
          key={`${state.toast === null ? 'header' : 'mutation'}:${String(activeNotice.id)}`}
          message={activeNotice.message}
          tone={activeNotice.tone}
        />
      )}
    </main>
  );
}

export function ArchiveLibraryScreen({
  renderPlaceImages,
  authMode,
  principalEpoch,
  port,
  onLogin,
  onPolicy,
  onTutorial,
}: ArchiveLibraryScreenProps) {
  const [headerNotice, setHeaderNotice] = useState<ArchiveLibraryNotice | null>(null);
  const headerNoticeEpoch = useRef(0);
  useEffect(() => {
    if (headerNotice === null) return;
    const noticeId = headerNotice.id;
    const timeout = window.setTimeout(
      () => setHeaderNotice((current) => (current?.id === noticeId ? null : current)),
      LOCAL_NOTICE_DURATION_MS,
    );
    return () => window.clearTimeout(timeout);
  }, [headerNotice]);
  return (
    <div className="flex min-h-full flex-1 flex-col bg-[#F7F3EC]">
      <FeatureHeader
        leading={<DotoLinkLogo />}
        title="보관함"
        trailing={
          <button
            aria-label="알림"
            className="flex h-11 w-11 items-center justify-center rounded-full text-[#5E5850]"
            type="button"
            onClick={() =>
              setHeaderNotice({
                id: ++headerNoticeEpoch.current,
                message: '알림 기능은 준비 중이에요.',
                tone: 'neutral',
              })
            }
          >
            <BellIcon />
          </button>
        }
      />
      {authMode === 'authenticated' ? (
        <AuthenticatedArchive
          key={principalEpoch}
          renderPlaceImages={renderPlaceImages}
          headerNotice={headerNotice}
          principalEpoch={principalEpoch}
          port={port}
          onTutorial={onTutorial}
        />
      ) : (
        <AuthBoundary mode={authMode} onLogin={onLogin} onPolicy={onPolicy} />
      )}
      {authMode === 'authenticated' || headerNotice === null ? null : (
        <LocalNotice
          key={headerNotice.id}
          message={headerNotice.message}
          tone={headerNotice.tone}
        />
      )}
    </div>
  );
}

export function selectArchiveNotice(
  mutationNotice: ArchiveLibraryNotice | null,
  headerNotice: ArchiveLibraryNotice | null,
): ArchiveLibraryNotice | null {
  return mutationNotice ?? headerNotice;
}
