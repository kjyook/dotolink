package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Common epoch/current-rights gate. Private-only callers keep their independent contract. */
public interface NeutralPlaceAccessUseCase {
    State state(UUID owner);
    default State readableState(UUID owner){throw new Rejected(Code.PLACE_CAPABILITY_UNAVAILABLE); }
    Binding bind(UUID owner,UUID epoch,Source source,List<String> fields);
    State require(UUID owner,UUID epoch,List<Binding> bindings,boolean producer);
    default State requireShared(UUID owner,UUID epoch,Binding binding,boolean producer){throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    enum Source { NAVER_LOCAL, NAVER_GEOCODE, NAVER_SERP_DISCOVERY, NAVER_BOOKMARK }
    record State(UUID dataEpoch,long generation,boolean producerEnabled,boolean rightsPurged) {
        public State { if(dataEpoch==null||generation<0)throw new IllegalArgumentException("invalid neutral state"); }
    }
    record Binding(Source source,String rightsProfileId,String rightsProfileDigest,List<String> effectiveFieldAllowlist,
            Instant validUntil,Instant retentionDeadline) {
        public Binding {
            if(source==null||rightsProfileId==null||rightsProfileId.isBlank()||rightsProfileId.length()>128
                    ||rightsProfileDigest==null||!rightsProfileDigest.matches("[0-9a-f]{64}")||validUntil==null||retentionDeadline==null)
                throw new IllegalArgumentException("invalid neutral rights binding");
            effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist);
            if(effectiveFieldAllowlist.isEmpty()||effectiveFieldAllowlist.size()>32
                    ||!effectiveFieldAllowlist.equals(effectiveFieldAllowlist.stream().distinct().sorted().toList()))
                throw new IllegalArgumentException("invalid neutral rights fields");
        }
        @Override public String toString(){return "NeutralRightsBinding[redacted]";}
    }
    enum Code { PLACE_DATA_EPOCH_CHANGED, PLACE_DATA_RIGHTS_UNAVAILABLE, PLACE_PRODUCER_UNAVAILABLE, PLACE_CAPABILITY_UNAVAILABLE }
    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code){super("neutral place access rejected");this.code=java.util.Objects.requireNonNull(code);}
        public Code code(){return code;}
    }
}
