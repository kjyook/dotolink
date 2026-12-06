package com.pinpop.placeresolution.application.port.in;

/** Deterministically derives the two pre-Gemini cache-key digests from current profile bytes. */
@FunctionalInterface
public interface SourceContextCacheIdentityUseCase {

	Identity identify(String exactCaption);

	record Identity(byte[] sourceContentSha256, byte[] extractionContractSha256) {

		public Identity {
			if (sourceContentSha256 == null || sourceContentSha256.length != 32
					|| extractionContractSha256 == null
					|| extractionContractSha256.length != 32) {
				throw new IllegalArgumentException("cache identity requires two SHA-256 digests");
			}
			sourceContentSha256 = sourceContentSha256.clone();
			extractionContractSha256 = extractionContractSha256.clone();
		}

		@Override
		public byte[] sourceContentSha256() {
			return this.sourceContentSha256.clone();
		}

		@Override
		public byte[] extractionContractSha256() {
			return this.extractionContractSha256.clone();
		}

		@Override
		public String toString() {
			return "Identity[digests=<redacted>]";
		}
	}
}
