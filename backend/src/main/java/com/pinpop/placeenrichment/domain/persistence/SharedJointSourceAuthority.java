package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** New execution authority only; the persisted shared profile codec/digest remains unchanged. */
public record SharedJointSourceAuthority(SharedEnrichmentSourceProfile policy) implements EnrichmentSourceAuthority {
    public SharedJointSourceAuthority{Objects.requireNonNull(policy);}
    public Source source(){return policy.source();}
    public boolean activeAt(Instant now){return policy.activeAt(now);}
    public List<Capability> capabilities(){return policy.capabilities();}
    public List<String> fieldAllowlist(){var fields=new ArrayList<>(policy.fieldAllowlist());fields.add("introduction");return List.copyOf(fields);}
    public boolean permits(Capability operation,Collection<String> fields,Instant now){
        if(!fieldAllowlist().containsAll(fields))return false;
        if(fields.contains("introduction")&&(operation==Capability.FETCH_IMAGE||operation==Capability.PERSIST_IMAGE))return false;
        var legacy=new HashSet<>(fields);legacy.remove("introduction");
        return policy.permits(operation,legacy,now);
    }
    public boolean permitsQuery(Collection<String> fields,Instant now){return policy.permitsQuery(fields,now);}
    public boolean permitsDerived(String output,Instant now){return policy.permitsDerived(output,now);}
    @Override public String toString(){return "SharedJointSourceAuthority[redacted]";}
}
