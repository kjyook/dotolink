package com.pinpop.placeresolution.application.service;

import java.nio.charset.StandardCharsets;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV2;

/** One bounded query per grounded entry; named entries use only explicit first-level evidence. */
public final class KakaoQueryPolicyV2 {
	private KakaoQueryPolicyV2() { }
	public static Plan compose(SourceContextSnapshot.Place place, String collectionRegion) {
		var identity = place.identityContext();
		boolean addressOnly = place.identityKind() == SourceContextSnapshot.IdentityKind.ADDRESS_ONLY;
		var region = addressOnly ? EffectiveRegionResolverV2.resolveAddressOnly(identity.addressHint().value())
                : EffectiveRegionResolverV2.resolve(collectionRegion, identity.regionHint().value(), identity.addressHint().value());
		if (!region.lookupEligible()) return new Plan(null, addressOnly ? Kind.FULL_ADDRESS : Kind.NAME_REGION, region, "SOURCE_REGION_CONFLICT");
		String query;
		if (addressOnly) {
			if (!identity.addressHint().isPresent() || !SourceCaptionOwnershipV2.addressShape(identity.addressHint().value()))
				return new Plan(null, Kind.FULL_ADDRESS, region, "SOURCE_INCOMPLETE");
			query = EffectiveRegionResolverV2.normalize(identity.addressHint().value());
		}
		else {
			query = (region.effectiveRegion() == null ? "" : region.effectiveRegion().displayText() + " ") + identity.placeName().value()
					+ (identity.branchHint().isPresent() ? " " + identity.branchHint().value() : "");
		}
		return new Plan(query.getBytes(StandardCharsets.UTF_8).length > 512 ? null : query,
				addressOnly ? Kind.FULL_ADDRESS : Kind.NAME_REGION, region,
				query.getBytes(StandardCharsets.UTF_8).length > 512 ? "SOURCE_INCOMPLETE" : null);
	}
	public enum Kind { NAME_REGION, FULL_ADDRESS }
	public record Plan(String query, Kind kind, EffectiveRegionResolverV2.Resolution region, String failureReason) {
		public boolean eligible() { return query != null; }
		@Override public String toString() { return "Plan[kind=" + kind + ", query=<redacted>, reason=" + failureReason + "]"; }
	}
}
