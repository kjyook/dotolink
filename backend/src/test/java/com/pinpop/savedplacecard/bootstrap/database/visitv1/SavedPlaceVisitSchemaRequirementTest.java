package com.pinpop.savedplacecard.bootstrap.database.visitv1;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.IndexRequirement;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.TablePrivilege;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitSchemaRequirementTest {

	private final SavedPlaceVisitSchemaRequirement requirement =
			new SavedPlaceVisitSchemaRequirement();

	@Test
	void requiresExactV3V7RelationsPrivilegesAndIndexes() {
		assertThat(this.requirement.requiredMigrationVersions()).containsExactly("3", "7");
		assertThat(this.requirement.requiredRelations()).containsExactly(
				"pinpop.user_place_cards",
				"pinpop.user_place_visit_mutation_requests",
				"pinpop.user_place_visit_plans",
				"pinpop.user_place_visit_records",
				"pinpop.user_place_visit_mutation_results");

		assertThat(this.requirement.requiredTablePrivileges()).hasSize(10)
				.noneMatch(privilege -> List.of(
						"UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN")
						.contains(privilege.privilege()));
		for (String relation : this.requirement.requiredRelations()) {
			assertThat(this.requirement.requiredTablePrivileges()).contains(
					new TablePrivilege(relation, "SELECT"),
					new TablePrivilege(relation, "INSERT"));
		}

		assertThat(this.requirement.requiredColumnPrivileges()).containsExactlyInAnyOrder(
				new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.user_place_visit_plans", "status", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.user_place_visit_plans", "planned_for_date", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.user_place_visit_plans", "revision", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.user_place_visit_plans", "updated_at", "UPDATE"));

		assertThat(this.requirement.requiredIndexes()).containsExactly(
				new IndexRequirement(
						"pinpop.user_place_visit_plans_one_scheduled_idx",
						"pinpop.user_place_visit_plans"),
				new IndexRequirement(
						"pinpop.user_place_visit_plans_owner_week_idx",
						"pinpop.user_place_visit_plans"),
				new IndexRequirement(
						"pinpop.user_place_visit_plans_owner_card_history_idx",
						"pinpop.user_place_visit_plans"),
				new IndexRequirement(
						"pinpop.user_place_visit_records_owner_card_recent_idx",
						"pinpop.user_place_visit_records"),
				new IndexRequirement(
						"pinpop.user_place_visit_mutation_requests_owner_card_idx",
						"pinpop.user_place_visit_mutation_requests"),
				new IndexRequirement(
						"pinpop.user_place_visit_mutation_results_owner_card_idx",
						"pinpop.user_place_visit_mutation_results"),
				new IndexRequirement(
						"pinpop.user_place_visit_mutation_results_plan_fk_idx",
						"pinpop.user_place_visit_mutation_results"),
				new IndexRequirement(
						"pinpop.user_place_visit_mutation_results_visit_record_fk_idx",
						"pinpop.user_place_visit_mutation_results"),
				new IndexRequirement(
						"pinpop.user_place_visit_mutation_results_completed_plan_fk_idx",
						"pinpop.user_place_visit_mutation_results"));
	}

}
