import {decodeNeutralMapPreview, parseNeutralMapPreviewProblem, type NeutralMapPreview} from '@pinpop/shared/saved-place-map-preview';
import { nativeMapSearchEnabled } from './map-search-visit-request';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';
import {
  buildSavedPlaceMapPreviewV2Request,
  SAVED_PLACE_MAP_PREVIEW_ENDPOINT,
  parseSavedPlaceMapPreviewProblem,
  parseSavedPlaceMapPreviewV2Response,
  settleSavedPlaceMapPreviewWithinDeadline,
  type SavedPlaceMapPreviewFailureReason,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewV2Response,
} from '@pinpop/shared/saved-place-map-preview';

export type SavedPlaceMapPreviewRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceMapPreviewV2Response | NeutralMapPreview }>
  | Readonly<{ kind: 'failure'; reason: SavedPlaceMapPreviewFailureReason; problem?: ReturnType<typeof parseNeutralMapPreviewProblem> }>;

export type SavedPlaceMapPreviewRequester = (
  request: SavedPlaceMapPreviewRequest,
  signal?: AbortSignal,
) => Promise<SavedPlaceMapPreviewRequestResult>;

export class SavedPlaceMapPreviewRequestAborted extends Error {
  constructor() {
    super('Saved-place map preview request was cancelled');
    this.name = 'SavedPlaceMapPreviewRequestAborted';
  }
}

interface CompletedResponse {
  readonly status: number;
  readonly contentType: string | null;
  readonly body: Uint8Array;
}

type NativeMapWireResult =
  SavedPlaceMapPreviewRequestResult | Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>;

function classify(completed: CompletedResponse, neutral: boolean): NativeMapWireResult {
  const mediaType = completed.contentType?.split(';')[0]?.trim().toLowerCase();
  if (completed.status === 200) {
    try {
      if (neutral && mediaType !== 'application/json') throw new Error();
      return {
        kind: 'success',
        response: neutral ? decodeNeutralMapPreview(completed.body) : parseSavedPlaceMapPreviewV2Response(
          completed.body,
          completed.status,
          completed.contentType,
        ),
      };
    } catch {
      return { kind: 'failure', reason: 'INVALID_RESPONSE' };
    }
  }

  if (completed.status === 401 || completed.status === 403) {
    try {
      if (mediaType !== 'application/problem+json')
        throw new Error();
      return {
        kind: 'auth-problem',
        problem: parseAuthProblem(decodeAuthJson(completed.body, 'problem'), completed.status),
      };
    } catch {
      return { kind: 'failure', reason: 'INVALID_RESPONSE' };
    }
  }

  try {
    if (neutral) {
      if (mediaType !== 'application/problem+json') throw new Error();
      const problem = parseNeutralMapPreviewProblem(JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(completed.body)), completed.status);
      return {kind: 'failure', reason: 'HTTP', problem};
    }
    parseSavedPlaceMapPreviewProblem(completed.body, completed.status, completed.contentType);
    return { kind: 'failure', reason: 'HTTP' };
  } catch {
    return { kind: 'failure', reason: 'INVALID_RESPONSE' };
  }
}

export class AuthenticatedNativeSavedPlaceMapPreviewRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}
  async request(
    accessToken: string,
    request: SavedPlaceMapPreviewRequest,
    externalSignal?: AbortSignal,
  ): Promise<NativeMapWireResult> {
    if (externalSignal?.aborted) throw new SavedPlaceMapPreviewRequestAborted();

    const identity = nativeRequestIdentity(this.dependencies, accessToken);
    const prefix = `${SAVED_PLACE_MAP_PREVIEW_ENDPOINT}?cursor=`;
    let canonical: SavedPlaceMapPreviewRequest;
    try {
      const includeUserConfirmed = request.path.includes('&includeUserConfirmed=true');
      const includeMapSaved = request.path.endsWith('&includeMapSaved=true');
      if (includeMapSaved !== (this.dependencies.placeProfile === 'NAVER_V1' || nativeMapSearchEnabled())) throw new Error();
      const firstPage = buildSavedPlaceMapPreviewV2Request(
        null,
        includeUserConfirmed,
        includeMapSaved,
      );
      const continuationSuffix = `&includeAddress=true${includeUserConfirmed ? '&includeUserConfirmed=true' : ''}${includeMapSaved ? '&includeMapSaved=true' : ''}`;
      if (
        request.path !== firstPage.path &&
        (!request.path.startsWith(prefix) || !request.path.endsWith(continuationSuffix))
      )
        throw new Error();
      canonical =
        request.path === firstPage.path
          ? firstPage
          : buildSavedPlaceMapPreviewV2Request(
              decodeURIComponent(request.path.slice(prefix.length, -continuationSuffix.length)),
              includeUserConfirmed,
              includeMapSaved,
            );
      if (
        Object.keys(request).length !== Object.keys(canonical).length ||
        Object.keys(canonical).some(
          (key) =>
            canonical[key as keyof typeof canonical] !== request[key as keyof typeof request],
        )
      )
        throw new Error();
    } catch {
      return { kind: 'failure', reason: 'INVALID_RESPONSE' };
    }
    // The traversal fixes its collection mode once; never append a mutable flag here.
    const target = identity.origin + canonical.path;
    const controller = new AbortController();
    let callerAborted = false;
    let rejectCaller: ((reason: SavedPlaceMapPreviewRequestAborted) => void) | null = null;
    const callerCancellation = new Promise<never>((_resolve, reject) => {
      rejectCaller = reject;
    });
    const abortFromCaller = () => {
      callerAborted = true;
      controller.abort();
      rejectCaller?.(new SavedPlaceMapPreviewRequestAborted());
    };

    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    if (externalSignal?.aborted) abortFromCaller();

    try {
      const settled = await settleSavedPlaceMapPreviewWithinDeadline(
        () =>
          Promise.race([
            (async (): Promise<NativeMapWireResult> => {
              const response = await this.dependencies.fetch(target, {
                method: request.method,
                cache: request.cache,
                credentials: 'omit',
                headers: { ...identity.placeHeaders, Accept: request.accept, Authorization: identity.authorization },
                ...(this.dependencies.placeProfile === 'NAVER_V1' ? {redirect: 'error' as const} : {}),
                signal: controller.signal,
              });
              if (this.dependencies.placeProfile === 'NAVER_V1' && (response.redirected || response.url && response.url !== target)) {
                controller.abort(); void response.body?.cancel().catch(() => undefined);
                return {kind: 'failure', reason: 'INVALID_RESPONSE'};
              }
              if (this.dependencies.placeProfile === 'NAVER_V1' && response.status !== 401 && response.status !== 403 && (
                !['private, no-store', 'private, no-store, max-age=0'].includes(response.headers.get('Cache-Control') ?? '')
                || response.headers.get('Pragma') !== 'no-cache'
                || response.headers.get('X-Content-Type-Options') !== 'nosniff'
                || response.headers.has('ETag')
              )) {
                controller.abort(); void response.body?.cancel().catch(() => undefined);
                return {kind: 'failure', reason: 'INVALID_RESPONSE'};
              }
              const maximum = response.status === 200 ? 4194304 : 8192;
              const chunks: Uint8Array[] = []; let length = 0;
              const reader = response.body?.getReader(); if (!reader) return {kind: 'failure', reason: 'INVALID_RESPONSE'};
              try {for (;;) {const next = await reader.read(); if (next.done) break; length += next.value.byteLength; if (length > maximum) return {kind: 'failure', reason: 'INVALID_RESPONSE'}; chunks.push(next.value);}} finally {void reader.cancel().catch(() => undefined);}
              const body = new Uint8Array(length); let offset = 0; chunks.forEach(chunk => {body.set(chunk, offset); offset += chunk.length;});
              return classify({
                status: response.status,
                contentType: response.headers.get('Content-Type'),
                body,
              }, this.dependencies.placeProfile === 'NAVER_V1');
            })(),
            callerCancellation,
          ]),
        () => controller.abort(),
      );

      if (callerAborted) throw new SavedPlaceMapPreviewRequestAborted();
      if (settled.kind === 'DEADLINE') return { kind: 'failure', reason: 'DEADLINE' };
      if (settled.kind === 'FAILED') return { kind: 'failure', reason: 'NETWORK' };
      return settled.value;
    } finally {
      externalSignal?.removeEventListener('abort', abortFromCaller);
    }
  }
}
