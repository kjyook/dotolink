package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Clock;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Base64;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.bootstrap.persistence.TransactionalSavedPlaceCardBatchUseCase;
import com.pinpop.savedplacecard.infrastructure.persistence.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.placeresolution.application.service.KakaoQueryPolicyV2;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV2;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

class QualitySourceContextIntegrationTest {
    static PostgreSQLContainer postgres;
    static DataSource ds;
    static JdbcClient jdbc;
    static JdbcSourceContextCacheAdapter cache;
    @BeforeAll static void start() throws Exception {
        String image=new org.testcontainers.images.builder.ImageFromDockerfile("pinpop-postgres:18.4-pgvector0.8.2",false)
                .withFileFromPath("Dockerfile",Path.of("..","infra","postgresql","Dockerfile")).get();
        postgres=new PostgreSQLContainer(org.testcontainers.utility.DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString());
        postgres.start(); ds=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());jdbc=JdbcClient.create(ds);
        // Use the actual migration chain and checksums, including predecessor guards.
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId())
                .withCopyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user="+postgres.getUsername(),"-password="+postgres.getPassword(),"-outOfOrder=false","-cleanDisabled=true","-target=40","migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(java.time.Duration.ofSeconds(90)))){flyway.start();}
        cache=new JdbcSourceContextCacheAdapter(ds);
    }
    @AfterAll static void stop(){if(cache!=null)cache.close();if(postgres!=null)postgres.stop();}
    @BeforeEach void clear(){jdbc.sql("truncate pinpop.source_context_snapshots cascade").update();}
    private static com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult map(String name,String address,String caption) {
        var place=SourceContextV2Responses.place(name,name);place.put("addressHint",SourceContextV2Responses.field(address,address));place.put("entryEvidenceQuote",null);
        var root=SourceContextV2Responses.root(List.of(place));root.put("nonCandidateMentions",List.of());
        return new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),caption,new SourceContextProfileV3().extraction());
    }
    @Test void newPolicyCreatesSeparateMissInsertHitWhileOldReferenceRemainsReadable() {
        String caption="언덕집 대구 중구 동성로12길 82";
        var current=new SourceContextProfileV3().extraction();
        var previous=new com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot.Extraction(
                current.modelId(),current.profileVersion(),"caption-source-entry-and-place-context-v4-failure-recovery",
                "33804daf6544805b9bfd3a1153bd4ee5502cd52596ae26082c51c8a066e93b06",current.schemaSha256(),current.mapperContractVersion());
        var place=SourceContextV2Responses.place("언덕집","언덕집");
        place.put("addressHint",SourceContextV2Responses.field("대구 중구 동성로12길 82","대구 중구 동성로12길 82"));
        place.put("entryEvidenceQuote",null);
        var root=SourceContextV2Responses.root(List.of(place));root.put("nonCandidateMentions",List.of());
        String json=CollectionContextJson.canonicalMapper().writeValueAsString(root);
        var old=new SourceContextMapperV3().validate(json,caption,previous);
        var fresh=new SourceContextMapperV3().validate(json,caption,current);
        assertThat(old.snapshot()).isNotNull();assertThat(fresh.snapshot()).isNotNull();
        var oldWrite=new SourceContextCacheWrite(UUID.randomUUID(),caption,old.snapshot(),old.digests(),Instant.now());
        var newWrite=new SourceContextCacheWrite(UUID.randomUUID(),caption,fresh.snapshot(),fresh.digests(),Instant.now());
        assertThat(oldWrite.key()).isNotEqualTo(newWrite.key());
        assertThat(cache.insertOrRead(oldWrite,1500)).isInstanceOf(SourceContextCacheResult.Found.class);
        String stored=jdbc.sql("select row_to_json(s)::text from pinpop.source_context_snapshots s where id=:id")
                .param("id",oldWrite.proposedSnapshotId()).query(String.class).single();
        assertThat(cache.find(newWrite.key(),caption,750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
        assertThat(cache.insertOrRead(newWrite,1500)).isInstanceOf(SourceContextCacheResult.Found.class);
        assertThat(cache.find(newWrite.key(),caption,750)).isInstanceOf(SourceContextCacheResult.Found.class);
        assertThat(cache.resolve(new SourceContextReferenceQuery(old.digests().sourceContentSha256(),old.digests().extractionContractSha256(),
                old.digests().extractionOutputSha256(),List.of("pc-1")),750)).isInstanceOf(SourceContextReferenceResolution.Resolved.class);
        assertThat(cache.resolve(new SourceContextReferenceQuery(old.digests().sourceContentSha256(),fresh.digests().extractionContractSha256(),
                old.digests().extractionOutputSha256(),List.of("pc-1")),750)).isNotInstanceOf(SourceContextReferenceResolution.Resolved.class);
        assertThat(jdbc.sql("select row_to_json(s)::text from pinpop.source_context_snapshots s where id=:id")
                .param("id",oldWrite.proposedSnapshotId()).query(String.class).single()).isEqualTo(stored);
    }
    @Test void namedAndAddressOnlyRoundTripThroughActualV13JdbcWithoutSynthesizingNames() {
        for(String name:new String[]{"언덕집",null}){
            String address="대구 중구 동성로12길 82", caption=name==null?"① "+address:"#언덕집 @undeok_gyodong 📍 "+address;
            var mapped=map(name,address,caption);assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
            var write=new SourceContextCacheWrite(UUID.randomUUID(),caption,mapped.snapshot(),mapped.digests(),Instant.now());
            var first=cache.insertOrRead(write,1500);assertThat(first).isInstanceOf(SourceContextCacheResult.Found.class);
            var hit=(SourceContextCacheResult.Found)cache.find(write.key(),caption,750);
            assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
            assertThat(hit.record().snapshot().placeContexts().getFirst().identityContext().placeName().value()).isEqualTo(name);
            var resolved=cache.resolve(new SourceContextReferenceQuery(mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256(),mapped.digests().extractionOutputSha256(),List.of("pc-1")),750);
            assertThat(resolved).isInstanceOf(SourceContextReferenceResolution.Resolved.class);
            assertThat(((SourceContextReferenceResolution.Resolved)resolved).captionPlaceNames()).containsEntry("pc-1",name);
            var plan=KakaoQueryPolicyV2.compose(mapped.snapshot().placeContexts().getFirst(),"대구");
            assertThat(plan.query()).isEqualTo(name==null?address:"대구 언덕집");
        }
    }
    @Test void sameNameOutsideDaeguCannotOverrideGroundedAddressAndLocalConflictStopsQuery() {
        var region=EffectiveRegionResolverV2.resolve("대구","교동","대구 중구 동성로12길 82");
        assertThat(region.effectiveRegion().canonicalFirstLevel()).isEqualTo("대구광역시");
        assertThat(region.effectiveRegion().displayText()).isEqualTo("대구");
        assertThat(com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.decide(region,false,"대구 중구 동성로12길 82", "강원특별자치도 강릉시 남부로163번길 3-6",null))
            .isEqualTo(com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.Decision.REGION_MISMATCH);
        assertThat(com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.decide(EffectiveRegionResolverV2.resolve(null,null,"대구 중구 동성로12길 82"),true,"대구 중구 동성로12길 82",null,"대구 중구 동성로12길 83"))
            .isEqualTo(com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.Decision.REGION_MISMATCH);
        assertThat(EffectiveRegionResolverV2.resolve(null,"강원특별자치도 강릉시","대구 중구 동성로12길 82").lookupEligible()).isFalse();
    }
    @Test void jsonbSizePredicateMatchesJavaAtBothVersionCapsAndMultibyteEscaping() {
        var mapper=JsonMapper.builder().build();
        for(int cap:new int[]{8192,131072})for(int delta:new int[]{-1,0,1}){
            var json=mapper.createObjectNode().put("x","a".repeat(cap+delta-9));
            long javaBytes=SourceContextJsonSize.bytes(json);
            int dbBytes=jdbc.sql("select octet_length(cast(:value as jsonb)::text)").param("value",mapper.writeValueAsString(json)).query(Integer.class).single();
            assertThat(javaBytes).isEqualTo(cap+delta).isEqualTo(dbBytes);
            if(delta<=0)assertThatCode(()->SourceContextJsonSize.require(json,cap)).doesNotThrowAnyException();else assertThatThrownBy(()->SourceContextJsonSize.require(json,cap)).isInstanceOf(IllegalArgumentException.class);
        }
        var escaped=mapper.readTree("{\"가\":[\"\\\"\\\\한글😀\\n\",0.1234567,null]}");
        assertThat(SourceContextJsonSize.bytes(escaped)).isEqualTo(jdbc.sql("select octet_length(cast(:v as jsonb)::text)").param("v",mapper.writeValueAsString(escaped)).query(Integer.class).single().longValue());
    }
    @Test void tenMaximumByteFormerNamesWithEscapesRoundTripWithoutTheLegacyEightKiBCap() {
        var primary=SourceContextV2Responses.place("현재카페","현재카페"); primary.put("entryEvidenceQuote",null);
        List<Map<String,Object>> mentions=new java.util.ArrayList<>();
        StringBuilder caption=new StringBuilder(); List<String> names=new java.util.ArrayList<>();
        for(int i=0;i<10;i++) {
            String name="가".repeat(169)+"\"\\"+i+"xx";
            assertThat(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(512); names.add(name);
            String role=name+"이 새로운 이름 현재카페로 리뉴얼 오픈했어요";
            caption.append(role).append("\n");
            mentions.add(Map.of("kind","FORMER_NAME","placeName",SourceContextV2Responses.field(name,name),
                "relatedPlaceName",SourceContextV2Responses.field("현재카페","현재카페"),"roleEvidenceQuote",role,"scopeEvidenceQuote",role));
        }
        var root=SourceContextV2Responses.root(List.of(primary)); root.put("nonCandidateMentions",mentions);
        var mapped=new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),caption.toString(),new SourceContextProfileV3().extraction());
        assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
        assertThat(mapped.snapshot().contextExtraction().nonCandidateMentions()).hasSize(10);
        long bytes=SourceContextJsonSize.bytes(CollectionContextJson.canonicalMapper().valueToTree(mapped.snapshot().contextExtraction()));
        assertThat(bytes).isGreaterThan(8192).isLessThanOrEqualTo(131072);
        var write=new SourceContextCacheWrite(UUID.randomUUID(),caption.toString(),mapped.snapshot(),mapped.digests(),Instant.now());
        assertThat(cache.insertOrRead(write,1500)).isInstanceOf(SourceContextCacheResult.Found.class);
        var hit=(SourceContextCacheResult.Found)cache.find(write.key(),caption.toString(),750);
        assertThat(hit.record().snapshot().contextExtraction().nonCandidateMentions().stream().map(m->m.placeName().value()).toList()).containsExactlyElementsOf(names);
        assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
    }

    @Test void mixedAutomaticAndManualSelectionPreservesDistinctSourceProvenanceAndCommittedReplay() {
        UUID owner=UUID.randomUUID();
        jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",owner).update();
        String url="https://www.instagram.com/p/Daegu123/", caption="마라 바지락 판매 #언덕집 @undeok 📍대구 중구 동성로12길 82";
        var place=SourceContextV2Responses.place("언덕집","언덕집");place.put("entryEvidenceQuote",null);
        place.put("addressHint",SourceContextV2Responses.field("대구 중구 동성로12길 82","대구 중구 동성로12길 82"));
        place.put("attribution",SourceContextV2Responses.attribution("AVAILABLE",List.of()));
        place.put("summary",SourceContextV2Responses.summary("마라 바지락을 판매해요.",List.of("마라 바지락 판매")));
        var root=SourceContextV2Responses.root(List.of(place));root.put("nonCandidateMentions",List.of());
        var mapped=new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),caption,new SourceContextProfileV3().extraction());
        assertThat(mapped.snapshot()).isNotNull();
        var write=new SourceContextCacheWrite(UUID.randomUUID(),caption,mapped.snapshot(),mapped.digests(),Instant.now());
        var winner=(SourceContextCacheResult.Found)cache.insertOrRead(write,1500);
        var reference=new VerifiedPlaceSaveHandoff.SourceContextReference(winner.record().snapshotId(),mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256(),mapped.digests().extractionOutputSha256());
        String key="test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var keys=PlaceSaveProofKeyring.parse(key,"test");var clock=Clock.systemUTC();long now=clock.instant().getEpochSecond();
        var searches=new ManualPlaceSearchProofService(keys,clock,new SecureRandom());
        var v4=new PlaceSaveProofV4Service(keys,clock,new SecureRandom(),c->{throw new AssertionError();},searches,cache,
            (o,j,r,d,e,b)->{throw new AssertionError("synchronous proof has no async binding");});
        var automatic=new VerifiedPlaceSaveHandoff.SelectedCandidate("pc-1","언덕집","pc-1:kakao:111","KAKAO","111","언덕집",null,null,null,null,"대구 중구 동성로12길 82",null,new BigDecimal("128.596"),new BigDecimal("35.875"),"https://place.map.kakao.com/111",1,"VERIFIED","AUTO_CONTEXT",reference,now);
        String inventory=v4.issueInventory(owner,"synthetic",new VerifiedPlaceSaveHandoff.Source(url,"INSTAGRAM","POST",null),List.of(automatic),null);
        UUID searchId=UUID.randomUUID();String manualId="ms:"+searchId+":kakao:222";
        var manual=new ManualPlaceSearchUseCase.Candidate(manualId,"KAKAO","222","직접 선택 카페",null,null,null,null,"대구 중구 별도길 2",null,new BigDecimal("128.6"),new BigDecimal("35.8"),"https://place.map.kakao.com/222",1,"NOT_CONSTRAINED");
        var searchProof=searches.issue(owner,url,searchId,now,List.of(manual));
        var composed=(PlaceSelectionProofUseCase.Response)v4.compose(new PlaceSelectionProofUseCase.Command(owner,url,inventory,List.of(searchProof.token()),List.of(new PlaceSelectionProofUseCase.Selection("AUTO",automatic.candidateId()),new PlaceSelectionProofUseCase.Selection("MANUAL",manualId)),System.nanoTime()+3_000_000_000L));
        var transactions=new TransactionTemplate(new JdbcTransactionManager(ds));
        var comparisonReads=new java.util.concurrent.atomic.AtomicInteger();
        com.pinpop.savedplacecard.application.port.out.SourceInformationRepository comparisonRepository=new com.pinpop.savedplacecard.application.port.out.SourceInformationRepository() {
          public com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation selected(UUID user,UUID card){return new JdbcSourceInformationRepository(jdbc).selected(user,card);}
          public List<com.pinpop.savedplacecard.domain.SourceInformationComparison> compare(com.pinpop.savedplacecard.domain.SavedPlaceCardBatch batch,boolean lock){
            comparisonReads.incrementAndGet();
            assertThat(lock).isFalse();
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            return new JdbcSourceInformationRepository(jdbc).compare(batch,false);
          }
        };
        var enabled=new java.util.concurrent.atomic.AtomicBoolean(true);
        var comparison=new com.pinpop.savedplacecard.bootstrap.persistence.TransactionalSourceInformationComparisonUseCase(
            new SavedPlaceCardVerificationService(v4),comparisonRepository,transactions,enabled::get,()->true,null);
        var compareCommand=new CompareSourceInformationUseCase.Command(owner,url,composed.saveProof(),composed.selectedCandidateIds(),System.nanoTime()+8_000_000_000L,()->false);
        var compared=(CompareSourceInformationUseCase.Compared)comparison.compare(compareCommand);
        assertThat(compared.items()).hasSize(2);
        assertThat(compared.items().getFirst().incomingInformation().summary()).isEqualTo("마라 바지락을 판매해요.");
        assertThat(compared.items().get(1).incomingInformation()).isNull();
        assertThat(jdbc.sql("select count(*) from pinpop.user_sources where user_id=:owner").param("owner",owner).query(Integer.class).single()).isZero();
        enabled.set(false);
        assertThat(comparison.compare(compareCommand)).isEqualTo(new CompareSourceInformationUseCase.Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE));
        enabled.set(true);
        for(var invalid:List.of(
            new CompareSourceInformationUseCase.Command(UUID.randomUUID(),url,composed.saveProof(),composed.selectedCandidateIds(),System.nanoTime()+8_000_000_000L,()->false),
            new CompareSourceInformationUseCase.Command(owner,"https://www.instagram.com/p/Other123/",composed.saveProof(),composed.selectedCandidateIds(),System.nanoTime()+8_000_000_000L,()->false),
            new CompareSourceInformationUseCase.Command(owner,url,inventory,List.of(automatic.candidateId()),System.nanoTime()+8_000_000_000L,()->false)))
            assertThat(comparison.compare(invalid)).isEqualTo(new CompareSourceInformationUseCase.Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID));
        for(var closed:List.of(
            new CompareSourceInformationUseCase.Command(owner,url,composed.saveProof(),composed.selectedCandidateIds(),System.nanoTime()-1,()->false),
            new CompareSourceInformationUseCase.Command(owner,url,composed.saveProof(),composed.selectedCandidateIds(),System.nanoTime()+8_000_000_000L,()->true)))
            assertThat(comparison.compare(closed)).isEqualTo(new CompareSourceInformationUseCase.Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE));
        assertThat(comparisonReads).hasValue(1);
        var boundV4=new PlaceSaveProofV4Service(keys,clock,new SecureRandom(),c->{throw new AssertionError();},searches,cache,(o,j,r,d,e,b)->true);
        var binding=new PlaceSaveProofClaimsV4.AsyncBinding(UUID.randomUUID(),1,new byte[32],now+600);
        String boundInventory=boundV4.issueInventory(owner,"async-fixture",new VerifiedPlaceSaveHandoff.Source(url,"INSTAGRAM","POST",null),List.of(automatic),binding);
        var bound=(PlaceSelectionProofUseCase.Response)boundV4.compose(new PlaceSelectionProofUseCase.Command(owner,url,boundInventory,List.of(),List.of(new PlaceSelectionProofUseCase.Selection("AUTO",automatic.candidateId())),System.nanoTime()+3_000_000_000L));
        var rights=new java.util.concurrent.atomic.AtomicBoolean(true);
        var retention=new java.util.concurrent.atomic.AtomicBoolean(true);
        var boundComparison=new com.pinpop.savedplacecard.bootstrap.persistence.TransactionalSourceInformationComparisonUseCase(
            new SavedPlaceCardVerificationService(boundV4),comparisonRepository,transactions,()->true,retention::get,(o,j,r,d,e,b)->{
                assertThat(o).isEqualTo(owner);assertThat(j).isEqualTo(binding.jobId());assertThat(d).isEqualTo(binding.resultDigest());
                return rights.get();
            });
        var boundCommand=new CompareSourceInformationUseCase.Command(owner,url,bound.saveProof(),bound.selectedCandidateIds(),System.nanoTime()+8_000_000_000L,()->false);
        assertThat(boundComparison.compare(boundCommand)).isInstanceOf(CompareSourceInformationUseCase.Compared.class);
        rights.set(false);
        assertThat(boundComparison.compare(boundCommand)).isEqualTo(new CompareSourceInformationUseCase.Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID));
        rights.set(true);retention.set(false);
        assertThat(boundComparison.compare(boundCommand)).isEqualTo(new CompareSourceInformationUseCase.Failed(SavePlaceCardBatchResult.Reason.UNAVAILABLE));
        assertThat(comparisonReads).hasValue(2);
        var replay=new HmacSavedPlaceCardV3ReplayVerifier(key);
        var committed=new JdbcSavedPlaceCardCommittedReplayAdapter(jdbc);
        var useCase=new TransactionalSavedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(v4),new JdbcSavedPlaceCardPersistenceAdapter(jdbc),transactions,
            c->com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),committed,replay,()->true);
        var command=new SavePlaceCardBatchCommand(owner,composed.saveProof(),composed.selectedCandidateIds(),UUID.randomUUID().toString());
        var saved=useCase.save(command);assertThat(saved).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
        var rows=jdbc.sql("select p.provider_place_id,l.ai_annotation::text as annotation,l.source_context_snapshot_id is not null as context from pinpop.user_place_card_sources l join pinpop.provider_places p on p.id=l.provider_place_fk order by p.provider_place_id").query().listOfRows();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("context")).isEqualTo(true);assertThat(rows.get(0).get("annotation")).isNull();
        assertThat(rows.get(1).get("context")).isEqualTo(false);assertThat(rows.get(1).get("annotation").toString()).contains("USER_SELECTED").doesNotContain("마라","언덕집");
        var detail=new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV2QueryAdapter(jdbc,new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardQueryAdapter(jdbc));
        var items=((SavePlaceCardBatchResult.Saved)saved).items();
        assertThat(detail.findDetailV2(owner,items.get(0).cardId()).orElseThrow().sourceContexts()).hasSize(1);
        assertThat(detail.findDetailV2(owner,items.get(0).cardId()).orElseThrow().sourceContexts().getFirst().summary())
            .isEqualTo(mapped.snapshot().placeContexts().getFirst().placeContext().summary().text());
        assertThat(detail.findDetailV2(owner,items.get(1).cardId()).orElseThrow().sourceContexts()).isEmpty();
        var afterExpiry=new TransactionalSavedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(c->{throw new AssertionError("committed replay must not reopen proof");}),new JdbcSavedPlaceCardPersistenceAdapter(jdbc),transactions,
            c->{throw new AssertionError("committed replay must not schedule");},committed,replay,()->false);
        assertThat(afterExpiry.save(command)).isEqualTo(saved);
    }

    @Test void manualEmptyInventoryComposesSavesAndReadsIntroductionWithV20AndCurrentSaveLock() {
        UUID owner=UUID.randomUUID();
        jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",owner).update();
        jdbc.sql("create table if not exists public.flyway_schema_history(version text,success boolean)").update();
        jdbc.sql("insert into public.flyway_schema_history(version,success) select '20',true where not exists(select 1 from public.flyway_schema_history where version='20')").update();
        assertThat(ManualSourceContextCatalog.ready(jdbc)).isTrue();
        String url="https://www.instagram.com/reel/DemoPlace4X/",caption="카페무네 서울 용산구 청파로45길 3 3층 고양이와 쉬어요";
        var place=SourceContextV2Responses.place("카페무네","카페무네");place.put("entryEvidenceQuote",null);
        place.put("addressHint",SourceContextV2Responses.field("서울 용산구 청파로45길 3 3층","서울 용산구 청파로45길 3 3층"));
        place.put("attribution",SourceContextV2Responses.attribution("AVAILABLE",List.of()));
        place.put("summary",SourceContextV2Responses.summary("고양이와 쉬어요",List.of("고양이와 쉬어요")));
        var root=SourceContextV2Responses.root(List.of(place));root.put("nonCandidateMentions",List.of());
        var mapped=new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),caption,new SourceContextProfileV3().extraction());
        assertThat(mapped.snapshot()).isNotNull();
        var winner=(SourceContextCacheResult.Found)cache.insertOrRead(new SourceContextCacheWrite(UUID.randomUUID(),caption,mapped.snapshot(),mapped.digests(),Instant.now()),1500);
        var ref=new VerifiedPlaceSaveHandoff.SourceContextReference(winner.record().snapshotId(),mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256(),mapped.digests().extractionOutputSha256());
        var transaction=new TransactionTemplate(new JdbcTransactionManager(ds));
        var cipher=new com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher(Map.of("test",new byte[32]),"test",new SecureRandom());
        var digestKeys=new com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys(Map.of("test",new byte[32]),"test");
        var jobs=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore(jdbc,transaction,cipher,digestKeys);
        UUID request=UUID.randomUUID();
        var operation=com.pinpop.extractionjob.domain.ExtractionJobOperation.HOST_CREATE;
        var profile=com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2;
        var admitted=(com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Accepted)jobs.admit(
            new com.pinpop.extractionjob.application.port.out.ExtractionJobStore.AdmissionCommand(owner,UUID.randomUUID(),request,operation,null,url,url,null,null,null,null,
                new com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.CallerInput(owner,request,operation,null,url,null,null,null,profile),null,Instant.now(),true,true));
        UUID job=admitted.job().jobId();
        var worker=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore(jdbc,transaction,cipher,digestKeys,new tools.jackson.databind.ObjectMapper(),true);
        var lease=((com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Execute)worker.claim(job)).lease();
        assertThat(worker.markProviderDispatchStarted(lease)).isTrue();
        var empty=new QualityPlaceSelection.Field(null,List.of());
        var noCandidates=new PlaceCandidateResolutionResponseV4.Lookup(PlaceCandidateResolutionResponse.PlaceLookupStatus.NO_CANDIDATE,"KAKAO_ZERO_RESULTS",List.of(),false,0,0,0,"korean-admin-region-v2",new PlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0),false,List.of());
        var qualitySelection=new QualityPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",url,"REEL",null,"게시글",List.of()),
            List.of(new QualityPlaceSelection.Entry("pc-1",new QualityPlaceSelection.Field("카페무네",List.of()),empty,empty,new QualityPlaceSelection.Field("서울 용산구 청파로45길 3 3층",List.of()),empty,null,PlaceCandidateResolutionResponse.RegionStatus.MISSING,noCandidates,"NAMED",new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND","SEARCH"),null)),new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND","SEARCH"));
        var source=new VerifiedPlaceSaveHandoff.Source(url,"INSTAGRAM","REEL",null);
        var snapshot=new com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.SnapshotIdentity(ref.snapshotId(),ref.sourceContentSha256(),ref.extractionContractSha256(),ref.extractionOutputSha256(),Instant.EPOCH);
        assertThat(worker.complete(lease,new com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Completion(com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,snapshot,new com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.QualityData(qualitySelection,source,List.of())))).isTrue();
        var resultStore=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService(jdbc,cipher,new tools.jackson.databind.ObjectMapper(),true);
        var realAuthority=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority(jdbc,()->true,transaction);
        var reader=new com.pinpop.extractionjob.application.service.ExtractionSourceAuthorityService(resultStore,realAuthority);
        var current=(com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Resolved)reader.read(owner,job,1,750);
        assertThat(current.reference().snapshotId()).isEqualTo(ref.snapshotId());assertThat(current.placeContextIds()).containsExactly("pc-1");
        assertThat(reader.read(UUID.randomUUID(),job,1,750)).isEqualTo(new com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Rejected(com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Reason.INVALID));
        assertThat(reader.read(owner,job,2,750)).isEqualTo(new com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Rejected(com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Reason.INVALID));
        assertThat(transaction.<Boolean>execute(status->realAuthority.lockForSave(owner,job,1,current.binding().resultDigest(),current.binding().resultExpiresAt(),Instant.now().getEpochSecond()+100))).isTrue();
        String key="test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var keys=PlaceSaveProofKeyring.parse(key,"test");var clock=Clock.systemUTC();long now=clock.instant().getEpochSecond();
        var binding=new VerifiedPlaceSaveHandoff.AsyncBinding(job,1,current.binding().resultDigest(),current.binding().resultExpiresAt());
        var searches=new ManualPlaceSearchProofService(keys,clock,new SecureRandom());
        var proofs=new PlaceSaveProofV4Service(keys,clock,new SecureRandom(),c->{throw new AssertionError();},searches,cache,realAuthority::permits)
            .withManualSourceAuthority((o,j,r,b)->{
                var value=reader.read(o,j,r,b);
                if (value instanceof com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Resolved resolved)
                    return new ManualSourceAuthority.Resolved(new ManualSourceAuthority.Source(source.normalizedUrl(),source.platform(),source.resolvedContentType(),null),new ManualSourceAuthority.Reference(ref.snapshotId(),ref.sourceContentSha256(),ref.extractionContractSha256(),ref.extractionOutputSha256()),new ManualSourceAuthority.Binding(resolved.binding().jobId(),resolved.binding().resultRevision(),resolved.binding().resultDigest(),resolved.binding().resultExpiresAt()),resolved.placeContextIds());
                return new ManualSourceAuthority.Rejected(ManualSourceAuthority.Reason.valueOf(((com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Rejected)value).reason().name()));
            },()->ManualSourceContextCatalog.ready(jdbc));
        UUID searchId=UUID.randomUUID();String id="ms:"+searchId+":kakao:200123";
        var candidate=new ManualPlaceSearchUseCase.Candidate(id,"KAKAO","200123","카페무네",null,null,null,null,"서울 용산구 청파동3가 24-50","서울특별시 용산구 청파로45길 3",new BigDecimal("127"),new BigDecimal("37"),"https://place.map.kakao.com/200123",1,"NOT_CONSTRAINED");
        var search=searches.issue(owner,url,searchId,now-10,List.of(candidate));
        var response=(PlaceSelectionProofUseCase.Response)proofs.compose(new PlaceSelectionProofUseCase.Command(owner,url,null,List.of(search.token()),List.of(new PlaceSelectionProofUseCase.Selection("MANUAL",id,new PlaceSelectionProofUseCase.SourceContext(job,1,"pc-1"))),System.nanoTime()+3_000_000_000L));
        var handoff=(VerifiedPlaceSaveHandoff)proofs.verify(new VerifyPlaceSaveProofCommand(response.saveProof(),response.selectedCandidateIds(),owner));
        assertThat(handoff.selectedCandidates().getFirst().sourceContextReference()).isNotNull();
        var rights=new java.util.concurrent.atomic.AtomicBoolean(false);
        var locks=new java.util.concurrent.atomic.AtomicInteger();
        var authority=new com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase() {
            public boolean permits(UUID o,UUID j,long r,byte[] d,long e,long b){return true;}
            public boolean lockForSave(UUID o,UUID j,long r,byte[] d,long e,long p){
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                assertThat(o).isEqualTo(owner);assertThat(j).isEqualTo(job);assertThat(r).isEqualTo(1);assertThat(d).isEqualTo(current.binding().resultDigest());locks.incrementAndGet();return rights.get();
            }
        };
        var transactions=new TransactionTemplate(new JdbcTransactionManager(ds));
        var replay=new HmacSavedPlaceCardV3ReplayVerifier(key);
        var useCase=new TransactionalSavedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(proofs),new JdbcSavedPlaceCardPersistenceAdapter(jdbc),transactions,
            c->com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),new JdbcSavedPlaceCardCommittedReplayAdapter(jdbc),replay,()->true).withSelectionAuthority(authority);
        var command=new SavePlaceCardBatchCommand(owner,response.saveProof(),response.selectedCandidateIds(),UUID.randomUUID().toString());
        assertThat(useCase.save(command)).isEqualTo(new SavePlaceCardBatchResult.Failed(SavePlaceCardBatchResult.Reason.PROOF_INVALID));
        assertThat(jdbc.sql("select count(*) from pinpop.user_sources where user_id=:owner").param("owner",owner).query(Integer.class).single()).isZero();
        rights.set(true);var saved=(SavePlaceCardBatchResult.Saved)useCase.save(command);
        var card=saved.items().getFirst().cardId();
        assertThat(jdbc.sql("select ai_annotation::text from pinpop.user_place_card_sources where card_id=:card").param("card",card).query(String.class).single()).contains("USER_SELECTED");
        assertThat(jdbc.sql("select extract(epoch from s.provider_observed_at)::bigint from pinpop.provider_place_snapshots s join pinpop.user_place_card_sources l on l.provider_snapshot_id=s.id where l.card_id=:card").param("card",card).query(Long.class).single()).isEqualTo(now-10);
        assertThat(new JdbcSourceInformationRepository(jdbc).selected(owner,card).summary()).isEqualTo("고양이와 쉬어요");
        rights.set(false);int calls=locks.get();assertThat(useCase.save(command)).isEqualTo(saved);assertThat(locks.get()).isEqualTo(calls);
        assertThatThrownBy(()->jdbc.sql("update pinpop.user_place_card_sources set source_place_context_id='pc-2' where card_id=:card").param("card",card).update()).isInstanceOf(RuntimeException.class);
    }

}
