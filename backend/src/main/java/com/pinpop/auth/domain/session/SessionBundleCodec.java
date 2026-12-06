package com.pinpop.auth.domain.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** Deterministic, bounded server-private replay envelope codec. */
public final class SessionBundleCodec {

	private static final int VERSION = 1;

	private static final int MAX_TOKEN_BYTES = 128;

	public byte[] encode(SessionBundle bundle) {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			try (DataOutputStream output = new DataOutputStream(bytes)) {
				output.writeByte(VERSION);
				output.writeByte(bundle.channel().ordinal());
				write(output, bundle.accessToken());
				write(output, bundle.accessExpiresAt());
				write(output, bundle.refreshToken());
				write(output, bundle.refreshIdleExpiresAt());
				write(output, bundle.sessionAbsoluteExpiresAt());
				output.writeBoolean(bundle.policyAcceptanceRequired());
			}
			return bytes.toByteArray();
		}
		catch (IOException failure) {
			throw new IllegalStateException("session replay envelope encoding failed", failure);
		}
	}

	public SessionBundle decode(byte[] encoded) {
		if (encoded == null || encoded.length > 512) {
			throw new IllegalArgumentException("invalid session replay envelope");
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
			if (input.readUnsignedByte() != VERSION) {
				throw new IllegalArgumentException("invalid session replay envelope");
			}
			int channel = input.readUnsignedByte();
			if (channel >= SessionBundle.Channel.values().length) {
				throw new IllegalArgumentException("invalid session replay envelope");
			}
			SessionBundle result = new SessionBundle(SessionBundle.Channel.values()[channel],
					read(input), readInstant(input), read(input), readInstant(input),
					readInstant(input), input.readBoolean());
			if (input.read() != -1) {
				throw new IllegalArgumentException("invalid session replay envelope");
			}
			return result;
		}
		catch (IOException failure) {
			throw new IllegalArgumentException("invalid session replay envelope", failure);
		}
	}

	private static void write(DataOutputStream output, String value) throws IOException {
		byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
		if (bytes.length == 0 || bytes.length > MAX_TOKEN_BYTES) {
			throw new IllegalArgumentException("invalid session replay token");
		}
		output.writeShort(bytes.length);
		output.write(bytes);
	}

	private static String read(DataInputStream input) throws IOException {
		int length = input.readUnsignedShort();
		if (length == 0 || length > MAX_TOKEN_BYTES) {
			throw new IllegalArgumentException("invalid session replay token");
		}
		byte[] bytes = input.readNBytes(length);
		if (bytes.length != length) {
			throw new IllegalArgumentException("invalid session replay token");
		}
		String value = new String(bytes, StandardCharsets.US_ASCII);
		if (!value.chars().allMatch(character -> character >= 0x21 && character <= 0x7e)) {
			throw new IllegalArgumentException("invalid session replay token");
		}
		return value;
	}

	private static void write(DataOutputStream output, Instant value) throws IOException {
		output.writeLong(value.getEpochSecond());
		output.writeInt(value.getNano());
	}

	private static Instant readInstant(DataInputStream input) throws IOException {
		long seconds = input.readLong();
		int nanos = input.readInt();
		if (nanos < 0 || nanos > 999_999_999) {
			throw new IllegalArgumentException("invalid session replay timestamp");
		}
		return Instant.ofEpochSecond(seconds, nanos);
	}
}
