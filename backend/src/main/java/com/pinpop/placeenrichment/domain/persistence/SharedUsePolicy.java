package com.pinpop.placeenrichment.domain.persistence;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;
public record SharedUsePolicy(Grant localQueryInput,List<SharedEnrichmentSourceProfile> sources) {
    public static final String SCHEMA="shared-enrichment-policy.v1";
    public SharedUsePolicy {Objects.requireNonNull(localQueryInput);if(localQueryInput.collect())throw new IllegalArgumentException("invalid shared input policy");sources=List.copyOf(sources);if(sources.size()!=2||sources.stream().map(SharedEnrichmentSourceProfile::source).distinct().count()!=2)throw new IllegalArgumentException("invalid shared policy");}
    public String digest(){return SharedEnrichmentSourceProfile.digest(localQueryInput.toString()+sources.stream().sorted(Comparator.comparing(p->p.source().name())).map(SharedEnrichmentSourceProfile::revisionDigest).toList());}
    @Override public String toString(){return "SharedUsePolicy[redacted]";}
}
