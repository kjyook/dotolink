package com.pinpop.auth.application.port.in.session;

@FunctionalInterface
public interface ConfirmNativeSessionUseCase {

	void confirm(RequestPrincipal principal);
}
