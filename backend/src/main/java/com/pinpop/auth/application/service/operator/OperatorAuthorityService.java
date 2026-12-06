package com.pinpop.auth.application.service.operator;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.out.operator.OperatorAuthorityStore;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class OperatorAuthorityService implements OperatorAuthority {
    private final OperatorAuthorityStore store;
    public OperatorAuthorityService(OperatorAuthorityStore store) { this.store = Objects.requireNonNull(store); }
    @Override public Map<UUID, AccountState> lockAccounts(List<UUID> subjects) {
        if (subjects == null || subjects.isEmpty() || subjects.size() > 2 || subjects.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("invalid operator subject scope");
        // UUID.compareTo uses signed longs; canonical text follows PostgreSQL's unsigned UUID order.
        var ordered = subjects.stream().distinct().sorted(Comparator.comparing(UUID::toString)).toList();
        var result = new java.util.LinkedHashMap<UUID, AccountState>();
        store.lockAccounts(ordered).forEach((id, state) -> result.put(id, AccountState.valueOf(state)));
        return Map.copyOf(result);
    }
    @Override public Set<Capability> capabilities(UUID actor) {
        return store.capabilities(Objects.requireNonNull(actor)).stream().map(Capability::fromWire).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
