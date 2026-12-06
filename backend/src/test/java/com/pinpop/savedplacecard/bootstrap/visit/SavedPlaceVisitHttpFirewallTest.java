package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Modifier;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.DirectFieldAccessor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

class SavedPlaceVisitHttpFirewallTest {

	private static final String PREFIX = "/api/v1/saved-place-cards/";

	private static final String CARD = "1a000000-0000-4000-8000-000000000190";

	private final SavedPlaceVisitHttpFirewall firewall =
			new SavedPlaceVisitHttpFirewall();

	@Test
	void ownsTwoStrictDelegatesWhoseOnlyBlocklistDifferenceIsSemicolon() {
		assertThat(Modifier.isFinal(SavedPlaceVisitHttpFirewall.class.getModifiers()))
				.isTrue();
		assertThat(HttpFirewall.class).isAssignableFrom(SavedPlaceVisitHttpFirewall.class);
		DirectFieldAccessor fields = new DirectFieldAccessor(this.firewall);
		StrictHttpFirewall defaults = (StrictHttpFirewall) fields
				.getPropertyValue("defaultFirewall");
		StrictHttpFirewall visit = (StrictHttpFirewall) fields
				.getPropertyValue("visitFirewall");
		assertThat(defaults).isNotSameAs(visit);

		Set<String> expectedEncoded = new HashSet<>(defaults.getEncodedUrlBlocklist());
		assertThat(expectedEncoded.removeAll(Set.of(";", "%3b", "%3B"))).isTrue();
		assertThat(visit.getEncodedUrlBlocklist())
				.containsExactlyInAnyOrderElementsOf(expectedEncoded);
		Set<String> expectedDecoded = new HashSet<>(defaults.getDecodedUrlBlocklist());
		assertThat(expectedDecoded.removeAll(Set.of(";", "%3b", "%3B"))).isTrue();
		assertThat(visit.getDecodedUrlBlocklist())
				.containsExactlyInAnyOrderElementsOf(expectedDecoded);
	}

	@Test
	void exactVisitRoutesAloneAcceptRawAndEncodedSemicolons() {
		for (String suffix : List.of("/visit-plan", "/visits", "/visit-state")) {
			assertAccepted(PREFIX + CARD + ";foo=bar" + suffix);
			assertAccepted(PREFIX + CARD + ";" + suffix);
			assertAccepted(PREFIX + CARD + ";;" + suffix);
			assertAccepted(PREFIX + CARD + "%3Bfoo=bar" + suffix);
			assertAccepted(PREFIX + CARD + "%3bfoo=bar" + suffix);
			assertAccepted(PREFIX + "%31" + CARD.substring(1) + suffix);
		}

		for (String uri : List.of(
				PREFIX + ";foo=bar/visit-state",
				PREFIX + ";/visit-state",
				PREFIX + "%3Bfoo=bar/visit-state",
				PREFIX + "%3b/visit-state",
				PREFIX + CARD + ";foo=bar",
				PREFIX + CARD + ";foo=bar/visit-state/extra",
				PREFIX + CARD + ";foo=bar/nested/visit-state",
				PREFIX + CARD + ";foo=bar/Visit-state",
				PREFIX + CARD + "/visit-state;foo=bar")) {
			assertRejected("GET", uri);
		}
	}

	@Test
	void visitDelegateKeepsEveryOtherStrictPathAndMethodRestriction() {
		for (String hostile : List.of(
				CARD + "%2Fextra",
				CARD + "%2F%2Fextra",
				CARD + "%2Eextra",
				CARD + "%25extra",
				CARD + "\\extra",
				CARD + "%5Cextra",
				CARD + "\0extra",
				CARD + "%00extra",
				CARD + "\r",
				CARD + "%0D",
				CARD + "\n",
				CARD + "%0A",
				CARD + "\u2028",
				CARD + "%E2%80%A8",
				CARD + "\u2029",
				CARD + "%E2%80%A9")) {
			assertRejected("GET", PREFIX + hostile + "/visit-state");
		}
		assertRejected("GET", PREFIX + CARD + "//visit-state");
		assertRejected("TRACE", PREFIX + CARD + "/visit-state");
	}

	@Test
	void visitDelegateKeepsStrictHeaderParameterHostAndResponseBehavior() {
		MockHttpServletRequest header = request("GET", canonicalVisit());
		header.addHeader("X-Test", "bad\rvalue");
		FirewalledRequest headerRequest = this.firewall.getFirewalledRequest(header);
		assertThatThrownBy(() -> headerRequest.getHeader("X-Test"))
				.isInstanceOf(RequestRejectedException.class);

		MockHttpServletRequest parameter = request("GET", canonicalVisit());
		parameter.addParameter("bad\rname", "value");
		FirewalledRequest parameterRequest = this.firewall.getFirewalledRequest(parameter);
		assertThatThrownBy(parameterRequest::getParameterMap)
				.isInstanceOf(RequestRejectedException.class);

		MockHttpServletRequest host = request("GET", canonicalVisit());
		host.setServerName("visit.example.test");
		MockHttpServletRequest defaultHost = request("GET", canonicalVisit());
		defaultHost.setServerName("visit.example.test");
		assertThatCode(() -> this.firewall.getFirewalledRequest(host))
				.doesNotThrowAnyException();
		assertThatCode(() -> new StrictHttpFirewall().getFirewalledRequest(defaultHost))
				.doesNotThrowAnyException();

		MockHttpServletResponse response = new MockHttpServletResponse();
		var wrapped = this.firewall.getFirewalledResponse(response);
		assertThat(wrapped).isNotSameAs(response);
		assertThatThrownBy(() -> wrapped.setHeader("X-Test", "bad\rvalue"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private void assertAccepted(String uri) {
		assertThatCode(() -> this.firewall.getFirewalledRequest(request("GET", uri)))
				.doesNotThrowAnyException();
	}

	private void assertRejected(String method, String uri) {
		try {
			this.firewall.getFirewalledRequest(request(method, uri));
		}
		catch (RequestRejectedException expected) {
			return;
		}
		throw new AssertionError("expected strict rejection for " + method + " "
				+ uri.replace("\0", "\\0").replace("\r", "\\r")
						.replace("\n", "\\n"));
	}

	private static String canonicalVisit() {
		return PREFIX + CARD + "/visit-state";
	}

	private static MockHttpServletRequest request(String method, String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		request.setRequestURI(uri);
		request.setServletPath(URLDecoder.decode(uri, StandardCharsets.UTF_8));
		return request;
	}
}
