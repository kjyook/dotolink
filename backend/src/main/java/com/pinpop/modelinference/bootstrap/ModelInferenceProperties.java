package com.pinpop.modelinference.bootstrap;

import java.time.Duration;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;

/**
 * Server-only model inference bindings. The capability stays default-off and the provider
 * credential is excluded from every {@code toString()} representation so configuration
 * diagnostics cannot disclose it.
 */
public final class ModelInferenceProperties {

	private boolean enabled;
	private Gemini gemini = new Gemini();

	public boolean isEnabled() {
		return this.enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public Gemini getGemini() {
		return this.gemini;
	}

	public void setGemini(Gemini gemini) {
		this.gemini = gemini == null ? new Gemini() : gemini;
	}

	@Override
	public String toString() {
		return "ModelInferenceProperties[enabled=" + this.enabled + ", gemini=" + this.gemini + "]";
	}

	public static final class Gemini {

		private String apiKey = "";
        private String recommendationInputPolicy = "";
		private String baseUri = "";
		private Duration requestTimeout = GeminiProtocol.DEFAULT_REQUEST_TIMEOUT;

        public String getRecommendationInputPolicy() { return recommendationInputPolicy; }
        public void setRecommendationInputPolicy(String value) { recommendationInputPolicy=value==null?"":value; }

		public String getApiKey() {
			return this.apiKey;
		}

		public void setApiKey(String apiKey) {
			this.apiKey = apiKey == null ? "" : apiKey;
		}

		public String getBaseUri() {
			return this.baseUri;
		}

		public void setBaseUri(String baseUri) {
			this.baseUri = baseUri == null ? "" : baseUri;
		}

		public Duration getRequestTimeout() {
			return this.requestTimeout;
		}

		public void setRequestTimeout(Duration requestTimeout) {
			this.requestTimeout = requestTimeout;
		}

		@Override
		public String toString() {
			return "Gemini[apiKey=<redacted>, baseUri=" + redactedBaseUri()
					+ ", requestTimeout=" + this.requestTimeout + "]";
		}

		/**
		 * An allowed base URI never carries userinfo, so a candidate holding the {@code @}
		 * delimiter is withheld whole rather than parsed. Parsing would have to agree with
		 * {@link java.net.URI} on where the authority ends, and it does not for an opaque form
		 * such as {@code user:secret@host}, which would leave the credential rendered.
		 */
		private String redactedBaseUri() {
			return this.baseUri.indexOf('@') < 0 ? this.baseUri : "<redacted>";
		}
	}
}
