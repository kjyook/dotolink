package com.pinpop.placeenrichment.bootstrap.database;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Exact V10 definitions; project only checked successor definitions onto the frozen V6 digest. */
public final class ResearchCheckpointConstraints {
	private static final String TABLE = "place_enrichment_research_requests";
	private static final String KIND = "place_enrichment_citations:place_enrichment_citations_kind_method_check:c:0:0:1:1:";
	private static final String TIME = "place_enrichment_citations:place_enrichment_citations_timestamp_check:c:0:0:1:1:";
	private static final String OLD_KIND = "CHECK ((((source_kind = 'GENERAL_WEB_PAGE'::text) AND (retrieval_method = 'TAVILY_SEARCH'::text)) OR ((source_kind = 'KAKAO_MAP_PLACE_PAGE'::text) AND (retrieval_method = 'TAVILY_EXTRACT'::text))))";
	private static final String OLD_TIME = "CHECK (((published_at IS NULL) AND isfinite(observed_at) AND isfinite(created_at) AND (observed_at >= '1970-01-01 00:00:00+00'::timestamp with time zone) AND (created_at >= observed_at) AND (date_trunc('second'::text, observed_at) = observed_at) AND (date_trunc('second'::text, created_at) = created_at)))";
	private static final String NEW_KIND = OLD_KIND.replace("(retrieval_method = 'TAVILY_SEARCH'::text)", "(retrieval_method = ANY (ARRAY['TAVILY_SEARCH'::text, 'TAVILY_RESEARCH'::text]))");
	private static final String NEW_TIME = OLD_TIME.replace("(published_at IS NULL)", "((published_at IS NULL) OR ((retrieval_method = 'TAVILY_RESEARCH'::text) AND isfinite(published_at) AND (published_at >= '1970-01-01 00:00:00+00'::timestamp with time zone) AND (published_at <= observed_at) AND (date_trunc('second'::text, published_at) = published_at)))");
	// PostgreSQL 18 deparse for the provisioned runtime search_path (pinpop, public).
	private static final Map<String, String> CHECKPOINT = Map.of(
			TABLE + ":" + TABLE + "_pk:p:0:0:1:1:", "PRIMARY KEY (job_id)",
			TABLE + ":" + TABLE + "_job_fk:f:0:0:1:1:", "FOREIGN KEY (job_id) REFERENCES place_enrichment_jobs(id)",
			TABLE + ":" + TABLE + "_shape_check:c:0:0:1:1:", "CHECK ((((state = 'SUBMITTING'::text) AND (request_id IS NULL)) OR ((state = 'SUBMITTED'::text) AND (request_id IS NOT NULL) AND (request_id ~ '^[A-Za-z0-9_-]{1,128}$'::text)) OR ((state = 'TERMINAL'::text) AND (request_id IS NULL))))",
			TABLE + ":" + TABLE + "_policy_check:c:0:0:1:1:", "CHECK (((policy_version = 'tavily-research-mini.v1'::text) AND (octet_length(identity_digest) = 32) AND ((poll_count >= 0) AND (poll_count <= 36))))",
			TABLE + ":" + TABLE + "_time_check:c:0:0:1:1:", "CHECK ((isfinite(submitted_at) AND isfinite(deadline_at) AND isfinite(updated_at) AND (submitted_at >= '1970-01-01 00:00:00+00'::timestamp with time zone) AND (deadline_at = (submitted_at + '00:15:00'::interval)) AND (updated_at >= submitted_at) AND (date_trunc('second'::text, submitted_at) = submitted_at) AND (date_trunc('second'::text, updated_at) = updated_at)))");

	private ResearchCheckpointConstraints() { }

	public static List<String> checkedV6Projection(List<String> signatures) {
		return checkedV6Projection(signatures, true);
	}

	public static List<String> checkedV6CompatibleProjection(List<String> signatures) {
		return checkedV6Projection(signatures, false);
	}

	private static List<String> checkedV6Projection(List<String> signatures,
			boolean researchCheckpointRequired) {
		List<String> projected = new ArrayList<>();
		var seen = new HashSet<String>();
		int citationVersion = 0;
		for (String signature : signatures) {
			if (signature.startsWith(KIND)) {
				int version = citationVersion(signature, KIND, OLD_KIND, NEW_KIND);
				if (version == 0 || (researchCheckpointRequired && version != 2)
						|| !seen.add(KIND)) return List.of();
				citationVersion = mergeVersion(citationVersion, version);
				if (citationVersion == 0) return List.of();
				projected.add(KIND + OLD_KIND);
			}
			else if (signature.startsWith(TIME)) {
				int version = citationVersion(signature, TIME, OLD_TIME, NEW_TIME);
				if (version == 0 || (researchCheckpointRequired && version != 2)
						|| !seen.add(TIME)) return List.of();
				citationVersion = mergeVersion(citationVersion, version);
				if (citationVersion == 0) return List.of();
				projected.add(TIME + OLD_TIME);
			}
			else if (signature.startsWith(TABLE + ":")) {
				if (!researchCheckpointRequired) return List.of();
				String key = CHECKPOINT.keySet().stream().filter(signature::startsWith).findFirst().orElse(null);
				if (key == null || !signature.equals(key + CHECKPOINT.get(key)) || !seen.add(key)) return List.of();
			}
			else projected.add(signature);
		}
		int expectedSeen = researchCheckpointRequired ? 7 : 2;
		return seen.size() == expectedSeen && citationVersion != 0
				? List.copyOf(projected) : List.of();
	}

	private static int citationVersion(String signature, String prefix,
			String oldDefinition, String newDefinition) {
		if (signature.equals(prefix + oldDefinition)) return 1;
		if (signature.equals(prefix + newDefinition)) return 2;
		return 0;
	}

	private static int mergeVersion(int current, int candidate) {
		return current == 0 || current == candidate ? candidate : 0;
	}
}
