package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.myhome.api.PlaygroundWire;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import com.pinpop.myhome.application.service.LeagueSettlementService;
import com.pinpop.myhome.application.service.PlaygroundRankingService;
import com.pinpop.myhome.application.service.PlaygroundService;
import com.pinpop.myhome.domain.*;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.JdbcPlaygroundRankingStore;
import com.pinpop.myhome.infrastructure.JdbcPlaygroundStore;
import com.pinpop.PinpopBackendApplication;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real V56 PostgreSQL with the least-privilege runtime role, loopback HTTP and injected clock/RNG ports. */
class PlaygroundIntegrationTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String PASSWORD = UUID.randomUUID().toString();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static PostgreSQLContainer postgres;
    static ConfigurableApplicationContext context;
    static JdbcClient admin, jdbc;
    static JdbcTransactionManager manager;
    static String base;
    UUID owner;

    @BeforeAll static void start() throws Exception {
        postgres = new PostgreSQLContainer(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage()).withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD", PASSWORD);
        postgres.start();
        admin = JdbcClient.create(new DriverManagerDataSource(url(), postgres.getUsername(), postgres.getPassword()));
        migrate(55);
        provision();
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update();
        // Readiness is non-fatal: an enabled playground on a V55 database starts, serves My Home and closes only the playground.
        try (var early = startApi(properties())) {
            String home = "http://127.0.0.1:" + early.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
            UUID someone = user();
            assertThat(send(home, someone, "GET", "", new byte[0], Map.of()).statusCode()).isEqualTo(200);
            var closed = send(home, someone, "GET", "/playground", new byte[0], Map.of());
            assertThat(closed.statusCode()).isEqualTo(503);
            assertThat(JSON.readTree(closed.body()).get("code").stringValue()).isEqualTo("PLAYGROUND_UNAVAILABLE");
        }
        migrate(56);
        provision();
        context = startApi(properties());
        jdbc = context.getBean("authJdbcClient", JdbcClient.class);
        manager = context.getBean(JdbcTransactionManager.class);
        base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
    }

    @AfterAll static void stop() { if (context != null) context.close(); if (postgres != null) postgres.stop(); }

    @BeforeEach void seed() {
        admin.sql("DELETE FROM pinpop.auth_users").update();
        admin.sql("DELETE FROM pinpop.playground_league_group").update();
        owner = user();
    }

    @Test void stateBootstrapsProfileDailyTicketAndLeagueOnce() throws Exception {
        var first = json(get(owner, "/playground"), 200);
        assertThat(first.get("schemaVersion").stringValue()).isEqualTo("acorn-playground.v2");
        assertThat(first.get("rulesVersion").stringValue()).isEqualTo("playground-v2");
        assertThat(first.get("balance").longValue()).isEqualTo(100);
        assertThat(first.get("earnedToday").intValue()).isZero();
        assertThat(first.has("cap")).isFalse();
        assertThat(first.get("tickets").get("available").intValue()).isEqualTo(1);
        assertThat(first.get("ten").get("playsUsed").intValue()).isZero();
        assertThat(first.get("oddEven").get("status").stringValue()).isEqualTo("OPEN");
        assertThat(first.get("league").get("state").stringValue()).isEqualTo("ACTIVE");
        assertThat(first.get("league").get("tier").stringValue()).isEqualTo("SPROUT");
        assertThat(first.get("league").get("groupSize").intValue()).isEqualTo(1);
        assertThat(first.get("profile").get("displayName").stringValue()).matches(".+ .+ #\\d{4}");
        assertThat(first.get("profile").get("rankingVisible").booleanValue()).isTrue();
        json(get(owner, "/playground"), 200);
        assertThat(count("profile", owner)).isEqualTo(1);
        assertThat(count("league_member", owner)).isEqualTo(1);
        assertThat(count("ticket", owner)).isEqualTo(1);
        var response = get(owner, "/playground");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    }

    @Test void scratchOpenReplaysRevealsAndIssuesEventTickets() throws Exception {
        json(get(owner, "/playground"), 200);
        UUID id = UUID.randomUUID();
        var opened = post(owner, "/playground/scratch-tickets/open", request(id));
        var body = json(opened, 200);
        int prize = body.get("prize").intValue();
        assertThat(ScratchPrizePolicy.PRIZES).contains(prize);
        assertThat(body.get("source").stringValue()).isEqualTo("DAILY");
        assertThat(body.get("balance").longValue()).isEqualTo(100 + prize);
        assertThat(playgroundLedger(owner)).isEqualTo(prize > 0 ? 1 : 0);
        assertThat(post(owner, "/playground/scratch-tickets/open", request(id)).body()).isEqualTo(opened.body());
        assertCode(post(owner, "/playground/acorn-ten/plays", request(id)), 409, "IDEMPOTENCY_KEY_REUSED");
        UUID empty = UUID.randomUUID();
        var none = post(owner, "/playground/scratch-tickets/open", request(empty));
        assertCode(none, 409, "NO_TICKET");
        assertThat(post(owner, "/playground/scratch-tickets/open", request(empty)).body()).isEqualTo(none.body());
        var state = json(get(owner, "/playground"), 200);
        assertThat(state.get("tickets").get("unrevealed").size()).isEqualTo(1);
        String ticket = body.get("ticketId").stringValue();
        UUID other = user();
        assertCode(post(other, "/playground/scratch-tickets/" + ticket + "/reveal", ""), 404, "TICKET_NOT_FOUND");
        assertThat(post(owner, "/playground/scratch-tickets/" + ticket + "/reveal", "").statusCode()).isEqualTo(204);
        assertThat(post(owner, "/playground/scratch-tickets/" + ticket + "/reveal", "").statusCode()).isEqualTo(204);
        assertThat(json(get(owner, "/playground"), 200).get("tickets").get("unrevealed").size()).isZero();
        event(owner, "SAVE", Instant.now());
        event(owner, "VISIT", Instant.now());
        assertThat(json(get(owner, "/playground"), 200).get("tickets").get("available").intValue()).isEqualTo(2);
        event(owner, "SAVE", Instant.now().minus(Duration.ofDays(2)));
        assertThat(json(get(owner, "/playground"), 200).get("tickets").get("available").intValue()).isEqualTo(2);
    }

    @Test void concurrentSameRequestOpensOnceAndBalanceLimitRollsBack() throws Exception {
        json(get(owner, "/playground"), 200);
        UUID id = UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(4);
        try {
            var calls = new ArrayList<Future<HttpResponse<String>>>();
            for (int i = 0; i < 4; i++) calls.add(pool.submit(() -> post(owner, "/playground/scratch-tickets/open", request(id))));
            var bodies = new HashSet<String>();
            for (var call : calls) { var response = call.get(20, TimeUnit.SECONDS); assertThat(response.statusCode()).isEqualTo(200); bodies.add(response.body()); }
            assertThat(bodies).hasSize(1);
        } finally { pool.shutdownNow(); }
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_request WHERE owner_id=:o").param("o", owner).query(Long.class).single()).isEqualTo(1);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_ticket WHERE owner_id=:o AND opened_at IS NOT NULL").param("o", owner).query(Long.class).single()).isEqualTo(1);

        UUID capped = user();
        service(null).state(capped);
        var service = service(null, 999);
        setBalance(capped, AcornPolicy.MAX_BALANCE - 50);
        assertThatThrownBy(() -> service.openScratch(capped, UUID.randomUUID()))
            .isInstanceOfSatisfying(PlaygroundFailure.class, f -> assertThat(f.code()).isEqualTo(PlaygroundFailure.Code.BALANCE_LIMIT));
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_ticket WHERE owner_id=:o AND opened_at IS NULL").param("o", capped).query(Long.class).single()).isEqualTo(1);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_request WHERE owner_id=:o").param("o", capped).query(Long.class).single()).isZero();
        var zero = decode(service(null, 0).openScratch(capped, UUID.randomUUID()));
        assertThat(zero.get("prize").intValue()).isZero();
        assertThat(playgroundLedger(capped)).isZero();
    }

    @Test void acornTenScoresReplayedMovesAndEnforcesLimits() throws Exception {
        json(get(owner, "/playground"), 200);
        var started = json(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        String play = started.get("playId").stringValue();
        assertThat(started.get("generatorVersion").stringValue()).isEqualTo("acorn-ten-gen-v1");
        assertThat(Duration.between(Instant.parse(started.get("startedAt").stringValue()), Instant.parse(started.get("endsAt").stringValue()))).isEqualTo(Duration.ofSeconds(120));
        var busy = post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID()));
        assertCode(busy, 409, "PLAY_IN_PROGRESS");
        assertThat(JSON.readTree(busy.body()).get("activePlay").get("playId").stringValue()).isEqualTo(play);
        shiftPlay(UUID.fromString(play), Duration.ofSeconds(100));
        var moves = greedy(started.get("seed").stringValue(), 120);
        var expected = AcornTenReplay.replay(AcornTenGenerator.seed(started.get("seed").stringValue()), moves, 102_000);
        assertThat(expected.score()).isPositive();
        UUID finishId = UUID.randomUUID();
        String finishBody = finish(finishId, moves);
        var finished = post(owner, "/playground/acorn-ten/plays/" + play + "/finish", finishBody);
        var result = json(finished, 200);
        assertThat(result.get("score").intValue()).isEqualTo(expected.score());
        assertThat(result.get("reward").intValue()).isEqualTo(expected.score() / 15);
        assertThat(result.get("earnedToday").intValue()).isEqualTo(expected.score() / 15);
        assertThat(result.has("cappedFrom")).isFalse();
        assertThat(result.get("dailyBest").intValue()).isEqualTo(expected.score());
        assertThat(post(owner, "/playground/acorn-ten/plays/" + play + "/finish", finishBody).body()).isEqualTo(finished.body());
        var again = post(owner, "/playground/acorn-ten/plays/" + play + "/finish", finish(UUID.randomUUID(), List.of()));
        assertCode(again, 409, "PLAY_ALREADY_FINALIZED");
        assertThat(JSON.readTree(again.body()).get("play").get("score").intValue()).isEqualTo(expected.score());
        for (int i = 0; i < 2; i++) {
            var next = json(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
            json(post(owner, "/playground/acorn-ten/plays/" + next.get("playId").stringValue() + "/finish", finish(UUID.randomUUID(), List.of())), 200);
        }
        assertCode(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 409, "DAILY_PLAY_LIMIT");
        var state = json(get(owner, "/playground"), 200);
        assertThat(state.get("ten").get("playsUsed").intValue()).isEqualTo(3);
        assertThat(state.get("ten").get("bestToday").intValue()).isEqualTo(expected.score());

        UUID late = user();
        json(get(late, "/playground"), 200);
        var expiring = json(post(late, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        shiftPlay(UUID.fromString(expiring.get("playId").stringValue()), Duration.ofMinutes(13));
        assertCode(post(late, "/playground/acorn-ten/plays/" + expiring.get("playId").stringValue() + "/finish", finish(UUID.randomUUID(), List.of())), 409, "PLAY_EXPIRED");
        assertCode(post(late, "/playground/acorn-ten/plays/" + UUID.randomUUID() + "/finish", finish(UUID.randomUUID(), List.of())), 404, "PLAY_NOT_FOUND");
        var truncated = json(post(late, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        var tooLate = json(post(late, "/playground/acorn-ten/plays/" + truncated.get("playId").stringValue() + "/finish",
            finish(UUID.randomUUID(), greedy(truncated.get("seed").stringValue(), 40))), 200);
        assertThat(tooLate.get("truncatedAt").isNull()).isFalse();
    }

    @Test void oddEvenFollowsAdmissionOrderStreakAndChainWindow() {
        Instant now = Instant.now();
        service(now).state(owner);
        var game = service(now, 0, 2, 0, 0);
        var win = decode(game.oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD"));
        assertThat(win.get("outcome").stringValue()).isEqualTo("WIN");
        assertThat(win.get("revealedCount").intValue() % 2).isEqualTo(1);
        assertThat(win.get("chainAmount").intValue()).isEqualTo(10);
        assertThat(win.get("balance").longValue()).isEqualTo(105);
        assertThat(win.get("doubleUpAllowed").booleanValue()).isTrue();
        UUID chain = UUID.fromString(win.get("chainId").stringValue());
        var doubled = decode(game.oddEvenRound(owner, UUID.randomUUID(), chain, null, "EVEN"));
        assertThat(doubled.get("chainAmount").intValue()).isEqualTo(20);
        assertThat(doubled.get("netToday").intValue()).isEqualTo(15);
        assertThat(doubled.get("doubleUpAllowed").booleanValue()).isTrue();
        assertThat(doubled.get("blockedReason").isNull()).isTrue();
        assertThat(decode(game.collect(owner, UUID.randomUUID(), chain)).get("status").stringValue()).isEqualTo("COLLECTED");
        assertThat(balance(owner)).isEqualTo(115);

        var losing = service(now, 99, 0, 99, 0, 99, 0);
        for (int i = 0; i < 3; i++) decode(losing.oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD"));
        var day = admin.sql("SELECT odd_even_net, loss_streak, closed_reason FROM pinpop.playground_day WHERE owner_id=:o").param("o", owner)
            .query((rs, row) -> List.of(rs.getInt(1), rs.getInt(2), rs.getString(3))).single();
        assertThat(day).containsExactly(0, 3, "LOSS_STREAK");
        assertThat(decode(losing.oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD")).get("code").stringValue()).isEqualTo("ODD_EVEN_CLOSED");
        var tomorrow = service(now.plus(Duration.ofDays(1)), 99, 0);
        assertThat(tomorrow.state(owner).oddEvenStatus()).isEqualTo("OPEN");

        UUID limited = user();
        var spender = service(now, 99, 0, 99, 0, 0, 0, 99, 0, 99, 0);
        service(now).state(limited);
        decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 20, "ODD"));
        decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 20, "ODD"));
        decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 5, "ODD"));
        decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 20, "ODD"));
        assertThat(decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 10, "ODD")).get("code").stringValue()).isEqualTo("DAILY_LOSS_LIMIT");
        var last = decode(spender.oddEvenRound(limited, UUID.randomUUID(), null, 5, "ODD"));
        assertThat(last.get("netToday").intValue()).isEqualTo(-60);
        assertThat(last.get("closedReason").stringValue()).isEqualTo("LOSS_LIMIT");
        setBalance(limited, 3);
        UUID poor = user();
        var poorGame = service(now, 0, 0);
        service(now).state(poor);
        setBalance(poor, 3);
        assertThat(decode(poorGame.oddEvenRound(poor, UUID.randomUUID(), null, 5, "ODD")).get("code").stringValue()).isEqualTo("INSUFFICIENT_BALANCE");

        UUID window = user();
        var opener = service(now, 0, 1);
        service(now).state(window);
        UUID expiring = UUID.fromString(decode(opener.oddEvenRound(window, UUID.randomUUID(), null, 5, "EVEN")).get("chainId").stringValue());
        var later = service(now.plus(Duration.ofMinutes(3)), 0, 0);
        var expired = decode(later.oddEvenRound(window, UUID.randomUUID(), expiring, null, "EVEN"));
        assertThat(expired.get("blockedReason").stringValue()).isEqualTo("CHAIN_EXPIRED");
        assertThat(decode(later.collect(window, UUID.randomUUID(), expiring)).get("status").stringValue()).isEqualTo("EXPIRED");
        assertThat(ledgerSum(window)).isEqualTo(5);
    }

    @Test void leagueSettlesOncePromotesAndCelebrates() throws Exception {
        Instant now = Instant.now();
        LocalDate week = PlaygroundRules.week(now);
        var members = new ArrayList<UUID>();
        for (int i = 0; i < 7; i++) {
            UUID member = i == 0 ? owner : user();
            members.add(member);
            service(now).state(member);
        }
        assertThat(admin.sql("SELECT count(DISTINCT group_id) FROM pinpop.playground_league_member").query(Long.class).single()).isEqualTo(1);
        for (int i = 0; i < 6; i++) admin.sql("""
            INSERT INTO pinpop.playground_day(owner_id,kst_date,ten_best,ten_best_at) VALUES (:o,:d,:best,now())
            ON CONFLICT (owner_id,kst_date) DO UPDATE SET ten_best=EXCLUDED.ten_best,ten_best_at=EXCLUDED.ten_best_at
            """).param("o", members.get(i)).param("d", week).param("best", 600 - i * 10).update();
        event(members.get(5), "VISIT", now);
        Instant next = week.plusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant();
        assertThat(service(next.plusSeconds(60)).state(members.get(6)).league().state()).isEqualTo("SETTLING");
        var settle = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var passes = new ArrayList<Future<PlaygroundMaintenanceUseCase.Pass>>();
            for (int i = 0; i < 2; i++) passes.add(pool.submit(() -> { settle.await(); return settlement(next.plus(Duration.ofMinutes(16))).runOnce(); }));
            settle.countDown();
            int groups = 0;
            for (var pass : passes) groups += pass.get(60, TimeUnit.SECONDS).settledGroups();
            assertThat(groups).isEqualTo(1);
        } finally { pool.shutdownNow(); }
        settlement(next.plus(Duration.ofMinutes(16))).runOnce();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_ledger WHERE reason='LEAGUE_REWARD'").query(Long.class).single()).isEqualTo(6);
        var top = admin.sql("SELECT final_rank,outcome,new_tier,reward,credit_status FROM pinpop.playground_league_member WHERE owner_id=:o")
            .param("o", members.get(0)).query((rs, row) -> List.of(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5))).single();
        assertThat(top).containsExactly(1, "PROMOTED", "LEAF", 30, "PAID");
        var zero = admin.sql("SELECT final_points,reward,credit_status FROM pinpop.playground_league_member WHERE owner_id=:o")
            .param("o", members.get(6)).query((rs, row) -> Arrays.asList(rs.getInt(1), rs.getInt(2), rs.getString(3))).single();
        assertThat(zero).containsExactly(0, 0, null);
        assertThat(balance(members.get(0))).isEqualTo(130);
        assertThat(admin.sql("SELECT earned FROM pinpop.playground_earning WHERE owner_id=:o AND period_key='TOTAL'").param("o", members.get(0)).query(Long.class).single()).isEqualTo(30);
        var celebrated = service(next.plusSeconds(3600)).state(members.get(0));
        assertThat(celebrated.league().tier()).isEqualTo("LEAF");
        assertThat(celebrated.league().celebration().outcome()).isEqualTo("PROMOTED");
        service(next.plusSeconds(3600)).acknowledgeCelebration(members.get(0), week);
        assertThat(service(next.plusSeconds(3700)).state(members.get(0)).league().celebration()).isNull();
        assertThatThrownBy(() -> service(next).acknowledgeCelebration(members.get(6), week))
            .isInstanceOfSatisfying(PlaygroundFailure.class, f -> assertThat(f.code()).isEqualTo(PlaygroundFailure.Code.CELEBRATION_NOT_FOUND));
    }

    @Test void rankingsHidePrivateOwnersWithoutMovingOthersAndCacheForAMinute() throws Exception {
        Instant now = Instant.now();
        LocalDate week = PlaygroundRules.week(now);
        UUID hidden = user(), second = user();
        for (UUID member : List.of(owner, hidden, second)) service(now).state(member);
        bestOf(hidden, week, 900, now);
        bestOf(owner, week, 800, now);
        bestOf(second, week, 700, now);
        json(put(hidden, "/playground/settings", "{\"rankingVisible\":false}"), 200);
        var nanos = new AtomicLong();
        var rankings = new PlaygroundRankingService(new JdbcPlaygroundRankingStore(jdbc), at(now), new PlaygroundTransactions(manager, 8), nanos::get);
        var board = rankings.ranking(owner, PlaygroundRankingUseCase.Board.TEN_WEEK);
        assertThat(board.rows().stream().map(PlaygroundModels.RankingRow::rank).toList()).containsExactly(1, 2);
        assertThat(board.rows().get(0).isMe()).isTrue();
        assertThat(board.meRank()).isEqualTo(1);
        var mine = rankings.ranking(hidden, PlaygroundRankingUseCase.Board.TEN_WEEK);
        assertThat(mine.meHidden()).isTrue();
        assertThat(mine.meRank()).isEqualTo(1);
        assertThat(mine.rows()).hasSize(2);
        bestOf(second, week, 950, now);
        assertThat(rankings.ranking(owner, PlaygroundRankingUseCase.Board.TEN_WEEK).rows().get(0).value()).isEqualTo(800);
        nanos.addAndGet(Duration.ofSeconds(61).toNanos());
        assertThat(rankings.ranking(owner, PlaygroundRankingUseCase.Board.TEN_WEEK).rows().get(0).value()).isEqualTo(950);
        var league = json(get(owner, "/playground/rankings?board=LEAGUE"), 200);
        assertThat(league.get("rows").size()).isEqualTo(3);
        var anonymous = new ArrayList<JsonNode>();
        league.get("rows").forEach(row -> { if (row.get("anonymous").booleanValue()) anonymous.add(row); });
        assertThat(anonymous).hasSize(1);
        assertThat(anonymous.get(0).get("displayName").stringValue()).isEqualTo("익명 다람쥐");
        assertThat(anonymous.get(0).get("avatar").isNull()).isTrue();
        // R16: owner, hidden and second have equal points and join in that order; the private member is listed
        // but never moves the visible second member down (rank 2, not 3).
        var ranks = new ArrayList<Integer>();
        league.get("rows").forEach(row -> ranks.add(row.get("rank").intValue()));
        assertThat(ranks).containsExactly(1, 2, 2);
        assertThat(json(get(second, "/playground/rankings?board=LEAGUE"), 200).get("me").get("rank").intValue()).isEqualTo(2);
        assertThat(json(get(second, "/playground"), 200).get("league").get("rank").intValue()).isEqualTo(2);
        assertThat(json(get(owner, "/playground/rankings?board=RICH_TOTAL"), 200).get("periodKey").isNull()).isTrue();
        assertThat(get(owner, "/playground/rankings?board=NOPE").statusCode()).isEqualTo(400);
        assertThat(get(owner, "/playground/rankings").statusCode()).isEqualTo(400);
    }

    @Test void leagueBoardIsAFirstRequestEntryThatJoinsTheCurrentLeague() throws Exception {
        var board = json(get(owner, "/playground/rankings?board=LEAGUE"), 200);
        assertThat(board.get("rows").size()).isEqualTo(1);
        assertThat(board.get("rows").get(0).get("isMe").booleanValue()).isTrue();
        assertThat(board.get("me").get("rank").intValue()).isEqualTo(1);
        assertThat(count("profile", owner)).isEqualTo(1);
        assertThat(count("league_member", owner)).isEqualTo(1);
        json(get(owner, "/playground/rankings?board=LEAGUE"), 200);
        assertThat(count("league_member", owner)).isEqualTo(1);
    }

    @Test void richEarningsCountMyHomeCreditsOnlyForProfiles() throws Exception {
        json(get(owner, "/playground"), 200);
        assertThat(post(owner, "/attendance", request(UUID.randomUUID())).statusCode()).isEqualTo(200);
        assertThat(admin.sql("SELECT earned FROM pinpop.playground_earning WHERE owner_id=:o AND period_key='TOTAL'").param("o", owner).query(Long.class).single()).isEqualTo(5);
        UUID stranger = user();
        assertThat(post(stranger, "/attendance", request(UUID.randomUUID())).statusCode()).isEqualTo(200);
        assertThat(count("earning", stranger)).isZero();
        assertThat(count("profile", stranger)).isZero();
    }

    @Test void strictRequestsAndWithdrawalCascade() throws Exception {
        json(get(owner, "/playground"), 200);
        assertCode(post(owner, "/playground/scratch-tickets/open", "{\"requestId\":\"" + UUID.randomUUID() + "\",\"extra\":1}"), 400, "INVALID_REQUEST");
        assertCode(get(owner, "/playground?x=1"), 400, "INVALID_REQUEST");
        assertCode(post(owner, "/playground/acorn-ten/plays/not-a-uuid/finish", finish(UUID.randomUUID(), List.of())), 400, "INVALID_REQUEST");
        assertCode(post(owner, "/playground/odd-even/rounds", "{\"requestId\":\"" + UUID.randomUUID() + "\",\"stake\":7,\"guess\":\"ODD\"}"), 400, "INVALID_REQUEST");
        assertCode(post(owner, "/playground/odd-even/rounds", "{\"requestId\":\"" + UUID.randomUUID() + "\",\"stake\":5.5,\"guess\":\"ODD\"}"), 400, "INVALID_REQUEST");
        assertCode(post(owner, "/playground/acorn-ten/plays/" + UUID.randomUUID() + "/finish",
            "{\"requestId\":\"" + UUID.randomUUID() + "\",\"moves\":[" + "[0,0,0,0,0,0],".repeat(3000) + "[0,0,0,0,0,0]]}"), 413, "REQUEST_TOO_LARGE");
        assertCode(post(owner, "/playground/league/celebrations/2026-11-17/ack", ""), 400, "INVALID_REQUEST");
        assertThat(send(base, owner, "DELETE", "/playground", new byte[0], Map.of()).statusCode()).isEqualTo(403);
        json(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:o").param("o", owner).update();
        for (String table : List.of("profile", "day", "ticket", "ten_play", "league_member", "request", "earning", "ledger"))
            assertThat(count(table, owner)).as(table).isZero();
    }

    @Test void concurrentJoinsNeverExceedThirtySeats() throws Exception {
        Instant now = Instant.now();
        var owners = new ArrayList<UUID>();
        for (int i = 0; i < 40; i++) owners.add(user());
        var pool = Executors.newFixedThreadPool(8);
        try {
            var joins = new ArrayList<Future<?>>();
            for (UUID member : owners) joins.add(pool.submit(() -> service(now).state(member)));
            for (var join : joins) join.get(120, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        var sizes = admin.sql("SELECT g.member_count, (SELECT count(*) FROM pinpop.playground_league_member m WHERE m.group_id=g.id) FROM pinpop.playground_league_group g")
            .query((rs, row) -> List.of(rs.getInt(1), rs.getInt(2))).list();
        assertThat(sizes).allSatisfy(size -> { assertThat(size.get(0)).isLessThanOrEqualTo(30); assertThat(size.get(0)).isEqualTo(size.get(1)); });
        assertThat(sizes.stream().mapToInt(size -> size.get(1)).sum()).isEqualTo(40);
    }

    @Test void workerFinalizesOverduePlaysAndPurgesOldMoveLogs() throws Exception {
        json(get(owner, "/playground"), 200);
        var overdue = json(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        UUID play = UUID.fromString(overdue.get("playId").stringValue());
        Instant later = Instant.parse(overdue.get("finishDeadline").stringValue()).plusSeconds(1);
        var pass = settlement(later).runOnce();
        assertThat(pass.expiredPlays()).isEqualTo(1);
        assertThat(admin.sql("SELECT status||':'||score FROM pinpop.playground_ten_play WHERE id=:id").param("id", play).query(String.class).single()).isEqualTo("EXPIRED:0");
        var kept = json(post(owner, "/playground/acorn-ten/plays", request(UUID.randomUUID())), 200);
        json(post(owner, "/playground/acorn-ten/plays/" + kept.get("playId").stringValue() + "/finish", finish(UUID.randomUUID(), List.of())), 200);
        assertThat(settlement(Instant.now().plus(Duration.ofDays(29))).runOnce().purgedMoveLogs()).isZero();
        assertThat(settlement(Instant.now().plus(Duration.ofDays(31))).runOnce().purgedMoveLogs()).isEqualTo(1);
        assertThat(admin.sql("SELECT move_log IS NULL AND move_log_purged_at IS NOT NULL AND score IS NOT NULL FROM pinpop.playground_ten_play WHERE id=:id")
            .param("id", UUID.fromString(kept.get("playId").stringValue())).query(Boolean.class).single()).isTrue();
    }

    @Test void boardAndMaintenanceQueriesCanUseTheirIndexes() {
        LocalDate week = PlaygroundRules.week(Instant.now());
        var plans = new LinkedHashMap<String, String>();
        plans.put("playground_ten_best_board_idx", "SELECT owner_id FROM pinpop.playground_ten_best WHERE week_start='" + week + "' ORDER BY best DESC, achieved_at LIMIT 50");
        plans.put("playground_earning_board_idx", "SELECT owner_id FROM pinpop.playground_earning WHERE period_key='TOTAL' ORDER BY earned DESC, updated_at LIMIT 50");
        plans.put("playground_profile_ten_best_idx", "SELECT owner_id FROM pinpop.playground_profile ORDER BY ten_best_all_time DESC, ten_best_all_time_at LIMIT 50");
        plans.put("playground_ten_play_deadline_idx", "SELECT id FROM pinpop.playground_ten_play WHERE status='STARTED' AND finish_deadline < now() ORDER BY finish_deadline LIMIT 500");
        plans.put("playground_ten_play_move_log_idx", "SELECT id FROM pinpop.playground_ten_play WHERE move_log IS NOT NULL AND started_at < now() ORDER BY started_at LIMIT 500");
        plans.put("playground_league_member_uncredited_idx", "SELECT owner_id FROM pinpop.playground_league_member WHERE credited_at IS NULL AND reward > 0 AND group_id='00000000-0000-4000-8000-000000000000'");
        plans.put("playground_league_group_open_idx", "SELECT id FROM pinpop.playground_league_group WHERE week_start='" + week + "' AND tier='SPROUT' AND settled_at IS NULL");
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        plans.forEach((index, sql) -> {
            String plan = tx.execute(status -> {
                jdbc.sql("SET LOCAL enable_seqscan = off").update();
                return String.join("\n", jdbc.sql("EXPLAIN " + sql).query(String.class).list());
            });
            assertThat(plan).as(sql).contains(index);
        });
    }

    @Test void closedGateMyHomeCreditsNeverTouchPlaygroundTables() throws Exception {
        json(get(owner, "/playground"), 200);
        var closed = new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); },
            terminal -> com.pinpop.myhome.api.MyHomeWire.monetary(com.pinpop.myhome.application.service.MyHomeMapping.monetary(terminal)), () -> false);
        var economy = new com.pinpop.myhome.application.service.MyHomeEconomyService(closed, new PlaygroundTransactions(manager, 8));
        assertThat(economy.attend(new MyHomeCommands.Attendance(owner, UUID.randomUUID(), MyHomeModels.CatalogContract.MY_HOME_V3)).representation()).isNotEmpty();
        assertThat(count("earning", owner)).isZero();
        assertThat(balance(owner)).isEqualTo(105);
    }

    @Test void leagueCreditStatusesStayTerminalAndNeverPayAfterwards() throws Exception {
        Instant now = Instant.now();
        LocalDate week = PlaygroundRules.week(now);
        UUID capped = user(), suspended = user();
        for (UUID member : List.of(owner, capped, suspended)) service(now).state(member);
        for (UUID member : List.of(owner, capped, suspended)) admin.sql("""
            INSERT INTO pinpop.playground_day(owner_id,kst_date,ten_best,ten_best_at) VALUES (:o,:d,100,now())
            """).param("o", member).param("d", week).update();
        setBalance(capped, AcornPolicy.MAX_BALANCE - 5);
        admin.sql("UPDATE pinpop.auth_users SET status='SUSPENDED' WHERE id=:o").param("o", suspended).update();
        Instant settle = week.plusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant().plus(Duration.ofMinutes(16));
        settlement(settle).runOnce();
        assertThat(creditStatus(owner, week)).isEqualTo("PAID");
        assertThat(creditStatus(capped, week)).isEqualTo("BALANCE_LIMIT");
        assertThat(creditStatus(suspended, week)).isEqualTo("INACTIVE");
        // A later pass (for example a replica holding a stale candidate list) never pays a terminal member.
        setBalance(capped, 0);
        admin.sql("UPDATE pinpop.auth_users SET status='ACTIVE' WHERE id=:o").param("o", suspended).update();
        settlement(settle.plusSeconds(120)).runOnce();
        assertThat(creditStatus(capped, week)).isEqualTo("BALANCE_LIMIT");
        assertThat(creditStatus(suspended, week)).isEqualTo("INACTIVE");
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_ledger WHERE reason='LEAGUE_REWARD'").query(Long.class).single()).isEqualTo(1);
        assertThat(balance(capped)).isZero();
    }

    @Test void leagueCreditSyncsPendingActivityRewardsFirst() throws Exception {
        Instant now = Instant.now();
        LocalDate week = PlaygroundRules.week(now);
        UUID other = user();
        for (UUID member : List.of(owner, other)) service(now).state(member);
        for (UUID member : List.of(owner, other)) admin.sql("""
            INSERT INTO pinpop.playground_day(owner_id,kst_date,ten_best,ten_best_at) VALUES (:o,:d,100,now())
            """).param("o", member).param("d", week).update();
        // A pending SAVE (+5) fits the wallet, the league reward (+10) only before it: R29 credits SAVE first.
        setBalance(owner, AcornPolicy.MAX_BALANCE - 10);
        event(owner, "SAVE", now);
        settlement(week.plusWeeks(1).atStartOfDay(ActivityPolicy.ZONE).toInstant().plus(Duration.ofMinutes(16))).runOnce();
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 5);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_activity WHERE owner_id=:o AND processed_at IS NOT NULL").param("o", owner)
            .query(Long.class).single()).isEqualTo(1);
        assertThat(creditStatus(owner, week)).isEqualTo("BALANCE_LIMIT");
        assertThat(creditStatus(other, week)).isEqualTo("PAID");
    }

    @Test void tenRewardBelongsToTheStartDayAndBalanceLimitKeepsTheScore() {
        LocalDate yesterday = PlaygroundRules.day(Instant.now()).minusDays(1);
        Instant lateNight = yesterday.atTime(23, 59).atZone(ActivityPolicy.ZONE).toInstant();
        service(lateNight).state(owner);
        var started = decode(service(lateNight).startTen(owner, UUID.randomUUID()));
        String seed = started.get("seed").stringValue();
        var moves = greedy(seed, 60).stream().map(m -> new PlaygroundUseCase.Move(m.board(), m.c0(), m.r0(), m.c1(), m.r1(), m.t())).toList();
        var expected = AcornTenReplay.replay(AcornTenGenerator.seed(seed), greedy(seed, 60), 92_000);
        var finished = decode(service(lateNight.plusSeconds(90)).finishTen(owner, UUID.randomUUID(), UUID.fromString(started.get("playId").stringValue()), moves));
        assertThat(finished.get("score").intValue()).isEqualTo(expected.score()).isPositive();
        assertThat(finished.get("reward").intValue()).isEqualTo(expected.score() / 15);
        var startDay = admin.sql("SELECT ten_reward, ten_best FROM pinpop.playground_day WHERE owner_id=:o AND kst_date=:d")
            .param("o", owner).param("d", yesterday).query((rs, row) -> List.of(rs.getInt(1), rs.getInt(2))).single();
        assertThat(startDay).containsExactly(finished.get("reward").intValue(), expected.score());
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_day WHERE owner_id=:o AND kst_date=:d").param("o", owner)
            .param("d", yesterday.plusDays(1)).query(Long.class).single()).isZero();

        Instant today = Instant.now();
        var second = decode(service(today).startTen(owner, UUID.randomUUID()));
        setBalance(owner, AcornPolicy.MAX_BALANCE - 1);
        shiftPlay(UUID.fromString(second.get("playId").stringValue()), Duration.ofSeconds(100));
        var blocked = decode(service(today).finishTen(owner, UUID.randomUUID(), UUID.fromString(second.get("playId").stringValue()),
            greedy(second.get("seed").stringValue(), 60).stream().map(m -> new PlaygroundUseCase.Move(m.board(), m.c0(), m.r0(), m.c1(), m.r1(), m.t())).toList()));
        assertThat(blocked.get("score").intValue()).isPositive();
        assertThat(blocked.get("reward").intValue()).isZero();
        assertThat(blocked.get("rewardBlocked").stringValue()).isEqualTo("BALANCE_LIMIT");
        assertThat(blocked.has("cappedFrom")).isFalse();
        assertThat(blocked.get("dailyBest").intValue()).isEqualTo(blocked.get("score").intValue());
        assertThat(balance(owner)).isEqualTo(AcornPolicy.MAX_BALANCE - 1);
    }

    @Test void threeDoubleUpsWhileNegativeAndRoundsAttributeToTheirOwnDay() {
        Instant now = Instant.now();
        service(now).state(owner);
        // Lose 20, lose 20, win 5, lose 20: net -55 with balance 50 after the win's stake comes back.
        var setup = service(now, 99, 0, 99, 0, 0, 0, 99, 0);
        decode(setup.oddEvenRound(owner, UUID.randomUUID(), null, 20, "ODD"));
        decode(setup.oddEvenRound(owner, UUID.randomUUID(), null, 20, "ODD"));
        decode(setup.oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD"));
        decode(setup.oddEvenRound(owner, UUID.randomUUID(), null, 20, "ODD"));
        var winning = service(now, 0, 0, 0, 0, 0, 0, 0, 0);
        var round = decode(winning.oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD"));
        UUID chain = UUID.fromString(round.get("chainId").stringValue());
        for (int doubleUp = 1; doubleUp <= 3; doubleUp++) {
            assertThat(round.get("doubleUpAllowed").booleanValue()).as("double-up %d", doubleUp).isTrue();
            round = decode(winning.oddEvenRound(owner, UUID.randomUUID(), chain, null, "ODD"));
            assertThat(round.get("round").intValue()).isEqualTo(doubleUp + 1);
        }
        assertThat(round.get("chainAmount").intValue()).isEqualTo(80);
        assertThat(round.get("netToday").intValue()).isEqualTo(20);
        assertThat(round.get("doubleUpAllowed").booleanValue()).isFalse();
        assertThat(round.get("blockedReason").stringValue()).isEqualTo("DOUBLE_UP_LIMIT");
        var limited = decode(winning.oddEvenRound(owner, UUID.randomUUID(), chain, null, "ODD"));
        assertThat(limited.get("code").stringValue()).isEqualTo("DOUBLE_UP_UNAVAILABLE");
        assertThat(limited.get("blockedReason").stringValue()).isEqualTo("DOUBLE_UP_LIMIT");
        assertThat(balance(owner)).isEqualTo(120);
        assertThat(ledgerSum(owner)).isEqualTo(20);
        // No profit cap: a new 20 stake on top of +20 net is admitted and the day may end above the old 30.
        var profit = decode(service(now, 0, 0).oddEvenRound(owner, UUID.randomUUID(), null, 20, "ODD"));
        assertThat(profit.get("outcome").stringValue()).isEqualTo("WIN");
        assertThat(profit.get("netToday").intValue()).isEqualTo(40);
        assertThat(profit.get("doubleUpAllowed").booleanValue()).isTrue();
        assertThat(service(now).state(owner).earnedToday()).isEqualTo(40);

        UUID midnight = user();
        LocalDate yesterday = PlaygroundRules.day(now).minusDays(1);
        Instant lateNight = yesterday.atTime(23, 59).atZone(ActivityPolicy.ZONE).toInstant();
        service(lateNight).state(midnight);
        var first = decode(service(lateNight, 0, 0).oddEvenRound(midnight, UUID.randomUUID(), null, 5, "EVEN"));
        var next = decode(service(lateNight.plusSeconds(90), 0, 0).oddEvenRound(midnight, UUID.randomUUID(),
            UUID.fromString(first.get("chainId").stringValue()), null, "EVEN"));
        assertThat(next.get("netToday").intValue()).isEqualTo(10);
        var nets = admin.sql("SELECT kst_date, odd_even_net FROM pinpop.playground_day WHERE owner_id=:o ORDER BY kst_date").param("o", midnight)
            .query((rs, row) -> rs.getObject(1, LocalDate.class) + "=" + rs.getInt(2)).list();
        assertThat(nets).containsExactly(yesterday + "=5", yesterday.plusDays(1) + "=10");
    }

    @Test void concurrentDifferentRequestsSerializeOnTheOwnerAndBalanceStaysConsistent() throws Exception {
        json(get(owner, "/playground"), 200);
        var pool = Executors.newFixedThreadPool(6);
        int accepted = 0;
        try {
            var calls = new ArrayList<Future<HttpResponse<String>>>();
            for (int i = 0; i < 6; i++) calls.add(pool.submit(() -> post(owner, "/playground/odd-even/rounds",
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"stake\":5,\"guess\":\"ODD\"}")));
            for (var call : calls) {
                var response = call.get(30, TimeUnit.SECONDS);
                assertThat(response.statusCode()).as(response.body()).isIn(200, 409);
                if (response.statusCode() == 200) accepted++;
            }
        } finally { pool.shutdownNow(); }
        assertThat(playgroundLedger(owner)).isEqualTo(accepted);
        assertThat(balance(owner)).isEqualTo(100 + ledgerSum(owner));
        assertThat(admin.sql("SELECT odd_even_net FROM pinpop.playground_day WHERE owner_id=:o").param("o", owner).query(Long.class).single())
            .isEqualTo(ledgerSum(owner));
    }

    @Test void admissionUsesTheBalanceAfterTheJournalPrefixSync() throws Exception {
        service(Instant.now()).state(owner);
        setBalance(owner, 3);
        event(owner, "VISIT", Instant.now());
        var round = decode(service(Instant.now(), 99, 0).oddEvenRound(owner, UUID.randomUUID(), null, 5, "ODD"));
        assertThat(round.get("outcome").stringValue()).isEqualTo("LOSE");
        assertThat(balance(owner)).isEqualTo(3 + 20 - 5);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.myhome_activity WHERE owner_id=:o AND processed_at IS NOT NULL").param("o", owner)
            .query(Long.class).single()).isEqualTo(1);
    }

    @Test void richEarningsStartAtTheProfileAndBucketByInsertWeek() throws Exception {
        event(owner, "SAVE", Instant.now());
        assertThat(get(owner, "").statusCode()).isEqualTo(200);
        assertThat(count("earning", owner)).isZero();
        json(get(owner, "/playground"), 200);
        event(owner, "VISIT", Instant.now());
        assertThat(get(owner, "").statusCode()).isEqualTo(200);
        String week = PlaygroundRules.week(Instant.now()).toString();
        var rows = admin.sql("SELECT period_key, earned FROM pinpop.playground_earning WHERE owner_id=:o ORDER BY period_key").param("o", owner)
            .query((rs, row) -> rs.getString(1) + "=" + rs.getLong(2)).list();
        assertThat(rows).containsExactlyInAnyOrder(week + "=20", "TOTAL=20");
    }

    @Test void boardsReturnAtMostFiftyRowsAndRankTheCallerBeyondThem() {
        Instant now = Instant.now();
        LocalDate week = PlaygroundRules.week(now);
        var everyone = new ArrayList<UUID>();
        for (int i = 0; i < 55; i++) {
            UUID member = i == 0 ? owner : user();
            everyone.add(member);
            admin.sql("INSERT INTO pinpop.myhome_account(owner_id,body_id,theme_id) VALUES (:o,'body.acorn','theme.cozy')").param("o", member).update();
            admin.sql("INSERT INTO pinpop.playground_profile(owner_id,display_name) VALUES (:o,:n)").param("o", member).param("n", "순위 다람쥐 #" + (1000 + i)).update();
            bestOf(member, week, 1000 - i, now);
        }
        var rankings = new PlaygroundRankingService(new JdbcPlaygroundRankingStore(jdbc), at(now), new PlaygroundTransactions(manager, 8), System::nanoTime);
        var last = rankings.ranking(everyone.get(54), PlaygroundRankingUseCase.Board.TEN_WEEK);
        assertThat(last.rows()).hasSize(50);
        assertThat(last.rows().stream().noneMatch(PlaygroundModels.RankingRow::isMe)).isTrue();
        assertThat(last.meRank()).isEqualTo(55);
        assertThat(last.meValue()).isEqualTo(946);
    }

    // --- service-level ports: fixed clock and scripted randomness on the real runtime role ---

    static PlaygroundService service(Instant now, int... draws) {
        var random = new PlaygroundRandom() {
            int next;
            // Scripted draws first; afterwards unique pseudonyms and seat picks stay random.
            @Override public int nextInt(int bound) { return next < draws.length ? Math.floorMod(draws[next++], bound) : ThreadLocalRandom.current().nextInt(bound); }
            @Override public byte[] seed() { return new byte[16]; }
        };
        var store = now == null ? new JdbcPlaygroundStore(jdbc) : at(now);
        return new PlaygroundService(home(), store, random, new PlaygroundTransactions(manager, 8), PlaygroundWire::terminal);
    }

    static LeagueSettlementService settlement(Instant now) { return new LeagueSettlementService(home(), at(now), new PlaygroundTransactions(manager, 15)); }

    static JdbcMyHomeStore home() {
        return new JdbcMyHomeStore(jdbc, ignored -> { throw new IllegalStateException(); }, ignored -> { throw new IllegalStateException(); }, () -> true);
    }

    static PlaygroundStore at(Instant now) {
        var real = new JdbcPlaygroundStore(jdbc);
        return (PlaygroundStore) Proxy.newProxyInstance(PlaygroundStore.class.getClassLoader(), new Class<?>[]{PlaygroundStore.class}, (proxy, method, args) -> {
            if (method.getName().equals("now")) return now;
            try { return method.invoke(real, args); } catch (InvocationTargetException failure) { throw failure.getCause(); }
        });
    }

    static JsonNode decode(PlaygroundModels.Reply reply) {
        var buffer = ByteBuffer.wrap(reply.representation());
        buffer.getInt();
        byte[] body = new byte[buffer.remaining()];
        buffer.get(body);
        return JSON.readTree(body);
    }

    // --- fixtures ---

    static List<AcornTenReplay.Move> greedy(String seed, int count) {
        var moves = new ArrayList<AcornTenReplay.Move>();
        long board = 0;
        int[] cells = AcornTenGenerator.generate(AcornTenGenerator.seed(seed), 0).cells();
        outer:
        for (int index = 0; index < count; index++) {
            for (int r0 = 0; r0 < 9; r0++) for (int c0 = 0; c0 < 6; c0++) for (int r1 = r0; r1 < 9; r1++) for (int c1 = c0; c1 < 6; c1++) {
                int sum = 0, acorns = 0;
                for (int r = r0; r <= r1; r++) for (int c = c0; c <= c1; c++) { sum += cells[r * 6 + c]; if (cells[r * 6 + c] > 0) acorns++; }
                if (acorns == 0 || sum != 10) continue;
                moves.add(new AcornTenReplay.Move(board, c0, r0, c1, r1, index * 150));
                for (int r = r0; r <= r1; r++) for (int c = c0; c <= c1; c++) cells[r * 6 + c] = 0;
                boolean empty = Arrays.stream(cells).allMatch(v -> v == 0);
                if (empty || !AcornTenGenerator.hasValidRectangle(cells)) cells = AcornTenGenerator.generate(AcornTenGenerator.seed(seed), ++board).cells();
                continue outer;
            }
            break;
        }
        return moves;
    }

    static String finish(UUID id, List<AcornTenReplay.Move> moves) {
        var parts = moves.stream().map(m -> "[" + m.board() + "," + m.c0() + "," + m.r0() + "," + m.c1() + "," + m.r1() + "," + m.t() + "]").toList();
        return "{\"requestId\":\"" + id + "\",\"moves\":[" + String.join(",", parts) + "]}";
    }

    static void shiftPlay(UUID play, Duration back) {
        admin.sql("""
            UPDATE pinpop.playground_ten_play SET started_at=started_at-make_interval(secs=>:back), ends_at=ends_at-make_interval(secs=>:back),
              finish_deadline=finish_deadline-make_interval(secs=>:back) WHERE id=:id
            """).param("back", (double) back.toSeconds()).param("id", play).update();
    }

    static void bestOf(UUID owner, LocalDate week, int best, Instant at) {
        admin.sql("""
            INSERT INTO pinpop.playground_ten_best(owner_id,week_start,best,achieved_at) VALUES (:o,:w,:b,:at)
            ON CONFLICT (owner_id,week_start) DO UPDATE SET best=EXCLUDED.best
            """).param("o", owner).param("w", week).param("b", best).param("at", java.sql.Timestamp.from(at)).update();
    }

    static void event(UUID owner, String kind, Instant at) {
        UUID provider = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,source_card_id,provider_place_id,occurred_at,economy_version) VALUES (:id,:owner,:kind,:identity,:card,:provider,:at,'acorn-v1')")
            .param("id", UUID.randomUUID()).param("owner", owner).param("kind", kind).param("identity", "KAKAO:" + provider).param("card", UUID.randomUUID())
            .param("provider", provider).param("at", java.sql.Timestamp.from(at)).update();
    }

    static String request(UUID id) { return "{\"requestId\":\"" + id + "\"}"; }
    static long count(String table, UUID owner) { return admin.sql("SELECT count(*) FROM pinpop.playground_" + table + " WHERE owner_id=:o").param("o", owner).query(Long.class).single(); }
    static long playgroundLedger(UUID owner) { return count("ledger", owner); }
    static String creditStatus(UUID owner, LocalDate week) {
        return admin.sql("SELECT credit_status FROM pinpop.playground_league_member WHERE owner_id=:o AND week_start=:w")
            .param("o", owner).param("w", week).query(String.class).single();
    }
    static long ledgerSum(UUID owner) { return admin.sql("SELECT coalesce(sum(delta),0) FROM pinpop.playground_ledger WHERE owner_id=:o").param("o", owner).query(Long.class).single(); }
    static long balance(UUID owner) { return admin.sql("SELECT balance FROM pinpop.myhome_wallet WHERE owner_id=:o").param("o", owner).query(Long.class).single(); }
    static void setBalance(UUID owner, long value) { admin.sql("UPDATE pinpop.myhome_wallet SET balance=:b WHERE owner_id=:o").param("b", value).param("o", owner).update(); }
    static UUID user() {
        UUID id = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES (:id,'ACTIVE',now(),now())").param("id", id).update();
        return id;
    }
    static JsonNode json(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return JSON.readTree(response.body());
    }
    static void assertCode(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).get("code").stringValue()).isEqualTo(code);
    }
    static HttpResponse<String> get(UUID owner, String path) throws Exception { return send(base, owner, "GET", path, new byte[0], Map.of()); }
    static HttpResponse<String> post(UUID owner, String path, String body) throws Exception {
        return send(base, owner, "POST", path, body.getBytes(StandardCharsets.UTF_8), body.isEmpty() ? Map.of("Content-Type", "") : Map.of());
    }
    static HttpResponse<String> put(UUID owner, String path, String body) throws Exception { return send(base, owner, "PUT", path, body.getBytes(StandardCharsets.UTF_8), Map.of()); }
    static HttpResponse<String> send(String root, UUID owner, String method, String path, byte[] body, Map<String, String> extra) throws Exception {
        var headers = new HashMap<String, String>();
        headers.put("Authorization", "Bearer " + owner);
        headers.put("Content-Type", "application/json");
        headers.putAll(extra);
        var request = HttpRequest.newBuilder(URI.create(root + path)).timeout(Duration.ofSeconds(15)).method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach((key, value) -> { if (!value.isEmpty()) request.header(key, value); });
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
    static String url() { return "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop"; }
    static void migrate(int target) {
        try (var flyway = new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:" + postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=" + postgres.getUsername(),
                "-password=" + postgres.getPassword(), "-outOfOrder=false", "-cleanDisabled=true", "-target=" + target, "migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(120)))) {
            flyway.start();
        }
    }
    static void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
        var provisioned = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provisioned.getExitCode()).withFailMessage(provisioned.getStderr()).isZero();
    }
    static ConfigurableApplicationContext startApi(Map<String, String> values) {
        return new SpringApplicationBuilder(PinpopBackendApplication.class, MyHomeStorageIntegrationTest.Stubs.class).web(WebApplicationType.SERVLET)
            .profiles("api", "test").run(values.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }
    static Map<String, String> properties() {
        var values = new LinkedHashMap<String, String>();
        values.put("server.port", "0"); values.put("pinpop.auth.enabled", "true"); values.put("pinpop.auth.serving-enabled", "true");
        values.put("PINPOP_NATIVE_AUTH_ENABLED", "true"); values.put("pinpop.myhome.enabled", "true"); values.put("pinpop.myhome.playground.enabled", "true");
        values.put("pinpop.auth.db.jdbc-url", url()); values.put("pinpop.auth.db.username", "pinpop_auth_runtime"); values.put("pinpop.auth.db.password", PASSWORD);
        values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080"); values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1"); values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
        int marker = 1;
        for (String name : List.of("CREDENTIAL_DIGEST", "BINDING_HMAC", "LOGIN_ATTEMPT", "PII", "RETRY_ENVELOPE")) {
            byte[] material = new byte[32];
            Arrays.fill(material, (byte) marker++);
            values.put("PINPOP_AUTH_" + name + "_KEYS", "fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(material));
            values.put("PINPOP_AUTH_" + name + "_ACTIVE_KID", "fixture");
        }
        values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        return values;
    }
}
