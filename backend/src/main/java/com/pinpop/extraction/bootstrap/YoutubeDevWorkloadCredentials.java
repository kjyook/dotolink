package com.pinpop.extraction.bootstrap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the current temporary credentials from the container's role-specific mount. */
final class YoutubeDevWorkloadCredentials implements AwsCredentialsProvider {
    private static final int MAX_BYTES = 8 * 1024;
    private static final Duration MAX_SESSION = Duration.ofHours(1);
    private static final Set<String> FIELDS = Set.of("schemaVersion", "role", "accountId", "accessKeyId",
            "secretAccessKey", "sessionToken", "expiresAt");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final Path path;
    private final String role;
    private final String account;
    private final Clock clock;

    YoutubeDevWorkloadCredentials(Path path, String role, String account, Clock clock) {
        this.path = path;
        this.role = role;
        this.account = account;
        this.clock = clock;
    }

    @Override public AwsSessionCredentials resolveCredentials() {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw unavailable();
            byte[] bytes;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length > MAX_BYTES) throw unavailable();
            var binding = JSON.readTree(bytes);
            if (!binding.isObject() || !FIELDS.equals(Set.copyOf(binding.propertyNames()))
                    || !"pinpop-youtube-dev-workload.v1".equals(text(binding, "schemaVersion"))
                    || !role.equals(text(binding, "role")) || !account.equals(text(binding, "accountId"))) {
                throw unavailable();
            }

            String key = text(binding, "accessKeyId");
            String secret = text(binding, "secretAccessKey");
            String token = text(binding, "sessionToken");
            String expiresAt = text(binding, "expiresAt");
            if (!key.matches("[A-Z0-9]{16,128}") || secret.length() < 20 || secret.length() > 256
                    || !visibleAscii(secret) || !visibleAscii(token)
                    || !expiresAt.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) {
                throw unavailable();
            }
            Instant expiry = Instant.parse(expiresAt);
            Instant now = clock.instant();
            if (!now.isBefore(expiry) || expiry.isAfter(now.plus(MAX_SESSION))) throw unavailable();
            return AwsSessionCredentials.builder().accessKeyId(key).secretAccessKey(secret).sessionToken(token)
                    .expirationTime(expiry).build();
        } catch (IOException | RuntimeException unreadable) {
            throw unavailable();
        }
    }

    private static String text(JsonNode binding, String field) {
        var value = binding.path(field);
        if (!value.isString()) throw unavailable();
        return value.asString();
    }

    private static boolean visibleAscii(String value) {
        return !value.isEmpty() && value.chars().allMatch(character -> character >= '!' && character <= '~');
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("YouTube development workload credentials unavailable");
    }
}
