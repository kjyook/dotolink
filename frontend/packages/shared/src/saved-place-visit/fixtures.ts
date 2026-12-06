export const SAVED_PLACE_VISIT_CANONICAL_FIXTURES = {
  planRequest: '{"plannedForDate":"2026-09-05"}',
  recordRequest: '{"completionMethod":"USER_CONFIRMED"}',
  putPlanResponse:
    '{"schemaVersion":"pinpop-saved-place-visit-plan.v1","plan":{"planId":"20000000-0000-4000-8000-000000000190","status":"SCHEDULED","plannedForDate":"2026-09-05","revision":3}}',
  deletePlanResponse:
    '{"schemaVersion":"pinpop-saved-place-visit-plan.v1","plan":{"planId":"20000000-0000-4000-8000-000000000190","status":"CANCELLED","plannedForDate":"2026-09-05","revision":4}}',
  recordResponse:
    '{"schemaVersion":"pinpop-saved-place-visit-record.v1","visit":{"visitId":"30000000-0000-4000-8000-000000000190","visitCount":2,"lastVisitedAt":"2026-09-05T06:30:43.123456Z","executionStatus":"VISITED","completedPlanRevision":4}}',
  recordResponseWithoutPlan:
    '{"schemaVersion":"pinpop-saved-place-visit-record.v1","visit":{"visitId":"30000000-0000-4000-8000-000000000190","visitCount":1,"lastVisitedAt":"2026-09-05T06:30:43.123456Z","executionStatus":"VISITED","completedPlanRevision":null}}',
  pendingState:
    '{"schemaVersion":"pinpop-saved-place-visit-state.v1","executionStatus":"PENDING","visitCount":0,"lastVisitedAt":null,"nextPlannedForDate":null,"activePlan":null}',
  visitedStateWithFuturePlan:
    '{"schemaVersion":"pinpop-saved-place-visit-state.v1","executionStatus":"VISITED","visitCount":2,"lastVisitedAt":"2026-09-05T06:30:43.123456Z","nextPlannedForDate":"2026-10-01","activePlan":{"planId":"20000000-0000-4000-8000-000000000190","status":"SCHEDULED","plannedForDate":"2026-10-01","revision":3}}',
  thisWeekState:
    '{"schemaVersion":"pinpop-saved-place-visit-state.v1","executionStatus":"THIS_WEEK","visitCount":0,"lastVisitedAt":null,"nextPlannedForDate":"2026-09-05","activePlan":{"planId":"20000000-0000-4000-8000-000000000190","status":"SCHEDULED","plannedForDate":"2026-09-05","revision":3}}',
  invalidRequestProblem:
    '{"type":"https://pinpop.example/problems/saved-place-visit","title":"Saved place visit request failed","status":400,"code":"VISIT_REQUEST_INVALID","retryable":false}',
  unavailableProblem:
    '{"type":"https://pinpop.example/problems/saved-place-visit","title":"Saved place visit request failed","status":503,"code":"VISIT_TEMPORARILY_UNAVAILABLE","retryable":true}',
} as const;

export const SAVED_PLACE_VISIT_HOSTILE_FIXTURES = {
  escapedDuplicatePlanRequest:
    '{"\\u0070lannedForDate":"2026-09-05","plannedForDate":"2026-09-06"}',
  trailingDocumentPlanRequest:
    '{"plannedForDate":"2026-09-05"}{}',
  reorderedPlanResponse:
    '{"plan":{"planId":"20000000-0000-4000-8000-000000000190","status":"SCHEDULED","plannedForDate":"2026-09-05","revision":3},"schemaVersion":"pinpop-saved-place-visit-plan.v1"}',
  whitespacePlanResponse:
    '{ "schemaVersion":"pinpop-saved-place-visit-plan.v1","plan":{"planId":"20000000-0000-4000-8000-000000000190","status":"SCHEDULED","plannedForDate":"2026-09-05","revision":3}}',
  escapedPlanResponse:
    '{"schemaVersion":"pinpop-saved-place-visit-plan.v1","plan":{"planId":"20000000-0000-4000-8000-000000000190","status":"\\u0053CHEDULED","plannedForDate":"2026-09-05","revision":3}}',
  exponentRecordResponse:
    '{"schemaVersion":"pinpop-saved-place-visit-record.v1","visit":{"visitId":"30000000-0000-4000-8000-000000000190","visitCount":2e0,"lastVisitedAt":"2026-09-05T06:30:43.123456Z","executionStatus":"VISITED","completedPlanRevision":4}}',
  negativeZeroState:
    '{"schemaVersion":"pinpop-saved-place-visit-state.v1","executionStatus":"PENDING","visitCount":-0,"lastVisitedAt":null,"nextPlannedForDate":null,"activePlan":null}',
} as const;
