package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.IndexRequirement;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.MigrationVersionedColumnPrivilege;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.TablePrivilege;
import com.pinpop.savedplacecard.bootstrap.database.SavedPlaceCardQuerySchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitSchemaRequirement;

import org.junit.jupiter.api.Test;

class SavedPlaceLibraryV2SchemaRequirementTest {

	private static final String INVENTORY_FIXTURE =
			"/saved-place-library-query-v2/database/schema-requirement-inventory.txt";

	private final SavedPlaceLibraryV2SchemaRequirement requirement =
			new SavedPlaceLibraryV2SchemaRequirement();

	@Test
	void exactInventoriesMatchAnIndependentFixtureInBothDirections() {
		assertExactInventory("migration", this.requirement.requiredMigrationVersions());
		assertExactInventory("relation", this.requirement.requiredRelations());
		assertExactInventory("table", this.requirement.requiredTablePrivileges().stream()
				.map(privilege -> privilege.relation() + "|" + privilege.privilege())
				.toList());
		assertExactInventory("column", this.requirement.requiredColumnPrivileges().stream()
				.map(privilege -> privilege.relation() + "|" + privilege.column() + "|"
						+ privilege.privilege())
				.toList());
		assertExactInventory("index", this.requirement.requiredIndexes().stream()
				.map(index -> index.index() + "|" + index.relation())
				.toList());
		assertExactInventory("v6-read",
				SavedPlaceLibraryV2SchemaRequirement.v6ReadPrivileges().stream()
						.map(privilege -> privilege.relation() + "|"
								+ privilege.privilege())
						.toList());

		assertThat(this.requirement.requiredRelations()).hasSize(18);
		assertThat(this.requirement.requiredTablePrivileges()).hasSize(34);
		assertThat(this.requirement.requiredColumnPrivileges()).hasSize(18);
		assertThat(this.requirement.requiredIndexes()).hasSize(18);
	}

	@Test
	void sharesTheV18JobAclInventoryWithoutChangingTheLegacyLibraryRequirements() {
		assertThat(this.requirement.requiredMigrationVersions())
				.containsExactly("3", "4", "5", "6", "7", "8");
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges())
				.filteredOn(value -> "18".equals(value.activationMigrationVersion()))
				.containsExactly(
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.place_enrichment_jobs", "provider_call_count", "UPDATE"), "18"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.place_enrichment_jobs", "provider_call_observations", "UPDATE"), "18"));
	}

	@Test
	void contributesExactV3ThroughV8Inventory() {
		assertThat(this.requirement.requiredMigrationVersions())
				.containsExactly("3", "4", "5", "6", "7", "8");
		assertThat(this.requirement.requiredRelations()).hasSize(18)
				.contains(
						"pinpop.source_context_snapshots",
						"pinpop.source_place_contexts",
						"pinpop.place_enrichment_jobs",
						"pinpop.place_enrichment_snapshots",
						"pinpop.place_enrichment_summary_items",
						"pinpop.source_context_search_terms",
						"pinpop.place_enrichment_summary_search_terms");

		assertThat(this.requirement.requiredTablePrivileges()).contains(
				new TablePrivilege("pinpop.source_context_search_terms", "SELECT"),
				new TablePrivilege(
						"pinpop.place_enrichment_summary_search_terms", "SELECT"));
		assertThat(this.requirement.requiredTablePrivileges())
				.noneMatch(privilege -> privilege.relation().endsWith("search_terms")
						&& !"SELECT".equals(privilege.privilege()));
	}

	@Test
	void declaresOnlyTheThreeDirectV6ReadDependenciesWithoutEnrichmentTypes() {
		assertThat(SavedPlaceLibraryV2SchemaRequirement.v6ReadPrivileges())
				.containsExactly(
						new TablePrivilege("pinpop.place_enrichment_jobs", "SELECT"),
						new TablePrivilege("pinpop.place_enrichment_snapshots", "SELECT"),
						new TablePrivilege(
								"pinpop.place_enrichment_summary_items", "SELECT"));
	}

	@Test
	void preservesPermittedQueryAndVisitGrantsAndIndexes() {
		SavedPlaceCardQuerySchemaRequirement query =
				new SavedPlaceCardQuerySchemaRequirement();
		SavedPlaceVisitSchemaRequirement visit =
				new SavedPlaceVisitSchemaRequirement();

		assertThat(this.requirement.requiredColumnPrivileges())
				.containsAll(query.requiredColumnPrivileges())
				.containsAll(visit.requiredColumnPrivileges())
				.contains(new ColumnPrivilege(
						"pinpop.user_place_visit_plans", "status", "UPDATE"));
		assertThat(this.requirement.requiredIndexes())
				.containsAll(query.requiredIndexes())
				.containsAll(visit.requiredIndexes())
				.contains(
						new IndexRequirement(
								"pinpop.user_place_card_sources_source_context_index",
								"pinpop.user_place_card_sources"),
						new IndexRequirement(
								"pinpop.place_enrichment_jobs_identity_unique",
								"pinpop.place_enrichment_jobs"),
						new IndexRequirement(
								"pinpop.place_enrichment_snapshots_job_unique",
								"pinpop.place_enrichment_snapshots"),
						new IndexRequirement(
								"pinpop.place_enrichment_summary_items_snapshot_ordinal_unique",
								"pinpop.place_enrichment_summary_items"),
						new IndexRequirement(
								"pinpop.source_context_search_terms_normalized_trgm_idx",
								"pinpop.source_context_search_terms"),
						new IndexRequirement(
								"pinpop.place_enrichment_summary_search_terms_normalized_trgm_idx",
								"pinpop.place_enrichment_summary_search_terms"),
						new IndexRequirement(
								"pinpop.provider_place_snapshots_library_place_name_trgm_idx",
								"pinpop.provider_place_snapshots"));

		List<String> indexNames = this.requirement.requiredIndexes().stream()
				.map(IndexRequirement::index).toList();
		assertThat(indexNames).doesNotHaveDuplicates();
	}

	private static void assertExactInventory(String kind, List<String> actual) {
		List<String> expected = fixtureEntries(kind);
		assertThat(expected).as("independent %s fixture", kind).doesNotHaveDuplicates();
		assertThat(actual).as("actual %s inventory", kind)
				.doesNotHaveDuplicates()
				.containsExactlyInAnyOrderElementsOf(expected);
	}

	private static List<String> fixtureEntries(String kind) {
		try (var input = SavedPlaceLibraryV2SchemaRequirementTest.class
				.getResourceAsStream(INVENTORY_FIXTURE)) {
			if (input == null) {
				throw new IllegalStateException("missing inventory fixture");
			}
			String prefix = kind + "|";
			return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines()
					.filter(line -> line.startsWith(prefix))
					.map(line -> line.substring(prefix.length()))
					.toList();
		}
		catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
	}

}
