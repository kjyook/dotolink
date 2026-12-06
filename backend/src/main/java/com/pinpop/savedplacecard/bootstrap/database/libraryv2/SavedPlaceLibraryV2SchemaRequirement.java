package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.SavedPlaceCardQuerySchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitSchemaRequirement;

/** Exact V3 through V8 inventory required by the library-v2 read graph. */
public final class SavedPlaceLibraryV2SchemaRequirement implements AuthSchemaRequirement {

	private static final List<String> V5_RELATIONS = List.of(
			"pinpop.source_context_snapshots",
			"pinpop.source_place_contexts");

	private static final List<String> V6_READ_RELATIONS = List.of(
			"pinpop.place_enrichment_jobs",
			"pinpop.place_enrichment_snapshots",
			"pinpop.place_enrichment_summary_items");

	private static final List<String> V8_RELATIONS = List.of(
			"pinpop.source_context_search_terms",
			"pinpop.place_enrichment_summary_search_terms");

	private static final SavedPlaceCardQuerySchemaRequirement QUERY =
			new SavedPlaceCardQuerySchemaRequirement();

	private static final SavedPlaceVisitSchemaRequirement VISIT =
			new SavedPlaceVisitSchemaRequirement();

	/*
	 * Library reads these V6 relations but does not update them. The shared runtime role already
	 * has these column grants for PP-173, and postgresqlAuth compares the complete effective ACL
	 * for every contributed relation. Declare the existing ACL without creating write authority.
	 */
	private static final List<ColumnPrivilege> V6_EFFECTIVE_COLUMN_PRIVILEGES = List.of(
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

	private static final List<String> RELATIONS = relations();

	private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();

	private static final List<ColumnPrivilege> COLUMN_PRIVILEGES =
			distinct(QUERY.requiredColumnPrivileges(), VISIT.requiredColumnPrivileges(),
					V6_EFFECTIVE_COLUMN_PRIVILEGES);

	private static final List<MigrationVersionedColumnPrivilege> VERSIONED_COLUMN_PRIVILEGES =
			distinct(QUERY.requiredMigrationVersionedColumnPrivileges(),
					VISIT.requiredMigrationVersionedColumnPrivileges(),
					new SavedPlaceCardQuerySchemaRequirement.DetailV2()
							.requiredMigrationVersionedColumnPrivileges());

	private static final List<IndexRequirement> INDEXES = indexes();

	@Override
	public List<String> requiredRelations() {
		return RELATIONS;
	}

	@Override
	public List<String> requiredMigrationVersions() {
		return List.of("3", "4", "5", "6", "7", "8");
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
		return INDEXES;
	}

	/** PP-191's V6 dependency is a feature-local three-relation, read-only subset. */
	static List<TablePrivilege> v6ReadPrivileges() {
		return V6_READ_RELATIONS.stream()
				.map(relation -> new TablePrivilege(relation, "SELECT"))
				.toList();
	}

	private static List<String> relations() {
		List<String> relations = new ArrayList<>(QUERY.requiredRelations());
		relations.addAll(V5_RELATIONS);
		relations.addAll(V6_READ_RELATIONS);
		relations.addAll(VISIT.requiredRelations());
		relations.addAll(V8_RELATIONS);
		return List.copyOf(new LinkedHashSet<>(relations));
	}

	private static List<TablePrivilege> tablePrivileges() {
		List<TablePrivilege> privileges = new ArrayList<>(QUERY.requiredTablePrivileges());
		addReadWrite(privileges, V5_RELATIONS);
		/*
		 * The library itself only reads the three V6 relations. The shared role already has
		 * INSERT on them for PP-173, however, and postgresqlAuth compares the complete effective
		 * privilege set for every contributed relation. Preserve that pre-existing grant here;
		 * v6ReadPrivileges() remains the independently declared library dependency.
		 */
		addReadWrite(privileges, V6_READ_RELATIONS);
		privileges.addAll(VISIT.requiredTablePrivileges());
		for (String relation : V8_RELATIONS) {
			privileges.add(new TablePrivilege(relation, "SELECT"));
		}
		return List.copyOf(new LinkedHashSet<>(privileges));
	}

	private static void addReadWrite(List<TablePrivilege> privileges, List<String> relations) {
		for (String relation : relations) {
			privileges.add(new TablePrivilege(relation, "SELECT"));
			privileges.add(new TablePrivilege(relation, "INSERT"));
		}
	}

	private static List<IndexRequirement> indexes() {
		List<IndexRequirement> indexes = new ArrayList<>(QUERY.requiredIndexes());
		indexes.add(new IndexRequirement(
				"pinpop.user_place_card_sources_source_context_index",
				"pinpop.user_place_card_sources"));
		indexes.add(new IndexRequirement(
				"pinpop.place_enrichment_jobs_identity_unique",
				"pinpop.place_enrichment_jobs"));
		indexes.add(new IndexRequirement(
				"pinpop.place_enrichment_snapshots_job_unique",
				"pinpop.place_enrichment_snapshots"));
		indexes.add(new IndexRequirement(
				"pinpop.place_enrichment_summary_items_snapshot_ordinal_unique",
				"pinpop.place_enrichment_summary_items"));
		indexes.addAll(VISIT.requiredIndexes());
		indexes.add(new IndexRequirement(
				"pinpop.source_context_search_terms_normalized_trgm_idx",
				"pinpop.source_context_search_terms"));
		indexes.add(new IndexRequirement(
				"pinpop.place_enrichment_summary_search_terms_normalized_trgm_idx",
				"pinpop.place_enrichment_summary_search_terms"));
		indexes.add(new IndexRequirement(
				"pinpop.provider_place_snapshots_library_place_name_trgm_idx",
				"pinpop.provider_place_snapshots"));
		return List.copyOf(new LinkedHashSet<>(indexes));
	}

	@SafeVarargs
	private static <T> List<T> distinct(List<T>... values) {
		LinkedHashSet<T> result = new LinkedHashSet<>();
		for (List<T> value : values) {
			result.addAll(value);
		}
		return List.copyOf(result);
	}

}
