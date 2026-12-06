package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder.DecodedRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Projects the existing DB due time into visibility; never claims or advances a job. */
final class SqsEnrichmentDueTime {
    private final PlaceEnrichmentJobPersistencePort legacy;
    private final Supplier<NeutralEnrichmentJobPort> neutral;
    private final TransactionTemplate transaction;

    SqsEnrichmentDueTime(PlaceEnrichmentJobPersistencePort legacy,
            Supplier<NeutralEnrichmentJobPort> neutral, JdbcTransactionManager manager) {
        this.legacy = legacy;
        this.neutral = neutral;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setReadOnly(true);
        this.transaction.setTimeout(2);
    }

    int seconds(DecodedRequest request) {
        if (ConsumePlaceEnrichmentJobUseCase.SHARED.equals(request.profile())) return 0;
        return transaction.execute(status -> {
            if (ConsumePlaceEnrichmentJobUseCase.NEUTRAL.equals(request.profile())) {
                var repository = neutral.get();
                if (repository == null) return 60;
                var job = repository.find(request.jobId(), false);
                return job.isPresent() && job.get().requestedAt().equals(request.requestedAt())
                        ? remaining(repository.databaseNow(), job.get().nextAttemptAt()) : 0;
            }
            var job = legacy.find(request.jobId(), false);
            return job.isPresent() && job.get().requestedAt().equals(request.requestedAt())
                    ? remaining(legacy.databaseNow(), job.get().nextAttemptAt()) : 0;
        });
    }

    static int remaining(Instant now, Instant due) {
        if (due == null || !due.isAfter(now)) return 0;
        long millis = Duration.between(now, due).toMillis();
        return (int) Math.max(1, Math.min(43_200, (millis + 999) / 1_000));
    }
}
