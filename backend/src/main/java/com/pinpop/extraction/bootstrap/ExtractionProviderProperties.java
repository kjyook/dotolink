package com.pinpop.extraction.bootstrap;

/**
 * Server-only provider bindings. Provider credentials are deliberately excluded from every
 * {@code toString()} representation so configuration diagnostics cannot disclose them.
 */
public final class ExtractionProviderProperties {

	private boolean providersEnabled;
	private Apify apify = new Apify();

	public boolean isProvidersEnabled() {
		return this.providersEnabled;
	}

	public void setProvidersEnabled(boolean providersEnabled) {
		this.providersEnabled = providersEnabled;
	}

	public Apify getApify() {
		return this.apify;
	}

	public void setApify(Apify apify) {
		this.apify = apify == null ? new Apify() : apify;
	}

	@Override
	public String toString() {
		return "ExtractionProviderProperties[providersEnabled=" + this.providersEnabled
				+ ", apify=" + this.apify + "]";
	}

	public static final class Apify {

		private boolean enabled;
		private String apiToken = "";
		private String actorBuild = "";
		private String maxTotalChargeUsd = "";

		public boolean isEnabled() {
			return this.enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public String getApiToken() {
			return this.apiToken;
		}

		public void setApiToken(String apiToken) {
			this.apiToken = apiToken == null ? "" : apiToken;
		}

		public String getActorBuild() {
			return this.actorBuild;
		}

		public void setActorBuild(String actorBuild) {
			this.actorBuild = actorBuild == null ? "" : actorBuild;
		}

		public String getMaxTotalChargeUsd() {
			return this.maxTotalChargeUsd;
		}

		public void setMaxTotalChargeUsd(String maxTotalChargeUsd) {
			this.maxTotalChargeUsd = maxTotalChargeUsd == null ? "" : maxTotalChargeUsd;
		}

		@Override
		public String toString() {
			return "Apify[enabled=" + this.enabled + ", apiToken=<redacted>, actorBuild="
					+ this.actorBuild + ", maxTotalChargeUsd=" + this.maxTotalChargeUsd + "]";
		}
	}
}
