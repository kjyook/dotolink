package com.pinpop.auth.bootstrap.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AppleLoginSettingsTest {
    @Test void defaultOffAllowsOnlyCompletelyAbsentInputs() {
        assertThat(AppleLoginSettings.from(new MockEnvironment()).enabled()).isFalse();
        for (String property : new String[]{"PINPOP_APPLE_TEAM_ID", "PINPOP_APPLE_KEY_ID", "PINPOP_APPLE_PRIVATE_KEY", "PINPOP_AUTH_APPLE_PROVIDER_TOKEN_KEYS", "PINPOP_AUTH_APPLE_PROVIDER_TOKEN_ACTIVE_KID"}) {
            assertThatThrownBy(() -> AppleLoginSettings.from(new MockEnvironment().withProperty(property,"synthetic-private-input")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid Apple login configuration").hasNoCause();
        }
        assertThatThrownBy(() -> AppleLoginSettings.from(new MockEnvironment().withProperty("PINPOP_APPLE_LOGIN_ENABLED","true")))
                .hasMessage("invalid Apple login configuration");
    }
    @Test void exactClientFlagAndP256CredentialAreRequiredEvenWhenAdmissionIsOff() throws Exception {
        var valid = configured();
        assertThat(AppleLoginSettings.from(valid).credential()).isNotNull();
        assertThat(AppleLoginSettings.from(valid).toString()).isEqualTo("AppleLoginSettings[redacted]");
        assertThat(AppleLoginSettings.from(valid.withProperty("PINPOP_APPLE_LOGIN_ENABLED","true")).enabled()).isTrue();
        for (String[] invalid : new String[][]{{"PINPOP_APPLE_CLIENT_ID","com.other.app"},{"PINPOP_APPLE_TEAM_ID","lowercase1"},{"PINPOP_APPLE_KEY_ID","short"},{"PINPOP_APPLE_LOGIN_ENABLED","TRUE"},{"PINPOP_AUTH_APPLE_PROVIDER_TOKEN_ACTIVE_KID","missing"}}) {
            assertThatThrownBy(() -> AppleLoginSettings.from(configured().withProperty(invalid[0],invalid[1])))
                    .hasMessage("invalid Apple login configuration").hasNoCause();
        }
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp384r1"));
        String pem="-----BEGIN " + "PRIVATE KEY-----\n"+Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END " + "PRIVATE KEY-----";
        assertThatThrownBy(() -> AppleLoginSettings.from(configured().withProperty("PINPOP_APPLE_PRIVATE_KEY",pem))).hasMessage("invalid Apple login configuration");
    }
    static MockEnvironment configured() throws Exception {
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));
        String pem="-----BEGIN " + "PRIVATE KEY-----\n"+Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END " + "PRIVATE KEY-----";
        return new MockEnvironment().withProperty("PINPOP_APPLE_TEAM_ID","AAAAAAAAAA").withProperty("PINPOP_APPLE_KEY_ID","BBBBBBBBBB")
                .withProperty("PINPOP_APPLE_PRIVATE_KEY",pem).withProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_KEYS","token="+"A".repeat(43))
                .withProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_ACTIVE_KID","token");
    }
}
