package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import java.time.Instant;
import java.util.*;

/** Every live provider projection linked to a card participates in reads and retained mutation receipts. */
final class NeutralCardRights {
    private NeutralCardRights() { }
    static List<NeutralPlacePersistenceStore.Right> all(NeutralPlacePersistenceStore store,UUID owner,NeutralPlacePersistenceStore.Card card){
        return combine(card, store.linkedRights(owner, card.cardId()));
    }
    static List<NeutralPlacePersistenceStore.Right> visible(NeutralPlacePersistenceStore store, UUID owner,
            NeutralPlacePersistenceStore.Card card, SocialSourceContract contract) {
        return combine(card, store.linkedRights(owner, card.cardId(), contract));
    }
    private static List<NeutralPlacePersistenceStore.Right> combine(NeutralPlacePersistenceStore.Card card,
            List<List<NeutralPlacePersistenceStore.Right>> sources) {
        var values=new ArrayList<NeutralPlacePersistenceStore.Right>();append(values,card.rights());
        for(var rights:sources)append(values,rights);
        var groups=new LinkedHashMap<Key,TreeSet<String>>();
        for(var right:values)groups.computeIfAbsent(new Key(right.source(),right.rightsProfileId(),right.rightsProfileDigest(),right.validUntil(),right.retentionDeadline()),ignored->new TreeSet<>()).addAll(right.effectiveFieldAllowlist());
        // One current revision per source; an old revision must never be replaced by a newer grant.
        if(groups.size()>3||groups.keySet().stream().map(Key::source).distinct().count()!=groups.size())throw unavailable();
        return groups.entrySet().stream().map(entry->{var k=entry.getKey();return new NeutralPlacePersistenceStore.Right(k.source(),k.id(),k.digest(),List.copyOf(entry.getValue()),k.valid(),k.retention());}).toList();
    }
    private static void append(List<NeutralPlacePersistenceStore.Right> values,List<NeutralPlacePersistenceStore.Right> rights){if(rights.isEmpty())throw unavailable();values.addAll(rights);}
    private static NeutralPlaceAccessUseCase.Rejected unavailable(){return new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    private record Key(String source,String id,String digest,Instant valid,Instant retention) { }
}
