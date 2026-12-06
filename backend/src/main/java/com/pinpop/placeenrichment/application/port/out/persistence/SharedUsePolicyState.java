package com.pinpop.placeenrichment.application.port.out.persistence;
import com.pinpop.placeenrichment.domain.persistence.SharedUsePolicy;
import java.time.Instant;
/** Explicit apply is separate from ordinary API/Worker startup. */
public interface SharedUsePolicyState {
    record Snapshot(long revision,SharedUsePolicy active,SharedUsePolicy pending,Instant inputRevokedBefore){}
    Snapshot read();
    default Snapshot current(){return read();}
    default boolean allowsInput(java.util.UUID epoch,java.util.UUID publicId,com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.QueryRights pin,Instant now){return true;}
    interface InputReadScope extends AutoCloseable { @Override void close(); }
    /** One policy snapshot for the current guarded recommendation read transaction. */
    default InputReadScope recommendationReadScope(){return ()->{};}
    /** Read-only bounded prefetch. Exact per-pin checks remain authoritative inside the scope. */
    default InputReadScope inputReadScope(java.util.UUID epoch,java.util.List<java.util.UUID> ids){return ()->{};}
    void prepare(long expectedRevision,SharedUsePolicy target);
    void activate(long expectedRevision,String targetDigest);
}
