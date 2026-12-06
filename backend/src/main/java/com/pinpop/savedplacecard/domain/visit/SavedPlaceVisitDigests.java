package com.pinpop.savedplacecard.domain.visit;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Version;

/** Canonical v1 length-prefixed request and idempotency digests. */
public final class SavedPlaceVisitDigests {

	public static final String IDEMPOTENCY_PURPOSE =
			"pinpop.saved-place-visit.idempotency-key.v1";

	public static final String MUTATION_PURPOSE =
			"pinpop.saved-place-visit.mutation-request.v1";

	private static final byte NULL_MARKER = 0x00;

	private static final byte PRESENT_MARKER = 0x01;

	private SavedPlaceVisitDigests() {
	}

	public static byte[] idempotency(UUID canonicalKey) {
		requireVersionFour(canonicalKey);
		return sha256(List.of(IDEMPOTENCY_PURPOSE, canonicalKey.toString()));
	}

	public static byte[] upsertPlan(
			UUID ownerId,
			UUID cardId,
			LocalDate plannedForDate,
			Version expected) {
		SavedPlaceVisitBounds.requireDate(plannedForDate, "plannedForDate");
		return mutation(Action.UPSERT_PLAN, ownerId, cardId,
				BodyKind.PLANNED_FOR_DATE, plannedForDate.toString(), expected);
	}

	public static byte[] cancelPlan(UUID ownerId, UUID cardId, Version expected) {
		return mutation(Action.CANCEL_PLAN, ownerId, cardId,
				BodyKind.NO_BODY, null, expected);
	}

	public static byte[] markVisited(UUID ownerId, UUID cardId) {
		return mutation(Action.MARK_VISITED, ownerId, cardId,
				BodyKind.COMPLETION_METHOD, "USER_CONFIRMED", null);
	}

	public static byte[] framedBytes(List<String> orderedSlots) {
		if (orderedSlots == null || orderedSlots.isEmpty() || orderedSlots.getFirst() == null) {
			throw new IllegalArgumentException("a required purpose slot must be first");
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

	private static byte[] mutation(
			Action action,
			UUID ownerId,
			UUID cardId,
			BodyKind bodyKind,
			String bodyValue,
			Version expected) {
		Objects.requireNonNull(action, "action");
		SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
		SavedPlaceVisitBounds.requireId(cardId, "cardId");
		Objects.requireNonNull(bodyKind, "bodyKind");
		List<String> slots = new ArrayList<>();
		slots.add(MUTATION_PURPOSE);
		slots.add(action.name());
		slots.add(ownerId.toString());
		slots.add(cardId.toString());
		slots.add(bodyKind.name());
		slots.add(bodyValue);
		slots.add(expected == null ? IfMatchState.ABSENT.name()
				: IfMatchState.PRESENT.name());
		slots.add(expected == null ? null : expected.planId().toString());
		slots.add(expected == null ? null : Long.toString(expected.revision()));
		return sha256(slots);
	}

	private static byte[] sha256(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static void requireVersionFour(UUID key) {
		SavedPlaceVisitBounds.requireId(key, "canonicalKey");
		if (key.version() != 4) {
			throw new IllegalArgumentException("canonicalKey must be a UUID v4");
		}
	}

	public enum Action {
		UPSERT_PLAN,
		CANCEL_PLAN,
		MARK_VISITED
	}

	private enum BodyKind {
		PLANNED_FOR_DATE,
		NO_BODY,
		COMPLETION_METHOD
	}

	private enum IfMatchState {
		ABSENT,
		PRESENT
	}

}
