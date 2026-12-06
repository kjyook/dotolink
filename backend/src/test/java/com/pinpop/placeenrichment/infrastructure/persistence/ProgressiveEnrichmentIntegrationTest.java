package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.Content;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore.Link;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralImageOwnerStore;
import com.pinpop.savedplacecard.application.service.neutral.SharedSavedPlaceEnrichmentService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.storage.LocalSharedImageObjectStore;
import com.pinpop.placeimage.infrastructure.storage.SharedImageWorkloadCredentials.Role;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProgressiveEnrichmentIntegrationTest {
    private final EnrichmentBatchThroughputIntegrationTest f = new EnrichmentBatchThroughputIntegrationTest();

    @BeforeAll void start() throws Exception {
        f.startAt(62);
        f.store.withProgressiveAdmission(() -> true);
    }
    @BeforeEach void ready() { f.ready(); f.store.withProgressiveAdmission(() -> true); }
    @AfterEach void clear() { f.clear(); }
    @AfterAll void stop() { f.stop(); }

    @Test void independentlyPublishesTextAndPhotoWhileRetainingCanonicalAuthorityAndDeduplicatingWrites(@TempDir Path temp) throws Exception {
        var request=f.request(f.owner());
        var receipt=f.schedule(request);
        assertThat(receipt.decision()).isEqualTo("SCHEDULED");
        var job=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        assertThat(f.store.progressive(job)).isTrue();
        var naver=naverGraph();
        var initialRevision=read(job).publicationRevision();
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,naver,f.profiles,Map.of()))).isTrue();
        var first=read(job);
        assertThat(first.cacheState()).isEqualTo("REFRESHING");
        assertThat(first.textStatus()).isEqualTo("PROCESSING");
        assertThat(first.graph()).isNotNull();
        assertThat(first.publicationRevision()).isNotEqualTo(initialRevision);
        assertThat(f.count("shared_place_enrichment_snapshots")).isZero();

        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,naver,f.profiles,Map.of()))).isTrue();
        assertThat(read(job).publicationRevision()).isEqualTo(first.publicationRevision());
        var run=f.tx.write(()->f.store.beginProgressiveImages(job)).orElseThrow();
        var photo1=reserve(job,run,"a");
        assertThat(read(job).images()).isEmpty();
        byte[] webp;
        try (var codec = new ProcessImageCodec(); var png = new ByteArrayOutputStream()) {
            var input = new BufferedImage(640,480,BufferedImage.TYPE_INT_RGB);
            javax.imageio.ImageIO.write(input,"png",png);
            webp=codec.encodeShared(png.toByteArray(),Duration.ofSeconds(10)).bytes();
        }
        var writer=new LocalSharedImageObjectStore(temp.toRealPath(),Role.WORKER_WRITE);
        var bytes=new LocalSharedImageObjectStore(temp.toRealPath(),Role.API_READ);
        String version=writer.put(photo1,webp,Duration.ofSeconds(5));
        assertThat(read(job).images()).isEmpty();
        assertThatThrownBy(() -> f.tx.write(() -> {
            assertThat(f.store.imageUploaded(job,photo1,version)).isTrue();
            f.store.publishProgressiveImages(job,run,List.of(photo1),true,f.profiles);
            throw new IllegalStateException("test transaction rollback");
        })).hasMessage("test transaction rollback");
        assertThat(read(job).images()).isEmpty();
        assertThat(f.db.admin.sql("select state from pinpop.shared_place_image_assets where id=:id")
            .param("id",photo1).query(String.class).single()).isEqualTo("RESERVED");
        uploadAndPublish(job,run,List.of(photo1),version);
        assertThat(read(job).images()).singleElement().satisfies(photo -> {
            assertThat(photo.id()).isEqualTo(photo1);
            assertThat(photo.objectVersion()).isEqualTo(version);
        });
        var owners=mock(NeutralImageOwnerStore.class);
        when(owners.ownedActive(request.owner(),List.of(request.cardId())))
            .thenReturn(List.of(new NeutralImageOwnerStore.Card(request.cardId(),"NAVER",f.epoch,UUID.randomUUID())));
        when(owners.publicIds(request.owner(),f.epoch,List.of(request.cardId())))
            .thenReturn(Map.of(request.cardId(),request.publicPlaceId()));
        var access=mock(NeutralPlaceAccessUseCase.class);
        when(access.state(request.owner())).thenReturn(new NeutralPlaceAccessUseCase.State(f.epoch,1,true,false));
        f.store.withReadDataSource(f.pool);
        var owned=new SharedSavedPlaceEnrichmentService(
            new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(f.pool)),owners,access,
            new ReadSharedEnrichmentService(f.store,f.store,f.config,()->true),f.scheduler);
        var grant=owned.image(request.owner(),request.cardId(),photo1);
        assertThat(bytes.read(photo1,grant.version(),Duration.ofSeconds(5))).isEqualTo(webp);
        assertThatThrownBy(()->owned.image(UUID.randomUUID(),request.cardId(),photo1))
            .isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.Rejected.class);
        var beans=new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("shared",owned);
        var controller=new com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController(
            beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class),
            new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN","https://api.example.test"),
            beans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
        var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            new com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch.Principal(request.owner()),null,List.of());
        for(int selector:List.of(1,2)) {
            var item=captureDetail(controller,auth,request.cardId(),selector,"intermediate").get("items").get(0);
            assertThat(item.get("cacheState").asString()).isEqualTo("REFRESHING");
            assertThat(item.get("images").get(0).get("id").asString()).isEqualTo(photo1.toString());
            var published=item.get("enrichment").get("graph");
            assertThat(published.get("facts").size()).isEqualTo(4);
            assertThat(published.get("keywords").size()).isOne();
        }
        assertThat(read(job).textStatus()).isEqualTo("PROCESSING");

        var hours=graph(Field.BUSINESS_HOURS,"매일 10시");
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.WEB,hours,f.profiles,Map.of()))).isTrue();
        var web=read(job);
        assertThat(web.graph().facts()).hasSize(4);
        assertThat(web.graph().facts()).anyMatch(fact->fact.field().equals(Field.BUSINESS_HOURS.name()) && fact.value().equals("매일 10시"));
        assertThat(web.images()).hasSize(1);
        assertThat(web.publicationRevision()).isNotEqualTo(first.publicationRevision());
        assertThat(f.count("shared_place_enrichment_snapshots")).isZero();

        var introductionPage=new Citation(UUID.randomUUID(),SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,
            "https://example.com","b".repeat(64),naver.researchedAt(),null);
        var description=new Description("주차 공간이 있으며 매일 문을 열어요.",List.of(introductionPage.id()));
        var finalFields=new EnumMap<Field,FieldState>(naver.fields());
        finalFields.put(Field.BUSINESS_HOURS,hours.fields().get(Field.BUSINESS_HOURS));
        var finalFacts=new ArrayList<>(naver.facts().stream().filter(fact->fact.field()!=Field.BUSINESS_HOURS).toList());
        finalFacts.addAll(hours.facts());
        var finalCitations=new ArrayList<>(naver.citations());
        finalCitations.addAll(hours.citations());
        finalCitations.add(introductionPage);
        var described=new NeutralEnrichmentResult(naver.status(),naver.policyVersion(),f.store.now(),naver.reason(),
            finalFields,finalFacts,finalCitations,naver.keywords(),naver.conflicts(),naver.warnings(),description);
        Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields=
            Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,Set.of("parking"));
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.DESCRIPTION,described,f.profiles,descriptionFields))).isTrue();
        var introduced=read(job);
        assertThat(introduced.graph().description().text()).isEqualTo(description.text());
        assertThat(introduced.publicationRevision()).isNotEqualTo(web.publicationRevision());
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.DESCRIPTION,described,f.profiles,descriptionFields))).isTrue();
        assertThat(read(job).publicationRevision()).isEqualTo(introduced.publicationRevision());
        assertThat(f.count("shared_place_text_publications")).isEqualTo(3);
        var photo2=reserve(job,run,"b");
        uploadAndPublish(job,run,List.of(photo1,photo2), "two");
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(photo1,photo2);

        assertThat(f.tx.write(()->f.store.finishProgressiveImages(job,run))).isEqualTo(2);
        assertThat(f.tx.write(()->f.store.publishText(job,described,f.profiles,descriptionFields))).isTrue();
        assertThat(f.count("shared_place_enrichment_snapshots")).isOne();
        assertThat(f.tx.write(()->f.store.finishImages(job,"READY"))).isTrue();
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(photo1,photo2);
        assertThat(read(job).processingDeadline()).isNull();
        assertThat(read(job).graph().facts()).hasSize(4);
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.DESCRIPTION,described,f.profiles,descriptionFields))).isFalse();
        for(int selector:List.of(1,2)) {
            var item=captureDetail(controller,auth,request.cardId(),selector,"final").get("items").get(0);
            assertThat(item.get("cacheState").asString()).isEqualTo("FRESH");
            assertThat(item.get("images").size()).isEqualTo(2);
        }
    }

    private tools.jackson.databind.JsonNode captureDetail(
            com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController controller,
            org.springframework.security.authentication.UsernamePasswordAuthenticationToken auth,
            UUID card,int selector,String state) throws Exception {
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var query=new org.springframework.mock.web.MockHttpServletRequest();
        query.setContentType("application/json");
        query.addHeader("X-PinPop-Place-Contract","neutral-v2");
        query.addHeader("X-PinPop-Enrichment-Contract","shared-place-v"+selector);
        query.setContent(json.writeValueAsBytes(Map.of("cardIds",List.of(card),"projection","DETAIL")));
        var response=(org.springframework.http.ResponseEntity<?>)controller.query(query,auth).getCallable().call();
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        var body=(byte[])response.getBody();
        var actual=json.readTree(body);
        assertThat(actual.get("schemaVersion").asString()).isEqualTo("pinpop-shared-place-enrichment.v"+selector);
        var evidence=java.nio.file.Files.createDirectories(Path.of("build","progressive-enrichment-wire"));
        java.nio.file.Files.write(evidence.resolve(state+"-v"+selector+".json"),body);
        return actual;
    }

    private NeutralEnrichmentResult naverGraph() {
        var at=f.store.now().minusSeconds(5);
        var citation=new Citation(UUID.randomUUID(),SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,
            "https://example.com","a".repeat(64),at,null);
        var fields=new EnumMap<Field,FieldState>(Field.class);
        var facts=new ArrayList<MapFirstSnapshot.Fact>();
        Map.of(Field.MENU,"김치찌개",Field.PRICE,"9000원",Field.PARKING,"주차 가능",Field.BUSINESS_HOURS,"매일 9시").forEach((field,value)->{
            var fact=new MapFirstSnapshot.Fact(UUID.randomUUID(),field,value,List.of(citation.id()));
            facts.add(fact);
            fields.put(field,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(fact.id())));
        });
        return new NeutralEnrichmentResult(Status.READY,POLICY,at,null,fields,facts,List.of(citation),
            List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"김치찌개",List.of(citation.id()))),List.of(),List.of(),null);
    }

    @Test void keepsPreviousPhotoIdsDuringRefreshAndBlocksReadOnDurableRevocation() {
        var request=f.request(f.owner());
        f.schedule(request);
        var first=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        var run=f.tx.write(()->f.store.beginProgressiveImages(first)).orElseThrow();
        var previous=new ArrayList<UUID>();
        for (String hash:List.of("a","b","c")) {
            previous.add(reserve(first,run,hash));
            uploadAndPublish(first,run,List.copyOf(previous),hash);
        }
        assertThat(f.tx.write(()->f.store.finishProgressiveImages(first,run))).isEqualTo(3);
        assertThat(f.tx.write(()->f.store.publishText(first,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(first,"READY"))).isTrue();

        var next=f.tx.write(()->{
            f.store.lockAdmission(request.publicPlaceId());
            var root=f.store.root(f.epoch,request.publicPlaceId(),true).orElseThrow();
            return f.store.scheduleDeferred(root,f.profiles,NeutralEnrichmentDatabaseFixture.pins().budget(),false);
        });
        var job=claim(next.id());
        var refresh=f.tx.write(()->f.store.beginProgressiveImages(job)).orElseThrow();
        assertThat(f.store.hasDisplayableNormal(job,f.profiles)).isTrue();
        assertThat(f.store.alreadyDisplayable(job,"a".repeat(64),f.profiles)).isTrue();
        assertThat(f.store.alreadyDisplayable(job,"d".repeat(64),f.profiles)).isFalse();
        var fresh=reserve(job,refresh,"d");
        uploadAndPublish(job,refresh,List.of(fresh),"fresh");
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(fresh,previous.get(0),previous.get(1));
        assertThat(f.tx.write(()->f.store.finishProgressiveImages(job,refresh))).isOne();
        assertThat(f.tx.write(()->f.store.publishText(job,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(job,"READY"))).isTrue();

        ageJob(first, "8 days");
        f.db.admin.sql("""
            update pinpop.shared_place_enrichment_cleanup c set due_at=now()-interval '1 second'
            from pinpop.shared_place_image_assets a where a.id=c.image_id and a.job_id=:job
            """).param("job",first.id()).update();
        var maintenance=new SharedEnrichmentMaintenanceStore(f.jdbc);
        var eligible=f.tx.write(maintenance::claim);
        assertThat(eligible).extracting(SharedEnrichmentMaintenanceStore.Deletion::image).containsExactly(previous.get(2));
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(fresh,previous.get(0),previous.get(1));

        f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=now() where purpose='IMAGE' and job_id=:id")
            .param("id",first.id()).update();
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(fresh);
        f.tx.write(()->{maintenance.complete(eligible.getFirst(),true);return null;});
        var expired=f.tx.write(maintenance::claim);
        assertThat(expired).extracting(SharedEnrichmentMaintenanceStore.Deletion::image)
            .containsExactlyInAnyOrder(previous.get(0),previous.get(1));
        f.tx.write(()->{expired.forEach(deletion->maintenance.complete(deletion,true));return null;});
        assertThat(f.db.admin.sql("select state from pinpop.shared_place_image_assets where id in (:ids)")
            .param("ids",previous).query(String.class).list()).containsExactly("PURGED","PURGED","PURGED");
        f.tx.write(()->{maintenance.purgeMetadata();return null;});
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(fresh);
    }

    private void ageJob(Job job,String elapsed) {
        f.db.admin.sql("""
            update pinpop.shared_place_enrichment_jobs
            set requested_at=requested_at-cast(:elapsed as interval),
                execution_started_at=execution_started_at-cast(:elapsed as interval),
                execution_deadline=execution_deadline-cast(:elapsed as interval),
                processing_deadline=processing_deadline-cast(:elapsed as interval),
                lease_until=lease_until-cast(:elapsed as interval),
                terminal_at=terminal_at-cast(:elapsed as interval)
            where id=:job
            """).param("elapsed",elapsed).param("job",job.id()).update();
    }

    @Test void restartSettlesDispatchedCallWithoutRepeatingItOrLosingPublishedText() {
        var request=f.request(f.owner());
        var receipt=f.schedule(request);
        var job=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,naverGraph(),f.profiles,Map.of()))).isTrue();
        var call=f.tx.write(()->f.store.reserve(job,NeutralEnrichmentCall.Operation.MODEL_DESCRIPTION)).orElseThrow();
        assertThat(f.tx.write(()->f.store.dispatch(job,call.id()))).isTrue();
        ageJob(job,"25 minutes");

        var restarted=new JdbcSharedEnrichmentStore(f.jdbc);
        assertThat(f.tx.write(()->restarted.supervise())).isOne();
        assertThat(f.tx.write(()->restarted.claim(job.id()))).isEmpty();
        assertThat(f.tx.read(()->restarted.calls(job.id()))).singleElement().satisfies(attempt->{
            assertThat(attempt.id()).isEqualTo(call.id());
            assertThat(attempt.state()).isEqualTo("UNKNOWN");
            assertThat(attempt.accounted()).isEqualByComparingTo(call.reserved());
        });
        assertThat(read(job).graph().facts()).hasSize(4);
        assertThat(read(job).processingDeadline()).isNull();
        assertThat(f.schedule(request)).isEqualTo(receipt);
        assertThat(f.count("shared_place_enrichment_jobs")).isOne();
        assertThat(f.count("shared_place_text_publications")).isOne();
    }

    @Test void priorSchemaRejectsProgressiveAdmissionWhileLegacySchedulingStillWorks() throws Exception {
        var prior=new EnrichmentBatchThroughputIntegrationTest();
        try {
            prior.startAt(61);
            prior.ready();
            var request=prior.request(prior.owner());
            prior.store.withProgressiveAdmission(()->true);
            assertThat(prior.store.ready()).isFalse();
            assertThatThrownBy(()->prior.schedule(request)).isInstanceOf(IllegalStateException.class)
                .hasMessage("shared receipt storage unavailable");
            assertThat(prior.count("shared_place_enrichment_jobs")).isZero();
            prior.store.withProgressiveAdmission(()->false);
            assertThat(prior.store.ready()).isTrue();
            assertThat(prior.schedule(request).decision()).isEqualTo("SCHEDULED");
            assertThat(prior.store.progressive(prior.store.active(request.publicPlaceId()).orElseThrow())).isFalse();
        } finally {
            prior.stop();
        }
    }

    @Test void carriedDescriptionDisappearsWhenOneFactFromItsPageIsReplaced() {
        var request=f.request(f.owner());
        f.schedule(request);
        var initial=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        var naver=naverGraph();
        var oldDescription=new Description("주차가 가능합니다.",List.of(naver.citations().getFirst().id()));
        var original=new NeutralEnrichmentResult(naver.status(),naver.policyVersion(),naver.researchedAt(),naver.reason(),
            naver.fields(),naver.facts(),naver.citations(),naver.keywords(),naver.conflicts(),naver.warnings(),oldDescription);
        Map<EnrichmentSourceProfile.Source,Set<String>> evidence=
            Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,Set.of("parking"));
        assertThat(f.tx.write(()->f.store.publishText(initial,original,f.profiles,evidence))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(initial,"EMPTY"))).isTrue();
        assertThat(read(initial).graph().description().text()).isEqualTo(oldDescription.text());

        var refresh=f.tx.write(()->{
            f.store.lockAdmission(request.publicPlaceId());
            var root=f.store.root(f.epoch,request.publicPlaceId(),true).orElseThrow();
            return f.store.scheduleDeferred(root,f.profiles,NeutralEnrichmentDatabaseFixture.pins().budget(),false);
        });
        var job=claim(refresh.id());
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,
            graph(Field.PARKING,"주차 불가"),f.profiles,Map.of()))).isTrue();
        assertThat(read(job).graph().facts()).hasSize(4);
        assertThat(read(job).graph().citations()).hasSize(2);
        assertThat(read(job).graph().description()).isNull();
    }

    @Test void completedLegacyPhotoStillSuppliesFreshnessAfterSiblingJobExpires() {
        f.store.withProgressiveAdmission(()->false);
        var request=f.request(f.owner());
        f.schedule(request);
        var job=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        var failure=empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,f.store.now());
        assertThat(f.tx.write(()->f.store.publishText(job,failure,f.profiles))).isTrue();
        var run=f.tx.write(()->f.store.beginImages(job)).orElseThrow();
        var photo=reserve(job,run,"a");
        assertThat(f.tx.write(()->f.store.imageUploaded(job,photo,"legacy"))).isTrue();
        assertThat(f.tx.write(()->f.store.publishImages(job,run,List.of(photo),f.profiles))).isTrue();
        ageJob(job,"25 minutes");
        assertThat(f.tx.write(()->f.store.supervise())).isOne();
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(photo);
        var root=f.store.root(f.epoch,request.publicPlaceId(),false).orElseThrow();
        var now=f.store.now();
        assertThat(f.store.freshUntil(root,f.profiles,now)).hasValueSatisfying(until->assertThat(until).isAfter(now));
    }

    @Test void readinessRejectsBrokenProgressiveRuntimeGrant() {
        assertThat(f.store.ready()).isTrue();
        f.db.admin.sql("revoke select on pinpop.shared_place_photo_publications from pinpop_auth_runtime").update();
        try {
            assertThat(f.store.ready()).isFalse();
            f.store.withProgressiveAdmission(()->false);
            assertThat(f.store.ready()).isFalse();
        } finally {
            f.db.admin.sql("grant select on pinpop.shared_place_photo_publications to pinpop_auth_runtime").update();
        }
        assertThat(f.store.ready()).isTrue();
    }

    @Test void withheldPhotoDoesNotMarkRunAsPublished() {
        var request=f.request(f.owner());
        f.schedule(request);
        var first=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        var run=f.tx.write(()->f.store.beginProgressiveImages(first)).orElseThrow();
        var previous=f.tx.write(()->{
            var ids=List.of(reserve(first,run,"a"),reserve(first,run,"b"),reserve(first,run,"c"));
            for(UUID id:ids) assertThat(f.store.imageUploaded(first,id,"old")).isTrue();
            f.store.publishProgressiveImages(first,run,ids,false,f.profiles);
            return ids;
        });
        assertThat(f.tx.write(()->f.store.finishProgressiveImages(first,run))).isEqualTo(3);
        assertThat(f.tx.write(()->f.store.publishText(first,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(first,"READY"))).isTrue();

        var next=f.tx.write(()->{
            f.store.lockAdmission(request.publicPlaceId());
            var root=f.store.root(f.epoch,request.publicPlaceId(),true).orElseThrow();
            return f.store.scheduleDeferred(root,f.profiles,NeutralEnrichmentDatabaseFixture.pins().budget(),false);
        });
        var job=claim(next.id());
        var refresh=f.tx.write(()->f.store.beginProgressiveImages(job)).orElseThrow();
        var fresh=reserve(job,refresh,"d");
        uploadAndPublish(job,refresh,List.of(fresh),"new");
        assertThat(read(job).images()).extracting(image->image.id()).containsExactlyElementsOf(previous);
        assertThat(f.tx.write(()->f.store.finishProgressiveImages(job,refresh))).isZero();
        assertThat(f.tx.write(()->f.store.publishText(job,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(job,"EMPTY"))).isTrue();
        var link=new Link(job.epoch(),job.input().publicPlaceId(),job.id(),job.incarnation(),job.generation());
        var outcome=f.store.outcomes(List.of(link)).getFirst();
        assertThat(outcome.imageStatus()).isEqualTo("EMPTY");
        assertThat(outcome.imagePublishedAt()).isNull();
        assertThat(read(job).images()).extracting(image->image.id()).containsExactlyElementsOf(previous);
    }

    @Test void hardStopClosesUnfinishedPhotoRunWithoutRemovingCommittedPhotos() {
        var request=f.request(f.owner());
        f.schedule(request);
        var job=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        var run=f.tx.write(()->f.store.beginProgressiveImages(job)).orElseThrow();
        var uploaded=reserve(job,run,"a");
        uploadAndPublish(job,run,List.of(uploaded),"version");
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(uploaded);

        assertThat(f.tx.write(()->f.store.publishText(job,empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(job,"SKIPPED"))).isTrue();
        assertThat(f.db.admin.sql("select state from pinpop.shared_place_image_runs where id=:run").param("run",run).query(String.class).single())
            .isEqualTo("SKIPPED");
        assertThat(read(job).processingDeadline()).isNull();
        assertThat(read(job).images()).extracting(image->image.id()).containsExactly(uploaded);
    }

    @Test void retiresCarriedLegacyFactsAndTheirSnapshotsOnDurableSourceRevocation() {
        f.store.withProgressiveAdmission(() -> false);
        var request=f.request(f.owner());
        f.schedule(request);
        var old=claim(f.store.active(request.publicPlaceId()).orElseThrow().id());
        assertThat(f.store.progressive(old)).isFalse();
        assertThat(f.tx.write(()->f.store.publishText(old,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(old,"SKIPPED"))).isTrue();

        f.store.withProgressiveAdmission(() -> true);
        var next=f.tx.write(()->{
            f.store.lockAdmission(request.publicPlaceId());
            return f.store.scheduleDeferred(f.store.root(f.epoch,request.publicPlaceId(),true).orElseThrow(),
                f.profiles,NeutralEnrichmentDatabaseFixture.pins().budget(),false);
        });
        var job=claim(next.id());
        var hours=graph(Field.BUSINESS_HOURS,"매일 10시");
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,hours,f.profiles,Map.of()))).isTrue();
        assertThat(f.tx.write(()->f.store.publishText(job,hours,f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(job,"SKIPPED"))).isTrue();
        assertThat(read(job).graph().facts()).hasSize(2);

        f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=now() where job_id=:old")
            .param("old",old.id()).update();
        f.tx.write(()->{
            new SharedEnrichmentMaintenanceStore(f.jdbc).suppress(f.profiles);
            return true;
        });
        assertThat(read(job).graph().facts()).hasSize(1);
        assertThat(f.db.admin.sql("select count(*) from pinpop.shared_place_enrichment_snapshots where job_id=:old")
            .param("old",old.id()).query(Integer.class).single()).isZero();
    }

    @Test void tavilyRevocationLeavesUnchangedNaverFactsAfterMaintenance() {
        var webPolicy=SharedEnrichmentPolicyTest.shared(com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source.TAVILY_WEB);
        var profiles=List.of(f.profiles.getFirst(),webPolicy);
        var request=f.request(f.owner());
        var created=f.tx.write(()->{
            f.store.lockAdmission(request.publicPlaceId());
            var root=f.store.createRoot(f.epoch,f.inputs.cold(f.epoch,request.publicPlaceId()).orElseThrow());
            return f.store.scheduleDeferred(root,profiles,NeutralEnrichmentDatabaseFixture.pins().budget(),false);
        });
        var job=claim(created.id());
        var naver=withKeyword(graph(Field.PARKING,"주차 가능"),"넓은 주차장");
        var web=withKeyword(graph(Field.BUSINESS_HOURS,"매일 10시",SourceKind.GENERAL_WEB_PAGE),"늦은 시간");

        var fields=new EnumMap<Field,FieldState>(naver.fields());
        fields.put(Field.BUSINESS_HOURS,web.fields().get(Field.BUSINESS_HOURS));
        var mixed=new NeutralEnrichmentResult(Status.PARTIAL,POLICY,web.researchedAt(),Reason.SOURCE_INCOMPLETE,fields,
            List.of(naver.facts().getFirst(),web.facts().getFirst()),List.of(naver.citations().getFirst(),web.citations().getFirst()),
            List.of(naver.keywords().getFirst(),web.keywords().getFirst()),List.of(),List.of(),null);
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.NAVER,naver,profiles,Map.of()))).isTrue();
        assertThat(f.tx.write(()->f.store.publishProgress(job,TextStage.WEB,mixed,profiles,Map.of()))).isTrue();
        assertThat(f.tx.write(()->f.store.publishText(job,mixed,profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(job,"SKIPPED"))).isTrue();
        var config=mock(SharedEnrichmentConfiguration.class,withSettings().defaultAnswer(CALLS_REAL_METHODS));
        when(config.queryEnabled()).thenReturn(true);
        when(config.profiles()).thenReturn(profiles);
        var reader=new ReadSharedEnrichmentService(f.store,f.store,config,()->true);
        assertThat(f.tx.read(()->reader.read(f.epoch,List.of(request.publicPlaceId()))).contents().get(request.publicPlaceId()).graph().facts()).hasSize(2);

        f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=now() where job_id=:job and source='TAVILY_WEB'")
            .param("job",job.id()).update();
        f.tx.write(()->{
            new SharedEnrichmentMaintenanceStore(f.jdbc).suppress(profiles);
            return true;
        });
        var retained=f.tx.read(()->reader.read(f.epoch,List.of(request.publicPlaceId()))).contents().get(request.publicPlaceId()).graph();
        assertThat(retained.facts()).singleElement().satisfies(fact->assertThat(fact.value()).isEqualTo("주차 가능"));
        assertThat(retained.keywords()).singleElement().satisfies(keyword->assertThat(keyword.text()).isEqualTo("넓은 주차장"));
    }

    private NeutralEnrichmentResult withKeyword(NeutralEnrichmentResult graph,String text) {
        return new NeutralEnrichmentResult(graph.status(),graph.policyVersion(),graph.researchedAt(),graph.reason(),
            graph.fields(),graph.facts(),graph.citations(),List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),text,
                List.of(graph.citations().getFirst().id()))),List.of(),List.of(),null);
    }

    @Test void workerCommitsTextDuringWebWaitAndFirstPhotoDuringIntroductionWait() throws Exception {
        var request=f.request(f.owner());
        f.schedule(request);
        var job=f.store.active(request.publicPlaceId()).orElseThrow();
        var naverPublished=new CountDownLatch(1);
        var allowWeb=new CountDownLatch(1);
        var secondFetch=new CountDownLatch(1);
        var allowImages=new CountDownLatch(1);
        var allowIntroduction=new CountDownLatch(1);
        var fetchCount=new AtomicInteger();
        var uploadCount=new AtomicInteger();
        var io=mock(SharedPlaceImageWorkerUseCase.class);
        when(io.ready()).thenReturn(true);
        when(io.processScoped(any(),any(),anyMap(),any())).thenAnswer(call->{
            call.getArgument(3,Runnable.class).run();
            int number=fetchCount.incrementAndGet();
            if(number==2) {
                secondFetch.countDown();
                waitFor(allowImages);
            }
            var bytes=new byte[]{'R','I','F','F',0,0,0,0,'W','E','B','P',(byte)number};
            return new SharedPlaceImageWorkerUseCase.Encoded(bytes,640,480,480);
        });
        when(io.put(any(),any(),any())).thenAnswer(call->"synthetic-version-"+uploadCount.incrementAndGet());
        var config=mock(SharedEnrichmentConfiguration.class,withSettings().defaultAnswer(CALLS_REAL_METHODS));
        when(config.workerEnabled()).thenReturn(true);
        when(config.imageCollectionEnabled()).thenReturn(true);
        when(config.profiles()).thenReturn(f.profiles);
        var imaging=new SharedEnrichmentImageStageService(f.store,f.store,f.store,config,f.tx,f.inputs,io);
        var execution=mock(NeutralEnrichmentExecutionPort.class);
        var session=mock(NeutralEnrichmentExecutionPort.Session.class);
        when(execution.ready()).thenReturn(true);
        when(execution.openShared(anyLong())).thenReturn(session);
        when(session.executeSharedProgressive(any(),any(),anyString(),any())).thenAnswer(call->{
            var progress=call.getArgument(3,NeutralEnrichmentExecutionPort.Progress.class);
            var naver=graph(Field.PARKING,"주차 가능");
            progress.textReady(TextStage.NAVER,naver,Map.of());
            naverPublished.countDown();
            waitFor(allowWeb);
            var web=graph(Field.BUSINESS_HOURS,"매일 10시");
            progress.textReady(TextStage.WEB,web,Map.of());
            var fields=new EnumMap<Field,NaverPlaceObservation.Evidence>(Field.class);
            NaverPlaceObservation.FIELDS.forEach(field->fields.put(field,NaverPlaceObservation.Evidence.unknown()));
            var photos=new ArrayList<NaverPlaceObservation.Photo>();
            for(int count=0;count<2;count++) {
                var variant=new NaverPlaceObservation.Variant(URI.create("https://images.example.org/photo-"+count+".jpg"),false,640,480);
                photos.add(new NaverPlaceObservation.Photo(List.of(variant),null,count));
            }
            try(var from=new NaverPlaceObservation(NaverPlaceObservation.Layout.LIST_ONLY,NaverPlaceObservation.ParseStatus.VALID,
                    NaverPlaceObservation.Failure.NONE,List.of(),fields,NaverPlaceObservation.MenuApplicability.FOOD,
                    List.of(),photos,f.store.now(),"a".repeat(64))) {
                progress.photosReady(NaverDirectImageCandidates.selectProgressive(List.of(from),List.of(),List.of()));
            }
            waitFor(allowIntroduction);
            return new NeutralEnrichmentExecutionPort.Run(web,NaverDirectImageCandidates.empty());
        });
        var worker=new ConsumeSharedEnrichmentService(f.store,f.store,config,f.tx,f.inputs,execution,
            NeutralEnrichmentUsageCostPort.unknown(),imaging);
        var recommendation=mock(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.class);
        worker.withRecommendation(recommendation);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var future=executor.submit(()->worker.consume(new ConsumePlaceEnrichmentJobUseCase.Request(job.id(),null,
                job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)));
            try {
                waitFor(naverPublished);
                assertThat(read(job).graph().facts()).hasSize(1);
                assertThat(read(job).images()).isEmpty();
                assertThat(f.count("shared_place_text_publications")).isOne();
                assertThat(fetchCount).hasValue(0);
                verifyNoInteractions(recommendation);
                allowWeb.countDown();
                waitFor(secondFetch);
                var first=read(job);
                assertThat(first.cacheState()).isEqualTo("REFRESHING");
                assertThat(first.graph().facts()).hasSize(2);
                assertThat(first.images()).hasSize(1);
                assertThat(uploadCount).hasValue(1);
                assertThat(f.count("shared_place_text_publications")).isEqualTo(2);
                assertThat(f.count("shared_place_enrichment_snapshots")).isZero();
                assertThat(future).isNotDone();
                allowIntroduction.countDown();
                allowImages.countDown();
                assertThat(future.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
                assertThat(read(job).images()).hasSize(2);
                assertThat(read(job).processingDeadline()).isNull();
                verify(recommendation,times(1)).prepare(eq(request.publicPlaceId()),any());
            } finally {
                allowWeb.countDown();
                allowIntroduction.countDown();
                allowImages.countDown();
            }
        }
    }

    private static void waitFor(CountDownLatch signal) {
        try {
            if(!signal.await(10,TimeUnit.SECONDS)) throw new AssertionError("publication checkpoint timed out");
        } catch(InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new NeutralEnrichmentExecutionPort.Interrupted();
        }
    }

    private Job claim(UUID id) { return f.tx.write(()->f.store.claim(id)).orElseThrow(); }

    private UUID reserve(Job job,UUID run,String hash) {
        var id=UUID.randomUUID();
        var row=new Asset(id,run,f.profiles.getFirst(),"https://example.com","a".repeat(64),hash.repeat(64),640,480,300);
        assertThat(f.tx.write(()->f.store.reserveImage(job,row))).isTrue();
        return id;
    }

    private void uploadAndPublish(Job job,UUID run,List<UUID> ids,String version) {
        f.tx.write(()->{
            assertThat(f.store.imageUploaded(job,ids.getLast(),version)).isTrue();
            f.store.publishProgressiveImages(job,run,ids,true,f.profiles);
            return null;
        });
    }

    private Content read(Job job) {
        return f.tx.read(()->new ReadSharedEnrichmentService(f.store,f.store,f.config,()->true)
            .read(f.epoch,List.of(job.input().publicPlaceId())).contents().get(job.input().publicPlaceId()));
    }

    private NeutralEnrichmentResult graph(Field field,String value) {
        return graph(field,value,SourceKind.NAVER_PLACE_OBSERVATION);
    }

    private NeutralEnrichmentResult graph(Field field,String value,SourceKind source) {
        var at=f.store.now();
        var citation=UUID.randomUUID();
        var fact=UUID.randomUUID();
        var fields=new EnumMap<Field,FieldState>(Field.class);
        PRACTICAL.forEach(key->fields.put(key,FieldState.unknown()));
        fields.put(field,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(fact)));
        return new NeutralEnrichmentResult(Status.PARTIAL,POLICY,at,Reason.SOURCE_INCOMPLETE,fields,
            List.of(new MapFirstSnapshot.Fact(fact,field,value,List.of(citation))),
            List.of(new Citation(citation,source,source==SourceKind.NAVER_PLACE_OBSERVATION?RetrievalMethod.NAVER_DIRECT_HTTP:RetrievalMethod.TAVILY_EXTRACT,
                "https://example.com","a".repeat(64),at,null)),
            List.of(),List.of(),List.of(),null);
    }
}
