import { decodeAuthJson, parseAuthProblem, projectAuthProblemAction } from '@pinpop/shared/auth';
import {
  canonicalSupportMutationPayload,
  communicationUtf8,
  decodeCommunicationJson,
  decodeCommunicationCursor,
  exact,
  parseAcknowledgementReceiptResponse,
  parseCommunicationProblem,
  parseCommunicationQuery,
  parseNotificationRetryReceiptResponse,
  parseOperatorCapabilities,
  parseOperatorTicketDetailResponse,
  parseOperatorTicketListResponse,
  parsePublicReplyResponse,
  parseSupportIdempotencyKey,
  parseTicketDetailResponse,
  parseTicketListResponse,
  parseTicketReceiptResponse,
  uuid,
  type SupportMutationAction,
} from '@pinpop/shared/support';
import {
  parseAnnouncementDetailResponse,
  parseAnnouncementListResponse,
  parseAnnouncementMutationReceiptResponse,
  parseOperatorAnnouncementListResponse,
} from '@pinpop/shared/announcements';
import {
  COMMUNITY_MODERATION_ACTIONS,
  COMMUNITY_REPORT_TARGETS,
  readCommunityOperatorError,
  readCommunityReportQueue,
} from '@pinpop/shared/community-board';
import {
  parseRetentionBatchList,
  parseRetentionBatchReceipt,
  parseRetentionConfirmRequest,
  parseRetentionPreview,
  parseRetentionPreviewRequest,
} from '@pinpop/shared/retention-notification';
import type {
  CommunicationOwner,
  PublicCommunicationRequest,
  WebCommunicationRequest,
  WebCommunicationResult,
} from './communication-contract';
import {
  BATCH_ID, BATCH_KEY, PLACE_CURSOR, PLACE_FILTERS, PUBLIC_PLACE_ID, SELECTION_VERSION,
  parsePlaceBatch, parsePlaceDetail, parsePlacePage, parsePlaceProblem,
} from '../place-operations/wire';

export const COMMUNICATION_DEADLINE_MS = 8_000;
const SUCCESS_CAP = 256 * 1_024;
const FEATURE_ERROR_CAP = 4 * 1_024;
const AUTH_ERROR_CAP = 8 * 1_024;

type Options = Readonly<{
  path: string;
  method: 'GET' | 'POST' | 'PATCH';
  status: number;
  public: boolean;
  body?: string;
  key?: string;
  successCap?: number;
  recoverAuth?: false;
  /** A bodiless success (204): only the no-store and no-referrer headers are checked. */
  empty?: true;
  parse(value: unknown): unknown;
  parseProblem?(value: unknown, status: number): unknown;
}>;
export interface CommunicationTransportDependencies {
  fetch: typeof fetch;
  origin(): string;
  binding(owner: CommunicationOwner): Readonly<{ csrf: string }> | null;
  recover(owner: CommunicationOwner, signal: AbortSignal): Promise<boolean>;
  projectAuth(owner: CommunicationOwner, problem: ReturnType<typeof parseAuthProblem>): void;
}

function mediaType(value: string | null, expected: string): boolean {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return false;
  const parts = value.split(';').map((part) => part.trim());
  return (
    parts[0]?.toLowerCase() === expected &&
    (parts.length === 1 ||
      (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/iu.test(parts[1] ?? '')))
  );
}
function origin(value: string): string {
  const url = new URL(value);
  if (
    url.origin !== value ||
    url.username ||
    url.password ||
    (url.protocol !== 'https:' &&
      !(url.protocol === 'http:' && ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)))
  )
    throw new Error('Invalid communication origin');
  return value;
}
async function boundedBody(response: Response, cap: number, current: () => boolean) {
  const declared = response.headers.get('Content-Length');
  if (declared !== null && (!/^(0|[1-9][0-9]*)$/u.test(declared) || Number(declared) > cap))
    throw new Error('Invalid communication length');
  const reader = response.body?.getReader();
  if (!reader) throw new Error('Missing communication body');
  let length = 0;
  const chunks: Uint8Array[] = [];
  try {
    for (;;) {
      const next = await reader.read();
      if (!current()) throw new Error('Stale communication');
      if (next.done) break;
      length += next.value.byteLength;
      if (length > cap) throw new Error('Communication overflow');
      chunks.push(next.value);
    }
  } catch (failure) {
    void reader.cancel().catch(() => undefined);
    throw failure;
  } finally {
    reader.releaseLock();
  }
  if (declared !== null && Number(declared) !== length)
    throw new Error('Communication length mismatch');
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.length;
  }
  return bytes;
}
function listOptions(
  request: WebCommunicationRequest,
  path: string,
  kind: Parameters<typeof parseCommunicationQuery>[1],
  parse: (value: unknown) => unknown,
  publicRead = false,
): Options {
  const record = exact(request, ['kind', 'query']);
  if (
    !Array.isArray(record.query) ||
    record.query.some(
      (pair) =>
        !Array.isArray(pair) ||
        pair.length !== 2 ||
        typeof pair[0] !== 'string' ||
        typeof pair[1] !== 'string',
    )
  )
    throw new Error('Invalid communication query');
  const pairs = record.query as (readonly [string, string])[];
  const selected = parseCommunicationQuery(pairs, kind);
  const query = new URLSearchParams(pairs.map(([key, value]) => [key, value])).toString();
  return {
    path: path + (query ? '?' + query : ''),
    method: 'GET',
    status: 200,
    public: publicRead,
    parse: (value) => {
      const page = parse(value) as {
        items: readonly Record<string, unknown>[];
        nextCursor: string | null;
      };
      if (page.items.length > selected.pageSize)
        throw new Error('Communication page exceeds requested size');
      if (page.nextCursor !== null) {
        const cursor = decodeCommunicationCursor(page.nextCursor, kind, selected.filters);
        const last = page.items.at(-1);
        if (
          !last ||
          Object.entries(cursor.anchor).some(
            ([key, anchor]) =>
              last[
                key === 'id' && (kind === 'owner-tickets' || kind === 'operator-tickets')
                  ? 'ticketId'
                  : key
              ] !== anchor,
          )
        )
          throw new Error('Communication cursor does not match its page');
      }
      return page;
    },
  };
}
function detail(
  request: WebCommunicationRequest,
  prefix: string,
  parse: (value: unknown) => unknown,
  field: 'id' | 'ticketId',
): Options {
  const row = exact(request, ['kind', 'id']);
  const id = uuid(row.id);
  return {
    path: prefix + '/' + id,
    method: 'GET',
    status: 200,
    public: request.kind === 'announcement',
    parse: (value) => {
      const result = parse(value) as Record<string, unknown>;
      if (result[field] !== id) throw new Error('Communication target mismatch');
      return result;
    },
  };
}
function mutation(
  request: WebCommunicationRequest,
  action: SupportMutationAction,
  path: string,
  status: number,
  parse: (value: unknown) => unknown,
  target = false,
  method: 'POST' | 'PATCH' = 'POST',
): Options {
  const row = exact(request, target ? ['kind', 'id', 'body', 'key'] : ['kind', 'body', 'key']);
  const id = target ? uuid(row.id) : null;
  if (typeof row.body !== 'string') throw new Error('Invalid communication payload');
  const payload = decodeCommunicationJson(communicationUtf8(row.body), 128 * 1_024);
  const body = canonicalSupportMutationPayload(action, payload);
  if (body !== row.body) throw new Error('Noncanonical communication payload');
  const key = parseSupportIdempotencyKey(row.key).key;
  return {
    path: target ? path.replace('{id}', id!) : path,
    method,
    status,
    public: false,
    body,
    key,
    parse: (value) => {
      const result = parse(value) as Record<string, unknown>;
      if (
        (action === 'ACKNOWLEDGE_TICKET' || action === 'RETRY_NOTIFICATION') &&
        result.ticketId !== id
      )
        throw new Error('Communication target mismatch');
      if (action === 'PUBLISH_REPLY' && result.body !== (payload as { body: string }).body)
        throw new Error('Communication reply mismatch');
      if (
        action === 'UPDATE_ANNOUNCEMENT' &&
        (result.id !== id ||
          result.revision !== (payload as { expectedRevision: number }).expectedRevision + 1)
      )
        throw new Error('Communication revision mismatch');
      if (action === 'CREATE_ANNOUNCEMENT' && result.revision !== 1)
        throw new Error('Communication initial revision mismatch');
      return result;
    },
  };
}
const PHOTO_REPAIR_PATH = '/api/v1/ops/place-photo-repairs';
const PUBLIC_PLACE = /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;

function photoRepairOptions(
  request: Extract<WebCommunicationRequest, { kind: 'operator-photo-repairs' | 'operator-photo-repair-submit' }>,
): Options {
  const common = { status: 200, public: false, parse: (value: unknown) => value };
  if (request.kind === 'operator-photo-repairs') {
    exact(request, ['kind', 'cursor']);
    const { cursor } = request;
    if (cursor !== null && (typeof cursor !== 'string' || !PUBLIC_PLACE.test(cursor)))
      throw new Error('Invalid photo-repair cursor');
    return { ...common, method: 'GET', path: PHOTO_REPAIR_PATH + (cursor ? '?cursor=' + cursor : '') };
  }
  exact(request, ['kind', 'body', 'key']);
  if (typeof request.body !== 'string') throw new Error('Invalid photo-repair body');
  const payload = exact(decodeCommunicationJson(communicationUtf8(request.body), 16 * 1_024), ['selections']);
  if (!Array.isArray(payload.selections) || payload.selections.length < 1 || payload.selections.length > 50)
    throw new Error('Invalid photo-repair selection count');
  const ids = new Set<string>();
  for (const value of payload.selections) {
    const { publicPlaceId, selectionVersion } = exact(value, ['publicPlaceId', 'selectionVersion']);
    if (typeof publicPlaceId !== 'string' || !PUBLIC_PLACE.test(publicPlaceId) || ids.has(publicPlaceId)
      || typeof selectionVersion !== 'string' || !/^[0-9a-f]{64}$/u.test(selectionVersion))
      throw new Error('Invalid photo-repair selection');
    ids.add(publicPlaceId);
  }
  return {
    ...common,
    path: PHOTO_REPAIR_PATH,
    method: 'POST',
    body: request.body,
    key: parseSupportIdempotencyKey(request.key).key,
    parseProblem(value, status) {
      const row = exact(value, ['schemaVersion', 'code', 'field']);
      if (row.code === 'IDEMPOTENCY_EXPIRED' && status !== 409)
        throw new Error('Invalid photo-repair expiry response');
      // Photo-repair expiry uses 409. Keep the shared support/announcement wire unchanged.
      return parseCommunicationProblem(value, row.code === 'IDEMPOTENCY_EXPIRED' ? 410 : status);
    },
  };
}

const COMMUNITY_OPS_PATH = '/api/v1/ops/community';
const COMMUNITY_CURSOR = /^(0|[1-9][0-9]{0,17})\.[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u;
const COMMUNITY_TARGET = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u;

/** R18 community review queue and decisions on the cookie/CSRF operator chain; feature errors are the closed operator union. */
function communityOperatorOptions(
  request: Extract<WebCommunicationRequest, { kind: 'operator-community-reports' | 'operator-community-moderate' }>,
): Options {
  const common = { public: false, parseProblem: (value: unknown, status: number) => readCommunityOperatorError(status, value) };
  if (request.kind === 'operator-community-reports') {
    exact(request, ['kind', 'cursor']);
    if (request.cursor !== null && (typeof request.cursor !== 'string' || !COMMUNITY_CURSOR.test(request.cursor)))
      throw new Error('Invalid community queue cursor');
    return { ...common, method: 'GET', status: 200, successCap: 128 * 1_024, parse: readCommunityReportQueue,
      path: COMMUNITY_OPS_PATH + '/reports' + (request.cursor ? '?cursor=' + request.cursor : '') };
  }
  exact(request, ['kind', 'body', 'key']);
  if (typeof request.body !== 'string') throw new Error('Invalid community decision');
  const decision = exact(decodeCommunicationJson(communicationUtf8(request.body), 1_024), ['targetKind', 'targetId', 'action']);
  if (!(COMMUNITY_REPORT_TARGETS as readonly unknown[]).includes(decision.targetKind)
    || typeof decision.targetId !== 'string' || !COMMUNITY_TARGET.test(decision.targetId)
    || !(COMMUNITY_MODERATION_ACTIONS as readonly unknown[]).includes(decision.action)
    || (decision.targetKind === 'USER' && decision.action !== 'DISMISS'))
    throw new Error('Invalid community decision');
  return { ...common, method: 'POST', status: 204, empty: true, path: COMMUNITY_OPS_PATH + '/moderations', body: request.body,
    key: parseSupportIdempotencyKey(request.key).key, parse: () => null };
}

const RETENTION_PATH = '/api/v1/ops/retention-notifications';
const RETENTION_PROBLEMS: Readonly<Record<number, string>> = {
  400: 'INVALID_REQUEST',
  401: 'AUTH_REQUIRED',
  403: 'FORBIDDEN',
  409: 'CONFLICT',
  410: 'EXPIRED',
  422: 'RECIPIENT_COUNT',
  503: 'UNAVAILABLE',
};

function retentionOptions(
  request: Extract<WebCommunicationRequest, {
    kind: 'operator-retention-batches' | 'operator-retention-preview' | 'operator-retention-confirm';
  }>,
): Options {
  const common = {
    public: false,
    parseProblem(value: unknown, status: number) {
      const { code } = exact(value, ['code']);
      if (typeof code !== 'string' || code !== RETENTION_PROBLEMS[status])
        throw new Error('Invalid retention problem');
    },
  };

  if (request.kind === 'operator-retention-batches') {
    exact(request, ['kind']);
    return {
      ...common, path: RETENTION_PATH + '/batches', method: 'GET', status: 200, successCap: 16 * 1_024,
      parse(value) {
        const list = parseRetentionBatchList(value);
        if (list === null) throw new Error('Invalid retention batch list');
        return list;
      },
    };
  }
  if (request.kind === 'operator-retention-preview') {
    exact(request, ['kind', 'message']);
    const message = parseRetentionPreviewRequest(request.message);
    if (message === null) throw new Error('Invalid retention message');
    return {
      ...common, path: RETENTION_PATH + '/previews', method: 'POST', status: 200, successCap: 2_048,
      body: JSON.stringify(message),
      parse(value) {
        const preview = parseRetentionPreview(value);
        if (preview === null || preview.audience !== message.audience ||
          preview.title !== message.title || preview.body !== message.body)
          throw new Error('Retention preview does not match its message');
        return preview;
      },
    };
  }
  exact(request, ['kind', 'confirmation', 'key']);
  const confirmation = parseRetentionConfirmRequest(request.confirmation);
  if (confirmation === null) throw new Error('Invalid retention confirmation');
  return {
    ...common, path: RETENTION_PATH + '/batches', method: 'POST', status: 202, successCap: 512,
    body: JSON.stringify(confirmation), key: parseSupportIdempotencyKey(request.key).key,
    recoverAuth: false,
    parse(value) {
      const receipt = parseRetentionBatchReceipt(value);
      if (receipt === null) throw new Error('Invalid retention batch receipt');
      return receipt;
    },
  };
}

type PlaceRequest = Extract<WebCommunicationRequest, {
  kind: 'operator-places' | 'operator-place' | 'operator-enrichment-batch' | 'operator-enrichment-submit';
}>;
const OPERATOR_PLACES = '/api/v1/ops/places';
const OPERATOR_RETRIES = '/api/v1/ops/place-enrichment-retries';

function placeOptions(request: PlaceRequest): Options {
  const common = { status: 200, public: false, successCap: 64 * 1_024, parseProblem: parsePlaceProblem };
  switch (request.kind) {
    case 'operator-places': {
      exact(request, ['kind', 'query']);
      if (!Array.isArray(request.query) || request.query.length > 7) throw new Error('Invalid place query');
      const params = new URLSearchParams();
      const keys = new Set(['q', 'status', 'retryableOnly', 'updatedFrom', 'updatedTo', 'limit', 'cursor']);
      for (const entry of request.query) {
        if (!Array.isArray(entry) || entry.length !== 2) throw new Error('Invalid place query entry');
        const [key, value] = entry;
        if (typeof key !== 'string' || !keys.delete(key) || typeof value !== 'string' || value.length > 200
            || key === 'status' && !(PLACE_FILTERS as readonly string[]).includes(value)
            || key === 'q' && ([...value].length > 100 || /[\u0000-\u001f\u007f]/u.test(value))
            || key === 'cursor' && !PLACE_CURSOR.test(value)
            || key === 'limit' && !/^(?:[1-9]|[1-4][0-9]|50)$/u.test(value)
            || key === 'retryableOnly' && value !== 'true' && value !== 'false'
            || (key === 'updatedFrom' || key === 'updatedTo') && (!value.endsWith('Z') || !Number.isFinite(Date.parse(value)))) {
          throw new Error('Invalid place query value');
        }
        params.append(key, value);
      }
      return { ...common, method: 'GET', path: OPERATOR_PLACES + (params.size ? '?' + params.toString() : ''), parse: parsePlacePage };
    }
    case 'operator-place':
      exact(request, ['kind', 'id']);
      if (!PUBLIC_PLACE_ID.test(request.id)) throw new Error('Invalid public place ID');
      return { ...common, method: 'GET', path: OPERATOR_PLACES + '/' + request.id + '/enrichment',
        parse: (value) => parsePlaceDetail(value, request.id) };
    case 'operator-enrichment-batch':
      exact(request, ['kind', 'id']);
      if (!BATCH_ID.test(request.id)) throw new Error('Invalid place batch ID');
      return { ...common, method: 'GET', path: OPERATOR_RETRIES + '/' + request.id,
        parse: (value) => parsePlaceBatch(value, request.id) };
    case 'operator-enrichment-submit': {
      exact(request, ['kind', 'body', 'key']);
      if (typeof request.body !== 'string' || typeof request.key !== 'string' || !BATCH_KEY.test(request.key))
        throw new Error('Invalid place retry');
      const payload = exact(decodeCommunicationJson(communicationUtf8(request.body), 16 * 1_024), ['selections']);
      if (!Array.isArray(payload.selections) || payload.selections.length < 1 || payload.selections.length > 10)
        throw new Error('Invalid place retry count');
      const ids = new Set<string>();
      for (const value of payload.selections) {
        const item = exact(value, ['publicPlaceId', 'selectionVersion']);
        if (typeof item.publicPlaceId !== 'string' || !PUBLIC_PLACE_ID.test(item.publicPlaceId) || ids.has(item.publicPlaceId)
            || typeof item.selectionVersion !== 'string' || !SELECTION_VERSION.test(item.selectionVersion))
          throw new Error('Invalid place retry selection');
        ids.add(item.publicPlaceId);
      }
      return { ...common, method: 'POST', path: OPERATOR_RETRIES, key: request.key, body: request.body,
        parse(value) {
          const batch = parsePlaceBatch(value, request.key.slice(-36));
          if (batch.acceptance.length !== ids.size || batch.acceptance.some((item) => !ids.has(item.publicPlaceId)))
            throw new Error('Unexpected place retry receipt');
          return batch;
        } };
    }
  }
}

function options(request: WebCommunicationRequest): Options {
  switch (request.kind) {
    case 'announcements':
      return listOptions(
        request,
        '/api/v1/announcements',
        'announcements',
        parseAnnouncementListResponse,
        true,
      );
    case 'announcement':
      return detail(request, '/api/v1/announcements', parseAnnouncementDetailResponse, 'id');
    case 'tickets':
      return listOptions(
        request,
        '/api/v1/support/tickets',
        'owner-tickets',
        parseTicketListResponse,
      );
    case 'ticket':
      return detail(request, '/api/v1/support/tickets', parseTicketDetailResponse, 'ticketId');
    case 'capabilities':
      exact(request, ['kind']);
      return {
        path: '/api/v1/ops/capabilities',
        method: 'GET',
        status: 200,
        public: false,
        parse: parseOperatorCapabilities,
      };
    case 'operator-photo-repairs':
    case 'operator-photo-repair-submit':
      return photoRepairOptions(request);
    case 'operator-community-reports':
    case 'operator-community-moderate':
      return communityOperatorOptions(request);
    case 'operator-retention-batches':
    case 'operator-retention-preview':
    case 'operator-retention-confirm':
      return retentionOptions(request);
    case 'operator-places':
    case 'operator-place':
    case 'operator-enrichment-batch':
    case 'operator-enrichment-submit':
      return placeOptions(request);
    case 'operator-tickets':
      return listOptions(
        request,
        '/api/v1/ops/support/tickets',
        'operator-tickets',
        parseOperatorTicketListResponse,
      );
    case 'operator-ticket':
      return detail(
        request,
        '/api/v1/ops/support/tickets',
        parseOperatorTicketDetailResponse,
        'ticketId',
      );
    case 'operator-announcements':
      return listOptions(
        request,
        '/api/v1/ops/announcements',
        'operator-announcements',
        parseOperatorAnnouncementListResponse,
      );
    case 'create-ticket':
      return mutation(
        request,
        'CREATE_TICKET',
        '/api/v1/support/tickets',
        201,
        parseTicketReceiptResponse,
      );
    case 'reply':
      return mutation(
        request,
        'PUBLISH_REPLY',
        '/api/v1/ops/support/tickets/{id}/reply',
        201,
        parsePublicReplyResponse,
        true,
      );
    case 'acknowledge':
      return mutation(
        request,
        'ACKNOWLEDGE_TICKET',
        '/api/v1/ops/support/tickets/{id}/acknowledgement',
        200,
        parseAcknowledgementReceiptResponse,
        true,
      );
    case 'retry-notification':
      return mutation(
        request,
        'RETRY_NOTIFICATION',
        '/api/v1/ops/support/tickets/{id}/notification-retries',
        202,
        parseNotificationRetryReceiptResponse,
        true,
      );
    case 'create-announcement':
      return mutation(
        request,
        'CREATE_ANNOUNCEMENT',
        '/api/v1/ops/announcements',
        201,
        parseAnnouncementMutationReceiptResponse,
      );
    case 'update-announcement':
      return mutation(
        request,
        'UPDATE_ANNOUNCEMENT',
        '/api/v1/ops/announcements/{id}',
        200,
        parseAnnouncementMutationReceiptResponse,
        true,
        'PATCH',
      );
    default:
      throw new Error('Unsupported communication request');
  }
}
export class WebCommunicationTransport {
  constructor(private readonly dependencies: CommunicationTransportDependencies) {}

  async request(
    request: WebCommunicationRequest,
    signal: AbortSignal,
    owner: CommunicationOwner | null = null,
  ): Promise<WebCommunicationResult> {
    let config: Options;
    try {
      config = options(request);
    } catch {
      return { kind: 'transport', reason: 'contract', outcomeUnknown: false };
    }
    let dispatched = false;
    const failure = (
      reason: Extract<WebCommunicationResult, { kind: 'transport' }>['reason'],
    ): WebCommunicationResult => ({
      kind: 'transport',
      reason,
      outcomeUnknown: dispatched && config.method !== 'GET',
    });
    const controller = new AbortController();
    let finished = false;
    const binding = config.public || owner === null ? null : this.dependencies.binding(owner);
    if (!config.public && binding === null) return failure('unavailable');
    const current = () =>
      !finished &&
      !signal.aborted &&
      !controller.signal.aborted &&
      (config.public ||
        (owner !== null && this.dependencies.binding(owner)?.csrf === binding?.csrf));
    let interrupt!: (result: WebCommunicationResult) => void;
    const interrupted = new Promise<WebCommunicationResult>((resolve) => {
      interrupt = resolve;
    });
    const abort = () => {
      controller.abort();
      interrupt(failure('aborted'));
    };
    signal.addEventListener('abort', abort, { once: true });
    const timeout = setTimeout(() => {
      controller.abort();
      interrupt(failure('timeout'));
    }, COMMUNICATION_DEADLINE_MS);
    const run = async (): Promise<WebCommunicationResult> => {
      let browserOrigin: string;
      try {
        browserOrigin = origin(this.dependencies.origin());
      } catch {
        return failure('contract');
      }
      let recovered = false;
      for (;;) {
        if (!current()) return failure('aborted');
        let response: Response;
        try {
          dispatched = true;
          response = await this.dependencies.fetch(config.path, {
            method: config.method,
            body: config.body,
            credentials: config.public ? 'omit' : 'same-origin',
            mode: 'same-origin',
            cache: 'no-store',
            redirect: 'error',
            referrerPolicy: 'no-referrer',
            headers: {
              Accept: 'application/json, application/problem+json',
              ...(config.body === undefined
                ? {}
                : {
                    'Content-Type': 'application/json',
                    ...(config.key === undefined ? {} : { 'Idempotency-Key': config.key }),
                    'X-PinPop-CSRF': binding!.csrf,
                  }),
            },
            signal: controller.signal,
          });
        } catch {
          return failure('network');
        }
        if (!current()) return failure('aborted');
        if (response.redirected || response.url !== new URL(config.path, browserOrigin).href)
          return failure('contract');
        const authProblem = mediaType(
          response.headers.get('Content-Type'),
          'application/problem+json',
        );
        const success = response.status === config.status;
        if (success && config.empty) {
          if (response.headers.get('Cache-Control') !== 'no-store' || response.headers.get('Referrer-Policy') !== 'no-referrer')
            return failure('contract');
          try {
            if (response.body !== null && (await boundedBody(response, 0, current)).length !== 0) return failure('contract');
          } catch {
            return current() ? failure('contract') : failure('aborted');
          }
          if (!current()) return failure('aborted');
          return { kind: 'response', status: response.status, body: null, retryAfterSeconds: null };
        }
        const cap = success ? config.successCap ?? SUCCESS_CAP : authProblem ? AUTH_ERROR_CAP : FEATURE_ERROR_CAP;
        try {
          if (
            response.headers.get('Cache-Control') !== 'no-store' ||
            (!authProblem && response.headers.get('Referrer-Policy') !== 'no-referrer') ||
            (authProblem
              ? success
              : !mediaType(response.headers.get('Content-Type'), 'application/json'))
          )
            return failure('contract');
          const bytes = await boundedBody(response, cap, current);
          if (!current()) return failure('aborted');
          if (authProblem) {
            const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
            if (config.public) return failure('contract');
            if (
              response.status === 401 &&
              config.recoverAuth !== false &&
              projectAuthProblemAction(problem.code, 'web').next === 'refresh-once' &&
              !recovered
            ) {
              recovered = true;
              if (!current()) return failure('aborted');
              const restored = await this.dependencies.recover(owner!, controller.signal);
              if (!current()) return failure('aborted');
              if (restored) continue;
              return failure('unavailable');
            }
            if (!current()) return failure('aborted');
            this.dependencies.projectAuth(owner!, problem);
            return { kind: 'auth', problem };
          }
          const value = decodeCommunicationJson(bytes, cap);
          if (success)
            return {
              kind: 'response',
              status: response.status,
              body: config.parse(value),
              retryAfterSeconds: null,
            };
          (config.parseProblem ?? parseCommunicationProblem)(value, response.status);
          let retryAfterSeconds: number | null = null;
          if (response.status === 429) {
            const retry = response.headers.get('Retry-After');
            if (retry === null || !/^[0-9]+$/u.test(retry) || !Number.isSafeInteger(Number(retry)))
              return failure('contract');
            retryAfterSeconds = Number(retry);
          }
          return { kind: 'response', status: response.status, body: value, retryAfterSeconds };
        } catch {
          return current() ? failure('contract') : failure('aborted');
        }
      }
    };
    try {
      if (signal.aborted) abort();
      return await Promise.race([run().catch(() => failure('network')), interrupted]);
    } finally {
      finished = true;
      clearTimeout(timeout);
      signal.removeEventListener('abort', abort);
    }
  }
}
const publicTransport = () =>
  new WebCommunicationTransport({
    fetch: (input, init) => globalThis.fetch(input, init),
    origin: () => window.location.origin,
    binding: () => null,
    recover: async () => false,
    projectAuth: () => undefined,
  });
export function requestPublicCommunication(
  request: PublicCommunicationRequest,
  signal: AbortSignal,
) {
  return publicTransport().request(request, signal);
}
