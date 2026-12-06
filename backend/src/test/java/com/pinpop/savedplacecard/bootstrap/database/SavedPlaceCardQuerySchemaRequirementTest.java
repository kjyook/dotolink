package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.IndexRequirement;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.MigrationVersionedColumnPrivilege;
import org.junit.jupiter.api.Test;

class SavedPlaceCardQuerySchemaRequirementTest {

	private final SavedPlaceCardQuerySchemaRequirement requirement =
			new SavedPlaceCardQuerySchemaRequirement();

	@Test
	void detailV2RequiresItsExactV5V6EffectiveAclInventory() {
		SavedPlaceCardQuerySchemaRequirement.DetailV2 detailV2 =
				new SavedPlaceCardQuerySchemaRequirement.DetailV2();

		assertThat(detailV2.requiredMigrationVersions()).containsExactly("5", "6");
		assertThat(detailV2.requiredRelations()).hasSize(10)
				.contains("pinpop.source_context_snapshots",
						"pinpop.source_place_contexts",
						"pinpop.place_enrichment_jobs",
						"pinpop.place_enrichment_summary_item_citations");
		assertThat(detailV2.requiredTablePrivileges()).hasSize(20);
		assertThat(detailV2.requiredRelations()).allSatisfy(relation ->
				assertThat(detailV2.requiredTablePrivileges())
						.filteredOn(privilege -> privilege.relation().equals(relation))
						.extracting(privilege -> privilege.privilege())
						.containsExactly("SELECT", "INSERT"));
		assertThat(detailV2.requiredColumnPrivileges()).containsExactly(
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "status", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "next_attempt_at", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "attempt_count", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_fence", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_token", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_until", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "terminal_reason", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "terminal_at", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "updated_at", "UPDATE"));
	}

	@Test
	void detailV2DeclaresOnlyTheTwoV18SharedJobGrantsWithoutRequiringTheUpgrade() {
		var detailV2 = new SavedPlaceCardQuerySchemaRequirement.DetailV2();
		assertThat(detailV2.requiredMigrationVersions()).containsExactly("5", "6");
		assertThat(detailV2.requiredMigrationVersionedColumnPrivileges()).containsExactly(
				new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
						"pinpop.place_enrichment_jobs", "provider_call_count", "UPDATE"), "18"),
				new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
						"pinpop.place_enrichment_jobs", "provider_call_observations", "UPDATE"), "18"));
	}

	@Test
	void addsV4AndOnlyTheTwoApprovedQueryIndexes() {
		assertThat(this.requirement.requiredMigrationVersions()).containsExactly("3", "4");
		assertThat(this.requirement.requiredIndexes()).containsExactly(
				new IndexRequirement(
						"pinpop.user_place_cards_owner_active_cursor_idx",
						"pinpop.user_place_cards"),
				new IndexRequirement(
						"pinpop.user_place_card_sources_card_recent_idx",
						"pinpop.user_place_card_sources"));
	}

	@Test
	void preservesTheV3RelationAndPrivilegeInventoryExactly() {
		SavedPlaceCardSchemaRequirement persistence = new SavedPlaceCardSchemaRequirement();

		assertThat(this.requirement.requiredRelations())
			.containsExactlyElementsOf(persistence.requiredRelations());
		assertThat(this.requirement.requiredTablePrivileges())
			.containsExactlyElementsOf(persistence.requiredTablePrivileges());
		assertThat(this.requirement.requiredColumnPrivileges())
			.containsExactlyElementsOf(persistence.requiredColumnPrivileges());
	}

}
