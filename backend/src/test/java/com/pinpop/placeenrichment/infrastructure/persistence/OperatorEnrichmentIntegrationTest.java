package com.pinpop.placeenrichment.infrastructure.persistence;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.auth.application.service.operator.OperatorAuthorityService;
import com.pinpop.auth.infrastructure.operator.JdbcOperatorAuthorityStore;
import com.pinpop.placeenrichment.api.OperatorEnrichmentController;
import com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentOperations;
import com.pinpop.placeenrichment.bootstrap.neutral.OperatorEnrichmentTransactions;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OperatorEnrichmentIntegrationTest {
    private final EnrichmentBatchThroughputIntegrationTest fixture=new EnrichmentBatchThroughputIntegrationTest();
    private final AtomicBoolean enabled=new AtomicBoolean(true);
    private final Set<UUID> hidden=new java.util.HashSet<>();
    private JdbcOperatorEnrichmentStore store;
    private OperatorEnrichmentTransactions transactions;
    private UUID alice,bob,reader;
    private OperatorEnrichmentOperations operations;

    @BeforeAll void start() throws Exception {
        fixture.start();
        fixture.store.withReadDataSource(fixture.pool);
        transactions=new OperatorEnrichmentTransactions(fixture.jdbc,new JdbcTransactionManager(fixture.pool));
        store=new JdbcOperatorEnrichmentStore(fixture.jdbc,fixture.store,transactions::checkBudget);
    }

    @BeforeEach void reset() {
        fixture.clear();
        fixture.ready();
        fixture.db.admin.sql("truncate pinpop.operator_enrichment_retry_receipts,pinpop.naver_public_places cascade").update();
        enabled.set(true);
        hidden.clear();
        fixture.db.admin.sql("update pinpop.shared_place_enrichment_policy_state set input_revoked_before=null where singleton").update();
        alice=operator("support.manage");
        bob=operator("announcement.manage");
        reader=operator("support.read");
        operations=operations(Set.of(alice,bob,reader));
    }

    private OperatorEnrichmentOperations operations(Set<UUID> allowedActors) {
        return new OperatorEnrichmentOperations(store,transactions,fixture.store,fixture.config,new ReadSharedPlaceInputUseCase() {
            @Override public Optional<Input> cold(UUID epoch,UUID place) {
                return hidden.contains(place)?Optional.empty():fixture.inputs.cold(epoch,place);
            }
            @Override public boolean current(UUID epoch,Input input) { return fixture.inputs.current(epoch,input); }
        },fixture.quota,new OperatorAuthorityService(new JdbcOperatorAuthorityStore(fixture.jdbc)),
                allowedActors,enabled::get,OperatorEnrichmentController::pageBytes);
    }

    @AfterAll void stop() { fixture.stop(); }

    private JdbcOperatorEnrichmentStore.Backlog observeBacklog(boolean ready) {
        return transactions.transact(System.nanoTime()+2_000_000_000L, true, () -> {
            Instant now = store.clock();
            return store.backlog(Set.of(alice), ready, ready,
                    (epoch, place) -> operations.hasCurrentQueueInput(epoch, place, now));
        });
    }

    @Test void waitingAggregateReflectsOperatorAuthorityCooldownAndMaintenance() {
        UUID id=place();
        var accepted=operations.submit(alice,key(),List.of(selection(id)));
        assertThat(accepted.acceptance()).singleElement().satisfies(row->assertThat(row.status()).isEqualTo(Acceptance.ACCEPTED));
        fixture.db.admin.sql("""
            update pinpop.operator_enrichment_requests set first_accepted_at=statement_timestamp()-interval '1 day',
              next_check_at=statement_timestamp()-interval '31 minutes' where public_place_id=:id
            """).param("id",id).update();
        assertThat(observeBacklog(true)).satisfies(sample->{
            assertThat(sample.waiting()).isEqualTo(1);
            assertThat(sample.oldestSeconds()).isGreaterThanOrEqualTo(86400);
            assertThat(sample.eligible()).isEqualTo(1);
            assertThat(sample.oldestEligibleSeconds()).isGreaterThanOrEqualTo(1860);
        });
        assertThat(observeBacklog(false).eligible()).isZero();
        hidden.add(id);
        assertThat(observeBacklog(true).eligible()).isZero();
        hidden.remove(id);
        fixture.db.admin.sql("update pinpop.operator_enrichment_requests set retry_after=statement_timestamp()+interval '1 minute' where public_place_id=:id")
            .param("id",id).update();
        assertThat(observeBacklog(true).eligible()).isZero();
        fixture.db.admin.sql("update pinpop.operator_enrichment_requests set retry_after=null where public_place_id=:id")
            .param("id",id).update();
        fixture.db.admin.sql("update pinpop.auth_operator_capabilities set revoked_at=statement_timestamp() where user_id=:id")
            .param("id",alice).update();
        assertThat(observeBacklog(true).eligible()).isZero();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
    }

    @Test void waitingAggregateRejectsExpiredStoredRootWithCurrentColdInput() {
        UUID id = place();
        var batch = operations.submit(alice, key(), List.of(selection(id)));
        assertThat(batch.acceptance()).singleElement()
                .satisfies(row -> assertThat(row.status()).isEqualTo(Acceptance.ACCEPTED));
        fixture.transactions.executeWithoutResult(status ->
                fixture.store.createRoot(fixture.epoch, fixture.inputs.cold(fixture.epoch, id).orElseThrow()));
        assertThat(observeBacklog(true).eligible()).isOne();

        fixture.db.admin.sql("""
                update pinpop.shared_place_enrichment_roots
                   set input_rights=jsonb_set(input_rights,'{query,useUntil}',to_jsonb(cast('2000-01-01T00:00:00Z' as text)))
                 where public_place_id=:id
                """).param("id", id).update();
        var observation = observeBacklog(true);
        assertThat(observation.waiting()).isOne();
        assertThat(observation.eligible()).isZero();
        assertThat(operations.detail(alice, id).current()).satisfies(row -> {
            assertThat(row.name()).isNotBlank();
            assertThat(row.retryBlockedReason()).isEqualTo(BlockReason.RIGHTS_REVOKED);
        });
        assertThat(operations.drain()).isOne();
        assertThat(operations.batch(alice, batch.batchId()).currentProgress()).singleElement().satisfies(row -> {
            assertThat(row.state()).isEqualTo(ProgressState.BLOCKED);
            assertThat(row.reason()).isEqualTo(BlockReason.RIGHTS_REVOKED);
        });
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
    }

    @Test void canonicalInventoryHasRootlessPlacesAndDoesNotSearchHiddenLabels() {
        UUID visible=place(),privateLabel=place();
        hidden.add(privateLabel);
        var first=operations.list(alice,filter(Filter.NOT_REQUESTED,"",1,null));
        assertThat(first.items()).hasSize(1);
        assertThat(first.nextCursor()).isNotNull();
        var second=operations.list(alice,filter(Filter.NOT_REQUESTED,"",1,first.nextCursor()));
        assertThat(second.items()).hasSize(1);
        assertThat(second.nextCursor()).isNull();
        assertThat(List.of(first.items().getFirst().publicPlaceId(),second.items().getFirst().publicPlaceId()))
                .containsExactlyInAnyOrder(visible,privateLabel);
        assertThat(operations.detail(alice,privateLabel).current()).satisfies(row->{
            assertThat(row.name()).isNull();
            assertThat(row.address()).isNull();
            assertThat(row.retryEligible()).isFalse();
            assertThat(row.retryBlockedReason()).isEqualTo(BlockReason.SOURCE_NOT_ALLOWED);
        });
        assertThat(operations.list(alice,filter(Filter.ALL,fixture.identities.get(privateLabel).title(),50,null)).items()).isEmpty();
        assertThat(operations.detail(alice,visible).current().expectedMode()).isEqualTo(Mode.FULL);
        assertThatThrownBy(()->operations.list(alice,filter(Filter.ALL,"",1,first.nextCursor())))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.INVALID_CURSOR));
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
    }

    @Test void filteredScanReturnsEmptyOnlyAfterTheActualEndWithoutChangingData() {
        for (int i=0;i<201;i++) place();
        var first=operations.list(alice,filter(Filter.ALL,"",50,null));
        assertThat(first.items()).hasSize(50);
        assertThat(first.nextCursor()).isNotNull();
        var next=operations.list(alice,filter(Filter.ALL,"",50,first.nextCursor()));
        assertThat(next.items()).hasSize(50).doesNotContainAnyElementsOf(first.items());
        String noMatch="not-a-fixture-name";
        var empty=operations.list(alice,filter(Filter.ALL,noMatch,50,null));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.nextCursor()).isNull();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
        assertThat(fixture.count("operator_enrichment_requests")).isZero();
    }

    @Test void receiptReplayIsImmutableActorBoundAndRevocationStopsQueuedDispatch() {
        UUID id=place(),other=place();
        var first=selection(id);
        String key=key();
        var batch=operations.submit(alice,key,List.of(first));
        assertThat(batch.acceptance()).singleElement().satisfies(row->assertThat(row.status()).isEqualTo(Acceptance.ACCEPTED));
        assertThat(batch.currentProgress()).singleElement().satisfies(row->assertThat(row.state()).isEqualTo(ProgressState.WAITING));
        assertThat(operations.submit(alice,key,List.of(first))).isEqualTo(batch);
        assertThatThrownBy(()->operations.submit(alice,key,List.of(selection(other))))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.KEY_CONFLICT));
        assertThatThrownBy(()->operations.batch(bob,batch.batchId()))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.NOT_FOUND));
        assertThatThrownBy(()->operations.authorizeSubmission(reader))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.FORBIDDEN));
        var joined=operations.submit(bob,key(),List.of(first));
        assertThat(joined.acceptance()).singleElement().satisfies(row->assertThat(row.status()).isEqualTo(Acceptance.ALREADY_QUEUED));
        fixture.db.admin.sql("update pinpop.auth_operator_capabilities set revoked_at=clock_timestamp() where user_id=:actor")
                .param("actor",alice).update();
        assertThatThrownBy(()->operations.submit(alice,key,List.of(first)))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.FORBIDDEN));
        assertThat(operations.drain()).isOne();
        assertThat(operations.batch(bob,joined.batchId()).currentProgress()).singleElement().satisfies(row->{
            assertThat(row.state()).isEqualTo(ProgressState.BLOCKED);
            assertThat(row.reason()).isEqualTo(BlockReason.OPERATOR_REVOKED);
        });
        assertThat(operations.batch(bob,joined.batchId()).acceptance()).isEqualTo(joined.acceptance());
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
    }

    @Test void concurrentBatchesForTheSamePlaceCreateOneWaitingRequest() throws Exception {
        var selected = List.of(selection(place()));
        var aliceKey = key();
        var bobKey = key();
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var aliceBatch = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return operations.submit(alice, aliceKey, selected);
            });
            var bobBatch = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return operations.submit(bob, bobKey, selected);
            });
            var first = aliceBatch.get(10, TimeUnit.SECONDS);
            var second = bobBatch.get(10, TimeUnit.SECONDS);
            assertThat(List.of(first.acceptance().getFirst().status(), second.acceptance().getFirst().status()))
                    .containsExactlyInAnyOrder(Acceptance.ACCEPTED, Acceptance.ALREADY_QUEUED);
            assertThat(first.currentProgress()).isEqualTo(second.currentProgress());
        }
        assertThat(fixture.count("operator_enrichment_requests")).isOne();
        assertThat(fixture.count("operator_enrichment_retry_receipts")).isEqualTo(2);
        assertThat(operations.drain()).isOne();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isOne();
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void emptyAllowlistBlocksWaitingAndStillReconcilesAlreadyAdmittedJobs() {
        UUID admitted=place(),waiting=place();
        operations.submit(alice,key(),List.of(selection(admitted)));
        assertThat(operations.drain()).isOne();
        var job=fixture.tx.write(()->fixture.store.claim(fixture.store.active(admitted).orElseThrow().id())).orElseThrow();
        assertThat(fixture.tx.write(()->fixture.store.publishText(job,fixture.graph(),fixture.profiles))).isTrue();
        assertThat(fixture.tx.write(()->fixture.store.finishImages(job,"FAILED"))).isTrue();
        operations.submit(alice,key(),List.of(selection(waiting)));
        fixture.db.admin.sql("update pinpop.operator_enrichment_requests set next_check_at=clock_timestamp()").update();
        var noActors=operations(Set.of());
        assertThat(noActors.drain()).isEqualTo(2);
        assertThat(fixture.db.admin.sql("select state from pinpop.operator_enrichment_requests order by state").query(String.class).list())
                .containsExactly("BLOCKED","FAILED");
        assertThat(fixture.db.admin.sql("select reason from pinpop.operator_enrichment_requests where state='BLOCKED'").query(String.class).single())
                .isEqualTo("OPERATOR_REVOKED");
        assertThat(fixture.count("shared_place_enrichment_jobs")).isOne();
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void twentyDurableRequestsAndFourOperatorJobsLeaveSixteenSharedSlots() {
        var selections=new ArrayList<Selection>();
        for(int i=0;i<21;i++)selections.add(selection(place()));
        var first=operations.submit(alice,key(),selections.subList(0,10));
        var second=operations.submit(alice,key(),selections.subList(10,20));
        assertThat(first.acceptance()).allMatch(item->item.status()==Acceptance.ACCEPTED);
        assertThat(second.acceptance()).allMatch(item->item.status()==Acceptance.ACCEPTED);
        assertThat(operations.submit(bob,key(),selections.subList(20,21)).acceptance()).singleElement().satisfies(item->{
            assertThat(item.status()).isEqualTo(Acceptance.SKIPPED);
            assertThat(item.reason()).isEqualTo(BlockReason.OPERATOR_BACKLOG_FULL);
        });
        assertThatThrownBy(()->operations.submit(alice,key(),selections.subList(0,11)))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.INVALID_REQUEST));
        enabled.set(false);
        assertThat(operations.drain()).isZero();
        enabled.set(true);
        assertThat(operations.drain()).isEqualTo(4);
        operations.drain();
        assertThat(fixture.db.admin.sql("""
                select count(*) from pinpop.shared_place_enrichment_jobs where admission_origin='OPERATOR'
                  and photo_execution_policy='shared-photo-reliability.v3' and execution_started_at is null
                """).query(Integer.class).single()).isEqualTo(4);
        assertThat(fixture.db.admin.sql("select count(*) from pinpop.operator_enrichment_requests where state='WAITING'")
                .query(Integer.class).single()).isEqualTo(16);
        for(int i=0;i<16;i++) {
            var receipt=fixture.schedule(fixture.request(fixture.owner()));
            assertThat(receipt.decision()).isEqualTo("SCHEDULED");
        }
        assertThat(fixture.count("shared_place_enrichment_jobs")).isEqualTo(20);
    }

    @Test void aCountedOperatorJobCanBeJoinedAtTheCeilingButAnUncountedUserJobCannot() {
        var waiting=new ArrayList<Selection>();
        for (int i=0;i<16;i++) waiting.add(selection(place()));
        assertThat(operations.submit(alice,key(),waiting.subList(0,10)).acceptance()).allMatch(item->item.status()==Acceptance.ACCEPTED);
        assertThat(operations.submit(alice,key(),waiting.subList(10,16)).acceptance()).allMatch(item->item.status()==Acceptance.ACCEPTED);
        var operators=new ArrayList<UUID>();
        for (int i=0;i<4;i++) {
            UUID id=place();
            operators.add(id);
            fixture.tx.write(()->{
                fixture.store.lockAdmission(id);
                var root=fixture.store.createRoot(fixture.epoch,fixture.inputs.cold(fixture.epoch,id).orElseThrow());
                return fixture.store.scheduleOperator(root,fixture.profiles,fixture.config.budget().orElseThrow(),
                        com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.OperatorJob.FULL);
            });
        }
        var user=fixture.request(bob);
        insertPlace(user.publicPlaceId());
        assertThat(fixture.schedule(user).decision()).isEqualTo("SCHEDULED");
        assertThat(fixture.tx.write(fixture.store::operatorOutstanding)).isEqualTo(20);

        var existingOperator=operations.submit(bob,key(),List.of(selection(operators.getFirst())));
        assertThat(existingOperator.acceptance()).singleElement().satisfies(item->assertThat(item.status()).isEqualTo(Acceptance.ALREADY_QUEUED));
        var existingUser=operations.submit(bob,key(),List.of(selection(user.publicPlaceId())));
        assertThat(existingUser.acceptance()).singleElement().satisfies(item->assertThat(item.reason()).isEqualTo(BlockReason.OPERATOR_BACKLOG_FULL));
        assertThat(fixture.tx.write(fixture.store::operatorOutstanding)).isEqualTo(20);
        assertThat(fixture.count("shared_place_enrichment_jobs")).isEqualTo(5);
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void operatorAndUserJoinInBothOrdersWithoutAnotherSharedJob() {
        var userFirst=fixture.request(alice);
        insertPlace(userFirst.publicPlaceId());
        var userFirstSelection=selection(userFirst.publicPlaceId());
        assertThat(fixture.schedule(userFirst).decision()).isEqualTo("SCHEDULED");
        var original=fixture.store.active(userFirst.publicPlaceId()).orElseThrow();
        var joined=operations.submit(alice,key(),List.of(userFirstSelection));
        assertThat(joined.acceptance()).singleElement().satisfies(row->{
            assertThat(row.status()).isEqualTo(Acceptance.ALREADY_QUEUED);
            assertThat(row.mode()).isEqualTo(Mode.FULL);
        });
        assertThat(operations.detail(alice,userFirst.publicPlaceId()).current().status()).isEqualTo(Filter.WAITING);
        assertThat(fixture.tx.write(()->fixture.store.claim(original.id()))).isPresent();
        assertThat(operations.detail(alice,userFirst.publicPlaceId()).current().status()).isEqualTo(Filter.RUNNING);

        var operatorFirst=fixture.request(bob);
        insertPlace(operatorFirst.publicPlaceId());
        var waiting=operations.submit(bob,key(),List.of(selection(operatorFirst.publicPlaceId())));
        assertThat(waiting.currentProgress()).singleElement().satisfies(item->assertThat(item.state()).isEqualTo(ProgressState.WAITING));
        operations.drain();
        var operatorJob=fixture.store.active(operatorFirst.publicPlaceId()).orElseThrow();
        assertThat(fixture.schedule(operatorFirst).decision()).isEqualTo("JOINED");
        assertThat(fixture.store.active(operatorFirst.publicPlaceId()).orElseThrow().id()).isEqualTo(operatorJob.id());
        assertThat(fixture.count("shared_place_enrichment_jobs")).isEqualTo(2);
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void freshTextWithFailedImageCanRepairButExpiredTextInvalidatesTheSelection() {
        var request=fixture.request(alice);
        UUID id=request.publicPlaceId();
        insertPlace(id);
        assertThat(fixture.schedule(request).decision()).isEqualTo("SCHEDULED");
        var job=fixture.tx.write(()->fixture.store.claim(fixture.store.active(id).orElseThrow().id())).orElseThrow();
        assertThat(fixture.tx.write(()->fixture.store.publishText(job,fixture.graph(),fixture.profiles))).isTrue();
        assertThat(fixture.tx.write(()->fixture.store.finishImages(job,"FAILED"))).isTrue();
        fixture.db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=clock_timestamp()-interval '1 second' where public_place_id=:id")
                .param("id",id).update();
        var detail=operations.detail(alice,id);
        assertThat(detail.current().status()).isEqualTo(Filter.IMAGE_ONLY_FAILED);
        assertThat(detail.current().expectedMode()).isEqualTo(Mode.PHOTO_REPAIR);
        assertThat(detail.lastTerminalSummary().imageStatus()).isEqualTo(ImageStatus.FAILED);
        var selection=selection(id);
        fixture.db.admin.sql("""
                update pinpop.shared_place_enrichment_snapshots set
                  researched_at=clock_timestamp()-interval '2 days',fresh_until=clock_timestamp()-interval '1 day'
                where id=(select current_snapshot_id from pinpop.shared_place_enrichment_roots where public_place_id=:id)
                """).param("id",id).update();
        assertThat(operations.detail(alice,id).current().expectedMode()).isEqualTo(Mode.FULL);
        assertThat(operations.submit(alice,key(),List.of(selection)).acceptance()).singleElement().satisfies(row->{
            assertThat(row.status()).isEqualTo(Acceptance.SKIPPED);
            assertThat(row.reason()).isEqualTo(BlockReason.STALE_SELECTION);
        });
        assertThat(fixture.count("operator_enrichment_requests")).isZero();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isOne();
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void retentionHonorsAnotherActorsLiveReceiptAndKeepsUnknownPinned() {
        UUID place=place();
        var selection=selection(place);
        var original=operations.submit(alice,key(),List.of(selection));
        var joined=operations.submit(bob,key(),List.of(selection));
        assertThat(joined.acceptance()).singleElement().satisfies(item->assertThat(item.status()).isEqualTo(Acceptance.ALREADY_QUEUED));
        assertThat(operations.drain()).isOne();
        var job=fixture.store.active(place).orElseThrow();
        fixture.db.adminTx.executeWithoutResult(status->{
            fixture.db.admin.sql("""
                    update pinpop.shared_place_enrichment_jobs set requested_at=date_trunc('second',clock_timestamp())-interval '10 days',
                        terminal_at=date_trunc('second',clock_timestamp())-interval '9 days',
                        text_status='FAILED',image_status='FAILED',terminal_reason='RESULT_TOO_LARGE'
                    where id=:job
                    """).param("job",job.id()).update();
            fixture.db.admin.sql("""
                    update pinpop.shared_place_enrichment_roots set active_job_id=null,
                        created_at=date_trunc('second',clock_timestamp())-interval '10 days',
                        updated_at=date_trunc('second',clock_timestamp())-interval '9 days'
                    where id=:root
                    """).param("root",job.rootId()).update();
            fixture.db.admin.sql("""
                    update pinpop.operator_enrichment_requests set state='FAILED',
                        first_accepted_at=date_trunc('second',clock_timestamp())-interval '10 days',terminal_at=date_trunc('second',clock_timestamp())-interval '9 days',
                        terminal_confirmed_at=date_trunc('second',clock_timestamp())-interval '9 days',text_status='FAILED',image_status='FAILED'
                    where job_id=:job
                    """).param("job",job.id()).update();
            expireReceipt(original.batchId());
        });
        purge();
        assertThat(fixture.count("operator_enrichment_retry_receipts")).isOne();
        assertThat(operations.batch(bob,joined.batchId()).currentProgress()).singleElement()
                .satisfies(item->assertThat(item.state()).isEqualTo(ProgressState.FAILED));
        var detail = operations.detail(bob, place);
        assertThat(detail.current().terminalReason()).isEqualTo("RESULT_TOO_LARGE");
        assertThat(detail.lastTerminalSummary().terminalReason()).isEqualTo("RESULT_TOO_LARGE");
        assertThat(operations.list(bob, filter(Filter.BOTH_FAILED, "", 50, null)).items()).singleElement()
                .satisfies(row -> assertThat(row.terminalReason()).isEqualTo("RESULT_TOO_LARGE"));
        assertThat(fixture.count("shared_place_enrichment_jobs")).isOne();
        assertThat(fixture.count("shared_place_enrichment_roots")).isOne();

        expireReceipt(joined.batchId());
        fixture.db.admin.sql("""
                update pinpop.operator_enrichment_requests set state='UNKNOWN',unresolved_provider_call=true,
                    terminal_confirmed_at=null where job_id=:job
                """).param("job",job.id()).update();
        purge();
        assertThat(fixture.count("operator_enrichment_retry_receipts")).isZero();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isOne();
        assertThat(fixture.count("shared_place_enrichment_roots")).isOne();

        fixture.db.admin.sql("""
                update pinpop.operator_enrichment_requests set state='FAILED',unresolved_provider_call=false,
                    terminal_confirmed_at=terminal_at where job_id=:job
                """).param("job",job.id()).update();
        purge();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
        assertThat(fixture.count("shared_place_enrichment_roots")).isZero();
        assertThat(fixture.db.admin.sql("""
                select exists(select 1 from pinpop.operator_enrichment_requests where public_place_id=:place
                    and state='FAILED' and image_status='FAILED' and terminal_confirmed_at is not null
                    and job_id is null and job_incarnation is null and job_generation is null)
                """).param("place",place).query(Boolean.class).single()).isTrue();
        fixture.db.admin.sql("""
                update pinpop.operator_enrichment_requests set first_accepted_at=date_trunc('second',clock_timestamp())-interval '40 days',
                    terminal_at=date_trunc('second',clock_timestamp())-interval '31 days',terminal_confirmed_at=date_trunc('second',clock_timestamp())-interval '31 days'
                where public_place_id=:place
                """).param("place",place).update();
        purge();
        assertThat(fixture.count("operator_enrichment_requests")).isZero();
    }

    private void expireReceipt(UUID batch) {
        fixture.db.admin.sql("""
                update pinpop.operator_enrichment_retry_receipts set issued_at=issued_at-interval '2 days',
                    created_at=created_at-interval '2 days',expires_at=expires_at-interval '2 days' where batch_id=:batch
                """).param("batch",batch).update();
    }

    private void purge() {
        fixture.tx.write(()->{
            new SharedEnrichmentMaintenanceStore(fixture.jdbc).purgeMetadata();
            return null;
        });
    }

    @Test void expiredAndFutureKeysCannotAcceptJobs() {
        var selection=selection(place());
        var now=fixture.store.now();
        String expired="ops-enrich-v1."+now.minusSeconds(86401).toEpochMilli()+"."+UUID.randomUUID();
        String future="ops-enrich-v1."+now.plusSeconds(122).toEpochMilli()+"."+UUID.randomUUID();
        assertThatThrownBy(()->operations.submit(alice,expired,List.of(selection)))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.KEY_EXPIRED));
        assertThatThrownBy(()->operations.submit(alice,future,List.of(selection)))
                .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.INVALID_KEY));
        assertThat(fixture.count("operator_enrichment_requests")).isZero();
        assertThat(fixture.count("operator_enrichment_retry_receipts")).isZero();
        assertThat(fixture.count("shared_place_enrichment_jobs")).isZero();
    }

    @Test void dbFailureRollsBackAcceptanceAndTheOriginalKeyCanStillBeUsed() {
        UUID id=place();
        var selection=selection(id);
        String key=key();
        fixture.db.admin.sql("""
                alter table pinpop.operator_enrichment_retry_receipts
                add constraint fixture_reject_new_receipts check (false) not valid
                """).update();
        try {
            assertThatThrownBy(()->operations.submit(alice,key,List.of(selection)))
                    .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.UNAVAILABLE));
            assertThat(fixture.count("operator_enrichment_requests")).isZero();
            assertThat(fixture.count("operator_enrichment_retry_receipts")).isZero();
        } finally {
            fixture.db.admin.sql("alter table pinpop.operator_enrichment_retry_receipts drop constraint fixture_reject_new_receipts").update();
        }
        assertThat(operations.submit(alice,key,List.of(selection)).acceptance()).singleElement()
                .satisfies(item->assertThat(item.status()).isEqualTo(Acceptance.ACCEPTED));
    }

    private record RealInputs(OperatorEnrichmentOperations operations,ReadSharedPlaceInputUseCase inputs,JdbcSharedUsePolicyState policies) {}
    private RealInputs realInputs(org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        var manager=new JdbcTransactionManager(fixture.pool);
        var policies=new JdbcSharedUsePolicyState(jdbc,manager);
        var env=new org.springframework.mock.env.MockEnvironment();env.setActiveProfiles("api");
        env.withProperty("pinpop.shared-place-enrichment.enabled","true")
            .withProperty("pinpop.place-enrichment.scheduling-enabled","true")
            .withProperty("pinpop.place-enrichment.naver-direct-admission-enabled","true")
            .withProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(policies.current().active()))
            .withProperty("pinpop.place-enrichment.naver-direct-budget",new NeutralEnrichmentJsonCodec().writeBudget(fixture.config.budget().orElseThrow()));
        var config=new com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings(env,policies);
        var inputs=new com.pinpop.placeidentity.application.service.SharedPlaceInputService(
            new com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore(jdbc),
            new com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy(config,false,policies),java.time.Clock.systemUTC());
        var shared=new JdbcSharedEnrichmentStore(jdbc).withReadDataSource(fixture.pool);
        var boundary=transactions;
        var opStore=new JdbcOperatorEnrichmentStore(jdbc,shared,boundary::checkBudget);
        var ops=new OperatorEnrichmentOperations(opStore,boundary,shared,config,inputs,fixture.quota,
            new OperatorAuthorityService(new JdbcOperatorAuthorityStore(jdbc)),Set.of(alice,bob),enabled::get,OperatorEnrichmentController::pageBytes,policies);
        return new RealInputs(ops,inputs,policies);
    }
    private void observation(UUID id,long ageSeconds) {
        var tuple=fixture.identities.get(id);
        var rights=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.bind(
            com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress"));
        UUID observation=UUID.randomUUID();
        fixture.db.admin.sql("""
            insert into pinpop.naver_public_place_observations(id,public_place_id,name,road_address,library_category,category_policy_version,observation_digest,observed_at,
              rights_profile_id,rights_profile_digest,effective_field_allowlist,valid_until,retention_deadline)
            values(:observation,:id,:name,:address,'CAFE','saved-place-library-category.v2',decode(repeat('f',64),'hex'),clock_timestamp()-:age*interval '1 second',
              :profile,:digest,ARRAY['categoryPolicyVersion','identityKey','libraryCategory','name','observationDigest','roadAddress']::text[],'1970-01-01Z','1970-01-01Z')
            """).param("observation",observation).param("id",id).param("name",tuple.title()).param("address",tuple.fullAddress())
            .param("age",ageSeconds).param("profile",rights.rightsProfileId()).param("digest",java.util.HexFormat.of().parseHex(rights.rightsProfileDigest())).update();
        fixture.db.admin.sql("update pinpop.naver_public_places set current_observation_id=:observation,current_observed_at=(select observed_at from pinpop.naver_public_place_observations where id=:observation) where id=:id")
            .param("observation",observation).param("id",id).update();
    }
    private void failed(UUID id) {
        var request=new com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.Request(alice,fixture.epoch,UUID.randomUUID(),id,UUID.randomUUID(),"ac".repeat(32));
        assertThat(fixture.schedule(request).decision()).isEqualTo("SCHEDULED");
        var job=fixture.tx.write(()->fixture.store.claim(fixture.store.active(id).orElseThrow().id())).orElseThrow();
        var result=com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.empty(
            com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Status.FAILED,
            com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason.PROVIDER_UNAVAILABLE,fixture.store.now());
        fixture.tx.write(()->fixture.store.publishText(job,result,fixture.profiles));fixture.tx.write(()->fixture.store.finishImages(job,"FAILED"));
        fixture.db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=clock_timestamp()-interval '1 second' where public_place_id=:id").param("id",id).update();
    }
    private void oldPin(UUID id,String digest) {
        fixture.db.admin.sql("""
            update pinpop.shared_place_enrichment_roots set input_rights=jsonb_set(jsonb_set(input_rights,'{query,policyDigest}',to_jsonb(cast(:digest as text))),
              '{query,usedAt}',to_jsonb(to_char(date_trunc('second',clock_timestamp()-interval '8 days') at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"')))
            where public_place_id=:id
            """).param("id",id).param("digest",digest).update();
    }
    @Test void fiveSparseFailuresAfterTwoHundredUnrelatedPlacesAreOnTheFirstPageWithBatchQueries() {
        var ids=new ArrayList<UUID>();for(int i=0;i<211;i++)ids.add(place());ids.sort(java.util.Comparator.comparing(UUID::toString));
        var failures=ids.subList(206,211);failures.forEach(this::failed);
        var queries=new java.util.concurrent.atomic.AtomicInteger();var jdbc=org.mockito.Mockito.spy(fixture.jdbc);
        org.mockito.Mockito.doAnswer(call->{queries.incrementAndGet();return call.callRealMethod();}).when(jdbc).sql(org.mockito.ArgumentMatchers.anyString());
        var real=realInputs(jdbc);operations=real.operations();queries.set(0);
        var first=operations.list(alice,filter(Filter.BOTH_FAILED,"",50,null));
        assertThat(first.items()).extracting(Row::publicPlaceId).containsExactlyElementsOf(failures);
        assertThat(first.nextCursor()).isNull();assertThat(queries.get()).isLessThan(45);
        for(var row:first.items())assertThat(operations.detail(alice,row.publicPlaceId()).current()).isEqualTo(row);
        var accepted=operations.submit(alice,key(),List.of(selection(failures.getFirst())));
        assertThat(accepted.acceptance().getFirst().status()).isEqualTo(Acceptance.ACCEPTED);
        assertThat(operations.list(alice,filter(Filter.BOTH_FAILED,"",50,null)).items()).hasSize(4);
        var waiting=operations.list(alice,filter(Filter.WAITING,"",50,null)).items();
        assertThat(waiting).singleElement().satisfies(row->{assertThat(row.publicPlaceId()).isEqualTo(failures.getFirst());assertThat(row.lastTerminalSummary().textStatus()).isEqualTo(TextStatus.FAILED);});
        assertThat(fixture.count("shared_place_enrichment_jobs")).isEqualTo(5);
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }
    @Test void freshDisplayDoesNotCompareItsNewUsedAtToTheOldProcessingPin() {
        UUID id=place();failed(id);observation(id,43*60);var real=realInputs(fixture.jdbc);operations=real.operations();
        oldPin(id,real.policies().current().active().digest());
        var root=fixture.store.root(fixture.epoch,id,false).orElseThrow();
        var fresh=real.inputs().cold(fixture.epoch,id).orElseThrow();
        assertThat(fresh.queryRights().usedAt()).isNotEqualTo(root.input().queryRights().usedAt());
        assertThat(real.inputs().current(fixture.epoch,fresh)).isFalse();
        assertThat(real.inputs().current(fixture.epoch,root.input())).isTrue();
        transactions.transact(System.nanoTime()+2_000_000_000L,true,()->{
            try(var scope=real.policies().inputReadScope(fixture.epoch,List.of(id))){
                assertThat(real.inputs().currentBatch(fixture.epoch,List.of(fresh)).get(id)).isFalse();
                assertThat(real.inputs().currentBatch(fixture.epoch,List.of(root.input())).get(id)).isTrue();
            }return null;
        });
        var before=fixture.db.admin.sql("select input_rights::text from pinpop.shared_place_enrichment_roots where public_place_id=:id").param("id",id).query(String.class).single();
        assertThat(operations.detail(alice,id).current()).satisfies(row->{assertThat(row.name()).isEqualTo(fresh.name());assertThat(row.retryEligible()).isTrue();});
        assertThat(operations.list(alice,filter(Filter.ALL,fresh.name(),50,null)).items()).hasSize(1);
        assertThat(fixture.db.admin.sql("select input_rights::text from pinpop.shared_place_enrichment_roots where public_place_id=:id").param("id",id).query(String.class).single()).isEqualTo(before);
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }
    @Test void oldFailureWithoutDisplayLabelAcceptsAndDrainsOnlyWhileItsExactPinIsCurrent() {
        UUID id=place();failed(id);observation(id,8*86400);var real=realInputs(fixture.jdbc);operations=real.operations();
        oldPin(id,real.policies().current().active().digest());
        fixture.db.admin.sql("""
            update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '8 days',
              processing_deadline=processing_deadline-interval '8 days',terminal_at=terminal_at-interval '8 days',
              execution_started_at=execution_started_at-interval '8 days' where public_place_id=:id
            """).param("id",id).update();
        var row=operations.detail(alice,id).current();assertThat(row.name()).isNull();assertThat(row.retryEligible()).isTrue();assertThat(row.expectedMode()).isEqualTo(Mode.FULL);
        assertThat(operations.detail(alice,id).current().selectionVersion()).isEqualTo(row.selectionVersion());
        assertThat(operations.list(alice,filter(Filter.ALL,fixture.identities.get(id).title(),50,null)).items()).isEmpty();
        assertThat(observeBacklog(true).eligible()).isZero();
        var batch=operations.submit(alice,key(),List.of(new Selection(id,row.selectionVersion())));
        assertThat(batch.acceptance().getFirst().status()).isEqualTo(Acceptance.ACCEPTED);
        assertThat(observeBacklog(true).eligible()).isOne();
        assertThat(operations.drain()).isOne();
        assertThat(operations.batch(alice,batch.batchId()).currentProgress().getFirst().state()).isEqualTo(ProgressState.ADMITTED);
        assertThat(fixture.count("shared_place_enrichment_jobs")).isEqualTo(2);
        UUID revoked=place();failed(revoked);observation(revoked,8*86400);oldPin(revoked,real.policies().current().active().digest());
        var accepted=operations.submit(alice,key(),List.of(selection(revoked)));
        fixture.db.admin.sql("update pinpop.shared_place_enrichment_policy_state set input_revoked_before=date_trunc('second',clock_timestamp()) where singleton").update();
        assertThat(operations.detail(alice,revoked).current().retryBlockedReason()).isEqualTo(BlockReason.RIGHTS_REVOKED);
        assertThat(observeBacklog(true).eligible()).isZero();operations.drain();
        assertThat(operations.batch(alice,accepted.batchId()).currentProgress().getFirst().reason()).isEqualTo(BlockReason.RIGHTS_REVOKED);
        assertThat(fixture.count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void rootlessInputRequiresAFreshNonfutureObservation() {
        UUID id=place();observation(id,60);operations=realInputs(fixture.jdbc).operations();
        assertThat(operations.detail(alice,id).current().retryEligible()).isTrue();
        for(long age:List.of(86400L,-60L)){
            observation(id,age);var row=operations.detail(alice,id).current();
            assertThat(row.name()).isNull();assertThat(row.retryBlockedReason()).isEqualTo(BlockReason.SOURCE_NOT_ALLOWED);
        }
        assertThat(fixture.count("shared_place_enrichment_roots")).isZero();
    }
    @Test void realDatabaseTimeoutAfterAFoundMatchCannotReturnPartialSuccess() {
        var ids=new ArrayList<UUID>();for(int i=0;i<201;i++)ids.add(place());ids.sort(java.util.Comparator.comparing(UUID::toString));
        UUID id=ids.getFirst();observation(id,60);
        var scans=new java.util.concurrent.atomic.AtomicInteger();var jdbc=org.mockito.Mockito.spy(fixture.jdbc);
        org.mockito.Mockito.doAnswer(call->{
            String sql=call.getArgument(0);
            if(sql.contains("with inventory as")&&scans.incrementAndGet()==2)fixture.jdbc.sql("select pg_sleep(3)").query().singleRow();
            return call.callRealMethod();
        }).when(jdbc).sql(org.mockito.ArgumentMatchers.anyString());
        operations=realInputs(jdbc).operations();
        assertThatThrownBy(()->operations.list(alice,filter(Filter.ALL,fixture.identities.get(id).title(),50,null)))
            .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.UNAVAILABLE));
        assertThat(scans).hasValue(2);assertThat(fixture.count("operator_enrichment_requests")).isZero();
    }

    private UUID operator(String capability) {
        UUID actor=fixture.owner();
        fixture.db.admin.sql("insert into pinpop.auth_operator_capabilities values(:actor,:capability,clock_timestamp(),null)")
                .param("actor",actor).param("capability",capability).update();
        return actor;
    }

    private UUID place() {
        var id=fixture.request(alice).publicPlaceId();
        insertPlace(id);
        return id;
    }

    private void insertPlace(UUID id) {
        var identity=fixture.identities.get(id);
        fixture.db.admin.sql("""
                insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
                values(:id,'naver-local-place.v1',:name,:kind,:address)
                """).param("id",id).param("name",identity.title()).param("kind",identity.addressKind().name())
                .param("address",identity.fullAddress()).update();
    }

    private Selection selection(UUID id) { return new Selection(id,operations.detail(alice,id).current().selectionVersion()); }
    private String key() { return "ops-enrich-v1."+fixture.store.now().toEpochMilli()+"."+UUID.randomUUID(); }
    private static Filters filter(Filter status,String q,int limit,String cursor) { return new Filters(status,q,false,null,null,limit,cursor); }
}
