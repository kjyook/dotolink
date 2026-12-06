package com.pinpop.savedplacecard.bootstrap.database;

import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Query-only V3/V4 readiness layered on the existing saved-place grant inventory. */
public final class SavedPlaceCardQuerySchemaRequirement implements AuthSchemaRequirement {

	private static final List<IndexRequirement> INDEXES = List.of(
			new IndexRequirement(
					"pinpop.user_place_cards_owner_active_cursor_idx",
					"pinpop.user_place_cards"),
			new IndexRequirement(
					"pinpop.user_place_card_sources_card_recent_idx",
					"pinpop.user_place_card_sources"));

	private final SavedPlaceCardSchemaRequirement persistence =
			new SavedPlaceCardSchemaRequirement();

	@Override
	public List<String> requiredRelations() {
		return this.persistence.requiredRelations();
	}

	@Override
	public List<String> requiredMigrationVersions() {
		return List.of("3", "4");
	}

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		return this.persistence.requiredTablePrivileges();
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		return this.persistence.requiredColumnPrivileges();
	}

	@Override
	public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		return this.persistence.requiredMigrationVersionedColumnPrivileges();
	}

	@Override
	public List<IndexRequirement> requiredIndexes() {
		return INDEXES;
	}

	/** Additive V5/V6 effective ACL readiness used only by the default-off detail v2 graph. */
	public static final class DetailV2 implements AuthSchemaRequirement {

		private static final List<String> RELATIONS = List.of(
				"pinpop.source_context_snapshots",
				"pinpop.source_place_contexts",
				"pinpop.place_enrichment_jobs",
				"pinpop.place_enrichment_snapshots",
				"pinpop.place_enrichment_facts",
				"pinpop.place_enrichment_citations",
				"pinpop.place_enrichment_fact_sources",
				"pinpop.place_enrichment_summary_items",
				"pinpop.place_enrichment_summary_item_facts",
				"pinpop.place_enrichment_summary_item_citations");
		private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();
		private static final List<ColumnPrivilege> COLUMN_PRIVILEGES = List.of(
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "status", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "next_attempt_at", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "attempt_count", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_fence", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_token", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "processing_until", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "terminal_reason", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "terminal_at", "UPDATE"),
				new ColumnPrivilege("pinpop.place_enrichment_jobs", "updated_at", "UPDATE"));
		// Shared-role compatibility only: activate the new job grants after V18 succeeds.
		private static final List<MigrationVersionedColumnPrivilege> VERSIONED_COLUMN_PRIVILEGES = List.of(
				new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
						"pinpop.place_enrichment_jobs", "provider_call_count", "UPDATE"), "18"),
				new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
						"pinpop.place_enrichment_jobs", "provider_call_observations", "UPDATE"), "18"));

		private static List<TablePrivilege> tablePrivileges() {
			List<TablePrivilege> privileges = new ArrayList<>();
			RELATIONS.forEach(relation -> {
				privileges.add(new TablePrivilege(relation, "SELECT"));
				privileges.add(new TablePrivilege(relation, "INSERT"));
			});
			return List.copyOf(privileges);
		}

		@Override
		public List<String> requiredRelations() {
			return RELATIONS;
		}

		@Override
		public List<String> requiredMigrationVersions() {
			return List.of("5", "6");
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
			return List.of(
					new IndexRequirement(
							"pinpop.user_place_card_sources_source_context_index",
							"pinpop.user_place_card_sources"),
					new IndexRequirement(
							"pinpop.place_enrichment_jobs_identity_unique",
							"pinpop.place_enrichment_jobs"));
		}
	}

}
