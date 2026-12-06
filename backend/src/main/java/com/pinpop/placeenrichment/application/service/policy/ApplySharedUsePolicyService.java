package com.pinpop.placeenrichment.application.service.policy;
import com.pinpop.placeenrichment.application.port.in.policy.ApplySharedUsePolicyUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.SharedUsePolicy;
/** Settlement is supplied by the explicit runtime; this command never retries a CAS or dispatches work. */
public final class ApplySharedUsePolicyService implements ApplySharedUsePolicyUseCase {
    private final SharedUsePolicyState state;private final NeutralEnrichmentTransactions tx;
    public ApplySharedUsePolicyService(SharedUsePolicyState state,NeutralEnrichmentTransactions tx){this.state=state;this.tx=tx;}
    public void prepare(long expected,SharedUsePolicy target){tx.write(()->{state.prepare(expected,target);return true;});}
    public void activate(long expected,String digest){tx.write(()->{state.activate(expected,digest);return true;});}
}
