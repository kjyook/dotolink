import type { NativeRetentionNotificationRequester } from './retention-notification-request';
import { parseDayRecommendationRequest, type DayRecommendationRequest } from '@pinpop/shared/day-itinerary';
import type { NativeExtractionSelection as AnyExtractionJobSelection } from '../extraction-jobs/extraction-job-request';
import type { NativeDayRecommendationResult } from './recommendation-request/request';
import type { NativeDayMutationSnapshot } from './course-schedule-request/request';
import {createSupportIdempotencyKey} from '@pinpop/shared/support';
import {NativeSupportRequester,type NativeCommunicationRequest,type NativeCommunicationResponse} from './support-request';
import {NativeSharedEnrichmentClient} from './shared-enrichment-client';
import type {NativeSharedEnrichmentRequester, SharedRequestResult} from './shared-enrichment-request';
import type {SharedEnrichmentResponse, SharedRefreshReceipt} from '@pinpop/shared';
import {NaverDirectVisibility, type NaverPublication, type NativePlaceImagesReadResult} from './naver-direct-visibility';
import type {NaverDirectSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import type {PlaceImagesWireResult} from './place-images-request';
import {NEUTRAL_PLACE_CONTRACT} from '@pinpop/shared';
import type {ClientMapSearchResponse, ClientMapSaveRequest, ClientMapSaveResponse} from '@pinpop/shared';
import type {ClientSavedPlaceDetailInput} from '@pinpop/shared/saved-place-card-detail-client';
import type {ClientLibraryResponse, ClientLibraryProblem, ClientRecentVisitsResponse} from '@pinpop/shared';
import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientExtractionJobList as ExtractionJobList, CompletionClientNotificationList as ExtractionNotificationList, CompletionClientNotificationResolution as ExtractionNotificationResolution, CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
import type { PlaceImagesReadResult } from '@pinpop/shared/place-images';
import type { NativePlaceImagesRequester } from './place-images-request';
import type { NativeKakaoAuthenticationPort, NativeKakaoAuthenticationOperation } from './kakao-authentication';
import type { NativeAppleAuthenticationPort } from './apple-authentication';
import { NativeMapSearchVisitRequester, type MapVisitResult } from './map-search-visit-request';
import type { MapPlaceSearchResponse } from '@pinpop/shared/map-place-search';
import type { MapPlaceSaveRequest, MapPlaceSaveResponse } from '@pinpop/shared/map-place-save';
import { NativeNaverBookmarkImportRequester, type NativeNaverImportResponse, type NativeNaverImportWireResponse } from './naver-bookmark-import-request';
import { NativeEnrichmentIntentRequester } from './enrichment-intent-request';
import { NativeEnrichmentIntentClient } from './enrichment-intent-client';
import type { NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';
import type { naverBookmarkImportContract } from '@pinpop/shared';
import type { NativeImportHandoffPort, NativeImportHandoffResult } from './import-owner-binding-store';
import type {
  SavedPlaceLocationVisitRequest,
  SavedPlaceLocationVisitResponse,
  SavedPlaceVisitStateV2Response,
} from '@pinpop/shared/saved-place-visit-v2';
import type { SavedPlaceMapPreviewRequest } from '@pinpop/shared/saved-place-map-preview';
import type { SavedPlaceWalkingRoutePosition } from '@pinpop/shared/saved-place-walking-route';
import type { AuthProblem } from '@pinpop/shared/auth';
import type {
  NativeMyHomeRequester,
  NativeMyHomeRequest,
  NativeMyHomeResponse,
  PrivateJsonResponse,
} from './my-home-request';
import type { NativeCommunityRequester, NativeCommunityRequest, NativeCommunityResponse } from './community-request';
import type { NativePetRequester, NativePetRequest, NativePetResponse } from './pet-request';

/** Access problems an older server returns for every `/api/v1/community/**` route it does not know. */
const COMMUNITY_ROUTE_DENIALS: ReadonlySet<string> = new Set(['AUTH_ACCESS_MISSING', 'AUTH_FORBIDDEN']);
import type {
  AuthenticatedNativeSavedPlaceVisitRecordRequester,
  SavedPlaceVisitRecordRequestResult,
} from './saved-place-visit-record-request';
import type {
  AuthenticatedNativeSavedPlaceMapPreviewRequester,
  SavedPlaceMapPreviewRequestResult,
} from './saved-place-map-preview-request';
import type {
  AuthenticatedNativeSavedPlaceWalkingRouteRequester,
  AuthenticatedNativeSavedPlaceWalkingRouteResult,
} from './saved-place-walking-route-request';
import type {
  AuthenticatedNativeSavedPlaceFavoriteRequester,
  SavedPlaceLibraryRequestResult,
} from './saved-place-library-ux-request/request';
import type {
  AuthenticatedNativeSavedPlaceVisitStateRequester,
  SavedPlaceVisitStateRequestResult,
} from './saved-place-visit-state-request';
import {
  projectAccountDeletionPendingAction,
  projectAccountDeletionAction,
  projectAuthAccountDisabledAction,
  projectAuthInternalRetryableAction,
  projectAuthLogoutAction,
  projectAuthProblemAction,
  projectAuthTransportFailureAction,
  type AuthBootstrap,
  type AuthCleanupScope,
  type AuthProblemCode,
  type AuthPolicyAcceptance,
  type AuthPolicyMetadata,
  type AuthReturnTarget,
  type AuthenticatedAccount,
  type NativeSessionTokens,
  type SavedPlaceCardSaveRequest,
} from '@pinpop/shared';
import type { AnySavedPlaceCardDetailInput } from '@pinpop/shared/saved-place-card-query';
import {
  projectSavedPlaceLibraryAuthAction,
  type SavedPlaceLibraryAuthProjection,
  type SavedPlaceLibraryFailure,
} from '@pinpop/shared/saved-place-card-library-list-client';
import {isSavedPlaceLibraryVenueFilter} from '@pinpop/shared/saved-place-library-ux';
import type {
  SavedPlaceLibraryFavoriteResponse,
  SavedPlaceLibraryKeywordsResponse,
  SavedPlaceLibraryArchiveQueryInput,
  SavedPlaceLibraryRemovalResponse,
} from '@pinpop/shared/saved-place-library-ux';
import type {
  SavedPlaceVisitProblem,
  SavedPlaceVisitStateResponse,
} from '@pinpop/shared/saved-place-visit';
import type { NativeNotificationDevice, NativeShareIngestionGrant } from '@pinpop/shared/extraction-job';

import {
  NativeAuthApiFailure,
  isNativeAuthProblem,
  isOutcomeUnknownNativeAuthFailure,
  type NativeAuthApi,
} from './auth-api';
import {
  createNativeRefreshRequestId,
  createNativeIdempotencyKey,
  createNativeTicketBinding,
  encodeBase64Url,
  type NativeAuthCryptoPort,
} from './auth-crypto';
import {
  createNativePolicyLinks,
  formatCanonicalInstant,
  isNativeSignupExpired,
  NativeAuthUrlViolation,
  parseCanonicalInstantEpochNanoseconds,
  parseNativeAuthLink,
  validateKakaoAuthorizationUrl,
  type NativeAuthLink,
  type NativePolicyLinks,
} from './auth-url';
import {
  AuthenticatedNativeSavedPlaceCardRequestAborted,
  type AuthenticatedNativeSavedPlaceCardRequester,
  type AuthenticatedNativeSavedPlaceCardRequestResult,
} from './authenticated-resource-request';
import {
  NativeSavedPlaceCardDetailRequestAborted,
  type AuthenticatedNativeSavedPlaceCardDetailRequester,
} from './saved-place-card-detail-request';
import {
  NativeSavedPlaceLibraryRequestAborted,
  type AuthenticatedNativeSavedPlaceLibraryRequester,
  type NativePrivateRequestResult,
} from './saved-place-library-list-request';
import {
  NativeAuthVaultFailure,
  type NativeAuthHandoffSelection,
  type NativeAuthRefreshSelection,
  type NativeAuthVault,
  type NativeAuthVaultHandoff,
  type NativeAuthVaultRecord,
  type NativeAuthVaultSessionSelection,
} from './auth-vault';
import type {
  ExtractionJobRequestResult,
  ExtractionHistoryQuery,
  ExtractionHistoryRead,
  NativeExtractionJobRequester,
} from '../extraction-jobs/extraction-job-request';

export interface NativeAuthBrowserPort {
  openAuthorization(
    url: string,
    presentation?: number,
  ): Promise<'opened' | 'cancelled' | 'returned' | { readonly kind: 'callback'; readonly url: string }>;
  dismissAuthorization?(presentation: number): Promise<void>;
  openPolicy(url: string): Promise<void>;
}

export interface NativeAuthPolicyView extends AuthPolicyMetadata, NativePolicyLinks {}

export type NativeAuthPresentationGeneration = number;

export type NativeAuthReturnEvent = Readonly<{
  target: AuthReturnTarget;
  presentationGeneration: NativeAuthPresentationGeneration | null;
}>;

export type NativeAuthRetryReason =
  | 'bootstrap'
  | 'browser'
  | 'kakao-capability'
  | 'kakao-busy'
  | 'kakao-login'
  | 'kakao-result-unknown'
  | 'link'
  | 'membership-ticket'
  | 'signup-policy'
  | 'signup-completion'
  | 'refresh'
  | 'session-confirmation'
  | 'account'
  | 'withdrawal-revalidation'
  | 'withdrawal-result-unknown';

export type NativeAuthTerminalReason =
  'account-unavailable' | 'contract' | 'forbidden' | 'ticket-terminal' | 'signup-terminal';

interface NativeKakaoLoginAttempt {
  readonly epoch: number;
  readonly presentation: NativeAuthPresentationGeneration | null;
  lineage: number | null;
  presentationOwned: boolean;
  operation: NativeKakaoAuthenticationOperation | null;
  selected: NativeAuthHandoffSelection | null;
  storage: Promise<void>;
}

export type NativeAuthState =
  | { readonly phase: 'bootstrapping' }
  | {
      readonly phase: 'anonymous';
      readonly notice:
        | 'none'
        | 'cancelled'
        | 'expired'
        | 'signed-out'
        | 'deleted'
        | 'apple-revoked'
        | 'apple-revoked-storage'
        | 'apple-withdrawal-result-unknown'
        | 'deleted-provider-action-required';
    }
  | { readonly phase: 'waiting-for-link' }
  | { readonly phase: 'login-recovery'; readonly returnTarget: AuthReturnTarget }
  | { readonly phase: 'opening-browser'; readonly kakaoAttempt?: number }
  | { readonly phase: 'exchanging-ticket' }
  | {
      readonly phase: 'signup-policy-required';
      readonly canComplete?: boolean;
      readonly policy: NativeAuthPolicyView;
      readonly expiresAt: string;
    }
  | { readonly phase: 'completing-signup' }
  | {
      readonly phase: 'authenticated';
      readonly policyAcceptanceRequired: false;
    }
  | {
      readonly phase: 'policy-required';
      readonly policy: NativeAuthPolicyView;
    }
  | { readonly phase: 'refreshing' }
  | { readonly phase: 'confirming-session' }
  | { readonly phase: 'logging-out'; readonly scope: 'current' | 'all' }
  | { readonly phase: 'preparing-withdrawal' }
  | { readonly phase: 'withdrawal-confirmation' }
  | { readonly phase: 'withdrawing' }
  | { readonly phase: 'deletion-pending'; readonly provider?: 'apple' }
  | {
      readonly phase: 'storage-unavailable';
      readonly retryAction?: 'apple-login';
      readonly canRetry: boolean;
      readonly canClearLocal: boolean;
    }
  | {
      readonly phase: 'retryable-error';
      readonly retryAction?: 'apple-login';
      readonly reason: NativeAuthRetryReason;
      readonly canRetry: boolean;
      readonly retryAt: number | null;
    }
  | { readonly phase: 'terminal-error'; readonly reason: NativeAuthTerminalReason };

export type NativeAuthResidualRecovery =
  | { readonly phase: 'residual-session-warning'; readonly canRetryCleanup: true }
  | { readonly phase: 'residual-storage-cleanup'; readonly canRetryCleanup: true };

interface MemorySession {
  readonly accessToken: string;
  readonly refreshToken: string;
  readonly accessExpiresAt: number;
  readonly refreshIdleExpiresAt: number;
  readonly sessionAbsoluteExpiresAt: number;
}

type NativeAuthReturnBinding = NativeAuthReturnEvent;

interface NativeAuthDeferredReturn extends NativeAuthReturnBinding {
  readonly ownerAccessToken: string;
}

export interface WithdrawalConfirmation {
  readonly kind: 'native-withdrawal-confirmation';
}

interface WithdrawalSnapshot {
  readonly provider: 'kakao' | 'apple';
  readonly handoffEpoch: number;
  readonly accessToken: string;
  readonly epoch: number;
  readonly publicationEpoch: number;
  readonly principalEpoch: number;
  readonly vault: NativeAuthVaultSessionSelection;
}

interface NativeAuthSessionBinding {
  readonly accessToken: string;
  readonly epoch: number;
  readonly publicationEpoch: number;
  readonly vault: NativeAuthVaultSessionSelection;
}

interface NativeAuthHandoffBinding {
  readonly selection: NativeAuthHandoffSelection;
  readonly epoch: number;
}

type NativeAuthPolicyBinding =
  | { readonly kind: 'handoff'; readonly binding: NativeAuthHandoffBinding }
  | { readonly kind: 'session'; readonly binding: NativeAuthSessionBinding };

type NativeAuthRefreshOutcome = (
  | { readonly kind: 'success'; readonly binding: NativeAuthSessionBinding }
  | {
      readonly kind: 'deletion-pending';
      readonly cleanup: NativeAuthRefreshCleanupBinding;
      readonly failure?: unknown;
    }
  | {
      readonly kind: 'signed-out';
      readonly cleanupEpoch: number;
      readonly failure?: unknown;
      readonly terminalRemediation?: 'restart-login';
    }
  | { readonly kind: 'blocked'; readonly failure?: unknown }
  | { readonly kind: 'stale' }
) & { readonly publicationSkipped?: boolean };

interface NativeAuthRefreshCleanupBinding {
  readonly vault: NativeAuthVaultSessionSelection;
  readonly sessionEpoch: number;
}

type NativeAuthAccountLoadOutcome = 'completed' | 'deletion-pending' | 'stale';

type NativeAuthResidualSelection =
  | { readonly kind: 'handoff'; readonly selection: NativeAuthHandoffSelection }
  | { readonly kind: 'refresh'; readonly selection: NativeAuthRefreshSelection };

interface NativeAuthResidualOperation {
  readonly accessToken: string;
  readonly selection: NativeAuthResidualSelection | null;
  revokePending: boolean;
  localCleanupPending: boolean;
}

export type NativeLogoutResult =
  | { readonly outcome: 'completed'; readonly scope: 'current' | 'all' }
  | { readonly outcome: 'failed'; readonly scope: 'current' | 'all' }
  | {
      readonly outcome: 'not-accepted';
      readonly reason: 'scope-frozen';
      readonly requestedScope: 'all';
      readonly frozenScope: 'current';
    };

export type NativeSavedPlaceSessionStepResult = 'completed' | 'not-started' | 'failed';

export type NativeSavedPlacePrivateRequestResult<T, P = ClientLibraryProblem> =
  | Readonly<{ kind: 'success'; value: T; publication?: NaverPublication }>
  | Readonly<{ kind: 'problem'; problem: P }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean; reason?: 'network' | 'timeout' }>
  | Readonly<{ kind: 'auth'; projection: SavedPlaceLibraryAuthProjection }>;

export type NativeSavedPlaceCardDetailRequestResult =
  | (Extract<Awaited<ReturnType<AuthenticatedNativeSavedPlaceCardDetailRequester['request']>>, {kind: 'tiktok-detail' | 'social-detail'}> & {readonly publication?: NaverPublication})
  | Readonly<{ kind: 'detail'; result: ClientSavedPlaceDetailInput; naverDirect?: NaverDirectSavedPlaceDetail; publication?: NaverPublication }>
  | Readonly<{
      kind: 'auth';
      code: AuthProblemCode;
      retryNotBeforeEpochMs: number | null;
      principalEpochAfterCleanup: number;
    }>
  | Readonly<{ kind: 'stale' }>;

declare const nativeSavedPlaceDetailRequestOwnerBrand: unique symbol;
export type NativeSavedPlaceDetailRequestOwner = Readonly<{
  [nativeSavedPlaceDetailRequestOwnerBrand]: true;
}>;

export interface NativeSavedPlaceDetailAuthCleanupMarker {
  readonly generation: number;
  readonly owner: NativeSavedPlaceDetailRequestOwner;
  readonly code: AuthProblemCode;
  readonly retryNotBeforeEpochMs: number | null;
  readonly previousPrincipalEpoch: number;
  readonly principalEpoch: number;
}

declare const nativeSavedPlaceForegroundLeaseBrand: unique symbol;
export type NativeSavedPlaceForegroundLease = Readonly<{
  [nativeSavedPlaceForegroundLeaseBrand]: true;
}>;

export type NativeSavedPlaceForegroundResult = Readonly<
  | { generation: number; outcome: 'SAME'; principalEpoch: number }
  | { generation: number; outcome: 'CHANGED' | 'UNAVAILABLE' }
>;

interface NativeLogoutOperation {
  requestedScope: 'current' | 'all';
  frozenScope: 'current' | 'all' | null;
  readonly initialAccessToken: string | null;
  readonly flight: Promise<NativeLogoutResult>;
}

interface PendingMembership {
  readonly provider?: 'apple';
  readonly ticket: string;
  readonly verifier: string;
  readonly returnTarget: AuthReturnTarget;
  readonly presentationGeneration: NativeAuthPresentationGeneration | null;
  readonly handoffEpoch: number;
}

import type {
  AuthenticatedNativeCourseScheduleRequester,
  NativeCourseReadKind,
  NativeCourseReadRequest,
  NativeCourseReadValues,
  NativeCourseRequestResult,
  NativeCourseMutationSnapshot,
  NativeCourseMutationResult,
} from './course-schedule-request';
import { AuthenticatedNativePreferenceRequester } from './recommendation-preference-request/request';
import { normalizeNativePreference, validNativePreference, type NativePreferenceRequest, type NativePreferenceResult } from './recommendation-preference-request/contract';
import type { AuthenticatedNativeRecommendationRequester } from './recommendation-request/request';
import { validateNativeRecommendationInput, type NativeRecommendationInput, type NativeRecommendationResult } from './recommendation-request/contract';

export interface NativeAuthRuntimeDependencies {
  readonly sharedEnrichmentRequester?: NativeSharedEnrichmentRequester;
  readonly naverDirectEnrichmentEnabled?: boolean;
  readonly placeProfile?: PlaceEffectiveProfile;
  readonly placeProducersEnabled?: boolean;
  readonly api: NativeAuthApi;
  readonly kakao?: NativeKakaoAuthenticationPort;
  readonly apple?: NativeAppleAuthenticationPort;
  readonly appleLoginEnabled?: boolean;
  readonly browser: NativeAuthBrowserPort;
  readonly crypto: NativeAuthCryptoPort;
  readonly callbackUri: string;
  readonly now: () => number;
  readonly courseScheduleRequester?: AuthenticatedNativeCourseScheduleRequester;
  readonly preferenceRequester?: AuthenticatedNativePreferenceRequester;
  readonly recommendationRequester?: AuthenticatedNativeRecommendationRequester;
  readonly savedPlaceMapRequester?: AuthenticatedNativeSavedPlaceMapPreviewRequester;
  readonly placeImagesRequester?: NativePlaceImagesRequester;
  readonly savedPlaceWalkingRouteRequester?: AuthenticatedNativeSavedPlaceWalkingRouteRequester;
  readonly savedPlaceFavoriteRequester?: AuthenticatedNativeSavedPlaceFavoriteRequester;
  readonly savedPlaceVisitRequester?: AuthenticatedNativeSavedPlaceVisitStateRequester;
  readonly savedPlaceVisitRecordRequester?: AuthenticatedNativeSavedPlaceVisitRecordRequester;
  readonly mapSearchVisitRequester?: NativeMapSearchVisitRequester;
  readonly myHomeRequester?: NativeMyHomeRequester;
  readonly supportRequester?: NativeSupportRequester;
  readonly communityRequester?: NativeCommunityRequester;
  readonly petRequester?: NativePetRequester;
  readonly savedPlaceRequester: AuthenticatedNativeSavedPlaceCardRequester;
  readonly savedPlaceDetailRequester: AuthenticatedNativeSavedPlaceCardDetailRequester;
  readonly savedPlaceLibraryRequester?: AuthenticatedNativeSavedPlaceLibraryRequester;
  readonly extractionJobRequester?: NativeExtractionJobRequester;
  readonly retentionNotificationRequester?: NativeRetentionNotificationRequester;
  readonly vault: NativeAuthVault;
  readonly webOrigin: string;
}

type Listener = () => void;
type RetryOperation = () => Promise<void>;

const NATIVE_LOGIN_HANDOFF_LIFETIME_MS = 10 * 60 * 1_000;

class NativeAuthStateAlreadyPublished extends Error {}

class NativeAuthBoundFailure extends Error {
  constructor(
    readonly failure: unknown,
    readonly binding: NativeAuthSessionBinding,
    readonly terminalRemediation?: 'restart-login',
  ) {
    super('Native authenticated operation failed');
  }
}

function epochMilliseconds(value: string): number {
  const parsed = Date.parse(value);
  if (!Number.isFinite(parsed)) throw new NativeAuthApiFailure('contract');
  return parsed;
}

function memorySession(tokens: NativeSessionTokens): MemorySession {
  return {
    accessToken: tokens.accessToken,
    refreshToken: tokens.refreshToken,
    accessExpiresAt: epochMilliseconds(tokens.accessExpiresAt),
    refreshIdleExpiresAt: epochMilliseconds(tokens.refreshIdleExpiresAt),
    sessionAbsoluteExpiresAt: epochMilliseconds(tokens.sessionAbsoluteExpiresAt),
  };
}

function handoffSelection(handoff: NativeAuthVaultHandoff): NativeAuthHandoffSelection {
  return {
    verifier: handoff.verifier,
    signupTicket: handoff.signup?.ticket ?? null,
  };
}

export function retainsNaverImportOwner(state: NativeAuthState): boolean {
  return state.phase === 'authenticated' || state.phase === 'refreshing' ||
    (state.phase === 'retryable-error' && state.reason === 'refresh');
}

export class NativeAuthRuntime {
  private naverImportRequester: NativeNaverBookmarkImportRequester | null = null;
  private enrichmentIntentRequester: NativeEnrichmentIntentRequester | null = null;
  enrichmentIntents: NativeEnrichmentIntentClient | undefined;
  private pendingNaverHandoff: { owner: string; result: NativeImportHandoffResult } | null = null;

  configureNaverImport(dependencies: NativePrivateRequestDependencies, handoff?: () => Promise<NativeImportHandoffPort>) {
    if (this.getPlaceProfile() !== 'NAVER_V1') return;
    this.naverImportRequester = new NativeNaverBookmarkImportRequester(dependencies);
    this.configureEnrichmentIntents(dependencies);
    if (handoff !== undefined) this.dependencies.vault.configureImportBinding({
      native: handoff,
      digest: async (selection) => {
        const digest = await this.dependencies.crypto.sha256(new TextEncoder().encode(selection));
        return Array.from(digest, (byte) => byte.toString(16).padStart(2, '0')).join('');
      },
      createId: () => createNativeIdempotencyKey(this.dependencies.crypto),
      now: this.dependencies.now,
    });
  }

  configureEnrichmentIntents(dependencies: NativePrivateRequestDependencies) {
    if (this.getPlaceProfile() !== 'NAVER_V1' || this.enrichmentIntents !== undefined) return;
    this.enrichmentIntentRequester = new NativeEnrichmentIntentRequester(dependencies);
    this.enrichmentIntents = new NativeEnrichmentIntentClient({
      owner: () => this.state.phase === 'authenticated' || this.state.phase === 'refreshing'
        ? this.getSavedPlacePrincipalEpoch() : null,
      now: this.dependencies.now,
      createKey: () => this.createSavedPlaceLibraryIdempotencyKey(),
      query: (ids, signal) => this.queryEnrichmentIntents(ids, signal),
      retry: (id, generation, key, signal) => this.retryEnrichmentIntent(id, generation, key, signal),
      invalidate: (ids) => this.sharedEnrichment?.invalidate(ids),
    });
  }

  getNaverImportEnabled = () => this.naverImportRequester !== null;

  hasNaverImportHandoff() {
    return this.getNaverImportEnabled() ? this.dependencies.vault.hasImportHandoff() : Promise.resolve(false);
  }

  async consumeNaverImportHandoff(isEligible: () => boolean, present: (result: NativeImportHandoffResult) => boolean) {
    const owner = this.getPlaceProjectionContext();
    const stillOwner = () => this.getNaverImportEnabled() && this.session !== null &&
      retainsNaverImportOwner(this.state) &&
      this.getPlaceProjectionContext() === owner;
    const canPresent = () => this.principalBindingsActive && this.state.phase === 'authenticated' && isEligible();
    if (!stillOwner() || !canPresent()) return;
    const result = await this.dependencies.vault.consumeImportHandoff(stillOwner, canPresent);
    if (!stillOwner()) return;
    if (result !== null) this.pendingNaverHandoff = { owner, result };
    const pending = this.pendingNaverHandoff;
    if (pending?.owner !== owner || !canPresent()) return;
    const now = this.dependencies.now();
    const presentation = pending.result.kind === 'ready' &&
      (pending.result.createdAt > now || pending.result.expiresAt <= now)
      ? { kind: 'reshare' as const } : pending.result;
    if (present(presentation)) this.pendingNaverHandoff = null;
  }

  private async naverPrivate<T>(
    signal: AbortSignal,
    perform: (token: string) => Promise<NativeNaverImportWireResponse<T>>,
  ): Promise<NativeNaverImportResponse<T>> {
    const inactive = { kind: 'inactive' } as const;
    try {
      const result = await this.requestSavedPlacePrivate<NativeNaverImportResponse<T>>(
        signal,
        async (token) => {
          const response = await perform(token);
          if (response.kind !== 'problem') return response;
          const code = response.code === 'EPOCH_CHANGED' ? 'PLACE_DATA_EPOCH_CHANGED' : response.code;
          return { ...response, problem: { code } };
        },
        inactive, inactive,
      );
      return result.kind === 'auth' ? {
        kind: 'problem', status: result.problem.status, code: result.problem.code, retryAt: result.retryNotBeforeEpochMs,
      } : result;
    } catch {
      return { kind: 'invalid-response' };
    }
  }

  previewNaverImport(url: string, signal: AbortSignal) {
    return this.naverPrivate(signal, (token) => this.naverImportRequester?.preview(token, url, signal) ??
      Promise.resolve({ kind: 'inactive' } as const));
  }

  resolveNaverImport(itemToken: string, signal: AbortSignal) {
    return this.naverPrivate(signal, (token) => this.naverImportRequester?.resolve(token, itemToken, signal) ??
      Promise.resolve({ kind: 'inactive' } as const));
  }

  saveNaverImport(rows: readonly naverBookmarkImportContract.NaverImportSaveRow[], signal: AbortSignal) {
    return this.naverPrivate(signal, (token) => this.naverImportRequester?.save(token, rows, signal) ??
      Promise.resolve({ kind: 'inactive' } as const));
  }

  queryEnrichmentIntents(cardIds: readonly string[], signal: AbortSignal) {
    return this.naverPrivate(signal, (token) => this.enrichmentIntentRequester?.query(token, cardIds, signal) ??
      Promise.resolve({ kind: 'inactive' } as const));
  }

  retryEnrichmentIntent(cardId: string, generation: string, key: string, signal: AbortSignal) {
    return this.naverPrivate(signal, (token) => this.enrichmentIntentRequester?.retry(token, cardId, generation, key, signal) ??
      Promise.resolve({ kind: 'inactive' } as const));
  }
  private provider: 'kakao' | 'apple' = 'kakao';
  private appleIssuedSessionAccess: string | null = null;
  private sessionProvider: 'kakao' | 'apple' | null = null;
  private appleAvailable = false;
  private appleAvailabilityFlight: Promise<void> | null = null;
  // Bind a cold-start event to the refresh owner, never to a subsequent login attempt.
  private pendingAppleRevocationRefresh: string | null = null;
  private pendingAppleRevocationBeforeVault: number | null = null;
  private appleAttemptEpoch: number | null = null;
  private appleCleanupPending = false;
  private state: NativeAuthState = { phase: 'bootstrapping' };
  private residualRecovery: NativeAuthResidualRecovery | null = null;
  private readonly listeners = new Set<Listener>();
  private bootFlight: Promise<void> | null = null;
  private loginFlight: Promise<void> | null = null;
  private kakaoAttempt: NativeKakaoLoginAttempt | null = null;
  private kakaoOwnerRetired = false;
  private kakaoRetirement: Promise<void> = Promise.resolve();
  private authorizationBrowserEpoch: number | null = null;
  private linkFlight: Promise<void> | null = null;
  private linkFlightValue: string | null = null;
  private acceptedCallback: {
    readonly verifier: string;
    readonly handoffEpoch: number;
  } | null = null;
  private readonly closedLinkDigests = new Set<string>();
  private refreshFlight: Promise<NativeAuthRefreshOutcome> | null = null;
  private preferenceFlight: AbortController | null = null;
  private recommendationFlight: AbortController | null = null;
  private refreshPublicationOwners: Array<() => boolean> | null = null;
  private refreshRetryGate: {
    readonly failure: unknown;
    readonly retryAt: number | null;
  } | null = null;
  private readonly residualCleanupLedger = new Map<string, NativeAuthResidualOperation>();
  private signupFlight: Promise<void> | null = null;
  private signupCancelFlight: Promise<void> | null = null;
  private policyFlight: Promise<void> | null = null;
  private logoutOperation: NativeLogoutOperation | null = null;
  private withdrawalPreparationFlight: Promise<WithdrawalConfirmation | null> | null = null;
  private pendingMembership: PendingMembership | null = null;
  private membershipFlight: Promise<void> | null = null;
  private readonly closedMembershipTicketDigests = new Set<string>();
  private session: MemorySession | null = null;
  private sessionEpoch = 0;
  private publicationEpoch = 0;
  private principalEpoch = 0;
  private savedPlacePrincipalEpoch = 0;
  private savedPlaceSessionLineage = 0;
  private savedPlaceForegroundGeneration = 0;
  private savedPlaceBindingInvalidationGeneration = 0;
  private savedPlaceRefreshOwner: Readonly<{
    principalEpoch: number;
    lineage: number;
  }> | null = null;
  private savedPlaceDetailAuthCleanupGeneration = 0;
  private savedPlaceDetailAuthCleanupMarker: NativeSavedPlaceDetailAuthCleanupMarker | null = null;
  private readonly savedPlaceForegroundLeases = new WeakMap<
    object,
    Readonly<{ lineage: number; hadSession: boolean; invalidationGeneration: number }>
  >();
  private readonly naverVisibility = new NaverDirectVisibility(() => this.listeners.forEach(listener => listener()));
  getNaverDirectEnabled = (): boolean => this.getPlaceProfile() === 'NAVER_V1' && this.dependencies.naverDirectEnrichmentEnabled === true;
  getPlaceProjectionContext = (): string => {
    const contract = this.getPlaceContract();
    return [this.savedPlaceSessionLineage, this.placeProjectionGeneration, this.getPlaceProfile(), contract, this.getNaverDirectEnabled()].join(':');
  };
  getNaverVisibility = () => this.naverVisibility.snapshot(this.getPlaceProjectionContext());
  private placeDataEpoch: string | null = null;
  private observedPlaceContract: string | null | undefined;
  getPlaceContract = (): "neutral-v2" | null => {
    const contract=this.dependencies.placeProfile==='NAVER_V1'?NEUTRAL_PLACE_CONTRACT:null;
    if(this.observedPlaceContract!==undefined&&this.observedPlaceContract!==contract){this.placeDataEpoch=null;this.placeProjectionDenied=false;this.placeProjectionGeneration++;}
    this.observedPlaceContract=contract;return contract;
  };
  private placeProjectionGeneration = 0;
  private placeProjectionDenied = false;
  private handoffEpoch = 0;
  private policyBrowserEpoch = 0;
  private stateEpoch = 0;
  private principalBindingsActive = true;
  private retryOperation: RetryOperation | null = null;
  private retryFlight: Promise<void> | null = null;
  private residualRetryFlight: Promise<void> | null = null;
  private returnHandler: ((event: NativeAuthReturnEvent) => void) | null = null;
  private deferredReturn: NativeAuthDeferredReturn | null = null;
  private readonly handoffPresentationGenerations = new Map<
    string,
    NativeAuthPresentationGeneration
  >();
  private activeWithdrawalConfirmation: WithdrawalConfirmation | null = null;
  private readonly withdrawalSnapshots = new WeakMap<object, WithdrawalSnapshot>();

  readonly sharedEnrichment: NativeSharedEnrichmentClient | null;
  constructor(private readonly dependencies: NativeAuthRuntimeDependencies) {
    const requester = dependencies.sharedEnrichmentRequester;
    const transport = {kind: 'transport'} as const;
    const request = async <T>(signal: AbortSignal, perform: (token: string, epoch: string) => Promise<SharedRequestResult<T> | Extract<import('./my-home-request').PrivateJsonResponse, {kind: 'auth'}>>): Promise<SharedRequestResult<T>> => {
      const epoch = this.placeDataEpoch;
      if (epoch === null) return transport;
      const result = await this.requestSavedPlacePrivate<SharedRequestResult<T>>(signal, token => perform(token, epoch), transport);
      if (result.kind === 'problem' && (result.problem.code === 'DATA_EPOCH_CHANGED' || result.problem.code === 'CONTRACT_RETIRED'))
        this.reportPlaceProblem('PLACE_DATA_EPOCH_CHANGED', this.savedPlacePrincipalEpoch);
      return result.kind === 'auth' ? transport : result;
    };
    this.sharedEnrichment = requester && dependencies.placeProfile === 'NAVER_V1' ? new NativeSharedEnrichmentClient({
      query: (ids, projection, signal) => request<SharedEnrichmentResponse>(signal, (token, epoch) => requester.query(token, ids, projection, epoch, signal)),
      refresh: (cardId, requestId, signal) => request<SharedRefreshReceipt>(signal, (token, epoch) => requester.refresh(token, cardId, requestId, epoch, signal)),
      image: (cardId, image, signal) => request<string>(signal, token => requester.image(token, cardId, image, signal)),
    }) : null;
    this.listeners.add(() => this.syncSharedEnrichment());
  }
  private syncSharedEnrichment(): void {
    this.sharedEnrichment?.setScope(this.session !== null && this.placeDataEpoch !== null && !this.placeProjectionDenied
      ? `${this.getPlaceProjectionContext()}:${this.placeDataEpoch}` : null);
  }

  getSnapshot = (): NativeAuthState => this.state;
  reportPlaceProblem = (code: string, expectedPrincipalEpoch: number): void => {
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch || !this.principalBindingsActive) return;
    if (code === 'PLACE_DATA_EPOCH_EXPIRED' || code === 'PLACE_CAPABILITY_UNAVAILABLE' || code === 'PLACE_DATA_EPOCH_CHANGED' || code === 'PLACE_DATA_RIGHTS_UNAVAILABLE' || code === 'PLACE_CONTRACT_RETIRED') this.observePlaceResult({ problem: { code } });
  };

  getPlaceDataEpoch = (): string | null => this.placeDataEpoch;
  getPlaceProducersEnabled = (): boolean => this.getPlaceProfile() !== 'NAVER_V1' || this.dependencies.placeProducersEnabled === true;

  getPlaceInteractionEpoch = (): number => {this.getPlaceContract();return this.getNotificationPrincipalEpoch() + this.placeProjectionGeneration;};
  getPlaceProfile = (): PlaceEffectiveProfile => this.dependencies.placeProfile ?? 'LEGACY_V1';

  getProvider = (): 'kakao' | 'apple' => this.provider;
  getAppleAvailable = (): boolean => this.appleAvailable;

  getResidualSnapshot = (): NativeAuthResidualRecovery | null => this.residualRecovery;

  getSavedPlacePrincipalEpoch = (): number => this.savedPlacePrincipalEpoch;

  /** Course drafts survive same-session foreground leases, never owner replacement. */
  getCourseOwnerGeneration = (): number => {this.getPlaceContract();return this.savedPlaceSessionLineage + this.placeProjectionGeneration;};

  /** Identity lineage survives a foreground lease renewal, but not session replacement. */
  getNotificationPrincipalEpoch = (): number => this.savedPlaceSessionLineage;

  getWalkingRoutePermissionPrincipalEpoch = (): number | null =>
    this.principalBindingsActive &&
    this.session !== null &&
    this.state.phase === 'authenticated' &&
    !this.state.policyAcceptanceRequired
      ? this.savedPlacePrincipalEpoch
      : null;

  getSavedPlaceDetailAuthCleanupMarker = (): NativeSavedPlaceDetailAuthCleanupMarker | null =>
    this.savedPlaceDetailAuthCleanupMarker;

  subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  setReturnHandler(handler: ((event: NativeAuthReturnEvent) => void) | null): void {
    this.returnHandler = handler;
  }

  private bindHandoffPresentation(
    verifier: string,
    presentationGeneration: NativeAuthPresentationGeneration | null,
  ): void {
    if (presentationGeneration === null) {
      this.handoffPresentationGenerations.delete(verifier);
      return;
    }
    this.handoffPresentationGenerations.set(verifier, presentationGeneration);
  }

  private presentationGenerationForVerifier(
    verifier: string,
  ): NativeAuthPresentationGeneration | null {
    return this.handoffPresentationGenerations.get(verifier) ?? null;
  }

  private releaseHandoffPresentation(verifier: string): void {
    this.handoffPresentationGenerations.delete(verifier);
  }

  private publish(state: NativeAuthState, retry: RetryOperation | null = null): void {
    // A late ambient account response must not hide selected Apple cleanup or its retry.
    if (
      this.appleCleanupPending &&
      this.state.phase === 'anonymous' &&
      this.state.notice === 'apple-revoked-storage' &&
      !(
        state.phase === 'anonymous' &&
        (state.notice === 'apple-revoked-storage' || state.notice === 'apple-revoked')
      )
    )
      return;
    const refreshOwner = this.savedPlaceRefreshOwner;
    if (
      refreshOwner !== null &&
      this.savedPlacePrincipalEpoch === refreshOwner.principalEpoch &&
      this.savedPlaceSessionLineage === refreshOwner.lineage &&
      (state.phase === 'policy-required' ||
        state.phase === 'signup-policy-required' ||
        state.phase === 'terminal-error' ||
        state.phase === 'storage-unavailable' ||
        state.phase === 'deletion-pending')
    ) {
      // Publish the non-usable Auth state and saved-place identity invalidation atomically so
      // subscribers can never render old private detail/Archive content under the new state.
      this.savedPlacePrincipalEpoch += 1;
      this.savedPlaceSessionLineage += 1;
    this.placeDataEpoch = null;
    this.placeProjectionDenied = false;
      this.savedPlaceRefreshOwner = null;
    }
    this.stateEpoch += 1;
    this.state = state;
    if (this.pendingNaverHandoff !== null &&
        (this.pendingNaverHandoff.owner !== this.getPlaceProjectionContext() ||
          !retainsNaverImportOwner(state))) this.pendingNaverHandoff = null;
    this.retryOperation = retry;
    this.enrichmentIntents?.syncOwner();
    if (this.getNaverImportEnabled()) {
      const epoch = this.stateEpoch;
      if (state.phase === 'authenticated' || state.phase === 'anonymous') {
        void this.dependencies.vault.confirmImportBinding(
          state.phase === 'authenticated' ? 'AUTHENTICATED' : 'ANONYMOUS',
          () => this.stateEpoch === epoch,
        );
      } else if (state.phase === 'logging-out' || state.phase === 'withdrawing') {
        void this.dependencies.vault.fenceImportBinding();
      }
    }
    this.listeners.forEach((listener) => listener());
  }

  private publishResidualRecovery(state: NativeAuthResidualRecovery | null): void {
    this.residualRecovery = state;
    this.listeners.forEach((listener) => listener());
  }

  private retryDeadline(error: unknown): number | null {
    if (!(error instanceof NativeAuthApiFailure)) return null;
    const seconds = error.retryAfterSeconds;
    return seconds === null ? null : this.dependencies.now() + seconds * 1_000;
  }

  private publishRetryable(
    reason: NativeAuthRetryReason,
    retry: RetryOperation | null,
    error: unknown = null,
    retryAction?: 'apple-login',
  ): void {
    this.publish(
      {
        phase: 'retryable-error',
        reason,
        canRetry: retry !== null,
        retryAt: this.retryDeadline(error),
        ...(retryAction === undefined ? {} : { retryAction }),
      },
      retry,
    );
  }

  private retryBlockedFor(reason: NativeAuthRetryReason): boolean {
    return (
      this.state.phase === 'retryable-error' &&
      this.state.reason === reason &&
      this.state.retryAt !== null &&
      this.dependencies.now() < this.state.retryAt
    );
  }

  private publishStorageUnavailable(
    canClearLocal: boolean,
    retry: RetryOperation | null = null,
    retryAction?: 'apple-login',
  ): void {
    this.publish(
      {
        phase: 'storage-unavailable',
        canRetry: retry !== null,
        canClearLocal,
        ...(retryAction === undefined ? {} : { retryAction }),
      },
      retry,
    );
  }

  private setSession(
    tokens: NativeSessionTokens,
    predecessorAccessToken: string | null = null,
  ): void {
    this.pendingAppleRevocationRefresh = null;
    this.pendingAppleRevocationBeforeVault = null;
    this.deferredReturn =
      predecessorAccessToken !== null &&
      this.deferredReturn?.ownerAccessToken === predecessorAccessToken
        ? {
            target: this.deferredReturn.target,
            presentationGeneration: this.deferredReturn.presentationGeneration,
            ownerAccessToken: tokens.accessToken,
          }
        : null;
    if (predecessorAccessToken === null) this.sessionProvider = null;
    if (predecessorAccessToken !== null && this.appleIssuedSessionAccess === predecessorAccessToken)
      this.appleIssuedSessionAccess = tokens.accessToken;
    this.session = memorySession(tokens);
    this.refreshRetryGate = null;
    this.sessionEpoch += 1;
    this.publicationEpoch += 1;
    this.principalEpoch += 1;
    if (predecessorAccessToken === null) {
      this.savedPlacePrincipalEpoch += 1;
      this.savedPlaceSessionLineage += 1;
    this.placeDataEpoch = null;
    this.placeProjectionDenied = false;
    }
  }

  private clearMemorySession(): void {
    this.pendingAppleRevocationBeforeVault = null;
    // A failed durable cleanup may leave the same owner available for another restore.
    if (this.pendingAppleRevocationRefresh !== null) {
      try {
        if (
          this.dependencies.vault.snapshot().refresh?.refreshToken !==
          this.pendingAppleRevocationRefresh
        )
          this.pendingAppleRevocationRefresh = null;
      } catch {
        this.pendingAppleRevocationRefresh = null;
      }
    }
    this.session = null;
    this.sessionProvider = null;
    this.appleIssuedSessionAccess = null;
    this.deferredReturn = null;
    this.refreshRetryGate = null;
    this.sessionEpoch += 1;
    this.publicationEpoch += 1;
    this.principalEpoch += 1;
    this.savedPlacePrincipalEpoch += 1;
    this.savedPlaceSessionLineage += 1;
    this.placeDataEpoch = null;
    this.placeProjectionDenied = false;
  }

  private invalidateSavedPlacePrincipal(): void {
    this.pendingNaverHandoff = null;
    this.savedPlacePrincipalEpoch += 1;
    this.savedPlaceSessionLineage += 1;
    this.placeDataEpoch = null;
    this.placeProjectionDenied = false;
    this.savedPlaceRefreshOwner = null;
  }

  invalidatePrincipalBindings(): NativeSavedPlaceForegroundLease {
    this.cancelRecommendationRequest();
    this.cancelPreferenceRequest();
    const lease = Object.freeze(Object.create(null)) as NativeSavedPlaceForegroundLease;
    this.savedPlaceBindingInvalidationGeneration += 1;
    this.savedPlaceForegroundLeases.set(lease, {
      lineage: this.savedPlaceSessionLineage,
      hadSession: this.session !== null,
      invalidationGeneration: this.savedPlaceBindingInvalidationGeneration,
    });
    this.principalBindingsActive = false;
    this.principalEpoch += 1;
    this.savedPlacePrincipalEpoch += 1;
    return lease;
  }

  private vaultSessionSelection(): NativeAuthVaultSessionSelection {
    const record = this.dependencies.vault.snapshot();
    return {
      refresh:
        record.refresh === null
          ? null
          : {
              refreshToken: record.refresh.refreshToken,
              pendingRequestId: record.refresh.pendingRequestId,
            },
      handoff:
        record.handoff === null
          ? null
          : {
              verifier: record.handoff.verifier,
              signupTicket: record.handoff.signup?.ticket ?? null,
            },
    };
  }

  private captureSessionBinding(expectedAccess?: string): NativeAuthSessionBinding | null {
    const session = this.session;
    if (
      session === null ||
      (expectedAccess !== undefined && session.accessToken !== expectedAccess)
    ) {
      return null;
    }
    return {
      accessToken: session.accessToken,
      epoch: this.sessionEpoch,
      publicationEpoch: this.publicationEpoch,
      vault: this.vaultSessionSelection(),
    };
  }

  private ownsSession(binding: NativeAuthSessionBinding): boolean {
    return (
      this.sessionEpoch === binding.epoch &&
      this.publicationEpoch === binding.publicationEpoch &&
      this.session !== null &&
      this.session.accessToken === binding.accessToken
    );
  }

  private captureHandoffBinding(
    handoff: NativeAuthVaultHandoff,
    epoch = this.handoffEpoch,
  ): NativeAuthHandoffBinding {
    return { selection: handoffSelection(handoff), epoch };
  }

  private ownsHandoff(binding: NativeAuthHandoffBinding): boolean {
    return binding.epoch === this.handoffEpoch && this.isCurrentHandoff(binding.selection);
  }

  private ownsPolicy(binding: NativeAuthPolicyBinding): boolean {
    return binding.kind === 'handoff'
      ? this.ownsHandoff(binding.binding)
      : this.ownsSession(binding.binding);
  }

  private loginHandoffExpired(handoff: NativeAuthVaultHandoff): boolean {
    return (
      this.dependencies.now() >= Date.parse(handoff.createdAt) + NATIVE_LOGIN_HANDOFF_LIFETIME_MS
    );
  }

  private ownsWithdrawal(snapshot: WithdrawalSnapshot): boolean {
    return (
      this.principalBindingsActive &&
      this.principalEpoch === snapshot.principalEpoch &&
      this.ownsSession(snapshot)
    );
  }

  boot(): Promise<void> {
    if (this.bootFlight !== null) return this.bootFlight;
    this.bootFlight = this.performBoot();
    return this.bootFlight;
  }

  private async performBoot(): Promise<void> {
    const handoffEpoch = this.handoffEpoch;
    this.publish({ phase: 'bootstrapping' });
    let record: NativeAuthVaultRecord;
    try {
      record = await this.dependencies.vault.initialize();
    } catch (error) {
      this.publishStorageUnavailable(
        error instanceof NativeAuthVaultFailure && error.kind === 'corrupt',
        () => {
          this.bootFlight = null;
          return this.boot();
        },
      );
      return;
    }
    const pendingRevocationEpoch = this.pendingAppleRevocationBeforeVault;
    this.pendingAppleRevocationBeforeVault = null;
    if (pendingRevocationEpoch !== null) {
      this.pendingAppleRevocationRefresh = record.refresh?.refreshToken ?? null;
      if (pendingRevocationEpoch === this.handoffEpoch && record.handoff?.provider === 'apple') {
        await this.cleanupAppleRevocation(null, handoffSelection(record.handoff), false, true);
        return;
      }
    }
    if (handoffEpoch !== this.handoffEpoch) return;

    if (record.handoff !== null) this.provider = record.handoff.provider ?? 'kakao';
    if (record.handoff?.provider === 'apple' && record.handoff.signup === null) {
      if (!(await this.clearSelectedHandoff(handoffSelection(record.handoff), handoffEpoch)))
        return;
      record = this.dependencies.vault.snapshot();
    }
    const signup = record.handoff?.signup ?? null;
    if (record.handoff !== null && signup !== null) {
      const expiry = parseCanonicalInstantEpochNanoseconds(signup.expiresAt);
      if (isNativeSignupExpired(expiry, this.dependencies.now())) {
        if (!(await this.clearSelectedHandoff(handoffSelection(record.handoff), handoffEpoch)))
          return;
        if (handoffEpoch !== this.handoffEpoch) return;
        await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
        return;
      }
      await this.loadSignupPolicy(record.handoff, handoffEpoch);
      return;
    }
    if (record.refresh !== null) {
      await this.refreshSession();
      return;
    }
    if (record.handoff !== null) {
      const binding = this.captureHandoffBinding(record.handoff, handoffEpoch);
      if (this.loginHandoffExpired(record.handoff)) {
        if (!(await this.clearSelectedHandoff(binding.selection, handoffEpoch))) return;
        if (handoffEpoch !== this.handoffEpoch) return;
        await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
        return;
      }
      if (!this.ownsHandoff(binding)) return;
      this.publish({ phase: 'login-recovery', returnTarget: record.handoff.returnTarget });
      return;
    }
    this.publish({ phase: 'anonymous', notice: 'none' });
  }

  prepareAppleLogin(): Promise<void> {
    if (this.appleAvailabilityFlight !== null) return this.appleAvailabilityFlight;
    const flight = this.probeAppleAvailability().finally(() => {
      if (this.appleAvailabilityFlight === flight) this.appleAvailabilityFlight = null;
    });
    this.appleAvailabilityFlight = flight;
    return flight;
  }

  private async probeAppleAvailability(): Promise<void> {
    let available = false;
    if (this.dependencies.appleLoginEnabled && this.dependencies.apple !== undefined) {
      try {
        if (await this.dependencies.apple.isAvailable()) {
          const bootstrap = await this.dependencies.api.appleBootstrap();
          available = bootstrap.enabled && bootstrap.channelReady;
        }
      } catch {
        // Availability errors only hide this entry; they never revoke an account.
      }
    }
    if (this.appleAvailable === available) return;
    this.appleAvailable = available;
    this.listeners.forEach((listener) => listener());
  }

  subscribeAppleRevocation(): () => void {
    try {
      return (
        this.dependencies.apple?.subscribeRevocation(() => {
          void this.handleAppleRevocation();
        }) ?? (() => undefined)
      );
    } catch {
      return () => undefined;
    }
  }

  startAppleLogin(
    returnTarget: AuthReturnTarget = 'me',
    presentationGeneration: NativeAuthPresentationGeneration | null = null,
  ): Promise<void> {
    if (this.appleCleanupPending) return Promise.resolve();
    if (this.loginFlight !== null) return this.loginFlight;
    if (
      !this.dependencies.appleLoginEnabled ||
      this.dependencies.apple === undefined ||
      this.retryBlockedFor('browser')
    )
      return Promise.resolve();
    const epoch = ++this.handoffEpoch;
    this.appleAttemptEpoch = epoch;
    this.acceptedCallback = null;
    this.provider = 'apple';
    const flight = this.performAppleLogin(returnTarget, presentationGeneration, epoch).finally(
      () => {
        if (this.appleAttemptEpoch === epoch) this.appleAttemptEpoch = null;
        if (this.loginFlight === flight) this.loginFlight = null;
      },
    );
    this.loginFlight = flight;
    return flight;
  }

  private async performAppleLogin(
    returnTarget: AuthReturnTarget,
    presentationGeneration: NativeAuthPresentationGeneration | null,
    epoch: number,
  ): Promise<void> {
    let selected: NativeAuthHandoffSelection | null = null;
    try {
      await this.boot();
      if (epoch !== this.handoffEpoch) return;
      this.provider = 'apple';
      this.publish({ phase: 'opening-browser' });
      const os = this.dependencies.apple!;
      if (!(await os.isAvailable())) throw new NativeAuthApiFailure('transport');
      if (epoch !== this.handoffEpoch) return;
      const bootstrap = await this.dependencies.api.appleBootstrap();
      if (epoch !== this.handoffEpoch) return;
      this.requireReadyBootstrap(bootstrap);
      const binding = await createNativeTicketBinding(this.dependencies.crypto);
      if (epoch !== this.handoffEpoch) return;
      const attempt = await this.dependencies.api.startAppleLogin(returnTarget, binding.challenge);
      if (epoch !== this.handoffEpoch) return;
      const proof = await os.authenticate({ state: attempt.state, nonce: attempt.nonce });
      if (epoch !== this.handoffEpoch) return;
      if (proof.kind === 'revoked') {
        await this.handleAppleRevocation();
        return;
      }
      if (proof.kind === 'cancelled') {
        await this.recoverAmbientOr({ phase: 'anonymous', notice: 'cancelled' }, null, epoch);
        return;
      }
      if (
        proof.state !== attempt.state ||
        this.dependencies.now() >= Date.parse(attempt.expiresAt)
      ) {
        throw new NativeAuthApiFailure('contract');
      }
      // Never replay this code exchange. A lost response requires a fresh OS attempt.
      let completed: Awaited<ReturnType<NativeAuthApi['completeAppleLogin']>>;
      try {
        completed = await this.dependencies.api.completeAppleLogin({
          state: attempt.state,
          verifier: binding.verifier,
          authorizationCode: proof.authorizationCode,
          identityToken: proof.identityToken,
        });
      } catch (error) {
        if (isNativeAuthProblem(error, 'AUTH_ACCOUNT_DELETION_PENDING')) {
          if (epoch === this.handoffEpoch)
            await this.recoverAmbientOr(
              { phase: 'deletion-pending', provider: 'apple' },
              null,
              epoch,
            );
          return;
        }
        throw error;
      }
      if (epoch !== this.handoffEpoch) return;
      if (completed.returnTarget !== returnTarget) throw new NativeAuthApiFailure('contract');
      await this.dependencies.vault.saveLoginHandoff(
        binding.verifier,
        returnTarget,
        formatCanonicalInstant(this.dependencies.now()),
        'apple',
      );
      selected = { verifier: binding.verifier, signupTicket: null };
      if (epoch !== this.handoffEpoch) {
        await this.dependencies.vault.clearSelectedHandoff(selected);
        return;
      }
      this.bindHandoffPresentation(binding.verifier, presentationGeneration);
      const handoff = this.dependencies.vault.snapshot().handoff!;
      if (completed.kind === 'membership-ticket') {
        await this.exchangeMembership(
          { kind: completed.kind, ticket: completed.ticket, returnTarget },
          handoff,
          epoch,
        );
      } else {
        await this.acceptSignupLink(
          {
            kind: completed.kind,
            ticket: completed.signupTicket,
            expiresAt: completed.expiresAt,
            expiresAtEpochNanoseconds: parseCanonicalInstantEpochNanoseconds(completed.expiresAt),
            returnTarget,
          },
          handoff,
          await this.linkDigest(completed.signupTicket),
          epoch,
        );
      }
    } catch (error) {
      if (epoch !== this.handoffEpoch) return;
      if (selected !== null && !(await this.clearSelectedHandoff(selected, epoch))) return;
      if (error instanceof NativeAuthVaultFailure) {
        this.publishStorageUnavailable(
          true,
          () => this.startAppleLogin(returnTarget, presentationGeneration),
          'apple-login',
        );
      } else {
        this.publishRetryable(
          'browser',
          () => this.startAppleLogin(returnTarget, presentationGeneration),
          error,
          'apple-login',
        );
      }
    }
  }

  async handleAppleRevocation(): Promise<void> {
    if (this.appleCleanupPending) return;
    const session =
      this.sessionProvider === 'apple' ||
      (this.appleIssuedSessionAccess !== null &&
        this.session?.accessToken === this.appleIssuedSessionAccess)
        ? this.captureSessionBinding()
        : null;
    let handoff: NativeAuthVaultHandoff | null = null;
    try {
      const record = this.dependencies.vault.snapshot();
      handoff = record.handoff;
      if (session === null && this.sessionProvider === null)
        this.pendingAppleRevocationRefresh = record.refresh?.refreshToken ?? null;
    } catch {
      this.pendingAppleRevocationBeforeVault = this.handoffEpoch;
    }
    const appleHandoff = handoff?.provider === 'apple' ? handoffSelection(handoff) : null;
    const appleAttempt = this.appleAttemptEpoch === this.handoffEpoch;
    await this.cleanupAppleRevocation(session, appleHandoff, appleAttempt);
  }

  private async cleanupAppleRevocation(
    session: NativeAuthSessionBinding | null,
    appleHandoff: NativeAuthHandoffSelection | null,
    appleAttempt: boolean,
    restorePendingRefresh = false,
  ): Promise<void> {
    if (session === null && appleHandoff === null && !appleAttempt) return;
    this.appleCleanupPending = true;
    if (appleHandoff !== null || appleAttempt) {
      this.handoffEpoch += 1;
      this.appleAttemptEpoch = null;
      // Retire only the invalidated Apple flow. Late promises retain epoch/identity guards.
      this.loginFlight = null;
      this.membershipFlight = null;
      this.signupFlight = null;
      this.signupCancelFlight = null;
      this.acceptedCallback = null;
      this.pendingMembership = null;
    }
    if (session !== null) this.clearMemorySession();
    const cleanupLineage = this.savedPlaceSessionLineage;
    // Anonymous also queues the existing App-owned share/notification credential cleanup,
    // including when SecureStore refuses the durable delete.
    if (this.session === null) this.publish({ phase: 'anonymous', notice: 'apple-revoked' });
    const cleanup = async (): Promise<void> => {
      try {
        if (appleHandoff !== null) await this.dependencies.vault.clearSelectedHandoff(appleHandoff);
        if (session !== null && session.vault.refresh !== null) {
          const result = await this.dependencies.vault.clearSelectedRefresh(session.vault.refresh);
          // A same-owner rotation may have already entered the serialized vault queue.
          // A newly installed owner is never eligible for this follow-up cleanup.
          if (
            !result.applied &&
            this.session === null &&
            this.savedPlaceSessionLineage === cleanupLineage
          ) {
            const refresh = this.dependencies.vault.snapshot().refresh;
            if (refresh !== null) await this.dependencies.vault.clearSelectedRefresh(refresh);
          }
        }
        this.appleCleanupPending = false;
        if (
          restorePendingRefresh &&
          this.session === null &&
          this.pendingAppleRevocationRefresh !== null &&
          this.dependencies.vault.snapshot().refresh?.refreshToken ===
            this.pendingAppleRevocationRefresh
        ) {
          await this.refreshSession();
          return;
        }
        if (session === null && this.session !== null) await this.loadAccount(null);
        else if (this.session === null && this.savedPlaceSessionLineage === cleanupLineage)
          this.publish({ phase: 'anonymous', notice: 'apple-revoked' });
      } catch {
        if (this.savedPlaceSessionLineage === cleanupLineage) {
          this.publish({ phase: 'anonymous', notice: 'apple-revoked-storage' }, cleanup);
        } else {
          this.appleCleanupPending = false;
        }
      }
    };
    await cleanup();
  }

  startLogin(
    returnTarget: AuthReturnTarget = 'me',
    presentationGeneration: NativeAuthPresentationGeneration | null = null,
  ): Promise<void> {
    if (this.kakaoOwnerRetired || this.appleCleanupPending) return Promise.resolve();
    if (this.loginFlight !== null) return this.loginFlight;
    this.provider = 'kakao';
    if (this.kakaoRetryBlocked()) return Promise.resolve();
    const epoch = ++this.handoffEpoch;
    this.acceptedCallback = null;
    const native = this.dependencies.kakao !== undefined && this.dependencies.api.supportsKakaoNativeLogin();
    const attempt: NativeKakaoLoginAttempt = {
      epoch, presentation: presentationGeneration, lineage: null, presentationOwned: true,
      operation: null, selected: null, storage: Promise.resolve(),
    };
    if (native) this.kakaoAttempt = attempt;
    const flight = (native ? this.performKakaoLogin(attempt, returnTarget)
      : this.performStartLogin(returnTarget, presentationGeneration, epoch)).finally(() => {
      if (this.loginFlight === flight) this.loginFlight = null;
    });
    this.loginFlight = flight;
    return flight;
  }

  private ownsKakao(attempt: NativeKakaoLoginAttempt): boolean {
    return !this.kakaoOwnerRetired && this.kakaoAttempt === attempt &&
      attempt.epoch === this.handoffEpoch &&
      (attempt.lineage === null || attempt.lineage === this.savedPlaceSessionLineage);
  }

  private trackKakaoStorage<T>(attempt: NativeKakaoLoginAttempt, operation: Promise<T>): Promise<T> {
    attempt.storage = operation.then(() => undefined, () => undefined);
    return operation;
  }

  private retireKakao(attempt: NativeKakaoLoginAttempt): Promise<void> {
    if (this.kakaoAttempt !== attempt) return this.kakaoRetirement;
    this.kakaoAttempt = null;
    if (this.handoffEpoch === attempt.epoch) this.handoffEpoch += 1;
    this.loginFlight = null;
    void attempt.operation?.cancel().catch(() => undefined);
    attempt.operation = null;
    const cleanup = attempt.storage.then(async () => {
      if (attempt.selected !== null) await this.dependencies.vault.clearSelectedHandoff(attempt.selected);
    });
    this.kakaoRetirement = Promise.all([this.kakaoRetirement, cleanup]).then(() => undefined, () => undefined);
    return cleanup;
  }

  // Exact, ephemeral presentation ID; never cancel a newer attempt via a stale UI cleanup.
  cancelKakaoLogin = async (epoch: number): Promise<void> => {
    const attempt = this.kakaoAttempt;
    if (attempt === null || !attempt.presentationOwned || attempt.epoch !== epoch) return;
    const cleanup = this.retireKakao(attempt);
    const cancelledEpoch = this.handoffEpoch;
    this.publish({ phase: 'anonymous', notice: 'cancelled' });
    try { await cleanup; }
    catch {
      if (!this.kakaoOwnerRetired && cancelledEpoch === this.handoffEpoch)
        this.publishStorageUnavailable(true);
    }
  };

  // Provider instances have separate vault queues: drain old SDK writes before a new owner boots.
  retireKakaoLoginOwner = (): Promise<void> => {
    this.kakaoOwnerRetired = true;
    if (this.kakaoAttempt !== null) void this.retireKakao(this.kakaoAttempt).catch(() => undefined);
    return this.kakaoRetirement;
  };

  startBrowserLogin(
    returnTarget: AuthReturnTarget = 'me',
    presentationGeneration: NativeAuthPresentationGeneration | null = null,
  ): Promise<void> {
    if (this.kakaoOwnerRetired || this.appleCleanupPending || this.loginFlight !== null) return this.loginFlight ?? Promise.resolve();
    if (this.kakaoRetryBlocked()) return Promise.resolve();
    this.provider = 'kakao';
    const epoch = ++this.handoffEpoch;
    this.acceptedCallback = null;
    const flight = this.kakaoRetirement.then(() => {
      if (epoch === this.handoffEpoch && !this.kakaoOwnerRetired)
        return this.performStartLogin(returnTarget, presentationGeneration, epoch);
    }).finally(() => { if (this.loginFlight === flight) this.loginFlight = null; });
    this.loginFlight = flight;
    return flight;
  }

  private kakaoRetryBlocked(): boolean {
    return ['browser', 'kakao-capability', 'kakao-busy', 'kakao-login', 'kakao-result-unknown']
      .some((reason) => this.retryBlockedFor(reason as NativeAuthRetryReason));
  }

  private async performKakaoLogin(attempt: NativeKakaoLoginAttempt, returnTarget: AuthReturnTarget): Promise<void> {
    const retry = () => this.startLogin(returnTarget, attempt.presentation);
    let failureReason: NativeAuthRetryReason = 'kakao-capability';
    try {
      await this.kakaoRetirement;
      if (!this.ownsKakao(attempt)) return;
      await this.boot();
      if (!this.ownsKakao(attempt)) return;
      attempt.lineage = this.savedPlaceSessionLineage;
      const restored = this.dependencies.vault.snapshot().handoff;
      if (restored !== null) {
        await this.trackKakaoStorage(attempt, this.dependencies.vault.clearSelectedHandoff(handoffSelection(restored)));
        if (!this.ownsKakao(attempt)) return;
      }
      this.publish({ phase: 'opening-browser', kakaoAttempt: attempt.epoch });
      const available = await this.dependencies.kakao!.availability();
      if (!this.ownsKakao(attempt)) return;
      if (available === 'busy') {
        this.publishRetryable('kakao-busy', retry);
        return;
      }
      if (available === 'unavailable') {
        this.kakaoAttempt = null;
        await this.performStartLogin(returnTarget, attempt.presentation, attempt.epoch);
        return;
      }
      const capability = await this.dependencies.api.kakaoNativeCapabilities();
      if (!this.ownsKakao(attempt)) return;
      if (!capability.enabled) {
        this.kakaoAttempt = null;
        await this.performStartLogin(returnTarget, attempt.presentation, attempt.epoch);
        return;
      }
      failureReason = 'kakao-login';
      const bootstrap = await this.dependencies.api.bootstrap();
      if (!this.ownsKakao(attempt)) return;
      this.requireReadyBootstrap(bootstrap);
      const binding = await createNativeTicketBinding(this.dependencies.crypto);
      if (!this.ownsKakao(attempt)) return;
      const created = await this.dependencies.api.startKakaoNativeLogin(returnTarget, binding.challenge);
      if (!this.ownsKakao(attempt)) return;
      const authorizationUrl = validateKakaoAuthorizationUrl(created.authorizationUrl);
      if (this.dependencies.now() >= Date.parse(created.expiresAt)) throw new NativeAuthApiFailure('contract');
      attempt.selected = { verifier: binding.verifier, signupTicket: null };
      await this.trackKakaoStorage(attempt, this.dependencies.vault.saveLoginHandoff(
        binding.verifier, returnTarget, formatCanonicalInstant(this.dependencies.now()),
      ));
      if (!this.ownsKakao(attempt) || !this.isCurrentHandoff(attempt.selected)) return;
      this.bindHandoffPresentation(binding.verifier, attempt.presentation);
      attempt.operation = this.dependencies.kakao!.authenticate();
      let proof = await attempt.operation.result;
      attempt.operation = null;
      if (!this.ownsKakao(attempt) || !this.isCurrentHandoff(attempt.selected)) return;
      if (proof.kind === 'launch-unavailable') {
        // Only a confirmed launch failure may reuse this exact attempt's REST URL.
        attempt.presentationOwned = false;
        this.publish({ phase: 'opening-browser' });
        await this.openKakaoBrowserHandoff(authorizationUrl, binding.verifier, attempt.selected, returnTarget, attempt.epoch);
        return;
      }
      if (proof.kind === 'cancelled') {
        await this.cancelKakaoLogin(attempt.epoch);
        return;
      }
      if (proof.kind !== 'credential') throw new NativeAuthApiFailure('transport', null, null, 'observed-response');
      if (this.dependencies.now() >= Date.parse(created.expiresAt)) throw new NativeAuthApiFailure('contract');
      let completed: Awaited<ReturnType<NativeAuthApi['completeKakaoNativeLogin']>>;
      try {
        // One HTTPS submission only. Retrying means a NEW explicit login, never token replay.
        completed = await this.dependencies.api.completeKakaoNativeLogin({
          state: created.state, verifier: binding.verifier, accessToken: proof.accessToken,
        });
      } catch (error) {
        if (isOutcomeUnknownNativeAuthFailure(error)) failureReason = 'kakao-result-unknown';
        throw error;
      } finally { proof = { kind: 'cancelled' }; }
      if (!this.ownsKakao(attempt) || !this.isCurrentHandoff(attempt.selected)) return;
      if (completed.returnTarget !== returnTarget || this.dependencies.now() >= Date.parse(completed.expiresAt))
        throw new NativeAuthApiFailure('contract');
      const handoff = this.dependencies.vault.snapshot().handoff!;
      // Normal auth/consent navigation must not behave like cancelling the SDK presentation.
      attempt.presentationOwned = false;
      if (completed.kind === 'membership-ticket') {
        await this.trackKakaoStorage(attempt, this.exchangeMembership(
          { kind: completed.kind, ticket: completed.ticket, returnTarget }, handoff, attempt.epoch,
        ));
      } else {
        const digest = await this.linkDigest(completed.signupTicket);
        if (!this.ownsKakao(attempt)) return;
        await this.trackKakaoStorage(attempt, this.acceptSignupLink({
          kind: completed.kind, ticket: completed.signupTicket, expiresAt: completed.expiresAt,
          expiresAtEpochNanoseconds: parseCanonicalInstantEpochNanoseconds(completed.expiresAt), returnTarget,
        }, handoff, digest, attempt.epoch));
      }
    } catch (error) {
      if (!this.ownsKakao(attempt)) return;
      if (attempt.selected !== null && this.isCurrentHandoff(attempt.selected)) {
        const cleared = await this.trackKakaoStorage(attempt, this.clearSelectedHandoff(attempt.selected, attempt.epoch));
        if (!cleared || !this.ownsKakao(attempt)) return;
      }
      if (error instanceof NativeAuthVaultFailure) this.publishStorageUnavailable(true, retry);
      else if (isNativeAuthProblem(error, 'AUTH_ACCOUNT_DELETION_PENDING')) this.publish({ phase: 'deletion-pending' });
      else this.publishRetryable(failureReason, retry, error);
    } finally {
      if (this.kakaoAttempt === attempt) this.kakaoAttempt = null;
    }
  }

  private async performStartLogin(
    returnTarget: AuthReturnTarget,
    presentationGeneration: NativeAuthPresentationGeneration | null,
    handoffEpoch: number,
  ): Promise<void> {
    const restored =
      this.state.phase === 'login-recovery' ? this.dependencies.vault.snapshot().handoff : null;
    if (
      restored !== null &&
      !(await this.clearSelectedHandoff(handoffSelection(restored), handoffEpoch))
    )
      return;
    if (handoffEpoch !== this.handoffEpoch) return;
    this.publish({ phase: 'opening-browser' });
    let selectedHandoff: NativeAuthHandoffSelection | null = null;
    try {
      const bootstrap = await this.dependencies.api.bootstrap();
      if (handoffEpoch !== this.handoffEpoch) return;
      this.requireReadyBootstrap(bootstrap);
      const binding = await createNativeTicketBinding(this.dependencies.crypto);
      if (handoffEpoch !== this.handoffEpoch) return;
      const attempt = await this.dependencies.api.startLogin(returnTarget, binding.challenge);
      if (handoffEpoch !== this.handoffEpoch) return;
      const authorizationUrl = validateKakaoAuthorizationUrl(attempt.authorizationUrl);
      await this.dependencies.vault.saveLoginHandoff(
        binding.verifier,
        returnTarget,
        formatCanonicalInstant(this.dependencies.now()),
      );
      selectedHandoff = { verifier: binding.verifier, signupTicket: null };
      if (handoffEpoch !== this.handoffEpoch) return;
      this.bindHandoffPresentation(binding.verifier, presentationGeneration);
      await this.openKakaoBrowserHandoff(authorizationUrl, binding.verifier, selectedHandoff, returnTarget, handoffEpoch);
    } catch (error) {
      if (handoffEpoch !== this.handoffEpoch) return;
      if (selectedHandoff !== null) {
        if (
          this.callbackAcceptedFor(selectedHandoff.verifier, handoffEpoch) ||
          !this.isCurrentHandoff(selectedHandoff)
        ) {
          return;
        }
        if (!(await this.clearSelectedHandoff(selectedHandoff, handoffEpoch))) return;
        if (handoffEpoch !== this.handoffEpoch) return;
      }
      if (error instanceof NativeAuthVaultFailure) {
        this.publishStorageUnavailable(false, () =>
          this.startLogin(returnTarget, presentationGeneration),
        );
        return;
      }
      if (
        (error instanceof NativeAuthApiFailure && error.kind === 'contract') ||
        error instanceof NativeAuthUrlViolation
      ) {
        this.publish({ phase: 'terminal-error', reason: 'contract' });
        return;
      }
      this.publishRetryable(
        'browser',
        () => this.startLogin(returnTarget, presentationGeneration),
        error,
      );
    }
  }

  private async openKakaoBrowserHandoff(
    authorizationUrl: string, verifier: string, selectedHandoff: NativeAuthHandoffSelection,
    returnTarget: AuthReturnTarget, handoffEpoch: number,
  ): Promise<void> {
      this.authorizationBrowserEpoch = handoffEpoch;
      const browserResult = await this.dependencies.browser.openAuthorization(authorizationUrl, handoffEpoch);
      if (handoffEpoch !== this.handoffEpoch) return;
      if (typeof browserResult === 'object') {
        if (!this.isCurrentHandoff(selectedHandoff)) return;
        await this.handleLink(browserResult.url);
        return;
      }
      if (browserResult === 'returned') {
        // A delivered callback owns validation even before its async digest claims the handoff.
        if (this.linkFlight !== null) await this.linkFlight;
        if (handoffEpoch !== this.handoffEpoch) return;
        if (
          !this.callbackAcceptedFor(verifier, handoffEpoch) &&
          this.isCurrentHandoff(selectedHandoff) &&
          (this.state.phase === 'opening-browser' || this.state.phase === 'waiting-for-link')
        ) this.publish({ phase: 'login-recovery', returnTarget });
        return;
      }
      if (browserResult === 'cancelled') {
        // A link already delivered by the OS owns its validation window too,
        // before async boot/digest work can claim the durable verifier.
        if (this.linkFlight !== null) await this.linkFlight;
        if (handoffEpoch !== this.handoffEpoch) return;
        if (
          this.callbackAcceptedFor(verifier, handoffEpoch) ||
          !this.isCurrentHandoff(selectedHandoff) ||
          !(await this.clearSelectedHandoff(selectedHandoff, handoffEpoch))
        ) {
          return;
        }
        if (handoffEpoch !== this.handoffEpoch) return;
        await this.recoverAmbientOr(
          { phase: 'anonymous', notice: 'cancelled' },
          null,
          handoffEpoch,
        );
        return;
      }
      if (
        !this.callbackAcceptedFor(verifier, handoffEpoch) &&
        this.isCurrentHandoff(selectedHandoff) &&
        (this.state.phase === 'opening-browser' || this.state.phase === 'waiting-for-link')
      ) {
        this.publish({ phase: 'waiting-for-link' });
      }
  }

  async cancelLoginRecovery(): Promise<void> {
    if (this.state.phase !== 'login-recovery') return;
    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff === null) return;
    const handoffEpoch = ++this.handoffEpoch;
    if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) return;
    if (handoffEpoch !== this.handoffEpoch) return;
    await this.recoverAmbientOr({ phase: 'anonymous', notice: 'cancelled' }, null, handoffEpoch);
  }

  private requireReadyBootstrap(bootstrap: AuthBootstrap): asserts bootstrap is AuthBootstrap & {
    readonly enabled: true;
    readonly channelReady: true;
  } {
    if (!bootstrap.enabled || !bootstrap.channelReady) {
      throw new NativeAuthApiFailure('transport', null, null, 'observed-response');
    }
  }

  handleLink(value: string): Promise<void> {
    if (this.linkFlight !== null) {
      return this.linkFlightValue === value ? this.linkFlight : Promise.resolve();
    }
    this.linkFlightValue = value;
    const flight = this.performHandleLink(value).finally(() => {
      if (this.linkFlight === flight) {
        this.linkFlight = null;
        this.linkFlightValue = null;
      }
    });
    this.linkFlight = flight;
    return flight;
  }

  private async performHandleLink(value: string): Promise<void> {
    await this.boot();
    if (
      this.appleAttemptEpoch === this.handoffEpoch ||
      this.dependencies.vault.snapshot().handoff?.provider === 'apple'
    )
      return;
    const linkDigest = await this.linkDigest(value);
    if (this.closedLinkDigests.has(linkDigest)) return;
    let link: NativeAuthLink;
    try {
      link = parseNativeAuthLink(value, this.dependencies.callbackUri);
    } catch {
      this.publishRetryable('link', null);
      return;
    }

    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff === null || handoff.returnTarget !== link.returnTarget) {
      this.publishRetryable('link', null);
      return;
    }
    const handoffEpoch = this.handoffEpoch;
    const binding = this.captureHandoffBinding(handoff, handoffEpoch);
    if (!this.ownsHandoff(binding)) return;

    if (handoff.signup === null && !this.callbackAcceptedFor(handoff.verifier, handoffEpoch) && this.loginHandoffExpired(handoff)) {
      if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) return;
      if (handoffEpoch !== this.handoffEpoch) return;
      await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
      return;
    }

    // Callback ownership survives a retryable exchange; the browser can settle later.
    this.acceptedCallback = { verifier: handoff.verifier, handoffEpoch };
    // A validated link completes browser admission independently of its pending Promise.
    // Late completion still belongs to this epoch and cannot clear a newer loginFlight.
    if (this.authorizationBrowserEpoch === handoffEpoch) {
      this.loginFlight = null;
      try {
        void this.dependencies.browser.dismissAuthorization?.(handoffEpoch).catch(() => undefined);
      } catch {
        // Browser dismissal must not discard an accepted callback or issued session.
      }
    }
    let shouldCloseLink = true;
    if (link.kind === 'membership-ticket') {
      await this.exchangeMembership(link, handoff, handoffEpoch);
    } else if (link.kind === 'signup-policy-required') {
      shouldCloseLink = await this.acceptSignupLink(link, handoff, linkDigest, handoffEpoch);
    } else {
      await this.acceptCallbackOutcome(link, handoff, handoffEpoch);
    }
    if (shouldCloseLink) this.closedLinkDigests.add(linkDigest);
  }

  private callbackAcceptedFor(verifier: string, handoffEpoch: number): boolean {
    return (
      this.acceptedCallback?.verifier === verifier &&
      this.acceptedCallback.handoffEpoch === handoffEpoch
    );
  }

  private async linkDigest(value: string): Promise<string> {
    return encodeBase64Url(await this.dependencies.crypto.sha256(new TextEncoder().encode(value)));
  }

  private async acceptCallbackOutcome(
    link: Extract<NativeAuthLink, { readonly kind: 'outcome' }>,
    handoff: NativeAuthVaultHandoff,
    handoffEpoch: number,
  ): Promise<void> {
    if (!this.ownsHandoff(this.captureHandoffBinding(handoff, handoffEpoch))) return;
    const presentationGeneration = this.presentationGenerationForVerifier(handoff.verifier);
    if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) return;
    if (handoffEpoch !== this.handoffEpoch) return;
    if (link.outcome === 'deletion-pending') {
      await this.recoverAmbientOr({ phase: 'deletion-pending' }, null, handoffEpoch);
      return;
    }
    if (link.outcome === 'cancelled') {
      await this.recoverAmbientOr({ phase: 'anonymous', notice: 'cancelled' }, null, handoffEpoch);
      return;
    }
    if (link.outcome === 'retryable-error') {
      await this.recoverAmbientOr(
        {
          phase: 'retryable-error',
          reason: 'membership-ticket',
          canRetry: true,
          retryAt: null,
        },
        () => this.startLogin(link.returnTarget, presentationGeneration),
        handoffEpoch,
      );
      return;
    }
    await this.recoverAmbientOr(
      { phase: 'terminal-error', reason: 'account-unavailable' },
      null,
      handoffEpoch,
    );
  }

  private async acceptSignupLink(
    link: Extract<NativeAuthLink, { readonly kind: 'signup-policy-required' }>,
    handoff: NativeAuthVaultHandoff,
    linkDigest: string,
    handoffEpoch: number,
  ): Promise<boolean> {
    const binding = this.captureHandoffBinding(handoff, handoffEpoch);
    if (!this.ownsHandoff(binding)) return false;
    if (isNativeSignupExpired(link.expiresAtEpochNanoseconds, this.dependencies.now())) {
      if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) return false;
      if (handoffEpoch !== this.handoffEpoch) return false;
      await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
      return true;
    }
    if (handoff.signup !== null) {
      if (handoff.signup.ticket !== link.ticket || handoff.signup.expiresAt !== link.expiresAt) {
        this.publishRetryable('link', null);
        return true;
      }
      await this.loadSignupPolicy(handoff, handoffEpoch);
      return true;
    }
    try {
      const result = await this.dependencies.vault.saveSignupHandoff(
        link.ticket,
        link.expiresAt,
        handoffSelection(handoff),
      );
      if (!result.applied) return true;
      if (result.record.handoff === null) throw new NativeAuthVaultFailure('corrupt');
      if (handoffEpoch !== this.handoffEpoch) return false;
      await this.loadSignupPolicy(result.record.handoff, handoffEpoch);
      return true;
    } catch {
      if (!this.ownsHandoff(binding)) return false;
      this.publishStorageUnavailable(false, () => this.retrySignupLink(link, binding, linkDigest));
      return false;
    }
  }

  private async retrySignupLink(
    link: Extract<NativeAuthLink, { readonly kind: 'signup-policy-required' }>,
    binding: NativeAuthHandoffBinding,
    linkDigest: string,
  ): Promise<void> {
    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff === null || !this.ownsHandoff(binding)) return;
    if (await this.acceptSignupLink(link, handoff, linkDigest, binding.epoch)) {
      this.closedLinkDigests.add(linkDigest);
    }
  }

  private async exchangeMembership(
    link: Extract<NativeAuthLink, { readonly kind: 'membership-ticket' }>,
    handoff: NativeAuthVaultHandoff,
    handoffEpoch: number,
  ): Promise<void> {
    const ticketDigest = await this.membershipTicketDigest(link.ticket);
    if (this.closedMembershipTicketDigests.has(ticketDigest)) return;
    if (this.membershipFlight !== null) {
      if (this.pendingMembership?.ticket === link.ticket) await this.membershipFlight;
      return;
    }
    this.pendingMembership = {
      provider: handoff.provider,
      ticket: link.ticket,
      verifier: handoff.verifier,
      returnTarget: link.returnTarget,
      presentationGeneration: this.presentationGenerationForVerifier(handoff.verifier),
      handoffEpoch,
    };
    const flight = this.performMembershipExchange(this.pendingMembership, ticketDigest).finally(
      () => {
        if (this.membershipFlight === flight) this.membershipFlight = null;
      },
    );
    this.membershipFlight = flight;
    await flight;
  }

  private async membershipTicketDigest(ticket: string): Promise<string> {
    return encodeBase64Url(await this.dependencies.crypto.sha256(new TextEncoder().encode(ticket)));
  }

  private async performMembershipExchange(
    operation: PendingMembership,
    ticketDigest?: string,
  ): Promise<void> {
    if (this.retryBlockedFor('membership-ticket')) return;
    const binding: NativeAuthHandoffBinding = {
      selection: { verifier: operation.verifier, signupTicket: null },
      epoch: operation.handoffEpoch,
    };
    if (!this.ownsHandoff(binding)) return;
    this.publish({ phase: 'exchanging-ticket' });
    try {
      const tokens = await this.replayResponseUnknown(() =>
        this.dependencies.api.exchangeTicket(operation.ticket, operation.verifier),
      );
      const installed = await this.installIssuedSession(
        tokens,
        'login',
        {
          target: operation.returnTarget,
          presentationGeneration: operation.presentationGeneration,
        },
        {
          verifier: operation.verifier,
          signupTicket: null,
        },
        operation.handoffEpoch,
      );
      this.closedMembershipTicketDigests.add(
        ticketDigest ?? (await this.membershipTicketDigest(operation.ticket)),
      );
      if (this.pendingMembershipOwned(operation)) this.pendingMembership = null;
      if (!installed) return;
    } catch (error) {
      if (error instanceof NativeAuthVaultFailure) return;
      if (!this.ownsHandoff(binding)) return;
      if (await this.handleTicketFailure(error, operation)) {
        this.closedMembershipTicketDigests.add(
          ticketDigest ?? (await this.membershipTicketDigest(operation.ticket)),
        );
        if (this.pendingMembershipOwned(operation)) this.pendingMembership = null;
        return;
      }
      if (!this.ownsHandoff(binding)) return;
      this.publishRetryable(
        'membership-ticket',
        () => this.performMembershipExchange(operation),
        error,
      );
    }
  }

  private pendingMembershipOwned(operation: PendingMembership): boolean {
    return (
      this.pendingMembership?.ticket === operation.ticket &&
      this.pendingMembership.verifier === operation.verifier &&
      this.pendingMembership.handoffEpoch === operation.handoffEpoch
    );
  }

  private async handleTicketFailure(
    error: unknown,
    operation: PendingMembership,
  ): Promise<boolean> {
    if (!isNativeAuthProblem(error)) {
      if (
        (error instanceof NativeAuthApiFailure && error.kind === 'contract') ||
        error instanceof NativeAuthUrlViolation
      ) {
        this.publish({ phase: 'terminal-error', reason: 'contract' });
        return true;
      }
      return false;
    }
    const code = error.problem.code;
    const selected: NativeAuthHandoffSelection = {
      verifier: operation.verifier,
      signupTicket: null,
    };
    if (code === 'AUTH_ACCOUNT_DELETION_PENDING') {
      if (
        !(await this.applySelectedCleanup(
          projectAccountDeletionPendingAction('native-ticket', 'native').cleanup,
          selected,
          operation.handoffEpoch,
        ))
      )
        return true;
      if (operation.handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr({ phase: 'deletion-pending' }, null, operation.handoffEpoch);
      return true;
    }
    if (code === 'AUTH_INTERNAL_RETRYABLE') {
      if (
        !(await this.applySelectedCleanup(
          projectAuthInternalRetryableAction('native-ticket', 'native').cleanup,
          selected,
          operation.handoffEpoch,
        ))
      )
        return true;
      await this.recoverAmbientOr(
        {
          phase: 'retryable-error',
          reason: 'membership-ticket',
          canRetry: true,
          retryAt: null,
          ...(operation.provider === 'apple' ? { retryAction: 'apple-login' as const } : {}),
        },
        () =>
          operation.provider === 'apple'
            ? this.startAppleLogin(operation.returnTarget, operation.presentationGeneration)
            : this.startLogin(operation.returnTarget, operation.presentationGeneration),
        operation.handoffEpoch,
      );
      return true;
    }
    if (code === 'AUTH_ACCOUNT_DISABLED') {
      if (
        !(await this.applySelectedCleanup(
          'native-login-handoff-only',
          selected,
          operation.handoffEpoch,
        ))
      )
        return true;
      if (operation.handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr(
        { phase: 'terminal-error', reason: 'account-unavailable' },
        null,
        operation.handoffEpoch,
      );
      return true;
    }
    if (
      code === 'AUTH_TICKET_INVALID' ||
      code === 'AUTH_TICKET_EXPIRED' ||
      code === 'AUTH_TICKET_REPLAYED'
    ) {
      if (
        !(await this.applySelectedCleanup(
          projectAuthProblemAction(code, 'native').cleanup,
          selected,
          operation.handoffEpoch,
        ))
      )
        return true;
      if (operation.handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr(
        { phase: 'terminal-error', reason: 'ticket-terminal' },
        null,
        operation.handoffEpoch,
      );
      return true;
    }
    if (code === 'AUTH_RATE_LIMITED' || code === 'AUTH_PROVIDER_UNAVAILABLE') return false;
    this.publish({ phase: 'terminal-error', reason: 'contract' });
    return true;
  }

  private async loadSignupPolicy(
    handoff: NativeAuthVaultHandoff,
    handoffEpoch = this.handoffEpoch,
  ): Promise<void> {
    if (this.retryBlockedFor('signup-policy')) return;
    if (handoff.signup === null) return;
    const binding = this.captureHandoffBinding(handoff, handoffEpoch);
    if (!this.ownsHandoff(binding)) return;
    const expiry = parseCanonicalInstantEpochNanoseconds(handoff.signup.expiresAt);
    if (isNativeSignupExpired(expiry, this.dependencies.now())) {
      if (!(await this.clearSelectedHandoff(binding.selection, handoffEpoch))) return;
      if (handoffEpoch !== this.handoffEpoch) return;
      await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
      return;
    }
    try {
      this.provider = handoff.provider ?? 'kakao';
      const bootstrap = await (handoff.provider === 'apple'
        ? this.dependencies.api.appleBootstrap()
        : this.dependencies.api.bootstrap());
      if (handoff.provider === 'apple') {
        if (!bootstrap.enabled || bootstrap.policy === null)
          throw new NativeAuthApiFailure('contract');
      } else this.requireReadyBootstrap(bootstrap);
      if (!this.ownsHandoff(binding)) return;
      this.publish({
        phase: 'signup-policy-required',
        ...(handoff.provider === 'apple' ? { canComplete: bootstrap.channelReady } : {}),
        policy: this.policyView(bootstrap.policy),
        expiresAt: handoff.signup.expiresAt,
      });
    } catch (error) {
      if (!this.ownsHandoff(binding)) return;
      if (
        (error instanceof NativeAuthApiFailure && error.kind === 'contract') ||
        error instanceof NativeAuthUrlViolation
      ) {
        this.publish({ phase: 'terminal-error', reason: 'contract' });
        return;
      }
      this.publishRetryable(
        'signup-policy',
        () => this.loadSignupPolicy(handoff, handoffEpoch),
        error,
      );
    }
  }

  private policyView(policy: AuthPolicyMetadata): NativeAuthPolicyView {
    return {
      ...policy,
      ...createNativePolicyLinks(policy, this.dependencies.webOrigin),
    };
  }

  async completeSignup(accepted: boolean): Promise<void> {
    if (this.appleCleanupPending || !accepted || this.signupFlight !== null) return;
    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff?.signup === null || handoff?.signup === undefined) {
      this.publish({ phase: 'terminal-error', reason: 'signup-terminal' });
      return;
    }
    const selectedHandoffEpoch = this.handoffEpoch;
    const expiry = parseCanonicalInstantEpochNanoseconds(handoff.signup.expiresAt);
    if (isNativeSignupExpired(expiry, this.dependencies.now())) {
      if (!(await this.clearSelectedHandoff(handoffSelection(handoff), selectedHandoffEpoch)))
        return;
      if (selectedHandoffEpoch !== this.handoffEpoch) return;
      await this.recoverAmbientOr(
        { phase: 'anonymous', notice: 'expired' },
        null,
        selectedHandoffEpoch,
      );
      return;
    }
    const policy =
      this.state.phase === 'signup-policy-required' && this.state.canComplete !== false
        ? this.state.policy
        : null;
    if (policy === null) return;
    const acceptance: AuthPolicyAcceptance = {
      termsVersion: policy.termsVersion,
      privacyVersion: policy.privacyVersion,
      accepted: true,
    };
    const presentationGeneration = this.presentationGenerationForVerifier(handoff.verifier);
    const handoffEpoch = ++this.handoffEpoch;
    const flight = this.performSignupCompletion(
      handoff,
      acceptance,
      presentationGeneration,
      handoffEpoch,
    ).finally(() => {
      if (this.signupFlight === flight) this.signupFlight = null;
    });
    this.signupFlight = flight;
    await flight;
  }

  private async performSignupCompletion(
    handoff: NativeAuthVaultHandoff,
    acceptance: AuthPolicyAcceptance,
    presentationGeneration: NativeAuthPresentationGeneration | null,
    handoffEpoch: number,
  ): Promise<void> {
    if (this.retryBlockedFor('signup-completion')) return;
    if (handoff.signup === null) return;
    const binding = this.captureHandoffBinding(handoff, handoffEpoch);
    if (!this.ownsHandoff(binding)) return;
    this.publish({ phase: 'completing-signup' });
    try {
      const tokens = await this.replayResponseUnknown(() =>
        this.dependencies.api.completeSignup(handoff.signup!.ticket, handoff.verifier, acceptance),
      );
      await this.installIssuedSession(
        tokens,
        'signup',
        { target: handoff.returnTarget, presentationGeneration },
        handoffSelection(handoff),
        handoffEpoch,
      );
    } catch (error) {
      if (error instanceof NativeAuthVaultFailure) return;
      if (!this.ownsHandoff(binding)) return;
      if (await this.handleSignupFailure(error, handoff, presentationGeneration, handoffEpoch))
        return;
      if (!this.ownsHandoff(binding)) return;
      this.publishRetryable(
        'signup-completion',
        () =>
          this.performSignupCompletion(handoff, acceptance, presentationGeneration, handoffEpoch),
        error,
      );
    }
  }

  private async handleSignupFailure(
    error: unknown,
    handoff: NativeAuthVaultHandoff,
    presentationGeneration: NativeAuthPresentationGeneration | null,
    handoffEpoch: number,
  ): Promise<boolean> {
    if (!isNativeAuthProblem(error)) {
      if (error instanceof NativeAuthApiFailure && error.kind === 'contract') {
        this.publish({ phase: 'terminal-error', reason: 'contract' });
        return true;
      }
      return false;
    }
    const code = error.problem.code;
    if (
      code === 'AUTH_POLICY_VERSION_STALE' ||
      (handoff.provider === 'apple' &&
        (code === 'AUTH_DISABLED' || code === 'AUTH_CHANNEL_DISABLED'))
    ) {
      await this.loadSignupPolicy(handoff, handoffEpoch);
      return true;
    }
    if (code === 'AUTH_ACCOUNT_DELETION_PENDING') {
      if (
        !(await this.applySelectedCleanup(
          projectAccountDeletionPendingAction('signup-continuation', 'native').cleanup,
          handoffSelection(handoff),
          handoffEpoch,
        ))
      )
        return true;
      if (handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr({ phase: 'deletion-pending' }, null, handoffEpoch);
      return true;
    }
    if (code === 'AUTH_INTERNAL_RETRYABLE') {
      if (
        !(await this.applySelectedCleanup(
          projectAuthInternalRetryableAction('signup-continuation', 'native').cleanup,
          handoffSelection(handoff),
          handoffEpoch,
        ))
      )
        return true;
      await this.recoverAmbientOr(
        {
          phase: 'retryable-error',
          reason: 'signup-completion',
          canRetry: true,
          retryAt: null,
          ...(handoff.provider === 'apple' ? { retryAction: 'apple-login' as const } : {}),
        },
        () =>
          handoff.provider === 'apple'
            ? this.startAppleLogin(handoff.returnTarget, presentationGeneration)
            : this.startLogin(handoff.returnTarget, presentationGeneration),
        handoffEpoch,
      );
      return true;
    }
    if (code === 'AUTH_ACCOUNT_DISABLED') {
      if (
        !(await this.applySelectedCleanup(
          projectAuthAccountDisabledAction('signup-continuation', 'native').cleanup,
          handoffSelection(handoff),
          handoffEpoch,
        ))
      )
        return true;
      if (handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr(
        { phase: 'terminal-error', reason: 'account-unavailable' },
        null,
        handoffEpoch,
      );
      return true;
    }
    if (
      code === 'AUTH_SIGNUP_CONTINUATION_INVALID' ||
      code === 'AUTH_SIGNUP_CONTINUATION_EXPIRED' ||
      code === 'AUTH_SIGNUP_CONTINUATION_REPLAYED'
    ) {
      if (
        !(await this.applySelectedCleanup(
          projectAuthProblemAction(code, 'native').cleanup,
          handoffSelection(handoff),
          handoffEpoch,
        ))
      )
        return true;
      if (handoffEpoch !== this.handoffEpoch) return true;
      await this.recoverAmbientOr(
        { phase: 'terminal-error', reason: 'signup-terminal' },
        null,
        handoffEpoch,
      );
      return true;
    }
    if (code === 'AUTH_RATE_LIMITED' || code === 'AUTH_PROVIDER_UNAVAILABLE') return false;
    // Request-invalid is never widened to credential invalid; preserve the exact handoff.
    if (code === 'AUTH_REQUEST_INVALID') {
      this.publish({ phase: 'terminal-error', reason: 'contract' });
      return true;
    }
    this.publish({ phase: 'terminal-error', reason: 'contract' });
    return true;
  }

  cancelSignup(): Promise<void> {
    if (this.signupCancelFlight !== null) return this.signupCancelFlight;
    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff?.signup === null || handoff?.signup === undefined) return Promise.resolve();
    const handoffEpoch = ++this.handoffEpoch;
    const flight = this.performSignupCancel(handoff, handoffEpoch).finally(() => {
      if (this.signupCancelFlight === flight) this.signupCancelFlight = null;
    });
    this.signupCancelFlight = flight;
    return flight;
  }

  private async performSignupCancel(
    handoff: NativeAuthVaultHandoff,
    handoffEpoch: number,
  ): Promise<void> {
    if (this.retryBlockedFor('signup-completion')) return;
    if (handoff.signup === null) return;
    const binding = this.captureHandoffBinding(handoff, handoffEpoch);
    if (!this.ownsHandoff(binding)) return;
    try {
      await this.dependencies.api.cancelSignup(handoff.signup.ticket, handoff.verifier);
      if (!this.ownsHandoff(binding)) return;
      if (!(await this.clearSelectedHandoff(binding.selection, handoffEpoch))) return;
      if (handoffEpoch !== this.handoffEpoch) return;
      await this.recoverAmbientOr({ phase: 'anonymous', notice: 'cancelled' }, null, handoffEpoch);
    } catch (error) {
      if (!this.ownsHandoff(binding)) return;
      if (
        isNativeAuthProblem(error, 'AUTH_SIGNUP_CONTINUATION_INVALID') ||
        isNativeAuthProblem(error, 'AUTH_SIGNUP_CONTINUATION_EXPIRED') ||
        isNativeAuthProblem(error, 'AUTH_SIGNUP_CONTINUATION_REPLAYED')
      ) {
        if (!(await this.clearSelectedHandoff(binding.selection, handoffEpoch))) return;
        if (handoffEpoch !== this.handoffEpoch) return;
        await this.recoverAmbientOr(
          { phase: 'anonymous', notice: 'cancelled' },
          null,
          handoffEpoch,
        );
        return;
      }
      this.publishRetryable(
        'signup-completion',
        () => this.performSignupCancel(handoff, handoffEpoch),
        error,
      );
    }
  }

  private async replayResponseUnknown<T>(operation: () => Promise<T>): Promise<T> {
    try {
      return await operation();
    } catch (error) {
      if (!isOutcomeUnknownNativeAuthFailure(error)) throw error;
      // One bounded sequential replay. The closure retains the same ticket/verifier or
      // refresh request ID; observed HTTP status never enters this branch.
      return operation();
    }
  }

  private async installIssuedSession(
    tokens: NativeSessionTokens,
    source: 'login' | 'signup',
    returnBinding: NativeAuthReturnBinding,
    selectedHandoff: NativeAuthHandoffSelection,
    handoffEpoch: number,
  ): Promise<boolean> {
    if (handoffEpoch !== this.handoffEpoch || !this.isCurrentHandoff(selectedHandoff)) {
      await this.retireResidualSession(tokens.accessToken, null);
      return false;
    }
    const appleHandoff = this.dependencies.vault.snapshot().handoff?.provider === 'apple';
    let applied: boolean;
    try {
      // One vault write installs the refresh successor and retires the selected handoff.
      applied = (await this.dependencies.vault.saveIssuedSession(tokens, selectedHandoff)).applied;
    } catch {
      await this.handleIssuedSessionWriteFailure(tokens, selectedHandoff, handoffEpoch);
      throw new NativeAuthVaultFailure('unavailable');
    }
    if (!applied) {
      await this.retireResidualSession(tokens.accessToken, null);
      return false;
    }
    if (handoffEpoch !== this.handoffEpoch) {
      await this.retireStaleRefreshSuccess(tokens);
      return false;
    }
    if (!this.isCurrentRefresh({ refreshToken: tokens.refreshToken, pendingRequestId: null })) {
      await this.retireResidualSession(tokens.accessToken, null);
      return false;
    }
    this.releaseHandoffPresentation(selectedHandoff.verifier);
    this.setSession(tokens);
    this.appleIssuedSessionAccess = appleHandoff ? tokens.accessToken : null;
    await this.confirmCurrentSession(returnBinding);
    if (source === 'signup') this.pendingMembership = null;
    return true;
  }

  private async selfAbortAccess(accessToken: string): Promise<boolean> {
    let revoked = false;
    try {
      await this.dependencies.api.logout(accessToken, 'current');
      revoked = true;
    } catch {
      // Best effort. No credential or identifier is logged.
    }
    return revoked;
  }

  private async handleIssuedSessionWriteFailure(
    tokens: NativeSessionTokens,
    selection: NativeAuthHandoffSelection,
    handoffEpoch: number,
  ): Promise<void> {
    const completed = await this.retireResidualSession(tokens.accessToken, {
      kind: 'handoff',
      selection,
    });
    if (!completed || handoffEpoch !== this.handoffEpoch) {
      return;
    }
    if (
      this.pendingMembership?.verifier === selection.verifier &&
      selection.signupTicket === null
    ) {
      this.pendingMembership = null;
    }
    this.publishStorageUnavailable(true);
  }

  private residualSelectionCurrent(selection: NativeAuthResidualSelection): boolean {
    return selection.kind === 'handoff'
      ? this.isCurrentHandoff(selection.selection)
      : this.isCurrentRefresh(selection.selection);
  }

  private async clearResidualSelection(selection: NativeAuthResidualSelection): Promise<boolean> {
    if (!this.residualSelectionCurrent(selection)) return true;
    try {
      if (selection.kind === 'handoff') {
        const applied = (await this.dependencies.vault.clearSelectedHandoff(selection.selection))
          .applied;
        if (applied) this.releaseHandoffPresentation(selection.selection.verifier);
        return applied;
      }
      return (await this.dependencies.vault.clearSelectedRefresh(selection.selection)).applied;
    } catch {
      return false;
    }
  }

  private async retireResidualSession(
    accessToken: string,
    selection: NativeAuthResidualSelection | null,
  ): Promise<boolean> {
    let operation = this.residualCleanupLedger.get(accessToken);
    if (operation === undefined) {
      operation = {
        accessToken,
        selection,
        revokePending: true,
        localCleanupPending: selection !== null,
      };
      this.residualCleanupLedger.set(accessToken, operation);
    }
    await this.advanceResidualCleanup(operation);
    if (!operation.revokePending && !operation.localCleanupPending) {
      this.residualCleanupLedger.delete(accessToken);
      this.syncResidualRecovery();
      return true;
    }
    this.syncResidualRecovery();
    return false;
  }

  private async advanceResidualCleanup(operation: NativeAuthResidualOperation): Promise<void> {
    if (operation.revokePending && (await this.selfAbortAccess(operation.accessToken))) {
      operation.revokePending = false;
    }
    if (operation.localCleanupPending) {
      const cleared =
        operation.selection === null
          ? true
          : await this.clearResidualSelection(operation.selection);
      if (cleared) operation.localCleanupPending = false;
    }
  }

  private residualCleanupHead(): NativeAuthResidualOperation | null {
    return (
      (this.residualCleanupLedger.values().next().value as
        NativeAuthResidualOperation | undefined) ?? null
    );
  }

  private syncResidualRecovery(): void {
    const head = this.residualCleanupHead();
    this.publishResidualRecovery(
      head === null
        ? null
        : head.revokePending
          ? { phase: 'residual-session-warning', canRetryCleanup: true }
          : { phase: 'residual-storage-cleanup', canRetryCleanup: true },
    );
  }

  retryResidualCleanup(): Promise<void> {
    if (this.residualRetryFlight !== null) return this.residualRetryFlight;
    const operation = this.residualCleanupHead();
    if (operation === null) return Promise.resolve();
    const flight = this.performResidualCleanupRetry(operation).finally(() => {
      if (this.residualRetryFlight === flight) this.residualRetryFlight = null;
    });
    this.residualRetryFlight = flight;
    return flight;
  }

  private async performResidualCleanupRetry(operation: NativeAuthResidualOperation): Promise<void> {
    await this.advanceResidualCleanup(operation);
    if (operation.revokePending || operation.localCleanupPending) {
      this.syncResidualRecovery();
      return;
    }
    this.residualCleanupLedger.delete(operation.accessToken);
    this.syncResidualRecovery();
    if (this.residualCleanupHead() !== null) return;
    this.bootFlight = null;
    await this.boot();
  }

  private async confirmCurrentSession(returnBinding: NativeAuthReturnBinding): Promise<void> {
    if (this.retryBlockedFor('session-confirmation')) return;
    const binding = this.captureSessionBinding();
    if (binding === null) return;
    this.publish({ phase: 'confirming-session' });
    try {
      await this.dependencies.api.confirm(binding.accessToken);
      if (!this.ownsSession(binding)) return;
      await this.loadAccount(returnBinding);
    } catch (error) {
      if (!this.ownsSession(binding)) return;
      if (this.isAccessRefreshProblem(error)) {
        this.deferredReturn = {
          ...returnBinding,
          ownerAccessToken: binding.accessToken,
        };
        await this.refreshSession();
        return;
      }
      if (
        isNativeAuthProblem(error, 'AUTH_SESSION_CONFIRMATION_REQUIRED') ||
        (error instanceof NativeAuthApiFailure && error.kind === 'transport')
      ) {
        this.publishRetryable(
          'session-confirmation',
          () => this.confirmCurrentSession(returnBinding),
          error,
        );
        return;
      }
      await this.handleAuthenticatedFailure(
        error,
        () => this.confirmCurrentSession(returnBinding),
        binding,
      );
    }
  }

  private async loadAccount(
    returnBinding: NativeAuthReturnBinding | null,
    allowRefresh = true,
    canPublish: () => boolean = () => true,
  ): Promise<NativeAuthAccountLoadOutcome> {
    if (this.retryBlockedFor('account')) return 'stale';
    const binding = this.captureSessionBinding();
    if (binding === null) return 'stale';
    try {
      const account = await this.dependencies.api.me(binding.accessToken);
      if (!this.ownsSession(binding) || !canPublish()) return 'stale';
      await this.publishAccount(account, returnBinding, binding, canPublish);
      return this.ownsSession(binding) ? 'completed' : 'stale';
    } catch (error) {
      if (!this.ownsSession(binding) || !canPublish()) return 'stale';
      if (allowRefresh && this.isAccessRefreshProblem(error)) {
        if (returnBinding !== null) {
          this.deferredReturn = {
            ...returnBinding,
            ownerAccessToken: binding.accessToken,
          };
        }
        const refresh = await this.refreshWithOutcome();
        return refresh.kind === 'deletion-pending' ? 'deletion-pending' : 'completed';
      }
      if (this.publishDeletionPending(error)) return 'deletion-pending';
      await this.handleAuthenticatedFailure(
        error,
        () => this.loadAccount(returnBinding, allowRefresh).then(() => undefined),
        binding,
        canPublish,
      );
      return 'completed';
    }
  }

  private async publishAccount(
    account: AuthenticatedAccount,
    returnBinding: NativeAuthReturnBinding | null,
    binding: NativeAuthSessionBinding,
    canPublish: () => boolean = () => true,
  ): Promise<void> {
    if (!this.ownsSession(binding) || !canPublish()) return;
    if (this.pendingAppleRevocationRefresh === this.session?.refreshToken) {
      this.pendingAppleRevocationRefresh = null;
      if (account.provider === 'apple') {
        // This event predates any newer login handoff: clean only the restored owner.
        await this.cleanupAppleRevocation(binding, null, false);
        return;
      }
    }
    this.appleIssuedSessionAccess = null;
    this.sessionProvider = account.provider;
    this.provider = account.provider;
    if (account.policyAcceptanceRequired) {
      try {
        const bootstrap = await (account.provider === 'apple'
          ? this.dependencies.api.appleBootstrap()
          : this.dependencies.api.bootstrap());
        if (!this.ownsSession(binding) || !canPublish()) return;
        if (account.provider === 'kakao') this.requireReadyBootstrap(bootstrap);
        else if (!bootstrap.enabled || bootstrap.policy === null)
          throw new NativeAuthApiFailure('contract');
        if (returnBinding !== null) {
          this.deferredReturn = {
            ...returnBinding,
            ownerAccessToken: binding.accessToken,
          };
        }
        this.publish({ phase: 'policy-required', policy: this.policyView(bootstrap.policy) });
      } catch (error) {
        if (!this.ownsSession(binding) || !canPublish()) return;
        if (
          (error instanceof NativeAuthApiFailure && error.kind === 'contract') ||
          error instanceof NativeAuthUrlViolation
        ) {
          this.publish({ phase: 'terminal-error', reason: 'contract' });
          return;
        }
        this.publishRetryable(
          'account',
          () => this.loadAccount(returnBinding).then(() => undefined),
          error,
        );
      }
      return;
    }
    if (!this.ownsSession(binding) || !canPublish()) return;
    this.publish({ phase: 'authenticated', policyAcceptanceRequired: false });
    const deferredBinding =
      this.deferredReturn?.ownerAccessToken === binding.accessToken
        ? {
            target: this.deferredReturn.target,
            presentationGeneration: this.deferredReturn.presentationGeneration,
          }
        : null;
    const navigationBinding = returnBinding ?? deferredBinding;
    if (navigationBinding === null || !this.ownsSession(binding)) return;
    if (this.residualCleanupHead() !== null) {
      if (returnBinding !== null) {
        this.deferredReturn = {
          ...returnBinding,
          ownerAccessToken: binding.accessToken,
        };
      }
      return;
    }
    this.deferredReturn = null;
    this.returnHandler?.(navigationBinding);
  }

  async savePlaceCards(
    request: SavedPlaceCardSaveRequest,
    signal: AbortSignal,
  ): Promise<AuthenticatedNativeSavedPlaceCardRequestResult> {
    try {
      const result = await this.withSessionBearerRetry(
        async (accessToken) => {
          const response = await this.dependencies.savedPlaceRequester.request(
            accessToken,
            request,
            signal,
          );
          if (response.kind === 'auth-problem') {
            throw new NativeAuthApiFailure('problem', response.problem, response.retryAfterSeconds);
          }
          return response;
        },
        false,
        null,
        {
          explicitRefreshRetry: true,
          preserveRefreshFailure: true,
        },
      );
      return result.value;
    } catch (error) {
      if (error instanceof AuthenticatedNativeSavedPlaceCardRequestAborted) throw error;
      if (signal.aborted) throw new AuthenticatedNativeSavedPlaceCardRequestAborted();
      if (error instanceof NativeAuthBoundFailure) {
        const failure = await this.savedPlaceBoundFailure(error.failure, error.binding);
        return error.terminalRemediation === undefined || failure.kind !== 'failure'
          ? failure
          : { ...failure, terminalRemediation: error.terminalRemediation };
      }
      if (error instanceof NativeAuthStateAlreadyPublished) {
        return this.savedPlaceAuthTransportFailure();
      }
      if (error instanceof NativeAuthApiFailure && error.kind === 'contract') {
        return {
          kind: 'failure',
          completion: {
            kind: 'auth-action',
            action: projectAuthProblemAction('AUTH_ACCESS_MISSING', 'native'),
          },
        };
      }
      return this.savedPlaceAuthTransportFailure();
    }
  }

  /** Typed place results are observed only AFTER the request's principal/foreground fence. */
  private observePlaceResult(result: unknown): boolean {
    this.getPlaceContract();
    if (this.getPlaceProfile() !== 'NAVER_V1' || result === null || typeof result !== 'object') return true;
    const response = result as { problem?: { code?: unknown }; kind?: unknown; value?: unknown; response?: unknown };
    const code = response.problem?.code;
    if (code === 'PLACE_DATA_EPOCH_EXPIRED' || code === 'PLACE_CAPABILITY_UNAVAILABLE' || code === 'PLACE_DATA_EPOCH_CHANGED' || code === 'PLACE_DATA_RIGHTS_UNAVAILABLE' || code === 'PLACE_CONTRACT_RETIRED') {
      if (this.placeProjectionDenied) return true;
      this.pendingNaverHandoff = null;
      this.placeProjectionDenied = true;
      this.placeDataEpoch = null; this.savedPlacePrincipalEpoch += 1; this.placeProjectionGeneration += 1;
      this.listeners.forEach(listener => listener());
      return true;
    }
    if (response.kind !== 'success') return true;
    const value = response.value ?? response.response;
    if (value === null || typeof value !== 'object' || !('dataEpoch' in value)) return true;
    const epoch = value.dataEpoch;
    if (typeof epoch !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(epoch)) return false;
    const previous = this.placeDataEpoch; this.placeDataEpoch = epoch; this.placeProjectionDenied = false;
    if (previous !== null && previous !== epoch) {
      this.pendingNaverHandoff = null;
      this.savedPlacePrincipalEpoch += 1; this.placeProjectionGeneration += 1;
      this.listeners.forEach(listener => listener());
      return false;
    }
    if (previous === null) this.listeners.forEach(listener => listener());
    return true;
  }

  /** Bind each call to a private principal. Token refresh may continue the same lineage only. */
  private async requestSavedPlacePrivate<T>(
    signal: AbortSignal,
    perform: (accessToken: string) => Promise<
      | T
      | {
          readonly kind: 'auth';
          readonly problem: AuthProblem;
          readonly retryNotBeforeEpochMs: number | null;
        }
    >,
    unavailable: T,
    unavailableAfterDispatch: T = unavailable,
    alreadyRecovered = false,
    successorRetryUsed = false,
    projectionIndependent = false,
    allowSuccessorAuthReplay: (problem: AuthProblem) => boolean = () => true,
  ): Promise<
    | T
    | {
        readonly kind: 'auth';
        readonly problem: AuthProblem;
        readonly retryNotBeforeEpochMs: number | null;
      }
  > {
    const binding = this.captureSessionBinding();
    const epoch = this.savedPlacePrincipalEpoch;
    const lineage = this.savedPlaceSessionLineage;
    const projectionContext = this.getPlaceProjectionContext();
    const projectionGeneration = this.placeProjectionGeneration;
    // Wallet/customization requests share authentication fences but never the provider-data generation.
    const currentOperationEpoch = () => epoch + (projectionIndependent ? this.placeProjectionGeneration - projectionGeneration : 0);
    const owns = () => this.ownsSavedPlaceDetailOperation(currentOperationEpoch(), lineage) &&
      (projectionIndependent || projectionContext === this.getPlaceProjectionContext());
    if (
      signal.aborted ||
      binding === null ||
      !this.principalBindingsActive ||
      this.state.phase !== 'authenticated'
    )
      return unavailable;
    const result = await perform(binding.accessToken);
    if (signal.aborted || !owns())
      return unavailableAfterDispatch;
    if (!projectionIndependent && !this.observePlaceResult(result)) return unavailableAfterDispatch;
    if (
      typeof result !== 'object' ||
      result === null ||
      !('kind' in result) ||
      result.kind !== 'auth'
    )
      return result;
    const authResult = result as {
      readonly kind: 'auth';
      readonly problem: AuthProblem;
      readonly retryNotBeforeEpochMs: number | null;
    };
    if (!this.ownsSession(binding)) {
      // A parallel request may have completed the shared refresh while this old-token request
      // was still in flight. The principal lineage still owns it, so consume the installed
      // successor with one bounded replay instead of dropping the late 401 as transport.
      return !allowSuccessorAuthReplay(authResult.problem) ? authResult : successorRetryUsed
        ? unavailableAfterDispatch
        : this.requestSavedPlacePrivate(
            signal,
            perform,
            unavailable,
            unavailableAfterDispatch,
            true,
            true,
            projectionIndependent,
            allowSuccessorAuthReplay,
          );
    }
    await this.savedPlaceBoundFailure(
      new NativeAuthApiFailure(
        'problem',
        authResult.problem,
        authResult.retryNotBeforeEpochMs === null ? null : 60,
      ),
      binding,
    );
    if (signal.aborted || !owns())
      return unavailableAfterDispatch;
    const projection = projectSavedPlaceLibraryAuthAction(
      projectAuthProblemAction(authResult.problem.code, 'native'),
      {
        channel: 'native',
        alreadyRanAutomaticAuth: alreadyRecovered,
        retryNotBeforeEpochMs: authResult.retryNotBeforeEpochMs,
      },
    );
    if (projection.result === 'auto-auth-once') {
      const recovered =
        projection.operation === 'refresh'
          ? await this.refreshSavedPlaceSession(currentOperationEpoch())
          : await this.reloadSavedPlaceSession(currentOperationEpoch());
      if (
        recovered === 'completed' &&
        !signal.aborted &&
        owns()
      ) {
        return this.requestSavedPlacePrivate(
          signal,
          perform,
          unavailable,
          unavailableAfterDispatch,
          true,
          false,
          projectionIndependent,
          allowSuccessorAuthReplay,
        );
      }
    }
    return authResult;
  }

  private waitForCourseRefresh(signal: AbortSignal): Promise<boolean> | null {
    const flight = this.state.phase === 'refreshing' ? this.refreshFlight : null;
    if (flight === null) return null;
    if (signal.aborted) return Promise.resolve(false);
    const epoch = this.savedPlacePrincipalEpoch,
      lineage = this.savedPlaceSessionLineage;
    return flight.then(
      () => !signal.aborted && this.ownsSavedPlaceDetailOperation(epoch, lineage),
      () => false,
    );
  }

  cancelPreferenceRequest(): void {
    this.preferenceFlight?.abort();
    this.preferenceFlight = null;
  }

  async requestRecommendationPreference(request: NativePreferenceRequest, signal: AbortSignal,
    onDispatched: () => void = () => undefined): Promise<NativePreferenceResult> {
    if (request.kind === 'write' && !validNativePreference(request.preferenceText)) return { kind: 'invalid' };
    const snapshot: NativePreferenceRequest = Object.freeze(request.kind === 'read' ? { kind: 'read' } :
      { kind: 'write', preferenceText: normalizeNativePreference(request.preferenceText) });
    this.cancelPreferenceRequest();
    const requester = this.dependencies.preferenceRequester;
    if (!requester) return { kind: 'unavailable', outcomeUnknown: false };
    const controller = new AbortController(); this.preferenceFlight = controller;
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const epoch = this.savedPlacePrincipalEpoch, owner = this.getCourseOwnerGeneration();
    const current = () => this.savedPlacePrincipalEpoch === epoch && this.getCourseOwnerGeneration() === owner &&
      this.principalBindingsActive && this.preferenceFlight === controller;
    const unsubscribe = this.subscribe(() => { if (!current()) abort(); });
    let dispatched = false;
    const cancelled = (): NativePreferenceResult => ({ kind: 'transport', reason: 'aborted', outcomeUnknown: snapshot.kind === 'write' && dispatched });
    try {
      const waiting = this.waitForCourseRefresh(controller.signal);
      if (waiting !== null && !(await waiting)) return cancelled();
      if (controller.signal.aborted || !current()) return cancelled();
      let dispatches = 0;
      const result = await this.requestSavedPlacePrivate<NativePreferenceResult>(controller.signal,
        token => ++dispatches <= 2 ? requester.request(token, snapshot, controller.signal, () => {
          dispatched = true; onDispatched();
        }) : Promise.resolve(cancelled()),
        { kind: 'auth-required' }, { kind: 'transport', reason: 'aborted', outcomeUnknown: snapshot.kind === 'write' },
        false, false, false, problem => {
          const next = projectAuthProblemAction(problem.code, 'native').next;
          return next === 'refresh-once' || next === 'reload-session-once';
        });
      if (!current() || controller.signal.aborted) return cancelled();
      if (result.kind === 'auth' && projectAuthProblemAction(result.problem.code, 'native').next === 'show-policy-consent')
        await this.prepareSavedPlacePolicyConsent(epoch, 'me');
      return current() && !controller.signal.aborted ? result : cancelled();
    } finally {
      unsubscribe(); signal.removeEventListener('abort', abort);
      if (this.preferenceFlight === controller) this.preferenceFlight = null;
    }
  }

  cancelRecommendationRequest(): void {
    this.recommendationFlight?.abort();
    this.recommendationFlight = null;
  }

  async requestRecommendation(input: NativeRecommendationInput, signal: AbortSignal): Promise<NativeRecommendationResult> {
    this.cancelRecommendationRequest();
    this.cancelPreferenceRequest();
    const prepared = validateNativeRecommendationInput(input);
    if (!prepared.valid) return { kind: 'invalid', field: prepared.field };
    const requester = this.dependencies.recommendationRequester;
    if (!requester) return { kind: 'unavailable' };
    const controller = new AbortController();
    this.recommendationFlight = controller;
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const epoch = this.savedPlacePrincipalEpoch;
    const owner = this.getCourseOwnerGeneration();
    const current = () => this.savedPlacePrincipalEpoch === epoch && this.getCourseOwnerGeneration() === owner &&
      this.principalBindingsActive && this.recommendationFlight === controller;
    const unsubscribe = this.subscribe(() => { if (!current()) abort(); });
    const cancelled = { kind: 'transport', reason: 'aborted' } as const;
    try {
      const waiting = this.waitForCourseRefresh(controller.signal);
      if (waiting !== null && !(await waiting)) return cancelled;
      if (controller.signal.aborted || !current()) return cancelled;
      // Only definitive Auth rejection may replay once with a recovered credential.
      let dispatches = 0;
      const result = await this.requestSavedPlacePrivate<NativeRecommendationResult>(
        controller.signal,
        token => ++dispatches <= 2 ? requester.request(token, prepared.value, controller.signal) : Promise.resolve(cancelled),
        { kind: 'auth-required' }, cancelled, false, false, false,
        problem => {
          const next = projectAuthProblemAction(problem.code, 'native').next;
          return next === 'refresh-once' || next === 'reload-session-once';
        },
      );
      if (!current() || controller.signal.aborted) return cancelled;
      if (result.kind === 'auth' && projectAuthProblemAction(result.problem.code, 'native').next === 'show-policy-consent') {
        await this.prepareSavedPlacePolicyConsent(epoch, 'me');
      }
      return current() && !controller.signal.aborted ? result : cancelled;
    } finally {
      unsubscribe();
      signal.removeEventListener('abort', abort);
      if (this.recommendationFlight === controller) this.recommendationFlight = null;
    }
  }

  async requestDayRecommendation(input: DayRecommendationRequest, signal: AbortSignal): Promise<NativeDayRecommendationResult> {
    this.cancelRecommendationRequest(); this.cancelPreferenceRequest();
    const requester = this.dependencies.recommendationRequester;
    if (!requester || this.getPlaceProfile() !== 'NAVER_V1') return {kind: 'unavailable'};
    let snapshot: DayRecommendationRequest;
    try { snapshot = parseDayRecommendationRequest(input); } catch { return {kind: 'invalid', field: 'request'}; }
    const controller = new AbortController(), epoch = this.savedPlacePrincipalEpoch, owner = this.getCourseOwnerGeneration();
    this.recommendationFlight = controller;
    const abort = () => controller.abort(); signal.addEventListener('abort', abort, {once: true}); if (signal.aborted) abort();
    const current = () => this.savedPlacePrincipalEpoch === epoch && this.getCourseOwnerGeneration() === owner && this.principalBindingsActive && this.recommendationFlight === controller;
    const unsubscribe = this.subscribe(() => {if (!current()) abort();});
    const cancelled = {kind: 'transport', reason: 'aborted'} as const;
    try {
      const waiting = this.waitForCourseRefresh(controller.signal); if (waiting && !(await waiting)) return cancelled;
      if (!current() || controller.signal.aborted) return cancelled;
      const result = await this.requestSavedPlacePrivate<NativeDayRecommendationResult>(controller.signal,
        token => requester.requestDay(token, snapshot, controller.signal, this.placeDataEpoch ?? undefined), {kind: 'auth-required'}, cancelled, false, false, false,
        problem => ['refresh-once', 'reload-session-once'].includes(projectAuthProblemAction(problem.code, 'native').next));
      if (result.kind === 'auth' && projectAuthProblemAction(result.problem.code, 'native').next === 'show-policy-consent') await this.prepareSavedPlacePolicyConsent(epoch, 'me');
      return current() && !controller.signal.aborted ? result : cancelled;
    } finally {unsubscribe(); signal.removeEventListener('abort', abort); if (this.recommendationFlight === controller) this.recommendationFlight = null;}
  }

  async requestDayItineraryDetail(scheduleId: string, signal: AbortSignal) {
    const requester = this.dependencies.courseScheduleRequester;
    const unavailable = {kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const;
    if (!requester || this.getPlaceProfile() !== 'NAVER_V1') return unavailable;
    const waiting = this.waitForCourseRefresh(signal); if (waiting && !(await waiting)) return unavailable;
    const epoch = this.savedPlacePrincipalEpoch;
    const result = await this.requestSavedPlacePrivate(signal, token => requester.dayDetail(token, scheduleId, signal, this.placeDataEpoch ?? undefined), unavailable);
    if (result.kind === 'success' && !this.observePlaceResult({kind: 'success', value: {dataEpoch: result.value.schedule.dataEpoch}})) return unavailable;
    return this.coursePolicyResult(result, epoch, signal);
  }

  async mutateDayItinerary(snapshot: NativeDayMutationSnapshot, signal: AbortSignal, onDispatched?: () => void) {
    const requester = this.dependencies.courseScheduleRequester;
    const unavailable = {kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const;
    const owner = this.getCourseOwnerGeneration(), principal = this.savedPlacePrincipalEpoch;
    const current = () => !signal.aborted && this.getCourseOwnerGeneration() === owner && this.savedPlacePrincipalEpoch === principal && this.placeDataEpoch === snapshot.epoch;
    if (!requester || this.getPlaceProfile() !== 'NAVER_V1' || !current()) return unavailable;
    const waiting = this.waitForCourseRefresh(signal); if (waiting && !(await waiting) || !current()) return unavailable;
    let dispatched = false;
    const result = await this.requestSavedPlacePrivate(signal,
      token => current() ? requester.dayMutate(token, snapshot, signal, () => {dispatched = true; onDispatched?.();}) : Promise.resolve(unavailable), unavailable,
      {kind: 'transport', reason: 'aborted', outcomeUnknown: true});
    if (!current()) return {kind: 'transport', reason: 'aborted', outcomeUnknown: dispatched} as const;
    return this.coursePolicyResult(result, principal, signal);
  }

  private async coursePolicyResult<T>(
    result: NativeCourseRequestResult<T>,
    expectedPrincipalEpoch: number,
    signal: AbortSignal,
  ): Promise<NativeCourseRequestResult<T>> {
    if (
      !signal.aborted &&
      result.kind === 'auth' &&
      projectAuthProblemAction(result.problem.code, 'native').next === 'show-policy-consent'
    ) {
      await this.prepareSavedPlacePolicyConsent(expectedPrincipalEpoch, 'me');
    }
    return result;
  }

  async requestSavedPlaceCourse<K extends NativeCourseReadKind>(
    request: NativeCourseReadRequest<K>,
    signal: AbortSignal,
  ): Promise<NativeCourseRequestResult<NativeCourseReadValues[K]>> {
    const requester = this.dependencies.courseScheduleRequester;
    const unavailable = {
      kind: 'transport',
      reason: 'unavailable',
      outcomeUnknown: false,
    } as const;
    if (requester === undefined) return unavailable;
    const waiting = this.waitForCourseRefresh(signal);
    if (waiting !== null && !(await waiting)) return unavailable;
    const epoch = this.savedPlacePrincipalEpoch;
    const result = await this.requestSavedPlacePrivate<
      NativeCourseRequestResult<NativeCourseReadValues[K]>
    >(signal, (token) => requester.read(token, request, signal), unavailable);
    return this.coursePolicyResult(result, epoch, signal);
  }

  async mutateSavedPlaceCourse(
    snapshot: NativeCourseMutationSnapshot,
    signal: AbortSignal,
    onDispatched?: () => void,
  ): Promise<NativeCourseMutationResult> {
    const requester = this.dependencies.courseScheduleRequester;
    const unavailable = {
      kind: 'transport',
      reason: 'unavailable',
      outcomeUnknown: false,
    } as const;
    if (requester === undefined) return unavailable;
    const waiting = this.waitForCourseRefresh(signal);
    if (waiting !== null && !(await waiting)) return unavailable;
    const epoch = this.savedPlacePrincipalEpoch;
    const result = await this.requestSavedPlacePrivate<NativeCourseMutationResult>(
      signal,
      (token) => requester.mutate(token, snapshot, signal, onDispatched),
      unavailable,
      { kind: 'transport', reason: 'aborted', outcomeUnknown: true },
    );
    return this.coursePolicyResult(result, epoch, signal);
  }

  createCourseMutationKey(): Promise<string> {
    return createNativeIdempotencyKey(this.dependencies.crypto);
  }

  async createSupportMutationKey(): Promise<string> {
    return createSupportIdempotencyKey(this.dependencies.now(),await createNativeIdempotencyKey(this.dependencies.crypto));
  }
  async requestCommunication(request: NativeCommunicationRequest, signal: AbortSignal, owner: number): Promise<NativeCommunicationResponse> {
    const requester=this.dependencies.supportRequester;
    if(!requester||signal.aborted)return {kind:'transport',outcomeUnknown:false};
    if(request.kind==='announcements'||request.kind==='announcement') {
      const response=await requester.request(null,request,signal);
      return response.kind==='auth'?{kind:'transport',outcomeUnknown:false}:response;
    }
    if(owner!==this.getNotificationPrincipalEpoch())return {kind:'auth-required'};
    let dispatches=0;
    const result=await this.requestSavedPlacePrivate<NativeCommunicationResponse>(signal,token=>{
      if(owner!==this.getNotificationPrincipalEpoch())return Promise.resolve({kind:'auth-required'} as const);
      if(dispatches++>=2)return Promise.resolve({kind:'transport',outcomeUnknown:request.kind==='create-ticket'} as const);
      return requester.request(token,request,signal);
    },{kind:'auth-required'},{kind:'transport',outcomeUnknown:request.kind==='create-ticket'},false,false,true);
    if(owner!==this.getNotificationPrincipalEpoch())return {kind:'auth-required'};
    return result.kind==='auth'?{kind:'auth-required'}:result;
  }

  /**
   * Community calls are fenced to the caller's owner epoch before and after dispatch. A same-owner 401 may refresh and replay
   * once; a write whose result is unknown is never retried here and reports `outcomeUnknown` so the user can retry with the
   * same requestId.
   */
  async requestCommunity(request: NativeCommunityRequest, signal: AbortSignal, owner: number): Promise<NativeCommunityResponse> {
    const requester = this.dependencies.communityRequester;
    const write = request.method !== 'GET';
    if (!requester || signal.aborted) return { kind: 'transport', outcomeUnknown: false };
    if (owner !== this.getNotificationPrincipalEpoch()) return { kind: 'auth-required' };
    let dispatches = 0;
    const result = await this.requestSavedPlacePrivate<NativeCommunityResponse>(signal, token => {
      if (owner !== this.getNotificationPrincipalEpoch()) return Promise.resolve({ kind: 'auth-required' } as const);
      if (dispatches++ >= 2) return Promise.resolve({ kind: 'transport', outcomeUnknown: write } as const);
      const replay = dispatches > 1;
      return requester.request(token, request, signal).then(response => {
        if (response.kind === 'transport') return { kind: 'transport', outcomeUnknown: write && !signal.aborted } as const;
        // A server without community routes denies them with an access problem even after a successful recovery; treat the
        // replay's denial as an off-contract reply ("준비 중") instead of looping refreshes or showing a general error.
        if (replay && response.kind === 'auth' && COMMUNITY_ROUTE_DENIALS.has(response.problem.code)) return { kind: 'unsupported' } as const;
        return response;
      });
    }, { kind: 'auth-required' }, { kind: 'transport', outcomeUnknown: write }, false, false, true);
    if (owner !== this.getNotificationPrincipalEpoch()) return { kind: 'auth-required' };
    return result.kind === 'auth' ? { kind: 'auth-required' } : result;
  }

  /**
   * Pet calls (`squirrel-pet-ai-questions` R10) are fenced to the caller's owner epoch before and after dispatch. A same-owner
   * 401 may refresh and replay the identical request once: the server rejects it before any charge, and a replayed POST
   * carries the same requestId and body. A transport failure of the quota GET is retried once; a POST transport failure is
   * never retried here and reports `outcomeUnknown` so the user can choose "다시 확인" with the same requestId.
   */
  async requestPet(request: NativePetRequest, signal: AbortSignal, owner: number): Promise<NativePetResponse> {
    const requester = this.dependencies.petRequester;
    const write = request.method === 'POST';
    if (!requester || signal.aborted) return { kind: 'transport', outcomeUnknown: false };
    if (owner !== this.getNotificationPrincipalEpoch()) return { kind: 'auth-required' };
    let dispatches = 0;
    let transportRetries = write ? 0 : 1;
    const result = await this.requestSavedPlacePrivate<NativePetResponse>(signal, token => {
      const dispatch = (): Promise<NativePetResponse | Extract<PrivateJsonResponse, { kind: 'auth' }>> => {
        if (owner !== this.getNotificationPrincipalEpoch()) return Promise.resolve({ kind: 'auth-required' } as const);
        // At most the original plus one auth replay for a question; the quota may also retry one transport failure.
        if (dispatches++ >= (write ? 2 : 3)) return Promise.resolve({ kind: 'transport', outcomeUnknown: write } as const);
        return requester.request(token, request, signal).then(response => {
          if (response.kind !== 'transport') return response;
          if (!write && transportRetries-- > 0 && !signal.aborted) return dispatch();
          return { kind: 'transport', outcomeUnknown: write && !signal.aborted } as const;
        });
      };
      return dispatch();
    }, { kind: 'auth-required' }, { kind: 'transport', outcomeUnknown: write }, false, false, true);
    if (owner !== this.getNotificationPrincipalEpoch()) return { kind: 'auth-required' };
    return result.kind === 'auth' ? { kind: 'auth-required' } : result;
  }

  private privacyPolicyFlight: Promise<'opened' | 'unavailable'> | null = null;

  /**
   * `pet-ai-gemini-notice` R4: opens the current privacy policy from a signed-in screen. Each tap reads the public native
   * bootstrap once and never publishes auth state, so a failure stays on the caller's screen.
   */
  openCurrentPrivacyPolicy(owner: number): Promise<'opened' | 'unavailable'> {
    if (this.privacyPolicyFlight !== null) return this.privacyPolicyFlight;
    if (this.state.phase !== 'authenticated' || owner !== this.getNotificationPrincipalEpoch()) {
      return Promise.resolve('unavailable');
    }
    const flight = this.openCurrentPrivacyPolicyOnce(owner).finally(() => {
      this.privacyPolicyFlight = null;
    });
    this.privacyPolicyFlight = flight;
    return flight;
  }

  private async openCurrentPrivacyPolicyOnce(owner: number): Promise<'opened' | 'unavailable'> {
    try {
      const bootstrap = await this.dependencies.api.bootstrap();
      if (!bootstrap.enabled || bootstrap.policy === null) return 'unavailable';
      const url = createNativePolicyLinks(bootstrap.policy, this.dependencies.webOrigin).privacy;
      if (this.state.phase !== 'authenticated' || owner !== this.getNotificationPrincipalEpoch()) return 'unavailable';
      await this.dependencies.browser.openPolicy(url);
      return 'opened';
    } catch {
      return 'unavailable';
    }
  }

  async requestMyHome(
    request: NativeMyHomeRequest,
    signal: AbortSignal,
  ): Promise<NativeMyHomeResponse> {
    const requester = this.dependencies.myHomeRequester;
    if (!requester) return { kind: 'transport' };
    const result = await this.requestSavedPlacePrivate<NativeMyHomeResponse>(
      signal,
      (token) => requester.request(token, request, signal),
      { kind: 'auth-required' },
      { kind: 'auth-required' },
      false, false, true,
    );
    return result.kind === 'auth' ? { kind: 'auth-required' } : result;
  }

  private async mapVisitRequest<T>(
    signal: AbortSignal,
    operation: (
      r: NativeMapSearchVisitRequester,
      token: string,
    ) => Promise<
      MapVisitResult<T> | Extract<import('./my-home-request').PrivateJsonResponse, { kind: 'auth' }>
    >,
  ): Promise<MapVisitResult<T>> {
    const r = this.dependencies.mapSearchVisitRequester;
    if (!r) return { kind: 'transport' };
    const result = await this.requestSavedPlacePrivate<MapVisitResult<T>>(
      signal,
      (token) => operation(r, token),
      { kind: 'auth-required' },
    );
    return result.kind === 'auth' ? { kind: 'auth-required' } : result;
  }
  async saveNeutralPlaceCards(body: import('@pinpop/shared/saved-place-card').NeutralSaveBatchRequest, signal: AbortSignal, frozen?: import('./map-search-visit-request').NativeFrozenSaveAttempt) {
    const result = await this.mapVisitRequest(signal, (r, token) => r.batchSave(token, body, signal, this.placeDataEpoch, frozen));
    if (result.kind === 'success') this.sharedEnrichment?.invalidate(result.value.items.map(item => item.cardId));
    return result;
  }
  requestMapPlaceSelectionProof(body: unknown, signal: AbortSignal) {return this.mapVisitRequest<import('@pinpop/shared/saved-place-card-client').NeutralComposedProof>(signal, (r, token) => r.selectionProof(token, body, signal));}
  requestMapPlaceSearch(query: string, signal: AbortSignal) {
    return this.mapVisitRequest<ClientMapSearchResponse>(signal, (r, t) =>
      r.search(t, query, signal),
    );
  }
  async requestMapPlaceSave(body: ClientMapSaveRequest, key: string, signal: AbortSignal) {
    const result = await this.mapVisitRequest<ClientMapSaveResponse>(signal, (r, t) =>
      r.save(t, body, key, signal, this.placeDataEpoch),
    );
    if (result.kind === 'success') this.sharedEnrichment?.invalidate([result.value.cardId]);
    return result;
  }
  requestLocationVisit(
    cardId: string,
    body: SavedPlaceLocationVisitRequest,
    key: string,
    signal: AbortSignal,
  ) {
    return this.mapVisitRequest<SavedPlaceLocationVisitResponse | ReturnType<typeof import('@pinpop/shared/saved-place-visit-v2').decodeNeutralLocationVisitResponse>>(signal, (r, t) =>
      r.visit(t, cardId, body, key, signal),
    );
  }
  requestLocationVisitState(cardId: string, signal: AbortSignal) {
    return this.mapVisitRequest<SavedPlaceVisitStateV2Response | ReturnType<typeof import('@pinpop/shared/saved-place-visit-v2').decodeNeutralVisitStateResponse>>(signal, (r, t) =>
      r.state(t, cardId, signal),
    );
  }

  async requestSavedPlaceVisitRecord(
    cardId: string,
    key: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceVisitRecordRequestResult> {
    const requester = this.dependencies.savedPlaceVisitRecordRequester;
    if (!requester) return { kind: 'transport' };
    const result = await this.requestSavedPlacePrivate<SavedPlaceVisitRecordRequestResult>(
      signal,
      (token) => requester.request(token, cardId, key, signal),
      { kind: 'auth-required' },
    );
    return result.kind === 'auth' ? { kind: 'auth-required' } : result;
  }

  async requestSavedPlaceMapPreview(
    request: SavedPlaceMapPreviewRequest,
    signal: AbortSignal,
  ): Promise<SavedPlaceMapPreviewRequestResult> {
    const requester = this.dependencies.savedPlaceMapRequester;
    if (requester === undefined) return { kind: 'failure', reason: 'NETWORK' };
    const result = await this.requestSavedPlacePrivate<SavedPlaceMapPreviewRequestResult>(
      signal,
      async (token) => {
        const response = await requester.request(token, request, signal);
        return response.kind === 'auth-problem'
          ? { kind: 'auth', problem: response.problem, retryNotBeforeEpochMs: null }
          : response;
      },
      { kind: 'failure', reason: 'AUTH' },
    );
    return result.kind === 'auth' ? { kind: 'failure', reason: 'AUTH' } : result;
  }

  async requestSavedPlaceImages(cardIds: readonly string[], signal: AbortSignal): Promise<NativePlaceImagesReadResult> {
    const requester = this.dependencies.placeImagesRequester;
    const unavailable = {kind: 'unavailable'} as const;
    const start = this.getNaverVisibility();
    const direct = this.getNaverDirectEnabled();
    if (requester === undefined || this.getPlaceProfile() === 'NAVER_V1' && !direct) return unavailable;
    const result = await this.requestSavedPlacePrivate<Exclude<PlaceImagesWireResult, {kind: 'auth-problem'}>>(
      signal, async token => {
        const response = direct ? await requester.request(token, cardIds, signal, this.placeDataEpoch) : await requester.request(token, cardIds, signal);
        return response.kind === 'auth-problem'
          ? {kind: 'auth', problem: response.problem, retryNotBeforeEpochMs: null} : response;
      }, unavailable);
    if (result.kind !== 'success') return unavailable;
    if (!direct) return result.response.schemaVersion === 'pinpop-place-images.v1' ? {kind: 'success', response: result.response} : unavailable;
    if (start.context !== this.getPlaceProjectionContext() || result.response.schemaVersion !== 'pinpop-place-images.v2') return unavailable;
    const items = result.response.items.map(item => this.naverVisibility.accept(start, item.cardId, 'images', item.images.length === 0 || item.status === 'SKIPPED')
      ? item : {...item, images: []});
    // This is an internal display adapter AFTER strict v2 parsing and epoch observation, never a wire fallback.
    return {kind: 'success', response: {schemaVersion: 'pinpop-place-images.v1', items}, publication: this.naverVisibility.stamp('images', cardIds)};
  }

  async requestSavedPlaceWalkingRoute(
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    signal: AbortSignal,
  ): Promise<AuthenticatedNativeSavedPlaceWalkingRouteResult> {
    const requester = this.dependencies.savedPlaceWalkingRouteRequester;
    const unavailable = { kind: 'auth-handoff' } as const;
    if (requester === undefined) return unavailable;
    const result =
      await this.requestSavedPlacePrivate<AuthenticatedNativeSavedPlaceWalkingRouteResult>(
        signal,
        async (token) => {
          const response = await requester.request(token, cardId, origin, signal);
          return response.kind === 'auth-problem'
            ? { kind: 'auth', problem: response.problem, retryNotBeforeEpochMs: null }
            : response;
        },
        unavailable,
      );
    return result.kind === 'auth' ? unavailable : result;
  }

  private async requestExtractionPrivate<T>(
    signal: AbortSignal,
    operation: (
      requester: NativeExtractionJobRequester,
      token: string,
      mutation: {readonly epoch: string | null; readonly current: () => boolean; readonly owner: () => Promise<string | null>},
    ) => Promise<ExtractionJobRequestResult<T>>,
    outcomeUnknown: boolean,
  ): Promise<ExtractionJobRequestResult<T>> {
    const requester = this.dependencies.extractionJobRequester;
    const unavailable = { kind: 'transport', outcomeUnknown } as const;
    if (requester === undefined) return unavailable;
    const result = await this.requestSavedPlacePrivate<ExtractionJobRequestResult<T>>(
      signal,
      async (token) => {
        const projection = this.getPlaceProjectionContext();
        const epoch = this.placeDataEpoch;
        const principal = this.savedPlacePrincipalEpoch;
        const binding = this.captureSessionBinding(token);
        const current = () => !signal.aborted && binding !== null && this.ownsSession(binding) &&
          this.principalBindingsActive && this.state.phase === 'authenticated' &&
          principal === this.savedPlacePrincipalEpoch && epoch === this.placeDataEpoch &&
          projection === this.getPlaceProjectionContext();
        const response = await operation(requester, token, {epoch, current,
          owner: () => this.dependencies.vault.extractionJournalOwner(current)});
        return response.kind === 'auth-problem'
          ? { kind: 'auth', problem: response.problem, retryNotBeforeEpochMs: null }
          : response;
      },
      unavailable,
      { kind: 'transport', outcomeUnknown: true },
    );
    return result.kind === 'auth' ? { kind: 'auth-problem', problem: result.problem } : result;
  }

  setTikTokAdmissionForeground(active: boolean): void {
    if (active) this.dependencies.extractionJobRequester?.refreshTikTokAdmission();
    else this.dependencies.extractionJobRequester?.suspendTikTokAdmission();
  }

  async requestExtractionHistory(
    query: ExtractionHistoryQuery,
    signal: AbortSignal,
    owner: number,
  ): Promise<ExtractionHistoryRead> {
    const unavailable = { kind: 'unavailable' } as const;
    const requester = this.dependencies.extractionJobRequester;
    if (!requester || owner !== this.getNotificationPrincipalEpoch()) return unavailable;
    const result = await this.requestSavedPlacePrivate<ExtractionHistoryRead>(
      signal,
      (token) => owner === this.getNotificationPrincipalEpoch()
        ? requester.history(token, query, signal) : Promise.resolve(unavailable),
      unavailable,
    );
    return owner === this.getNotificationPrincipalEpoch() && result.kind !== 'auth' ? result : unavailable;
  }

  requestExtractionJobs(
    query: Readonly<{ limit?: number; cursor?: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJobList>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.list(token, query, signal),
      false,
    );
  }

  issueShareIngestionGrant(
    installationId: string,
    input: Readonly<{
      clientRequestId: string;
      installationGeneration: string;
      expectedGrantGeneration: number;
      deviceRegistrationId: string | null;
    }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<NativeShareIngestionGrant>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.issueShareGrant(token, installationId, input, signal),
      true,
    );
  }

  revokeShareIngestionGrant(
    installationId: string,
    input: Readonly<{
      installationGeneration: string;
      expectedGrantGeneration: number;
    }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.revokeShareGrant(token, installationId, input, signal),
      true,
    );
  }

  putExtractionNotificationDevice(
    installationId: string,
    input: Readonly<{
      completionMode?: 'MANUAL' | 'HYBRID';
      installationGeneration: string;
      clientGeneration: number;
      platform: 'IOS';
      token: string;
      environment: 'SANDBOX' | 'PRODUCTION';
      bundleId: string;
      permission: 'AUTHORIZED' | 'PROVISIONAL';
    }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<NativeNotificationDevice>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.putNotificationDevice(token, installationId, input, signal),
      true,
    );
  }

  deleteExtractionNotificationDevice(
    installationId: string,
    input: Readonly<{ installationGeneration: string; clientGeneration: number }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) =>
        requester.deleteNotificationDevice(token, installationId, input, signal),
      true,
    );
  }

  createExtractionJob(
    input: Readonly<{ url: string; clientRequestId: string; deviceRegistrationId: string | null; completionMode?: 'MANUAL' | 'HYBRID' }>, signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJob>> {
    if (!this.getPlaceProducersEnabled()) return Promise.resolve({ kind: 'producer-disabled' });
    return this.requestExtractionPrivate(signal, (requester, token, mutation) => requester.create(token, input, signal, mutation), true);
  }

  requestExtractionJob(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJob>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.get(token, jobId, signal),
      false,
    );
  }

  requestExtractionJobProgress(jobId: string, signal: AbortSignal) {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.progress(token, jobId, signal),
      false,
    );
  }

  requestExtractionResult(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<AnyExtractionJobSelection>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.result(token, jobId, signal),
      false,
    );
  }

  retryExtractionJob(
    jobId: string,
    input: Readonly<{ clientRequestId: string; deviceRegistrationId: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJob>> {
    if (!this.getPlaceProducersEnabled()) return Promise.resolve({ kind: 'producer-disabled' });
    return this.requestExtractionPrivate(
      signal,
      (requester, token, mutation) => requester.retry(token, jobId, input, signal, mutation.current),
      true,
    );
  }

  dismissExtractionJob(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.dismiss(token, jobId, signal),
      true,
    );
  }

  requestExtractionNotifications(
    query: Readonly<{ limit?: number; cursor?: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionNotificationList>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.notifications(token, query, signal),
      false,
    );
  }

  requestExtractionNotificationSummary(
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionNotificationSummary>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.notificationSummary(token, signal),
      false,
    );
  }

  resolveExtractionNotification(
    resumeId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionNotificationResolution>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) => requester.resolveNotification(token, resumeId, signal),
      true,
    );
  }

  async resolveRetentionNotification(owner: number, locator: string, signal: AbortSignal) {
    const requester = this.dependencies.retentionNotificationRequester;
    const binding = this.captureSessionBinding();
    if (!requester || binding === null) return null;
    const owns = () => owner === this.getNotificationPrincipalEpoch() && this.ownsSession(binding) &&
      this.principalBindingsActive && this.state.phase === 'authenticated';
    if (!owns()) return null;
    const destination = await requester.resolve(binding.accessToken, locator, signal, owns);
    return !signal.aborted && owns() ? destination : null;
  }

  markExtractionNotificationRead(
    jobId: string,
    notificationRevision: number,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>> {
    return this.requestExtractionPrivate(
      signal,
      (requester, token) =>
        requester.markNotificationRead(token, jobId, notificationRevision, signal),
      true,
    );
  }

  requestSavedPlaceFavoriteState(
    cardId: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
    const unavailable = { kind: 'transport', outcomeUnknown: false } as const;
    const requester = this.dependencies.savedPlaceFavoriteRequester;
    return requester === undefined
      ? Promise.resolve(unavailable)
      : this.requestSavedPlacePrivate(
          signal,
          (token) => requester.read(token, cardId, signal),
          unavailable,
        );
  }

  requestSavedPlaceFavorite(
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
    const unavailable = { kind: 'transport', outcomeUnknown: false } as const;
    const unavailableAfterDispatch = { kind: 'transport', outcomeUnknown: true } as const;
    const requester = this.dependencies.savedPlaceFavoriteRequester;
    return requester === undefined
      ? Promise.resolve(unavailable)
      : this.requestSavedPlacePrivate<
          SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>
        >(
          signal,
          (token) => requester.mutate(token, cardId, revision, favorite, idempotencyKey, signal),
          unavailable,
          unavailableAfterDispatch,
        );
  }

  requestSavedPlaceVisitState(
    cardId: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceVisitStateRequestResult> {
    const unavailable = { kind: 'transport', outcomeUnknown: false } as const;
    const requester = this.dependencies.savedPlaceVisitRequester;
    return requester === undefined
      ? Promise.resolve(unavailable)
      : this.requestSavedPlacePrivate(
          signal,
          (token) => requester.request(token, cardId, signal),
          unavailable,
        );
  }

  private requestSavedPlaceLibraryPrivate<T, P>(
    operation: (
      requester: AuthenticatedNativeSavedPlaceLibraryRequester,
      accessToken: string,
    ) => Promise<NativePrivateRequestResult<T, P>>,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
    outcomeUnknownAfterDispatch = false,
  ): Promise<NativeSavedPlacePrivateRequestResult<T, P>> {
    const requester = this.dependencies.savedPlaceLibraryRequester;
    return requester === undefined
      ? Promise.resolve({ kind: 'transport', outcomeUnknown: false })
      : this.requestSavedPlaceLibraryOperation(
          (accessToken) => operation(requester, accessToken),
          alreadyRanAutomaticAuth,
          signal,
          outcomeUnknownAfterDispatch,
        );
  }

  private async requestSavedPlaceLibraryOperation<T, P>(
    operation: (accessToken: string) => Promise<
      | NativePrivateRequestResult<T, P>
      | Readonly<{
          kind: 'auth';
          problem: AuthProblem;
          retryNotBeforeEpochMs: number | null;
        }>
    >,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
    outcomeUnknownAfterDispatch = false,
    successorRetryUsed = false,
  ): Promise<NativeSavedPlacePrivateRequestResult<T, P>> {
    const binding = this.captureSessionBinding();
    if (binding === null) {
      return {
        kind: 'auth',
        projection: projectSavedPlaceLibraryAuthAction(
          projectAuthProblemAction('AUTH_ACCESS_MISSING', 'native'),
          { channel: 'native', alreadyRanAutomaticAuth },
        ),
      };
    }
    const operationPrincipalEpoch = this.savedPlacePrincipalEpoch;
    const operationLineage = this.savedPlaceSessionLineage;
    const projectionContext = this.getPlaceProjectionContext();
    const stale = (): NativeSavedPlacePrivateRequestResult<T, P> => ({
      kind: 'transport',
      outcomeUnknown: outcomeUnknownAfterDispatch,
    });
    if (signal.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
    if (!this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage) || projectionContext !== this.getPlaceProjectionContext()) {
      return { kind: 'transport', outcomeUnknown: false };
    }
    try {
      const result = await operation(binding.accessToken);
      if (signal.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
      if (!this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage) || projectionContext !== this.getPlaceProjectionContext()) {
        return stale();
      }
      if (!this.observePlaceResult(result)) return stale();
      if (result.kind === 'auth-problem' || result.kind === 'auth') {
        if (!this.ownsSession(binding)) {
          // Same-lineage parallel recovery may already have rotated the access token. A single
          // successor replay shares that recovery; mutation closures preserve their exact frozen
          // revision/body/idempotency tuple.
          return successorRetryUsed
            ? stale()
            : this.requestSavedPlaceLibraryOperation(
                operation,
                true,
                signal,
                outcomeUnknownAfterDispatch,
                true,
              );
        }
        const projected = await this.savedPlaceBoundFailure(
          new NativeAuthApiFailure(
            'problem',
            result.problem,
            result.kind === 'auth-problem'
              ? result.retryAfterSeconds
              : result.retryNotBeforeEpochMs === null
                ? null
                : 60,
          ),
          binding,
        );
        if (
          signal.aborted ||
          !this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage) || projectionContext !== this.getPlaceProjectionContext()
        ) {
          if (signal.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
          return stale();
        }
        const failure = this.savedPlaceLibraryAuthFailure(projected, alreadyRanAutomaticAuth);
        return failure.failure.kind === 'auth'
          ? { kind: 'auth', projection: failure.failure.projection }
          : { kind: 'transport', outcomeUnknown: false };
      }
      return result;
    } catch (error) {
      if (error instanceof NativeSavedPlaceLibraryRequestAborted || signal.aborted) {
        throw new NativeSavedPlaceLibraryRequestAborted();
      }
      return stale();
    }
  }

  async requestSavedPlaceRecentVisits(
    signal: AbortSignal,
  ): Promise<NativeSavedPlacePrivateRequestResult<ClientRecentVisitsResponse>> {
    const epoch = this.savedPlacePrincipalEpoch;
    const lineage = this.savedPlaceSessionLineage;
    const read = (alreadyRecovered: boolean) =>
      this.requestSavedPlaceLibraryPrivate(
        (requester, accessToken) => requester.requestRecentVisits(accessToken, signal),
        alreadyRecovered,
        signal,
      );
    const result = await read(false);
    if (result.kind !== 'auth' || result.projection.result !== 'auto-auth-once') return result;
    const recovered =
      result.projection.operation === 'refresh'
        ? await this.refreshSavedPlaceSession(epoch)
        : await this.reloadSavedPlaceSession(epoch);
    if (
      recovered !== 'completed' ||
      signal.aborted ||
      !this.ownsSavedPlaceDetailOperation(epoch, lineage)
    )
      return { kind: 'transport', outcomeUnknown: false };
    return read(true);
  }

  async requestSavedPlaceLibrary(query: SavedPlaceLibraryArchiveQueryInput, alreadyRanAutomaticAuth: boolean, signal: AbortSignal): Promise<NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>> {
    const start = this.getNaverVisibility();
    const epoch = this.getPlaceDataEpoch();
    const result = await this.requestSavedPlaceLibraryPrivate(
      (requester, token) => isSavedPlaceLibraryVenueFilter(query.category)
        ? requester.requestList(token, query, signal, epoch)
        : requester.requestList(token, query, signal),
      alreadyRanAutomaticAuth,
      signal,
    );
    if (!this.getNaverDirectEnabled() || result.kind !== 'success') return result;
    if (start.context !== this.getPlaceProjectionContext()) return {kind: 'transport', outcomeUnknown: false};
    const value = this.naverVisibility.library(start, result.value);
    return {...result, value, publication: this.naverVisibility.stamp('library', value.items.map(item => item.cardId))};
  }

  async requestSavedPlaceLibraryKeywords(cardId: string, alreadyRanAutomaticAuth: boolean, signal: AbortSignal): Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryKeywordsResponse>> {
    const start = this.getNaverVisibility();
    const result = await this.requestSavedPlaceLibraryPrivate((requester, token) => requester.requestKeywords(token, cardId, signal), alreadyRanAutomaticAuth, signal);
    if (!this.getNaverDirectEnabled() || result.kind !== 'success') return result;
    if (start.context !== this.getPlaceProjectionContext()) return {kind: 'transport', outcomeUnknown: false};
    return {...result, value: this.naverVisibility.keywords(start, result.value), publication: this.naverVisibility.stamp('library', [cardId])};
  }

  requestSavedPlaceLibraryFavorite(
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ): Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryFavoriteResponse>> {
    const requester = this.dependencies.savedPlaceFavoriteRequester;
    return requester === undefined
      ? Promise.resolve({ kind: 'transport', outcomeUnknown: false })
      : this.requestSavedPlaceLibraryOperation(
          (accessToken) =>
            requester.mutate(accessToken, cardId, revision, favorite, idempotencyKey, signal),
          alreadyRanAutomaticAuth,
          signal,
          true,
        );
  }

  async requestSavedPlaceLibraryRemoval(
    cardId: string,
    revision: number,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ): Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryRemovalResponse>> {
    const result = await this.requestSavedPlaceLibraryPrivate(
      (requester, accessToken) =>
        requester.requestRemoval(accessToken, cardId, revision, idempotencyKey, signal),
      alreadyRanAutomaticAuth,
      signal,
      true,
    );
    if(result.kind === 'success')this.sharedEnrichment?.forget([cardId]);
    return result;
  }

  createSavedPlaceLibraryIdempotencyKey(): Promise<string> {
    return createNativeIdempotencyKey(this.dependencies.crypto);
  }

  async requestSavedPlaceCardDetail(
    path: string,
    expectedCanonicalCardId: string,
    signal: AbortSignal,
    owner: NativeSavedPlaceDetailRequestOwner,
  ): Promise<NativeSavedPlaceCardDetailRequestResult> {
    const binding = this.captureSessionBinding();
    if (binding === null) {
      return {
        kind: 'auth',
        code: 'AUTH_ACCESS_MISSING',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: this.savedPlacePrincipalEpoch,
      };
    }
    if (!this.principalBindingsActive) {
      return { kind: 'stale' };
    }
    if (this.state.phase === 'refreshing' || this.state.phase === 'retryable-error') {
      return this.savedPlaceCardDetailTransportFailure();
    }
    if (this.state.phase !== 'authenticated' || this.state.policyAcceptanceRequired) {
      return { kind: 'stale' };
    }
    const operationPrincipalEpoch = this.savedPlacePrincipalEpoch;
    const operationLineage = this.savedPlaceSessionLineage;
    const visibility = this.getNaverVisibility();
    if (!this.ownsSavedPlaceDetailBinding(binding, operationPrincipalEpoch)) {
      return { kind: 'stale' };
    }
    try {
      const result = await this.dependencies.savedPlaceDetailRequester.request(
        binding.accessToken,
        path,
        expectedCanonicalCardId,
        signal,
        ...(this.getNaverDirectEnabled() ? [this.placeDataEpoch] as const : [] as const),
      );
      if (!this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage) || visibility.context !== this.getPlaceProjectionContext()) {
        return { kind: 'stale' };
      }
      if (result.kind === 'tiktok-detail' || result.kind === 'social-detail') {
        if (!this.observePlaceResult({kind: 'success', value: {dataEpoch: result.detail.detail.place.dataEpoch}}) ||
            !this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage)) return {kind: 'stale'};
        if (!result.naverDirect) return result;
        const accepted = this.naverVisibility.accept(visibility, expectedCanonicalCardId, 'detail',
          result.naverDirect.enrichment === null || result.naverDirect.enrichment.status === 'SKIPPED');
        const publication = this.naverVisibility.stamp('detail', [expectedCanonicalCardId]);
        if (accepted) return {...result, publication};
        return result.kind === 'social-detail'
          ? {...result, naverDirect: {...result.naverDirect, enrichment: null, freshness: null}, publication}
          : {...result, naverDirect: {...result.naverDirect, enrichment: null, freshness: null}, publication};
      }
      if (result.kind === 'detail') {
        this.observePlaceResult(result);
        if (!this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage)) return {kind: 'stale'};
        if (result.result.kind === 'DETAIL_RESPONSE' && result.result.response.schemaVersion === 'saved-place-detail.neutral.v2' && !this.observePlaceResult({kind: 'success', value: {dataEpoch: result.result.response.detail.place.dataEpoch}})) return {kind: 'stale'};
        if (result.naverDirect !== undefined) {
          const accepted = this.naverVisibility.accept(visibility, expectedCanonicalCardId, 'detail',
            result.naverDirect.enrichment === null || result.naverDirect.enrichment.status === 'SKIPPED');
          return {...result, naverDirect: accepted ? result.naverDirect : {...result.naverDirect, enrichment: null, freshness: null},
            publication: this.naverVisibility.stamp('detail', [expectedCanonicalCardId])};
        }
        return result;
      }
      // An access-token rotation may supersede the exact request binding while preserving the
      // saved-place principal lineage. Never apply an old token's Auth cleanup to its successor;
      // consume the completion as one retryable transport result instead of leaving the reducer's
      // active request permanently pending.
      if (!this.ownsSession(binding)) {
        return this.savedPlaceCardDetailTransportFailure();
      }

      const cleanup = {
        applied: false,
        owner,
        previousPrincipalEpoch: operationPrincipalEpoch,
      };
      const projected = await this.savedPlaceBoundFailure(
        new NativeAuthApiFailure('problem', result.problem, result.retryAfterSeconds),
        binding,
        cleanup,
      );
      const action = projectAuthProblemAction(result.problem.code, 'native');
      const invalidatesSession =
        action.cleanup === 'native-session' || action.cleanup === 'native-refresh-pending-only';
      if (invalidatesSession && !cleanup.applied) {
        return this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage)
          ? this.savedPlaceCardDetailTransportFailure()
          : { kind: 'stale' };
      }
      const currentCleanupApplied =
        cleanup.applied &&
        invalidatesSession &&
        this.savedPlacePrincipalEpoch === operationPrincipalEpoch + 1;
      if (
        !currentCleanupApplied &&
        !this.ownsSavedPlaceDetailBinding(binding, operationPrincipalEpoch)
      ) {
        return this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage)
          ? this.savedPlaceCardDetailTransportFailure()
          : { kind: 'stale' };
      }
      const retryNotBeforeEpochMs =
        projected.kind === 'failure' && projected.completion.kind === 'auth-action'
          ? (projected.completion.retryNotBeforeEpochMs ?? null)
          : null;
      return {
        kind: 'auth',
        code: result.problem.code,
        retryNotBeforeEpochMs,
        principalEpochAfterCleanup: this.savedPlacePrincipalEpoch,
      };
    } catch (error) {
      if (error instanceof NativeSavedPlaceCardDetailRequestAborted || signal.aborted) {
        throw new NativeSavedPlaceCardDetailRequestAborted();
      }
      if (!this.ownsSavedPlaceDetailOperation(operationPrincipalEpoch, operationLineage) || visibility.context !== this.getPlaceProjectionContext()) {
        return { kind: 'stale' };
      }
      return this.savedPlaceCardDetailTransportFailure();
    }
  }

  private savedPlaceCardDetailTransportFailure(): NativeSavedPlaceCardDetailRequestResult {
    return {
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'TRANSPORT', retryable: true },
      },
    };
  }

  private ownsSavedPlaceDetailOperation(
    operationPrincipalEpoch: number,
    operationLineage: number,
  ): boolean {
    const usableState =
      this.state.phase === 'refreshing' ||
      this.state.phase === 'retryable-error' ||
      (this.state.phase === 'authenticated' && !this.state.policyAcceptanceRequired);
    return (
      this.principalBindingsActive &&
      usableState &&
      this.savedPlacePrincipalEpoch === operationPrincipalEpoch &&
      this.savedPlaceSessionLineage === operationLineage &&
      this.session !== null
    );
  }

  private ownsSavedPlaceDetailBinding(
    binding: NativeAuthSessionBinding,
    operationPrincipalEpoch: number,
  ): boolean {
    return (
      this.principalBindingsActive &&
      this.savedPlacePrincipalEpoch === operationPrincipalEpoch &&
      this.ownsSession(binding)
    );
  }

  private savedPlaceLibraryAuthFailure(
    result: AuthenticatedNativeSavedPlaceCardRequestResult,
    alreadyRanAutomaticAuth: boolean,
  ): Readonly<{ kind: 'failure'; failure: SavedPlaceLibraryFailure }> {
    if (result.kind === 'success') {
      return {
        kind: 'failure',
        failure: { kind: 'transport', reason: 'response-parse-failed' },
      };
    }
    const completion = result.completion;
    if (completion.kind === 'auth-action') {
      return {
        kind: 'failure',
        failure: {
          kind: 'auth',
          projection: projectSavedPlaceLibraryAuthAction(completion.action, {
            channel: 'native',
            alreadyRanAutomaticAuth,
            retryNotBeforeEpochMs: completion.retryNotBeforeEpochMs,
          }),
        },
      };
    }
    if (completion.kind === 'auth-transport-unavailable') {
      return {
        kind: 'failure',
        failure: { kind: 'transport', reason: 'network' },
      };
    }
    return {
      kind: 'failure',
      failure: {
        kind: 'transport',
        reason: completion.kind === 'outcome-unknown' ? 'network' : 'response-parse-failed',
      },
    };
  }

  async confirmSavedPlaceSession(
    expectedPrincipalEpoch: number,
  ): Promise<NativeSavedPlaceSessionStepResult> {
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
    const binding = this.captureSessionBinding();
    if (binding === null) return 'not-started';
    try {
      await this.withSessionBearerRetry(
        (accessToken) => this.dependencies.api.confirm(accessToken),
        false,
        binding,
      );
      if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
      await this.loadAccount(null, false);
      return expectedPrincipalEpoch === this.savedPlacePrincipalEpoch &&
        this.state.phase === 'authenticated'
        ? 'completed'
        : 'failed';
    } catch (error) {
      if (error instanceof NativeAuthBoundFailure && this.ownsSession(error.binding)) {
        await this.handleAuthenticatedFailure(error.failure, undefined, error.binding);
      }
      return expectedPrincipalEpoch === this.savedPlacePrincipalEpoch ? 'failed' : 'not-started';
    }
  }

  async reloadSavedPlaceSession(
    expectedPrincipalEpoch: number,
  ): Promise<NativeSavedPlaceSessionStepResult> {
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
    const refreshed = await this.refreshSession(false, true);
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
    return refreshed && this.state.phase === 'authenticated' ? 'completed' : 'failed';
  }

  async refreshSavedPlaceSession(
    expectedPrincipalEpoch: number,
  ): Promise<NativeSavedPlaceSessionStepResult> {
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
    const refreshed = await this.refreshSession();
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return 'not-started';
    return refreshed && this.state.phase === 'authenticated' ? 'completed' : 'failed';
  }

  async prepareSavedPlacePolicyConsent(
    expectedPrincipalEpoch: number,
    returnTarget: AuthReturnTarget,
    presentationGeneration: NativeAuthPresentationGeneration | null = null,
  ): Promise<boolean> {
    if (expectedPrincipalEpoch !== this.savedPlacePrincipalEpoch) return false;
    if (this.state.phase === 'policy-required') {
      const binding = this.captureSessionBinding();
      if (binding === null || !this.ownsSession(binding)) return false;
      this.deferredReturn = {
        target: returnTarget,
        presentationGeneration,
        ownerAccessToken: binding.accessToken,
      };
      return true;
    }
    const outcome = await this.loadAccount({ target: returnTarget, presentationGeneration }, false);
    const nextState: NativeAuthState = this.getSnapshot();
    return (
      outcome === 'completed' &&
      expectedPrincipalEpoch === this.savedPlacePrincipalEpoch &&
      nextState.phase === 'policy-required'
    );
  }

  private async savedPlaceBoundFailure(
    failure: unknown,
    binding: NativeAuthSessionBinding,
    cleanupObservation?: {
      applied: boolean;
      owner: NativeSavedPlaceDetailRequestOwner;
      previousPrincipalEpoch: number;
    },
  ): Promise<AuthenticatedNativeSavedPlaceCardRequestResult> {
    if (failure instanceof AuthenticatedNativeSavedPlaceCardRequestAborted) throw failure;
    if (failure instanceof NativeAuthApiFailure && failure.kind === 'problem' && failure.problem) {
      const problem = failure.problem;
      const action = projectAuthProblemAction(problem.code, 'native');
      const retryNotBeforeEpochMs =
        action.next === 'retry-after-backoff'
          ? this.dependencies.now() + (failure.retryAfterSeconds ?? 60) * 1_000
          : null;
      let terminalRemediation: 'restart-login' | undefined;
      if (action.cleanup === 'native-session') {
        const cleanupEpoch = await this.applyBoundSessionCleanup(action.cleanup, binding);
        if (cleanupEpoch !== null) {
          if (cleanupObservation !== undefined) {
            cleanupObservation.applied = true;
            this.recordSavedPlaceDetailAuthCleanup(
              cleanupObservation.previousPrincipalEpoch,
              cleanupObservation.owner,
              problem.code,
              retryNotBeforeEpochMs,
            );
          }
          if (action.next === 'restart-login') terminalRemediation = 'restart-login';
          this.publish(
            action.next === 'restart-login'
              ? { phase: 'anonymous', notice: 'none' }
              : { phase: 'terminal-error', reason: 'account-unavailable' },
          );
        }
      } else if (action.cleanup === 'native-refresh-pending-only') {
        const cleanupEpoch = await this.applyBoundRefreshPendingCleanup(
          binding,
          cleanupObservation === undefined
            ? undefined
            : () => {
                cleanupObservation.applied = true;
                this.recordSavedPlaceDetailAuthCleanup(
                  cleanupObservation.previousPrincipalEpoch,
                  cleanupObservation.owner,
                  problem.code,
                  retryNotBeforeEpochMs,
                );
              },
        );
        if (cleanupEpoch !== null && this.session === null && this.sessionEpoch === cleanupEpoch) {
          this.publish({ phase: 'terminal-error', reason: 'account-unavailable' });
        }
      }
      return {
        kind: 'failure',
        completion: {
          kind: 'auth-action',
          action,
          retryNotBeforeEpochMs,
        },
        ...(terminalRemediation === undefined ? {} : { terminalRemediation }),
      };
    }
    if (failure instanceof NativeAuthApiFailure && failure.kind === 'contract') {
      return {
        kind: 'failure',
        completion: {
          kind: 'observed-response-invalid',
          status: 400,
          nowEpochMs: this.dependencies.now(),
        },
      };
    }
    return this.savedPlaceAuthTransportFailure();
  }

  private recordSavedPlaceDetailAuthCleanup(
    previousPrincipalEpoch: number,
    owner: NativeSavedPlaceDetailRequestOwner,
    code: AuthProblemCode,
    retryNotBeforeEpochMs: number | null,
  ): NativeSavedPlaceDetailAuthCleanupMarker {
    this.savedPlaceDetailAuthCleanupGeneration += 1;
    this.savedPlaceDetailAuthCleanupMarker = Object.freeze({
      generation: this.savedPlaceDetailAuthCleanupGeneration,
      owner,
      code,
      retryNotBeforeEpochMs,
      previousPrincipalEpoch,
      principalEpoch: this.savedPlacePrincipalEpoch,
    });
    return this.savedPlaceDetailAuthCleanupMarker;
  }

  private revokeSavedPlaceDetailAuthCleanup(generation: number): void {
    if (this.savedPlaceDetailAuthCleanupMarker?.generation !== generation) return;
    this.savedPlaceDetailAuthCleanupMarker = null;
    this.listeners.forEach((listener) => listener());
  }

  private savedPlaceAuthTransportFailure(): AuthenticatedNativeSavedPlaceCardRequestResult {
    return {
      kind: 'failure',
      completion: {
        kind: 'auth-transport-unavailable',
        action: projectAuthTransportFailureAction('native'),
        retryNotBeforeEpochMs: this.dependencies.now() + 60_000,
      },
    };
  }

  refresh(): Promise<boolean> {
    return this.refreshSession();
  }

  private async refreshSession(allowDuringLogout = false, explicitRetry = false): Promise<boolean> {
    return (await this.refreshWithOutcome(allowDuringLogout, explicitRetry)).kind === 'success';
  }

  private refreshWithOutcome(
    allowDuringLogout = false,
    explicitRetry = false,
    // An Apple withdrawal probe may outlive its login presentation; custody still completes.
    canPublish: () => boolean = () => true,
  ): Promise<NativeAuthRefreshOutcome> {
    if (!allowDuringLogout && this.logoutOperation !== null) {
      return Promise.resolve({ kind: 'blocked' });
    }
    if (this.refreshRetryGate !== null) {
      if (
        (this.refreshRetryGate.retryAt !== null &&
          this.dependencies.now() < this.refreshRetryGate.retryAt) ||
        !explicitRetry
      ) {
        this.publishRefreshRetryGate();
        return Promise.resolve({ kind: 'blocked', failure: this.refreshRetryGate.failure });
      }
      this.refreshRetryGate = null;
    }
    if (this.refreshFlight !== null) {
      this.refreshPublicationOwners?.push(canPublish);
      return this.refreshFlight;
    }
    const savedPlaceOwner =
      this.principalBindingsActive &&
      this.session !== null &&
      ((this.state.phase === 'authenticated' && !this.state.policyAcceptanceRequired) ||
        this.state.phase === 'retryable-error')
        ? {
            principalEpoch: this.savedPlacePrincipalEpoch,
            lineage: this.savedPlaceSessionLineage,
          }
        : null;
    this.savedPlaceRefreshOwner = savedPlaceOwner;
    const publicationOwners = [canPublish];
    this.refreshPublicationOwners = publicationOwners;
    let publicationSkipped = false;
    const flight = this.performRefresh(() => {
      publicationSkipped = !publicationOwners.some((owns) => owns());
      return !publicationSkipped;
    })
      .then((outcome) => ({ ...outcome, publicationSkipped }))
      .finally(() => {
        if (this.savedPlaceRefreshOwner === savedPlaceOwner) {
          this.savedPlaceRefreshOwner = null;
        }
        if (this.refreshFlight === flight) {
          this.refreshFlight = null;
          this.refreshPublicationOwners = null;
        }
      });
    this.refreshFlight = flight;
    return flight;
  }

  private async performRefresh(canPublish: () => boolean): Promise<NativeAuthRefreshOutcome> {
    const operationRecord = this.dependencies.vault.snapshot();
    const refresh = operationRecord.refresh;
    if (refresh === null) {
      this.clearMemorySession();
      this.refreshRetryGate = null;
      if (canPublish()) this.publish({ phase: 'anonymous', notice: 'none' });
      return { kind: 'signed-out', cleanupEpoch: this.sessionEpoch };
    }
    const predecessorAccessToken =
      this.session?.refreshToken === refresh.refreshToken ? this.session.accessToken : null;
    if (canPublish()) this.publish({ phase: 'refreshing' });
    const operationEpoch = this.sessionEpoch;
    const operationHandoff =
      operationRecord.handoff === null ? null : handoffSelection(operationRecord.handoff);
    let requestId = refresh.pendingRequestId;
    let selection: NativeAuthRefreshSelection = {
      refreshToken: refresh.refreshToken,
      pendingRequestId: requestId,
    };
    try {
      if (requestId === null) {
        requestId = await createNativeRefreshRequestId(this.dependencies.crypto);
        const pending = await this.dependencies.vault.markRefreshPending(requestId, {
          refreshToken: refresh.refreshToken,
          pendingRequestId: null,
        });
        if (!pending.applied) return { kind: 'stale' };
      }
      const sameRequestId = requestId;
      selection = { refreshToken: refresh.refreshToken, pendingRequestId: sameRequestId };
      const tokens = await this.replayResponseUnknown(() =>
        this.dependencies.api.refresh(refresh.refreshToken, sameRequestId),
      );
      try {
        // Refresh rotation preserves an independent login/signup handoff.
        const saved = await this.dependencies.vault.saveRefreshSuccessor(tokens, selection);
        if (!saved.applied) {
          await this.retireResidualSession(tokens.accessToken, null);
          return { kind: 'stale' };
        }
      } catch {
        return this.handleRefreshWriteFailure(tokens, selection, operationEpoch, canPublish);
      }
      if (
        this.sessionEpoch !== operationEpoch ||
        !this.isCurrentRefresh({ refreshToken: tokens.refreshToken, pendingRequestId: null })
      ) {
        await this.retireStaleRefreshSuccess(tokens);
        return { kind: 'stale' };
      }
      const pendingRevocation =
        this.pendingAppleRevocationRefresh === refresh.refreshToken ||
        this.pendingAppleRevocationRefresh === tokens.refreshToken;
      this.setSession(tokens, predecessorAccessToken);
      if (pendingRevocation) this.pendingAppleRevocationRefresh = tokens.refreshToken;
      this.refreshRetryGate = null;
      const accountOutcome = await this.loadAccount(null, false, canPublish);
      const binding = this.captureSessionBinding(tokens.accessToken);
      if (binding === null) return { kind: 'stale' };
      return accountOutcome === 'deletion-pending'
        ? {
            kind: 'deletion-pending',
            cleanup: { vault: binding.vault, sessionEpoch: binding.epoch },
          }
        : { kind: 'success', binding };
    } catch (error) {
      if (error instanceof NativeAuthVaultFailure) {
        if (this.ownsRefreshOperation(selection, operationEpoch)) {
          if (canPublish()) this.publishStorageUnavailable(true);
          return { kind: 'blocked', failure: error };
        }
        return { kind: 'stale' };
      }
      return this.handleRefreshFailure(
        error,
        selection,
        operationHandoff,
        operationEpoch,
        canPublish,
      );
    }
  }

  private async retireStaleRefreshSuccess(tokens: NativeSessionTokens): Promise<void> {
    await this.retireResidualSession(tokens.accessToken, {
      kind: 'refresh',
      selection: {
        refreshToken: tokens.refreshToken,
        pendingRequestId: null,
      },
    });
  }

  private async handleRefreshWriteFailure(
    tokens: NativeSessionTokens,
    selection: NativeAuthRefreshSelection,
    operationEpoch: number,
    canPublish: () => boolean,
  ): Promise<NativeAuthRefreshOutcome> {
    const completed = await this.retireResidualSession(tokens.accessToken, {
      kind: 'refresh',
      selection,
    });
    if (!completed) return { kind: 'blocked' };
    if (this.sessionEpoch !== operationEpoch) return { kind: 'stale' };
    this.clearMemorySession();
    if (canPublish()) this.publishStorageUnavailable(true);
    return { kind: 'blocked' };
  }

  private async handleRefreshFailure(
    error: unknown,
    selection: NativeAuthRefreshSelection,
    operationHandoff: NativeAuthHandoffSelection | null,
    operationEpoch: number,
    canPublish: () => boolean,
  ): Promise<NativeAuthRefreshOutcome> {
    if (!this.ownsRefreshOperation(selection, operationEpoch)) return { kind: 'stale' };
    if (isNativeAuthProblem(error, 'AUTH_ACCOUNT_DELETION_PENDING')) {
      if (canPublish()) this.publishDeletionPending(error);
      return {
        kind: 'deletion-pending',
        failure: error,
        cleanup: {
          vault: { refresh: selection, handoff: operationHandoff },
          sessionEpoch: operationEpoch,
        },
      };
    }
    if (isNativeAuthProblem(error)) {
      const code = error.problem.code;
      if (code === 'AUTH_REFRESH_INVALID') {
        const cleanupEpoch = await this.clearSelectedRefreshSafely(
          selection,
          operationEpoch,
          canPublish,
        );
        if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch) {
          return { kind: 'stale' };
        }
        if (canPublish()) this.publish({ phase: 'anonymous', notice: 'none' });
        return { kind: 'signed-out', cleanupEpoch, failure: error };
      }
      if (code === 'AUTH_REQUEST_INVALID') {
        if (canPublish()) this.publish({ phase: 'terminal-error', reason: 'contract' });
        return { kind: 'blocked', failure: error };
      }
      if (
        code === 'AUTH_REFRESH_EXPIRED' ||
        code === 'AUTH_SESSION_REVOKED' ||
        code === 'AUTH_REFRESH_REUSED' ||
        code === 'AUTH_REFRESH_AMBIGUOUS_EXPIRED' ||
        code === 'AUTH_ACCOUNT_DISABLED'
      ) {
        const cleanupEpoch = await this.clearSelectedSessionSafely(
          { refresh: selection, handoff: operationHandoff },
          operationEpoch,
          canPublish,
        );
        if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch) {
          return { kind: 'stale' };
        }
        if (canPublish())
          this.publish(
            code === 'AUTH_ACCOUNT_DISABLED'
              ? { phase: 'terminal-error', reason: 'account-unavailable' }
              : { phase: 'anonymous', notice: 'none' },
          );
        return {
          kind: 'signed-out',
          cleanupEpoch,
          failure: error,
          ...(code === 'AUTH_REFRESH_AMBIGUOUS_EXPIRED'
            ? { terminalRemediation: 'restart-login' as const }
            : {}),
        };
      }
      if (code === 'AUTH_REFRESH_IN_PROGRESS' || code === 'AUTH_RATE_LIMITED') {
        this.publishRefreshRetryable(error, canPublish);
        return { kind: 'blocked', failure: error };
      }
    }
    if (error instanceof NativeAuthApiFailure && error.kind === 'contract') {
      if (canPublish()) this.publish({ phase: 'terminal-error', reason: 'contract' });
      return { kind: 'blocked', failure: error };
    }
    this.publishRefreshRetryable(error, canPublish);
    return { kind: 'blocked', failure: error };
  }

  private publishRefreshRetryable(error: unknown, canPublish: () => boolean = () => true): void {
    this.refreshRetryGate = { failure: error, retryAt: this.retryDeadline(error) };
    if (canPublish()) this.publishRefreshRetryGate();
  }

  private publishRefreshRetryGate(): void {
    const gate = this.refreshRetryGate;
    if (gate === null) return;
    this.publish(
      {
        phase: 'retryable-error',
        reason: 'refresh',
        canRetry: true,
        retryAt: gate.retryAt,
      },
      () => this.refreshSession(false, true).then(() => undefined),
    );
  }

  private ownsRefreshOperation(
    selection: NativeAuthRefreshSelection,
    operationEpoch: number,
  ): boolean {
    return this.sessionEpoch === operationEpoch && this.isCurrentRefresh(selection);
  }

  private isAccessRefreshProblem(error: unknown): boolean {
    return (
      isNativeAuthProblem(error, 'AUTH_ACCESS_MISSING') ||
      isNativeAuthProblem(error, 'AUTH_ACCESS_EXPIRED') ||
      isNativeAuthProblem(error, 'AUTH_ACCESS_INVALID')
    );
  }

  private async withSessionBearerRetry<T>(
    operation: (accessToken: string) => Promise<T>,
    allowRefreshDuringLogout = false,
    initialBinding: NativeAuthSessionBinding | null = null,
    options: {
      readonly explicitRefreshRetry?: boolean;
      readonly preserveRefreshFailure?: boolean;
    } = {},
  ): Promise<{ readonly value: T; readonly binding: NativeAuthSessionBinding }> {
    const initialSessionBinding = initialBinding ?? this.captureSessionBinding();
    if (initialSessionBinding === null) throw new NativeAuthApiFailure('contract');
    let binding = initialSessionBinding;
    if (!this.ownsSession(binding)) throw new NativeAuthStateAlreadyPublished();
    let refreshAttempted = false;
    const refreshBinding = async (): Promise<NativeAuthSessionBinding> => {
      refreshAttempted = true;
      const refresh = await this.refreshWithOutcome(
        allowRefreshDuringLogout,
        options.explicitRefreshRetry ?? false,
      );
      if (refresh.kind === 'success') return refresh.binding;
      if (
        (refresh.kind === 'blocked' ||
          refresh.kind === 'signed-out' ||
          refresh.kind === 'deletion-pending') &&
        refresh.failure !== undefined &&
        options.preserveRefreshFailure
      ) {
        throw new NativeAuthBoundFailure(
          refresh.failure,
          binding,
          refresh.kind === 'signed-out' ? refresh.terminalRemediation : undefined,
        );
      }
      throw new NativeAuthStateAlreadyPublished();
    };
    if (this.refreshRetryGate !== null && options.explicitRefreshRetry) {
      binding = await refreshBinding();
      if (!this.ownsSession(binding)) throw new NativeAuthStateAlreadyPublished();
    } else if (this.session !== null && this.dependencies.now() >= this.session.accessExpiresAt) {
      binding = await refreshBinding();
      if (!this.ownsSession(binding)) throw new NativeAuthStateAlreadyPublished();
    }
    try {
      return { value: await operation(binding.accessToken), binding };
    } catch (error) {
      if (!this.ownsSession(binding)) throw new NativeAuthStateAlreadyPublished();
      if (!this.isAccessRefreshProblem(error)) throw new NativeAuthBoundFailure(error, binding);
      if (refreshAttempted) throw new NativeAuthBoundFailure(error, binding);
      const successor = await refreshBinding();
      if (!this.ownsSession(successor)) throw new NativeAuthStateAlreadyPublished();
      try {
        return { value: await operation(successor.accessToken), binding: successor };
      } catch (successorError) {
        if (!this.ownsSession(successor)) throw new NativeAuthStateAlreadyPublished();
        throw new NativeAuthBoundFailure(successorError, successor);
      }
    }
  }

  acceptCurrentPolicy(accepted: boolean): Promise<void> {
    if (!accepted) return Promise.resolve();
    if (this.policyFlight !== null) return this.policyFlight;
    this.policyBrowserEpoch += 1;
    const flight = this.performAcceptCurrentPolicy().finally(() => {
      if (this.policyFlight === flight) this.policyFlight = null;
    });
    this.policyFlight = flight;
    return flight;
  }

  private async performAcceptCurrentPolicy(): Promise<void> {
    if (this.state.phase !== 'policy-required') return;
    const policy = this.state.policy;
    const acceptance: AuthPolicyAcceptance = {
      termsVersion: policy.termsVersion,
      privacyVersion: policy.privacyVersion,
      accepted: true,
    };
    await this.submitCurrentPolicy(acceptance);
  }

  private async submitCurrentPolicy(acceptance: AuthPolicyAcceptance): Promise<void> {
    let binding = this.captureSessionBinding();
    if (binding === null) return;
    try {
      const result = await this.withSessionBearerRetry((access) =>
        this.dependencies.api.acceptPolicy(access, acceptance),
      );
      binding = result.binding;
      if (!this.ownsSession(binding)) return;
      await this.loadAccount(null);
    } catch (error) {
      if (error instanceof NativeAuthStateAlreadyPublished) return;
      if (!(error instanceof NativeAuthBoundFailure)) return;
      binding = error.binding;
      if (!this.ownsSession(binding)) return;
      if (isNativeAuthProblem(error.failure, 'AUTH_POLICY_VERSION_STALE')) {
        await this.loadAccount(null);
        return;
      }
      await this.handleAuthenticatedFailure(
        error.failure,
        () => this.submitCurrentPolicy(acceptance),
        binding,
      );
    }
  }

  logout(scope: 'current' | 'all'): Promise<NativeLogoutResult> {
    if (this.kakaoAttempt !== null) void this.retireKakao(this.kakaoAttempt).catch(() => undefined);
    const active = this.logoutOperation;
    if (active !== null) {
      if (active.frozenScope === null) {
        if (scope === 'all' && active.requestedScope === 'current') {
          active.requestedScope = 'all';
          this.publish({ phase: 'logging-out', scope: 'all' });
        }
        return active.flight;
      }
      if (scope === 'all' && active.frozenScope === 'current') {
        return Promise.resolve({
          outcome: 'not-accepted',
          reason: 'scope-frozen',
          requestedScope: 'all',
          frozenScope: 'current',
        });
      }
      return active.flight;
    }

    // Invalidate pending account projections synchronously and collect same-stack intents for
    // one microtask. Once dispatch begins, the selected scope is immutable.
    this.publicationEpoch += 1;
    this.principalEpoch += 1;
    this.savedPlacePrincipalEpoch += 1;
    this.savedPlaceSessionLineage += 1;
    this.placeDataEpoch = null;
    this.placeProjectionDenied = false;
    this.publish({ phase: 'logging-out', scope });
    const initialAccessToken = this.session?.accessToken ?? null;
    let operation!: NativeLogoutOperation;
    const flight = Promise.resolve()
      .then(() => {
        operation.frozenScope = operation.requestedScope;
        return this.performLogout(operation);
      })
      .finally(() => {
        if (this.logoutOperation === operation) this.logoutOperation = null;
      });
    operation = { requestedScope: scope, frozenScope: null, initialAccessToken, flight };
    this.logoutOperation = operation;
    return flight;
  }

  private async performLogout(operation: NativeLogoutOperation): Promise<NativeLogoutResult> {
    const scope = operation.frozenScope;
    if (scope === null) return { outcome: 'failed', scope: operation.requestedScope };
    const preExistingRefresh = this.refreshFlight;
    let expectedAccessToken = operation.initialAccessToken;
    if (preExistingRefresh !== null) {
      const refresh = await preExistingRefresh;
      if (refresh.kind === 'signed-out') {
        if (this.session === null && this.dependencies.vault.snapshot().refresh === null) {
          this.publish({ phase: 'anonymous', notice: 'signed-out' });
          return { outcome: 'completed', scope };
        }
        return { outcome: 'failed', scope };
      }
      if (refresh.kind !== 'success' || !this.ownsSession(refresh.binding)) {
        return { outcome: 'failed', scope };
      }
      expectedAccessToken = refresh.binding.accessToken;
    }
    this.publicationEpoch += 1;
    let binding =
      expectedAccessToken === null ? null : this.captureSessionBinding(expectedAccessToken);
    if (binding === null) {
      if (this.session === null && this.dependencies.vault.snapshot().refresh === null) {
        this.publish({ phase: 'anonymous', notice: 'signed-out' });
        return { outcome: 'completed', scope };
      }
      return { outcome: 'failed', scope };
    }
    this.publish({ phase: 'logging-out', scope });
    try {
      const result = await this.withSessionBearerRetry(
        (access) => this.dependencies.api.logout(access, scope),
        true,
        binding,
      );
      binding = result.binding;
    } catch (error) {
      if (error instanceof NativeAuthStateAlreadyPublished) return { outcome: 'failed', scope };
      if (!(error instanceof NativeAuthBoundFailure)) return { outcome: 'failed', scope };
      binding = error.binding;
      if (!this.ownsSession(binding)) return { outcome: 'failed', scope };
      await this.handleAuthenticatedFailure(
        error.failure,
        () => this.logout(scope).then(() => undefined),
        binding,
      );
      return { outcome: 'failed', scope };
    }
    if (!this.ownsSession(binding)) return { outcome: 'completed', scope };
    const cleanupEpoch = await this.applyBoundSessionCleanup(
      projectAuthLogoutAction('native').cleanup,
      binding,
    );
    if (cleanupEpoch === null) {
      if (this.ownsSession(binding) && this.dependencies.vault.snapshot().refresh === null) {
        // A concurrent exact cleanup may have durably removed this same session before
        // logout's CAS reached the vault. Finish the still-current memory owner locally,
        // while a non-null successor refresh remains protected by the CAS mismatch.
        this.clearMemorySession();
        this.publish({ phase: 'anonymous', notice: 'signed-out' });
      }
      return { outcome: 'completed', scope };
    }
    if (this.session !== null || this.sessionEpoch !== cleanupEpoch) {
      return { outcome: 'completed', scope };
    }
    this.publish({ phase: 'anonymous', notice: 'signed-out' });
    return { outcome: 'completed', scope };
  }

  prepareWithdrawal(): Promise<WithdrawalConfirmation | null> {
    if (this.withdrawalPreparationFlight !== null) return this.withdrawalPreparationFlight;
    this.withdrawalPreparationFlight = this.performWithdrawalPreparation().finally(() => {
      this.withdrawalPreparationFlight = null;
    });
    return this.withdrawalPreparationFlight;
  }

  private async performWithdrawalPreparation(): Promise<WithdrawalConfirmation | null> {
    if (!this.principalBindingsActive) {
      this.publishRetryable('withdrawal-revalidation', () =>
        this.prepareWithdrawal().then(() => undefined),
      );
      return null;
    }
    this.publish({ phase: 'preparing-withdrawal' });
    let binding = this.captureSessionBinding();
    if (binding === null) return null;
    try {
      const result = await this.withSessionBearerRetry((access) =>
        this.dependencies.api.me(access),
      );
      binding = result.binding;
      if (!this.ownsSession(binding)) return null;
      const account = result.value;
      if (account.policyAcceptanceRequired) {
        await this.publishAccount(account, null, binding);
        return null;
      }
      if (!this.principalBindingsActive || !this.ownsSession(binding)) {
        this.publishRetryable('withdrawal-revalidation', () =>
          this.prepareWithdrawal().then(() => undefined),
        );
        return null;
      }
      const confirmation = Object.freeze({
        kind: 'native-withdrawal-confirmation' as const,
      });
      this.withdrawalSnapshots.set(confirmation, {
        provider: account.provider,
        handoffEpoch: this.handoffEpoch,
        accessToken: binding.accessToken,
        epoch: binding.epoch,
        publicationEpoch: binding.publicationEpoch,
        principalEpoch: this.principalEpoch,
        vault: binding.vault,
      });
      this.activeWithdrawalConfirmation = confirmation;
      this.publish({ phase: 'withdrawal-confirmation' });
      return confirmation;
    } catch (error) {
      if (error instanceof NativeAuthStateAlreadyPublished) return null;
      if (!(error instanceof NativeAuthBoundFailure)) return null;
      binding = error.binding;
      if (!this.ownsSession(binding)) return null;
      await this.handleAuthenticatedFailure(
        error.failure,
        () => this.prepareWithdrawal().then(() => undefined),
        binding,
      );
      return null;
    }
  }

  cancelWithdrawalConfirmation(): boolean {
    if (
      this.state.phase !== 'withdrawal-confirmation' ||
      this.session === null ||
      this.activeWithdrawalConfirmation === null
    ) {
      return false;
    }

    // Cancellation is deliberately token-independent and app-local. Advancing only the
    // publication generation invalidates every confirmation captured from the current account
    // projection without changing the session, principal, vault or Backend state.
    this.publicationEpoch += 1;
    this.activeWithdrawalConfirmation = null;
    this.publish({ phase: 'authenticated', policyAcceptanceRequired: false });
    return true;
  }

  async confirmWithdrawal(confirmation: WithdrawalConfirmation): Promise<void> {
    const snapshot = this.withdrawalSnapshots.get(confirmation);
    this.withdrawalSnapshots.delete(confirmation);
    if (this.state.phase !== 'withdrawal-confirmation') return;
    // A cancelled confirmation may arrive after the user has opened a newer confirmation.
    // Only the exact active capability may consume or replace the current presentation.
    if (this.activeWithdrawalConfirmation !== confirmation) return;
    this.activeWithdrawalConfirmation = null;
    if (snapshot === undefined || !this.ownsWithdrawal(snapshot)) {
      this.publishRetryable('withdrawal-revalidation', () =>
        this.prepareWithdrawal().then(() => undefined),
      );
      return;
    }

    // Consume the exact principal binding before dispatch. Access refresh, app background or
    // another session transition cannot silently retarget this destructive request.
    this.publish({ phase: 'withdrawing' });
    let result: 204 | Awaited<ReturnType<NativeAuthApi['withdraw']>>;
    try {
      result = await this.dependencies.api.withdraw(snapshot.accessToken);
    } catch (error) {
      if (!this.ownsWithdrawal(snapshot)) return;
      if (isOutcomeUnknownNativeAuthFailure(error)) {
        if (snapshot.provider === 'apple' && snapshot.handoffEpoch !== this.handoffEpoch) return;
        this.publishRetryable('withdrawal-result-unknown', () =>
          this.probeWithdrawalResult(snapshot),
        );
        return;
      }
      // No automatic refresh/replay of DELETE. The user must obtain a fresh account projection
      // and explicitly confirm again if the exact bound access is no longer current.
      this.publishRetryable(
        'withdrawal-revalidation',
        () => this.prepareWithdrawal().then(() => undefined),
        error,
      );
      return;
    }
    if (!this.ownsWithdrawal(snapshot)) return;
    const cleanupEpoch = await this.applyBoundSessionCleanup(
      projectAccountDeletionAction(
        result === 204 ? 204 : result.state === 'deleted-provider-action-required' ? 200 : 202,
        'native',
      ).cleanup,
      snapshot,
    );
    if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch)
      return;
    this.publish(
      result === 204
        ? { phase: 'anonymous', notice: 'deleted' }
        : result.state === 'deleted-provider-action-required'
          ? { phase: 'anonymous', notice: 'deleted-provider-action-required' }
          : { phase: 'deletion-pending' },
    );
  }

  private async probeWithdrawalResult(snapshot: WithdrawalSnapshot): Promise<void> {
    const stillCurrentAttempt = () =>
      snapshot.provider !== 'apple' || snapshot.handoffEpoch === this.handoffEpoch;
    if (!stillCurrentAttempt()) return;
    const binding = this.captureSessionBinding(snapshot.accessToken);
    if (binding === null) return;
    const notice = snapshot.provider === 'apple' ? 'apple-withdrawal-result-unknown' : 'deleted';
    try {
      const account = await this.dependencies.api.me(snapshot.accessToken);
      if (!this.ownsSession(binding) || !stillCurrentAttempt()) return;
      await this.publishAccount(account, null, binding, stillCurrentAttempt);
    } catch (error) {
      if (!this.ownsSession(binding) || !stillCurrentAttempt()) return;
      if (isNativeAuthProblem(error, 'AUTH_ACCOUNT_DELETION_PENDING')) {
        const cleanupEpoch = await this.applyBoundSessionCleanup(
          projectAccountDeletionAction(202, 'native').cleanup,
          binding,
          stillCurrentAttempt,
        );
        if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch) {
          return;
        }
        if (stillCurrentAttempt()) this.publish({ phase: 'deletion-pending' });
        return;
      }
      if (this.isAccessRefreshProblem(error)) {
        const refresh = await this.refreshWithOutcome(false, false, stillCurrentAttempt);
        if (!stillCurrentAttempt()) return;
        if (refresh.kind === 'deletion-pending') {
          await this.applyRefreshDeletionPending(refresh.cleanup, stillCurrentAttempt);
          return;
        }
        if (
          refresh.kind === 'signed-out' &&
          this.session === null &&
          this.sessionEpoch === refresh.cleanupEpoch &&
          this.dependencies.vault.snapshot().refresh === null
        ) {
          this.publish({ phase: 'anonymous', notice });
        }
        return;
      }
      if (isNativeAuthProblem(error, 'AUTH_SESSION_REVOKED')) {
        const cleanupEpoch = await this.applyBoundSessionCleanup(
          'native-session',
          binding,
          stillCurrentAttempt,
        );
        if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch) {
          return;
        }
        if (stillCurrentAttempt()) this.publish({ phase: 'anonymous', notice });
        return;
      }
      if (isNativeAuthProblem(error, 'AUTH_ACCOUNT_DISABLED')) {
        const cleanupEpoch = await this.applyBoundSessionCleanup(
          'native-session',
          binding,
          stillCurrentAttempt,
        );
        if (cleanupEpoch === null || this.session !== null || this.sessionEpoch !== cleanupEpoch) {
          return;
        }
        if (stillCurrentAttempt())
          this.publish({ phase: 'terminal-error', reason: 'account-unavailable' });
        return;
      }
      this.publishRetryable(
        'withdrawal-result-unknown',
        () => this.probeWithdrawalResult(snapshot),
        error,
      );
    }
  }

  private async applyRefreshDeletionPending(
    cleanup: NativeAuthRefreshCleanupBinding,
    canPublish: () => boolean = () => true,
  ): Promise<void> {
    if (this.sessionEpoch !== cleanup.sessionEpoch) return;
    try {
      const result = await this.dependencies.vault.clearSelectedSession(cleanup.vault);
      if (!result.applied || this.sessionEpoch !== cleanup.sessionEpoch) return;
      this.clearMemorySession();
      const cleanupEpoch = this.sessionEpoch;
      if (this.session !== null || this.sessionEpoch !== cleanupEpoch) return;
      if (canPublish()) this.publish({ phase: 'deletion-pending' });
    } catch {
      if (this.sessionEpoch === cleanup.sessionEpoch)
        if (canPublish()) this.publishStorageUnavailable(true);
    }
  }

  private async resumeForeground(expectedInvalidationGeneration: number | null): Promise<boolean> {
    if (this.appleCleanupPending) return false;
    const stillCurrent = () =>
      expectedInvalidationGeneration === null ||
      expectedInvalidationGeneration === this.savedPlaceBindingInvalidationGeneration;
    const finish = () => {
      if (!stillCurrent()) return false;
      this.principalBindingsActive = true;
      return true;
    };
    if (!stillCurrent()) return false;
    await this.boot();
    if (!stillCurrent()) return false;
    if (
      this.state.phase === 'retryable-error' &&
      this.state.retryAt !== null &&
      this.dependencies.now() < this.state.retryAt
    ) {
      return finish();
    }
    if (this.signupFlight !== null) {
      await this.signupFlight;
      if (!stillCurrent()) return false;
    }
    const handoff = this.dependencies.vault.snapshot().handoff;
    if (handoff !== null && handoff.signup === null) {
      const handoffEpoch = this.handoffEpoch;
      if (this.loginHandoffExpired(handoff)) {
        if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) {
          return finish();
        }
        if (!stillCurrent()) return false;
        await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
        return finish();
      }
      if (
        this.dependencies.vault.snapshot().refresh === null &&
        this.state.phase !== 'opening-browser' &&
        this.state.phase !== 'waiting-for-link'
      ) {
        this.publish({ phase: 'login-recovery', returnTarget: handoff.returnTarget });
        return finish();
      }
    }
    if (handoff?.signup !== null && handoff?.signup !== undefined) {
      const handoffEpoch = this.handoffEpoch;
      const expiry = parseCanonicalInstantEpochNanoseconds(handoff.signup.expiresAt);
      if (isNativeSignupExpired(expiry, this.dependencies.now())) {
        if (!(await this.clearSelectedHandoff(handoffSelection(handoff), handoffEpoch))) {
          return finish();
        }
        if (!stillCurrent()) return false;
        if (handoffEpoch !== this.handoffEpoch) return finish();
        await this.recoverAmbientOr({ phase: 'anonymous', notice: 'expired' }, null, handoffEpoch);
        return finish();
      }
      // R39: resume refreshes only public Native bootstrap policy metadata. The exact
      // ticket/verifier remains in SecureStore and no OAuth or continuation mutation runs.
      await this.loadSignupPolicy(handoff, this.handoffEpoch);
      return finish();
    }
    if (this.session !== null && this.dependencies.now() >= this.session.accessExpiresAt) {
      await this.refreshSession();
      if (!stillCurrent()) return false;
    }
    return finish();
  }

  async onForeground(
    lease?: NativeSavedPlaceForegroundLease,
  ): Promise<NativeSavedPlaceForegroundResult | null> {
    const record = lease === undefined ? null : this.savedPlaceForegroundLeases.get(lease);
    if (lease !== undefined) this.savedPlaceForegroundLeases.delete(lease);
    if (lease !== undefined && record === undefined) return null;
    if (
      record !== null &&
      record !== undefined &&
      record.invalidationGeneration !== this.savedPlaceBindingInvalidationGeneration
    ) {
      return null;
    }
    let resumed = true;
    if (!this.appleAvailable) void this.prepareAppleLogin();
    try {
      resumed = await this.resumeForeground(record?.invalidationGeneration ?? null);
    } catch {
      resumed = false;
    }
    if (record === null || record === undefined) return null;
    if (record.invalidationGeneration !== this.savedPlaceBindingInvalidationGeneration) {
      return null;
    }
    this.savedPlaceForegroundGeneration += 1;
    const generation = this.savedPlaceForegroundGeneration;
    if (
      !resumed ||
      !record.hadSession ||
      this.session === null ||
      this.state.phase !== 'authenticated' ||
      this.state.policyAcceptanceRequired
    ) {
      return Object.freeze({ generation, outcome: 'UNAVAILABLE' });
    }
    if (record.lineage !== this.savedPlaceSessionLineage) {
      return Object.freeze({ generation, outcome: 'CHANGED' });
    }
    return Object.freeze({
      generation,
      outcome: 'SAME',
      principalEpoch: this.savedPlacePrincipalEpoch,
    });
  }

  async retry(): Promise<void> {
    if (this.residualCleanupHead() !== null) {
      await this.retryResidualCleanup();
      return;
    }
    if (this.retryOperation === null) return;
    if (
      this.state.phase === 'retryable-error' &&
      this.state.retryAt !== null &&
      this.dependencies.now() < this.state.retryAt
    ) {
      return;
    }
    if (this.retryFlight !== null) return this.retryFlight;
    const operation = this.retryOperation;
    this.retryFlight = operation().finally(() => {
      this.retryFlight = null;
    });
    await this.retryFlight;
  }

  async openPolicy(kind: 'terms' | 'privacy'): Promise<void> {
    const state = this.state;
    if (state.phase !== 'signup-policy-required' && state.phase !== 'policy-required') return;
    let binding: NativeAuthPolicyBinding | null = null;
    if (state.phase === 'signup-policy-required') {
      const handoff = this.dependencies.vault.snapshot().handoff;
      if (handoff !== null) {
        binding = { kind: 'handoff', binding: this.captureHandoffBinding(handoff) };
      }
    } else {
      const session = this.captureSessionBinding();
      if (session !== null) binding = { kind: 'session', binding: session };
    }
    if (binding === null || !this.ownsPolicy(binding)) return;
    const operationEpoch = ++this.policyBrowserEpoch;
    await this.openTrustedPolicyUrl(state.policy[kind], state, binding, operationEpoch);
  }

  private async openTrustedPolicyUrl(
    url: string,
    returnState: Extract<
      NativeAuthState,
      { readonly phase: 'signup-policy-required' | 'policy-required' }
    >,
    binding: NativeAuthPolicyBinding,
    operationEpoch: number,
  ): Promise<void> {
    const stateEpoch = this.stateEpoch;
    try {
      await this.dependencies.browser.openPolicy(url);
      if (
        operationEpoch !== this.policyBrowserEpoch ||
        stateEpoch !== this.stateEpoch ||
        !this.ownsPolicy(binding)
      ) {
        return;
      }
      if (this.state.phase === 'retryable-error' && this.state.reason === 'browser') {
        this.publish(returnState);
      }
    } catch (error) {
      if (
        operationEpoch !== this.policyBrowserEpoch ||
        stateEpoch !== this.stateEpoch ||
        !this.ownsPolicy(binding)
      ) {
        return;
      }
      this.publishRetryable(
        'browser',
        () => this.openTrustedPolicyUrl(url, returnState, binding, operationEpoch),
        error,
      );
    }
  }

  async clearLocalSession(): Promise<void> {
    if (this.kakaoAttempt !== null) await this.retireKakao(this.kakaoAttempt).catch(() => undefined);
    this.handoffEpoch += 1;
    this.appleAttemptEpoch = null;
    this.policyBrowserEpoch += 1;
    this.loginFlight = null;
    this.linkFlight = null;
    this.linkFlightValue = null;
    this.acceptedCallback = null;
    this.pendingMembership = null;
    this.membershipFlight = null;
    this.signupFlight = null;
    this.signupCancelFlight = null;
    try {
      this.clearMemorySession();
      await this.dependencies.vault.clearAllLocal();
      this.pendingAppleRevocationRefresh = null;
      this.appleCleanupPending = false;
      this.handoffPresentationGenerations.clear();
      for (const [accessToken, operation] of this.residualCleanupLedger) {
        operation.localCleanupPending = false;
        if (!operation.revokePending) this.residualCleanupLedger.delete(accessToken);
      }
      this.deferredReturn = null;
      this.syncResidualRecovery();
      this.publish({ phase: 'anonymous', notice: 'none' });
    } catch {
      this.syncResidualRecovery();
      this.publishStorageUnavailable(true);
    }
  }

  /** Ephemeral access only; callers must never persist or log this snapshot. */
  currentAccessToken(): string | null {
    return this.session?.accessToken ?? null;
  }

  private async handleAuthenticatedFailure(
    error: unknown,
    retry: RetryOperation | undefined,
    binding: NativeAuthSessionBinding,
    canPublish: () => boolean = () => true,
  ): Promise<void> {
    if (error instanceof NativeAuthStateAlreadyPublished) return;
    if (!this.ownsSession(binding) || !canPublish()) return;
    if (this.publishDeletionPending(error)) return;
    let cleanupEpoch: number | undefined;
    if (isNativeAuthProblem(error)) {
      const action = projectAuthProblemAction(error.problem.code, 'native');
      if (action.cleanup === 'native-session') {
        const appliedEpoch = await this.applyBoundSessionCleanup(
          action.cleanup,
          binding,
          canPublish,
        );
        if (appliedEpoch === null) return;
        cleanupEpoch = appliedEpoch;
      } else if (action.cleanup !== 'none') {
        if (!(await this.applyCleanupSafely(action.cleanup)) || !this.ownsSession(binding)) return;
      }
      if (
        !canPublish() ||
        (cleanupEpoch === undefined
          ? !this.ownsSession(binding)
          : this.session !== null || this.sessionEpoch !== cleanupEpoch)
      ) {
        return;
      }
      if (
        error.problem.code === 'AUTH_ACCOUNT_DISABLED' ||
        error.problem.code === 'AUTH_SESSION_REVOKED' ||
        error.problem.code === 'AUTH_REFRESH_REUSED' ||
        error.problem.code === 'AUTH_REFRESH_EXPIRED'
      ) {
        this.publish({ phase: 'terminal-error', reason: 'account-unavailable' });
        return;
      }
      if (error.problem.code === 'AUTH_FORBIDDEN') {
        this.publish({ phase: 'terminal-error', reason: 'forbidden' });
        return;
      }
    }
    if (
      !canPublish() ||
      (cleanupEpoch === undefined
        ? !this.ownsSession(binding)
        : this.session !== null || this.sessionEpoch !== cleanupEpoch)
    ) {
      return;
    }
    if (error instanceof NativeAuthApiFailure && error.kind === 'contract') {
      this.publish({ phase: 'terminal-error', reason: 'contract' });
      return;
    }
    this.publishRetryable('account', retry ?? null, error);
  }

  private async recoverAmbientOr(
    fallback: NativeAuthState,
    retry: RetryOperation | null = null,
    handoffEpoch: number | null = null,
  ): Promise<void> {
    if (handoffEpoch !== null && handoffEpoch !== this.handoffEpoch) return;
    if (this.dependencies.vault.snapshot().refresh !== null) {
      const recovered = await this.refreshWithOutcome(
        false,
        false,
        () => handoffEpoch === null || handoffEpoch === this.handoffEpoch,
      );
      if (handoffEpoch !== null && handoffEpoch !== this.handoffEpoch) return;
      if (recovered.publicationSkipped) {
        // A cancellation can join after the older probe already skipped its publication.
        // Re-project only for this still-current recovery, without replaying token rotation.
        const ownsPresentation = () => handoffEpoch === null || handoffEpoch === this.handoffEpoch;
        if (recovered.kind === 'success' && this.ownsSession(recovered.binding)) {
          await this.loadAccount(null, false, ownsPresentation);
        } else if (recovered.kind === 'blocked') {
          if (this.refreshRetryGate !== null) this.publishRefreshRetryGate();
          else if (
            recovered.failure instanceof NativeAuthVaultFailure ||
            recovered.failure === undefined
          )
            this.publishStorageUnavailable(true);
          else {
            const binding = this.captureSessionBinding();
            if (binding !== null)
              await this.handleAuthenticatedFailure(
                recovered.failure,
                undefined,
                binding,
                ownsPresentation,
              );
          }
        } else if (recovered.kind === 'deletion-pending') {
          this.publish({ phase: 'deletion-pending' });
        }
      }
      if (recovered.kind === 'success') return;
      if (this.dependencies.vault.snapshot().refresh !== null) return;
    }
    if (handoffEpoch !== null && handoffEpoch !== this.handoffEpoch) return;
    this.publish(fallback, retry);
  }

  private async applyCleanup(
    scope: Exclude<AuthCleanupScope, 'native-session'>,
    onSessionCleared?: () => void,
  ): Promise<void> {
    if (scope === 'none') return;
    if (scope === 'native-login-handoff-only') {
      // Selected handoffs require an exact verifier/ticket binding. Callers with endpoint
      // context use applySelectedCleanup; a generic projection must not clear newer state.
      return;
    }
    if (scope === 'native-signup-handoff-only') {
      // See the login-handoff branch above.
      return;
    }
    if (scope === 'native-refresh-pending-only') {
      this.clearMemorySession();
      onSessionCleared?.();
      await this.dependencies.vault.clearRefreshPending();
      return;
    }
  }

  private async applyCleanupSafely(
    scope: Exclude<AuthCleanupScope, 'native-session'>,
    onSessionCleared?: () => void,
    onFailureBeforePublish?: () => void,
  ): Promise<boolean> {
    try {
      await this.applyCleanup(scope, onSessionCleared);
      return true;
    } catch {
      onFailureBeforePublish?.();
      this.publishStorageUnavailable(true);
      return false;
    }
  }

  private async applyBoundSessionCleanup(
    scope: AuthCleanupScope,
    binding: NativeAuthSessionBinding,
    canPublish: () => boolean = () => true,
  ): Promise<number | null> {
    if (scope !== 'native-session' || !this.ownsSession(binding)) return null;
    try {
      const result = await this.dependencies.vault.clearSelectedSession(binding.vault);
      if (!result.applied || !this.ownsSession(binding)) return null;
      this.clearMemorySession();
      return this.sessionEpoch;
    } catch {
      if (this.ownsSession(binding)) {
        this.invalidateSavedPlacePrincipal();
        if (canPublish()) this.publishStorageUnavailable(true);
      }
      return null;
    }
  }

  private async applyBoundRefreshPendingCleanup(
    binding: NativeAuthSessionBinding,
    onSessionCleared?: () => void,
  ): Promise<number | null> {
    const selection = binding.vault.refresh;
    if (selection === null || !this.ownsSession(binding)) return null;
    try {
      const result = await this.dependencies.vault.clearSelectedRefresh(selection);
      if (!result.applied || !this.ownsSession(binding)) return null;
      this.clearMemorySession();
      onSessionCleared?.();
      return this.sessionEpoch;
    } catch {
      if (this.ownsSession(binding) && this.isCurrentRefresh(selection)) {
        this.invalidateSavedPlacePrincipal();
        this.publishStorageUnavailable(true);
      }
      return null;
    }
  }

  private isCurrentHandoff(selection: NativeAuthHandoffSelection): boolean {
    const handoff = this.dependencies.vault.snapshot().handoff;
    return (
      handoff !== null &&
      handoff.verifier === selection.verifier &&
      (handoff.signup?.ticket ?? null) === selection.signupTicket
    );
  }

  private async applySelectedCleanup(
    scope: AuthCleanupScope,
    selection: NativeAuthHandoffSelection,
    handoffEpoch: number | null = null,
  ): Promise<boolean> {
    if (scope === 'native-login-handoff-only' || scope === 'native-signup-handoff-only') {
      return this.clearSelectedHandoff(selection, handoffEpoch);
    }
    if (scope === 'native-session') return false;
    return this.applyCleanupSafely(scope);
  }

  private async clearSelectedHandoff(
    selection: NativeAuthHandoffSelection,
    handoffEpoch: number | null = null,
  ): Promise<boolean> {
    try {
      if (handoffEpoch !== null && handoffEpoch !== this.handoffEpoch) return false;
      if (!this.isCurrentHandoff(selection)) return false;
      const result = await this.dependencies.vault.clearSelectedHandoff(selection);
      // A newer handoff may have entered the serialized vault queue between the snapshot
      // and this CAS-style mutation. In that case the stale outcome owns no UI transition.
      if (result.applied) this.releaseHandoffPresentation(selection.verifier);
      return result.applied;
    } catch {
      if (handoffEpoch === null || handoffEpoch === this.handoffEpoch) {
        this.publishStorageUnavailable(true);
      }
      return false;
    }
  }

  private publishDeletionPending(error: unknown): boolean {
    if (!isNativeAuthProblem(error, 'AUTH_ACCOUNT_DELETION_PENDING')) return false;
    // The generic authenticated/refresh projection intentionally owns no selected-handoff
    // cleanup. Endpoint-specific ticket/signup branches apply their narrower cleanup above.
    if (projectAuthProblemAction(error.problem.code, 'native').cleanup !== 'none') return false;
    this.publish({ phase: 'deletion-pending' });
    return true;
  }

  private isCurrentRefresh(selection: NativeAuthRefreshSelection): boolean {
    const refresh = this.dependencies.vault.snapshot().refresh;
    return (
      refresh !== null &&
      refresh.refreshToken === selection.refreshToken &&
      refresh.pendingRequestId === selection.pendingRequestId
    );
  }

  private async clearSelectedRefreshSafely(
    selection: NativeAuthRefreshSelection,
    operationEpoch: number,
    canPublish: () => boolean = () => true,
  ): Promise<number | null> {
    try {
      const result = await this.dependencies.vault.clearSelectedRefresh(selection);
      if (!result.applied || this.sessionEpoch !== operationEpoch) return null;
      this.clearMemorySession();
      return this.sessionEpoch;
    } catch {
      if (canPublish() && this.isCurrentRefresh(selection)) this.publishStorageUnavailable(true);
      return null;
    }
  }

  private async clearSelectedSessionSafely(
    selection: NativeAuthVaultSessionSelection,
    operationEpoch: number,
    canPublish: () => boolean = () => true,
  ): Promise<number | null> {
    try {
      const result = await this.dependencies.vault.clearSelectedSession(selection);
      if (!result.applied || this.sessionEpoch !== operationEpoch) return null;
      this.clearMemorySession();
      return this.sessionEpoch;
    } catch {
      if (
        canPublish() &&
        selection.refresh !== null &&
        this.sessionEpoch === operationEpoch &&
        this.isCurrentRefresh(selection.refresh)
      ) {
        this.publishStorageUnavailable(true);
      }
      return null;
    }
  }
}
