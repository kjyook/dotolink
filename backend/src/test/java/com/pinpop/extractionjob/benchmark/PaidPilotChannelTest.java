package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class PaidPilotChannelTest {
    private static Map<String, Object> bind() {
        var value = new LinkedHashMap<String, Object>();
        value.put("type", "BIND"); value.put("nonce", "fixture-only"); value.put("generation", 1);
        value.put("sequence", 1); value.put("candidate", "a".repeat(40)); value.put("planDigest", "b".repeat(64));
        value.put("role", "worker"); value.put("manifest", Map.of()); value.put("targets", Map.of());
        value.put("sessions", List.of()); value.put("providers", Map.of()); return value;
    }

    @Test
    void frameRejectsOversizeTruncationAndInvalidUtf8() throws Exception {
        for (byte[] invalid : List.of(new byte[] {0, 0, 64, 1}, new byte[] {0, 0, 0, 2, 123},
                new byte[] {0, 0, 0, 2, (byte) 0xc3, (byte) 0x28})) {
            assertThatThrownBy(() -> PaidPilotChannel.readFrame(new DataInputStream(new ByteArrayInputStream(invalid))))
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> PaidPilotChannel.writeFrame(new DataOutputStream(new ByteArrayOutputStream()),
                Map.of("oversize", "x".repeat(16384)))).isInstanceOf(IOException.class);
    }

    @Test
    void bindingRequiresExactRoleAndFields() throws Exception {
        for (String role : List.of("api", "invalid")) {
            var bytes = new ByteArrayOutputStream();
            PaidPilotChannel.writeFrame(new DataOutputStream(bytes), bind());
            assertThatThrownBy(() -> new PaidPilotChannel(new ByteArrayInputStream(bytes.toByteArray()),
                    new ByteArrayOutputStream(), role)).isInstanceOf(IOException.class);
        }
        var wrong = bind(); wrong.put("unexpected", true); var bytes = new ByteArrayOutputStream();
        PaidPilotChannel.writeFrame(new DataOutputStream(bytes), wrong);
        assertThatThrownBy(() -> new PaidPilotChannel(new ByteArrayInputStream(bytes.toByteArray()),
                new ByteArrayOutputStream(), "worker")).isInstanceOf(IOException.class);
    }

    @Test
    void settledPolicyMustBeExactAndIsEchoedOnlyForTheOptInWorker() throws Exception {
        var opted = bind(); opted.put("failurePolicy", "w1-continue-settled-samples-v1");
        var inbound = new ByteArrayOutputStream();
        PaidPilotChannel.writeFrame(new DataOutputStream(inbound), opted);
        var outbound = new ByteArrayOutputStream();
        try (var channel = new PaidPilotChannel(new ByteArrayInputStream(inbound.toByteArray()), outbound, "worker")) {
            assertThat(channel.settledFailurePolicy()).isTrue();
            channel.start();
            assertThat(PaidPilotChannel.readFrame(new DataInputStream(new ByteArrayInputStream(outbound.toByteArray())))
                    .path("failurePolicy").asText()).isEqualTo("w1-continue-settled-samples-v1");
        }
        var wrong = bind(); wrong.put("failurePolicy", "other-policy");
        var bytes = new ByteArrayOutputStream();
        PaidPilotChannel.writeFrame(new DataOutputStream(bytes), wrong);
        assertThatThrownBy(() -> new PaidPilotChannel(new ByteArrayInputStream(bytes.toByteArray()),
                new ByteArrayOutputStream(), "worker")).isInstanceOf(IOException.class);
    }

    @Test
    void grantMatchesPrivateSessionAndStopStillAllowsBoundedCleanup() throws Exception {
        try (var fixture = new PipeFixture(); var executor = Executors.newSingleThreadExecutor()) {
            fixture.channel.start();
            var hello = fixture.read();
            assertThat(hello.path("type").asText()).isEqualTo("HELLO");
            assertThat(hello.has("failurePolicy")).isFalse();
            var grant = executor.submit(() -> fixture.channel.request("HTTP_REQUEST", Map.of("jobSeq", 0, "opSeq", 1),
                    "http/0/1", Duration.ofSeconds(1), false));
            assertThat(fixture.read().path("type").asText()).isEqualTo("HTTP_REQUEST");
            fixture.send("GRANT", Map.of("jobSeq", 0, "opSeq", 1, "opId", "fixture-op", "holdId", "fixture-hold",
                    "bindingGeneration", 1, "remainingMs", 500));
            assertThat(grant.get(1, TimeUnit.SECONDS).path("remainingMs").asInt()).isEqualTo(500);
            fixture.send("STOP", Map.of());
            long end = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            while (!fixture.channel.stopping() && System.nanoTime() < end) Thread.sleep(1);
            assertThat(fixture.channel.stopping()).isTrue();
            assertThatThrownBy(() -> fixture.channel.request("HTTP_REQUEST", Map.of(), "http/0/2", Duration.ofMillis(10), false))
                    .isInstanceOf(IOException.class);
            var cleanup = executor.submit(() -> fixture.channel.request("HTTP_REQUEST", Map.of("jobSeq", 0, "opSeq", 2),
                    "http/0/2", Duration.ofSeconds(1), true));
            fixture.read(); fixture.send("GRANT", Map.of("jobSeq", 0, "opSeq", 2, "opId", "fixture-cleanup", "holdId", "fixture-hold",
                    "bindingGeneration", 1, "remainingMs", 100));
            assertThat(cleanup.get(1, TimeUnit.SECONDS).path("opId").asText()).isEqualTo("fixture-cleanup");
        }
    }

    @Test
    void stopReleasesAnUngrantedRequestWithoutPoisoningTheCleanupChannel() throws Exception {
        try (var fixture = new PipeFixture(); var executor = Executors.newSingleThreadExecutor()) {
            fixture.channel.start(); fixture.read();
            var waiting = executor.submit(() -> fixture.channel.request("HTTP_REQUEST", Map.of("jobSeq", 0, "opSeq", 2),
                    "http/0/2", Duration.ofSeconds(10), false));
            fixture.read(); fixture.send("STOP", Map.of());
            assertThatThrownBy(() -> waiting.get(1, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasRootCauseMessage("pilot workload stopped before grant");
            var cleanup = executor.submit(() -> fixture.channel.request("HTTP_REQUEST", Map.of("jobSeq", 0, "opSeq", 3),
                    "http/0/3", Duration.ofSeconds(1), true));
            fixture.read(); fixture.send("GRANT", Map.of("jobSeq", 0, "opSeq", 3, "opId", "cleanup", "holdId", "actor",
                    "bindingGeneration", 1, "remainingMs", 100));
            assertThat(cleanup.get(1, TimeUnit.SECONDS).path("opId").asText()).isEqualTo("cleanup");
        }
    }

    @Test
    void staleGenerationFailsPendingGrantWithoutExposingTheFrame() throws Exception {
        try (var fixture = new PipeFixture(); var executor = Executors.newSingleThreadExecutor()) {
            fixture.channel.start(); fixture.read();
            var grant = executor.submit(() -> fixture.channel.request("HTTP_REQUEST", Map.of(), "http/0/1", Duration.ofSeconds(1), false));
            fixture.read(); fixture.send("GRANT", Map.of("jobSeq", 0, "opSeq", 1, "opId", "secret-fixture-value",
                    "holdId", "fixture-hold", "bindingGeneration", 2, "remainingMs", 500));
            assertThatThrownBy(() -> grant.get(1, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasRootCauseMessage("pilot grant unconfirmed");
            assertThat(fixture.channel.stopping()).isTrue();
            assertThat(fixture.channel.toString()).isEqualTo("PaidPilotChannel[redacted]");
        }
    }

    private static final class PipeFixture implements AutoCloseable {
        final DataOutputStream parent;
        final DataInputStream replies;
        final PaidPilotChannel channel;
        int sequence = 1;
        PipeFixture() throws Exception {
            var inbound = new PipedInputStream(32768); this.parent = new DataOutputStream(new PipedOutputStream(inbound));
            var outbound = new PipedInputStream(32768); this.replies = new DataInputStream(outbound);
            PaidPilotChannel.writeFrame(this.parent, bind());
            this.channel = new PaidPilotChannel(inbound, new PipedOutputStream(outbound), "worker");
        }
        tools.jackson.databind.JsonNode read() throws IOException { return PaidPilotChannel.readFrame(this.replies); }
        void send(String type, Map<String, ?> fields) throws IOException {
            var message = new LinkedHashMap<String, Object>(); message.put("type", type);
            message.put("nonce", "fixture-only"); message.put("generation", 1); message.put("sequence", ++this.sequence);
            message.putAll(fields); PaidPilotChannel.writeFrame(this.parent, message);
        }
        public void close() throws Exception { this.channel.close(); this.parent.close(); this.replies.close(); }
    }
}
