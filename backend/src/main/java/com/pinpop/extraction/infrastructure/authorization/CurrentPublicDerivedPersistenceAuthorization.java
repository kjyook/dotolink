package com.pinpop.extraction.infrastructure.authorization;

import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CaptionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.DerivedPersistenceAuthorization;
import com.pinpop.extraction.application.port.out.PreviewContract;

/** Authorizes only the exact successful current-public acquisition tuple. */
public final class CurrentPublicDerivedPersistenceAuthorization
		implements DerivedPersistenceAuthorization {

	public static final String REQUIRED_PROFILE_VERSION =
			PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION;

	@Override
	public boolean ready() {
		return true;
	}

	@Override
	public Decision authorize(Command command) {
		if (command == null
				|| command.acquisitionStatus() != AcquisitionStatus.SUCCEEDED
				|| command.cleanupStatus() != CleanupStatus.SUCCEEDED
				|| command.captionStatus() != CaptionStatus.COLLECTED
				|| !REQUIRED_PROFILE_VERSION.equals(command.acquisitionProfileVersion())
				|| !PreviewContract.NUMERIC_BUILD_PATTERN.matcher(command.configuredBuild()).matches()
				|| !command.configuredBuild().equals(command.returnedBuild())) {
			return Decision.NOT_AUTHORIZED;
		}
		return Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED;
	}

	@Override
	public String toString() {
		return "CurrentPublicDerivedPersistenceAuthorization[policyVersion="
				+ POLICY_VERSION + "]";
	}
}
