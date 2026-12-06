package com.pinpop.placeresolution.bootstrap.database;

import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** V2 cache's V3+V5 inventory with versioned card ACL contributions. */
public final class SourceContextCacheSchemaRequirement implements AuthSchemaRequirement {

	private static final List<String> RELATIONS = List.of(
			"pinpop.provider_places",
			"pinpop.provider_place_snapshots",
			"pinpop.user_sources",
			"pinpop.user_place_cards",
			"pinpop.user_place_card_sources",
			"pinpop.saved_place_card_batch_requests",
			"pinpop.saved_place_card_batch_results",
			"pinpop.source_context_snapshots",
			"pinpop.source_place_contexts");

	private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();

	private static final List<ColumnPrivilege> COLUMN_PRIVILEGES = List.of(
			new ColumnPrivilege("pinpop.provider_places", "current_snapshot_id", "UPDATE"),
			new ColumnPrivilege("pinpop.provider_places", "updated_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"));

	private static final List<MigrationVersionedColumnPrivilege> VERSIONED_COLUMN_PRIVILEGES =
			List.of(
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

	@Override
	public List<String> requiredRelations() {
		return RELATIONS;
	}

	@Override
	public List<String> requiredMigrationVersions() {
		return List.of("3", "5");
	}

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		return TABLE_PRIVILEGES;
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		return COLUMN_PRIVILEGES;
	}

	@Override
	public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		return VERSIONED_COLUMN_PRIVILEGES;
	}

	@Override
	public List<IndexRequirement> requiredIndexes() {
		return List.of(new IndexRequirement(
				"pinpop.user_place_card_sources_source_context_index",
				"pinpop.user_place_card_sources"));
	}

	private static List<TablePrivilege> tablePrivileges() {
		List<TablePrivilege> privileges = new ArrayList<>();
		for (String relation : RELATIONS) {
			privileges.add(new TablePrivilege(relation, "SELECT"));
			privileges.add(new TablePrivilege(relation, "INSERT"));
		}
		return List.copyOf(privileges);
	}
}
