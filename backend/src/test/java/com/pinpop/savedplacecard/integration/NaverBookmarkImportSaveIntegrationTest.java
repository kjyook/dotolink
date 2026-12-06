package com.pinpop.savedplacecard.integration;

import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.in.NaverPlaceObservation;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.service.NaverCandidateFactory;
import com.pinpop.savedplacecard.worker.bookmarkimport.BookmarkLocalVerificationWorker;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition;
import com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.domain.bookmarkimport.*;
import com.pinpop.placeresolution.infrastructure.bookmarkimport.JdbcNaverBookmarkRights;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkDirectRowService;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.port.out.BookmarkDirectSaveStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkImportBatchService;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverMapPlaceService;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore;
import com.pinpop.savedplacecard.infrastructure.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NaverBookmarkImportSaveIntegrationTest {
    MapVisitPostgresFixture db;MapVisitPostgresFixture previous;
    @BeforeAll void start()throws Exception{
        db=new MapVisitPostgresFixture(43,MapVisitPostgresFixture.vectorImage());
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:"+db.postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()),"/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=naver-flow-disposable","-target=53","migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))){flyway.start();}
        var provision=db.postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
        assertThat(provision.getExitCode()).as(provision.getStderr()).isZero();
        assertThat(new JdbcEnrichmentIntentStore(db.jdbc).ready()).as("V51 runtime intent readiness").isTrue();previous=NaverMapSaveIntegrationTest.database;NaverMapSaveIntegrationTest.database=db;
    }
    @AfterAll void stop(){NaverMapSaveIntegrationTest.database=previous;if(db!=null)db.close();}
    @Test void predecessorOnlyV48AndV49KeepOrdinaryMapSaveReplayAndMaintenanceWithoutIntentTables()throws Exception{
        for(int version:new int[]{48,49})try(var prior=new MapVisitPostgresFixture(version,MapVisitPostgresFixture.vectorImage())){
            NaverMapSaveIntegrationTest.database=prior;
            try(var flow=new NaverMapSaveIntegrationTest.Flow()){
                var search=flow.search();
                var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();
                var proof=flow.compose(search,candidate);String key=UUID.randomUUID().toString();
                var saved=flow.save(proof,candidate,key);
                assertThat(flow.save(proof,candidate,key)).isEqualTo(saved);
                assertThat(prior.count("user_place_cards")).isOne();
                assertThat(prior.count("saved_place_card_batch_requests")).isOne();
                assertThat(prior.admin.sql("SELECT to_regclass('pinpop.private_enrichment_intents') IS NULL").query(Boolean.class).single()).isTrue();
                assertThat(new JdbcEnrichmentIntentStore(prior.jdbc).ready()).isFalse();
                prior.tx.executeWithoutResult(status->new com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentMaintenanceStore(prior.jdbc).purgeMetadata());
                assertThat(flow.reader.read(flow.owner,saved.cardId(),deadline())).isPresent();
            }finally{NaverMapSaveIntegrationTest.database=db;}
        }
    }
    @Test void newBookmarkLocalProofSavesCanonicalCategoryAndEnqueuesExactlyOnce() throws Exception {
        String policy = "synthetic-local-prepare.v1";
        try (var f = new Fixture(false, policy)) {
            var rights = activateDirectRights(f, policy);
            bookmarkVerificationRights(policy, true);
            f.tokens.withLocalRights(rights);
            f.saves.withBookmarkSaveProof(f.tokens);
            var queries = new CopyOnWriteArrayList<String>();
            String conflicting = """
                    {"title":"샘플카페","roadAddress":"서울특별시 중구 세종대로 2 2층","category":"카페"}
                    """;
            String firstLoose = """
                    {"title":"샘플카페","roadAddress":"서울특별시 중구 세종대로 1","category":"카페"}
                    """;
            String nextLoose = """
                    {"title":"샘플카페 본점","roadAddress":"서울특별시 중구 세종대로 1","category":"카페"}
                    """;
            String strict = """
                    {"title":"샘플카페 본점","roadAddress":"서울특별시 중구 세종대로 1 2층","category":"카페,디저트>카페"}
                    """;
            var payload = new java.util.concurrent.atomic.AtomicReference<>(localPayload(conflicting, firstLoose, strict));
            var httpStatus = new java.util.concurrent.atomic.AtomicInteger(200);
            f.flow.server.removeContext("/search/v1/local");
            f.flow.server.createContext("/search/v1/local", exchange -> {
                f.flow.dispatches.incrementAndGet();
                queries.add(exchange.getRequestURI().getQuery());
                byte[] body = payload.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(httpStatus.get(), body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            var acquisition = new BookmarkAcquisition() {
                public String shareId(BookmarkTarget target, long deadline, Runnable check) { check.run(); return "a".repeat(32); }
                public BookmarkSource.Page page(String share, int start, int cap, long deadline, Runnable check) {
                    check.run();
                    return new BookmarkSource.Page("합성 목록", 1, "fixed", List.of(new BookmarkSource.Row("1",
                            "샘플카페", "서울 중구 세종대로 1 2층", BookmarkSource.Eligibility.IMPORTABLE, null, "901")), 256);
                }
            };
            var service = new NaverBookmarkImportService(() -> true, policy, acquisition, f.tokens, f.flow.access,
                    f.flow.searches, f.flow.proofs, f.clock, System::nanoTime, millis -> {},
                    com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkImportTelemetry.noop(), rights, true);
            var item = service.preview(f.flow.owner, "https://naver.me/abcd1234", deadline(), () -> false).items().getFirst();
            assertThat(f.flow.dispatches).hasValue(0);
            var ready = service.resolve(f.flow.owner, item.itemToken(), deadline(), () -> false);
            assertThat(ready.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
            assertThat(queries).hasSize(1);
            assertThat(queries.getFirst()).contains("query=서울 중구 샘플카페", "display=5");
            assertThat(db.count("user_place_cards")).isZero();
            var secondItem = service.preview(f.flow.owner, "https://naver.me/abcd1234", deadline(), () -> false).items().getFirst();
            var secondReady = service.resolve(f.flow.owner, secondItem.itemToken(), deadline(), () -> false);
            assertThat(secondReady.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
            var duplicate = new SaveNaverBookmarkImportBatchUseCase.Row(secondItem.itemId(), UUID.randomUUID().toString(),
                    secondReady.saveAuthorizationToken(), secondReady.saveRequest().saveProof(),
                    secondReady.saveRequest().selectedCandidateIds().getFirst(), null);
            var row = new SaveNaverBookmarkImportBatchUseCase.Row(item.itemId(), UUID.randomUUID().toString(),
                    ready.saveAuthorizationToken(), ready.saveRequest().saveProof(), ready.saveRequest().selectedCandidateIds().getFirst(), null);
            assertThatThrownBy(() -> f.saves.save(new SaveNaverMapPlaceUseCase.Command(f.flow.owner,
                    row.saveProof(), row.candidateId(), UUID.randomUUID().toString(), null, deadline(),
                    com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2, false)))
                    .isInstanceOf(SaveNaverMapPlaceUseCase.Rejected.class);
            var saved = f.batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst();
            assertThat(saved.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(saved.placeId()).isEqualTo(NaverPublicPlaceIdentity.fromProjection("샘플카페 본점",
                    "서울특별시 중구 세종대로 1 2층", null).publicId().value());
            assertThat(db.admin.sql("select library_category from pinpop.place_observations where evidence_kind='NAVER_LOCAL'")
                    .query(String.class).single()).isEqualTo("CAFE");
            var reused = f.batch.save(f.flow.owner, List.of(duplicate), deadline()).rows().getFirst();
            assertThat(reused.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.ALREADY_SAVED);
            assertThat(reused.cardId()).isEqualTo(saved.cardId());
            assertThat(db.count("private_enrichment_intents")).isOne();
            payload.set(localPayload(conflicting, firstLoose, nextLoose, conflicting, conflicting));
            var looseItem = service.preview(f.flow.owner, "https://naver.me/abcd1234", deadline(), () -> false).items().getFirst();
            var loose = service.resolve(f.flow.owner, looseItem.itemToken(), deadline(), () -> false);
            assertThat(loose.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
            var looseProof = f.flow.proofs.verify(f.flow.owner, f.tokens.unwrapForImport(loose.saveRequest().saveProof()),
                    loose.saveRequest().selectedCandidateIds(), deadline());
            assertThat(looseProof.selections().getFirst().observation().observation().content().name()).isEqualTo("샘플카페");

            payload.set(localPayload());
            assertThat(service.resolve(f.flow.owner, looseItem.itemToken(), deadline(), () -> false).state())
                    .isEqualTo(NaverBookmarkImportUseCase.ResolutionState.NEEDS_CHECK);
            payload.set(localPayload(firstLoose, "{\"title\":42}"));
            assertThat(service.resolve(f.flow.owner, looseItem.itemToken(), deadline(), () -> false).state())
                    .isEqualTo(NaverBookmarkImportUseCase.ResolutionState.NEEDS_CHECK);
            httpStatus.set(429);
            payload.set("{\"error\":{\"errorCode\":\"429\"}}");
            assertThatThrownBy(() -> service.resolve(f.flow.owner, looseItem.itemToken(), deadline(), () -> false))
                    .isInstanceOfSatisfying(NaverBookmarkImportUseCase.Rejected.class, failure -> {
                        assertThat(failure.code()).isEqualTo(NaverBookmarkImportUseCase.Code.RATE_LIMITED);
                        assertThat(failure.retryAfterSeconds()).isEqualTo(60);
                    });
            bookmarkVerificationRights(policy, false);
            assertThat(f.batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst().cardId()).isEqualTo(saved.cardId());
            var fresh = new SaveNaverBookmarkImportBatchUseCase.Row(item.itemId(), UUID.randomUUID().toString(),
                    ready.saveAuthorizationToken(), ready.saveRequest().saveProof(), ready.saveRequest().selectedCandidateIds().getFirst(), null);
            var denied = f.batch.save(f.flow.owner, List.of(fresh), deadline()).rows().getFirst();
            assertThat(denied.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.REJECTED);
            assertThat(denied.reason()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.Reason.TOKEN_INVALID);
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.count("private_enrichment_intents")).isOne();
            assertThat(f.flow.dispatches).hasValue(6);
        }
    }

    private static String localPayload(String... items) {
        return "{\"total\":5,\"items\":[" + String.join(",", items) + "]}";
    }

    @Test void ordinaryMapSaveUsesTheSameAtomicDeferredIntentWithoutImportAuthorization()throws Exception{
        try(var f=new Fixture()){
            f.intents.withDeferredProduction(()->true);
            var search=f.flow.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();
            var proof=f.flow.compose(search,candidate);var command=new SaveNaverMapPlaceUseCase.Command(f.flow.owner,proof.saveProof(),candidate.candidateId(),UUID.randomUUID().toString(),null,deadline(),com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2,true);
            var unavailable=mock(EnrichmentIntentUseCase.class);when(unavailable.deferredProductionEnabled()).thenReturn(true);
            doThrow(new IllegalStateException("fixture intent write failure")).when(unavailable).recordSaved(any(),any(),any(),any(),any(),any());
            f.saves.withBookmarkImport(null,unavailable);
            assertThatThrownBy(()->f.saves.save(command)).isInstanceOf(RuntimeException.class);
            for(String table:List.of("user_place_cards","saved_place_card_batch_requests","private_enrichment_intents","myhome_activity"))assertThat(db.count(table)).as(table).isZero();
            f.saves.withBookmarkImport(null,f.intents);var saved=f.saves.save(command);
            assertThat(f.saves.save(command)).isEqualTo(saved);
            for(String table:List.of("user_place_cards","saved_place_card_batch_requests","private_enrichment_intents","myhome_activity"))assertThat(db.count(table)).as(table).isOne();
            assertThat(db.admin.sql("SELECT queue_policy FROM pinpop.private_enrichment_intents").query(String.class).single()).isEqualTo("deferred-enrichment.v2");
            assertThat(db.count("shared_place_enrichment_jobs")).isZero();
        }
    }
    @Test void v51OverflowIsDurableAcrossReadAndReplayAndDoesNotExpireAfterADay()throws Exception{
        try(var f=new Fixture()){
            f.intents.withDeferredProduction(()->true);when(f.intentStore.waitingCapacity(f.flow.owner)).thenReturn(false);
            var row=f.prepare(false);var accepted=f.batch.save(f.flow.owner,List.of(row),deadline());
            var cardId=accepted.rows().getFirst().cardId();
            assertThat(accepted.rows().getFirst().enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.WAITING);
            assertThat(db.admin.sql("SELECT state FROM pinpop.private_enrichment_intents WHERE card_id=:card").param("card",cardId).query(String.class).single()).isEqualTo("DEFERRED_CAPACITY");
            var before=db.admin.sql("SELECT id,first_accepted_at,request_id,generation FROM pinpop.private_enrichment_intents WHERE card_id=:card").param("card",cardId).query().singleRow();
            assertThat(f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst().cardId()).isEqualTo(cardId);
            assertThat(db.admin.sql("SELECT id,first_accepted_at,request_id,generation FROM pinpop.private_enrichment_intents WHERE card_id=:card").param("card",cardId).query().singleRow()).isEqualTo(before);
            db.admin.sql("UPDATE pinpop.private_enrichment_intents SET first_accepted_at=first_accepted_at-interval '30 hours' WHERE card_id=:card").param("card",cardId).update();
            f.intents.withDeferredProduction(()->false);
            var view=f.intents.queryDeferred(f.flow.owner,List.of(cardId),deadline()).getFirst();
            assertThat(view.waitState()).isEqualTo("DEFERRED_CAPACITY");assertThat(view.status().canRetry()).isFalse();
            assertThat(view.executionStartedAt()).isNull();assertThat(view.executionDeadline()).isNull();
            assertThat(db.count("shared_place_enrichment_jobs")).isZero();
        }
    }
    @Test void observedPartialListResolvesThroughRealLocalProofAndCommitsOneIntentWithCard()throws Exception{
        try(var f=new Fixture()){
            var prepared=f.prepare(true);int before=f.flow.dispatches.get();var result=f.batch.save(f.flow.owner,List.of(prepared),deadline());
            assertThat(result.rows().getFirst().state()).as("%s",result.rows().getFirst()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(result.rows().getFirst().enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.WAITING);
            assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("private_enrichment_intents")).isEqualTo(1);
            assertThat(db.count("place_reward_groups")).isOne();assertThat(db.count("myhome_activity")).isOne();
            assertThat(db.count("shared_place_enrichment_jobs")).isZero();assertThat(f.flow.dispatches.get()).isEqualTo(before);
            var accepted=db.admin.sql("SELECT first_accepted_at,expires_at,generation FROM pinpop.private_enrichment_intents").query().singleRow();
            var replay=f.batch.save(f.flow.owner,List.of(prepared),deadline()).rows().getFirst();assertThat(replay.cardId()).isEqualTo(result.rows().getFirst().cardId());assertThat(replay.state()).isEqualTo(result.rows().getFirst().state());
            assertThat(db.admin.sql("SELECT first_accepted_at,expires_at,generation FROM pinpop.private_enrichment_intents").query().singleRow()).isEqualTo(accepted);
        }
    }
    @Test void expiredAuthorizationStillRecoversExactReceiptButCannotCreateNewSaveOrChangeKeyBody()throws Exception{
        try(var f=new Fixture()){
            var row=f.prepare(false);var first=f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst();assertThat(first.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            f.clock.offset=Duration.ofHours(1);assertThat(f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst().cardId()).isEqualTo(first.cardId());
            var changed=new SaveNaverBookmarkImportBatchUseCase.Row(row.itemId(),row.idempotencyKey(),row.saveAuthorizationToken()+"x",row.saveProof(),row.candidateId(),null);
            assertThat(f.batch.save(f.flow.owner,List.of(changed),deadline()).rows().getFirst().reason()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.Reason.IDEMPOTENCY_CONFLICT);
            var freshKey=new SaveNaverBookmarkImportBatchUseCase.Row(row.itemId(),UUID.randomUUID().toString(),row.saveAuthorizationToken(),row.saveProof(),row.candidateId(),null);
            assertThat(f.batch.save(f.flow.owner,List.of(freshKey),deadline()).rows().getFirst().reason()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.Reason.SNAPSHOT_EXPIRED);
            assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("private_enrichment_intents")).isEqualTo(1);
        }
    }
    @Test void twoDevicesSameRowAndRepeatedCanonicalRowsDoNotDuplicateCardsOrIntents()throws Exception{
        try(var f=new Fixture();var pool=Executors.newFixedThreadPool(2)){
            var row=f.prepare(false);var gate=new CountDownLatch(1);
            var a=pool.submit(()->{gate.await();return f.batch.save(f.flow.owner,List.of(row),deadline());});
            var b=pool.submit(()->{gate.await();return f.batch.save(f.flow.owner,List.of(row),deadline());});gate.countDown();
            assertThat(a.get(10,TimeUnit.SECONDS).rows().getFirst().cardId()).isEqualTo(b.get(10,TimeUnit.SECONDS).rows().getFirst().cardId());
            var again=f.prepare(false);assertThat(f.batch.save(f.flow.owner,List.of(again),deadline()).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.ALREADY_SAVED);
            assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("private_enrichment_intents")).isEqualTo(1);
        }
    }
    @Test void structuralFailureMakesZeroMutationsAndMixedTokenFailureDoesNotRollbackPriorCommit()throws Exception{
        try(var f=new Fixture()){
            var row=f.prepare(false);assertThatThrownBy(()->f.batch.save(f.flow.owner,List.of(row,row),deadline())).isInstanceOf(SaveNaverMapPlaceUseCase.Rejected.class);
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("private_enrichment_intents")).isZero();
            var bad=new SaveNaverBookmarkImportBatchUseCase.Row(UUID.randomUUID(),UUID.randomUUID().toString(),row.saveAuthorizationToken(),row.saveProof(),row.candidateId(),null);
            var result=f.batch.save(f.flow.owner,List.of(row,bad),deadline());assertThat(result.rows().get(0).state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(result.rows().get(1).reason()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.Reason.TOKEN_INVALID);assertThat(db.count("user_place_cards")).isEqualTo(1);
        }
    }
    @Test void intentFailureRollsBackCardBindingReceiptAndRetryCanSaveExactlyOnce()throws Exception{
        try(var f=new Fixture()){
            var row=f.prepare(false);var failing=mock(EnrichmentIntentUseCase.class);when(failing.available()).thenReturn(true);
            doThrow(new IllegalStateException("synthetic intent persistence failure")).when(failing).recordSaved(any(),any(),any(),any(),any(),any());
            f.saves.withBookmarkImport(f.tokens,failing);var failed=f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst();assertThat(failed.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.UNKNOWN);
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("private_enrichment_intents")).isZero();
            assertThat(db.count("place_reward_groups")).isZero();assertThat(db.count("myhome_activity")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();
            f.saves.withBookmarkImport(f.tokens,f.intents);assertThat(f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("private_enrichment_intents")).isEqualTo(1);
        }
    }
    @Test void committedButLostResponseReplaysWithoutSendingAnyProviderRequest()throws Exception{
        try(var f=new Fixture()){
            var row=f.prepare(false);var uncertain=new SaveNaverBookmarkImportBatchService(command->{f.saves.save(command);throw new IllegalStateException("synthetic response loss after commit");},f.intents,System::nanoTime);
            assertThat(uncertain.save(f.flow.owner,List.of(row),deadline()).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.UNKNOWN);
            int before=f.flow.dispatches.get();assertThat(f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(f.flow.dispatches.get()).isEqualTo(before);assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("private_enrichment_intents")).isEqualTo(1);
        }
    }
    @Test void typedCapacityExhaustionCommitsCardReceiptActivityAndDurableNotQueued()throws Exception{
        try(var f=new Fixture()){
            var row=f.prepare(false);when(f.intentStore.waitingCapacity(f.flow.owner)).thenReturn(false);
            var saved=f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst();assertThat(saved.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);assertThat(saved.enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.NOT_QUEUED);assertThat(saved.enrichment().reason()).isEqualTo(EnrichmentIntentUseCase.Reason.BACKLOG_FULL);
            for(String table:List.of("user_place_cards","saved_place_card_batch_requests","private_enrichment_intents","myhome_activity"))assertThat(db.count(table)).as(table).isOne();
            assertThat(db.admin.sql("SELECT state FROM pinpop.private_enrichment_intents").query(String.class).single()).isEqualTo("NOT_QUEUED");assertThat(db.count("shared_place_enrichment_jobs")).isZero();
        }
    }
    @Test void realOwnerPurgeTombstoneBlocksQueryRetryNewSaveAndWaitingAdmission()throws Exception{
        try(var f=new Fixture(true)){
            var row=f.prepare(false);var saved=f.batch.save(f.flow.owner,List.of(row),deadline()).rows().getFirst();var extra=f.prepare(false,"합성다른카페");int calls=f.flow.dispatches.get();
            db.admin.sql("INSERT INTO pinpop.place_rights_purge_tombstones(owner_id,data_epoch,purged_at) VALUES(:owner,:epoch,clock_timestamp())").param("owner",f.flow.owner).param("epoch",f.flow.access.state(f.flow.owner).dataEpoch()).update();
            assertThat(f.flow.access.state(f.flow.owner).rightsPurged()).isTrue();
            assertThatThrownBy(()->f.intents.query(f.flow.owner,List.of(saved.cardId()),deadline())).isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.ACCESS_DENIED));
            assertThatThrownBy(()->f.intents.retry(f.flow.owner,saved.cardId(),1,UUID.randomUUID().toString(),deadline())).isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.ACCESS_DENIED));
            for(var denied:List.of(row,extra))assertThatThrownBy(()->f.batch.save(f.flow.owner,List.of(denied),deadline())).isInstanceOfSatisfying(NaverBookmarkImportUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED));
            assertThat(f.intents.tick()).isPositive();assertThat(db.admin.sql("SELECT state FROM pinpop.private_enrichment_intents").query(String.class).single()).isEqualTo("BLOCKED");assertThat(f.flow.dispatches.get()).isEqualTo(calls);
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("saved_place_card_batch_requests")).isOne();assertThat(db.count("shared_place_enrichment_jobs")).isZero();assertThat(db.count("private_enrichment_retry_receipts")).isZero();
        }
    }
    @Test void tenDistinctRowsCommitCardsReceiptsIntentsAndRewardActivityWithoutProviderWait()throws Exception{
        try(var f=new Fixture()){
            long preparation=System.nanoTime();var rows=new ArrayList<SaveNaverBookmarkImportBatchUseCase.Row>();
            for(int n=0;n<10;n++)rows.add(f.prepare(false,"합성카페"+n));
            double preparationMs=(System.nanoTime()-preparation)/1e6,resolveMs=f.resolveNanos/1e6;int before=f.flow.dispatches.get();
            var rowNanos=new ArrayList<Long>();var measured=new SaveNaverBookmarkImportBatchService(command->{long start=System.nanoTime();try{return f.saves.save(command);}finally{rowNanos.add(System.nanoTime()-start);}},f.intents,System::nanoTime);
            long started=System.nanoTime();var saved=measured.save(f.flow.owner,rows,deadline());double batchMs=(System.nanoTime()-started)/1e6;
            assertThat(saved.rows()).hasSize(10).allSatisfy(i->assertThat(i.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED));
            for(String table:List.of("user_place_cards","private_enrichment_intents","saved_place_card_batch_requests","place_reward_groups","myhome_activity"))assertThat(db.count(table)).as(table).isEqualTo(10);
            assertThat(f.flow.dispatches.get()).isEqualTo(before);assertThat(db.count("shared_place_enrichment_jobs")).isZero();
            var replay=f.batch.save(f.flow.owner,rows,deadline());assertThat(replay.rows()).extracting(SaveNaverBookmarkImportBatchUseCase.Item::cardId).containsExactlyElementsOf(saved.rows().stream().map(SaveNaverBookmarkImportBatchUseCase.Item::cardId).toList());
            var repeated=f.prepare(false,"합성카페0");assertThat(f.batch.save(f.flow.owner,List.of(repeated),deadline()).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.ALREADY_SAVED);
            assertThat(db.count("myhome_activity")).isEqualTo(10);assertThat(db.count("place_reward_groups")).isEqualTo(10);
            var home=new com.pinpop.myhome.infrastructure.JdbcMyHomeStore(db.jdbc,ignored->new byte[0]);
            db.tx.executeWithoutResult(status->{home.lockActiveOwner(f.flow.owner);home.requireRelease();home.bootstrap(f.flow.owner);com.pinpop.myhome.application.service.MyHomeActivitySync.consume(home,f.flow.owner);});
            long ledger=db.admin.sql("SELECT count(*) FROM pinpop.myhome_ledger WHERE owner_id=:owner").param("owner",f.flow.owner).query(Long.class).single();
            db.tx.executeWithoutResult(status->com.pinpop.myhome.application.service.MyHomeActivitySync.consume(home,f.flow.owner));
            assertThat(db.admin.sql("SELECT count(*) FROM pinpop.myhome_ledger WHERE owner_id=:owner").param("owner",f.flow.owner).query(Long.class).single()).isEqualTo(ledger);assertThat(ledger).isPositive();
            var eleven=new ArrayList<>(rows);eleven.add(repeated);long receipts=db.count("saved_place_card_batch_requests");assertThatThrownBy(()->f.batch.save(f.flow.owner,eleven,deadline())).isInstanceOf(SaveNaverMapPlaceUseCase.Rejected.class);assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(receipts);
            rowNanos.sort(Long::compareTo);System.out.printf(Locale.ROOT,"CONTROLLED import rows=10 independentPreviewsAndResolveMs=%.1f localResolveMs=%.1f saveBatchMs=%.1f rowP50Ms=%.1f rowP95Ms=%.1f enrichmentJobs=0 liveProviderCalls=0%n",preparationMs,resolveMs,batchMs,rowNanos.get(4)/1e6,rowNanos.get(9)/1e6);
        }
    }
    @Test void v52DirectRowsSaveReadAndReplayWithoutLocalAndKeepExistingLocalOnPurge()throws Exception {
        try (var f = new Fixture()) {
            var local = f.batch.save(f.flow.owner, List.of(f.prepare(false)), deadline()).rows().getFirst();
            assertThat(local.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            String policy = "synthetic-approved.v1";
            var rights = new JdbcNaverBookmarkRights(() -> db.jdbc, policy);
            assertThat(rights.ready()).isTrue();
            assertThat(rights.active(policy, deadline())).isFalse();
            db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'ACTIVE')").param("revision", policy).query().singleRow();
            f.flow.access.withBookmarkRights(revision -> rights.state(revision).readable());
            var tx = new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            var direct = new SaveNaverBookmarkDirectRowService(policy, () -> true, tx,
                    new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights), f.flow.access, f.tokens, rights::ready);
            var mapSave = mock(SaveNaverMapPlaceUseCase.class);
            var batch = new SaveNaverBookmarkImportBatchService(mapSave, f.intents, System::nanoTime,
                    com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry.noop(), direct);
            var sourceRows = List.of(
                    new BookmarkSource.Row("1", "샘플카페", "서울특별시 중구 세종대로 1", BookmarkSource.Eligibility.IMPORTABLE, null, "101"),
                    new BookmarkSource.Row("2", "합성 카페 2", "서울 중구 합성로 2 지하1층 201호", BookmarkSource.Eligibility.IMPORTABLE, null, "102"),
                    new BookmarkSource.Row("3", "합성 카페 3", "서울 중구 합성동 3", BookmarkSource.Eligibility.IMPORTABLE, null, "103"),
                    new BookmarkSource.Row("4", "합성 카페 4", "서울 중구 합성로 4", BookmarkSource.Eligibility.IMPORTABLE, null, "104"));
            var acquisition = new BookmarkAcquisition() {
                public String shareId(BookmarkTarget target, long deadline, Runnable check) { check.run(); return "a".repeat(32); }
                public BookmarkSource.Page page(String share, int start, int cap, long deadline, Runnable check) {
                    check.run(); return new BookmarkSource.Page("합성 목록", 4, "fixed", sourceRows, 256);
                }
            };
            var localSearch = mock(com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.class);
            var mapProofs = mock(com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.class);
            var service = new NaverBookmarkImportService(() -> true, policy, acquisition, f.tokens, f.flow.access,
                    localSearch, mapProofs, f.clock, System::nanoTime, millis -> { },
                    com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkImportTelemetry.noop(), rights);
            var preview = service.preview(f.flow.owner, "https://naver.me/abcd1234", deadline(), () -> false);
            var rows = preview.items().stream().map(item -> {
                var ready = service.resolve(f.flow.owner, item.itemToken(), deadline(), () -> false);
                assertThat(ready.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
                return new SaveNaverBookmarkImportBatchUseCase.Row(item.itemId(), UUID.randomUUID().toString(),
                        ready.saveAuthorizationToken(), ready.saveRequest().saveProof(), ready.saveRequest().selectedCandidateIds().getFirst(), null);
            }).toList();
            try (var pool = Executors.newFixedThreadPool(2)) {
                var gate = new CountDownLatch(1);
                var first = pool.submit(() -> { gate.await(); return batch.save(f.flow.owner, List.of(rows.get(1)), deadline()).rows().getFirst(); });
                var second = pool.submit(() -> { gate.await(); return batch.save(f.flow.owner, List.of(rows.get(1)), deadline()).rows().getFirst(); });
                gate.countDown();
                var committed = first.get(10, TimeUnit.SECONDS);
                var replayed = second.get(10, TimeUnit.SECONDS);
                assertThat(committed.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
                assertThat(replayed).usingRecursiveComparison().ignoringFields("enrichment.evaluatedAt").isEqualTo(committed);
                assertThat(committed.enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.NOT_REQUESTED);
                assertThat(replayed.enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.NOT_REQUESTED);
            }
            var saved = batch.save(f.flow.owner, rows, deadline()).rows();
            assertThat(saved).extracting(SaveNaverBookmarkImportBatchUseCase.Item::state).containsExactly(
                    SaveNaverBookmarkImportBatchUseCase.State.ALREADY_SAVED, SaveNaverBookmarkImportBatchUseCase.State.SAVED,
                    SaveNaverBookmarkImportBatchUseCase.State.SAVED, SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(saved.getFirst().cardId()).isEqualTo(local.cardId());
            for (int index = 1; index < saved.size(); index++) {
                var result = saved.get(index);
                var projected = f.flow.reader.read(f.flow.owner, result.cardId(), deadline()).orElseThrow();
                assertThat(projected.observation().evidenceKind()).isEqualTo(NeutralSavedPlaceProjection.EvidenceKind.NAVER_BOOKMARK);
                assertThat(projected.observation().mapAction().mode()).isEqualTo(NeutralSavedPlaceProjection.MapActionMode.SEARCH);
                assertThat(projected.observation().coordinate()).isNull();
                assertThat(projected.visitAvailability()).isEqualTo(NeutralSavedPlaceProjection.RewardEligibility.LOCATION_UNVERIFIED);
                assertThat(result.enrichment().state()).isEqualTo(EnrichmentIntentUseCase.State.NOT_REQUESTED);
                assertThat(result.placeId()).isEqualTo(NaverBookmarkPlace.from(sourceRows.get(index)).orElseThrow().identity().publicId().value());
                var detail = f.flow.reader.detail(f.flow.owner, result.cardId(), deadline()).orElseThrow();
                assertThat(detail.detail().place().identityScheme()).isEqualTo("NAVER_LOCAL_PUBLIC_V1");
                assertThat(detail.detail().sources().items()).singleElement().satisfies(source -> {
                    assertThat(source.platform()).isEqualTo("PINPOP_MAP");
                    assertThat(source.url()).isNull();
                    assertThat(source.comparison()).isNull();
                });
            }
            var ids = saved.stream().map(SaveNaverBookmarkImportBatchUseCase.Item::cardId).toList();
            var library = NaverNeutralLibraryIntegrationTest.reader(f.flow);
            var libraryQuery = new com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Query(
                    f.flow.owner, "LIBRARY_UX", null, "ALL", "ALL", "RECENT", false, 20, null, true, true, null, "neutral-v2", false);
            assertThat(library.read(libraryQuery, deadline()).items()).extracting(
                    com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Item::cardId)
                    .containsExactlyInAnyOrderElementsOf(ids);
            var map = NaverNeutralMapIntegrationTest.reader(f.flow).read(NaverNeutralMapIntegrationTest.query(f.flow, null), deadline());
            assertThat(map.items()).extracting(com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase.Item::cardId)
                    .containsExactly(local.cardId());
            var courseRows = courseCards(f, ids.subList(1, 4));
            assertThat(courseRows).hasSize(3).allSatisfy(card -> {
                assertThat(card.neutral().location()).isNull();
                assertThat(card.neutral().mapAction().mode()).isEqualTo("SEARCH");
            });
            // Read an existing visit history; Bookmark evidence itself cannot create a location visit.
            NaverNeutralRecentVisitsIntegrationTest.seed(f.flow.owner, ids.getLast(), 1, 0);
            var visits = NaverNeutralRecentVisitsIntegrationTest.service(f.flow).read(f.flow.owner, "neutral-v2");
            assertThat(visits).isInstanceOfSatisfying(
                    com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Success.class,
                    result -> assertThat(result.visits()).hasSize(1).allSatisfy(visit -> assertThat(visit.cardId()).isEqualTo(ids.getLast())));
            assertThat(db.count("user_place_cards")).isEqualTo(4);
            assertThat(db.count("private_enrichment_intents")).isOne();
            assertThat(db.count("myhome_activity")).isOne();
            verifyNoInteractions(localSearch, mapProofs, mapSave);

            db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'READ_ONLY')").param("revision", policy).query().singleRow();
            f.clock.offset = Duration.ofHours(1);
            assertThat(batch.save(f.flow.owner, rows, deadline()).rows()).extracting(SaveNaverBookmarkImportBatchUseCase.Item::cardId)
                    .containsExactlyElementsOf(saved.stream().map(SaveNaverBookmarkImportBatchUseCase.Item::cardId).toList());
            assertThat(f.flow.reader.read(f.flow.owner, saved.getLast().cardId(), deadline())).isPresent();
            f.clock.offset = Duration.ZERO;
            var localProof = f.prepare(false, "합성 카페 4", "서울 중구 합성로 4");
            var promoted = f.batch.save(f.flow.owner, List.of(localProof), deadline()).rows().getFirst();
            assertThat(promoted.cardId()).isEqualTo(saved.getLast().cardId());
            assertThat(f.flow.reader.read(f.flow.owner, promoted.cardId(), deadline()).orElseThrow().observation().evidenceKind())
                    .isEqualTo(NeutralSavedPlaceProjection.EvidenceKind.NAVER_LOCAL);
            db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'REVOKED')").param("revision", policy).query().singleRow();
            assertThatThrownBy(() -> batch.save(f.flow.owner, rows, deadline())).isInstanceOfSatisfying(NaverBookmarkImportUseCase.Rejected.class,
                    rejected -> assertThat(rejected.code()).isEqualTo(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED));
            assertThatThrownBy(() -> f.flow.reader.read(f.flow.owner, saved.get(2).cardId(), deadline())).isInstanceOf(RuntimeException.class);
            db.admin.sql("select pinpop.purge_revoked_naver_bookmarks(:revision)").param("revision", policy).query().singleRow();
            assertThat(db.count("naver_bookmark_public_observations")).isZero();
            assertThat(db.count("naver_bookmark_place_aliases")).isZero();
            assertThat(db.count("naver_bookmark_save_bindings")).isZero();
            assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(2);
            assertThat(db.count("user_place_cards")).isEqualTo(4);
            assertThat(f.flow.reader.read(f.flow.owner, local.cardId(), deadline()).orElseThrow().observation().evidenceKind())
                    .isEqualTo(NeutralSavedPlaceProjection.EvidenceKind.NAVER_LOCAL);
        }
    }
    @Test void v52DirectAliasConflictsAndFailedRowsDoNotLeaveWritesOrStopOtherRows()throws Exception {
        String policy = "synthetic-conflicts.v1";
        try (var f = new Fixture(false, policy)) {
            var rights = activateDirectRights(f, policy);
            var store = spy(new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var batch = directBatch(f, policy, rights, store);
            var first = bookmarkRow(f, policy, rights, "처음 장소", "서울 중구 합성로 1", "901");
            var reusedSid = bookmarkRow(f, policy, rights, "다른 장소", "서울 중구 합성로 2", "901");
            var reusedTuple = bookmarkRow(f, policy, rights, "처음 장소", "서울 중구 합성로 1", "902");
            var rollback = bookmarkRow(f, policy, rights, "롤백 장소", "서울 중구 합성로 3", "903");
            var last = bookmarkRow(f, policy, rights, "마지막 장소", "서울 중구 합성로 4", "904");
            doAnswer(invocation -> {
                Object saved = invocation.callRealMethod();
                var claims = invocation.<com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase.Claims>getArgument(0);
                if (claims.sid().equals("903")) throw new BookmarkDirectSaveStore.Rejected(BookmarkDirectSaveStore.Code.IDENTITY_CONFLICT);
                return saved;
            }).when(store).save(any(), any(), any());

            var items = batch.save(f.flow.owner, List.of(first, reusedSid, reusedTuple, rollback, last), deadline()).rows();
            assertThat(items).extracting(SaveNaverBookmarkImportBatchUseCase.Item::state).containsExactly(
                    SaveNaverBookmarkImportBatchUseCase.State.SAVED, SaveNaverBookmarkImportBatchUseCase.State.REJECTED,
                    SaveNaverBookmarkImportBatchUseCase.State.REJECTED, SaveNaverBookmarkImportBatchUseCase.State.REJECTED,
                    SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            assertThat(items.subList(1, 4)).extracting(SaveNaverBookmarkImportBatchUseCase.Item::reason)
                    .containsOnly(SaveNaverBookmarkImportBatchUseCase.Reason.IDENTITY_CONFLICT);
            assertThat(db.admin.sql("select sid from pinpop.naver_bookmark_place_aliases order by sid").query(String.class).list())
                    .containsExactly("901", "904");
            for (String table : List.of("user_place_cards", "user_sources", "place_observations", "place_observation_rights",
                    "naver_public_places", "naver_bookmark_public_observations", "naver_bookmark_save_bindings",
                    "saved_place_card_batch_requests", "saved_place_card_batch_results")) {
                assertThat(db.count(table)).as(table).isEqualTo(2);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void v52DirectSaveReusesLocalCardAfterPublicCacheRemoval(boolean legacyObservation)throws Exception {
        String policy = "synthetic-rootless.v1";
        try (var f = new Fixture(false, policy)) {
            var search = f.flow.search();
            var candidate = (com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate) search.results().getFirst();
            var local = f.flow.save(f.flow.compose(search, candidate), candidate, UUID.randomUUID().toString());
            var ownerBinding = db.admin.sql("select neutral_place_id from pinpop.user_place_cards where id=:card")
                    .param("card", local.cardId()).query(UUID.class).single();
            NaverNeutralRecentVisitsIntegrationTest.seed(f.flow.owner, local.cardId(), 1, 0);
            if (legacyObservation) {
                NaverPublicIdentityIntegrationTest.legacy(f.flow.owner);
                assertThat(f.flow.reader.read(f.flow.owner, local.cardId(), deadline()).orElseThrow().placeId())
                        .isEqualTo(ownerBinding);
            } else {
                db.admin.sql("delete from pinpop.naver_public_places where id=:place").param("place", local.placeId()).update();
            }
            assertThat(db.admin.sql("select public_place_id is null from pinpop.place_identities where id=:id")
                    .param("id", ownerBinding).query(Boolean.class).single()).isTrue();

            var rights = activateDirectRights(f, policy);
            var batch = directBatch(f, policy, rights, new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var row = bookmarkRow(f, policy, rights, "샘플카페", "서울특별시 중구 세종대로 1", "907");
            var saved = batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst();
            assertThat(saved.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.ALREADY_SAVED);
            assertThat(saved.cardId()).isEqualTo(local.cardId());
            assertThat(saved.placeId()).isEqualTo(local.placeId());
            assertThat(db.admin.sql("select id from pinpop.place_identities where public_place_id=:place")
                    .param("place", saved.placeId()).query(UUID.class).single()).isEqualTo(ownerBinding);
            var detail = f.flow.reader.detail(f.flow.owner, saved.cardId(), deadline()).orElseThrow();
            assertThat(detail.detail().place().placeId()).isEqualTo(saved.placeId());
            assertThat(detail.detail().place().identityScheme()).isEqualTo("NAVER_LOCAL_PUBLIC_V1");
            assertThat(detail.detail().place().location()).isNotNull();
            var libraryQuery = new com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Query(
                    f.flow.owner, "LIBRARY_UX", null, "ALL", "ALL", "RECENT", false, 20, null, true, true, null);
            assertThat(NaverNeutralLibraryIntegrationTest.reader(f.flow).read(libraryQuery, deadline()).items()).singleElement()
                    .satisfies(item -> assertThat(item.place().placeId()).isEqualTo(saved.placeId()));
            var map = NaverNeutralMapIntegrationTest.reader(f.flow).read(NaverNeutralMapIntegrationTest.query(f.flow, null), deadline());
            assertThat(map.items()).singleElement().satisfies(item -> assertThat(item.place().placeId()).isEqualTo(saved.placeId()));
            assertThat(courseCards(f, List.of(saved.cardId()))).singleElement()
                    .satisfies(item -> assertThat(item.neutral().placeId()).isEqualTo(saved.placeId()));
            assertThat(NaverNeutralRecentVisitsIntegrationTest.service(f.flow).read(f.flow.owner, "neutral-v2"))
                    .isInstanceOfSatisfying(com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Success.class,
                            recent -> assertThat(recent.visits()).singleElement().satisfies(visit ->
                                    assertThat(visit.placeId()).isEqualTo(saved.placeId())));
            if (legacyObservation) {
                assertThat(db.admin.sql("""
                        select o.identity_scheme is null from pinpop.user_place_cards c
                        join pinpop.place_observations o on o.id=c.neutral_observation_id where c.id=:card
                        """).param("card", saved.cardId()).query(Boolean.class).single()).isTrue();
            }
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.count("place_reward_groups")).isOne();
            assertThat(db.count("user_place_visit_records")).isOne();
            assertThat(batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst().cardId()).isEqualTo(local.cardId());

            seedUnboundLocalDuplicate(local.cardId(), ownerBinding);
            var ambiguous = bookmarkRow(f, policy, rights, "샘플카페", "서울특별시 중구 세종대로 1", "907");
            var rejected = batch.save(f.flow.owner, List.of(ambiguous), deadline()).rows().getFirst();
            assertThat(rejected.reason()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.Reason.IDENTITY_CONFLICT);
            assertThat(db.count("user_place_cards")).isEqualTo(2);
            assertThat(db.count("naver_bookmark_save_bindings")).isOne();
        }
    }

    private void seedUnboundLocalDuplicate(UUID existingCard, UUID existingPlace) {
        UUID card = UUID.randomUUID(), place = UUID.randomUUID(), observation = UUID.randomUUID();
        db.adminTx.executeWithoutResult(status -> {
            db.admin.sql("""
                    insert into pinpop.place_identities(id,owner_id,data_epoch,status,reward_group_id,created_at,updated_at)
                    select :place,owner_id,data_epoch,status,reward_group_id,created_at,updated_at
                    from pinpop.place_identities where id=:existing
                    """).param("place", place).param("existing", existingPlace).update();
            db.admin.sql("""
                    insert into pinpop.place_observations
                    select (jsonb_populate_record(null::pinpop.place_observations,to_jsonb(o)
                           || jsonb_build_object('id',cast(:observation as uuid),'place_id',cast(:place as uuid)))).*
                    from pinpop.place_observations o join pinpop.user_place_cards c on c.neutral_observation_id=o.id
                    where c.id=:existing
                    """).param("place", place).param("observation", observation).param("existing", existingCard).update();
            db.admin.sql("""
                    insert into pinpop.user_place_cards(id,user_id,place_origin,storage_state,representative_source_id,
                        saved_at,last_saved_at,updated_at,revision,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                    select :card,user_id,place_origin,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,
                           revision,data_epoch,:place,:observation,neutral_rights_id
                    from pinpop.user_place_cards where id=:existing
                    """).param("card", card).param("place", place).param("observation", observation).param("existing", existingCard).update();
            db.admin.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,ai_annotation,
                        data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                    select :card,source_id,user_id,place_origin,linked_at,ai_annotation,data_epoch,:place,:observation,neutral_rights_id
                    from pinpop.user_place_card_sources where card_id=:existing
                    """).param("card", card).param("place", place).param("observation", observation).param("existing", existingCard).update();
        });
    }

    @Test void v52RightsRevocationWaitsForACommitAndRejectsTheNextSave()throws Exception {
        String policy = "synthetic-race.v1";
        try (var f = new Fixture(false, policy); var pool = Executors.newFixedThreadPool(2)) {
            var rights = activateDirectRights(f, policy);
            var store = spy(new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var batch = directBatch(f, policy, rights, store);
            var first = bookmarkRow(f, policy, rights, "커밋 장소", "서울 중구 합성로 5", "905");
            var later = bookmarkRow(f, policy, rights, "철회 이후", "서울 중구 합성로 6", "906");
            var written = new CountDownLatch(1);
            var allowCommit = new CountDownLatch(1);
            doAnswer(invocation -> {
                Object saved = invocation.callRealMethod();
                written.countDown();
                assertThat(allowCommit.await(5, TimeUnit.SECONDS)).isTrue();
                return saved;
            }).when(store).save(any(), any(), any());
            var saving = pool.submit(() -> batch.save(f.flow.owner, List.of(first), deadline()));
            var revokerPid = new CompletableFuture<Integer>();
            Future<?> revocation;
            try {
                assertThat(written.await(5, TimeUnit.SECONDS)).isTrue();
                revocation = pool.submit(() -> db.adminTx.executeWithoutResult(status -> {
                    revokerPid.complete(db.admin.sql("select pg_backend_pid()").query(Integer.class).single());
                    db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'REVOKED')")
                            .param("revision", policy).query().singleRow();
                }));
                int pid = revokerPid.get(3, TimeUnit.SECONDS);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                boolean blocked = false;
                while (!blocked && System.nanoTime() < until) {
                    blocked = db.admin.sql("select cardinality(pg_blocking_pids(:pid)) > 0")
                            .param("pid", pid).query(Boolean.class).single();
                    if (!blocked) Thread.sleep(10);
                }
                assertThat(blocked).as("operator transition waits for the row's shared rights lock").isTrue();
                assertThat(db.count("user_place_cards")).isZero();
            } finally {
                allowCommit.countDown();
            }
            assertThat(saving.get(5, TimeUnit.SECONDS).rows().getFirst().state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            revocation.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> batch.save(f.flow.owner, List.of(later), deadline()))
                    .isInstanceOfSatisfying(NaverBookmarkImportUseCase.Rejected.class,
                            rejected -> assertThat(rejected.code()).isEqualTo(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED));
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.count("saved_place_card_batch_requests")).isOne();
        }
    }

    @Test void v53PromotesExistingAndNewCardsAndRetriesIntentWithoutAnotherLookup()throws Exception {
        String policy = "synthetic-worker.v1";
        try (var f = new Fixture(true, policy)) {
            var rights = activateDirectRights(f, policy);
            var batch = directBatch(f, policy, rights, new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var old = bookmarkRow(f, policy, rights, "기존 카페", "서울 중구 합성로 20 2층", "5301");
            var before = batch.save(f.flow.owner, List.of(old), deadline()).rows().getFirst();
            var requests = new JdbcBookmarkLocalVerification(db.jdbc, f.flow.access);
            var lookups = new java.util.concurrent.atomic.AtomicInteger();
            var budget = new java.util.concurrent.atomic.AtomicInteger();
            LookupBookmarkLocalPlace lookup = (query, dispatch) -> {
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(dispatch.getAsBoolean()).isTrue();
                assertThat(query.roadAddress()).endsWith("층");
                lookups.incrementAndGet();
                return localMatch(query);
            };
            var worker = bookmarkWorker(f, requests, lookup, () -> {
                budget.incrementAndGet();
                return new PaidProviderBudgetReservation.Reservation(true, 0);
            });
            worker.tick();
            assertThat(lookups.get()).isZero();
            assertThat(db.count("bookmark_local_verification_requests")).isZero();
            var existing = db.admin.sql("""
                    select id, neutral_place_id, representative_source_id, saved_at, last_saved_at
                    from pinpop.user_place_cards where id=:card
                    """).param("card", before.cardId()).query().singleRow();
            bookmarkVerificationRights(policy, true);
            var latest = bookmarkRow(f, policy, rights, "신규 카페", "서울 중구 합성로 21 3층", "5302");
            var after = batch.save(f.flow.owner, List.of(latest), deadline()).rows().getFirst();
            assertThat(f.flow.dispatches).hasValue(0);
            assertThat(db.count("private_enrichment_intents")).isZero();
            assertThat(after.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);
            when(f.intentStore.waitingCapacity(f.flow.owner)).thenReturn(false);
            // Other approved revisions may have advanced the cursor before this
            // revision was activated. A bounded wrap must revisit both cards.
            for (int poll = 0; poll < 4 && lookups.get() < 2; poll++) worker.tick();
            var requestStates = db.admin.sql("select state,attempts from pinpop.bookmark_local_verification_requests").query().listOfRows();
            assertThat(lookups).as("worker requests %s", requestStates).hasValue(2);
            assertThat(budget).hasValue(2);
            assertThat(db.count("private_enrichment_intents")).isZero();
            for (var saved : List.of(before, after)) {
                var projection = f.flow.reader.read(f.flow.owner, saved.cardId(), deadline()).orElseThrow();
                assertThat(projection.observation().evidenceKind()).isEqualTo(NeutralSavedPlaceProjection.EvidenceKind.NAVER_LOCAL);
                assertThat(projection.observation().libraryCategory()).isEqualTo(NeutralSavedPlaceProjection.LibraryCategory.CAFE);
            }
            assertThat(db.admin.sql("""
                    select id, neutral_place_id, representative_source_id, saved_at, last_saved_at
                    from pinpop.user_place_cards where id=:card
                    """).param("card", before.cardId()).query().singleRow()).isEqualTo(existing);
            assertThat(batch.save(f.flow.owner, List.of(old), deadline()).rows().getFirst().cardId()).isEqualTo(before.cardId());
            assertThat(db.count("user_place_cards")).isEqualTo(2);
            assertThat(db.count("place_reward_groups")).isEqualTo(2);
            assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(2);
            assertThat(db.count("myhome_activity")).isZero();

            when(f.intentStore.waitingCapacity(f.flow.owner)).thenReturn(true);
            db.admin.sql("update pinpop.bookmark_local_verification_requests set next_check_at=clock_timestamp()").update();
            var recoveringAccess = spy(f.flow.access);
            doThrow(new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE))
                    .doCallRealMethod().when(recoveringAccess).requireShared(eq(f.flow.owner), any(), any(), eq(false));
            var restarted = bookmarkWorker(f, new JdbcBookmarkLocalVerification(db.jdbc, recoveringAccess), lookup,
                    () -> { throw new AssertionError("Local must not repeat"); });
            restarted.tick();
            assertThat(db.count("private_enrichment_intents")).isZero();
            assertThat(db.admin.sql("select state from pinpop.bookmark_local_verification_requests").query(String.class).list())
                    .containsOnly("LOCAL_CONFIRMED");
            db.admin.sql("update pinpop.bookmark_local_verification_requests set next_check_at=clock_timestamp()").update();
            restarted.tick();
            restarted.tick();
            restarted.tick();
            assertThat(db.count("private_enrichment_intents")).isEqualTo(2);
            assertThat(db.admin.sql("select state from pinpop.bookmark_local_verification_requests").query(String.class).list())
                    .containsOnly("DONE");
            assertThat(lookups).hasValue(2);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"no_match", "ambiguous", "unknown", "revoke", "off_on", "delete", "epoch", "quota", "retry", "not_sent", "marked_not_sent"})
    void v53DiscardsUnsafeResultsAndFencesRetries(String scenario)throws Exception {
        String policy = "synthetic-v53-" + scenario + ".v1";
        try (var f = new Fixture(true, policy)) {
            var rights = activateDirectRights(f, policy);
            var batch = directBatch(f, policy, rights, new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var row = bookmarkRow(f, policy, rights, "유지 카페", "서울 중구 합성로 30 4층", "5311");
            var saved = batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst();
            bookmarkVerificationRights(policy, true);
            var requests = new JdbcBookmarkLocalVerification(db.jdbc, f.flow.access);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            UUID epoch = f.flow.access.state(f.flow.owner).dataEpoch();
            var worker = bookmarkWorker(f, requests, (query, dispatch) -> {
                if (scenario.equals("not_sent")) return new LookupBookmarkLocalPlace.Result(LookupBookmarkLocalPlace.Outcome.UNKNOWN);
                if (!dispatch.getAsBoolean()) return new LookupBookmarkLocalPlace.Result(LookupBookmarkLocalPlace.Outcome.DEFER);
                calls.incrementAndGet();
                switch (scenario) {
                    case "revoke" -> db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'REVOKED')")
                            .param("revision", policy).query().singleRow();
                    case "off_on" -> { bookmarkVerificationRights(policy, false); bookmarkVerificationRights(policy, true); }
                    case "delete" -> db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),is_favorite=false where id=:card")
                            .param("card", saved.cardId()).update();
                    case "epoch" -> db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton")
                            .param("epoch", UUID.randomUUID()).update();
                    default -> { return new LookupBookmarkLocalPlace.Result(switch (scenario) {
                        case "no_match" -> LookupBookmarkLocalPlace.Outcome.NO_MATCH;
                        case "ambiguous" -> LookupBookmarkLocalPlace.Outcome.AMBIGUOUS;
                        case "retry" -> LookupBookmarkLocalPlace.Outcome.RETRY;
                        case "marked_not_sent" -> LookupBookmarkLocalPlace.Outcome.NOT_SENT;
                        default -> LookupBookmarkLocalPlace.Outcome.UNKNOWN;
                    }); }
                }
                return localMatch(query);
            }, () -> new PaidProviderBudgetReservation.Reservation(!scenario.equals("quota"), 120));
            try {
                worker.tick();
                if (List.of("retry", "not_sent", "marked_not_sent").contains(scenario)) {
                    for (int attempt = 0; attempt < 3; attempt++) {
                        db.admin.sql("update pinpop.bookmark_local_verification_requests set next_check_at=clock_timestamp()").update();
                        worker.tick();
                    }
                } else worker.tick();
                String expected = switch (scenario) {
                    case "no_match" -> "NO_MATCH";
                    case "ambiguous" -> "AMBIGUOUS";
                    case "unknown" -> "UNKNOWN";
                    case "quota" -> "WAITING";
                    case "retry", "not_sent", "marked_not_sent" -> "FAILED";
                    default -> "BLOCKED";
                };
                assertThat(db.admin.sql("select state from pinpop.bookmark_local_verification_requests").query(String.class).single())
                        .isEqualTo(expected);
                assertThat(calls).hasValue(List.of("retry", "marked_not_sent").contains(scenario) ? 3 : scenario.equals("quota") || scenario.equals("not_sent") ? 0 : 1);
                assertThat(db.count("private_enrichment_intents")).isZero();
                assertThat(db.count("naver_public_place_observations")).isZero();
                assertThat(db.count("user_place_cards")).isOne();
                if (scenario.equals("revoke")) {
                    db.admin.sql("select pinpop.purge_revoked_naver_bookmarks(:revision)").param("revision", policy).query().singleRow();
                    assertThat(db.count("bookmark_local_verification_requests")).isZero();
                }
            } finally {
                if (scenario.equals("epoch")) db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton")
                        .param("epoch", epoch).update();
            }
        }
    }

    @Test void v53ReusesAnAuthorizedSharedLocalObservationWithoutProviderOrBudget()throws Exception {
        String policy = "synthetic-v53-cache.v1";
        try (var f = new Fixture(true, policy)) {
            var rights = activateDirectRights(f, policy);
            var batch = directBatch(f, policy, rights, new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var tuple = NaverPublicPlaceIdentity.fromProjection("공용 카페", "서울 중구 합성로 80 2층", null);
            var row = bookmarkRow(f, policy, rights, tuple.title(), tuple.fullAddress(), "5380");
            var saved = batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst();
            UUID epoch = f.flow.access.state(f.flow.owner).dataEpoch();
            UUID cached = db.tx.execute(status -> {
                var persistence = new JdbcNeutralPlacePersistenceStore(db.jdbc);
                persistence.lockOwner(f.flow.owner);
                persistence.lockPublicPlaces(List.of(tuple));
                var observed = NaverCandidateFactory.observation(new PlaceDiscovery.Place(tuple.title(), tuple.fullAddress(), null,
                        "카페", null, null, "https://m.place.naver.com/restaurant/5380/home", "5380"),
                        NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL, Instant.now());
                var content = observed.content();
                var binding = f.flow.access.bind(f.flow.owner, epoch, NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,
                        NaverPlaceObservation.fields(content));
                var right = new NeutralPlacePersistenceStore.Right(binding.source().name(), binding.rightsProfileId(),
                        binding.rightsProfileDigest(), binding.effectiveFieldAllowlist(), binding.validUntil(), binding.retentionDeadline());
                return persistence.shareObservation(tuple, new NeutralPlacePersistenceStore.Observation(
                        content.name(), content.providerCategoryRaw(), content.libraryCategory().name(), content.categoryPolicyVersion(),
                        content.roadAddress(), content.lotAddress(), null, null, null, null, content.observedPlaceUrl(),
                        "NAVER_LOCAL", observed.observationDigest(), observed.observedAt()), right);
            });
            bookmarkVerificationRights(policy, true);
            var worker = bookmarkWorker(f, new JdbcBookmarkLocalVerification(db.jdbc, f.flow.access),
                    (target, dispatch) -> { throw new AssertionError("reuse must skip Local"); },
                    () -> { throw new AssertionError("reuse must skip the Local budget"); });
            worker.tick();
            assertThat(db.admin.sql("""
                    select o.public_observation_id from pinpop.user_place_cards c
                    join pinpop.place_observations o on o.id=c.neutral_observation_id where c.id=:card
                    """).param("card", saved.cardId()).query(UUID.class).single()).isEqualTo(cached);
            assertThat(db.count("naver_public_place_observations")).isOne();
            assertThat(db.count("private_enrichment_intents")).isOne();
        }
    }

    @Test void v53BoundsLargeDiscoveryAndTwoConcurrentWorkersNeverClaimTheSameRequest()throws Exception {
        String policy = "synthetic-v53-bulk.v1";
        try (var f = new Fixture(true, policy); var pool = Executors.newFixedThreadPool(2)) {
            var rights = activateDirectRights(f, policy);
            var batch = directBatch(f, policy, rights, new JdbcBookmarkDirectSaveStore(db.jdbc, f.flow.access, rights));
            var row = bookmarkRow(f, policy, rights, "대량 시드", "서울 중구 합성로 99", "5321");
            var seed = batch.save(f.flow.owner, List.of(row), deadline()).rows().getFirst();
            seedBookmarkBacklog(seed.cardId(), policy, f.flow.access.state(f.flow.owner).dataEpoch());
            bookmarkVerificationRights(policy, true);
            var requests = new JdbcBookmarkLocalVerification(db.jdbc, f.flow.access);
            UUID cursor = new UUID(0, 0);
            for (int page = 0; page < 14; page++) {
                long before = db.count("bookmark_local_verification_requests");
                UUID after = cursor;
                cursor = db.tx.execute(status -> requests.discover(after));
                assertThat(db.count("bookmark_local_verification_requests") - before).isBetween(0L, 100L);
            }
            assertThat(db.count("user_place_cards")).isEqualTo(1211);
            assertThat(db.count("bookmark_local_verification_requests")).isEqualTo(1000);
            assertThat(db.admin.sql("""
                    select max(pending) from (select count(*) pending
                        from pinpop.bookmark_local_verification_requests group by owner_id) counts
                    """).query(Integer.class).single()).isEqualTo(100);
            var barrier = new CyclicBarrier(2);
            Callable<JdbcBookmarkLocalVerification.Claim> claim = () -> db.tx.execute(status -> {
                var next = requests.claim(new UUID(0, 0)).orElseThrow();
                try { barrier.await(5, TimeUnit.SECONDS); }
                catch (Exception failed) { throw new AssertionError(failed); }
                return next;
            });
            var first = pool.submit(claim);
            var second = pool.submit(claim);
            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertThat(a.id()).isNotEqualTo(b.id());
            assertThat(Boolean.TRUE.equals(db.tx.execute(status -> requests.dispatch(a)))).isTrue();
            db.admin.sql("update pinpop.bookmark_local_verification_requests set lease_until=clock_timestamp()-interval '1 second' where id in (:ids)")
                    .param("ids", List.of(a.id(), b.id())).update();
            var restarted = new JdbcBookmarkLocalVerification(db.jdbc, f.flow.access);
            var next = db.tx.execute(status -> {
                assertThat(restarted.recoverExpired()).containsExactlyInAnyOrder("UNKNOWN", "WAITING");
                return restarted.claim(b.owner()).orElseThrow();
            });
            assertThat(next.owner()).isNotEqualTo(b.owner());
            assertThat(next.id()).isNotEqualTo(a.id());
            var thirdOwner = db.tx.execute(status -> restarted.claim(next.owner()).orElseThrow());
            assertThat(thirdOwner.owner()).isNotIn(b.owner(), next.owner());
            assertThat(db.admin.sql("select state from pinpop.bookmark_local_verification_requests where id=:id")
                    .param("id", a.id()).query(String.class).single()).isEqualTo("UNKNOWN");
            assertThat(db.tx.execute(status -> requests.finish(a, "DONE", null, 0)).isEmpty()).isTrue();
            for (int page = 0; page < 3; page++) {
                UUID resume = cursor;
                cursor = db.tx.execute(status -> restarted.discover(resume));
            }
            assertThat(db.count("bookmark_local_verification_requests")).isEqualTo(1001);
            assertThat(db.admin.sql("""
                    select count(*) from pinpop.bookmark_local_verification_requests
                    where state in ('WAITING','CLAIMED','DISPATCHED','LOCAL_CONFIRMED')
                    """).query(Integer.class).single()).isEqualTo(1000);
        }
    }

    private void seedBookmarkBacklog(UUID seed, String policy, UUID epoch) {
        db.adminTx.executeWithoutResult(status -> {
            db.admin.sql("""
                    create temporary table bookmark_fixture on commit drop as
                    select n, cast('53000000-0000-4000-8000-'||lpad(cast((n-1)/110+1 as text),12,'0') as uuid) owner_id,
                        cast('53000001-0000-5000-8000-'||lpad(cast(n as text),12,'0') as uuid) public_id,
                        cast('53000002-0000-4000-8000-'||lpad(cast(n as text),12,'0') as uuid) card_id,
                        gen_random_uuid() place_id,gen_random_uuid() observation_id,gen_random_uuid() public_observation_id,
                        gen_random_uuid() right_id,gen_random_uuid() group_id,gen_random_uuid() source_id,
                        '합성 카페 '||n name,'서울 중구 합성로 '||n address
                    from generate_series(1,1210) n
                    """).update();
            db.admin.sql("""
                    insert into pinpop.auth_users(id,status,created_at,updated_at)
                    select distinct owner_id,'ACTIVE',now(),now() from bookmark_fixture
                    """).update();
            db.admin.sql("""
                    insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
                    select public_id,'naver-local-place.v1',name,'ROAD',address from bookmark_fixture
                    """).update();
            db.admin.sql("""
                    insert into pinpop.naver_bookmark_public_observations(id,public_place_id,policy_revision,observed_at,observation_digest)
                    select public_observation_id,public_id,:policy,now(),sha256(convert_to(name,'UTF8')) from bookmark_fixture
                    """).param("policy", policy).update();
            db.admin.sql("""
                    insert into pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at,bookmark_policy_revision)
                    select f.right_id,f.owner_id,r.data_epoch,r.binding_digest,r.bindings,r.valid_until,r.retention_deadline,now(),:policy
                    from bookmark_fixture f cross join pinpop.user_place_cards c
                    join pinpop.place_observation_rights r on r.id=c.neutral_rights_id where c.id=:seed
                    """).param("seed", seed).param("policy", policy).update();
            db.admin.sql("""
                    insert into pinpop.place_reward_groups(id,owner_id,data_epoch,created_at)
                    select group_id,owner_id,:epoch,now() from bookmark_fixture
                    """).param("epoch", epoch).update();
            db.admin.sql("""
                    insert into pinpop.place_identities(id,owner_id,data_epoch,status,reward_group_id,created_at,updated_at,public_place_id)
                    select place_id,owner_id,:epoch,'CONFIRMED',group_id,now(),now(),public_id from bookmark_fixture
                    """).param("epoch", epoch).update();
            db.admin.sql("""
                    insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,
                        observed_at,name,road_address,library_category,category_policy_version,created_at,
                        identity_scheme,map_action_evidence_kind,bookmark_policy_revision,bookmark_public_observation_id)
                    select observation_id,owner_id,:epoch,place_id,right_id,'NAVER_BOOKMARK',sha256(convert_to(name,'UTF8')),
                        now(),name,address,'OTHER','saved-place-library-category.v2',now(),
                        'NAVER_LOCAL_PUBLIC_V1','NAVER_BOOKMARK',:policy,public_observation_id
                    from bookmark_fixture
                    """).param("epoch", epoch).param("policy", policy).update();
            db.admin.sql("""
                    update pinpop.place_identities i set current_observation_id=f.observation_id
                    from bookmark_fixture f where f.place_id=i.id
                    """).update();
            db.admin.sql("""
                    insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,source_event_key,data_epoch,neutral_place_id)
                    select source_id,owner_id,'PINPOP_MAP','PLACE','MAP_SEARCH:'||cast(:epoch as text)||':'||place_id,:epoch,place_id
                    from bookmark_fixture
                    """).param("epoch", epoch).update();
            db.admin.sql("""
                    insert into pinpop.user_place_cards(id,user_id,place_origin,storage_state,representative_source_id,saved_at,last_saved_at,
                        updated_at,revision,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                    select card_id,owner_id,'NAVER','ACTIVE',source_id,now(),now(),now(),1,:epoch,place_id,observation_id,right_id
                    from bookmark_fixture
                    """).param("epoch", epoch).update();
            db.admin.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,ai_annotation,
                        data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                    select card_id,source_id,owner_id,'NAVER',now(),
                        '{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}'::jsonb,
                        :epoch,place_id,observation_id,right_id
                    from bookmark_fixture
                    """).param("epoch", epoch).update();
        });
    }

    private void bookmarkVerificationRights(String policy, boolean enabled) {
        db.admin.sql("select pinpop.set_bookmark_local_verification(:policy,:enabled)")
                .param("policy", policy).param("enabled", enabled).query().singleRow();
    }

    private static LookupBookmarkLocalPlace.Result localMatch(LookupBookmarkLocalPlace.Query query) {
        return localMatch(NaverPublicPlaceIdentity.fromProjection(query.name(), query.roadAddress(), query.lotAddress()));
    }

    private static LookupBookmarkLocalPlace.Result localMatch(NaverPublicPlaceIdentity.Tuple tuple) {
        var candidate = new PlaceDiscovery.Place(tuple.title(),
                tuple.addressKind() == NaverPublicPlaceIdentity.AddressKind.ROAD ? tuple.fullAddress() : null,
                tuple.addressKind() == NaverPublicPlaceIdentity.AddressKind.LOT ? tuple.fullAddress() : null,
                "카페,디저트>카페", null, null, null, null);
        return new LookupBookmarkLocalPlace.Result(LookupBookmarkLocalPlace.Outcome.MATCH,
                NaverCandidateFactory.observation(candidate, NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL, Instant.now()));
    }

    private BookmarkLocalVerificationWorker bookmarkWorker(Fixture f, JdbcBookmarkLocalVerification requests,
            LookupBookmarkLocalPlace lookup, java.util.function.Supplier<PaidProviderBudgetReservation.Reservation> budget) {
        return new BookmarkLocalVerificationWorker(requests,
                new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)), lookup,
                () -> operation -> {
                    assertThat(operation).isEqualTo(PaidExtractionOperation.NAVER_MANUAL);
                    return budget.get();
                }, f.intents, null);
    }

    private JdbcNaverBookmarkRights activateDirectRights(Fixture fixture, String policy) {
        var rights = new JdbcNaverBookmarkRights(() -> db.jdbc, policy);
        db.admin.sql("select pinpop.set_naver_bookmark_rights(:revision,'ACTIVE')").param("revision", policy).query().singleRow();
        fixture.flow.access.withBookmarkRights(revision -> rights.state(revision).readable());
        return rights;
    }

    private List<CoursePlaceProjectionUseCase.Card> courseCards(Fixture fixture, List<UUID> ids) {
        var course = new com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService(
                new com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository(db.jdbc),
                new com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport(fixture.flow.access,
                        new JdbcNeutralPlacePersistenceStore(db.jdbc)));
        return db.tx.execute(status -> course.project(new CoursePlaceProjectionUseCase.Request(
                fixture.flow.owner, ids, true, course.dataEpoch(fixture.flow.owner), "neutral-v2")));
    }

    private SaveNaverBookmarkImportBatchService directBatch(Fixture fixture, String policy,
            JdbcNaverBookmarkRights rights, JdbcBookmarkDirectSaveStore store) {
        var tx = new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
        var direct = new SaveNaverBookmarkDirectRowService(policy, () -> true, tx, store, fixture.flow.access, fixture.tokens, rights::ready);
        return new SaveNaverBookmarkImportBatchService(mock(SaveNaverMapPlaceUseCase.class), fixture.intents, System::nanoTime,
                com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry.noop(), direct);
    }

    private SaveNaverBookmarkImportBatchUseCase.Row bookmarkRow(Fixture fixture, String policy,
            JdbcNaverBookmarkRights rights, String name, String address, String sid) {
        var acquisition = new BookmarkAcquisition() {
            public String shareId(BookmarkTarget target, long deadline, Runnable check) { check.run(); return "a".repeat(32); }
            public BookmarkSource.Page page(String share, int start, int cap, long deadline, Runnable check) {
                check.run();
                var row = new BookmarkSource.Row("1", name, address, BookmarkSource.Eligibility.IMPORTABLE, null, sid);
                return new BookmarkSource.Page("합성 목록", 1, "fixed", List.of(row), 256);
            }
        };
        var service = new NaverBookmarkImportService(() -> true, policy, acquisition, fixture.tokens, fixture.flow.access,
                mock(com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.class),
                mock(com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.class),
                fixture.clock, System::nanoTime, millis -> { },
                com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkImportTelemetry.noop(), rights);
        var item = service.preview(fixture.flow.owner, "https://naver.me/abcd1234", deadline(), () -> false).items().getFirst();
        var ready = service.resolve(fixture.flow.owner, item.itemToken(), deadline(), () -> false);
        assertThat(ready.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
        return new SaveNaverBookmarkImportBatchUseCase.Row(item.itemId(), UUID.randomUUID().toString(),
                ready.saveAuthorizationToken(), ready.saveRequest().saveProof(), ready.saveRequest().selectedCandidateIds().getFirst(), null);
    }

    final class Fixture implements AutoCloseable {
        final NaverMapSaveIntegrationTest.Flow flow=new NaverMapSaveIntegrationTest.Flow(true,null,true);
        final MutableClock clock=new MutableClock();final NaverBookmarkImportTokenService tokens;
        final EnrichmentIntentService intents;final SaveNaverBookmarkImportBatchService batch;final SaveNaverMapPlaceService saves;
        final JdbcEnrichmentIntentStore intentStore=spy(new JdbcEnrichmentIntentStore(db.jdbc));
        long resolveNanos;
        Fixture()throws Exception{this(false);}
        Fixture(boolean drain)throws Exception{this(drain,"synthetic-approved.v1");}
        Fixture(boolean drain,String policy)throws Exception{
            NaverNeutralVisitIntegrationTest.release();
            tokens=new NaverBookmarkImportTokenService(PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test"),clock,new SecureRandom(),policy);
            var tx=new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            intents=new EnrichmentIntentService(intentStore,new JdbcNeutralPlacePersistenceStore(db.jdbc),tx,flow.access,
                request->{throw new AssertionError("saving must not schedule a provider job");},links->List.of(),()->true,()->true,()->drain,System::nanoTime,()->0);
            saves=new SaveNaverMapPlaceService(tx,new JdbcNeutralPlacePersistenceStore(db.jdbc),flow.proofs,flow.access,flow.identities,new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc))).withBookmarkImport(tokens,intents);
            batch=new SaveNaverBookmarkImportBatchService(saves,intents,System::nanoTime);
        }
        SaveNaverBookmarkImportBatchUseCase.Row prepare(boolean partial){return prepare(partial,"샘플카페");}
        SaveNaverBookmarkImportBatchUseCase.Row prepare(boolean partial,String name){
            return prepare(partial, name, "서울특별시 중구 세종대로 1");
        }
        SaveNaverBookmarkImportBatchUseCase.Row prepare(boolean partial,String name,String roadAddress){
            flow.server.removeContext("/search/v1/local");flow.server.createContext("/search/v1/local",exchange->{
                flow.dispatches.incrementAndGet();byte[] body=("{\"items\":[{\"title\":\""+name+"\",\"roadAddress\":\""+roadAddress+"\",\"address\":\"서울특별시 중구 태평로1가 1\",\"category\":\"카페\",\"mapx\":\"1269873882\",\"mapy\":\"375666103\"}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
            var acquisition=new BookmarkAcquisition(){
                public String shareId(BookmarkTarget target,long deadline,Runnable dispatch){dispatch.run();return "a".repeat(32);}
                public BookmarkSource.Page page(String share,int start,int limit,long deadline,Runnable dispatch){dispatch.run();return new BookmarkSource.Page("합성 목록",partial?20:1,"fixed",List.of(new BookmarkSource.Row("1",name,roadAddress,BookmarkSource.Eligibility.IMPORTABLE,null)),256);}
            };
            var service=new NaverBookmarkImportService(()->true,"synthetic-approved.v1",acquisition,tokens,flow.access,flow.searches,flow.proofs,clock,System::nanoTime,Thread::sleep);
            var preview=service.preview(flow.owner,"https://naver.me/52aBVC4d",deadline(),()->false);
            assertThat(preview.selectionScope()).isEqualTo(partial?NaverBookmarkImportUseCase.SelectionScope.OBSERVED_ROWS:NaverBookmarkImportUseCase.SelectionScope.COMPLETE_LIST);
            var item=preview.items().getFirst();long resolveAt=System.nanoTime();var ready=service.resolve(flow.owner,item.itemToken(),deadline(),()->false);resolveNanos+=System.nanoTime()-resolveAt;assertThat(ready.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.READY);
            return new SaveNaverBookmarkImportBatchUseCase.Row(item.itemId(),UUID.randomUUID().toString(),ready.saveAuthorizationToken(),ready.saveRequest().saveProof(),ready.saveRequest().selectedCandidateIds().getFirst(),null);
        }
        public void close(){flow.close();}
    }
    static final class MutableClock extends Clock {volatile Duration offset=Duration.ZERO;public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return Instant.now().plus(offset);}}
    static long deadline(){return System.nanoTime()+30_000_000_000L;}
}
