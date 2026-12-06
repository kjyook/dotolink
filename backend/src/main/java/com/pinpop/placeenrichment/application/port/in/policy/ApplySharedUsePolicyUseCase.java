package com.pinpop.placeenrichment.application.port.in.policy;
import com.pinpop.placeenrichment.domain.persistence.SharedUsePolicy;
/** Explicit operator command. Ordinary API/Worker startup never receives this authority. */
public interface ApplySharedUsePolicyUseCase {
    void prepare(long expectedRevision,SharedUsePolicy target);
    void activate(long expectedRevision,String targetDigest);
}
