'use client';
import { PlaceImageGallery } from './place-image-gallery';

/* eslint-disable @next/next/no-img-element -- Existing safe media projection; no image proxy. */
import { DetailConfirmationProgress } from './saved-place-card-detail-confirmation-progress';
import { useEffect, useRef, useState } from 'react';
import { isSavedPlaceCardDetailCellVisible } from '@pinpop/shared/saved-place-card-detail-client';
import type {
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailClientState,
  SavedPlaceCardDetailGridCell,
} from '@pinpop/shared/saved-place-card-detail-client';
import { PlaceSheetIcon, type PlaceSheetIconName } from '../../components/ui/place-sheet-icon';
import {
  SourceInformation,
  StatusCard,
  WebInformation,
} from './saved-place-card-detail-sheet-information';
import type { SavedPlaceCardDetailScreenProps } from './saved-place-card-detail-screen';
import { projectSignatureWebInformation } from './web-detail-presentation';
import styles from './saved-place-card-detail-sheet.module.css';

interface Props extends Omit<SavedPlaceCardDetailScreenProps, 'onBack'> {
  readonly categoryLabel: string;
  readonly visible: boolean;
}

function SheetHero({
  placeImages,
  body,
  categoryLabel,
  favorite,
  onFavorite,
  onPlaceholder,
}: {
  readonly placeImages?: Props['placeImages'];
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly categoryLabel: string;
  readonly favorite: Props['favorite'];
  readonly onFavorite: Props['onFavorite'];
  readonly onPlaceholder: Props['onPlaceholder'];
}) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const media = body.hero.media;
  const favoriteValue = favorite.phase === 'loading' ? false : (favorite.value ?? false);
  const favoriteLabel =
    favorite.phase === 'failed'
      ? '찜 상태 다시 불러오기'
      : favorite.phase === 'unknown'
        ? '찜 변경 결과 다시 확인하기'
        : favoriteValue
          ? '찜 해제'
          : '찜하기';
  const [copyFeedback, setCopyFeedback] = useState<string | null>(null);
  const copyTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const copyGeneration = useRef(0);
  useEffect(
    () => () => {
      copyGeneration.current++;
      if (copyTimer.current !== null) clearTimeout(copyTimer.current);
    },
    [],
  );
  const copyAddress = async () => {
    const generation = ++copyGeneration.current;
    if (copyTimer.current !== null) clearTimeout(copyTimer.current);
    let feedback = '주소를 복사했어요';
    try {
      await navigator.clipboard.writeText(body.hero.location);
    } catch {
      feedback = '주소를 복사하지 못했어요';
    }
    if (copyGeneration.current !== generation) return;
    setCopyFeedback(feedback);
    copyTimer.current = setTimeout(() => setCopyFeedback(null), 1_600);
  };
  return (
    <>
      {placeImages !== undefined &&
      (placeImages.length > 0 ||
        body.hero.media.kind !== 'REMOTE' ||
        body.representativeSourceAction?.label !== 'TikTok 원본 게시물 열기') ? (
        <PlaceImageGallery images={placeImages} />
      ) : media.kind === 'REMOTE' && media.url !== failedUrl ? (
        <img
          className={styles.photo}
          alt={media.accessibilityLabel}
          src={media.url}
          referrerPolicy="no-referrer"
          onError={() => setFailedUrl(media.url)}
          draggable={false}
        />
      ) : (
        <div
          className={styles.fallback}
          role="img"
          aria-label={
            media.kind === 'REMOTE' ? media.fallbackAccessibilityLabel : media.accessibilityLabel
          }
        >
          <img src="/map-markers/sage-forest.png" alt="" width={104} height={104} />
        </div>
      )}
      <section className={styles.identity}>
        <p className={styles.category}>
          {body.origin === 'USER_CONFIRMED' ? '직접 등록' : categoryLabel}
        </p>
        <div className={styles.title}>
          <h3>{body.hero.title}</h3>
          {body.origin !== 'NAVER' && (
            <button
              className={styles.favorite}
              type="button"
              aria-label={favoriteLabel}
              aria-pressed={favorite.phase === 'ready' ? favorite.value : undefined}
              data-selected={favoriteValue}
              disabled={favorite.phase === 'loading' || favorite.phase === 'saving'}
              onClick={onFavorite}
            >
              <PlaceSheetIcon name="heart" size={22} />
            </button>
          )}
        </div>
        {body.origin !== 'NAVER' &&
        (favorite.phase === 'failed' || favorite.phase === 'unknown') ? (
          <p role="status">
            {favorite.phase === 'failed'
              ? '다시 눌러 찜 상태를 확인해 주세요.'
              : '변경 결과 확인이 필요해요.'}
          </p>
        ) : null}
        <button
          type="button"
          className={styles.address}
          aria-label="주소 복사"
          onClick={() => void copyAddress()}
        >
          <PlaceSheetIcon name="pin" size={15} />
          <span>{body.hero.location}</span>
          <PlaceSheetIcon name="copy" size={16} />
        </button>
        {copyFeedback ? <p role="status">{copyFeedback}</p> : null}
        <div className={styles.actions}>
          <button type="button" aria-label="공유" onClick={() => onPlaceholder('SHARE')}>
            <img src="/product-experience/detail/share.svg" width={20} height={20} alt="" />
            공유
          </button>
          <button type="button" aria-label="더보기" onClick={() => onPlaceholder('MORE')}>
            <img src="/product-experience/detail/more.svg" width={20} height={20} alt="" />
            더보기
          </button>
        </div>
        {body.hero.keywords.length > 0 ? (
          <div className={styles.keywords} aria-label="키워드">
            {body.hero.keywords.map((keyword, index) => (
              <span key={`${index}:${keyword}`}>
                {keyword.startsWith('#') ? keyword : `#${keyword}`}
              </span>
            ))}
          </div>
        ) : null}
      </section>
    </>
  );
}

const ROWS = [
  ['BUSINESS_HOURS', '운영시간', 'clock'],
  ['REPRESENTATIVE_MENU', '대표 메뉴', 'menu'],
  ['PRICE_RANGE', '가격대', 'wallet'],
  ['PARKING', '주차', 'car'],
] as const;

function SheetRow({
  cell,
  label,
  icon,
  exception,
  visible,
  focusTarget,
  onToggle,
}: {
  readonly cell: SavedPlaceCardDetailGridCell;
  readonly label: string;
  readonly icon: PlaceSheetIconName;
  readonly exception: string | null;
  readonly visible: boolean;
  readonly focusTarget: SavedPlaceCardDetailClientState['focusTarget'];
  readonly onToggle: Props['onToggle'];
}) {
  const control = useRef<HTMLButtonElement>(null);
  const focused =
    visible &&
    ((focusTarget === 'BUSINESS_HOURS_CELL' && cell.id === 'BUSINESS_HOURS') ||
      (focusTarget === 'REPRESENTATIVE_MENU_CELL' && cell.id === 'REPRESENTATIVE_MENU'));
  useEffect(() => {
    if (focused) control.current?.focus({ preventScroll: true });
  }, [focused]);
  const disclosure = cell.disclosure;
  const value = (
    <>
      <DetailConfirmationProgress cell={cell} />
      {cell.notice ? (
        <span role="note" className={styles.exception}>
          {cell.notice}
        </span>
      ) : null}
      {cell.unresolvedAlternatives?.map((value, index) => (
        <span className={styles.exception} key={index}>
          미해결 후보: {value}
        </span>
      ))}
      {exception ? <span className={styles.exception}>{exception}</span> : null}
      {cell.activity ? (
        <span
          aria-hidden="true"
          className={styles.activity}
          data-animated={cell.activity === 'SHIMMER'}
        />
      ) : null}
    </>
  );
  return (
    <div className={styles.row}>
      <span className={styles.rowLabel}>
        <PlaceSheetIcon name={icon} size={16} />
        {label}
      </span>
      {disclosure ? (
        <button
          ref={control}
          className={styles.rowValue}
          type="button"
          aria-label={disclosure.accessibilityLabel}
          aria-expanded={disclosure.expanded}
          aria-controls={disclosure.panelId}
          onClick={() => onToggle(disclosure.target)}
        >
          {value}
        </button>
      ) : (
        <span className={styles.rowValue}>{value}</span>
      )}
      {disclosure ? (
        <div
          className={styles.overlay}
          id={disclosure.panelId}
          hidden={!disclosure.expanded}
          role="region"
          aria-label={cell.id === 'BUSINESS_HOURS' ? '전체 영업시간' : '전체 메뉴 정보'}
          data-sheet-no-drag
        >
          {disclosure.overlayLines.map((line, index) => (
            <p key={`${index}:${line}`}>{line}</p>
          ))}
        </div>
      ) : null}
    </div>
  );
}

export function SavedPlaceCardDetailSheetScreen({
  placeImages,
  state,
  details,
  categoryLabel,
  visible,
  onRetry,
  onAuthAction,
  onToggle,
  favorite,
  onFavorite,
  visit,
  onVisitRetry,
  onPlaceholder,
  onDirections,
}: Props) {
  const body = state.presentation;
  const scroll = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (visible && scroll.current) scroll.current.scrollTop = 0;
  }, [visible]);
  const failure = state.phase === 'DETAIL_GET_FAILED' || state.auth !== null;
  const copy = state.auth?.copy ?? {
    title: '카드 정보를 불러오지 못했어요',
    body: '네트워크 상태를 확인한 뒤 다시 시도해 주세요.',
    actionLabel: '다시 시도',
  };
  return (
    <div
      className={styles.screen}
      onKeyDown={(event) => {
        if (event.key === 'Escape' && body?.expandedDetail) {
          event.preventDefault();
          event.stopPropagation();
          onToggle(body.expandedDetail);
        }
      }}
    >
      <div ref={scroll} className={styles.scroll} data-sheet-scroll>
        {failure ? (
          <section className={styles.message} role="alert">
            <h3>{copy.title}</h3>
            <p>{copy.body}</p>
            {copy.actionLabel ? (
              <button type="button" onClick={state.auth ? onAuthAction : onRetry}>
                {copy.actionLabel}
              </button>
            ) : null}
          </section>
        ) : body === null ? (
          <section className={styles.message} role="status" aria-live="polite">
            <span className="size-6 animate-spin rounded-full border-2 border-[var(--pp-color-border-subtle)] border-t-[var(--pp-color-primary)] motion-reduce:animate-none" />
            카드 정보를 불러오고 있어요
          </section>
        ) : (
          <>
            <SheetHero
              placeImages={placeImages}
              body={body}
              categoryLabel={categoryLabel}
              favorite={favorite}
              onFavorite={onFavorite}
              onPlaceholder={onPlaceholder}
            />
            {body.statusMessage ? (
              <div className={styles.status}>
                <StatusCard body={body} />
              </div>
            ) : null}
            {body.origin !== 'USER_CONFIRMED' && (
              <section className={`${styles.section} ${styles.visit}`} aria-label="장소 상세 정보">
                <h3>방문 전에 확인해요</h3>
                <div className={styles.rows}>
                  {ROWS.filter(([id]) => isSavedPlaceCardDetailCellVisible(body, id)).map(([id, label, icon]) => (
                    <SheetRow
                      key={id}
                      cell={body.infoGrid.find((cell) => cell.id === id)!}
                      label={label}
                      icon={icon}
                      exception={
                        id === 'BUSINESS_HOURS' ? body.businessHours.exceptionNotice : null
                      }
                      visible={visible}
                      focusTarget={state.focusTarget}
                      onToggle={onToggle}
                    />
                  ))}
                </div>
              </section>
            )}
            {body.captionProvenance ? (
              <aside className={styles.provenance}>
                <strong>{body.captionProvenance.heading}</strong>
                <p>{body.captionProvenance.warning}</p>
              </aside>
            ) : null}
            <SourceInformation body={body} platform={details?.sourceInformationPlatform} sheet />
            <WebInformation
              body={body}
              webInformation={projectSignatureWebInformation(body, details)}
              sheet
            />
            <section className={`${styles.section} ${styles.record}`}>
              {body.origin !== 'NAVER' && (
                <span>
                  방문 횟수 ·{' '}
                  {visit.phase === 'ready'
                    ? `${visit.value}회`
                    : visit.phase === 'loading'
                      ? '불러오는 중'
                      : '미확인'}
                  {visit.phase === 'failed' ? (
                    <button type="button" onClick={onVisitRetry}>
                      방문 횟수 다시 불러오기
                    </button>
                  ) : null}
                </span>
              )}
              <span>{body.hero.savedLabel}</span>
            </section>
          </>
        )}
      </div>
      {state.notice ? (
        <p className={styles.notice} role="status">
          {state.notice.message}
        </p>
      ) : null}
      {!failure && body ? (
        <footer className={styles.footer}>
          <a
            className={styles.sourceAction}
            aria-label={body.representativeSourceAction.label}
            href={body.representativeSourceAction.url}
            target="_blank"
            rel="noopener noreferrer"
            referrerPolicy="no-referrer"
          >
            {body.representativeSourceAction.label}
            <PlaceSheetIcon name="external" size={17} />
          </a>
          {body.origin === 'NAVER' ? null : body.directionsAction.id ===
            'START_SAVED_PLACE_WALKING_ROUTE' ? (
            <button
              type="button"
              className={styles.directions}
              onClick={onDirections}
              disabled={!visible || !onDirections}
              aria-label={body.directionsAction.label}
            >
              <PlaceSheetIcon name="navigation" size={17} />
              {body.directionsAction.label}
            </button>
          ) : (
            <a
              className={styles.directions}
              aria-label={body.directionsAction.label}
              href={body.directionsAction.url}
              target="_blank"
              rel="noopener noreferrer"
              referrerPolicy="no-referrer"
            >
              <PlaceSheetIcon name="navigation" size={17} />
              {body.directionsAction.label}
            </a>
          )}
        </footer>
      ) : null}
    </div>
  );
}
