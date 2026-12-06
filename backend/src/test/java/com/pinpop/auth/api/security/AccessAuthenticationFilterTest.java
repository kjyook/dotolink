package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.CredentialSource;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class AccessAuthenticationFilterTest {

	private ResolveSessionUseCase resolver;

	private AccessAuthenticationFilter filter;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		ObjectProvider<ResolveSessionUseCase> provider = mock(ObjectProvider.class);
		this.resolver = mock(ResolveSessionUseCase.class);
		when(provider.getIfAvailable()).thenReturn(this.resolver);
		this.filter = new AccessAuthenticationFilter(settings, provider, cookies,
				new AuthRequestSecurity(settings, cookies), new AuthProblemWriter(),
				new AuthCookieWriter(), new AuthJsonRequestDecoder());
	}

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}


    @Test
    void photoRepairRequiresExactPrivateWebRouteAndCsrfBeforeResolver() throws Exception {
        String path = "/api/v1/ops/place-photo-repairs";
        for (String method : new String[] {"GET", "POST", "PATCH"}) {
            var request = new MockHttpServletRequest(method, path);
            assertThat(AccessAuthenticationFilter.announcementSupportPrivateRoute(request))
                    .isEqualTo(!method.equals("PATCH"));
        }
        assertThat(AccessAuthenticationFilter.announcementSupportPrivateRoute(
                new MockHttpServletRequest("POST", path + "/extra"))).isFalse();
        var anonymous = new MockHttpServletRequest("GET", path);
        var anonymousResponse = new MockHttpServletResponse();
        filter.doFilter(anonymous, anonymousResponse, (req, res) -> { throw new AssertionError("anonymous passed"); });
        assertThat(anonymousResponse.getStatus()).isEqualTo(401);
        assertThat(anonymousResponse.getHeader("Cache-Control")).isEqualTo("no-store");

        var bearer = new MockHttpServletRequest("POST", path);
        bearer.addHeader("Authorization", "Bearer fixture");
        var bearerResponse = new MockHttpServletResponse();
        filter.doFilter(bearer, bearerResponse, (req, res) -> { throw new AssertionError("bearer passed"); });
        assertThat(bearerResponse.getStatus()).isEqualTo(401);

        var web = new MockHttpServletRequest("POST", path);
        web.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; " + AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
        web.addHeader("Origin", "http://127.0.0.1:18080");
        web.addHeader("Sec-Fetch-Site", "same-origin");
        var csrfResponse = new MockHttpServletResponse();
        filter.doFilter(web, csrfResponse, (req, res) -> { throw new AssertionError("missing CSRF passed"); });
        assertThat(csrfResponse.getStatus()).isEqualTo(403);
        verify(resolver, never()).resolve(any());
    }

    @Test
    void retentionUsesNativeBearerForResolveAndWebCsrfForOperatorWrites() throws Exception {
        var principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
        when(this.resolver.resolve(any())).thenAnswer(call -> {
            ResolveAccessCommand command = call.getArgument(0);
            return new AccessSession(principal, command.source() == CredentialSource.COOKIE
                ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
                ResolveSessionUseCase.State.ACTIVE, false);
        });
        String resolve = "/api/v1/native-retention-notifications/resolve";
        String confirm = "/api/v1/ops/retention-notifications/batches";
        for (String path : new String[] {resolve, confirm}) {
            for (CredentialSource source : CredentialSource.values()) {
                SecurityContextHolder.clearContext();
                boolean nativeRoute = path.equals(resolve);
                boolean allowed = nativeRoute == (source == CredentialSource.BEARER);
                var request = new MockHttpServletRequest("POST", path);
                request.addHeader("Origin", "http://127.0.0.1:18080");
                request.addHeader("Sec-Fetch-Site", "same-origin");
                if (source == CredentialSource.BEARER) request.addHeader("Authorization", "Bearer selected");
                else {
                    request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
                        + AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
                    request.addHeader("X-PinPop-CSRF", "A".repeat(43));
                }
                var invoked = new AtomicBoolean();
                var response = new MockHttpServletResponse();
                this.filter.doFilter(request, response, (req, res) -> {
                    invoked.set(true);
                    assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(principal);
                });
                assertThat(invoked.get()).isEqualTo(allowed);
                assertThat(response.getStatus()).isEqualTo(allowed ? 200 : 401);
            }
        }

        var missingCsrf = new MockHttpServletRequest("POST", confirm);
        missingCsrf.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
            + AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
        missingCsrf.addHeader("Origin", "http://127.0.0.1:18080");
        missingCsrf.addHeader("Sec-Fetch-Site", "same-origin");
        var response = new MockHttpServletResponse();
        this.filter.doFilter(missingCsrf, response, (req, res) -> { throw new AssertionError("missing CSRF passed"); });
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }


	private static String[][] v3JobRoutes() {
		String base = "/api/v3/extraction-jobs";
		return new String[][] {
			{ "POST", base }, { "GET", base }, { "GET", base + "/job" },
			{ "GET", base + "/job/result" }, { "POST", base + "/job/retries" },
			{ "PUT", base + "/job/dismissal" },
            { "GET", "/api/v1/recommendation-preferences" }, { "PUT", "/api/v1/recommendation-preferences" },
            { "POST", "/api/v1/recommendations/my-places" }, { "POST", "/api/v1/recommendations/places" }
		};
	}

	@Test
	void v3JobsAcceptWebAndNativeCarriersWithoutDecodingAdapterPayloads() throws Exception {
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		AtomicReference<ResolveAccessCommand> resolved = new AtomicReference<>();
		when(this.resolver.resolve(any())).thenAnswer(call -> {
			ResolveAccessCommand command = call.getArgument(0);
			resolved.set(command);
			return new AccessSession(principal, command.source() == CredentialSource.COOKIE
					? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, false);
		});
		for (String[] route : v3JobRoutes()) {
			for (CredentialSource source : CredentialSource.values()) {
				SecurityContextHolder.clearContext();
				AtomicInteger reads = new AtomicInteger();
				MockHttpServletRequest request = countingRequest(route[1], reads);
				request.setMethod(route[0]);
				request.setQueryString("cursor=owned-by-job-adapter");
				if (source == CredentialSource.COOKIE) {
					request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
							+ AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
					request.addHeader("Origin", "http://127.0.0.1:18080");
					request.addHeader("Sec-Fetch-Site", "same-origin");
					request.addHeader("X-PinPop-CSRF", "A".repeat(43));
				}
				else request.addHeader("Authorization", "Bearer selected");
				AtomicBoolean invoked = new AtomicBoolean();
				MockHttpServletResponse response = new MockHttpServletResponse();
				this.filter.doFilter(request, response, (req, res) -> {
					invoked.set(true);
					assertThat(reads).hasValue(0);
					assertThat(request.getQueryString()).isEqualTo("cursor=owned-by-job-adapter");
					assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
							.isEqualTo(principal);
				});
				assertThat(invoked).as(route[0] + " " + route[1] + " " + source).isTrue();
				assertThat(resolved.get().source()).isEqualTo(source);
				assertThat(resolved.get().credential()).isEqualTo("selected");
				boolean csrfRequired = source == CredentialSource.COOKIE && !route[0].equals("GET");
				assertThat(resolved.get().csrfRequired()).isEqualTo(csrfRequired);
				assertThat(resolved.get().csrfValue()).isEqualTo(csrfRequired ? "A".repeat(43) : null);
				assertThat(request.getAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION))
						.isEqualTo(source == CredentialSource.COOKIE ? true : null);
			}
		}
	}

	@Test
	void v3JobWebMutationsRejectInvalidCsrfAndOriginBeforeCredentialLookupOrDecode() throws Exception {
		for (String[] route : v3JobRoutes()) {
			if (route[0].equals("GET")) continue;
			for (String invalid : new String[] { "missing-csrf", "mismatch", "origin", "fetch" }) {
				AtomicInteger reads = new AtomicInteger();
				MockHttpServletRequest request = countingRequest(route[1], reads);
				request.setMethod(route[0]);
				request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
						+ AuthSecurityCookies.CSRF + "=" + "A".repeat(43));
				request.addHeader("Origin", invalid.equals("origin")
						? "https://other.example" : "http://127.0.0.1:18080");
				request.addHeader("Sec-Fetch-Site", invalid.equals("fetch") ? "cross-site" : "same-origin");
				if (!invalid.equals("missing-csrf"))
					request.addHeader("X-PinPop-CSRF", (invalid.equals("mismatch") ? "B" : "A").repeat(43));
				MockHttpServletResponse response = new MockHttpServletResponse();
				this.filter.doFilter(request, response,
						(req, res) -> { throw new AssertionError("downstream must not run"); });
				assertThat(response.getStatus()).isEqualTo(403);
				assertThat(response.getContentAsString()).contains(invalid.equals("origin") || invalid.equals("fetch")
						? "AUTH_FORBIDDEN" : "AUTH_CSRF_INVALID");
				assertThat(reads).hasValue(0);
			}
		}
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void v3JobsRejectMixedCredentialsAndBearerAmbientCookiesBeforeLookup() throws Exception {
		for (String[] route : v3JobRoutes()) {
			for (String cookie : new String[] { AuthSecurityCookies.ACCESS + "=selected", "unrelated=ambient" }) {
				AtomicInteger reads = new AtomicInteger();
				MockHttpServletRequest request = countingRequest(route[1], reads);
				request.setMethod(route[0]);
				request.addHeader("Authorization", "Bearer selected");
				request.addHeader("Cookie", cookie);
				MockHttpServletResponse response = new MockHttpServletResponse();
				this.filter.doFilter(request, response,
						(req, res) -> { throw new AssertionError("downstream must not run"); });
				assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
				assertThat(reads).hasValue(0);
			}
		}
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void legacyJobAndNativeOnlyRoutesStillRejectWebCookies() throws Exception {
		for (String path : new String[] {
			"/api/v1/extraction-jobs", "/api/v2/extraction-jobs", "/api/v2/extraction-jobs/job/result",
			"/api/v1/native-notifications/summary", "/api/v3/native-notifications/summary",
			"/api/v1/native-share-ingestion/grants/grant"
		}) {
			AtomicInteger reads = new AtomicInteger();
			MockHttpServletRequest request = countingRequest(path, reads);
			request.setMethod(path.contains("grants/") ? "PUT" : "GET");
			request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected");
			MockHttpServletResponse response = new MockHttpServletResponse();
			this.filter.doFilter(request, response,
					(req, res) -> { throw new AssertionError("downstream must not run"); });
			assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
			assertThat(reads).hasValue(0);
		}
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void savedPlaceWebRequestAuthenticatesBeforeLeavingBodyAndQueryUntouched()
			throws Exception {
		UUID userId = UUID.randomUUID();
		UUID sessionId = UUID.randomUUID();
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				RequestPrincipal.user(userId, sessionId), ResolveSessionUseCase.Channel.WEB,
				ResolveSessionUseCase.State.ACTIVE, false));
		String csrf = "A".repeat(43);
		String body = "{\"saveProof\":\"opaque\",\"owner\":\"must-stay-untrusted\"}";
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/saved-place-cards/batch");
		request.setQueryString("hostile=still-owned-by-saved-adapter");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		request.addHeader("Origin", "http://127.0.0.1:18080");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", csrf);
		request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
				+ AuthSecurityCookies.CSRF + "=" + csrf);
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicBoolean invoked = new AtomicBoolean();

		this.filter.doFilter(request, response, (req, res) -> {
			invoked.set(true);
			assertThat(request.getQueryString())
					.isEqualTo("hostile=still-owned-by-saved-adapter");
			assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
					.isEqualTo(body);
			assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
					.isEqualTo(RequestPrincipal.user(userId, sessionId));
			assertThat(req.getAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION))
					.isEqualTo(true);
		});

		assertThat(invoked).isTrue();
		verify(this.resolver).resolve(any());
	}

	@Test
	void savedPlaceNativeRequestUsesBearerOnlyAndPreservesBody() throws Exception {
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				principal, ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.ACTIVE, false));
		String body = "{\"exact\":\"saved-adapter-body\"}";
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/saved-place-cards/batch");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		request.addHeader("Authorization", "Bearer selected");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<RequestPrincipal> downstream = new AtomicReference<>();

		this.filter.doFilter(request, response, (req, res) -> {
			downstream.set((RequestPrincipal) SecurityContextHolder.getContext()
					.getAuthentication().getPrincipal());
			assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
					.isEqualTo(body);
		});

		assertThat(downstream.get()).isEqualTo(principal);
		assertThat(request.getAttribute(
				AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION)).isNull();
	}

	@Test
	void synchronousExtractionBearerAuthPreservesEveryRequestBody() throws Exception {
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				principal, ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.ACTIVE, false));
		String body = "{not-yet-validated-by-auth}";
		for (String path : new String[] {
			"/api/v1/extraction-previews",
			"/api/v1/place-candidate-resolutions",
			"/api/v2/place-candidate-resolutions",
			"/api/v2/saved-place-walking-routes"
		}) {
			SecurityContextHolder.clearContext();
			MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
			request.setContentType("application/json");
			request.setContent(body.getBytes(StandardCharsets.UTF_8));
			request.addHeader("Authorization", "Bearer selected");
			MockHttpServletResponse response = new MockHttpServletResponse();
			AtomicBoolean invoked = new AtomicBoolean();

			this.filter.doFilter(request, response, (req, res) -> {
				invoked.set(true);
				assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
						.isEqualTo(body);
				assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
						.isEqualTo(principal);
			});

			assertThat(invoked).isTrue();
		}
	}

	@Test
	void synchronousExtractionWebAuthRequiresCookieAndCsrfBeforePreservingBody()
			throws Exception {
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				principal, ResolveSessionUseCase.Channel.WEB,
				ResolveSessionUseCase.State.ACTIVE, false));
		String csrf = "A".repeat(43);
		String body = "{\"url\":\"https://www.instagram.com/p/PinPop123/\"}";
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/extraction-previews");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		request.addHeader("Origin", "http://127.0.0.1:18080");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", csrf);
		request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
				+ AuthSecurityCookies.CSRF + "=" + csrf);
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicBoolean invoked = new AtomicBoolean();

		this.filter.doFilter(request, response, (req, res) -> {
			invoked.set(true);
			assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
					.isEqualTo(body);
			assertThat(req.getAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION))
					.isEqualTo(true);
		});

		assertThat(invoked).isTrue();
	}

	@Test
	void manualSearchRejectsMissingAuthAndInvalidCsrfWithoutReadingTheBody() throws Exception {
		for (String path : new String[] { "/api/v2/place-searches", "/api/v2/place-address-searches", "/api/v2/map-place-searches", "/api/v2/saved-place-cards/from-map" }) {
			AtomicInteger reads = new AtomicInteger();
			MockHttpServletRequest missing = countingRequest(path, reads);
			MockHttpServletResponse missingResponse = new MockHttpServletResponse();
			this.filter.doFilter(missing, missingResponse,
					(req, res) -> { throw new AssertionError("downstream must not run"); });
			assertThat(missingResponse.getStatus()).isEqualTo(401);
			assertThat(reads).hasValue(0);

			SecurityContextHolder.clearContext();
			when(this.resolver.resolve(any())).thenReturn(new AccessSession(
					RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.WEB,
					ResolveSessionUseCase.State.ACTIVE, false));
			String csrf = "A".repeat(43);
			MockHttpServletRequest invalidCsrf = countingRequest(path, reads);
			invalidCsrf.addHeader("Origin", "http://127.0.0.1:18080");
			invalidCsrf.addHeader("Sec-Fetch-Site", "same-origin");
			invalidCsrf.addHeader("X-PinPop-CSRF", "B".repeat(43));
			invalidCsrf.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
					+ AuthSecurityCookies.CSRF + "=" + csrf);
			MockHttpServletResponse csrfResponse = new MockHttpServletResponse();
			this.filter.doFilter(invalidCsrf, csrfResponse,
					(req, res) -> { throw new AssertionError("downstream must not run"); });
			assertThat(csrfResponse.getStatus()).isEqualTo(403);
			assertThat(reads).hasValue(0);
		}
	}

	private static MockHttpServletRequest countingRequest(String path, AtomicInteger reads) {
		byte[] bytes = "{\"query\":\"must-not-be-read\"}".getBytes(StandardCharsets.UTF_8);
		var input = new ByteArrayInputStream(bytes);
		var request = new MockHttpServletRequest("POST", path) {
			@Override public ServletInputStream getInputStream() {
				return new ServletInputStream() {
					@Override public int read() {
						int next = input.read();
						if (next >= 0) reads.incrementAndGet();
						return next;
					}
					@Override public boolean isFinished() { return input.available() == 0; }
					@Override public boolean isReady() { return true; }
					@Override public void setReadListener(ReadListener listener) { }
				};
			}
		};
		request.setContentType("application/json");
		return request;
	}

	@Test
	void savedPlaceQueryAuthenticatesBeforeLeavingPathQueryAndBodyUntouched()
			throws Exception {
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				principal, ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.ACTIVE, false));
		for (String path : new String[] {
			"/api/v1/saved-place-cards",
			"/api/v1/saved-place-cards/not-a-canonical-uuid",
			"/api/v2/saved-place-map-pins"
		}) {
			SecurityContextHolder.clearContext();
			MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
			request.setQueryString("cursor=%C0%AF&owner=untrusted");
			request.setContent("untrusted-body".getBytes(StandardCharsets.UTF_8));
			request.addHeader("Authorization", "Bearer selected");
			MockHttpServletResponse response = new MockHttpServletResponse();
			AtomicBoolean invoked = new AtomicBoolean();

			this.filter.doFilter(request, response, (req, res) -> {
				invoked.set(true);
				assertThat(request.getQueryString())
						.isEqualTo("cursor=%C0%AF&owner=untrusted");
				assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
						.isEqualTo("untrusted-body");
				assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
						.isEqualTo(principal);
			});
			assertThat(invoked).isTrue();
		}
	}

	@Test
	void savedPlaceRequestRetainsExistingRestrictedSessionProblems() throws Exception {
		for (AccessSession restricted : new AccessSession[] {
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.PENDING_CONFIRMATION, false),
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, true)
		}) {
			SecurityContextHolder.clearContext();
			when(this.resolver.resolve(any())).thenReturn(restricted);
			MockHttpServletRequest request = new MockHttpServletRequest("POST",
					"/api/v1/saved-place-cards/batch");
			request.addHeader("Authorization", "Bearer selected");
			MockHttpServletResponse response = new MockHttpServletResponse();

			this.filter.doFilter(request, response,
					(req, res) -> { throw new AssertionError("downstream must not run"); });

			assertThat(response.getStatus()).isEqualTo(403);
			assertThat(response.getContentAsString()).contains(restricted.state()
					== ResolveSessionUseCase.State.PENDING_CONFIRMATION
							? "AUTH_SESSION_CONFIRMATION_REQUIRED"
							: "AUTH_POLICY_ACCEPTANCE_REQUIRED");
		}
	}

	@Test
	void walkingRouteRetainsExistingRestrictedSessionProblemsBeforeDecode()
			throws Exception {
		for (AccessSession restricted : new AccessSession[] {
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.PENDING_CONFIRMATION, false),
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, true)
		}) {
			SecurityContextHolder.clearContext();
			when(this.resolver.resolve(any())).thenReturn(restricted);
			MockHttpServletRequest request = new MockHttpServletRequest(
					"POST", "/api/v2/saved-place-walking-routes");
			request.setContent("{untrusted}".getBytes(StandardCharsets.UTF_8));
			request.addHeader("Authorization", "Bearer selected");
			MockHttpServletResponse response = new MockHttpServletResponse();

			this.filter.doFilter(request, response,
					(req, res) -> { throw new AssertionError("downstream must not run"); });

			assertThat(response.getStatus()).isEqualTo(403);
			assertThat(response.getContentAsString()).contains(restricted.state()
					== ResolveSessionUseCase.State.PENDING_CONFIRMATION
							? "AUTH_SESSION_CONFIRMATION_REQUIRED"
							: "AUTH_POLICY_ACCEPTANCE_REQUIRED")
					.doesNotContain("WALKING_ROUTE_");
		}
	}

	@Test
	void walkingRouteCookieRejectsMissingOrMismatchedCsrfBeforeDecode()
			throws Exception {
		String csrf = "A".repeat(43);
		String body = "{untrusted-walking-route-body}";
		for (String requestCsrf : new String[] {null, "wrong"}) {
			MockHttpServletRequest request = new MockHttpServletRequest(
					"POST", "/api/v2/saved-place-walking-routes");
			request.setContentType("application/json");
			request.setContent(body.getBytes(StandardCharsets.UTF_8));
			request.addHeader("Origin", "http://127.0.0.1:18080");
			request.addHeader("Sec-Fetch-Site", "same-origin");
			request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=selected; "
					+ AuthSecurityCookies.CSRF + "=" + csrf);
			if (requestCsrf != null) {
				request.addHeader("X-PinPop-CSRF", requestCsrf);
			}
			MockHttpServletResponse response = new MockHttpServletResponse();
			AtomicBoolean invoked = new AtomicBoolean();

			this.filter.doFilter(request, response, (req, res) -> invoked.set(true));

			assertThat(invoked).isFalse();
			assertThat(response.getStatus()).isEqualTo(403);
			assertThat(response.getContentAsString()).contains("AUTH_CSRF_INVALID")
					.doesNotContain("WALKING_ROUTE_");
			assertThat(new String(request.getInputStream().readAllBytes(),
					StandardCharsets.UTF_8)).isEqualTo(body);
		}
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void savedPlaceQueryRetainsRestrictionsAndCredentialConflictBeforeDecode()
			throws Exception {
		for (AccessSession restricted : new AccessSession[] {
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.PENDING_CONFIRMATION, false),
			new AccessSession(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, true)
		}) {
			SecurityContextHolder.clearContext();
			when(this.resolver.resolve(any())).thenReturn(restricted);
			MockHttpServletRequest request = new MockHttpServletRequest(
					"GET", "/api/v1/saved-place-cards/not-a-uuid");
			request.setQueryString("cursor=&owner=untrusted");
			request.addHeader("Authorization", "Bearer selected");
			MockHttpServletResponse response = new MockHttpServletResponse();

			this.filter.doFilter(request, response,
					(req, res) -> { throw new AssertionError("downstream must not run"); });

			assertThat(response.getStatus()).isEqualTo(403);
			assertThat(response.getContentAsString()).contains(restricted.state()
					== ResolveSessionUseCase.State.PENDING_CONFIRMATION
							? "AUTH_SESSION_CONFIRMATION_REQUIRED"
							: "AUTH_POLICY_ACCEPTANCE_REQUIRED")
					.doesNotContain("PLACE_CARD_");
		}

		SecurityContextHolder.clearContext();
		MockHttpServletRequest conflict = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		conflict.setQueryString("cursor=");
		conflict.setCookies(new Cookie(AuthSecurityCookies.ACCESS, "cookie"));
		conflict.addHeader("Authorization", "Bearer bearer");
		MockHttpServletResponse response = new MockHttpServletResponse();
		this.filter.doFilter(conflict, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });
		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT")
				.doesNotContain("PLACE_CARD_");
	}

	@Test
	void invalidEnvelopeIsRejectedBeforeAccessResolution() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth/me");
		request.setQueryString("unknown=1");
		request.addParameter("unknown", "1");
		request.addHeader("Cookie", "__Host-pinpop_access=selected");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(400);
		assertThat(response.getContentAsString()).contains("AUTH_REQUEST_INVALID");
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void invalidJsonEnvelopeIsRejectedBeforeAccessResolution() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/auth/policy-acceptances");
		request.setContentType("application/json");
		request.setContent(("{\"termsVersion\":\"terms-v1\","
				+ "\"privacyVersion\":\"privacy-v1\",\"accepted\":true,"
				+ "\"unknown\":1}").getBytes(StandardCharsets.UTF_8));
		request.addHeader("Cookie", "__Host-pinpop_access=selected");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(400);
		assertThat(response.getContentAsString()).contains("AUTH_REQUEST_INVALID");
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void accessCookieAndBearerConflictBeforeResolverLookup() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth/me");
		request.addHeader("Cookie", "__Host-pinpop_access=pp_at_v1." + "A".repeat(43));
		request.addHeader("Authorization", "Bearer pp_at_v1." + "B".repeat(43));
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void cookieAccessIgnoresAmbientRefreshAndLoginCookies() throws Exception {
		UUID userId = UUID.randomUUID();
		UUID sessionId = UUID.randomUUID();
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				RequestPrincipal.user(userId, sessionId), ResolveSessionUseCase.Channel.WEB,
				ResolveSessionUseCase.State.ACTIVE, false));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth/me");
		request.addHeader("Cookie", "__Host-pinpop_access=selected; "
				+ "__Host-pinpop_refresh=ambient; __Host-pinpop_login=ambient");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicBoolean invoked = new AtomicBoolean();

		this.filter.doFilter(request, response, (req, res) -> {
			invoked.set(true);
			assertThat(req.getAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION))
					.isEqualTo(true);
		});

		assertThat(invoked).isTrue();
		verify(this.resolver).resolve(any());
	}

	@Test
	void bearerAccessRejectsEvenAnUnrelatedAmbientCookie() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/auth/me");
		request.addHeader("Authorization", "Bearer selected");
		request.addHeader("Cookie", "unrelated=ambient");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
		verify(this.resolver, never()).resolve(any());
	}

	@Test
	void policyStalePendingNativeSessionCanConfirmBeforeAcceptingPolicy()
			throws Exception {
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
				ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.PENDING_CONFIRMATION, true));
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/auth/native-sessions/confirm");
		request.addHeader("Authorization", "Bearer selected");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicBoolean invoked = new AtomicBoolean();

		this.filter.doFilter(request, response, (req, res) -> invoked.set(true));

		assertThat(invoked).isTrue();
		assertThat(request.getAttribute(
				AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION)).isNull();
	}

	@Test
	void pendingNativeSessionStillCannotUseOtherPrivateRoutes() throws Exception {
		when(this.resolver.resolve(any())).thenReturn(new AccessSession(
				RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
				ResolveSessionUseCase.Channel.NATIVE,
				ResolveSessionUseCase.State.PENDING_CONFIRMATION, true));
		MockHttpServletRequest request = new MockHttpServletRequest("DELETE",
				"/api/v1/auth/sessions");
		request.addHeader("Authorization", "Bearer selected");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentAsString())
				.contains("AUTH_SESSION_CONFIRMATION_REQUIRED");
	}
}
