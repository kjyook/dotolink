package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.myhome.bootstrap.MyHomeStorageIntegrationTest.*;
import static com.pinpop.myhome.bootstrap.MyHomeEconomyIntegrationTest.*;
import com.pinpop.myhome.domain.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;

/** Real authenticated HTTP, runtime ACL and owner transactions, on a disposable V42 database. */
class MyHomeDailyWeeklyIntegrationTest {
    UUID owner;
    @BeforeAll static void startCurrent() throws Exception { MyHomeStorageIntegrationTest.start(); }
    @AfterAll static void stopCurrent() { MyHomeStorageIntegrationTest.stop(); }
    @BeforeEach void seed() {
        admin.sql("DELETE FROM pinpop.auth_users").update(); owner=user();
        admin.sql("UPDATE pinpop.myhome_release SET quest_policy_started_at=clock_timestamp()-interval '30 days'").update();
    }
    static JsonNode current(UUID owner) throws Exception {
        var result=send(owner,"GET","",new byte[0],Map.of("X-PinPop-Quest-Policy","daily-weekly-v2"));
        assertThat(result.statusCode()).withFailMessage(result.body()).isEqualTo(200);
        return JSON.readTree(result.body());
    }
    @Test void closedHeaderAuthenticatesBeforeValidationAndRejectsBeforeBootstrap() throws Exception {
        for(String value:List.of("future","daily-weekly-v2,daily-weekly-v2","")) {
            assertThat(send(owner,"GET","",new byte[0],Map.of("X-PinPop-Quest-Policy",value)).statusCode()).isEqualTo(400);
            assertThat(count("account",owner)).isZero();
        }
        var duplicate=HttpRequest.newBuilder(URI.create(base)).header("Authorization","Bearer "+owner)
            .header("X-PinPop-Quest-Policy","daily-weekly-v2").header("X-PinPop-Quest-Policy","daily-weekly-v2").GET().build();
        assertThat(HTTP.send(duplicate,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
        var unauthenticated=HttpRequest.newBuilder(URI.create(base)).header("X-PinPop-Quest-Policy","future").GET().build();
        assertThat(HTTP.send(unauthenticated,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        assertThat(count("account",owner)).isZero();
        assertThat(current(owner).get("quests").size()).isEqualTo(6);
        assertThat(JSON.readTree(get(owner,"").body()).get("quests").toString()).doesNotContain("daily.","weekly-v2.");
    }
    @Test void exactBoundaryAndDelayedConsumptionSelectOnePolicyIndependentOfReader() throws Exception {
        Instant boundary=now().minusSeconds(10);
        admin.sql("UPDATE pinpop.myhome_release SET quest_policy_started_at=:at").param("at",java.sql.Timestamp.from(boundary)).update();
        event(owner,"SAVE",boundary.minusMillis(1)); event(owner,"SAVE",boundary); event(owner,"VISIT",boundary.plusMillis(1));
        get(owner,""); // A legacy client consumes current activities without advancing its quests.
        String day=ActivityPolicy.day(boundary).toString(),week=ActivityPolicy.week(boundary).toString();
        assertThat(progress(owner,"onboarding.save","once")).isOne();
        assertThat(progress(owner,"weekly.save",week)).isOne();
        assertThat(progress(owner,"daily.save",day)).isOne();
        assertThat(progress(owner,"weekly-v2.save",week)).isOne();
        assertThat(progress(owner,"daily.visit",day)).isOne();
        assertThat(progress(owner,"onboarding.visit","once")).isZero();
        assertThat(current(owner).get("quests").size()).isEqualTo(6);
        assertThat(processed(owner)).isEqualTo(3);
        get(owner,""); current(owner); assertThat(processed(owner)).isEqualTo(3);
        assertThat(balance(owner)).isEqualTo(130);
        var old=post(owner,"/quest-claims",claim(UUID.randomUUID(),"onboarding.save","once"));
        assertThat(old.statusCode()).isEqualTo(200); assertThat(JSON.readTree(old.body()).get("amount").intValue()).isEqualTo(20);
    }
    @Test void capDoesNotStopProgressAndConcurrentClaimsHaveOnePayoutAndImmutableLegacyReceipt() throws Exception {
        Instant at=now();String day=ActivityPolicy.day(at).toString(),week=ActivityPolicy.week(at).toString();
        for(int i=0;i<10;i++)event(owner,"SAVE",at);
        for(int i=0;i<3;i++)event(owner,"VISIT",at);
        current(owner);
        assertThat(balance(owner)).isEqualTo(175); // unchanged direct cap: 3*5 + 3*20.
        assertThat(progress(owner,"daily.save",day)).isOne();
        assertThat(progress(owner,"weekly-v2.save",week)).isEqualTo(10);
        assertThat(progress(owner,"weekly-v2.visit",week)).isEqualTo(3);
        String request=claim(UUID.randomUUID(),"weekly-v2.save",week);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var gate=new CountDownLatch(1);
            var a=executor.submit(()->{gate.await();return post(owner,"/quest-claims",request);});
            var b=executor.submit(()->{gate.await();return post(owner,"/quest-claims",request);});gate.countDown();
            var first=a.get(10,TimeUnit.SECONDS);var replay=b.get(10,TimeUnit.SECONDS);
            assertThat(first.statusCode()).isEqualTo(200);assertThat(replay.body()).isEqualTo(first.body());
            var terminal=JSON.readTree(first.body());assertThat(terminal.get("amount").intValue()).isEqualTo(80);
            assertThat(terminal.get("home").get("quests").toString()).doesNotContain("daily.","weekly-v2.");
        }
        assertThat(balance(owner)).isEqualTo(255);
        assertThat(JSON.readTree(post(owner,"/quest-claims",claim(UUID.randomUUID(),"weekly-v2.save",week)).body()).get("amount").intValue()).isZero();
        assertThat(post(owner,"/quest-claims",claim(UUID.randomUUID(),"daily.save",day)).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(285);
        assertThat(post(owner,"/quest-claims",claim(UUID.randomUUID(),"weekly-v2.visit",week)).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(435);
    }
    @Test void dayWeekFamiliesStaySeparateOnMondayAndOldPeriodsUseOriginalDeadlines() throws Exception {
        Instant at=now();LocalDate today=ActivityPolicy.day(at),monday=ActivityPolicy.week(at);
        event(owner,"SAVE",today.minusDays(1).atStartOfDay(ActivityPolicy.ZONE).toInstant());
        event(owner,"VISIT",monday.minusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant());
        event(owner,"SAVE",today.minusDays(2).atStartOfDay(ActivityPolicy.ZONE).toInstant());
        var state=current(owner);
        assertThat(state.get("quests").size()).isEqualTo(6);
        for(var quest:state.get("quests")) {
            String id=quest.get("questId").stringValue(),period=quest.get("periodKey").stringValue();
            assertThat(period).isIn(id.startsWith("daily.") ? List.of(today.toString()) : List.of(monday.toString()));
        }
        var expired=post(owner,"/quest-claims",claim(UUID.randomUUID(),"daily.save",today.minusDays(2).toString()));
        assertCode(expired,"QUEST_EXPIRED");
        assertCode(post(owner,"/quest-claims",claim(UUID.randomUUID(),"daily.save",today.minusDays(1).toString())),"QUEST_EXPIRED");
        for(var definition:QuestPolicy.DAILY_WEEKLY) {
            Instant sunday=Instant.parse("2026-10-25T14:59:59.999Z"),mon=Instant.parse("2026-10-25T15:00:00Z");
            assertThat(QuestPolicy.period(definition,mon)).isEqualTo("2026-10-26");
            assertThat(QuestPolicy.period(definition,sunday)).isEqualTo(definition.weekly()?"2026-10-19":"2026-10-25");
            assertThat(QuestPolicy.claimUntil(definition,"2026-10-26")).isEqualTo(Instant.parse(definition.weekly()?"2026-11-08T15:00:00Z":"2026-10-27T15:00:00Z"));
        }
    }
    @Test void fiveDifferentAttendanceDaysCompletePreviousWeeklyRewardOnce() throws Exception {
        LocalDate week=ActivityPolicy.week(now()).minusWeeks(1);
        for(int i=0;i<5;i++) {
            LocalDate day=week.plusDays(i);
            admin.sql("INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,occurred_at,economy_version) VALUES(:id,:owner,'CHECK_IN',:day,:at,'acorn-v1')")
                .param("id",UUID.randomUUID()).param("owner",owner).param("day",day.toString())
                .param("at",java.sql.Timestamp.from(day.atStartOfDay(ActivityPolicy.ZONE).toInstant())).update();
        }
        current(owner);
        assertThat(progress(owner,"weekly-v2.check-in",week.toString())).isEqualTo(5);
        assertThat(balance(owner)).isEqualTo(125);
        String request=claim(UUID.randomUUID(),"weekly-v2.check-in",week.toString());
        assertCode(post(owner,"/quest-claims",request),"QUEST_EXPIRED");
        assertThat(balance(owner)).isEqualTo(125);
        assertCode(post(owner,"/quest-claims",request),"QUEST_EXPIRED");
        assertThat(balance(owner)).isEqualTo(125);
    }
    @Test void attendanceUsesDistinctKstDaysAndCurrentClaimHonorsOverflowAndRollback() throws Exception {
        String day=ActivityPolicy.day(now()).toString();
        assertThat(post(owner,"/attendance",attendance(UUID.randomUUID())).statusCode()).isEqualTo(200);
        assertThat(post(owner,"/attendance",attendance(UUID.randomUUID())).statusCode()).isEqualTo(200);
        current(owner); assertThat(progress(owner,"daily.check-in",day)).isOne();
        assertThat(progress(owner,"weekly-v2.check-in",ActivityPolicy.week(now()).toString())).isOne();
        setBalance(owner,AcornPolicy.MAX_BALANCE-5);
        String request=claim(UUID.randomUUID(),"daily.check-in",day);
        assertCode(post(owner,"/quest-claims",request),"BALANCE_LIMIT");
        setBalance(owner,100);
        admin.sql("ALTER TABLE pinpop.myhome_request ADD CONSTRAINT synthetic_current_failure CHECK(false) NOT VALID").update();
        String retry=claim(UUID.randomUUID(),"daily.check-in",day);
        try { assertCode(post(owner,"/quest-claims",retry),"HOME_UNAVAILABLE"); }
        finally { admin.sql("ALTER TABLE pinpop.myhome_request DROP CONSTRAINT synthetic_current_failure").update(); }
        assertThat(balance(owner)).isEqualTo(100);
        assertThat(post(owner,"/quest-claims",retry).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(110);
    }
    @Test void currentProfileProjectsEffectiveDeadlinesWithoutChangingStoredRowsOrLegacyWire() throws Exception {
        var response=send(owner,"GET","",new byte[0],Map.of("X-PinPop-Quest-Policy","daily-weekly-current-v3"));
        assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
        var state=JSON.readTree(response.body());assertThat(state.get("quests").size()).isEqualTo(6);
        var old=current(owner);
        for(var q:state.get("quests")) {
            var definition=QuestPolicy.require(q.get("questId").stringValue());String period=q.get("periodKey").stringValue();
            assertThat(Instant.parse(q.get("claimUntil").stringValue())).isEqualTo(QuestPolicy.effectiveClaimUntil(definition,period));
            var stored=admin.sql("SELECT claim_until FROM pinpop.myhome_quest WHERE owner_id=:owner AND quest_id=:id AND period_key=:period")
                .param("owner",owner).param("id",definition.id()).param("period",period)
                .query((rs,row)->rs.getTimestamp(1).toInstant()).single();
            assertThat(stored).isEqualTo(QuestPolicy.claimUntil(definition,period));
            for(var v2:old.get("quests"))if(v2.get("questId").stringValue().equals(definition.id()))
                assertThat(Instant.parse(v2.get("claimUntil").stringValue())).isEqualTo(stored);
        }
        assertCode(post(owner,"/quest-claims",claim(UUID.randomUUID(),"daily.save",ActivityPolicy.day(now()).plusDays(1).toString())),"INVALID_REQUEST");
        assertCode(post(owner,"/quest-claims",claim(UUID.randomUUID(),"weekly-v2.save",ActivityPolicy.week(now()).plusWeeks(1).toString())),"INVALID_REQUEST");
    }

    /** Real PostgreSQL owner-lock wait; only the returned clock port is controlled, never the DB/system clock. */
    @Test void ownerLockWaitCrossesDailyAndWeeklyCutoffsBeforeFreshClockAdmission() throws Exception {
        for(int n=0;n<10;n++)event(owner,"SAVE",now());current(owner);
        for(String id:List.of("daily.save","weekly-v2.save")) {
            var definition=QuestPolicy.require(id);String period=QuestPolicy.period(definition,now());
            Instant cutoff=QuestPolicy.effectiveClaimUntil(definition,period);
            var clock=new java.util.concurrent.atomic.AtomicReference<>(cutoff.minusNanos(1));
            var waiting=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
            var reads=new java.util.concurrent.atomic.AtomicInteger();
            var backing=store(MyHomeEconomyIntegrationTest::encode);
            var observed=(com.pinpop.myhome.application.port.out.MyHomeStore)java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class<?>[]{com.pinpop.myhome.application.port.out.MyHomeStore.class},(proxy,method,args)->{
                    if(method.getName().equals("lockActiveOwner")) {
                        pid.set(jdbc.sql("select pg_backend_pid()").query(Integer.class).single());waiting.countDown();
                    }
                    try {
                        var value=method.invoke(backing,args);
                        if(method.getName().equals("requireRelease")){reads.incrementAndGet();return clock.get();}
                        return value;
                    } catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
                });
            var service=new com.pinpop.myhome.application.service.MyHomeEconomyService(observed,
                new MyHomeEconomicTransactions(context.getBean(org.springframework.jdbc.support.JdbcTransactionManager.class)));
            var command=new com.pinpop.myhome.application.port.in.MyHomeCommands.QuestClaim(owner,UUID.randomUUID(),id,period,"acorn-v1",com.pinpop.myhome.application.port.in.MyHomeModels.CatalogContract.MY_HOME_V3);
            long before=balance(owner),ledger=count("ledger",owner);
            try(var holder=migrator.getConnection();var executor=Executors.newVirtualThreadPerTaskExecutor()) {
                holder.setAutoCommit(false);
                try(var lock=holder.prepareStatement("select pg_advisory_xact_lock(?)")) {
                    lock.setLong(1,com.pinpop.myhome.infrastructure.JdbcMyHomeStore.economicLockKey(owner));lock.execute();
                }
                var attempt=executor.submit(()->service.claim(command));
                assertThat(waiting.await(2,TimeUnit.SECONDS)).isTrue();
                boolean blocked=false;long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while(System.nanoTime()<until) {
                    blocked=admin.sql("select exists(select 1 from pg_stat_activity where pid=:pid and wait_event_type='Lock' and wait_event='advisory')")
                        .param("pid",pid.get()).query(Boolean.class).single();
                    if(blocked)break;Thread.sleep(10);
                }
                assertThat(blocked).isTrue();assertThat(attempt.isDone()).isFalse();assertThat(reads.get()).isZero();
                clock.set(cutoff);holder.commit();
                var rejected=attempt.get(5,TimeUnit.SECONDS);
                assertThat(JSON.readTree(com.pinpop.myhome.api.MyHomeWire.stored(rejected.representation()).getBody()).get("code").stringValue()).isEqualTo("QUEST_EXPIRED");
                assertThat(reads.get()).isPositive();assertThat(balance(owner)).isEqualTo(before);assertThat(count("ledger",owner)).isEqualTo(ledger);
                clock.set(cutoff.minusSeconds(1));
                assertThat(service.claim(command).representation()).isEqualTo(rejected.representation());
            }
        }
    }
    @Test void currentFamilyPaidReceiptsSurviveCutoffAndFreshConfirmationPaysZero() throws Exception {
        for(int n=0;n<10;n++)event(owner,"SAVE",now());current(owner);
        for(String id:List.of("daily.save","weekly-v2.save")) {
            var q=QuestPolicy.require(id);String period=QuestPolicy.period(q,now());Instant cutoff=QuestPolicy.effectiveClaimUntil(q,period);
            var clock=new java.util.concurrent.atomic.AtomicReference<>(cutoff.minusNanos(1));var backing=store(MyHomeEconomyIntegrationTest::encode);
            var controlled=(com.pinpop.myhome.application.port.out.MyHomeStore)java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class<?>[]{com.pinpop.myhome.application.port.out.MyHomeStore.class},(proxy,method,args)->{
                    try {var value=method.invoke(backing,args);return method.getName().equals("requireRelease")?clock.get():value;}
                    catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
                });
            var service=new com.pinpop.myhome.application.service.MyHomeEconomyService(controlled,
                new MyHomeEconomicTransactions(context.getBean(org.springframework.jdbc.support.JdbcTransactionManager.class)));
            var command=new com.pinpop.myhome.application.port.in.MyHomeCommands.QuestClaim(owner,UUID.randomUUID(),id,period,"acorn-v1",com.pinpop.myhome.application.port.in.MyHomeModels.CatalogContract.MY_HOME_V3);
            var paid=service.claim(command);assertThat(JSON.readTree(com.pinpop.myhome.api.MyHomeWire.stored(paid.representation()).getBody()).get("amount").intValue()).isEqualTo(q.reward());
            long balance=balance(owner),ledger=count("ledger",owner);clock.set(cutoff.plusSeconds(1));
            assertThat(service.claim(command).representation()).isEqualTo(paid.representation());
            var fresh=service.claim(new com.pinpop.myhome.application.port.in.MyHomeCommands.QuestClaim(owner,UUID.randomUUID(),id,period,"acorn-v1",com.pinpop.myhome.application.port.in.MyHomeModels.CatalogContract.MY_HOME_V3));
            var wire=JSON.readTree(com.pinpop.myhome.api.MyHomeWire.stored(fresh.representation()).getBody());assertThat(wire.get("outcome").stringValue()).isEqualTo("ALREADY_CLAIMED");
            assertThat(wire.get("amount").intValue()).isZero();assertThat(balance(owner)).isEqualTo(balance);assertThat(count("ledger",owner)).isEqualTo(ledger);
        }
    }

}
