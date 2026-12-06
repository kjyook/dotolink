package com.pinpop.placeenrichment.bootstrap.database;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact V6 column/default and named-constraint inventory for W5 readiness composition. */
public final class PlaceEnrichmentCatalogReadiness {
	private static final String RESEARCH_CHECKPOINT =
			"place_enrichment_research_requests";

	private static final Map<String, List<String>> COLUMNS = columns();

	private static final Set<String> CONSTRAINTS = constraintSignatures(Set.of(
			"place_enrichment_research_requests_pk",
			"place_enrichment_research_requests_job_fk",
			"place_enrichment_research_requests_shape_check",
			"place_enrichment_research_requests_policy_check",
			"place_enrichment_research_requests_time_check",
			"place_enrichment_jobs_pk",
			"place_enrichment_jobs_identity_unique",
			"place_enrichment_jobs_id_place_version_unique",
			"place_enrichment_jobs_provider_place_fk",
			"place_enrichment_jobs_version_check",
			"place_enrichment_jobs_status_check",
			"place_enrichment_jobs_attempt_count_check",
			"place_enrichment_jobs_fence_check",
			"place_enrichment_jobs_state_shape_check",
			"place_enrichment_jobs_timestamp_check",
			"place_enrichment_attempts_pk",
			"place_enrichment_attempts_job_attempt_unique",
			"place_enrichment_attempts_job_fence_unique",
			"place_enrichment_attempts_job_fk",
			"place_enrichment_attempts_number_check",
			"place_enrichment_attempts_status_check",
			"place_enrichment_attempts_reason_check",
			"place_enrichment_attempts_state_shape_check",
			"place_enrichment_attempts_timestamp_check",
			"place_enrichment_outbox_pk",
			"place_enrichment_outbox_job_event_unique",
			"place_enrichment_outbox_job_fk",
			"place_enrichment_outbox_event_check",
			"place_enrichment_outbox_status_check",
			"place_enrichment_outbox_counter_check",
			"place_enrichment_outbox_state_shape_check",
			"place_enrichment_outbox_timestamp_check",
			"place_enrichment_snapshots_pk",
			"place_enrichment_snapshots_job_unique",
			"place_enrichment_snapshots_job_place_version_fk",
			"place_enrichment_snapshots_status_check",
			"place_enrichment_snapshots_stage_status_check",
			"place_enrichment_snapshots_version_check",
			"place_enrichment_snapshots_partial_shape_check",
			"place_enrichment_snapshots_timestamp_check",
			"place_enrichment_facts_pk",
			"place_enrichment_facts_snapshot_id_unique",
			"place_enrichment_facts_snapshot_type_ordinal_unique",
			"place_enrichment_facts_snapshot_digest_unique",
			"place_enrichment_facts_snapshot_fk",
			"place_enrichment_facts_type_check",
			"place_enrichment_facts_ordinal_check",
			"place_enrichment_facts_value_check",
			"place_enrichment_facts_digest_check",
			"place_enrichment_citations_pk",
			"place_enrichment_citations_snapshot_id_unique",
			"place_enrichment_citations_snapshot_ordinal_unique",
			"place_enrichment_citations_snapshot_digest_unique",
			"place_enrichment_citations_snapshot_fk",
			"place_enrichment_citations_kind_method_check",
			"place_enrichment_citations_ordinal_check",
			"place_enrichment_citations_url_title_check",
			"place_enrichment_citations_digest_check",
			"place_enrichment_citations_timestamp_check",
			"place_enrichment_fact_sources_pk",
			"place_enrichment_fact_sources_fact_ordinal_unique",
			"place_enrichment_fact_sources_fact_fk",
			"place_enrichment_fact_sources_citation_fk",
			"place_enrichment_fact_sources_ordinal_check",
			"place_enrichment_summary_items_pk",
			"place_enrichment_summary_items_snapshot_id_unique",
			"place_enrichment_summary_items_snapshot_ordinal_unique",
			"place_enrichment_summary_items_snapshot_fk",
			"place_enrichment_summary_items_topic_template_check",
			"place_enrichment_summary_items_ordinal_check",
			"place_enrichment_summary_items_text_check",
			"place_enrichment_summary_items_keywords_check",
			"place_enrichment_summary_item_facts_pk",
			"place_enrichment_summary_item_facts_ordinal_unique",
			"place_enrichment_summary_item_facts_summary_fk",
			"place_enrichment_summary_item_facts_fact_fk",
			"place_enrichment_summary_item_facts_ordinal_check",
			"place_enrichment_summary_item_citations_pk",
			"place_enrichment_summary_item_citations_ordinal_unique",
			"place_enrichment_summary_item_citations_summary_fk",
			"place_enrichment_summary_item_citations_citation_fk",
			"place_enrichment_summary_item_citations_ordinal_check"));

	private final JdbcClient jdbc;

	private final Map<String, List<String>> expectedColumns;

	private final Set<String> expectedConstraints;

	public PlaceEnrichmentCatalogReadiness(JdbcClient jdbc) {
		this(jdbc, true);
	}

	private PlaceEnrichmentCatalogReadiness(JdbcClient jdbc,
			boolean researchCheckpointRequired) {
		this(jdbc, researchCheckpointRequired, false);
	}
	private PlaceEnrichmentCatalogReadiness(JdbcClient jdbc, boolean researchCheckpointRequired, boolean mapFirst) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		Map<String, List<String>> columns = mapFirst ? mapFirstColumns() : COLUMNS;
        boolean description = mapFirst && hasDescriptionColumn(jdbc);
        if (description) {
            columns = new LinkedHashMap<>(columns);
            var jobs = new java.util.ArrayList<>(columns.get("place_enrichment_jobs"));
            jobs.add("description_policy_version:text:YES:");
            columns.put("place_enrichment_jobs", List.copyOf(jobs));
        }
		this.expectedColumns = researchCheckpointRequired
				? columns
				: columns.entrySet().stream()
						.filter(entry -> !RESEARCH_CHECKPOINT.equals(entry.getKey()))
						.collect(java.util.stream.Collectors.toUnmodifiableMap(
								Map.Entry::getKey, Map.Entry::getValue));
		Set<String> constraints = new LinkedHashSet<>(CONSTRAINTS);
		if (mapFirst) constraints.addAll(constraintSignatures(Set.of("place_enrichment_jobs_provider_calls_check",
				"place_enrichment_snapshots_id_version_unique", "place_enrichment_snapshots_map_first_metadata_check",
				"place_enrichment_facts_profile_fk", "place_enrichment_citations_profile_fk", "place_enrichment_summary_items_profile_fk")));
        if (description) constraints.addAll(constraintSignatures(Set.of("place_enrichment_jobs_description_policy_check")));
		this.expectedConstraints = researchCheckpointRequired
				? Set.copyOf(constraints)
				: constraints.stream()
						.filter(signature -> !signature.startsWith(RESEARCH_CHECKPOINT + "_"))
						.collect(java.util.stream.Collectors.toUnmodifiableSet());
	}

	public static PlaceEnrichmentCatalogReadiness mapFirst(JdbcClient jdbc) { return new PlaceEnrichmentCatalogReadiness(jdbc, true, true); }
	public static boolean hasMapFirstColumns(JdbcClient jdbc) {
		return Boolean.TRUE.equals(jdbc.sql("select exists(select 1 from information_schema.columns where table_schema = 'pinpop' and table_name = 'place_enrichment_jobs' and column_name = 'provider_call_count')").query(Boolean.class).single());
	}
    public static boolean hasDescriptionColumn(JdbcClient jdbc) {
        return Boolean.TRUE.equals(jdbc.sql("select exists(select 1 from information_schema.columns where table_schema = 'pinpop' and table_name = 'place_enrichment_jobs' and column_name = 'description_policy_version')").query(Boolean.class).single());
    }
	private static Map<String, List<String>> mapFirstColumns() {
		Map<String, List<String>> result = new LinkedHashMap<>(COLUMNS);
		Map<String, List<String>> added = Map.of(
				"place_enrichment_jobs", List.of("provider_call_count:int2:NO:0", "provider_call_observations:jsonb:NO:'[]'::jsonb"),
				"place_enrichment_snapshots", List.of("map_first_metadata:jsonb:NO:'{}'::jsonb"),
				"place_enrichment_facts", List.of("enrichment_version:int2:NO:1"),
				"place_enrichment_citations", List.of("enrichment_version:int2:NO:1"),
				"place_enrichment_summary_items", List.of("enrichment_version:int2:NO:1"));
		added.forEach((table, columns) -> { var all = new java.util.ArrayList<>(result.get(table)); all.addAll(columns); result.put(table, List.copyOf(all)); });
		return Map.copyOf(result);
	}

	public static PlaceEnrichmentCatalogReadiness baselinePipeline(JdbcClient jdbc) {
		return new PlaceEnrichmentCatalogReadiness(jdbc, false);
	}

	/** Returns false on any missing, additional, invalid or non-enforced V6 catalog object. */
	public boolean isReady() {
		try {
            int traceVersion = traceContextVersion();
            if (traceVersion < 0) return false;
            for (Map.Entry<String, List<String>> relation : this.expectedColumns.entrySet()) {
                var expected = new java.util.ArrayList<>(relation.getValue());
                if (traceVersion == 1 && "place_enrichment_jobs".equals(relation.getKey()))
                    expected.add("origin_traceparent:varchar:YES:NULL::character varying");
                if (!columnSignatures(relation.getKey()).equals(expected)) {
					return false;
				}
			}
			return constraintNames().equals(this.expectedConstraints);
		}
		catch (RuntimeException unavailable) {
			return false;
		}
	}

    private int traceContextVersion() {
        if(!Boolean.TRUE.equals(jdbc.sql("SELECT to_regclass('public.flyway_schema_history') IS NOT NULL").query(Boolean.class).single())) return 0;
        return jdbc.sql("SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='41') THEN 0 WHEN ((SELECT count(*) FROM public.flyway_schema_history WHERE version='41')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history h WHERE version='41' AND success AND to_jsonb(h)->>'script'='V41__add_async_trace_context.sql' AND to_jsonb(h)->>'checksum'='1728226108') AND (SELECT count(*) FROM public.flyway_schema_history WHERE version='40')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history h WHERE version='40' AND success AND to_jsonb(h)->>'script'='V40__support_naver_review_keyword_summaries_and_practical_details.sql' AND to_jsonb(h)->>'checksum'='745434452')) AND EXISTS(SELECT 1 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='pinpop.place_enrichment_jobs'::regclass AND a.attname='origin_traceparent' AND a.attnum>0 AND NOT a.attisdropped AND format_type(a.atttypid,a.atttypmod)='character varying(55)' AND NOT a.attnotnull AND pg_get_expr(d.adbin,d.adrelid)='NULL::character varying') THEN 1 ELSE -1 END").query(Integer.class).single();
    }

	private List<String> columnSignatures(String relation) {
		return this.jdbc.sql("""
				select column_name || ':' || udt_name || ':' || is_nullable || ':'
				  || coalesce(column_default, '')
				from information_schema.columns
				where table_schema = 'pinpop' and table_name = :table_name
				order by ordinal_position
				""")
				.param("table_name", relation)
				.query(String.class)
				.list();
	}

	private Set<String> constraintNames() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				select constraint_entry.conname || ':'
				  || constraint_entry.convalidated::int || ':'
				  || constraint_entry.conenforced::int
				from pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = any (:relations)
				  and constraint_entry.contype <> 'n'
				order by constraint_entry.conname
				""")
				.param("relations", this.expectedColumns.keySet().toArray(String[]::new))
				.query(String.class)
				.list());
	}

	private static Set<String> constraintSignatures(Set<String> names) {
		Set<String> signatures = new LinkedHashSet<>();
		for (String name : names) {
			signatures.add(name + ":1:1");
		}
		return Set.copyOf(signatures);
	}

	private static Map<String, List<String>> columns() {
		Map<String, List<String>> expected = new LinkedHashMap<>();
		expected.put("place_enrichment_research_requests", List.of(
				"job_id:uuid:NO:", "state:text:NO:", "request_id:text:YES:",
				"policy_version:text:NO:", "identity_digest:bytea:NO:",
				"submitted_at:timestamptz:NO:", "deadline_at:timestamptz:NO:",
				"poll_count:int4:NO:0", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_jobs", List.of(
				"id:uuid:NO:", "provider_place_fk:uuid:NO:",
				"enrichment_version:int2:NO:1", "status:text:NO:'PENDING'::text",
				"requested_at:timestamptz:NO:", "next_attempt_at:timestamptz:YES:",
				"attempt_count:int2:NO:0", "processing_fence:int8:NO:0",
				"processing_token:uuid:YES:", "processing_until:timestamptz:YES:",
				"terminal_reason:text:YES:", "terminal_at:timestamptz:YES:",
				"created_at:timestamptz:NO:", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_attempts", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:", "attempt_no:int2:NO:",
				"processing_fence:int8:NO:", "processing_token:uuid:NO:",
				"status:text:NO:", "started_at:timestamptz:NO:",
				"finished_at:timestamptz:YES:", "retry_not_before:timestamptz:YES:",
				"reason:text:YES:"));
		expected.put("place_enrichment_outbox", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:",
				"event_type:text:NO:'PLACE_ENRICHMENT_REQUESTED_V1'::text",
				"status:text:NO:'PENDING'::text", "claim_token:uuid:YES:",
				"claim_until:timestamptz:YES:", "publish_attempt_count:int4:NO:0",
				"requested_at:timestamptz:NO:", "published_at:timestamptz:YES:",
				"created_at:timestamptz:NO:", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_snapshots", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:", "provider_place_fk:uuid:NO:",
				"enrichment_version:int2:NO:", "status:text:NO:",
				"general_facts_status:text:NO:", "business_hours_status:text:NO:",
				"schema_version:text:NO:'place-enrichment-snapshot.v1'::text",
				"summary_policy_version:text:NO:'place-enrichment-summary-policy.v1'::text",
				"provider_adapter_version:text:NO:'tavily-place-enrichment.v1'::text",
				"researched_at:timestamptz:NO:", "partial_reason:text:YES:",
				"created_at:timestamptz:NO:"));
		expected.put("place_enrichment_facts", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "fact_type:text:NO:",
				"fact_ordinal:int2:NO:", "fact_value:jsonb:NO:", "fact_digest:bytea:NO:",
				"created_at:timestamptz:NO:"));
		expected.put("place_enrichment_citations", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "citation_ordinal:int2:NO:",
				"source_kind:text:NO:", "retrieval_method:text:NO:",
				"source_url:text:NO:", "source_title:text:YES:",
				"published_at:timestamptz:YES:", "observed_at:timestamptz:NO:",
				"citation_digest:bytea:NO:", "created_at:timestamptz:NO:"));
		expected.put("place_enrichment_fact_sources", List.of(
				"snapshot_id:uuid:NO:", "fact_id:uuid:NO:", "citation_id:uuid:NO:",
				"citation_ordinal:int2:NO:"));
		expected.put("place_enrichment_summary_items", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "item_ordinal:int2:NO:",
				"topic:text:NO:", "template_key:text:NO:", "summary_text:text:NO:",
				"keyword_values:_text:NO:", "created_at:timestamptz:NO:"));
		expected.put("place_enrichment_summary_item_facts", List.of(
				"snapshot_id:uuid:NO:", "summary_item_id:uuid:NO:", "fact_id:uuid:NO:",
				"fact_ordinal:int2:NO:"));
		expected.put("place_enrichment_summary_item_citations", List.of(
				"snapshot_id:uuid:NO:", "summary_item_id:uuid:NO:", "citation_id:uuid:NO:",
				"citation_ordinal:int2:NO:"));
		return Map.copyOf(expected);
	}
}
