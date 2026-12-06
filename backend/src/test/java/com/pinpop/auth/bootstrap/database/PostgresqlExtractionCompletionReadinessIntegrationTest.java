package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.extractionjob.infrastructure.persistence.ExtractionCompletionReadiness;
import com.pinpop.extractionjob.infrastructure.persistence.ExtractionFailurePushReadiness;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class PostgresqlExtractionCompletionReadinessIntegrationTest {
    @Test void actualV48KeepsLegacyReadinessWithoutAutomaticSaveCapability()throws Exception{
        try(var db=new MapVisitPostgresFixture(48,MapVisitPostgresFixture.vectorImage())){
            var requirements=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());
            requirements.add(new ExtractionJobSchemaRequirement());
            requirements.add(new com.pinpop.recommendation.bootstrap.RecommendationRoutinePrivilegeRequirement());
            var health=new PostgresqlAuthHealthIndicator(db.runtimeData,requirements);
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isFalse();
            assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isTrue();
        }
    }
    @Test void actualV49GlobalReadinessAndCapabilityRejectPrivilegeTriggerAndHistoryDrift()throws Exception{
        try(var db=new MapVisitPostgresFixture(49,MapVisitPostgresFixture.vectorImage())){
            var requirements=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());
            requirements.add(new ExtractionJobSchemaRequirement());requirements.add(new com.pinpop.recommendation.bootstrap.RecommendationRoutinePrivilegeRequirement());
            var health=new PostgresqlAuthHealthIndicator(db.runtimeData,requirements);
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isTrue();assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isTrue();
            db.admin.sql("update public.flyway_schema_history set checksum=0 where version='48'").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isFalse();
            assertThat(db.jdbc.sql(java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/place-enrichment/shared-v1/readiness.sql"))).query(Boolean.class).single()).isFalse();
            db.admin.sql("update public.flyway_schema_history set checksum=495069553 where version='48'").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isTrue();
            for(String privilege:new String[]{"UPDATE","DELETE"}){
                db.admin.sql("grant "+privilege+" on pinpop.extraction_job_completions to pinpop_auth_runtime").update();
                assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isFalse();assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
                db.admin.sql("revoke "+privilege+" on pinpop.extraction_job_completions from pinpop_auth_runtime").update();
            }
            // REVOKE table UPDATE also removes the corresponding column ACLs in PostgreSQL.
            db.admin.sql("grant update(outcome,reason,saved_place_count,created_place_count,newly_linked_place_count,result_revision,result_digest,eligibility,selection_digest,receipt_key,completed_at) on pinpop.extraction_job_completions to pinpop_auth_runtime").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isTrue();
            db.admin.sql("alter table pinpop.extraction_job_completions disable trigger extraction_completion_immutable").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isFalse();
            db.admin.sql("alter table pinpop.extraction_job_completions enable trigger extraction_completion_immutable").update();
            db.admin.sql("update public.flyway_schema_history set checksum=0 where version='49'").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isFalse();
            db.admin.sql("update public.flyway_schema_history set checksum=1432701132 where version='49'").update();
            assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isTrue();
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
        }
    }
}
