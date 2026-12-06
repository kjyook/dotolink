package com.pinpop.placeenrichment.domain.persistence;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
/** Operations consumed by the acquisition pipeline. Legacy and shared policies retain separate codecs. */
public interface EnrichmentSourceAuthority {
    Source source();
    boolean activeAt(Instant now);
    List<Capability> capabilities();
    List<String> fieldAllowlist();
    boolean permits(Capability operation, Collection<String> fields, Instant now);
    boolean permitsQuery(Collection<String> fields, Instant now);
    boolean permitsDerived(String output, Instant now);
}
