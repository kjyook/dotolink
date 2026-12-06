package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.Channel;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.State;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryRequestPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class SavedPlaceLibraryAuthenticationFilterTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000191");
	private static final UUID SESSION =
			UUID.fromString("10000000-0000-4000-8000-000000000191");
	private static final String CSRF = "A".repeat(43);

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void cookieGetIgnoresAmbientCsrfWhileBearerForbidsEveryCookie() throws Exception {
		AtomicReference<ResolveAccessCommand> command = new AtomicReference<>();
		SavedPlaceLibraryAuthenticationFilter filter = filter(value -> {
			command.set(value);
			return active(Channel.WEB);
		});
		MockHttpServletRequest cookie = request("GET");
		cookie.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque");
		cookie.addHeader("Origin", "https://attacker.invalid");
		cookie.addHeader("X-PinPop-CSRF", "wrong");
		AtomicBoolean chained = new AtomicBoolean();
		filter.doFilter(cookie, new MockHttpServletResponse(), (request, response) -> {
			chained.set(true);
			assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
					.isEqualTo(new SavedPlaceLibraryRequestPrincipal(OWNER));
		});
		assertThat(chained).isTrue();
		assertThat(command.get()).isEqualTo(new ResolveAccessCommand(
				"opaque", ResolveSessionUseCase.CredentialSource.COOKIE, false, null));

		MockHttpServletRequest bearerWithCookie = request("GET");
		bearerWithCookie.addHeader("Authorization", "Bearer opaque");
		bearerWithCookie.addHeader("Cookie", "unrelated=value");
		MockHttpServletResponse rejected = new MockHttpServletResponse();
		filter.doFilter(bearerWithCookie, rejected, (request, response) -> {
			throw new AssertionError("credential conflict must not chain");
		});
		assertThat(body(rejected)).contains("AUTH_CREDENTIAL_CONFLICT");
        assertThat(bearerWithCookie.getAttribute(com.pinpop.auth.application.port.in.HttpOutcome.class.getName()))
            .isEqualTo(com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED);
	}

	@Test
	void cookieHeadAndOptionsUseExistingSafeMethodAuthentication() throws Exception {
		AtomicReference<ResolveAccessCommand> command = new AtomicReference<>();
		SavedPlaceLibraryAuthenticationFilter filter = filter(value -> {
			command.set(value);
			return active(Channel.WEB);
		});
		for (String method : List.of("HEAD", "OPTIONS")) {
			command.set(null);
			MockHttpServletRequest request = request(method);
			request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque");
			request.addHeader("Origin", "https://attacker.invalid");
			request.addHeader("X-PinPop-CSRF", "wrong");
			AtomicBoolean chained = new AtomicBoolean();

			filter.doFilter(request, new MockHttpServletResponse(),
					(current, response) -> chained.set(true));

			assertThat(chained).as(method).isTrue();
			assertThat(command.get()).as(method).isEqualTo(new ResolveAccessCommand(
					"opaque", ResolveSessionUseCase.CredentialSource.COOKIE,
					false, null));
			SecurityContextHolder.clearContext();
		}
	}

	@Test
	void cookieNonGetAuthenticatesWithTheExistingMutationProofBeforeDenial()
			throws Exception {
		AtomicReference<ResolveAccessCommand> command = new AtomicReference<>();
		SavedPlaceLibraryAuthenticationFilter filter = filter(value -> {
			command.set(value);
			return active(Channel.WEB);
		});
		MockHttpServletRequest request = request("POST");
		request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque; "
				+ AuthSecurityCookies.CSRF + "=" + CSRF);
		request.addHeader("Origin", "http://localhost:3000");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", CSRF);
		AtomicBoolean chained = new AtomicBoolean();

		filter.doFilter(request, new MockHttpServletResponse(),
				(current, response) -> chained.set(true));

		assertThat(chained).isTrue();
		assertThat(command.get()).isEqualTo(new ResolveAccessCommand(
				"opaque", ResolveSessionUseCase.CredentialSource.COOKIE, true, CSRF));
	}

	@Test
	void nestedAndDetailPathsNeverInvokeTheCollectionFilter() throws Exception {
		AtomicInteger resolutions = new AtomicInteger();
		SavedPlaceLibraryAuthenticationFilter filter = filter(value -> {
			resolutions.incrementAndGet();
			return active(Channel.NATIVE);
		});
		for (String path : new String[] {
				"/api/v2/saved-place-cards/10000000-0000-4000-8000-000000000191",
				"/api/v2/saved-place-cards/", "/api/v1/saved-place-cards" }) {
			MockHttpServletRequest outside = new MockHttpServletRequest("GET", path);
			outside.setRequestURI(path);
			AtomicBoolean chained = new AtomicBoolean();
			filter.doFilter(outside, new MockHttpServletResponse(),
					(current, response) -> chained.set(true));
			assertThat(chained).as(path).isTrue();
		}
		assertThat(resolutions).hasValue(0);
	}

	private static SavedPlaceLibraryAuthenticationFilter filter(
			ResolveSessionUseCase resolver) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("resolver", resolver);
		AuthRuntimeSettings settings = new AuthRuntimeSettings(
				true, true, false, false, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		return new SavedPlaceLibraryAuthenticationFilter(
				settings, beans.getBeanProvider(ResolveSessionUseCase.class), cookies,
				new AuthRequestSecurity(settings, cookies), new AuthProblemWriter(),
				new AuthCookieWriter());
	}

	private static AccessSession active(Channel channel) {
		return new AccessSession(RequestPrincipal.user(OWNER, SESSION),
				channel, State.ACTIVE, false);
	}

	private static MockHttpServletRequest request(String method) {
		return new MockHttpServletRequest(method, SavedPlaceLibraryBootstrapConfiguration.COLLECTION);
	}

	private static String body(MockHttpServletResponse response) {
		return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
	}
}
