package com.pinpop.runtime.bootstrap;

final class RuntimeRoleValidator {

	private static final String RESERVED_DEFAULT_PROFILE = "default";

	static final String INVALID_SELECTION_MESSAGE =
			"Invalid runtime profile selection: explicit profiles must contain exactly one runtime role";

	private RuntimeRoleValidator() {
	}

	static void validate(String[] activeProfiles, String[] defaultProfiles) {
		if (activeProfiles.length > 0) {
			validateExplicitSelection(activeProfiles);
			return;
		}

		boolean hasExplicitDefaultProfile = false;
		for (String defaultProfile : defaultProfiles) {
			hasExplicitDefaultProfile |= !RESERVED_DEFAULT_PROFILE.equals(defaultProfile);
		}
		if (hasExplicitDefaultProfile) {
			validateExplicitSelection(defaultProfiles);
		}
	}

	private static void validateExplicitSelection(String[] profiles) {
		boolean api = false;
		boolean worker = false;
		for (String profile : profiles) {
			api |= "api".equals(profile);
			worker |= "worker".equals(profile);
		}
		if (api == worker) {
			throw new IllegalStateException(INVALID_SELECTION_MESSAGE);
		}
	}
}
