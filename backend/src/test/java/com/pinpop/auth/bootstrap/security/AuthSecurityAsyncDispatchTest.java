package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthSecurityAsyncDispatchTest {

	@Test
	void permitsOnlyTheAuthenticatedAsyncPostRedispatchForBothV2SaveRoutes() {
		for (String path : new String[] {
				"/api/v2/saved-place-cards/source-information-comparisons",
				"/api/v2/saved-place-cards/batch", "/api/v2/map-place-searches", "/api/v2/saved-place-cards/from-map" }) {
			var asyncPost = request("POST", path, DispatcherType.ASYNC);
			assertThat(AuthSecurityBootstrapConfiguration.authenticatedAsyncPostDispatch(asyncPost))
					.isTrue();
			assertThat(AuthSecurityBootstrapConfiguration.authenticatedAsyncPostDispatch(
					request("POST", path, DispatcherType.REQUEST))).isFalse();
			assertThat(AuthSecurityBootstrapConfiguration.authenticatedAsyncPostDispatch(
					request("GET", path, DispatcherType.ASYNC))).isFalse();
		}
		assertThat(AuthSecurityBootstrapConfiguration.authenticatedAsyncPostDispatch(
				request("POST", "/api/v2/saved-place-cards/unknown", DispatcherType.ASYNC)))
				.isFalse();
	}

	private static MockHttpServletRequest request(String method, String path, DispatcherType type) {
		var request = new MockHttpServletRequest(method, path);
		request.setDispatcherType(type);
		return request;
	}
}
