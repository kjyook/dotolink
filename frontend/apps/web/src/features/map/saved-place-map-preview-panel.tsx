'use client';

import { useRef, useState } from 'react';
import type { SavedPlaceMapPreviewSnapshot } from '@pinpop/shared/saved-place-map-preview';
import { placeCandidateTokens as tokens } from '@pinpop/design-system/tokens';

import { Button, Surface, Text } from '../../components/ui';

import { MapPlaceSheet, type RenderMapPlaceDetail } from './map-place-sheet';

interface SavedPlaceMapPreviewPanelProps {
  readonly snapshot: SavedPlaceMapPreviewSnapshot;
  readonly showStateNotice?: boolean;
  readonly pinnedCardId: string | null;
  readonly onPinCard: (cardId: string, returnFocus: HTMLElement) => void;
  readonly onClosePinnedCard: () => void;
  readonly onRetry: () => void;
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly onDetailWalkingRouteRequest?: (
    cardId: string,
    returnFocus: HTMLButtonElement | null,
  ) => void;
  readonly onWalkingRouteRequest?: (cardId: string, returnFocus: HTMLButtonElement) => void;
}

export function SavedPlaceMapStateNotice({
  snapshot,
  onRetry,
  inline = false,
}: Pick<SavedPlaceMapPreviewPanelProps, 'snapshot' | 'onRetry'> & { readonly inline?: boolean }) {
  if (snapshot.phase === 'READY') return null;
  const failed = snapshot.phase === 'ERROR';

  const content = (() => {
    if (snapshot.phase === 'NO_SESSION') {
      return {
        title: '지도 둘러보기',
        message: '로그인하면 저장한 장소를 지도에서 볼 수 있어요.',
      };
    }
    if (snapshot.phase === 'LOADING') {
      return {
        title: '저장한 장소를 불러오는 중',
        message: '모든 장소를 안전하게 모은 뒤 한 번에 보여드릴게요.',
      };
    }
    if (snapshot.phase === 'EMPTY') {
      return {
        title: '아직 저장한 장소가 없어요',
        message: '장소를 저장하면 이 지도와 목록에 나타나요.',
      };
    }
    return {
      title: '저장한 장소를 불러오지 못했어요',
      message: '잠시 후 처음부터 다시 불러와 주세요.',
    };
  })();

  return (
    <div
      style={!inline && failed ? { bottom: 'var(--pp-navigation-reservation, 0px)' } : undefined}
      className={
        inline
          ? 'flex w-full shrink-0 justify-center'
          : failed
            ? 'pointer-events-none absolute inset-0 z-20 flex items-center justify-center p-5'
            : 'pointer-events-none absolute top-4 right-4 left-4 z-20'
      }
    >
      <Surface
        as="section"
        className={
          failed
            ? 'pp-chrome-panel pointer-events-auto max-h-full w-full max-w-[300px] overflow-y-auto rounded-3xl p-5 text-center'
            : 'pp-chrome-panel pointer-events-auto rounded-2xl px-4 py-3'
        }
        style={{
          backgroundColor: failed ? tokens.page : tokens.accentSoft,
          borderColor: tokens.border,
        }}
        aria-busy={snapshot.phase === 'LOADING'}
        aria-live="polite"
        data-saved-place-state={snapshot.phase}
      >
        {failed ? (
          <div
            className="mx-auto mb-3 flex h-14 w-16 items-center justify-center rounded-full"
            style={{ backgroundColor: tokens.accentSoft, color: tokens.brand }}
            aria-hidden="true"
          >
            <svg
              width="28"
              height="28"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.8"
              strokeLinecap="round"
              strokeLinejoin="round"
            >
              <path d="M20 10c0 6-8 11-8 11S4 16 4 10a8 8 0 1 1 16 0Z" />
              <circle cx="12" cy="10" r="2.5" />
            </svg>
          </div>
        ) : null}
        <div className={failed ? '' : 'flex items-start gap-3'}>
          {snapshot.phase === 'LOADING' ? (
            <span
              className="mt-1 h-5 w-5 shrink-0 animate-spin rounded-full border-2 motion-reduce:animate-none"
              style={{ borderColor: tokens.border, borderTopColor: tokens.brand }}
              aria-hidden="true"
            />
          ) : null}
          <div>
            <Text
              as="h2"
              textRole="label"
              style={{
                color: tokens.cta,
                ...(failed ? { fontSize: '1.125rem', lineHeight: 1.45 } : {}),
              }}
            >
              {content.title}
            </Text>
            <Text
              as="p"
              className="mt-2"
              style={{ color: tokens.textSecondary }}
              textRole="caption"
            >
              {content.message}
            </Text>
            {failed ? (
              <Button
                className="mt-4 w-full rounded-[14px] py-2.5 whitespace-normal"
                style={{ backgroundColor: tokens.cta, color: tokens.onCta }}
                onClick={onRetry}
                size="md"
                variant="primary"
              >
                처음부터 다시 불러오기
              </Button>
            ) : null}
          </div>
        </div>
      </Surface>
    </div>
  );
}

export function SavedPlaceMapPreviewPanel({
  snapshot,
  showStateNotice = true,
  pinnedCardId,
  onPinCard,
  onClosePinnedCard,
  onRetry,
  renderDetail,
  onExpandedChange,
  onWalkingRouteRequest,
  onDetailWalkingRouteRequest,
}: SavedPlaceMapPreviewPanelProps) {
  const [openListGeneration, setOpenListGeneration] = useState<number | null>(null);
  const listTriggerRef = useRef<HTMLButtonElement>(null);
  const collection = snapshot.collection;
  const activePreview =
    pinnedCardId === null ? null : (collection?.previewByCardId.get(pinnedCardId) ?? null);
  const ready = snapshot.phase === 'READY' && collection !== null;
  const showList =
    ready && openListGeneration === snapshot.traversalGeneration && pinnedCardId === null;
  const showListTrigger = ready && !showList && activePreview === null;

  const openList = () => {
    setOpenListGeneration(snapshot.traversalGeneration);
  };

  const closeList = () => {
    setOpenListGeneration(null);
    window.requestAnimationFrame(() => listTriggerRef.current?.focus());
  };

  return (
    <>
      {showStateNotice ? <SavedPlaceMapStateNotice snapshot={snapshot} onRetry={onRetry} /> : null}

      {ready ? (
        <button
          ref={listTriggerRef}
          type="button"
          className={
            showListTrigger
              ? 'pp-chrome-panel absolute top-4 right-4 z-20 flex min-h-11 items-center gap-2 rounded-full border border-[var(--pp-color-border-subtle)] px-4 py-2 shadow-sm hover:bg-[var(--pp-color-canvas)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]'
              : 'sr-only'
          }
          aria-controls="saved-place-map-list-panel"
          aria-expanded={showList}
          aria-hidden={showListTrigger ? undefined : true}
          aria-label={`저장 장소 목록 열기, ${collection.orderedCardIds.length}곳`}
          onClick={openList}
          tabIndex={showListTrigger ? 0 : -1}
        >
          <span aria-hidden="true">☰</span>
          <Text as="span" textRole="label">
            저장 장소 {collection.orderedCardIds.length}
          </Text>
        </button>
      ) : null}

      {showList ? (
        <Surface
          as="section"
          id="saved-place-map-list-panel"
          className="pp-chrome-panel absolute top-4 right-4 left-4 z-30 max-h-[calc(100%-2rem)] overflow-hidden rounded-[var(--pp-radius-lg)]"
          aria-label="저장한 장소 목록"
          data-saved-place-panel="list"
          data-testid="saved-place-list"
        >
          <div className="flex items-center justify-between border-b border-[var(--pp-color-border-subtle)] px-4 py-3">
            <div>
              <Text as="h2" textRole="label">
                저장한 장소
              </Text>
              <Text
                as="p"
                className="mt-0.5 text-[var(--pp-color-content-secondary)]"
                textRole="caption"
              >
                {collection.orderedCardIds.length}곳 · 선택하면 한 장소만 자세히 보여요
              </Text>
            </div>
            <button
              type="button"
              className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full text-xl text-[var(--pp-color-content-secondary)] hover:bg-[var(--pp-color-canvas)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
              aria-label="저장 장소 목록 닫기"
              onClick={closeList}
            >
              ×
            </button>
          </div>
          <ul className="max-h-[min(28rem,calc(100vh-11rem))] overflow-y-auto p-2">
            {collection.orderedCardIds.map((cardId) => {
              const preview = collection.previewByCardId.get(cardId);
              if (preview === undefined) return null;
              const listOnly =
                collection.dispositionByCardId.get(cardId) === 'ACCESSIBLE_LIST_ONLY';
              return (
                <li key={cardId}>
                  <button
                    type="button"
                    className="min-h-11 w-full rounded-[var(--pp-radius-md)] px-3 py-2 text-left hover:bg-[var(--pp-color-canvas)] focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-[var(--pp-color-focus-ring)]"
                    onClick={(event) => {
                      const returnFocus = listTriggerRef.current ?? event.currentTarget;
                      setOpenListGeneration(null);
                      onPinCard(cardId, returnFocus);
                    }}
                  >
                    <span className="flex items-center justify-between gap-3">
                      <span className="min-w-0">
                        <Text as="span" className="block truncate" textRole="label">
                          {preview.displayName}
                        </Text>
                        <Text
                          as="span"
                          className="mt-0.5 block text-[var(--pp-color-content-secondary)]"
                          textRole="caption"
                        >
                          {preview.displayCategoryLabel}
                          {listOnly ? ' · 목록에서만 표시' : ''}
                        </Text>
                      </span>
                      <span
                        className="shrink-0 text-lg text-[var(--pp-color-primary)]"
                        aria-hidden="true"
                      >
                        ›
                      </span>
                    </span>
                  </button>
                </li>
              );
            })}
          </ul>
        </Surface>
      ) : null}

      {activePreview !== null && pinnedCardId !== null ? (
        <MapPlaceSheet
          key={`${snapshot.traversalGeneration}:${pinnedCardId}`}
          cardId={pinnedCardId}
          preview={activePreview}
          onDismiss={onClosePinnedCard}
          onExpandedChange={onExpandedChange}
          renderDetail={renderDetail}
          onDetailWalkingRouteRequest={onDetailWalkingRouteRequest}
          onWalkingRouteRequest={onWalkingRouteRequest}
        />
      ) : null}
    </>
  );
}
