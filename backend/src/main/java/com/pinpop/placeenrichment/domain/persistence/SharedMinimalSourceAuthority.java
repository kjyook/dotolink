package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** V4-only raw model permission. The existing policy codec/digest and legacy authorities do not change. */
public record SharedMinimalSourceAuthority(SharedEnrichmentSourceProfile policy) implements EnrichmentSourceAuthority {
    public SharedMinimalSourceAuthority{Objects.requireNonNull(policy);}
    private SharedJointSourceAuthority projected(){return new SharedJointSourceAuthority(policy);}
    public Source source(){return policy.source();}
    public boolean activeAt(Instant now){return projected().activeAt(now);}
    public List<Capability> capabilities(){return projected().capabilities();}
    public List<String> fieldAllowlist(){
        var fields=new ArrayList<>(projected().fieldAllowlist());
        if(source()==Source.NAVER_PUBLIC_HTML)fields.add("htmlDocument");
        return List.copyOf(fields);
    }
    public boolean permits(Capability operation,Collection<String> fields,Instant now){
        if(!fieldAllowlist().containsAll(fields))return false;
        if(fields.contains("htmlDocument")&&(source()!=Source.NAVER_PUBLIC_HTML||operation!=Capability.MODEL_INPUT))return false;
        var projectedFields=new HashSet<>(fields);projectedFields.remove("htmlDocument");
        return projected().permits(operation,projectedFields,now);
    }
    public boolean permitsQuery(Collection<String> fields,Instant now){return projected().permitsQuery(fields,now);}
    public boolean permitsDerived(String output,Instant now){return projected().permitsDerived(output,now);}
    @Override public String toString(){return "SharedMinimalSourceAuthority[redacted]";}
}
