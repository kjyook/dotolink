package com.pinpop.savedplacecard.infrastructure.libraryux;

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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;
import com.pinpop.savedplacecard.domain.neutral.ArchiveVenueFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;

/** Exact pplq1 authenticated-encryption cursor using the existing query keyring input. */
public final class SavedPlaceLibraryCursorCodec implements SavedPlaceLibraryCursorPort {

	private static final String PURPOSE = "pinpop.saved-place-library.cursor.v1";
	private static final String QUERY_PURPOSE = "pinpop.saved-place-card-library-query.q.v1";
	private static final String WIRE = "pplq1";
	private static final byte[] HKDF_SALT =
			"pinpop.saved-place-library.cursor.v1.hkdf-salt".getBytes(StandardCharsets.UTF_8);
	private static final byte[] HKDF_INFO =
			"pinpop.saved-place-library.cursor.v1.aes-256-gcm-key".getBytes(StandardCharsets.UTF_8);
	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");
	private static final int NONCE_BYTES = 12;
	private static final int PLAINTEXT_BYTES = 61;
	private static final int CIPHERTEXT_BYTES = 77;
	private static final long TTL_SECONDS = 900;
	private static final Instant MINIMUM_INSTANT = Instant.parse("1970-01-01T00:00:00Z");
	private static final Instant MAXIMUM_INSTANT =
			Instant.parse("9999-12-31T23:59:59.999999Z");

	private final Map<String, SecretKey> keys;
	private final String activeKid;
	private final Clock clock;
	private final SecureRandom random;

	public SavedPlaceLibraryCursorCodec(
			String encodedKeys, String activeKid, Clock clock) {
		this.keys = parse(encodedKeys, activeKid);
		this.activeKid = activeKid;
		this.clock = Objects.requireNonNull(clock, "clock");
		this.random = new SecureRandom();
	}

	@Override
	public Verified verify(String cursor, Query query) {
		try {
			if (cursor == null || cursor.isEmpty() || cursor.length() > 512
					|| !cursor.chars().allMatch(value -> value <= 0x7f)) return null;
			String[] parts = cursor.split("\\.", -1);
			if (parts.length != 4 || !WIRE.equals(parts[0]) || !KID.matcher(parts[1]).matches()) {
				return null;
			}
			byte[] nonce = decode(parts[2]);
			byte[] encrypted = decode(parts[3]);
			SecretKey configured = this.keys.get(parts[1]);
			if (nonce == null || nonce.length != NONCE_BYTES || encrypted == null
					|| encrypted.length != CIPHERTEXT_BYTES || configured == null) return null;
			byte[] plain;
			try {
				plain = decrypt(derive(configured), nonce, aad(query, parts[1], nonce), encrypted);
			}
			catch (AEADBadTagException invalid) {
				return null;
			}
			if (plain.length != PLAINTEXT_BYTES) return null;
			ByteBuffer value = ByteBuffer.wrap(plain);
			if (value.get() != 0x01) return null;
			long issuedAt = value.getLong();
			long expiresAt = value.getLong();
			long now = this.clock.instant().getEpochSecond();
			if (issuedAt < 0 || expiresAt != Math.addExact(issuedAt, TTL_SECONDS)
					|| now < issuedAt || now >= expiresAt) return null;
			Instant issued = Instant.ofEpochSecond(issuedAt);
			Instant expires = Instant.ofEpochSecond(expiresAt);
			if (issued.isAfter(MAXIMUM_INSTANT) || expires.isAfter(MAXIMUM_INSTANT)) return null;
			int weekStartEpochDay = value.getInt();
			LocalDate weekStart = LocalDate.ofEpochDay(weekStartEpochDay);
			Week week = new Week(weekStart, weekStart.plusDays(7));
			long micros = value.getLong();
			Instant savedAt = Instant.ofEpochSecond(
					Math.floorDiv(micros, 1_000_000L),
					Math.floorMod(micros, 1_000_000L) * 1_000L);
			if (savedAt.isBefore(MINIMUM_INSTANT) || savedAt.isAfter(MAXIMUM_INSTANT)) return null;
			UUID cardId = new UUID(value.getLong(), value.getLong());
			UUID snapshotId = new UUID(value.getLong(), value.getLong());
			return new Verified(week, new CursorPosition(savedAt, cardId, snapshotId));
		}
		catch (ArithmeticException | DateTimeException | IllegalArgumentException invalid) {
			return null;
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("cursor crypto unavailable", failure);
		}
	}

	@Override
	public String issue(Query query, Week week, CursorPosition position) {
		try {
			long issuedAt = this.clock.instant().getEpochSecond();
			long expiresAt = Math.addExact(issuedAt, TTL_SECONDS);
			byte[] nonce = new byte[NONCE_BYTES];
			this.random.nextBytes(nonce);
			long micros = Math.addExact(
					Math.multiplyExact(position.lastSavedAt().getEpochSecond(), 1_000_000L),
					position.lastSavedAt().getNano() / 1_000L);
			long epochDay = week.start().toEpochDay();
			if (issuedAt < 0 || Instant.ofEpochSecond(expiresAt).isAfter(MAXIMUM_INSTANT)
					|| position.lastSavedAt().isBefore(MINIMUM_INSTANT)
					|| position.lastSavedAt().isAfter(MAXIMUM_INSTANT)
					|| epochDay < Integer.MIN_VALUE || epochDay > Integer.MAX_VALUE) {
				throw new IllegalStateException("cursor clock is outside range");
			}
			byte[] plain = ByteBuffer.allocate(PLAINTEXT_BYTES).put((byte) 0x01)
					.putLong(issuedAt).putLong(expiresAt).putInt((int) epochDay).putLong(micros)
					.putLong(position.cardId().getMostSignificantBits())
					.putLong(position.cardId().getLeastSignificantBits())
					.putLong(position.providerSnapshotId().getMostSignificantBits())
					.putLong(position.providerSnapshotId().getLeastSignificantBits()).array();
			byte[] encrypted = encrypt(derive(this.keys.get(this.activeKid)), nonce,
					aad(query, this.activeKid, nonce), plain);
			String cursor = WIRE + "." + this.activeKid + "." + encode(nonce)
					+ "." + encode(encrypted);
			if (encrypted.length != CIPHERTEXT_BYTES || cursor.length() > 512) {
				throw new IllegalStateException("cursor exceeds bound");
			}
			return cursor;
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("cursor crypto unavailable", failure);
		}
	}

	private static Map<String, SecretKey> parse(String encoded, String activeKid) {
		if (encoded == null || activeKid == null || !KID.matcher(activeKid).matches()) {
			throw new IllegalArgumentException("invalid cursor keyring");
		}
		String[] entries = encoded.split(",", -1);
		if (entries.length < 1 || entries.length > 4) throw new IllegalArgumentException("invalid cursor keyring");
		Map<String, SecretKey> result = new LinkedHashMap<>();
		for (String entry : entries) {
			int separator = entry.indexOf('=');
			if (separator < 1 || separator != entry.lastIndexOf('=')) throw new IllegalArgumentException("invalid cursor keyring");
			String kid = entry.substring(0, separator);
			byte[] key = decode(entry.substring(separator + 1));
			if (!KID.matcher(kid).matches() || key == null || key.length != 32
					|| result.putIfAbsent(kid, new SecretKeySpec(key, "HmacSHA256")) != null) {
				throw new IllegalArgumentException("invalid cursor keyring");
			}
		}
		if (!result.containsKey(activeKid)) throw new IllegalArgumentException("invalid cursor keyring");
		return Map.copyOf(result);
	}

	private static byte[] aad(Query query, String kid, byte[] nonce) {
		String tuple = query.sort() == com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT
				? "lastSavedAt.desc,cardId.desc"
				: "normalizedName.asc,displayName.asc,cardId.asc";
		byte[] legacy=framed(
				utf8(( query.includeUserConfirmed() ? PURPOSE + ".include-user-confirmed.v1" : PURPOSE) + (query.includeMapSaved() ? ".include-map-saved.v1" : "")), ascii(WIRE), uuid(query.ownerId()),
				ascii(query.normalizedQuery() == null ? "ABSENT" : "PRESENT"),
				queryDigest(query), ascii(query.category().name()),
				ascii(Boolean.toString(query.favoriteOnly())), ascii(query.execution().name()),
				ascii(query.sort().name()), ascii("Asia/Seoul"),
				ascii(SavedPlaceLibrarySearchNormalizer.POLICY),
				ascii(SavedPlaceLibraryCategoryPolicy.POLICY),
				ascii(SavedPlaceLibraryExecutionPolicy.POLICY),
				ascii(Integer.toString(query.limit())), ascii(tuple), ascii(kid), nonce);
        if(query.neutral()==null)return legacy;
        if(query.neutral().sharedRevisions()!=null)legacy=framed(ascii(query.neutral().enrichmentBinding()),legacy);
        if(query.neutral().sourceContract().wire()!=null)legacy=framed(ascii(query.neutral().sourceContract().wire()),legacy);
        var venue = query.neutral().venueFilter();
        if (venue != null) legacy = framed(ascii(ArchiveVenueFilter.VERSION), ascii(venue.name()), legacy);
        return framed(utf8(("neutral-v2".equals(query.neutral().placeContract())?"pinpop.saved-place-library.cursor.neutral.v2":"pinpop.saved-place-library.cursor.neutral.v1")),uuid(query.neutral().dataEpoch()),ascii(query.neutral().reader().name()),ascii(com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.CATEGORY_POLICY),ascii(query.neutral().regionCode()==null?"":query.neutral().regionCode()),legacy);
	}

	private static byte[] queryDigest(Query query) {
		if (query.normalizedQuery() == null) return new byte[0];
		try {
			return MessageDigest.getInstance("SHA-256").digest(framed(
					utf8(QUERY_PURPOSE), utf8(query.normalizedQuery())));
		}
		catch (GeneralSecurityException impossible) {
			throw new IllegalStateException("SHA-256 unavailable", impossible);
		}
	}

	private static SecretKey derive(SecretKey source) throws GeneralSecurityException {
		Mac extract = Mac.getInstance("HmacSHA256");
		extract.init(new SecretKeySpec(HKDF_SALT, "HmacSHA256"));
		byte[] pseudorandom = extract.doFinal(source.getEncoded());
		Mac expand = Mac.getInstance("HmacSHA256");
		expand.init(new SecretKeySpec(pseudorandom, "HmacSHA256"));
		expand.update(HKDF_INFO);
		expand.update((byte) 0x01);
		return new SecretKeySpec(expand.doFinal(), "AES");
	}

	private static byte[] encrypt(SecretKey key, byte[] nonce, byte[] aad, byte[] plain)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
		cipher.updateAAD(aad);
		return cipher.doFinal(plain);
	}

	private static byte[] decrypt(SecretKey key, byte[] nonce, byte[] aad, byte[] encrypted)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
		cipher.updateAAD(aad);
		return cipher.doFinal(encrypted);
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
			throw new IllegalStateException("cursor framing failed", impossible);
		}
	}

	private static byte[] uuid(UUID value) {
		return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits())
				.putLong(value.getLeastSignificantBits()).array();
	}
	private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
	private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
	private static String encode(byte[] value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value); }
	private static byte[] decode(String value) {
		if (value == null || !BASE64URL.matcher(value).matches()) return null;
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			return encode(decoded).equals(value) ? decoded : null;
		}
		catch (IllegalArgumentException invalid) { return null; }
	}
}
