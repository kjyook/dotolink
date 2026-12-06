'use client';

import { useQueryClient } from '@tanstack/react-query';
import {
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type CSSProperties,
  type RefCallback,
} from 'react';
import type {
  SavedPlaceLibraryCardPresentation,
  SavedPlaceLibraryCopy,
  SavedPlaceLibraryPublicAction,
} from '@pinpop/shared/saved-place-card-library-list-client';
import { validateSavedPlaceCardDetailCardId } from '@pinpop/shared/saved-place-card-query';

import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import { Button } from '../../components/ui';

import {
  getArchiveListController,
  purgeArchiveListControllers,
  type ArchiveListRuntimePort,
} from './archive-controller';

export type ArchiveAuthMode = 'loading' | 'authenticated' | 'login' | 'policy' | 'terminal';

export interface ArchiveScreenProps {
  readonly authMode: ArchiveAuthMode;
  readonly principalEpoch: number;
  readonly runtime: ArchiveListRuntimePort;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
}

const cardStyle = (card: SavedPlaceLibraryCardPresentation): CSSProperties => ({
  background:
    card.category.variant === 'cafe'
      ? 'var(--pp-category-cafe-soft)'
      : card.category.variant === 'food'
        ? 'var(--pp-category-food-soft)'
        : 'var(--pp-color-surface)',
});

const badgeStyle = (card: SavedPlaceLibraryCardPresentation): CSSProperties => ({
  background:
    card.category.variant === 'cafe'
      ? 'var(--pp-category-cafe-fill)'
      : card.category.variant === 'food'
        ? 'var(--pp-category-food-fill)'
        : 'var(--pp-color-surface)',
  borderColor:
    card.category.variant === 'neutral' ? 'var(--pp-color-border-subtle)' : 'transparent',
  color:
    card.category.variant === 'cafe'
      ? 'var(--pp-category-cafe-ink)'
      : card.category.variant === 'food'
        ? 'var(--pp-category-food-ink)'
        : 'var(--pp-color-content-secondary)',
});

export const buildArchiveCardDetailHref = (cardId: unknown): string =>
  `/archive/${encodeURIComponent(validateSavedPlaceCardDetailCardId(cardId))}`;

function PinIcon() {
  return (
    <svg aria-hidden="true" className="h-[13px] w-[13px] shrink-0" viewBox="0 0 24 24" fill="none">
      <path
        d="M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0Z"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth="2"
      />
      <circle cx="12" cy="10" r="2.5" stroke="currentColor" strokeWidth="2" />
    </svg>
  );
}

function HeartIcon() {
  return (
    <svg
      aria-hidden="true"
      focusable="false"
      className="h-[18px] w-[18px]"
      viewBox="0 0 24 24"
      fill="none"
    >
      <path
        d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78L12 21.23l8.84-8.84a5.5 5.5 0 0 0 0-7.78Z"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth="2"
      />
    </svg>
  );
}

function PlusIcon() {
  return (
    <svg aria-hidden="true" focusable="false" className="h-4 w-4" viewBox="0 0 24 24" fill="none">
      <path d="M12 5v14M5 12h14" stroke="currentColor" strokeLinecap="round" strokeWidth="2" />
    </svg>
  );
}

function Thumbnail({ card }: { readonly card: SavedPlaceLibraryCardPresentation }) {
  const [failed, setFailed] = useState(false);
  const remote = card.thumbnail.kind === 'remote' && !failed;
  return (
    <span
      aria-hidden="true"
      className="flex h-20 w-20 shrink-0 items-center justify-center overflow-hidden rounded-2xl bg-[var(--pp-color-surface)]"
    >
      {remote ? (
        // This plain image intentionally bypasses Next's optimizer/proxy.
        // eslint-disable-next-line @next/next/no-img-element
        <img
          alt=""
          aria-hidden="true"
          className="h-full w-full object-cover"
          referrerPolicy="no-referrer"
          src={card.thumbnail.url}
          onError={() => setFailed(true)}
        />
      ) : (
        // eslint-disable-next-line @next/next/no-img-element
        <img alt="" aria-hidden="true" height="26" src="/placeholders/acorn.png" width="26" />
      )}
    </span>
  );
}

function ArchiveCard({
  card,
  linkRef,
}: {
  readonly card: SavedPlaceLibraryCardPresentation;
  readonly linkRef: RefCallback<HTMLAnchorElement>;
}) {
  return (
    <a
      ref={linkRef}
      aria-label={`${card.title}, ${card.category.label}, ${card.address} 상세 보기`}
      className="flex min-h-[108px] w-full items-center gap-3 overflow-hidden rounded-3xl border border-[var(--pp-color-border-subtle)] p-3 text-[var(--pp-color-content-primary)] no-underline shadow-[0_8px_24px_rgba(74,61,48,0.06),0_1px_2px_rgba(74,61,48,0.10)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
      href={buildArchiveCardDetailHref(card.cardId)}
      style={cardStyle(card)}
    >
      <Thumbnail
        key={card.thumbnail.kind === 'remote' ? card.thumbnail.url : 'fallback'}
        card={card}
      />
      <span className="flex min-w-0 flex-1 flex-col items-start gap-1.5 overflow-hidden">
        <span
          className="max-w-full truncate rounded-full border px-3 py-1 text-[11px] leading-4 tracking-[0.005em]"
          style={badgeStyle(card)}
        >
          {card.category.label}
        </span>
        <strong className="block w-full truncate text-[18px] leading-[26px] font-bold tracking-[-0.01em]">
          {card.title}
        </strong>
        <span className="flex w-full min-w-0 items-center gap-1 text-[11px] leading-4 tracking-[0.005em] text-[var(--pp-color-content-secondary)]">
          <PinIcon />
          <span className="truncate">{card.address}</span>
        </span>
      </span>
      <span aria-hidden="true" className="flex shrink-0 flex-col items-end gap-3 text-[#8B8377]">
        <span className="flex h-7 w-7 items-center justify-center rounded-full border border-[var(--pp-color-border-subtle)] bg-white">
          <HeartIcon />
        </span>
        <span className="flex h-7 w-7 items-center justify-center rounded-full border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-navigation-selected-surface)] text-[var(--pp-color-navigation-selected)]">
          <PlusIcon />
        </span>
      </span>
    </a>
  );
}

function StatePanel({
  copy,
  action,
  onAction,
  alert = false,
  live = false,
  focusOnMount = false,
}: {
  readonly copy: SavedPlaceLibraryCopy;
  readonly action: SavedPlaceLibraryPublicAction | null;
  readonly onAction: (action: SavedPlaceLibraryPublicAction) => void;
  readonly alert?: boolean;
  readonly live?: boolean;
  readonly focusOnMount?: boolean;
}) {
  const panelRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (focusOnMount) panelRef.current?.focus();
  }, [focusOnMount]);
  if (copy.title === null && copy.body === null && action === null) return null;
  return (
    <div
      ref={panelRef}
      aria-live={alert ? 'assertive' : live ? 'polite' : undefined}
      className="mx-auto flex w-full max-w-[350px] flex-col items-center gap-2 rounded-2xl px-4 py-5 text-center"
      role={alert ? 'alert' : live ? 'status' : undefined}
      tabIndex={-1}
    >
      {copy.title === null ? null : (
        <strong className="text-base leading-6 font-bold">{copy.title}</strong>
      )}
      {copy.body === null ? null : (
        <p className="text-sm leading-5 text-[var(--pp-color-content-secondary)]">{copy.body}</p>
      )}
      {action === null || copy.actionLabel === null ? null : (
        <Button className="mt-1 min-h-11" variant="secondary" onClick={() => onAction(action)}>
          {copy.actionLabel}
        </Button>
      )}
    </div>
  );
}

function ArchiveSkeleton({ live = true }: { readonly live?: boolean }) {
  return (
    <div
      className="mx-auto grid w-full max-w-[350px] gap-2.5"
      role={live ? 'status' : undefined}
      aria-live={live ? 'polite' : undefined}
    >
      <span className="sr-only">저장한 장소를 불러오는 중이에요.</span>
      {[0, 1, 2].map((item) => (
        <div
          key={item}
          aria-hidden="true"
          className="flex min-h-[108px] animate-pulse items-center gap-3 rounded-3xl border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-surface)] p-3"
        >
          <span className="h-20 w-20 rounded-2xl bg-[var(--pp-color-border-subtle)] opacity-60" />
          <span className="grid flex-1 gap-2">
            <span className="h-6 w-12 rounded-full bg-[var(--pp-color-border-subtle)] opacity-60" />
            <span className="h-6 w-3/4 rounded bg-[var(--pp-color-border-subtle)] opacity-60" />
            <span className="h-4 w-2/3 rounded bg-[var(--pp-color-border-subtle)] opacity-60" />
          </span>
        </div>
      ))}
    </div>
  );
}

function AuthenticatedArchive({
  principalEpoch,
  runtime,
  onLogin,
  onPolicy,
}: Pick<ArchiveScreenProps, 'principalEpoch' | 'runtime' | 'onLogin' | 'onPolicy'>) {
  const queryClient = useQueryClient();
  const controller = useMemo(
    () => getArchiveListController(queryClient, principalEpoch, runtime),
    [principalEpoch, queryClient, runtime],
  );
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const headingRef = useRef<HTMLHeadingElement>(null);
  const cardRefs = useRef(new Map<string, HTMLAnchorElement>());
  const handledFocus = useRef('');
  const sentinelRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (state.initial.phase !== 'loaded') return;
    const node = sentinelRef.current;
    if (node === null || typeof IntersectionObserver === 'undefined') {
      controller.setObserverAvailable(false);
      return;
    }
    let observer: IntersectionObserver;
    try {
      observer = new IntersectionObserver(
        ([entry]) => controller.observeSentinel(entry?.isIntersecting === true),
        { root: null, rootMargin: '0px 0px 240px 0px', threshold: 0 },
      );
      observer.observe(node);
      controller.setObserverAvailable(true);
    } catch {
      controller.setObserverAvailable(false);
      return;
    }
    return () => observer.disconnect();
  }, [controller, state.initial.phase]);

  useEffect(() => {
    const identity =
      state.focusTarget.type === 'first-appended-card'
        ? `${state.requestSequence}:${state.focusTarget.cardId}`
        : `${state.requestSequence}:${state.focusTarget.type}`;
    if (state.focusTarget.type === 'none' || handledFocus.current === identity) return;
    handledFocus.current = identity;
    if (state.focusTarget.type === 'list-heading') headingRef.current?.focus();
    else cardRefs.current.get(state.focusTarget.cardId)?.focus();
  }, [state.focusTarget, state.requestSequence]);

  const run = (action: SavedPlaceLibraryPublicAction) => {
    if (action.type === 'login') onLogin();
    else if (action.type === 'show-policy-consent') onPolicy();
    else controller.run(action);
  };

  const initialAlert =
    state.initial.phase === 'retryable-failed' || state.initial.phase === 'terminal-failed';
  const appendAlert =
    state.append.phase === 'retryable-failed' || state.append.phase === 'terminal-failed';
  const hasAssertivePanel = initialAlert || appendAlert;

  return (
    <main
      id="main-content"
      className="flex flex-1 flex-col px-4 pb-6 text-[var(--pp-color-content-primary)]"
    >
      <h2 ref={headingRef} tabIndex={-1} className="sr-only focus:not-sr-only focus:outline-none">
        저장한 장소
      </h2>
      {state.initial.phase === 'loading' ? <ArchiveSkeleton live={false} /> : null}
      {state.initial.phase === 'loaded' ? (
        <section aria-label="저장한 장소" className="mx-auto grid w-full max-w-[350px] gap-2.5">
          {state.items.map((card) => (
            <ArchiveCard
              key={card.cardId}
              card={card}
              linkRef={(node) => {
                if (node === null) cardRefs.current.delete(card.cardId);
                else cardRefs.current.set(card.cardId, node);
              }}
            />
          ))}
        </section>
      ) : null}
      {state.initial.phase !== 'loading' && state.initial.phase !== 'loaded' ? (
        <StatePanel
          action={state.initial.action}
          alert={initialAlert}
          copy={state.initial.copy}
          focusOnMount={state.initial.phase !== 'empty'}
          live={!initialAlert && state.announcement === null}
          onAction={run}
        />
      ) : null}
      {state.initial.phase === 'loaded' ? (
        <StatePanel
          action={state.append.action}
          alert={appendAlert}
          copy={state.append.copy}
          live={!appendAlert && state.announcement === null}
          onAction={run}
        />
      ) : null}
      <div ref={sentinelRef} aria-hidden="true" className="h-px w-full" />
      <p
        aria-live={hasAssertivePanel ? 'off' : 'polite'}
        aria-atomic="true"
        className="sr-only"
        role={hasAssertivePanel ? undefined : 'status'}
      >
        {state.announcement}
      </p>
    </main>
  );
}

function AuthBoundary({
  mode,
  onLogin,
  onPolicy,
}: {
  readonly mode: Exclude<ArchiveAuthMode, 'authenticated'>;
  readonly onLogin: () => void;
  readonly onPolicy: () => void;
}) {
  if (mode === 'loading') {
    return (
      <main id="main-content" className="flex-1 px-4">
        <ArchiveSkeleton />
      </main>
    );
  }
  const copy: SavedPlaceLibraryCopy =
    mode === 'login'
      ? {
          title: '로그인이 필요해요.',
          body: '저장한 장소를 보려면 로그인해 주세요.',
          actionLabel: '로그인',
        }
      : mode === 'policy'
        ? {
            title: '약관 확인이 필요해요.',
            body: '저장한 장소를 보려면 약관에 동의해 주세요.',
            actionLabel: '약관 확인',
          }
        : {
            title: '장소를 표시할 수 없어요.',
            body: '잠시 후 다시 이용해 주세요.',
            actionLabel: null,
          };
  const action: SavedPlaceLibraryPublicAction | null =
    mode === 'login'
      ? { type: 'login' }
      : mode === 'policy'
        ? { type: 'show-policy-consent' }
        : null;
  return (
    <main id="main-content" className="flex flex-1 px-4">
      <StatePanel
        action={action}
        alert={mode === 'terminal'}
        copy={copy}
        focusOnMount
        live={mode !== 'terminal'}
        onAction={(selected) => {
          if (selected.type === 'login') onLogin();
          if (selected.type === 'show-policy-consent') onPolicy();
        }}
      />
    </main>
  );
}

export function ArchiveScreen({
  authMode,
  principalEpoch,
  runtime,
  onLogin,
  onPolicy,
}: ArchiveScreenProps) {
  const queryClient = useQueryClient();
  useEffect(() => {
    if (authMode !== 'authenticated') purgeArchiveListControllers(queryClient);
  }, [authMode, queryClient]);
  return (
    <div className="flex min-h-full flex-1 flex-col bg-[var(--pp-color-canvas)]">
      <FeatureHeader leading={<DotoLinkLogo />} title="보관함" trailing={null} />
      {authMode === 'authenticated' ? (
        <AuthenticatedArchive
          onLogin={onLogin}
          onPolicy={onPolicy}
          principalEpoch={principalEpoch}
          runtime={runtime}
        />
      ) : (
        <AuthBoundary mode={authMode} onLogin={onLogin} onPolicy={onPolicy} />
      )}
    </div>
  );
}
