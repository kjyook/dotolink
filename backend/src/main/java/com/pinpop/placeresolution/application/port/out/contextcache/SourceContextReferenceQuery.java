package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.List;
import java.util.Objects;

/** Exact proof-v2 cache binding requested before a trusted save handoff exists. */
public final class SourceContextReferenceQuery {

	private final SourceContextCacheKey key;

	private final byte[] extractionOutputSha256;

	private final List<String> placeContextIds;

	public SourceContextReferenceQuery(
			byte[] sourceContentSha256,
			byte[] extractionContractSha256,
			byte[] extractionOutputSha256,
			List<String> placeContextIds) {
		this.key = new SourceContextCacheKey(
				sourceContentSha256, extractionContractSha256);
		if (extractionOutputSha256 == null || extractionOutputSha256.length != 32) {
			throw new IllegalArgumentException(
					"extractionOutputSha256 must contain exactly 32 bytes");
		}
		this.extractionOutputSha256 = extractionOutputSha256.clone();
		this.placeContextIds = List.copyOf(Objects.requireNonNull(
				placeContextIds, "placeContextIds"));
		if (this.placeContextIds.isEmpty() || this.placeContextIds.size() > 10
				|| this.placeContextIds.stream().anyMatch(Objects::isNull)) {
			throw new IllegalArgumentException("placeContextIds must contain 1..10 values");
		}
	}

	public SourceContextCacheKey key() {
		return this.key;
	}

	public byte[] extractionOutputSha256() {
		return this.extractionOutputSha256.clone();
	}

	public List<String> placeContextIds() {
		return this.placeContextIds;
	}

	@Override
	public String toString() {
		return "SourceContextReferenceQuery[fields=<redacted>]";
	}
}
