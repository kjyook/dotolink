package com.pinpop.placeresolution.domain.region;

import java.util.List;
import java.util.Objects;

/** Evidence-preserving effective region plus optional v1 canonical derivation. */
public record EffectiveRegion(
		Source source,
		String displayText,
		String canonicalFirstLevel,
		List<String> lowerLevelTokens,
		CanonicalProvenance canonicalProvenance,
		String policyVersion) {

	public EffectiveRegion {
		Objects.requireNonNull(source, "source");
		if (displayText == null || displayText.isBlank()) {
			throw new IllegalArgumentException("displayText must preserve nonblank evidence text");
		}
		lowerLevelTokens = List.copyOf(
				Objects.requireNonNull(lowerLevelTokens, "lowerLevelTokens"));
		if (!RegionConstraintV1.POLICY_VERSION.equals(policyVersion) && !"korean-admin-region-v2".equals(policyVersion)
                && !EffectiveRegionResolverV2.POLICY_VERSION.equals(policyVersion)) {
			throw new IllegalArgumentException("unsupported region policyVersion");
		}

		boolean canonical = canonicalFirstLevel != null;
		if (!canonical) {
			if (!lowerLevelTokens.isEmpty() || canonicalProvenance != null) {
				throw new IllegalArgumentException(
						"raw effective regions cannot expose canonical derivation fields");
			}
		}
		else {
			// Reconstructing the value validates the closed canonical name and lower tokens.
			new RegionConstraintV1(canonicalFirstLevel, lowerLevelTokens);
			if (canonicalProvenance != CanonicalProvenance.ALIAS_TABLE) {
				throw new IllegalArgumentException(
						"v1 canonical regions must use ALIAS_TABLE provenance");
			}
			if (source == Source.COLLECTION_AND_PLACE) {
				throw new IllegalArgumentException(
						"collection/place synthesis must remain raw");
			}
		}
	}

	public static EffectiveRegion canonical(
			Source source,
			String displayText,
			RegionConstraintV1 constraint) {
		Objects.requireNonNull(constraint, "constraint");
		return new EffectiveRegion(
				source,
				displayText,
				constraint.canonicalFirstLevel(),
				constraint.lowerLevelTokens(),
				CanonicalProvenance.ALIAS_TABLE,
				RegionConstraintV1.POLICY_VERSION);
	}

	public static EffectiveRegion raw(Source source, String displayText) {
		return new EffectiveRegion(
				source,
				displayText,
				null,
				List.of(),
				null,
				RegionConstraintV1.POLICY_VERSION);
	}

	public boolean canonical() {
		return this.canonicalFirstLevel != null;
	}

	/** displayText and every derivation remain request-local rather than loggable diagnostics. */
	@Override
	public String toString() {
		return "EffectiveRegion[source=" + this.source
				+ ", fields=<redacted>, policyVersion=" + this.policyVersion + "]";
	}

	RegionConstraintV1 constraint() {
		if (!canonical()) {
			throw new IllegalStateException("raw effective region has no canonical constraint");
		}
		return new RegionConstraintV1(this.canonicalFirstLevel, this.lowerLevelTokens);
	}

	public enum Source {
		COLLECTION,
		PLACE,
		COLLECTION_AND_PLACE,
		ADDRESS,
		ADDRESS_AND_PLACE
	}

	/** MODEL_INFERENCE is reserved vocabulary; the v1 resolver never constructs it. */
	public enum CanonicalProvenance {
		ALIAS_TABLE,
		MODEL_INFERENCE
	}
}
