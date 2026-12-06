package com.pinpop.placeresolution.infrastructure.neutral;

import com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;

/** Reuses the caller transaction when present, including save/replay's owner lock. */
public final class JdbcNeutralPlaceAuthorityStore implements NeutralPlaceAuthorityStore {
    private final JdbcOperations jdbc;
    public JdbcNeutralPlaceAuthorityStore(JdbcOperations jdbc){this.jdbc=java.util.Objects.requireNonNull(jdbc);}
    @Override public Snapshot current(UUID owner) {
        var values=jdbc.query(connection->{
            var statement=connection.prepareStatement("""
                    select s.epoch,s.generation,s.producer_enabled,
                        exists(select 1 from pinpop.place_rights_purge_tombstones t
                            where t.owner_id=? and t.data_epoch=s.epoch and t.revalidated_at is null)
                    from pinpop.place_runtime_state s where s.singleton=true and s.contract_profile='NAVER_V1'
                    """);
            statement.setObject(1,owner);statement.setQueryTimeout(3);return statement;
        },(rs,ignored)->new Snapshot(rs.getObject(1,UUID.class),rs.getLong(2),rs.getBoolean(3),rs.getBoolean(4)));
        if(values.size()!=1)throw new IllegalStateException("neutral place state unavailable");
        return values.getFirst();
    }
}
