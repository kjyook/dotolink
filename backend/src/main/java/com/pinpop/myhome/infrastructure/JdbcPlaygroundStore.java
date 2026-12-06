package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.application.port.out.PlaygroundStore;
import com.pinpop.myhome.domain.LeaguePolicy;
import com.pinpop.myhome.domain.ScratchPrizePolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain JDBC adapter for playground_* tables; transactions and locks belong to the caller. */
public final class JdbcPlaygroundStore implements PlaygroundStore {
    private static final int NAME_ATTEMPTS = 12;
    private final JdbcClient jdbc;

    public JdbcPlaygroundStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query((rs, row) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override public Instant policyStartedAt() {
        return jdbc.sql("SELECT policy_started_at FROM pinpop.playground_release WHERE singleton AND rules_version='playground-v2'")
            .query((rs, row) -> rs.getTimestamp(1).toInstant()).optional().orElseThrow(MyHomeStore.Unavailable::new);
    }

    @Override public Profile profile(UUID owner, Supplier<String> names) {
        for (int attempt = 0; attempt < NAME_ATTEMPTS; attempt++) {
            var existing = readProfile(owner);
            if (existing.isPresent()) return existing.get();
            jdbc.sql("INSERT INTO pinpop.playground_profile(owner_id,display_name) VALUES (:owner,:name) ON CONFLICT DO NOTHING")
                .param("owner", owner).param("name", names.get()).update();
        }
        return readProfile(owner).orElseThrow(MyHomeStore.Unavailable::new);
    }

    private Optional<Profile> readProfile(UUID owner) {
        return jdbc.sql("SELECT display_name,ranking_visible,tier,created_at FROM pinpop.playground_profile WHERE owner_id=:owner")
            .param("owner", owner).query((rs, row) -> new Profile(rs.getString(1), rs.getBoolean(2), LeaguePolicy.Tier.valueOf(rs.getString(3)),
                rs.getTimestamp(4).toInstant())).optional();
    }

    @Override public Day day(UUID owner, LocalDate date) {
        return jdbc.sql("""
            SELECT ten_plays,ten_reward,ten_best,ten_best_at,odd_even_net,loss_streak,closed_reason
            FROM pinpop.playground_day WHERE owner_id=:owner AND kst_date=:day
            """).param("owner", owner).param("day", date).query((rs, row) -> new Day(rs.getInt(1), rs.getInt(2),
                (Integer) rs.getObject(3), instant(rs, 4), rs.getInt(5), rs.getInt(6), rs.getString(7))).optional().orElse(Day.EMPTY);
    }

    @Override public void saveDay(UUID owner, LocalDate date, Day day) {
        jdbc.sql("""
            INSERT INTO pinpop.playground_day(owner_id,kst_date,ten_plays,ten_reward,ten_best,ten_best_at,odd_even_net,loss_streak,closed_reason)
            VALUES (:owner,:day,:plays,:reward,:best,:bestAt,:net,:streak,:closed)
            ON CONFLICT (owner_id,kst_date) DO UPDATE SET ten_plays=EXCLUDED.ten_plays,ten_reward=EXCLUDED.ten_reward,
              ten_best=EXCLUDED.ten_best,ten_best_at=EXCLUDED.ten_best_at,odd_even_net=EXCLUDED.odd_even_net,
              loss_streak=EXCLUDED.loss_streak,closed_reason=EXCLUDED.closed_reason
            """).param("owner", owner).param("day", date).param("plays", day.tenPlays()).param("reward", day.tenReward())
            .param("best", day.tenBest(), Types.INTEGER).param("bestAt", timestamp(day.tenBestAt()), Types.TIMESTAMP)
            .param("net", day.net()).param("streak", day.lossStreak()).param("closed", day.closedReason(), Types.VARCHAR).update();
    }

    @Override public void issueTickets(UUID owner, LocalDate date) {
        // DAILY always; SAVE/VISIT only for an eligible journal event on that KST day after the policy start.
        jdbc.sql("""
            INSERT INTO pinpop.playground_ticket(id,owner_id,kst_date,source)
            SELECT gen_random_uuid(),:owner,:day,s.source FROM (VALUES ('DAILY'),('SAVE'),('VISIT')) AS s(source)
            CROSS JOIN pinpop.playground_release r
            WHERE r.singleton AND (s.source='DAILY' OR EXISTS (
                SELECT 1 FROM pinpop.myhome_activity a WHERE a.owner_id=:owner AND a.kind=s.source
                  AND a.occurred_at >= r.policy_started_at
                  AND a.occurred_at >= (CAST(:day AS date)::timestamp AT TIME ZONE 'Asia/Seoul')
                  AND a.occurred_at < ((CAST(:day AS date) + 1)::timestamp AT TIME ZONE 'Asia/Seoul')))
            ON CONFLICT (owner_id,kst_date,source) DO NOTHING
            """).param("owner", owner).param("day", date).update();
    }

    @Override public List<Ticket> tickets(UUID owner, LocalDate date) {
        return jdbc.sql("""
            SELECT id,source,prize,opened_at,revealed_at FROM pinpop.playground_ticket WHERE owner_id=:owner AND kst_date=:day
            ORDER BY created_at, CASE source WHEN 'DAILY' THEN 0 WHEN 'SAVE' THEN 1 ELSE 2 END
            """).param("owner", owner).param("day", date).query((rs, row) -> new Ticket(rs.getObject(1, UUID.class),
                ScratchPrizePolicy.Source.valueOf(rs.getString(2)), (Integer) rs.getObject(3), instant(rs, 4), instant(rs, 5))).list();
    }

    @Override public void openTicket(UUID owner, UUID ticket, int prize, Instant now) {
        if (jdbc.sql("UPDATE pinpop.playground_ticket SET prize=:prize,opened_at=:now WHERE owner_id=:owner AND id=:id AND opened_at IS NULL")
                .param("prize", prize).param("now", timestamp(now)).param("owner", owner).param("id", ticket).update() != 1)
            throw new MyHomeStore.Unavailable();
    }

    @Override public boolean revealTicket(UUID owner, UUID ticket, Instant now) {
        jdbc.sql("UPDATE pinpop.playground_ticket SET revealed_at=:now WHERE owner_id=:owner AND id=:id AND opened_at IS NOT NULL AND revealed_at IS NULL")
            .param("now", timestamp(now)).param("owner", owner).param("id", ticket).update();
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.playground_ticket WHERE owner_id=:owner AND id=:id AND opened_at IS NOT NULL)")
            .param("owner", owner).param("id", ticket).query(Boolean.class).single();
    }

    private static final String PLAY_COLUMNS = "id,kst_date,week_start,seed,started_at,ends_at,finish_deadline,status,finish_request_id,score,reward";

    private static Play play(ResultSet rs, int row) throws SQLException {
        return new Play(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class), rs.getBytes(4),
            instant(rs, 5), instant(rs, 6), instant(rs, 7), rs.getString(8), rs.getObject(9, UUID.class), (Integer) rs.getObject(10),
            rs.getObject(11) == null ? null : rs.getInt(11));
    }

    @Override public Optional<Play> activePlay(UUID owner) {
        return jdbc.sql("SELECT " + PLAY_COLUMNS + " FROM pinpop.playground_ten_play WHERE owner_id=:owner AND status='STARTED'")
            .param("owner", owner).query(JdbcPlaygroundStore::play).optional();
    }

    @Override public Optional<Play> play(UUID owner, UUID id) {
        return jdbc.sql("SELECT " + PLAY_COLUMNS + " FROM pinpop.playground_ten_play WHERE owner_id=:owner AND id=:id")
            .param("owner", owner).param("id", id).query(JdbcPlaygroundStore::play).optional();
    }

    @Override public Optional<Play> lockPlay(UUID owner, UUID id) {
        return jdbc.sql("SELECT " + PLAY_COLUMNS + " FROM pinpop.playground_ten_play WHERE owner_id=:owner AND id=:id FOR UPDATE")
            .param("owner", owner).param("id", id).query(JdbcPlaygroundStore::play).optional();
    }

    @Override public void startPlay(UUID owner, UUID id, LocalDate day, LocalDate week, byte[] seed, Instant startedAt) {
        jdbc.sql("""
            INSERT INTO pinpop.playground_ten_play(id,owner_id,kst_date,week_start,seed,generator_version,started_at,ends_at,finish_deadline)
            VALUES (:id,:owner,:day,:week,:seed,'acorn-ten-gen-v1',CAST(:at AS timestamptz),CAST(:at AS timestamptz) + interval '120 seconds',CAST(:at AS timestamptz) + interval '720 seconds')
            """).param("id", id).param("owner", owner).param("day", day).param("week", week).param("seed", seed)
            .param("at", timestamp(startedAt)).update();
    }

    @Override public void finishPlay(UUID owner, UUID id, Finish finish, Instant now) {
        if (jdbc.sql("""
            UPDATE pinpop.playground_ten_play SET status='FINISHED',finished_at=:now,finish_request_id=:request,score=:score,boards=:boards,
              reward=:reward,reward_blocked=:blocked,truncated_at=:truncated,move_log=:log
            WHERE owner_id=:owner AND id=:id AND status='STARTED'
            """).param("now", timestamp(now)).param("request", finish.requestId()).param("score", finish.score()).param("boards", finish.boards())
            .param("reward", finish.reward()).param("blocked", finish.rewardBlocked(), Types.VARCHAR)
            .param("truncated", finish.truncatedAt(), Types.INTEGER).param("log", finish.moveLog()).param("owner", owner).param("id", id).update() != 1)
            throw new MyHomeStore.Unavailable();
    }

    @Override public void expireOverdue(UUID owner, Instant now) {
        jdbc.sql("""
            UPDATE pinpop.playground_ten_play SET status='EXPIRED',finished_at=:now,score=0,boards=0,reward=0
            WHERE owner_id=:owner AND status='STARTED' AND finish_deadline < :now
            """).param("now", timestamp(now)).param("owner", owner).update();
        jdbc.sql("""
            UPDATE pinpop.playground_odd_even_chain SET status='EXPIRED',updated_at=:now
            WHERE owner_id=:owner AND status='OPEN' AND choice_expires_at <= :now
            """).param("now", timestamp(now)).param("owner", owner).update();
    }

    @Override public void recordBest(UUID owner, LocalDate week, int score, Instant at) {
        jdbc.sql("""
            INSERT INTO pinpop.playground_ten_best(owner_id,week_start,best,achieved_at) VALUES (:owner,:week,:score,:at)
            ON CONFLICT (owner_id,week_start) DO UPDATE SET best=EXCLUDED.best,achieved_at=EXCLUDED.achieved_at
            WHERE pinpop.playground_ten_best.best < EXCLUDED.best
            """).param("owner", owner).param("week", week).param("score", score).param("at", timestamp(at)).update();
        jdbc.sql("""
            UPDATE pinpop.playground_profile SET ten_best_all_time=:score,ten_best_all_time_at=:at
            WHERE owner_id=:owner AND ten_best_all_time < :score
            """).param("score", score).param("at", timestamp(at)).param("owner", owner).update();
    }

    private static final String CHAIN_COLUMNS = "id,kst_date,rounds,stake,chain_amount,status,choice_expires_at";

    private static Chain chain(ResultSet rs, int row) throws SQLException {
        return new Chain(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getInt(3), rs.getInt(4), rs.getInt(5),
            rs.getString(6), instant(rs, 7));
    }

    @Override public Optional<Chain> openChain(UUID owner) {
        return jdbc.sql("SELECT " + CHAIN_COLUMNS + " FROM pinpop.playground_odd_even_chain WHERE owner_id=:owner AND status='OPEN'")
            .param("owner", owner).query(JdbcPlaygroundStore::chain).optional();
    }

    @Override public Optional<Chain> chain(UUID owner, UUID id) {
        return jdbc.sql("SELECT " + CHAIN_COLUMNS + " FROM pinpop.playground_odd_even_chain WHERE owner_id=:owner AND id=:id")
            .param("owner", owner).param("id", id).query(JdbcPlaygroundStore::chain).optional();
    }

    @Override public void insertChain(UUID owner, Chain chain, Instant now) {
        jdbc.sql("""
            INSERT INTO pinpop.playground_odd_even_chain(id,owner_id,kst_date,rounds,stake,chain_amount,status,choice_expires_at,created_at,updated_at)
            VALUES (:id,:owner,:day,:rounds,:stake,:amount,:status,:expires,:now,:now)
            """).param("id", chain.id()).param("owner", owner).param("day", chain.kstDate()).param("rounds", chain.rounds())
            .param("stake", chain.stake()).param("amount", chain.amount()).param("status", chain.status())
            .param("expires", timestamp(chain.choiceExpiresAt()), Types.TIMESTAMP).param("now", timestamp(now)).update();
    }

    @Override public void updateChain(UUID owner, Chain chain, Instant now) {
        if (jdbc.sql("""
            UPDATE pinpop.playground_odd_even_chain SET rounds=:rounds,chain_amount=:amount,status=:status,choice_expires_at=:expires,updated_at=:now
            WHERE owner_id=:owner AND id=:id
            """).param("rounds", chain.rounds()).param("amount", chain.amount()).param("status", chain.status())
            .param("expires", timestamp(chain.choiceExpiresAt()), Types.TIMESTAMP).param("now", timestamp(now))
            .param("owner", owner).param("id", chain.id()).update() != 1) throw new MyHomeStore.Unavailable();
    }

    @Override public Optional<Instant> credit(UUID owner, String businessKey, String reason, int delta, long nextBalance) {
        var inserted = jdbc.sql("""
            INSERT INTO pinpop.playground_ledger(owner_id,business_key,reason,delta) VALUES (:owner,:key,:reason,:delta)
            ON CONFLICT (owner_id,business_key) DO NOTHING RETURNING created_at
            """).param("owner", owner).param("key", businessKey).param("reason", reason).param("delta", delta)
            .query((rs, row) -> rs.getTimestamp(1).toInstant()).optional();
        if (inserted.isEmpty()) return inserted;
        if (jdbc.sql("UPDATE pinpop.myhome_wallet SET balance=:balance,updated_at=clock_timestamp() WHERE owner_id=:owner")
                .param("balance", nextBalance).param("owner", owner).update() != 1) throw new MyHomeStore.Unavailable();
        return inserted;
    }

    @Override public void recordEarning(UUID owner, long amount, Instant insertedAt) { JdbcPlaygroundEarnings.record(jdbc, owner, amount, insertedAt); }

    @Override public Optional<Receipt> receipt(UUID owner, UUID requestId) {
        return jdbc.sql("SELECT operation,body_digest,terminal_status,terminal_body FROM pinpop.playground_request WHERE owner_id=:owner AND request_id=:id")
            .param("owner", owner).param("id", requestId).query((rs, row) -> {
                byte[] body = rs.getBytes(4);
                return new Receipt(rs.getString(1), rs.getString(2),
                    java.nio.ByteBuffer.allocate(Integer.BYTES + body.length).putInt(rs.getInt(3)).put(body).array());
            }).optional();
    }

    @Override public void recordReceipt(UUID owner, UUID requestId, String operation, String digest, byte[] envelope) {
        if (envelope == null || envelope.length < 6 || envelope.length > 16388) throw new MyHomeStore.Unavailable();
        var buffer = java.nio.ByteBuffer.wrap(envelope);
        int status = buffer.getInt();
        byte[] body = new byte[buffer.remaining()];
        buffer.get(body);
        jdbc.sql("""
            INSERT INTO pinpop.playground_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body)
            VALUES (:owner,:id,:operation,:digest,:status,:body)
            """).param("owner", owner).param("id", requestId).param("operation", operation).param("digest", digest)
            .param("status", status).param("body", body).update();
    }

    @Override public void rankingVisible(UUID owner, boolean visible) {
        if (jdbc.sql("UPDATE pinpop.playground_profile SET ranking_visible=:visible WHERE owner_id=:owner")
                .param("visible", visible).param("owner", owner).update() != 1) throw new MyHomeStore.Unavailable();
    }

    private static final String MEMBER_SELECT = """
        SELECT m.group_id,m.week_start,m.tier,m.joined_at,m.final_points,m.final_rank,m.outcome,m.new_tier,m.reward,m.credit_status,
               m.celebrated_at,g.settled_at IS NOT NULL
        FROM pinpop.playground_league_member m JOIN pinpop.playground_league_group g ON g.id=m.group_id
        """;

    private static Member member(ResultSet rs, int row) throws SQLException {
        String next = rs.getString(8);
        return new Member(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), LeaguePolicy.Tier.valueOf(rs.getString(3)), instant(rs, 4),
            (Integer) rs.getObject(5), rs.getObject(6) == null ? null : rs.getInt(6), rs.getString(7), next == null ? null : LeaguePolicy.Tier.valueOf(next),
            rs.getObject(9) == null ? null : rs.getInt(9), rs.getString(10), instant(rs, 11), rs.getBoolean(12));
    }

    @Override public Optional<Member> member(UUID owner, LocalDate week) {
        return jdbc.sql(MEMBER_SELECT + " WHERE m.owner_id=:owner AND m.week_start=:week")
            .param("owner", owner).param("week", week).query(JdbcPlaygroundStore::member).optional();
    }

    @Override public Optional<Member> latestPriorMember(UUID owner, LocalDate week) {
        return jdbc.sql(MEMBER_SELECT + " WHERE m.owner_id=:owner AND m.week_start<:week ORDER BY m.week_start DESC LIMIT 1")
            .param("owner", owner).param("week", week).query(JdbcPlaygroundStore::member).optional();
    }

    @Override public List<UUID> openGroups(LocalDate week, LeaguePolicy.Tier tier, int limit) {
        return jdbc.sql("""
            SELECT id FROM pinpop.playground_league_group WHERE week_start=:week AND tier=:tier AND settled_at IS NULL AND member_count < 30
            ORDER BY created_at, id LIMIT :limit
            """).param("week", week).param("tier", tier.name()).param("limit", limit).query(UUID.class).list();
    }

    @Override public boolean claimSeat(UUID group) {
        return jdbc.sql("UPDATE pinpop.playground_league_group SET member_count=member_count+1 WHERE id=:id AND member_count < 30 AND settled_at IS NULL")
            .param("id", group).update() == 1;
    }

    @Override public UUID createGroup(LocalDate week, LeaguePolicy.Tier tier) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO pinpop.playground_league_group(id,week_start,tier) VALUES (:id,:week,:tier)")
            .param("id", id).param("week", week).param("tier", tier.name()).update();
        return id;
    }

    @Override public void join(UUID owner, LocalDate week, UUID group, LeaguePolicy.Tier tier) {
        jdbc.sql("INSERT INTO pinpop.playground_league_member(owner_id,week_start,group_id,tier) VALUES (:owner,:week,:group,:tier)")
            .param("owner", owner).param("week", week).param("group", group).param("tier", tier.name()).update();
    }

    @Override public int groupSize(UUID group) {
        return jdbc.sql("SELECT count(*) FROM pinpop.playground_league_member WHERE group_id=:group").param("group", group).query(Integer.class).single();
    }

    /** R14 from source data: daily ten best + 20 for a day's eligible SAVE + 40 for a day's eligible VISIT. */
    @Override public List<LeaguePolicy.Standing> standings(UUID group, LocalDate week) {
        return jdbc.sql("""
            WITH members AS (
                SELECT owner_id,joined_at FROM pinpop.playground_league_member WHERE group_id=:group
            ), bounds AS (
                SELECT (CAST(:week AS date)::timestamp AT TIME ZONE 'Asia/Seoul') AS week_from,
                       ((CAST(:week AS date) + 7)::timestamp AT TIME ZONE 'Asia/Seoul') AS week_to,
                       (SELECT policy_started_at FROM pinpop.playground_release WHERE singleton) AS policy_from
            ), parts AS (
                SELECT d.owner_id, d.ten_best AS points, d.ten_best_at AS reached_at
                FROM pinpop.playground_day d JOIN members m ON m.owner_id=d.owner_id
                WHERE d.kst_date >= CAST(:week AS date) AND d.kst_date < CAST(:week AS date) + 7 AND d.ten_best > 0
                UNION ALL
                SELECT a.owner_id, CASE a.kind WHEN 'SAVE' THEN 20 ELSE 40 END, min(a.occurred_at)
                FROM pinpop.myhome_activity a JOIN members m ON m.owner_id=a.owner_id CROSS JOIN bounds b
                WHERE a.kind IN ('SAVE','VISIT') AND a.occurred_at >= b.week_from AND a.occurred_at < b.week_to AND a.occurred_at >= b.policy_from
                GROUP BY a.owner_id, a.kind, (a.occurred_at AT TIME ZONE 'Asia/Seoul')::date
            )
            SELECT m.owner_id, coalesce(sum(p.points),0)::integer AS points, max(p.reached_at) AS reached_at, m.joined_at
            FROM members m LEFT JOIN parts p ON p.owner_id=m.owner_id
            GROUP BY m.owner_id, m.joined_at
            """).param("group", group).param("week", week).query((rs, row) -> new LeaguePolicy.Standing(rs.getObject(1, UUID.class),
                rs.getInt(2), instant(rs, 3), instant(rs, 4))).list();
    }

    @Override public java.util.Set<UUID> visibleMembers(UUID group) {
        return java.util.Set.copyOf(jdbc.sql("""
            SELECT m.owner_id FROM pinpop.playground_league_member m JOIN pinpop.playground_profile p ON p.owner_id=m.owner_id
            WHERE m.group_id=:group AND p.ranking_visible
            """).param("group", group).query(UUID.class).list());
    }

    @Override public boolean acknowledge(UUID owner, LocalDate week, Instant now) {
        jdbc.sql("""
            UPDATE pinpop.playground_league_member SET celebrated_at=:now
            WHERE owner_id=:owner AND week_start=:week AND final_points > 0 AND credit_status IS NOT NULL AND celebrated_at IS NULL
            """).param("now", timestamp(now)).param("owner", owner).param("week", week).update();
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM pinpop.playground_league_member
              WHERE owner_id=:owner AND week_start=:week AND final_points > 0 AND credit_status IS NOT NULL)
            """).param("owner", owner).param("week", week).query(Boolean.class).single();
    }

    @Override public Optional<Group> lockSettleableGroup(LocalDate lastSettleableWeek) {
        return jdbc.sql("""
            SELECT id,week_start,tier FROM pinpop.playground_league_group
            WHERE settled_at IS NULL AND week_start <= :week ORDER BY week_start,id LIMIT 1 FOR UPDATE SKIP LOCKED
            """).param("week", lastSettleableWeek).query((rs, row) -> new Group(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                LeaguePolicy.Tier.valueOf(rs.getString(3)))).optional();
    }

    @Override public void recordSettlement(Group group, List<LeaguePolicy.Settled> result, Instant now) {
        for (var settled : result) {
            jdbc.sql("""
                UPDATE pinpop.playground_league_member SET final_points=:points,final_rank=:rank,outcome=:outcome,new_tier=:tier,reward=:reward
                WHERE owner_id=:owner AND week_start=:week AND group_id=:group AND final_points IS NULL
                """).param("points", settled.points()).param("rank", settled.rank()).param("outcome", settled.outcome().name())
                .param("tier", settled.newTier().name()).param("reward", settled.reward()).param("owner", settled.owner())
                .param("week", group.week()).param("group", group.id()).update();
            if (settled.newTier() != group.tier())
                jdbc.sql("UPDATE pinpop.playground_profile SET tier=:tier WHERE owner_id=:owner")
                    .param("tier", settled.newTier().name()).param("owner", settled.owner()).update();
        }
        if (jdbc.sql("UPDATE pinpop.playground_league_group SET settled_at=:now WHERE id=:id AND settled_at IS NULL")
                .param("now", timestamp(now)).param("id", group.id()).update() != 1) throw new MyHomeStore.Unavailable();
    }

    @Override public List<Credit> uncredited(int limit) {
        return jdbc.sql("""
            SELECT m.owner_id,m.week_start,m.reward FROM pinpop.playground_league_member m
            JOIN pinpop.playground_league_group g ON g.id=m.group_id
            WHERE m.credited_at IS NULL AND m.reward > 0 AND g.settled_at IS NOT NULL
            ORDER BY m.week_start, m.owner_id LIMIT :limit
            """).param("limit", limit).query((rs, row) -> new Credit(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getInt(3))).list();
    }

    @Override public Optional<Integer> lockUncreditedReward(UUID owner, LocalDate week) {
        return jdbc.sql("""
            SELECT reward FROM pinpop.playground_league_member
            WHERE owner_id=:owner AND week_start=:week AND credited_at IS NULL AND reward > 0 FOR UPDATE
            """).param("owner", owner).param("week", week).query(Integer.class).optional();
    }

    @Override public void markCredit(UUID owner, LocalDate week, String status, Instant now) {
        jdbc.sql("""
            UPDATE pinpop.playground_league_member SET credit_status=:status,credited_at=:now
            WHERE owner_id=:owner AND week_start=:week AND credited_at IS NULL AND reward > 0
            """).param("status", status).param("now", timestamp(now)).param("owner", owner).param("week", week).update();
    }

    @Override public int expireOverduePlays(Instant now, int limit) {
        return jdbc.sql("""
            UPDATE pinpop.playground_ten_play SET status='EXPIRED',finished_at=:now,score=0,boards=0,reward=0
            WHERE id IN (SELECT id FROM pinpop.playground_ten_play WHERE status='STARTED' AND finish_deadline < :now
                         ORDER BY finish_deadline LIMIT :limit FOR UPDATE SKIP LOCKED)
            """).param("now", timestamp(now)).param("limit", limit).update();
    }

    @Override public int purgeMoveLogs(Instant before, Instant now, int limit) {
        return jdbc.sql("""
            UPDATE pinpop.playground_ten_play SET move_log=NULL,move_log_purged_at=:now
            WHERE id IN (SELECT id FROM pinpop.playground_ten_play WHERE move_log IS NOT NULL AND started_at < :before
                         ORDER BY started_at LIMIT :limit FOR UPDATE SKIP LOCKED)
            """).param("now", timestamp(now)).param("before", timestamp(before)).param("limit", limit).update();
    }

    @Override public Optional<LocalDate> oldestUnsettledWeek() {
        return jdbc.sql("SELECT week_start FROM pinpop.playground_league_group WHERE settled_at IS NULL ORDER BY week_start LIMIT 1")
            .query((rs, row) -> rs.getObject(1, LocalDate.class)).optional();
    }

    static Timestamp timestamp(Instant value) { return value == null ? null : Timestamp.from(value); }
    static Instant instant(ResultSet rs, int column) throws SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
