package com.pinpop.savedplacecourse.application.port.in;

public interface SavedPlaceCourseUseCase {
    default java.util.UUID dataEpoch(java.util.UUID owner){throw new PlaceAccessFailure(CourseResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    final class PlaceAccessFailure extends RuntimeException {private final CourseResult.Reason reason;public PlaceAccessFailure(CourseResult.Reason reason){super("course place authority unavailable");this.reason=reason;}public CourseResult.Reason reason(){return reason;}}
    CourseResult mutate(CourseCommands.Mutation command);
    default CourseResult mutateDay(CourseCommands.DayMutation command) { throw new UnsupportedOperationException("day itineraries unavailable"); }
    CourseResult query(CourseCommands.Query query);
}
