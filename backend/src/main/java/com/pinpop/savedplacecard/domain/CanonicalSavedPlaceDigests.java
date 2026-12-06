package com.pinpop.savedplacecard.domain;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** The durable v1 framing and digest contract. */
public final class CanonicalSavedPlaceDigests {

	public static final String OBSERVATION_CONTEXT =
			"pinpop.saved-place-card.provider-observation.v1";

	public static final String IDEMPOTENCY_CONTEXT =
			"pinpop.saved-place-card.idempotency-key.v1";

	public static final String BATCH_CONTEXT = "pinpop.saved-place-card.batch-input.v1";

	public static final String BATCH_CONTEXT_V2 = "pinpop.saved-place-card.batch-input.v2";

	private static final byte NULL_MARKER = 0x00;

	private static final byte PRESENT_MARKER = 0x01;

	private CanonicalSavedPlaceDigests() {
	}

	public static byte[] observation(SavedPlaceCardBatch.Selection selection) {
		List<String> slots = new ArrayList<>();
		slots.add(OBSERVATION_CONTEXT);
		slots.add(selection.provider());
		slots.add(selection.providerPlaceId());
		slots.add(Long.toString(selection.providerObservedAtEpochSecond()));
		slots.add(Integer.toString(selection.handoffSnapshotRevision()));
		slots.add(selection.placeName());
		slots.add(selection.categoryName());
		slots.add(selection.categoryGroupCode());
		slots.add(selection.categoryGroupName());
		slots.add(selection.phone());
		slots.add(selection.addressName());
		slots.add(selection.roadAddressName());
		slots.add(selection.longitude().toPlainString());
		slots.add(selection.latitude().toPlainString());
		slots.add(selection.placeUrl());
		return sha256(slots);
	}

	public static byte[] idempotency(String canonicalKey) {
		return sha256(List.of(IDEMPOTENCY_CONTEXT, canonicalKey));
	}

	public static byte[] batchFingerprint(
			SavedPlaceCardBatch.Source source,
			List<SavedPlaceCardBatch.Selection> selections) {
		List<String> slots = new ArrayList<>();
		slots.add(BATCH_CONTEXT);
		slots.add(source.normalizedUrl());
		slots.add(source.platform());
		slots.add(source.resolvedContentType());
		if (source.preview() == null) {
			slots.add(null);
			slots.add(null);
			slots.add(null);
		}
		else {
			slots.add(source.preview().url());
			slots.add(Long.toString(source.preview().observedAtEpochSecond()));
			slots.add(source.preview().retentionClass());
		}
		slots.add(Integer.toString(selections.size()));
		for (SavedPlaceCardBatch.Selection selection : selections) {
			slots.add(selection.provider());
			slots.add(selection.providerPlaceId());
			slots.add(HexFormat.of().formatHex(selection.observationDigest()));
			slots.add(selection.captionPlaceName());
		}
		return sha256(slots);
	}

	public static byte[] batchFingerprintV2(
			SavedPlaceCardBatch.Source source,
			List<SavedPlaceCardBatch.Selection> selections,
			SavedPlaceCardBatch.SourceContextReference reference) {
		if (reference == null || selections.stream()
				.anyMatch(selection -> selection.placeContextId() == null)) {
			throw new IllegalArgumentException("v2 fingerprint requires source context refs");
		}
		List<String> slots = new ArrayList<>();
		slots.add(BATCH_CONTEXT_V2);
		slots.add(source.normalizedUrl());
		slots.add(source.platform());
		slots.add(source.resolvedContentType());
		if (source.preview() == null) {
			slots.add(null);
			slots.add(null);
			slots.add(null);
		}
		else {
			slots.add(source.preview().url());
			slots.add(Long.toString(source.preview().observedAtEpochSecond()));
			slots.add(source.preview().retentionClass());
		}
		slots.add(HexFormat.of().formatHex(reference.sourceContentSha256()));
		slots.add(HexFormat.of().formatHex(reference.extractionContractSha256()));
		slots.add(HexFormat.of().formatHex(reference.extractionOutputSha256()));
		slots.add(Integer.toString(selections.size()));
		for (SavedPlaceCardBatch.Selection selection : selections) {
			slots.add(selection.provider());
			slots.add(selection.providerPlaceId());
			slots.add(HexFormat.of().formatHex(selection.observationDigest()));
			slots.add(selection.captionPlaceName());
			slots.add(selection.placeContextId());
		}
		return sha256(slots);
	}

    public static byte[] batchFingerprintV4(SavedPlaceCardBatch.Source source,
            List<SavedPlaceCardBatch.Selection> selections) {
        List<String> slots = new ArrayList<>();
        slots.add("pinpop.saved-place-card-batch.v4");
        slots.add(HexFormat.of().formatHex(batchFingerprint(source, selections)));
        for (var selection : selections) {
            slots.add(selection.sourceOrigin()); slots.add(selection.placeContextId());
            var reference = selection.sourceContextReference();
            slots.add(reference == null ? null : reference.snapshotId().toString());
            slots.add(reference == null ? null : HexFormat.of().formatHex(reference.sourceContentSha256()));
            slots.add(reference == null ? null : HexFormat.of().formatHex(reference.extractionContractSha256()));
            slots.add(reference == null ? null : HexFormat.of().formatHex(reference.extractionOutputSha256()));
        }
        return sha256(slots);
    }

	public static byte[] framedBytes(List<String> orderedSlots) {
		if (orderedSlots == null || orderedSlots.isEmpty() || orderedSlots.getFirst() == null) {
			throw new IllegalArgumentException("a required context slot must be first");
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (String slot : orderedSlots) {
			if (slot == null) {
				bytes.write(NULL_MARKER);
				continue;
			}
			byte[] value = slot.getBytes(StandardCharsets.UTF_8);
			bytes.write(PRESENT_MARKER);
			bytes.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
			bytes.writeBytes(value);
		}
		return bytes.toByteArray();
	}

	public static int compareUnsigned(byte[] left, byte[] right) {
		if (left.length != 32 || right.length != 32) {
			throw new IllegalArgumentException("digest comparison requires two 32-byte values");
		}
		for (int index = 0; index < left.length; index++) {
			int comparison = Integer.compare(Byte.toUnsignedInt(left[index]),
					Byte.toUnsignedInt(right[index]));
			if (comparison != 0) {
				return comparison;
			}
		}
		return 0;
	}

	private static byte[] sha256(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

}
