export const SAVED_PLACE_VISIT_REQUEST_MAX_BYTES = 256;
export const SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES = 4_096;
export const SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES = 4_096;
export const SAVED_PLACE_VISIT_MAX_SAFE_INTEGER = 9_007_199_254_740_991;

export const SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION =
  "pinpop-saved-place-visit-plan.v1";
export const SAVED_PLACE_VISIT_RECORD_SCHEMA_VERSION =
  "pinpop-saved-place-visit-record.v1";
export const SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION =
  "pinpop-saved-place-visit-state.v1";

export const SAVED_PLACE_VISIT_PLAN_STATUSES = [
  "SCHEDULED",
  "COMPLETED",
  "CANCELLED",
] as const;
export type SavedPlaceVisitPlanStatus =
  (typeof SAVED_PLACE_VISIT_PLAN_STATUSES)[number];
export type SavedPlaceVisitWirePlanStatus = Exclude<
  SavedPlaceVisitPlanStatus,
  "COMPLETED"
>;

export const SAVED_PLACE_VISIT_EXECUTION_STATUSES = [
  "PENDING",
  "THIS_WEEK",
  "VISITED",
] as const;
export type SavedPlaceVisitExecutionStatus =
  (typeof SAVED_PLACE_VISIT_EXECUTION_STATUSES)[number];

export const SAVED_PLACE_VISIT_MUTATION_ACTIONS = [
  "UPSERT_PLAN",
  "CANCEL_PLAN",
  "MARK_VISITED",
] as const;
export type SavedPlaceVisitMutationAction =
  (typeof SAVED_PLACE_VISIT_MUTATION_ACTIONS)[number];

export interface SavedPlaceVisitPlanRequest {
  readonly plannedForDate: string;
}

export interface SavedPlaceVisitRecordRequest {
  readonly completionMethod: "USER_CONFIRMED";
}

export interface SavedPlaceVisitPlan {
  readonly planId: string;
  readonly status: SavedPlaceVisitWirePlanStatus;
  readonly plannedForDate: string;
  readonly revision: number;
}

export interface SavedPlaceVisitPlanResponse {
  readonly schemaVersion: typeof SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION;
  readonly plan: SavedPlaceVisitPlan;
}

export interface SavedPlaceVisitRecord {
  readonly visitId: string;
  readonly visitCount: number;
  readonly lastVisitedAt: string;
  readonly executionStatus: "VISITED";
  readonly completedPlanRevision: number | null;
}

export interface SavedPlaceVisitRecordResponse {
  readonly schemaVersion: typeof SAVED_PLACE_VISIT_RECORD_SCHEMA_VERSION;
  readonly visit: SavedPlaceVisitRecord;
}

export type SavedPlaceVisitActivePlan = Readonly<{
  planId: string;
  status: "SCHEDULED";
  plannedForDate: string;
  revision: number;
}>;

export interface SavedPlaceVisitStateResponse {
  readonly schemaVersion: typeof SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION;
  readonly executionStatus: SavedPlaceVisitExecutionStatus;
  readonly visitCount: number;
  readonly lastVisitedAt: string | null;
  readonly nextPlannedForDate: string | null;
  readonly activePlan: SavedPlaceVisitActivePlan | null;
}

export const SAVED_PLACE_VISIT_PROBLEM_CODES = [
  "VISIT_REQUEST_INVALID",
  "VISIT_REQUEST_TOO_LARGE",
  "VISIT_UNSUPPORTED_MEDIA_TYPE",
  "VISIT_PLAN_DATE_INVALID",
  "VISIT_COMPLETION_METHOD_INVALID",
  "VISIT_LOCATION_REQUIRED",
  "VISIT_NOT_FOUND",
  "VISIT_PLAN_PRECONDITION_REQUIRED",
  "VISIT_PLAN_NOT_SCHEDULED",
  "VISIT_PLAN_REVISION_CONFLICT",
  "VISIT_IDEMPOTENCY_CONFLICT",
  "VISIT_LIMIT_EXHAUSTED",
  "VISIT_TEMPORARILY_UNAVAILABLE",
  "VISIT_INTERNAL_ERROR",
] as const;
export type SavedPlaceVisitProblemCode =
  (typeof SAVED_PLACE_VISIT_PROBLEM_CODES)[number];

export const SAVED_PLACE_VISIT_PROBLEM_STATUS: Readonly<
  Record<SavedPlaceVisitProblemCode, number>
> = {
  VISIT_REQUEST_INVALID: 400,
  VISIT_REQUEST_TOO_LARGE: 413,
  VISIT_UNSUPPORTED_MEDIA_TYPE: 415,
  VISIT_PLAN_DATE_INVALID: 422,
  VISIT_COMPLETION_METHOD_INVALID: 422,
  VISIT_LOCATION_REQUIRED: 422,
  VISIT_NOT_FOUND: 404,
  VISIT_PLAN_PRECONDITION_REQUIRED: 428,
  VISIT_PLAN_NOT_SCHEDULED: 409,
  VISIT_PLAN_REVISION_CONFLICT: 409,
  VISIT_IDEMPOTENCY_CONFLICT: 409,
  VISIT_LIMIT_EXHAUSTED: 409,
  VISIT_TEMPORARILY_UNAVAILABLE: 503,
  VISIT_INTERNAL_ERROR: 500,
};

export const SAVED_PLACE_VISIT_PROBLEM_RETRYABLE: Readonly<
  Record<SavedPlaceVisitProblemCode, boolean>
> = {
  VISIT_REQUEST_INVALID: false,
  VISIT_REQUEST_TOO_LARGE: false,
  VISIT_UNSUPPORTED_MEDIA_TYPE: false,
  VISIT_PLAN_DATE_INVALID: false,
  VISIT_COMPLETION_METHOD_INVALID: false,
  VISIT_LOCATION_REQUIRED: false,
  VISIT_NOT_FOUND: false,
  VISIT_PLAN_PRECONDITION_REQUIRED: false,
  VISIT_PLAN_NOT_SCHEDULED: false,
  VISIT_PLAN_REVISION_CONFLICT: false,
  VISIT_IDEMPOTENCY_CONFLICT: false,
  VISIT_LIMIT_EXHAUSTED: false,
  VISIT_TEMPORARILY_UNAVAILABLE: true,
  VISIT_INTERNAL_ERROR: false,
};

export const SAVED_PLACE_VISIT_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-visit";
export const SAVED_PLACE_VISIT_PROBLEM_TITLE =
  "Saved place visit request failed";

export interface SavedPlaceVisitProblem {
  readonly type: typeof SAVED_PLACE_VISIT_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_VISIT_PROBLEM_TITLE;
  readonly status: number;
  readonly code: SavedPlaceVisitProblemCode;
  readonly retryable: boolean;
}

export interface SavedPlaceVisitPlanEtag {
  readonly planId: string;
  readonly revision: number;
}

export type SavedPlaceVisitIfMatchRequirement =
  | "OPTIONAL"
  | "REQUIRED"
  | "FORBIDDEN";

export type SavedPlaceVisitMutationDigestInput =
  | Readonly<{
      action: "UPSERT_PLAN";
      ownerId: string;
      cardId: string;
      plannedForDate: string;
      ifMatch: SavedPlaceVisitPlanEtag | null;
    }>
  | Readonly<{
      action: "CANCEL_PLAN";
      ownerId: string;
      cardId: string;
      ifMatch: SavedPlaceVisitPlanEtag | null;
    }>
  | Readonly<{
      action: "MARK_VISITED";
      ownerId: string;
      cardId: string;
      completionMethod: "USER_CONFIRMED";
    }>;
