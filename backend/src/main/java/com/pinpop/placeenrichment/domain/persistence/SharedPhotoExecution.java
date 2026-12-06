package com.pinpop.placeenrichment.domain.persistence;
import java.time.*;
import java.util.UUID;
/** Persisted execution policy. A legacy job never inherits new limits from the current binary. */
public final class SharedPhotoExecution {
    public static final String POLICY="shared-photo-reliability.v1";
    public static final String SCOPED_POLICY="shared-photo-reliability.v2";
    public static final String DEFERRED_POLICY="shared-photo-reliability.v3";
    public static final Duration TOTAL=Duration.ofMinutes(20),IMAGES=Duration.ofMinutes(10),ACQUISITION=Duration.ofSeconds(60),CANDIDATE=Duration.ofSeconds(30);
    private SharedPhotoExecution(){}
    public static boolean reliable(String policy){if(policy==null)return false;if(!POLICY.equals(policy)&&!SCOPED_POLICY.equals(policy)&&!DEFERRED_POLICY.equals(policy))throw new IllegalArgumentException("unsupported shared photo policy");return true;}
    public static void validate(String policy,String kind,UUID snapshot,Instant terminal,Instant requested,Instant deadline,String text){
        boolean current=reliable(policy);
        if(!current?(kind!=null||snapshot!=null):(!"FULL".equals(kind)&&!"PHOTO_REPAIR".equals(kind)
            ||"FULL".equals(kind)&&snapshot!=null||"PHOTO_REPAIR".equals(kind)&&(!java.util.Set.of("READY","PARTIAL").contains(text)||snapshot==null&&terminal==null)))
            throw new IllegalArgumentException("invalid shared photo execution");
        if(current&&!DEFERRED_POLICY.equals(policy)&&!requested.plus(TOTAL).equals(deadline))throw new IllegalArgumentException("invalid shared photo deadline");
    }
    public static Duration remaining(Instant deadline,Instant now,Duration stage){var remaining=Duration.between(now,deadline);return remaining.isNegative()?Duration.ZERO:remaining.compareTo(stage)<0?remaining:stage;}
}
