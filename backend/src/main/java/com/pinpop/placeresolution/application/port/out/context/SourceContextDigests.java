package com.pinpop.placeresolution.application.port.out.context;

import java.util.Arrays;
import java.util.HexFormat;

/** Content, extraction-contract and validated-output identities for one v2 extraction. */
public final class SourceContextDigests {

	private final byte[] sourceContentSha256;

	private final byte[] extractionContractSha256;

	private final byte[] extractionOutputSha256;

	private final String canonicalOutputJson;

	public SourceContextDigests(
			byte[] sourceContentSha256,
			byte[] extractionContractSha256,
			byte[] extractionOutputSha256,
			String canonicalOutputJson) {
		this.sourceContentSha256 = copyDigest(sourceContentSha256, "sourceContentSha256");
		this.extractionContractSha256 = copyDigest(
				extractionContractSha256, "extractionContractSha256");
		this.extractionOutputSha256 = copyDigest(
				extractionOutputSha256, "extractionOutputSha256");
		if (canonicalOutputJson == null || canonicalOutputJson.isEmpty()) {
			throw new IllegalArgumentException("canonicalOutputJson must be present");
		}
		this.canonicalOutputJson = canonicalOutputJson;
	}

	public byte[] sourceContentSha256() {
		return Arrays.copyOf(this.sourceContentSha256, this.sourceContentSha256.length);
	}

	public byte[] extractionContractSha256() {
		return Arrays.copyOf(this.extractionContractSha256, this.extractionContractSha256.length);
	}

	public byte[] extractionOutputSha256() {
		return Arrays.copyOf(this.extractionOutputSha256, this.extractionOutputSha256.length);
	}

	public String sourceContentHex() {
		return HexFormat.of().formatHex(this.sourceContentSha256);
	}

	public String extractionContractHex() {
		return HexFormat.of().formatHex(this.extractionContractSha256);
	}

	public String extractionOutputHex() {
		return HexFormat.of().formatHex(this.extractionOutputSha256);
	}

	public String canonicalOutputJson() {
		return this.canonicalOutputJson;
	}

	private static byte[] copyDigest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return Arrays.copyOf(value, value.length);
	}

	@Override
	public String toString() {
		return "SourceContextDigests[digests=<redacted>, canonicalOutputJson=<redacted>]";
	}
}
