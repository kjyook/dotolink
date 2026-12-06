package com.pinpop.extraction.infrastructure.apify;

import java.math.BigDecimal;
import java.util.Objects;

/** Validated Apify settings supplied by the bootstrap composition root. */
public record ApifyConfiguration(
		String credential,
		String providerBuild,
		BigDecimal maxTotalChargeUsd) {

	public ApifyConfiguration {
		Objects.requireNonNull(credential, "credential");
		Objects.requireNonNull(providerBuild, "providerBuild");
		Objects.requireNonNull(maxTotalChargeUsd, "maxTotalChargeUsd");
	}

	/** Canonical non-exponent decimal form used by the provider query string. */
	public String maxTotalChargeUsdQueryValue() {
		return this.maxTotalChargeUsd.stripTrailingZeros().toPlainString();
	}

	@Override
	public String toString() {
		return "ApifyConfiguration[credential=<redacted>, providerBuild="
				+ this.providerBuild + ", maxTotalChargeUsd="
				+ maxTotalChargeUsdQueryValue() + "]";
	}
}
