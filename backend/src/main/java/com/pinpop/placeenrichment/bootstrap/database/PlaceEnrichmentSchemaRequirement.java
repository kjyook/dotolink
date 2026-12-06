package com.pinpop.placeenrichment.bootstrap.database;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** V6/V10 relation, index and least-privilege inventory for the shared JDBC runtime. */
public final class PlaceEnrichmentSchemaRequirement {
	private static final String RESEARCH_CHECKPOINT =
			"pinpop.place_enrichment_research_requests";

	private static final List<String> RELATIONS = List.of(
			"pinpop.place_enrichment_jobs",
			"pinpop.place_enrichment_attempts",
			"pinpop.place_enrichment_outbox",
			"pinpop.place_enrichment_snapshots",
			"pinpop.place_enrichment_facts",
			"pinpop.place_enrichment_citations",
			"pinpop.place_enrichment_fact_sources",
			"pinpop.place_enrichment_summary_items",
			"pinpop.place_enrichment_summary_item_facts",
			"pinpop.place_enrichment_summary_item_citations",
			"pinpop.place_enrichment_research_requests");

	private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();

	private static final List<ColumnPrivilege> COLUMN_PRIVILEGES = List.of(
			new ColumnPrivilege("pinpop.place_enrichment_research_requests", "state", "UPDATE"),
			new ColumnPrivilege("pinpop.place_enrichment_research_requests", "request_id", "UPDATE"),
			new ColumnPrivilege("pinpop.place_enrichment_research_requests", "poll_count", "UPDATE"),
			new ColumnPrivilege("pinpop.place_enrichment_research_requests", "updated_at", "UPDATE"),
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
			new ColumnPrivilege("pinpop.place_enrichment_jobs", "updated_at", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_attempts", "status", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_attempts", "finished_at", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_attempts", "retry_not_before", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_attempts", "reason", "UPDATE"),
			new ColumnPrivilege("pinpop.place_enrichment_outbox", "status", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_outbox", "claim_token", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_outbox", "claim_until", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_outbox", "publish_attempt_count", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_outbox", "published_at", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.place_enrichment_outbox", "updated_at", "UPDATE"));

	private static final List<IndexRequirement> INDEXES = List.of(
			new IndexRequirement(
					"pinpop.place_enrichment_jobs_claim_index",
					"pinpop.place_enrichment_jobs"),
			new IndexRequirement(
					"pinpop.place_enrichment_attempts_job_status_index",
					"pinpop.place_enrichment_attempts"),
			new IndexRequirement(
					"pinpop.place_enrichment_outbox_claim_index",
					"pinpop.place_enrichment_outbox"));

	private final boolean researchCheckpointRequired;
	private final boolean mapFirstRequired;

	public PlaceEnrichmentSchemaRequirement() {
		this(true);
	}

	private PlaceEnrichmentSchemaRequirement(boolean researchCheckpointRequired) {
		this(researchCheckpointRequired, false);
	}
	private PlaceEnrichmentSchemaRequirement(boolean researchCheckpointRequired, boolean mapFirstRequired) {
		this.researchCheckpointRequired = researchCheckpointRequired;
		this.mapFirstRequired = mapFirstRequired;
	}

	public static PlaceEnrichmentSchemaRequirement mapFirst() { return new PlaceEnrichmentSchemaRequirement(true, true); }

	public static PlaceEnrichmentSchemaRequirement baselinePipeline() {
		return new PlaceEnrichmentSchemaRequirement(false);
	}

	public List<String> requiredRelations() {
		return this.researchCheckpointRequired
				? RELATIONS
				: RELATIONS.stream()
						.filter(relation -> !RESEARCH_CHECKPOINT.equals(relation))
						.toList();
	}

	public List<String> requiredMigrationVersions() {
		return this.mapFirstRequired ? List.of("6", "10", "18") : this.researchCheckpointRequired ? List.of("6", "10") : List.of("6");
	}

	public List<TablePrivilege> requiredTablePrivileges() {
		return this.researchCheckpointRequired
				? TABLE_PRIVILEGES
				: TABLE_PRIVILEGES.stream()
						.filter(privilege -> !RESEARCH_CHECKPOINT.equals(privilege.relation()))
						.toList();
	}

	public List<ColumnPrivilege> requiredColumnPrivileges() {
		if (this.mapFirstRequired) {
			List<ColumnPrivilege> result = new ArrayList<>(COLUMN_PRIVILEGES);
			result.add(new ColumnPrivilege("pinpop.place_enrichment_jobs", "provider_call_count", "UPDATE"));
			result.add(new ColumnPrivilege("pinpop.place_enrichment_jobs", "provider_call_observations", "UPDATE"));
			return List.copyOf(result);
		}
		return this.researchCheckpointRequired
				? COLUMN_PRIVILEGES
				: COLUMN_PRIVILEGES.stream()
						.filter(privilege -> !RESEARCH_CHECKPOINT.equals(privilege.relation()))
						.toList();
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
			relation = requireRelation(relation);
			privilege = requirePrivilege(
					privilege, "SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE",
					"REFERENCES", "TRIGGER", "MAINTAIN");
		}
	}

	public record ColumnPrivilege(String relation, String column, String privilege) {

		public ColumnPrivilege {
			relation = requireRelation(relation);
			column = Objects.requireNonNull(column, "column");
			if (!column.matches("[a-z][a-z0-9_]*")) {
				throw new IllegalArgumentException("column must be a canonical SQL identifier");
			}
			privilege = requirePrivilege(privilege, "UPDATE", "REFERENCES");
		}
	}

	public record IndexRequirement(String index, String relation) {

		public IndexRequirement {
			index = requireRelation(index);
			relation = requireRelation(relation);
		}
	}

	private static String requireRelation(String relation) {
		relation = Objects.requireNonNull(relation, "relation");
		if (!relation.matches("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*")) {
			throw new IllegalArgumentException("relation must be fully qualified");
		}
		return relation;
	}

	private static String requirePrivilege(String privilege, String... allowlist) {
		privilege = Objects.requireNonNull(privilege, "privilege").toUpperCase(Locale.ROOT);
		for (String allowed : allowlist) {
			if (allowed.equals(privilege)) {
				return privilege;
			}
		}
		throw new IllegalArgumentException("privilege is outside the readiness allowlist");
	}
}
