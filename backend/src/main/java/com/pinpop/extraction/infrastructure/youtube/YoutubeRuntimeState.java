package com.pinpop.extraction.infrastructure.youtube;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Shared control metadata. Session credentials and provider responses never enter this store. */
public interface YoutubeRuntimeState {
    record Rights(Instant expiresAt, Set<String> owners, Set<String> videos, boolean normalizeText,
                  String authorizationRef) {
        public Rights {
            owners = Set.copyOf(owners);
            videos = Set.copyOf(videos);
            if (authorizationRef != null && (!validAuthorizationRef(authorizationRef) || !videos.isEmpty())) {
                throw new IllegalArgumentException("Invalid YouTube policy scope");
            }
        }

        public Rights(Instant expiresAt, Set<String> owners, Set<String> videos, boolean normalizeText) {
            this(expiresAt, owners, videos, normalizeText, null);
        }

        public boolean active(Instant now) {
            return now.isBefore(expiresAt) && !owners.isEmpty() && (authorizationRef != null || !videos.isEmpty());
        }

        public boolean allows(UUID owner, Instant now) {
            return owner != null && active(now) && owners.contains(digest("owner:" + owner));
        }

        public boolean allowsVideo(String videoId) {
            return authorizationRef != null || videos.contains(digest("video:" + videoId));
        }

        static boolean validAuthorizationRef(String value) {
            return value != null && value.matches("[A-Za-z0-9._-]{1,128}");
        }

        @Override public String toString() { return "YouTube runtime rights"; }
    }

    static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Required digest unavailable");
        }
    }

    enum SessionStatus { NEW, READY, IN_FLIGHT, EXPIRED }

    Optional<Rights> rights();
    SessionStatus status(String generation);
    boolean begin(String generation, SessionStatus expected, String attempt);
    boolean finish(String generation, String attempt, SessionStatus outcome);
    List<String> pendingAlerts();
    void acknowledgeAlert(String generation);
}
