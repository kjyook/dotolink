package com.pinpop.providerconcurrency.application.service;

public enum ProviderConcurrencyMode {
	PROVIDER_SCOPED("provider-scoped"),
	CURRENT_GLOBAL_FAIL_FAST("current-global-fail-fast");

	private final String propertyValue;

	ProviderConcurrencyMode(String propertyValue) {
		this.propertyValue = propertyValue;
	}

	public String propertyValue() {
		return this.propertyValue;
	}

	public static ProviderConcurrencyMode parse(String value) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("provider concurrency mode must be present");
		}
		for (ProviderConcurrencyMode mode : values()) {
			if (mode.propertyValue.equals(value)) {
				return mode;
			}
		}
		throw new IllegalArgumentException("unknown provider concurrency mode");
	}
}
