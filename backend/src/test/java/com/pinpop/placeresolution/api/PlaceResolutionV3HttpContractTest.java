package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AccessDecision;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.InputRouteKind;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.Acquisition;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.Cleanup;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ContextExtraction;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ContextOrigin;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourcePresentation;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourcePresentationStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourceTag;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourceTagType;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionV3Contract;
import org.junit.jupiter.api.Test;

class PlaceResolutionV3HttpContractTest {

	@Test
	void serializesTheSeparateClosedV3RootInExactMemberOrder() throws Exception {
		PlaceCandidateResolutionResponseV3 response = disabled();
		String json = new String(
				((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(response)).bytes(),
				StandardCharsets.UTF_8);
		String sharedGolden = java.nio.file.Files.readString(java.nio.file.Path.of(
				"..", "frontend", "packages", "shared", "src", "place-resolution", "fixtures",
				"place-resolution-v3-disabled-cache.json"), StandardCharsets.UTF_8).stripTrailing();

		assertThat(json).isEqualTo(sharedGolden);
		assertThat(json).startsWith(
				"{\"schemaVersion\":\"instagram-place-candidate-resolution.v3\","
						+ "\"requestId\":\"req-v3\",\"processingPolicy\":"
						+ "\"PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SOURCE_PRESENTATION_AND_SAVE_PROOF_V2\"");
		assertThat(json.indexOf("\"sourcePresentation\""))
				.isGreaterThan(json.indexOf("\"collectionContext\""))
				.isLessThan(json.indexOf("\"places\""));
	}

	@Test
	void rejectsPublicPresentationSymbolsAndCacheTerminalPayloadLeakage() {
		assertThatThrownBy(() -> new SourceTag(SourceTagType.CATEGORY, "#카페"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SourcePresentation(
				SourcePresentationStatus.NOT_STATED, null,
				List.of(new SourceTag(SourceTagType.CATEGORY, "카페"))))
				.isInstanceOf(IllegalArgumentException.class);
		SourcePresentation redacted = new SourcePresentation(
				SourcePresentationStatus.AVAILABLE, "성수 카페",
				List.of(new SourceTag(SourceTagType.CATEGORY, "카페")));
		assertThat(redacted.toString()).doesNotContain("성수", "카페")
				.contains("values=<redacted>");
		assertThat(redacted.tags().getFirst().toString()).doesNotContain("카페")
				.contains("text=<redacted>");

		PlaceCandidateResolutionResponseV3 base = disabled();
		assertThatThrownBy(() -> new PlaceCandidateResolutionResponseV3(
				base.schemaVersion(), base.requestId(), base.processingPolicy(), base.input(),
				base.access(), base.document(), base.acquisition(), base.cleanup(),
				base.contextExtraction(), base.collectionContext(), base.sourcePresentation(),
				base.places(), "proof-must-not-leak", base.status(), base.reasonCode(),
				base.warningCodes(), base.retryable()))
				.isInstanceOf(IllegalArgumentException.class);

		assertThatThrownBy(() -> new PlaceCandidateResolutionResponseV3(
				base.schemaVersion(), "bad\nrequest", base.processingPolicy(), base.input(),
				base.access(), base.document(), base.acquisition(), base.cleanup(),
				base.contextExtraction(), base.collectionContext(), base.sourcePresentation(),
				base.places(), base.saveProof(), base.status(), base.reasonCode(),
				base.warningCodes(), base.retryable()))
				.isInstanceOf(IllegalArgumentException.class);

		assertThatThrownBy(() -> new PlaceCandidateResolutionResponseV3(
				base.schemaVersion(), base.requestId(), base.processingPolicy(), base.input(),
				base.access(), base.document(), base.acquisition(), base.cleanup(),
				new ContextExtraction(ContextExtractionStatus.DISABLED,
						"SOURCE_CONTEXT_CACHE_DISABLED", false, List.of(),
						ContextOrigin.GEMINI_CURRENT_REQUEST),
				null, null, List.of(), null, base.status(), base.reasonCode(),
				List.of(), false))
				.isInstanceOf(IllegalArgumentException.class);

		assertThatThrownBy(() -> new PlaceCandidateResolutionResponse.Provenance(
				"APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
				PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION,
				"2026-08-09T00:00:00.000Z"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static PlaceCandidateResolutionResponseV3 disabled() {
		return new PlaceCandidateResolutionResponseV3(
				PlaceResolutionV3Contract.SCHEMA_VERSION, "req-v3",
				PlaceResolutionV3Contract.PROCESSING_POLICY,
				new Input("INSTAGRAM", "https://www.instagram.com/p/DemoPlace0X/",
						InputRouteKind.POST),
				new Access(AccessDecision.NOT_EVALUATED,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				null,
				new Acquisition(AcquisitionStatus.NOT_STARTED, null, false, List.of()),
				new Cleanup(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new ContextExtraction(ContextExtractionStatus.DISABLED,
						"SOURCE_CONTEXT_CACHE_DISABLED", false, List.of(), ContextOrigin.NONE),
				null, null, List.of(), null,
				ResolutionStatus.DISABLED, ResolutionReasonCode.FEATURE_DISABLED,
				List.of(), false);
	}
}
