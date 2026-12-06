import {
  EXTRACTION_HISTORY_MAX_BYTES,
  decodeExtractionHistoryPage,
  decodeSavedExtractionHistorySource,
  type ExtractionHistoryKind,
  type ExtractionHistoryPage,
  type SavedExtractionHistorySource,
} from '@pinpop/shared/extraction-job';
import type {NativeTikTokCreateJournal, TikTokCreateBody, TikTokCreateAttempt} from './tiktok-create-journal';
import {parseNeutralExtractionJobList, parseNeutralExtractionJobProgress, parseNeutralExtractionSelection, parseLegacyNeutralExtractionSelection, type LegacyNeutralExtractionSelection, parseNeutralNotificationList, parseNeutralNotificationSummary, parseNeutralNotificationResolution} from '@pinpop/shared/extraction-job';
import { parseTikTokPostUrl, parseYoutubeVideoUrl } from '@pinpop/shared';
import {decodeSocialSourceCapabilities, parseYoutubeExtractionSelection, SOCIAL_SOURCE_CONTRACT,
  type SourceCapabilities, type YoutubeExtractionSelection} from '@pinpop/shared/extraction-job';
import {NEUTRAL_PLACE_HEADER} from '@pinpop/shared';
import { parseClientExtractionProblem, type ClientExtractionProblem as ExtractionJobProblem } from '@pinpop/shared';
import { decodeTikTokAdmissionCapability, parseTikTokExtractionSelection, type TikTokExtractionSelection, TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER, EXTRACTION_COMPLETION_HEADER, parseNeutralExtractionJob, parseHybridExtractionJob, parseHybridExtractionJobList, parseHybridExtractionJobProgress, parseHybridExtractionSelection, parseHybridNotificationList, parseHybridNotificationSummary, parseHybridNotificationResolution } from '@pinpop/shared/extraction-job';
import type { CompletionClientExtractionJob as ExtractionJob, CompletionClientExtractionJobList as ExtractionJobList, CompletionClientExtractionSelection as AnyExtractionJobSelection, CompletionClientNotificationList as ExtractionNotificationList, CompletionClientNotificationResolution as ExtractionNotificationResolution, CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import { effectivePlaceProfile, type PlaceEffectiveProfile } from '@pinpop/shared';
import { AUTH_ACCESS_TOKEN_PREFIX, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import { decodeExtractionJson, parseExtractionJob, parseExtractionJobProgress, parseExtractionJobList, parseExtractionJobProblem, parseExtractionJobSelectionV2, parseExtractionNotificationList, parseExtractionNotificationResolution, parseExtractionNotificationSummary, parseNativeNotificationDevice, parseNativeShareIngestionGrant, parsePinPopServerTime, type NativeNotificationDevice, type NativeShareIngestionGrant } from '@pinpop/shared/extraction-job';

import { requireNormalizedOrigin } from '../auth/auth-url';

const TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const JSON_TYPE = 'application/json';
const PROBLEM_TYPE = 'application/problem+json';

function version(value: unknown): unknown {
  return typeof value === 'object' && value !== null && 'schemaVersion' in value ? value.schemaVersion : null;
}

export type NativeExtractionSelection = AnyExtractionJobSelection | LegacyNeutralExtractionSelection | TikTokExtractionSelection | YoutubeExtractionSelection;
type SourceSelector = SourceCapabilities['selector'];

export function isNativeNaverSelection(value: NativeExtractionSelection | null | undefined):
  value is Extract<NativeExtractionSelection, {schemaVersion: 'extraction-job-selection.v3' | 'extraction-job-selection.v4' | 'extraction-job-selection.v5' | 'extraction-job-selection.tiktok.v1' | 'extraction-job-selection.youtube.v1'}> {
  return value?.schemaVersion === 'extraction-job-selection.v3' || value?.schemaVersion === 'extraction-job-selection.v4' ||
    value?.schemaVersion === 'extraction-job-selection.v5' ||
    value?.schemaVersion === 'extraction-job-selection.tiktok.v1' || value?.schemaVersion === 'extraction-job-selection.youtube.v1';
}

export function nativeExtractionSourceUrl(value: NativeExtractionSelection): string {
  return 'canonicalUrl' in value.source ? value.source.canonicalUrl : value.source.normalizedUrl;
}


export type ExtractionJobRequestResult<T> =
  | { readonly kind: 'producer-disabled'; readonly source?: 'TIKTOK' | 'YOUTUBE' }
  | { readonly kind: 'success'; readonly value: T; readonly serverTimeMs: number; readonly sourceContract?: Exclude<SourceSelector, null>; readonly instagramAgeRestricted?: true }
  | {
      readonly kind: 'problem';
      readonly problem: ExtractionJobProblem;
      readonly serverTimeMs: number;
      /** Local scheduling hint; null is malformed, undefined means absent. */
      readonly retryAfterMs?: number | null;
    }
  | { readonly kind: 'auth-problem'; readonly problem: AuthProblem }
  | { readonly kind: 'transport'; readonly outcomeUnknown: boolean }
  | { readonly kind: 'invalid-response' };

export type ExtractionHistoryQuery =
  | { readonly kind: ExtractionHistoryKind; readonly cursor: string | null }
  | { readonly kind: 'source'; readonly sourceId: string; readonly cursor: string | null };

export type ExtractionHistoryRead =
  | { readonly kind: 'page'; readonly value: ExtractionHistoryPage }
  | { readonly kind: 'source'; readonly value: SavedExtractionHistorySource }
  | { readonly kind: 'missing' | 'unavailable' };

export interface NativeExtractionJobRequesterDependencies {
  readonly apiOrigin: string;
  readonly fetch: typeof fetch;
  readonly capabilityFetch?: typeof fetch;
  readonly tiktokCreateJournal?: NativeTikTokCreateJournal;
  readonly youtubeCreateJournal?: NativeTikTokCreateJournal;
  readonly socialCapabilities?: NativeSocialSourceCapabilities;
  readonly qualityEnabled?: boolean;
  readonly placeProfile?: PlaceEffectiveProfile;
}

type Parser<T> = (value: unknown, sourceContract: string | null) => T;

export function parseNativeRetryAfter(value: string | null, serverTimeMs: number): number | null | undefined {
  if (value === null) return undefined;
  if (/^[1-9]\d{0,3}$/.test(value)) {
    const seconds = Number(value);
    return seconds <= 3600 ? seconds * 1000 : null;
  }
  // Only an IMF-fixdate is accepted; Date.parse alone accepts arbitrary strings.
  if (!/^(Mon|Tue|Wed|Thu|Fri|Sat|Sun), \d{2} (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) \d{4} \d{2}:\d{2}:\d{2} GMT$/.test(value)) return null;
  const deadline = Date.parse(value);
  const delay = deadline - serverTimeMs;
  return Number.isFinite(deadline) && new Date(deadline).toUTCString() === value && delay >= 0 && delay <= 3_600_000 ? delay : null;
}

function reportInvalidExtractionResponse(stage: string, response: Response, _error?: unknown): void {
  const mediaType = response.headers.get('Content-Type')?.split(';', 1)[0]?.toLowerCase();
  const declaredLength = response.headers.get('Content-Length');
  console.warn('[PinPop extraction result]', {
    event: 'invalid-response',
    stage,
    status: response.status,
    contentType: mediaType === JSON_TYPE || mediaType === PROBLEM_TYPE ? mediaType : 'other',
    contentLength: declaredLength !== null && /^\d{1,9}$/.test(declaredLength) ? Number(declaredLength) : null,
  });
}

export class NativeExtractionJobRequester {
  private readonly origin: string;
  readonly placeProfile: PlaceEffectiveProfile;
  private readonly tikTokAdmission: TikTokAdmission;
  private readonly knownTikTokJobs = new Set<string>();
  private readonly knownYoutubeJobs = new Set<string>();
  private readonly uncertainRetryContracts = new Map<string, SourceSelector>();

  constructor(private readonly dependencies: NativeExtractionJobRequesterDependencies) {
    this.placeProfile = dependencies.placeProfile ?? effectivePlaceProfile(process.env.EXPO_PUBLIC_PINPOP_PLACE_PROFILE, dependencies.qualityEnabled === undefined ? process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED : dependencies.qualityEnabled ? 'true' : 'false');
    if (!['LEGACY_V1', 'QUALITY_V2', 'NAVER_V1'].includes(this.placeProfile)) throw new Error('Invalid place profile');
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
    this.tikTokAdmission = new TikTokAdmission(this.origin, dependencies.capabilityFetch ?? dependencies.fetch);
  }

  refreshTikTokAdmission(): void {
    if (this.placeProfile === 'NAVER_V1') {
      this.tikTokAdmission.invalidate();
      void this.tikTokAdmission.permits();
      this.dependencies.socialCapabilities?.invalidate();
      void this.dependencies.socialCapabilities?.read();
    }
  }

  suspendTikTokAdmission(): void {
    this.tikTokAdmission.invalidate();
    this.dependencies.socialCapabilities?.invalidate();
  }

  async create(
    accessToken: string,
    input: Readonly<{ url: string; clientRequestId: string; deviceRegistrationId: string | null; completionMode?: 'MANUAL' | 'HYBRID' }>,
    signal?: AbortSignal,
    mutation?: {readonly epoch: string | null; readonly current: () => boolean; readonly owner?: () => Promise<string | null>},
  ) {
    const { completionMode = 'HYBRID', ...original } = input;
    if (parseYoutubeVideoUrl(original.url) !== null) {
      return this.createYoutube(accessToken, original, completionMode, signal, mutation);
    }
    const tiktok = parseTikTokPostUrl(original.url);
    if (tiktok !== null && (this.placeProfile !== 'NAVER_V1' || signal?.aborted || !await this.tikTokAdmission.permits())) {
      return { kind: 'producer-disabled', source: 'TIKTOK' } as const;
    }
    const permit = tiktok === null ? () => true : this.tikTokAdmission.currentPermit();
    const current = () => !signal?.aborted && permit() && (mutation?.current() ?? true);
    const notSent = {kind: 'transport', outcomeUnknown: false} as const;
    if (!current()) return notSent;
    const body: TikTokCreateBody = {url: tiktok?.normalizedUrl ?? original.url,
      clientRequestId: original.clientRequestId, deviceRegistrationId: original.deviceRegistrationId};
    const send = (frozenBody: TikTokCreateBody, frozenCompletion: TikTokCreateAttempt['completionMode'],
      sourceEnabled: boolean) => current()
      ? this.request(
        `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : this.placeProfile === 'QUALITY_V2' ? '/api/v2' : '/api/v1'}/extraction-jobs`,
        'POST', accessToken, frozenBody,
        this.profileParser(parseExtractionJob, value => frozenCompletion === 'MANUAL'
          ? parseNeutralExtractionJob(value) : parseHybridExtractionJob(value)),
        8_192, signal, {}, frozenCompletion, sourceEnabled,
      )
      : Promise.resolve(notSent);
    const journal = tiktok === null ? undefined : this.dependencies.tiktokCreateJournal;
    const owner = journal ? await mutation?.owner?.() : null;
    const response = journal
      ? owner && mutation?.epoch ? await journal.run(owner, mutation.epoch, body, completionMode, current,
        attempt => send(attempt.body, attempt.completionMode, attempt.sourceContract === TIKTOK_SOURCE_CONTRACT),
        (result, replay) => result.kind === 'success' ? result.sourceContract !== TIKTOK_SOURCE_CONTRACT
          : replay || result.kind === 'invalid-response' || result.kind === 'transport' && result.outcomeUnknown ||
            result.kind === 'auth-problem',
      ) ?? notSent : notSent
      : await send(body, completionMode, tiktok !== null);
    if (tiktok !== null && response.kind === 'success') {
      if (response.sourceContract !== TIKTOK_SOURCE_CONTRACT) return {kind: 'invalid-response'} as const;
      this.knownTikTokJobs.add(response.value.jobId);
    }
    return response;
  }

  private async createYoutube(
    accessToken: string, body: TikTokCreateBody, completionMode: 'MANUAL' | 'HYBRID',
    signal?: AbortSignal,
    mutation?: {readonly epoch: string | null; readonly current: () => boolean; readonly owner?: () => Promise<string | null>},
  ): Promise<ExtractionJobRequestResult<ExtractionJob>> {
    const capability = this.dependencies.socialCapabilities;
    const disabled = {kind: 'producer-disabled', source: 'YOUTUBE'} as const;
    const notSent = {kind: 'transport', outcomeUnknown: false} as const;
    if (this.placeProfile !== 'NAVER_V1' || !capability) return disabled;
    if (signal?.aborted || mutation?.current() === false) return notSent;
    const lease = await capability.read();
    if (lease.selector !== SOCIAL_SOURCE_CONTRACT) return disabled;
    const current = () => !signal?.aborted && mutation?.current() !== false && capability.current(lease);
    const allowNew = () => lease.youtubeAdmission === 'ENABLED' && current();
    const send = async (frozen: TikTokCreateBody, mode: 'MANUAL' | 'HYBRID') => {
      if (!current()) return notSent;
      const response = await this.request('/api/v3/extraction-jobs', 'POST', accessToken, frozen,
        value => mode === 'MANUAL' ? parseNeutralExtractionJob(value) : parseHybridExtractionJob(value),
        8_192, signal, {}, mode, SOCIAL_SOURCE_CONTRACT);
      return signal?.aborted || mutation?.current() === false
        ? {kind: 'transport', outcomeUnknown: true} as const : response;
    };
    const journal = this.dependencies.youtubeCreateJournal;
    const owner = journal ? await mutation?.owner?.() : null;
    const result = journal
      ? owner && mutation?.epoch ? await journal.run(owner, mutation.epoch, body, completionMode, current,
        attempt => send(attempt.body, attempt.completionMode),
        (response, replay) => response.kind === 'success' ? response.sourceContract !== SOCIAL_SOURCE_CONTRACT
          : replay || response.kind === 'invalid-response' || response.kind === 'auth-problem' ||
            response.kind === 'transport' && response.outcomeUnknown,
        allowNew) ?? (current() && lease.youtubeAdmission === 'DISABLED' ? disabled : notSent) : notSent
      : allowNew() ? await send(body, completionMode) : disabled;
    if (result.kind === 'success') {
      if (result.sourceContract !== SOCIAL_SOURCE_CONTRACT) return {kind: 'invalid-response'};
      this.knownYoutubeJobs.add(result.value.jobId);
    }
    return result;
  }

  issueShareGrant(
    accessToken: string,
    installationId: string,
    input: Readonly<{
      clientRequestId: string;
      installationGeneration: string;
      expectedGrantGeneration: number;
      deviceRegistrationId: string | null;
    }>,
    signal?: AbortSignal,
  ) {
    return this.request(
      `/api/v1/native-share-ingestion/grants/${installationId}`,
      'PUT',
      accessToken,
      input,
      parseNativeShareIngestionGrant,
      8_192,
      signal,
    );
  }

  revokeShareGrant(
    accessToken: string,
    installationId: string,
    input: Readonly<{
      installationGeneration: string;
      expectedGrantGeneration: number;
    }>,
    signal?: AbortSignal,
  ) {
    return this.request(
      `/api/v1/native-share-ingestion/grants/${installationId}`,
      'DELETE',
      accessToken,
      input,
      () => null,
      0,
      signal,
    );
  }

  putNotificationDevice(
    accessToken: string,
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
    signal?: AbortSignal,
  ) {
    const { completionMode = 'HYBRID', ...body } = input;
    return this.request(
      `/api/v1/native-notifications/devices/${installationId}`,
      'PUT',
      accessToken,
      body,
      parseNativeNotificationDevice,
      8_192,
      signal,
      this.placeProfile === 'NAVER_V1' && completionMode === 'HYBRID' ? EXTRACTION_COMPLETION_HEADER : {},
    );
  }

  deleteNotificationDevice(
    accessToken: string,
    installationId: string,
    input: Readonly<{
      installationGeneration: string;
      clientGeneration: number;
    }>,
    signal?: AbortSignal,
  ) {
    return this.request(
      `/api/v1/native-notifications/devices/${installationId}`,
      'DELETE',
      accessToken,
      input,
      () => null,
      0,
      signal,
    );
  }

  get(accessToken: string, jobId: string, signal?: AbortSignal) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/extraction-jobs/${jobId}`,
      'GET',
      accessToken,
      null,
      this.profileParser(parseExtractionJob, (value) => version(value) === 'extraction-job.v2' ? parseNeutralExtractionJob(value) : parseHybridExtractionJob(value)),
      8_192,
      signal,
    );
  }

  progress(accessToken: string, jobId: string, signal?: AbortSignal) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/extraction-jobs/${jobId}`,
      'GET',
      accessToken,
      null,
      this.profileParser(parseExtractionJobProgress, (value) => version(value) === 'extraction-job-progress.v2' ? parseNeutralExtractionJobProgress(value) : parseHybridExtractionJobProgress(value)),
      8_192,
      signal,
      { 'X-PinPop-Extraction-Progress': 'stages-v1' },
    );
  }

  list(
    accessToken: string,
    input: Readonly<{ limit?: number; cursor?: string | null }> = {},
    signal?: AbortSignal,
  ) {
    const query = new URLSearchParams();
    if (input.limit !== undefined) query.set('limit', String(input.limit));
    if (input.cursor !== undefined && input.cursor !== null) query.set('cursor', input.cursor);
    const suffix = query.size === 0 ? '' : `?${query.toString()}`;
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/extraction-jobs${suffix}`,
      'GET',
      accessToken,
      null,
      this.profileParser(parseExtractionJobList, (value) => version(value) === 'extraction-job-list.v2' ? parseNeutralExtractionJobList(value) : parseHybridExtractionJobList(value)),
      64 * 1_024,
      signal,
    );
  }

  async history(
    accessToken: string,
    query: ExtractionHistoryQuery,
    signal: AbortSignal,
  ): Promise<ExtractionHistoryRead | { readonly kind: 'auth'; readonly problem: AuthProblem; readonly retryNotBeforeEpochMs: null }> {
    const unavailable = { kind: 'unavailable' } as const;
    const source = query.kind === 'source';
    if (
      signal.aborted || !accessToken.startsWith(AUTH_ACCESS_TOKEN_PREFIX) ||
      !TOKEN.test(accessToken.slice(AUTH_ACCESS_TOKEN_PREFIX.length)) ||
      (query.cursor !== null && !/^[a-z0-9][a-z0-9_-]{0,31}\.[A-Za-z0-9_-]{1,128}\.[A-Za-z0-9_-]{43}$/.test(query.cursor)) ||
      (source && !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(query.sourceId))
    ) return unavailable;

    const parameters = new URLSearchParams();
    if (!source) parameters.set('kind', query.kind);
    if (query.cursor !== null) parameters.set('cursor', query.cursor);
    const path = source ? `/sources/${query.sourceId}` : '';
    const target = `${this.origin}/api/v3/extraction-history${path}${parameters.size ? `?${parameters}` : ''}`;
    const controller = new AbortController();
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    const deadline = globalThis.setTimeout(abort, 8_000);
    try {
      const response = await abortable(this.dependencies.fetch(target, {
        method: 'GET',
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
        signal: controller.signal,
        headers: {
          Accept: `${JSON_TYPE}, ${PROBLEM_TYPE}`,
          Authorization: `Bearer ${accessToken}`,
        },
      }), controller.signal);
      if (response.redirected || (response.url !== '' && response.url !== target)) return unavailable;
      const contentType = response.headers.get('Content-Type')?.split(';', 1)[0]?.toLowerCase();
      if (response.status === 200 && contentType === JSON_TYPE) {
        const bytes = await readBounded(response, EXTRACTION_HISTORY_MAX_BYTES, controller.signal);
        if (source) {
          const value = decodeSavedExtractionHistorySource(bytes);
          return value.sourceId === query.sourceId ? { kind: 'source', value } : unavailable;
        }
        const value = decodeExtractionHistoryPage(bytes);
        return value.kind === query.kind ? { kind: 'page', value } : unavailable;
      }
      if (contentType !== PROBLEM_TYPE || ![401, 403, 404].includes(response.status)) return unavailable;
      const problem = decodeExtractionJson(
        await readBounded(response, 8_192, controller.signal), 8_192, 'Extraction history problem',
      );
      if (response.status !== 404) {
        return { kind: 'auth', problem: parseAuthProblem(problem, response.status), retryNotBeforeEpochMs: null };
      }
      return source && typeof problem === 'object' && problem !== null &&
        'code' in problem && problem.code === 'EXTRACTION_HISTORY_SOURCE_NOT_FOUND'
        ? { kind: 'missing' } : unavailable;
    } catch {
      return unavailable;
    } finally {
      globalThis.clearTimeout(deadline);
      signal.removeEventListener('abort', abort);
    }
  }

  result(accessToken: string, jobId: string, signal?: AbortSignal) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v2'}/extraction-jobs/${jobId}/result`,
      'GET',
      accessToken,
      null,
      this.profileParser<NativeExtractionSelection, NativeExtractionSelection>(parseExtractionJobSelectionV2, (value, contract) => {
        if (version(value) === 'extraction-job-selection.youtube.v1') {
          if (contract !== SOCIAL_SOURCE_CONTRACT) throw new Error('YouTube source contract missing');
          const selection = parseYoutubeExtractionSelection(value);
          if (selection.jobId !== jobId || this.knownTikTokJobs.has(jobId)) throw new Error('YouTube job does not match');
          this.knownYoutubeJobs.add(jobId);
          return selection;
        }
        if (this.knownYoutubeJobs.has(jobId)) throw new Error('YouTube result version missing');
        if (typeof value === 'object' && value !== null && 'schemaVersion' in value &&
            value.schemaVersion === 'extraction-job-selection.tiktok.v1') {
          if (contract !== TIKTOK_SOURCE_CONTRACT && contract !== SOCIAL_SOURCE_CONTRACT) throw new Error('TikTok source contract missing');
          const selection = parseTikTokExtractionSelection(value);
          if (selection.jobId !== jobId) throw new Error('TikTok job does not match');
          this.knownTikTokJobs.add(jobId);
          return selection;
        }
        if (this.knownTikTokJobs.has(jobId)) throw new Error('TikTok result version missing');
        if (version(value) === 'extraction-job-selection.v4') return parseNeutralExtractionSelection(value);
        if (version(value) === 'extraction-job-selection.v3') return parseLegacyNeutralExtractionSelection(value);
        return parseHybridExtractionSelection(value);
      }),
      512 * 1_024,
      signal,
    );
  }

  notifications(
    accessToken: string,
    input: Readonly<{ limit?: number; cursor?: string | null }> = {},
    signal?: AbortSignal,
  ) {
    const query = new URLSearchParams();
    if (input.limit !== undefined) query.set('limit', String(input.limit));
    if (input.cursor !== undefined && input.cursor !== null) query.set('cursor', input.cursor);
    const suffix = query.size === 0 ? '' : `?${query.toString()}`;
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/native-notifications/extractions${suffix}`,
      'GET',
      accessToken,
      null,
      this.profileParser(parseExtractionNotificationList, (value) => version(value) === 'native-extraction-notification-list.v2' ? parseNeutralNotificationList(value) : parseHybridNotificationList(value)),
      64 * 1_024,
      signal,
    );
  }

  notificationSummary(accessToken: string, signal?: AbortSignal) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/native-notifications/extractions/summary`,
      'GET',
      accessToken,
      null,
      this.profileParser(parseExtractionNotificationSummary, (value) => version(value) === 'native-extraction-notification-summary.v2' ? parseNeutralNotificationSummary(value) : parseHybridNotificationSummary(value)),
      8_192,
      signal,
    );
  }

  resolveNotification(accessToken: string, resumeId: string, signal?: AbortSignal) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/native-notifications/resolutions`,
      'POST',
      accessToken,
      { resumeId },
      this.profileParser(parseExtractionNotificationResolution, (value) => version(value) === 'native-notification-resolution.v2' ? parseNeutralNotificationResolution(value) : parseHybridNotificationResolution(value)),
      8_192,
      signal,
    );
  }

  markNotificationRead(
    accessToken: string,
    jobId: string,
    notificationRevision: number,
    signal?: AbortSignal,
  ) {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/native-notifications/extractions/${jobId}/read`,
      'PUT',
      accessToken,
      { notificationRevision },
      () => null,
      0,
      signal,
    );
  }

  async retry(
    accessToken: string,
    jobId: string,
    input: Readonly<{ clientRequestId: string; deviceRegistrationId: string | null }>,
    signal?: AbortSignal,
    isCurrent: () => boolean = () => true,
  ) {
    const knownTikTok = this.knownTikTokJobs.has(jobId);
    const knownYoutube = this.knownYoutubeJobs.has(jobId);
    const retryKey = jobId + ':' + input.clientRequestId;
    const frozen = this.uncertainRetryContracts.get(retryKey);
    const current = () => !signal?.aborted && isCurrent();
    const notSent = {kind: 'transport', outcomeUnknown: false} as const;
    if (!current()) return notSent;
    const capabilities = this.placeProfile === 'NAVER_V1' && this.dependencies.socialCapabilities
      ? await this.dependencies.socialCapabilities.read() : undefined;
    const social = capabilities?.selector === SOCIAL_SOURCE_CONTRACT;
    const enabled = this.placeProfile === 'NAVER_V1' && (social
      ? capabilities.tiktokAdmission === 'ENABLED' : await this.tikTokAdmission.permits());
    if (!current()) return notSent;
    if ((knownYoutube || frozen === SOCIAL_SOURCE_CONTRACT) &&
        (!social || capabilities.youtubeAdmission !== 'ENABLED' && frozen !== SOCIAL_SOURCE_CONTRACT)) {
      return {kind: 'producer-disabled', source: 'YOUTUBE'} as const;
    }
    if (!enabled && !(frozen === SOCIAL_SOURCE_CONTRACT || knownYoutube) && (knownTikTok || frozen === TIKTOK_SOURCE_CONTRACT)) {
      return { kind: 'producer-disabled', source: 'TIKTOK' } as const;
    }
    // List and status deliberately have no platform field. While OFF, an unclassified
    // retry may use the Instagram projection, which cannot admit any TikTok parent.
    const sourceEnabled = frozen === undefined
      ? social && capabilities.youtubeAdmission === 'ENABLED' ? SOCIAL_SOURCE_CONTRACT : enabled ? TIKTOK_SOURCE_CONTRACT : null
      : frozen;
    const result = await this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : this.placeProfile === 'QUALITY_V2' ? '/api/v2' : '/api/v1'}/extraction-jobs/${jobId}/retries`,
      'POST',
      accessToken,
      input,
      this.profileParser(parseExtractionJob, (value) => version(value) === 'extraction-job.v2' ? parseNeutralExtractionJob(value) : parseHybridExtractionJob(value)),
      8_192,
      signal, {}, 'HYBRID', sourceEnabled,
    );
    if (result.kind === 'invalid-response' || result.kind === 'transport' && result.outcomeUnknown) {
      this.uncertainRetryContracts.set(retryKey, sourceEnabled);
    } else if (result.kind !== 'auth-problem') {
      this.uncertainRetryContracts.delete(retryKey);
    }
    if (knownTikTok && result.kind === 'success') this.knownTikTokJobs.add(result.value.jobId);
    if (knownYoutube && result.kind === 'success') this.knownYoutubeJobs.add(result.value.jobId);
    return result;
  }

  async dismiss(
    accessToken: string,
    jobId: string,
    signal?: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>> {
    return this.request(
      `${this.placeProfile === 'NAVER_V1' ? '/api/v3' : '/api/v1'}/extraction-jobs/${jobId}/dismissal`,
      'PUT',
      accessToken,
      { dismissed: true },
      () => null,
      0,
      signal,
    );
  }

  private profileParser<T, N>(legacy: Parser<T>, neutral: Parser<N>): Parser<T | N> {
    return this.placeProfile === 'NAVER_V1' ? neutral : legacy;
  }

  private async request<T>(
    path: string,
    method: 'GET' | 'POST' | 'PUT' | 'DELETE',
    accessToken: string,
    body: object | null,
    parser: Parser<T>,
    maximumBytes: number,
    externalSignal?: AbortSignal,
    extraHeaders: Readonly<Record<string, string>> = {},
    completionMode: 'MANUAL' | 'HYBRID' = 'HYBRID',
    selector?: boolean | SourceSelector,
  ): Promise<ExtractionJobRequestResult<T>> {
    if (
      !accessToken.startsWith(AUTH_ACCESS_TOKEN_PREFIX) ||
      !TOKEN.test(accessToken.slice(AUTH_ACCESS_TOKEN_PREFIX.length))
    ) {
      return { kind: 'invalid-response' };
    }
    if (externalSignal?.aborted) return { kind: 'transport', outcomeUnknown: false };
    const sourceSelector = selector === undefined && path.startsWith('/api/v3/')
      ? (await this.dependencies.socialCapabilities?.read())?.selector ?? TIKTOK_SOURCE_CONTRACT
      : selector === true ? TIKTOK_SOURCE_CONTRACT : selector || null;
    if (externalSignal?.aborted) return { kind: 'transport', outcomeUnknown: false };
    const target = `${this.origin}${path}`;
    const controller = new AbortController();
    const abort = () => controller.abort();
    externalSignal?.addEventListener('abort', abort, { once: true });
    const timeout = globalThis.setTimeout(abort, 8_000);
    try {
      const response = await abortable(
        this.dependencies.fetch(target, {
          body: body === null ? undefined : JSON.stringify(body),
          cache: 'no-store',
          credentials: 'omit',
          headers: {
            ...extraHeaders,
            ...(sourceSelector ? { [TIKTOK_SOURCE_CONTRACT_HEADER]: sourceSelector } : {}),
            ...(path.startsWith('/api/v3/') ? NEUTRAL_PLACE_HEADER : {}),
            ...(path.startsWith('/api/v3/') && completionMode === 'HYBRID' ? EXTRACTION_COMPLETION_HEADER : {}),
            Accept: `${JSON_TYPE}, ${PROBLEM_TYPE}`,
            Authorization: `Bearer ${accessToken}`,
            ...(body === null ? {} : { 'Content-Type': JSON_TYPE }),
          },
          method,
          redirect: 'error',
          signal: controller.signal,
        }),
        controller.signal,
      );
      const result = await this.parseResponse(response, target, parser, maximumBytes, controller.signal, sourceSelector, method === 'GET' ? path.match(/^\/api\/v3\/extraction-jobs\/([0-9a-f-]+)$/)?.[1] : undefined);
      if (result.kind === 'problem' && result.problem.code === 'TIKTOK_ADMISSION_DISABLED') this.tikTokAdmission.invalidate();
      if (sourceSelector === SOCIAL_SOURCE_CONTRACT && result.kind === 'problem' && result.problem.code === 'FEATURE_UNAVAILABLE') {
        this.dependencies.socialCapabilities?.invalidate();
      }
      return result;
    } catch {
      return { kind: 'transport', outcomeUnknown: method !== 'GET' };
    } finally {
      globalThis.clearTimeout(timeout);
      externalSignal?.removeEventListener('abort', abort);
    }
  }

  private async parseResponse<T>(
    response: Response,
    target: string,
    parser: Parser<T>,
    maximumBytes: number,
    signal: AbortSignal,
    sourceSelector: SourceSelector,
    singleJobId?: string,
  ): Promise<ExtractionJobRequestResult<T>> {
    const sourceContract = response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER);
    if (response.ok && sourceContract !== sourceSelector &&
        (sourceContract !== null || sourceSelector === SOCIAL_SOURCE_CONTRACT)) {
      return { kind: 'invalid-response' };
    }
    if (response.redirected || (response.url !== '' && response.url !== target)) {
      reportInvalidExtractionResponse('redirect', response);
      return { kind: 'invalid-response' };
    }
    if (response.status === 204 && maximumBytes === 0) {
      try {
        const serverTimeMs = parsePinPopServerTime(response.headers.get('PinPop-Server-Time'));
        const bytes = await readBounded(response, 0, signal);
        if (signal.aborted) throw new Error('aborted');
        return bytes.length === 0
          ? { kind: 'success', value: parser(null, sourceContract), serverTimeMs }
          : { kind: 'invalid-response' };
      } catch (error) {
        if (signal.aborted) throw error;
        reportInvalidExtractionResponse('empty-body', response, error);
        return { kind: 'invalid-response' };
      }
    }
    const contentType = response.headers.get('Content-Type')?.split(';', 1)[0]?.toLowerCase();
    let bytes: Uint8Array;
    try {
      bytes = await readBounded(response, response.ok ? maximumBytes : 8_192, signal);
      if (signal.aborted) throw new Error('aborted');
    } catch (error) {
      if (signal.aborted) throw error;
      reportInvalidExtractionResponse('body', response, error);
      return { kind: 'invalid-response' };
    }
    let value: unknown;
    try {
      value = decodeExtractionJson(
        bytes,
        response.ok ? maximumBytes : 8_192,
        'Extraction JSON body',
      );
    } catch (error) {
      reportInvalidExtractionResponse('json', response, error);
      return { kind: 'invalid-response' };
    }
    // Auth filters run before the feature controller and intentionally do not
    // supply its server clock. Only feature responses establish polling time.
    if (!response.ok && contentType === PROBLEM_TYPE) {
      try {
        return { kind: 'auth-problem', problem: parseAuthProblem(value, response.status) };
      } catch {
        /* Continue with the feature's strict problem/clock contract. */
      }
    }
    let serverTimeMs: number;
    try {
      serverTimeMs = parsePinPopServerTime(response.headers.get('PinPop-Server-Time'));
    } catch (error) {
      reportInvalidExtractionResponse('server-time', response, error);
      return { kind: 'invalid-response' };
    }
    if (response.ok) {
      if (contentType !== JSON_TYPE) {
        reportInvalidExtractionResponse('content-type', response);
        return { kind: 'invalid-response' };
      }
      try {
        const parsed = parser(value, sourceContract);
        const job = parsed && typeof parsed === 'object' && 'job' in parsed ? parsed.job : parsed;
        const restricted = singleJobId !== undefined && !!job && typeof job === 'object' &&
          'jobId' in job && job.jobId === singleJobId && 'dataEpoch' in job &&
          'status' in job && job.status === 'FAILED' && 'failureCode' in job && job.failureCode === 'SOURCE_UNAVAILABLE' &&
          'retryable' in job && job.retryable === false && 'expiresAt' in job && typeof job.expiresAt === 'string' &&
          Date.parse(job.expiresAt) > serverTimeMs && response.headers.get('PinPop-Source-Restriction') === 'INSTAGRAM_AGE_RESTRICTED';
        return { kind: 'success', value: parsed, serverTimeMs, ...(restricted ? { instagramAgeRestricted: true as const } : {}),
          ...(sourceContract === TIKTOK_SOURCE_CONTRACT || sourceContract === SOCIAL_SOURCE_CONTRACT ? { sourceContract } : {}) };
      } catch (error) {
        reportInvalidExtractionResponse('contract', response, error);
        return { kind: 'invalid-response' };
      }
    }
    if (contentType !== PROBLEM_TYPE) {
      reportInvalidExtractionResponse('problem-content-type', response);
      return { kind: 'invalid-response' };
    }
    try {
      return {
        kind: 'problem',
        problem: this.placeProfile === 'NAVER_V1' ? parseClientExtractionProblem(value, response.status) : parseExtractionJobProblem(value, response.status),
        serverTimeMs,
        ...([429, 503].includes(response.status)
          ? { retryAfterMs: parseNativeRetryAfter(response.headers.get('Retry-After'), serverTimeMs) }
          : {}),
      };
    } catch (error) {
      reportInvalidExtractionResponse('problem-contract', response, error);
      return { kind: 'invalid-response' };
    }
  }
}

const SOURCE_UNAVAILABLE: SourceCapabilities = {selector: null, tiktokAdmission: 'DISABLED', youtubeAdmission: 'DISABLED'};

/** A single public capability snapshot shared by the Native v3 readers. */
export class NativeSocialSourceCapabilities {
  private cached: {value: SourceCapabilities; expiresAt: number} | null = null;
  private pending: {controller: AbortController; result: Promise<SourceCapabilities>} | null = null;

  constructor(private readonly origin: string, private readonly fetchCapability: typeof fetch) {}

  invalidate(): void {
    this.cached = null;
    this.pending?.controller.abort();
    this.pending = null;
  }

  current(value: SourceCapabilities): boolean {
    return this.cached?.value === value && performance.now() < this.cached.expiresAt;
  }

  read(): Promise<SourceCapabilities> {
    if (this.cached && this.current(this.cached.value)) return Promise.resolve(this.cached.value);
    if (this.pending) return this.pending.result;
    if (!this.origin.startsWith('https://')) return Promise.resolve(SOURCE_UNAVAILABLE);
    const controller = new AbortController();
    const result = this.fetchOnce(controller).then(value => {
      if (this.pending?.controller !== controller) return SOURCE_UNAVAILABLE;
      this.pending = null;
      if (value.selector !== null) this.cached = {value, expiresAt: performance.now() + 60_000};
      return value;
    });
    this.pending = {controller, result};
    return result;
  }

  private async fetchOnce(controller: AbortController): Promise<SourceCapabilities> {
    const target = `${this.origin}/api/v3/extraction-source-capabilities`;
    const signal = controller.signal;
    const timeout = globalThis.setTimeout(() => controller.abort(), 2_000);
    try {
      const response = await abortable(this.fetchCapability(target, {
        method: 'GET',
        headers: {Accept: JSON_TYPE, 'Cache-Control': 'no-store', ...NEUTRAL_PLACE_HEADER,
          [TIKTOK_SOURCE_CONTRACT_HEADER]: SOCIAL_SOURCE_CONTRACT},
        cache: 'no-store', credentials: 'omit', redirect: 'error', signal,
      }), signal);
      if (response.status !== 200 || response.redirected || (response.url !== '' && response.url !== target) ||
          response.headers.get('Content-Type')?.split(';', 1)[0]?.trim().toLowerCase() !== JSON_TYPE ||
          !response.headers.get('Cache-Control')?.split(',').some(part => part.trim().toLowerCase() === 'no-store')) {
        return SOURCE_UNAVAILABLE;
      }
      return decodeSocialSourceCapabilities(await readBounded(response, 1_024, signal), response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER));
    } catch {
      return SOURCE_UNAVAILABLE;
    } finally {
      globalThis.clearTimeout(timeout);
    }
  }
}

class TikTokAdmission {
  private expiresAt = 0;
  private generation = 0;
  private pending: { controller: AbortController; result: Promise<boolean> } | null = null;

  constructor(private readonly origin: string, private readonly fetchCapability: typeof fetch) {}

  invalidate(): void {
    this.generation += 1;
    this.expiresAt = 0;
    this.pending?.controller.abort();
    this.pending = null;
  }

  currentPermit(): () => boolean {
    const generation = this.generation;
    const expiresAt = this.expiresAt;
    return () => generation === this.generation && expiresAt === this.expiresAt && performance.now() < expiresAt;
  }

  permits(): Promise<boolean> {
    if (performance.now() < this.expiresAt) return Promise.resolve(true);
    if (this.pending !== null) return this.pending.result;
    if (!this.origin.startsWith('https://')) return Promise.resolve(false);
    const controller = new AbortController();
    const result = this.read(controller).then((enabled) => {
      if (this.pending?.controller !== controller) return false;
      this.pending = null;
      this.expiresAt = enabled ? performance.now() + 60_000 : 0;
      return enabled;
    });
    this.pending = { controller, result };
    return result;
  }

  private async read(controller: AbortController): Promise<boolean> {
    const target = `${this.origin}/api/v3/extraction-source-capabilities`;
    const signal = controller.signal;
    const timeout = globalThis.setTimeout(() => controller.abort(), 2_000);
    try {
      const response = await abortable(this.fetchCapability(target, {
        method: 'GET',
        headers: { Accept: JSON_TYPE, 'Cache-Control': 'no-store' },
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
        signal,
      }), signal);
      if (response.status !== 200 || response.redirected ||
          (response.url !== '' && response.url !== target) ||
          response.headers.get('Content-Type')?.split(';', 1)[0]?.trim().toLowerCase() !== JSON_TYPE ||
          !response.headers.get('Cache-Control')?.split(',').some((part) => part.trim().toLowerCase() === 'no-store')) {
        return false;
      }
      return decodeTikTokAdmissionCapability(await readBounded(response, 1_024, signal)) === 'ENABLED' && !signal.aborted;
    } catch {
      return false;
    } finally {
      globalThis.clearTimeout(timeout);
    }
  }
}

// Race the complete exchange, including RN implementations that do not cancel
// an already-returned response body when the fetch signal is aborted.
async function abortable<T>(operation: Promise<T>, signal: AbortSignal): Promise<T> {
  if (signal.aborted) throw new Error('aborted');
  let onAbort: () => void = () => undefined;
  const cancelled = new Promise<never>((_, reject) => {
    onAbort = () => reject(new Error('aborted'));
    signal.addEventListener('abort', onAbort, { once: true });
  });
  try {
    return await Promise.race([operation, cancelled]);
  } finally {
    signal.removeEventListener('abort', onAbort);
  }
}

async function readBounded(
  response: Response,
  maximum: number,
  signal: AbortSignal,
): Promise<Uint8Array> {
  const declared = response.headers.get('Content-Length');
  if (declared !== null && (!/^\d+$/.test(declared) || Number(declared) > maximum))
    throw new Error('oversize');
  const reader = response.body?.getReader();
  if (reader === undefined) {
    const bytes = new Uint8Array(await abortable(response.arrayBuffer(), signal));
    if (bytes.length > maximum) throw new Error('oversize');
    return bytes;
  }
  const chunks: Uint8Array[] = [];
  let length = 0;
  const cancel = () => {
    void reader.cancel().catch(() => undefined);
  };
  signal.addEventListener('abort', cancel, { once: true });
  try {
    for (;;) {
      const chunk = await abortable(reader.read(), signal);
      if (chunk.done) break;
      length += chunk.value.byteLength;
      if (length > maximum) {
        cancel();
        throw new Error('oversize');
      }
      chunks.push(chunk.value);
    }
    const result = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) {
      result.set(chunk, offset);
      offset += chunk.length;
    }
    return result;
  } finally {
    signal.removeEventListener('abort', cancel);
    if (signal.aborted) cancel();
    reader.releaseLock();
  }
}

export type {
  ExtractionJob,
  ExtractionJobList,
  AnyExtractionJobSelection,
  ExtractionNotificationList,
  ExtractionNotificationResolution,
  ExtractionNotificationSummary,
  NativeNotificationDevice,
  NativeShareIngestionGrant,
};
