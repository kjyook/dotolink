package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SavedPlaceLibraryV2RoutinePrivilegeConfigurationTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SavedPlaceLibraryV2RoutinePrivilegeConfiguration.class);

	@Test
	void exactRoutineOnlyContributionExistsRegardlessOfProfileOrLibraryFlag() {
		for (String[] properties : List.<String[]>of(
				new String[] {},
				new String[] { "spring.profiles.active=api",
					"pinpop.saved-place-card-library-v2.enabled=false" },
				new String[] { "spring.profiles.active=api",
					"pinpop.saved-place-card-library-v2.enabled=true" },
				new String[] { "spring.profiles.active=worker",
					"pinpop.saved-place-card-library-v2.enabled=false" },
				new String[] { "spring.profiles.active=worker",
					"pinpop.saved-place-card-library-v2.enabled=true" })) {
			this.runner.withPropertyValues(properties).run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(context.getBeanNamesForType(
						SavedPlaceLibraryV2RoutinePrivilegeConfiguration.class)).hasSize(1);
				assertThat(context.getBeanNamesForType(
						SavedPlaceLibraryV2RoutinePrivilegeRequirement.class)).hasSize(1);
				assertThat(context.getBeanNamesForType(AuthSchemaRequirement.class)).hasSize(1);
				var routines = context.getBean(AuthSchemaRequirement.class)
						.requiredRoutinePrivileges();
				assertThat(routines).containsExactly(new AuthSchemaRequirement.RoutinePrivilege(
						"pinpop", "saved_place_library_normalize_v1", "text", "EXECUTE", "8"));
			});
		}
	}

}
