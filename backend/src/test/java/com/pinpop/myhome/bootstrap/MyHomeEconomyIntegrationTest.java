package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.myhome.bootstrap.MyHomeStorageIntegrationTest.*;

import com.pinpop.myhome.api.MyHomeWire;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import com.pinpop.myhome.application.service.*;
import com.pinpop.myhome.domain.*;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real loopback POSTs, least-privilege writes and two-connection receipt races on PostgreSQL 18. */
class MyHomeEconomyIntegrationTest {
    UUID owner;
    @BeforeAll static void startEconomy() throws Exception { MyHomeStorageIntegrationTest.start(); }
    @AfterAll static void stopEconomy() { MyHomeStorageIntegrationTest.stop(); }
    // Keep the legacy economy regression on the pre-policy side of the global boundary.
    @BeforeEach void seed() { admin.sql("UPDATE pinpop.myhome_release SET quest_policy_started_at=clock_timestamp()+interval '1 day'").update(); admin.sql("DELETE FROM pinpop.auth_users").update(); owner = user(); }

    @Test void strictPostsRejectBeforeAnyHomeEffect() throws Exception {
        var bodies = Map.of("/attendance", attendance(UUID.randomUUID()), "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100),
            "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once"));
        for (var entry : bodies.entrySet()) {
            String valid = entry.getValue();
            for (String invalid : List.of("{}", "[]", "null", valid + "{}", valid.replace("\"requestId\":", "\"ownerId\":\"" + owner + "\",\"requestId\":"),
                    valid.replace("\"requestId\":", "\"requestId\":\"" + UUID.randomUUID() + "\",\"requestId\":"),
                    valid.replace("\"requestId\":\"", "\"requestId\":\"bad")))
                assertThat(post(owner, entry.getKey(), invalid).statusCode()).as(invalid).isEqualTo(400);
            assertThat(post(owner, entry.getKey(), valid + " ".repeat(8193)).statusCode()).isEqualTo(413);
            assertThat(send(owner, "POST", entry.getKey(), new byte[]{(byte) 0xff}, Map.of()).statusCode()).isEqualTo(400);
            for (var headers : List.of(Map.of("Content-Encoding", "gzip"), Map.of("Content-Type", "text/plain")))
                assertThat(send(owner, "POST", entry.getKey(), valid.getBytes(StandardCharsets.UTF_8), headers).statusCode()).isEqualTo(400);
            assertThat(post(owner, entry.getKey() + "?owner=x", valid).statusCode()).isEqualTo(400);
        }
        String valid = purchase(UUID.randomUUID(), "theme.sunny-forest", 100);
        for (String price : List.of("-1", "-0", "-0.0", "-0e3", "2147483648", "0.5", "100.0000000000000000001", "1e-400", "1e999999999", "\"100\"", "null"))
            assertThat(post(owner, "/purchases", valid.replace("\"expectedPrice\":100", "\"expectedPrice\":" + price)).statusCode()).as(price).isEqualTo(400);
        assertThat(post(owner, "/purchases", valid.replace("theme.sunny-forest", "한글")).statusCode()).isEqualTo(400);
        for (String period : List.of("2026-10-04", "2026-02-30", "garbage", "+10000-01-03", "-0001-01-04", "once"))
            assertThat(post(owner, "/quest-claims", claim(UUID.randomUUID(), "weekly.save", period)).statusCode()).isEqualTo(400);
        for (String quest : List.of("onboarding.check-in", "onboarding.save", "onboarding.visit"))
            assertThat(post(owner, "/quest-claims", claim(UUID.randomUUID(), quest, "2026-10-05")).statusCode()).isEqualTo(400);
        for (String quest : List.of("weekly.check-in", "weekly.visit"))
            assertThat(post(owner, "/quest-claims", claim(UUID.randomUUID(), quest, "once")).statusCode()).isEqualTo(400);
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request"))
            assertThat(count(table, owner)).as(table).isZero();
    }
    @Test void purchaseAddsInventoryWithoutEquippingAndTerminalFailuresReplay() throws Exception {
        UUID id = UUID.randomUUID(); String body = purchase(id, "theme.sunny-forest", 100);
        var first = post(owner, "/purchases", body.replace(id.toString(), id.toString().toUpperCase(Locale.ROOT)));
        assertThat(first.statusCode()).isEqualTo(200);
        var result = JSON.readTree(first.body());
        assertThat(result.get("requestId").stringValue()).isEqualTo(id.toString());
        assertThat(result.get("outcome").stringValue()).isEqualTo("PURCHASED");
        assertThat(result.get("chargedAmount").intValue()).isEqualTo(100);
        assertThat(result.get("home").get("wallet").get("balance").longValue()).isEqualTo(0);
        assertThat(result.get("home").get("customization").get("selection").get("home").get("slots").get("greenery").isNull()).isTrue();
        assertThat(revision(owner)).isZero(); assertThat(count("inventory", owner)).isEqualTo(3); assertThat(count("ledger", owner)).isEqualTo(2);
        assertThat(post(owner, "/purchases", body.replace("\"expectedPrice\":100", "\"expectedPrice\":100.0")).body()).isEqualTo(first.body());
        var owned = post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100));
        assertThat(JSON.readTree(owned.body()).get("outcome").stringValue()).isEqualTo("ALREADY_OWNED");
        assertThat(JSON.readTree(owned.body()).get("chargedAmount").intValue()).isZero();
        assertThat(balance(owner)).isEqualTo(0); assertThat(count("ledger", owner)).isEqualTo(2);
        for (String item : List.of("outfit.excluded", "accessory.hat", "unknown")) {
            String unknown = purchase(UUID.randomUUID(), item, 100); var missing = post(owner, "/purchases", unknown);
            assertThat(missing.statusCode()).isEqualTo(404); assertCode(missing, "ITEM_NOT_FOUND");
            assertThat(post(owner, "/purchases", unknown).body()).isEqualTo(missing.body());
        }
        String stale = purchase(UUID.randomUUID(), "outfit.clover-frog", 119);
        var changed = post(owner, "/purchases", stale); assertCode(changed, "OFFER_CHANGED");
        assertThat(JSON.readTree(changed.body()).get("currentOffer").get("price").intValue()).isEqualTo(120);
        assertThat(post(owner, "/purchases", stale).body()).isEqualTo(changed.body());
        assertCode(post(owner, "/purchases", purchase(UUID.randomUUID(), "outfit.clover-frog", 120)), "INSUFFICIENT_BALANCE");
        assertThat(balance(owner)).isEqualTo(0); assertThat(count("inventory", owner)).isEqualTo(3);
        assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
    }
    @Test void dailyAttendanceAndClaimHaveZeroDuplicateOutcomesAndExactReplay() throws Exception {
        UUID id = UUID.randomUUID(); String body = attendance(id);
        var first = post(owner, "/attendance", body); assertThat(first.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(first.body()).get("amount").intValue()).isEqualTo(5);
        assertThat(post(owner, "/attendance", body).body()).isEqualTo(first.body());
        var duplicate = post(owner, "/attendance", attendance(UUID.randomUUID()));
        assertThat(JSON.readTree(duplicate.body()).get("outcome").stringValue()).isEqualTo("ALREADY_GRANTED");
        assertThat(JSON.readTree(duplicate.body()).get("amount").intValue()).isZero();
        String claim = claim(UUID.randomUUID(), "onboarding.check-in", "once");
        var paid = post(owner, "/quest-claims", claim); assertThat(paid.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(paid.body()).get("amount").intValue()).isEqualTo(10);
        assertThat(post(owner, "/quest-claims", claim).body()).isEqualTo(paid.body());
        var again = post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once"));
        assertThat(JSON.readTree(again.body()).get("outcome").stringValue()).isEqualTo("ALREADY_CLAIMED");
        assertThat(JSON.readTree(again.body()).get("amount").intValue()).isZero();
        assertThat(balance(owner)).isEqualTo(115); assertThat(count("activity", owner)).isEqualTo(1); assertThat(count("ledger", owner)).isEqualTo(3);
        assertCode(post(owner, "/purchases", purchase(id, "theme.sunny-forest", 100)), "IDEMPOTENCY_KEY_REUSED");
        assertCode(put(owner, MyHomeStorageIntegrationTest.body(id, 0)), "IDEMPOTENCY_KEY_REUSED");
        assertCode(post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.save", "once")), "QUEST_NOT_COMPLETE");
        assertCode(post(owner, "/quest-claims", claim(UUID.randomUUID(), "unknown", "once")), "QUEST_NOT_FOUND");
    }
    @Test void capPurchaseCommitsBeforeIndependentGetAndFailedGetCannotUndoIt() throws Exception {
        get(owner, ""); setBalance(owner, AcornPolicy.MAX_BALANCE - 5); event(owner, "VISIT", now());
        var capped = JSON.readTree(get(owner, "").body());
        assertThat(capped.get("syncPendingReason").stringValue()).isEqualTo("BALANCE_LIMIT");
        assertThat(processed(owner)).isZero(); assertThat(count("daily_reward", owner)).isZero();
        UUID id = UUID.randomUUID(); String body = purchase(id, "theme.sunny-forest", 100);
        var bought = post(owner, "/purchases", body); assertThat(bought.statusCode()).isEqualTo(200);
        var home = JSON.readTree(bought.body()).get("home");
        assertThat(home.get("wallet").get("balance").longValue()).isEqualTo(AcornPolicy.MAX_BALANCE - 105);
        assertThat(home.get("syncPendingReason").stringValue()).isEqualTo("BACKLOG");
        assertThat(processed(owner)).isZero(); assertThat(count("inventory", owner)).isEqualTo(3);
        admin.sql("ALTER TABLE pinpop.myhome_wallet ADD CONSTRAINT synthetic_failure CHECK(false) NOT VALID").update();
        try { assertCode(get(owner, ""), "HOME_UNAVAILABLE"); }
        finally { admin.sql("ALTER TABLE pinpop.myhome_wallet DROP CONSTRAINT synthetic_failure").update(); }
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 105); assertThat(count("request", owner)).isEqualTo(1); assertThat(processed(owner)).isZero();
        var resolved = JSON.readTree(get(owner, "").body());
        assertThat(resolved.get("wallet").get("balance").longValue()).isEqualTo(AcornPolicy.MAX_BALANCE - 85);
        assertThat(resolved.get("syncPendingReason").stringValue()).isEqualTo("NONE");
        assertThat(processed(owner)).isEqualTo(1); assertThat(count("ledger", owner)).isEqualTo(3);
        assertThat(post(owner, "/purchases", body).body()).isEqualTo(bought.body());
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 85); assertThat(revision(owner)).isZero();
    }
    @Test void successfulPrefixSurvivesRetryableAndTerminalRejectionsWithoutRepayment() throws Exception {
        get(owner, ""); setBalance(owner, AcornPolicy.MAX_BALANCE - 10);
        Instant at = now(); event(owner, "SAVE", at.minusSeconds(1)); event(owner, "VISIT", at);
        UUID attendanceId = UUID.randomUUID();
        assertCode(post(owner, "/attendance", attendance(attendanceId)), "BALANCE_LIMIT");
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 5); assertThat(processed(owner)).isEqualTo(1);
        assertThat(count("request", owner)).isZero(); assertThat(count("ledger", owner)).isEqualTo(2);
        assertCode(post(owner, "/purchases", purchase(UUID.randomUUID(), "excluded", 100)), "ITEM_NOT_FOUND");
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 5); assertThat(processed(owner)).isEqualTo(1);
        assertThat(count("ledger", owner)).isEqualTo(2); assertThat(count("request", owner)).isEqualTo(1);
        assertThat(post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100)).statusCode()).isEqualTo(200);
        get(owner, ""); get(owner, "");
        assertThat(processed(owner)).isEqualTo(2); assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 85);
        assertThat(post(owner, "/attendance", attendance(attendanceId)).statusCode()).isEqualTo(200);
    }
    @Test void oneHundredEventLimitAndDailyCapStillAdvanceQuests() throws Exception {
        Instant at = now(); for (int i = 0; i < 101; i++) event(owner, "SAVE", at);
        UUID id = UUID.randomUUID(); assertCode(post(owner, "/attendance", attendance(id)), "ACTIVITY_SYNC_PENDING");
        assertThat(processed(owner)).isEqualTo(100); assertThat(balance(owner)).isEqualTo(115);
        assertThat(count("request", owner)).isZero(); assertThat(count("ledger", owner)).isEqualTo(4);
        assertThat(progress(owner, "weekly.save", ActivityPolicy.week(at).toString())).isEqualTo(3);
        assertThat(progress(owner, "onboarding.save", "once")).isEqualTo(1);
        assertThat(JSON.readTree(get(owner, "").body()).get("syncPendingReason").stringValue()).isEqualTo("NONE");
        assertThat(processed(owner)).isEqualTo(101); assertThat(balance(owner)).isEqualTo(115);
        assertThat(post(owner, "/attendance", attendance(id)).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(120); assertThat(count("ledger", owner)).isEqualTo(5);
    }
    @Test void ordinaryBacklogBlocksPurchaseWithoutChargeInventoryOrReceipt() throws Exception {
        Instant at = now(); for (int i = 0; i < 101; i++) event(owner, "SAVE", at);
        UUID id = UUID.randomUUID(); String body = purchase(id, "theme.sunny-forest", 100);
        assertCode(post(owner, "/purchases", body), "ACTIVITY_SYNC_PENDING");
        assertThat(processed(owner)).isEqualTo(100); assertThat(balance(owner)).isEqualTo(115);
        assertThat(count("inventory", owner)).isEqualTo(2); assertThat(count("request", owner)).isZero();
        assertThat(count("ledger", owner)).isEqualTo(4);
        get(owner, ""); assertThat(processed(owner)).isEqualTo(101);
        assertThat(post(owner, "/purchases", body).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(15); assertThat(count("inventory", owner)).isEqualTo(3);
        assertThat(count("request", owner)).isEqualTo(1); assertThat(count("ledger", owner)).isEqualTo(5);
    }
    @Test void multipleCappedEventsRemainUntilSeparatePurchasesCreateEnoughSpace() throws Exception {
        get(owner, ""); setBalance(owner, AcornPolicy.MAX_BALANCE - 5);
        Instant at = now(); for (int i = 0; i < 6; i++) event(owner, "VISIT", at.minusSeconds((i / 3) * 86400L).plusNanos(i));
        assertThat(JSON.readTree(get(owner, "").body()).get("syncPendingReason").stringValue()).isEqualTo("BALANCE_LIMIT");
        assertThat(processed(owner)).isZero(); assertThat(count("daily_reward", owner)).isZero();
        post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100));
        assertThat(processed(owner)).isZero();
        var partial = JSON.readTree(get(owner, "").body());
        assertThat(partial.get("syncPendingReason").stringValue()).isEqualTo("BALANCE_LIMIT");
        assertThat(processed(owner)).isEqualTo(5); assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 5);
        assertThat(count("ledger", owner)).isEqualTo(7);
        get(owner, ""); assertThat(processed(owner)).isEqualTo(5); assertThat(count("ledger", owner)).isEqualTo(7);
        post(owner, "/purchases", purchase(UUID.randomUUID(), "outfit.clover-frog", 120));
        assertThat(processed(owner)).isEqualTo(5);
        var resolved = JSON.readTree(get(owner, "").body());
        assertThat(resolved.get("syncPendingReason").stringValue()).isEqualTo("NONE");
        assertThat(processed(owner)).isEqualTo(6); assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 105);
        assertThat(count("ledger", owner)).isEqualTo(9); assertThat(count("request", owner)).isEqualTo(2);
        assertThat(progress(owner, "weekly.visit", ActivityPolicy.week(at).toString())).isEqualTo(2);
    }
    @Test void alreadyPaidQuestAndAttendanceResolveAtBalanceLimit() throws Exception {
        post(owner, "/attendance", attendance(UUID.randomUUID()));
        post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once"));
        setBalance(owner, AcornPolicy.MAX_BALANCE); event(owner, "VISIT", now());
        long receipts = count("request", owner), ledger = count("ledger", owner);
        var again = post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once"));
        assertThat(again.statusCode()).isEqualTo(200); assertThat(JSON.readTree(again.body()).get("outcome").stringValue()).isEqualTo("ALREADY_CLAIMED");
        assertThat(JSON.readTree(again.body()).get("amount").intValue()).isZero();
        assertThat(post(owner, "/attendance", attendance(UUID.randomUUID())).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE); assertThat(count("ledger", owner)).isEqualTo(ledger);
        assertThat(count("request", owner)).isEqualTo(receipts + 2); assertThat(processed(owner)).isEqualTo(1);
    }
    @Test void eventWeekAndKstBoundariesGraceExpiryAndOldRowsArePreserved() throws Exception {
        Instant current = now(); LocalDate week = ActivityPolicy.week(current);
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=clock_timestamp()-interval '30 days'").update();
        try {
            Instant previousStart = week.minusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant();
            for (int day : List.of(0, 1, 6)) event(owner, "SAVE", previousStart.plusSeconds(day * 86400L));
            event(owner, "VISIT", week.atStartOfDay(ActivityPolicy.ZONE).toInstant().minusMillis(1));
            event(owner, "VISIT", week.atStartOfDay(ActivityPolicy.ZONE).toInstant());
            Instant oldStart = week.minusWeeks(2).atStartOfDay(ActivityPolicy.ZONE).toInstant();
            for (int day : List.of(0, 1, 2)) event(owner, "SAVE", oldStart.plusSeconds(day * 86400L));
            var state = JSON.readTree(get(owner, "").body()); assertThat(state.get("quests").size()).isEqualTo(8);
            assertThat(progress(owner, "weekly.visit", week.minusWeeks(1).toString())).isEqualTo(1);
            assertThat(progress(owner, "weekly.visit", week.toString())).isEqualTo(1);
            assertThat(post(owner, "/quest-claims", claim(UUID.randomUUID(), "weekly.save", week.minusWeeks(1).toString())).statusCode()).isEqualTo(200);
            String expired = claim(UUID.randomUUID(), "weekly.save", week.minusWeeks(2).toString());
            var rejected = post(owner, "/quest-claims", expired); assertCode(rejected, "QUEST_EXPIRED");
            assertThat(post(owner, "/quest-claims", expired).body()).isEqualTo(rejected.body());
            assertThat(progress(owner, "weekly.save", week.minusWeeks(2).toString())).isEqualTo(3);
            assertThat(post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.save", "once")).statusCode()).isEqualTo(200);
        } finally { admin.sql("UPDATE pinpop.myhome_release SET cutover_at=clock_timestamp()-interval '1 day'").update(); }
    }
    @Test void receiptReplaySkipsReleaseSyncAndEncoderAndBodyCollisionPreservesOriginal() throws Exception {
        UUID id = UUID.randomUUID(); String body = purchase(id, "theme.sunny-forest", 100);
        var bought = post(owner, "/purchases", body); event(owner, "VISIT", now());
        var store = new JdbcMyHomeStore(jdbc, ignored -> { throw new AssertionError(); }, ignored -> { throw new AssertionError("re-encode"); });
        var service = new MyHomeEconomyService(store, new MyHomeEconomicTransactions(context.getBean(JdbcTransactionManager.class)));
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=NULL").update();
        try {
            var replay = MyHomeWire.stored(service.purchase(purchaseCommand(owner, id, "theme.sunny-forest", 100)).representation());
            assertThat(replay.getStatusCode().value()).isEqualTo(bought.statusCode());
            assertThat(new String(replay.getBody(), StandardCharsets.UTF_8)).isEqualTo(bought.body());
            assertCode(post(owner, "/purchases", purchase(id, "outfit.clover-frog", 120)), "IDEMPOTENCY_KEY_REUSED");
        } finally { admin.sql("UPDATE pinpop.myhome_release SET cutover_at=clock_timestamp()-interval '1 day'").update(); }
        assertThat(processed(owner)).isZero(); assertThat(balance(owner)).isEqualTo(0); assertThat(count("request", owner)).isEqualTo(1);
    }
    @Test void twoConnectionsMissBeforeLockForAllThreeOperationsAndReplayOneTerminal() throws Exception {
        for (String operation : List.of("ATTENDANCE", "PURCHASE", "QUEST_CLAIM")) {
            UUID account = user(), id = UUID.randomUUID(); prepareClaim(operation, account);
            var store = store(MyHomeEconomyIntegrationTest::encode);
            var barrier = new CyclicBarrier(2); var connections = ConcurrentHashMap.<Long>newKeySet();
            var work = new MyHomeUnitOfWork() {
                final ThreadLocal<Boolean> first = ThreadLocal.withInitial(() -> true);
                @Override public <T> T transaction(Supplier<T> action) { return tx().execute(status -> {
                    if (first.get()) { first.set(false); assertThat(store.receipt(account, id)).isNull();
                        connections.add(jdbc.sql("SELECT pg_backend_pid()::bigint").query(Long.class).single()); await(barrier); }
                    return action.get();
                }); }
            };
            var service = new MyHomeEconomyService(store, work);
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var a = executor.submit(() -> invoke(service, operation, account, id).representation());
                var b = executor.submit(() -> invoke(service, operation, account, id).representation());
                byte[] first = a.get(10, TimeUnit.SECONDS); assertThat(b.get(10, TimeUnit.SECONDS)).isEqualTo(first);
                assertThat(MyHomeWire.stored(first).getStatusCode().value()).isEqualTo(200);
            }
            assertThat(connections).hasSize(2); assertThat(count("request", account)).isEqualTo(operation.equals("QUEST_CLAIM") ? 2 : 1);
            assertThat(balance(account)).isEqualTo(operation.equals("PURCHASE") ? 0 : operation.equals("ATTENDANCE") ? 105 : 115);
            assertThat(count("ledger", account)).isEqualTo(operation.equals("QUEST_CLAIM") ? 3 : 2);
        }
    }
    @Test void businessRollbackLetsAWaitingSameRequestCommitOnceForEachOperation() throws Exception {
        for (String operation : List.of("ATTENDANCE", "PURCHASE", "QUEST_CLAIM")) {
            UUID account = user(), id = UUID.randomUUID(); prepareClaim(operation, account);
            var locked = new CountDownLatch(1); var missed = new CountDownLatch(1);
            var broken = store(terminal -> { locked.countDown(); await(missed); throw new IllegalStateException("synthetic encoder failure"); });
            var working = store(MyHomeEconomyIntegrationTest::encode);
            var work = new MyHomeUnitOfWork() { @Override public <T> T transaction(Supplier<T> action) { return tx().execute(s -> action.get()); } };
            var retryWork = new MyHomeUnitOfWork() {
                boolean first = true;
                @Override public <T> T transaction(Supplier<T> action) { return tx().execute(s -> {
                    if (first) { first = false; assertThat(working.receipt(account, id)).isNull(); missed.countDown(); }
                    return action.get();
                }); }
            };
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = executor.submit(() -> assertThatThrownBy(() -> invoke(new MyHomeEconomyService(broken, work), operation, account, id)).isInstanceOf(IllegalStateException.class));
                await(locked);
                var retry = executor.submit(() -> invoke(new MyHomeEconomyService(working, retryWork), operation, account, id));
                first.get(10, TimeUnit.SECONDS); assertThat(MyHomeWire.stored(retry.get(10, TimeUnit.SECONDS).representation()).getStatusCode().value()).isEqualTo(200);
            }
            assertThat(count("request", account)).isEqualTo(operation.equals("QUEST_CLAIM") ? 2 : 1);
            assertThat(balance(account)).isEqualTo(operation.equals("PURCHASE") ? 0 : operation.equals("ATTENDANCE") ? 105 : 115);
        }
    }
    @Test void concurrentSpendingAndFreshIdsNeverDoubleChargeOrDoubleClaim() throws Exception {
        get(owner, ""); setBalance(owner, 150);
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> { await(barrier); return post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100)); });
            var b = executor.submit(() -> { await(barrier); return post(owner, "/purchases", purchase(UUID.randomUUID(), "outfit.clover-frog", 120)); });
            var outcomes = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertThat(outcomes.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200, 409);
            assertCode(outcomes.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow(), "INSUFFICIENT_BALANCE");
        }
        assertThat(balance(owner)).isIn(30L, 50L); assertThat(count("inventory", owner)).isEqualTo(3);
        assertThat(count("ledger", owner)).isEqualTo(2); assertThat(count("request", owner)).isEqualTo(2);
        post(owner, "/attendance", attendance(UUID.randomUUID()));
        var claimBarrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> { await(claimBarrier); return post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once")); });
            var b = executor.submit(() -> { await(claimBarrier); return post(owner, "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once")); });
            assertThat(List.of(JSON.readTree(a.get(10, TimeUnit.SECONDS).body()).get("amount").intValue(), JSON.readTree(b.get(10, TimeUnit.SECONDS).body()).get("amount").intValue()))
                .containsExactlyInAnyOrder(10, 0);
        }
        assertThat(count("ledger", owner)).isEqualTo(4);
    }
    @Test void conflictingBodiesRaceForOneOwnerRequestWithoutOverwritingTheReceipt() throws Exception {
        get(owner, ""); setBalance(owner, 150);
        UUID id = UUID.randomUUID(); var barrier = new CyclicBarrier(2); var store = store(MyHomeEconomyIntegrationTest::encode);
        var work = new MyHomeUnitOfWork() {
            final ThreadLocal<Boolean> first = ThreadLocal.withInitial(() -> true);
            @Override public <T> T transaction(Supplier<T> action) { return tx().execute(status -> {
                if (first.get()) { first.set(false); assertThat(store.receipt(owner, id)).isNull(); await(barrier); }
                return action.get();
            }); }
        };
        var service = new MyHomeEconomyService(store, work);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> service.purchase(purchaseCommand(owner, id, "theme.sunny-forest", 100)));
            var b = executor.submit(() -> { try { return service.purchase(purchaseCommand(owner, id, "outfit.clover-frog", 120)); }
                catch (MyHomeFailure failure) { assertThat(failure.code()).isEqualTo(MyHomeFailure.Code.IDEMPOTENCY_KEY_REUSED); return null; } });
            try { a.get(10, TimeUnit.SECONDS); } catch (ExecutionException failure) {
                assertThat(failure.getCause()).isInstanceOf(MyHomeFailure.class);
                assertThat(((MyHomeFailure) failure.getCause()).code()).isEqualTo(MyHomeFailure.Code.IDEMPOTENCY_KEY_REUSED);
            }
            b.get(10, TimeUnit.SECONDS);
        }
        assertThat(count("request", owner)).isEqualTo(1); assertThat(count("inventory", owner)).isEqualTo(3);
        assertThat(count("ledger", owner)).isEqualTo(2); assertThat(balance(owner)).isIn(30L,50L);
    }
    @Test void differentQuestBodiesRaceForOneRequestAndReplayOnlyTheWinner() throws Exception {
        post(owner, "/attendance", attendance(UUID.randomUUID())); event(owner, "SAVE", now()); get(owner, "");
        UUID id = UUID.randomUUID(); var barrier = new CyclicBarrier(2); var store = store(MyHomeEconomyIntegrationTest::encode);
        var connections = ConcurrentHashMap.<Long>newKeySet();
        var work = new MyHomeUnitOfWork() {
            final ThreadLocal<Boolean> first = ThreadLocal.withInitial(() -> true);
            @Override public <T> T transaction(Supplier<T> action) { return tx().execute(status -> {
                if (first.get()) { first.set(false); assertThat(store.receipt(owner, id)).isNull();
                    connections.add(jdbc.sql("SELECT pg_backend_pid()::bigint").query(Long.class).single()); await(barrier); }
                return action.get();
            }); }
        };
        var service = new MyHomeEconomyService(store, work);
        var a = new MyHomeCommands.QuestClaim(owner,id,"onboarding.check-in","once","acorn-v1",MyHomeModels.CatalogContract.MY_HOME_V3);
        var b = new MyHomeCommands.QuestClaim(owner,id,"onboarding.save","once","acorn-v1",MyHomeModels.CatalogContract.MY_HOME_V3);
        Function<MyHomeCommands.QuestClaim,Object> attempt = command -> {
            try { return service.claim(command); } catch (MyHomeFailure failure) { return failure.code(); }
        };
        Object first, second;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var fa = executor.submit(() -> attempt.apply(a)); var fb = executor.submit(() -> attempt.apply(b));
            first = fa.get(10, TimeUnit.SECONDS); second = fb.get(10, TimeUnit.SECONDS);
        }
        assertThat(connections).hasSize(2);
        assertThat(List.of(first, second).stream().filter(MyHomeStorageUseCase.Reply.class::isInstance)).hasSize(1);
        assertThat(List.of(first, second)).contains(MyHomeFailure.Code.IDEMPOTENCY_KEY_REUSED);
        var winner = first instanceof MyHomeStorageUseCase.Reply ? a : b;
        var loser = first instanceof MyHomeStorageUseCase.Reply ? b : a;
        var reply = (MyHomeStorageUseCase.Reply) (first instanceof MyHomeStorageUseCase.Reply ? first : second);
        var replay = new MyHomeEconomyService(store, new MyHomeEconomicTransactions(context.getBean(JdbcTransactionManager.class)));
        assertThat(replay.claim(winner).representation()).isEqualTo(reply.representation());
        assertThatThrownBy(() -> replay.claim(loser)).isInstanceOfSatisfying(MyHomeFailure.class,
            failure -> assertThat(failure.code()).isEqualTo(MyHomeFailure.Code.IDEMPOTENCY_KEY_REUSED));
        assertThat(count("request", owner)).isEqualTo(2); assertThat(count("ledger", owner)).isEqualTo(4);
        assertThat(balance(owner)).isIn(120L, 130L);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_quest WHERE owner_id=:owner AND claimed_at IS NOT NULL")
            .param("owner",owner).query(Long.class).single()).isEqualTo(1);
    }
    @Test void firstMonetaryReceiptFailureRollsBackBootstrapForAllThreeOperations() throws Exception {
        admin.sql("ALTER TABLE pinpop.myhome_request ADD CONSTRAINT synthetic_failure CHECK(false) NOT VALID").update();
        try {
            for (String path : List.of("/attendance", "/purchases", "/quest-claims")) {
                UUID account = user();
                String body = path.equals("/attendance") ? attendance(UUID.randomUUID()) : path.equals("/purchases")
                    ? purchase(UUID.randomUUID(), "theme.sunny-forest", 100) : claim(UUID.randomUUID(), "onboarding.save", "once");
                assertCode(post(account, path, body), "HOME_UNAVAILABLE");
                assertNoHomeRows(account);
            }
        } finally { admin.sql("ALTER TABLE pinpop.myhome_request DROP CONSTRAINT synthetic_failure").update(); }
    }
    @Test void firstMonetaryEncoderFailureRollsBackBootstrapForAllThreeOperations() {
        var broken = store(terminal -> { throw new IllegalStateException("synthetic encoder failure"); });
        var service = new MyHomeEconomyService(broken, new MyHomeEconomicTransactions(context.getBean(JdbcTransactionManager.class)));
        for (String operation : List.of("ATTENDANCE", "PURCHASE", "QUEST_CLAIM")) {
            UUID account = user();
            assertThatThrownBy(() -> invoke(service, operation, account, UUID.randomUUID())).isInstanceOfSatisfying(MyHomeFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(MyHomeFailure.Code.HOME_UNAVAILABLE));
            assertNoHomeRows(account);
        }
    }
    @Test void successfulInitialJournalPrefixSurvivesLaterReceiptFailureWithoutBusinessEffects() throws Exception {
        event(owner, "SAVE", now());
        UUID id = UUID.randomUUID(); String body = purchase(id, "theme.sunny-forest", 100);
        admin.sql("ALTER TABLE pinpop.myhome_request ADD CONSTRAINT synthetic_failure CHECK(false) NOT VALID").update();
        try { assertCode(post(owner, "/purchases", body), "HOME_UNAVAILABLE"); }
        finally { admin.sql("ALTER TABLE pinpop.myhome_request DROP CONSTRAINT synthetic_failure").update(); }
        assertThat(balance(owner)).isEqualTo(105); assertThat(processed(owner)).isEqualTo(1);
        assertThat(count("ledger", owner)).isEqualTo(2); assertThat(count("inventory", owner)).isEqualTo(2);
        assertThat(count("request", owner)).isZero();
        assertThat(post(owner, "/purchases", body).statusCode()).isEqualTo(200);
        assertThat(balance(owner)).isEqualTo(5); assertThat(processed(owner)).isEqualTo(1);
        assertThat(count("ledger", owner)).isEqualTo(3); assertThat(count("inventory", owner)).isEqualTo(3);
        assertThat(count("request", owner)).isEqualTo(1);
    }
    @Test void v2RetiredFurnitureCannotBePurchasedAndNeverReappearsInCurrentState() throws Exception {
        for(String item:List.of("furniture.bed","furniture.lamp","furniture.rug","furniture.plant","furniture.bookshelf","furniture.hideaway"))
            assertCode(post(owner,"/purchases",purchase(UUID.randomUUID(),item,40)),"ITEM_NOT_FOUND");
        var current=JSON.readTree(get(owner,"").body());
        assertThat(current.path("catalogVersion").asString()).isEqualTo("my-home-v3");
        assertThat(current.path("ownedItemIds").size()).isEqualTo(2);
        assertThat(balance(owner)).isEqualTo(100);
        assertThat(JSON.readTree(get(owner,"/catalog").body()).path("offers").size()).isEqualTo(23);
    }
    @Test void originalV1FurnitureReceiptBytesReplayBeforeCatalogChecksWithoutRegrantOrMoneyEffects() throws Exception {
        get(owner,""); UUID id=UUID.randomUUID();
        String wire=purchase(id,"furniture.plant",40).replace("my-home-v3","my-home-v1");
        var original=MyHomeEconomyService.request(owner,id,AcornPolicy.Operation.PURCHASE,HomeCatalog.Contract.V3,
            "furniture.plant","my-home-v1","acorn-v1:furniture.plant","40");
        String historical="{\"requestId\":\""+id+"\",\"outcome\":\"PURCHASED\",\"chargedAmount\":40,\"home\":{\"catalogVersion\":\"my-home-v1\",\"ownedItemIds\":[\"furniture.plant\"]}}";
        byte[] bytes=historical.getBytes(StandardCharsets.UTF_8);
        admin.sql("INSERT INTO pinpop.myhome_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body) VALUES(:owner,:id,'PURCHASE',:digest,200,:body)")
            .param("owner",owner).param("id",id).param("digest",original.canonicalBodyDigest()).param("body",bytes).update();
        var replay=post(owner,"/purchases",wire);assertThat(replay.statusCode()).isEqualTo(200);assertThat(replay.body().getBytes(StandardCharsets.UTF_8)).isEqualTo(bytes);
        assertThat(post(owner,"/purchases",wire).body().getBytes(StandardCharsets.UTF_8)).isEqualTo(bytes);
        assertCode(post(owner,"/purchases",wire.replace("expectedPrice\":40","expectedPrice\":41")),"IDEMPOTENCY_KEY_REUSED");
        assertCode(post(owner,"/purchases",wire.replace(id.toString(),UUID.randomUUID().toString())),"CATALOG_VERSION_UNSUPPORTED");
        assertThat(count("inventory",owner)).isEqualTo(2);assertThat(count("ledger",owner)).isEqualTo(1);assertThat(balance(owner)).isEqualTo(100);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_inventory WHERE item_id LIKE 'furniture.%'").query(Long.class).single()).isZero();
    }
    @Test void originalV1SavedReceiptWithFurnitureReplaysWithoutUpdatingTheV2SlotsOrRevision() throws Exception {
        get(owner,"");UUID id=UUID.randomUUID();
        var selection=new MyHomeModels.Selection("body.acorn",null,new MyHomeModels.Home("theme.cozy",new MyHomeModels.Slots("furniture.bed","furniture.lamp",null,null,"furniture.rug")));
        var original=new MyHomeCommands.Customize(owner,id,"my-home-v1",0,selection,MyHomeModels.CatalogContract.MY_HOME_V3);
        String wire=MyHomeStorageIntegrationTest.body(id,0).replace("my-home-v3","my-home-v1")
            .replace("\"resting\":null","\"resting\":\"furniture.bed\"")
            .replace("\"lighting\":null","\"lighting\":\"furniture.lamp\"")
            .replace("\"floor\":null","\"floor\":\"furniture.rug\"");
        String historical="{\"requestId\":\""+id+"\",\"outcome\":\"SAVED\",\"customization\":{\"revision\":1,\"selection\":"+JSON.writeValueAsString(selection)+"}}";
        byte[] bytes=historical.getBytes(StandardCharsets.UTF_8);
        admin.sql("INSERT INTO pinpop.myhome_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body) VALUES(:owner,:id,'CUSTOMIZATION',:digest,200,:body)")
            .param("owner",owner).param("id",id).param("digest",MyHomeStorageService.digest(original)).param("body",bytes).update();
        var replay=put(owner,wire);assertThat(replay.statusCode()).isEqualTo(200);assertThat(replay.body().getBytes(StandardCharsets.UTF_8)).isEqualTo(bytes);
        assertThat(revision(owner)).isZero();assertThat(count("inventory",owner)).isEqualTo(2);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_account WHERE resting IS NOT NULL OR lighting IS NOT NULL OR floor IS NOT NULL").query(Long.class).single()).isZero();
    }
    static void assertNoHomeRows(UUID account) {
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request"))
            assertThat(count(table, account)).as(table).isZero();
    }
    @Test void receiptInsertFailureRollsBackBusinessAndStalePrincipalCannotRecreateOwner() throws Exception {
        get(owner, "");
        admin.sql("ALTER TABLE pinpop.myhome_request ADD CONSTRAINT synthetic_failure CHECK(false) NOT VALID").update();
        try { assertCode(post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100)), "HOME_UNAVAILABLE"); }
        finally { admin.sql("ALTER TABLE pinpop.myhome_request DROP CONSTRAINT synthetic_failure").update(); }
        assertThat(balance(owner)).isEqualTo(100); assertThat(count("inventory", owner)).isEqualTo(2); assertThat(count("ledger", owner)).isEqualTo(1);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id", owner).update();
        for (String path : List.of("/attendance", "/purchases", "/quest-claims")) {
            String body = path.equals("/attendance") ? attendance(UUID.randomUUID()) : path.equals("/purchases") ? purchase(UUID.randomUUID(), "theme.sunny-forest", 100) : claim(UUID.randomUUID(), "onboarding.save", "once");
            assertCode(post(owner, path, body), "AUTH_ACCOUNT_DISABLED");
        }
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request")) assertThat(count(table, owner)).isZero();
    }
    @Test void withdrawalBetweenPrefixAndBusinessCannotRecreateEconomyRows() {
        var delegate = new MyHomeEconomicTransactions(context.getBean(JdbcTransactionManager.class));
        var work = new MyHomeUnitOfWork() {
            boolean first = true;
            @Override public <T> T transaction(Supplier<T> action) {
                T result = delegate.transaction(action);
                if (first) { first = false; admin.sql("DELETE FROM pinpop.auth_users WHERE id=:owner").param("owner", owner).update(); }
                return result;
            }
        };
        assertThatThrownBy(() -> new MyHomeEconomyService(store(MyHomeEconomyIntegrationTest::encode), work)
            .purchase(purchaseCommand(owner, UUID.randomUUID(), "theme.sunny-forest", 100)))
            .isInstanceOf(MyHomeAccessUseCase.Denied.class);
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request")) assertThat(count(table, owner)).isZero();
    }
    static JdbcMyHomeStore store(Function<HomeSnapshot.MonetaryTerminal,byte[]> encode) {
        return new JdbcMyHomeStore(jdbc, terminal -> MyHomeWire.terminal(MyHomeMapping.decision(terminal)), encode);
    }
    static byte[] encode(HomeSnapshot.MonetaryTerminal terminal) { return MyHomeWire.monetary(MyHomeMapping.monetary(terminal)); }
    static MyHomeStorageUseCase.Reply invoke(MyHomeEconomyService service, String operation, UUID owner, UUID id) {
        return switch (operation) {
            case "ATTENDANCE" -> service.attend(new MyHomeCommands.Attendance(owner,id,MyHomeModels.CatalogContract.MY_HOME_V3));
            case "PURCHASE" -> service.purchase(purchaseCommand(owner,id,"theme.sunny-forest",100));
            default -> service.claim(new MyHomeCommands.QuestClaim(owner,id,"onboarding.check-in","once","acorn-v1",MyHomeModels.CatalogContract.MY_HOME_V3));
        };
    }
    static void prepareClaim(String operation, UUID account) throws Exception { if (operation.equals("QUEST_CLAIM")) post(account, "/attendance", attendance(UUID.randomUUID())); }
    static MyHomeCommands.Purchase purchaseCommand(UUID owner, UUID id, String item, int price) { return new MyHomeCommands.Purchase(owner,id,item,"my-home-v3","acorn-v1:"+item,price,MyHomeModels.CatalogContract.MY_HOME_V3); }
    static HttpResponse<String> post(UUID owner, String path, String body) throws Exception { return send(owner,"POST",path,body.getBytes(StandardCharsets.UTF_8),Map.of()); }
    static String attendance(UUID id) { return "{\"requestId\":\""+id+"\"}"; }
    static String purchase(UUID id, String item, int price) { return "{\"requestId\":\""+id+"\",\"itemId\":\""+item+"\",\"catalogVersion\":\"my-home-v3\",\"offerVersion\":\"acorn-v1:"+item+"\",\"expectedPrice\":"+price+"}"; }
    static String claim(UUID id, String quest, String period) { return "{\"requestId\":\""+id+"\",\"questId\":\""+quest+"\",\"periodKey\":\""+period+"\",\"economyVersion\":\"acorn-v1\"}"; }
    static Instant now() { return admin.sql("SELECT clock_timestamp()").query((rs,row) -> rs.getTimestamp(1).toInstant()).single(); }
    static long balance(UUID owner) { return admin.sql("SELECT balance FROM pinpop.myhome_wallet WHERE owner_id=:owner").param("owner",owner).query(Long.class).single(); }
    static void setBalance(UUID owner, long balance) { admin.sql("UPDATE pinpop.myhome_wallet SET balance=:balance WHERE owner_id=:owner").param("balance",balance).param("owner",owner).update(); }
    static long processed(UUID owner) { return admin.sql("SELECT count(*) FROM pinpop.myhome_activity WHERE owner_id=:owner AND processed_at IS NOT NULL").param("owner",owner).query(Long.class).single(); }
    static long progress(UUID owner, String id, String period) { return admin.sql("SELECT progress FROM pinpop.myhome_quest WHERE owner_id=:owner AND quest_id=:id AND period_key=:period").param("owner",owner).param("id",id).param("period",period).query(Long.class).single(); }
    // Synthetic journal/cap seeds are test setup only; production source handoffs have separate tests.
    static void event(UUID owner, String kind, Instant at) {
        UUID provider=UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,source_card_id,provider_place_id,occurred_at,economy_version) VALUES (:id,:owner,:kind,:identity,:card,:provider,:at,'acorn-v1')")
            .param("id",UUID.randomUUID()).param("owner",owner).param("kind",kind).param("identity","KAKAO:"+provider).param("card",UUID.randomUUID()).param("provider",provider).param("at",java.sql.Timestamp.from(at)).update();
    }
}
