package com.pinpop.myhome.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import java.util.Set;

/** Stored semantic decisions have no transport or persistence dependencies. */
public final class HomeSnapshot {
    private HomeSnapshot() {}
    public record Customization(long revision, Map<HomeCatalog.Slot, String> selection) {
        public Customization {
            if (revision < 0 || revision > AcornPolicy.MAX_REVISION) throw new IllegalArgumentException("Invalid revision");
            selection = Collections.unmodifiableMap(new EnumMap<>(selection));
        }
    }
    public record Quest(String id, String period, int goal, int progress, int reward,
                        String version, Instant claimUntil, Instant claimedAt) {}
    public record Activity(UUID id, ActivityPolicy.Kind kind, Instant occurredAt, String version) {}
    public record State(Instant now, Customization customization, long balance, Set<String> owned,
                        List<Quest> quests, AcornPolicy.Pending pending) {
        public State { owned = Set.copyOf(owned); quests = List.copyOf(quests); }
    }
    /** {@code contract} is the request's catalog view; the stored bytes are encoded once in that view. */
    public record MonetaryTerminal(UUID requestId, AcornPolicy.Operation operation, String outcome, int amount,
                                   State home, HomeRuleViolation.Reason rejection, HomeCatalog.Item currentOffer,
                                   HomeCatalog.Contract contract) {
        public MonetaryTerminal { java.util.Objects.requireNonNull(contract); }
    }
    public record Terminal(UUID requestId, Customization customization, HomeRuleViolation.Reason rejection, HomeCatalog.Contract contract) {
        public Terminal {
            if (requestId == null || contract == null
                    || (rejection == null || rejection == HomeRuleViolation.Reason.REVISION_CONFLICT) != (customization != null))
                throw new IllegalArgumentException("Invalid terminal decision");
        }
    }
}
