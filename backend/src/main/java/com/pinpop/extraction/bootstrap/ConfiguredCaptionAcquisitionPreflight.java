package com.pinpop.extraction.bootstrap;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.infrastructure.apify.ApifyExecutionContext;

/** Resolves only the extraction feature and Apify prerequisites needed to acquire a caption. */
public final class ConfiguredCaptionAcquisitionPreflight implements CaptionAcquisitionPreflight {

	private static final BigDecimal MAX_ALLOWED_CHARGE_USD = new BigDecimal("0.05");
	private static final int MAX_CHARGE_QUERY_CHARACTERS = 64;
	private static final Pattern TRANSMISSIBLE_SECRET = Pattern.compile("[\\x21-\\x7e]+");

	private final ExtractionProviderProperties properties;

	public ConfiguredCaptionAcquisitionPreflight(ExtractionProviderProperties properties) {
		if (properties == null) {
			throw new IllegalArgumentException("extraction provider properties must be present");
		}
		this.properties = properties;
	}

	@Override
	public Result evaluate() {
		if (!this.properties.isProvidersEnabled()) {
			return rejected("FEATURE_DISABLED");
		}
		ExtractionProviderProperties.Apify apify = this.properties.getApify();
		if (!apify.isEnabled()) {
			return rejected("PROVIDER_DISABLED");
		}
		String actorBuild = apify.getActorBuild().trim();
		String apiToken = apify.getApiToken().trim();
		BigDecimal maxTotalChargeUsd = parseAllowedCharge(apify.getMaxTotalChargeUsd());
		if (!isTransmissibleSecret(apiToken)
				|| !PreviewContract.NUMERIC_BUILD_PATTERN.matcher(actorBuild).matches()
				|| maxTotalChargeUsd == null) {
			return rejected("MISSING_CONFIGURATION");
		}
		return new Ready(new ApifyExecutionContext(
				new ApifyConfiguration(apiToken, actorBuild, maxTotalChargeUsd)));
	}

	private static boolean isTransmissibleSecret(String value) {
		return TRANSMISSIBLE_SECRET.matcher(value).matches();
	}

	private static BigDecimal parseAllowedCharge(String rawValue) {
		if (rawValue == null || rawValue.isBlank()) {
			return null;
		}
		String normalized = rawValue.trim();
		if (normalized.length() > MAX_CHARGE_QUERY_CHARACTERS) {
			return null;
		}
		try {
			BigDecimal value = new BigDecimal(normalized);
			if (value.signum() <= 0 || value.compareTo(MAX_ALLOWED_CHARGE_USD) > 0) {
				return null;
			}
			if (value.scale() > MAX_CHARGE_QUERY_CHARACTERS
					|| value.stripTrailingZeros().toPlainString().length()
							> MAX_CHARGE_QUERY_CHARACTERS) {
				return null;
			}
			return value;
		}
		catch (ArithmeticException | NumberFormatException exception) {
			return null;
		}
	}

	private static Rejected rejected(String reasonCode) {
		return new Rejected(
				new AcquisitionOutcome(
						AcquisitionStatus.DISABLED, reasonCode, false, List.of()),
				new CleanupOutcome(
						CleanupStatus.NOT_APPLICABLE, null, false, List.of()));
	}
}
