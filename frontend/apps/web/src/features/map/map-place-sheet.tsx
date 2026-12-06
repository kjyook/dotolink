'use client';

/* eslint-disable @next/next/no-img-element -- Repository-owned category artwork. */
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import type { SavedPlaceMapPreviewText } from '@pinpop/shared/saved-place-map-preview';
import { PlaceSheetIcon } from '../../components/ui/place-sheet-icon';
import { resolveSavedPlaceCategoryMarker } from './saved-place-marker-asset';
import { shouldChangePlaceSheetSnap } from './place-sheet-gesture';
import styles from './map-place-sheet.module.css';

export interface MapPlaceSheetDetailProps {
  readonly cardId: string;
  readonly categoryLabel: string;
  readonly visible: boolean;
  readonly onDismiss: () => void;
  readonly onStartDirections?: (cardId: string) => void;
}
export type RenderMapPlaceDetail = (props: MapPlaceSheetDetailProps) => ReactNode;

interface Props {
  readonly cardId: string;
  readonly preview: SavedPlaceMapPreviewText;
  readonly onDismiss: () => void;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onDetailWalkingRouteRequest?: (
    cardId: string,
    returnFocus: HTMLButtonElement | null,
  ) => void;
  readonly onWalkingRouteRequest?: (cardId: string, returnFocus: HTMLButtonElement) => void;
}

export function MapPlaceSheet({
  cardId,
  preview,
  onDismiss,
  onExpandedChange,
  renderDetail,
  onWalkingRouteRequest,
  onDetailWalkingRouteRequest,
}: Props) {
  const [expanded, setExpanded] = useState(false);
  const [opened, setOpened] = useState(false);
  const source = useRef({ mounted: false, expanded, cardId });
  useLayoutEffect(() => {
    source.current.expanded = expanded;
    source.current.cardId = cardId;
  }, [expanded, cardId]);
  const routeButton = useRef<HTMLButtonElement>(null);
  useLayoutEffect(() => {
    const current = source.current;
    current.mounted = true;
    return () => {
      current.mounted = false;
    };
  }, []);
  const closeSourceSheet = useCallback(() => {
    source.current.expanded = false;
    source.current.mounted = false;
    onDismiss();
  }, [onDismiss]);
  const [offset, setOffset] = useState(0);
  const [dragging, setDragging] = useState(false);
  const sheet = useRef<HTMLElement>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const expandButton = useRef<HTMLButtonElement>(null);
  const didExpand = useRef(false);
  const suppressClick = useRef(false);
  const cancelGesture = useRef<(() => void) | null>(null);
  const expand = useCallback(() => {
    setOpened(true);
    setExpanded(true);
  }, []);
  const collapse = useCallback(() => setExpanded(false), []);
  const startDetailDirections = useCallback(
    (acceptedCardId: string) => {
      const current = source.current;
      if (
        !onDetailWalkingRouteRequest ||
        !current.mounted ||
        !current.expanded ||
        current.cardId !== cardId ||
        acceptedCardId !== cardId
      )
        return;
      current.expanded = false;
      collapse();
      onDetailWalkingRouteRequest(acceptedCardId, routeButton.current);
    },
    [cardId, collapse, onDetailWalkingRouteRequest],
  );

  useLayoutEffect(() => {
    onExpandedChange?.(expanded);
    return () => onExpandedChange?.(false);
  }, [expanded, onExpandedChange]);
  useLayoutEffect(() => {
    if (expanded) {
      didExpand.current = true;
      title.current?.focus({ preventScroll: true });
      sheet.current?.querySelectorAll<HTMLElement>('[data-sheet-scroll]').forEach((node) => {
        node.scrollTop = 0;
      });
    } else if (didExpand.current) {
      expandButton.current?.focus({ preventScroll: true });
    }
  }, [expanded]);

  // Native touch listeners must be non-passive to arbitrate top-of-content pull
  // without disabling normal scrolling. Pointer capture handles mouse/pen only.
  useEffect(() => {
    const node = sheet.current;
    if (!node) return;
    let gesture: { x: number; y: number; time: number; distance: number; moving: boolean } | null =
      null;
    const start = (x: number, y: number, target: EventTarget | null) => {
      // Some touch browsers omit the synthetic click after preventDefault.
      // A fresh press must therefore release the previous drag's click guard,
      // including when the new target is a button that cannot start a drag.
      suppressClick.current = false;
      if (!(target instanceof Element)) return;
      const handle = target.closest('[data-sheet-handle]');
      if (
        !handle &&
        target.closest('button,a,input,textarea,select,[role="button"],[data-sheet-no-drag]')
      )
        return;
      const scroll = target.closest<HTMLElement>('[data-sheet-scroll]');
      if (
        !handle &&
        scroll &&
        (expanded ? scroll.scrollTop > 0 : scroll.scrollHeight > scroll.clientHeight + 1)
      )
        return;
      gesture = { x, y, time: performance.now(), distance: 0, moving: false };
    };
    const move = (x: number, y: number, event: Event) => {
      if (!gesture) return;
      const dx = x - gesture.x;
      const dy = y - gesture.y;
      if (!gesture.moving) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) < 8) return;
        if (Math.abs(dx) >= Math.abs(dy) || (expanded ? dy < 0 : dy > 0)) {
          gesture = null;
          return;
        }
        gesture.moving = true;
        setDragging(true);
        suppressClick.current = true;
      }
      if (event.cancelable) event.preventDefault();
      const distance = expanded ? dy : -dy;
      gesture.distance = Math.max(0, distance);
      const travel = Math.max(0, (node.parentElement?.clientHeight ?? 0) - 266);
      setOffset((expanded ? 1 : -1) * Math.min(gesture.distance, travel));
    };
    const end = (cancelled = false) => {
      if (
        gesture?.moving &&
        !cancelled &&
        shouldChangePlaceSheetSnap(gesture.distance, performance.now() - gesture.time)
      ) {
        if (expanded) collapse();
        else expand();
      }
      gesture = null;
      setDragging(false);
      setOffset(0);
    };
    cancelGesture.current = () => end(true);
    const pointerStart = (e: PointerEvent) => {
      if (e.pointerType === 'touch' || !e.isPrimary || e.button !== 0) return;
      start(e.clientX, e.clientY, e.target);
    };
    const pointerMove = (e: PointerEvent) => {
      if (e.pointerType !== 'touch') {
        move(e.clientX, e.clientY, e);
        if (gesture?.moving && !node.hasPointerCapture(e.pointerId))
          node.setPointerCapture(e.pointerId);
      }
    };
    const pointerEnd = (e: PointerEvent) => {
      if (e.pointerType !== 'touch') end(e.type !== 'pointerup');
    };
    const touchStart = (e: TouchEvent) => {
      if (e.touches.length !== 1) {
        end(true);
        return;
      }
      const touch = e.touches.item(0);
      if (touch) start(touch.clientX, touch.clientY, e.target);
    };
    const touchMove = (e: TouchEvent) => {
      if (e.touches.length !== 1) {
        end(true);
        return;
      }
      const touch = e.touches.item(0);
      if (touch) move(touch.clientX, touch.clientY, e);
    };
    const touchEnd = (e: TouchEvent) => end(e.type === 'touchcancel');
    node.addEventListener('pointerdown', pointerStart);
    window.addEventListener('pointermove', pointerMove);
    window.addEventListener('pointerup', pointerEnd);
    window.addEventListener('pointercancel', pointerEnd);
    node.addEventListener('touchstart', touchStart, { passive: true });
    node.addEventListener('touchmove', touchMove, { passive: false });
    node.addEventListener('touchend', touchEnd);
    node.addEventListener('touchcancel', touchEnd);
    return () => {
      cancelGesture.current = null;
      node.removeEventListener('pointerdown', pointerStart);
      window.removeEventListener('pointermove', pointerMove);
      window.removeEventListener('pointerup', pointerEnd);
      window.removeEventListener('pointercancel', pointerEnd);
      node.removeEventListener('touchstart', touchStart);
      node.removeEventListener('touchmove', touchMove);
      node.removeEventListener('touchend', touchEnd);
      node.removeEventListener('touchcancel', touchEnd);
    };
  }, [expanded, expand, collapse]);

  useEffect(() => {
    const escapeFromMap = (event: KeyboardEvent) => {
      if (
        event.key === 'Escape' &&
        !event.defaultPrevented &&
        !expanded &&
        event.target instanceof Node &&
        !sheet.current?.contains(event.target)
      ) {
        event.preventDefault();
        closeSourceSheet();
      }
    };
    document.addEventListener('keydown', escapeFromMap);
    return () => document.removeEventListener('keydown', escapeFromMap);
  }, [expanded, closeSourceSheet]);

  return (
    <div className={styles.positioner}>
      <section
        ref={sheet}
        className={styles.sheet}
        role={expanded ? 'dialog' : 'region'}
        aria-modal={expanded || undefined}
        aria-label={expanded ? `${preview.displayName} 장소 상세` : '저장 장소 프리뷰'}
        data-saved-place-panel="preview"
        data-preview-card-id={cardId}
        data-preview-kind="pinned"
        data-expanded={expanded}
        data-dragging={dragging}
        style={
          offset
            ? {
                height: expanded
                  ? `calc(100% - ${offset}px)`
                  : `min(100%, calc(max(266px, 16.625rem) + env(safe-area-inset-bottom, 0px) - ${offset}px))`,
              }
            : undefined
        }
        onClickCapture={(event) => {
          if (suppressClick.current) {
            suppressClick.current = false;
            if (event.detail !== 0) {
              event.preventDefault();
              event.stopPropagation();
            }
          }
        }}
        onKeyDown={(event) => {
          if (event.defaultPrevented) return;
          if (event.key === 'Escape') {
            event.preventDefault();
            event.stopPropagation();
            cancelGesture.current?.();
            if (expanded) collapse();
            else closeSourceSheet();
          }
          if (event.key === 'Tab' && expanded) {
            const controls = Array.from(
              sheet.current?.querySelectorAll<HTMLElement>('button,a[href],[tabindex="0"]') ?? [],
            ).filter(
              (el) =>
                el.getClientRects().length > 0 &&
                !el.closest('[hidden],[inert]') &&
                !el.matches(':disabled'),
            );
            const first = controls[0],
              last = controls.at(-1);
            if (
              event.shiftKey &&
              (document.activeElement === first || document.activeElement === title.current)
            ) {
              event.preventDefault();
              last?.focus();
            } else if (!event.shiftKey && document.activeElement === last) {
              event.preventDefault();
              first?.focus();
            }
          }
        }}
      >
        <button
          className={styles.handle}
          type="button"
          data-sheet-handle
          aria-label={expanded ? '장소 상세 접기' : '장소 상세 펼치기'}
          onClick={expanded ? collapse : expand}
        >
          <span />
        </button>
        {expanded ? (
          <header className={styles.header}>
            <button type="button" onClick={collapse}>
              <PlaceSheetIcon name="chevron-down" />
              접기
            </button>
            <h2 ref={title} tabIndex={-1}>
              장소 상세
            </h2>
            <button type="button" aria-label="장소 시트 닫기" onClick={closeSourceSheet}>
              <PlaceSheetIcon name="close" />
            </button>
          </header>
        ) : (
          <button
            className={styles.close}
            type="button"
            aria-label="장소 시트 닫기"
            onClick={closeSourceSheet}
          >
            <PlaceSheetIcon name="close" size={18} />
          </button>
        )}
        <div className={styles.summary} data-sheet-scroll>
          <div className={styles.identity}>
            <div className={styles.copy}>
              <p>{preview.displayCategoryLabel}</p>
              <h2>{preview.displayName}</h2>
              <p>보관함에 저장한 장소</p>
            </div>
            <img
              className={styles.thumbnail}
              src={resolveSavedPlaceCategoryMarker(preview.libraryCategory).asset.url}
              width={84}
              height={84}
              alt=""
              draggable={false}
            />
          </div>
          <div className={styles.keywords} aria-label="키워드">
            {preview.displayKeywords.length ? (
              preview.displayKeywords.map((keyword, index) => (
                <span key={`${index}:${keyword}`}>
                  {keyword.startsWith('#') ? keyword : `#${keyword}`}
                </span>
              ))
            ) : (
              <span>키워드 없음</span>
            )}
          </div>
          {onWalkingRouteRequest ? (
            <button
              ref={routeButton}
              className={styles.walkingRoute}
              type="button"
              data-sheet-no-drag
              onClick={(event) => {
                if (expanded) collapse();
                onWalkingRouteRequest(cardId, event.currentTarget);
              }}
            >
              도보 길찾기
              <span aria-hidden="true">→</span>
            </button>
          ) : null}
          <button ref={expandButton} className={styles.expand} type="button" onClick={expand}>
            상세 펼치기
            <PlaceSheetIcon name="chevron-up" />
          </button>
        </div>
        <div className={styles.safeArea} />
        {opened ? (
          <div className={styles.detail} hidden={!expanded} inert={!expanded}>
            {
              // eslint-disable-next-line react-hooks/refs -- Public renderer creates an element; these fenced callbacks run only on user actions.
              renderDetail?.({
                cardId,
                categoryLabel: preview.displayCategoryLabel,
                visible: expanded,
                onDismiss: closeSourceSheet,
                onStartDirections: onDetailWalkingRouteRequest ? startDetailDirections : undefined,
              }) ?? (
                <div role="status" className="p-6">
                  장소 상세를 불러올 수 없어요.
                </div>
              )
            }
          </div>
        ) : null}
      </section>
    </div>
  );
}
