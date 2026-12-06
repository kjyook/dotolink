package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.domain.*;
import java.nio.ByteBuffer;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Plain adapter on the existing JDBC pool; transaction ownership stays in bootstrap. */
public final class JdbcMyHomeStore implements MyHomeStore {
    private final JdbcClient jdbc;
    private final Function<HomeSnapshot.Terminal, byte[]> encode;
    private final Function<HomeSnapshot.MonetaryTerminal, byte[]> encodeMonetary;
    private final BooleanSupplier playgroundEarnings;
    public JdbcMyHomeStore(JdbcClient jdbc, Function<HomeSnapshot.Terminal, byte[]> encode) {
        this(jdbc, encode, ignored -> { throw new Unavailable(); });
    }
    public JdbcMyHomeStore(JdbcClient jdbc, Function<HomeSnapshot.Terminal, byte[]> encode,
            Function<HomeSnapshot.MonetaryTerminal, byte[]> encodeMonetary) {
        this(jdbc, encode, encodeMonetary, () -> false);
    }
    /** {@code playgroundEarnings} is the role's playground gate; closed means no playground table access. */
    public JdbcMyHomeStore(JdbcClient jdbc, Function<HomeSnapshot.Terminal, byte[]> encode,
            Function<HomeSnapshot.MonetaryTerminal, byte[]> encodeMonetary, BooleanSupplier playgroundEarnings) {
        this.jdbc = jdbc; this.encode = encode; this.encodeMonetary = encodeMonetary; this.playgroundEarnings = playgroundEarnings;
    }
    @Override public void lockActiveOwner(UUID ownerId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new Unavailable();
        String status = jdbc.sql("SELECT status FROM pinpop.auth_users WHERE id = :owner FOR KEY SHARE")
            .param("owner", ownerId).query(String.class).optional().orElse(null);
        if (!"ACTIVE".equals(status)) throw new InactiveOwner();
        // The bigint advisory keyspace is separate from auth/extraction's two-int locks.
        // Source lifecycle KEY SHARE and save NO KEY UPDATE never wait for this mutex.
        jdbc.sql("SELECT pg_catalog.pg_advisory_xact_lock(CAST(:key AS bigint))")
            .param("key", economicLockKey(ownerId)).query((rs, row) -> true).single();
    }
    public static long economicLockKey(UUID owner) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update("PinPop:MyHome:economy:v1\0".getBytes(StandardCharsets.US_ASCII));
            return ByteBuffer.wrap(hash.digest(ByteBuffer.allocate(16).putLong(owner.getMostSignificantBits())
                .putLong(owner.getLeastSignificantBits()).array())).getLong();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    @Override public Instant requireRelease() { return release(false); }
    @Override public Instant requireRelease(HomeCatalog.Contract contract) { return release(contract == HomeCatalog.Contract.V4); }
    /** Checked on every request, so a running server follows V57 -> V58 without restart.
     * The release row and the actual V58 history row must agree; any other combination is unavailable. */
    private Instant release(boolean requireV4) {
        return jdbc.sql("""
            SELECT clock_timestamp() AS now, r.catalog_version FROM pinpop.myhome_release r
            WHERE r.singleton AND r.economy_version = 'acorn-v1'
              AND r.cutover_at IS NOT NULL AND isfinite(r.cutover_at) AND r.cutover_at <= clock_timestamp()
              AND isfinite(r.quest_policy_started_at)
              AND ((r.catalog_version = 'my-home-v3' AND NOT EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version = '58'))
                OR (r.catalog_version = 'my-home-v4' AND EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version = '58' AND success)
                  AND NOT EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version = '58' AND NOT success)))
            """).query((rs, row) -> new Release(rs.getTimestamp("now").toInstant(), rs.getString("catalog_version")))
            .optional().filter(release -> !requireV4 || "my-home-v4".equals(release.catalogVersion()))
            .map(Release::now).orElseThrow(Unavailable::new);
    }
    private record Release(Instant now, String catalogVersion) {}
    @Override public void bootstrap(UUID ownerId) {
        if (jdbc.sql("SELECT count(*) FROM pinpop.myhome_account WHERE owner_id = :owner").param("owner", ownerId).query(Long.class).single() != 0) return;
        jdbc.sql("""
            INSERT INTO pinpop.myhome_account(owner_id, body_id, theme_id)
            VALUES (:owner, 'body.acorn', 'theme.cozy')
            """).param("owner", ownerId).update();
        jdbc.sql("INSERT INTO pinpop.myhome_wallet(owner_id, balance) VALUES (:owner, :balance)")
            .param("owner", ownerId).param("balance", AcornPolicy.STARTER_BALANCE).update();
        for (String item : HomeCatalog.STARTER_IDS) jdbc.sql("INSERT INTO pinpop.myhome_inventory(owner_id, item_id) VALUES (:owner, :item)")
            .param("owner", ownerId).param("item", item).update();
        jdbc.sql("INSERT INTO pinpop.myhome_ledger(owner_id, business_key, delta, reason) VALUES (:owner, 'STARTER', :amount, 'STARTER')")
            .param("owner", ownerId).param("amount", AcornPolicy.STARTER_BALANCE).update();
    }
    @Override public HomeSnapshot.Customization customization(UUID ownerId) {
        return jdbc.sql("SELECT * FROM pinpop.myhome_account WHERE owner_id = :owner").param("owner", ownerId).query((rs, row) -> {
            var selection = new EnumMap<HomeCatalog.Slot, String>(HomeCatalog.Slot.class);
            selection.put(HomeCatalog.Slot.body, rs.getString("body_id")); selection.put(HomeCatalog.Slot.outfit, rs.getString("outfit_id"));
            selection.put(HomeCatalog.Slot.theme, rs.getString("theme_id"));
            for (var slot : List.of(HomeCatalog.Slot.resting, HomeCatalog.Slot.lighting, HomeCatalog.Slot.greenery, HomeCatalog.Slot.shelf, HomeCatalog.Slot.floor))
                selection.put(slot, rs.getString(slot.name()));
            return new HomeSnapshot.Customization(rs.getLong("revision"), selection);
        }).single();
    }
    @Override public Set<String> inventory(UUID ownerId) {
        return Set.copyOf(jdbc.sql("SELECT item_id FROM pinpop.myhome_inventory WHERE owner_id = :owner")
            .param("owner", ownerId).query(String.class).list());
    }
    @Override public long balance(UUID ownerId) {
        return jdbc.sql("SELECT balance FROM pinpop.myhome_wallet WHERE owner_id = :owner").param("owner", ownerId).query(Long.class).single();
    }
    @Override public List<HomeSnapshot.Quest> quests(UUID ownerId, Instant now) {
        return projection(ownerId, now, false);
    }
    @Override public List<HomeSnapshot.Quest> dailyWeeklyQuests(UUID ownerId, Instant now) {
        return projection(ownerId, now, true);
    }
    private List<HomeSnapshot.Quest> projection(UUID ownerId, Instant now, boolean dailyWeekly) {
        var definitions = dailyWeekly ? QuestPolicy.DAILY_WEEKLY : QuestPolicy.DEFINITIONS;
        for (var definition : definitions) ensureQuest(ownerId, definition, QuestPolicy.period(definition, now));
        // Match both family and period: a Monday daily row is not a weekly row.
        return jdbc.sql("""
            SELECT quest_id,period_key,goal,progress,reward_amount,economy_version,claim_until,claimed_at
            FROM pinpop.myhome_quest WHERE owner_id = :owner AND
              ((quest_id IN (:dailyIds) AND period_key IN (:day,:previousDay)) OR
               (quest_id IN (:weeklyIds) AND period_key IN (:week,:previousWeek)))
            ORDER BY quest_id,period_key DESC
            """).param("owner", ownerId)
            .param("dailyIds", definitions.stream().filter(q -> !q.weekly()).map(QuestPolicy.Definition::id).toList())
            .param("weeklyIds", definitions.stream().filter(QuestPolicy.Definition::weekly).map(QuestPolicy.Definition::id).toList())
            .param("day", dailyWeekly ? ActivityPolicy.day(now).toString() : "once")
            .param("previousDay", dailyWeekly ? ActivityPolicy.day(now).toString() : "once")
            .param("week", ActivityPolicy.week(now).toString()).param("previousWeek", (dailyWeekly ? ActivityPolicy.week(now) : ActivityPolicy.week(now).minusWeeks(1)).toString())
            .query((rs, row) -> new HomeSnapshot.Quest(
                rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getString(6),
                rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(),
                rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant())).list();
    }
    @Override public AcornPolicy.Pending pending(UUID ownerId, long balance) {
        // Peek only: in particular a purchase never consumes newly affordable rewards here.
        var reward = jdbc.sql("""
            SELECT a.kind, coalesce(d.counter,0) AS counter FROM pinpop.myhome_activity a
            LEFT JOIN pinpop.myhome_daily_reward d ON d.owner_id = a.owner_id AND d.kind = a.kind
              AND d.reward_date = (a.occurred_at AT TIME ZONE 'Asia/Seoul')::date
            WHERE a.owner_id = :owner AND a.processed_at IS NULL ORDER BY a.occurred_at,a.id LIMIT 1
            """).param("owner", ownerId).query((rs, row) -> (long) ActivityPolicy.directReward(ActivityPolicy.Kind.valueOf(rs.getString(1)), rs.getInt(2)))
            .optional().orElse(null);
        return AcornPolicy.pending(balance, reward);
    }
    @Override public void save(UUID ownerId, HomeSnapshot.Customization next) {
        var s = next.selection();
        int changed = jdbc.sql("""
            UPDATE pinpop.myhome_account SET revision=:revision,body_id=:body,outfit_id=:outfit,theme_id=:theme,updated_at=clock_timestamp()
            WHERE owner_id=:owner AND revision=:before
            """).param("owner", ownerId).param("revision", next.revision()).param("before", next.revision() - 1)
            .param("body", s.get(HomeCatalog.Slot.body)).param("outfit", s.get(HomeCatalog.Slot.outfit), Types.VARCHAR)
            .param("theme", s.get(HomeCatalog.Slot.theme)).update();
        if (changed != 1) throw new Unavailable();
    }
    @Override public ReceiptPolicy.Receipt<byte[]> receipt(UUID ownerId, UUID requestId) {
        return jdbc.sql("SELECT operation,body_digest,terminal_status,terminal_body FROM pinpop.myhome_request WHERE owner_id=:owner AND request_id=:request")
            .param("owner", ownerId).param("request", requestId).query((rs, row) -> {
                byte[] body = rs.getBytes(4);
                return new ReceiptPolicy.Receipt<>(new ReceiptPolicy.Request(ownerId, requestId, AcornPolicy.Operation.valueOf(rs.getString(1)), rs.getString(2)),
                    ByteBuffer.allocate(Integer.BYTES + body.length).putInt(rs.getInt(3)).put(body).array());
            }).optional().orElse(null);
    }
    @Override public byte[] record(ReceiptPolicy.Request request, HomeSnapshot.Terminal decision) {
        return recordEnvelope(request, encode.apply(decision));
    }
    @Override public byte[] recordMonetary(ReceiptPolicy.Request request, HomeSnapshot.MonetaryTerminal decision) {
        return recordEnvelope(request, encodeMonetary.apply(decision));
    }
    private byte[] recordEnvelope(ReceiptPolicy.Request request, byte[] envelope) {
        if (envelope == null || envelope.length < 6 || envelope.length > 16388) throw new Unavailable();
        var buffer = ByteBuffer.wrap(envelope);
        int status = buffer.getInt(); byte[] body = new byte[buffer.remaining()]; buffer.get(body);
        if (status != 200 && status != 404 && status != 409) throw new Unavailable();
        jdbc.sql("""
            INSERT INTO pinpop.myhome_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body)
            VALUES (:owner,:id,:operation,:digest,:status,:body)
            """).param("owner", request.ownerId()).param("id", request.requestId()).param("operation", request.operation().name())
            .param("digest", request.canonicalBodyDigest()).param("status", status).param("body", body).update();
        return envelope.clone();
    }
    @Override public List<HomeSnapshot.Activity> activities(UUID owner) {
        return jdbc.sql("""
            SELECT id,kind,occurred_at,economy_version FROM pinpop.myhome_activity
            WHERE owner_id=:owner AND processed_at IS NULL ORDER BY occurred_at,id LIMIT 100
            """).param("owner", owner).query((rs, row) -> new HomeSnapshot.Activity(rs.getObject(1, UUID.class),
                ActivityPolicy.Kind.valueOf(rs.getString(2)), rs.getTimestamp(3).toInstant(), rs.getString(4))).list();
    }
    @Override public int dailyCounter(UUID owner, ActivityPolicy.Kind kind, LocalDate day) {
        return jdbc.sql("SELECT counter FROM pinpop.myhome_daily_reward WHERE owner_id=:owner AND kind=:kind AND reward_date=:day")
            .param("owner", owner).param("kind", kind.name()).param("day", java.sql.Date.valueOf(day)).query(Integer.class).optional().orElse(0);
    }
    @Override public void applyActivity(UUID owner, HomeSnapshot.Activity activity, int reward, long nextBalance) {
        if (reward > 0) {
            ledger(owner, "ACTIVITY:" + activity.id(), reward, activity.kind().name(), activity.occurredAt());
            wallet(owner, nextBalance);
            jdbc.sql("""
                INSERT INTO pinpop.myhome_daily_reward(owner_id,kind,reward_date,counter) VALUES (:owner,:kind,:day,1)
                ON CONFLICT (owner_id,kind,reward_date) DO UPDATE SET counter=pinpop.myhome_daily_reward.counter+1
                """).param("owner", owner).param("kind", activity.kind().name())
                .param("day", java.sql.Date.valueOf(ActivityPolicy.day(activity.occurredAt()))).update();
        }
        Instant cutover = jdbc.sql("SELECT quest_policy_started_at FROM pinpop.myhome_release WHERE singleton")
            .query((rs, row) -> rs.getTimestamp(1).toInstant()).single();
        var definitions = activity.occurredAt().isBefore(cutover) ? QuestPolicy.DEFINITIONS : QuestPolicy.DAILY_WEEKLY;
        for (var definition : definitions) if (definition.kind() == activity.kind()) {
            String period = QuestPolicy.period(definition, activity.occurredAt());
            ensureQuest(owner, definition, period);
            if (jdbc.sql("UPDATE pinpop.myhome_quest SET progress=LEAST(goal,progress+1) WHERE owner_id=:owner AND quest_id=:id AND period_key=:period")
                .param("owner", owner).param("id", definition.id()).param("period", period).update() != 1) throw new Unavailable();
        }
        if (jdbc.sql("UPDATE pinpop.myhome_activity SET processed_at=clock_timestamp() WHERE owner_id=:owner AND id=:id AND processed_at IS NULL")
            .param("owner", owner).param("id", activity.id()).update() != 1) throw new Unavailable();
    }
    @Override public boolean attended(UUID owner, LocalDate day) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.myhome_activity WHERE owner_id=:owner AND kind='CHECK_IN' AND reward_identity=:day AND processed_at IS NOT NULL)")
            .param("owner", owner).param("day", day.toString()).query(Boolean.class).single();
    }
    @Override public void attend(UUID owner, Instant now, long nextBalance) {
        UUID id = UUID.randomUUID();
        if (dailyCounter(owner, ActivityPolicy.Kind.CHECK_IN, ActivityPolicy.day(now)) != 0) throw new Unavailable();
        jdbc.sql("""
            INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,occurred_at,economy_version)
            VALUES (:id,:owner,'CHECK_IN',:day,:at,'acorn-v1')
            """).param("id", id).param("owner", owner).param("day", ActivityPolicy.day(now).toString())
            .param("at", java.sql.Timestamp.from(now)).update();
        applyActivity(owner, new HomeSnapshot.Activity(id, ActivityPolicy.Kind.CHECK_IN, now, AcornPolicy.VERSION), 5, nextBalance);
    }
    @Override public void purchase(UUID owner, String item, int amount, long nextBalance) {
        jdbc.sql("INSERT INTO pinpop.myhome_inventory(owner_id,item_id) VALUES (:owner,:item)").param("owner", owner).param("item", item).update();
        wallet(owner, nextBalance);
        ledger(owner, "PURCHASE:" + item, -amount, "PURCHASE", null);
    }
    @Override public HomeSnapshot.Quest quest(UUID owner, QuestPolicy.Definition definition, String period) {
        Instant deadline = QuestPolicy.claimUntil(definition, period);
        var result = jdbc.sql("""
            SELECT quest_id,period_key,goal,progress,reward_amount,economy_version,claim_until,claimed_at
            FROM pinpop.myhome_quest WHERE owner_id=:owner AND quest_id=:id AND period_key=:period
            """).param("owner", owner).param("id", definition.id()).param("period", period).query((rs, row) -> new HomeSnapshot.Quest(
                rs.getString(1),rs.getString(2),rs.getInt(3),rs.getInt(4),rs.getInt(5),rs.getString(6),
                rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()))
            .optional().orElse(new HomeSnapshot.Quest(definition.id(), period, definition.goal(), 0, definition.reward(), AcornPolicy.VERSION, deadline, null));
        if (result.goal() != definition.goal() || result.reward() != definition.reward() || !AcornPolicy.VERSION.equals(result.version())
            || !java.util.Objects.equals(deadline, result.claimUntil())) throw new Unavailable();
        return result;
    }
    @Override public void claim(UUID owner, HomeSnapshot.Quest quest, Instant now, long nextBalance) {
        if (jdbc.sql("UPDATE pinpop.myhome_quest SET claimed_at=:now WHERE owner_id=:owner AND quest_id=:id AND period_key=:period AND claimed_at IS NULL AND progress=goal")
            .param("now", java.sql.Timestamp.from(now)).param("owner", owner).param("id", quest.id()).param("period", quest.period()).update() != 1) throw new Unavailable();
        wallet(owner, nextBalance);
        ledger(owner, "QUEST:" + quest.id() + ":" + quest.period(), quest.reward(), "QUEST", now);
    }
    private void ensureQuest(UUID owner, QuestPolicy.Definition definition, String period) {
        Instant deadline = QuestPolicy.claimUntil(definition, period);
        jdbc.sql("""
            INSERT INTO pinpop.myhome_quest(owner_id,quest_id,period_key,goal,reward_amount,economy_version,claim_until)
            VALUES (:owner,:id,:period,:goal,:reward,'acorn-v1',:deadline) ON CONFLICT DO NOTHING
            """).param("owner", owner).param("id", definition.id()).param("period", period).param("goal", definition.goal())
            .param("reward", definition.reward()).param("deadline", deadline == null ? null : java.sql.Timestamp.from(deadline), Types.TIMESTAMP).update();
    }
    private void wallet(UUID owner, long nextBalance) {
        if (jdbc.sql("UPDATE pinpop.myhome_wallet SET balance=:balance,updated_at=clock_timestamp() WHERE owner_id=:owner")
            .param("balance", nextBalance).param("owner", owner).update() != 1) throw new Unavailable();
    }
    private void ledger(UUID owner, String key, long amount, String reason, Instant at) {
        // RETURNING reads the insertion's DB time (occurred_at may be an earlier activity time).
        Instant inserted = jdbc.sql("INSERT INTO pinpop.myhome_ledger(owner_id,business_key,delta,reason,occurred_at) VALUES (:owner,:key,:amount,:reason,COALESCE(:at,clock_timestamp())) RETURNING clock_timestamp()")
            .param("owner", owner).param("key", key).param("amount", amount).param("reason", reason)
            .param("at", at == null ? null : java.sql.Timestamp.from(at), Types.TIMESTAMP)
            .query((rs, row) -> rs.getTimestamp(1).toInstant()).single();
        // Positive check-in/save/visit/quest credits count toward RICH boards in the same transaction.
        if (amount > 0 && EARNING_REASONS.contains(reason) && playgroundEarnings.getAsBoolean())
            JdbcPlaygroundEarnings.record(jdbc, owner, amount, inserted);
    }
    private static final Set<String> EARNING_REASONS = Set.of("CHECK_IN", "SAVE", "VISIT", "QUEST");
}
