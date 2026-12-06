package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;

/** All values are INSERT-only, including optional prospective authorizations. */
public record NeutralEnrichmentPins(String policyVersion, String parserVersion, String imagePolicyVersion,
        String descriptionPolicyVersion, Instant inputRightsDeadline,
        List<EnrichmentSourceProfile> prospectiveAuthorizations, NeutralEnrichmentBudget budget) {
    public static final String CURRENT_PARSER="naver-public-html.v5", LEGACY_V4_PARSER="naver-public-html.v4", LEGACY_V3_PARSER="naver-public-html.v3", LEGACY_V2_PARSER="naver-public-html.v2";
    public static final String CURRENT_IMAGE="naver-direct-images.v2", CURRENT_DESCRIPTION="naver-direct-description.v3", LEGACY_JOINT_DESCRIPTION="naver-direct-description.v2";
    public static final String PARSER="naver-public-html.v1", IMAGE="naver-direct-images.v1", DESCRIPTION="naver-direct-description.v1";
    public NeutralEnrichmentPins {
        require(POLICY.equals(policyVersion) && (PARSER.equals(parserVersion) || LEGACY_V2_PARSER.equals(parserVersion) || LEGACY_V3_PARSER.equals(parserVersion) || LEGACY_V4_PARSER.equals(parserVersion) || CURRENT_PARSER.equals(parserVersion))
            && (CURRENT_PARSER.equals(parserVersion)||LEGACY_V4_PARSER.equals(parserVersion)||LEGACY_V3_PARSER.equals(parserVersion)?CURRENT_IMAGE:IMAGE).equals(imagePolicyVersion)
            && (CURRENT_PARSER.equals(parserVersion)||LEGACY_V4_PARSER.equals(parserVersion)?CURRENT_DESCRIPTION:LEGACY_V3_PARSER.equals(parserVersion)?LEGACY_JOINT_DESCRIPTION:DESCRIPTION).equals(descriptionPolicyVersion));
        second(inputRightsDeadline); Objects.requireNonNull(budget);
        prospectiveAuthorizations=List.copyOf(prospectiveAuthorizations);
        require(prospectiveAuthorizations.size()>=1 && prospectiveAuthorizations.size()<=2);
        Set<Source> sources=EnumSet.noneOf(Source.class);
        prospectiveAuthorizations.forEach(p -> require(sources.add(p.source())));
        require(sources.contains(Source.NAVER_PUBLIC_HTML));
    }
    public Optional<EnrichmentSourceProfile> profile(Source source) {
        return prospectiveAuthorizations.stream().filter(p -> p.source()==source).findFirst();
    }
    @Override public String toString() { return "NeutralEnrichmentPins[<redacted>]"; }
}
