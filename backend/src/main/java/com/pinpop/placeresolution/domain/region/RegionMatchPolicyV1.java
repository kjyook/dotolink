package com.pinpop.placeresolution.domain.region;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.pinpop.placeresolution.domain.region.AdministrativeAddressV1.Match;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Resolution;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Status;

/**
 * Provider-neutral address matching and ordered observation selection for the v1 region policy.
 *
 * <p>Only canonical source regions execute the address matrix. Raw and missing regions retain
 * every structurally valid observation and attach a grade without reading either address field.
 */
public final class RegionMatchPolicyV1 {

	private RegionMatchPolicyV1() {
	}

	/** Decides one already-validated provider observation. */
	public static Decision decide(
			Resolution region,
			String addressName,
			String roadAddressName) {
		return decide(region, addressName, roadAddressName, null);
	}

	/** Source address evidence may reject an upper-region conflict, but never prove a region. */
	public static Decision decide(
			Resolution region,
			String addressName,
			String roadAddressName,
			String sourceAddressHint) {
		Objects.requireNonNull(region, "region");
		if (region.status() == Status.RAW) {
			return Decision.RETAIN_UNVERIFIED;
		}
		if (region.status() == Status.MISSING) {
			return Decision.RETAIN_NOT_CONSTRAINED;
		}

		AdministrativeAddressV1 constraint = AdministrativeAddressV1.fromConstraint(
				region.effectiveRegion().constraint()).orElse(null);
		if (constraint == null) {
			return Decision.REGION_UNVERIFIABLE;
		}
		AdministrativeAddressV1 address = AdministrativeAddressV1.parse(addressName).orElse(null);
		AdministrativeAddressV1 road = AdministrativeAddressV1.parse(roadAddressName).orElse(null);
		Decision decision = addressDecision(constraint, address, road,
				isNonblank(addressName), isNonblank(roadAddressName));
		if (decision != Decision.RETAIN_VERIFIED) {
			return decision;
		}
		AdministrativeAddressV1 hint = RegionConstraintV1.parse(sourceAddressHint)
				.flatMap(AdministrativeAddressV1::fromConstraint).orElse(null);
		if (hint != null && (constraint.upperConflictWith(hint)
				|| address != null && address.upperConflictWith(hint)
				|| road != null && road.upperConflictWith(hint))) {
			return Decision.REGION_MISMATCH;
		}
		return decision;
	}

	private static Decision addressDecision(
			AdministrativeAddressV1 constraint,
			AdministrativeAddressV1 address,
			AdministrativeAddressV1 road,
			boolean hasAddress,
			boolean hasRoadAddress) {
		if (!hasAddress && !hasRoadAddress) {
			return Decision.REGION_UNVERIFIABLE;
		}

		Match addressMatch = address == null ? Match.UNVERIFIABLE : address.match(constraint, false);
		Match roadMatch = road == null ? Match.UNVERIFIABLE : road.match(constraint, true);

		if (hasAddress && !hasRoadAddress) {
			return singleAddressDecision(addressMatch);
		}
		if (!hasAddress) {
			return singleAddressDecision(roadMatch);
		}
		if (address != null && road != null && address.conflictsWith(road)) {
			return Decision.REGION_ADDRESS_CONFLICT;
		}
		if (addressMatch == Match.MATCH && roadMatch == Match.MATCH) {
			return Decision.RETAIN_VERIFIED;
		}
		// Only a complete lot address can corroborate the road form's omitted locality.
		if (addressMatch == Match.MATCH && roadMatch == Match.COMPATIBLE_ROAD_OMISSION
				&& address.sameUpperHierarchy(road)) {
			return Decision.RETAIN_VERIFIED;
		}
		if (addressMatch == Match.MATCH || roadMatch == Match.MATCH) {
			return Decision.REGION_ADDRESS_CONFLICT;
		}
		if (addressMatch == Match.MISMATCH && roadMatch == Match.MISMATCH) {
			return Decision.REGION_MISMATCH;
		}
		return Decision.REGION_UNVERIFIABLE;
	}

	/**
	 * Selects observations without exposing rejected fields. Retained values preserve input order;
	 * rejected observations survive only as three exclusive aggregate counters.
	 */
	public static <T> Selection<T> select(
			Resolution region,
			List<Observation<T>> observations) {
		Objects.requireNonNull(region, "region");
		observations = List.copyOf(Objects.requireNonNull(observations, "observations"));
		List<Retained<T>> retained = new ArrayList<>(observations.size());
		int conflict = 0;
		int mismatch = 0;
		int unverifiable = 0;
		for (Observation<T> observation : observations) {
			Objects.requireNonNull(observation, "observation");
			Decision decision = decide(
					region, observation.addressName(), observation.roadAddressName());
			switch (decision) {
				case RETAIN_VERIFIED, RETAIN_UNVERIFIED, RETAIN_NOT_CONSTRAINED ->
						retained.add(new Retained<>(
								observation.value(), decision.regionMatch()));
				case REGION_ADDRESS_CONFLICT -> conflict++;
				case REGION_MISMATCH -> mismatch++;
				case REGION_UNVERIFIABLE -> unverifiable++;
			}
		}
		return new Selection<>(
				retained,
				observations.size(),
				new RejectionReasonCounts(conflict, mismatch, unverifiable));
	}

	private static Decision singleAddressDecision(Match match) {
		return switch (match) {
			case MATCH -> Decision.RETAIN_VERIFIED;
			case MISMATCH -> Decision.REGION_MISMATCH;
			case UNVERIFIABLE, COMPATIBLE_ROAD_OMISSION -> Decision.REGION_UNVERIFIABLE;
		};
	}

	private static boolean isNonblank(String value) {
		return value != null && !value.isBlank();
	}

	public enum Decision {
		RETAIN_VERIFIED,
		RETAIN_UNVERIFIED,
		RETAIN_NOT_CONSTRAINED,
		REGION_ADDRESS_CONFLICT,
		REGION_MISMATCH,
		REGION_UNVERIFIABLE;

		public boolean retained() {
			return switch (this) {
				case RETAIN_VERIFIED, RETAIN_UNVERIFIED, RETAIN_NOT_CONSTRAINED -> true;
				case REGION_ADDRESS_CONFLICT, REGION_MISMATCH, REGION_UNVERIFIABLE -> false;
			};
		}

		public CandidateRegionMatch regionMatch() {
			return switch (this) {
				case RETAIN_VERIFIED -> CandidateRegionMatch.VERIFIED;
				case RETAIN_UNVERIFIED -> CandidateRegionMatch.UNVERIFIED;
				case RETAIN_NOT_CONSTRAINED -> CandidateRegionMatch.NOT_CONSTRAINED;
				case REGION_ADDRESS_CONFLICT, REGION_MISMATCH, REGION_UNVERIFIABLE ->
						throw new IllegalStateException("rejected decision has no regionMatch");
			};
		}
	}

	public enum CandidateRegionMatch {
		VERIFIED,
		UNVERIFIED,
		NOT_CONSTRAINED
	}

	/** Provider-specific fields remain inside T and are never copied into rejection evidence. */
	public record Observation<T>(T value, String addressName, String roadAddressName) {

		public Observation {
			Objects.requireNonNull(value, "value");
		}

		@Override
		public String toString() {
			return "Observation[value=<redacted>, addresses=<redacted>]";
		}
	}

	public record Retained<T>(T value, CandidateRegionMatch regionMatch) {

		public Retained {
			Objects.requireNonNull(value, "value");
			Objects.requireNonNull(regionMatch, "regionMatch");
		}

		@Override
		public String toString() {
			return "Retained[value=<redacted>, regionMatch=" + this.regionMatch + "]";
		}
	}

	public record Selection<T>(
			List<Retained<T>> retained,
			int observedCount,
			RejectionReasonCounts rejectionReasonCounts) {

		public Selection {
			retained = List.copyOf(Objects.requireNonNull(retained, "retained"));
			Objects.requireNonNull(rejectionReasonCounts, "rejectionReasonCounts");
			if (observedCount < 0) {
				throw new IllegalArgumentException("observedCount must not be negative");
			}
			if (retained.size() + rejectionReasonCounts.total() != observedCount) {
				throw new IllegalArgumentException(
						"retained and exclusive rejection counts must equal observedCount");
			}
		}
	}

	public record RejectionReasonCounts(
			int regionAddressConflict,
			int regionMismatch,
			int regionUnverifiable) {

		public RejectionReasonCounts {
			if (regionAddressConflict < 0 || regionMismatch < 0 || regionUnverifiable < 0) {
				throw new IllegalArgumentException("rejection counts must not be negative");
			}
		}

		public int total() {
			return this.regionAddressConflict + this.regionMismatch + this.regionUnverifiable;
		}
	}
}
