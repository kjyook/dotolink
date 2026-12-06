package com.pinpop.auth.application.port.in.session;


/** Private account projection; no provider subject or profile leaves this boundary. */
public interface ReadAccountProviderUseCase {
    String provider(RequestPrincipal principal);
}
