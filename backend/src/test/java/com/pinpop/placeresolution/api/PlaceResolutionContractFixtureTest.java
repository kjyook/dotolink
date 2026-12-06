package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AccessDecision;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CanonicalProvenance;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Caption;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CaptionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ChannelOmittedReason;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CollectionContext;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Coverage;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageChannel;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageChannels;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageOverall;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EffectiveRegion;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EffectiveRegionSource;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Evidence;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EvidenceChannel;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.InputRouteKind;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableBooleanField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableCountField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableStringField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Provenance;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RegionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RejectionReasonCounts;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolvedContentType;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.SourceDocument;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.StageOutcome;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import org.junit.jupiter.api.Test;

class PlaceResolutionContractFixtureTest {

	private static final String NORMALIZED_URL =
			"https://www.instagram.com/p/Abcde12345/";
	private static final String SOURCE_PREVIEW_URL =
			"https://scontent.cdninstagram.com/v/t51.29350-15/synthetic.jpg?fixture=1";
	private static final String SAVE_PROOF =
			"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";

	@Test
	void everyCanonicalFixtureMatchesBackendSerializerBytes() throws Exception {
		for (CanonicalFixture fixture : canonicalFixtures()) {
			byte[] resource = resource(fixture.name());
			assertThat(resource)
				.as(fixture.name() + " canonical resource")
				.hasSizeGreaterThan(1);
			assertThat(resource[resource.length - 2])
				.as(fixture.name() + " payload terminator")
				.isEqualTo((byte) '}');
			assertThat(resource[resource.length - 1])
				.as(fixture.name() + " single repository line feed")
				.isEqualTo((byte) '\n');
			assertThat(serialized(fixture.response()))
				.as(fixture.name())
				.isEqualTo(Arrays.copyOf(resource, resource.length - 1));
		}
	}

	@Test
	void canonicalMatrixCoversEveryScreenAndRowState() {
		EnumSet<ScreenState> screens = EnumSet.noneOf(ScreenState.class);
		EnumSet<RowState> rows = EnumSet.noneOf(RowState.class);
		for (CanonicalFixture fixture : canonicalFixtures()) {
			screens.add(screenState(fixture.response().status()));
			fixture.response().places().stream()
				.map(place -> rowState(place.lookup().status()))
				.forEach(rows::add);
		}

		assertThat(screens).containsExactlyInAnyOrderElementsOf(EnumSet.allOf(ScreenState.class));
		assertThat(rows).containsExactlyInAnyOrderElementsOf(EnumSet.allOf(RowState.class));
	}

	@Test
	void partialAndNoCandidateBoundaryFixturesAreConstructibleBackendAggregates() {
		PlaceCandidateResolutionResponse equalDeclared = fixtureResponse(
				"place-resolution-partial-equal-declared-zero-selectable.json");
		PlaceCandidateResolutionResponse nullDeclared = fixtureResponse(
				"place-resolution-partial-null-declared-zero-selectable.json");
		PlaceCandidateResolutionResponse unresolvedRows = fixtureResponse(
				"place-resolution-no-candidate-unresolved-rows.json");

		// A missing candidate is normal; provider failure in a partial result is not.
		for (var response : List.of(equalDeclared, nullDeclared, unresolvedRows)) {
			var http = PlaceResolutionHttpResponses.success(response, response.requestId());
			assertThat(http.getStatusCode().value()).isEqualTo(200);
			assertThat(((com.pinpop.placeresolution.application.port.in.HttpOutcome) http).httpOutcome())
					.isEqualTo(response == equalDeclared
							? com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD
							: com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.GOOD);
		}

		assertThat(equalDeclared.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(equalDeclared.collectionContext().declaredPlaceCount().value())
			.isEqualTo(equalDeclared.places().size());
		assertThat(equalDeclared.places())
			.allMatch(place -> place.lookup().retainedCount() == 0);
		assertThat(equalDeclared.places().stream().map(place -> place.lookup().status()))
			.containsExactly(PlaceLookupStatus.NO_CANDIDATE, PlaceLookupStatus.FAILED);
		assertThat(equalDeclared.retryable()).isTrue();

		assertThat(nullDeclared.status()).isEqualTo(ResolutionStatus.PARTIAL);
		assertThat(nullDeclared.collectionContext().declaredPlaceCount().value()).isNull();
		assertThat(nullDeclared.places())
			.allMatch(place -> place.lookup().retainedCount() == 0);
		assertThat(nullDeclared.contextExtraction().status())
			.isEqualTo(ContextExtractionStatus.PARTIAL);

		assertThat(unresolvedRows.status()).isEqualTo(ResolutionStatus.NO_CANDIDATE);
		assertThat(unresolvedRows.places()).isNotEmpty().allMatch(place ->
				place.lookup().status() == PlaceLookupStatus.NO_CANDIDATE
						&& place.lookup().candidates().isEmpty());
	}

	@Test
	void responseDiagnosticsRedactPreviewProofAndProviderValues() {
		String diagnostic = readyAddressHintResponse().toString();

		assertThat(diagnostic)
				.doesNotContain(SOURCE_PREVIEW_URL, SAVE_PROOF, NORMALIZED_URL, "카카오 장소", "123")
				.contains("saveProof=<redacted>");
	}

	private static List<CanonicalFixture> canonicalFixtures() {
		return List.of(
				new CanonicalFixture(
						"place-resolution-ready-address-hint.json",
						readyAddressHintResponse()),
				new CanonicalFixture(
						"place-resolution-ready-ambiguous-two-candidates.json",
						readyAmbiguousResponse()),
				new CanonicalFixture(
						"place-resolution-ready-verified-region.json",
						readyVerifiedRegionResponse()),
				new CanonicalFixture(
						"place-resolution-partial-mixed-results.json",
						partialMixedResultsResponse()),
				new CanonicalFixture(
						"place-resolution-partial-lookup-failed.json",
						partialLookupFailedResponse()),
				new CanonicalFixture(
						"place-resolution-partial-equal-declared-zero-selectable.json",
						partialZeroSelectableResponse(2)),
				new CanonicalFixture(
						"place-resolution-partial-null-declared-zero-selectable.json",
						partialZeroSelectableResponse(null)),
				new CanonicalFixture(
						"place-resolution-source-incomplete-place-names-missing.json",
						noExtractedPlacesResponse(2)),
				new CanonicalFixture(
						"place-resolution-no-candidate-no-place-evidence.json",
						noExtractedPlacesResponse(null)),
				new CanonicalFixture(
						"place-resolution-no-candidate-unresolved-rows.json",
						noCandidateWithRowsResponse()),
				new CanonicalFixture(
						"place-resolution-busy-concurrency-limited.json",
						busyResponse()),
				new CanonicalFixture(
						"place-resolution-disabled-feature.json",
						disabledResponse()));
	}

	private static PlaceCandidateResolutionResponse fixtureResponse(String name) {
		return canonicalFixtures().stream()
			.filter(fixture -> fixture.name().equals(name))
			.findFirst()
			.orElseThrow()
			.response();
	}

	private static PlaceCandidateResolutionResponse readyAddressHintResponse() {
		String caption = "카페 핀팝 서울 마포구 백범로 12";
		Evidence nameEvidence = evidence(caption, "카페 핀팝");
		Evidence addressEvidence = evidence(caption, "서울 마포구 백범로 12");
		PlaceCandidate candidate = new PlaceCandidate(
				"kc-1-1", "KAKAO", "123", "카카오 장소",
				null, null, null, null,
				"서울특별시 마포구 신수동 1", null,
				new BigDecimal("126.941"), new BigDecimal("37.551"),
				"https://place.map.kakao.com/123", 1,
				CandidateRegionMatch.NOT_CONSTRAINED);
		PlaceLookupResult lookup = candidateLookup(PlaceLookupStatus.SINGLE_CANDIDATE,
				List.of(candidate));
		PlaceContextResolution place = new PlaceContextResolution(
				"pc-1",
				new NullableStringField("카페 핀팝", nameEvidence, List.of()),
				absentString(),
				absentString(),
				new NullableStringField("서울 마포구 백범로 12", addressEvidence, List.of()),
				absentString(),
				null,
				RegionStatus.MISSING,
				lookup);
		return contextResponse(
				"req-http-contract",
				caption,
				collection(caption, null),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(place),
				ResolutionStatus.READY,
				null,
				false);
	}

	private static PlaceCandidateResolutionResponse readyAmbiguousResponse() {
		String caption = "카페 알파";
		PlaceLookupResult lookup = candidateLookup(
				PlaceLookupStatus.AMBIGUOUS,
				List.of(
						candidate(1, 1, "101", "알파 성수점",
								CandidateRegionMatch.NOT_CONSTRAINED),
						candidate(1, 2, "102", "알파 홍대점",
								CandidateRegionMatch.NOT_CONSTRAINED)));
		return contextResponse(
				caption,
				collection(caption, null),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(place(caption, 1, "카페 알파", RegionStatus.MISSING, null, lookup)),
				ResolutionStatus.READY,
				null,
				false);
	}

	private static PlaceCandidateResolutionResponse readyVerifiedRegionResponse() {
		String caption = "카페 알파";
		EffectiveRegion region = new EffectiveRegion(
				EffectiveRegionSource.PLACE,
				"서울 마포구",
				"서울특별시",
				List.of("마포구"),
				CanonicalProvenance.ALIAS_TABLE,
				PlaceResolutionContract.REGION_POLICY_VERSION);
		PlaceLookupResult lookup = candidateLookup(
				PlaceLookupStatus.SINGLE_CANDIDATE,
				List.of(candidate(1, 1, "201", "알파 마포점", CandidateRegionMatch.VERIFIED)));
		return contextResponse(
				caption,
				collection(caption, null),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(place(caption, 1, "카페 알파", RegionStatus.CANONICAL, region, lookup)),
				ResolutionStatus.READY,
				null,
				false);
	}

	private static PlaceCandidateResolutionResponse partialMixedResultsResponse() {
		String caption = "2곳 카페 알파 카페 베타";
		List<PlaceContextResolution> places = List.of(
				place(
						caption,
						1,
						"카페 알파",
						RegionStatus.MISSING,
						null,
						candidateLookup(
								PlaceLookupStatus.SINGLE_CANDIDATE,
								List.of(candidate(1, 1, "301", "알파", CandidateRegionMatch.NOT_CONSTRAINED)))),
				place(caption, 2, "카페 베타", RegionStatus.MISSING, null, noCandidateLookup()));
		return contextResponse(
				caption,
				collection(caption, 2),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				places,
				ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS,
				false);
	}

	private static PlaceCandidateResolutionResponse partialLookupFailedResponse() {
		String caption = "2곳 카페 알파 카페 베타";
		List<PlaceContextResolution> places = List.of(
				place(
						caption,
						1,
						"카페 알파",
						RegionStatus.MISSING,
						null,
						candidateLookup(
								PlaceLookupStatus.SINGLE_CANDIDATE,
								List.of(candidate(1, 1, "401", "알파", CandidateRegionMatch.NOT_CONSTRAINED)))),
				place(caption, 2, "카페 베타", RegionStatus.MISSING, null, failedLookup()));
		return contextResponse(
				caption,
				collection(caption, 2),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				places,
				ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS,
				true);
	}

	private static PlaceCandidateResolutionResponse partialZeroSelectableResponse(Integer declared) {
		String caption = declared == null
				? "카페 알파 카페 베타"
				: declared + "곳 카페 알파 카페 베타";
		boolean providerMixed = declared != null;
		List<PlaceContextResolution> places = List.of(
				place(caption, 1, "카페 알파", RegionStatus.MISSING, null, noCandidateLookup()),
				place(
						caption,
						2,
						"카페 베타",
						RegionStatus.MISSING,
						null,
						providerMixed ? failedLookup() : noCandidateLookup()));
		return contextResponse(
				caption,
				collection(caption, declared),
				providerMixed
						? new StageOutcome<>(
								ContextExtractionStatus.SUCCEEDED, null, false, List.of())
						: new StageOutcome<>(
								ContextExtractionStatus.PARTIAL,
								"EVIDENCE_MISMATCH",
								false,
								List.of()),
				places,
				ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS,
				providerMixed);
	}

	private static PlaceCandidateResolutionResponse noExtractedPlacesResponse(Integer declared) {
		String caption = declared == null ? "오늘의 추천" : declared + "곳 추천";
		ResolutionStatus status = declared == null
				? ResolutionStatus.NO_CANDIDATE
				: ResolutionStatus.SOURCE_INCOMPLETE;
		ResolutionReasonCode reason = declared == null
				? ResolutionReasonCode.NO_PLACE_EVIDENCE
				: ResolutionReasonCode.PLACE_NAMES_MISSING;
		return contextResponse(
				caption,
				collection(caption, declared),
				new StageOutcome<>(
						ContextExtractionStatus.NO_CANDIDATE,
						"NO_SUPPORTED_PLACE",
						false,
						List.of()),
				List.of(),
				status,
				reason,
				false);
	}

	private static PlaceCandidateResolutionResponse noCandidateWithRowsResponse() {
		String caption = "2곳 카페 알파 카페 베타";
		List<PlaceContextResolution> places = List.of(
				place(caption, 1, "카페 알파", RegionStatus.MISSING, null, noCandidateLookup()),
				place(caption, 2, "카페 베타", RegionStatus.MISSING, null, noCandidateLookup()));
		return contextResponse(
				caption,
				collection(caption, 2),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				places,
				ResolutionStatus.NO_CANDIDATE,
				ResolutionReasonCode.NO_MATCHING_CANDIDATE,
				false);
	}

	private static PlaceCandidateResolutionResponse busyResponse() {
		return preAcquisitionResponse(
				new StageOutcome<>(
						AcquisitionStatus.BUSY,
						"CONCURRENCY_LIMITED",
						true,
						List.of()),
				ResolutionStatus.BUSY,
				ResolutionReasonCode.CONCURRENCY_LIMITED,
				true);
	}

	private static PlaceCandidateResolutionResponse disabledResponse() {
		return preAcquisitionResponse(
				new StageOutcome<>(AcquisitionStatus.NOT_STARTED, null, false, List.of()),
				ResolutionStatus.DISABLED,
				ResolutionReasonCode.FEATURE_DISABLED,
				false);
	}

	private static PlaceCandidateResolutionResponse preAcquisitionResponse(
			StageOutcome<AcquisitionStatus> acquisition,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				"req-contract-fixture",
				PlaceResolutionContract.PROCESSING_POLICY,
				input(),
				new Access(
						AccessDecision.NOT_EVALUATED,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				null,
				acquisition,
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

	private static PlaceCandidateResolutionResponse contextResponse(
			String caption,
			CollectionContext collection,
			StageOutcome<ContextExtractionStatus> context,
			List<PlaceContextResolution> places,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return contextResponse(
				"req-contract-fixture",
				caption,
				collection,
				context,
				places,
				status,
				reason,
				retryable);
	}

	private static PlaceCandidateResolutionResponse contextResponse(
			String requestId,
			String caption,
			CollectionContext collection,
			StageOutcome<ContextExtractionStatus> context,
			List<PlaceContextResolution> places,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				requestId,
				PlaceResolutionContract.PROCESSING_POLICY,
				input(),
				new Access(
						AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				document(caption),
				new StageOutcome<>(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				new StageOutcome<>(CleanupStatus.SUCCEEDED, null, false, List.of()),
				context,
				collection,
				places,
				hasSelectableCandidate(status, places) ? SAVE_PROOF : null,
				status,
				reason,
				rootWarnings(places),
				retryable);
	}

	private static Input input() {
		return new Input("INSTAGRAM", NORMALIZED_URL, InputRouteKind.POST);
	}

	private static SourceDocument document(String caption) {
		Caption sourceCaption = new Caption(
				caption,
				CaptionStatus.COLLECTED,
				null,
				caption.getBytes(StandardCharsets.UTF_8).length);
		CoverageChannel captionCoverage = new CoverageChannel(CaptionStatus.COLLECTED, null);
		CoverageChannel omitted = new CoverageChannel(
				CaptionStatus.OMITTED,
				ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
		return new SourceDocument(
				NORMALIZED_URL,
				"Abcde12345",
				ResolvedContentType.POST,
				sourceCaption,
				new Coverage(
						CoverageOverall.PARTIAL,
						new CoverageChannels(captionCoverage, omitted, omitted)),
				new Provenance(
						"APIFY_ACTOR",
						"apify/instagram-scraper",
						"3.1.24",
						"3.1.24",
						"apify-instagram-caption-source-preview-v2",
						"2026-08-09T00:00:00.000Z"),
				SOURCE_PREVIEW_URL);
	}

	private static boolean hasSelectableCandidate(
			ResolutionStatus status,
			List<PlaceContextResolution> places) {
		return (status == ResolutionStatus.READY || status == ResolutionStatus.PARTIAL)
				&& places.stream().anyMatch(place ->
						(place.lookup().status() == PlaceLookupStatus.SINGLE_CANDIDATE
								|| place.lookup().status() == PlaceLookupStatus.AMBIGUOUS)
								&& !place.lookup().candidates().isEmpty());
	}

	private static CollectionContext collection(String caption, Integer declaredCount) {
		if (declaredCount == null) {
			return new CollectionContext(
					absentString(),
					new NullableCountField(null, null, List.of()),
					new NullableBooleanField(null, null, List.of()));
		}
		Evidence countEvidence = evidence(caption, declaredCount + "곳");
		return new CollectionContext(
				absentString(),
				new NullableCountField(declaredCount, countEvidence, List.of()),
				new NullableBooleanField(declaredCount >= 2, countEvidence, List.of()));
	}

	private static PlaceContextResolution place(
			String caption,
			int ordinal,
			String name,
			RegionStatus regionStatus,
			EffectiveRegion effectiveRegion,
			PlaceLookupResult lookup) {
		return new PlaceContextResolution(
				"pc-" + ordinal,
				new NullableStringField(name, evidence(caption, name), List.of()),
				absentString(),
				absentString(),
				absentString(),
				absentString(),
				effectiveRegion,
				regionStatus,
				lookup);
	}

	private static PlaceCandidate candidate(
			int placeOrdinal,
			int rank,
			String providerPlaceId,
			String placeName,
			CandidateRegionMatch regionMatch) {
		return new PlaceCandidate(
				"kc-" + placeOrdinal + "-" + rank,
				"KAKAO",
				providerPlaceId,
				placeName,
				"음식점 > 카페",
				"CE7",
				"카페",
				"02-1234-5678",
				"서울특별시 마포구 서교동 " + rank,
				"서울특별시 마포구 월드컵로 " + rank,
				new BigDecimal("126.91" + rank),
				new BigDecimal("37.55" + rank),
				"https://place.map.kakao.com/" + providerPlaceId,
				rank,
				regionMatch);
	}

	private static PlaceLookupResult candidateLookup(
			PlaceLookupStatus status,
			List<PlaceCandidate> candidates) {
		return new PlaceLookupResult(
				status,
				null,
				List.of(),
				false,
				candidates.size(),
				candidates.size(),
				0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				zeroRejections(),
				true,
				candidates);
	}

	private static PlaceLookupResult noCandidateLookup() {
		return terminalLookup(
				PlaceLookupStatus.NO_CANDIDATE,
				PlaceLookupReasonCode.KAKAO_ZERO_RESULTS,
				false);
	}

	private static PlaceLookupResult failedLookup() {
		return terminalLookup(
				PlaceLookupStatus.FAILED,
				PlaceLookupReasonCode.KAKAO_UPSTREAM_UNAVAILABLE,
				true);
	}

	private static PlaceLookupResult terminalLookup(
			PlaceLookupStatus status,
			PlaceLookupReasonCode reason,
			boolean retryable) {
		return new PlaceLookupResult(
				status,
				reason,
				List.of(),
				retryable,
				0,
				0,
				0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				zeroRejections(),
				false,
				List.of());
	}

	private static RejectionReasonCounts zeroRejections() {
		return new RejectionReasonCounts(0, 0, 0, 0, 0, 0);
	}

	private static List<ResolutionWarningCode> rootWarnings(
			List<PlaceContextResolution> places) {
		List<ResolutionWarningCode> warnings = new ArrayList<>();
		boolean hasUnverifiedCandidate = places.stream()
			.flatMap(place -> place.lookup().candidates().stream())
			.anyMatch(candidate -> candidate.regionMatch() != CandidateRegionMatch.VERIFIED);
		if (hasUnverifiedCandidate) {
			warnings.add(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED);
		}
		boolean hasFailedLookup = places.stream().anyMatch(place ->
				place.lookup().status() == PlaceLookupStatus.TIMED_OUT
						|| place.lookup().status() == PlaceLookupStatus.RATE_LIMITED
						|| place.lookup().status() == PlaceLookupStatus.FAILED);
		if (hasFailedLookup) {
			warnings.add(ResolutionWarningCode.SOME_LOOKUPS_FAILED);
		}
		return List.copyOf(warnings);
	}

	private static NullableStringField absentString() {
		return new NullableStringField(null, null, List.of());
	}

	private static Evidence evidence(String caption, String quote) {
		int utf16 = caption.indexOf(quote);
		if (utf16 < 0) {
			throw new IllegalArgumentException("fixture quote missing from caption: " + quote);
		}
		int start = caption.codePointCount(0, utf16);
		return new Evidence(
				EvidenceChannel.CAPTION,
				quote,
				start,
				start + quote.codePointCount(0, quote.length()));
	}

	private static byte[] serialized(PlaceCandidateResolutionResponse response) {
		return ((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(response)).bytes();
	}

	private static byte[] resource(String name) throws Exception {
		try (InputStream input = Objects.requireNonNull(
				PlaceResolutionContractFixtureTest.class.getClassLoader()
					.getResourceAsStream("place-resolution/contract/" + name),
				"missing contract fixture: " + name)) {
			return input.readAllBytes();
		}
	}

	private static ScreenState screenState(ResolutionStatus status) {
		return switch (status) {
			case READY -> ScreenState.READY;
			case PARTIAL -> ScreenState.PARTIAL;
			case SOURCE_INCOMPLETE, NO_CANDIDATE -> ScreenState.NO_PLACES;
			case DISABLED, BUSY, SAFETY_BLOCKED, INVALID_OUTPUT, TIMED_OUT, RATE_LIMITED,
					FAILED -> ScreenState.FAILED;
		};
	}

	private static RowState rowState(PlaceLookupStatus status) {
		return switch (status) {
			case SINGLE_CANDIDATE -> RowState.SINGLE_CANDIDATE;
			case AMBIGUOUS -> RowState.NEEDS_CHOICE;
			case NO_CANDIDATE, SOURCE_INCOMPLETE -> RowState.UNRESOLVED;
			case NOT_STARTED, TIMED_OUT, RATE_LIMITED, FAILED -> RowState.LOOKUP_FAILED;
		};
	}

	private enum ScreenState {
		READY,
		PARTIAL,
		NO_PLACES,
		FAILED
	}

	private enum RowState {
		SINGLE_CANDIDATE,
		NEEDS_CHOICE,
		UNRESOLVED,
		LOOKUP_FAILED
	}

	private record CanonicalFixture(
			String name,
			PlaceCandidateResolutionResponse response) {
	}
}
