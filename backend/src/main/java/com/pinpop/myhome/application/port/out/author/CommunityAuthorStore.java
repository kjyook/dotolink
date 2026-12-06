package com.pinpop.myhome.application.port.out.author;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Playground profile access for community pseudonyms; runs inside the My Home owner transaction. */
public interface CommunityAuthorStore {
    Optional<Row> author(UUID owner);

    /** Inserts a hidden-from-ranking profile; a display-name or owner conflict inserts nothing. */
    void insertHidden(UUID owner, String displayName);

    Map<UUID, Row> authors(Collection<UUID> owners);

    record Row(String displayName, String bodyId, String outfitId) {
        @Override public String toString() { return "CommunityAuthorRow[redacted]"; }
    }
}
