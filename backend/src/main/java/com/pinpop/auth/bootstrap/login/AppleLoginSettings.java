package com.pinpop.auth.bootstrap.login;

import com.pinpop.auth.infrastructure.apple.login.AppleSigningCredential;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import org.springframework.core.env.Environment;

/** Default-off Apple inputs; absence is allowed only for the entire credential/keyring set. */
public final class AppleLoginSettings {
    private final boolean enabled;
    private final AppleSigningCredential credential;
    private AppleLoginSettings(boolean enabled, AppleSigningCredential credential) { this.enabled = enabled; this.credential = credential; }
    public static AppleLoginSettings from(Environment environment) {
        String flag = environment.getProperty("PINPOP_APPLE_LOGIN_ENABLED", "false");
        if (!"false".equals(flag) && !"true".equals(flag)) throw invalid();
        String client = environment.getProperty("PINPOP_APPLE_CLIENT_ID", AppleSigningCredential.CLIENT_ID);
        if (!AppleSigningCredential.CLIENT_ID.equals(client)) throw invalid();
        String team = environment.getProperty("PINPOP_APPLE_TEAM_ID", "");
        String kid = environment.getProperty("PINPOP_APPLE_KEY_ID", "");
        String pem = environment.getProperty("PINPOP_APPLE_PRIVATE_KEY", "");
        String tokenKeys = environment.getProperty("pinpop.auth.apple-provider-token-keys",
                environment.getProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_KEYS", ""));
        String tokenKid = environment.getProperty("pinpop.auth.apple-provider-token-active-kid",
                environment.getProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_ACTIVE_KID", ""));
        boolean absent = team.isEmpty() && kid.isEmpty() && pem.isEmpty() && tokenKeys.isEmpty() && tokenKid.isEmpty();
        boolean enabled = "true".equals(flag);
        if (absent && !enabled) return new AppleLoginSettings(false, null);
        try {
            JdkAuthCrypto.validateAppleTokenKeyring(tokenKeys, tokenKid);
            return new AppleLoginSettings(enabled, new AppleSigningCredential(client, team, kid, pem));
        } catch (RuntimeException failure) { throw invalid(); }
    }
    public boolean enabled() { return this.enabled; }
    public AppleSigningCredential credential() { return this.credential; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid Apple login configuration"); }
    @Override public String toString() { return "AppleLoginSettings[redacted]"; }
}
