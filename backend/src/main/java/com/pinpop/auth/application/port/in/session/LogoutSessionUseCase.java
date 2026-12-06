package com.pinpop.auth.application.port.in.session;

@FunctionalInterface
public interface LogoutSessionUseCase {

	void logout(RequestPrincipal principal, Scope scope);

	enum Scope { CURRENT, ALL }
}
