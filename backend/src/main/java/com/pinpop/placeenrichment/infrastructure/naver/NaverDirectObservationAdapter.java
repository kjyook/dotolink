package com.pinpop.placeenrichment.infrastructure.naver;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import com.pinpop.placeenrichment.application.port.out.DirectPlaceObservationPort;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

public final class NaverDirectObservationAdapter implements DirectPlaceObservationPort {
    private final NaverPublicHttpTransport transport;
    private final NaverPublicPlaceParser parser;
    private final Clock clock;
    public NaverDirectObservationAdapter(NaverPublicHttpTransport transport, NaverPublicPlaceParser parser, Clock clock) {
        this.transport = Objects.requireNonNull(transport); this.parser = Objects.requireNonNull(parser); this.clock = Objects.requireNonNull(clock);
    }
    @Override public NaverPlaceObservation observe(TargetProfile target, java.util.Set<String> allowedFields, Duration remaining, NeutralEnrichmentCallAccess.Reservation reservation) {
        return observe(target, allowedFields, remaining, reservation, NaverParserVersion.V1);
    }
    @Override public NaverPlaceObservation observe(TargetProfile target, java.util.Set<String> allowedFields, Duration remaining,
            NeutralEnrichmentCallAccess.Reservation reservation, NaverParserVersion version) {
        Objects.requireNonNull(version);
        long started = System.nanoTime();
        try (var response = reservation.splitPermitBudget()
                ?transport.fetchSearch(NaverDirectIdentity.searchUri(target.target()),new NaverPublicHttpTransport.Budget(remaining,true),reservation::beforeDispatch)
                :transport.fetch(NaverDirectIdentity.searchUri(target.target()),remaining,reservation::beforeDispatch)) {
            reservation.beforeDispatch();
            var observed = parser.parse(response.html(), target, clock.instant().truncatedTo(ChronoUnit.SECONDS), response.page(), allowedFields, version);
            reservation.complete(new NeutralEnrichmentCallAccess.Observation(observed.usable() ? Outcome.SUCCEEDED : observed.failure() == NaverPlaceObservation.Failure.ACCESS_BLOCKED ? Outcome.POLICY_REJECTED : Outcome.INVALID_OUTPUT,
                elapsed(started), 1, null, null, null, null, null, response.physicalGets(), response.wireBytes(), response.decodedBytes()));
            return observed;
        } catch (NaverPublicHttpTransport.Failure failure) {
            if(reservation.splitPermitBudget()&&failure.reason()==NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT)reservation.permitWaitTimedOut();
            Outcome outcome = reservation.splitPermitBudget()&&failure.uncertain()?Outcome.UNKNOWN:switch (failure.reason()) {
                case BLOCKED -> Outcome.POLICY_REJECTED;
                case TIMEOUT -> Outcome.TIMED_OUT;
                case CONTENT_TYPE, ENCODING, INVALID_UTF8, INVALID_TARGET -> Outcome.INVALID_OUTPUT;
                case INPUT_LIMIT -> Outcome.RESPONSE_TOO_LARGE;
                default -> Outcome.TRANSPORT_FAILED;
            };
            reservation.complete(new NeutralEnrichmentCallAccess.Observation(outcome, elapsed(started), null, null, null, null, null, null, failure.physicalGets(), 0, 0));
            return NaverPlaceObservation.empty(switch (failure.reason()) {
                case BLOCKED -> NaverPlaceObservation.Failure.ACCESS_BLOCKED;
                case CONTENT_TYPE, ENCODING, INPUT_LIMIT, INVALID_UTF8, INVALID_TARGET -> NaverPlaceObservation.Failure.INVALID_RESPONSE;
                default -> NaverPlaceObservation.Failure.UNAVAILABLE;
            }, clock.instant().truncatedTo(ChronoUnit.SECONDS));
        }
    }
    private static long elapsed(long started) { return Math.min(240000, Duration.ofNanos(System.nanoTime() - started).toMillis()); }
}
