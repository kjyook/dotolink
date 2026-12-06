package com.pinpop.auth.application.port.out.operator;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public interface OperatorAuthorityStore {
    final class PersistenceFailure extends RuntimeException {
        private static final long serialVersionUID=1L;
        public PersistenceFailure() { super("operator authority unavailable",null,false,false); }
    }
    Map<UUID, String> lockAccounts(List<UUID> orderedSubjects);
    Set<String> capabilities(UUID actor);
}
