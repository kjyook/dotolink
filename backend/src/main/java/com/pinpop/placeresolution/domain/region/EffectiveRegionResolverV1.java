package com.pinpop.placeresolution.domain.region;

import java.util.Objects;
import java.util.Optional;

import com.pinpop.placeresolution.domain.region.EffectiveRegion.Source;

/** Applies the exact collection/per-place precedence without inventing a region conflict state. */
public final class EffectiveRegionResolverV1 {

	private EffectiveRegionResolverV1() {
	}

	public static Resolution resolve(String collectionRegionText, String placeRegionText) {
		requireEvidenceText(collectionRegionText, "collectionRegionText");
		requireEvidenceText(placeRegionText, "placeRegionText");

		if (placeRegionText == null) {
			if (collectionRegionText == null) {
				return Resolution.missing();
			}
			return fromSingle(Source.COLLECTION, collectionRegionText);
		}

		Optional<RegionConstraintV1> placeConstraint =
				RegionConstraintV1.parse(placeRegionText);
		if (placeConstraint.isPresent()) {
			// Per-place evidence is stronger and completely replaces collection evidence.
			return Resolution.canonical(EffectiveRegion.canonical(
					Source.PLACE, placeRegionText, placeConstraint.orElseThrow()));
		}

		Optional<RegionConstraintV1> collectionConstraint =
				RegionConstraintV1.parse(collectionRegionText);
		if (collectionConstraint.isPresent()) {
			// Synthesis is query-only. It is deliberately not reparsed as a constraint.
			return Resolution.raw(EffectiveRegion.raw(
					Source.COLLECTION_AND_PLACE,
					collectionRegionText + " " + placeRegionText));
		}

		// A raw per-place value still wins over absent or raw collection evidence.
		return Resolution.raw(EffectiveRegion.raw(Source.PLACE, placeRegionText));
	}

	private static Resolution fromSingle(Source source, String text) {
		return RegionConstraintV1.parse(text)
				.map(constraint -> Resolution.canonical(
						EffectiveRegion.canonical(source, text, constraint)))
				.orElseGet(() -> Resolution.raw(EffectiveRegion.raw(source, text)));
	}

	private static void requireEvidenceText(String text, String field) {
		if (text != null && text.isBlank()) {
			throw new IllegalArgumentException(field + " must be null or nonblank");
		}
	}

	public record Resolution(Status status, EffectiveRegion effectiveRegion) {

		public Resolution {
			Objects.requireNonNull(status, "status");
			if (status == Status.MISSING && effectiveRegion != null) {
				throw new IllegalArgumentException("MISSING cannot carry an effective region");
			}
			if (status != Status.MISSING && effectiveRegion == null) {
				throw new IllegalArgumentException("non-missing status requires an effective region");
			}
			if (status == Status.CANONICAL && !effectiveRegion.canonical()) {
				throw new IllegalArgumentException("CANONICAL requires canonical fields");
			}
			if (status == Status.RAW && effectiveRegion.canonical()) {
				throw new IllegalArgumentException("RAW cannot carry canonical fields");
			}
		}

		public static Resolution canonical(EffectiveRegion effectiveRegion) {
			return new Resolution(Status.CANONICAL, effectiveRegion);
		}

		public static Resolution raw(EffectiveRegion effectiveRegion) {
			return new Resolution(Status.RAW, effectiveRegion);
		}

		public static Resolution missing() {
			return new Resolution(Status.MISSING, null);
		}

		/** Region verification never controls whether a valid place name may be looked up. */
		public boolean lookupEligible() {
			return true;
		}

		@Override
		public String toString() {
			return "Resolution[status=" + this.status + ", effectiveRegion=<redacted>]";
		}
	}

	public enum Status {
		CANONICAL,
		RAW,
		MISSING
	}
}
