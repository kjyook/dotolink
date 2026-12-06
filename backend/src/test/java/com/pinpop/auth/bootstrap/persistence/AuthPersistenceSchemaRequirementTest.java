package com.pinpop.auth.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class AuthPersistenceSchemaRequirementTest {

    @Test void requiresV22AndExactColumnAndConstraintInventories() {
        var requirement = new AuthPersistenceSchemaRequirement();
        assertThat(requirement.requiredMigrationVersions()).containsExactly("22");
        assertThat(requirement.requiredColumns()).hasSize(21);
        assertThat(requirement.requiredCheckConstraints()).hasSize(22);
        assertThat(requirement.requiredRelationalConstraints()).hasSize(3);
    }

	@Test
	void contributesExactlyThirteenTablesAndTheSecurityOrderSequence() {
		assertThat(new AuthPersistenceSchemaRequirement().requiredRelations())
			.containsExactlyElementsOf(List.of(
					"pinpop.auth_users",
					"pinpop.auth_user_profiles",
					"pinpop.auth_oauth_identities",
					"pinpop.auth_policy_acceptances",
					"pinpop.auth_login_attempts",
					"pinpop.auth_sessions",
					"pinpop.auth_access_credentials",
					"pinpop.auth_refresh_credentials",
					"pinpop.auth_native_tickets",
					"pinpop.auth_signup_continuations",
					"pinpop.auth_withdrawal_tombstones",
					"pinpop.auth_unlink_events",
					"pinpop.auth_crypto_metadata",
					"pinpop.auth_security_order_seq"));
	}
}
