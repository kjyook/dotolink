'use client';

import { WebCommunicationAuthority } from './communication-authority';
import type { WebCommunicationPort } from './communication-contract';

import { placeImagesDisplayConfig, type PlaceImagesReadResult } from '@pinpop/shared/place-images';
import { WebPlaceImagesRequester } from './place-images-request';
import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import {
  projectAccountDeletionPendingAction,
  projectAuthAccountDisabledAction,
  projectAuthCallbackOutcomeAction,
  projectAuthInternalRetryableAction,
  projectAuthLogoutAction,
  projectAuthProblemAction,
  projectLoginAttemptCsrfAction,
  projectSignupContinuationAction,
  projectSignupContinuationClosedAction,
  projectSignupContinuationForbiddenAction,
  type AuthBootstrap,
  type WebAuthCallbackOutcome,
  type AuthPolicyAcceptance,
  type AuthPolicyMetadata,
  type AuthenticatedAccount,
  type SignupContinuationState,
} from '@pinpop/shared';
import type { AuthProblem } from '@pinpop/shared/auth';
import {
  type WebCourseReadKind,
  type WebCourseReadRequest,
  type WebCourseReadValues,
  type WebCourseRequestResult,
  type WebCourseMutationSnapshot,
  type WebCourseMutationResult,
} from './course-schedule-request';
import {
  createBrowserCourseScheduleRequester,
  type AuthenticatedWebCourseScheduleRequester,
} from './course-schedule-request/request';
import type { SavedPlaceLibraryAuthProjection } from '@pinpop/shared/saved-place-card-library-list-client';

import {
  AuthApiFailure,
  AuthCsrfCookieFailure,
  createBrowserAuthApi,
  isAuthProblem,
  isOutcomeUnknownTransportFailure,
  type AuthApi,
} from './auth-api';
import {
  createBrowserAuthenticatedSavedPlaceCardRequester,
  type AuthenticatedSavedPlaceCardRequestResult,
  type AuthenticatedSavedPlaceCardRequester,
} from './authenticated-resource-request';
import {
  createBrowserSavedPlaceWalkingRouteRequester,
  recoverSavedPlaceWalkingRoutePrincipal,
  SavedPlaceWalkingRouteRequestAborted,
  type AuthenticatedSavedPlaceWalkingRouteRequestResult,
} from './saved-place-walking-route-request';
import type { SavedPlaceCardSaveRequest } from '@pinpop/shared/saved-place-card';
import type { SavedPlaceWalkingRoutePosition } from '@pinpop/shared/saved-place-walking-route';
import { callbackOutcomeState, terminalWebSessionState, type AuthState } from './auth-state';
import {
  createBrowserRefreshCoordinator,
  type AuthRefreshCoordinator,
} from './refresh-coordinator';
import {
  SavedPlaceSessionReloadAuthority,
  type SavedPlaceSessionReloadResult,
} from './saved-place-session-reload';
import { SavedPlaceLibraryAuthRecoveryAuthority } from './saved-place-library-auth-recovery';
import {
  PrivatePrincipalCleanupRegistry,
  type PrivatePrincipalCleanup,
} from './private-principal-cleanup';
import { validateKakaoAuthorizationUrl } from './auth-url';
import { LoginTutorialIntentAuthority } from './login-tutorial-intent';
import { runWebLogout, type WebLogoutScope } from './logout-resolution';

type AuthenticatedAuthState = Extract<AuthState, { readonly kind: 'authenticated' }>;

interface WithdrawalSessionBinding {
  readonly authenticatedState: AuthenticatedAuthState;
  readonly csrf: string;
  readonly accountManagementLease: number | null;
  readonly pathname: string;
}

interface AuthContextValue {
  readonly communication?: WebCommunicationPort;
  readonly state: AuthState;
  readonly principalEpoch: number;
  readonly pendingLoginTutorial: boolean;
  readonly accountManagementLease: number | null;
  readonly openAccountManagement: () => void;
  readonly closeAccountManagement: () => void;
  readonly consumeLoginTutorial: () => void;
  readonly currentPrincipalEpoch: () => number;
  readonly currentAuthenticatedPrincipalEpoch: () => number | null;
  readonly activate: (surface: object) => () => void;
  readonly login: () => Promise<void>;
  readonly submitPolicy: () => Promise<void>;
  readonly cancelSignup: () => Promise<void>;
  readonly logout: (scope: 'current' | 'all') => Promise<void>;
  readonly retryLogout: () => Promise<void>;
  readonly prepareWithdrawalConfirmation: () => Promise<AuthenticatedAuthState | null>;
  readonly withdraw: () => Promise<void>;
  readonly retry: () => Promise<void>;
  readonly reloadSavedPlaceSession: (
    expectedPrincipalEpoch: number,
  ) => Promise<SavedPlaceSessionReloadResult>;
  readonly registerPrivatePrincipalCleanup: (
    owner: object,
    cleanup: PrivatePrincipalCleanup,
  ) => () => void;
  readonly handleSavedPlaceLibraryAuthProjection: (
    projection: SavedPlaceLibraryAuthProjection,
  ) => void;
  readonly recoverSavedPlaceLibraryAuth: (
    operation: 'refresh' | 'reload-session',
    expectedPrincipalEpoch: number,
  ) => Promise<boolean>;
  readonly savePlaceCards: (
    request: SavedPlaceCardSaveRequest,
    signal?: AbortSignal,
  ) => Promise<AuthenticatedSavedPlaceCardRequestResult>;
  readonly requestSavedPlaceCourse: <K extends WebCourseReadKind>(
    request: WebCourseReadRequest<K>,
    signal: AbortSignal,
  ) => Promise<WebCourseRequestResult<WebCourseReadValues[K]>>;
  readonly mutateSavedPlaceCourse: (
    snapshot: WebCourseMutationSnapshot,
    signal: AbortSignal,
    onDispatched?: () => void,
  ) => Promise<WebCourseMutationResult>;
  readonly createCourseMutationKey: () => Promise<string>;
  readonly handleSavedPlaceCourseAuth: (problem: AuthProblem) => void;
  readonly requestSavedPlaceImages?: (
    cardIds: readonly string[],
    signal: AbortSignal,
  ) => Promise<PlaceImagesReadResult>;
  readonly requestSavedPlaceWalkingRoute: (
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    signal?: AbortSignal,
  ) => Promise<AuthenticatedSavedPlaceWalkingRouteRequestResult>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

const BOOTSTRAPPING: AuthState = { kind: 'bootstrapping' };

function retryable(
  reason: 'unavailable' | 'callback' | 'network' | 'security',
  retryAt: number | null = null,
): AuthState {
  return { kind: 'retryable-error', reason, retryAt };
}

function terminal(reason: 'callback' | 'contract' | 'account-disabled' | 'security'): AuthState {
  return { kind: 'terminal-error', reason };
}

function continuationClosedState(failure: unknown): AuthState | null {
  if (isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_EXPIRED')) {
    return { kind: 'anonymous', reason: 'signup-expired' };
  }
  if (
    isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_INVALID') ||
    isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_REPLAYED')
  ) {
    return { kind: 'anonymous', reason: 'signup-closed' };
  }
  return null;
}

function csrfRecoveryRequired(failure: unknown): boolean {
  return failure instanceof AuthCsrfCookieFailure || isAuthProblem(failure, 'AUTH_CSRF_INVALID');
}

function accessRecoveryCode(
  failure: unknown,
): 'AUTH_ACCESS_MISSING' | 'AUTH_ACCESS_EXPIRED' | 'AUTH_ACCESS_INVALID' | null {
  if (isAuthProblem(failure, 'AUTH_ACCESS_MISSING')) return 'AUTH_ACCESS_MISSING';
  if (isAuthProblem(failure, 'AUTH_ACCESS_EXPIRED')) return 'AUTH_ACCESS_EXPIRED';
  if (isAuthProblem(failure, 'AUTH_ACCESS_INVALID')) return 'AUTH_ACCESS_INVALID';
  return null;
}

function csrfAwareFailureState(failure: unknown): AuthState {
  return failure instanceof AuthCsrfCookieFailure
    ? terminal('security')
    : genericFailureState(failure);
}

function signupCsrfFailureCode(failure: unknown): 'AUTH_CSRF_INVALID' | 'AUTH_FORBIDDEN' {
  return isAuthProblem(failure, 'AUTH_FORBIDDEN') ? 'AUTH_FORBIDDEN' : 'AUTH_CSRF_INVALID';
}

function policyAcceptance(policy: AuthPolicyMetadata): AuthPolicyAcceptance {
  return {
    termsVersion: policy.termsVersion,
    privacyVersion: policy.privacyVersion,
    accepted: true,
  };
}

function genericFailureState(failure: unknown): AuthState {
  if (!(failure instanceof AuthApiFailure)) return terminal('contract');
  const retryAt =
    failure.retryAfterSeconds === null ? null : Date.now() + failure.retryAfterSeconds * 1_000;
  if (failure.kind === 'transport') return retryable('network', retryAt);
  if (failure.kind === 'contract' || failure.problem === null) return terminal('contract');
  if (failure.problem.code === 'AUTH_ACCOUNT_DISABLED') {
    const action = projectAuthAccountDisabledAction('authenticated-session', 'web');
    return action.next === 'none'
      ? terminal('account-disabled')
      : retryable('unavailable', retryAt);
  }
  const action = projectAuthProblemAction(failure.problem.code, 'web');
  if (action.next === 'show-policy-consent') return retryable('security');
  if (action.retryable) return retryable('unavailable', retryAt);
  return terminal('security');
}

function signupPreFenceRecoveryState(): AuthState | null {
  const action = projectAuthInternalRetryableAction('signup-continuation', 'web');
  if (action.cleanup !== 'web-signup-cookie-only' || action.next !== 'restart-login') {
    return null;
  }
  return retryable('callback');
}

type ContinuationLoadResult =
  { readonly handled: true } | { readonly handled: false; readonly fallback: AuthState };

type SignupFailureOperation = 'current' | 'finalize' | 'replay' | 'cancel';

interface SignupFailureContext {
  readonly operation: SignupFailureOperation;
}

type ActivationGuard = () => boolean;

interface ContinuationMutationBudget {
  csrfBootstrapUsed: boolean;
  operationTransportUnknown: boolean;
}

interface PendingActivation {
  readonly surface: object;
}

const ALWAYS_ACTIVE: ActivationGuard = () => true;

class StaleAuthActivation extends Error {}

export function AuthProvider({
  children,
  initialCallbackOutcome = null,
}: {
  readonly children: ReactNode;
  readonly initialCallbackOutcome?: WebAuthCallbackOutcome | null;
}) {
  const [state, setState] = useState<AuthState>(BOOTSTRAPPING);
  const [principalEpoch, setPrincipalEpoch] = useState(0);
  const [pendingLoginTutorial, setPendingLoginTutorial] = useState(false);
  const [accountManagementLease, setAccountManagementLease] = useState<number | null>(null);
  const accountManagementLeaseRef = useRef<number | null>(null);
  const accountManagementSequenceRef = useRef(0);
  const principalEpochRef = useRef(0);
  const apiRef = useRef<AuthApi | null>(null);
  const refreshRef = useRef<AuthRefreshCoordinator | null>(null);
  const courseRequesterRef = useRef<AuthenticatedWebCourseScheduleRequester | null>(null);
  const communicationAuthorityRef = useRef<WebCommunicationAuthority | null>(null);
  const savedPlaceRequesterRef = useRef<AuthenticatedSavedPlaceCardRequester | null>(null);
  const savedPlaceSessionReloadRef = useRef<SavedPlaceSessionReloadAuthority | null>(null);
  const savedPlaceAuthRecoveryRef = useRef(new SavedPlaceLibraryAuthRecoveryAuthority());
  const principalActiveRef = useRef(false);
  const bootstrapRef = useRef<AuthBootstrap | null>(null);
  const pendingAuthEntryRef = useRef<WebAuthCallbackOutcome | null>(initialCallbackOutcome);
  const pendingLoginIntentRef = useRef<LoginTutorialIntentAuthority | null>(null);
  pendingLoginIntentRef.current ??= new LoginTutorialIntentAuthority(initialCallbackOutcome);
  const activatedSurfaceRef = useRef<object | null>(null);
  const activationGenerationRef = useRef(0);
  const callbackRetryRef = useRef(false);
  const actionInFlightRef = useRef(false);
  const withdrawalSessionBindingRef = useRef<WithdrawalSessionBinding | null>(null);
  const withdrawalPreparationInFlightRef = useRef<Promise<AuthenticatedAuthState | null> | null>(
    null,
  );
  const pendingActivationRef = useRef<PendingActivation | null>(null);
  const surfaceEpochRef = useRef(new WeakMap<object, number>());
  const privatePrincipalCleanupsRef = useRef(new PrivatePrincipalCleanupRegistry());

  const closeAccountManagement = useCallback(() => {
    // UI intent is independent of session verification. A pending /me may still
    // settle the session, but it cannot recreate a closed confirmation surface.
    accountManagementLeaseRef.current = null;
    withdrawalSessionBindingRef.current = null;
    setAccountManagementLease(null);
  }, []);

  const openAccountManagement = useCallback(() => {
    if (
      state.kind !== 'authenticated' ||
      state.account.policyAcceptanceRequired ||
      pendingLoginTutorial ||
      actionInFlightRef.current ||
      window.location.pathname !== '/me'
    )
      return;
    withdrawalSessionBindingRef.current = null;
    const lease = ++accountManagementSequenceRef.current;
    accountManagementLeaseRef.current = lease;
    setAccountManagementLease(lease);
  }, [pendingLoginTutorial, state]);

  const beginAction = useCallback((): boolean => {
    if (actionInFlightRef.current) return false;
    actionInFlightRef.current = true;
    // A session mutation owns the auth surface until it settles. Any older
    // bootstrap result must not overwrite a committed logout or withdrawal.
    activationGenerationRef.current += 1;
    return true;
  }, []);

  const api = useCallback((): AuthApi => {
    apiRef.current ??= createBrowserAuthApi();
    return apiRef.current;
  }, []);

  const refresh = useCallback((): AuthRefreshCoordinator => {
    refreshRef.current ??= createBrowserRefreshCoordinator(api());
    return refreshRef.current;
  }, [api]);

  const beginPrincipal = useCallback(() => {
    if (principalActiveRef.current) return;
    principalActiveRef.current = true;
    principalEpochRef.current += 1;
    setPrincipalEpoch(principalEpochRef.current);
  }, []);

  const currentPrincipalEpoch = useCallback(() => principalEpochRef.current, []);

  const currentAuthenticatedPrincipalEpoch = useCallback(
    () => (principalActiveRef.current ? principalEpochRef.current : null),
    [],
  );

  const endPrincipal = useCallback(
    (preserveAccountManagement = false) => {
      activationGenerationRef.current += 1;
      communicationAuthorityRef.current?.invalidate();
      withdrawalSessionBindingRef.current = null;
      if (!preserveAccountManagement) closeAccountManagement();
      if (!principalActiveRef.current) return;
      privatePrincipalCleanupsRef.current.runAll();
      principalActiveRef.current = false;
      principalEpochRef.current += 1;
      setPrincipalEpoch(principalEpochRef.current);
    },
    [closeAccountManagement],
  );

  const registerPrivatePrincipalCleanup = useCallback(
    (owner: object, cleanup: PrivatePrincipalCleanup): (() => void) =>
      privatePrincipalCleanupsRef.current.register(owner, cleanup),
    [],
  );

  const discardLoginTutorialIntent = useCallback(() => {
    pendingLoginIntentRef.current?.discard();
    setPendingLoginTutorial(false);
  }, []);

  const authenticatedFailureState = useCallback(
    (failure: unknown): AuthState => {
      if (isAuthProblem(failure)) {
        const action = projectAuthProblemAction(failure.problem.code, 'web');
        if (action.cleanup === 'web-all-five-cookies') {
          discardLoginTutorialIntent();
          refresh().sessionEnded();
          endPrincipal();
          const sessionEnded = terminalWebSessionState(failure.problem.code);
          if (sessionEnded !== null) return sessionEnded;
        }
      }
      const next = genericFailureState(failure);
      if (next.kind === 'terminal-error') discardLoginTutorialIntent();
      return next;
    },
    [discardLoginTutorialIntent, endPrincipal, refresh],
  );

  const setAuthenticated = useCallback(
    (account: AuthenticatedAccount): AuthenticatedAuthState | null => {
      withdrawalSessionBindingRef.current = null;
      beginPrincipal();
      const policy = bootstrapRef.current?.policy ?? null;
      if (account.policyAcceptanceRequired) {
        if (policy === null) {
          setState(terminal('contract'));
          return null;
        }
        const next: AuthenticatedAuthState = {
          kind: 'authenticated',
          account,
          policy,
          policyPresentation: 'required',
        };
        setState(next);
        return next;
      }
      const next: AuthenticatedAuthState = {
        kind: 'authenticated',
        account,
        policy: null,
        policyPresentation: null,
      };
      setState(next);
      if (pendingLoginIntentRef.current?.consumeForVerifiedPrincipal()) {
        setPendingLoginTutorial(true);
      }
      return next;
    },
    [beginPrincipal],
  );

  const continuationMutation = useCallback(
    async <T,>(
      operation: () => Promise<T>,
      isActive: ActivationGuard = ALWAYS_ACTIVE,
      budget: ContinuationMutationBudget = {
        csrfBootstrapUsed: false,
        operationTransportUnknown: false,
      },
    ): Promise<T> => {
      const invoke = async (): Promise<T> => {
        try {
          return await operation();
        } catch (failure) {
          if (isOutcomeUnknownTransportFailure(failure)) {
            budget.operationTransportUnknown = true;
          }
          throw failure;
        }
      };
      try {
        return await invoke();
      } catch (failure) {
        if (!csrfRecoveryRequired(failure) || budget.csrfBootstrapUsed) throw failure;
        budget.csrfBootstrapUsed = true;
        projectSignupContinuationForbiddenAction('AUTH_CSRF_INVALID');
        // Signup holds no refresh session, so the authenticated CSRF rebind
        // endpoint is forbidden here. Public bootstrap repairs an absent
        // anonymous cookie; a second operation reads the current cookie again.
        const current = await api().bootstrap();
        if (!isActive()) throw new StaleAuthActivation();
        bootstrapRef.current = current;
        if (!current.enabled || !current.channelReady) throw failure;
        return invoke();
      }
    },
    [api],
  );

  const replayContinuation = useCallback(
    async (
      continuation: SignupContinuationState,
      isActive: ActivationGuard = ALWAYS_ACTIVE,
    ): Promise<ContinuationLoadResult> => {
      projectSignupContinuationAction(continuation);
      if (!isActive()) return { handled: true };
      if (continuation.state === 'signup-policy-required') {
        setState({
          kind: 'policy-required',
          policy: continuation.policy,
          presentation: 'initial',
        });
        return { handled: true };
      }
      try {
        const account = await continuationMutation(() => api().replaySignup(), isActive);
        if (!isActive()) return { handled: true };
        projectSignupContinuationClosedAction('completed', 'web');
        setAuthenticated(account);
      } catch (failure) {
        if (!isActive() || failure instanceof StaleAuthActivation) return { handled: true };
        const closed = continuationClosedState(failure);
        if (closed !== null) {
          // A replay POST can cross its cleanup boundary after current GET.
          // Probe any delivered completion session before offering fresh OAuth.
          return { handled: false, fallback: closed };
        }
        if (isAuthProblem(failure, 'AUTH_ACCOUNT_DELETION_PENDING')) {
          projectAccountDeletionPendingAction('signup-continuation', 'web');
          return { handled: false, fallback: { kind: 'deletion-pending' } };
        } else if (isAuthProblem(failure, 'AUTH_INTERNAL_RETRYABLE')) {
          setState(genericFailureState(failure));
        } else if (isAuthProblem(failure, 'AUTH_ACCOUNT_DISABLED')) {
          projectAuthAccountDisabledAction('signup-continuation', 'web');
          return { handled: false, fallback: terminal('account-disabled') };
        } else if (csrfRecoveryRequired(failure) || isAuthProblem(failure, 'AUTH_FORBIDDEN')) {
          projectSignupContinuationForbiddenAction(signupCsrfFailureCode(failure));
          setState(terminal('security'));
        } else {
          setState(genericFailureState(failure));
        }
      }
      return { handled: true };
    },
    [api, continuationMutation, setAuthenticated],
  );

  const loadContinuation = useCallback(
    async (isActive: ActivationGuard = ALWAYS_ACTIVE): Promise<ContinuationLoadResult> => {
      try {
        const continuation = await api().continuation();
        if (!isActive()) return { handled: true };
        return replayContinuation(continuation, isActive);
      } catch (failure) {
        if (!isActive()) return { handled: true };
        if (
          isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_INVALID') ||
          isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_REPLAYED')
        ) {
          return { handled: false, fallback: { kind: 'anonymous', reason: 'ready' } };
        }
        if (isAuthProblem(failure, 'AUTH_SIGNUP_CONTINUATION_EXPIRED')) {
          return {
            handled: false,
            fallback: { kind: 'anonymous', reason: 'signup-expired' },
          };
        }
        if (isAuthProblem(failure, 'AUTH_ACCOUNT_DISABLED')) {
          return {
            handled: false,
            fallback: terminal('account-disabled'),
          };
        }
        if (isAuthProblem(failure, 'AUTH_ACCOUNT_DELETION_PENDING')) {
          projectAccountDeletionPendingAction('signup-continuation', 'web');
          return {
            handled: false,
            fallback: { kind: 'deletion-pending' },
          };
        } else if (isAuthProblem(failure, 'AUTH_INTERNAL_RETRYABLE')) {
          setState(genericFailureState(failure));
        } else if (
          isAuthProblem(failure, 'AUTH_CSRF_INVALID') ||
          isAuthProblem(failure, 'AUTH_FORBIDDEN')
        ) {
          projectSignupContinuationForbiddenAction(failure.problem.code);
          setState(terminal('security'));
        } else {
          setState(genericFailureState(failure));
        }
        return { handled: true };
      }
    },
    [api, replayContinuation],
  );

  const recoverSession = useCallback(
    async (
      fallback: AuthState = { kind: 'anonymous', reason: 'ready' },
      isActive: ActivationGuard = ALWAYS_ACTIVE,
    ) => {
      try {
        const account = await api().me();
        if (!isActive()) return;
        setAuthenticated(account);
        return;
      } catch (failure) {
        if (!isActive()) return;
        if (isAuthProblem(failure, 'AUTH_ACCOUNT_DELETION_PENDING')) {
          setState({ kind: 'deletion-pending' });
          return;
        }
        if (accessRecoveryCode(failure) === null) {
          setState(authenticatedFailureState(failure));
          return;
        }
      }

      if (!isActive()) return;
      setState({ kind: 'refreshing' });
      try {
        const account = await refresh().recover();
        if (!isActive()) return;
        setAuthenticated(account);
      } catch (failure) {
        if (!isActive()) return;
        if (isAuthProblem(failure, 'AUTH_REFRESH_IN_PROGRESS')) {
          await new Promise((resolve) => window.setTimeout(resolve, 250));
          if (!isActive()) return;
          try {
            const account = await api().me();
            if (!isActive()) return;
            setAuthenticated(account);
            return;
          } catch (reloadFailure) {
            failure = reloadFailure;
          }
        }
        if (!isActive()) return;
        if (
          isAuthProblem(failure, 'AUTH_REFRESH_MISSING') ||
          isAuthProblem(failure, 'AUTH_REFRESH_INVALID') ||
          isAuthProblem(failure, 'AUTH_REFRESH_EXPIRED') ||
          isAuthProblem(failure, 'AUTH_REFRESH_AMBIGUOUS_EXPIRED') ||
          isAuthProblem(failure, 'AUTH_SESSION_REVOKED') ||
          isAuthProblem(failure, 'AUTH_REFRESH_REUSED')
        ) {
          authenticatedFailureState(failure);
          setState(fallback);
        } else if (isAuthProblem(failure, 'AUTH_ACCOUNT_DELETION_PENDING')) {
          setState({ kind: 'deletion-pending' });
        } else if (isAuthProblem(failure, 'AUTH_ACCOUNT_DISABLED')) {
          setState(authenticatedFailureState(failure));
        } else {
          setState(authenticatedFailureState(failure));
        }
      }
    },
    [api, authenticatedFailureState, refresh, setAuthenticated],
  );

  const boot = useCallback(
    async (generation: number): Promise<void> => {
      const isActive = () => activationGenerationRef.current === generation;
      if (!isActive()) return;
      setState(BOOTSTRAPPING);

      let bootstrap: AuthBootstrap;
      try {
        bootstrap = await api().bootstrap();
      } catch (failure) {
        if (!isActive()) return;
        setState(genericFailureState(failure));
        return;
      }
      if (!isActive()) return;
      bootstrapRef.current = bootstrap;
      if (!bootstrap.enabled || !bootstrap.channelReady) {
        setState(retryable('unavailable'));
        return;
      }
      const callbackOutcome = pendingAuthEntryRef.current;
      if (callbackOutcome !== null) {
        pendingAuthEntryRef.current = null;
        if (callbackOutcome === 'login-completed') {
          await recoverSession({ kind: 'anonymous', reason: 'ready' }, isActive);
          return;
        }
        const action = projectAuthCallbackOutcomeAction(callbackOutcome, 'web');
        if (callbackOutcome === 'signup-policy-required') {
          if (action.next !== 'complete-signup-continuation') {
            setState(terminal('contract'));
            return;
          }
          const continuation = await loadContinuation(isActive);
          if (!continuation.handled) await recoverSession(continuation.fallback, isActive);
          return;
        }
        setState(callbackOutcomeState(callbackOutcome));
        discardLoginTutorialIntent();
        return;
      }

      // A valid signup cookie takes precedence over access recovery. Refresh
      // missing is allowed to clear all five cookies, including signup state.
      const continuation = await loadContinuation(isActive);
      if (continuation.handled) return;
      await recoverSession(continuation.fallback, isActive);
    },
    [api, discardLoginTutorialIntent, loadContinuation, recoverSession],
  );

  const startBoot = useCallback((): Promise<void> => {
    const generation = activationGenerationRef.current + 1;
    activationGenerationRef.current = generation;
    return boot(generation);
  }, [boot]);

  const finishAction = useCallback(() => {
    actionInFlightRef.current = false;
    const pending = pendingActivationRef.current;
    pendingActivationRef.current = null;
    if (pending !== null) void startBoot();
  }, [startBoot]);

  const runAction = useCallback(
    async (operation: () => Promise<void>): Promise<void> => {
      if (!beginAction()) return;
      try {
        await operation();
      } finally {
        finishAction();
      }
    },
    [beginAction, finishAction],
  );

  const reloadSavedPlaceSession = useCallback(
    (expectedPrincipalEpoch: number): Promise<SavedPlaceSessionReloadResult> => {
      savedPlaceSessionReloadRef.current ??= new SavedPlaceSessionReloadAuthority({
        begin: beginAction,
        finish: finishAction,
        currentPrincipalEpoch: () => principalEpochRef.current,
        principalActive: () => principalActiveRef.current,
        random: () => Math.random(),
        wait: (delayMs) =>
          new Promise((resolve) => {
            window.setTimeout(resolve, delayMs);
          }),
        reload: async () => {
          try {
            const account = await api().me();
            if (!principalActiveRef.current) return false;
            return setAuthenticated(account) !== null;
          } catch (failure) {
            setState(authenticatedFailureState(failure));
            return false;
          }
        },
      });
      return savedPlaceSessionReloadRef.current.reload(expectedPrincipalEpoch);
    },
    [api, authenticatedFailureState, beginAction, finishAction, setAuthenticated],
  );

  const handleSavedPlaceLibraryAuthProjection = useCallback(
    (projection: SavedPlaceLibraryAuthProjection): void => {
      if (projection.cleanup === 'web-all-five-cookies') {
        discardLoginTutorialIntent();
        refresh().sessionEnded();
      }
      if (projection.result === 'auth-required' && projection.action === 'login') {
        endPrincipal();
        setState({ kind: 'anonymous', reason: 'session-ended' });
        return;
      }
      if (projection.result === 'auth-required' && projection.action === 'show-policy-consent') {
        const policy = bootstrapRef.current?.policy ?? null;
        setState((current) =>
          current.kind === 'authenticated' && policy !== null
            ? {
                kind: 'authenticated',
                account: { ...current.account, policyAcceptanceRequired: true },
                policy,
                policyPresentation: 'required',
              }
            : terminal('contract'),
        );
        return;
      }
      if (projection.result === 'terminal' && projection.cleanup === 'web-all-five-cookies') {
        endPrincipal();
        setState(terminal('security'));
      }
    },
    [discardLoginTutorialIntent, endPrincipal, refresh],
  );

  const recoverSavedPlaceLibraryAuth = useCallback(
    (operation: 'refresh' | 'reload-session', expectedPrincipalEpoch: number): Promise<boolean> => {
      if (principalEpochRef.current !== expectedPrincipalEpoch || !principalActiveRef.current) {
        return Promise.resolve(false);
      }
      return savedPlaceAuthRecoveryRef.current.run(expectedPrincipalEpoch, async () => {
        if (operation === 'reload-session') {
          return (await reloadSavedPlaceSession(expectedPrincipalEpoch)) === 'reloaded';
        }
        if (!beginAction()) return false;
        try {
          const account = await refresh().recover();
          if (principalEpochRef.current !== expectedPrincipalEpoch || !principalActiveRef.current) {
            return false;
          }
          return setAuthenticated(account) !== null;
        } catch (failure) {
          setState(authenticatedFailureState(failure));
          return false;
        } finally {
          finishAction();
        }
      });
    },
    [
      authenticatedFailureState,
      beginAction,
      finishAction,
      refresh,
      reloadSavedPlaceSession,
      setAuthenticated,
    ],
  );

  const activate = useCallback(
    (surface: object) => {
      const epoch = (surfaceEpochRef.current.get(surface) ?? 0) + 1;
      surfaceEpochRef.current.set(surface, epoch);
      if (activatedSurfaceRef.current !== surface) {
        activatedSurfaceRef.current = surface;
        if (actionInFlightRef.current) {
          // React keeps the root provider mounted across primary-route changes.
          // Keep only the latest remount and revalidate it after the mutation.
          pendingActivationRef.current = { surface };
        } else {
          void startBoot();
        }
      }
      return () => {
        // StrictMode immediately replays effects with the same surface token.
        // Defer disposal so that replay can advance the epoch without starting
        // a duplicate boot, while a real route exit cancels pending work.
        queueMicrotask(() => {
          if (surfaceEpochRef.current.get(surface) !== epoch) return;
          if (activatedSurfaceRef.current !== surface) return;
          activatedSurfaceRef.current = null;
          if (pendingActivationRef.current?.surface === surface) {
            pendingActivationRef.current = null;
          }
          activationGenerationRef.current += 1;
          closeAccountManagement();
        });
      };
    },
    [closeAccountManagement, startBoot],
  );

  const login = useCallback(async () => {
    if (!beginAction()) return;
    closeAccountManagement();
    discardLoginTutorialIntent();
    setState({ kind: 'redirecting' });
    try {
      let created;
      try {
        created = await api().startLogin('me');
      } catch (failure) {
        if (!csrfRecoveryRequired(failure)) throw failure;
        const action = projectLoginAttemptCsrfAction();
        if (action.next !== 'prepare-anonymous-csrf-once') throw failure;
        bootstrapRef.current = await api().bootstrap();
        created = await api().startLogin('me');
      }
      window.location.assign(validateKakaoAuthorizationUrl(created.authorizationUrl));
    } catch (failure) {
      setState(csrfAwareFailureState(failure));
    } finally {
      finishAction();
    }
  }, [api, beginAction, closeAccountManagement, discardLoginTutorialIntent, finishAction]);

  const handleSignupFailure = useCallback(
    async (failure: unknown, context: SignupFailureContext): Promise<boolean> => {
      if (isOutcomeUnknownTransportFailure(failure)) return false;

      if (isAuthProblem(failure, 'AUTH_POLICY_VERSION_STALE')) {
        try {
          const current = await api().continuation();
          if (current.state === 'signup-policy-required') {
            setState({
              kind: 'policy-required',
              policy: current.policy,
              presentation: 'stale',
            });
          } else {
            const replay = await replayContinuation(current);
            if (!replay.handled) await recoverSession(replay.fallback);
          }
        } catch (reloadFailure) {
          const closed = continuationClosedState(reloadFailure);
          if (closed === null) {
            setState(genericFailureState(reloadFailure));
          } else {
            await recoverSession(closed);
          }
        }
        return true;
      }
      const closed = continuationClosedState(failure);
      if (closed !== null) {
        // Every continuation endpoint clears only the selected signup state.
        // A concurrent tab may already have installed an ambient session, so
        // the closed result is a fallback rather than immediate auth authority.
        await recoverSession(closed);
        return true;
      }
      if (isAuthProblem(failure, 'AUTH_ACCOUNT_DELETION_PENDING')) {
        projectAccountDeletionPendingAction('signup-continuation', 'web');
        await recoverSession({ kind: 'deletion-pending' });
        return true;
      }
      if (isAuthProblem(failure, 'AUTH_INTERNAL_RETRYABLE')) {
        if (context.operation !== 'finalize') {
          setState(genericFailureState(failure));
          return true;
        }
        const fallback = signupPreFenceRecoveryState();
        if (fallback === null) {
          setState(terminal('contract'));
          return true;
        }
        await recoverSession(fallback);
        return true;
      }
      if (isAuthProblem(failure, 'AUTH_ACCOUNT_DISABLED')) {
        projectAuthAccountDisabledAction('signup-continuation', 'web');
        await recoverSession(terminal('account-disabled'));
        return true;
      }
      if (csrfRecoveryRequired(failure) || isAuthProblem(failure, 'AUTH_FORBIDDEN')) {
        projectSignupContinuationForbiddenAction(signupCsrfFailureCode(failure));
        setState(terminal('security'));
        return true;
      }

      setState(genericFailureState(failure));
      return true;
    },
    [api, recoverSession, replayContinuation],
  );

  const resolveUnknownSignupCompletion = useCallback(
    async (acceptance: AuthPolicyAcceptance): Promise<void> => {
      let current: SignupContinuationState;
      try {
        current = await api().continuation();
      } catch (failure) {
        if (
          await handleSignupFailure(failure, {
            operation: 'current',
          })
        ) {
          return;
        }
        await recoverSession({ kind: 'anonymous', reason: 'ready' });
        return;
      }

      const operation: SignupFailureOperation =
        current.state === 'signup-completion-replayable' ? 'replay' : 'finalize';
      try {
        if (operation === 'replay') {
          setAuthenticated(await continuationMutation(() => api().replaySignup()));
        } else {
          setAuthenticated(await continuationMutation(() => api().completeSignup(acceptance)));
        }
      } catch (failure) {
        if (
          await handleSignupFailure(failure, {
            operation,
          })
        ) {
          return;
        }
        // A transport-unknown completion may already have installed a session
        // while clearing the selected continuation. Probe /me and the existing
        // R22 refresh record before offering a fresh OAuth start.
        await recoverSession({ kind: 'anonymous', reason: 'ready' });
      }
    },
    [api, continuationMutation, handleSignupFailure, recoverSession, setAuthenticated],
  );

  const sessionMutation = useCallback(
    async <T,>(
      operation: () => Promise<T>,
      isActive: ActivationGuard = ALWAYS_ACTIVE,
    ): Promise<T> => {
      let accessRefreshUsed = false;
      let csrfRebindUsed = false;
      for (;;) {
        if (!isActive()) throw new StaleAuthActivation();
        try {
          return await operation();
        } catch (failure) {
          if (!isActive()) throw new StaleAuthActivation();
          const accessCode = accessRecoveryCode(failure);
          if (accessCode !== null && !accessRefreshUsed) {
            const action = projectAuthProblemAction(accessCode, 'web');
            if (action.next !== 'refresh-once') throw failure;
            accessRefreshUsed = true;
            await refresh().recover();
            continue;
          }
          if (csrfRecoveryRequired(failure) && !csrfRebindUsed) {
            const action = projectAuthProblemAction('AUTH_CSRF_INVALID', 'web');
            if (action.next !== 'csrf-rebind-once') throw failure;
            csrfRebindUsed = true;
            await api().rebindCsrf();
            continue;
          }
          throw failure;
        }
      }
    },
    [api, refresh],
  );

  const savePlaceCards = useCallback(
    async (
      request: SavedPlaceCardSaveRequest,
      signal?: AbortSignal,
    ): Promise<AuthenticatedSavedPlaceCardRequestResult> => {
      savedPlaceRequesterRef.current ??= createBrowserAuthenticatedSavedPlaceCardRequester(
        async () => {
          const account = await refresh().recover();
          setAuthenticated(account);
        },
        async () => {
          await api().rebindCsrf();
        },
      );
      const result = await savedPlaceRequesterRef.current.request(request, signal);
      if (result.kind !== 'failure' || result.completion.kind !== 'auth-action') {
        return result;
      }
      const action = result.completion.action;
      if (action.cleanup === 'web-all-five-cookies') {
        discardLoginTutorialIntent();
        refresh().sessionEnded();
        endPrincipal();
        setState(
          'code' in action && action.code === 'AUTH_ACCOUNT_DISABLED'
            ? terminal('account-disabled')
            : { kind: 'anonymous', reason: 'ready' },
        );
      } else if (action.next === 'show-policy-consent') {
        const policy = bootstrapRef.current?.policy ?? null;
        setState((current) =>
          current.kind === 'authenticated' && policy !== null
            ? {
                kind: 'authenticated',
                account: { ...current.account, policyAcceptanceRequired: true },
                policy,
                policyPresentation: 'required',
              }
            : terminal('contract'),
        );
      }
      return result;
    },
    [api, discardLoginTutorialIntent, endPrincipal, refresh, setAuthenticated],
  );

  const handleSavedPlaceCourseAuth = useCallback(
    (problem: AuthProblem): void => {
      const action = projectAuthProblemAction(problem.code, 'web');
      if (action.cleanup === 'web-all-five-cookies') {
        discardLoginTutorialIntent();
        refresh().sessionEnded();
        endPrincipal();
        setState(
          problem.code === 'AUTH_ACCOUNT_DISABLED'
            ? terminal('account-disabled')
            : { kind: 'anonymous', reason: 'ready' },
        );
      } else if (action.next === 'show-policy-consent') {
        const policy = bootstrapRef.current?.policy ?? null;
        setState((current) =>
          current.kind === 'authenticated' && policy !== null
            ? {
                kind: 'authenticated',
                account: { ...current.account, policyAcceptanceRequired: true },
                policy,
                policyPresentation: 'required',
              }
            : terminal('contract'),
        );
      } else setState(authenticatedFailureState(new AuthApiFailure('problem', problem)));
    },
    [authenticatedFailureState, discardLoginTutorialIntent, endPrincipal, refresh],
  );

  const communicationAuthority = useCallback(() => {
    if (communicationAuthorityRef.current !== null) return communicationAuthorityRef.current;
    const authority = new WebCommunicationAuthority({
      epoch: currentAuthenticatedPrincipalEpoch,
      generation: () => activationGenerationRef.current,
      allowed: () =>
        principalActiveRef.current &&
        !actionInFlightRef.current &&
        activatedSurfaceRef.current !== null,
      csrf: () => api().csrfSnapshot(),
      me: () => api().me(),
      refresh: () => refresh().recover(),
      rebind: () => api().rebindCsrf(),
      publish: (account) => {
        setAuthenticated(account);
      },
      project: handleSavedPlaceCourseAuth,
      fetch: (input, init) => globalThis.fetch(input, init),
      origin: () => window.location.origin,
      now: () => Date.now(),
      randomUuid: () => globalThis.crypto.randomUUID(),
    });
    communicationAuthorityRef.current = authority;
    return authority;
  }, [
    api,
    currentAuthenticatedPrincipalEpoch,
    handleSavedPlaceCourseAuth,
    refresh,
    setAuthenticated,
  ]);

  const communication = useMemo<WebCommunicationPort>(
    () => ({
      currentOwner: () => communicationAuthorityRef.current?.currentOwner() ?? null,
      checkOwner: (owner) => communicationAuthority().checkOwner(owner),
      prepare: () =>
        state.kind !== 'authenticated' ||
        state.account.policyAcceptanceRequired ||
        pendingLoginTutorial ||
        actionInFlightRef.current
          ? Promise.resolve(null)
          : communicationAuthority().prepare(),
      registerCleanup: (owner, cleanup) => communicationAuthority().registerCleanup(owner, cleanup),
      createKey: (owner) => communicationAuthority().createKey(owner),
      request: (request, signal, owner) => communicationAuthority().request(request, signal, owner),
    }),
    [communicationAuthority, pendingLoginTutorial, state],
  );

  const courseRequester = useCallback(() => {
    courseRequesterRef.current ??= createBrowserCourseScheduleRequester({
      currentOwner: currentAuthenticatedPrincipalEpoch,
      recoverSession: () => {
        const owner = currentAuthenticatedPrincipalEpoch();
        return owner === null
          ? Promise.resolve(false)
          : recoverSavedPlaceLibraryAuth('refresh', owner);
      },
      rebindCsrf: async () => {
        const owner = currentAuthenticatedPrincipalEpoch();
        if (owner === null) throw new Error('Principal is closed');
        await api().rebindCsrf();
        if (currentAuthenticatedPrincipalEpoch() !== owner) throw new Error('Principal changed');
      },
    });
    return courseRequesterRef.current;
  }, [api, currentAuthenticatedPrincipalEpoch, recoverSavedPlaceLibraryAuth]);

  const requestSavedPlaceCourse = useCallback(
    async <K extends WebCourseReadKind>(
      request: WebCourseReadRequest<K>,
      signal: AbortSignal,
    ): Promise<WebCourseRequestResult<WebCourseReadValues[K]>> => {
      const owner = currentAuthenticatedPrincipalEpoch();
      if (owner === null)
        return { kind: 'transport', reason: 'unavailable', outcomeUnknown: false };
      const result = await courseRequester().read(request, signal);
      if (signal.aborted || currentAuthenticatedPrincipalEpoch() !== owner)
        return { kind: 'transport', reason: 'aborted', outcomeUnknown: false };
      if (result.kind === 'auth') handleSavedPlaceCourseAuth(result.problem);
      return result;
    },
    [courseRequester, currentAuthenticatedPrincipalEpoch, handleSavedPlaceCourseAuth],
  );

  const mutateSavedPlaceCourse = useCallback(
    async (
      snapshot: WebCourseMutationSnapshot,
      signal: AbortSignal,
      onDispatched?: () => void,
    ): Promise<WebCourseMutationResult> => {
      const owner = currentAuthenticatedPrincipalEpoch();
      if (owner === null)
        return { kind: 'transport', reason: 'unavailable', outcomeUnknown: false };
      const result = await courseRequester().mutate(snapshot, signal, onDispatched);
      if (signal.aborted || currentAuthenticatedPrincipalEpoch() !== owner)
        return { kind: 'transport', reason: 'aborted', outcomeUnknown: false };
      if (result.kind === 'auth') handleSavedPlaceCourseAuth(result.problem);
      return result;
    },
    [courseRequester, currentAuthenticatedPrincipalEpoch, handleSavedPlaceCourseAuth],
  );

  const createCourseMutationKey = useCallback(async () => {
    if (currentAuthenticatedPrincipalEpoch() === null) throw new Error('Principal is closed');
    return globalThis.crypto.randomUUID();
  }, [currentAuthenticatedPrincipalEpoch]);

  const requestSavedPlaceImages = useCallback(
    async (cardIds: readonly string[], signal: AbortSignal): Promise<PlaceImagesReadResult> => {
      const config = placeImagesDisplayConfig(
        process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED,
        process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN,
      );
      const epoch = principalActiveRef.current ? principalEpochRef.current : null;
      if (!config.enabled || config.origin === null || epoch === null || signal.aborted)
        return { kind: 'unavailable' };
      const current = (requestSignal: AbortSignal) =>
        !requestSignal.aborted &&
        !signal.aborted &&
        principalActiveRef.current &&
        principalEpochRef.current === epoch;
      const requester = new WebPlaceImagesRequester({
        fetch: globalThis.fetch.bind(globalThis),
        origin: () => window.location.origin,
        cookieHeader: () => document.cookie,
        recoverSession: async (requestSignal) => {
          if (!current(requestSignal)) throw new Error('Image principal ended');
          const account = await refresh().recover();
          if (!current(requestSignal)) throw new Error('Image principal ended');
          setAuthenticated(account);
        },
        rebindCsrf: async (requestSignal) => {
          if (!current(requestSignal)) throw new Error('Image principal ended');
          await api().rebindCsrf();
          if (!current(requestSignal)) throw new Error('Image principal ended');
        },
      });
      const result = await requester.request(cardIds, config.origin, signal);
      if (!current(signal)) return { kind: 'unavailable' };
      if (result.kind !== 'auth-problem') return result;
      const action = projectAuthProblemAction(result.problem.code, 'web');
      if (action.cleanup === 'web-all-five-cookies') {
        discardLoginTutorialIntent();
        refresh().sessionEnded();
        endPrincipal();
        setState(
          result.problem.code === 'AUTH_ACCOUNT_DISABLED'
            ? terminal('account-disabled')
            : { kind: 'anonymous', reason: 'ready' },
        );
      } else if (action.next === 'show-policy-consent') {
        const policy = bootstrapRef.current?.policy ?? null;
        setState((currentState) =>
          currentState.kind === 'authenticated' && policy !== null
            ? {
                kind: 'authenticated',
                account: { ...currentState.account, policyAcceptanceRequired: true },
                policy,
                policyPresentation: 'required',
              }
            : terminal('contract'),
        );
      }
      // Optional-photo availability must not replace the authenticated information screen.
      return { kind: 'unavailable' };
    },
    [api, discardLoginTutorialIntent, endPrincipal, refresh, setAuthenticated],
  );

  const requestSavedPlaceWalkingRoute = useCallback(
    async (
      cardId: string,
      origin: SavedPlaceWalkingRoutePosition,
      signal?: AbortSignal,
    ): Promise<AuthenticatedSavedPlaceWalkingRouteRequestResult> => {
      const expectedPrincipalEpoch = principalActiveRef.current ? principalEpochRef.current : null;
      if (expectedPrincipalEpoch === null) return { kind: 'auth-handoff' };
      const principalIsCurrent = () =>
        signal?.aborted !== true &&
        principalActiveRef.current &&
        principalEpochRef.current === expectedPrincipalEpoch;
      const requester = createBrowserSavedPlaceWalkingRouteRequester(
        async () => {
          await recoverSavedPlaceWalkingRoutePrincipal(
            principalIsCurrent,
            () => refresh().recover(),
            (account) => {
              setAuthenticated(account);
            },
          );
        },
        async () => {
          if (!principalIsCurrent()) throw new SavedPlaceWalkingRouteRequestAborted();
          await api().rebindCsrf();
          if (!principalIsCurrent()) throw new SavedPlaceWalkingRouteRequestAborted();
        },
      );
      const result = await requester.request(cardId, origin, signal);
      if (!principalIsCurrent()) return { kind: 'auth-handoff' };
      if (result.kind !== 'auth-problem') return result;

      const action = projectAuthProblemAction(result.problem.code, 'web');
      if (action.cleanup === 'web-all-five-cookies') {
        discardLoginTutorialIntent();
        refresh().sessionEnded();
        endPrincipal();
        setState(
          result.problem.code === 'AUTH_ACCOUNT_DISABLED'
            ? terminal('account-disabled')
            : { kind: 'anonymous', reason: 'ready' },
        );
      } else if (action.next === 'show-policy-consent') {
        const policy = bootstrapRef.current?.policy ?? null;
        setState((current) =>
          current.kind === 'authenticated' && policy !== null
            ? {
                kind: 'authenticated',
                account: { ...current.account, policyAcceptanceRequired: true },
                policy,
                policyPresentation: 'required',
              }
            : terminal('contract'),
        );
      } else {
        setState(authenticatedFailureState(new AuthApiFailure('problem', result.problem)));
      }
      return { kind: 'auth-handoff' };
    },
    [
      api,
      authenticatedFailureState,
      discardLoginTutorialIntent,
      endPrincipal,
      refresh,
      setAuthenticated,
    ],
  );

  const prepareWithdrawalConfirmationOnce =
    useCallback(async (): Promise<AuthenticatedAuthState | null> => {
      if (!beginAction()) return null;
      try {
        if (state.kind !== 'authenticated') return null;
        const lease = accountManagementLeaseRef.current;
        const pathname = window.location.pathname;
        endPrincipal(true);
        const generation = activationGenerationRef.current;
        const closedPrincipalEpoch = principalEpochRef.current;
        const surface = activatedSurfaceRef.current;
        const isActive = () =>
          surface !== null &&
          activatedSurfaceRef.current === surface &&
          activationGenerationRef.current === generation &&
          principalEpochRef.current === closedPrincipalEpoch;
        const ownsConfirmation = () =>
          accountManagementLeaseRef.current === lease && window.location.pathname === pathname;
        setState(BOOTSTRAPPING);
        try {
          // The public account projection intentionally has no principal ID.
          // Bracket a fresh /me with the session-bound CSRF cookie. If refresh
          // rotates that cookie, one second bracket binds the successor session.
          // A concurrent login rotation can never pair its CSRF with an older
          // account projection because unequal snapshots are discarded.
          let csrfRebindUsed = false;
          for (let attempt = 0; attempt < 2;) {
            let csrf: string;
            try {
              csrf = api().csrfSnapshot();
            } catch (failure) {
              if (!(failure instanceof AuthCsrfCookieFailure) || csrfRebindUsed) throw failure;
              csrfRebindUsed = true;
              await api().rebindCsrf();
              if (!isActive()) return null;
              continue;
            }
            attempt += 1;
            const account = await sessionMutation(() => api().me(), isActive);
            if (!isActive()) return null;
            if (api().csrfSnapshot() !== csrf) continue;
            const authenticatedState = setAuthenticated(account);
            if (authenticatedState === null || !ownsConfirmation()) return null;
            withdrawalSessionBindingRef.current = {
              authenticatedState,
              csrf,
              accountManagementLease: lease,
              pathname,
            };
            return authenticatedState;
          }
          throw new AuthCsrfCookieFailure();
        } catch (failure) {
          if (!isActive()) return null;
          setState(
            failure instanceof AuthCsrfCookieFailure
              ? terminal('security')
              : authenticatedFailureState(failure),
          );
          return null;
        }
      } finally {
        finishAction();
      }
    }, [
      api,
      authenticatedFailureState,
      beginAction,
      endPrincipal,
      finishAction,
      sessionMutation,
      setAuthenticated,
      state.kind,
    ]);

  const prepareWithdrawalConfirmation = useCallback((): Promise<AuthenticatedAuthState | null> => {
    const pending = withdrawalPreparationInFlightRef.current;
    if (pending !== null) return pending;
    const preparation = prepareWithdrawalConfirmationOnce();
    withdrawalPreparationInFlightRef.current = preparation;
    const finishPreparation = () => {
      if (withdrawalPreparationInFlightRef.current === preparation) {
        withdrawalPreparationInFlightRef.current = null;
      }
    };
    void preparation.then(finishPreparation, finishPreparation);
    return preparation;
  }, [prepareWithdrawalConfirmationOnce]);

  const submitPolicy = useCallback(
    () =>
      runAction(async () => {
        if (
          state.kind !== 'policy-required' &&
          !(
            state.kind === 'authenticated' &&
            state.account.policyAcceptanceRequired &&
            state.policy
          )
        ) {
          return;
        }
        const selectedPolicy =
          state.kind === 'policy-required'
            ? state.policy
            : state.kind === 'authenticated' && state.account.policyAcceptanceRequired
              ? state.policy
              : null;
        if (selectedPolicy === null) return;
        const acceptance = policyAcceptance(selectedPolicy);
        if (state.kind === 'policy-required') {
          setState(BOOTSTRAPPING);
          try {
            setAuthenticated(await continuationMutation(() => api().completeSignup(acceptance)));
            projectSignupContinuationClosedAction('completed', 'web');
          } catch (failure) {
            if (isOutcomeUnknownTransportFailure(failure)) {
              await resolveUnknownSignupCompletion(acceptance);
            } else {
              await handleSignupFailure(failure, {
                operation: 'finalize',
              });
            }
          }
          return;
        }

        setState(BOOTSTRAPPING);
        try {
          await sessionMutation(() => api().acceptPolicy(acceptance));
          await recoverSession();
        } catch (failure) {
          if (isAuthProblem(failure, 'AUTH_POLICY_VERSION_STALE')) {
            try {
              const current = await api().bootstrap();
              bootstrapRef.current = current;
              if (current.enabled && current.policy !== null) {
                setState({
                  kind: 'authenticated',
                  account: state.account,
                  policy: current.policy,
                  policyPresentation: 'stale',
                });
                return;
              }
            } catch {
              // The original typed failure is the safe state authority.
            }
          }
          setState(authenticatedFailureState(failure));
        }
      }),
    [
      api,
      continuationMutation,
      authenticatedFailureState,
      handleSignupFailure,
      recoverSession,
      resolveUnknownSignupCompletion,
      runAction,
      sessionMutation,
      setAuthenticated,
      state,
    ],
  );

  const cancelSignup = useCallback(
    () =>
      runAction(async () => {
        if (state.kind !== 'policy-required') return;
        discardLoginTutorialIntent();
        setState(BOOTSTRAPPING);
        const budget: ContinuationMutationBudget = {
          csrfBootstrapUsed: false,
          operationTransportUnknown: false,
        };
        try {
          await continuationMutation(() => api().cancelSignup(), ALWAYS_ACTIVE, budget);
          projectSignupContinuationClosedAction('cancelled', 'web');
          await recoverSession({ kind: 'anonymous', reason: 'cancelled' });
        } catch (failure) {
          if (isOutcomeUnknownTransportFailure(failure) && budget.operationTransportUnknown) {
            // A lost cancel response is the only case that permits one bounded
            // same-cookie/context retry. The shared CSRF bootstrap budget is
            // not reset for that second request.
            try {
              budget.operationTransportUnknown = false;
              await continuationMutation(() => api().cancelSignup(), ALWAYS_ACTIVE, budget);
              projectSignupContinuationClosedAction('cancelled', 'web');
              await recoverSession({ kind: 'anonymous', reason: 'cancelled' });
              return;
            } catch (retryFailure) {
              failure = retryFailure;
            }
          }
          if (
            !(await handleSignupFailure(failure, {
              operation: 'cancel',
            }))
          ) {
            setState(csrfAwareFailureState(failure));
          }
        }
      }),
    [
      api,
      continuationMutation,
      discardLoginTutorialIntent,
      handleSignupFailure,
      recoverSession,
      runAction,
      state,
    ],
  );

  const logout = useCallback(
    (scope: WebLogoutScope) =>
      runAction(async () => {
        if (state.kind !== 'authenticated') return;
        discardLoginTutorialIntent();
        endPrincipal();
        const result = await runWebLogout(
          {
            logout: (selectedScope) => sessionMutation(() => api().logout(selectedScope)),
            me: () => api().me(),
            recover: () => refresh().recover(),
            onPhase: (phase) => setState({ kind: 'logging-out', scope, phase, retryAt: null }),
          },
          scope,
          'initial',
        );
        if (result.kind === 'signed-out') {
          projectAuthLogoutAction('web');
          refresh().sessionEnded();
          setState({ kind: 'anonymous', reason: 'signed-out' });
          return;
        }
        const failureState = authenticatedFailureState(result.failure);
        setState(
          failureState.kind === 'retryable-error'
            ? {
                kind: 'logging-out',
                scope,
                phase: 'error',
                retryAt: failureState.retryAt,
              }
            : failureState,
        );
      }),
    [
      api,
      authenticatedFailureState,
      discardLoginTutorialIntent,
      endPrincipal,
      refresh,
      runAction,
      sessionMutation,
      state.kind,
    ],
  );

  const retryLogout = useCallback(
    () =>
      runAction(async () => {
        if (state.kind !== 'logging-out' || state.phase !== 'error') return;
        if (state.retryAt !== null && Date.now() < state.retryAt) return;
        const scope = state.scope;
        const result = await runWebLogout(
          {
            logout: (selectedScope) => sessionMutation(() => api().logout(selectedScope)),
            me: () => api().me(),
            recover: () => refresh().recover(),
            onPhase: (phase) => setState({ kind: 'logging-out', scope, phase, retryAt: null }),
          },
          scope,
          'retry',
        );
        if (result.kind === 'signed-out') {
          projectAuthLogoutAction('web');
          refresh().sessionEnded();
          setState({ kind: 'anonymous', reason: 'signed-out' });
          return;
        }
        const failureState = authenticatedFailureState(result.failure);
        setState(
          failureState.kind === 'retryable-error'
            ? {
                kind: 'logging-out',
                scope,
                phase: 'error',
                retryAt: failureState.retryAt,
              }
            : failureState,
        );
      }),
    [api, authenticatedFailureState, refresh, runAction, sessionMutation, state],
  );

  const withdraw = useCallback(
    () =>
      runAction(async () => {
        if (state.kind !== 'authenticated') return;
        const binding = withdrawalSessionBindingRef.current;
        const lease = accountManagementLeaseRef.current;
        endPrincipal();
        if (
          binding === null ||
          binding.authenticatedState !== state ||
          binding.accountManagementLease !== lease ||
          binding.pathname !== window.location.pathname
        ) {
          setState(terminal('security'));
          return;
        }
        setState({ kind: 'withdrawing' });
        try {
          const result = await sessionMutation(() => api().withdraw(binding.csrf));
          refresh().sessionEnded();
          setState(
            result === 204
              ? { kind: 'anonymous', reason: 'account-deleted' }
              : { kind: result.state },
          );
        } catch (failure) {
          setState(
            failure instanceof AuthCsrfCookieFailure
              ? terminal('security')
              : authenticatedFailureState(failure),
          );
        }
      }),
    [api, authenticatedFailureState, endPrincipal, refresh, runAction, sessionMutation, state],
  );

  const retry = useCallback(async () => {
    if (state.kind === 'retryable-error' && state.retryAt !== null && Date.now() < state.retryAt) {
      return;
    }
    if (state.kind === 'retryable-error' && state.reason === 'callback') {
      if (callbackRetryRef.current) return;
      callbackRetryRef.current = true;
      await login();
      return;
    }
    await runAction(() => startBoot());
  }, [login, runAction, startBoot, state]);

  const consumeLoginTutorial = useCallback(() => setPendingLoginTutorial(false), []);

  const value = useMemo<AuthContextValue>(
    () => ({
      state,
      communication,
      principalEpoch,
      pendingLoginTutorial,
      accountManagementLease,
      openAccountManagement,
      closeAccountManagement,
      consumeLoginTutorial,
      currentPrincipalEpoch,
      currentAuthenticatedPrincipalEpoch,
      activate,
      login,
      submitPolicy,
      cancelSignup,
      logout,
      retryLogout,
      prepareWithdrawalConfirmation,
      withdraw,
      retry,
      reloadSavedPlaceSession,
      registerPrivatePrincipalCleanup,
      handleSavedPlaceLibraryAuthProjection,
      recoverSavedPlaceLibraryAuth,
      savePlaceCards,
      requestSavedPlaceImages,
      requestSavedPlaceWalkingRoute,
      requestSavedPlaceCourse,
      mutateSavedPlaceCourse,
      createCourseMutationKey,
      handleSavedPlaceCourseAuth,
    }),
    [
      communication,
      activate,
      accountManagementLease,
      openAccountManagement,
      closeAccountManagement,
      cancelSignup,
      currentPrincipalEpoch,
      currentAuthenticatedPrincipalEpoch,
      consumeLoginTutorial,
      login,
      logout,
      retryLogout,
      pendingLoginTutorial,
      prepareWithdrawalConfirmation,
      principalEpoch,
      retry,
      reloadSavedPlaceSession,
      registerPrivatePrincipalCleanup,
      handleSavedPlaceLibraryAuthProjection,
      recoverSavedPlaceLibraryAuth,
      savePlaceCards,
      requestSavedPlaceImages,
      requestSavedPlaceWalkingRoute,
      requestSavedPlaceCourse,
      mutateSavedPlaceCourse,
      createCourseMutationKey,
      handleSavedPlaceCourseAuth,
      state,
      submitPolicy,
      withdraw,
    ],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (context === null) throw new Error('AuthProvider is required');
  return context;
}

/** Optional capability consumers remain inert without an Auth provider. */
export function useOptionalAuthForPlaceImages() {
  return useContext(AuthContext);
}
