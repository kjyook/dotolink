package com.pinpop.savedplacecard.api.libraryux;

import java.time.Duration;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Operation;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Outcome;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Reason;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Always-present exact route shell; the existing Library auth filter owns authentication. */
@RestController
public final class RecentVisitsController {
    private final ObjectProvider<ReadRecentVisitsUseCase> useCases;
    private final SavedPlaceLibraryAvailability availability;
    private final SavedPlaceLibraryObservationSink observations;

    public RecentVisitsController(ObjectProvider<ReadRecentVisitsUseCase> useCases,
            SavedPlaceLibraryAvailability availability, SavedPlaceLibraryObservationSink observations) {
        this.useCases = useCases; this.availability = availability; this.observations = observations;
    }

    @GetMapping("/api/v2/saved-place-library/recent-visits")
    public ResponseEntity<byte[]> read(HttpServletRequest request, Authentication authentication) {
        long started = System.nanoTime();
        try {
            if (!SavedPlaceLibraryRequestDecoder.recentVisits(request)) {
                return failure(SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID, started);
            }
            var useCase = authentication != null
                    && authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal
                    && availability.recentVisitsAvailable() ? useCases.getIfAvailable() : null;
            if (useCase == null) return failure(
                    SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE, started);
            var principal = (SavedPlaceLibraryRequestPrincipal) authentication.getPrincipal();
            var header=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(java.util.Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));
            if(header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED)return failure(SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID,started);
            if(header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.UNSUPPORTED)return SavedPlaceLibraryHttpResponses.problem(SavedPlaceLibraryProblemCode.PLACE_CONTRACT_REQUIRED);
            var result = useCase.read(principal.userId(),header.negotiated()?header.wire():null);
            if (result instanceof ReadRecentVisitsUseCase.Result.Success success) {
                var response = SavedPlaceLibraryHttpResponses.recentVisits(success);
                observe(Outcome.SUCCESS, Reason.NONE, started, success.visits().size());
                return response;
            }
            var reason = ((ReadRecentVisitsUseCase.Result.Failure) result).reason();
            if(reason.name().startsWith("PLACE_"))return SavedPlaceLibraryHttpResponses.problem(SavedPlaceLibraryProblemCode.valueOf(reason.name()));
            return failure(reason == ReadRecentVisitsUseCase.Reason.TEMPORARILY_UNAVAILABLE
                    ? SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE
                    : SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_INTERNAL_ERROR, started);
        }
        catch (RuntimeException failure) {
            return failure(SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_INTERNAL_ERROR, started);
        }
    }

    private ResponseEntity<byte[]> failure(SavedPlaceLibraryProblemCode code, long started) {
        var response = SavedPlaceLibraryHttpResponses.problem(code);
        observe(Outcome.FAILURE, Reason.valueOf(code.name().substring("SAVED_PLACE_LIBRARY_".length())), started, null);
        return response;
    }
    private void observe(Outcome outcome, Reason reason, long started, Integer count) {
        try { observations.record(Operation.RECENT_VISITS, outcome, reason,
                Duration.ofNanos(Math.max(0, System.nanoTime() - started)), count); }
        catch (RuntimeException ignored) { /* Observations never change the owner-private response. */ }
    }
}
