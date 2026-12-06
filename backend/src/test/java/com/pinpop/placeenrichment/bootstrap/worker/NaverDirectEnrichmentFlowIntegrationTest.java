package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import java.math.BigDecimal;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.placeenrichment.application.port.in.consume.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.application.service.outbox.NeutralEnrichmentOutboxRelayService;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleNeutralEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadNeutralEnrichmentService;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectIdentity;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeenrichment.infrastructure.naver.*;
import com.pinpop.placeenrichment.infrastructure.messaging.*;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.bootstrap.worker.NeutralImageCollectionAdapter;
import com.pinpop.placeimage.bootstrap.database.NeutralImageTransactions;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.savedplacecard.integration.*;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore;
import com.pinpop.savedplacecard.api.query.*;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Full Flyway V1..V33 + runtime grants + real Rabbit confirm/manual ACK.
 * Loopback HTTP supplies synthetic public HTML and image bytes; production HTTPS transport is never weakened.
 * The owner HTTP harness supplies a fixture principal to the real MVC controllers; production auth has separate tests.
 */
class NaverDirectEnrichmentFlowIntegrationTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final Path ARTIFACT_DIRECTORY=Path.of("build","naver-direct-flow");
    static final Map<String,ScenarioArtifacts> ARTIFACTS=new LinkedHashMap<>();
    static final AtomicBoolean FAILED=new AtomicBoolean();
    @org.junit.jupiter.api.extension.RegisterExtension
    static final org.junit.jupiter.api.extension.TestWatcher ARTIFACT_GUARD=new org.junit.jupiter.api.extension.TestWatcher(){
        @Override public void testFailed(org.junit.jupiter.api.extension.ExtensionContext context,Throwable cause){FAILED.set(true);}
        @Override public void testAborted(org.junit.jupiter.api.extension.ExtensionContext context,Throwable cause){FAILED.set(true);}
    };
    static MapVisitPostgresFixture currentDatabase()throws Exception {return currentDatabase(40);}
    static MapVisitPostgresFixture currentDatabase(int version)throws Exception {
        // This predecessor has real Flyway history; the V32 helper intentionally uses a minimal synthetic history.
        var database=new MapVisitPostgresFixture(31,MapVisitPostgresFixture.vectorImage());
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:"+database.postgres.getContainerId())
            .withCopyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()),"/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user="+database.postgres.getUsername(),"-password="+database.postgres.getPassword(),"-outOfOrder=false","-cleanDisabled=true","-target="+version,"migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))){flyway.start();}
        catch(Exception|AssertionError failure){database.close();throw failure;}
        var provision=database.postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U",database.postgres.getUsername(),"-d","pinpop","-f","/tmp/provision.sql");
        if(provision.getExitCode()!=0){database.close();throw new AssertionError(provision.getStderr());}
        return database;
    }
    static MapVisitPostgresFixture db;static RabbitMQContainer rabbit;static CachingConnectionFactory connections;
    @BeforeAll static void start()throws Exception{
        ARTIFACTS.clear();FAILED.set(false);Files.createDirectories(ARTIFACT_DIRECTORY);Files.deleteIfExists(ARTIFACT_DIRECTORY.resolve("manifest.json"));
        db=currentDatabase();rabbit=new RabbitMQContainer("rabbitmq:4.1.4-management");rabbit.start();
        connections=new CachingConnectionFactory(rabbit.getHost(),rabbit.getAmqpPort());connections.setUsername(rabbit.getAdminUsername());connections.setPassword(rabbit.getAdminPassword());
        var admin=new RabbitAdmin(connections);for(var item:RabbitPlaceEnrichmentTopology.declarables().getDeclarables()){
            if(item instanceof Exchange exchange)admin.declareExchange(exchange);else if(item instanceof org.springframework.amqp.core.Queue queue)admin.declareQueue(queue);else if(item instanceof Binding binding)admin.declareBinding(binding);
        }
    }
    @AfterAll static void stop()throws Exception{
        if(connections!=null)connections.destroy();if(rabbit!=null)rabbit.close();if(db!=null)db.close();
        if(!FAILED.get()&&ARTIFACTS.keySet().equals(Set.of("direct","supplemented","partial","image-failed","structured-reader")))writeArtifacts();
    }
    @Test void existingV1PendingJobUsesV1AndStillReachesOwnerReaderAndImages()throws Exception{
        try(var f=new Flow()){
            com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase legacy=request->{
                var input=f.inputs.read(new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Request(
                    request.ownerId(),request.dataEpoch(),request.ownerBindingId(),request.inputObservationId(),true)).input();
                var pins=new com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins(
                    com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.POLICY,
                    com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins.PARSER,
                    com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins.IMAGE,
                    com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins.DESCRIPTION,
                    input.rightsDeadline(),f.config.profiles(),f.config.budget().orElseThrow());
                var scope=new com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentScope(request.ownerId(),request.dataEpoch(),request.ownerBindingId());
                var scheduled=f.tx.write(()->f.repository.schedule(new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.ScheduleCommand(
                    UUID.randomUUID(),UUID.randomUUID(),scope,request.inputObservationId(),pins,false)));
                return scheduled.admission()==com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.Admission.CREATED
                    ?com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result.CREATED
                    :com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result.EXISTING;
            };
            var saved=f.save.save(legacy,UUID.randomUUID().toString());
            assertThat(f.job().pins().parserVersion()).isEqualTo("naver-public-html.v1");
            f.deliver();assertThat(f.executedParser.get()).isEqualTo(com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V1);
            assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.READY);
            assertThat(JSON.readTree(f.detail(saved.cardId())).path("enrichment").path("status").asString()).isEqualTo("READY");
            assertThat(JSON.readTree(f.images(saved.cardId())).path("items").get(0).path("images").size()).isEqualTo(2);
        }
    }
    @Test void existingV2SaveOutboxWorkerAckOwnerHttpAndImageRightsProduceFreshArtifacts()throws Exception{
        try(var f=new Flow()){
            assertThat(new com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness(db.jdbc).isReady()).as("V26 successor library remains ready with V31").isTrue();
            assertThat(f.catalog.isReady()).as("V31 neutral catalog").isTrue();
            String key=UUID.randomUUID().toString();var saved=f.save.save(f.scheduler,key);UUID card=saved.cardId();
            assertThat(db.count("neutral_place_enrichment_jobs")).isOne();assertThat(db.count("neutral_place_enrichment_outbox")).isOne();
            assertThat(f.save.save(f.scheduler,key)).isEqualTo(saved);assertThat(db.count("neutral_place_enrichment_jobs")).isOne();
            var job=f.job();assertThat(job.pins().parserVersion()).isEqualTo(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins.LEGACY_V2_PARSER);var pending=f.detail(card);assertThat(JSON.readTree(pending).path("enrichment").path("status").asString()).isEqualTo("PENDING");
            f.deliver();assertThat(f.executedParser.get()).isEqualTo(com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V2);assertThat(f.acks).hasValue(1);assertThat(f.naverCalls).hasValue(1);
            assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.READY);
            assertThat(f.job().calls()).hasSize(1);assertThat(f.job().calls().getFirst().operation()).isEqualTo(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP);
            assertThat(f.uploads).hasSize(2);assertThat(f.imageGets).hasValue(2);
            byte[] ready=f.detail(card),images=f.images(card);var detail=JSON.readTree(ready);
            assertThat(detail.path("schemaVersion").asString()).isEqualTo("saved-place-detail.neutral.v3");
            assertThat(detail.path("detail").path("schemaVersion").asString()).isEqualTo("saved-place-detail.neutral.v2");
            assertThat(detail.path("enrichment").path("status").asString()).isEqualTo("READY");
            assertThat(detail.path("freshness").path("staleCitationIds").size()).isZero();
            assertThat(JSON.readTree(images).path("items").get(0).path("images").size()).isEqualTo(2);
            assertThat(new String(ready,StandardCharsets.UTF_8)).doesNotContain("images.example.org","download-secret","127.0.0.1");
            assertThat(f.consumer.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(job.id(),job.requestedAt())).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
            assertThat(f.naverCalls).hasValue(1);assertThat(f.imageGets).hasValue(2);
            var library=f.save.library(f.reader);assertThat(library.items()).hasSize(1);assertThat(library.items().getFirst().displayKeywords()).contains("조용한 분위기");
            assertThat(library.items().getFirst().keywordCount()).isEqualTo(library.items().getFirst().displayKeywords().size());
            long snapshots=db.count("neutral_place_enrichment_snapshots");String pointer=db.admin.sql("select current_run_id::text from pinpop.neutral_place_image_state").query(String.class).single();
            f.config.profiles.set(List.of());assertThat(f.save.library(f.reader).items().getFirst().displayKeywords()).isEmpty();byte[] suppressed=f.detail(card),hiddenImages=f.images(card);
            assertThat(JSON.readTree(suppressed).path("enrichment").isNull()).isTrue();
            assertThat(JSON.readTree(hiddenImages).path("items").get(0).path("status").asString()).isEqualTo("SKIPPED");
            assertThat(JSON.readTree(hiddenImages).path("items").get(0).path("images").size()).isZero();
            assertThat(db.count("neutral_place_enrichment_snapshots")).isEqualTo(snapshots);
            assertThat(db.admin.sql("select current_run_id::text from pinpop.neutral_place_image_state").query(String.class).single()).isEqualTo(pointer);
            assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.READY);assertThat(f.naverCalls).hasValue(1);
            f.config.profiles.set(f.config.original);
            f.save.revokeBaseRights();assertThat(f.get("/api/v2/saved-place-card-details/"+card,true).statusCode()).isEqualTo(503);
            assertThat(f.postImages(List.of(card),true).statusCode()).isEqualTo(503);f.save.restoreBaseRights();
            assertThat(f.get("/api/v2/saved-place-card-details/"+card,false).statusCode()).isEqualTo(409);
            assertThat(f.postImages(List.of(card),false).statusCode()).isEqualTo(409);
            assertThat(f.postImages(List.of(card,UUID.randomUUID()),true).statusCode()).isEqualTo(404);
            captureArtifacts("direct",card,job.scope().dataEpoch(),Map.of("pending-detail.json",pending,"ready-detail.json",ready,"ready-review-detail.json",f.reviewDetail(card),"ready-images.json",images,"suppressed-detail.json",suppressed,"suppressed-images.json",hiddenImages));
        }
    }
    @Test void supplementalPrivateMapLinkUsesItsOwnRightsCoverage()throws Exception {
        try(var f=new Flow()) {
            f.save.save(f.scheduler,UUID.randomUUID().toString());var job=f.job();
            var store=new JdbcNeutralEnrichmentInputStore(db.jdbc);var scope=job.scope();
            var original=store.inspect(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),job.inputObservationId(),false).input().rights().getFirst();
            var local=new com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore.Right(original.source(),original.rightsProfileId(),original.rightsProfileDigest(),
                original.effectiveFieldAllowlist().stream().filter(v->!Set.of("externalAlias","observedPlaceUrl").contains(v)).toList(),original.validUntil(),original.retentionDeadline());
            var serp=f.save.inputProfiles().get(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.NAVER_SERP_DISCOVERY).profile()
                .bind(List.of("externalAlias","lotAddress","name","observedPlaceUrl","roadAddress"),Instant.now());
            var link=new com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore.Right(serp.source().name(),serp.rightsProfileId(),serp.rightsProfileDigest(),serp.effectiveFieldAllowlist(),serp.validUntil(),serp.retentionDeadline());
            db.admin.sql("update pinpop.place_observations set observed_place_url='https://map.naver.com/p/entry/place/12345',map_action_evidence_kind='SERP_ADDRESS_BLOCK' where id=:id").param("id",job.inputObservationId()).update();
            for(boolean allowed:List.of(true,false)) {
                var rights=allowed?List.of(local,link):List.of(local);byte[] wire=JSON.writeValueAsBytes(rights);
                db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:json as jsonb),binding_digest=:digest where id=(select rights_id from pinpop.place_observations where id=:id)")
                    .param("json",new String(wire,StandardCharsets.UTF_8)).param("digest",java.security.MessageDigest.getInstance("SHA-256").digest(wire)).param("id",job.inputObservationId()).update();
                var actual=store.inspect(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),job.inputObservationId(),false);
                assertThat(actual.input().covered()).isEqualTo(allowed);
                var batch=store.inspectBatch(scope.ownerId(),scope.dataEpoch(),Map.of(scope.ownerBindingId(),job.inputObservationId()));
                assertThat(batch.get(scope.ownerBindingId()).input().covered()).isEqualTo(allowed);
                var input=f.inputs.read(new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Request(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),job.inputObservationId(),false));
                assertThat(input.state().name()).isEqualTo(allowed?"AVAILABLE":"CAPABILITY_EXPIRED");
            }
            assertThat(f.naverCalls).hasValue(0);
        }
    }
    @Test void sharedPublicCacheStillCollectsEachOwnerAndPurgePreservesPrivateResults()throws Exception {
        try(var a=new Flow();var b=new Flow(Mode.COMPLETE,a)) {
            a.save.prepare();b.save.prepare();
            // Save the later observation first, so the earlier proof adopts that public cache.
            var second=b.save.save(b.scheduler,UUID.randomUUID().toString());b.deliver();
            var first=a.save.save(a.scheduler,UUID.randomUUID().toString());a.deliver();
            assertThat(first.placeId()).isEqualTo(second.placeId());assertThat(first.placeId().version()).isEqualTo(5);
            var ja=a.job();var jb=b.job();
            assertThat(ja.scope().ownerBindingId().version()).isEqualTo(4);
            assertThat(ja.scope().ownerBindingId()).isNotEqualTo(jb.scope().ownerBindingId()).isNotEqualTo(first.placeId());
            assertThat(ja.inputObservationId()).isNotEqualTo(jb.inputObservationId());
            assertThat(a.naverCalls).hasValue(1);assertThat(b.naverCalls).hasValue(1);
            assertThat(db.count("neutral_place_enrichment_jobs")).isEqualTo(2);
            assertThat(db.count("neutral_place_enrichment_snapshots")).isEqualTo(2);
            assertThat(db.admin.sql("select count(distinct public_observation_id) from pinpop.place_observations").query(Long.class).single()).isOne();
            var ai=JSON.readTree(a.images(first.cardId())).path("items").get(0).path("images");
            var bi=JSON.readTree(b.images(second.cardId())).path("items").get(0).path("images");
            assertThat(ai.size()).isEqualTo(2);assertThat(bi.size()).isEqualTo(2);assertThat(ai.toString()).isNotEqualTo(bi.toString());
            assertThat(a.get("/api/v2/saved-place-card-details/"+second.cardId(),true).statusCode()).isEqualTo(404);
            db.adminTx.executeWithoutResult(tx->db.admin.sql("delete from pinpop.naver_public_places").update());
            assertThat(db.count("naver_public_places")).isZero();
            for(var pair:List.of(Map.entry(a,first),Map.entry(b,second))) {
                var detail=JSON.readTree(pair.getKey().detail(pair.getValue().cardId()));
                assertThat(detail.path("enrichment").path("status").asString()).isEqualTo("READY");
                assertThat(detail.path("detail").path("detail").path("place").path("placeId").asString()).isEqualTo(first.placeId().toString());
                assertThat(pair.getKey().save.library(pair.getKey().reader).items().getFirst().displayKeywords()).contains("조용한 분위기");
                assertThat(JSON.readTree(pair.getKey().images(pair.getValue().cardId())).path("items").get(0).path("images").size()).isEqualTo(2);
            }
            a.config.profiles.set(List.of());
            assertThat(JSON.readTree(a.detail(first.cardId())).path("enrichment").isNull()).isTrue();
            assertThat(JSON.readTree(a.images(first.cardId())).path("items").get(0).path("images").size()).isZero();
            assertThat(JSON.readTree(b.detail(second.cardId())).path("enrichment").path("status").asString()).isEqualTo("READY");
            assertThat(JSON.readTree(b.images(second.cardId())).path("items").get(0).path("images").size()).isEqualTo(2);
            assertThat(a.naverCalls).hasValue(1);assertThat(b.naverCalls).hasValue(1);
        }
    }
    @Test void missingParkingUsesOneSearchOneExtractAndDocumentOnlyModelThenKeepsPhotos()throws Exception{
        try(var f=new Flow(Mode.WEB)){
            var saved=f.save.save(f.scheduler,UUID.randomUUID().toString());f.deliver();
            var priced=f.job().calls().stream().filter(c->c.operation()==NeutralEnrichmentCall.Operation.TAVILY_SEARCH||c.operation()==NeutralEnrichmentCall.Operation.TAVILY_EXTRACT_BASIC).toList();
            assertThat(priced).hasSize(2).allSatisfy(c->{assertThat(c.tavilyCredits()).isEqualByComparingTo("1");assertThat(c.actualUsd()).isEqualByComparingTo("0.004");assertThat(c.accountedUsd()).isLessThan(c.reservedUsd());});
            assertThat(f.job().calls().stream().filter(c->c.operation().model())).allSatisfy(c->assertThat(c.actualUsd()).isNull());
            assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.READY);
            assertThat(f.naverCalls).hasValue(1);assertThat(f.searchCalls).hasValue(1);assertThat(f.extractCalls).hasValue(1);
            assertThat(f.job().calls()).extracting(NeutralEnrichmentCall::operation).contains(NeutralEnrichmentCall.Operation.MODEL_WEB).doesNotContain(NeutralEnrichmentCall.Operation.MODEL_SELECTION);
            assertThat(f.job().calls().size()).isLessThanOrEqualTo(6);assertThat(f.job().calls().stream().filter(c->c.operation().model()).count()).isEqualTo(f.modelCalls.get());
            byte[] detail=f.detail(saved.cardId()),images=f.images(saved.cardId());
            var response=JSON.readTree(detail);assertThat(response.path("enrichment").path("description").isNull()).isTrue();
            assertThat(response.path("enrichment").path("facts").toString()).contains("주차 불가");assertThat(f.uploads).hasSize(2);
            assertThat(f.sourceUseCount()).isEqualTo(2);assertThat(f.acks).hasValue(1);
            captureArtifacts("supplemented",saved.cardId(),f.job().scope().dataEpoch(),Map.of("supplemented-detail.json",detail,"supplemented-images.json",images));
        }
    }
    @Test void knownCostOverrunIsDurableAndPreservesNaverFactsAndImagesWithoutFurtherPaidCalls()throws Exception{
        try(var f=new Flow(Mode.WEB_OVERBUDGET)){
            var saved=f.save.save(f.scheduler,UUID.randomUUID().toString());f.deliver();
            var job=f.job();assertThat(job.status()).isEqualTo(NeutralEnrichmentResult.Status.PARTIAL);
            var search=job.calls().stream().filter(c->c.operation()==NeutralEnrichmentCall.Operation.TAVILY_SEARCH).findFirst().orElseThrow();
            assertThat(search.outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.MISCONFIGURED);assertThat(search.actualCallCount()).isOne();
            assertThat(search.tavilyCredits()).isEqualByComparingTo("1");assertThat(search.reservedUsd()).isEqualByComparingTo("0.01");assertThat(search.actualUsd()).isNull();
            assertThat(job.calls().stream().skip(search.ordinal()+1)).isEmpty();assertThat(f.searchCalls).hasValue(1);assertThat(f.extractCalls).hasValue(0);
            assertThat(JSON.readTree(f.detail(saved.cardId())).path("enrichment").path("facts").size()).isGreaterThan(0);assertThat(f.uploads).hasSize(2);assertThat(f.acks).hasValue(1);
            assertThat(f.consumer.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(job.id(),job.requestedAt())).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
            assertThat(f.job().calls()).hasSize(job.calls().size());assertThat(f.searchCalls).hasValue(1);
        }
    }
    @Test void failedSupplementPreservesNaverFactsAndImagesWithoutProviderRetry()throws Exception{
        try(var f=new Flow(Mode.WEB_FAILURE)){
            var saved=f.save.save(f.scheduler,UUID.randomUUID().toString());f.deliver();
            assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.PARTIAL);assertThat(f.searchCalls).hasValue(1);assertThat(f.extractCalls).hasValue(0);
            byte[] detail=f.detail(saved.cardId()),images=f.images(saved.cardId());
            assertThat(f.uploads).hasSize(2);assertThat(JSON.readTree(detail).path("enrichment").path("facts").size()).isGreaterThan(0);
            int calls=f.job().calls().size();var job=f.job();assertThat(f.consumer.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(job.id(),job.requestedAt())).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
            assertThat(f.searchCalls).hasValue(1);assertThat(f.job().calls()).hasSize(calls);assertThat(db.count("neutral_place_enrichment_outbox")).isOne();
            captureArtifacts("partial",saved.cardId(),job.scope().dataEpoch(),Map.of("partial-detail.json",detail,"partial-images.json",images));
        }
    }
    @Test void springNaverOnlyCompositionBindsExistingInputRightsWithoutTavilyOrModel()throws Exception{
        try(var current=currentDatabase();var saved=new NaverEnrichmentSaveFixture(current,true);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            var captured=new AtomicReference<ScheduleNeutralEnrichmentUseCase.Request>();
            var card=saved.save(request->{captured.set(request);return ScheduleNeutralEnrichmentUseCase.Result.NONE;},UUID.randomUUID().toString());
            var request=Objects.requireNonNull(captured.get());
            assertThat(request.ownerBindingId()).isNotEqualTo(saved.reader().read(saved.owner(),card.cardId(),System.nanoTime()+Duration.ofSeconds(10).toNanos()).orElseThrow().placeId());
            var direct=org.mockito.Mockito.mock(DirectPlaceObservationPort.class);
            try(var context=inputComposition(current,coordinator,direct)){
                var input=context.getBean(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.class).read(inputRequest(request));
                assertThat(input.state()).isEqualTo(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.State.AVAILABLE);
                assertThat(input.input().rightsDeadline()).isEqualTo(input.evaluatedAt().plus(Duration.ofHours(24)));
                assertThat(input.input().permitsModel(Set.of("name"))).isFalse();org.mockito.Mockito.verifyNoInteractions(direct);
            }
            assertThat(current.count("neutral_place_enrichment_jobs")).isZero();assertThat(current.count("neutral_place_enrichment_outbox")).isZero();
        }
    }
    @Test void springNaverOnlyCompositionRejectsUnexpiredFiniteLegacyInput()throws Exception{
        try(var saved=new NaverEnrichmentSaveFixture(db);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            assertThat(saved.inputProfiles().values()).isNotEmpty().allSatisfy(c->assertThat(c.profile().validUntil()).isAfter(Instant.now()));
            var captured=new AtomicReference<ScheduleNeutralEnrichmentUseCase.Request>();
            saved.save(request->{captured.set(request);return ScheduleNeutralEnrichmentUseCase.Result.NONE;},UUID.randomUUID().toString());
            var direct=org.mockito.Mockito.mock(DirectPlaceObservationPort.class);
            try(var context=inputComposition(db,coordinator,direct)){
                var input=context.getBean(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.class).read(inputRequest(Objects.requireNonNull(captured.get())));
                assertThat(input.state()).isEqualTo(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.State.CAPABILITY_EXPIRED);
                assertThat(input.input()).isNull();org.mockito.Mockito.verifyNoInteractions(direct);
            }
            assertThat(db.count("neutral_place_enrichment_jobs")).isZero();assertThat(db.count("neutral_place_enrichment_outbox")).isZero();
        }
    }
    static com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Request inputRequest(ScheduleNeutralEnrichmentUseCase.Request request){
        return new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Request(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),request.inputObservationId(),false);
    }
    static org.springframework.context.annotation.AnnotationConfigApplicationContext inputComposition(MapVisitPostgresFixture current,ProviderConcurrencyCoordinator coordinator,DirectPlaceObservationPort direct){
        var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("worker");context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("synthetic",Map.of("pinpop.place-enrichment.naver-direct-worker-enabled","true")));
        context.registerBean(org.springframework.jdbc.core.simple.JdbcClient.class,()->current.jdbc);context.registerBean(JdbcTransactionManager.class,()->new JdbcTransactionManager(current.runtimeData));
        context.registerBean(DirectPlaceObservationPort.class,()->direct);context.registerBean(ProviderConcurrencyCoordinator.class,()->coordinator);
        context.register(com.pinpop.placeidentity.bootstrap.NeutralEnrichmentInputConfiguration.WorkerComposition.class,com.pinpop.placeenrichment.bootstrap.neutral.NaverDirectEnrichmentWorkerConfiguration.class,
            com.pinpop.recommendation.bootstrap.RecommendationRetentionConfiguration.WorkerComposition.class);
        try{
            context.refresh();assertThat(context.getBeansOfType(TavilyEndpoint.class)).isEmpty();assertThat(context.getBeansOfType(RunStructuredPromptUseCase.class)).isEmpty();assertThat(context.getBean(NeutralEnrichmentExecutionPort.class).ready()).isTrue();return context;
        }catch(RuntimeException|Error failed){context.close();throw failed;}
    }
    @Test void successorNeedsStaleLeafAndNewAdoptedObservationAndConcurrentRequestsCreateOnlyOne()throws Exception{
        try(var f=new Flow();var executor=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var initial=f.save.save(f.scheduler,UUID.randomUUID().toString());var root=f.job();
            var claim=f.tx.write(()->f.repository.claimDue(root.id(),UUID.randomUUID(),UUID.randomUUID()).orElseThrow());
            f.tx.write(()->f.repository.reserveCall(root.id(),claim.processingFence(),claim.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(f.config.original.getFirst())));
            f.save.prepare();f.save.save(f.scheduler,UUID.randomUUID().toString());assertThat(db.count("neutral_place_enrichment_jobs")).isOne();
            assertThat(f.tx.write(()->f.repository.persist(root.id(),claim.processingFence(),claim.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.SKIPPED,NeutralEnrichmentResult.Reason.STALE_TARGET,null)))).isTrue();
            var request=new AtomicReference<com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Request>();
            f.save.prepare();f.save.save(value->{request.set(value);return f.scheduler.schedule(value);},UUID.randomUUID().toString());
            assertThat(request.get().inputObservationId()).isNotEqualTo(root.inputObservationId());assertThat(request.get().newlyAdoptedObservation()).isFalse();
            assertThat(db.count("neutral_place_enrichment_jobs")).isOne();
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:id").param("id",initial.cardId()).update();
            f.save.prepare();f.save.save(value->{request.set(value);return f.scheduler.schedule(value);},UUID.randomUUID().toString());
            assertThat(request.get().newlyAdoptedObservation()).isFalse();assertThat(db.count("neutral_place_enrichment_jobs")).isOne();
            f.save.category("음식점>한식");f.save.prepare();
            var changed=f.save.save(value->{request.set(value);return com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result.NONE;},UUID.randomUUID().toString());
            assertThat(changed.outcome().name()).isEqualTo("ALREADY_SAVED");assertThat(request.get().rootEligible()).isFalse();
            assertThat(request.get().newlyAdoptedObservation()).isTrue();
            var start=new java.util.concurrent.CountDownLatch(1);var futures=new ArrayList<java.util.concurrent.Future<com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result>>();
            for(int i=0;i<2;i++)futures.add(executor.submit(()->{start.await();return f.tx.write(()->f.scheduler.schedule(request.get()));}));start.countDown();
            var outcomes=new ArrayList<com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result>();for(var future:futures)outcomes.add(future.get(10,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result.CREATED,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase.Result.EXISTING);
            var child=f.job();assertThat(child.generation()).isEqualTo(1);assertThat(child.predecessorJobId()).isEqualTo(root.id());assertThat(child.calls()).isEmpty();assertThat(db.count("neutral_place_enrichment_jobs")).isEqualTo(2);
            assertThat(f.repository.find(root.id(),false).orElseThrow().calls()).hasSize(1);assertThat(f.repository.find(root.id(),false).orElseThrow().pins()).isEqualTo(root.pins());
            assertThat(f.tx.write(()->f.repository.persist(root.id(),claim.processingFence(),claim.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.INTERNAL_FAILURE,f.repository.databaseNow())))).isFalse();
            f.save.prepare();f.save.save(f.scheduler,UUID.randomUUID().toString());assertThat(db.count("neutral_place_enrichment_jobs")).isEqualTo(2);
            db.admin.sql("delete from pinpop.place_observations where id=:id").param("id",root.inputObservationId()).update();assertThat(f.repository.find(child.id(),false)).isPresent();assertThat(f.repository.latestJob(child.scope()).orElseThrow().id()).isEqualTo(child.id());
        }
    }
    @Test void imageDownloadFailureCannotRollbackReadyInformationOrRequestProviderAgain()throws Exception{
        try(var f=new Flow(Mode.IMAGE_FAILURE)){
            var saved=f.save.save(f.scheduler,UUID.randomUUID().toString());f.deliver();assertThat(f.job().status()).isEqualTo(NeutralEnrichmentResult.Status.READY);assertThat(f.uploads).isEmpty();assertThat(f.acks).hasValue(1);
            byte[] detail=f.detail(saved.cardId()),imageResponse=f.images(saved.cardId());
            var images=JSON.readTree(imageResponse).path("items").get(0);assertThat(images.path("status").asString()).isEqualTo("FAILED");assertThat(images.path("images").size()).isZero();
            var job=f.job();f.consumer.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(job.id(),job.requestedAt()));assertThat(f.naverCalls).hasValue(1);assertThat(f.imageGets).hasValue(2);
            captureArtifacts("image-failed",saved.cardId(),job.scope().dataEpoch(),Map.of("image-failed-detail.json",detail,"image-failed-images.json",imageResponse));
        }
    }
    @Test void currentV5PrivateAdmissionCannotSendQueryOnlyCandidateInputToGemini()throws Exception{
        try(var f=new Flow(Mode.JOINT_DENIED)){
            var card=f.save.save(f.scheduler,UUID.randomUUID().toString());assertThat(f.job().pins().parserVersion()).isEqualTo(NeutralEnrichmentPins.CURRENT_PARSER);
            f.deliver();assertThat(f.executedParser.get()).isEqualTo(com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V5);
            assertThat(f.naverCalls).hasValue(2);assertThat(f.modelCalls).hasValue(0);assertThat(f.searchCalls).hasValue(0);
            assertThat(f.job().calls()).extracting(NeutralEnrichmentCall::operation).containsExactly(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP);
            assertThat(JSON.readTree(f.detail(card.cardId())).path("enrichment").path("facts").size()).isZero();
            assertThat(JSON.readTree(f.reviewDetail(card.cardId())).required("fieldSummaries").size()).isZero();
        }
    }
    /** A permitted synthetic adapter result exercises private persistence/readers.
     * This does not dispatch the private query-only candidate through the Worker;
     * currentV5PrivateAdmissionCannotSendQueryOnlyCandidateInputToGemini keeps that boundary. */
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={-1,0,1,3,16})
    void structuredAdapterResultReachesPrivateSnapshotOwnerHttpAndNativeArtifact(int keywordCount)throws Exception{
        try(var f=new Flow(Mode.V5_READER)){
            var card=f.save.save(f.scheduler,UUID.randomUUID().toString());var pending=f.job();
            assertThat(pending.pins().parserVersion()).isEqualTo(NeutralEnrichmentPins.CURRENT_PARSER);
            var fixture=new NaverMinimalModelAdapterTest();fixture.setup();var modelGets=new AtomicInteger();var modelFailure=new AtomicReference<Throwable>();
            f.server.createContext("/reader-model",exchange->{
                modelGets.incrementAndGet();
                try{var input=JSON.readTree(exchange.getRequestBody().readAllBytes());
                    respond(exchange,200,ReviewFlowModelFixture.reply(input,keywordCount).getBytes(StandardCharsets.UTF_8),"application/json");}
                catch(RuntimeException|AssertionError failure){modelFailure.set(failure);respond(exchange,500,new byte[0],"application/json");}
            });
            RunStructuredPromptUseCase model=command->{
                assertThat(command.profile().profileVersion()).isEqualTo("naver-written-review-keywords.v4");
                try{
                    var wire=command.input().text().substring("UNTRUSTED_SOURCE_DATA_JSON\n".length());
                    var reply=f.http.send(HttpRequest.newBuilder(f.origin.resolve("/reader-model")).timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.ofString(wire)).build(),HttpResponse.BodyHandlers.ofString());
                    assertThat(reply.statusCode()).as("synthetic model fixture failure: %s",modelFailure.get()).isEqualTo(200);
                    assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator()
                        .validate(command.profile().acceptanceSchemaJson(),reply.body()).name()).isEqualTo("CONFORMS");
                    return NeutralEnrichmentModelAdapterTest.success(reply.body());
                }catch(IOException|InterruptedException failure){throw new AssertionError(failure);}
            };
            var target=new com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile(
                new com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target("샘플카페","서울특별시 중구 세종대로 1",null,null,Instant.now().truncatedTo(ChronoUnit.SECONDS)),null);
            var state=new com.pinpop.placeenrichment.domain.mapfirst.NaverJointPracticalCompletion(true);
            com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Selection selected;
            try(var evidence=f.jointFixture.adapter.collect(target,Set.copyOf(f.config.original.getFirst().fieldAllowlist()),Duration.ofSeconds(15),fixture.reservation,
                    com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V5)){
                var adapter=new NeutralMinimalModelAdapter(model,new ModelInferenceSession(){},fixture.admission,fixture.access,
                    com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V5);
                var output=adapter.prepareNaver(new NaverMinimalModelPort.NaverInput(
                    new NaverJointModelPort.TargetInput("샘플카페","서울특별시 중구 세종대로 1",null,null),evidence,
                    com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.FIELDS,true,false)).invoke(fixture.reservation);
                var stamps=new LinkedHashMap<String,com.pinpop.placeenrichment.domain.mapfirst.NeutralWebProjection.SourceStamp>();
                evidence.documents().forEach(doc->stamps.put(doc.sourceId(),new com.pinpop.placeenrichment.domain.mapfirst.NeutralWebProjection.SourceStamp(
                    NeutralEnrichmentResult.RetrievalMethod.NAVER_DIRECT_HTTP,doc.origin(),doc.pageDigest(),doc.observedAt(),null)));
                state.minimal(output,stamps,NaverDirectIdentity.queryAddress(target.target()),evidence.selectedId(),f.config.original.getFirst(),f.repository.databaseNow(),true,true,(event,count)->{});
                selected=com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.selectJoint(evidence.photoSources(),List.of(),List.of());
            }
            var result=state.finish(f.repository.databaseNow(),null);
            assertThat(result.fieldSummaries()).hasSize(4);assertThat(result.keywords()).hasSize(Math.max(0,keywordCount));
            if(keywordCount<0){
                assertThat(result.practicalDetails().fields()).isEmpty();
                assertThat(result.facts()).hasSize(4);
                assertThat(result.fields().values()).allSatisfy(field->assertThat(field.status().name()).isEqualTo("PARTIAL"));
            }else assertThat(result.practicalDetails().fields().get(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE)).hasSize(4);
            var claim=f.tx.write(()->f.repository.claimDue(pending.id(),UUID.randomUUID(),UUID.randomUUID()).orElseThrow());
            f.tx.write(()->f.repository.reserveCall(claim.id(),claim.processingFence(),claim.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,f.config.original));
            assertThat(f.tx.write(()->f.repository.persist(claim.id(),claim.processingFence(),claim.processingToken(),UUID.randomUUID(),result))).isTrue();
            assertThat(f.repository.snapshot(claim.id()).orElseThrow().result().practicalDetails()).isEqualTo(result.practicalDetails());
            try(selected){ReflectionTestUtils.invokeMethod(f.consumer,"collectImages",f.job(),selected);}
            assertThat(f.uploads).hasSize(3);assertThat(f.imageGets).hasValue(3);
            var detail=f.reviewDetail(card.cardId());var response=JSON.readTree(detail);
            if(keywordCount<0){
                assertThat(response.path("practicalDetails").size()).isZero();
                assertThat(response.path("enrichment").isNull()).isFalse();
                assertThat(response.path("enrichment").path("facts").size()).isEqualTo(4);
            }else{
                assertThat(response.path("practicalDetails").path("PRICE").size()).isEqualTo(4);
                assertThat(response.path("practicalDetails").path("PRICE").get(3).path("priceText").asString()).isEqualTo("L 7.5");
                assertThat(response.path("enrichment").path("facts").toString()).contains("추가 샷 500원");
            }
            assertThat(response.path("fieldSummaries").size()).isEqualTo(4);assertThat(response.path("enrichment").path("keywords").size()).isEqualTo(Math.max(0,keywordCount));
            assertThat(response.toString()).doesNotContain("SELECTED_LABEL_SENTINEL","STAT_LABEL_SENTINEL","MERCHANT_TAG_SENTINEL","PRIVATE_REVIEW_AUTHOR","keywordPolicyVersion","mobilePlaceBody");
            assertThat(java.util.stream.StreamSupport.stream(response.path("enrichment").path("keywords").spliterator(),false).map(node->node.required("text").asString()).toList()).containsExactlyElementsOf(result.keywords().stream().map(com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot.Keyword::text).toList());
            assertThat(modelGets).hasValue(1);assertThat(f.modelCalls).hasValue(0);assertThat(f.searchCalls).hasValue(0);
            if(keywordCount==16){
                var imageResponse=f.images(card.cardId());var files=new LinkedHashMap<String,byte[]>();
                files.put("structured-detail.json",detail);files.put("structured-images.json",imageResponse);
                var current=f.imageRepository.current(claim.scope().ownerId(),claim.scope().dataEpoch(),List.of(claim.scope().ownerBindingId())).get(claim.scope().ownerBindingId());
                assertThat(current.images()).hasSize(3);
                for(var image:current.images()){var bytes=f.uploads.get(image.objectKey());assertThat(bytes).isNotEmpty();files.put(image.id()+".webp",bytes);}
                captureArtifacts("structured-reader",card.cardId(),claim.scope().dataEpoch(),files);
            }
        }
    }
    enum Mode { COMPLETE, WEB, WEB_FAILURE, WEB_OVERBUDGET, IMAGE_FAILURE, JOINT_DENIED, V5_READER }
    static final class Config implements NeutralEnrichmentConfigurationPort{
        final List<EnrichmentSourceProfile> original;final AtomicReference<List<EnrichmentSourceProfile>> profiles;final NeutralEnrichmentBudget budget;
        Config(){this(false);}
        Config(boolean includeWeb){this(includeWeb,false);}
        Config(boolean includeWeb,boolean readerFixture){
            Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
            var directProfile=new EnrichmentSourceProfile(Source.NAVER_PUBLIC_HTML,"flow","account","app","synthetic-permission","a".repeat(64),now.minusSeconds(60),now.plusSeconds(7200),now.plusSeconds(10800),"delete-after-test",
                Arrays.stream(Capability.values()).filter(c->c!=Capability.RECOMMENDATION_PUBLIC_INPUT).sorted(Comparator.comparing(Enum::name)).toList(),(readerFixture?List.of("address","businessHours","category","htmlDocument","keywords","menus","name","parking","photoCandidates","prices"):List.of("address","businessHours","category","keywords","menus","name","parking","photoCandidates","prices")),List.of("address","name"),List.of("description","keywords"));
            original=includeWeb?List.of(directProfile,new EnrichmentSourceProfile(Source.TAVILY_WEB,"web-flow","account","app","synthetic-permission","b".repeat(64),now.minusSeconds(60),now.plusSeconds(7200),now.plusSeconds(10800),"delete-after-test",Arrays.stream(Capability.values()).filter(c->c!=Capability.RECOMMENDATION_PUBLIC_INPUT).sorted(Comparator.comparing(Enum::name)).toList(),directProfile.fieldAllowlist(),List.of("address","missingFields","name","selectedUrls"),List.of("description","keywords"))):List.of(directProfile);
            profiles=new AtomicReference<>(original);var caps=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())caps.put(op,new BigDecimal("0.01"));
            budget=new NeutralEnrichmentBudget("budget.v1","synthetic-price",now.plusSeconds(3600),new BigDecimal("0.50"),caps,"gemini-3.5-flash-lite",8192,"MINIMAL");
        }
        public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean queryEnabled(){return true;}
        public List<EnrichmentSourceProfile> profiles(){return profiles.get();}public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(budget);}
    }
    static final class Flow implements AutoCloseable{
        final NaverEnrichmentSaveFixture save;final Config config;
        final JdbcTransactionManager manager=new JdbcTransactionManager(db.runtimeData);
        final NeutralEnrichmentTransactions tx=new NeutralEnrichmentTransactions(){
            public <T>T read(Supplier<T> work){return execute(work,true);}public <T>T write(Supplier<T> work){return execute(work,false);}
            private <T>T execute(Supplier<T> work,boolean read){var t=new TransactionTemplate(manager);t.setReadOnly(read);t.setTimeout(2);if(read)t.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);return t.execute(s->work.get());}
        };
        final JdbcNeutralEnrichmentRepository repository=new JdbcNeutralEnrichmentRepository(db.jdbc);
        final JdbcNeutralImageRepository imageRepository=new JdbcNeutralImageRepository(db.jdbc,TransactionSynchronizationManager::isActualTransactionActive);
        final NeutralEnrichmentCatalogReadiness catalog=new NeutralEnrichmentCatalogReadiness(db.jdbc);
        final NeutralEnrichmentInputService inputs;
        final ScheduleNeutralEnrichmentService scheduler;
        final JointNaverLoopbackFixture jointFixture;
        final BoundedProviderConcurrencyCoordinator coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
        final ProcessImageCodec codec=new ProcessImageCodec();final HttpClient http=HttpClient.newHttpClient();
        final HttpServer server;final URI origin;final AtomicInteger naverCalls=new AtomicInteger(),imageGets=new AtomicInteger(),acks=new AtomicInteger(),searchCalls=new AtomicInteger(),extractCalls=new AtomicInteger(),modelCalls=new AtomicInteger();
        final Map<String,byte[]> uploads=new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicReference<com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion> executedParser=new java.util.concurrent.atomic.AtomicReference<>();
        final ConsumeNeutralEnrichmentService consumer;final ReadNeutralEnrichmentService reader;final MockMvc mvc;
        Flow()throws Exception{this(Mode.COMPLETE);}
        Flow(Mode mode)throws Exception{this(mode,null);}
        Flow(Mode mode,Flow existing)throws Exception{
            save=new NaverEnrichmentSaveFixture(db,existing==null?null:existing.save);
            inputs=new NeutralEnrichmentInputService(new JdbcNeutralEnrichmentInputStore(db.jdbc),save::inputProfiles,Clock.systemUTC());
            config=new Config(mode==Mode.WEB||mode==Mode.WEB_FAILURE||mode==Mode.WEB_OVERBUDGET,mode==Mode.V5_READER);
            // Existing V1/V2 execution fixtures keep their saved tuple. Current admission is separately tested below.
            NeutralEnrichmentSchedulingPort schedules=mode==Mode.JOINT_DENIED||mode==Mode.V5_READER?repository:command->{
                var p=command.pins();var legacy=new NeutralEnrichmentPins(p.policyVersion(),NeutralEnrichmentPins.LEGACY_V2_PARSER,NeutralEnrichmentPins.IMAGE,NeutralEnrichmentPins.DESCRIPTION,p.inputRightsDeadline(),p.prospectiveAuthorizations(),p.budget());
                return repository.schedule(new NeutralEnrichmentSchedulingPort.ScheduleCommand(command.jobId(),command.outboxId(),command.scope(),command.inputObservationId(),legacy,command.newlyAdoptedObservation()));
            };
            scheduler=new ScheduleNeutralEnrichmentService(config,inputs,repository,schedules,new JdbcNeutralEnrichmentAdmission(db.jdbc),catalog::isReady,catalog::isCurrentParserReady);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
            String html=Files.readString(Path.of("src/test/resources/placeenrichment/naver-direct-v1/list-complete.html"))
                .replace("합성카페 성수점","샘플카페").replace("서울특별시 성동구 예시로 7","서울특별시 중구 세종대로 1").replace("서울 성동구 성수동 1-1","서울특별시 중구 태평로1가 1");
            String selectedHtml=mode==Mode.COMPLETE||mode==Mode.IMAGE_FAILURE||mode==Mode.V5_READER?html:html.replace("\"parkingInfo\":{\"description\":\"주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.\",\"basicParking\":null,\"valetParking\":null},","");
            server.createContext("/naver",exchange->{naverCalls.incrementAndGet();respond(exchange,200,selectedHtml.getBytes(StandardCharsets.UTF_8),"text/html;charset=UTF-8");});
            byte[] mobileHtml=(mode==Mode.V5_READER?ReviewFlowModelFixture.mobile(JointFlowModelFixture.mobile(true)):JointFlowModelFixture.mobile(true)).getBytes(StandardCharsets.UTF_8);server.createContext("/restaurant/101/home",exchange->{naverCalls.incrementAndGet();respond(exchange,200,mobileHtml,"text/html;charset=UTF-8");});
            jointFixture=new JointNaverLoopbackFixture(origin);
            String webText="샘플카페\n서울특별시 중구 세종대로 1\n주차 불가";
            server.createContext("/search",exchange->{searchCalls.incrementAndGet();var request=JSON.readTree(exchange.getRequestBody().readAllBytes());assertThat(request.path("max_results").asInt()).isEqualTo(10);assertThat(request.path("query").asString()).contains("주차").doesNotContain("운영시간");
                respond(exchange,mode==Mode.WEB_FAILURE?503:200,mode==Mode.WEB_FAILURE?new byte[0]:JSON.writeValueAsBytes(Map.of("results",List.of(Map.of("url","https://blog.naver.com/fixture/123","title","샘플카페","content",webText,"score",0.9)),"usage",Map.of("credits",1))),"application/json");});
            server.createContext("/extract",exchange->{extractCalls.incrementAndGet();var request=JSON.readTree(exchange.getRequestBody().readAllBytes());assertThat(request.path("urls").size()).isOne();
                respond(exchange,200,JSON.writeValueAsBytes(Map.of("results",List.of(Map.of("url","https://blog.naver.com/fixture/123","raw_content",webText)),"failed_results",List.of(),"usage",Map.of("credits",1))),"application/json");});
            server.createContext("/model",exchange->{modelCalls.incrementAndGet();var request=JSON.readTree(exchange.getRequestBody().readAllBytes());assertThat(request.has("target")).isFalse();
                String result=request.has("items")?"{\"sentences\":[]}":request.path("requestedFields").toString().contains("PARKING")?"{\"facts\":[{\"field\":\"PARKING\",\"value\":\"주차 불가\",\"evidence\":[{\"sourceId\":\"web-0\",\"quote\":\"주차 불가\"}]}],\"conflicts\":[]}":"{\"facts\":[],\"conflicts\":[]}";
                respond(exchange,200,result.getBytes(StandardCharsets.UTF_8),"application/json");});
            server.createContext("/image",exchange->{imageGets.incrementAndGet();if(mode==Mode.IMAGE_FAILURE){respond(exchange,503,new byte[0],"text/plain");return;}var image=new java.awt.image.BufferedImage(640,480,java.awt.image.BufferedImage.TYPE_INT_RGB);var g=image.createGraphics();g.setColor(mode==Mode.V5_READER?new java.awt.Color(exchange.getRequestURI().getQuery().hashCode()):exchange.getRequestURI().getQuery().contains("cake")?java.awt.Color.RED:java.awt.Color.BLUE);g.fillRect(0,0,640,480);g.dispose();var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",out);respond(exchange,200,out.toByteArray(),"image/png");});
            server.createContext("/object",exchange->{String key=exchange.getRequestURI().getPath().substring("/object/".length());uploads.put(key,exchange.getRequestBody().readAllBytes());respond(exchange,200,new byte[0],"application/json");});
            DirectPlaceObservationPort direct=new DirectPlaceObservationPort(){
                public com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation observe(
                        com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation){
                    return observe(target,fields,remaining,reservation,com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V1);
                }
                public com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation observe(
                        com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation,
                        com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version){
                executedParser.set(version);
                try{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();reservation.beforeDispatch();
                    byte[] bytes=http.send(HttpRequest.newBuilder(origin.resolve("/naver")).timeout(remaining).GET().build(),HttpResponse.BodyHandlers.ofByteArray()).body();
                    var result=new NaverPublicPlaceParser().parse(new String(bytes,StandardCharsets.UTF_8),target,Instant.now().truncatedTo(ChronoUnit.SECONDS),NaverDirectIdentity.searchUri(target.target()),fields,version);
                    reservation.complete(new NeutralEnrichmentCallAccess.Observation(NeutralEnrichmentCall.Outcome.SUCCEEDED,1,1,null,null,null,null,null,1,bytes.length,bytes.length));return result;
                }catch(IOException|InterruptedException failure){throw new AssertionError(failure);}
                }
            };
            var collector=new NeutralImageCollectionAdapter(imageRepository,new NeutralImageTransactions(manager),()->new NeutralImageCollectionAdapter.Resources((image,budget)->{
                try{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();var body=http.send(HttpRequest.newBuilder(origin.resolve("/image?file="+URLEncoder.encode(image.getPath(),StandardCharsets.UTF_8))).timeout(budget).GET().build(),HttpResponse.BodyHandlers.ofByteArray()).body();return codec.encode(body,budget);}catch(IOException|InterruptedException failure){throw new AssertionError(failure);}
            },(key,bytes,budget)->{
                try{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();assertThat(job().terminal()).isTrue();assertThat(http.send(HttpRequest.newBuilder(origin.resolve("/object/"+key)).timeout(budget).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);}catch(IOException|InterruptedException failure){throw new AssertionError(failure);}
            }));
            RunStructuredPromptUseCase model=command->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();assertThat(command.input().text()).doesNotContain("PRIVATE_NAME_SENTINEL");
                long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
                try(var stage=((StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(command.admissionLease(),ProviderStage.GEMINI,deadline,()->false))).lease()){
                    stage.bindExecutionOwner();stage.recordDispatch(1);String body=command.input().text().substring(command.input().text().indexOf('\n')+1);
                    var response=http.send(HttpRequest.newBuilder(origin.resolve("/model")).POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());stage.complete("SUCCEEDED","NONE");
                    return NeutralEnrichmentModelAdapterTest.success(response.body());
                }catch(IOException|InterruptedException failure){throw new AssertionError(failure);}
            };
            var worker=mode==Mode.COMPLETE||mode==Mode.IMAGE_FAILURE?new NeutralEnrichmentWorkerAdapter(direct,null,null,null,null,coordinator):new NeutralEnrichmentWorkerAdapter(direct,new DirectPlaceEvidencePort(){
                public com.pinpop.placeenrichment.domain.mapfirst.NaverJointEvidence collect(com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration budget,NeutralEnrichmentCallAccess.Reservation reservation){return collect(target,fields,budget,reservation,com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V3);}
                public com.pinpop.placeenrichment.domain.mapfirst.NaverJointEvidence collect(com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration budget,NeutralEnrichmentCallAccess.Reservation reservation,com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version){executedParser.set(version);return jointFixture.adapter.collect(target,fields,budget,reservation,version);}
            },new TavilyEndpoint(origin,null),new JdkTavilyHttpTransport(http),model,()->new ModelInferenceReadiness.Ready(new ModelInferenceSession(){}),coordinator);
            var priceRows=List.of("search","extract").stream().map(operation->Map.of("version",config.budget.priceRevision(),"effectiveFrom",Instant.now().minusSeconds(86400).toString(),"provider","tavily","operation",operation,"model","none","unit","credit","usdPerUnit",mode==Mode.WEB_OVERBUDGET?"0.032":"0.004","sourceUrl","https://fixture.test/prices","basis","account_configured")).toList();
            var priceBook=com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook.parse(JSON.writeValueAsBytes(Map.of("schemaVersion",1,"prices",priceRows)));
            var cost=new com.pinpop.placeenrichment.bootstrap.neutral.NeutralEnrichmentUsageCostAdapter(new com.pinpop.opsobservability.application.service.CalculateProviderUsageCostService(priceBook));
            consumer=new ConsumeNeutralEnrichmentService(repository,repository,tx,new NeutralEnrichmentAuthority(inputs,config,repository),worker,collector,NeutralEnrichmentObserver.noop(),cost);
            ReadNeutralPlaceImagesUseCase imageReader=(owner,epoch,ids)->{
                var result=new LinkedHashMap<UUID,ReadNeutralPlaceImagesUseCase.Current>();imageRepository.current(owner,epoch,ids).forEach((id,v)->result.put(id,new ReadNeutralPlaceImagesUseCase.Current(v.status().name(),v.jobId(),v.inputObservationId(),v.retentionDeadline(),v.sourceUseIds(),v.images().stream().map(a->new ReadNeutralPlaceImagesUseCase.Asset(a.id(),a.objectKey(),a.order(),a.width(),a.height())).toList())));return Map.copyOf(result);
            };
            reader=new ReadNeutralEnrichmentService(config,catalog::queryReady,repository,inputs,tx,imageReader,Clock.systemUTC());save.reader().withEnrichment(reader);
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",save.reader());
            var detail=new SavedPlaceCardDetailV3Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV3UseCase.class),ignored->save.owner());ReflectionTestUtils.invokeMethod(detail,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));
            var card=new SavedPlaceCardDetailV2Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV2UseCase.class),ignored->save.owner());ReflectionTestUtils.invokeMethod(card,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));
            var images=new PlaceImageBatchController(q->PlaceImageBatch.Rejected.UNAVAILABLE,new QueryNeutralPlaceImagesService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralImageOwnerStore(db.jdbc),save.access(),reader,"https://images.pinpop.test"));
            mvc=MockMvcBuilders.standaloneSetup(detail,card,images).build();
            server.createContext("/api/",exchange->{
                try{var request=MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(exchange.getRequestMethod()),exchange.getRequestURI()).content(exchange.getRequestBody().readAllBytes())
                    .principal(new UsernamePasswordAuthenticationToken(new PlaceImageBatch.Principal(save.owner()),null,List.of()));
                    exchange.getRequestHeaders().forEach((key,values)->values.forEach(v->request.header(key,v)));
                    var response=mvc.perform(request).andReturn().getResponse();exchange.getResponseHeaders().set("Cache-Control",response.getHeader("Cache-Control"));respond(exchange,response.getStatus(),response.getContentAsByteArray(),response.getContentType());
                }catch(Exception failure){respond(exchange,500,"fixture failure".getBytes(StandardCharsets.UTF_8),"text/plain");}
            });server.start();
        }
        long sourceUseCount(){return db.count("neutral_place_enrichment_source_uses");}
        NeutralEnrichmentJob job(){var id=db.admin.sql("select id from pinpop.neutral_place_enrichment_jobs where owner_id=:owner order by generation desc limit 1").param("owner",save.owner()).query(UUID.class).single();return repository.find(id,false).orElseThrow();}
        void deliver()throws Exception{
            try(var publisher=new RabbitPlaceEnrichmentPublisher(connections)){
                assertThat(job().scope().ownerId()).isEqualTo(save.owner());
                var relay=new NeutralEnrichmentOutboxRelayService(repository,tx,publisher).runOnce();assertThat(relay.published()).as(relay.toString()).isOne();
                var ready=new PlaceEnrichmentConsumerReadiness();PlaceEnrichmentConsumerPrerequisites prerequisites=PlaceEnrichmentConsumerPrerequisites.Check::up;
                var listener=new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(),consumer,new ManualPlaceEnrichmentDelivery(),prerequisites,ready,new PlaceEnrichmentConsumerHoldRecovery(prerequisites,ready,d->{}),ObservePlaceEnrichmentConsumerUseCase.noop());
                try(var connection=connections.createConnection();var channel=connection.createChannel(false)){
                    var delivery=channel.basicGet(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE,false);assertThat(delivery).isNotNull();
                    assertThat(JSON.readTree(delivery.getBody()).propertyNames()).containsExactlyInAnyOrder("schemaVersion","jobId","profile","requestedAt");
                    var guarded=(com.rabbitmq.client.Channel)java.lang.reflect.Proxy.newProxyInstance(com.rabbitmq.client.Channel.class.getClassLoader(),new Class<?>[]{com.rabbitmq.client.Channel.class},(proxy,method,args)->{
                        if(method.getName().equals("basicAck")){assertThat(job().terminal()).as("commit before ACK").isTrue();acks.incrementAndGet();}
                        if(method.getName().equals("basicNack"))throw new AssertionError("unexpected HOLD: "+job().status());
                        try{return method.invoke(channel,args);}catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
                    });
                    listener.receive(new Message(delivery.getBody(),new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(delivery.getProps(),delivery.getEnvelope(),"UTF-8")),guarded);
                    assertThat(channel.queueDeclarePassive(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount()).isZero();
                }
            }
        }
        HttpResponse<byte[]> get(String path,boolean contract)throws Exception{var request=HttpRequest.newBuilder(origin.resolve(path)).header("X-PinPop-Enrichment-Projection","naver-direct-v1").timeout(Duration.ofSeconds(5));if(contract)request.header("X-PinPop-Place-Contract","neutral-v2");return http.send(request.GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
        byte[] reviewDetail(UUID card)throws Exception{var response=http.send(HttpRequest.newBuilder(origin.resolve("/api/v2/saved-place-card-details/"+card)).header("X-PinPop-Place-Contract","neutral-v2").header("X-PinPop-Enrichment-Projection","naver-direct-v2").GET().build(),HttpResponse.BodyHandlers.ofByteArray());assertThat(response.statusCode()).isEqualTo(200);return response.body();}
        byte[] detail(UUID card)throws Exception{var response=get("/api/v2/saved-place-card-details/"+card,true);assertThat(response.statusCode()).as(new String(response.body(),StandardCharsets.UTF_8)).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");return response.body();}
        HttpResponse<byte[]> postImages(List<UUID> cards,boolean contract)throws Exception{var request=HttpRequest.newBuilder(origin.resolve(PlaceImageBatchController.PATH)).header("Content-Type","application/json").timeout(Duration.ofSeconds(5));if(contract)request.header("X-PinPop-Place-Contract","neutral-v2");return http.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(Map.of("cardIds",cards)))).build(),HttpResponse.BodyHandlers.ofByteArray());}
        byte[] images(UUID card)throws Exception{var response=postImages(List.of(card),true);assertThat(response.statusCode()).as(new String(response.body(),StandardCharsets.UTF_8)).isEqualTo(200);return response.body();}
        public void close(){server.stop(0);((java.util.concurrent.ExecutorService)server.getExecutor()).shutdownNow();jointFixture.close();codec.close();coordinator.close();http.close();save.close();}
    }
    static void respond(com.sun.net.httpserver.HttpExchange exchange,int status,byte[] bytes,String type)throws IOException{if(type!=null)exchange.getResponseHeaders().set("Content-Type",type);exchange.sendResponseHeaders(status,bytes.length==0?-1:bytes.length);exchange.getResponseBody().write(bytes);exchange.close();}
    record ScenarioArtifacts(UUID cardId,UUID dataEpoch,Map<String,byte[]> files){}
    static void captureArtifacts(String scenario,UUID card,UUID epoch,Map<String,byte[]> files){
        assertThat(ARTIFACTS.putIfAbsent(scenario,new ScenarioArtifacts(card,epoch,Map.copyOf(files)))).isNull();
    }
    static String git(String... arguments)throws Exception{
        var command=new ArrayList<>(List.of("git"));command.addAll(List.of(arguments));
        var process=new ProcessBuilder(command).redirectErrorStream(true).start();String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();
        if(process.waitFor()!=0)throw new AssertionError("source identity unavailable");return output;
    }
    static void writeArtifacts()throws Exception{
        String sha=git("rev-parse","HEAD");if(!sha.matches("[0-9a-f]{40}"))throw new AssertionError("source identity unavailable");
        var scenarios=new TreeMap<String,Object>();var files=new TreeMap<String,String>();
        for(var entry:ARTIFACTS.entrySet()){
            var scenario=entry.getValue();
            for(var file:scenario.files().entrySet()){
                Files.write(ARTIFACT_DIRECTORY.resolve(file.getKey()),file.getValue());
                files.put(file.getKey(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(file.getValue())));
            }
            scenarios.put(entry.getKey(),Map.of("cardId",scenario.cardId(),"dataEpoch",scenario.dataEpoch(),"files",scenario.files().keySet().stream().sorted().toList()));
        }
        var manifest=new LinkedHashMap<String,Object>();manifest.put("schemaVersion","naver-direct-flow-fixture.v1");manifest.put("runId",UUID.randomUUID().toString());manifest.put("sourceSha",sha);
        manifest.put("sourceDirty",!git("status","--porcelain","--untracked-files=all").isEmpty());manifest.put("generatedAt",Instant.now().toString());
        manifest.put("scenarios",scenarios);manifest.put("files",files);manifest.put("transport","loopback-synthetic-with-production-parser-and-codec");
        Files.write(ARTIFACT_DIRECTORY.resolve("manifest.json"),JSON.writeValueAsBytes(manifest));
    }
}
