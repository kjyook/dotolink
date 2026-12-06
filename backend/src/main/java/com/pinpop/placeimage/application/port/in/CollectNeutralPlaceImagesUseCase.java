package com.pinpop.placeimage.application.port.in;

import java.net.URI;
import java.time.Duration;
import java.util.*;

/** Terminal-only neutral image collection. Original URLs have only delivery-local ownership. */
public interface CollectNeutralPlaceImagesUseCase {
    void collect(Request request,Authority authority);
    /** URL-free recovery of expired claims; false means a current claim still owns settlement. */
    boolean reconcile(UUID ownerId,UUID epoch,UUID bindingId,UUID jobId);
    interface Authority { void check(Duration remaining,Set<UUID> sourceUseIds); }
    enum StopReason { CAPABILITY_EXPIRED, STALE_TARGET, CANCELLED }
    final class Stop extends RuntimeException {
        private final StopReason reason;
        public Stop(StopReason reason){super(reason.name(),null,false,false);this.reason=reason;}
        public StopReason reason(){return reason;}
    }
    record Request(UUID ownerId,UUID epoch,UUID bindingId,UUID jobId,List<Candidate> candidates) implements AutoCloseable {
        public Request {Objects.requireNonNull(ownerId);Objects.requireNonNull(epoch);Objects.requireNonNull(bindingId);Objects.requireNonNull(jobId);
            candidates=List.copyOf(candidates);if(candidates.size()>8)throw new IllegalArgumentException("image candidate cap");}
        @Override public void close(){candidates.forEach(Candidate::close);}
        @Override public String toString(){return "NeutralImageRequest[redacted]";}
    }
    final class Candidate implements AutoCloseable {
        private URI url;private final UUID sourceUseId;private final int order;private final String origin,pageDigest;
        public Candidate(URI url,UUID sourceUseId,int order,String origin,String pageDigest){
            this.url=Objects.requireNonNull(url);this.sourceUseId=Objects.requireNonNull(sourceUseId);this.order=order;
            this.origin=Objects.requireNonNull(origin);this.pageDigest=Objects.requireNonNull(pageDigest);
            if(order<1||order>8)throw new IllegalArgumentException("image order");
        }
        public URI url(){return url;}public UUID sourceUseId(){return sourceUseId;}public int order(){return order;}
        public String origin(){return origin;}public String pageDigest(){return pageDigest;}
        @Override public void close(){url=null;}
        @Override public String toString(){return "NeutralImageCandidate[redacted]";}
    }
}
