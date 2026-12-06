package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.MyHomeActivityStore;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** No account, wallet, quest or economic mutex access. INSERT joins the source unit of work. */
public final class JdbcMyHomeActivityStore implements MyHomeActivityStore {
    private final JdbcClient jdbc;
    public JdbcMyHomeActivityStore(JdbcClient jdbc) { this.jdbc = jdbc; }
    @Override public void prepareOwner(UUID owner) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new MyHomeStore.Unavailable();
        String status = jdbc.sql("SELECT status FROM pinpop.auth_users WHERE id=:owner FOR KEY SHARE")
            .param("owner", owner).query(String.class).optional().orElse(null);
        if (!"ACTIVE".equals(status)) throw new MyHomeStore.InactiveOwner();
    }
    // Activity economy stays acorn-v1 across catalog cutover; API bootstrap/readiness owns V38.
    @Override public Instant cutover() {
        return jdbc.sql("""
            SELECT cutover_at FROM pinpop.myhome_release WHERE singleton
              AND catalog_version IN ('my-home-v1','my-home-v2','my-home-v3','my-home-v4') AND economy_version='acorn-v1'
              AND cutover_at IS NOT NULL AND isfinite(cutover_at) AND cutover_at <= clock_timestamp()
            """).query((rs, row) -> rs.getTimestamp(1).toInstant()).optional().orElseThrow(MyHomeStore.Unavailable::new);
    }
    @Override public void appendNeutral(UUID owner,String kind,UUID rewardGroup,UUID card,Instant occurredAt) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new MyHomeStore.Unavailable();
        jdbc.sql("""
            INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,source_card_id,provider_place_id,neutral_reward_group_id,occurred_at,economy_version)
            SELECT :id,:owner,:kind,'NEUTRAL:' || g.id::text,:card,null,g.id,:at,'acorn-v1'
            FROM pinpop.place_reward_groups g
            JOIN pinpop.place_identities i ON i.reward_group_id=g.id AND i.owner_id=g.owner_id AND i.data_epoch=g.data_epoch
            JOIN pinpop.user_place_cards c ON c.neutral_place_id=i.id AND c.user_id=i.owner_id AND c.data_epoch=i.data_epoch
            WHERE g.id=:group AND g.owner_id=:owner AND i.status='CONFIRMED' AND c.id=:card AND c.place_origin='NAVER'
              AND NOT EXISTS(SELECT 1 FROM pinpop.place_rights_purge_tombstones t WHERE t.owner_id=g.owner_id AND t.data_epoch=g.data_epoch AND t.revalidated_at IS NULL)
            ON CONFLICT (owner_id,kind,reward_identity) DO NOTHING
            """).param("id",UUID.randomUUID()).param("owner",owner).param("kind",kind).param("card",card)
            .param("group",rewardGroup).param("at",java.sql.Timestamp.from(occurredAt)).update();
    }
    @Override public void append(UUID owner, String kind, UUID provider, UUID card, Instant occurredAt) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new MyHomeStore.Unavailable();
        jdbc.sql("""
            INSERT INTO pinpop.myhome_activity(id,owner_id,kind,reward_identity,source_card_id,provider_place_id,occurred_at,economy_version)
            SELECT :id,:owner,:kind,'KAKAO:' || p.id::text,:card,p.id,:at,'acorn-v1'
            FROM pinpop.provider_places p WHERE p.id=:provider AND p.provider='KAKAO'
            ON CONFLICT (owner_id,kind,reward_identity) DO NOTHING
            """).param("id", UUID.randomUUID()).param("owner", owner).param("kind", kind).param("card", card)
            .param("provider", provider).param("at", java.sql.Timestamp.from(occurredAt)).update();
    }
}
