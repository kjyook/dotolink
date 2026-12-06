package com.pinpop.placeenrichment.infrastructure.persistence;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleNeutralEnrichmentService;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.*;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import static org.assertj.core.api.Assertions.*;

class NeutralIdentityV33IntegrationTest {
    private static NeutralEnrichmentPins legacyV2Pins(){
        var old=NeutralEnrichmentDatabaseFixture.pins();
        return new NeutralEnrichmentPins(old.policyVersion(),NeutralEnrichmentPins.LEGACY_V2_PARSER,old.imagePolicyVersion(),
            old.descriptionPolicyVersion(),old.inputRightsDeadline(),old.prospectiveAuthorizations(),old.budget());
    }
    private static ScheduleNeutralEnrichmentService scheduler(NeutralEnrichmentDatabaseFixture f,NeutralEnrichmentCatalogReadiness catalog){
        var pins=NeutralEnrichmentDatabaseFixture.pins();
        var configuration=new NeutralEnrichmentConfigurationPort(){
            public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean queryEnabled(){return true;}
            public List<EnrichmentSourceProfile> profiles(){return pins.prospectiveAuthorizations();}
            public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(pins.budget());}
        };
        ReadNeutralEnrichmentInputUseCase input=request->new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,
            new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울특별시 강남구 합성로 31",null,"FOOD",pins.inputRightsDeadline(),Set.of("name","roadAddress")),f.repository.databaseNow());
        return new ScheduleNeutralEnrichmentService(configuration,input,f.repository,f.repository,new JdbcNeutralEnrichmentAdmission(f.runtime),catalog::isReady,catalog::isCurrentParserReady);
    }
    private static ScheduleNeutralEnrichmentUseCase.Request request(NeutralEnrichmentDatabaseFixture.Seed seed){
        return new ScheduleNeutralEnrichmentUseCase.Request(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId(),seed.observation(),true,true);
    }
    @Test void populatedV31UpgradeKeepsLegacyJobAndV2TupleButDoesNotAdmitV3()throws Exception{
        try(var f=new NeutralEnrichmentDatabaseFixture()){
            f.start(31);var catalog=new NeutralEnrichmentCatalogReadiness(f.runtime);
            assertThat(catalog.isReady()).isTrue();assertThat(catalog.isCurrentParserReady()).isFalse();
            var seed=f.seed();var original=f.schedule(seed);var scheduler=scheduler(f,catalog);
            assertThat(f.inTx(()->scheduler.schedule(request(seed)))).isEqualTo(ScheduleNeutralEnrichmentUseCase.Result.EXISTING);
            var claimed=f.claim(original);
            assertThat(f.inTx(()->f.repository.persist(claimed.id(),claimed.processingFence(),claimed.processingToken(),UUID.randomUUID(),
                NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE,f.repository.databaseNow())))).isTrue();
            assertThat(f.inTx(()->scheduler.schedule(request(seed)))).isEqualTo(ScheduleNeutralEnrichmentUseCase.Result.EXISTING);
            var blocked=f.seed();
            assertThat(f.inTx(()->scheduler.schedule(request(blocked)))).isEqualTo(ScheduleNeutralEnrichmentUseCase.Result.NONE);
            assertThat(f.inTx(()->f.repository.latestJob(blocked.scope()))).isEmpty();
            var history=f.admin.sql("select version||':'||checksum from public.flyway_schema_history where success order by installed_rank").query(String.class).list();
            f.flyway(33,"migrate");f.provision();f.provision();f.flyway(33,"validate");f.flyway(33,"migrate");
            assertThat(catalog.isReady()).isTrue();assertThat(catalog.isCurrentParserReady()).isFalse();
            assertThat(f.admin.sql("select version||':'||checksum from public.flyway_schema_history where success and version::int<=31 order by installed_rank").query(String.class).list()).isEqualTo(history);
            var retained=f.inTx(()->f.repository.find(original.id(),false)).orElseThrow();
            assertThat(retained.pins()).isEqualTo(original.pins());assertThat(retained.pins().parserVersion()).isEqualTo(NeutralEnrichmentPins.PARSER);
            var again=f.inTx(()->f.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),legacyV2Pins(),false)));
            assertThat(again.admission()).isEqualTo(Admission.EXISTING);assertThat(again.job().id()).isEqualTo(original.id());
            assertThat(again.job().pins().parserVersion()).isEqualTo(NeutralEnrichmentPins.PARSER);
            assertThat(f.inTx(()->scheduler.schedule(request(seed)))).isEqualTo(ScheduleNeutralEnrichmentUseCase.Result.EXISTING);
            var fresh=f.seed();
            assertThat(f.inTx(()->scheduler.schedule(request(fresh)))).isEqualTo(ScheduleNeutralEnrichmentUseCase.Result.NONE);
            assertThat(f.inTx(()->f.repository.latestJob(fresh.scope()))).isEmpty();
            // V33 is a frozen legacy V2 storage fixture; V36 owns current V3 admission.
            var scheduled=f.inTx(()->f.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),fresh.scope(),fresh.observation(),legacyV2Pins(),false))).job();
            assertThat(scheduled.pins().parserVersion()).isEqualTo(NeutralEnrichmentPins.LEGACY_V2_PARSER);
            assertThat(scheduled.pins().imagePolicyVersion()).isEqualTo(NeutralEnrichmentPins.IMAGE);
            assertThatThrownBy(()->f.admin.sql("update pinpop.neutral_place_enrichment_jobs set parser_version='naver-public-html.v3' where id=:id").param("id",original.id()).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->f.admin.sql("update pinpop.neutral_place_enrichment_jobs set image_policy_version='naver-direct-images.v2' where id=:id").param("id",original.id()).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            f.admin.sql("update public.flyway_schema_history set checksum=0 where version='33'").update();
            assertThat(catalog.isReady()).isFalse();assertThat(catalog.isCurrentParserReady()).isFalse();
        }
    }
    @Test void freshV33KeepsLegacyReadinessWithoutAdmittingCurrentV3()throws Exception{
        try(var f=new NeutralEnrichmentDatabaseFixture()){
            f.start(33);var ready=new NeutralEnrichmentCatalogReadiness(f.runtime);assertThat(ready.isReady()).isTrue();assertThat(ready.isCurrentParserReady()).isFalse();
            assertThat(f.admin.sql("select max(version::int) from public.flyway_schema_history where success").query(Integer.class).single()).isEqualTo(33);
            var seed=f.seed();var job=f.inTx(()->f.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),legacyV2Pins(),false))).job();
            assertThat(job.pins().imagePolicyVersion()).isEqualTo("naver-direct-images.v1");
        }
    }
}
