package com.pinpop.placeresolution.bootstrap;

import com.pinpop.placeresolution.infrastructure.kakao.KakaoProtocol;

/** Default-off runtime bindings; the Kakao credential is always redacted from diagnostics. */
public final class PlaceResolutionProperties {

	private boolean enabled;

	private boolean manualSearchEnabled;
	private boolean qualityEnabled;

	public boolean isManualSearchEnabled() { return this.manualSearchEnabled; }
	public void setManualSearchEnabled(boolean enabled) { this.manualSearchEnabled = enabled; }
	public boolean isQualityEnabled() { return this.qualityEnabled; }
	public void setQualityEnabled(boolean enabled) { this.qualityEnabled = enabled; }

	private Kakao kakao = new Kakao();

	private SaveProof saveProof = new SaveProof();

	private SourceContextCache sourceContextCache = new SourceContextCache();

	public boolean isEnabled() {
		return this.enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public Kakao getKakao() {
		return this.kakao;
	}

	public void setKakao(Kakao kakao) {
		this.kakao = kakao == null ? new Kakao() : kakao;
	}

	public SaveProof getSaveProof() {
		return this.saveProof;
	}

	public void setSaveProof(SaveProof saveProof) {
		this.saveProof = saveProof == null ? new SaveProof() : saveProof;
	}

	public SourceContextCache getSourceContextCache() {
		return this.sourceContextCache;
	}

	public void setSourceContextCache(SourceContextCache sourceContextCache) {
		this.sourceContextCache = sourceContextCache == null
				? new SourceContextCache() : sourceContextCache;
	}

	boolean isKakaoConfigured() {
		try {
			KakaoProtocol.requireCredential(this.kakao.restApiKey);
			return true;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	@Override
	public String toString() {
		return "PlaceResolutionProperties[enabled=" + this.enabled
				+ ", kakao=" + this.kakao + ", saveProof=" + this.saveProof
				+ ", sourceContextCache=" + this.sourceContextCache + "]";
	}

	public static final class Kakao {

		private boolean enabled;

		private String restApiKey = "";

		public boolean isEnabled() {
			return this.enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public String getRestApiKey() {
			return this.restApiKey;
		}

		public void setRestApiKey(String restApiKey) {
			this.restApiKey = restApiKey == null ? "" : restApiKey;
		}

		@Override
		public String toString() {
			return "Kakao[enabled=" + this.enabled + ", restApiKey=<redacted>]";
		}
	}

	/** API-only keyring holder; diagnostics never project a key or key ID. */
	public static final class SaveProof {

		private String keys = "";

		private String activeKid = "";

		public String getKeys() {
			return this.keys;
		}

		public void setKeys(String keys) {
			this.keys = keys == null ? "" : keys;
		}

		public String getActiveKid() {
			return this.activeKid;
		}

		public void setActiveKid(String activeKid) {
			this.activeKid = activeKid == null ? "" : activeKid;
		}

		@Override
		public String toString() {
			return "SaveProof[keys=<redacted>, activeKid=<redacted>]";
		}
	}

	/** Default-off public-derived cache configuration. */
	public static final class SourceContextCache {

		private boolean enabled;
        private boolean flightsEnabled;
        private long flightWaitMillis=20_000;
        public boolean isFlightsEnabled() { return flightsEnabled; }
        public void setFlightsEnabled(boolean value) { flightsEnabled=value; }
        public long getFlightWaitMillis() { return flightWaitMillis; }
        public void setFlightWaitMillis(long value) {
            if(value<1 || value>120_000) throw new IllegalArgumentException("flight wait must be 1..120000 ms");
            flightWaitMillis=value;
        }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { enabled=value; }
        @Override public String toString() {
            return "SourceContextCache[enabled=" + enabled + ", flightsEnabled=" + flightsEnabled + ", flightWaitMillis=" + flightWaitMillis + "]";
		}
	}
}
