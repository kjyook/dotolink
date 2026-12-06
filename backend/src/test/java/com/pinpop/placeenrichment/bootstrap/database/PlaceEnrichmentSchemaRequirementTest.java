package com.pinpop.placeenrichment.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement.ColumnPrivilege;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement.IndexRequirement;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement.TablePrivilege;
import org.junit.jupiter.api.Test;

class PlaceEnrichmentSchemaRequirementTest {

	private final PlaceEnrichmentSchemaRequirement requirement =
			new PlaceEnrichmentSchemaRequirement();

	@Test
	void requiresExactV6V10RelationsIndexesAndUnionPrivileges() {
		assertThat(this.requirement.requiredMigrationVersions()).containsExactly("6", "10");
		assertThat(this.requirement.requiredRelations()).containsExactly(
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

		assertThat(this.requirement.requiredTablePrivileges()).hasSize(22)
				.noneMatch(privilege -> List.of(
						"UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN")
						.contains(privilege.privilege()));
		for (String relation : this.requirement.requiredRelations()) {
			assertThat(this.requirement.requiredTablePrivileges()).contains(
					new TablePrivilege(relation, "SELECT"),
					new TablePrivilege(relation, "INSERT"));
		}

		assertThat(this.requirement.requiredColumnPrivileges()).containsExactlyInAnyOrder(
				new ColumnPrivilege(
						"pinpop.place_enrichment_research_requests", "state", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.place_enrichment_research_requests", "request_id", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.place_enrichment_research_requests", "poll_count", "UPDATE"),
				new ColumnPrivilege(
						"pinpop.place_enrichment_research_requests", "updated_at", "UPDATE"),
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
						"pinpop.place_enrichment_jobs", "updated_at", "UPDATE"),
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

		assertThat(this.requirement.requiredIndexes()).containsExactly(
				new IndexRequirement(
						"pinpop.place_enrichment_jobs_claim_index",
						"pinpop.place_enrichment_jobs"),
				new IndexRequirement(
						"pinpop.place_enrichment_attempts_job_status_index",
						"pinpop.place_enrichment_attempts"),
				new IndexRequirement(
						"pinpop.place_enrichment_outbox_claim_index",
						"pinpop.place_enrichment_outbox"));
	}

	@Test
	void baselinePipelineRetainsTheExactV6InventoryWithoutResearchPrivileges() {
		PlaceEnrichmentSchemaRequirement baseline =
				PlaceEnrichmentSchemaRequirement.baselinePipeline();

		assertThat(baseline.requiredMigrationVersions()).containsExactly("6");
		assertThat(baseline.requiredRelations())
				.doesNotContain("pinpop.place_enrichment_research_requests")
				.hasSize(10);
		assertThat(baseline.requiredTablePrivileges()).hasSize(20)
				.noneMatch(privilege -> privilege.relation()
						.equals("pinpop.place_enrichment_research_requests"));
		assertThat(baseline.requiredColumnPrivileges())
				.noneMatch(privilege -> privilege.relation()
						.equals("pinpop.place_enrichment_research_requests"));
	}
}
