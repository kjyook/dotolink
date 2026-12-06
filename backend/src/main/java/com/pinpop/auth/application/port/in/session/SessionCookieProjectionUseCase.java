package com.pinpop.auth.application.port.in.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.SessionGrant;

/** Creates deterministic callback bytes and the replayable continuation cookie bundle. */
public interface SessionCookieProjectionUseCase {

	/** One-shot callback bytes; R12 recovers an unknown response through /me, not replay. */
	Projection callbackSessionProjection(SessionGrant grant);

	/** R66 bytes sealed and replayed for at most 30 seconds. */
	Projection continuationSessionProjection(SessionGrant grant);

	record Projection(List<String> headers) {

		private static final int MAGIC = 0x50504331;

		private static final int MAX_HEADERS = 5;

		private static final int MAX_HEADER_BYTES = 4_096;

		private static final int MAX_ENCODED_BYTES = 20_512;

		public Projection {
			headers = List.copyOf(headers);
			if (headers.isEmpty() || headers.size() > MAX_HEADERS) {
				throw new IllegalArgumentException("invalid auth cookie projection size");
			}
			Set<String> names = new HashSet<>();
			for (String header : headers) {
				byte[] bytes = ascii(header);
				int separator = header.indexOf('=');
				if (separator <= 0 || bytes.length > MAX_HEADER_BYTES
						|| !header.startsWith("__Host-pinpop_")
						|| header.contains("Domain=")
						|| !names.add(header.substring(0, separator))) {
					throw new IllegalArgumentException("invalid auth cookie projection");
				}
			}
		}

		@Override
		public String toString() {
			return "Projection[headers=redacted]";
		}

		public byte[] encode() {
			try {
				ByteArrayOutputStream bytes = new ByteArrayOutputStream();
				try (DataOutputStream output = new DataOutputStream(bytes)) {
					output.writeInt(MAGIC);
					output.writeByte(this.headers.size());
					for (String header : this.headers) {
						byte[] value = ascii(header);
						output.writeShort(value.length);
						output.write(value);
					}
				}
				byte[] encoded = bytes.toByteArray();
				if (encoded.length > MAX_ENCODED_BYTES) {
					throw new IllegalArgumentException("auth cookie projection exceeds cap");
				}
				return encoded;
			}
			catch (IOException impossible) {
				throw new IllegalStateException("unable to encode auth cookie projection", impossible);
			}
		}

		public static Projection decode(byte[] encoded) {
			if (encoded == null || encoded.length == 0 || encoded.length > MAX_ENCODED_BYTES) {
				throw new IllegalArgumentException("invalid sealed auth cookie projection");
			}
			try (DataInputStream input = new DataInputStream(
					new ByteArrayInputStream(encoded))) {
				if (input.readInt() != MAGIC) {
					throw new IllegalArgumentException("invalid sealed auth cookie projection");
				}
				int count = input.readUnsignedByte();
				if (count == 0 || count > MAX_HEADERS) {
					throw new IllegalArgumentException("invalid sealed auth cookie projection");
				}
				java.util.ArrayList<String> headers = new java.util.ArrayList<>(count);
				for (int index = 0; index < count; index++) {
					int length = input.readUnsignedShort();
					if (length == 0 || length > MAX_HEADER_BYTES) {
						throw new IllegalArgumentException("invalid sealed auth cookie projection");
					}
					headers.add(new String(input.readNBytes(length), StandardCharsets.US_ASCII));
					if (headers.getLast().getBytes(StandardCharsets.US_ASCII).length != length) {
						throw new IllegalArgumentException("truncated sealed auth cookie projection");
					}
				}
				if (input.read() != -1) {
					throw new IllegalArgumentException("noncanonical sealed auth cookie projection");
				}
				Projection projection = new Projection(headers);
				if (!Arrays.equals(encoded, projection.encode())) {
					throw new IllegalArgumentException("noncanonical sealed auth cookie projection");
				}
				return projection;
			}
			catch (IOException failure) {
				throw new IllegalArgumentException("invalid sealed auth cookie projection", failure);
			}
		}

		private static byte[] ascii(String header) {
			if (header == null || header.isEmpty()
					|| !header.chars().allMatch(character -> character >= 0x20
							&& character <= 0x7e)) {
				throw new IllegalArgumentException("invalid auth cookie projection");
			}
			return header.getBytes(StandardCharsets.US_ASCII);
		}
	}
}
