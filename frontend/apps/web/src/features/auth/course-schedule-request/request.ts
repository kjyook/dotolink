import { NEUTRAL_PLACE_HEADER } from '@pinpop/shared';
import {
  TIKTOK_SOURCE_CONTRACT,
  TIKTOK_SOURCE_CONTRACT_HEADER,
} from '@pinpop/shared/extraction-job';
import {
  decodeSavedPlaceCourseJson,
  NEUTRAL_COURSE_SCHEMA,
  parseNeutralCourseDetail,
  parseNeutralCourseList,
  parseNeutralScheduleDetail,
  parseNeutralScheduleList,
  parseTikTokCourseDetail,
  parseTikTokCourseList,
  parseTikTokScheduleDetail,
  parseTikTokScheduleList,
  parseNeutralCourseProblem,
} from '@pinpop/shared/saved-place-course';
import { decodeAuthJson, parseAuthProblem, projectAuthProblemAction } from '@pinpop/shared/auth';
import {
  SAVED_PLACE_COURSE_MAX_BYTES,
  SAVED_PLACE_COURSE_MUTATION_STATUS,
  decodeSavedPlaceCourseDetail,
  decodeSavedPlaceCourseList,
  decodeSavedPlaceCourseMutationReceipt,
  decodeSavedPlaceCourseProblem,
  decodeSavedPlaceScheduleCalendar,
  decodeSavedPlaceScheduleDetail,
  decodeSavedPlaceScheduleList,
  parseSavedPlaceCourseListQuery,
  parseSavedPlaceScheduleCalendarQuery,
  parseSavedPlaceScheduleListQuery,
} from '@pinpop/shared/saved-place-course';
import { readCsrfCookie } from '../auth-api';
import {
  webCourseResourceId,
  type WebCourseMutationSnapshot,
  type WebCourseMutationResult,
  type WebCourseReadKind,
  type WebCourseReadRequest,
  type WebCourseReadValues,
  type WebCourseRequestResult,
} from './contract';

export const WEB_COURSE_REQUEST_DEADLINE_MS = 10_000;
const AUTH_PROBLEM_CAP = 8_192;

const queryPath = (path: string, query: Readonly<Record<string, string | number | null>>) => {
  const pairs = Object.entries(query)
    .filter((entry) => entry[1] !== null)
    .map(([key, value]) => encodeURIComponent(key) + '=' + encodeURIComponent(String(value)));
  return path + (pairs.length === 0 ? '' : '?' + pairs.join('&'));
};

export class CourseResponseReadError extends Error {}

export async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  const stream = response.body;
  if (stream === null || stream === undefined || typeof stream.getReader !== 'function') {
    let buffer: ArrayBuffer;
    try {
      buffer = await response.arrayBuffer();
    } catch {
      throw new CourseResponseReadError();
    }
    const bytes = new Uint8Array(buffer);
    if (bytes.byteLength > maximum) throw new Error('Response exceeds bound');
    return bytes;
  }
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    let part: ReadableStreamReadResult<Uint8Array>;
    try {
      part = await reader.read();
    } catch {
      throw new CourseResponseReadError();
    }
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      await reader.cancel().catch(() => undefined);
      throw new Error('Response exceeds bound');
    }
    chunks.push(part.value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}
export const privateHeaders = (response: Response): boolean =>
  response.headers.get('Cache-Control') === 'private, no-store, max-age=0' &&
  response.headers.get('Pragma') === 'no-cache' &&
  response.headers.get('X-Content-Type-Options') === 'nosniff' &&
  response.headers.get('ETag') === null;

type Options<T> = Readonly<{
  path: string;
  method: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: string;
  headers?: Readonly<Record<string, string>>;
  status: number;
  cap: number;
  parse: (bytes: Uint8Array, source: string | null) => T;
  sourceReader?: boolean;
}>;

function readCompatibleCourse<T>(
  bytes: Uint8Array,
  source: string | null,
  enabled: boolean,
  legacy: (bytes: Uint8Array) => T,
  neutral: (value: unknown) => T,
  tiktok: (value: unknown) => T,
): T {
  if (!enabled) return legacy(bytes);
  if (source !== null && source !== TIKTOK_SOURCE_CONTRACT)
    throw new Error('Invalid source selector');
  const value = decodeSavedPlaceCourseJson(bytes, 'success');
  if (source === TIKTOK_SOURCE_CONTRACT) return tiktok(value);
  if (
    value &&
    typeof value === 'object' &&
    'schemaVersion' in value &&
    value.schemaVersion === NEUTRAL_COURSE_SCHEMA
  )
    return neutral(value);
  return legacy(bytes);
}

export interface WebCourseRequesterDependencies {
  readonly fetch: typeof fetch;
  readonly cookieHeader: () => string;
  readonly origin: () => string;
  readonly currentOwner: () => number | null;
  readonly recoverSession: () => Promise<boolean>;
  readonly rebindCsrf: () => Promise<void>;
}
function canonicalOrigin(value: string): string {
  const url = new URL(value);
  if (
    url.origin !== value ||
    url.username ||
    url.password ||
    (url.protocol !== 'https:' &&
      !(url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)))
  )
    throw new Error('Invalid browser origin');
  return value;
}
function problemMediaType(value: string | null): boolean {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return false;
  const parts = value.split(';').map((part) => part.trim());
  return (
    parts[0]?.toLowerCase() === 'application/problem+json' &&
    (parts.length === 1 ||
      (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/iu.test(parts[1] ?? '')))
  );
}
/** Relative same-origin cookie transport; only confirmed Auth rejection permits one-shot recovery. */
export class AuthenticatedWebCourseScheduleRequester {
  constructor(private readonly dependencies: WebCourseRequesterDependencies) {}

  read<K extends WebCourseReadKind>(
    request: WebCourseReadRequest<K>,
    signal: AbortSignal,
  ): Promise<WebCourseRequestResult<WebCourseReadValues[K]>>;
  async read(
    request: WebCourseReadRequest,
    signal: AbortSignal,
  ): Promise<WebCourseRequestResult<WebCourseReadValues[WebCourseReadKind]>> {
    let options: Options<WebCourseReadValues[WebCourseReadKind]>;
    const sourceReader = process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE === 'NAVER_V1';
    try {
      switch (request.kind) {
        case 'courses': {
          const q = parseSavedPlaceCourseListQuery({
            limit: String(request.limit ?? 20),
            ...(request.cursor === undefined || request.cursor === null
              ? {}
              : { cursor: request.cursor }),
          });
          options = {
            path: queryPath('/api/v1/saved-place-courses', q),
            method: 'GET',
            sourceReader,
            status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success,
            parse: (bytes, source) => {
              const value = readCompatibleCourse<WebCourseReadValues['courses']>(
                bytes,
                source,
                sourceReader,
                decodeSavedPlaceCourseList,
                parseNeutralCourseList,
                parseTikTokCourseList,
              );
              if (value.page.limit !== q.limit) throw new Error('Page limit mismatch');
              return value;
            },
          };
          break;
        }
        case 'course': {
          const id = webCourseResourceId(request.courseId);
          options = {
            path: '/api/v1/saved-place-courses/' + id,
            method: 'GET',
            sourceReader,
            status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success,
            parse: (bytes, source) =>
              readCompatibleCourse<WebCourseReadValues['course']>(
                bytes,
                source,
                sourceReader,
                (data) => decodeSavedPlaceCourseDetail(data, id),
                (value) => parseNeutralCourseDetail(value, undefined, id),
                (value) => parseTikTokCourseDetail(value, undefined, id),
              ),
          };
          break;
        }
        case 'schedules': {
          const q = parseSavedPlaceScheduleListQuery({
            plannedForDate: request.plannedForDate,
            limit: String(request.limit ?? 20),
            ...(request.cursor === undefined || request.cursor === null
              ? {}
              : { cursor: request.cursor }),
          });
          options = {
            path: queryPath('/api/v1/saved-place-schedules', q),
            method: 'GET',
            sourceReader,
            status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success,
            parse: (bytes, source) => {
              const value = readCompatibleCourse<WebCourseReadValues['schedules']>(
                bytes,
                source,
                sourceReader,
                decodeSavedPlaceScheduleList,
                parseNeutralScheduleList,
                parseTikTokScheduleList,
              );
              if (value.plannedForDate !== q.plannedForDate || value.page.limit !== q.limit)
                throw new Error('Query mismatch');
              return value;
            },
          };
          break;
        }
        case 'schedule': {
          const id = webCourseResourceId(request.scheduleId);
          options = {
            path: '/api/v1/saved-place-schedules/' + id,
            method: 'GET',
            sourceReader,
            status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success,
            parse: (bytes, source) =>
              readCompatibleCourse<WebCourseReadValues['schedule']>(
                bytes,
                source,
                sourceReader,
                (data) => decodeSavedPlaceScheduleDetail(data, id),
                (value) => parseNeutralScheduleDetail(value, undefined, id),
                (value) => parseTikTokScheduleDetail(value, undefined, id),
              ),
          };
          break;
        }
        case 'calendar': {
          const q = parseSavedPlaceScheduleCalendarQuery({ weekStart: request.weekStart });
          options = {
            path: queryPath('/api/v1/saved-place-schedules/calendar', q),
            method: 'GET',
            status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.calendar,
            parse: (bytes) => {
              const value = decodeSavedPlaceScheduleCalendar(bytes);
              if (value.weekStart !== q.weekStart) throw new Error('Week mismatch');
              return value;
            },
          };
          break;
        }
        default:
          return { kind: 'transport', reason: 'contract', outcomeUnknown: false };
      }
    } catch {
      return { kind: 'transport', reason: 'contract', outcomeUnknown: false };
    }
    return this.perform(options, signal);
  }

  mutate(
    snapshot: WebCourseMutationSnapshot,
    signal: AbortSignal,
    onDispatched?: () => void,
  ): Promise<WebCourseMutationResult> {
    return this.perform(
      {
        path: snapshot.path,
        method: snapshot.method,
        body: snapshot.body,
        headers: snapshot.headers,
        status: SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action],
        cap: SAVED_PLACE_COURSE_MAX_BYTES.receipt,
        parse: (bytes) => {
          const value = decodeSavedPlaceCourseMutationReceipt(bytes, {
            action: snapshot.action,
            status: SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action],
            ...(snapshot.targetId === null ? {} : { targetId: snapshot.targetId }),
            ...(snapshot.courseId === null ? {} : { courseId: snapshot.courseId }),
          });
          if (
            (value.action === 'UPDATE_COURSE' || value.action === 'UPDATE_SCHEDULE') &&
            value.result.revision !== (snapshot.expectedRevision ?? 0) + 1
          )
            throw new Error('Revision mismatch');
          if (
            value.action === 'DELETE_COURSE' &&
            value.result.deletedScheduleCount !== snapshot.expectedLinkedScheduleCount
          )
            throw new Error('Deleted count mismatch');
          return value;
        },
      },
      signal,
      onDispatched,
    );
  }

  private async perform<T>(
    options: Options<T>,
    signal: AbortSignal,
    onDispatched?: () => void,
  ): Promise<WebCourseRequestResult<T>> {
    let dispatched = false;
    const failure = (
      reason: 'network' | 'timeout' | 'contract' | 'aborted' | 'unavailable',
    ): WebCourseRequestResult<T> => ({
      kind: 'transport',
      reason,
      outcomeUnknown: dispatched && options.method !== 'GET',
    });
    const owner = this.dependencies.currentOwner();
    if (signal.aborted) return failure('aborted');
    if (owner === null) return failure('unavailable');
    const controller = new AbortController();
    const current = () =>
      !signal.aborted && !controller.signal.aborted && this.dependencies.currentOwner() === owner;
    let settle!: (result: WebCourseRequestResult<T>) => void;
    const interrupted = new Promise<WebCourseRequestResult<T>>((resolve) => {
      settle = resolve;
    });
    const abort = () => {
      controller.abort();
      settle(failure('aborted'));
    };
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const deadline = setTimeout(() => {
      controller.abort();
      settle(failure('timeout'));
    }, WEB_COURSE_REQUEST_DEADLINE_MS);
    const run = async (): Promise<WebCourseRequestResult<T>> => {
      let origin: string;
      try {
        origin = canonicalOrigin(this.dependencies.origin());
      } catch {
        return failure('contract');
      }
      let accessUsed = false,
        csrfUsed = false;
      for (;;) {
        if (!current()) return failure('aborted');
        let csrf: string | null = null;
        if (options.method !== 'GET') {
          try {
            csrf = readCsrfCookie(this.dependencies.cookieHeader());
          } catch {
            if (csrfUsed) return failure('contract');
            csrfUsed = true;
            try {
              await this.dependencies.rebindCsrf();
            } catch {
              return failure('unavailable');
            }
            if (!current()) return failure('aborted');
            continue;
          }
        }
        let response: Response;
        try {
          if (!current()) return failure('aborted');
          onDispatched?.();
          dispatched = true;
          response = await this.dependencies.fetch(options.path, {
            method: options.method,
            body: options.body,
            credentials: 'same-origin',
            mode: 'same-origin',
            redirect: 'error',
            cache: 'no-store',
            headers: {
              Accept: 'application/json, application/problem+json',
              ...(csrf === null ? {} : { 'X-PinPop-CSRF': csrf }),
              ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
              ...(options.sourceReader
                ? {
                    ...NEUTRAL_PLACE_HEADER,
                    [TIKTOK_SOURCE_CONTRACT_HEADER]: TIKTOK_SOURCE_CONTRACT,
                  }
                : {}),
              ...options.headers,
            },
            signal: controller.signal,
          });
        } catch {
          return failure('network');
        }
        if (!current()) return failure('aborted');
        if (response.redirected || response.url !== new URL(options.path, origin).href)
          return failure('contract');
        const success = response.status === options.status;
        const media = response.headers.get('Content-Type');
        try {
          if (success ? media !== 'application/json' : !problemMediaType(media))
            return failure('contract');
          const bytes = await readBounded(response, success ? options.cap : AUTH_PROBLEM_CAP);
          const length = response.headers.get('Content-Length');
          if (
            length === null ||
            !/^(0|[1-9][0-9]*)$/.test(length) ||
            Number(length) !== bytes.byteLength
          )
            return failure('contract');
          if (!current()) return failure('aborted');
          if (success) {
            if (!privateHeaders(response)) return failure('contract');
            return {
              kind: 'success',
              value: options.parse(bytes, response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER)),
            };
          }
          if (
            media === 'application/problem+json' &&
            bytes.byteLength <= SAVED_PLACE_COURSE_MAX_BYTES.problem
          ) {
            try {
              const problem = options.sourceReader
                ? (() => {
                    try {
                      return parseNeutralCourseProblem(
                        decodeSavedPlaceCourseJson(bytes, 'problem'),
                      );
                    } catch {
                      return decodeSavedPlaceCourseProblem(bytes);
                    }
                  })()
                : decodeSavedPlaceCourseProblem(bytes);
              if (problem.status !== response.status || !privateHeaders(response))
                return failure('contract');
              return { kind: 'problem', problem };
            } catch {
              /* Auth is a separate exact namespace. */
            }
          }
          const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
          if (response.headers.get('Cache-Control') !== 'no-store') return failure('contract');
          const result = {
            kind: 'auth',
            problem,
            retryNotBeforeEpochMs:
              response.status === 429 && response.headers.get('Retry-After') === '60'
                ? Date.now() + 60_000
                : null,
          } as const;
          const action = projectAuthProblemAction(problem.code, 'web');
          if (action.next === 'refresh-once' && !accessUsed) {
            accessUsed = true;
            try {
              if (!(await this.dependencies.recoverSession())) return result;
            } catch {
              return result;
            }
            if (!current()) return failure('aborted');
            continue;
          }
          if (options.method !== 'GET' && action.next === 'csrf-rebind-once' && !csrfUsed) {
            csrfUsed = true;
            try {
              await this.dependencies.rebindCsrf();
            } catch {
              return result;
            }
            if (!current()) return failure('aborted');
            continue;
          }
          return result;
        } catch (error) {
          return failure(error instanceof CourseResponseReadError ? 'network' : 'contract');
        }
      }
    };
    try {
      return await Promise.race([run(), interrupted]);
    } finally {
      clearTimeout(deadline);
      signal.removeEventListener('abort', abort);
    }
  }
}

export function createBrowserCourseScheduleRequester(
  authority: Pick<WebCourseRequesterDependencies, 'currentOwner' | 'recoverSession' | 'rebindCsrf'>,
): AuthenticatedWebCourseScheduleRequester {
  return new AuthenticatedWebCourseScheduleRequester({
    ...authority,
    fetch: (input, init) => globalThis.fetch(input, init),
    cookieHeader: () => document.cookie,
    origin: () => window.location.origin,
  });
}
