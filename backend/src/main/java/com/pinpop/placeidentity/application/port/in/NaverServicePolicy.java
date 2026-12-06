package com.pinpop.placeidentity.application.port.in;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;

/** Server-owned processing policy. EPOCH is an explicit non-expiry marker, never a future license date. */
public final class NaverServicePolicy {
    public static final Instant NO_EXPIRY=Instant.EPOCH;
    private NaverServicePolicy() { }
    public static List<String> fields(Source source) {
        return switch(source) {
            case NAVER_LOCAL -> PROJECTION_FIELDS.stream().sorted().toList();
            case NAVER_GEOCODE -> List.of("coordinate","lotAddress","roadAddress");
            case NAVER_BOOKMARK -> List.of();
            case NAVER_SERP_DISCOVERY -> List.of("externalAlias","lotAddress","name","observedPlaceUrl","roadAddress");
        };
    }
    public static String id(Source source){return "PINPOP_NAVER_SERVICE_V1_"+source.name();}
    public static String digest(Source source) {
        String canonical="pinpop.naver.service.v1\n"+source.name()+"\n"+String.join(",",fields(source));
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException unavailable){throw new IllegalStateException("SHA-256 unavailable",unavailable);}
    }
    public static RightsBinding bind(Source source,List<String> requested) {
        var values=requested.stream().distinct().sorted().toList();
        if(values.isEmpty()||!fields(source).containsAll(values))throw new IllegalArgumentException("invalid Naver policy fields");
        return new RightsBinding(source,id(source),digest(source),values,NO_EXPIRY,NO_EXPIRY);
    }
    public static boolean permits(RightsBinding binding) {
        return binding!=null&&binding.source()!=Source.NAVER_BOOKMARK&&NO_EXPIRY.equals(binding.validUntil())&&NO_EXPIRY.equals(binding.retentionDeadline())
            &&id(binding.source()).equals(binding.rightsProfileId())&&digest(binding.source()).equals(binding.rightsProfileDigest())
            &&!binding.effectiveFieldAllowlist().isEmpty()&&fields(binding.source()).containsAll(binding.effectiveFieldAllowlist());
    }
    public static boolean active(RightsBinding binding,Instant now) {
        Objects.requireNonNull(now);
        return binding.source()!=Source.NAVER_BOOKMARK&&(permits(binding)||(!NO_EXPIRY.equals(binding.validUntil())&&!NO_EXPIRY.equals(binding.retentionDeadline())
            &&now.isBefore(binding.validUntil())&&now.isBefore(binding.retentionDeadline())));
    }
    public static Instant cap(RightsBinding binding,Instant upper) {
        if(permits(binding))return upper;
        return min(upper,min(binding.validUntil(),binding.retentionDeadline()));
    }
    public static Instant storageDeadline(List<RightsBinding> bindings,boolean retention) {
        if(bindings.isEmpty())throw new IllegalArgumentException("empty Naver policy bindings");
        if(bindings.stream().allMatch(NaverServicePolicy::permits))return NO_EXPIRY;
        return bindings.stream().filter(b->!permits(b)).map(b->retention?b.retentionDeadline():b.validUntil()).min(Instant::compareTo).orElseThrow();
    }
    private static Instant min(Instant a,Instant b){return a.isBefore(b)?a:b;}
}
