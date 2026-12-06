import {TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER} from '@pinpop/shared/extraction-job';
import { buildDayItineraryDetailRequest, buildDayItineraryMutationRequest, decodeDayItineraryDetail, decodeDayItineraryMutationReceipt, parseTikTokScheduleListPreview, type DayItineraryMutationAction, type DayItineraryWriteRequest, type DayItineraryMutationMetadata } from '@pinpop/shared/day-itinerary';
import {NEUTRAL_PLACE_HEADER} from '@pinpop/shared';
import {decodeNeutralCourseDetail, decodeNeutralCourseList, decodeNeutralScheduleDetail, decodeNeutralScheduleList,
  COURSE_LIST_PREVIEW, COURSE_LIST_PREVIEW_HEADERS, COURSE_LIST_PROJECTION_HEADER, parseTikTokCourseListPreview,
  NEUTRAL_COURSE_SCHEMA, parseTikTokCourseDetail, parseTikTokCourseList, parseTikTokScheduleList, parseTikTokScheduleDetail, decodeNeutralScheduleCalendar, decodeNeutralCourseMutationReceipt, parseNeutralCourseProblem, decodeSavedPlaceCourseJson} from '@pinpop/shared/saved-place-course';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
import { AUTH_ACCESS_TOKEN_PREFIX, decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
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
import { requireNativeAuthMediaType } from '../auth-api';
import { requireNormalizedOrigin } from '../auth-url';
import {
  nativeCourseResourceId,
  type NativeCourseMutationSnapshot,
  type NativeCourseMutationResult,
  type NativeCourseReadKind,
  type NativeCourseReadRequest,
  type NativeCourseReadValues,
  type NativeCourseRequestResult,
} from './contract';

export const NATIVE_COURSE_REQUEST_DEADLINE_MS = 10_000;
const AUTH_PROBLEM_CAP = 8_192;
const TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const queryPath = (path: string, query: Readonly<Record<string, string | number | null>>) => {
  const pairs = Object.entries(query).filter((entry) => entry[1] !== null)
    .map(([key, value]) => encodeURIComponent(key) + '=' + encodeURIComponent(String(value)));
  return path + (pairs.length === 0 ? '' : '?' + pairs.join('&'));
};

class CourseResponseReadError extends Error {}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  const stream = response.body;
  if (stream === null || stream === undefined || typeof stream.getReader !== 'function') {
    let buffer: ArrayBuffer;
    try { buffer = await response.arrayBuffer(); } catch { throw new CourseResponseReadError(); }
    const bytes = new Uint8Array(buffer);
    if (bytes.byteLength > maximum) throw new Error('Response exceeds bound');
    return bytes;
  }
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    let part: ReadableStreamReadResult<Uint8Array>;
    try { part = await reader.read(); } catch { throw new CourseResponseReadError(); }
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
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes;
}
const privateHeaders = (response: Response): boolean =>
  response.headers.get('Cache-Control') === 'private, no-store, max-age=0' &&
  response.headers.get('Pragma') === 'no-cache' &&
  response.headers.get('X-Content-Type-Options') === 'nosniff' &&
  response.headers.get('ETag') === null;

// Existing Native views read a common course shape; the source-bearing fields are retained.
function compatibleCourse<T extends {schemaVersion: string}>(value: T) {
  return {...value, schemaVersion: NEUTRAL_COURSE_SCHEMA};
}

type Options<T> = Readonly<{
  path: string; method: 'GET' | 'POST' | 'PUT' | 'DELETE'; body?: string;
  headers?: Readonly<Record<string, string>>; status: number; cap: number;
  parse: (bytes: Uint8Array, sourceContract?: string | null, listPreview?: boolean) => T;
}>;

/** Auth owns Bearer custody; this adapter has no persistence or automatic retry. */
export class AuthenticatedNativeCourseScheduleRequester {
  private readonly origin: string;
  constructor(private readonly dependencies: Readonly<{ apiOrigin: string; fetch: typeof fetch; placeProfile?: PlaceEffectiveProfile }>) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  read<K extends NativeCourseReadKind>(
    token: string, request: NativeCourseReadRequest<K>, signal: AbortSignal,
  ): Promise<NativeCourseRequestResult<NativeCourseReadValues[K]>>;
  async read(
    token: string, request: NativeCourseReadRequest, signal: AbortSignal,
  ): Promise<NativeCourseRequestResult<NativeCourseReadValues[NativeCourseReadKind]>> {
    let options: Options<NativeCourseReadValues[NativeCourseReadKind]>;
    // Only NAVER_V1 list reads ask for the preview projection; an unechoed reply keeps the existing parser.
    const listPreview = this.dependencies.placeProfile === 'NAVER_V1' ? COURSE_LIST_PREVIEW_HEADERS : undefined;
    try {
      switch (request.kind) {
        case 'courses': {
          const q = parseSavedPlaceCourseListQuery({
            limit: String(request.limit ?? 20),
            ...(request.cursor === undefined || request.cursor === null ? {} : { cursor: request.cursor }),
          });
          options = { path: queryPath('/api/v1/saved-place-courses', q), method: 'GET', status: 200, headers: listPreview,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success, parse: (bytes, selector, preview) => {
              const value = this.dependencies.placeProfile === 'NAVER_V1' ? (selector ? compatibleCourse((preview ? parseTikTokCourseListPreview : parseTikTokCourseList)(decodeSavedPlaceCourseJson(bytes, 'success'))) : decodeNeutralCourseList(bytes)) : decodeSavedPlaceCourseList(bytes);
              if (value.page.limit !== q.limit) throw new Error('Page limit mismatch');
              return value;
            } };
          break;
        }
        case 'course': {
          const id = nativeCourseResourceId(request.courseId);
          options = { path: '/api/v1/saved-place-courses/' + id, method: 'GET', status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success, parse: (bytes, selector) => this.dependencies.placeProfile === 'NAVER_V1' ? (selector ? compatibleCourse(parseTikTokCourseDetail(decodeSavedPlaceCourseJson(bytes, 'success'), undefined, id)) : decodeNeutralCourseDetail(bytes, undefined, id)) : decodeSavedPlaceCourseDetail(bytes, id) };
          break;
        }
        case 'schedules': {
          const q = parseSavedPlaceScheduleListQuery({ plannedForDate: request.plannedForDate,
            limit: String(request.limit ?? 20),
            ...(request.cursor === undefined || request.cursor === null ? {} : { cursor: request.cursor }) });
          options = { path: queryPath('/api/v1/saved-place-schedules', q), method: 'GET', status: 200, headers: listPreview,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success, parse: (bytes, selector, preview) => {
              const value = this.dependencies.placeProfile === 'NAVER_V1' ? (selector ? compatibleCourse((preview ? parseTikTokScheduleListPreview : parseTikTokScheduleList)(decodeSavedPlaceCourseJson(bytes, 'success'))) : decodeNeutralScheduleList(bytes)) : decodeSavedPlaceScheduleList(bytes);
              if (value.plannedForDate !== q.plannedForDate || value.page.limit !== q.limit) throw new Error('Query mismatch');
              return value;
            } };
          break;
        }
        case 'schedule': {
          const id = nativeCourseResourceId(request.scheduleId);
          options = { path: '/api/v1/saved-place-schedules/' + id, method: 'GET', status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.success, parse: (bytes, selector) => this.dependencies.placeProfile === 'NAVER_V1' ? (selector ? compatibleCourse(parseTikTokScheduleDetail(decodeSavedPlaceCourseJson(bytes, 'success'), undefined, id)) : decodeNeutralScheduleDetail(bytes, undefined, id)) : decodeSavedPlaceScheduleDetail(bytes, id) };
          break;
        }
        case 'calendar': {
          const q = parseSavedPlaceScheduleCalendarQuery({ weekStart: request.weekStart });
          options = { path: queryPath('/api/v1/saved-place-schedules/calendar', q), method: 'GET', status: 200,
            cap: SAVED_PLACE_COURSE_MAX_BYTES.calendar, parse: (bytes) => {
              const value = this.dependencies.placeProfile === 'NAVER_V1' ? decodeNeutralScheduleCalendar(bytes) : decodeSavedPlaceScheduleCalendar(bytes);
              if (value.weekStart !== q.weekStart) throw new Error('Week mismatch');
              return value;
            } };
          break;
        }
        default: return { kind: 'transport', reason: 'contract', outcomeUnknown: false };
      }
    } catch { return { kind: 'transport', reason: 'contract', outcomeUnknown: false }; }
    return this.perform(token, options, signal);
  }

  mutate(token: string, snapshot: NativeCourseMutationSnapshot, signal: AbortSignal, onDispatched?: () => void): Promise<NativeCourseMutationResult> {
    const neutral=this.dependencies.placeProfile==='NAVER_V1';
    if(neutral?(snapshot.placeContract!=="neutral-v2"||snapshot.headers["X-PinPop-Place-Contract"]!==snapshot.placeContract):snapshot.placeContract!==null)return Promise.resolve({kind:'transport',reason:'contract',outcomeUnknown:false});
    return this.perform(token, {
      path: snapshot.path, method: snapshot.method, body: snapshot.body, headers: snapshot.headers,
      status: SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action], cap: SAVED_PLACE_COURSE_MAX_BYTES.receipt,
      parse: (bytes) => {
        const expected = {
          action: snapshot.action, status: SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action],
          ...(snapshot.targetId === null ? {} : { targetId: snapshot.targetId }),
          ...(snapshot.courseId === null ? {} : { courseId: snapshot.courseId }),
        };
        const value = this.dependencies.placeProfile === 'NAVER_V1' ? decodeNeutralCourseMutationReceipt(bytes, undefined, expected) : decodeSavedPlaceCourseMutationReceipt(bytes, expected);
        if ((value.action === 'UPDATE_COURSE' || value.action === 'UPDATE_SCHEDULE') &&
          value.result.revision !== (snapshot.expectedRevision ?? 0) + 1) throw new Error('Revision mismatch');
        if (value.action === 'DELETE_COURSE' &&
          value.result.deletedScheduleCount !== snapshot.expectedLinkedScheduleCount) throw new Error('Deleted count mismatch');
        return value;
      },
    }, signal, onDispatched);
  }

  dayDetail(token: string, scheduleId: string, signal: AbortSignal, epoch?: string) {
    const request = buildDayItineraryDetailRequest(scheduleId);
    return this.perform(token, {...request, status: 200, cap: 4194304, parse: bytes => decodeDayItineraryDetail(bytes, epoch, scheduleId)}, signal);
  }
  dayMutate(token: string, snapshot: NativeDayMutationSnapshot, signal: AbortSignal, onDispatched?: () => void) {
    return this.perform(token, {...snapshot.request, status: snapshot.action === 'CREATE_DAY_ITINERARY' ? 201 : 200, cap: 4096,
      parse: bytes => decodeDayItineraryMutationReceipt(bytes, snapshot.epoch, {action: snapshot.action, ...(snapshot.scheduleId ? {scheduleId: snapshot.scheduleId, revision: snapshot.expectedRevision! + 1} : {})})}, signal, onDispatched);
  }

  private async perform<T>(token: string, options: Options<T>, signal: AbortSignal, onDispatched?: () => void): Promise<NativeCourseRequestResult<T>> {
    let dispatched = false;
    const failure = (reason: 'network' | 'timeout' | 'contract' | 'aborted'): NativeCourseRequestResult<T> =>
      ({ kind: 'transport', reason, outcomeUnknown: dispatched && options.method !== 'GET' });
    if (signal.aborted) return failure('aborted');
    if (!token.startsWith(AUTH_ACCESS_TOKEN_PREFIX) || !TOKEN.test(token.slice(AUTH_ACCESS_TOKEN_PREFIX.length))) {
      return failure('contract');
    }
    const controller = new AbortController();
    let settle!: (result: NativeCourseRequestResult<T>) => void;
    const interrupted = new Promise<NativeCourseRequestResult<T>>((resolve) => { settle = resolve; });
    const abort = () => { controller.abort(); settle(failure('aborted')); };
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
    const deadline = setTimeout(() => { controller.abort(); settle(failure('timeout')); }, NATIVE_COURSE_REQUEST_DEADLINE_MS);
    const target = this.origin + options.path;
    const tiktokReader = options.method === 'GET' && this.dependencies.placeProfile === 'NAVER_V1'
      && !options.path.startsWith('/api/v1/saved-place-schedules/calendar') &&
      /^\/api\/v1\/saved-place-(courses|schedules)(?:[/?]|$)/.test(options.path);
    const run = async (): Promise<NativeCourseRequestResult<T>> => {
      if (signal.aborted) return failure('aborted');
      let response: Response;
      try {
        onDispatched?.();
        dispatched = true;
        response = await this.dependencies.fetch(target, {
          method: options.method, body: options.body, credentials: 'omit', redirect: 'error', cache: 'no-store',
          headers: { Accept: 'application/json, application/problem+json', Authorization: 'Bearer ' + token,
            ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }), ...(options.method==='GET'&&this.dependencies.placeProfile === 'NAVER_V1' ? NEUTRAL_PLACE_HEADER : {}), ...(tiktokReader ? {[TIKTOK_SOURCE_CONTRACT_HEADER]: TIKTOK_SOURCE_CONTRACT} : {}), ...options.headers },
          signal: controller.signal,
        });
      } catch { return failure('network'); }
      if (signal.aborted || controller.signal.aborted) return failure('aborted');
      if (response.redirected || response.url.length > 0 && response.url !== target) return failure('contract');
      const success = response.status === options.status;
      const media = response.headers.get('Content-Type');
      try {
        if (success) { if (media !== 'application/json') return failure('contract'); }
        else requireNativeAuthMediaType(media, 'application/problem+json');
        const bytes = await readBounded(response, success ? options.cap : AUTH_PROBLEM_CAP);
        const length = response.headers.get('Content-Length');
        if (length === null || !/^(0|[1-9][0-9]*)$/.test(length) || Number(length) !== bytes.byteLength) return failure('contract');
        if (signal.aborted || controller.signal.aborted) return failure('aborted');
        if (success) {
          if (!privateHeaders(response)) return failure('contract');
          const selector = tiktokReader ? response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER) : null;
          if (selector !== null && selector !== TIKTOK_SOURCE_CONTRACT) return failure('contract');
          const echo = response.headers.get(COURSE_LIST_PROJECTION_HEADER);
          const requested = options.headers?.[COURSE_LIST_PROJECTION_HEADER] === COURSE_LIST_PREVIEW;
          if (echo !== null && (!requested || echo !== COURSE_LIST_PREVIEW || selector === null)) return failure('contract');
          return { kind: 'success', value: options.parse(bytes, selector, echo !== null) };
        }
        if (media === 'application/problem+json' && bytes.byteLength <= SAVED_PLACE_COURSE_MAX_BYTES.problem) {
          try {
            const problem = this.dependencies.placeProfile === 'NAVER_V1' ? parseNeutralCourseProblem(decodeSavedPlaceCourseJson(bytes, 'problem')) : decodeSavedPlaceCourseProblem(bytes);
            if (problem.status !== response.status || !privateHeaders(response)) return failure('contract');
            return { kind: 'problem', problem };
          } catch { /* Auth is a separate exact namespace. */ }
        }
        const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
        if (response.headers.get('Cache-Control') !== 'no-store') return failure('contract');
        return { kind: 'auth', problem, retryNotBeforeEpochMs:
          response.status === 429 && response.headers.get('Retry-After') === '60' ? Date.now() + 60_000 : null };
      } catch (error) { return failure(error instanceof CourseResponseReadError ? 'network' : 'contract'); }
    };
    try { return await Promise.race([run(), interrupted]); }
    finally { clearTimeout(deadline); signal.removeEventListener('abort', abort); }
  }
}

/** Exact request bytes and revision stay in owner memory for explicit receipt recovery. */
export type NativeDayMutationSnapshot = Readonly<{action: DayItineraryMutationAction; epoch: string; scheduleId?: string; expectedRevision: number | null; request: Omit<ReturnType<typeof buildDayItineraryMutationRequest>, 'body'> & Readonly<{body: string}>}>;
export function prepareNativeDayMutation(body: DayItineraryWriteRequest, metadata: DayItineraryMutationMetadata, epoch: string, scheduleId?: string): NativeDayMutationSnapshot {
  const action = scheduleId ? 'UPDATE_DAY_ITINERARY' : 'CREATE_DAY_ITINERARY';
  const request = buildDayItineraryMutationRequest(action, body, metadata, scheduleId);
  return Object.freeze({action, epoch, scheduleId, expectedRevision: metadata.expectedRevision, request: Object.freeze({...request, body: new TextDecoder().decode(request.body), headers: Object.freeze({...request.headers})})});
}
