package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;

/** V3 public HTML acquisition. No provider ID is seeded and a failed second document is never retried. */
public final class NaverJointObservationAdapter implements DirectPlaceEvidencePort {
    private final NaverPublicHttpTransport transport;
    private final Clock clock;
    private final Function<TargetProfile,URI> search;
    private final Function<String,URI> mobile;
    public NaverJointObservationAdapter(NaverPublicHttpTransport transport, Clock clock) {
        this(transport, clock, target -> NaverDirectIdentity.searchUri(target.target()),
            id -> URI.create("https://m.place.naver.com/restaurant/" + id + "/home"));
    }
    // Package-private loopback injection only; runtime has no host/URL override.
    NaverJointObservationAdapter(NaverPublicHttpTransport transport, Clock clock, Function<TargetProfile,URI> search, Function<String,URI> mobile) {
        this.transport = Objects.requireNonNull(transport); this.clock = Objects.requireNonNull(clock);
        this.search = Objects.requireNonNull(search); this.mobile = Objects.requireNonNull(mobile);
    }
    @Override public List<NaverPlaceObservation> photos(NaverJointEvidence evidence,TargetProfile target){
        var result=new LinkedHashMap<String,NaverPlaceObservation>();
        for(var original:evidence.photoSources())if(original.usable())result.put(original.photoOrigin(),copyPhotos(original,original.pageDigest()));
        for(var raw:evidence.rawDocuments()){
            if(raw.html()==null)continue;
            boolean mobilePage=raw.sourceId().equals("naver-mobile");
            // Identity is checked again by the same strict primary-record decoder. No img/regex URL scan.
            try(var capture=NaverJointPlaceDecoder.readMinimal(raw.html(),target,mobilePage,evidence.selectedId(),
                    Set.of("name","address","photoCandidates"),raw.observedAt(),URI.create(raw.origin()),NaverMinimalState.read(raw.html(),mobilePage))){
                var previous=result.put(raw.origin(),copyPhotos(capture.photos(),raw.pageDigest()));if(previous!=null)previous.close();
            }catch(RuntimeException unsupported){/* Unsupported or contradictory identity never broadens photo ownership. */}
        }
        return List.copyOf(result.values());
    }
    private static NaverPlaceObservation copyPhotos(NaverPlaceObservation value,String digest){
        return new NaverPlaceObservation(value.layout(),value.parseStatus(),value.failure(),value.unverifiedFields(),value.fields(),value.menuApplicability(),
            value.keywords(),value.photos(),value.observedVariantGroups(),value.observedAt(),digest,value.photoOrigin());
    }
    @Override public NaverJointEvidence collect(TargetProfile target,Set<String> allowed,Duration remaining,
            NeutralEnrichmentCallAccess.Reservation reservation,NaverParserVersion version){
        if(version.minimal())return new NaverMinimalObservationAdapter(transport,clock,search,mobile,version.reviewSummaries()).collect(target,allowed,remaining,reservation);
        if(version!=NaverParserVersion.V3)throw new IllegalArgumentException("unsupported direct evidence parser");
        return collect(target,allowed,remaining,reservation);
    }
    @Override public NaverJointEvidence collect(TargetProfile target, Set<String> allowed, Duration remaining,
            NeutralEnrichmentCallAccess.Reservation reservation) {
        long start = System.nanoTime(); var budget = new NaverPublicHttpTransport.Budget(remaining,reservation.splitPermitBudget());
        NaverJointPlaceDecoder.Capture first = null, second = null; Failure failure = Failure.NONE, mobileFailure = Failure.NONE;
        Outcome outcome = Outcome.SUCCEEDED;
        try {
            try (var response = transport.fetchSearch(search.apply(target), budget, reservation::beforeDispatch)) {
                reservation.beforeDispatch();
                first = NaverJointPlaceDecoder.read(response.html(), target, false, null, allowed, now(),
                    response.page());
            }
            try (var response = transport.fetchMobile(mobile.apply(first.selectedId()), first.selectedId(), budget, reservation::beforeDispatch)) {
                reservation.beforeDispatch();
                second = NaverJointPlaceDecoder.read(response.html(), target, true, first.selectedId(), allowed, now(),
                    response.page());
            } catch (NaverPublicHttpTransport.Failure failed) { permitFailure(reservation,failed);
                mobileFailure = failure(failed); outcome = reservation.splitPermitBudget()&&failed.uncertain()?Outcome.UNKNOWN:outcome(failed);
            } catch (NaverJointPlaceDecoder.Blocked blocked) { mobileFailure = Failure.ACCESS_BLOCKED; outcome = Outcome.POLICY_REJECTED; }
            catch (NaverJointPlaceDecoder.Unverified rejected) { mobileFailure = Failure.IDENTITY_UNVERIFIED; outcome = Outcome.INVALID_OUTPUT; }
            catch (IllegalArgumentException invalid) { mobileFailure = Failure.INVALID_RESPONSE; outcome = Outcome.INVALID_OUTPUT; }
            var documents = new ArrayList<NaverJointEvidence.Document>();
            if (second != null) documents.add(second.document()); documents.add(first.document());
            // Clone delivery-owned captures before finally closes them. Preserve each page's provenance.
            var photos = new ArrayList<NaverPlaceObservation>();
            if (second != null) photos.add(copyPhotos(second.photos()));
            photos.add(copyPhotos(first.photos()));
            var result = new NaverJointEvidence(first.selectedId(), documents, photos, Failure.NONE, mobileFailure);
            reservation.complete(observation(outcome, start, budget,reservation.splitPermitBudget())); return result;
        } catch (NaverPublicHttpTransport.Failure failed) { permitFailure(reservation,failed); failure = failure(failed); outcome = reservation.splitPermitBudget()&&failed.uncertain()?Outcome.UNKNOWN:outcome(failed); }
        catch (NaverJointPlaceDecoder.Blocked blocked) { failure = Failure.ACCESS_BLOCKED; outcome = Outcome.POLICY_REJECTED; }
        catch (NaverJointPlaceDecoder.Unverified rejected) { failure = Failure.IDENTITY_UNVERIFIED; outcome = Outcome.INVALID_OUTPUT; }
        catch (IllegalArgumentException invalid) { failure = Failure.INVALID_RESPONSE; outcome = Outcome.INVALID_OUTPUT; }
        finally { if (first != null) first.close(); if (second != null) second.close(); }
        reservation.complete(observation(outcome, start, budget,reservation.splitPermitBudget()));
        return new NaverJointEvidence(null, List.of(), NaverPlaceObservation.empty(failure, now()), failure, mobileFailure);
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.SECONDS); }
    private static NaverPlaceObservation copyPhotos(NaverPlaceObservation source) {
        return new NaverPlaceObservation(source.layout(), source.parseStatus(), source.failure(), source.unverifiedFields(), source.fields(),
            source.menuApplicability(), source.keywords(), source.photos(), source.observedVariantGroups(), source.observedAt(),
            source.pageDigest(), source.photoOrigin());
    }
    private static NeutralEnrichmentCallAccess.Observation observation(Outcome outcome, long start, NaverPublicHttpTransport.Budget budget,boolean split) {
        return new NeutralEnrichmentCallAccess.Observation(outcome, Math.min(240000, Duration.ofNanos(System.nanoTime() - start).toMillis()),
            outcome==Outcome.UNKNOWN?null:budget.gets() == 0 ? (split?null:Integer.valueOf(0)) : Integer.valueOf(1), null, null, null, null, null, budget.gets(), budget.wire(), budget.decoded());
    }
    private static Failure failure(NaverPublicHttpTransport.Failure failure) {
        return switch (failure.reason()) {
            case BLOCKED -> Failure.ACCESS_BLOCKED;
            case CONTENT_TYPE, ENCODING, INPUT_LIMIT, INVALID_UTF8, INVALID_TARGET -> Failure.INVALID_RESPONSE;
            default -> Failure.UNAVAILABLE;
        };
    }
    private static void permitFailure(NeutralEnrichmentCallAccess.Reservation reservation,NaverPublicHttpTransport.Failure failed){
        if(reservation.splitPermitBudget()&&failed.reason()==NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT)reservation.permitWaitTimedOut();
    }
    private static Outcome outcome(NaverPublicHttpTransport.Failure failure) {
        return switch (failure.reason()) {
            case BLOCKED -> Outcome.POLICY_REJECTED;
            case TIMEOUT -> Outcome.TIMED_OUT;
            case INPUT_LIMIT -> Outcome.RESPONSE_TOO_LARGE;
            case CONTENT_TYPE, ENCODING, INVALID_UTF8, INVALID_TARGET -> Outcome.INVALID_OUTPUT;
            default -> Outcome.TRANSPORT_FAILED;
        };
    }
}
