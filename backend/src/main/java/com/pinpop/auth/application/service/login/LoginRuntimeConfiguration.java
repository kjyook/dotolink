package com.pinpop.auth.application.service.login;

import com.pinpop.auth.domain.model.PolicyValueGrammar;
import com.pinpop.auth.domain.login.OAuthProvider;
import java.util.function.BooleanSupplier;

/** Framework-free runtime values used only by interactive-login orchestration. */
public record LoginRuntimeConfiguration(boolean nativeEnabled, boolean syncEnabled,
		String termsVersion, String privacyVersion, String termsTag, String privacyTag,
        boolean kakaoEnabled, BooleanSupplier appleAdmission) {

    public LoginRuntimeConfiguration(boolean nativeEnabled, boolean syncEnabled,
            String termsVersion, String privacyVersion, String termsTag, String privacyTag) {
        this(nativeEnabled, syncEnabled, termsVersion, privacyVersion, termsTag, privacyTag, true, () -> false);
    }

    public boolean admits(OAuthProvider provider) {
        return provider == OAuthProvider.KAKAO ? this.kakaoEnabled : this.appleAdmission.getAsBoolean();
    }

	public LoginRuntimeConfiguration {
		if (!PolicyValueGrammar.isVersion(termsVersion)
				|| !PolicyValueGrammar.isVersion(privacyVersion)) {
			throw new IllegalArgumentException("current login policy versions are invalid");
		}
		int tags = (termsTag == null ? 0 : 1) + (privacyTag == null ? 0 : 1);
		if (syncEnabled != (tags == 2) || syncEnabled && termsTag.equals(privacyTag)) {
			throw new IllegalArgumentException("login policy accelerator mapping is invalid");
		}
	}
}
