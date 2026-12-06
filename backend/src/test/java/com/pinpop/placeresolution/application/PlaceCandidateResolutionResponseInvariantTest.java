package com.pinpop.placeresolution.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AccessDecision;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CanonicalProvenance;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EffectiveRegion;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EffectiveRegionSource;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Evidence;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EvidenceChannel;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.InputRouteKind;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.LookupWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableStringField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RegionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RejectionReasonCounts;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.StageOutcome;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

class PlaceCandidateResolutionResponseInvariantTest {

	@Test
	void legalDisabledTupleConstructsAndUsesTheExactContractConstants() {
		PlaceCandidateResolutionResponse response = disabled();

		assertThat(response.schemaVersion())
				.isEqualTo("instagram-place-candidate-resolution.v2");
		assertThat(response.processingPolicy())
				.isEqualTo("PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1");
	}

	@Test
	void sourcePreviewAndOpaqueProofPerimetersAreClosedAndBytePreserving() {
		String preview = "HTTPS://EDGE.FBCDN.NET/v/source.jpg?opaque=1";
		String proof = "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";

		assertThat(PlaceResolutionContract.requireSourcePreviewUrl(preview)).isSameAs(preview);
		String explicitPort = "https://edge.fbcdn.net:443/v/source.jpg";
		assertThat(PlaceResolutionContract.requireSourcePreviewUrl(explicitPort))
				.isSameAs(explicitPort);
		String longDnsLabel = "https://" + "a".repeat(64) + ".fbcdn.net/v/source.jpg";
		assertThat(PlaceResolutionContract.requireSourcePreviewUrl(longDnsLabel))
				.isSameAs(longDnsLabel);
		assertThat(PlaceResolutionContract.requireSaveProof(proof)).isSameAs(proof);

		for (String invalid : List.of(
				"http://edge.fbcdn.net/v/source.jpg",
				"https://fbcdn.net.evil.invalid/v/source.jpg",
				"https://user@edge.fbcdn.net/v/source.jpg",
				"https://edge.fbcdn.net:444/v/source.jpg",
				"https://edge.fbcdn.net:/v/source.jpg",
				"https://edge.fbcdn.net:0443/v/source.jpg",
				"https://edge.fbcdn.net/v/source.jpg#fragment",
				"https://.fbcdn.net/v/source.jpg",
				"https://a..fbcdn.net/v/source.jpg",
				"https://-a.fbcdn.net/v/source.jpg",
				"https://a-.fbcdn.net/v/source.jpg",
				"https://cdninstagram.com/%zz",
				"https://cdninstagram.com/{",
				"https://cdninstagram.com/|",
				"https://cdninstagram.com/[/source.jpg",
				"https://127.0.0.1/v/source.jpg")) {
			assertThatIllegalArgumentException()
					.as(invalid)
					.isThrownBy(() -> PlaceResolutionContract.requireSourcePreviewUrl(invalid));
		}
		for (String invalid : List.of(
				"ppsp1.fixture.AAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
				"ppsp1.fixture.AAAAAAAAAAAAAAAA.A",
				"ppsp2.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
				"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA=")) {
			assertThatIllegalArgumentException()
					.as(invalid)
					.isThrownBy(() -> PlaceResolutionContract.requireSaveProof(invalid));
		}
	}

	@Test
	void inputStageAndRootTuplesFailClosed() {
		assertThatIllegalArgumentException().isThrownBy(() -> new Input(
				"INSTAGRAM", "https://evil.example/p/Abcde12345/", InputRouteKind.POST));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				AcquisitionStatus.NOT_STARTED, "SHOULD_BE_NULL", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				AcquisitionStatus.BUSY, "ARBITRARY_REASON", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				CleanupStatus.FAILED, "ARBITRARY_REASON", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				ContextExtractionStatus.PARTIAL, "ARBITRARY_REASON", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				ContextExtractionStatus.FAILED, "GEMINI_UNEXPECTED_RESPONSE", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new StageOutcome<>(
				ContextExtractionStatus.FAILED, "ARBITRARY_REASON", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> copyDisabled(
				ResolutionStatus.DISABLED, ResolutionReasonCode.FEATURE_DISABLED, true));
		assertThatIllegalArgumentException().isThrownBy(() -> copyDisabled(
				ResolutionStatus.READY, ResolutionReasonCode.FEATURE_DISABLED, false));
	}

	@Test
	void regionStatusCandidateGradeAndRejectionMatrixFailsClosed() {
		PlaceLookupResult verified = lookup(
				PlaceLookupStatus.SINGLE_CANDIDATE,
				null,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0),
				List.of(candidate("https://place.map.kakao.com/123", CandidateRegionMatch.VERIFIED)));
		assertThatIllegalArgumentException().isThrownBy(() -> place(
				RegionStatus.RAW,
				new EffectiveRegion(
						EffectiveRegionSource.PLACE,
						"성수", null, List.of(), null,
						PlaceResolutionContract.REGION_POLICY_VERSION),
				verified));

		PlaceLookupResult rejectedByRegion = lookup(
				PlaceLookupStatus.NO_CANDIDATE,
				PlaceLookupReasonCode.NO_REGION_MATCH,
				new RejectionReasonCounts(0, 1, 0, 0, 0, 0),
				List.of());
		assertThatIllegalArgumentException().isThrownBy(() -> place(
				RegionStatus.MISSING, null, rejectedByRegion));

		PlaceLookupResult canonical = lookup(
				PlaceLookupStatus.SINGLE_CANDIDATE,
				null,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0),
				List.of(candidate(
						"https://place.map.kakao.com/123", CandidateRegionMatch.VERIFIED)));
		assertThat(place(
				RegionStatus.CANONICAL,
				new EffectiveRegion(
						EffectiveRegionSource.PLACE,
						"서울", "서울특별시", List.of(),
						CanonicalProvenance.ALIAS_TABLE,
						PlaceResolutionContract.REGION_POLICY_VERSION),
				canonical).lookup().retainedCount()).isEqualTo(1);
	}

	@Test
	void candidateUrlMustBindTheSameProviderIdAndHttpsHost() {
		assertThatIllegalArgumentException().isThrownBy(() -> candidate(
				"https://place.map.kakao.com/999"));
		assertThatIllegalArgumentException().isThrownBy(() -> candidate(
				"http://place.map.kakao.com/123"));
		assertThat(candidate("https://place.map.kakao.com/123").providerPlaceId())
				.isEqualTo("123");
	}

	@Test
	void lookupCountsAndReasonsFailClosedWithoutInventingAProviderPageSizeRule() {
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceLookupResult(
				PlaceLookupStatus.NOT_STARTED, null, List.of(), false,
				1, 0, 1, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 1, 0, 0), false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceLookupResult(
				PlaceLookupStatus.NO_CANDIDATE, PlaceLookupReasonCode.KAKAO_ZERO_RESULTS,
				List.of(), false, 1, 0, 1, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 1, 0, 0), false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceLookupResult(
				PlaceLookupStatus.NO_CANDIDATE, PlaceLookupReasonCode.NO_REGION_MATCH,
				List.of(), false, 1, 0, 1, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 1, 0, 0), false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceLookupResult(
				PlaceLookupStatus.NO_CANDIDATE, PlaceLookupReasonCode.ALL_DOCUMENTS_INVALID,
				List.of(), false, 1, 0, 1, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 1, 0, 0, 0, 0), false, List.of()));

		PlaceLookupResult partialProviderPage = new PlaceLookupResult(
				PlaceLookupStatus.SINGLE_CANDIDATE, null,
				List.of(LookupWarningCode.CANDIDATE_LIMIT_REACHED), false,
				1, 1, 0, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0), true,
				List.of(candidate("https://place.map.kakao.com/123")));
		assertThat(partialProviderPage.observedCount()).isEqualTo(1);
	}

	@Test
	void publicInputAndRootDiagnosticsRedactTheNormalizedUrlAndShortcode() {
		PlaceCandidateResolutionResponse response = disabled();

		assertThat(response.input().toString())
				.doesNotContain("Abcde12345", "instagram.com");
		assertThat(response.toString())
				.doesNotContain("Abcde12345", "instagram.com");
	}

	private static PlaceCandidateResolutionResponse disabled() {
		return copyDisabled(
				ResolutionStatus.DISABLED, ResolutionReasonCode.FEATURE_DISABLED, false);
	}

	private static PlaceCandidateResolutionResponse copyDisabled(
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				"req-invariant",
				PlaceResolutionContract.PROCESSING_POLICY,
				new Input(
						"INSTAGRAM",
						"https://www.instagram.com/p/Abcde12345/",
						InputRouteKind.POST),
				new Access(
						AccessDecision.NOT_EVALUATED,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				null,
				new StageOutcome<>(AcquisitionStatus.NOT_STARTED, null, false, List.of()),
				new StageOutcome<>(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new StageOutcome<>(ContextExtractionStatus.NOT_STARTED, null, false, List.of()),
				null,
				List.of(),
				null,
				status,
				reason,
				List.of(),
				retryable);
	}

	private static PlaceCandidate candidate(String placeUrl) {
		return candidate(placeUrl, CandidateRegionMatch.VERIFIED);
	}

	private static PlaceCandidate candidate(String placeUrl, CandidateRegionMatch grade) {
		return new PlaceCandidate(
				"kc-1-1", "KAKAO", "123", "카페 핀팝",
				null, null, null, null,
				"서울특별시 성동구 성수동1가 1", null,
				BigDecimal.valueOf(127), BigDecimal.valueOf(37),
				placeUrl, 1, grade);
	}

	private static PlaceLookupResult lookup(
			PlaceLookupStatus status,
			PlaceLookupReasonCode reason,
			RejectionReasonCounts rejections,
			List<PlaceCandidate> candidates) {
		return new PlaceLookupResult(
				status,
				reason,
				List.of(),
				false,
				candidates.size() + rejections.total(),
				candidates.size(),
				rejections.total(),
				PlaceResolutionContract.REGION_POLICY_VERSION,
				rejections,
				!candidates.isEmpty(),
				candidates);
	}

	private static PlaceContextResolution place(
			RegionStatus status,
			EffectiveRegion effectiveRegion,
			PlaceLookupResult lookup) {
		return new PlaceContextResolution(
				"pc-1",
				new NullableStringField(
						"카페 핀팝",
						new Evidence(EvidenceChannel.CAPTION, "카페 핀팝", 0, 5),
						List.of()),
				new NullableStringField(null, null, List.of()),
				new NullableStringField(null, null, List.of()),
				new NullableStringField(null, null, List.of()),
				new NullableStringField(null, null, List.of()),
				effectiveRegion,
				status,
				lookup);
	}
}
