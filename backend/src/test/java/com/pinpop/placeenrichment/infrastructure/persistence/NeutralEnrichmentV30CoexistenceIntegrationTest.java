package com.pinpop.placeenrichment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentScope;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.ScheduleCommand;
import com.pinpop.placeimage.bootstrap.database.NeutralImageDatabaseReadiness;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;
import org.junit.jupiter.api.Test;

/** Actual Flyway commands, exact repository SQL and isolated PostgreSQL; no shared volume. */
class NeutralEnrichmentV30CoexistenceIntegrationTest {
    @Test void populatedV29UpgradesThroughV30ThenV31AndRepeatsWithoutChangingDataOrChecksums()throws Exception {
        try(var f=new NeutralEnrichmentDatabaseFixture()) {
            f.start(29);var seed=f.seed();
            String oldObservation=f.admin.sql("select to_jsonb(o)::text from pinpop.place_observations o where id=:id").param("id",seed.observation()).query(String.class).single();
            var oldChecksums=history(f);
            assertThat(new SavedPlaceLibraryV9CatalogReadiness(f.runtime).isReady()).isTrue();
            f.flyway(30,"migrate");f.flyway(30,"validate");f.provision();
            assertThat(new SavedPlaceLibraryV9CatalogReadiness(f.runtime).isReady()).isTrue();
            assertThat(f.admin.sql("select identity_scheme is null and public_observation_id is null from pinpop.place_observations where id=:id").param("id",seed.observation()).query(Boolean.class).single()).isTrue();
            f.flyway(31,"migrate");f.flyway(31,"validate");f.provision();
            assertThat(new NeutralEnrichmentCatalogReadiness(f.runtime).queryReady()).isTrue();
            assertThat(new NeutralImageDatabaseReadiness(f.runtime).queryReady()).isTrue();
            assertThat(new SavedPlaceLibraryV9CatalogReadiness(f.runtime).isReady()).isTrue();
            assertThat(f.admin.sql("select (to_jsonb(o)-'identity_scheme'-'public_observation_id'-'map_action_evidence_kind')::text from pinpop.place_observations o where id=:id").param("id",seed.observation()).query(String.class).single()).isEqualTo(oldObservation);
            assertThat(history(f).subList(0,29)).isEqualTo(oldChecksums);
            var job=f.schedule(seed);assertThat(job.scope()).isEqualTo(seed.scope());
            var allChecksums=history(f);f.flyway(31,"migrate");f.flyway(31,"validate");f.provision();
            assertThat(history(f)).isEqualTo(allChecksums);assertThat(allChecksums).hasSize(31);
            assertThat(f.repository.find(job.id(),false).orElseThrow().scope()).isEqualTo(seed.scope());
            assertThat(f.admin.sql("select neutral_place_id from pinpop.user_place_cards where id=:id").param("id",seed.card()).query(UUID.class).single()).isEqualTo(seed.scope().ownerBindingId());
            assertThat(f.runtime.sql("select has_table_privilege(current_user,'pinpop.neutral_place_enrichment_jobs','DELETE')").query(Boolean.class).single()).isFalse();
            UUID publicId=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection("합성 식당","서울특별시 강남구 합성로 31",null).publicId().value();
            var publicScope=new NeutralEnrichmentScope(seed.scope().ownerId(),seed.scope().dataEpoch(),publicId);
            var denied=f.inTx(()->f.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),publicScope,seed.observation(),NeutralEnrichmentDatabaseFixture.pins(),false)));
            assertThat(denied.admission()).isEqualTo(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.Admission.DECLINED);
            assertThat(denied.job()).isNull();
            assertThat(f.admin.sql("select count(*) from pinpop.neutral_place_enrichment_jobs").query(Long.class).single()).isOne();
        }
    }
    @Test void freshFullChainValidatesAndNoOpProvisionKeepsAllReadiness()throws Exception {
        try(var f=new NeutralEnrichmentDatabaseFixture()) {
            f.start();var original=history(f);assertThat(original).hasSize(31);
            f.flyway(31,"validate");f.flyway(31,"migrate");f.provision();
            assertThat(history(f)).isEqualTo(original);
            assertThat(new NeutralEnrichmentCatalogReadiness(f.runtime).queryReady()).isTrue();
            assertThat(new NeutralImageDatabaseReadiness(f.runtime).queryReady()).isTrue();
            assertThat(new SavedPlaceLibraryV9CatalogReadiness(f.runtime).isReady()).isTrue();
        }
    }
    private static List<String> history(NeutralEnrichmentDatabaseFixture f) {
        return f.admin.sql("select version||':'||checksum from public.flyway_schema_history where success and version is not null order by installed_rank").query(String.class).list();
    }
}
