package com.pinpop.auth.application.port.in.session;

/** Resolves one selected opaque access credential against current database state. */
public interface ResolveSessionUseCase {

	AccessSession resolve(ResolveAccessCommand command);

	record ResolveAccessCommand(String credential, CredentialSource source,
			boolean csrfRequired, String csrfValue) {
		public ResolveAccessCommand {
			if (credential == null || source == null || (csrfRequired && source != CredentialSource.COOKIE)) {
				throw new IllegalArgumentException("invalid access resolution command");
			}
		}
	}

	record AccessSession(RequestPrincipal principal, Channel channel, State state,
			boolean policyAcceptanceRequired) {
		public AccessSession {
			if (principal == null || channel == null || state == null) {
				throw new IllegalArgumentException("incomplete access session");
			}
		}
	}

	enum CredentialSource { COOKIE, BEARER }

	enum Channel { WEB, NATIVE }

	enum State { ACTIVE, PENDING_CONFIRMATION }
}
