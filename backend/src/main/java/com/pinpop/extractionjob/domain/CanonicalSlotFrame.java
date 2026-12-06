package com.pinpop.extractionjob.domain;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/** Version 01, uint32-big-endian length-prefixed UTF-8 slots; null is 0xffffffff. */
public final class CanonicalSlotFrame {

	private static final int NULL_LENGTH = -1;

	private CanonicalSlotFrame() {
	}

	public static byte[] encode(List<String> slots) {
		Objects.requireNonNull(slots, "slots");
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		output.write(1);
		for (String slot : slots) {
			if (slot == null) {
				output.writeBytes(ByteBuffer.allocate(4).putInt(NULL_LENGTH).array());
				continue;
			}
			byte[] bytes = slot.getBytes(StandardCharsets.UTF_8);
			output.writeBytes(ByteBuffer.allocate(4).putInt(bytes.length).array());
			output.writeBytes(bytes);
		}
		return output.toByteArray();
	}

	public static byte[] encodeNonNull(String... slots) {
		for (String slot : slots) {
			Objects.requireNonNull(slot, "AAD slots must be non-null");
		}
		return encode(List.of(slots));
	}
}
