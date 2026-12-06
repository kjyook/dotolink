package com.pinpop.placeenrichment.application.service.outbox;

import java.util.UUID;
import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;

/** The same relay tick and broker topology, with a separate immutable neutral envelope. */
public final class NeutralEnrichmentOutboxRelayService implements RunPlaceEnrichmentOutboxRelayUseCase {
    private final NeutralEnrichmentOutboxPort outbox;
    private final NeutralEnrichmentTransactions transactions;
    private final PlaceEnrichmentMessagePublisherPort publisher;
    public NeutralEnrichmentOutboxRelayService(NeutralEnrichmentOutboxPort outbox,NeutralEnrichmentTransactions transactions,
            PlaceEnrichmentMessagePublisherPort publisher) {this.outbox=outbox;this.transactions=transactions;this.publisher=publisher;}
    @Override public RelayResult runOnce() {
        UUID token=UUID.randomUUID();var claims=transactions.write(()->outbox.claimBatch(token));
        int published=0,skipped=0,unconfirmed=0;
        for(var claim:claims) {
            var renewed=transactions.write(()->outbox.renew(claim.outboxId(),token));
            if(renewed.isEmpty()){skipped++;continue;}
            var value=renewed.get();PlaceEnrichmentMessagePublisherPort.PublishResult result;
            try {result=publisher.publish(PlaceEnrichmentMessagePublisherPort.PublishRequest.neutral(value.jobId(),value.requestedAt()).withTraceparent(value.originTraceparent()),PlaceEnrichmentMessagePublisherPort.Route.PRIMARY);}
            catch(RuntimeException unknown){result=PlaceEnrichmentMessagePublisherPort.PublishResult.PUBLISH_UNKNOWN;}
            if(result.confirmed()) {
                if(transactions.write(()->outbox.published(value.outboxId(),token)))published++;else skipped++;
            } else unconfirmed++;
        }
        return new RelayResult(claims.size(),published,skipped,unconfirmed);
    }
}
