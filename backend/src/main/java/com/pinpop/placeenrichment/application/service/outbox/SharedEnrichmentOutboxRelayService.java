package com.pinpop.placeenrichment.application.service.outbox;
import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import java.util.UUID;
public final class SharedEnrichmentOutboxRelayService implements RunPlaceEnrichmentOutboxRelayUseCase {
    private final SharedEnrichmentOutboxStore outbox;private final NeutralEnrichmentTransactions tx;private final PlaceEnrichmentMessagePublisherPort publisher;
    public SharedEnrichmentOutboxRelayService(SharedEnrichmentOutboxStore outbox,NeutralEnrichmentTransactions tx,PlaceEnrichmentMessagePublisherPort publisher){this.outbox=outbox;this.tx=tx;this.publisher=publisher;}
    public RelayResult runOnce(){
        UUID token=UUID.randomUUID();var rows=tx.write(()->outbox.claimMessages(token));int published=0,skipped=0,unknown=0;
        for(var row:rows){
            try{
                var result=publisher.publish(PlaceEnrichmentMessagePublisherPort.PublishRequest.shared(row.jobId(),row.requestedAt()).withTraceparent(row.originTraceparent()),PlaceEnrichmentMessagePublisherPort.Route.PRIMARY);
                if(result.confirmed()){if(tx.write(()->outbox.messagePublished(row.id(),token)))published++;else skipped++;}
                else unknown++;
            }catch(RuntimeException unavailable){unknown++;}
        }
        return new RelayResult(rows.size(),published,skipped,unknown);
    }
}
