package com.pinpop.savedplacecard.infrastructure.query;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.SecretKey;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

public final class HmacSavedPlaceCardCursorAdapter implements SavedPlaceCardCursorPort {

	static final String PURPOSE = "pinpop.saved-place-card-query.cursor.v1";

	static final String SORT = "lastSavedAt.desc,cardId.desc";

	private static final String WIRE_VERSION = "ppcq1";

	private static final int PAYLOAD_SIZE = 41;

	private static final long TTL_SECONDS = 900L;

	private static final int MAXIMUM_WIRE_BYTES = 512;

	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

	private final SavedPlaceCardCursorKeyring keyring;

	private final Clock clock;

	public HmacSavedPlaceCardCursorAdapter(
			SavedPlaceCardCursorKeyring keyring, Clock clock) {
		this.keyring = Objects.requireNonNull(keyring, "keyring");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	@Override
	public String issue(Context context, Position position) {
		Objects.requireNonNull(context, "context");
		Objects.requireNonNull(position, "position");
		long issuedAt = this.clock.instant().getEpochSecond();
		if (issuedAt < 0) {
			throw new IllegalStateException("cursor clock is before the Unix epoch");
		}
		long expiresAt = Math.addExact(issuedAt, TTL_SECONDS);
		byte[] payload = payload(issuedAt, expiresAt, position);
		String kid = this.keyring.activeKid();
		byte[] tag = tag(this.keyring.activeKey(), context, kid, payload);
		String wire = WIRE_VERSION + "." + kid + "." + encode(payload) + "." + encode(tag);
		if (wire.length() > MAXIMUM_WIRE_BYTES) {
			throw new IllegalStateException("cursor exceeds the approved wire bound");
		}
		return wire;
	}

	@Override
	public Verification verify(String cursor, Context context) {
		Objects.requireNonNull(context, "context");
		try {
			if (cursor == null || cursor.length() > MAXIMUM_WIRE_BYTES || !isAscii(cursor)) {
				return invalid();
			}
			String[] parts = cursor.split("\\.", -1);
			if (parts.length != 4 || !WIRE_VERSION.equals(parts[0])
					|| !KID.matcher(parts[1]).matches()) {
				return invalid();
			}
			byte[] payload = decodeCanonical(parts[2]);
			byte[] suppliedTag = decodeCanonical(parts[3]);
			if (payload == null || payload.length != PAYLOAD_SIZE
					|| suppliedTag == null || suppliedTag.length != 32) {
				return invalid();
			}
			SecretKey key = this.keyring.key(parts[1]);
			if (key == null) {
				return invalid();
			}
			byte[] expectedTag = tag(key, context, parts[1], payload);
			if (!MessageDigest.isEqual(expectedTag, suppliedTag)) {
				return invalid();
			}
			ByteBuffer decoded = ByteBuffer.wrap(payload);
			if (decoded.get() != 0x01) {
				return invalid();
			}
			long issuedAt = decoded.getLong();
			long expiresAt = decoded.getLong();
			long savedAtMicros = decoded.getLong();
			UUID cardId = new UUID(decoded.getLong(), decoded.getLong());
			long now = this.clock.instant().getEpochSecond();
			if (issuedAt < 0 || expiresAt != Math.addExact(issuedAt, TTL_SECONDS)
					|| now < issuedAt || now >= expiresAt) {
				return invalid();
			}
			Instant savedAt = Instant.ofEpochSecond(
					Math.floorDiv(savedAtMicros, 1_000_000L),
					Math.floorMod(savedAtMicros, 1_000_000L) * 1_000L);
			return new Verification.Verified(new Position(savedAt, cardId));
		}
		catch (ArithmeticException | DateTimeException failure) {
			return invalid();
		}
	}

	private static byte[] payload(long issuedAt, long expiresAt, Position position) {
		Instant savedAt = position.lastSavedAt();
		if (savedAt.getNano() % 1_000 != 0) {
			throw new IllegalArgumentException(
					"cursor position must have exact microsecond precision");
		}
		long micros = Math.addExact(
				Math.multiplyExact(savedAt.getEpochSecond(), 1_000_000L),
				savedAt.getNano() / 1_000L);
		ByteBuffer payload = ByteBuffer.allocate(PAYLOAD_SIZE);
		payload.put((byte) 0x01);
		payload.putLong(issuedAt);
		payload.putLong(expiresAt);
		payload.putLong(micros);
		payload.putLong(position.cardId().getMostSignificantBits());
		payload.putLong(position.cardId().getLeastSignificantBits());
		return payload.array();
	}

	private static byte[] tag(
			SecretKey key, Context context, String kid, byte[] payload) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(key);
			return mac.doFinal(framed(
					ascii(PURPOSE), uuid(context.ownerId()), utf8(context.categoryGroupCode()),
					ascii(context.regionCode() == null ? null : context.regionCode().name()),
					ascii(SavedPlaceCardRegion.POLICY),
					ascii(Integer.toString(context.limit())), ascii(SORT), ascii(kid), payload));
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("HMAC-SHA256 is unavailable", failure);
		}
	}

	private static byte[] framed(byte[]... segments) {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			DataOutputStream output = new DataOutputStream(bytes);
			for (byte[] segment : segments) {
				output.writeInt(segment.length);
				output.write(segment);
			}
			return bytes.toByteArray();
		}
		catch (IOException impossible) {
			throw new IllegalStateException("in-memory cursor framing failed", impossible);
		}
	}

	private static byte[] uuid(UUID value) {
		return ByteBuffer.allocate(16)
				.putLong(value.getMostSignificantBits())
				.putLong(value.getLeastSignificantBits())
				.array();
	}

	private static byte[] utf8(String value) {
		return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] ascii(String value) {
		return value == null ? new byte[0] : value.getBytes(StandardCharsets.US_ASCII);
	}

	private static boolean isAscii(String value) {
		for (int index = 0; index < value.length(); index++) {
			if (value.charAt(index) > 0x7f) {
				return false;
			}
		}
		return true;
	}

	private static String encode(byte[] value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

	private static byte[] decodeCanonical(String value) {
		if (!BASE64URL.matcher(value).matches()) {
			return null;
		}
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			return encode(decoded).equals(value) ? decoded : null;
		}
		catch (IllegalArgumentException failure) {
			return null;
		}
	}

	private static Verification.Invalid invalid() {
		return new Verification.Invalid();
	}
}
