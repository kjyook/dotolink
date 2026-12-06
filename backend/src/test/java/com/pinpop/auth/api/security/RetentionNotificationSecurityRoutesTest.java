package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RetentionNotificationSecurityRoutesTest {
    @Test
    void onlyApprovedMethodsAtTheThreeExactPathsEnterTheCredentialFilter() {
        String resolve = "/api/v1/native-retention-notifications/resolve";
        String previews = "/api/v1/ops/retention-notifications/previews";
        String batches = "/api/v1/ops/retention-notifications/batches";
        assertThat(privateRoute("POST", resolve)).isTrue();
        assertThat(privateRoute("POST", previews)).isTrue();
        assertThat(privateRoute("POST", batches)).isTrue();
        assertThat(privateRoute("GET", batches)).isTrue();

        assertThat(privateRoute("GET", resolve)).isFalse();
        assertThat(privateRoute("GET", previews)).isFalse();
        assertThat(privateRoute("DELETE", batches)).isFalse();
        assertThat(privateRoute("POST", resolve + "/")).isFalse();
        assertThat(privateRoute("POST", batches + "/something")).isFalse();
        assertThat(privateRoute("POST", batches.replace("batches", "%62atches"))).isFalse();
    }

    private static boolean privateRoute(String method, String path) {
        return AccessAuthenticationFilter.announcementSupportPrivateRoute(new MockHttpServletRequest(method, path));
    }
}
