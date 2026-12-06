package com.pinpop.auth.domain.model;

import java.util.Arrays;
import com.pinpop.auth.domain.login.OAuthProvider;

/** Stable keyed lookup value for a canonical Kakao subject. */
public record SubjectLookup(String keyId, byte[] hmac, OAuthProvider provider) {

	public static final String KEY_ID = "subject-lookup-v1";

    public SubjectLookup(String keyId, byte[] hmac) { this(keyId, hmac, OAuthProvider.KAKAO); }

	public SubjectLookup {
		if (provider == null || !KEY_ID.equals(keyId) || hmac == null || hmac.length != 32) {
			throw new IllegalArgumentException("subject lookup must use subject-lookup-v1 and 32 bytes");
		}
		hmac = Arrays.copyOf(hmac, hmac.length);
	}

	@Override
	public byte[] hmac() {
		return Arrays.copyOf(this.hmac, this.hmac.length);
	}

	@Override
	public boolean equals(Object candidate) {
		return this == candidate || candidate instanceof SubjectLookup other
				&& this.provider == other.provider && this.keyId.equals(other.keyId) && Arrays.equals(this.hmac, other.hmac);
	}

	@Override
	public int hashCode() {
		return 31 * (31 * this.keyId.hashCode() + Arrays.hashCode(this.hmac)) + this.provider.hashCode();
	}

	/** PostgreSQL advisory-lock tuple, using the first eight bytes in network byte order. */
	public AdvisoryLockKey advisoryLockKey() {
		int first = (this.hmac[0] & 0xff) << 24 | (this.hmac[1] & 0xff) << 16
				| (this.hmac[2] & 0xff) << 8 | this.hmac[3] & 0xff;
		int second = (this.hmac[4] & 0xff) << 24 | (this.hmac[5] & 0xff) << 16
				| (this.hmac[6] & 0xff) << 8 | this.hmac[7] & 0xff;
		return new AdvisoryLockKey(first, second);
	}

	public record AdvisoryLockKey(int first, int second) {
	}
}
