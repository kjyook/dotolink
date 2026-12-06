package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.pinpop.auth.bootstrap.login.AppleLoginSettings;
import com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader;
import com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader.References;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.mock.env.MockEnvironment;

class AppleTokenReadinessTest {
    @Test void retainedTokenReadinessRemainsFailClosedWithAdmissionOff() {
        var reader=mock(JdbcAppleTokenReferenceReader.class);
        var settings=AppleLoginSettings.from(new MockEnvironment());
        var health=AuthAppleTokenRuntimeSupport.healthIndicator(reader,settings);
        when(reader.read()).thenReturn(new References(0,0,0));assertThat(health.health().getStatus()).isEqualTo(Status.UP);
        when(reader.read()).thenReturn(new References(1,1,1));assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
        when(reader.read()).thenThrow(new IllegalStateException("private-provider-token"));
        assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.health().toString()).doesNotContain("private-provider-token");
    }
    @Test void unknownKeysRemainUnreadableRatherThanBeingDroppedFromInventory() {
        var empty=AuthKeyringIds.apple(new MockEnvironment());assertThat(empty.readable()).isEmpty();
        var keys=AuthKeyringIds.apple(new MockEnvironment().withProperty("pinpop.auth.apple-provider-token-keys","new=synthetic,retained=synthetic")
                .withProperty("pinpop.auth.apple-provider-token-active-kid","new"));
        assertThat(keys.readable()).containsExactlyInAnyOrder("new","retained");assertThat(keys.retiring()).containsExactly("retained");
    }
}
