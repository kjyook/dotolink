package com.pinpop.savedplacecard.integration;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import java.util.*;
import org.junit.jupiter.api.*;
/** Existing bounded batch projection consumes actual stored neutral observations without per-card queries. */
class NaverNeutralCourseProjectionIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @Test void actualBatchProjectsStoredCategoryRawTextUuidAndCoordinatesButRejectsMissingContractAndRights()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=NaverNeutralLibraryIntegrationTest.saveThree(f);var db=NaverMapSaveIntegrationTest.database;var service=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.jdbc),new com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport(f.access,new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(NaverMapSaveIntegrationTest.database.jdbc)));var epoch=service.dataEpoch(f.owner);
            assertThatThrownBy(()->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,false))).isInstanceOfSatisfying(CoursePlaceProjectionUseCase.Failure.class,e->assertThat(e.kind()).isEqualTo(CoursePlaceProjectionUseCase.Failure.Kind.PLACE_CONTRACT_REQUIRED));
            assertThatThrownBy(()->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,false,epoch,"neutral-v1"))).isInstanceOfSatisfying(CoursePlaceProjectionUseCase.Failure.class,e->assertThat(e.kind()).isEqualTo(CoursePlaceProjectionUseCase.Failure.Kind.PLACE_CONTRACT_REQUIRED));
            var rows=db.tx.execute(status->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,true,epoch,"neutral-v2")));assertThat(rows).hasSize(3);assertThat(rows).allSatisfy(card->{assertThat(card.addressKind()).isEqualTo("NAVER");assertThat(card.categoryGroupCode()).isNull();assertThat(card.categoryGroupName()).isNull();assertThat(card.neutral().dataEpoch()).isEqualTo(epoch);assertThat(card.neutral().location().longitude()).isEqualTo("126.987388200000000");});assertThat(rows.stream().map(v->v.neutral().libraryCategory())).containsExactlyInAnyOrder("CAFE","FOOD","OTHER");
            f.profiles.set(Map.of());assertThatThrownBy(()->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,false,epoch,"neutral-v2"))).isInstanceOfSatisfying(CoursePlaceProjectionUseCase.Failure.class,e->assertThat(e.kind()).isEqualTo(CoursePlaceProjectionUseCase.Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE));f.profiles.set(f.configuredProfiles);
            assertThatThrownBy(()->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,false,UUID.randomUUID(),"neutral-v2"))).isInstanceOfSatisfying(CoursePlaceProjectionUseCase.Failure.class,e->assertThat(e.kind()).isEqualTo(CoursePlaceProjectionUseCase.Failure.Kind.PLACE_DATA_EPOCH_EXPIRED));assertThat(f.dispatches).hasValue(3);assertThat(db.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void preV30PrivateNaverRowsKeepTheirOriginalMapProvenanceInCourseProjection()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();
            var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            NaverPublicIdentityIntegrationTest.legacy(f.owner);
            db.admin.sql("update pinpop.place_observations set map_action_evidence_kind=null where owner_id=:owner").param("owner",f.owner).update();
            var service=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.jdbc),
                    new com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport(f.access,
                            new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc)));
            var epoch=service.dataEpoch(f.owner);
            for(String contract:List.of("neutral-v1","neutral-v2")) {
                var rows=db.tx.execute(status->service.project(new CoursePlaceProjectionUseCase.Request(f.owner,List.of(saved.cardId()),true,epoch,contract)));
                assertThat(rows).hasSize(1);var observation=rows.getFirst().neutral();
                assertThat(observation.identityScheme()).isEqualTo("OWNER_PRIVATE_V1");
                assertThat(observation.location().longitude()).isEqualTo("126.987388200000000");
            }
            assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void actualSpringCompositionUsesTheSameNarrowPortAndNeutralAuthorityWithoutProviderDependencies()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow();var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()){
            var ids=NaverNeutralLibraryIntegrationTest.saveThree(f);context.getEnvironment().setActiveProfiles("api");context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("synthetic",Map.of("pinpop.saved-place-courses.enabled","true")));
            context.registerBean(org.springframework.jdbc.core.simple.JdbcClient.class,()->NaverMapSaveIntegrationTest.database.jdbc);context.registerBean(com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport.class,()->new com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport(f.access,new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(NaverMapSaveIntegrationTest.database.jdbc)));context.register(com.pinpop.savedplacecard.bootstrap.courseprojection.CoursePlaceProjectionBootstrapConfiguration.class);context.refresh();
            var service=context.getBean("coursePlaceProjectionUseCase",CoursePlaceProjectionUseCase.class);var epoch=service.dataEpoch(f.owner);assertThat(service.project(new CoursePlaceProjectionUseCase.Request(f.owner,ids,false,epoch,"neutral-v2"))).hasSize(3).allSatisfy(card->assertThat(card.neutral()).isNotNull());assertThat(f.dispatches).hasValue(3);
        }
    }

}
