package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase.Code;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.pinpop.placeresolution.application.port.in.PlaceAddressSearchUseCase;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;

/** One search, one dispatcher lane, one paid Kakao call. No source or model access. */
public final class PlaceAddressSearchService implements PlaceAddressSearchUseCase {
    private final BooleanSupplier enabled;
    private final ProviderConcurrencyCoordinator concurrency;
    private final KakaoLookupDispatcher dispatcher;
    public PlaceAddressSearchService(BooleanSupplier enabled, ProviderConcurrencyCoordinator concurrency,
            KakaoLookupDispatcher dispatcher) {
        this.enabled = enabled; this.concurrency = concurrency; this.dispatcher = dispatcher;
    }
    @Override public boolean available() { return enabled.getAsBoolean(); }
    @Override public Result search(Command command) {
        if (!available()) return new Rejected(Code.SEARCH_DISABLED);
        try {
            PlaceLookupContract.requireWellFormedUnicode(command.address(), "query");
            if (command.ownerId() == null || command.address().isBlank()
                    || PlaceLookupContract.utf8Length(command.address()) > 1024
                    || command.address().codePoints().anyMatch(Character::isISOControl))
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
            handle = dispatcher.submit(lease, 1, new PlaceLookupCommand(command.address(),
                    Duration.ofNanos(remaining), command.cancellation()::getAsBoolean,
                    providerDeadline, System::nanoTime, PlaceLookupCommand.Kind.ADDRESS), providerDeadline, command.cancellation()::getAsBoolean);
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
            if (!(result instanceof PlaceLookupResult.AddressDelivered addresses)) return new Rejected(Code.KAKAO_UNAVAILABLE);
            UUID searchId = UUID.randomUUID();
            var locations = new java.util.ArrayList<Location>();
            for (var location : addresses.locations()) locations.add(new Location(
                "as:" + searchId + ":" + locations.size(), location.address(), location.longitude(), location.latitude()));
            Response response = new Response("place-address-search.v1", searchId,
                    locations.isEmpty() ? "NO_LOCATION_FOUND" : "FOUND", locations);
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
}
