package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.extractionjob.infrastructure.persistence.ExtractionFailurePushReadiness;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.testcontainers.utility.MountableFile;

class PostgresqlExtractionFailurePushReadinessIntegrationTest {
    @Test void actualGlobalReadinessAcceptsExactOldAndNewCheckAndRejectsUnvalidatedDriftAndHistoryMismatch() throws Exception {
        try(var db=new MapVisitPostgresFixture(43,MapVisitPostgresFixture.vectorImage())){
            var requirements=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());
            requirements.add(new ExtractionJobSchemaRequirement());
            requirements.add(new com.pinpop.recommendation.bootstrap.RecommendationRoutinePrivilegeRequirement());
            var health=new PostgresqlAuthHealthIndicator(db.runtimeData,requirements);
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
            assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isFalse();
            try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+db.postgres.getContainerId())
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=naver-flow-disposable","-target=44","migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))){flyway.start();}
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
            assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isTrue();
            String exact=db.admin.sql("select pg_get_constraintdef(oid,true) from pg_constraint where conrelid='pinpop.extraction_job_push_deliveries'::regclass and conname='extraction_job_push_deliveries_event_check'").query(String.class).single();
            for(String candidate:new String[]{"CHECK (true)",exact+" NOT VALID"}){
                db.admin.sql("alter table pinpop.extraction_job_push_deliveries drop constraint extraction_job_push_deliveries_event_check,add constraint extraction_job_push_deliveries_event_check "+candidate).update();
                assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.DOWN);
                assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isFalse();
            }
            db.admin.sql("alter table pinpop.extraction_job_push_deliveries drop constraint extraction_job_push_deliveries_event_check,add constraint extraction_job_push_deliveries_event_check "+exact).update();
            db.admin.sql("update public.flyway_schema_history set version='45' where version='44'").update();
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.DOWN);
            assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isFalse();
            db.admin.sql("update public.flyway_schema_history set version='44' where version='45'").update();
            assertThat(health.health().getStatus()).as("%s",health.health().getDetails()).isEqualTo(Status.UP);
        }
    }
}
