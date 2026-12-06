package com.pinpop.auth.infrastructure.operator;

import com.pinpop.auth.application.port.out.operator.OperatorAuthorityStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HashSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** No grants, capability DML or capability FOR UPDATE are available through this adapter. */
public final class JdbcOperatorAuthorityStore implements OperatorAuthorityStore {
    private final JdbcClient jdbc;
    public JdbcOperatorAuthorityStore(JdbcClient jdbc) { this.jdbc = jdbc; }
    @Override public Map<UUID, String> lockAccounts(List<UUID> subjects) {
        try {
        var rows = jdbc.sql("SELECT id,status FROM pinpop.auth_users WHERE id IN (:subjects) ORDER BY id FOR UPDATE")
            .param("subjects", subjects).query((rs, row) -> new Account(rs.getObject("id", UUID.class), rs.getString("status"))).list();
        Map<UUID, String> result = new LinkedHashMap<>();
        for (var row : rows) result.put(row.id(), row.state());
        return Map.copyOf(result);

        } catch (OperatorAuthorityStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new OperatorAuthorityStore.PersistenceFailure(); }
    }
    @Override public Set<String> capabilities(UUID actor) {
        try {
        return Set.copyOf(new HashSet<>(jdbc.sql("SELECT capability FROM pinpop.auth_operator_capabilities WHERE user_id=:actor AND revoked_at IS NULL ORDER BY capability")
            .param("actor", actor).query((rs, row) -> rs.getString(1)).list()));

        } catch (OperatorAuthorityStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new OperatorAuthorityStore.PersistenceFailure(); }
    }
    private record Account(UUID id, String state) {}
}
