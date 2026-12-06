package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.Code;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.Outcome;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.RefundReason;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.Rejected;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.Reservation;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.Settled;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase.TerminalRenderer;
import com.pinpop.myhome.application.service.PetAcornService;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcPetAcornStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Real V59 PostgreSQL with the least-privilege runtime role and the real Spring composition (AC6). A Spring server
 * first starts on V58 with the pet flags on; the ledger bean exists but is not ready. On V59 it becomes ready and
 * settles on the shared My Home wallet. Clock-dependent cases use the same service over an injected DB clock.
 */
class PetAcornLedgerIntegrationTest {
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final long MAX = Integer.MAX_VALUE;
    static PetV59Runtime db;
    static ConfigurableApplicationContext context;
    static JdbcClient admin, jdbc;
    static JdbcTransactionManager manager;
    static PetAcornUseCase acorns;
    final AtomicReference<Instant> clock = new AtomicReference<>();
    PetAcornUseCase clocked;
    UUID owner;

    @BeforeAll static void start() throws Exception {
        db = new PetV59Runtime();
        admin = db.admin();
        migrate(58);
        provision();
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update();
        // V58 with every pet flag on: the server starts, My Home serves, the ledger bean exists and is not ready.
        try (var early = startApi()) {
            String home = "http://127.0.0.1:" + early.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
            assertThat(get(home, user()).statusCode()).isEqualTo(200);
            var bean = early.getBean("petAcornUseCase", PetAcornUseCase.class);
            assertThat(bean.ready()).isFalse();
            assertThat(new PetAcornSchemaReadiness(early.getBean("authJdbcClient", JdbcClient.class)).isReady()).isFalse();
        }
        migrate(59);
        provision();
        context = startApi();
        jdbc = context.getBean("authJdbcClient", JdbcClient.class);
        manager = context.getBean(JdbcTransactionManager.class);
        acorns = context.getBean("petAcornUseCase", PetAcornUseCase.class);
        assertThat(context.getBeansOfType(PetAcornUseCase.class)).hasSize(1);
    }

    @AfterAll static void stop() {
        if (context != null) context.close();
        if (db != null) db.close();
    }

    @BeforeEach void seed() {
        admin.sql("DELETE FROM pinpop.auth_users").update();
        owner = user();
        clocked = new PetAcornService(new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); },
            ignored -> { throw new IllegalStateException(); }), new JdbcPetAcornStore(jdbc, clock::get),
            new PetAcornTransactions(manager, jdbc), () -> true);
    }

    @Test void readyOnlyWhileTheExactV59CatalogMatches() throws Exception {
        assertThat(acorns.ready()).isTrue();
        var readiness = new PetAcornSchemaReadiness(jdbc);
        assertThat(readiness.isReady()).isTrue();
        admin.sql("REVOKE UPDATE (dispatched) ON pinpop.pet_question FROM pinpop_auth_runtime").update();
        assertThat(readiness.isReady()).isFalse();
        provision();
        assertThat(readiness.isReady()).isTrue();
        admin.sql("INSERT INTO public.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) "
            + "VALUES (1000,'59','failed copy','SQL','V59__x.sql',0,'fixture',0,false)").update();
        assertThat(readiness.isReady()).isFalse();
        admin.sql("DELETE FROM public.flyway_schema_history WHERE installed_rank=1000").update();
        assertThat(readiness.isReady()).isTrue();
    }

    @Test void chargeAnswerReplayAndReuse() {
        var before = acorns.quota(owner);
        assertThat(before.kstDate()).isEqualTo(LocalDate.now(SEOUL));
        assertThat(before.used()).isZero();
        assertThat(before.inFlight()).isFalse();
        assertThat(before.balance()).isEqualTo(100);
        assertThat(before.resetsAt()).isEqualTo(before.kstDate().plusDays(1).atStartOfDay(SEOUL).toInstant());
        assertThat(count("pet_question")).isZero();

        UUID id = UUID.randomUUID();
        var reserved = (Reservation.Reserved) acorns.reserve(reserve(id, "근처 카페"));
        assertThat(reserved.kstDate()).isEqualTo(before.kstDate());
        assertThat(balance()).isEqualTo(90);
        assertThat(status(id)).isEqualTo("RESERVED");
        var during = acorns.quota(owner);
        assertThat(during.inFlight()).isTrue();
        assertThat(during.used()).isEqualTo(1);
        assertThat(during.balance()).isEqualTo(90);
        assertCode(() -> acorns.reserve(reserve(id, "근처 카페")), Code.QUESTION_IN_PROGRESS);
        assertCode(() -> acorns.reserve(reserve(UUID.randomUUID(), "다른 질문")), Code.QUESTION_IN_PROGRESS);

        assertThat(acorns.markDispatched(owner, id)).isTrue();
        assertThat(acorns.markDispatched(owner, id)).isFalse();
        var seen = new AtomicReference<Settled>();
        byte[] body = acorns.settle(new PetAcornUseCase.Settle(owner, id, Outcome.ANSWERED, null, capture(seen, "answered")));
        assertThat(seen.get().outcome()).isEqualTo(Outcome.ANSWERED);
        assertThat(seen.get().balance()).isEqualTo(90);
        assertThat(seen.get().used()).isEqualTo(1);
        assertThat(seen.get().refundBlocked()).isFalse();
        assertThat(status(id)).isEqualTo("ANSWERED");
        assertThat(acorns.quota(owner).inFlight()).isFalse();

        assertThat(((Reservation.Replayed) acorns.reserve(reserve(id, "근처 카페"))).terminalBody()).isEqualTo(body);
        assertThat(acorns.settle(new PetAcornUseCase.Settle(owner, id, Outcome.REFUNDED, RefundReason.MODEL_FAILED, failing())))
            .isEqualTo(body);
        assertCode(() -> acorns.reserve(reserve(id, "다른 문장")), Code.IDEMPOTENCY_KEY_REUSED);
        assertThat(balance()).isEqualTo(90);
        assertThat(petLedger()).containsExactly("pet:" + id + ":charge|PET_QUESTION|-10");
        assertLedgersMatchWallet();
    }

    @Test void dispatchedRefundsCountAndPreDispatchRefundsDoNot() {
        UUID understood = settled(acorns, "못 알아들은 질문", true, Outcome.REFUNDED, RefundReason.NOT_UNDERSTOOD);
        assertThat(balance()).isEqualTo(100);
        assertThat(acorns.quota(owner).used()).isEqualTo(1);
        UUID unavailable = settled(acorns, "장애", false, Outcome.REFUNDED, RefundReason.UNAVAILABLE);
        assertThat(acorns.quota(owner).used()).isEqualTo(1);
        settled(acorns, "시간 초과", true, Outcome.REFUNDED, RefundReason.MODEL_TIMEOUT);
        assertThat(acorns.quota(owner).used()).isEqualTo(2);
        assertThat(balance()).isEqualTo(100);
        assertThat(petLedger()).contains("pet:" + understood + ":refund|PET_REFUND|10", "pet:" + unavailable + ":refund|PET_REFUND|10");
        assertThat(admin.sql("SELECT outcome||'|'||refund_reason FROM pinpop.pet_question WHERE request_id=:id").param("id", understood)
            .query(String.class).single()).isEqualTo("NOT_UNDERSTOOD|NOT_UNDERSTOOD");
        assertThat(admin.sql("SELECT outcome||'|'||refund_reason FROM pinpop.pet_question WHERE request_id=:id").param("id", unavailable)
            .query(String.class).single()).isEqualTo("FAILED|UNAVAILABLE");
        assertLedgersMatchWallet();
    }

    @Test void tenthQuestionIsAllowedAndEleventhIsLimitedWithoutCharge() {
        for (int i = 1; i <= 10; i++) settled(acorns, "질문 " + i, true, Outcome.REFUNDED, RefundReason.NOT_UNDERSTOOD);
        assertThat(acorns.quota(owner).used()).isEqualTo(10);
        long ledger = count("pet_ledger");
        var limited = rejected(() -> acorns.reserve(reserve(UUID.randomUUID(), "열한 번째")));
        assertThat(limited.code()).isEqualTo(Code.PET_DAILY_LIMIT);
        assertThat(limited.resetsAt()).isEqualTo(LocalDate.now(SEOUL).plusDays(1).atStartOfDay(SEOUL).toInstant());
        assertThat(count("pet_ledger")).isEqualTo(ledger);
        assertThat(count("pet_question")).isEqualTo(10);
        assertThat(balance()).isEqualTo(100);
    }

    @Test void insufficientAndBalanceLimitChargeNothing() {
        acorns.quota(owner);
        UUID first = settled(acorns, "준비", true, Outcome.ANSWERED, null);
        assertThat(balance()).isEqualTo(90);
        setBalance(9);
        var insufficient = rejected(() -> acorns.reserve(reserve(UUID.randomUUID(), "부족")));
        assertThat(insufficient.code()).isEqualTo(Code.INSUFFICIENT_ACORNS);
        assertThat(insufficient.balance()).isEqualTo(9);
        setBalance(MAX - 9);
        assertCode(() -> acorns.reserve(reserve(UUID.randomUUID(), "상한")), Code.BALANCE_LIMIT);
        assertThat(balance()).isEqualTo(MAX - 9);
        assertThat(petLedger()).containsExactly("pet:" + first + ":charge|PET_QUESTION|-10");
        assertThat(count("pet_question")).isEqualTo(1);
        setBalance(MAX - 10);
        assertThat(acorns.reserve(reserve(UUID.randomUUID(), "상한 바로 아래"))).isInstanceOf(Reservation.Reserved.class);
        assertThat(balance()).isEqualTo(MAX - 20);
    }

    @Test void refundAtTheBalanceLimitIsRecordedAsBlockedWithoutLedger() {
        UUID id = UUID.randomUUID();
        acorns.reserve(reserve(id, "상한 환불"));
        assertThat(acorns.markDispatched(owner, id)).isTrue();
        setBalance(MAX - 5);
        var seen = new AtomicReference<Settled>();
        acorns.settle(new PetAcornUseCase.Settle(owner, id, Outcome.REFUNDED, RefundReason.MODEL_FAILED, capture(seen, "blocked")));
        assertThat(seen.get().refundBlocked()).isTrue();
        assertThat(seen.get().balance()).isEqualTo(MAX - 5);
        assertThat(balance()).isEqualTo(MAX - 5);
        assertThat(petLedger()).containsExactly("pet:" + id + ":charge|PET_QUESTION|-10");
        assertThat(status(id)).isEqualTo("REFUNDED");
    }

    @Test void journalPrefixCommitsEvenWhenTheQuestionIsRejected() {
        acorns.quota(owner);
        settled(acorns, "준비", true, Outcome.ANSWERED, null);
        setBalance(0);
        activity("SAVE");
        var insufficient = rejected(() -> acorns.reserve(reserve(UUID.randomUUID(), "적립 뒤 부족")));
        assertThat(insufficient.code()).isEqualTo(Code.INSUFFICIENT_ACORNS);
        assertThat(insufficient.balance()).isEqualTo(5);
        assertThat(balance()).isEqualTo(5);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_activity WHERE owner_id=:o AND processed_at IS NULL").param("o", owner)
            .query(Long.class).single()).isZero();
        // A pending reward that no longer fits the wallet blocks admission like the other paid paths.
        setBalance(MAX - 1);
        activity("VISIT");
        assertCode(() -> acorns.reserve(reserve(UUID.randomUUID(), "적립 대기")), Code.BALANCE_LIMIT);
    }

    @Test void concurrentSameAndDifferentRequestsChargeOnce() throws Exception {
        UUID same = UUID.randomUUID();
        var outcomes = race(8, i -> acorns.reserve(reserve(same, "동시 질문")));
        assertThat(outcomes.stream().filter("Reserved"::equals)).hasSize(1);
        assertThat(outcomes.stream().filter("QUESTION_IN_PROGRESS"::equals)).hasSize(7);
        assertThat(balance()).isEqualTo(90);
        assertThat(acorns.markDispatched(owner, same)).isTrue();
        acorns.settle(new PetAcornUseCase.Settle(owner, same, Outcome.ANSWERED, null, fixed("ok")));

        var different = race(8, i -> acorns.reserve(reserve(UUID.randomUUID(), "다른 질문 " + i)));
        assertThat(different.stream().filter("Reserved"::equals)).hasSize(1);
        assertThat(different.stream().filter("QUESTION_IN_PROGRESS"::equals)).hasSize(7);
        assertThat(balance()).isEqualTo(80);
        assertThat(count("pet_ledger")).isEqualTo(2);
        assertLedgersMatchWallet();
    }

    @Test void staleReservationExpiresAndLateDispatchAndSettlementLose() {
        Instant start = Instant.parse("2026-11-21T03:00:00Z");
        clock.set(start);
        UUID late = UUID.randomUUID();
        clocked.reserve(reserve(late, "늦은 질문"));
        clock.set(start.plusSeconds(29));
        assertThat(clocked.quota(owner).inFlight()).isTrue();
        clock.set(start.plusSeconds(30));
        assertThat(clocked.markDispatched(owner, late)).isFalse();
        assertThat(clocked.quota(owner).inFlight()).isFalse();
        assertThat(clocked.quota(owner).used()).isZero();
        UUID next = UUID.randomUUID();
        var seen = new AtomicReference<Settled>();
        assertThat(clocked.reserve(new PetAcornUseCase.Reserve(owner, next, digest("다음 질문"), capture(seen, "expired"))))
            .isInstanceOf(Reservation.Reserved.class);
        assertThat(seen.get().requestId()).isEqualTo(late);
        assertThat(seen.get().refundReason()).isEqualTo(RefundReason.EXPIRED);
        assertThat(seen.get().balance()).isEqualTo(100);
        assertThat(seen.get().used()).isZero();
        assertThat(balance()).isEqualTo(90);
        byte[] stored = clocked.settle(new PetAcornUseCase.Settle(owner, late, Outcome.ANSWERED, null, failing()));
        assertThat(new String(stored, StandardCharsets.UTF_8)).isEqualTo("expired");
        assertThat(status(late)).isEqualTo("REFUNDED");

        // A dispatched reservation that later expires is refunded and still counts toward the day.
        assertThat(clocked.markDispatched(owner, next)).isTrue();
        clock.set(start.plusSeconds(61));
        assertThat(clocked.reserve(reserve(UUID.randomUUID(), "세 번째"))).isInstanceOf(Reservation.Reserved.class);
        assertThat(status(next)).isEqualTo("REFUNDED");
        assertThat(clocked.quota(owner).used()).isEqualTo(2);
        assertThat(balance()).isEqualTo(90);
        assertLedgersMatchWallet();
    }

    @Test void kstDayBoundaryAtMidnight() {
        Instant beforeMidnight = Instant.parse("2026-11-21T14:59:59.999Z");
        clock.set(beforeMidnight);
        for (int i = 0; i < 10; i++) {
            UUID id = UUID.randomUUID();
            assertThat(((Reservation.Reserved) clocked.reserve(reserve(id, "자정 전 " + i))).kstDate()).isEqualTo(LocalDate.parse("2026-11-21"));
            assertThat(clocked.markDispatched(owner, id)).isTrue();
            clocked.settle(new PetAcornUseCase.Settle(owner, id, Outcome.REFUNDED, RefundReason.NOT_UNDERSTOOD, fixed("r")));
        }
        var limited = rejected(() -> clocked.reserve(reserve(UUID.randomUUID(), "23:59")));
        assertThat(limited.code()).isEqualTo(Code.PET_DAILY_LIMIT);
        assertThat(limited.resetsAt()).isEqualTo(Instant.parse("2026-11-21T15:00:00Z"));
        clock.set(Instant.parse("2026-11-21T15:00:00Z"));
        var quota = clocked.quota(owner);
        assertThat(quota.kstDate()).isEqualTo(LocalDate.parse("2026-11-22"));
        assertThat(quota.used()).isZero();
        assertThat(quota.resetsAt()).isEqualTo(Instant.parse("2026-11-22T15:00:00Z"));
        assertThat(((Reservation.Reserved) clocked.reserve(reserve(UUID.randomUUID(), "00:00"))).kstDate())
            .isEqualTo(LocalDate.parse("2026-11-22"));
    }

    @Test void pruningDeletesOnlyOldTerminalRowsAfterExpiry() {
        Instant now = Instant.parse("2026-11-21T03:00:00Z");
        LocalDate today = LocalDate.parse("2026-11-21");
        clock.set(now);
        UUID pruned = UUID.randomUUID();
        clocked.reserve(reserve(pruned, "부트스트랩"));
        admin.sql("DELETE FROM pinpop.pet_question WHERE owner_id=:o").param("o", owner).update();
        for (int i = 0; i < 54; i++) terminal(today.minusDays(8 + i % 6)); // nine dispatched rows a day, like real data
        UUID boundary = terminal(today.minusDays(7));
        UUID oldReserved = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.pet_question(owner_id,request_id,kst_date,body_digest,created_at) VALUES (:o,:r,:d,:g,:c)")
            .param("o", owner).param("r", oldReserved).param("d", today.minusDays(9)).param("g", new byte[32])
            .param("c", Timestamp.from(now.minus(Duration.ofDays(9)))).update();

        clocked.reserve(reserve(UUID.randomUUID(), "정리 1"));
        // The nine-day-old reservation is refunded first, then 50 of the 55 old terminal rows are pruned.
        assertThat(petLedger()).contains("pet:" + oldReserved + ":refund|PET_REFUND|10");
        assertThat(oldTerminal(today)).isEqualTo(5);
        assertThat(exists(boundary)).isTrue();
        assertThat(count("pet_question") - oldTerminal(today)).isEqualTo(2);
        var reservedNow = admin.sql("SELECT request_id FROM pinpop.pet_question WHERE owner_id=:o AND status='RESERVED'")
            .param("o", owner).query(UUID.class).single();
        clocked.settle(new PetAcornUseCase.Settle(owner, reservedNow, Outcome.REFUNDED, RefundReason.UNAVAILABLE, fixed("u")));
        clocked.reserve(reserve(UUID.randomUUID(), "정리 2"));
        assertThat(oldTerminal(today)).isZero();
        assertThat(exists(boundary)).isTrue();
        // A request id whose row is gone keeps its charge ledger key and cannot charge again.
        assertCode(() -> clocked.reserve(reserve(pruned, "부트스트랩")), Code.IDEMPOTENCY_KEY_REUSED);
    }

    @Test void rendererFailureRollsTheWholeTransactionBack() {
        Instant start = Instant.parse("2026-11-21T03:00:00Z");
        clock.set(start);
        UUID stale = UUID.randomUUID();
        clocked.reserve(reserve(stale, "만료 대상"));
        clock.set(start.plusSeconds(31));
        UUID next = UUID.randomUUID();
        assertThatThrownBy(() -> clocked.reserve(new PetAcornUseCase.Reserve(owner, next, digest("다음"), failing())))
            .isInstanceOf(PetAcornUseCase.Unavailable.class);
        assertThat(status(stale)).isEqualTo("RESERVED");
        assertThat(exists(next)).isFalse();
        assertThat(balance()).isEqualTo(90);
        assertThat(count("pet_ledger")).isEqualTo(1);

        clock.set(start.plusSeconds(10));
        assertThat(clocked.markDispatched(owner, stale)).isTrue();
        assertThatThrownBy(() -> clocked.settle(new PetAcornUseCase.Settle(owner, stale, Outcome.REFUNDED, RefundReason.MODEL_FAILED, failing())))
            .isInstanceOf(PetAcornUseCase.Unavailable.class);
        assertThatThrownBy(() -> clocked.settle(new PetAcornUseCase.Settle(owner, stale, Outcome.ANSWERED, null, settled -> new byte[2049])))
            .isInstanceOf(PetAcornUseCase.Unavailable.class);
        assertThat(status(stale)).isEqualTo("RESERVED");
        assertThat(balance()).isEqualTo(90);
        assertThat(count("pet_ledger")).isEqualTo(1);
    }

    @Test void inactiveAccountsAreRejectedAndWithdrawalCascades() {
        UUID id = UUID.randomUUID();
        acorns.reserve(reserve(id, "탈퇴 전"));
        admin.sql("UPDATE pinpop.auth_users SET status='SUSPENDED' WHERE id=:o").param("o", owner).update();
        assertCode(() -> acorns.reserve(reserve(UUID.randomUUID(), "정지")), Code.ACCOUNT_INACTIVE);
        assertCode(() -> acorns.quota(owner), Code.ACCOUNT_INACTIVE);
        assertThatThrownBy(() -> acorns.settle(new PetAcornUseCase.Settle(owner, id, Outcome.REFUNDED, RefundReason.UNAVAILABLE, fixed("x"))))
            .isInstanceOf(PetAcornUseCase.Unavailable.class);
        UUID missing = UUID.randomUUID();
        assertCode(() -> acorns.quota(missing), Code.ACCOUNT_INACTIVE);
        assertThat(count("pet_question")).isEqualTo(1);
        assertThat(count("pet_ledger")).isEqualTo(1);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:o").param("o", owner).update();
        assertThat(count("pet_question")).isZero();
        assertThat(count("pet_ledger")).isZero();
    }

    @Test void theDatabaseNeverHoldsTheQuestionText() {
        String text = "강남역 근처 조용한 카페 알려줘";
        UUID id = UUID.randomUUID();
        acorns.reserve(reserve(id, text));
        assertThat(acorns.markDispatched(owner, id)).isTrue();
        acorns.settle(new PetAcornUseCase.Settle(owner, id, Outcome.ANSWERED, null, fixed("{\"outcome\":\"UNDERSTOOD\"}")));
        String rows = admin.sql("SELECT string_agg(row_to_json(q)::text || convert_from(coalesce(q.terminal_body,''::bytea),'UTF8'),'') "
            + "FROM pinpop.pet_question q").query(String.class).single()
            + admin.sql("SELECT string_agg(row_to_json(l)::text,'') FROM pinpop.pet_ledger l").query(String.class).single();
        assertThat(rows).doesNotContain(text).doesNotContain("강남").doesNotContain("카페");
        assertThat(admin.sql("SELECT body_digest FROM pinpop.pet_question WHERE request_id=:id").param("id", id).query(byte[].class).single())
            .isEqualTo(digest(text));
    }

    // ---- helpers ----

    interface Call { Object run(int index) throws Exception; }

    List<String> race(int threads, Call call) throws Exception {
        var pool = Executors.newFixedThreadPool(threads);
        var gate = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    gate.await();
                    try {
                        return call.run(index).getClass().getSimpleName();
                    } catch (Rejected rejected) {
                        return rejected.code().name();
                    }
                }));
            }
            gate.countDown();
            var result = new ArrayList<String>();
            for (var future : futures) result.add(future.get());
            return result;
        } finally {
            pool.shutdownNow();
        }
    }

    UUID settled(PetAcornUseCase use, String text, boolean dispatch, Outcome outcome, RefundReason reason) {
        UUID id = UUID.randomUUID();
        assertThat(use.reserve(reserve(id, text))).isInstanceOf(Reservation.Reserved.class);
        if (dispatch) assertThat(use.markDispatched(owner, id)).isTrue();
        use.settle(new PetAcornUseCase.Settle(owner, id, outcome, reason, fixed(outcome + ":" + reason)));
        return id;
    }

    PetAcornUseCase.Reserve reserve(UUID id, String text) { return new PetAcornUseCase.Reserve(owner, id, digest(text), fixed("expired")); }

    static TerminalRenderer fixed(String body) { return settled -> body.getBytes(StandardCharsets.UTF_8); }
    static TerminalRenderer failing() { return settled -> { throw new IllegalStateException("renderer failed"); }; }
    static TerminalRenderer capture(AtomicReference<Settled> seen, String body) {
        return settled -> { seen.set(settled); return body.getBytes(StandardCharsets.UTF_8); };
    }

    static byte[] digest(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Rejected rejected(Runnable action) {
        try {
            action.run();
        } catch (Rejected rejected) {
            return rejected;
        }
        throw new AssertionError("expected a rejection");
    }

    static void assertCode(Runnable action, Code code) { assertThat(rejected(action).code()).isEqualTo(code); }

    UUID terminal(LocalDate day) {
        UUID id = UUID.randomUUID();
        Instant at = day.atTime(12, 0).atZone(SEOUL).toInstant();
        admin.sql("""
            INSERT INTO pinpop.pet_question(owner_id,request_id,kst_date,body_digest,status,dispatched,outcome,terminal_body,created_at,settled_at)
            VALUES (:o,:r,:d,:g,'ANSWERED',true,'UNDERSTOOD','x'::bytea,:c,:c)
            """).param("o", owner).param("r", id).param("d", day).param("g", new byte[32]).param("c", Timestamp.from(at)).update();
        return id;
    }

    long oldTerminal(LocalDate today) {
        return admin.sql("SELECT count(*) FROM pinpop.pet_question WHERE owner_id=:o AND kst_date < :d AND status <> 'RESERVED'")
            .param("o", owner).param("d", today.minusDays(7)).query(Long.class).single();
    }

    boolean exists(UUID id) {
        return admin.sql("SELECT count(*)=1 FROM pinpop.pet_question WHERE request_id=:r").param("r", id).query(Boolean.class).single();
    }

    String status(UUID id) {
        return admin.sql("SELECT status FROM pinpop.pet_question WHERE owner_id=:o AND request_id=:r").param("o", owner).param("r", id)
            .query(String.class).single();
    }

    long count(String table) {
        return admin.sql("SELECT count(*) FROM pinpop." + table + " WHERE owner_id=:o").param("o", owner).query(Long.class).single();
    }

    List<String> petLedger() {
        return admin.sql("SELECT business_key||'|'||reason||'|'||delta FROM pinpop.pet_ledger WHERE owner_id=:o ORDER BY created_at, business_key")
            .param("o", owner).query(String.class).list();
    }

    /** Audit = myhome_ledger ∪ playground_ledger ∪ pet_ledger and the balance is myhome_wallet. */
    void assertLedgersMatchWallet() {
        long audit = admin.sql("""
            SELECT (SELECT coalesce(sum(delta),0) FROM pinpop.myhome_ledger WHERE owner_id=:o)
                 + (SELECT coalesce(sum(delta),0) FROM pinpop.playground_ledger WHERE owner_id=:o)
                 + (SELECT coalesce(sum(delta),0) FROM pinpop.pet_ledger WHERE owner_id=:o)
            """).param("o", owner).query(Long.class).single();
        assertThat(audit).isEqualTo(balance());
    }

    long balance() { return admin.sql("SELECT balance FROM pinpop.myhome_wallet WHERE owner_id=:o").param("o", owner).query(Long.class).single(); }
    void setBalance(long value) { admin.sql("UPDATE pinpop.myhome_wallet SET balance=:b WHERE owner_id=:o").param("b", value).param("o", owner).update(); }

    void activity(String kind) {
        UUID provider = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,source_card_id,provider_place_id,occurred_at,economy_version) "
            + "VALUES (:id,:owner,:kind,:identity,:card,:provider,now(),'acorn-v1')")
            .param("id", UUID.randomUUID()).param("owner", owner).param("kind", kind).param("identity", "KAKAO:" + provider)
            .param("card", UUID.randomUUID()).param("provider", provider).update();
    }

    static UUID user() { return db.user(); }

    static HttpResponse<String> get(String uri, UUID owner) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + owner)
            .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    static void migrate(int target) { db.migrate(target); }

    static void provision() throws Exception { db.provision(); }

    static ConfigurableApplicationContext startApi() { return db.startApi(Map.of()); }
}
