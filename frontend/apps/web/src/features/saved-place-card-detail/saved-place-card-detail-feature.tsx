'use client';
import type { PlaceImage } from '@pinpop/shared/place-images';

import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import { projectAuthProblemAction } from '@pinpop/shared/auth';
import { projectSavedPlaceLibraryAuthAction } from '@pinpop/shared/saved-place-card-library-list-client';

import { useAuth, SavedPlaceImagesQuery } from '@/features/auth';
import {
  requestSavedPlaceLibraryFavorite,
  requestSavedPlaceLibraryFavoriteState,
  requestSavedPlaceVisitState,
} from '@/features/auth';

import { readSavedPlaceCardDetailBrowserTarget } from './saved-place-card-detail-browser-target';
import {
  classifyWebSavedPlaceCardDetailAuthHandoff,
  WebSavedPlaceCardDetailController,
  type WebSavedPlaceCardDetailAuthHandoffOutcome,
  type WebSavedPlaceCardDetailRuntimePort,
} from './saved-place-card-detail-controller';
import { requestSavedPlaceCardDetail, WEB_NAVER_DETAIL } from './saved-place-card-detail-request';
import {
  SavedPlaceCardDetailScreen,
  type SavedPlaceCardDetailScreenProps,
} from './saved-place-card-detail-screen';
import { SavedPlaceCardDetailSheetScreen } from './saved-place-card-detail-sheet-screen';

type FavoritePresentation =
  | { readonly phase: 'loading' }
  | {
      readonly phase: 'failed';
      readonly action: 'retry-read';
      readonly value: boolean | null;
    }
  | { readonly phase: 'saving' | 'unknown'; readonly value: boolean }
  | { readonly phase: 'ready'; readonly value: boolean; readonly revision: number };

type VisitPresentation =
  | { readonly phase: 'loading' }
  | { readonly phase: 'failed' }
  | { readonly phase: 'ready'; readonly value: number };

interface FavoriteMutationAttempt {
  readonly cardId: string;
  readonly revision: number;
  readonly currentValue: boolean;
  readonly desiredValue: boolean;
  readonly idempotencyKey: string;
  readonly principalEpoch: number;
}

interface DetailSessionProps {
  readonly target: unknown;
  readonly onExit?: () => void;
  readonly onStartDirections?: (cardId: string) => void;
  readonly sheet?: { readonly categoryLabel: string; readonly visible: boolean };
}

function DetailSession({ target, onExit, sheet, onStartDirections }: DetailSessionProps) {
  const auth = useAuth();
  const {
    currentPrincipalEpoch,
    handleSavedPlaceLibraryAuthProjection,
    login,
    principalEpoch,
    recoverSavedPlaceLibraryAuth,
    registerPrivatePrincipalCleanup,
    state: authState,
    submitPolicy,
  } = auth;
  const authStateRef = useRef(authState);
  const visibleRef = useRef(true);
  useLayoutEffect(() => {
    visibleRef.current = !sheet || sheet.visible;
  }, [sheet]);
  const mountedRef = useRef(false);
  useLayoutEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);
  const cleanupOwner = useRef<object>({});
  const [cardId] = useState(() => target);
  const mountEpochRef = useRef(0);
  const [reduceMotion, setReduceMotion] = useState(
    () =>
      typeof window !== 'undefined' &&
      (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false),
  );
  const [favorite, setFavorite] = useState<FavoritePresentation>({ phase: 'loading' });
  const [visit, setVisit] = useState<VisitPresentation>({ phase: 'loading' });
  const favoriteReadAbortRef = useRef<AbortController | null>(null);
  const visitReadAbortRef = useRef<AbortController | null>(null);
  const favoriteMutationAbortRef = useRef<AbortController | null>(null);
  const favoriteMutationInFlightRef = useRef(false);
  const frozenFavoriteMutationRef = useRef<FavoriteMutationAttempt | null>(null);
  const navigateArchive = useCallback(() => {
    if (onExit) onExit();
    else window.location.replace('/archive');
  }, [onExit]);
  const observeAuthHandoff = useCallback(
    async (
      operation: 'LOGIN' | 'SHOW_POLICY_CONSENT',
      run: () => Promise<void>,
    ): Promise<WebSavedPlaceCardDetailAuthHandoffOutcome> => {
      const before = authStateRef.current;
      const locationBefore = window.location.href;
      await run();
      if (operation === 'LOGIN' && window.location.href !== locationBefore) {
        return 'REDIRECTED';
      }
      await new Promise<void>((resolve) => window.setTimeout(resolve, 0));
      return classifyWebSavedPlaceCardDetailAuthHandoff({
        operation,
        before,
        after: authStateRef.current,
        locationChanged: window.location.href !== locationBefore,
      });
    },
    [],
  );
  const port = useMemo<WebSavedPlaceCardDetailRuntimePort>(
    () => ({
      request: (dispatch, signal) =>
        requestSavedPlaceCardDetail(dispatch.path, dispatch.fence.cardId, signal),
      handleAuthProjection: handleSavedPlaceLibraryAuthProjection,
      recoverAuth: (intent, expectedPrincipalEpoch) =>
        recoverSavedPlaceLibraryAuth(intent.operation, expectedPrincipalEpoch),
      confirmSession: (expectedPrincipalEpoch) =>
        recoverSavedPlaceLibraryAuth('reload-session', expectedPrincipalEpoch),
      login: () => observeAuthHandoff('LOGIN', login),
      submitPolicy: () => observeAuthHandoff('SHOW_POLICY_CONSENT', submitPolicy),
      currentPrincipalEpoch,
      navigateArchive,
      now: Date.now,
    }),
    [
      currentPrincipalEpoch,
      handleSavedPlaceLibraryAuthProjection,
      login,
      navigateArchive,
      observeAuthHandoff,
      recoverSavedPlaceLibraryAuth,
      submitPolicy,
    ],
  );
  const [controller] = useState(
    () => new WebSavedPlaceCardDetailController(principalEpoch, cardId, null, reduceMotion),
  );
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const useLegacyCardActions = !WEB_NAVER_DETAIL || state.presentation?.origin === 'USER_CONFIRMED';

  useLayoutEffect(() => {
    authStateRef.current = authState;
  }, [authState]);
  useLayoutEffect(() => {
    controller.updatePort(port);
    controller.updateReduceMotion(reduceMotion);
  }, [controller, port, reduceMotion]);
  useEffect(() => {
    return registerPrivatePrincipalCleanup(cleanupOwner.current, () => {
      favoriteReadAbortRef.current?.abort();
      favoriteMutationAbortRef.current?.abort();
      visitReadAbortRef.current?.abort();
      favoriteMutationInFlightRef.current = false;
      frozenFavoriteMutationRef.current = null;
      setFavorite({ phase: 'loading' });
      setVisit({ phase: 'loading' });
      controller.providerPrincipalCleanup();
    });
  }, [controller, registerPrivatePrincipalCleanup]);
  useEffect(() => {
    const usable =
      authState.kind === 'authenticated' && !authState.account.policyAcceptanceRequired;
    if (usable) {
      controller.start();
      return;
    }
    if (authState.kind !== 'bootstrapping' && authState.kind !== 'redirecting') {
      controller.unavailableBeforeStart();
    }
  }, [authState, controller]);
  const requestFavoriteState = useCallback(
    async (abort: AbortController, expectedPrincipalEpoch: number): Promise<void> => {
      const requestState = async (alreadyRanAutomaticAuth: boolean): Promise<void> => {
        if (typeof cardId !== 'string') return;
        const result = await requestSavedPlaceLibraryFavoriteState(cardId, abort.signal);
        if (abort.signal.aborted || currentPrincipalEpoch() !== expectedPrincipalEpoch) return;
        if (result.kind === 'success') {
          setFavorite({
            phase: 'ready',
            value: result.value.favorite,
            revision: result.value.revision,
          });
          return;
        }
        if (result.kind === 'auth') {
          const projection = projectSavedPlaceLibraryAuthAction(
            projectAuthProblemAction(result.problem.code, 'web'),
            {
              channel: 'web',
              alreadyRanAutomaticAuth,
              retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
            },
          );
          handleSavedPlaceLibraryAuthProjection(projection);
          if (
            projection.result === 'auto-auth-once' &&
            (await recoverSavedPlaceLibraryAuth(projection.operation, expectedPrincipalEpoch))
          ) {
            await requestState(true);
            return;
          }
        }
        if (!abort.signal.aborted && currentPrincipalEpoch() === expectedPrincipalEpoch) {
          setFavorite({ phase: 'failed', action: 'retry-read', value: null });
        }
      };
      await requestState(false);
    },
    [
      cardId,
      currentPrincipalEpoch,
      handleSavedPlaceLibraryAuthProjection,
      recoverSavedPlaceLibraryAuth,
    ],
  );

  const startFavoriteRead = useCallback(() => {
    if (typeof cardId !== 'string') return;
    favoriteReadAbortRef.current?.abort();
    const abort = new AbortController();
    favoriteReadAbortRef.current = abort;
    frozenFavoriteMutationRef.current = null;
    setFavorite({ phase: 'loading' });
    void requestFavoriteState(abort, currentPrincipalEpoch());
  }, [cardId, currentPrincipalEpoch, requestFavoriteState]);

  const requestVisitState = useCallback(
    async (abort: AbortController, expectedPrincipalEpoch: number): Promise<void> => {
      const requestState = async (alreadyRanAutomaticAuth: boolean): Promise<void> => {
        if (typeof cardId !== 'string') return;
        const result = await requestSavedPlaceVisitState(cardId, abort.signal);
        if (abort.signal.aborted || currentPrincipalEpoch() !== expectedPrincipalEpoch) return;
        if (result.kind === 'success') {
          setVisit({ phase: 'ready', value: result.value.visitCount });
          return;
        }
        if (result.kind === 'auth') {
          const projection = projectSavedPlaceLibraryAuthAction(
            projectAuthProblemAction(result.problem.code, 'web'),
            {
              channel: 'web',
              alreadyRanAutomaticAuth,
              retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
            },
          );
          handleSavedPlaceLibraryAuthProjection(projection);
          if (
            projection.result === 'auto-auth-once' &&
            (await recoverSavedPlaceLibraryAuth(projection.operation, expectedPrincipalEpoch))
          ) {
            await requestState(true);
            return;
          }
        }
        if (!abort.signal.aborted && currentPrincipalEpoch() === expectedPrincipalEpoch) {
          setVisit({ phase: 'failed' });
        }
      };
      await requestState(false);
    },
    [
      cardId,
      currentPrincipalEpoch,
      handleSavedPlaceLibraryAuthProjection,
      recoverSavedPlaceLibraryAuth,
    ],
  );

  const startVisitRead = useCallback(() => {
    if (typeof cardId !== 'string') return;
    visitReadAbortRef.current?.abort();
    const abort = new AbortController();
    visitReadAbortRef.current = abort;
    setVisit({ phase: 'loading' });
    void requestVisitState(abort, currentPrincipalEpoch());
  }, [cardId, currentPrincipalEpoch, requestVisitState]);

  const runFavoriteMutation = useCallback(
    async (attempt: FavoriteMutationAttempt): Promise<void> => {
      if (favoriteMutationInFlightRef.current || currentPrincipalEpoch() !== attempt.principalEpoch)
        return;
      favoriteMutationInFlightRef.current = true;
      favoriteReadAbortRef.current?.abort();
      const abort = new AbortController();
      favoriteMutationAbortRef.current = abort;
      setFavorite({ phase: 'saving', value: attempt.currentValue });
      const requestMutation = async (alreadyRanAutomaticAuth: boolean): Promise<void> => {
        const result = await requestSavedPlaceLibraryFavorite(
          attempt.cardId,
          attempt.revision,
          attempt.desiredValue,
          attempt.idempotencyKey,
          abort.signal,
        );
        if (abort.signal.aborted || currentPrincipalEpoch() !== attempt.principalEpoch) return;
        if (result.kind === 'success') {
          frozenFavoriteMutationRef.current = null;
          setFavorite({
            phase: 'ready',
            value: result.value.favorite,
            revision: result.value.revision,
          });
          return;
        }
        if (result.kind === 'auth') {
          const projection = projectSavedPlaceLibraryAuthAction(
            projectAuthProblemAction(result.problem.code, 'web'),
            {
              channel: 'web',
              alreadyRanAutomaticAuth,
              retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
            },
          );
          handleSavedPlaceLibraryAuthProjection(projection);
          if (
            projection.result === 'auto-auth-once' &&
            (await recoverSavedPlaceLibraryAuth(projection.operation, attempt.principalEpoch))
          ) {
            await requestMutation(true);
            return;
          }
        }
        if (
          result.kind === 'problem' &&
          result.problem.code === 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT'
        ) {
          frozenFavoriteMutationRef.current = null;
          setFavorite({ phase: 'loading' });
          await requestFavoriteState(abort, attempt.principalEpoch);
          return;
        }
        if (
          (result.kind === 'transport' && result.outcomeUnknown) ||
          (result.kind === 'problem' &&
            result.problem.code === 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE')
        ) {
          frozenFavoriteMutationRef.current = attempt;
          setFavorite({ phase: 'unknown', value: attempt.currentValue });
        } else {
          frozenFavoriteMutationRef.current = null;
          setFavorite({
            phase: 'failed',
            action: 'retry-read',
            value: attempt.currentValue,
          });
        }
      };
      try {
        await requestMutation(false);
      } finally {
        favoriteMutationInFlightRef.current = false;
        if (favoriteMutationAbortRef.current === abort) {
          favoriteMutationAbortRef.current = null;
        }
      }
    },
    [
      currentPrincipalEpoch,
      handleSavedPlaceLibraryAuthProjection,
      recoverSavedPlaceLibraryAuth,
      requestFavoriteState,
    ],
  );

  const privateReadsUsable =
    useLegacyCardActions &&
    typeof cardId === 'string' &&
    authState.kind === 'authenticated' &&
    !authState.account.policyAcceptanceRequired;
  useEffect(() => {
    favoriteReadAbortRef.current?.abort();
    favoriteMutationAbortRef.current?.abort();
    favoriteMutationInFlightRef.current = false;
    frozenFavoriteMutationRef.current = null;
    if (!privateReadsUsable) return;
    const abort = new AbortController();
    favoriteReadAbortRef.current = abort;
    void requestFavoriteState(abort, principalEpoch);
    return () => {
      // A manual retry replaces the initial read controller during this session.
      favoriteReadAbortRef.current?.abort();
      favoriteMutationAbortRef.current?.abort();
    };
  }, [principalEpoch, privateReadsUsable, requestFavoriteState]);

  useEffect(() => {
    visitReadAbortRef.current?.abort();
    if (!privateReadsUsable) return;
    const abort = new AbortController();
    visitReadAbortRef.current = abort;
    void requestVisitState(abort, principalEpoch);
    return () => visitReadAbortRef.current?.abort();
  }, [principalEpoch, privateReadsUsable, requestVisitState]);

  const toggleFavorite = useCallback(() => {
    if (!useLegacyCardActions || typeof cardId !== 'string') return;
    if (favorite.phase === 'failed' && favorite.action === 'retry-read') {
      startFavoriteRead();
      return;
    }
    if (favorite.phase === 'unknown') {
      const frozen = frozenFavoriteMutationRef.current;
      if (frozen !== null) void runFavoriteMutation(frozen);
      return;
    }
    if (favorite.phase !== 'ready') return;
    const attempt: FavoriteMutationAttempt = {
      cardId,
      revision: favorite.revision,
      currentValue: favorite.value,
      desiredValue: !favorite.value,
      idempotencyKey: crypto.randomUUID(),
      principalEpoch: currentPrincipalEpoch(),
    };
    frozenFavoriteMutationRef.current = attempt;
    void runFavoriteMutation(attempt);
  }, [
    cardId,
    currentPrincipalEpoch,
    favorite,
    runFavoriteMutation,
    startFavoriteRead,
    useLegacyCardActions,
  ]);
  useLayoutEffect(() => {
    controller.principalChanged(principalEpoch);
  }, [controller, principalEpoch]);
  useEffect(() => {
    const query = window.matchMedia?.('(prefers-reduced-motion: reduce)');
    if (query === undefined) return;
    const update = () => setReduceMotion(query.matches);
    query.addEventListener?.('change', update);
    return () => query.removeEventListener?.('change', update);
  }, []);
  useLayoutEffect(() => {
    const epoch = mountEpochRef.current + 1;
    mountEpochRef.current = epoch;
    return () => {
      // StrictMode replays setup/cleanup without ending the selected card session.
      queueMicrotask(() => {
        if (mountEpochRef.current === epoch) controller.dispose();
      });
    };
  }, [controller]);

  const screenProps: SavedPlaceCardDetailScreenProps = {
    state,
    details: controller.presentationDetails(),
    onAuthAction: () => controller.authAction(),
    onBack: () => controller.back(),
    onDirections:
      onStartDirections && useLegacyCardActions
        ? () => {
            if (
              !mountedRef.current ||
              !visibleRef.current ||
              document.visibilityState === 'hidden' ||
              auth.currentAuthenticatedPrincipalEpoch() !== state.principalEpoch
            )
              return;
            const accepted = controller.directions(state);
            if (accepted !== null) onStartDirections(accepted);
          }
        : undefined,
    onPlaceholder: (controlId) => controller.placeholder(controlId),
    onRetry: () => controller.retry(),
    onToggle: (target) => controller.toggle(target),
    favorite,
    onFavorite: toggleFavorite,
    visit,
    onVisitRetry: startVisitRead,
  };
  const render = (placeImages?: readonly PlaceImage[]) =>
    sheet ? (
      <SavedPlaceCardDetailSheetScreen {...screenProps} {...sheet} placeImages={placeImages} />
    ) : (
      <SavedPlaceCardDetailScreen {...screenProps} placeImages={placeImages} />
    );
  return useLegacyCardActions && process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED === '1' ? (
    <SavedPlaceImagesQuery
      cardIds={typeof cardId === 'string' ? [cardId] : []}
      generation={cardId}
      ownerEpoch={state.principalEpoch}
      active={!sheet || sheet.visible}
      port={{
        ownerEpoch: principalEpoch,
        ready: authState.kind === 'authenticated' && !authState.account.policyAcceptanceRequired,
        currentOwner: auth.currentAuthenticatedPrincipalEpoch,
        request: auth.requestSavedPlaceImages,
      }}
    >
      {(images) => render(typeof cardId === 'string' ? (images[cardId]?.images ?? []) : [])}
    </SavedPlaceImagesQuery>
  ) : (
    render()
  );
}

export function SavedPlaceCardDetailFeature({
  onStartDirections,
}: { readonly onStartDirections?: (cardId: string) => void } = {}) {
  const [target] = useState(() =>
    typeof window === 'undefined'
      ? Object.freeze(Object.create(null))
      : readSavedPlaceCardDetailBrowserTarget(window.location),
  );
  return <DetailSession target={target} onStartDirections={onStartDirections} />;
}

export function SavedPlaceCardDetailSheetFeature({
  cardId,
  categoryLabel,
  visible,
  onDismiss,
  onStartDirections,
}: {
  readonly cardId: string;
  readonly categoryLabel: string;
  readonly visible: boolean;
  readonly onDismiss: () => void;
  readonly onStartDirections?: (cardId: string) => void;
}) {
  return (
    <DetailSession
      key={cardId}
      target={cardId}
      onStartDirections={onStartDirections}
      onExit={onDismiss}
      sheet={{ categoryLabel, visible }}
    />
  );
}
