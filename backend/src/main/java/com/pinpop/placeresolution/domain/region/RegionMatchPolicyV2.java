package com.pinpop.placeresolution.domain.region;

import java.util.regex.Pattern;


/** Address-only candidates require a grounded street/lot number, in addition to region checks. */
public final class RegionMatchPolicyV2 {
    private static final Pattern ROAD = Pattern.compile("([가-힣A-Za-z0-9·]+(?:대로|로|길))\\s+(\\d+(?:-\\d+)?)(?=\\s|$)");
    private static final Pattern LOT = Pattern.compile("([가-힣0-9]+(?:동|읍|면|리))\\s+(산\\s*)?(\\d+(?:-\\d+)?)(?=\\s|$)");
    private RegionMatchPolicyV2() { }
    public enum Decision { RETAIN, REGION_ADDRESS_CONFLICT, REGION_MISMATCH, REGION_UNVERIFIABLE }
    public static Decision decide(EffectiveRegionResolverV2.Resolution region,
            boolean addressOnly, String source, String lot, String road) {
        if (!addressOnly) {
            String lotRegion = firstLevel(lot), roadRegion = firstLevel(road);
            if (lotRegion != null && roadRegion != null && !lotRegion.equals(roadRegion))
                return Decision.REGION_ADDRESS_CONFLICT;
            String expected = region.effectiveRegion() == null ? null : region.effectiveRegion().canonicalFirstLevel();
            if (expected != null && (lotRegion != null && !expected.equals(lotRegion)
                    || roadRegion != null && !expected.equals(roadRegion))) return Decision.REGION_MISMATCH;
            return Decision.RETAIN;
        }
        var decision = RegionMatchPolicyV1.decide(region.matcherRegion(), lot, road, source);
        if (!decision.retained()) return switch (decision) {
            case REGION_ADDRESS_CONFLICT -> Decision.REGION_ADDRESS_CONFLICT;
            case REGION_MISMATCH -> Decision.REGION_MISMATCH;
            default -> Decision.REGION_UNVERIFIABLE;
        };
        String identity = identity(source);
        if (identity == null) return Decision.REGION_UNVERIFIABLE;
        return identity.equals(identity(road)) || identity.equals(identity(lot))
                ? Decision.RETAIN : Decision.REGION_MISMATCH;
    }
    public static RegionMatchPolicyV1.CandidateRegionMatch grade(EffectiveRegionResolverV2.Resolution region,
            boolean addressOnly, String lot, String road) {
        if (region.effectiveRegion() == null) return RegionMatchPolicyV1.CandidateRegionMatch.NOT_CONSTRAINED;
        boolean verified = addressOnly ? region.effectiveRegion().canonical()
                : firstLevel(lot) != null || firstLevel(road) != null;
        return verified ? RegionMatchPolicyV1.CandidateRegionMatch.VERIFIED : RegionMatchPolicyV1.CandidateRegionMatch.UNVERIFIED;
    }
    private static String firstLevel(String address) {
        return RegionConstraintV1.parse(address).map(RegionConstraintV1::canonicalFirstLevel).orElse(null);
    }
    private static String identity(String value) {
        if (value == null) return null;
        String normalized = EffectiveRegionResolverV2.normalize(value);
        var road = ROAD.matcher(normalized);
        if (road.find()) return "ROAD:" + road.group(1) + ":" + road.group(2);
        var lot = LOT.matcher(normalized);
        return lot.find() ? "LOT:" + lot.group(1) + ":" + (lot.group(2) == null ? "" : "산") + lot.group(3) : null;
    }
}
