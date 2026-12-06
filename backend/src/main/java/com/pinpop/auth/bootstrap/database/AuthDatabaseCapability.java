package com.pinpop.auth.bootstrap.database;

/**
 * Whether this process may hold an auth database runtime at all.
 *
 * <p>The two roles gate on different flags. The API needs the auth subsystem plus at least one of
 * the two things that actually read the auth schema over HTTP, so serving and unlink ingress are an
 * OR: unlink ingress runs on its own flag and does not imply that login is being served. The Worker
 * needs the auth subsystem plus operations, which is the only Worker duty that touches the schema.
 *
 * <p>The master flag is an AND in both cases, so turning the auth subsystem off is sufficient to
 * leave every process without a pool no matter what the narrower flags say.
 */
final class AuthDatabaseCapability {

	private AuthDatabaseCapability() {
	}

	static boolean isEnabled(
			AuthRuntimeRole role,
			boolean authEnabled,
			boolean servingEnabled,
			boolean unlinkIngressEnabled,
			boolean operationsEnabled
	) {
		return isEnabled(role, authEnabled, servingEnabled, unlinkIngressEnabled,
				operationsEnabled, false);
	}

	static boolean isEnabled(
			AuthRuntimeRole role,
			boolean authEnabled,
			boolean servingEnabled,
			boolean unlinkIngressEnabled,
			boolean operationsEnabled,
			boolean extractionJobsEnabled
	) {
        return isEnabled(role, authEnabled, servingEnabled, unlinkIngressEnabled,
                operationsEnabled, extractionJobsEnabled, false, false);
    }

    static boolean isEnabled(AuthRuntimeRole role, boolean authEnabled, boolean servingEnabled,
            boolean unlinkIngressEnabled, boolean operationsEnabled, boolean extractionJobsEnabled,
            boolean announcementSupportApiEnabled, boolean supportWorkerEnabled) {
        if (!authEnabled) return false;
        return switch (role) {
            case API -> servingEnabled || unlinkIngressEnabled || extractionJobsEnabled || announcementSupportApiEnabled;
            case WORKER -> operationsEnabled || extractionJobsEnabled || supportWorkerEnabled;
			case UNSCOPED -> false;
		};
	}

}
