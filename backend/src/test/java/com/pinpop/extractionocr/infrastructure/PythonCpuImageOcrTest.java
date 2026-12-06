package com.pinpop.extractionocr.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.extractionocr.application.port.out.CpuImageOcr.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PythonCpuImageOcrTest {

    private static final byte[] IMAGE = {1, 2, 3};

    @TempDir
    Path fixture;

    @Test
    void readsBoundedPrivateOutputAndDoesNotInheritEnvironment() {
        String script = """
                test -z "${JAVA_HOME+x}" || exit 1
                /bin/cat >/dev/null
                printf '%s' '{"width":100,"height":100,"cropCount":6,"conflicts":1,"lines":[{"text":"테헤란로 17","polygon":[[1,2],[3,2],[3,4],[1,4]],"crop":3,"complete":true}]}'
                """;
        try (var adapter = child(script)) {
            var result = adapter.recognize(IMAGE, deadline(), () -> true);
            assertThat(result.status()).isEqualTo(Status.SUCCESS);
            assertThat(result.cropCount()).isEqualTo(6);
            assertThat(result.conflicts()).isOne();
            assertThat(result.lines()).singleElement().satisfies(line -> {
                assertThat(line.text()).isEqualTo("테헤란로 17");
                assertThat(line.crop()).isEqualTo(3);
                assertThat(line.polygon().getFirst().y()).isEqualTo(2);
            });
        }
    }

    @Test
    void rejectsMalformedAndOversizedOutputAndDistinguishesInvalidImages() {
        try (var malformed = child("/bin/cat >/dev/null; printf '{\042width\042:100}'");
                var oversized = child("/bin/cat >/dev/null; /bin/dd if=/dev/zero bs=1048576 count=3 2>/dev/null");
                var invalid = child("/bin/cat >/dev/null; exit 2")) {
            assertThat(malformed.recognize(IMAGE, deadline(), () -> true).status()).isEqualTo(Status.FAILED);
            assertThat(oversized.recognize(IMAGE, deadline(), () -> true).status()).isEqualTo(Status.FAILED);
            assertThat(invalid.recognize(IMAGE, deadline(), () -> true).status()).isEqualTo(Status.INVALID_IMAGE);
            assertThat(invalid.recognize(new byte[8 * 1024 * 1024 + 1], deadline(), () -> true).status())
                    .isEqualTo(Status.INVALID_IMAGE);
        }
    }

    @Test
    void expiredAndRevokedCallsDoNotStartAChild() {
        Path pidFile = fixture.resolve("pid");
        try (var adapter = sleepingChild(pidFile)) {
            assertThat(adapter.recognize(IMAGE, Instant.EPOCH, () -> true).status()).isEqualTo(Status.TIMED_OUT);
            assertThat(adapter.recognize(IMAGE, deadline(), () -> false).status()).isEqualTo(Status.CANCELLED);
            assertThat(pidFile).doesNotExist();
        }
    }

    @Test
    void timeoutKillsTheChildEvenWhenItsInputPipeIsBlocked() throws Exception {
        Path pidFile = fixture.resolve("pid");
        try (var adapter = sleepingChild(pidFile)) {
            var result = adapter.recognize(new byte[8 * 1024 * 1024], Instant.now().plusSeconds(2), () -> true);
            assertThat(result.status()).isEqualTo(Status.TIMED_OUT);
            assertExited(awaitChild(pidFile));
        }
    }

    @Test
    void permitsOnlyOneChildAndKillsItOnCancellationOrShutdown() throws Exception {
        for (boolean shutdown : List.of(false, true)) {
            Path pidFile = fixture.resolve("pid-" + shutdown);
            AtomicBoolean permitted = new AtomicBoolean(true);
            try (var adapter = sleepingChild(pidFile); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var result = executor.submit(() -> adapter.recognize(IMAGE, deadline(), permitted::get));
                long pid = awaitChild(pidFile);
                assertThat(adapter.recognize(IMAGE, deadline(), () -> true).status()).isEqualTo(Status.BUSY);
                if (shutdown) {
                    adapter.close();
                } else {
                    permitted.set(false);
                }
                assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(Status.CANCELLED);
                assertExited(pid);
            }
        }
    }

    @Test
    void authorityPollingUsesCompletionTimeAndDenialIsSticky() {
        var now=new java.util.concurrent.atomic.AtomicLong();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var gate=new PythonCpuImageOcr.AuthorityGate(()->{
            now.addAndGet(400_000_000);
            if(calls.incrementAndGet()==3)throw new IllegalStateException("fixture lookup unavailable");
            return true;
        },now::get);
        assertThat(gate.periodic()).isTrue();
        now.addAndGet(999_999_999);assertThat(gate.periodic()).isTrue();assertThat(calls).hasValue(1);
        now.incrementAndGet();assertThat(gate.periodic()).isTrue();assertThat(calls).hasValue(2);
        assertThat(gate.fresh()).isFalse(); // Grant bypasses the periodic success cache.
        now.addAndGet(2_000_000_000);assertThat(gate.periodic()).isFalse();assertThat(gate.fresh()).isFalse();
        assertThat(calls).hasValue(3);
    }

    @Test
    void grantRecheckPreventsChildAndReturnsLeaseOnce() {
        var probes=new java.util.concurrent.atomic.AtomicInteger();
        var releases=new java.util.concurrent.atomic.AtomicInteger();
        var starts=new java.util.concurrent.atomic.AtomicInteger();
        Path pidFile=fixture.resolve("denied-pid");
        try(var adapter=new PythonCpuImageOcr(List.of("/bin/sh","-c","printf 'started' > \"$1\"","fixture",pidFile.toString()),(until,allowed)->{
            assertThat(allowed.getAsBoolean()).isTrue();
            return new com.pinpop.extractionocr.application.port.out.OcrProcessCapacity.Lease(){
                public void childStarted(){starts.incrementAndGet();}
                public void close(){releases.incrementAndGet();}
            };
        })){
            assertThat(adapter.recognize(IMAGE,deadline(),()->true,()->probes.incrementAndGet()==1).status()).isEqualTo(Status.CANCELLED);
            assertThat(probes).hasValue(2);assertThat(releases).hasValue(1);assertThat(starts).hasValue(0);
            assertThat(pidFile).doesNotExist();
        }
    }

    @Test
    void expiryDuringGrantRecheckRemainsTimedOutEvenIfAuthorityFails() {
        var probes=new java.util.concurrent.atomic.AtomicInteger();
        var releases=new java.util.concurrent.atomic.AtomicInteger();
        try(var adapter=new PythonCpuImageOcr(List.of("/bin/sleep","30"),(until,allowed)->{
            assertThat(allowed.getAsBoolean()).isTrue();
            return new com.pinpop.extractionocr.application.port.out.OcrProcessCapacity.Lease(){
                public void childStarted(){throw new AssertionError("expired authority started child");}
                public void close(){releases.incrementAndGet();}
            };
        })){
            Instant until=Instant.now().plusMillis(500);
            assertThat(adapter.recognize(IMAGE,until,()->true,()->{
                if(probes.incrementAndGet()==1)return true;
                while(Instant.now().isBefore(until))java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
                return false;
            }).status()).isEqualTo(Status.TIMED_OUT);
            assertThat(probes).hasValue(2);assertThat(releases).hasValue(1);
        }
    }

    private static PythonCpuImageOcr child(String script) {
        return new PythonCpuImageOcr(List.of("/bin/sh", "-c", script));
    }

    private static PythonCpuImageOcr sleepingChild(Path pidFile) {
        return new PythonCpuImageOcr(List.of("/bin/sh", "-c",
                "printf '%s' \"$$\" > \"$1\"; exec /bin/sleep 30", "fixture", pidFile.toString()));
    }

    private static Instant deadline() {
        return Instant.now().plusSeconds(10);
    }

    private static long awaitChild(Path file) throws Exception {
        Instant until = Instant.now().plusSeconds(5);
        while (Instant.now().isBefore(until)) {
            if (Files.exists(file)) {
                String pid = Files.readString(file);
                if (!pid.isEmpty()) {
                    return Long.parseLong(pid);
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("OCR fixture child did not start");
    }

    private static void assertExited(long pid) throws Exception {
        var process = ProcessHandle.of(pid);
        if (process.isPresent()) {
            process.get().onExit().get(5, TimeUnit.SECONDS);
        }
    }
}
