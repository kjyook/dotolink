package com.pinpop.savedplacecard.domain.libraryux;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/** Exact required-frame digests used by immutable library mutation receipts. */
public final class SavedPlaceLibraryDigests {

	private static final byte[] KEY_NAMESPACE =
			"pinpop.saved-place-library.idempotency-key.v1".getBytes(StandardCharsets.UTF_8);
	private static final byte[] COMMAND_NAMESPACE =
			"pinpop.saved-place-library.mutation.v1".getBytes(StandardCharsets.UTF_8);

	private SavedPlaceLibraryDigests() {
	}

	public static byte[] idempotencyKey(UUID key) {
		return sha256(framed(KEY_NAMESPACE,
				key.toString().getBytes(StandardCharsets.UTF_8)));
	}

	public static byte[] command(
			Action action, UUID ownerId, UUID cardId, long revision, Boolean favorite) {
		SavedPlaceLibraryModels.requireRevision(revision);
		byte[] actionValue;
		if (action == Action.SET_FAVORITE) {
			if (favorite == null) throw new IllegalArgumentException("favorite is required");
			actionValue = Boolean.toString(favorite).getBytes(StandardCharsets.US_ASCII);
		}
		else {
			if (favorite != null) throw new IllegalArgumentException("remove has no favorite value");
			actionValue = new byte[0];
		}
		return sha256(framed(
				COMMAND_NAMESPACE,
				action.name().getBytes(StandardCharsets.US_ASCII),
				uuid(ownerId), uuid(cardId),
				Long.toString(revision).getBytes(StandardCharsets.US_ASCII),
				actionValue));
	}

	private static byte[] framed(byte[]... values) {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			DataOutputStream output = new DataOutputStream(bytes);
			for (byte[] value : values) {
				output.writeInt(value.length);
				output.write(value);
			}
			return bytes.toByteArray();
		}
		catch (IOException impossible) {
			throw new IllegalStateException("in-memory framing failed", impossible);
		}
	}

	private static byte[] uuid(UUID value) {
		return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits())
				.putLong(value.getLeastSignificantBits()).array();
	}

	private static byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 unavailable", impossible);
		}
	}

	public enum Action { SET_FAVORITE, REMOVE_CARD }
}
