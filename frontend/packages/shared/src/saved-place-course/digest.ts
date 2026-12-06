import type { SavedPlaceCourseMutationAction, SavedPlaceCourseMutationMetadata } from "./types";
import { parseSavedPlaceCourseWriteRequest, parseSavedPlaceScheduleCreateRequest, parseSavedPlaceScheduleUpdateRequest, buildSavedPlaceCourseMutationHeaders } from "./requests";
import { fail, key, literal, utf8, uuid } from "./validation";

export type SavedPlaceCourseDigestInput = {
  readonly ownerId: string; readonly action: SavedPlaceCourseMutationAction;
  readonly targetId: string | null; readonly metadata: SavedPlaceCourseMutationMetadata;
  readonly body: unknown;
};
export const savedPlaceCourseMutationDigestBytes = (input: SavedPlaceCourseDigestInput): Uint8Array => {
  const ownerId = uuid(input.ownerId);
  buildSavedPlaceCourseMutationHeaders(input.action, input.metadata);
  const targetId = input.action === "CREATE_COURSE" ? literal(input.targetId, null) : uuid(input.targetId);
  let expectedRevision = input.metadata.expectedRevision;
  let payload: unknown;
  switch (input.action) {
    case "CREATE_COURSE": case "UPDATE_COURSE": {
      const body = parseSavedPlaceCourseWriteRequest(input.body);
      payload = [body.name, body.cardIds]; break;
    }
    case "CREATE_SCHEDULE": {
      const body = parseSavedPlaceScheduleCreateRequest(input.body);
      literal(targetId, body.courseId);
      expectedRevision = body.expectedCourseRevision;
      payload = [body.courseId, body.expectedCourseRevision, body.plannedForDate, body.startTime]; break;
    }
    case "UPDATE_SCHEDULE": {
      const body = parseSavedPlaceScheduleUpdateRequest(input.body);
      payload = [body.plannedForDate, body.startTime]; break;
    }
    case "DELETE_COURSE": case "DELETE_SCHEDULE":
      literal(input.body, null); payload = []; break;
    default: return fail("Unknown mutation action");
  }
  return utf8(JSON.stringify([
    "pinpop-course-request.v1", ownerId, input.action, targetId,
    expectedRevision, input.metadata.expectedLinkedScheduleCount, payload,
  ]));
};
export const savedPlaceCourseKeyDigestBytes = (canonicalKey: string): Uint8Array => utf8("pinpop-course-key.v1\n" + key(canonicalKey));
export const savedPlaceCourseCursorBindingBytes = (ownerId: string): Uint8Array => utf8("pinpop-course-cursor.v1\n" + uuid(ownerId));
