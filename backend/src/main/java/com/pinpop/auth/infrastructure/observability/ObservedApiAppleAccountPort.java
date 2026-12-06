package com.pinpop.auth.infrastructure.observability;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation.*;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;

/** Day-zero Apple revocation uses the initiating channel and a closed provider reason. */
public final class ObservedApiAppleAccountPort implements AppleAccountProviderPort {
    private final AppleAccountProviderPort delegate;
    private final Supplier<WithdrawalObservationContext> contexts;
    private final SafeAuthObservationRecorder observations;
    public ObservedApiAppleAccountPort(AppleAccountProviderPort delegate,
            Supplier<WithdrawalObservationContext> contexts, AuthObservationPort observations) {
        this.delegate=delegate; this.contexts=contexts; this.observations=new SafeAuthObservationRecorder(observations);
    }
    @Override public GrantResult checkGrant(String token, CanonicalAppleSubject subject, Instant now) {
        return this.delegate.checkGrant(token, subject, now);
    }
    @Override public Revocation revoke(String token, Instant now, Duration timeout) {
        long started=System.nanoTime();
        Revocation result=this.delegate.revoke(token,now,timeout);
        try {
        WithdrawalObservationContext context=this.contexts.get();
        var entry=context==null?null:context.current();
        if(entry!=null) {
            this.observations.record(entry.channel(),Stage.WITHDRAWAL,
                    result==Revocation.COMPLETED?Outcome.SUCCESS:Outcome.RETRYABLE_FAILURE,
                    result==Revocation.COMPLETED?Reason.NONE:result==Revocation.UNAVAILABLE?Reason.PROVIDER_UNAVAILABLE:Reason.UNEXPECTED,
                    "apple",started);
            entry.markProviderObserved();
        }
        } catch (RuntimeException ignored) { /* Telemetry cannot change a committed withdrawal result. */ }
        return result;
    }
}
