package com.pinpop.savedplacecard.bootstrap.database.mappreviewv2;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Exact effective V3/V5/V6 catalog authority with version-aware ACL compatibility. */
public final class SavedPlaceMapPreviewSchemaRequirement {

	private static final List<String> RELATIONS = List.of(
			"pinpop.user_place_cards",
			"pinpop.provider_places",
			"pinpop.provider_place_snapshots",
			"pinpop.user_place_card_sources",
			"pinpop.user_sources",
			"pinpop.source_context_snapshots",
			"pinpop.source_place_contexts",
			"pinpop.place_enrichment_jobs",
			"pinpop.place_enrichment_snapshots",
			"pinpop.place_enrichment_summary_items");

	private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();

	private static final List<ColumnPrivilege> COLUMN_PRIVILEGES = List.of(
			new ColumnPrivilege("pinpop.provider_places", "current_snapshot_id", "UPDATE"),
			new ColumnPrivilege("pinpop.provider_places", "updated_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
			new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"),
			new ColumnPrivilege("pinpop.place_enrichment_jobs", "status", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "next_attempt_at", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "attempt_count", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "processing_fence", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "processing_token", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "processing_until", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "terminal_reason", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "terminal_at", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_jobs", "updated_at", "UPDATE"));

	private static final List<MigrationVersionedColumnPrivilege>
			VERSIONED_COLUMN_PRIVILEGES = List.of(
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
							"pinpop.place_enrichment_jobs", "provider_call_count", "UPDATE"), "18"),
					new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
							"pinpop.place_enrichment_jobs", "provider_call_observations", "UPDATE"), "18"));

	private static final List<IndexRequirement> INDEXES = List.of(
			new IndexRequirement(
					"pinpop.user_place_cards_owner_active_cursor_idx",
					"pinpop.user_place_cards"),
			new IndexRequirement(
					"pinpop.user_place_card_sources_card_recent_idx",
					"pinpop.user_place_card_sources"),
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
					"pinpop.place_enrichment_summary_items"));

	public List<String> requiredRelations() {
		return RELATIONS;
	}

	public List<String> requiredMigrationVersions() {
		return List.of("3", "4", "5", "6");
	}

	public List<TablePrivilege> requiredTablePrivileges() {
		return TABLE_PRIVILEGES;
	}

	public List<ColumnPrivilege> requiredColumnPrivileges() {
		return COLUMN_PRIVILEGES;
	}

	public List<MigrationVersionedColumnPrivilege>
			requiredMigrationVersionedColumnPrivileges() {
		return VERSIONED_COLUMN_PRIVILEGES;
	}

	public List<IndexRequirement> requiredIndexes() {
		return INDEXES;
	}

	private static List<TablePrivilege> tablePrivileges() {
		List<TablePrivilege> privileges = new ArrayList<>();
		for (String relation : RELATIONS) {
			privileges.add(new TablePrivilege(relation, "SELECT"));
			privileges.add(new TablePrivilege(relation, "INSERT"));
		}
		return List.copyOf(privileges);
	}

	public record TablePrivilege(String relation, String privilege) {
		public TablePrivilege {
			Objects.requireNonNull(relation, "relation");
			Objects.requireNonNull(privilege, "privilege");
		}
	}

	public record ColumnPrivilege(String relation, String column, String privilege) {
		public ColumnPrivilege {
			Objects.requireNonNull(relation, "relation");
			Objects.requireNonNull(column, "column");
			Objects.requireNonNull(privilege, "privilege");
		}
	}

	public record MigrationVersionedColumnPrivilege(
			ColumnPrivilege columnPrivilege,
			String activationMigrationVersion) {
		public MigrationVersionedColumnPrivilege {
			Objects.requireNonNull(columnPrivilege, "columnPrivilege");
			Objects.requireNonNull(
					activationMigrationVersion, "activationMigrationVersion");
			if (!activationMigrationVersion.matches("[1-9][0-9]*")) {
				throw new IllegalArgumentException(
						"activation migration version must be a positive integer");
			}
		}
	}

	public record IndexRequirement(String index, String relation) {
		public IndexRequirement {
			Objects.requireNonNull(index, "index");
			Objects.requireNonNull(relation, "relation");
		}
	}
}
