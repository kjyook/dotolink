package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.author.CommunityAuthorStore;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads pseudonyms and avatar selections; writes only hidden profiles for first community writes. */
public final class JdbcCommunityAuthorStore implements CommunityAuthorStore {
    private final JdbcClient jdbc;

    public JdbcCommunityAuthorStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Row> author(UUID owner) {
        return jdbc.sql("""
            SELECT p.display_name, a.body_id, a.outfit_id FROM pinpop.playground_profile p
            LEFT JOIN pinpop.myhome_account a ON a.owner_id = p.owner_id WHERE p.owner_id = :owner
            """).param("owner", owner).query((rs, row) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3))).optional();
    }

    @Override public void insertHidden(UUID owner, String displayName) {
        jdbc.sql("INSERT INTO pinpop.playground_profile(owner_id,display_name,ranking_visible) VALUES (:owner,:name,false) ON CONFLICT DO NOTHING")
            .param("owner", owner).param("name", displayName).update();
    }

    @Override public Map<UUID, Row> authors(Collection<UUID> owners) {
        var result = new LinkedHashMap<UUID, Row>();
        jdbc.sql("""
            SELECT p.owner_id, p.display_name, a.body_id, a.outfit_id FROM pinpop.playground_profile p
            LEFT JOIN pinpop.myhome_account a ON a.owner_id = p.owner_id WHERE p.owner_id IN (:owners)
            """).param("owners", java.util.List.copyOf(owners))
            .query(rs -> { result.put(rs.getObject(1, UUID.class), new Row(rs.getString(2), rs.getString(3), rs.getString(4))); });
        return result;
    }
}
