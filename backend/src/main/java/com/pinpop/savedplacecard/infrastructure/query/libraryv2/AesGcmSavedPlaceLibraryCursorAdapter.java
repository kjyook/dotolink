package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CursorContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.QueryState;

/** Authenticated-encrypted ppcq2 cursor codec. */
public final class AesGcmSavedPlaceLibraryCursorAdapter
		implements SavedPlaceLibraryCursorPort {

	static final String PURPOSE = "pinpop.saved-place-card-library-query.cursor.v2";
	static final String QUERY_PURPOSE = "pinpop.saved-place-card-library-query.q.v1";
	static final String HKDF_SALT =
			"pinpop.saved-place-card-library-query.cursor.v2.hkdf-salt";
	static final String HKDF_INFO =
			"pinpop.saved-place-card-library-query.cursor.v2.aes-256-gcm-key";

	private static final String WIRE = "ppcq2";
	private static final int NONCE_BYTES = 12;
	private static final int PLAINTEXT_BYTES = 45;
	private static final int CIPHERTEXT_BYTES = 61;
	private static final int MAXIMUM_WIRE_BYTES = 512;
	private static final long TTL_SECONDS = 900L;
	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

	private final SavedPlaceLibraryCursorKeyring keyring;
	private final Clock clock;
	private final NonceSource nonces;

	public AesGcmSavedPlaceLibraryCursorAdapter(
			SavedPlaceLibraryCursorKeyring keyring, Clock clock) {
		this(keyring, clock, secureNonces());
	}

	AesGcmSavedPlaceLibraryCursorAdapter(
			SavedPlaceLibraryCursorKeyring keyring, Clock clock, NonceSource nonces) {
		this.keyring = Objects.requireNonNull(keyring, "keyring");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.nonces = Objects.requireNonNull(nonces, "nonces");
	}

	@Override
	public Verification verify(String cursor, CursorContext context) {
		Objects.requireNonNull(context, "context");
		try {
			if (cursor == null || cursor.isEmpty() || cursor.length() > MAXIMUM_WIRE_BYTES
					|| !isAscii(cursor)) {
				return invalid();
			}
			String[] parts = cursor.split("\\.", -1);
			if (parts.length != 4 || !WIRE.equals(parts[0])
					|| !KID.matcher(parts[1]).matches()) {
				return invalid();
			}
			byte[] nonce = decodeCanonical(parts[2]);
			byte[] ciphertext = decodeCanonical(parts[3]);
			if (nonce == null || nonce.length != NONCE_BYTES
					|| ciphertext == null || ciphertext.length != CIPHERTEXT_BYTES) {
				return invalid();
			}
			SecretKey configured = this.keyring.key(parts[1]);
			if (configured == null) {
				return invalid();
			}
			byte[] plaintext;
			try {
				plaintext = decrypt(derivedKey(configured), nonce,
						aad(context, parts[1], nonce), ciphertext);
			}
			catch (AEADBadTagException invalidTag) {
				return invalid();
			}
			if (plaintext.length != PLAINTEXT_BYTES) {
				return invalid();
			}
			ByteBuffer decoded = ByteBuffer.wrap(plaintext);
			if (decoded.get() != 0x02) {
				return invalid();
			}
			long issuedAt = decoded.getLong();
			long expiresAt = decoded.getLong();
			int weekStartEpochDay = decoded.getInt();
			long lastSavedAtMicros = decoded.getLong();
			UUID cardId = new UUID(decoded.getLong(), decoded.getLong());
			long now = this.clock.instant().getEpochSecond();
			if (issuedAt < 0 || expiresAt != Math.addExact(issuedAt, TTL_SECONDS)
					|| now < issuedAt || now >= expiresAt) {
				return invalid();
			}
			Instant issued = Instant.ofEpochSecond(issuedAt);
			Instant expires = Instant.ofEpochSecond(expiresAt);
			Instant maximum = Instant.parse("9999-12-31T23:59:59.999999Z");
			if (issued.isAfter(maximum) || expires.isAfter(maximum)) {
				return invalid();
			}
			LocalDate weekStart = LocalDate.ofEpochDay(weekStartEpochDay);
			WeekWindow week = WeekWindow.fromStart(weekStart);
			Instant lastSavedAt = Instant.ofEpochSecond(
					Math.floorDiv(lastSavedAtMicros, 1_000_000L),
					Math.floorMod(lastSavedAtMicros, 1_000_000L) * 1_000L);
			return new Verification.Verified(
					week, new KeysetPosition(lastSavedAt, cardId));
		}
		catch (ArithmeticException | DateTimeException | IllegalArgumentException failure) {
			return invalid();
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("saved-place library cursor crypto unavailable", failure);
		}
	}

	@Override
	public String issue(CursorContext context, WeekWindow week, KeysetPosition position) {
		Objects.requireNonNull(context, "context");
		Objects.requireNonNull(week, "week");
		Objects.requireNonNull(position, "position");
		try {
			Instant now = this.clock.instant();
			long issuedAt = now.getEpochSecond();
			long expiresAt = Math.addExact(issuedAt, TTL_SECONDS);
			if (issuedAt < 0
					|| Instant.ofEpochSecond(expiresAt)
							.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z"))) {
				throw new IllegalStateException("cursor clock is outside the approved range");
			}
			byte[] nonce = this.nonces.next();
			if (nonce == null || nonce.length != NONCE_BYTES) {
				throw new IllegalStateException("cursor nonce source returned an invalid nonce");
			}
			String kid = this.keyring.activeKid();
			byte[] ciphertext = encrypt(derivedKey(this.keyring.activeKey()), nonce,
					aad(context, kid, nonce), plaintext(issuedAt, expiresAt, week, position));
			if (ciphertext.length != CIPHERTEXT_BYTES) {
				throw new IllegalStateException("cursor ciphertext has an invalid size");
			}
			String wire = WIRE + "." + kid + "." + encode(nonce) + "." + encode(ciphertext);
			if (wire.length() > MAXIMUM_WIRE_BYTES) {
				throw new IllegalStateException("cursor exceeds the approved wire bound");
			}
			return wire;
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("saved-place library cursor crypto unavailable", failure);
		}
	}

	static byte[] derivedKeyBytes(SecretKey configured) {
		try {
			Mac extract = Mac.getInstance("HmacSHA256");
			extract.init(new SecretKeySpec(HKDF_SALT.getBytes(StandardCharsets.UTF_8),
					"HmacSHA256"));
			byte[] pseudorandomKey = extract.doFinal(configured.getEncoded());
			Mac expand = Mac.getInstance("HmacSHA256");
			expand.init(new SecretKeySpec(pseudorandomKey, "HmacSHA256"));
			expand.update(HKDF_INFO.getBytes(StandardCharsets.UTF_8));
			expand.update((byte) 0x01);
			return expand.doFinal();
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("HKDF-SHA256 is unavailable", failure);
		}
	}

	static byte[] queryDigest(CursorContext context) {
		if (context.queryState() == QueryState.ABSENT) {
			return new byte[0];
		}
		try {
			return MessageDigest.getInstance("SHA-256").digest(framed(
					utf8(QUERY_PURPOSE), utf8(context.normalizedQuery())));
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("SHA-256 is unavailable", failure);
		}
	}

	static byte[] aad(CursorContext context, String kid, byte[] nonce) {
		byte[] legacy=framed(
				utf8(( context.includeUserConfirmed() ? PURPOSE + ".include-user-confirmed.v1" : PURPOSE) + (context.includeMapSaved() ? ".include-map-saved.v1" : "")), ascii(WIRE), uuid(context.ownerId()),
				ascii(context.queryState().name()), queryDigest(context),
				ascii(context.category().name()), ascii(context.execution().name()),
				ascii(context.timeZone()), ascii(context.normalizationPolicy()),
				ascii(context.categoryPolicy()), ascii(context.executionPolicy()),
				ascii(Integer.toString(context.limit())), ascii(context.sort()),
				ascii(kid), nonce);
        if(context.neutral()==null)return legacy;
        if(context.neutral().sharedRevisions()!=null)legacy=framed(ascii(context.neutral().enrichmentBinding()),legacy);
        if(context.neutral().sourceContract().wire()!=null)legacy=framed(ascii(context.neutral().sourceContract().wire()),legacy);
        return framed(utf8(("neutral-v2".equals(context.neutral().placeContract())?"pinpop.saved-place-card-library-query.cursor.neutral.v2":"pinpop.saved-place-card-library-query.cursor.neutral.v1")),uuid(context.neutral().dataEpoch()),ascii(context.neutral().reader().name()),ascii(com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.CATEGORY_POLICY),ascii(context.neutral().regionCode()==null?"":context.neutral().regionCode()),legacy);
	}

	private static byte[] plaintext(
			long issuedAt, long expiresAt, WeekWindow week, KeysetPosition position) {
		long micros = Math.addExact(
				Math.multiplyExact(position.lastSavedAt().getEpochSecond(), 1_000_000L),
				position.lastSavedAt().getNano() / 1_000L);
		long epochDay = week.weekStart().toEpochDay();
		if (epochDay < Integer.MIN_VALUE || epochDay > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("cursor week is outside its wire range");
		}
		return ByteBuffer.allocate(PLAINTEXT_BYTES)
				.put((byte) 0x02).putLong(issuedAt).putLong(expiresAt)
				.putInt((int) epochDay).putLong(micros)
				.putLong(position.cardId().getMostSignificantBits())
				.putLong(position.cardId().getLeastSignificantBits()).array();
	}

	private static SecretKey derivedKey(SecretKey configured) {
		return new SecretKeySpec(derivedKeyBytes(configured), "AES");
	}

	private static byte[] encrypt(
			SecretKey key, byte[] nonce, byte[] aad, byte[] plaintext)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
		cipher.updateAAD(aad);
		return cipher.doFinal(plaintext);
	}

	private static byte[] decrypt(
			SecretKey key, byte[] nonce, byte[] aad, byte[] ciphertext)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
		cipher.updateAAD(aad);
		return cipher.doFinal(ciphertext);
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
		return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits())
				.putLong(value.getLeastSignificantBits()).array();
	}

	private static byte[] utf8(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] ascii(String value) {
		return value.getBytes(StandardCharsets.US_ASCII);
	}

	private static boolean isAscii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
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

	private static NonceSource secureNonces() {
		SecureRandom random = new SecureRandom();
		return () -> {
			byte[] nonce = new byte[NONCE_BYTES];
			random.nextBytes(nonce);
			return nonce;
		};
	}

	private static Verification.Invalid invalid() {
		return new Verification.Invalid();
	}

	@FunctionalInterface
	interface NonceSource {
		byte[] next();
	}
}
