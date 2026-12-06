package com.pinpop.placeresolution.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase;
import com.pinpop.placeresolution.application.port.out.lookup.ObservationRetentionPolicy;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.proof.ManualPlaceSearchProofService;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;

/** One search, one dispatcher lane, one paid Kakao call. No source or model access. */
public final class ManualPlaceSearchService implements ManualPlaceSearchUseCase {
    private final BooleanSupplier enabled;
    private final ProviderConcurrencyCoordinator concurrency;
    private final KakaoLookupDispatcher dispatcher;
    private final ManualPlaceSearchProofService proofs;
    private final Clock clock;
    public ManualPlaceSearchService(BooleanSupplier enabled, ProviderConcurrencyCoordinator concurrency,
            KakaoLookupDispatcher dispatcher, ManualPlaceSearchProofService proofs, Clock clock) {
        this.enabled = enabled; this.concurrency = concurrency; this.dispatcher = dispatcher;
        this.proofs = proofs; this.clock = clock;
    }
    @Override public boolean available() { return enabled.getAsBoolean() && proofs.available(); }
    @Override public Result search(Command command) {
        if (!available()) return new Rejected(Code.SEARCH_DISABLED);
        try {
            PlaceLookupContract.requireWellFormedUnicode(command.query(), "query");
            if (command.ownerId() == null || command.query().isBlank()
                    || PlaceLookupContract.utf8Length(command.query()) > 512
                    || command.query().codePoints().anyMatch(Character::isISOControl))
                return new Rejected(Code.INVALID_INPUT);
        } catch (RuntimeException invalid) { return new Rejected(Code.INVALID_INPUT); }
        AdmissionResult admission = concurrency.acquireRequest(new RequestAdmissionCommand(
                ProviderRoute.MANUAL_PLACE_SEARCH, command.deadlineNanos(), command.cancellation()::getAsBoolean));
        if (!(admission instanceof AdmissionResult.Granted granted))
            return new Rejected(Code.KAKAO_TIMED_OUT);
        AdmissionLease lease = granted.lease();
        KakaoLookupDispatcher.LookupHandle handle = null;
        try {
            long providerDeadline = command.deadlineNanos() - 250_000_000L;
            long remaining = providerDeadline - System.nanoTime();
            if (remaining <= 0) return new Rejected(Code.KAKAO_TIMED_OUT);
            handle = dispatcher.submit(lease, 1, new PlaceLookupCommand(command.query(),
                    Duration.ofNanos(remaining), command.cancellation()::getAsBoolean,
                    providerDeadline, System::nanoTime), providerDeadline, command.cancellation()::getAsBoolean);
            PlaceLookupResult result = handle.future().get(
                    Math.max(1, providerDeadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (command.cancellation().getAsBoolean() || System.nanoTime() >= command.deadlineNanos())
                return new Rejected(Code.KAKAO_TIMED_OUT);
            if (result instanceof PlaceLookupResult.QueryRejected) return new Rejected(Code.INVALID_INPUT);
            if (result instanceof PlaceLookupResult.Failed failed) return new Rejected(switch (failed.failure().reason()) {
                case CANCELLED, TIMED_OUT -> Code.KAKAO_TIMED_OUT;
                case RATE_LIMITED -> Code.KAKAO_RATE_LIMITED;
                case TRANSPORT_FAILED, PROTOCOL_ERROR -> Code.KAKAO_UNAVAILABLE;
            });
            UUID searchId = UUID.randomUUID();
            List<Candidate> candidates = ((PlaceLookupResult.Delivered) result).delivery()
                    .select(observation -> ObservationRetentionPolicy.Decision.RETAIN).retained()
                    .stream().map(o -> new Candidate("ms:" + searchId + ":kakao:" + o.providerPlaceId(),
                            o.providerCode(), o.providerPlaceId(), o.placeName(), o.categoryName(),
                            o.categoryGroupCode(), o.categoryGroupName(), o.phone(), o.addressName(),
                            o.roadAddressName(), o.longitude(), o.latitude(), o.placeUrl().toString(),
                            o.providerRank(), "NOT_CONSTRAINED")).toList();
            if (candidates.isEmpty()) return new Response("place-manual-search.v1", searchId,
                    "NO_CANDIDATE_FOUND", List.of(), null, null);
            for (Candidate candidate : candidates) requireSavable(candidate);
            long observedAt = clock.instant().getEpochSecond();
            var issued = proofs.issue(command.ownerId(), command.normalizedUrl(), searchId, observedAt, candidates);
            Response response = new Response("place-manual-search.v1", searchId, "FOUND",
                    candidates, issued.token(), Instant.ofEpochSecond(issued.expiresAt()));
            RecoveryJson.encode(response, 65536);
            if (System.nanoTime() >= command.deadlineNanos()) return new Rejected(Code.KAKAO_TIMED_OUT);
            return response;
        } catch (RecoveryJson.TooLarge overflow) {
            return new Rejected(Code.SEARCH_RESULT_TOO_LARGE);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt(); return new Rejected(Code.KAKAO_TIMED_OUT);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.CancellationException timeout) {
            return new Rejected(Code.KAKAO_TIMED_OUT);
        } catch (RuntimeException | java.util.concurrent.ExecutionException failure) {
            return new Rejected(Code.KAKAO_UNAVAILABLE);
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                if (handle != null && !handle.future().isDone()) {
                    handle.cancel();
                    try { handle.completionStage().get(250, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException cancelled) { interrupted = true; handle.completionStage().whenComplete((ignored, failure) -> dispatcher.completeRequest(lease)); }
                    catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException pending) {
                        // The bounded dispatcher owns the eventual completion; release its accounting there.
                        handle.completionStage().whenComplete((ignored, failure) -> dispatcher.completeRequest(lease));
                    }
                }
                if (handle == null || handle.future().isDone()) dispatcher.completeRequest(lease);
            } finally { lease.close(); if (interrupted) Thread.currentThread().interrupt(); }
        }
    }
    private static void requireSavable(Candidate candidate) {
        // Preserve the saved-card contract before presenting a selectable provider result.
        bounded(candidate.placeName(), 1024); bounded(candidate.categoryName(), 1024);
        bounded(candidate.categoryGroupCode(), 64); bounded(candidate.categoryGroupName(), 256);
        bounded(candidate.phone(), 256); bounded(candidate.addressName(), 1024);
        bounded(candidate.roadAddressName(), 1024); bounded(candidate.placeUrl(), 256);
        candidate.longitude().setScale(15, java.math.RoundingMode.UNNECESSARY);
        candidate.latitude().setScale(15, java.math.RoundingMode.UNNECESSARY);
    }
    private static void bounded(String value, int cap) {
        if (value == null) return;
        if (PlaceLookupContract.utf8Length(value) > cap) throw new RecoveryJson.TooLarge();
        if (value.isBlank() || value.indexOf('\u0000') >= 0) throw new IllegalArgumentException();
    }

}
