package com.pinpop.savedplacecard.infrastructure.query.mappreviewv2;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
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

import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;

/** Authenticated-encrypted, owner-bound map-preview cursor. */
public final class AesGcmSavedPlaceMapPreviewCursorAdapter
		implements SavedPlaceMapPreviewCursorPort {

	static final String PURPOSE = "pinpop.saved-place-map-preview.cursor.v1";
	static final String HKDF_SALT = "pinpop.saved-place-map-preview.cursor.v1.hkdf-salt";
	static final String HKDF_INFO = "pinpop.saved-place-map-preview.cursor.v1.aes-256-gcm-key";

	private static final String WIRE = "ppmp1";
	private static final int NONCE_BYTES = 12;
	private static final int PLAINTEXT_BYTES = 41;
	private static final int CIPHERTEXT_BYTES = PLAINTEXT_BYTES + 16;
	private static final int MAXIMUM_WIRE_BYTES = 512;
	private static final long TTL_SECONDS = 900L;
	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");

	private final SavedPlaceMapPreviewCursorKeyring keyring;
	private final Clock clock;
	private final NonceSource nonces;

	public AesGcmSavedPlaceMapPreviewCursorAdapter(
			SavedPlaceMapPreviewCursorKeyring keyring, Clock clock) {
		this(keyring, clock, secureNonces());
	}

	AesGcmSavedPlaceMapPreviewCursorAdapter(
			SavedPlaceMapPreviewCursorKeyring keyring,
			Clock clock,
			NonceSource nonces) {
		this.keyring = Objects.requireNonNull(keyring, "keyring");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.nonces = Objects.requireNonNull(nonces, "nonces");
	}

	@Override
	public Verification verify(String cursor, UUID ownerId) { return verify(cursor,ownerId,false); }

    @Override public Verification verify(String cursor, UUID ownerId, boolean includeUserConfirmed) {
        return verify(cursor, ownerId, includeUserConfirmed, false);
    }

    @Override public Verification verify(String cursor, UUID ownerId, boolean includeUserConfirmed, boolean includeAddress) { return verify(cursor, ownerId, includeUserConfirmed, includeAddress, false); }

    @Override public Verification verify(String cursor, UUID ownerId, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved) {return verify(cursor,ownerId,includeUserConfirmed,includeAddress,includeMapSaved,null);}
    @Override public Verification verify(String cursor,UUID ownerId,boolean personal,boolean address,boolean maps,UUID epoch){return verify(cursor,ownerId,personal,address,maps,epoch,"neutral-v1");}
    @Override public Verification verify(String cursor,UUID ownerId,boolean includeUserConfirmed,boolean includeAddress,boolean includeMapSaved,UUID dataEpoch,String placeContract){
        if(!java.util.Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid cursor contract");
		Objects.requireNonNull(ownerId, "ownerId");
		try {
			if (cursor == null || cursor.isEmpty() || cursor.length() > MAXIMUM_WIRE_BYTES
					|| !isAscii(cursor)) {
				return invalid();
			}
			String[] parts = cursor.split("\\.", -1);
			if (parts.length != 4 || !wire(includeAddress).equals(parts[0])
					|| !KID.matcher(parts[1]).matches()) {
				return invalid();
			}
			byte[] nonce = decode(parts[2]);
			byte[] ciphertext = decode(parts[3]);
			if (nonce == null || nonce.length != NONCE_BYTES || ciphertext == null
					|| ciphertext.length != CIPHERTEXT_BYTES) {
				return invalid();
			}
			SecretKey configured = this.keyring.key(parts[1]);
			if (configured == null) {
				return invalid();
			}
			byte[] plaintext;
			try {
				plaintext = decrypt(derivedKey(configured), nonce,
						aad(ownerId, parts[1], nonce, includeUserConfirmed, includeAddress, includeMapSaved,dataEpoch,placeContract), ciphertext);
			}
			catch (AEADBadTagException invalidTag) {
				return invalid();
			}
			if (plaintext.length != PLAINTEXT_BYTES) {
				return invalid();
			}
			ByteBuffer decoded = ByteBuffer.wrap(plaintext);
			if (decoded.get() != (includeAddress ? 0x02 : 0x01)) {
				return invalid();
			}
			long issuedAt = decoded.getLong();
			long expiresAt = decoded.getLong();
			long lastSavedAtMicros = decoded.getLong();
			UUID cardId = new UUID(decoded.getLong(), decoded.getLong());
			long now = this.clock.instant().getEpochSecond();
			if (issuedAt < 0 || expiresAt != Math.addExact(issuedAt, TTL_SECONDS)
					|| now < issuedAt || now >= expiresAt) {
				return invalid();
			}
			Instant maximum = Instant.parse("9999-12-31T23:59:59.999999Z");
			if (Instant.ofEpochSecond(issuedAt).isAfter(maximum)
					|| Instant.ofEpochSecond(expiresAt).isAfter(maximum)) {
				return invalid();
			}
			Instant lastSavedAt = Instant.ofEpochSecond(
					Math.floorDiv(lastSavedAtMicros, 1_000_000L),
					Math.floorMod(lastSavedAtMicros, 1_000_000L) * 1_000L);
			return new Verification.Verified(new KeysetPosition(lastSavedAt, cardId));
		}
		catch (ArithmeticException | DateTimeException | IllegalArgumentException failure) {
			return invalid();
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("map-preview cursor crypto unavailable", failure);
		}
	}

	@Override
	public String issue(UUID ownerId, KeysetPosition position) { return issue(ownerId,position,false); }

    @Override public String issue(UUID ownerId, KeysetPosition position, boolean includeUserConfirmed) {
        return issue(ownerId, position, includeUserConfirmed, false);
    }

    @Override public String issue(UUID ownerId, KeysetPosition position, boolean includeUserConfirmed, boolean includeAddress) { return issue(ownerId, position, includeUserConfirmed, includeAddress, false); }

    @Override public String issue(UUID ownerId, KeysetPosition position, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved) {return issue(ownerId,position,includeUserConfirmed,includeAddress,includeMapSaved,null);}
    @Override public String issue(UUID ownerId,KeysetPosition position,boolean personal,boolean address,boolean maps,UUID epoch){return issue(ownerId,position,personal,address,maps,epoch,"neutral-v1");}
    @Override public String issue(UUID ownerId,KeysetPosition position,boolean includeUserConfirmed,boolean includeAddress,boolean includeMapSaved,UUID dataEpoch,String placeContract){
        if(!java.util.Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid cursor contract");
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(position, "position");
		try {
			long issuedAt = this.clock.instant().getEpochSecond();
			long expiresAt = Math.addExact(issuedAt, TTL_SECONDS);
			if (issuedAt < 0 || Instant.ofEpochSecond(expiresAt)
					.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z"))) {
				throw new IllegalStateException("cursor clock is outside the supported range");
			}
			byte[] nonce = this.nonces.next();
			if (nonce == null || nonce.length != NONCE_BYTES) {
				throw new IllegalStateException("cursor nonce source returned an invalid nonce");
			}
			String kid = this.keyring.activeKid();
			byte[] ciphertext = encrypt(this.keyring.activeKey(), nonce,
					aad(ownerId, kid, nonce, includeUserConfirmed, includeAddress, includeMapSaved,dataEpoch,placeContract), plaintext(issuedAt, expiresAt, position, includeAddress));
			String wire = wire(includeAddress) + "." + kid + "." + encode(nonce) + "." + encode(ciphertext);
			if (ciphertext.length != CIPHERTEXT_BYTES || wire.length() > MAXIMUM_WIRE_BYTES) {
				throw new IllegalStateException("cursor wire has an invalid size");
			}
			return wire;
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("map-preview cursor crypto unavailable", failure);
		}
	}

	private static byte[] plaintext(
			long issuedAt, long expiresAt, KeysetPosition position, boolean includeAddress) {
		long micros = Math.addExact(
				Math.multiplyExact(position.lastSavedAt().getEpochSecond(), 1_000_000L),
				position.lastSavedAt().getNano() / 1_000L);
		return ByteBuffer.allocate(PLAINTEXT_BYTES).put((byte) (includeAddress ? 0x02 : 0x01))
				.putLong(issuedAt).putLong(expiresAt).putLong(micros)
				.putLong(position.cardId().getMostSignificantBits())
				.putLong(position.cardId().getLeastSignificantBits()).array();
	}

	private static String wire(boolean includeAddress) { return includeAddress ? "ppmp2" : WIRE; }

	private static byte[] aad(UUID ownerId, String kid, byte[] nonce, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved,UUID dataEpoch,String placeContract) {
		byte[] legacy=framed(
				ascii((includeAddress
                        ? "pinpop.saved-place-map-preview.cursor.v2" + (includeUserConfirmed ? ".include-user-confirmed.v1" : "")
                        : (includeUserConfirmed ? PURPOSE + ".include-user-confirmed.v1" : PURPOSE)) + (includeMapSaved ? ".include-map-saved.v1" : "")), ascii(wire(includeAddress)), uuid(ownerId),
				ascii(Integer.toString(SavedPlaceMapPreviewQueryPolicy.PAGE_LIMIT)),
				ascii(SavedPlaceMapPreviewQueryPolicy.SORT), ascii(kid), nonce);
        return dataEpoch==null?legacy:framed(ascii("neutral-v2".equals(placeContract)?"pinpop.saved-place-map-preview.cursor.neutral.v2":"pinpop.saved-place-map-preview.cursor.neutral.v1"),uuid(dataEpoch),ascii("saved-place-library-category.v2"),legacy);
	}

	private static SecretKey derivedKey(SecretKey configured) {
		try {
			Mac extract = Mac.getInstance("HmacSHA256");
			extract.init(new SecretKeySpec(
					HKDF_SALT.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] pseudorandomKey = extract.doFinal(configured.getEncoded());
			Mac expand = Mac.getInstance("HmacSHA256");
			expand.init(new SecretKeySpec(pseudorandomKey, "HmacSHA256"));
			expand.update(HKDF_INFO.getBytes(StandardCharsets.UTF_8));
			expand.update((byte) 0x01);
			return new SecretKeySpec(expand.doFinal(), "AES");
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("HKDF-SHA256 is unavailable", failure);
		}
	}

	private static byte[] encrypt(
			SecretKey configured, byte[] nonce, byte[] aad, byte[] plaintext)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.ENCRYPT_MODE, derivedKey(configured),
				new GCMParameterSpec(128, nonce));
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

	private static byte[] ascii(String value) {
		return value.getBytes(StandardCharsets.US_ASCII);
	}

	private static boolean isAscii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	private static String encode(byte[] value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

	private static byte[] decode(String value) {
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
