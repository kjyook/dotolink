import type { NeutralCoordinate, NeutralIdentityChoice, NeutralLibraryCategory, PublicNeutralCandidate } from "../place-resolution";
import type { NeutralScheduleDetail, SavedPlaceCourseMutationMetadata } from "../saved-place-course";

export const DAY_ITINERARY_SCHEMAS = {
  recommendation: "pinpop-day-recommendation.v1",
  mutation: "pinpop-day-itinerary-mutation.v1",
  detail: "pinpop-day-itinerary-detail.v1",
} as const;
export const DAY_ITINERARY_MAX_BYTES = { recommendationRequest: 131072, recommendationResponse: 262144, mutation: 8192, receipt: 4096, detail: 4194304 } as const;
export type DayRecommendationScope = "MY_PLACES" | "ALL_PLACES";
export type DayRecommendationKind = "PLACE" | "DAY_ITINERARY";
export type DaySearchContext = Readonly<{ searchId: string; selectionProof: string; expiresAt: string; dataEpoch: string }>;
export type DayConfirmedPlace = Readonly<{ source: "OWNED"; cardId: string }>
  | Readonly<{ source: "PUBLIC_DB"; publicPlaceId: string }>
  | Readonly<{ source: "NAVER"; searchContextId: string; candidateId: string; identityChoice?: NeutralIdentityChoice }>;
export type DayRecommendationRequest = Readonly<{
  query: string; scope: DayRecommendationScope; region?: string; plannedForDate?: string; startTime?: string; endTime?: string;
  allowExternal?: boolean; intent?: "AUTO" | "DAY_ITINERARY";
  confirmedPlaces?: readonly DayConfirmedPlace[]; confirmedSearchContexts?: readonly DaySearchContext[];
}>;
export type DayRecommendationItem = Readonly<{
  candidateId: string; source: "OWNED" | "PUBLIC_DB" | "NAVER"; cardId: string | null; publicPlaceId: string | null;
  name: string; address: string | null; category: NeutralLibraryCategory; coordinate: NeutralCoordinate | null;
  reason: string; businessHoursStatus: "UNCONFIRMED"; naverCandidate: PublicNeutralCandidate | null; searchContextId: string | null;
}>;
export type DayTimetableStop = Readonly<{ candidateId: string; arrivalTime: string | null; stayMinutes: number | null; travelMinutesToNext: number | null }>;
export type DayRecommendationTimetable = Readonly<{ startTime: string | null; endTime: string | null; stops: readonly DayTimetableStop[] }>;
export const DAY_RECOMMENDATION_ISSUE_CODES = ["SCOPE_CONFIRMATION_REQUIRED", "REGION_REQUIRED", "PLACE_SELECTION_REQUIRED", "REQUIRED_PLACE_MISSING", "TIME_ADJUSTMENT_REQUIRED", "INSUFFICIENT_CANDIDATES"] as const;
export type DayRecommendationIssue = Readonly<{ code: typeof DAY_RECOMMENDATION_ISSUE_CODES[number]; message: string; candidateIds: readonly string[] }>;
export type DayRecommendationResponse = Readonly<{
  schemaVersion: typeof DAY_ITINERARY_SCHEMAS.recommendation; dataEpoch: string;
  status: "READY" | "PARTIAL" | "NEEDS_INPUT" | "EMPTY"; kind: DayRecommendationKind; scope: DayRecommendationScope;
  items: readonly DayRecommendationItem[]; timetable: DayRecommendationTimetable | null;
  issues: readonly DayRecommendationIssue[]; searchContexts: readonly DaySearchContext[];
}>;
export type DayItineraryStop = Readonly<{ cardId: string; arrivalTime: string; stayMinutes: number; travelMinutesToNext: number }>;
export type DayItineraryWriteRequest = Readonly<{ name: string; plannedForDate: string; stops: readonly DayItineraryStop[] }>;
export type DayItineraryMutationAction = "CREATE_DAY_ITINERARY" | "UPDATE_DAY_ITINERARY";
export type DayItineraryMutationMetadata = Pick<SavedPlaceCourseMutationMetadata, "key" | "expectedRevision">;
export type DayItineraryMutationReceipt = Readonly<{
  schemaVersion: typeof DAY_ITINERARY_SCHEMAS.mutation; dataEpoch: string; action: DayItineraryMutationAction;
  result: Readonly<{ courseId: string; scheduleId: string; revision: number }>;
}>;
export type DayItineraryDetail = Readonly<{
  schemaVersion: typeof DAY_ITINERARY_SCHEMAS.detail; kind: "REUSABLE" | "DAY_ITINERARY";
  schedule: NeutralScheduleDetail; timetable: Readonly<{ version: 1; stops: readonly DayItineraryStop[] }> | null;
}>;
