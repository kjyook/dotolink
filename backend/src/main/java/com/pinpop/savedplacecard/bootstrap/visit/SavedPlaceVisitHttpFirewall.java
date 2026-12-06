package com.pinpop.savedplacecard.bootstrap.visit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;

/** Delegates only exact raw visit routes to a semicolon-tolerant strict firewall. */
final class SavedPlaceVisitHttpFirewall implements HttpFirewall {

	private final StrictHttpFirewall defaultFirewall;

	private final StrictHttpFirewall visitFirewall;

	SavedPlaceVisitHttpFirewall() {
		this.defaultFirewall = new StrictHttpFirewall();
		this.visitFirewall = new StrictHttpFirewall();
		this.visitFirewall.setAllowSemicolon(true);
	}

	@Override
	public FirewalledRequest getFirewalledRequest(HttpServletRequest request) {
		StrictHttpFirewall selected = SavedPlaceVisitAuthenticationFilter.VISIT_ROUTE
				.matcher(request.getRequestURI()).matches()
						? this.visitFirewall : this.defaultFirewall;
		return selected.getFirewalledRequest(request);
	}

	@Override
	public HttpServletResponse getFirewalledResponse(HttpServletResponse response) {
		return this.defaultFirewall.getFirewalledResponse(response);
	}
}
