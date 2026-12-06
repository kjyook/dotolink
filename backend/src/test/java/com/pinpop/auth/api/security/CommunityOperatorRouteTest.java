package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

/** R18/AC8: community operator routes are exact, Web-cookie only and CSRF-protected before any session resolution. */
class CommunityOperatorRouteTest {
    private ResolveSessionUseCase resolver;
    private AccessAuthenticationFilter filter;

    @BeforeEach @SuppressWarnings("unchecked") void setUp() {
        AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
        AuthSecurityCookies cookies = new AuthSecurityCookies();
        ObjectProvider<ResolveSessionUseCase> provider = mock(ObjectProvider.class);
        resolver = mock(ResolveSessionUseCase.class);
        when(provider.getIfAvailable()).thenReturn(resolver);
        filter = new AccessAuthenticationFilter(settings, provider, cookies, new AuthRequestSecurity(settings, cookies), new AuthProblemWriter(),
            new AuthCookieWriter(), new AuthJsonRequestDecoder());
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void onlyTheExactOperatorRoutesAreAdmittedAndNativeBearerIsRejected() throws Exception {
        assertThat(AccessAuthenticationFilter.announcementSupportPrivateRoute(new MockHttpServletRequest("GET", "/api/v1/ops/community/reports"))).isTrue();
        assertThat(AccessAuthenticationFilter.announcementSupportPrivateRoute(new MockHttpServletRequest("POST", "/api/v1/ops/community/moderations"))).isTrue();
        for (String[] rejected : new String[][] {{"POST", "/api/v1/ops/community/reports"}, {"GET", "/api/v1/ops/community/moderations"},
                {"GET", "/api/v1/ops/community/reports/extra"}, {"DELETE", "/api/v1/ops/community/moderations"}})
            assertThat(AccessAuthenticationFilter.announcementSupportPrivateRoute(new MockHttpServletRequest(rejected[0], rejected[1]))).isFalse();

        var anonymous = new MockHttpServletRequest("GET", "/api/v1/ops/community/reports");
        var anonymousResponse = new MockHttpServletResponse();
        filter.doFilter(anonymous, anonymousResponse, (req, res) -> { throw new AssertionError("anonymous passed"); });
        assertThat(anonymousResponse.getStatus()).isEqualTo(401);
        assertThat(anonymousResponse.getHeader("Cache-Control")).isEqualTo("no-store");

        var bearer = new MockHttpServletRequest("POST", "/api/v1/ops/community/moderations");
        bearer.addHeader("Authorization", "Bearer fixture");
        var bearerResponse = new MockHttpServletResponse();
        filter.doFilter(bearer, bearerResponse, (req, res) -> { throw new AssertionError("bearer passed"); });
        assertThat(bearerResponse.getStatus()).isEqualTo(401);

        var web = new MockHttpServletRequest("POST", "/api/v1/ops/community/moderations");
        web.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; " + AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
        web.addHeader("Origin", "http://127.0.0.1:18080");
        web.addHeader("Sec-Fetch-Site", "same-origin");
        var csrfResponse = new MockHttpServletResponse();
        filter.doFilter(web, csrfResponse, (req, res) -> { throw new AssertionError("missing CSRF passed"); });
        assertThat(csrfResponse.getStatus()).isEqualTo(403);
        verify(resolver, never()).resolve(any());
    }
}
