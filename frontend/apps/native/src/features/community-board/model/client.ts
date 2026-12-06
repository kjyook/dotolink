import {
  readCommunityAttachablePlaces,
  readCommunityBest,
  readCommunityBlocked,
  readCommunityBlocks,
  readCommunityCommentDetail,
  readCommunityComments,
  readCommunityError,
  readCommunityFeed,
  readCommunityPostDetail,
  readCommunityReactions,
  readCommunitySavedPlace,
  type CommunityErrorCode,
  type CommunityReaction,
  type CommunityReportReason,
  type CommunityTopic,
} from '@pinpop/shared/community-board';

/** Bearer transport supplied by app composition; auth owns tokens, the owner fence and the route allowlist. */
export type CommunityWireRequest = Readonly<{
  method: 'GET' | 'POST' | 'PUT' | 'DELETE';
  path: `/${string}`;
  body?: string;
}>;
export type CommunityWireResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array; retryNotBefore?: number }>
  | Readonly<{ kind: 'image'; dataUri: string }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'auth-required' }>
  /** A server without community routes. */
  | Readonly<{ kind: 'unsupported' }>;
export interface CommunityPort {
  request(request: CommunityWireRequest, signal: AbortSignal): Promise<CommunityWireResponse>;
  /** UUIDv4 requestId, frozen across user retries of the same write. */
  newId(): Promise<string>;
  /** Owner epoch; a change discards late responses. */
  currentEpoch(): number;
}

export type CommunityFailure =
  /**
   * "준비 중" (R8): only a closed server gate (503 `COMMUNITY_UNAVAILABLE`), a server without community routes (requester
   * `unsupported`) or an off-contract 404.
   */
  | Readonly<{ kind: 'unavailable' }>
  | Readonly<{ kind: 'error'; code: CommunityErrorCode | 'AUTH'; retryAfterMs: number | null }>
  /**
   * A general failure: transport, 503 `TEMPORARILY_UNAVAILABLE`, an inherited auth 503 or any other off-contract reply.
   * Reads retry once; for a write the result is unknown and the same requestId must be reused. Never "준비 중".
   */
  | Readonly<{ kind: 'unknown'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'auth-required' }>
  /** The owner changed or the request was cancelled; nothing may be shown. */
  | Readonly<{ kind: 'stale' }>;
/** A post or one of its comments, the subject of a report or a block. */
export type CommunityTarget = Readonly<{ postId: string } | { commentId: string }>;
export type CommunityResult<T> = Readonly<{ kind: 'ok'; value: T }> | CommunityFailure;

const decoder = new TextDecoder();
const parse = (bytes: Uint8Array): unknown => JSON.parse(decoder.decode(bytes));
const query = (entries: Record<string, string | null | undefined>) => {
  const parts = Object.entries(entries).filter(([, value]) => value != null).map(([key, value]) => `${key}=${value}`);
  return parts.length === 0 ? '' : `?${parts.join('&')}`;
};

/** Typed community API: reads retry once, writes never retry automatically. */
export class CommunityClient {
  constructor(private readonly port: CommunityPort, private readonly epoch: number) {}

  owns(): boolean {
    return this.port.currentEpoch() === this.epoch;
  }
  newRequestId(): Promise<string> {
    return this.port.newId().then(id => id.toLowerCase());
  }

  feed(topic: CommunityTopic | null, cursor: string | null, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/posts${query({ topic, cursor })}` }, signal, readCommunityFeed);
  }
  best(signal: AbortSignal) {
    return this.read({ method: 'GET', path: '/best' }, signal, readCommunityBest);
  }
  post(postId: string, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/posts/${postId}` }, signal, readCommunityPostDetail);
  }
  comments(postId: string, cursor: string | null, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/posts/${postId}/comments${query({ cursor })}` }, signal, readCommunityComments);
  }
  attachable(cursor: string | null, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/attachable-places${query({ cursor })}` }, signal, readCommunityAttachablePlaces);
  }
  attachableCard(cardId: string, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/attachable-places${query({ cardId })}` }, signal, readCommunityAttachablePlaces);
  }
  create(body: Readonly<{ requestId: string; topic: CommunityTopic; body: string; cardIds: readonly string[] }>, signal: AbortSignal) {
    return this.send({ method: 'POST', path: '/posts', body: JSON.stringify(body) }, signal, readCommunityPostDetail, 201);
  }
  update(postId: string, body: Readonly<{ expectedRevision: number; topic: CommunityTopic; body: string }>, signal: AbortSignal) {
    return this.send({ method: 'PUT', path: `/posts/${postId}`, body: JSON.stringify(body) }, signal, readCommunityPostDetail);
  }
  remove(postId: string, signal: AbortSignal) {
    return this.send({ method: 'DELETE', path: `/posts/${postId}` }, signal, () => null, 204);
  }
  save(postId: string, position: number, requestId: string, signal: AbortSignal) {
    return this.send({ method: 'POST', path: `/posts/${postId}/places/${position}/save`, body: JSON.stringify({ requestId }) }, signal,
      readCommunitySavedPlace);
  }
  react(postId: string, kind: CommunityReaction, on: boolean, signal: AbortSignal) {
    return this.send({ method: on ? 'PUT' : 'DELETE', path: `/posts/${postId}/reactions/${kind}` }, signal, readCommunityReactions);
  }
  createComment(postId: string, body: Readonly<{ requestId: string; body: string }>, signal: AbortSignal) {
    return this.send({ method: 'POST', path: `/posts/${postId}/comments`, body: JSON.stringify(body) }, signal, readCommunityCommentDetail, 201);
  }
  updateComment(commentId: string, body: Readonly<{ expectedRevision: number; body: string }>, signal: AbortSignal) {
    return this.send({ method: 'PUT', path: `/comments/${commentId}`, body: JSON.stringify(body) }, signal, readCommunityCommentDetail);
  }
  removeComment(commentId: string, signal: AbortSignal) {
    return this.send({ method: 'DELETE', path: `/comments/${commentId}` }, signal, () => null, 204);
  }
  /** R14: a post or comment report; repeating it is an idempotent 204. */
  report(target: CommunityTarget, reason: CommunityReportReason, signal: AbortSignal) {
    const body = 'commentId' in target ? { targetKind: 'COMMENT', commentId: target.commentId, reason } : { targetKind: 'POST', postId: target.postId, reason };
    return this.send({ method: 'POST', path: '/reports', body: JSON.stringify(body) }, signal, () => null, 204);
  }
  /** R15: blocks the author of a post or comment. */
  block(target: CommunityTarget, signal: AbortSignal) {
    const body = 'commentId' in target ? { commentId: target.commentId } : { postId: target.postId };
    return this.send({ method: 'POST', path: '/blocks', body: JSON.stringify(body) }, signal, readCommunityBlocked);
  }
  blocks(cursor: string | null, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/blocks${query({ cursor })}` }, signal, readCommunityBlocks);
  }
  unblock(blockId: string, signal: AbortSignal) {
    return this.send({ method: 'DELETE', path: `/blocks/${blockId}` }, signal, () => null, 204);
  }
  async image(postId: string, position: number, signal: AbortSignal): Promise<CommunityResult<string>> {
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    const request: CommunityWireRequest = { method: 'GET', path: `/posts/${postId}/places/${position}/image` };
    const response = await this.port.request(request, signal)
      .catch((): CommunityWireResponse => ({ kind: 'transport', outcomeUnknown: false }));
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    if (response.kind === 'image') return { kind: 'ok', value: response.dataUri };
    // A missing photo never closes the board. 429 and server errors (503) stay uncached so a later render retries; anything
    // else shows the placeholder.
    if (response.kind === 'unsupported') return { kind: 'error', code: 'PLACE_NOT_FOUND', retryAfterMs: null };
    if (response.kind === 'response') {
      return response.status === 429 || response.status >= 500 ? { kind: 'unknown', outcomeUnknown: false } : { kind: 'error', code: 'PLACE_NOT_FOUND', retryAfterMs: null };
    }
    return this.failure(response, request.method);
  }

  private async read<T>(request: CommunityWireRequest, signal: AbortSignal, reader: (value: unknown) => T) {
    const first = await this.send(request, signal, reader);
    return first.kind === 'unknown' && !signal.aborted && this.owns() ? this.send(request, signal, reader) : first;
  }

  private async send<T>(request: CommunityWireRequest, signal: AbortSignal, reader: (value: unknown) => T, success = 200)
    : Promise<CommunityResult<T>> {
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    const response = await this.port.request(request, signal)
      .catch((): CommunityWireResponse => ({ kind: 'transport', outcomeUnknown: request.method !== 'GET' }));
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    if (response.kind !== 'response') return this.failure(response, request.method);
    // A general failure leaves a write's outcome unknown: the user's retry reuses the same requestId.
    const general: CommunityFailure = { kind: 'unknown', outcomeUnknown: request.method !== 'GET' };
    if (response.status >= 400) {
      let error: ReturnType<typeof readCommunityError>;
      try {
        error = readCommunityError(response.status, parse(response.bytes));
      } catch {
        // Off-contract body, unknown code or schemaVersion. Only a 404 means a server without community routes.
        return response.status === 404 ? { kind: 'unavailable' } : general;
      }
      if (error.kind === 'auth') return error.status === 503 ? general : { kind: 'error', code: 'AUTH', retryAfterMs: null };
      if (error.code === 'COMMUNITY_UNAVAILABLE') return { kind: 'unavailable' };
      if (error.code === 'TEMPORARILY_UNAVAILABLE') return general;
      const retryAfterMs = response.retryNotBefore === undefined ? null : Math.max(0, response.retryNotBefore - Date.now());
      return { kind: 'error', code: error.code, retryAfterMs };
    }
    if (response.status !== success) return general;
    try {
      return { kind: 'ok', value: reader(success === 204 ? null : parse(response.bytes)) };
    } catch {
      return general; // a 2xx the reader refuses (shape or schemaVersion) is retried, never "준비 중"
    }
  }

  private failure(response: Exclude<CommunityWireResponse, { kind: 'response' }>, method: CommunityWireRequest['method']): CommunityFailure {
    if (response.kind === 'auth-required') return { kind: 'auth-required' };
    if (response.kind === 'transport') return { kind: 'unknown', outcomeUnknown: response.outcomeUnknown };
    if (response.kind === 'unsupported') return { kind: 'unavailable' };
    // An image reply where JSON was expected is off-contract: a general failure.
    return { kind: 'unknown', outcomeUnknown: method !== 'GET' };
  }
}
