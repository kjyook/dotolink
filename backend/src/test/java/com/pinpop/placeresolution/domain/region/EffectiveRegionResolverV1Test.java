package com.pinpop.placeresolution.domain.region;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.pinpop.placeresolution.domain.region.EffectiveRegion.CanonicalProvenance;
import com.pinpop.placeresolution.domain.region.EffectiveRegion.Source;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Resolution;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1.Status;
import org.junit.jupiter.api.Test;

class EffectiveRegionResolverV1Test {

	@Test
	void usesCollectionEvidenceWhenThePlaceHasNoRegion() {
		Resolution resolution = EffectiveRegionResolverV1.resolve("서울 성동구", null);

		assertCanonical(
				resolution, Source.COLLECTION, "서울 성동구", "서울특별시", "성동구");
	}

	@Test
	void canonicalPlaceEvidenceWinsAndCollectionIsIgnored() {
		Resolution resolution = EffectiveRegionResolverV1.resolve(
				"서울", "부산 해운대구");

		assertCanonical(
				resolution, Source.PLACE, "부산 해운대구", "부산광역시", "해운대구");
	}

	@Test
	void canonicalCollectionAndRawPlaceAreSynthesizedForQueryOnly() {
		for (String rawPlace : List.of("중구", "성수", "판교")) {
			Resolution resolution = EffectiveRegionResolverV1.resolve("서울", rawPlace);

			assertThat(resolution.status()).isEqualTo(Status.RAW);
			assertThat(resolution.effectiveRegion().source())
					.isEqualTo(Source.COLLECTION_AND_PLACE);
			assertThat(resolution.effectiveRegion().displayText())
					.isEqualTo("서울 " + rawPlace);
			assertThat(resolution.effectiveRegion().canonicalFirstLevel()).isNull();
			assertThat(resolution.effectiveRegion().lowerLevelTokens()).isEmpty();
			assertThat(resolution.effectiveRegion().canonicalProvenance()).isNull();
		}
	}

	@Test
	void rawPlaceEvidenceWinsWhenCollectionCannotBeCanonicalized() {
		Resolution resolution = EffectiveRegionResolverV1.resolve("홍대", "중구");

		assertThat(resolution.status()).isEqualTo(Status.RAW);
		assertThat(resolution.effectiveRegion().source()).isEqualTo(Source.PLACE);
		assertThat(resolution.effectiveRegion().displayText()).isEqualTo("중구");
	}

	@Test
	void parallelRegionsStayRawAndAreNeverReparsed() {
		for (String parallel : List.of("서울/부산", "서울/부산시")) {
			Resolution resolution = EffectiveRegionResolverV1.resolve(null, parallel);

			assertThat(resolution.status()).isEqualTo(Status.RAW);
			assertThat(resolution.effectiveRegion().source()).isEqualTo(Source.PLACE);
			assertThat(resolution.effectiveRegion().displayText()).isEqualTo(parallel);
		}
	}

	@Test
	void missingRegionStillAllowsDownstreamLookup() {
		Resolution resolution = EffectiveRegionResolverV1.resolve(null, null);

		assertThat(resolution.status()).isEqualTo(Status.MISSING);
		assertThat(resolution.effectiveRegion()).isNull();
		assertThat(resolution.lookupEligible()).isTrue();
	}

	@Test
	void everyRegionStatusAllowsDownstreamLookup() {
		assertThat(EffectiveRegionResolverV1.resolve("서울", null).lookupEligible()).isTrue();
		assertThat(EffectiveRegionResolverV1.resolve("성수", null).lookupEligible()).isTrue();
		assertThat(EffectiveRegionResolverV1.resolve(null, null).lookupEligible()).isTrue();
	}

	@Test
	void preservesEvidenceTextInsteadOfOverwritingItWithCanonicalValue() {
		Resolution resolution = EffectiveRegionResolverV1.resolve("서울", null);

		assertThat(resolution.effectiveRegion().displayText()).isEqualTo("서울");
		assertThat(resolution.effectiveRegion().canonicalFirstLevel())
				.isEqualTo("서울특별시");
		assertThat(resolution.effectiveRegion().canonicalProvenance())
				.isEqualTo(CanonicalProvenance.ALIAS_TABLE)
				.isNotEqualTo(CanonicalProvenance.MODEL_INFERENCE);
		assertThat(resolution.effectiveRegion().policyVersion())
				.isEqualTo(RegionConstraintV1.POLICY_VERSION);
		assertThat(resolution.toString()).doesNotContain("서울", "서울특별시");
		assertThat(resolution.effectiveRegion().toString())
				.doesNotContain("서울", "서울특별시");
		assertThat(RegionConstraintV1.parse("서울").orElseThrow().toString())
				.doesNotContain("서울", "서울특별시");
	}

	@Test
	void refusesBlankEvidenceInsteadOfSilentlyTurningItIntoMissing() {
		assertThatThrownBy(() -> EffectiveRegionResolverV1.resolve(" ", null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> EffectiveRegionResolverV1.resolve(null, "\n"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static void assertCanonical(
			Resolution resolution,
			Source source,
			String displayText,
			String canonicalFirstLevel,
			String... lowerTokens) {
		assertThat(resolution.status()).isEqualTo(Status.CANONICAL);
		assertThat(resolution.lookupEligible()).isTrue();
		assertThat(resolution.effectiveRegion().source()).isEqualTo(source);
		assertThat(resolution.effectiveRegion().displayText()).isEqualTo(displayText);
		assertThat(resolution.effectiveRegion().canonicalFirstLevel())
				.isEqualTo(canonicalFirstLevel);
		assertThat(resolution.effectiveRegion().lowerLevelTokens())
				.containsExactly(lowerTokens);
		assertThat(resolution.effectiveRegion().canonicalProvenance())
				.isEqualTo(CanonicalProvenance.ALIAS_TABLE);
	}
}
