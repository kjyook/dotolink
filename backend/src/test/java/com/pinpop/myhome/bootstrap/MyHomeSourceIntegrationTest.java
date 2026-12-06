package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.myhome.bootstrap.MyHomeStorageIntegrationTest.*;
import static com.pinpop.myhome.bootstrap.MyHomeEconomyIntegrationTest.*;

import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.bootstrap.persistence.*;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.savedplacecard.infrastructure.persistence.*;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Actual source use cases and runtime JDBC, with a local proof verifier and no provider requests. */
class MyHomeSourceIntegrationTest {
    UUID owner;
    final Map<SavedPlaceVisitCommands.MarkVisited,Instant> fixes=new HashMap<>();
    final Map<UUID,Integer> ownerDays=new HashMap<>();
    final ThreadLocal<Instant> visitAnchor=new ThreadLocal<>();
    @BeforeAll static void startSources() throws Exception {
        MyHomeStorageIntegrationTest.start();
        var provision=postgres.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
        assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
    }
    @AfterAll static void stopSources() { MyHomeStorageIntegrationTest.stop(); }
    @BeforeEach void seed() { admin.sql("DELETE FROM pinpop.auth_users").update(); owner=user();fixes.clear();ownerDays.clear(); }

    @Test void actualNewSaveReplayAndCreatedRestoreHaveOneCanonicalJournal() throws Exception {
        String provider=provider(); UUID key=UUID.randomUUID();
        var useCase=saveUseCase(provider,true,false); var command=saveCommand(owner,key);
        var first=(SavePlaceCardBatchResult.Saved) useCase.save(command);
        UUID card=first.items().getFirst().cardId();
        assertThat(first.items().getFirst().outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
        assertThat(useCase.save(command)).isEqualTo(first);
        UUID fk=providerFk(card);
        assertThat(jdbc.sql("SELECT reward_identity FROM pinpop.myhome_activity WHERE owner_id=:owner").param("owner",owner).query(String.class).single()).isEqualTo("KAKAO:"+fk);
        assertThat(count("account",owner)).isZero(); assertThat(count("activity",owner)).isEqualTo(1);
        remove(card);
        var restored=(SavePlaceCardBatchResult.Saved) useCase.save(saveCommand(owner,UUID.randomUUID()));
        assertThat(restored.items().getFirst().outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
        assertThat(restored.items().getFirst().cardId()).isEqualTo(card);
        assertThat(count("activity",owner)).isEqualTo(1);
        get(owner,""); get(owner,""); assertThat(balance(owner)).isEqualTo(105); assertThat(count("ledger",owner)).isEqualTo(2);
    }
    @Test void sourceCanFinishWhileEconomicMutexIsHeldBeforeAndAfterBootstrap() throws Exception {
        whileEconomicLockHeld(() -> {
            var result=saveUseCase(provider(),true,false).save(saveCommand(owner,UUID.randomUUID()));
            assertThat(result).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
            assertThat(count("account",owner)).isZero(); assertThat(count("activity",owner)).isEqualTo(1);
        });
        get(owner,""); assertThat(balance(owner)).isEqualTo(105);
        whileEconomicLockHeld(() -> {
            var saved=(SavePlaceCardBatchResult.Saved) saveUseCase(provider(),true,false).save(saveCommand(owner,UUID.randomUUID()));
            UUID card=saved.items().getFirst().cardId();
            assertThat(location(visits(true),new SavedPlaceVisitCommands.MarkVisited(owner,card,UUID.randomUUID())))
                .isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
            assertThat(balance(owner)).isEqualTo(105);
        });
        get(owner,""); assertThat(balance(owner)).isEqualTo(130); assertThat(count("activity",owner)).isEqualTo(3);
    }
    @Test void saveJournalFailureRollsBackCardRequestAndProviderEffectAndSameKeyCanRetry() {
        String provider=provider(); var service=saveUseCase(provider,true,false); var command=saveCommand(owner,UUID.randomUUID());
        failJournal();
        try { assertThat(service.save(command)).isInstanceOf(SavePlaceCardBatchResult.Failed.class); }
        finally { restoreJournal(); }
        assertThat(rows("user_place_cards",owner)).isZero(); assertThat(rows("saved_place_card_batch_requests",owner)).isZero();
        assertThat(count("activity",owner)).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.provider_places WHERE provider='KAKAO' AND provider_place_id=:id").param("id",provider).query(Long.class).single()).isZero();
        assertThat(service.save(command)).isInstanceOf(SavePlaceCardBatchResult.Saved.class); assertThat(count("activity",owner)).isEqualTo(1);
    }
    @Test void visitJournalFailureRollsBackRecordPlanAndReceiptThenRetryIsFirstVisit() {
        var saved=(SavePlaceCardBatchResult.Saved) saveUseCase(provider(),true,false).save(saveCommand(owner,UUID.randomUUID()));
        UUID card=saved.items().getFirst().cardId(); var visits=visits(true);
        var plan=(SavedPlaceVisitMutationResult.PlanSaved) visits.upsert(new SavedPlaceVisitCommands.UpsertPlan(owner,card,UUID.randomUUID(),ActivityPolicyDay(),null));
        var command=new SavedPlaceVisitCommands.MarkVisited(owner,card,UUID.randomUUID());
        failJournal();
        try { assertThat(location(visits,command)).isInstanceOf(SavedPlaceVisitMutationResult.Failed.class); }
        finally { restoreJournal(); }
        assertThat(rows("user_place_visit_records",owner)).isZero(); assertThat(count("activity",owner)).isEqualTo(1);
        assertThat(admin.sql("SELECT status FROM pinpop.user_place_visit_plans WHERE id=:id").param("id",plan.planId()).query(String.class).single()).isEqualTo("SCHEDULED");
        var first=location(visits,command); assertThat(first).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(location(visits,command)).isEqualTo(first); assertThat(count("activity",owner)).isEqualTo(2);
    }
    @Test void repeatVisitsRemovedCardHistoryAndDisabledVisitsNeverCreateAnotherFirstReward() throws Exception {
        var saved=(SavePlaceCardBatchResult.Saved) saveUseCase(provider(),false,false).save(saveCommand(owner,UUID.randomUUID()));
        UUID card=saved.items().getFirst().cardId(); assertThat(count("activity",owner)).isZero();
        var visits=visits(true); var command=new SavedPlaceVisitCommands.MarkVisited(owner,card,UUID.randomUUID());
        assertThat(location(visits,command)).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(location(visits,command)).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(location(visits,new SavedPlaceVisitCommands.MarkVisited(owner,card,UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(count("activity",owner)).isEqualTo(1); assertThat(rows("user_place_visit_records",owner)).isEqualTo(2);
        remove(card); restore(card);
        assertThat(location(visits,new SavedPlaceVisitCommands.MarkVisited(owner,card,UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        get(owner,""); assertThat(balance(owner)).isEqualTo(120); assertThat(count("activity",owner)).isEqualTo(1);
        UUID other=user(); var previously=(SavePlaceCardBatchResult.Saved) saveUseCase(provider(),false,false).save(saveCommand(other,UUID.randomUUID()));
        UUID old=previously.items().getFirst().cardId();
        assertThat(location(visits(false),new SavedPlaceVisitCommands.MarkVisited(other,old,UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(location(visits(true),new SavedPlaceVisitCommands.MarkVisited(other,old,UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(count("activity",other)).isZero(); get(other,""); assertThat(balance(other)).isEqualTo(100);
    }
    @Test void mixedBatchOnlyRewardsActualKakaoInsertAndPrivateVisitsKeepExistingStatistics() throws Exception {
        String provider=provider(); var mixed=mixedUseCase(provider,true,false);
        var privatePlace=new UserConfirmedPlace(UUID.randomUUID(),"Personal place","Personal address","127.000000000000000","37.500000000000000",null);
        var selections=List.<SaveMixedPlaceCardBatchUseCase.Selection>of(new SaveMixedPlaceCardBatchUseCase.Kakao("kc-1-1",new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO)),
            new SaveMixedPlaceCardBatchUseCase.PrivatePlace(privatePlace));
        var command=new SaveMixedPlaceCardBatchUseCase.Command(owner,url(provider),"proof",UUID.randomUUID().toString(),selections,System.nanoTime()+TimeUnit.SECONDS.toNanos(20),()->false);
        var result=mixed.save(command); assertThat(result).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
        var first=(SavePlaceCardBatchResult.Saved)result; assertThat(mixed.save(command)).isEqualTo(first);
        assertThat(rows("user_place_cards",owner)).isEqualTo(2); assertThat(count("activity",owner)).isEqualTo(1);
        UUID personal=first.items().get(1).cardId();
        assertThat(location(visits(true),new SavedPlaceVisitCommands.MarkVisited(owner,personal,UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        assertThat(rows("user_place_visit_records",owner)).isEqualTo(1); assertThat(count("activity",owner)).isEqualTo(1);
        get(owner,""); assertThat(balance(owner)).isEqualTo(105);
    }
    @Test void concurrentAsyncSourceAdmissionPrelocksOwnerBeforeAuthorityShareAndRollsBackJournalFailure() throws Exception {
        var barrier=new CyclicBarrier(2); var providers=List.of(provider(),provider());
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var results=new ArrayList<Future<SavePlaceCardBatchResult>>();
            for(String provider:providers) results.add(executor.submit(() -> { await(barrier); return saveUseCase(provider,true,true).save(saveCommand(owner,UUID.randomUUID())); }));
            for(var result:results) assertThat(result.get(10,TimeUnit.SECONDS)).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
        }
        assertThat(rows("user_place_cards",owner)).isEqualTo(2); assertThat(count("activity",owner)).isEqualTo(2);
        failJournal();
        try { assertThat(saveUseCase(provider(),true,true).save(saveCommand(owner,UUID.randomUUID()))).isInstanceOf(SavePlaceCardBatchResult.Failed.class); }
        finally { restoreJournal(); }
        assertThat(rows("user_place_cards",owner)).isEqualTo(2); assertThat(count("activity",owner)).isEqualTo(2);
        // The mixed wrapper must also prepare before its async authority callback.
        String provider=provider(); var mixed=mixedUseCase(provider,true,true);
        var command=new SaveMixedPlaceCardBatchUseCase.Command(owner,url(provider),"proof",UUID.randomUUID().toString(),List.of(
            new SaveMixedPlaceCardBatchUseCase.Kakao("kc-1-1",new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))),System.nanoTime()+TimeUnit.SECONDS.toNanos(10),()->false);
        assertThat(mixed.save(command)).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
    }
    @Test void cutoverAndCanonicalTombstoneSuppressOldOrDuplicateSourceHandoffs() {
        var saved = (SavePlaceCardBatchResult.Saved) saveUseCase(provider(), false, false).save(saveCommand(owner, UUID.randomUUID()));
        UUID card = saved.items().getFirst().cardId(), provider = providerFk(card);
        Instant cutover = admin.sql("SELECT cutover_at FROM pinpop.myhome_release").query((rs,row) -> rs.getTimestamp(1).toInstant()).single();
        tx().execute(s -> {
            var port = activity(true); port.prepareOwner(owner);
            // Synthetic original source time before the immutable release instant.
            port.record(new RecordMyHomeActivityUseCase.Activity(owner, RecordMyHomeActivityUseCase.Kind.SAVE, provider, card, cutover.minusSeconds(1), true));
            port.record(new RecordMyHomeActivityUseCase.Activity(owner, RecordMyHomeActivityUseCase.Kind.SAVE, provider, card, now(), false));
            return null;
        });
        assertThat(count("activity", owner)).isZero();
        assertThat(location(visits(true),new SavedPlaceVisitCommands.MarkVisited(owner, card, UUID.randomUUID()))).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
        tx().execute(s -> { var port = activity(true); port.prepareOwner(owner);
            port.record(new RecordMyHomeActivityUseCase.Activity(owner, RecordMyHomeActivityUseCase.Kind.VISIT, provider, UUID.randomUUID(), now(), true)); return null; });
        assertThat(count("activity", owner)).isEqualTo(1);
        assertThat(admin.sql("SELECT cutover_at FROM pinpop.myhome_release").query((rs,row) -> rs.getTimestamp(1).toInstant()).single()).isEqualTo(cutover);
    }
    @Test void disabledPortHasNoTransactionRequirementAndEffectiveDisabledGraphHasNoActivityBinding() {
        var off=RecordMyHomeActivityUseCase.disabled();
        off.prepareOwner(owner); off.record(new RecordMyHomeActivityUseCase.Activity(owner,RecordMyHomeActivityUseCase.Kind.SAVE,UUID.randomUUID(),UUID.randomUUID(),Instant.now(),true));
        var settings=properties(); settings.put("pinpop.myhome.enabled","false");
        try(var disabled=startApi(settings)) {
            assertThat(disabled.getBeanNamesForType(RecordMyHomeActivityUseCase.class)).isEmpty();
            assertThat(disabled.getBeanNamesForType(com.pinpop.myhome.application.port.in.MyHomeEconomyUseCase.class)).isEmpty();
        }
        assertThat(count("account",owner)).isZero(); assertThat(count("activity",owner)).isZero();
    }
    @Test void withdrawalWaitingSourceCannotRecreateCardOrJournal() throws Exception {
        var held=new CountDownLatch(1); var release=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var deletion=executor.submit(() -> new TransactionTemplate(new JdbcTransactionManager(migrator)).execute(s -> {
                admin.sql("SELECT id FROM pinpop.auth_users WHERE id=:owner FOR UPDATE").param("owner",owner).query(UUID.class).single(); held.countDown(); await(release);
                admin.sql("DELETE FROM pinpop.auth_users WHERE id=:owner").param("owner",owner).update(); return null;
            }));
            await(held); var saving=executor.submit(() -> saveUseCase(provider(),true,false).save(saveCommand(owner,UUID.randomUUID())));
            release.countDown(); deletion.get(10,TimeUnit.SECONDS);
            assertThat(saving.get(10,TimeUnit.SECONDS)).isInstanceOf(SavePlaceCardBatchResult.Failed.class);
        }
        assertThat(rows("user_place_cards",owner)).isZero(); assertThat(count("activity",owner)).isZero(); assertThat(count("account",owner)).isZero();
    }
    void whileEconomicLockHeld(Runnable source) throws Exception {
        var held=new CountDownLatch(1); var release=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var lock=executor.submit(() -> tx().execute(s -> { store(MyHomeEconomyIntegrationTest::encode).lockActiveOwner(owner); held.countDown(); await(release); return null; }));
            await(held);
            try { executor.submit(source).get(4,TimeUnit.SECONDS); }
            finally { release.countDown(); }
            lock.get(10,TimeUnit.SECONDS);
        }
    }
    RecordMyHomeActivityUseCase activity(boolean enabled) { return enabled ? context.getBean(RecordMyHomeActivityUseCase.class) : RecordMyHomeActivityUseCase.disabled(); }
    TransactionalSavedPlaceCardBatchUseCase saveUseCase(String provider, boolean enabled, boolean async) {
        var adapter=new JdbcSavedPlaceCardPersistenceAdapter(jdbc,()->enabled);
        var prepared=ThreadLocal.withInitial(()->false);
        var verification=new SavedPlaceCardVerificationService(ignored -> handoff(provider,async ? 3 : 1,async));
        var replay=new HmacSavedPlaceCardV3ReplayVerifier("fixture="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        return new TransactionalSavedPlaceCardBatchUseCase(verification,adapter,tx(),ignored -> com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),
            new JdbcSavedPlaceCardCommittedReplayAdapter(jdbc),replay,()->true)
            .withSelectionAuthority(authority(prepared))
            .withMyHomeActivities(activity(enabled), account -> { adapter.prepareMyHomeSourceOwner(account); prepared.set(enabled); });
    }
    TransactionalMixedPlaceCardBatchUseCase mixedUseCase(String provider, boolean enabled, boolean async) {
        var adapter=new JdbcSavedPlaceCardPersistenceAdapter(jdbc,()->enabled); var prepared=ThreadLocal.withInitial(()->false);
        var replay=new HmacSavedPlaceCardV3ReplayVerifier("fixture="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        return new TransactionalMixedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(ignored -> handoff(provider,4,async)),adapter,
            new JdbcSavedPlaceCardCommittedReplayAdapter(jdbc),replay,tx(),()->true,()->true,
            authority(prepared),
            ignored -> com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleResult.none())
            .withSourceInformationSelection(()->true).withMyHomeActivities(activity(enabled),account -> { adapter.prepareMyHomeSourceOwner(account); prepared.set(enabled); });
    }
    com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase authority(ThreadLocal<Boolean> prepared) {
        return new com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase() {
            @Override public boolean permits(UUID account, UUID job, long revision, byte[] digest, long expires, long remaining) { return true; }
            @Override public boolean lockForSave(UUID account, UUID job, long revision, byte[] digest, long expires, long proofExpires) {
                return authorityShare(account, prepared);
            }
        };
    }
    boolean authorityShare(UUID account, ThreadLocal<Boolean> prepared) {
        // Local authority fixture takes the same owner SHARE as the unchanged extraction authority.
        assertThat(prepared.get()).isTrue();
        jdbc.sql("SELECT id FROM pinpop.auth_users WHERE id=:owner FOR SHARE").param("owner",account).query(UUID.class).single(); return true;
    }
    SavedPlaceVisitMutationService visits(boolean enabled) {
        var transactions=new SavedPlaceVisitTransactionPort() {
            @Override public <T>T mutation(Supplier<T> action) { return tx().execute(s -> action.get()); }
            @Override public <T>T read(Supplier<T> action) { return tx().execute(s -> action.get()); }
        };
        return new SavedPlaceVisitMutationService(visitStore(),transactions,ignored -> UUID.randomUUID()).withLocationWrites(()->true)
            .withMyHomeActivities(() -> enabled ? activity(true) : null);
    }
    com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore visitStore(){
        var raw=new JdbcSavedPlaceVisitStore(jdbc);
        return (com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore)java.lang.reflect.Proxy.newProxyInstance(raw.getClass().getClassLoader(),new Class<?>[]{com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.class},(proxy,method,args)->{
            if(method.getName().equals("transactionTimestamp")&&visitAnchor.get()!=null)return visitAnchor.get();
            try{return method.invoke(raw,args);}catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
        });
    }
    SavedPlaceVisitMutationResult location(SavedPlaceVisitMutationService service,SavedPlaceVisitCommands.MarkVisited command){
        var anchor=fixes.computeIfAbsent(command,ignored->{int day=ownerDays.getOrDefault(command.ownerId(),0);ownerDays.put(command.ownerId(),day+1);return now().plusSeconds(day*86400L).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);});
        visitAnchor.set(anchor);
        try {
            var sample=new LocationVisitUseCase.Fix(new BigDecimal("37.5"),new BigDecimal("127"),BigDecimal.ONE,new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(anchor));
            var result=service.visit(new LocationVisitUseCase.Command(command.ownerId(),command.cardId(),command.idempotencyKey(),sample));
            return result instanceof LocationVisitUseCase.Recorded done?done.visit():new SavedPlaceVisitMutationResult.Failed(((LocationVisitUseCase.Failed)result).reason());
        }finally{visitAnchor.remove();}
    }
    static SavePlaceCardBatchCommand saveCommand(UUID owner, UUID key) { return new SavePlaceCardBatchCommand(owner,"proof",List.of("kc-1-1"),key.toString()); }
    static String provider() { return Long.toString(Math.floorMod(UUID.randomUUID().getMostSignificantBits(),900_000_000L)+100_000_000L); }
    static String url(String provider) { return "https://www.instagram.com/p/P"+provider+"/"; }
    static VerifiedPlaceSaveHandoff handoff(String provider, int version, boolean async) {
        long epoch=1_700_000_000L;
        var candidate= version==4 ? new VerifiedPlaceSaveHandoff.SelectedCandidate(null,null,"kc-1-1","KAKAO",provider,"PinPop Cafe","Cafe","CE7","Cafe",null,"Seoul 1","Road 1",
            new BigDecimal("127.000000000000000"),new BigDecimal("37.500000000000000"),"https://place.map.kakao.com/"+provider,1,"VERIFIED","MANUAL_USER_SELECTED",null,epoch)
            : new VerifiedPlaceSaveHandoff.SelectedCandidate("place-context-1","Caption","kc-1-1","KAKAO",provider,"PinPop Cafe","Cafe","CE7","Cafe",null,"Seoul 1","Road 1",
                new BigDecimal("127.000000000000000"),new BigDecimal("37.500000000000000"),"https://place.map.kakao.com/"+provider,1,"VERIFIED");
        return new VerifiedPlaceSaveHandoff("request-1",epoch,epoch+900,epoch,1,new VerifiedPlaceSaveHandoff.Source(url(provider),"INSTAGRAM","POST",null),List.of(candidate),null,version,
            async ? new VerifiedPlaceSaveHandoff.AsyncBinding(UUID.randomUUID(),1,new byte[32],Long.MAX_VALUE) : null);
    }
    static UUID providerFk(UUID card) { return admin.sql("SELECT provider_place_fk FROM pinpop.user_place_cards WHERE id=:id").param("id",card).query(UUID.class).single(); }
    static long rows(String table, UUID owner) { return admin.sql("SELECT count(*) FROM pinpop."+table+" WHERE user_id=:owner").param("owner",owner).query(Long.class).single(); }
    static LocalDate ActivityPolicyDay() { return now().atZone(com.pinpop.myhome.domain.ActivityPolicy.ZONE).toLocalDate(); }
    static void remove(UUID card) { admin.sql("UPDATE pinpop.user_place_cards SET storage_state='REMOVED',removed_at=clock_timestamp(),revision=revision+1,updated_at=clock_timestamp() WHERE id=:id").param("id",card).update(); }
    static void restore(UUID card) { admin.sql("UPDATE pinpop.user_place_cards SET storage_state='ACTIVE',removed_at=NULL,revision=revision+1,updated_at=clock_timestamp() WHERE id=:id").param("id",card).update(); }
    static void failJournal() { admin.sql("ALTER TABLE pinpop.myhome_activity ADD CONSTRAINT synthetic_failure CHECK(false) NOT VALID").update(); }
    static void restoreJournal() { admin.sql("ALTER TABLE pinpop.myhome_activity DROP CONSTRAINT synthetic_failure").update(); }
}
