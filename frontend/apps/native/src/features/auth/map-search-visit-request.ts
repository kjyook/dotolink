import {parseNeutralSaveBatchRequest, parseTikTokSaveBatchRequest, parseSocialSaveBatchRequest, type NeutralSaveBatchRequest} from '@pinpop/shared/saved-place-card';
import {parseNeutralBatchSaveResponse, parseTikTokBatchSaveResponse, parseSocialBatchSaveResponse} from '@pinpop/shared/saved-place-card-client';
import {SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT} from '@pinpop/shared/extraction-job';
import {parseClientPlaceProblem, type ClientMapSearchResponse, type ClientMapSaveRequest, type ClientMapSaveResponse} from '@pinpop/shared';
import {parseNeutralMapSearchResponse} from '@pinpop/shared/map-place-search';
import {parseNeutralMapProofComposition} from '@pinpop/shared/map-place-save';
import {parseNeutralMapSaveRequest, parseNeutralMapSaveResponse, parseNeutralComposedProof, parseNeutralSaveProblem,
  type NeutralFrozenSaveAttempt} from '@pinpop/shared/saved-place-card-client';
import {decodeNeutralLocationVisitResponse, decodeNeutralVisitStateResponse, parseNeutralVisitProblem} from '@pinpop/shared/saved-place-visit-v2';
import {
  decodeMapPlaceSearchResponse,
  decodeMapPlaceSearchProblem,
  parseMapPlaceSearchRequest,
  type MapPlaceSearchResponse,
} from '@pinpop/shared/map-place-search';
import {
  decodeMapPlaceSaveResponse,
  decodeMapPlaceSaveProblem,
  parseMapPlaceSaveRequest,
  parseMapPlaceSaveIdempotencyKey,
  type MapPlaceSaveRequest,
  type MapPlaceSaveResponse,
} from '@pinpop/shared/map-place-save';
import {
  decodeSavedPlaceLocationVisitResponse,
  decodeSavedPlaceLocationVisitProblem,
  decodeSavedPlaceVisitStateV2Response,
  parseSavedPlaceLocationVisitRequest,
  type SavedPlaceLocationVisitRequest,
  type SavedPlaceLocationVisitResponse,
  type SavedPlaceVisitStateV2Response,
} from '@pinpop/shared/saved-place-visit-v2';
import { parseSavedPlaceVisitCardId } from '@pinpop/shared/saved-place-visit';
import { NativeMyHomeRequester, type PrivateJsonResponse } from './my-home-request';
import type { NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';

const json = (bytes: Uint8Array): unknown => JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes));

export type NativeFrozenSaveAttempt = NeutralFrozenSaveAttempt<typeof TIKTOK_SOURCE_CONTRACT | typeof SOCIAL_SOURCE_CONTRACT>;

export type MapVisitResult<T> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{
      kind: 'problem';
      problem: { code: string; status: number; retryable: boolean };
      retryNotBefore?: number;
    }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;
export const nativeMapSearchEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED === '1';
export const nativeLocationVisitsEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED === '1';

/** Auth-owned bounded Bearer transport. Features receive parsed values, never credentials. */
export class NativeMapSearchVisitRequester {
  private readonly transport: NativeMyHomeRequester;
  constructor(private readonly dependencies: NativePrivateRequestDependencies & {readonly sharedEnrichmentEnabled?: boolean}) {
    this.transport = new NativeMyHomeRequester(dependencies);
  }
  private async send<T>(
    token: string,
    path: string,
    body: unknown | undefined,
    signal: AbortSignal,
    key: string | undefined,
    decode: (b: Uint8Array) => T,
    problem: (b: Uint8Array) => { code: string; status: number; retryable: boolean },
    cap = 4096,
    deadlineMs = 10000,
    frozen?: NativeFrozenSaveAttempt,
  ): Promise<MapVisitResult<T> | Extract<PrivateJsonResponse, { kind: 'auth' }>> {
    try {
      const r = await this.transport.json(
        token,
        path,
        body === undefined ? 'GET' : 'POST',
        body === undefined ? undefined : JSON.stringify(body),
        signal,
        key,
        cap,
        true,
        this.dependencies.placeProfile === 'NAVER_V1',
        deadlineMs,
        frozen?.placeContract,
        this.dependencies.sharedEnrichmentEnabled === true && ['/api/v3/saved-place-cards/from-map', '/api/v3/saved-place-cards/batch'].includes(path),
        frozen?.sourceContract,
      );
      if (r.kind !== 'response') return r;
      if (r.status === 200) return { kind: 'success', value: decode(r.bytes) };
      const p = problem(r.bytes);
      if (p.status !== r.status) return { kind: 'transport' };
      return {
        kind: 'problem',
        problem: p,
        ...(r.retryNotBefore === undefined ? {} : { retryNotBefore: r.retryNotBefore }),
      };
    } catch {
      return { kind: 'transport' };
    }
  }
  search(token: string, query: string, signal: AbortSignal) {
    if (this.dependencies.placeProfile === 'NAVER_V1') return this.send<ClientMapSearchResponse>(token, '/api/v3/map-place-searches', parseMapPlaceSearchRequest({query}), signal, undefined, bytes => parseNeutralMapSearchResponse(json(bytes)), bytes => {const raw = json(bytes); return parseClientPlaceProblem(raw, (raw as {status: number}).status);}, 131072, 8000);
    return this.send<ClientMapSearchResponse>(
      token,
      '/api/v2/map-place-searches',
      parseMapPlaceSearchRequest({ query }),
      signal,
      undefined,
      decodeMapPlaceSearchResponse,
      decodeMapPlaceSearchProblem,
      65536,
    );
  }
  save(token: string, body: ClientMapSaveRequest, key: string, signal: AbortSignal, epoch: string | null = null) {
    parseMapPlaceSaveIdempotencyKey([key]);
    if (this.dependencies.placeProfile === 'NAVER_V1') {if (!epoch) return Promise.resolve({kind: 'transport'} as const); return this.send<ClientMapSaveResponse>(token, '/api/v3/saved-place-cards/from-map', parseNeutralMapSaveRequest(body), signal, key, bytes => parseNeutralMapSaveResponse(json(bytes), epoch), bytes => {const raw = json(bytes); return parseNeutralSaveProblem(raw, (raw as {status: number}).status);}, 4096, 8000);}
    return this.send<ClientMapSaveResponse>(
      token,
      '/api/v2/saved-place-cards/from-map',
      parseMapPlaceSaveRequest(body),
      signal,
      key,
      decodeMapPlaceSaveResponse,
      decodeMapPlaceSaveProblem,
    );
  }
  batchSave(token: string, input: NeutralSaveBatchRequest, signal: AbortSignal, epoch: string | null, frozen?: NativeFrozenSaveAttempt) {
    if (this.dependencies.placeProfile !== 'NAVER_V1') return Promise.resolve({kind: 'transport'} as const);
    const social = frozen?.sourceContract === SOCIAL_SOURCE_CONTRACT;
    const body = (social ? parseSocialSaveBatchRequest : frozen?.sourceContract ? parseTikTokSaveBatchRequest : parseNeutralSaveBatchRequest)(input);
    const currentContract=body.selections.every(s=>s.origin === 'USER_CONFIRMED') ? null : 'neutral-v2';
    if (frozen && (frozen.profile !== 'NAVER_V1' || frozen.placeContract !== currentContract || frozen.path !== '/api/v3/saved-place-cards/batch' || frozen.body !== JSON.stringify(body) || frozen.idempotencyKey !== body.idempotencyKey || (frozen.dataEpoch !== null && frozen.dataEpoch !== epoch) || frozen.headers['X-PinPop-Place-Contract'] !== (currentContract ?? undefined))) return Promise.resolve({kind: 'transport'} as const);
    return this.send(token, '/api/v3/saved-place-cards/batch', body, signal, undefined,
      bytes => (social ? parseSocialBatchSaveResponse : frozen?.sourceContract ? parseTikTokBatchSaveResponse : parseNeutralBatchSaveResponse)(json(bytes), body, epoch),
      bytes => {const raw = json(bytes); return parseNeutralSaveProblem(raw, (raw as {status: number}).status);}, 262144, 8000, frozen);
  }
  selectionProof(token: string, input: unknown, signal: AbortSignal) {
    if (this.dependencies.placeProfile !== 'NAVER_V1') return Promise.resolve({kind: 'transport'} as const);
    const body = parseNeutralMapProofComposition(input);
    if (new TextEncoder().encode(JSON.stringify(body)).length > 524288) return Promise.resolve({kind: 'transport'} as const);
    return this.send(token, '/api/v3/place-selection-proofs', body, signal, undefined,
      bytes => parseNeutralComposedProof(json(bytes), body.selections.map(item => item.candidateId)),
      bytes => {const raw = json(bytes); return parseClientPlaceProblem(raw, (raw as {status: number}).status);}, 163840, 3000);
  }
  visit(
    token: string,
    cardId: string,
    body: SavedPlaceLocationVisitRequest,
    key: string,
    signal: AbortSignal,
  ) {
    parseMapPlaceSaveIdempotencyKey([key]);
    return this.send<SavedPlaceLocationVisitResponse | ReturnType<typeof decodeNeutralLocationVisitResponse>>(
      token,
      `/api/v2/saved-place-cards/${parseSavedPlaceVisitCardId(cardId)}/visits`,
      parseSavedPlaceLocationVisitRequest(body),
      signal,
      key,
      this.dependencies.placeProfile === 'NAVER_V1' ? bytes => {const raw = json(bytes); return typeof raw === 'object' && raw !== null && 'schemaVersion' in raw && raw.schemaVersion === 'saved-place-visit.neutral.v2' ? decodeNeutralLocationVisitResponse(bytes) : decodeSavedPlaceLocationVisitResponse(bytes);} : decodeSavedPlaceLocationVisitResponse,
      this.dependencies.placeProfile === 'NAVER_V1' ? bytes => parseNeutralVisitProblem(json(bytes)) : decodeSavedPlaceLocationVisitProblem,
    );
  }
  state(token: string, cardId: string, signal: AbortSignal) {
    return this.send<SavedPlaceVisitStateV2Response | ReturnType<typeof decodeNeutralVisitStateResponse>>(
      token,
      `/api/v2/saved-place-cards/${parseSavedPlaceVisitCardId(cardId)}/visit-state`,
      undefined,
      signal,
      undefined,
      this.dependencies.placeProfile === 'NAVER_V1' ? bytes => {const raw = json(bytes); return typeof raw === 'object' && raw !== null && 'schemaVersion' in raw && raw.schemaVersion === 'saved-place-visit.neutral.v2' ? decodeNeutralVisitStateResponse(bytes) : decodeSavedPlaceVisitStateV2Response(bytes);} : decodeSavedPlaceVisitStateV2Response,
      this.dependencies.placeProfile === 'NAVER_V1' ? bytes => parseNeutralVisitProblem(json(bytes)) : decodeSavedPlaceLocationVisitProblem,
    );
  }
}
