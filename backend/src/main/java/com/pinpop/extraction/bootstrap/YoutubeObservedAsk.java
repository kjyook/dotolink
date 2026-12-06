package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.application.port.out.YoutubeAskExchange;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Emits bounded stage and result metrics without input, session or answer fields. */
final class YoutubeObservedAsk implements YoutubeAskExchange {
    private final YoutubeAskExchange exchange;
    private final MeterRegistry meters;
    private final Runnable bootstrapConfirmed;

    YoutubeObservedAsk(YoutubeAskExchange exchange, MeterRegistry meters, Runnable bootstrapConfirmed) {
        this.exchange = exchange;
        this.meters = meters;
        this.bootstrapConfirmed = bootstrapConfirmed;
    }

    @Override public Reply checkPublicVideo(String videoId, Duration remaining) {
        return observe("metadata", () -> exchange.checkPublicVideo(videoId, remaining));
    }

    @Override public Reply bootstrap(String videoId, Duration remaining) {
        var reply = observe("bootstrap", () -> exchange.bootstrap(videoId, remaining));
        if (reply.outcome() == Outcome.OK) bootstrapConfirmed.run();
        return reply;
    }

    @Override public Reply ask(String videoId, String continuation, Duration remaining) {
        return observe("question", () -> exchange.ask(videoId, continuation, remaining));
    }

    private Reply observe(String stage, Supplier<Reply> call) {
        long start = System.nanoTime();
        var reply = call.get();
        record(meters, stage, reply.outcome(), start);
        return reply;
    }

    static void record(MeterRegistry meters, String stage, Enum<?> result, long start) {
        if (meters == null) return;
        meters.timer("pinpop.youtube.stage", "stage", stage, "outcome", result.name().toLowerCase(Locale.ROOT),
                "policy", YoutubeWorkerSession.POLICY_VERSION).record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }
}
