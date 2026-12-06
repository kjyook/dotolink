package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.infrastructure.apify.ApifyExecutionContext;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

public class ConfiguredProviderPreflightTest {

	private static final ModelInferenceSession SESSION = new ModelInferenceSession() {
		@Override
		public String toString() {
			return "TestSession[<redacted>]";
		}
	};

	@Test
	void evaluatesEveryLocalPrerequisiteInTheApprovedOrder() {
		AtomicInteger readinessCalls = new AtomicInteger();
		CheckModelInferenceReadinessUseCase countingReadiness = () -> {
			readinessCalls.incrementAndGet();
			return new ModelInferenceReadiness.Ready(SESSION);
		};

		ExtractionProviderProperties properties = validProperties();
		properties.setProvidersEnabled(false);
		properties.getApify().setEnabled(false);
		assertSourceRejected(
				new ConfiguredProviderPreflight(properties, countingReadiness).evaluate(),
				"FEATURE_DISABLED");

		properties.setProvidersEnabled(true);
		assertSourceRejected(
				new ConfiguredProviderPreflight(properties, countingReadiness).evaluate(),
				"PROVIDER_DISABLED");

		properties.getApify().setEnabled(true);
		properties.getApify().setApiToken("");
		assertSourceRejected(
				new ConfiguredProviderPreflight(properties, countingReadiness).evaluate(),
				"MISSING_CONFIGURATION");
		// The Apify stage rejected every one of these, so the Gemini stage never ran.
		assertThat(readinessCalls).hasValue(0);

		properties.getApify().setApiToken("__apify_test_secret__");
		assertExtractionRejected(
				new ConfiguredProviderPreflight(properties, notReady(
						ModelInferenceReadiness.NotReady.Reason.DISABLED)).evaluate(),
				"PROVIDER_DISABLED");
		assertExtractionRejected(
				new ConfiguredProviderPreflight(properties, notReady(
						ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED)).evaluate(),
				"MISSING_CONFIGURATION");
	}

	@ParameterizedTest
	@MethodSource("invalidCaps")
	void rejectsInvalidCostCapBeforeAnyProviderConfigurationCanBeResolved(String invalidCap) {
		ExtractionProviderProperties properties = validProperties();
		properties.getApify().setMaxTotalChargeUsd(invalidCap);

		assertSourceRejected(
				new ConfiguredProviderPreflight(properties, ready()).evaluate(),
				"MISSING_CONFIGURATION");
	}

	private static Stream<String> invalidCaps() {
		return Stream.of(
				"",
				"NaN",
				"Infinity",
				"-0.01",
				"0",
				"0.0500001",
				"1e1000",
				"1e-2147483647",
				"0." + "0".repeat(64) + "1",
				"not-money");
	}

	@Test
	void acceptsTheLongestCanonicalCostRepresentationAtTheSafetyBoundary() {
		ExtractionProviderProperties properties = validProperties();
		properties.getApify().setMaxTotalChargeUsd("1e-62");

		ProviderPreflightResult result =
				new ConfiguredProviderPreflight(properties, ready()).evaluate();

		assertThat(result).isInstanceOf(ProviderPreflightResult.Ready.class);
		assertThat(apifyContext(result).configuration()
			.maxTotalChargeUsdQueryValue())
			.hasSize(64)
			.endsWith("1");
	}

	@Test
	void requiresNumericBuildAndBothServerOnlySecrets() {
		ExtractionProviderProperties properties = validProperties();
		properties.getApify().setActorBuild("latest");
		assertSourceRejected(
				new ConfiguredProviderPreflight(properties, ready()).evaluate(),
				"MISSING_CONFIGURATION");

		// The Gemini secret now lives with the capability; an unusable one reports MISCONFIGURED.
		properties.getApify().setActorBuild("1.2.3");
		assertExtractionRejected(
				new ConfiguredProviderPreflight(properties, () -> new ModelInferenceReadiness.NotReady(
						ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED)).evaluate(),
				"MISSING_CONFIGURATION");
	}

	@ParameterizedTest
	@MethodSource("credentialsThatCannotBeSentAsAHeaderValue")
	void rejectsCredentialsThatCannotBeSentAsAHeaderValue(String rejected) {
		// The JDK's header validation reports the value it rejected, so a credential that could not
		// be placed in a header must be stopped here rather than surfacing verbatim in an unchecked
		// exception message and from there into an error log. The Gemini credential moved to the
		// model inference capability, whose own readiness check enforces the same property.
		ExtractionProviderProperties withApifyToken = validProperties();
		withApifyToken.getApify().setApiToken(rejected);
		assertSourceRejected(
				new ConfiguredProviderPreflight(withApifyToken, ready()).evaluate(),
				"MISSING_CONFIGURATION");
	}

	private static Stream<String> credentialsThatCannotBeSentAsAHeaderValue() {
		return Stream.of(
				"__secret\nwith_newline__",
				"__secret\rwith_return__",
				"__secret\u0000with_nul__",
				"__secret\u0007with_bell__",
				"__secret with_space__",
				"__secret\twith_tab__",
				"__secret\u00a0with_nbsp__",
				"",
				"   ");
	}

	@Test
	void trimsSurroundingWhitespaceOffTheApifyCredential() {
		// The reachable operational mistake is a trailing newline from file, echo or secret-mount
		// injection. Trimming keeps it from ever reaching the header builder.
		ExtractionProviderProperties properties = validProperties();
		properties.getApify().setApiToken("  __apify_test_secret__\n");

		ProviderPreflightResult result =
				new ConfiguredProviderPreflight(properties, ready()).evaluate();

		assertThat(result).isInstanceOf(ProviderPreflightResult.Ready.class);
		assertThat(apifyContext(result).configuration().credential())
			.isEqualTo("__apify_test_secret__");
	}

	@Test
	void resolvesCanonicalCostWithoutLeakingCredentials() {
		ExtractionProviderProperties properties = validProperties();
		properties.getApify().setMaxTotalChargeUsd("5e-2");

		ProviderPreflightResult result =
				new ConfiguredProviderPreflight(properties, ready()).evaluate();

		assertThat(result).isInstanceOf(ProviderPreflightResult.Ready.class);
		assertThat(apifyContext(result).configuration().maxTotalChargeUsdQueryValue())
			.isEqualTo("0.05");
		assertThat(result.toString())
			.doesNotContain("__apify_test_secret__")
			.contains("<redacted>");
		assertThat(properties.toString())
			.doesNotContain("__apify_test_secret__")
			.contains("<redacted>");
	}

	@Test
	void readyPinsTheSessionItsOwnReadinessCheckIssued() {
		ExtractionProviderProperties properties = validProperties();
		ProviderPreflightResult ready =
				new ConfiguredProviderPreflight(properties, ready()).evaluate();

		properties.getApify().setApiToken("mutated-apify-secret");
		properties.getApify().setActorBuild("9.9.9");

		ApifyExecutionContext captionContext = apifyContext(ready);
		ModelInferenceExecutionContext placeContext = placeContext(ready);
		assertThat(captionContext.configuration().credential())
			.isEqualTo("__apify_test_secret__");
		assertThat(captionContext.configuration().providerBuild()).isEqualTo("1.2.3");
		assertThat(placeContext.session()).isSameAs(SESSION);
		assertThat(placeContext.toString()).contains("<redacted>");
	}

	public static ExtractionProviderProperties validProperties() {
		ExtractionProviderProperties properties = new ExtractionProviderProperties();
		properties.setProvidersEnabled(true);
		properties.getApify().setEnabled(true);
		properties.getApify().setApiToken("__apify_test_secret__");
		properties.getApify().setActorBuild("1.2.3");
		properties.getApify().setMaxTotalChargeUsd("0.05");
		return properties;
	}

	public static CheckModelInferenceReadinessUseCase ready() {
		return () -> new ModelInferenceReadiness.Ready(SESSION);
	}

	private static CheckModelInferenceReadinessUseCase notReady(
			ModelInferenceReadiness.NotReady.Reason reason) {
		return () -> new ModelInferenceReadiness.NotReady(reason);
	}

	private static void assertSourceRejected(ProviderPreflightResult result, String reasonCode) {
		assertThat(result).isInstanceOfSatisfying(ProviderPreflightResult.Rejected.class, rejected -> {
			assertThat(rejected.acquisition().status()).isEqualTo(AcquisitionStatus.DISABLED);
			assertThat(rejected.acquisition().reasonCode()).isEqualTo(reasonCode);
			assertThat(rejected.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
			assertThat(rejected.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);
		});
	}

	private static void assertExtractionRejected(ProviderPreflightResult result, String reasonCode) {
		assertThat(result).isInstanceOfSatisfying(ProviderPreflightResult.Rejected.class, rejected -> {
			assertThat(rejected.acquisition().status()).isEqualTo(AcquisitionStatus.NOT_STARTED);
			assertThat(rejected.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
			assertThat(rejected.extraction().status()).isEqualTo(ExtractionStatus.DISABLED);
			assertThat(rejected.extraction().reasonCode()).isEqualTo(reasonCode);
		});
	}

	private static ApifyExecutionContext apifyContext(ProviderPreflightResult result) {
		return (ApifyExecutionContext) ((ProviderPreflightResult.Ready) result).captionContext();
	}

	private static ModelInferenceExecutionContext placeContext(ProviderPreflightResult result) {
		return (ModelInferenceExecutionContext)
				((ProviderPreflightResult.Ready) result).placeContext();
	}
}
