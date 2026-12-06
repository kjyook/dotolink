package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;

import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import org.junit.jupiter.api.Test;

class LiveCalibrationProtocolTest {

	@Test
	void parsesTheExactFiveCaseManifestWithoutPersistingTargetsInTheResultContract() {
		byte[] bytes = LiveCalibrationTestFixtures.manifestJson()
				.getBytes(StandardCharsets.UTF_8);

		LiveCalibrationProtocol.Manifest manifest = LiveCalibrationProtocol.parseManifest(
				bytes,
				"calibration-15-v1",
				LiveCalibrationProtocol.sha256(bytes),
				new NormalizeInstagramUrlService());

		assertThat(manifest.cases()).extracting(LiveCalibrationProtocol.ManifestCase::caseId)
				.containsExactly("case01", "case02", "case03", "case04", "case05");
	}

	@Test
	void rejectsManifestOrderDigestAndNormalizationCollisionBeforeProviderComposition() {
		byte[] bytes = LiveCalibrationTestFixtures.manifestJson()
				.replace("case01", "case05")
				.getBytes(StandardCharsets.UTF_8);

		assertThatThrownBy(() -> LiveCalibrationProtocol.parseManifest(
				bytes,
				"calibration-15-v1",
				LiveCalibrationProtocol.sha256(bytes),
				new NormalizeInstagramUrlService()))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
					.hasMessage("manifest case order mismatch");
	}

	@Test
	void manifestRejectsUnknownDuplicateOversizeDigestAndCanonicalTargetDrift() {
		String valid = LiveCalibrationTestFixtures.manifestJson();

		assertManifestRejected(valid.replace(
				"\"cases\":[", "\"unknown\":true,\"cases\":["));
		assertManifestRejected(valid.replaceFirst(
				"\\\"caseId\\\":\\\"case01\\\"",
				"\\\"caseId\\\":\\\"case01\\\",\\\"caseId\\\":\\\"case01\\\""));
		assertManifestRejected(valid.replace(
				"https://www.instagram.com/p/TestCase05/",
				"https://www.instagram.com/p/TestCase01/"));
		assertManifestRejected(valid.replace(
				"https://www.instagram.com/p/TestCase01/",
				"https://www.instagram.com/p/TestCase01/?query=forbidden"));

		byte[] validBytes = valid.getBytes(StandardCharsets.UTF_8);
		assertThatThrownBy(() -> LiveCalibrationProtocol.parseManifest(
				validBytes, "calibration-15-v1", "sha256:" + "0".repeat(64),
				new NormalizeInstagramUrlService()))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
				.hasMessage("manifest binding mismatch");
		byte[] oversized = new byte[LiveCalibrationProtocol.MANIFEST_BYTE_CAP + 1];
		assertThatThrownBy(() -> LiveCalibrationProtocol.parseManifest(
				oversized, "calibration-15-v1", LiveCalibrationProtocol.sha256(oversized),
				new NormalizeInstagramUrlService()))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
				.hasMessage("manifest binding mismatch");
	}

	@Test
	void executionBindingIsClosedOrderedAndDigestBound() {
		LiveCalibrationProtocol.ExecutionBinding binding = LiveCalibrationProtocol.parseBinding(
				LiveCalibrationTestFixtures.bindingRecord(), "calibration-15-v1");

		assertThat(binding.providerConfigSha256()).isEqualTo(
				LiveCalibrationProtocol.sha256(binding.providerConfig().canonicalBytes()));
		assertThat(binding.javaRuntimeId().canonicalLine())
				.isEqualTo(LiveCalibrationProtocol.currentRuntimeId().canonicalLine());

		assertThatThrownBy(() -> LiveCalibrationProtocol.parseBinding(
				LiveCalibrationTestFixtures.bindingRecord().replace(
						"manifestSha256:", "unknownField:"),
				"calibration-15-v1"))
					.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class);
	}

	@Test
	void executionBindingRejectsMissingDuplicateReorderedAndNoncanonicalConfig() {
		String valid = LiveCalibrationTestFixtures.bindingRecord();
		assertBindingRejected(valid.replaceFirst("manifestSha256: sha256:[a-f0-9]+\\n", ""));
		assertBindingRejected(valid.replace(
				"specRef: " + "1".repeat(40) + "\nimplementationRef: " + "2".repeat(40),
				"implementationRef: " + "2".repeat(40) + "\nspecRef: " + "1".repeat(40)));
		String duplicateBlock = valid.replace(
				"\n## Rollback Plan",
				"\n```text\n" + LiveCalibrationProtocol.BINDING_VERSION + "\n```\n\n## Rollback Plan");
		assertBindingRejected(duplicateBlock);
		assertBindingRejected(valid.replace(
				"\"APIFY_ENABLED\":true", "\"APIFY_ENABLED\":false"));
	}

	@Test
	void providerConfigRequiresTheClosedSevenFieldProductionTuple() {
		assertThatThrownBy(() -> LiveCalibrationProtocol.providerConfigFrom(key -> null))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class);
		assertThatThrownBy(() -> LiveCalibrationProtocol.providerConfigFrom(key -> switch (key) {
			case "APIFY_ACTOR_BUILD" -> "latest";
			case "APIFY_MAX_TOTAL_CHARGE_USD" -> "0.05";
			default -> "true";
		}))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
				.hasMessage("actor build mismatch");
		assertThatThrownBy(() -> LiveCalibrationProtocol.providerConfigFrom(key -> switch (key) {
			case "APIFY_ACTOR_BUILD" -> "1.2.3";
			case "APIFY_MAX_TOTAL_CHARGE_USD" -> "0.06";
			default -> "true";
		}))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
				.hasMessage("Apify cost cap mismatch");
	}

	private static void assertManifestRejected(String json) {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		assertThatThrownBy(() -> LiveCalibrationProtocol.parseManifest(
				bytes, "calibration-15-v1", LiveCalibrationProtocol.sha256(bytes),
				new NormalizeInstagramUrlService()))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class);
	}

	private static void assertBindingRejected(String record) {
		assertThatThrownBy(() -> LiveCalibrationProtocol.parseBinding(
				record, "calibration-15-v1"))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class);
	}
}
