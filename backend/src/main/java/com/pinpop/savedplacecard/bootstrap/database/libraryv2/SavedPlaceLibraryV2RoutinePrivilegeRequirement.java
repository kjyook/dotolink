package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Flag-independent V8 routine privilege contribution without the Library business graph. */
public final class SavedPlaceLibraryV2RoutinePrivilegeRequirement
		implements AuthSchemaRequirement {

	@Override
	public List<String> requiredRelations() {
		return List.of();
	}

	@Override
	public List<RoutinePrivilege> requiredRoutinePrivileges() {
		return List.of(new RoutinePrivilege(
				"pinpop",
				"saved_place_library_normalize_v1",
				"text",
				"EXECUTE",
				"8"));
	}

}
