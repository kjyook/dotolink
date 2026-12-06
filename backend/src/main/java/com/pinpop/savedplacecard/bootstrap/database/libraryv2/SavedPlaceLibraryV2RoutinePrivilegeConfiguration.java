package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/** Common API/Worker registration for the inert PP-191 routine privilege contribution. */
@Component
public final class SavedPlaceLibraryV2RoutinePrivilegeConfiguration {

	@Bean
	SavedPlaceLibraryV2RoutinePrivilegeRequirement savedPlaceLibraryV2RoutinePrivilegeRequirement() {
		return new SavedPlaceLibraryV2RoutinePrivilegeRequirement();
	}

}
