package com.pinpop.community.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPlaceImageUseCase;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GatedCommunityUseCaseTest {
    @Test void closedGateAnswersUnavailableWithoutCallingTheServiceOrDatabase() {
        var calls = new AtomicInteger();
        var registry = new SimpleMeterRegistry();
        var gated = new GatedCommunityUseCase(posts(calls), images(calls), null, CommunityGate.closed()::state, registry);
        assertThatThrownBy(() -> gated.feed(UUID.randomUUID(), null, null))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.COMMUNITY_UNAVAILABLE));
        assertThatThrownBy(() -> gated.image(UUID.randomUUID(), UUID.randomUUID(), 0, 0))
            .isInstanceOf(CommunityFailure.class);
        assertThat(calls).hasValue(0);
        assertThat(CommunityGate.closed().getAsBoolean()).isFalse();
    }

    @Test void metricsCarryOnlyClosedOperationAndOutcomeTags() {
        var registry = new SimpleMeterRegistry();
        var gated = new GatedCommunityUseCase(posts(new AtomicInteger()), images(new AtomicInteger()), null, () -> CommunityGate.State.OPEN, registry);
        gated.feed(UUID.randomUUID(), null, null);
        assertThatThrownBy(() -> gated.detail(UUID.randomUUID(), UUID.randomUUID())).isInstanceOf(CommunityFailure.class);
        var meters = registry.getMeters();
        assertThat(meters).isNotEmpty();
        for (var meter : meters) {
            assertThat(meter.getId().getName()).isEqualTo("pinpop.community.operation");
            assertThat(meter.getId().getTags().stream().map(tag -> tag.getKey()).collect(Collectors.toSet())).isEqualTo(Set.of("operation", "outcome"));
            for (var tag : meter.getId().getTags()) assertThat(tag.getValue()).matches("[a-z_]{1,40}");
        }
        assertThat(registry.find("pinpop.community.operation").tag("outcome", "post_not_found").timer()).isNotNull();
    }

    @Test void onlyAClosedGateAnswersCommunityUnavailable() {
        var calls = new AtomicInteger();
        var registry = new SimpleMeterRegistry();
        var unknown = new GatedCommunityUseCase(posts(calls), images(calls), null, () -> CommunityGate.State.UNKNOWN, registry);
        assertThatThrownBy(unknown::requireAvailable)
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE));
        assertThatThrownBy(() -> unknown.feed(UUID.randomUUID(), null, null))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE));
        assertThat(calls).hasValue(0);
        // Behind an open gate an unexpected failure is retryable, never "closed", and is tagged temporarily_unavailable.
        var open = new GatedCommunityUseCase(failingPosts(), images(calls), null, () -> CommunityGate.State.OPEN, registry);
        assertThatThrownBy(() -> open.feed(UUID.randomUUID(), null, null))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> {
                assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
                assertThat(f.code().status()).isEqualTo(503);
                assertThat(f.code().retryable()).isTrue();
            });
        assertThat(registry.find("pinpop.community.operation").tag("operation", "feed").tag("outcome", "temporarily_unavailable").timer().count()).isEqualTo(2);
        assertThat(registry.find("pinpop.community.operation").tag("outcome", "community_unavailable").timer()).isNull();
    }

    @Test void gateIsTriStateAndKeepsTheLastCompletedReadiness() {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var schema = new java.util.concurrent.atomic.AtomicReference<>(CommunitySchemaReadiness.State.UNKNOWN);
        var checks = new AtomicInteger();
        var authors = new java.util.concurrent.atomic.AtomicReference<java.util.function.BooleanSupplier>(() -> true);
        var gate = new CommunityGate(true, () -> { checks.incrementAndGet(); return schema.get(); }, () -> authors.get().getAsBoolean(), clock::get);
        // Never completed: unknown (retryable), retried after RETRY_UNKNOWN rather than a full minute.
        assertThat(gate.state()).isEqualTo(CommunityGate.State.UNKNOWN);
        assertThat(gate.getAsBoolean()).isFalse();
        schema.set(CommunitySchemaReadiness.State.READY);
        assertThat(gate.state()).isEqualTo(CommunityGate.State.UNKNOWN);
        clock.addAndGet(CommunityGate.RETRY_UNKNOWN.toNanos());
        assertThat(gate.state()).isEqualTo(CommunityGate.State.OPEN);
        // A later failed check keeps the previous success.
        schema.set(CommunitySchemaReadiness.State.UNKNOWN);
        clock.addAndGet(CommunityGate.RECHECK.toNanos());
        assertThat(gate.state()).isEqualTo(CommunityGate.State.OPEN);
        // Definitive results close; a failed check after a definitive "not ready" keeps it closed.
        schema.set(CommunitySchemaReadiness.State.NOT_READY);
        clock.addAndGet(CommunityGate.RECHECK.toNanos());
        assertThat(gate.state()).isEqualTo(CommunityGate.State.CLOSED);
        schema.set(CommunitySchemaReadiness.State.UNKNOWN);
        clock.addAndGet(CommunityGate.RECHECK.toNanos());
        assertThat(gate.state()).isEqualTo(CommunityGate.State.CLOSED);
        schema.set(CommunitySchemaReadiness.State.READY);
        clock.addAndGet(CommunityGate.RECHECK.toNanos());
        assertThat(gate.state()).isEqualTo(CommunityGate.State.OPEN);
        // Author readiness false closes; an author readiness exception is unknown, not closed.
        authors.set(() -> false);
        assertThat(gate.state()).isEqualTo(CommunityGate.State.CLOSED);
        authors.set(() -> { throw new IllegalStateException("x"); });
        assertThat(gate.state()).isEqualTo(CommunityGate.State.UNKNOWN);
        int before = checks.get();
        assertThat(gate.state()).isEqualTo(CommunityGate.State.UNKNOWN);
        assertThat(checks).hasValue(before); // cached within the recheck window
        // Flags off never consult readiness.
        var off = new CommunityGate(false, () -> { throw new AssertionError("no DB access while closed"); }, () -> true, clock::get);
        assertThat(off.state()).isEqualTo(CommunityGate.State.CLOSED);
        assertThat(CommunityGate.closed().state()).isEqualTo(CommunityGate.State.CLOSED);
    }

    @Test void degradedCounterCarriesOnlyTheClosedReason() {
        var registry = new SimpleMeterRegistry();
        var degradation = new MicrometerCommunityDegradation(registry);
        for (var reason : com.pinpop.community.application.port.out.CommunityDegradation.Reason.values()) degradation.record(reason);
        degradation.record(com.pinpop.community.application.port.out.CommunityDegradation.Reason.AUTHOR_LOOKUP);
        assertThat(registry.getMeters()).hasSize(4).allSatisfy(meter -> {
            assertThat(meter.getId().getName()).isEqualTo("pinpop.community.degraded");
            assertThat(meter.getId().getTags()).hasSize(1);
            assertThat(meter.getId().getTag("reason")).isIn("author_lookup", "place_projection", "place_saved", "place_photo");
        });
        assertThat(registry.find("pinpop.community.degraded").tag("reason", "author_lookup").counter().count()).isEqualTo(2);
    }

    @Test void closedCommunityHidesOperatorRoutesAsNotFound() {
        var calls = new AtomicInteger();
        var gated = new GatedCommunityOperatorUseCase(new com.pinpop.community.application.port.in.CommunityOperatorUseCase() {
            @Override public Queue reports(UUID actor, String cursor) { calls.incrementAndGet(); return null; }
            @Override public void moderate(UUID actor, UUID requestId, String targetKind, UUID targetId, Action action) { calls.incrementAndGet(); }
        }, CommunityGate.closed(), new SimpleMeterRegistry());
        assertThatThrownBy(() -> gated.reports(UUID.randomUUID(), null))
            .isInstanceOfSatisfying(com.pinpop.community.application.port.in.CommunityOperatorUseCase.Failure.class,
                f -> assertThat(f.code().name()).isEqualTo("NOT_FOUND"));
        assertThatThrownBy(gated::requireAvailable) // checked by the controller before the key and body are decoded
            .isInstanceOfSatisfying(com.pinpop.community.application.port.in.CommunityOperatorUseCase.Failure.class,
                f -> assertThat(f.code().name()).isEqualTo("NOT_FOUND"));
        assertThat(calls).hasValue(0);
    }

    @Test void retentionRunsOnReadinessAloneAndRecordsOutcomes() {
        var sweeps = new AtomicInteger();
        var registry = new SimpleMeterRegistry();
        var ready = new java.util.concurrent.atomic.AtomicReference<>(CommunityGate.State.CLOSED);
        var scheduler = new CommunityMaintenanceScheduler(ready::get, () -> { sweeps.incrementAndGet(); return 2; }, registry);
        scheduler.runOnce();
        assertThat(sweeps).hasValue(0);
        ready.set(CommunityGate.State.UNKNOWN); // an unknown readiness skips the tick
        scheduler.runOnce();
        assertThat(sweeps).hasValue(0);
        ready.set(CommunityGate.State.OPEN); // no serving-flag or My Home input exists on this path
        scheduler.runOnce();
        assertThat(sweeps).hasValue(1);
        assertThat(registry.find("pinpop.community.maintenance").tag("outcome", "purged").counter().count()).isEqualTo(1);
        assertThat(registry.find("pinpop.community.maintenance").tag("outcome", "not_ready").counter().count()).isEqualTo(2);
    }

    private static CommunityPostUseCase posts(AtomicInteger calls) {
        return (CommunityPostUseCase) Proxy.newProxyInstance(CommunityPostUseCase.class.getClassLoader(), new Class<?>[] {CommunityPostUseCase.class}, (proxy, method, args) -> {
            calls.incrementAndGet();
            if (method.getName().equals("detail")) throw new CommunityFailure(CommunityFailure.Code.POST_NOT_FOUND);
            if (method.getName().equals("feed")) return new CommunityPostUseCase.Feed(java.time.Instant.EPOCH, java.util.List.of(), null);
            return null;
        });
    }

    private static CommunityPostUseCase failingPosts() {
        return (CommunityPostUseCase) Proxy.newProxyInstance(CommunityPostUseCase.class.getClassLoader(), new Class<?>[] {CommunityPostUseCase.class}, (proxy, method, args) -> {
            throw new IllegalStateException("unexpected");
        });
    }

    private static CommunityPlaceImageUseCase images(AtomicInteger calls) {
        return (viewer, post, position, deadline) -> { calls.incrementAndGet(); return java.util.Optional.empty(); };
    }
}
