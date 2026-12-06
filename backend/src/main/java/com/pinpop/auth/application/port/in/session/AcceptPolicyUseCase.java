package com.pinpop.auth.application.port.in.session;

/** Records the exact current PinPop policy tuple for an authenticated member. */
@FunctionalInterface
public interface AcceptPolicyUseCase {

	void accept(RequestPrincipal principal, String termsVersion, String privacyVersion,
			boolean accepted);
}
