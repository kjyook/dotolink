package com.pinpop.placeenrichment.application.service.query;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.*;
import java.time.Instant;
import java.util.*;
/** Implements placeidentity's public policy port. No private profile conversion. */
public final class SharedQueryInputPolicy implements QueryPolicy {
    private final SharedEnrichmentConfiguration config;private final boolean local;private final com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState state;
    public SharedQueryInputPolicy(SharedEnrichmentConfiguration config,boolean local){this(config,local,null);}
    public SharedQueryInputPolicy(SharedEnrichmentConfiguration config,boolean local,com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState state){this.config=config;this.local=local;this.state=state;}
    public boolean current(java.util.UUID epoch,Input input,Instant now){return current(input.queryRights(),now)&&(state==null||state.allowsInput(epoch,input.publicPlaceId(),input.queryRights(),now));}
    public Optional<QueryRights> pin(Instant now){if(!config.policyApplied())return Optional.empty();return config.policy().filter(p->p.localQueryInput().active(now)).flatMap(p->{
        var grant=p.localQueryInput();if(local&&grant.retentionLimit().mode()!=com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.Mode.NONE)return Optional.empty();
        return Optional.of(new QueryRights(p.digest(),now,grant.useUntil(),grant.retentionLimit().deadline(now)));
    });}
    public boolean current(QueryRights pin,Instant now){if(pin==null||!pin.active(now))return false;Instant revoked=config.inputRevokedBefore();if(revoked!=null&&!pin.usedAt().isAfter(revoked))return false;
        return config.policy().filter(p->p.localQueryInput().active(now)).filter(p->!local||p.localQueryInput().retentionLimit().mode()==com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.Mode.NONE).filter(p->com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.before(now,p.localQueryInput().displayUntil(pin.usedAt()))).isPresent();}
}
