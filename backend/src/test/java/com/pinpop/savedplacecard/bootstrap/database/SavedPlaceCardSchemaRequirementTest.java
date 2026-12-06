package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.TablePrivilege;
import org.junit.jupiter.api.Test;

class SavedPlaceCardSchemaRequirementTest {

	private final SavedPlaceCardSchemaRequirement requirement =
			new SavedPlaceCardSchemaRequirement();

	@Test
	void contributesV3V11AndTheSevenSavedPlaceRelations() {
		assertThat(this.requirement.requiredMigrationVersions()).containsExactly("3", "11");
		assertThat(this.requirement.requiredRelations()).containsExactly(
				"pinpop.provider_places",
				"pinpop.provider_place_snapshots",
				"pinpop.user_sources",
				"pinpop.user_place_cards",
				"pinpop.user_place_card_sources",
				"pinpop.saved_place_card_batch_requests",
				"pinpop.saved_place_card_batch_results");
	}

	@Test
	void everyRelationHasSelectInsertAndOnlyMutableColumnsHaveUpdate() {
		List<TablePrivilege> tablePrivileges = this.requirement.requiredTablePrivileges();
		assertThat(tablePrivileges).hasSize(14);
		for (String relation : this.requirement.requiredRelations()) {
			assertThat(tablePrivileges.stream()
				.filter(privilege -> privilege.relation().equals(relation))
				.map(TablePrivilege::privilege)).containsExactly("SELECT", "INSERT");
		}

		assertThat(this.requirement.requiredColumnPrivileges()).containsExactlyInAnyOrder(
				new ColumnPrivilege(
						"pinpop.provider_places", "current_snapshot_id", "UPDATE"),
				new ColumnPrivilege("pinpop.provider_places", "updated_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"));
	}
}
