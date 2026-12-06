package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.myhome.application.port.in.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Closed gates never reach the use case or the database; metrics carry only operation and outcome. */
class PlaygroundGateTest {
    @Test void closedGateRejectsWithoutCallingTheUseCaseAndRecordsOnlyClosedTags() {
        var calls = new AtomicInteger();
        var games = (PlaygroundUseCase) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PlaygroundUseCase.class},
            (proxy, method, args) -> { calls.incrementAndGet(); return null; });
        var rankings = (PlaygroundRankingUseCase) (owner, board) -> { calls.incrementAndGet(); return null; };
        var registry = new SimpleMeterRegistry();
        var closed = new GatedPlaygroundUseCase(games, rankings, () -> false, registry);
        assertThatThrownBy(() -> closed.state(UUID.randomUUID()))
            .isInstanceOfSatisfying(PlaygroundFailure.class, f -> assertThat(f.code()).isEqualTo(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE));
        assertThatThrownBy(() -> closed.ranking(UUID.randomUUID(), PlaygroundRankingUseCase.Board.LEAGUE)).isInstanceOf(PlaygroundFailure.class);
        assertThat(calls).hasValue(0);
        var open = new GatedPlaygroundUseCase(games, (owner, board) -> { throw new PlaygroundFailure(PlaygroundFailure.Code.INVALID_REQUEST); }, () -> true, registry);
        open.state(UUID.randomUUID());
        assertThatThrownBy(() -> open.ranking(UUID.randomUUID(), PlaygroundRankingUseCase.Board.TEN_WEEK)).isInstanceOf(PlaygroundFailure.class);
        assertThat(registry.getMeters()).allSatisfy(meter -> {
            assertThat(meter.getId().getName()).isEqualTo(GatedPlaygroundUseCase.METRIC);
            assertThat(meter.getId().getTags()).extracting(tag -> tag.getKey()).containsExactlyInAnyOrder("operation", "outcome");
        });
        assertThat(registry.get(GatedPlaygroundUseCase.METRIC).tag("operation", "state").tag("outcome", "unavailable").timer().count()).isEqualTo(1);
        assertThat(registry.get(GatedPlaygroundUseCase.METRIC).tag("operation", "state").tag("outcome", "success").timer().count()).isEqualTo(1);
        assertThat(registry.get(GatedPlaygroundUseCase.METRIC).tag("operation", "ranking").tag("outcome", "rejected").timer().count()).isEqualTo(1);
    }

    @Test void disabledGateNeverQueriesAndFlagsAreExact() {
        assertThat(PlaygroundGate.closed().getAsBoolean()).isFalse();
        assertThat(new PlaygroundGate(false, null).getAsBoolean()).isFalse();
        assertThat(PlaygroundGate.flag(null, "x")).isFalse();
        assertThat(PlaygroundGate.flag("false", "x")).isFalse();
        assertThat(PlaygroundGate.flag("true", "x")).isTrue();
        assertThatThrownBy(() -> PlaygroundGate.flag("TRUE", "x")).isInstanceOf(IllegalStateException.class);
    }

    @Test void maintenanceWorkerSkipsPassesWhileTheGateIsClosed() throws Exception {
        var passes = new AtomicInteger();
        PlaygroundMaintenanceUseCase maintenance = () -> { passes.incrementAndGet(); return new PlaygroundMaintenanceUseCase.Pass(1, 2, 0, 3, 4, 5); };
        var registry = new SimpleMeterRegistry();
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            var closed = new PlaygroundMaintenanceWorker(maintenance, () -> false, scheduler, registry, 1, TimeUnit.MILLISECONDS);
            closed.runSafely();
            assertThat(passes).hasValue(0);
            var openRegistry = new SimpleMeterRegistry();
            var open = new PlaygroundMaintenanceWorker(maintenance, () -> true, scheduler, openRegistry, 1, TimeUnit.MILLISECONDS);
            open.runSafely();
            assertThat(passes).hasValue(1);
            assertThat(openRegistry.get(PlaygroundMaintenanceWorker.PREFIX + "groups").counter().count()).isEqualTo(1);
            assertThat(openRegistry.get(PlaygroundMaintenanceWorker.PREFIX + "lag_seconds").gauge().value()).isEqualTo(5);
            new PlaygroundMaintenanceWorker(() -> { throw new IllegalStateException("db"); }, () -> true, scheduler, registry, 1, TimeUnit.MILLISECONDS).runSafely();
            assertThat(registry.get(PlaygroundMaintenanceWorker.PREFIX + "failures").counter().count()).isEqualTo(1);
        } finally { scheduler.shutdownNow(); }
    }
}
