package com.pinpop.placeenrichment.domain.persistence;

import com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion;

/** Closed INSERT-only execution profile; each pending job retains its exact historical choice. */
public final class SharedJointExecution {
    public static final String PROFILE="naver-direct-joint.v3", MINIMAL_PROFILE="naver-direct-joint.v2", LEGACY_PROFILE="naver-direct-joint.v1";
    private SharedJointExecution(){}
    public static NaverParserVersion version(String profile){
        if(profile==null)return NaverParserVersion.V2;
        if(LEGACY_PROFILE.equals(profile))return NaverParserVersion.V3;
        if(MINIMAL_PROFILE.equals(profile))return NaverParserVersion.V4;
        if(PROFILE.equals(profile))return NaverParserVersion.V5;
        throw new IllegalArgumentException("unsupported shared execution profile");
    }
    public static boolean joint(String profile){return version(profile).joint();}
    public static EnrichmentSourceAuthority authority(SharedEnrichmentSourceProfile policy,String profile){
        return switch(version(profile)){
            case V4, V5 -> new SharedMinimalSourceAuthority(policy);
            case V3 -> new SharedJointSourceAuthority(policy);
            default -> policy;
        };
    }
}
