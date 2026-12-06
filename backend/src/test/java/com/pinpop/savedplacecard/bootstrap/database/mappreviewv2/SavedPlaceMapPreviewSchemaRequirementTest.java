package com.pinpop.savedplacecard.bootstrap.database.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class SavedPlaceMapPreviewSchemaRequirementTest {

	private static final String FIXTURE =
			"/saved-place-map-preview/schema-requirement-inventory.txt";

	private final SavedPlaceMapPreviewSchemaRequirement requirement =
			new SavedPlaceMapPreviewSchemaRequirement();

	@Test
	void matchesTheIndependentExactMapOnlyInventoryInBothDirections() {
		assertExact("migration", this.requirement.requiredMigrationVersions());
		assertExact("relation", this.requirement.requiredRelations());
		assertExact("table", this.requirement.requiredTablePrivileges().stream()
				.map(value -> value.relation() + "|" + value.privilege()).toList());
		assertExact("column", this.requirement.requiredColumnPrivileges().stream()
				.map(value -> value.relation() + "|" + value.column() + "|"
						+ value.privilege()).toList());
		assertExact("versioned-column",
				this.requirement.requiredMigrationVersionedColumnPrivileges().stream()
						.map(value -> value.columnPrivilege().relation() + "|"
								+ value.columnPrivilege().column() + "|"
								+ value.columnPrivilege().privilege() + "|"
								+ value.activationMigrationVersion()).toList());
		assertExact("index", this.requirement.requiredIndexes().stream()
				.map(value -> value.index() + "|" + value.relation()).toList());

		assertThat(this.requirement.requiredRelations()).hasSize(10);
		assertThat(this.requirement.requiredTablePrivileges()).hasSize(20);
		assertThat(this.requirement.requiredColumnPrivileges()).hasSize(14);
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges()).hasSize(6);
		assertThat(this.requirement.requiredIndexes()).hasSize(6);
	}

	@Test
	void effectiveDmlAclIsInertReadinessCompatibilityOnly() {
		assertThat(this.requirement.requiredRelations()).allSatisfy(relation ->
				assertThat(this.requirement.requiredTablePrivileges())
						.filteredOn(value -> value.relation().equals(relation))
						.extracting(value -> value.privilege())
						.containsExactly("SELECT", "INSERT"));
		assertThat(this.requirement.requiredTablePrivileges())
				.noneMatch(value -> "UPDATE".equals(value.privilege()));
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges())
				.allSatisfy(value -> {
					assertThat(value.activationMigrationVersion()).isIn("9", "15", "18");
					assertThat(value.columnPrivilege().relation())
							.isEqualTo("18".equals(value.activationMigrationVersion())
									? "pinpop.place_enrichment_jobs" : "pinpop.user_place_cards");
					assertThat(value.columnPrivilege().privilege()).isEqualTo("UPDATE");
				});
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges())
				.filteredOn(value -> "15".equals(value.activationMigrationVersion()))
				.singleElement()
				.satisfies(value -> assertThat(value.columnPrivilege().column())
						.isEqualTo("selected_source_information_source_id"));
		assertThat(this.requirement.requiredMigrationVersionedColumnPrivileges())
				.filteredOn(value -> "18".equals(value.activationMigrationVersion()))
				.extracting(value -> value.columnPrivilege().column())
				.containsExactly("provider_call_count", "provider_call_observations");
	}

	private static void assertExact(String kind, List<String> actual) {
		List<String> expected = fixture(kind);
		assertThat(expected).doesNotHaveDuplicates();
		assertThat(actual).doesNotHaveDuplicates()
				.containsExactlyInAnyOrderElementsOf(expected);
	}

	private static List<String> fixture(String kind) {
		try (var input = SavedPlaceMapPreviewSchemaRequirementTest.class
				.getResourceAsStream(FIXTURE)) {
			if (input == null) {
				throw new IllegalStateException("missing inventory fixture");
			}
			String prefix = kind + "|";
			List<String> values = new ArrayList<>(new String(input.readAllBytes(), StandardCharsets.UTF_8).lines()
					.filter(line -> line.startsWith(prefix))
					.map(line -> line.substring(prefix.length())).toList());
			if ("versioned-column".equals(kind)) {
				values.add("pinpop.user_place_cards|selected_source_information_source_id|UPDATE|15");
				values.add("pinpop.place_enrichment_jobs|provider_call_count|UPDATE|18");
				values.add("pinpop.place_enrichment_jobs|provider_call_observations|UPDATE|18");
			}
			return List.copyOf(values);
		}
		catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
	}
}
