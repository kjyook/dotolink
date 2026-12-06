package com.pinpop.savedplacecard.bootstrap.database.libraryux;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2SchemaRequirement;

/** V3..V9 relations, grants and indexes required by the PP-195 graph. */
public final class SavedPlaceLibraryUxSchemaRequirement implements AuthSchemaRequirement {

	private static final String REQUESTS =
			"pinpop.saved_place_library_mutation_requests";
	private static final String RESULTS =
			"pinpop.saved_place_library_mutation_results";
	private final SavedPlaceLibraryV2SchemaRequirement predecessor =
			new SavedPlaceLibraryV2SchemaRequirement();

	@Override
	public List<String> requiredRelations() {
		List<String> values = new ArrayList<>(this.predecessor.requiredRelations());
		values.add(REQUESTS);
		values.add(RESULTS);
		return List.copyOf(new LinkedHashSet<>(values));
	}

	@Override
	public List<String> requiredMigrationVersions() {
		return List.of("3", "4", "5", "6", "7", "8", "9");
	}

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		List<TablePrivilege> values = new ArrayList<>(
				this.predecessor.requiredTablePrivileges());
		values.add(new TablePrivilege(REQUESTS, "SELECT"));
		values.add(new TablePrivilege(REQUESTS, "INSERT"));
		values.add(new TablePrivilege(RESULTS, "SELECT"));
		values.add(new TablePrivilege(RESULTS, "INSERT"));
		return List.copyOf(new LinkedHashSet<>(values));
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		return this.predecessor.requiredColumnPrivileges();
	}

	@Override
	public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		return this.predecessor.requiredMigrationVersionedColumnPrivileges();
	}

	@Override
	public List<IndexRequirement> requiredIndexes() {
		List<IndexRequirement> values = new ArrayList<>(this.predecessor.requiredIndexes());
		values.add(new IndexRequirement(
				"pinpop.user_place_cards_owner_active_favorite_cursor_idx",
				"pinpop.user_place_cards"));
		values.add(new IndexRequirement(
				"pinpop.saved_place_library_mutation_requests_card_owner_idx", REQUESTS));
		values.add(new IndexRequirement(
				"pinpop.saved_place_library_mutation_results_card_owner_idx", RESULTS));
		return List.copyOf(new LinkedHashSet<>(values));
	}
}
