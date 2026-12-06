package com.pinpop.savedplacecourse.api;

import java.util.Objects;
import java.util.function.Function;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Authenticated route shell remains present when the feature is disabled. */
@RestController
public final class SavedPlaceCourseController {
    private final ObjectProvider<SavedPlaceCourseUseCase> useCases;
    private final SavedPlaceCourseAvailability availability;
    private final SavedPlaceCourseOwnerFenceHttpWriter ownerFence;
    private final SavedPlaceCourseObservationSink observations;
    public SavedPlaceCourseController(ObjectProvider<SavedPlaceCourseUseCase> useCases,
            SavedPlaceCourseAvailability availability, SavedPlaceCourseOwnerFenceHttpWriter ownerFence,
            SavedPlaceCourseObservationSink observations) {
        this.useCases=Objects.requireNonNull(useCases); this.availability=Objects.requireNonNull(availability);
        this.ownerFence=Objects.requireNonNull(ownerFence); this.observations=Objects.requireNonNull(observations);
    }
    @PostMapping("/api/v1/day-itineraries")
    public ResponseEntity<byte[]> createDay(HttpServletRequest r,HttpServletResponse s,Authentication a) { return writeDay(r,s,a,CourseCommands.Action.CREATE_DAY_ITINERARY,null); }
    @PutMapping("/api/v1/day-itineraries/{scheduleId}")
    public ResponseEntity<byte[]> updateDay(@PathVariable String scheduleId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return writeDay(r,s,a,CourseCommands.Action.UPDATE_DAY_ITINERARY,scheduleId); }
    private ResponseEntity<byte[]> writeDay(HttpServletRequest request,HttpServletResponse response,Authentication auth,CourseCommands.Action action,String id) {
        return run(request,response,auth,SavedPlaceCourseObservationSink.Operation.valueOf(action.name()),principal -> {
            var useCase = available();
            if (useCase == null || action == CourseCommands.Action.CREATE_DAY_ITINERARY && !availability.dayCreationEnabled())
                return new CourseResult.Rejected(CourseResult.Reason.TEMPORARILY_UNAVAILABLE);
            String contract = CourseRequestDecoder.placeContract(request);
            if (!"neutral-v2".equals(contract)) return new CourseResult.Rejected(CourseResult.Reason.PLACE_CONTRACT_REQUIRED);
            return useCase.mutateDay(CourseRequestDecoder.dayMutation(request,action,id,principal.ownerId(),useCase.dataEpoch(principal.ownerId()),contract));
        });
    }
    @GetMapping("/api/v1/saved-place-courses")
    public ResponseEntity<byte[]> courses(HttpServletRequest r,HttpServletResponse s,Authentication a) { return read(r,s,a,CourseCommands.QueryKind.COURSES,null,SavedPlaceCourseObservationSink.Operation.LIST_COURSES); }
    @PostMapping("/api/v1/saved-place-courses")
    public ResponseEntity<byte[]> createCourse(HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.CREATE_COURSE,null); }
    @GetMapping("/api/v1/saved-place-courses/{courseId}")
    public ResponseEntity<byte[]> course(@PathVariable String courseId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return read(r,s,a,CourseCommands.QueryKind.COURSE,courseId,SavedPlaceCourseObservationSink.Operation.GET_COURSE); }
    @PutMapping("/api/v1/saved-place-courses/{courseId}")
    public ResponseEntity<byte[]> updateCourse(@PathVariable String courseId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.UPDATE_COURSE,courseId); }
    @DeleteMapping("/api/v1/saved-place-courses/{courseId}")
    public ResponseEntity<byte[]> deleteCourse(@PathVariable String courseId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.DELETE_COURSE,courseId); }
    @GetMapping("/api/v1/saved-place-schedules/calendar")
    public ResponseEntity<byte[]> calendar(HttpServletRequest r,HttpServletResponse s,Authentication a) { return read(r,s,a,CourseCommands.QueryKind.CALENDAR,null,SavedPlaceCourseObservationSink.Operation.CALENDAR); }
    @GetMapping("/api/v1/saved-place-schedules")
    public ResponseEntity<byte[]> schedules(HttpServletRequest r,HttpServletResponse s,Authentication a) { return read(r,s,a,CourseCommands.QueryKind.SCHEDULES,null,SavedPlaceCourseObservationSink.Operation.LIST_SCHEDULES); }
    @PostMapping("/api/v1/saved-place-schedules")
    public ResponseEntity<byte[]> createSchedule(HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.CREATE_SCHEDULE,null); }
    @GetMapping("/api/v1/saved-place-schedules/{scheduleId}")
    public ResponseEntity<byte[]> schedule(@PathVariable String scheduleId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return read(r,s,a,CourseCommands.QueryKind.SCHEDULE,scheduleId,SavedPlaceCourseObservationSink.Operation.GET_SCHEDULE); }
    @PutMapping("/api/v1/saved-place-schedules/{scheduleId}")
    public ResponseEntity<byte[]> updateSchedule(@PathVariable String scheduleId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.UPDATE_SCHEDULE,scheduleId); }
    @DeleteMapping("/api/v1/saved-place-schedules/{scheduleId}")
    public ResponseEntity<byte[]> deleteSchedule(@PathVariable String scheduleId,HttpServletRequest r,HttpServletResponse s,Authentication a) { return write(r,s,a,CourseCommands.Action.DELETE_SCHEDULE,scheduleId); }
    private ResponseEntity<byte[]> write(HttpServletRequest request,HttpServletResponse response,Authentication auth,CourseCommands.Action action,String id) {
        return run(request,response,auth,SavedPlaceCourseObservationSink.Operation.valueOf(action.name()),principal -> {
            String contract=CourseRequestDecoder.placeContract(request);boolean neutral=contract!=null;var useCase=available();
            if(useCase==null)return new CourseResult.Rejected(CourseResult.Reason.TEMPORARILY_UNAVAILABLE);
            var command=CourseRequestDecoder.mutation(request,action,id,principal.ownerId(),neutral&&useCase!=null?useCase.dataEpoch(principal.ownerId()):null,contract);
            return useCase==null ? new CourseResult.Rejected(CourseResult.Reason.TEMPORARILY_UNAVAILABLE) : useCase.mutate(command);
        });
    }
    private ResponseEntity<byte[]> read(HttpServletRequest request,HttpServletResponse response,Authentication auth,CourseCommands.QueryKind kind,String id,SavedPlaceCourseObservationSink.Operation operation) {
        return run(request,response,auth,operation,principal -> {
            String contract=CourseRequestDecoder.placeContract(request);boolean neutral=contract!=null;var useCase=available();
            if(useCase==null)return new CourseResult.Rejected(CourseResult.Reason.TEMPORARILY_UNAVAILABLE);
            boolean day = kind == CourseCommands.QueryKind.SCHEDULE && "projection=day-itinerary-v1".equals(request.getQueryString());
            if (day && !"neutral-v2".equals(contract)) return new CourseResult.Rejected(CourseResult.Reason.PLACE_CONTRACT_REQUIRED);
            var query=CourseRequestDecoder.query(request,day?CourseCommands.QueryKind.DAY_SCHEDULE:kind,id,principal.ownerId(),neutral&&useCase!=null?useCase.dataEpoch(principal.ownerId()):null,contract);
            return useCase==null ? new CourseResult.Rejected(CourseResult.Reason.TEMPORARILY_UNAVAILABLE) : useCase.query(query);
        });
    }
    private SavedPlaceCourseUseCase available() { return availability.available() ? useCases.getIfUnique() : null; }
    private ResponseEntity<byte[]> run(HttpServletRequest request,HttpServletResponse response,Authentication auth,
            SavedPlaceCourseObservationSink.Operation operation,Function<SavedPlaceCoursePrincipal,CourseResult> call) {
        long started=System.nanoTime(); String reason="NONE";
        try {
            if (!availability.enabled()) { reason="COURSE_TEMPORARILY_UNAVAILABLE"; return CourseHttpResponses.problem(CourseProblemCode.COURSE_TEMPORARILY_UNAVAILABLE); }
            if (auth==null || !(auth.getPrincipal() instanceof SavedPlaceCoursePrincipal principal)) {
                reason="COURSE_TEMPORARILY_UNAVAILABLE"; return CourseHttpResponses.problem(CourseProblemCode.COURSE_TEMPORARILY_UNAVAILABLE);
            }
            CourseResult result=call.apply(principal);
            if (result instanceof CourseResult.Rejected rejected) {
                if (rejected.reason()==CourseResult.Reason.OWNER_UNAVAILABLE) {
                    reason="AUTH_ACCOUNT_DISABLED"; ownerFence.write(request,response,principal); return null;
                }
                CourseProblemCode code=CourseProblemCode.from(rejected.reason()); reason=code.name(); return CourseHttpResponses.problem(code);
            }
            var encoded=CourseHttpResponses.success(result,principal.ownerId());
            if (encoded.getStatusCode().isError()) reason="COURSE_INTERNAL_ERROR";
            return encoded;
        } catch(SavedPlaceCourseUseCase.PlaceAccessFailure rejected){var code=CourseProblemCode.from(rejected.reason());reason=code.name();return CourseHttpResponses.problem(code);
        } catch (CourseRequestDecoder.Rejected rejected) {
            reason=rejected.code.name(); return CourseHttpResponses.problem(rejected.code);
        } catch (RuntimeException | java.io.IOException failure) {
            reason="COURSE_INTERNAL_ERROR"; return CourseHttpResponses.problem(CourseProblemCode.COURSE_INTERNAL_ERROR);
        } finally {
            try { observations.record(operation,reason,Math.min(java.util.concurrent.TimeUnit.SECONDS.toNanos(60),Math.max(0,System.nanoTime()-started))); }
            catch (RuntimeException ignored) { /* Observation cannot change a terminal response. */ }
        }
    }
}
