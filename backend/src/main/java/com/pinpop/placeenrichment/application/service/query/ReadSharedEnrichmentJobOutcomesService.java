package com.pinpop.placeenrichment.application.service.query;

import java.util.List;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore;

public final class ReadSharedEnrichmentJobOutcomesService implements ReadSharedEnrichmentJobOutcomesUseCase {
    private final SharedEnrichmentJobOutcomeStore store;
    public ReadSharedEnrichmentJobOutcomesService(SharedEnrichmentJobOutcomeStore store) { this.store = store; }
    public List<Outcome> read(List<Link> links) {
        if (links == null || links.isEmpty() || links.size() > 50 || links.stream().distinct().count() != links.size())
            throw new IllegalArgumentException("invalid outcome query");
        return store.outcomes(links.stream().map(l->new SharedEnrichmentJobOutcomeStore.Link(l.epoch(),l.publicPlaceId(),l.jobId(),l.incarnation(),l.generation())).toList())
                .stream().map(o->{var l=o.link();return new Outcome(new Link(l.epoch(),l.publicPlaceId(),l.jobId(),l.incarnation(),l.generation()),o.found(),o.textStatus(),o.imageStatus(),o.terminalAt(),o.terminalReason(),o.retryAfter(),o.unresolvedProviderCall(),o.admittedAt(),o.executionStartedAt(),o.executionDeadline(),o.imagePublishedAt());}).toList();
    }
}
