package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Source evidence constrains named searches only at the explicit first administrative level. */
public final class EffectiveRegionResolverV2 {
    public static final String POLICY_VERSION = "korean-first-level-region-v1";
    private static final Pattern ADMIN = Pattern.compile("[가-힣0-9]+(?:시|군|구|읍|면|동)");
    private EffectiveRegionResolverV2() { }

    public static Resolution resolve(String collection, String local, String address) {
        String prefix = addressPrefix(address);
        var addressConstraint = RegionConstraintV1.parse(prefix).orElse(null);
        var localConstraint = RegionConstraintV1.parse(local).orElse(null);
        boolean conflict = addressConstraint != null && localConstraint != null
                && !addressConstraint.canonicalFirstLevel().equals(localConstraint.canonicalFirstLevel());
        if (addressConstraint != null) {
            return new Resolution(firstLevel(localConstraint == null ? EffectiveRegion.Source.ADDRESS
                    : EffectiveRegion.Source.ADDRESS_AND_PLACE, prefix, addressConstraint), conflict, false);
        }
        if (localConstraint != null) {
            return new Resolution(firstLevel(EffectiveRegion.Source.PLACE, local, localConstraint), false, false);
        }
        var collectionConstraint = RegionConstraintV1.parse(collection).orElse(null);
        return new Resolution(collectionConstraint == null ? null
                : firstLevel(EffectiveRegion.Source.COLLECTION, collection, collectionConstraint), false, false);
    }

    /** Address-only identity keeps its full address prefix; incidental neighborhood hints cannot override it. */
    public static Resolution resolveAddressOnly(String address) {
        String prefix = addressPrefix(address);
        var constraint = RegionConstraintV1.parse(prefix).orElse(null);
        return new Resolution(prefix == null ? null : new EffectiveRegion(EffectiveRegion.Source.ADDRESS,
                prefix, constraint == null ? null : constraint.canonicalFirstLevel(),
                constraint == null ? List.of() : constraint.lowerLevelTokens(),
                constraint == null ? null : EffectiveRegion.CanonicalProvenance.ALIAS_TABLE, POLICY_VERSION), false, false);
    }

    private static EffectiveRegion firstLevel(EffectiveRegion.Source source, String evidence, RegionConstraintV1 constraint) {
        String firstToken = Arrays.stream(RegionConstraintV1.normalizeCompact(evidence).split("[\\s,/·]+"))
                .filter(token -> !token.isEmpty()).findFirst().orElseThrow();
        return new EffectiveRegion(source, firstToken, constraint.canonicalFirstLevel(), List.of(),
                EffectiveRegion.CanonicalProvenance.ALIAS_TABLE, POLICY_VERSION);
    }

    public static String addressPrefix(String address) {
        if (address == null || address.isBlank()) return null;
        String cleaned = normalize(address).replaceFirst("^(?:(?:주소|위치)\\s*[:：]\\s*|📍\\s*)", "");
        String[] tokens = cleaned.split(" ");
        List<String> result = new ArrayList<>();
        int index = 0;
        if (tokens.length > 0 && RegionConstraintV1.canonicalizeFirstLevel(tokens[0]).isPresent()) result.add(tokens[index++]);
        int lower = 0;
        while (index < tokens.length && lower < 3 && ADMIN.matcher(tokens[index]).matches()
                && RegionConstraintV1.canonicalizeFirstLevel(tokens[index]).isEmpty()) {
            result.add(tokens[index++]); lower++;
        }
        return result.isEmpty() ? null : String.join(" ", result);
    }

    public static String normalize(String value) {
        return Normalizer.normalize(value.strip(), Normalizer.Form.NFC).replaceAll("(?U)\\s+", " ");
    }

    public record Resolution(EffectiveRegion effectiveRegion, boolean localConflict, boolean sourceConflict) {
        public boolean lookupEligible() { return !localConflict; }
        public EffectiveRegionResolverV1.Resolution matcherRegion() {
            return effectiveRegion == null ? EffectiveRegionResolverV1.Resolution.missing()
                    : effectiveRegion.canonical() ? EffectiveRegionResolverV1.Resolution.canonical(effectiveRegion)
                    : EffectiveRegionResolverV1.Resolution.raw(effectiveRegion);
        }
    }
}
