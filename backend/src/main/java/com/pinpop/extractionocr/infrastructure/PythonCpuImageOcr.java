package com.pinpop.extractionocr.infrastructure;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.pinpop.extractionocr.application.port.out.CpuImageOcr;
import com.pinpop.extractionocr.application.port.out.OcrProcessCapacity;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

public final class PythonCpuImageOcr implements CpuImageOcr {

    private static final List<String> COMMAND = List.of("/app/ocr/venv/bin/python", "-I", "-B", "/app/ocr/worker.py");
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SIDE = 8192;
    private static final int MAX_PIXELS = 32_000_000;
    private static final int MAX_LINES = 3000;
    private static final Duration POLL_INTERVAL = Duration.ofMillis(25);
    private static final ObjectReader READER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build().readerFor(ChildResponse.class);

    private final List<String> command;
    private final OcrProcessCapacity capacity;
    private final Semaphore slot = new Semaphore(1);
    private Process active;
    private boolean closed;

    /** Standalone compatibility; production composition must inject its shared capacity. */
    public PythonCpuImageOcr() { this(COMMAND); }

    public PythonCpuImageOcr(OcrProcessCapacity capacity) { this(COMMAND, capacity); }

    PythonCpuImageOcr(List<String> command) {
        this(command, (deadline, permitted) -> new OcrProcessCapacity.Lease() {
            // The enclosing standalone engine's local slot remains held until actual child death.
            public void childStarted() { }
            public void close() { }
        });
    }

    PythonCpuImageOcr(List<String> command, OcrProcessCapacity capacity) {
        this.command = List.copyOf(command);
        this.capacity = java.util.Objects.requireNonNull(capacity);
    }

    @Override
    public Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted) {
        return recognizeInternal(image,deadline,permitted,null);
    }

    @Override
    public Result recognize(byte[] image, Instant deadline, BooleanSupplier permitted, BooleanSupplier authority) {
        return recognizeInternal(image,deadline,permitted,new AuthorityGate(authority,System::nanoTime));
    }

    private Result recognizeInternal(byte[] image,Instant deadline,BooleanSupplier permitted,AuthorityGate authority) {
        if (image == null || image.length == 0 || image.length > MAX_IMAGE_BYTES) {
            return Result.failed(Status.INVALID_IMAGE);
        }
        if (!slot.tryAcquire()) {
            return Result.failed(Status.BUSY);
        }
        Process child = null;
        OcrProcessCapacity.Lease lease = null;
        FutureTask<Result> exchange = null;
        Thread exchangeThread = null;
        try {
            Status stopped = stopped(deadline, permitted);
            if (stopped != null) {
                return Result.failed(stopped);
            }
            lease = capacity.acquire(deadline, () -> !isClosed() && Instant.now().isBefore(deadline)
                    && permitted.getAsBoolean() && (authority==null||authority.periodic()));
            if (authority != null) {
                if (!Instant.now().isBefore(deadline)) return Result.failed(Status.TIMED_OUT);
                stopped = stopped(deadline, permitted);
                if (stopped != null) return Result.failed(stopped);
                // No engine/governor monitor or DB transaction held here.
                boolean allowed = authority.fresh();
                if (!Instant.now().isBefore(deadline)) return Result.failed(Status.TIMED_OUT);
                if (!allowed) return Result.failed(Status.CANCELLED);
            }
            stopped = stopped(deadline, permitted);
            if (stopped != null) return Result.failed(stopped);
            synchronized (this) {
                if (closed || Thread.currentThread().isInterrupted()) {
                    return Result.failed(Status.CANCELLED);
                }
                if (!Instant.now().isBefore(deadline)) return Result.failed(Status.TIMED_OUT);
                if (active != null && active.isAlive()) {
                    return Result.failed(Status.BUSY);
                }
                child = active = startChild();
            }
            lease.childStarted();
            Process process = child;
            exchange = new FutureTask<>(() -> exchange(process, image));
            exchangeThread = Thread.startVirtualThread(exchange);
            return await(exchange, deadline, permitted);
        } catch (OcrProcessCapacity.Rejected rejected) {
            return Result.failed(rejected.status());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failed(Status.CANCELLED);
        } catch (IOException | ExecutionException | RuntimeException exception) {
            // Closing the engine kills the child and can complete its pipe before await polls again.
            // Preserve the caller's cancellation/deadline instead of reporting that pipe race as failure.
            try {
                Status stopped = stopped(deadline, permitted);
                return Result.failed(stopped == null ? Status.FAILED : stopped);
            } catch (RuntimeException invalidCancellationSignal) {
                return Result.failed(Status.FAILED);
            }
        } finally {
            var held = lease;
            var process = child;
            var returned = new AtomicBoolean();
            Runnable release = () -> {
                if (!returned.compareAndSet(false, true)) return;
                try { if (held != null) held.close(); }
                finally {
                    synchronized (this) { if (active == process) active = null; }
                    slot.release();
                }
            };
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
            }
            // Transfer both leases together. Cancellation/pipe completion is not proof of death.
            if (child != null && child.isAlive()) child.onExit().thenRun(release); else release.run();
            if (exchange != null) exchange.cancel(true);
            if (child != null) {
                close(child.getOutputStream()); close(child.getInputStream()); close(child.getErrorStream());
            }
            if (exchangeThread != null) {
                joinExchange(exchangeThread);
            }
        }
    }

    /** Called only by this OCR invocation, before a child exists. The governor calls outside its mutex. */
    static final class AuthorityGate {
        private final BooleanSupplier authority;
        private final java.util.function.LongSupplier nanos;
        private boolean checked,revoked;
        private long completed;
        AuthorityGate(BooleanSupplier authority,java.util.function.LongSupplier nanos) {
            this.authority=java.util.Objects.requireNonNull(authority);this.nanos=nanos;
        }
        boolean periodic() {
            if (revoked) return false;
            if (!checked || nanos.getAsLong() - completed >= TimeUnit.SECONDS.toNanos(1)) return fresh();
            return true;
        }
        boolean fresh(){
            if(revoked)return false;
            try{if(!authority.getAsBoolean())revoked=true;}
            catch(RuntimeException unavailable){revoked=true;}
            finally{checked=true;completed=nanos.getAsLong();}
            return !revoked;
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (active != null && active.isAlive()) {
            active.destroyForcibly();
        }
    }

    private static void joinExchange(Thread thread) {
        try { thread.join(100); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
    }

    private static void close(java.io.Closeable stream) {
        try { stream.close(); } catch (IOException ignored) { }
    }

    private Process startChild() throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().put("LANG", "C.UTF-8");
        builder.environment().put("OPENBLAS_NUM_THREADS", "1");
        return builder.start();
    }

    private Result await(FutureTask<Result> exchange, Instant deadline, BooleanSupplier permitted)
            throws InterruptedException, ExecutionException {
        while (true) {
            Status stopped = stopped(deadline, permitted);
            if (stopped != null) {
                return Result.failed(stopped);
            }
            Duration remaining = Duration.between(Instant.now(), deadline);
            long wait = remaining.compareTo(POLL_INTERVAL) < 0 ? remaining.toNanos() : POLL_INTERVAL.toNanos();
            try {
                Result result = exchange.get(Math.max(0, wait), TimeUnit.NANOSECONDS);
                stopped = stopped(deadline, permitted);
                return stopped == null ? result : Result.failed(stopped);
            } catch (TimeoutException exception) {
                // Poll the caller's cancellation signal while the private pipe is in use.
            }
        }
    }

    private synchronized boolean isClosed() {
        return closed;
    }

    private Status stopped(Instant deadline, BooleanSupplier permitted) {
        if (Thread.currentThread().isInterrupted() || isClosed() || !permitted.getAsBoolean()) {
            return Status.CANCELLED;
        }
        return Instant.now().isBefore(deadline) ? null : Status.TIMED_OUT;
    }

    private static Result exchange(Process child, byte[] image) throws IOException, InterruptedException {
        try (var output = child.getInputStream(); var input = child.getOutputStream()) {
            input.write(image);
            input.close();
            byte[] response = output.readNBytes(MAX_RESPONSE_BYTES + 1);
            if (response.length > MAX_RESPONSE_BYTES) {
                return Result.failed(Status.FAILED);
            }
            int exit = child.waitFor();
            if (exit == 2 && response.length == 0) {
                return Result.failed(Status.INVALID_IMAGE);
            }
            return exit == 0 ? decode(response) : Result.failed(Status.FAILED);
        }
    }

    private static Result decode(byte[] bytes) {
        ChildResponse response = READER.readValue(bytes);
        if (response.width <= 0 || response.width > MAX_SIDE || response.height <= 0 || response.height > MAX_SIDE
                || (long) response.width * response.height > MAX_PIXELS
                || (response.cropCount != 0 && response.cropCount != 6)
                || response.conflicts < 0 || response.conflicts > response.cropCount * MAX_LINES
                || response.lines.size() > MAX_LINES) {
            return Result.failed(Status.FAILED);
        }
        List<Line> lines = response.lines.stream().map(line -> decode(line, response)).toList();
        return new Result(Status.SUCCESS, response.width, response.height, response.cropCount, response.conflicts, lines);
    }

    private static Line decode(ChildLine line, ChildResponse response) {
        if (line.text.isBlank() || line.text.length() > 1024 || line.text.chars().anyMatch(Character::isISOControl)
                || line.crop < 0 || line.crop > response.cropCount || line.polygon.size() != 4) {
            throw new IllegalArgumentException("invalid OCR response");
        }
        List<Point> points = line.polygon.stream().map(point -> {
            if (point.size() != 2) {
                throw new IllegalArgumentException("invalid OCR point");
            }
            int x = point.get(0);
            int y = point.get(1);
            if (x < 0 || x >= response.width || y < 0 || y >= response.height) {
                throw new IllegalArgumentException("invalid OCR point");
            }
            return new Point(x, y);
        }).toList();
        return new Line(line.text, points, line.crop, line.complete);
    }

    private record ChildResponse(int width, int height, int cropCount, int conflicts, List<ChildLine> lines) {}

    private record ChildLine(String text, List<List<Integer>> polygon, int crop, boolean complete) {}
}
