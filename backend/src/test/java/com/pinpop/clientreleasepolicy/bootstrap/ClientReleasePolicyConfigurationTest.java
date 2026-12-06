package com.pinpop.clientreleasepolicy.bootstrap;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ClientReleasePolicyConfigurationTest {
    private MockEnvironment tuple() {
        return new MockEnvironment().withProperty("PINPOP_IOS_UPDATE_POLICY_ENABLED", "true")
            .withProperty("PINPOP_IOS_UPDATE_POLICY_REVISION", "1")
            .withProperty("PINPOP_IOS_UPDATE_POLICY_MINIMUM_VERSION", "1.0.9")
            .withProperty("PINPOP_IOS_UPDATE_POLICY_RECOMMENDED_VERSION", "1.0.10");
    }
    @Test void absentDefaultsAreAnImmutableSnapshot() {
        var env = new MockEnvironment();
        var read = new ClientReleasePolicyConfiguration().readClientReleasePolicy(env);
        env.setProperty("PINPOP_IOS_UPDATE_POLICY_ENABLED", "true");
        assertThat(read.read().enabled()).isFalse();
        assertThat(read.read().revision()).isZero();
        assertThat(read.read().minimumSupportedVersion()).isEqualTo("1.0.3");
        assertThat(read.read().recommendedVersion()).isEqualTo("1.0.4");
    }
    @Test void rejectsEachPartialTupleIncludingExplicitOff() {
        for (String key : new String[]{"ENABLED","REVISION","MINIMUM_VERSION","RECOMMENDED_VERSION"}) {
            var env=new MockEnvironment();
            env.setProperty("PINPOP_IOS_UPDATE_POLICY_"+key, "false");
            assertThatIllegalArgumentException().isThrownBy(() -> ClientReleasePolicyConfiguration.parse(env));
        }
    }
    @ParameterizedTest @ValueSource(strings={"TRUE","False","1",""," true"})
    void booleanIsExact(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> ClientReleasePolicyConfiguration.parse(tuple().withProperty("PINPOP_IOS_UPDATE_POLICY_ENABLED",value)));
    }
    @ParameterizedTest @ValueSource(strings={"0","01","-1","2147483648","1.0"," 1","1\n"})
    void revisionHasCanonicalRangeAndOnNeedsPositive(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> ClientReleasePolicyConfiguration.parse(tuple().withProperty("PINPOP_IOS_UPDATE_POLICY_REVISION",value)));
    }
    @ParameterizedTest @ValueSource(strings={"1.0","01.0.0","1.0.0-beta","1.0.0+13","2147483648.0.0","1.0.11","1.0.9\n"})
    void invalidVersionRejectedEvenWhenOff(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> ClientReleasePolicyConfiguration.parse(tuple()
            .withProperty("PINPOP_IOS_UPDATE_POLICY_ENABLED","false").withProperty("PINPOP_IOS_UPDATE_POLICY_MINIMUM_VERSION",value)));
    }
    @Test void numericOrderAndWorkerIsolation() {
        assertThat(ClientReleasePolicyConfiguration.parse(tuple()).recommendedVersion()).isEqualTo("1.0.10");
        new ApplicationContextRunner().withUserConfiguration(ClientReleasePolicyConfiguration.class)
            .withPropertyValues("spring.profiles.active=worker","PINPOP_IOS_UPDATE_POLICY_ENABLED=broken")
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("readClientReleasePolicy"));
    }
}
