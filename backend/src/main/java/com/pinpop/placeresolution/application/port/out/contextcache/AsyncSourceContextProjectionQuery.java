package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Exact immutable snapshot identity and ordered place identities required for projection. */
public final class AsyncSourceContextProjectionQuery {

	private final UUID snapshotId;
	private final byte[] sourceContentSha256;
	private final byte[] extractionContractSha256;
	private final byte[] extractionOutputSha256;
	private final List<String> placeContextIds;

	public AsyncSourceContextProjectionQuery(UUID snapshotId, byte[] sourceContentSha256,
			byte[] extractionContractSha256, byte[] extractionOutputSha256,
			List<String> placeContextIds) {
		this.snapshotId = Objects.requireNonNull(snapshotId, "snapshotId");
		this.sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
		this.extractionContractSha256 = digest(
				extractionContractSha256, "extractionContractSha256");
		this.extractionOutputSha256 = digest(
				extractionOutputSha256, "extractionOutputSha256");
		this.placeContextIds = List.copyOf(Objects.requireNonNull(
				placeContextIds, "placeContextIds"));
		if (this.placeContextIds.isEmpty() || this.placeContextIds.size() > 10
				|| this.placeContextIds.stream().anyMatch(Objects::isNull)) {
			throw new IllegalArgumentException("placeContextIds must contain 1..10 values");
		}
	}

	public UUID snapshotId() { return this.snapshotId; }
	public byte[] sourceContentSha256() { return this.sourceContentSha256.clone(); }
	public byte[] extractionContractSha256() { return this.extractionContractSha256.clone(); }
	public byte[] extractionOutputSha256() { return this.extractionOutputSha256.clone(); }
	public List<String> placeContextIds() { return this.placeContextIds; }

	private static byte[] digest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return Arrays.copyOf(value, value.length);
	}
}
