package com.pinpop.opsobservability.infrastructure.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkerContainerMemoryTest {
    @TempDir Path root;

    @Test void samplesChargedMemoryAndDropsStaleOrUnlimitedValues() throws Exception {
        Files.writeString(root.resolve("cgroup.controllers"), "memory");
        Files.writeString(root.resolve("memory.current"), "2147483649\n");
        Files.writeString(root.resolve("memory.max"), "2147483648\n");
        var clock = new AtomicLong();
        var registry = new SimpleMeterRegistry();
        try (var sampler = new WorkerContainerMemory(registry, root, clock::get, false)) {
            var ratio = registry.get("pinpop.worker.memory.ratio").gauge();
            assertThat(ratio.value()).isNaN();
            sampler.refresh();
            assertThat(ratio.value()).isGreaterThan(1);
            clock.set(Duration.ofSeconds(31).toNanos());
            assertThat(ratio.value()).isNaN();
            Files.writeString(root.resolve("memory.max"), "max\n");
            sampler.refresh();
            assertThat(ratio.value()).isNaN();
            Files.delete(root.resolve("memory.current"));
            sampler.refresh();
            assertThat(ratio.value()).isNaN();
        } finally {
            registry.close();
        }
    }
}
