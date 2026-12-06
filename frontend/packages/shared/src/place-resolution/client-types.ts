import type {
  ExtractionJob, ExtractionJobList, ExtractionJobProgress, AnyExtractionJobSelection,
  ExtractionNotificationList, ExtractionNotificationSummary, ExtractionNotificationResolution,
  NeutralExtractionJob, NeutralExtractionJobList, NeutralExtractionSelection,
  parseNeutralExtractionJobProgress, parseNeutralNotificationList, parseNeutralNotificationSummary,
  parseNeutralNotificationResolution,
} from '../extraction-job';
import type { NaverPlaceCandidateResolutionV6 } from './naver-v6';
import type { SourceEntryResolutionResponse } from './quality';

/** Honest client unions: keep each wire discriminator and its original provider payload. */
export type ClientExtractionJob = ExtractionJob | NeutralExtractionJob;
export type ClientExtractionJobList = ExtractionJobList | NeutralExtractionJobList;
export type ClientExtractionJobProgress = ExtractionJobProgress | ReturnType<typeof parseNeutralExtractionJobProgress>;
export type ClientExtractionSelection = AnyExtractionJobSelection | NeutralExtractionSelection;
export type ClientNotificationList = ExtractionNotificationList | ReturnType<typeof parseNeutralNotificationList>;
export type ClientNotificationSummary = ExtractionNotificationSummary | ReturnType<typeof parseNeutralNotificationSummary>;
export type ClientNotificationResolution = ExtractionNotificationResolution | ReturnType<typeof parseNeutralNotificationResolution>;
export type ClientSourceResolution = SourceEntryResolutionResponse | NaverPlaceCandidateResolutionV6;

import { parseExtractionJobProblem } from '../extraction-job';
import type { ExtractionJobProblem } from '../extraction-job';
import { mapExact, invalidMapPlace } from '../map-place-search/wire';
export type ClientExtractionProblem = ExtractionJobProblem | Readonly<{
  type: 'https://pinpop.example/problems/extraction-job'; title: 'Extraction job request failed';
  status: 409 | 410 | 503; code: 'PLACE_CONTRACT_REQUIRED' | 'PLACE_DATA_EPOCH_EXPIRED' | 'PLACE_CAPABILITY_UNAVAILABLE'; retryable: false;
}>;
export function parseClientExtractionProblem(value: unknown, status: number): ClientExtractionProblem {
  const raw = mapExact(value, ['type', 'title', 'status', 'code', 'retryable']);
  if (raw.code !== 'PLACE_CONTRACT_REQUIRED' && raw.code !== 'PLACE_DATA_EPOCH_EXPIRED' && raw.code !== 'PLACE_CAPABILITY_UNAVAILABLE') return parseExtractionJobProblem(value, status);
  const expected = raw.code === 'PLACE_CONTRACT_REQUIRED' ? 409 : raw.code === 'PLACE_DATA_EPOCH_EXPIRED' ? 410 : 503;
  if (raw.type !== 'https://pinpop.example/problems/extraction-job' || raw.title !== 'Extraction job request failed' || raw.status !== status || status !== expected || raw.retryable !== false) return invalidMapPlace();
  return { type: raw.type, title: raw.title, status: expected, code: raw.code, retryable: false };
}

import { legacyExtractionProgress } from '../extraction-job';
export function clientExtractionProgress(job: ClientExtractionJob): ClientExtractionJobProgress {
  if (job.schemaVersion === 'extraction-job.v1') return legacyExtractionProgress(job);
  return { schemaVersion: 'extraction-job-progress.v2', profile: 'NAVER_V1', dataEpoch: job.dataEpoch, job,
    stage: job.status === 'QUEUED' ? 'QUEUED' : job.status === 'PROCESSING' ? 'UNKNOWN' : job.status === 'READY' ? 'COMPLETE' : 'TERMINAL' };
}

import { decideExtractionPoll, EXTRACTION_FAST_POLL_WINDOW_MS, EXTRACTION_FAST_POLL_INTERVAL_MS, EXTRACTION_SLOW_POLL_INTERVAL_MS, type ExtractionPollDecision } from '../extraction-job';
export function decideClientExtractionPoll(job: ClientExtractionJob, now: number, finalReadCompleted: boolean): ExtractionPollDecision {
  if (job.schemaVersion === 'extraction-job.v1') return decideExtractionPoll(job, now, finalReadCompleted);
  if (job.status !== 'QUEUED' && job.status !== 'PROCESSING') return { kind: 'STOP_TERMINAL' };
  const created = Date.parse(job.createdAt), deadline = Date.parse(job.processingDeadlineAt);
  if (!Number.isSafeInteger(created) || !Number.isSafeInteger(deadline) || deadline < created || !Number.isSafeInteger(now) || now >= deadline)
    return { kind: finalReadCompleted ? 'STOP_TERMINAL' : 'FINAL_READ_NOW' };
  return { kind: 'WAIT', delayMs: Math.min(now < created + EXTRACTION_FAST_POLL_WINDOW_MS ? EXTRACTION_FAST_POLL_INTERVAL_MS : EXTRACTION_SLOW_POLL_INTERVAL_MS, deadline - now) };
}

import type {SavedPlaceLibraryResponse, SavedPlaceLibraryItem, SavedPlaceLibraryProblem, SavedPlaceRecentVisitsResponse} from '../saved-place-library-ux';
import {parseSavedPlaceLibraryProblem} from '../saved-place-library-ux';
import type {NeutralLibraryPage} from '../saved-place-card-library-list-client';
import type {parseNeutralRecentVisitsResponse} from '../saved-place-library-ux';
export type ClientLibraryResponse = SavedPlaceLibraryResponse | NeutralLibraryPage;
export type ClientLibraryItem = SavedPlaceLibraryItem | NeutralLibraryPage['items'][number];
export type ClientRecentVisitsResponse = SavedPlaceRecentVisitsResponse | ReturnType<typeof parseNeutralRecentVisitsResponse>;
export type ClientLibraryProblem = SavedPlaceLibraryProblem | Readonly<{type: 'https://pinpop.example/problems/saved-place-library';
  title: 'Saved place library request failed'; status: 409 | 410 | 503; code: 'PLACE_CONTRACT_REQUIRED' | 'PLACE_DATA_EPOCH_EXPIRED' | 'PLACE_CAPABILITY_UNAVAILABLE'; retryable: false}>;
export function parseClientLibraryProblem(value: unknown, status: number): ClientLibraryProblem {
  const r = mapExact(value, ['type', 'title', 'status', 'code', 'retryable']);
  if (r.code !== 'PLACE_DATA_EPOCH_EXPIRED' && r.code !== 'PLACE_CAPABILITY_UNAVAILABLE' && r.code !== 'PLACE_CONTRACT_REQUIRED') return parseSavedPlaceLibraryProblem(value, status);
  const expected = r.code === 'PLACE_CONTRACT_REQUIRED' ? 409 : r.code === 'PLACE_DATA_EPOCH_EXPIRED' ? 410 : 503;
  if (r.type !== 'https://pinpop.example/problems/saved-place-library' || r.title !== 'Saved place library request failed' || r.status !== status || status !== expected || r.retryable !== false) return invalidMapPlace();
  return {type: r.type, title: r.title, status: expected, code: r.code, retryable: false};
}

import type {SavedPlaceCourseDetail, SavedPlaceCourseList, SavedPlaceScheduleDetail, SavedPlaceScheduleList, SavedPlaceScheduleCalendar,
  SavedPlaceCourseMutationReceipt, SavedPlaceCourseStop, NeutralCourseDetail, NeutralCourseStop, NeutralScheduleDetail,
  parseNeutralCourseList, parseNeutralScheduleList, parseNeutralScheduleCalendar, NeutralCourseReceipt, parseNeutralCourseProblem,
  CourseListPreviewStop} from '../saved-place-course';
import type {DayItineraryDetail} from '../day-itinerary';
export type ClientCourseDetail = SavedPlaceCourseDetail | NeutralCourseDetail;
export type ClientCourseStop = SavedPlaceCourseStop | NeutralCourseStop;
type NeutralCourseList = ReturnType<typeof parseNeutralCourseList>;
type NeutralScheduleList = ReturnType<typeof parseNeutralScheduleList>;
/** Present only when the server echoed the opt-in list preview projection. */
export type ClientCourseListPreviewRow = NeutralCourseList['items'][number] & Readonly<{previewStops: readonly CourseListPreviewStop[]}>;
export type ClientScheduleListPreviewItem = NeutralScheduleList['items'][number] & Pick<DayItineraryDetail, 'kind' | 'timetable'>;
export type ClientCourseList = SavedPlaceCourseList | NeutralCourseList
  | (Omit<NeutralCourseList, 'items'> & Readonly<{items: readonly ClientCourseListPreviewRow[]}>);
export type ClientScheduleDetail = SavedPlaceScheduleDetail | NeutralScheduleDetail;
export type ClientScheduleList = SavedPlaceScheduleList | NeutralScheduleList
  | (Omit<NeutralScheduleList, 'items'> & Readonly<{items: readonly ClientScheduleListPreviewItem[]}>);
export type ClientScheduleCalendar = SavedPlaceScheduleCalendar | ReturnType<typeof parseNeutralScheduleCalendar>;
export type ClientCourseReceipt = SavedPlaceCourseMutationReceipt | NeutralCourseReceipt;
export type ClientCourseProblem = ReturnType<typeof parseNeutralCourseProblem>;

import type {MapPlaceSearchResponse, NeutralMapSearchResponse} from '../map-place-search';
import type {MapPlaceSaveRequest, MapPlaceSaveResponse} from '../map-place-save';
import type {NeutralMapSaveRequest, parseNeutralMapSaveResponse} from '../saved-place-card-client';
export type ClientMapSearchResponse = MapPlaceSearchResponse | NeutralMapSearchResponse;
export type ClientMapSaveRequest = MapPlaceSaveRequest | NeutralMapSaveRequest;
export type ClientMapSaveResponse = MapPlaceSaveResponse | ReturnType<typeof parseNeutralMapSaveResponse>;

import type {SavedPlaceVisitStateResponse} from '../saved-place-visit';
import type {SavedPlaceLocationVisitResponse, SavedPlaceVisitStateV2Response, decodeNeutralLocationVisitResponse, decodeNeutralVisitStateResponse} from '../saved-place-visit-v2';
export type ClientLocationVisitResponse = SavedPlaceLocationVisitResponse | ReturnType<typeof decodeNeutralLocationVisitResponse>;
export type ClientLocationVisitState = SavedPlaceVisitStateV2Response | ReturnType<typeof decodeNeutralVisitStateResponse>;
export type ClientVisitState = SavedPlaceVisitStateResponse | ClientLocationVisitState;
