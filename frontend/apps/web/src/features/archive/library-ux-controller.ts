'use client';

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ClientLibraryResponse } from '@pinpop/shared';
import type { AuthProblem } from '@pinpop/shared/auth';
import {
  appendNeutralLibraryPage,
  type TikTokLibraryPage,
  type NeutralLibraryPage,
} from '@pinpop/shared/saved-place-card-library-list-client';
import type {
  SavedPlaceLibraryExecution,
  SavedPlaceLibraryFavoriteResponse,
  SavedPlaceLibraryKeywordsResponse,
  SavedPlaceLibraryProblem,
  SavedPlaceLibraryQueryCategory,
  SavedPlaceLibraryQueryInput,
  SavedPlaceLibraryRemovalResponse,
  SavedPlaceLibrarySort,
} from '@pinpop/shared/saved-place-library-ux';
import type { NeutralArchiveProblem, SavedPlaceLibraryRequestResult } from '../auth';

type ArchiveLibraryPage = ClientLibraryResponse | TikTokLibraryPage;
export type ArchiveLibraryItem = ArchiveLibraryPage['items'][number];

const isNeutralLibraryPage = (
  page: ArchiveLibraryPage | null,
): page is NeutralLibraryPage | TikTokLibraryPage =>
  page?.schemaVersion === 'saved-place-library.neutral.v2' ||
  page?.schemaVersion === 'saved-place-library.tiktok.v1';

export function isNaverArchiveItem(item: ArchiveLibraryItem): boolean {
  return 'origin' in item && item.origin === 'NAVER';
}

export type ArchivePrimaryFilter =
  'ALL' | 'FAVORITE' | Exclude<SavedPlaceLibraryQueryCategory, 'ALL'>;

export type ArchiveLibraryRequestResult<T> = SavedPlaceLibraryRequestResult<
  T,
  SavedPlaceLibraryProblem | NeutralArchiveProblem
>;

export interface ArchiveLibraryPort {
  readonly neutral?: boolean;
  readonly list: (
    query: SavedPlaceLibraryQueryInput,
    signal: AbortSignal,
  ) => Promise<ArchiveLibraryRequestResult<ArchiveLibraryPage>>;
  readonly keywords: (
    cardId: string,
    signal: AbortSignal,
  ) => Promise<ArchiveLibraryRequestResult<SavedPlaceLibraryKeywordsResponse>>;
  readonly favorite: (
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    signal: AbortSignal,
  ) => Promise<ArchiveLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>>;
  readonly remove: (
    cardId: string,
    revision: number,
    idempotencyKey: string,
    signal: AbortSignal,
  ) => Promise<ArchiveLibraryRequestResult<SavedPlaceLibraryRemovalResponse>>;
  readonly onAuthProblem: (
    problem: AuthProblem,
    retryNotBeforeEpochMs: number | null,
    alreadyRanAutomaticAuth: boolean,
  ) => Promise<boolean>;
}

export interface ArchiveQueryState {
  readonly q: string | null;
  readonly primary: ArchivePrimaryFilter;
  readonly execution: SavedPlaceLibraryExecution;
  readonly sort: SavedPlaceLibrarySort;
}

type LoadPhase = 'loading' | 'loaded' | 'error';
export type ArchiveLibrarySheet =
  | Readonly<{ kind: 'more'; cardId: string }>
  | Readonly<{ kind: 'keywords'; cardId: string }>
  | Readonly<{ kind: 'delete'; cardId: string }>
  | Readonly<{ kind: 'sort' }>
  | null;

export type ArchiveLibraryNoticeTone = 'success' | 'neutral' | 'error';
export type ArchiveLibraryNotice = Readonly<{
  id: number;
  message: string;
  tone: ArchiveLibraryNoticeTone;
}>;

interface FrozenMutation {
  readonly action: 'favorite' | 'remove';
  readonly cardId: string;
  readonly revision: number;
  readonly favorite: boolean | null;
  readonly idempotencyKey: string;
}

export interface ArchiveLibraryState {
  /** First-page refresh identity; appending and card mutations keep the image batch. */
  readonly imageGeneration?: number;
  readonly query: ArchiveQueryState;
  readonly phase: LoadPhase;
  readonly response: ArchiveLibraryPage | null;
  readonly items: readonly ArchiveLibraryItem[];
  readonly append: 'idle' | 'loading' | 'error' | 'refresh' | 'end';
  readonly sheet: ArchiveLibrarySheet;
  readonly keywords: 'idle' | 'loading' | 'error' | SavedPlaceLibraryKeywordsResponse;
  readonly pendingCardIds: readonly string[];
  readonly frozenMutations: readonly FrozenMutation[];
  readonly toast: ArchiveLibraryNotice | null;
}

const DEFAULT_QUERY: ArchiveQueryState = {
  q: null,
  primary: 'ALL',
  execution: 'ALL',
  sort: 'RECENT',
};

export function isCurrentArchiveListResponse(
  aborted: boolean,
  requestGeneration: number,
  currentGeneration: number,
): boolean {
  return !aborted && requestGeneration === currentGeneration;
}

export function isCurrentArchiveMutationResponse(
  aborted: boolean,
  requestPrincipalEpoch: number,
  currentPrincipalEpoch: number,
): boolean {
  return !aborted && requestPrincipalEpoch === currentPrincipalEpoch;
}

export function isCurrentArchiveKeywordResponse(
  aborted: boolean,
  requestKeywordGeneration: number,
  currentKeywordGeneration: number,
  requestPrincipalEpoch: number,
  currentPrincipalEpoch: number,
): boolean {
  return (
    !aborted &&
    requestKeywordGeneration === currentKeywordGeneration &&
    requestPrincipalEpoch === currentPrincipalEpoch
  );
}

export function shouldApplyArchiveMutationResult(
  currentRevision: number,
  resultRevision: number,
): boolean {
  return resultRevision >= currentRevision;
}

function requestQuery(query: ArchiveQueryState, cursor?: string): SavedPlaceLibraryQueryInput {
  return {
    q: query.q,
    category: query.primary === 'FAVORITE' ? 'ALL' : query.primary,
    favoriteOnly: query.primary === 'FAVORITE',
    execution: query.execution,
    sort: query.sort,
    cursor,
    limit: 20,
  };
}

const initial = (): ArchiveLibraryState => ({
  query: DEFAULT_QUERY,
  phase: 'loading',
  response: null,
  items: [],
  append: 'idle',
  sheet: null,
  keywords: 'idle',
  pendingCardIds: [],
  frozenMutations: [],
  toast: null,
});

const withoutCard = (cardIds: readonly string[], cardId: string): readonly string[] =>
  cardIds.filter((candidate) => candidate !== cardId);

const withCard = (cardIds: readonly string[], cardId: string): readonly string[] =>
  cardIds.includes(cardId) ? cardIds : [...cardIds, cardId];

const withoutFrozenMutation = (
  mutations: readonly FrozenMutation[],
  cardId: string,
): readonly FrozenMutation[] => mutations.filter((mutation) => mutation.cardId !== cardId);

const withFrozenMutation = (
  mutations: readonly FrozenMutation[],
  attempt: FrozenMutation,
): readonly FrozenMutation[] => [...withoutFrozenMutation(mutations, attempt.cardId), attempt];

export function isArchiveCardMutationBlocked(
  pendingCardIds: readonly string[],
  frozenMutations: readonly Readonly<{ cardId: string }>[],
  cardId: string,
): boolean {
  return (
    pendingCardIds.includes(cardId) ||
    frozenMutations.some((mutation) => mutation.cardId === cardId)
  );
}

export function shouldDismissArchiveSheetForCardOutcome(
  sheet: ArchiveLibrarySheet,
  cardId: string,
  cardUnavailable: boolean,
): boolean {
  return cardUnavailable && sheet !== null && 'cardId' in sheet && sheet.cardId === cardId;
}

export function shouldClearArchiveNotice(
  current: ArchiveLibraryNotice | null,
  scheduledNoticeId: number,
): boolean {
  return current?.id === scheduledNoticeId;
}

export function shouldFreezeArchiveMutationResult(
  result: ArchiveLibraryRequestResult<unknown>,
): boolean {
  return (
    (result.kind === 'transport' && result.outcomeUnknown) ||
    (result.kind === 'problem' &&
      result.problem.code === 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE')
  );
}

export function nextArchiveAppendCursor(
  phase: 'loading' | 'loaded' | 'error',
  append: ArchiveLibraryState['append'],
  cursor: string | null | undefined,
  inFlightCursor: string | null,
): string | null {
  return phase === 'loaded' &&
    (append === 'idle' || append === 'error') &&
    cursor != null &&
    inFlightCursor !== cursor
    ? cursor
    : null;
}

export function useArchiveLibraryController(principalEpoch: number, port: ArchiveLibraryPort) {
  const [state, setState] = useState<ArchiveLibraryState>(initial);
  const queryRef = useRef<ArchiveQueryState>(DEFAULT_QUERY);
  const principalEpochRef = useRef(principalEpoch);
  const generation = useRef(0);
  const imageGeneration = useRef(0);
  const listAbort = useRef<AbortController | null>(null);
  const appendCursorInFlight = useRef<string | null>(null);
  const cursorRestarted = useRef(false);
  const auxiliaryAborts = useRef(new Set<AbortController>());
  const inFlightMutationCards = useRef(new Set<string>());
  const frozenMutationCards = useRef(new Set<string>());
  const keywordGeneration = useRef(0);
  const noticeEpoch = useRef(0);
  const neutralEpoch = useRef<string | null>(null);

  useEffect(() => {
    principalEpochRef.current = principalEpoch;
  }, [principalEpoch]);

  const requestWithAuthRecovery = useCallback(
    async <T>(
      invoke: () => Promise<ArchiveLibraryRequestResult<T>>,
      signal?: AbortSignal,
    ): Promise<ArchiveLibraryRequestResult<T>> => {
      let result = await invoke();
      if (signal?.aborted || result.kind !== 'auth') return result;
      const recovered = await port.onAuthProblem(
        result.problem,
        result.retryNotBeforeEpochMs,
        false,
      );
      if (!recovered || signal?.aborted) return result;
      result = await invoke();
      if (!signal?.aborted && result.kind === 'auth') {
        await port.onAuthProblem(result.problem, result.retryNotBeforeEpochMs, true);
      }
      return result;
    },
    [port],
  );

  const closeNeutralList = useCallback((query: ArchiveQueryState) => {
    neutralEpoch.current = null;
    keywordGeneration.current += 1;
    for (const pending of auxiliaryAborts.current) pending.abort();
    auxiliaryAborts.current.clear();
    frozenMutationCards.current.clear();
    setState({ ...initial(), query, imageGeneration: imageGeneration.current, phase: 'error' });
  }, []);

  const loadFirst = useCallback(
    async (query: ArchiveQueryState, retain = false, reset = false, restart = false) => {
      if (!restart) cursorRestarted.current = false;
      queryRef.current = query;
      const token = ++generation.current;
      const photoGeneration = ++imageGeneration.current;
      appendCursorInFlight.current = null;
      listAbort.current?.abort();
      appendCursorInFlight.current = null;
      const abort = new AbortController();
      listAbort.current = abort;
      const keepPrevious = retain && !port.neutral;
      setState((current) =>
        reset
          ? { ...initial(), query, imageGeneration: photoGeneration }
          : {
              ...current,
              imageGeneration: photoGeneration,
              query,
              phase: 'loading',
              response: keepPrevious ? current.response : null,
              items: keepPrevious ? current.items : [],
              append: 'idle',
              toast: retain ? current.toast : null,
            },
      );
      const result = await requestWithAuthRecovery(
        () => port.list(requestQuery(query), abort.signal),
        abort.signal,
      );
      if (!isCurrentArchiveListResponse(abort.signal.aborted, token, generation.current)) return;
      listAbort.current = null;
      if (result.kind !== 'success') {
        if (port.neutral) closeNeutralList(query);
        else setState((current) => ({ ...current, phase: 'error' }));
        return;
      }
      if (isNeutralLibraryPage(result.value)) {
        if (neutralEpoch.current !== null && neutralEpoch.current !== result.value.dataEpoch) {
          closeNeutralList(query);
          return;
        }
        neutralEpoch.current = result.value.dataEpoch;
      }
      setState((current) => ({
        ...current,
        phase: 'loaded',
        response: result.value,
        items: result.value.items,
        append: result.value.page.nextCursor === null ? 'end' : 'idle',
      }));
    },
    [closeNeutralList, port, requestWithAuthRecovery],
  );

  useEffect(() => {
    const aborts = auxiliaryAborts.current;
    const inFlightCards = inFlightMutationCards.current;
    const frozenCards = frozenMutationCards.current;
    queryRef.current = DEFAULT_QUERY;
    neutralEpoch.current = null;
    inFlightCards.clear();
    frozenCards.clear();
    const start = window.setTimeout(() => void loadFirst(DEFAULT_QUERY, false, true), 0);
    return () => {
      window.clearTimeout(start);
      generation.current += 1;
      keywordGeneration.current += 1;
      listAbort.current?.abort();
      for (const abort of aborts) abort.abort();
      aborts.clear();
      inFlightCards.clear();
      frozenCards.clear();
    };
  }, [loadFirst, principalEpoch]);

  const setQuery = useCallback(
    (query: ArchiveQueryState) => {
      void loadFirst(query);
    },
    [loadFirst],
  );

  const append = useCallback(async () => {
    const current = state;
    const cursor = current.response?.page.nextCursor;
    const appendCursor = nextArchiveAppendCursor(
      current.phase,
      current.append,
      cursor,
      appendCursorInFlight.current,
    );
    if (appendCursor === null) return;
    appendCursorInFlight.current = appendCursor;
    const token = generation.current;
    const abort = new AbortController();
    listAbort.current = abort;
    setState((value) => ({ ...value, append: 'loading' }));
    const result = await requestWithAuthRecovery(
      () => port.list(requestQuery(current.query, appendCursor), abort.signal),
      abort.signal,
    );
    if (!isCurrentArchiveListResponse(abort.signal.aborted, token, generation.current)) return;
    listAbort.current = null;
    appendCursorInFlight.current = null;
    const restartOnce = () => {
      if (cursorRestarted.current) {
        setState((value) => ({ ...value, append: 'refresh' }));
        return;
      }
      cursorRestarted.current = true;
      void loadFirst(current.query, false, false, true);
    };
    if (result.kind !== 'success') {
      const expiredCursor =
        result.kind === 'problem' &&
        (result.problem.code === 'SAVED_PLACE_LIBRARY_CURSOR_INVALID' ||
          result.problem.code === 'PLACE_CARD_CURSOR_INVALID');
      if (port.neutral && expiredCursor) restartOnce();
      else if (port.neutral) closeNeutralList(current.query);
      else setState((value) => ({ ...value, append: expiredCursor ? 'refresh' : 'error' }));
      return;
    }
    if (port.neutral) {
      const previous = current.response;
      const incoming = result.value;
      if (
        !isNeutralLibraryPage(previous) ||
        !isNeutralLibraryPage(incoming) ||
        previous.dataEpoch !== incoming.dataEpoch
      ) {
        closeNeutralList(current.query);
        return;
      }
      if (previous.schemaVersion !== incoming.schemaVersion) {
        restartOnce();
        return;
      }
      try {
        appendNeutralLibraryPage(
          previous,
          incoming,
          appendCursor,
          principalEpoch,
          principalEpochRef.current,
        );
        const response: ArchiveLibraryPage =
          incoming.schemaVersion === 'saved-place-library.tiktok.v1' &&
          previous.schemaVersion === 'saved-place-library.tiktok.v1'
            ? { ...incoming, items: [...previous.items, ...incoming.items] }
            : incoming.schemaVersion === 'saved-place-library.neutral.v2' &&
                previous.schemaVersion === 'saved-place-library.neutral.v2'
              ? { ...incoming, items: [...previous.items, ...incoming.items] }
              : incoming;
        setState((value) => ({
          ...value,
          response,
          items: response.items,
          append: incoming.page.nextCursor === null ? 'end' : 'idle',
        }));
      } catch {
        closeNeutralList(current.query);
      }
      return;
    }
    setState((value) => {
      const known = new Set(value.items.map((item) => item.cardId));
      const items = [
        ...value.items,
        ...result.value.items.filter((item) => !known.has(item.cardId)),
      ];
      return {
        ...value,
        response: result.value,
        items,
        append: result.value.page.nextCursor === null ? 'end' : 'idle',
      };
    });
  }, [closeNeutralList, loadFirst, port, principalEpoch, requestWithAuthRecovery, state]);

  const openKeywords = useCallback(
    async (cardId: string) => {
      if (state.items.some((item) => item.cardId === cardId && isNaverArchiveItem(item))) return;
      const keywordToken = ++keywordGeneration.current;
      const requestPrincipalEpoch = principalEpoch;
      const abort = new AbortController();
      auxiliaryAborts.current.add(abort);
      setState((value) => ({ ...value, sheet: { kind: 'keywords', cardId }, keywords: 'loading' }));
      const result = await requestWithAuthRecovery(
        () => port.keywords(cardId, abort.signal),
        abort.signal,
      );
      auxiliaryAborts.current.delete(abort);
      if (
        !isCurrentArchiveKeywordResponse(
          abort.signal.aborted,
          keywordToken,
          keywordGeneration.current,
          requestPrincipalEpoch,
          principalEpochRef.current,
        )
      )
        return;
      if (result.kind !== 'success') {
        setState((value) => ({ ...value, keywords: 'error' }));
        return;
      }
      setState((value) => ({ ...value, keywords: result.value }));
    },
    [port, principalEpoch, requestWithAuthRecovery, state.items],
  );

  const runFrozen = useCallback(
    async (attempt: FrozenMutation) => {
      if (inFlightMutationCards.current.has(attempt.cardId)) return;
      inFlightMutationCards.current.add(attempt.cardId);
      frozenMutationCards.current.delete(attempt.cardId);
      const attemptPrincipalEpoch = principalEpoch;
      const abort = new AbortController();
      auxiliaryAborts.current.add(abort);
      setState((value) => ({
        ...value,
        pendingCardIds: withCard(value.pendingCardIds, attempt.cardId),
        frozenMutations: withoutFrozenMutation(value.frozenMutations, attempt.cardId),
        toast: null,
      }));
      let result: ArchiveLibraryRequestResult<
        SavedPlaceLibraryFavoriteResponse | SavedPlaceLibraryRemovalResponse
      >;
      if (attempt.action === 'favorite') {
        result = await requestWithAuthRecovery(
          () =>
            port.favorite(
              attempt.cardId,
              attempt.revision,
              attempt.favorite === true,
              attempt.idempotencyKey,
              abort.signal,
            ),
          abort.signal,
        );
      } else {
        result = await requestWithAuthRecovery(
          () => port.remove(attempt.cardId, attempt.revision, attempt.idempotencyKey, abort.signal),
          abort.signal,
        );
      }
      auxiliaryAborts.current.delete(abort);
      inFlightMutationCards.current.delete(attempt.cardId);
      // Filter/query changes fence list reads but do not cancel a frozen mutation.
      // Closing the private owner context discards its terminal result.
      if (
        !isCurrentArchiveMutationResponse(
          abort.signal.aborted,
          attemptPrincipalEpoch,
          principalEpochRef.current,
        )
      )
        return;
      if (result.kind === 'success') {
        const noticeId = ++noticeEpoch.current;
        const favoriteResponse =
          attempt.action === 'favorite'
            ? (result.value as SavedPlaceLibraryFavoriteResponse)
            : null;
        const resultRevision = result.value.revision;
        generation.current += 1;
        listAbort.current?.abort();
        setState((value) => {
          const currentItem = value.items.find((item) => item.cardId === attempt.cardId);
          const staleResult =
            currentItem !== undefined &&
            !shouldApplyArchiveMutationResult(currentItem.revision, resultRevision);
          const items = staleResult
            ? value.items
            : attempt.action === 'remove'
              ? value.items.filter((item) => item.cardId !== attempt.cardId)
              : value.items.flatMap((item) => {
                  if (item.cardId !== attempt.cardId) return [item];
                  if (favoriteResponse === null) return [item];
                  if (value.query.primary === 'FAVORITE' && !favoriteResponse.favorite) return [];
                  return [
                    {
                      ...item,
                      favorite: favoriteResponse.favorite,
                      revision: favoriteResponse.revision,
                    },
                  ];
                });
          const dismissSheet = shouldDismissArchiveSheetForCardOutcome(
            value.sheet,
            attempt.cardId,
            attempt.action === 'remove' && !staleResult,
          );
          return {
            ...value,
            pendingCardIds: withoutCard(value.pendingCardIds, attempt.cardId),
            frozenMutations: withoutFrozenMutation(value.frozenMutations, attempt.cardId),
            sheet: dismissSheet ? null : value.sheet,
            keywords: dismissSheet ? 'idle' : value.keywords,
            items,
            toast: {
              id: noticeId,
              tone: staleResult ? 'neutral' : 'success',
              message: staleResult
                ? '최신 상태를 유지했어요.'
                : attempt.action === 'remove'
                  ? '보관함에서 삭제했어요.'
                  : attempt.favorite
                    ? '찜했어요.'
                    : '찜을 해제했어요.',
            },
          };
        });
        await loadFirst(queryRef.current, true);
        return;
      }
      const revisionConflict =
        result.kind === 'problem' &&
        result.problem.code === 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT';
      const notFound =
        result.kind === 'problem' && result.problem.code === 'SAVED_PLACE_LIBRARY_NOT_FOUND';
      const outcomeUnknown = shouldFreezeArchiveMutationResult(result);
      const noticeId = ++noticeEpoch.current;
      if (outcomeUnknown) frozenMutationCards.current.add(attempt.cardId);
      else frozenMutationCards.current.delete(attempt.cardId);
      setState((value) => {
        const dismissSheet = shouldDismissArchiveSheetForCardOutcome(
          value.sheet,
          attempt.cardId,
          notFound,
        );
        return {
          ...value,
          pendingCardIds: withoutCard(value.pendingCardIds, attempt.cardId),
          sheet: dismissSheet ? null : value.sheet,
          keywords: dismissSheet ? 'idle' : value.keywords,
          frozenMutations: outcomeUnknown
            ? withFrozenMutation(value.frozenMutations, attempt)
            : withoutFrozenMutation(value.frozenMutations, attempt.cardId),
          toast: {
            id: noticeId,
            tone: outcomeUnknown ? 'neutral' : 'error',
            message: outcomeUnknown ? '결과를 확인하지 못했어요.' : '요청을 완료하지 못했어요.',
          },
        };
      });
      if (revisionConflict || notFound) await loadFirst(queryRef.current, true);
    },
    [loadFirst, port, principalEpoch, requestWithAuthRecovery],
  );

  const favorite = useCallback(
    (item: ArchiveLibraryItem) => {
      if (
        isNaverArchiveItem(item) ||
        inFlightMutationCards.current.has(item.cardId) ||
        frozenMutationCards.current.has(item.cardId)
      )
        return;
      void runFrozen({
        action: 'favorite',
        cardId: item.cardId,
        revision: item.revision,
        favorite: !item.favorite,
        idempotencyKey: crypto.randomUUID(),
      });
    },
    [runFrozen],
  );

  const remove = useCallback(
    (item: ArchiveLibraryItem) => {
      if (
        isNaverArchiveItem(item) ||
        inFlightMutationCards.current.has(item.cardId) ||
        frozenMutationCards.current.has(item.cardId)
      )
        return;
      void runFrozen({
        action: 'remove',
        cardId: item.cardId,
        revision: item.revision,
        favorite: null,
        idempotencyKey: crypto.randomUUID(),
      });
    },
    [runFrozen],
  );

  const openSheet = useCallback((sheet: ArchiveLibrarySheet) => {
    if (sheet?.kind !== 'keywords') keywordGeneration.current += 1;
    setState((value) => ({
      ...value,
      sheet,
      keywords: sheet?.kind === 'keywords' ? value.keywords : 'idle',
    }));
  }, []);

  const closeSheet = useCallback(() => {
    keywordGeneration.current += 1;
    setState((value) => ({ ...value, sheet: null, keywords: 'idle' }));
  }, []);

  const clearToast = useCallback((noticeId: number) => {
    setState((value) =>
      shouldClearArchiveNotice(value.toast, noticeId) ? { ...value, toast: null } : value,
    );
  }, []);

  return useMemo(
    () => ({
      state,
      setQuery,
      retryInitial: () => void loadFirst(queryRef.current, state.items.length > 0),
      append,
      refresh: () => void loadFirst(queryRef.current, true),
      openSheet,
      closeSheet,
      openKeywords,
      favorite,
      remove,
      retryFrozen: (cardId: string) => {
        const attempt = state.frozenMutations.find((mutation) => mutation.cardId === cardId);
        return attempt === undefined ? undefined : void runFrozen(attempt);
      },
      clearToast,
    }),
    [
      append,
      clearToast,
      closeSheet,
      favorite,
      loadFirst,
      openKeywords,
      openSheet,
      remove,
      runFrozen,
      setQuery,
      state,
    ],
  );
}
