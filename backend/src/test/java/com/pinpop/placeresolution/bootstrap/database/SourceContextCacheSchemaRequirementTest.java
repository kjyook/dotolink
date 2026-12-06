package com.pinpop.placeresolution.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.IndexRequirement;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.MigrationVersionedColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.TablePrivilege;
import org.junit.jupiter.api.Test;

class SourceContextCacheSchemaRequirementTest {

	private final SourceContextCacheSchemaRequirement requirement =
			new SourceContextCacheSchemaRequirement();

	@Test
	void requiresV3AndV5WithExactNineRelationLeastPrivilegeInventory() {
		assertThat(this.requirement.requiredMigrationVersions()).containsExactly("3", "5");
		assertThat(this.requirement.requiredRelations()).containsExactly(
				"pinpop.provider_places",
				"pinpop.provider_place_snapshots",
				"pinpop.user_sources",
				"pinpop.user_place_cards",
				"pinpop.user_place_card_sources",
				"pinpop.saved_place_card_batch_requests",
				"pinpop.saved_place_card_batch_results",
				"pinpop.source_context_snapshots",
				"pinpop.source_place_contexts");
		for (String relation : this.requirement.requiredRelations()) {
			assertThat(this.requirement.requiredTablePrivileges()).contains(
					new TablePrivilege(relation, "SELECT"),
					new TablePrivilege(relation, "INSERT"));
		}
		assertThat(this.requirement.requiredTablePrivileges()).hasSize(18)
				.noneMatch(privilege -> List.of(
						"UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN")
						.contains(privilege.privilege()));
		assertThat(this.requirement.requiredColumnPrivileges()).containsExactly(
				new ColumnPrivilege("pinpop.provider_places", "current_snapshot_id", "UPDATE"),
				new ColumnPrivilege("pinpop.provider_places", "updated_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
				new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"));
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges())
				.containsExactly(
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "storage_state", "UPDATE"), "9"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "is_favorite", "UPDATE"), "9"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "removed_at", "UPDATE"), "9"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards",
								"selected_source_information_source_id", "UPDATE"), "15"),
                        new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
                                "pinpop.user_place_cards", "neutral_observation_id", "UPDATE"), "26"),
                        new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
                                "pinpop.user_place_cards", "neutral_rights_id", "UPDATE"), "26"));
		assertThat(this.requirement.requiredIndexes()).containsExactly(new IndexRequirement(
				"pinpop.user_place_card_sources_source_context_index",
				"pinpop.user_place_card_sources"));
	}
}
