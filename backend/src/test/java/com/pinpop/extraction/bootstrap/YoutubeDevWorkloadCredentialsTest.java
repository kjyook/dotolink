package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class YoutubeDevWorkloadCredentialsTest {
    private static final String ACCOUNT = "123456789012";
    private static final Instant NOW = Instant.parse("2026-11-27T05:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(1_800);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path directory;

    @Test void loadsTheRoleFileAgainAfterAtomicReplacementWithNoFallback() throws Exception {
        var path = directory.resolve("credentials.json");
        var provider = credentials(path, "api");
        var initial = binding("api");
        Files.write(path, JSON.writeValueAsBytes(initial));
        var first = provider.resolveCredentials();
        assertThat(first.accessKeyId()).isEqualTo(initial.get("accessKeyId"));
        assertThat(first.secretAccessKey()).isEqualTo(initial.get("secretAccessKey"));
        assertThat(first.sessionToken()).isEqualTo(initial.get("sessionToken"));
        assertThat(first.expirationTime()).contains(EXPIRES);

        var replacement = directory.resolve("replacement.json");
        var refreshed = binding("api");
        refreshed.put("sessionToken", "synthetic-rotated-session");
        Files.write(replacement, JSON.writeValueAsBytes(refreshed));
        Files.move(replacement, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        assertThat(provider.resolveCredentials().sessionToken()).isEqualTo("synthetic-rotated-session");

        Files.delete(path);
        assertUnavailable(provider);
    }

    @Test void rejectsAnotherRoleAndDoesNotFollowAFileSymlink() throws Exception {
        var path = directory.resolve("credentials.json");
        var otherRole = Files.write(directory.resolve("different.json"), JSON.writeValueAsBytes(binding("worker")));
        assertThat(credentials(otherRole, "worker").resolveCredentials().sessionToken()).isEqualTo("synthetic-session");
        assertUnavailable(credentials(otherRole, "api"));

        Files.createSymbolicLink(path, otherRole);
        assertUnavailable(credentials(path, "worker"));
    }

    @ParameterizedTest
    @MethodSource("invalidFields")
    void rejectsIncompleteExpiredOrUnrecognizedBindings(String field, Object value) throws Exception {
        var file = directory.resolve("credentials.json");
        var malformed = binding("api");
        if (value == null) malformed.remove(field);
        else malformed.put(field, value);
        Files.write(file, JSON.writeValueAsBytes(malformed));

        assertUnavailable(credentials(file, "api"));
    }

    private static Stream<Arguments> invalidFields() {
        return Stream.of(
                Arguments.of("schemaVersion", "unrecognized.v1"),
                Arguments.of("accountId", "123456789013"),
                Arguments.of("accountId", 123456789012L),
                Arguments.of("extra", "unknown"),
                Arguments.of("sessionToken", null),
                Arguments.of("sessionToken", ""),
                Arguments.of("accessKeyId", "lowercase-synthetic-id"),
                Arguments.of("secretAccessKey", "synthetic Secret with whitespace"),
                Arguments.of("expiresAt", null),
                Arguments.of("expiresAt", NOW.toString()),
                Arguments.of("expiresAt", NOW.plusSeconds(3_601).toString()),
                Arguments.of("expiresAt", "2026-11-27T05:30:00.000Z"),
                Arguments.of("expiresAt", "2026-11-27T14:30:00+09:00"),
                Arguments.of("expiresAt", "2026-02-30T05:30:00Z"));
    }

    @Test void rejectsDuplicateFieldsTrailingDocumentsAndFilesOverEightKibibytes() throws Exception {
        var file = directory.resolve("credentials.json");
        var provider = credentials(file, "api");
        String valid = JSON.writeValueAsString(binding("api"));
        for (String invalid : new String[] {
                valid.substring(0, valid.length() - 1) + ",\"role\":\"api\"}",
                valid + " {}",
                valid + " ".repeat(8193 - valid.length()) }) {
            Files.writeString(file, invalid);
            assertUnavailable(provider);
        }
    }

    private static Map<String, Object> binding(String role) {
        return new HashMap<>(Map.of("schemaVersion", "pinpop-youtube-dev-workload.v1", "role", role,
                "accountId", ACCOUNT, "accessKeyId", "TEMPORARYTESTKEY0001", "secretAccessKey", "synthetic-secret-key-for-a-test",
                "sessionToken", "synthetic-session", "expiresAt", EXPIRES.toString()));
    }

    private static YoutubeDevWorkloadCredentials credentials(Path file, String role) {
        return new YoutubeDevWorkloadCredentials(file, role, ACCOUNT, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static void assertUnavailable(YoutubeDevWorkloadCredentials provider) {
        assertThatThrownBy(provider::resolveCredentials).isInstanceOf(IllegalStateException.class)
                .hasMessage("YouTube development workload credentials unavailable").hasNoCause();
    }
}
