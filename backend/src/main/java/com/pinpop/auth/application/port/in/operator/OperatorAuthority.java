package com.pinpop.auth.application.port.in.operator;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Active-account and operator authority; callers hold the surrounding unit of work. */
public interface OperatorAuthority {
    enum AccountState { ACTIVE, SUSPENDED }
    enum Capability {
        ANNOUNCEMENT_MANAGE("announcement.manage"), SUPPORT_MANAGE("support.manage"), SUPPORT_READ("support.read");
        private final String wire;
        Capability(String wire) { this.wire = wire; }
        public String wire() { return wire; }
        public static Capability fromWire(String wire) {
            for (var value : values()) if (value.wire.equals(wire)) return value;
            throw new IllegalArgumentException("invalid operator capability");
        }
    }
    /** Missing accounts are absent; all existing subjects are locked in database UUID ASC order. */
    Map<UUID, AccountState> lockAccounts(List<UUID> subjects);
    /** Plain SELECT after the actor's account lock, never a capability-table row lock or cache. */
    Set<Capability> capabilities(UUID actor);
}
