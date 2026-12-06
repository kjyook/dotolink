package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.ScheduleCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static org.assertj.core.api.Assertions.*;

/** Real legacy populated upgrade and explicit opt-in persistence, without provider dispatch. */
class RecommendationProfileMigrationIntegrationTest {
    @Test void v39PreservesLegacyPinsAndRoundTripsExplicitPermissionWithBothReadinessContracts() throws Exception {
        String built=new ImageFromDockerfile("pinpop-postgres:18.4-pgvector0.8.2",false)
                .withFileFromPath("Dockerfile",Path.of("..","infra","postgresql","Dockerfile")).get();
        try(var db=new NeutralEnrichmentDatabaseFixture(DockerImageName.parse(built).asCompatibleSubstituteFor("postgres"))){
            db.start(37);
            var legacy=db.claim(db.schedule(db.seed()));
            var legacyProfile=legacy.pins().profile(Source.NAVER_PUBLIC_HTML).orElseThrow();
            db.inTx(()->db.repository.reserveCall(legacy.id(),legacy.processingFence(),legacy.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(legacyProfile)));
            var v4Profile=NeutralJointV37IntegrationTest.introProfile();
            var v4=db.claim(NeutralJointV37IntegrationTest.schedule(db,NeutralJointV37IntegrationTest.pins(NeutralEnrichmentPins.LEGACY_V4_PARSER,true)));
            db.inTx(()->db.repository.reserveCall(v4.id(),v4.processingFence(),v4.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(v4Profile)));
            String jobs=rows(db,"neutral_place_enrichment_jobs"),uses=rows(db,"neutral_place_enrichment_source_uses");
            var history=db.admin.sql("select version||':'||checksum from public.flyway_schema_history where success order by installed_rank").query(String.class).list();
            assertReadiness(db,true);
            db.flyway(39,"migrate");db.provision();db.provision();db.flyway(39,"validate");db.flyway(39,"migrate");
            assertThat(rows(db,"neutral_place_enrichment_jobs")).isEqualTo(jobs);
            assertThat(rows(db,"neutral_place_enrichment_source_uses")).isEqualTo(uses);
            assertThat(db.admin.sql("select version||':'||checksum from public.flyway_schema_history where success and version::int<=37 order by installed_rank").query(String.class).list()).isEqualTo(history);
            assertThat(db.repository.find(legacy.id(),false).orElseThrow().pins()).isEqualTo(legacy.pins());
            assertThat(db.repository.sourceUses(legacy.id()).getFirst().profile()).isEqualTo(legacyProfile);
            assertThat(legacyProfile.capabilities()).doesNotContain(Capability.RECOMMENDATION_PUBLIC_INPUT);
            assertThat(db.repository.find(v4.id(),false).orElseThrow().pins()).isEqualTo(v4.pins());
            assertThat(db.repository.sourceUses(v4.id()).getFirst().profile()).isEqualTo(v4Profile);
            assertThat(v4Profile.fieldAllowlist()).contains("htmlDocument");
            assertThat(v4Profile.capabilities()).doesNotContain(Capability.RECOMMENDATION_PUBLIC_INPUT);

            assertReadiness(db,true);

            var capabilities=new ArrayList<>(v4Profile.capabilities());capabilities.add(Capability.RECOMMENDATION_PUBLIC_INPUT);
            var optedInV4=new EnrichmentSourceProfile(v4Profile.source(),v4Profile.profileId(),v4Profile.accountBinding(),v4Profile.appBinding(),v4Profile.evidenceReference(),v4Profile.evidenceDigest(),v4Profile.validFrom(),v4Profile.validUntil(),v4Profile.retentionDeadline(),v4Profile.deletionObligation(),capabilities.stream().sorted(Comparator.comparing(Enum::name)).toList(),v4Profile.fieldAllowlist(),v4Profile.queryInputFieldAllowlist(),v4Profile.derivedOutputFieldAllowlist());
            var profiles=List.of(optedInV4,NeutralEnrichmentDatabaseFixture.recommendationProfile(Source.TAVILY_WEB));
            var seed=db.seed();var pins=new NeutralEnrichmentPins(v4.pins().policyVersion(),v4.pins().parserVersion(),v4.pins().imagePolicyVersion(),v4.pins().descriptionPolicyVersion(),v4.pins().inputRightsDeadline(),profiles,v4.pins().budget());
            var scheduled=db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins,false))).job();
            assertThat(scheduled.pins().prospectiveAuthorizations()).containsExactlyElementsOf(profiles);
            var job=db.claim(scheduled);
            db.inTx(()->db.repository.reserveCall(job.id(),job.processingFence(),job.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(profiles.getFirst())));
            db.inTx(()->db.repository.reserveCall(job.id(),job.processingFence(),job.processingToken(),NeutralEnrichmentCall.Operation.TAVILY_SEARCH,List.of(profiles.getLast())));
            assertThat(db.repository.sourceUses(job.id())).extracting(NeutralEnrichmentSourceUse::profile).containsExactlyElementsOf(profiles);
            assertThat(db.repository.find(job.id(),false).orElseThrow().pins()).isEqualTo(pins);
            assertThatThrownBy(()->db.admin.sql("update pinpop.neutral_place_enrichment_jobs set prospective_authorizations=replace(prospective_authorizations::text,'RECOMMENDATION_PUBLIC_INPUT','UNKNOWN_CAPABILITY')::jsonb where id=:id").param("id",job.id()).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);

            db.admin.sql("alter table pinpop.neutral_place_enrichment_jobs add constraint recommendation_profile_drift check(true)").update();
            try {assertReadiness(db,false);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class);}
            finally {db.admin.sql("alter table pinpop.neutral_place_enrichment_jobs drop constraint recommendation_profile_drift").update();}
            for(String mutation:List.of("checksum=checksum+1","script='V39__unexpected.sql'","success=false")){
                db.admin.sql("update public.flyway_schema_history set "+mutation+" where version='39'").update();
                try {assertReadiness(db,false);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class);}
                finally {db.admin.sql("update public.flyway_schema_history set checksum=1385323392,script='V39__create_place_recommendations.sql',success=true where version='39'").update();}
            }
            assertReadiness(db,true);
        }
    }
    private static String rows(NeutralEnrichmentDatabaseFixture db,String table){return db.admin.sql("select jsonb_agg(to_jsonb(r) order by id)::text from pinpop."+table+" r").query(String.class).single();}
    private static void assertReadiness(NeutralEnrichmentDatabaseFixture db,boolean expected) throws Exception {
        for(String resource:List.of("/place-enrichment/neutral-v1/readiness.sql","/placeimage/neutral-v1/readiness.sql")){
            try(var input=RecommendationProfileMigrationIntegrationTest.class.getResourceAsStream(resource)){
                assertThat(db.runtime.sql(new String(Objects.requireNonNull(input).readAllBytes(),StandardCharsets.UTF_8)).query(Boolean.class).single()).as(resource).isEqualTo(expected);
            }
        }
    }
}
