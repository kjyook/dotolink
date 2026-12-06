package com.pinpop.placeenrichment.bootstrap.neutral;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import java.util.*;
import org.springframework.core.env.Environment;
/** Settings are independent of legacy licenses. Bad or absent authority closes admission only. */
public final class SharedEnrichmentSettings implements SharedEnrichmentConfiguration {
    private final Environment env;
    private final com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies;
    public SharedEnrichmentSettings(Environment env){this(env,null);}
    public SharedEnrichmentSettings(Environment env,com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies){this.env=env;this.policies=policies;}
    private Optional<SharedUsePolicy> configured(){try{return Optional.of(new SharedEnrichmentJsonCodec().readPolicy(env.getProperty("pinpop.shared-place-enrichment.policy","")));}catch(IllegalArgumentException invalid){return Optional.empty();}}
    public Optional<SharedUsePolicy> policy(){if(policies==null)return configured();try {var state=policies.current();return Optional.ofNullable(state.pending()==null?state.active():restrict(state.active(),state.pending()));}catch(RuntimeException unavailable){if(env.matchesProfiles("worker"))throw storageUnavailable(unavailable);return Optional.empty();}}
    private static SharedUsePolicy restrict(SharedUsePolicy active,SharedUsePolicy target){
        if(active==null)return target;
        // Pending target may only restrict: old source pins are additionally checked at every boundary.
        var sources=new ArrayList<SharedEnrichmentSourceProfile>();
        for(var p:active.sources()){var t=target.sources().stream().filter(v->v.source()==p.source()).findFirst().orElseThrow();sources.add(new SharedEnrichmentSourceProfile(p.source(),intersection(p.information(),t.information()),intersection(p.images(),t.images())));}
        return new SharedUsePolicy(intersection(active.localQueryInput(),target.localQueryInput()),sources);
    }
    private static SharedEnrichmentSourceProfile.Grant intersection(SharedEnrichmentSourceProfile.Grant a,SharedEnrichmentSourceProfile.Grant b){
        if(a.use()!=SharedEnrichmentSourceProfile.Use.ENABLED)return a;if(b.use()!=SharedEnrichmentSourceProfile.Use.ENABLED)return b;
        var ra=a.retentionLimit();var rb=b.retentionLimit();
        if(ra.mode()==SharedEnrichmentSourceProfile.Mode.NONE)ra=rb;
        else if(rb.mode()!=SharedEnrichmentSourceProfile.Mode.NONE&&!ra.equals(rb)){
            if(ra.mode()==rb.mode())ra=ra.mode()==SharedEnrichmentSourceProfile.Mode.UNTIL?(ra.at().isBefore(rb.at())?ra:rb):(ra.seconds()<rb.seconds()?ra:rb);
            // Mixed finite constraints are enforced on durable source-use rows during prepare.
        }
        return new SharedEnrichmentSourceProfile.Grant(a.use(),a.collect()&&b.collect(),SharedEnrichmentSourceProfile.min(a.useUntil(),b.useUntil()),ra);
    }
    public boolean readPolicyMismatch(){try{var local=configured();if(local.isEmpty())return true;if(policies==null)return false;var state=policies.current();String digest=local.get().digest();return !(state.active()!=null&&state.active().digest().equals(digest)||state.pending()!=null&&state.pending().digest().equals(digest));}catch(RuntimeException unavailable){if(env.matchesProfiles("worker"))throw storageUnavailable(unavailable);return true;}}
    public boolean policyApplied(){if(policies==null)return configured().isPresent();try {var s=policies.current();return s.pending()==null&&s.active()!=null&&configured().filter(p->p.digest().equals(s.active().digest())).isPresent();}catch(RuntimeException unavailable){if(env.matchesProfiles("worker"))throw storageUnavailable(unavailable);return false;}}
    public java.time.Instant inputRevokedBefore(){try{return policies==null?null:policies.current().inputRevokedBefore();}catch(RuntimeException failure){if(env.matchesProfiles("worker"))throw storageUnavailable(failure);throw failure;}}
    private RuntimeException storageUnavailable(RuntimeException failure){
        if(failure instanceof com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable)return failure;
        if(failure instanceof org.springframework.dao.DataAccessException || failure instanceof org.springframework.transaction.TransactionException)
            return WorkerSharedEnrichmentTransactions.unavailable(failure);
        return new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable(
            com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,failure);
    }
    private boolean flag(String name){return "true".equals(env.getProperty(name,"false"));}
    public boolean queryEnabled(){return flag("pinpop.shared-place-enrichment.enabled");}
    public boolean admissionEnabled(){return queryEnabled() && policyApplied() && flag("pinpop.place-enrichment.scheduling-enabled") &&
        flag("pinpop.place-enrichment.naver-direct-admission-enabled");}
    public boolean deferredAdmissionEnabled(){return admissionEnabled() || workerEnabled() &&
        flag("pinpop.saved-place-card.enrichment-intents.drainer-enabled");}
    public boolean workerEnabled(){return queryEnabled() && policyApplied() && flag("pinpop.place-enrichment.consumer-enabled") && flag("pinpop.place-enrichment.naver-direct-worker-enabled");}
    public boolean relayEnabled(){return flag("pinpop.place-enrichment.relay-enabled");}
    public boolean imageCollectionEnabled(){return flag("pinpop.place-images.collection-enabled");}
    public List<SharedEnrichmentSourceProfile> profiles(){
        var values=policy().map(SharedUsePolicy::sources).orElse(List.of());
        if(!"LOCAL_VOLUME".equals(env.getProperty("PINPOP_SHARED_IMAGE_STORAGE_MODE","")))return values;
        return values.stream().map(p->new SharedEnrichmentSourceProfile(p.source(),local(p.information()),local(p.images()))).toList();
    }
    private static SharedEnrichmentSourceProfile.Grant local(SharedEnrichmentSourceProfile.Grant g){return g.retentionLimit()!=null&&g.retentionLimit().mode()!=SharedEnrichmentSourceProfile.Mode.NONE?new SharedEnrichmentSourceProfile.Grant(g.use(),false,g.useUntil(),g.retentionLimit()):g;}
    public Optional<NeutralEnrichmentBudget> budget(){
        try{return Optional.of(new NeutralEnrichmentJsonCodec().readBudget(env.getProperty("pinpop.place-enrichment.naver-direct-budget","")));}
        catch(IllegalArgumentException unavailable){return Optional.empty();}
    }
    @Override public String toString(){return "SharedEnrichmentSettings[redacted]";}
}
