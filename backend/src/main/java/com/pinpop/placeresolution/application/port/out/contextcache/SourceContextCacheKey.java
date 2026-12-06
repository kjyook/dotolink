package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Arrays;

/** Content-addressed identity of one source-context extraction attempt. */
public final class SourceContextCacheKey {

	private final byte[] sourceContentSha256;

	private final byte[] extractionContractSha256;

	public SourceContextCacheKey(byte[] sourceContentSha256, byte[] extractionContractSha256) {
		this.sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
		this.extractionContractSha256 = digest(
				extractionContractSha256, "extractionContractSha256");
	}

	public byte[] sourceContentSha256() {
		return this.sourceContentSha256.clone();
	}

	public byte[] extractionContractSha256() {
		return this.extractionContractSha256.clone();
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof SourceContextCacheKey key
				&& Arrays.equals(this.sourceContentSha256, key.sourceContentSha256)
				&& Arrays.equals(this.extractionContractSha256,
						key.extractionContractSha256);
	}

	@Override
	public int hashCode() {
		return 31 * Arrays.hashCode(this.sourceContentSha256)
				+ Arrays.hashCode(this.extractionContractSha256);
	}

	@Override
	public String toString() {
		return "SourceContextCacheKey[digests=<redacted>]";
	}

	private static byte[] digest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return value.clone();
	}
}
