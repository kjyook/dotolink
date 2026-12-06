package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

public final class YoutubeAskAcquisitionService implements YoutubeAskAcquisitionUseCase {
    private final YoutubeAskExchange exchange;
    private final YoutubeAskExchange.ReadPlaces places;
    private final YoutubeAskExchange.NormalizeText normalizer;
    private final LongSupplier nanoTime;

    public YoutubeAskAcquisitionService(YoutubeAskExchange exchange, YoutubeAskExchange.ReadPlaces places,
                                        YoutubeAskExchange.NormalizeText normalizer, LongSupplier nanoTime) {
        this.exchange = Objects.requireNonNull(exchange);
        this.places = Objects.requireNonNull(places);
        this.normalizer = normalizer;
        this.nanoTime = Objects.requireNonNull(nanoTime);
    }

    @Override
    public Result acquire(Command command) {
        long deadline = nanoTime.getAsLong() + command.budget().toNanos();
        try {
            var access = exchange.checkPublicVideo(command.videoId(), reserve(command, Stage.METADATA, deadline));
            requireSuccess(access);
            var bootstrap = exchange.bootstrap(command.videoId(), reserve(command, Stage.BOOTSTRAP, deadline));
            requireSuccess(bootstrap);
            var answer = exchange.ask(command.videoId(), bootstrap.value(), reserve(command, Stage.QUESTION, deadline));
            requireSuccess(answer);

            requireUnrestrictedAccess(command);
            check(command, deadline);
            var parsed = places.read(answer.value());
            if (parsed.kind() == YoutubeAskExchange.Kind.NEEDS_NORMALIZATION && normalizer != null) {
                Duration budget = reserve(command, Stage.NORMALIZATION, deadline);
                String normalized = normalizer.normalize(answer.value(), budget);
                check(command, deadline);
                parsed = places.readNormalized(answer.value(), normalized);
            }
            requireUnrestrictedAccess(command);
            check(command, deadline);
            Status status = switch (parsed.kind()) {
                case PLACES -> Status.PLACES;
                case PARTIAL -> Status.PARTIAL;
                case NO_PLACES -> Status.NO_PLACES;
                case INCOMPLETE, NEEDS_NORMALIZATION -> Status.INSUFFICIENT_CONTENT;
            };
            return new Result(status, parsed.rows().stream()
                    .map(row -> new Place(row.name(), row.branchHint(), row.region(), row.addressHint(),
                            row.keywords(), row.summary(), VisitType.valueOf(row.visitType())))
                    .toList());
        } catch (Stopped stopped) {
            return new Result(stopped.status, List.of());
        }
    }

    private Duration reserve(Command command, Stage stage, long deadline) throws Stopped {
        check(command, deadline);
        if (stage != Stage.METADATA) requireUnrestrictedAccess(command);
        if (!command.reserve().test(stage)) {
            throw new Stopped(Status.UNAVAILABLE);
        }
        if (stage != Stage.METADATA) requireUnrestrictedAccess(command);
        return check(command, deadline);
    }

    private static void requireUnrestrictedAccess(Command command) throws Stopped {
        if (!command.unrestrictedAccess().getAsBoolean()) {
            throw new Stopped(Status.UNSUPPORTED);
        }
    }

    private Duration check(Command command, long deadline) throws Stopped {
        if (Thread.currentThread().isInterrupted() || command.cancelled().getAsBoolean()) {
            throw new Stopped(Status.CANCELLED);
        }
        if (!command.authorized().getAsBoolean()) {
            throw new Stopped(Status.NOT_AUTHORIZED);
        }
        long remaining = deadline - nanoTime.getAsLong();
        if (remaining <= 0) {
            throw new Stopped(Status.DEADLINE);
        }
        return Duration.ofNanos(remaining);
    }

    private static void requireSuccess(YoutubeAskExchange.Reply reply) throws Stopped {
        switch (reply.outcome()) {
            case OK -> { }
            case UNSUPPORTED -> throw new Stopped(Status.UNSUPPORTED);
            case SESSION_EXPIRED -> throw new Stopped(Status.SESSION_EXPIRED);
            case RATE_LIMITED -> throw new Stopped(Status.RATE_LIMITED);
            case UNAVAILABLE -> throw new Stopped(Status.UNAVAILABLE);
            case OUTCOME_UNKNOWN -> throw new Stopped(Status.OUTCOME_UNKNOWN);
            case INCOMPLETE -> throw new Stopped(Status.INSUFFICIENT_CONTENT);
        }
    }

    private static final class Stopped extends Exception {
        private final Status status;

        private Stopped(Status status) {
            super(null, null, false, false);
            this.status = status;
        }
    }
}
