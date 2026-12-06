package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Real Native issuance/confirmation; never an authentication bypass or production principal. */
final class ComparisonNativeSessions {
    private static final ObjectMapper JSON = new ObjectMapper();
    static void initialize(ConfigurableApplicationContext context, HttpClient client, int port,
            List<UUID> owners, JsonNode paths) throws Exception {
        ComparisonRuntimeSettings.require(paths.isArray() && paths.size() == 12);
        JdbcClient jdbc = context.getBean(JdbcClient.class);
        var issuer = context.getBean(IssueSessionUseCase.class); var crypto = context.getBean(AuthCryptoPort.class);
        Set<Path> unique = new HashSet<>();
        for (int slot = 0; slot < owners.size(); slot++) {
            UUID owner = owners.get(slot); Path path = Path.of(paths.get(slot).asText());
            ComparisonRuntimeSettings.require(unique.add(path));
            JsonNode state = JSON.readTree(ComparisonRuntime.privateBytes(path, 16384));
            ComparisonRuntimeSettings.require(state.path("ownerId").asText().equals(owner.toString()));
            int eligible = jdbc.sql("""
                select count(*) from pinpop.auth_users u where u.id=:owner and u.status='ACTIVE'
                and exists (select 1 from pinpop.auth_policy_acceptances p where p.user_id=u.id
                  and p.terms_version='pilot-terms-v1' and p.privacy_version='pilot-privacy-v1')
                """).param("owner", owner).query(Integer.class).single();
            ComparisonRuntimeSettings.require(eligible == 1);
            if (state.path("version").asInt() == 1) {
                // Manual provider rebind retains this exact Native session. Refresh belongs
                // to the existing Node helper; never create another session to reset limits.
                ComparisonRuntimeSettings.require(state.path("refreshInFlight").isBoolean() && !state.path("refreshInFlight").asBoolean());
                UUID id = UUID.fromString(state.path("sessionId").asText());
                verifyActive(jdbc, owner, id); continue;
            }
            ComparisonRuntimeSettings.exact(state, "version", "ownerId", "issueInFlight");
            ComparisonRuntimeSettings.require(state.path("version").asInt() == 0 && state.path("issueInFlight").isBoolean()
                    && !state.path("issueInFlight").asBoolean());
            ComparisonRuntimeSettings.require(jdbc.sql("select count(*) from pinpop.auth_sessions where user_id=:owner")
                    .param("owner", owner).query(Integer.class).single() == 0);
            replace(path, Map.of("version", 0, "ownerId", owner.toString(), "issueInFlight", true));
            var grant = issuer.issue(new IssueSessionUseCase.IssueSessionCommand(owner, IssueSessionUseCase.Channel.NATIVE, false));
            var confirm = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/native-sessions/confirm"))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + grant.accessToken())
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            ComparisonRuntimeSettings.require(confirm.statusCode() == 204 && confirm.headers().allValues("Set-Cookie").isEmpty());
            UUID id = jdbc.sql("""
                select s.id from pinpop.auth_sessions s join pinpop.auth_access_credentials a on a.session_id=s.id
                where a.credential_hmac=:digest and s.user_id=:owner
                """).param("owner", owner).param("digest", crypto.credentialCandidates(AuthCryptoPort.CredentialKind.ACCESS,
                    grant.accessToken()).getFirst().digest()).query(UUID.class).single();
            verifyActive(jdbc, owner, id);
            var me = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/me"))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + grant.accessToken()).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            ComparisonRuntimeSettings.require(me.statusCode() == 200 && me.body().length < 16384);
            JsonNode body = JSON.readTree(me.body());
            ComparisonRuntimeSettings.require(body.path("policyAcceptanceRequired").isBoolean() && !body.path("policyAcceptanceRequired").asBoolean());
            var next = new LinkedHashMap<String, Object>(); next.put("version", 1); next.put("ownerId", owner.toString());
            next.put("sessionId", id.toString()); next.put("accessToken", grant.accessToken()); next.put("accessExpiresAt", grant.accessExpiresAt().toString());
            next.put("refreshToken", grant.refreshToken()); next.put("refreshIdleExpiresAt", grant.refreshIdleExpiresAt().toString());
            next.put("sessionAbsoluteExpiresAt", grant.sessionAbsoluteExpiresAt().toString()); next.put("refreshInFlight", false);
            replace(path, next);
        }
    }
    private static void verifyActive(JdbcClient jdbc, UUID owner, UUID session) throws IOException {
        int count = jdbc.sql("""
            select count(*) from pinpop.auth_sessions where id=:id and user_id=:owner and client_kind='NATIVE'
              and status='ACTIVE' and absolute_expires_at > transaction_timestamp() and idle_expires_at > transaction_timestamp()
            """).param("id", session).param("owner", owner).query(Integer.class).single();
        ComparisonRuntimeSettings.require(count == 1);
    }
    private static void replace(Path target, Map<String, ?> value) throws IOException {
        ComparisonRuntime.privateBytes(target, 16384);
        Path temporary = Files.createTempFile(target.getParent(), ".session-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = ByteBuffer.wrap(JSON.writeValueAsBytes(value)); while (bytes.hasRemaining()) file.write(bytes); file.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (var parent = FileChannel.open(target.getParent(), StandardOpenOption.READ)) { parent.force(true); }
        } finally { Files.deleteIfExists(temporary); }
    }
    private ComparisonNativeSessions() { }
}
