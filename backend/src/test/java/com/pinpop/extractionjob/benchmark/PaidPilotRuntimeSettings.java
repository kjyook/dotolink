package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;

import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Closed configuration projection from the supervisor's captured private BIND. */
final class PaidPilotRuntimeSettings {
    static final Set<String> SECRET_PROPERTIES = Set.of(
            "PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID",
            "PINPOP_AUTH_BINDING_HMAC_KEYS", "PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1",
            "PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "PINPOP_AUTH_PII_KEYS", "PINPOP_AUTH_PII_ACTIVE_KID",
            "PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID",
            "EXTRACTION_JOBS_DATA_KEYRING", "EXTRACTION_JOBS_DIGEST_KEYRING",
            "PINPOP_PLACE_SAVE_PROOF_KEYS", "PINPOP_PLACE_SAVE_PROOF_ACTIVE_KID");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonNode targets;
    private final Map<String, String> providerKeys = new HashMap<>();
    private final Set<String> zeroHttp = new HashSet<>();
    private boolean capVerified, noOverage;
    PaidPilotRuntimeSettings(JsonNode binding) throws IOException {
        targets = binding.path("targets");
        exact(targets, "version", "campaign", "owners", "proofDirectory", "apiPort", "workerPort", "db", "rabbit", "secrets", "providerSettings");
        require(targets.path("version").asInt() == 1);
        UUID.fromString(text(targets, "campaign"));
        require(targets.path("owners").isArray() && targets.path("owners").size() == 12);
        require(port(targets, "apiPort") != port(targets, "workerPort"));
        var db = targets.path("db");
        exact(db, "port", "database", "role", "password", "identity", "systemIdentifier", "databaseOid");
        require(text(db, "database").equals("pinpop") && text(db, "role").equals("pinpop_auth_runtime")); port(db, "port");
        var rabbit = targets.path("rabbit");
        exact(rabbit, "port", "managementPort", "vhost", "username", "password", "identity");
        port(rabbit, "port"); port(rabbit, "managementPort"); require(text(rabbit, "vhost").equals("/"));
        exact(targets.path("secrets"), SECRET_PROPERTIES.toArray(String[]::new));
        var settings = targets.path("providerSettings"); exact(settings, "actorBuild", "actorMaxUsd", "model");
        require(text(settings, "actorBuild").matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                && text(settings, "model").equals(SourceContextProtocolV3.MODEL) && cap().signum() > 0);
        if (binding.path("role").asText().equals("worker")) {
            exact(binding.path("providers"), "apify", "gemini", "kakao");
            for (String provider : List.of("apify", "gemini", "kakao")) {
                JsonNode captured = JSON.readTree(text(binding.path("providers"), provider));
                exact(captured, "credential", "accountEvidence");
                providerKeys.put(provider, text(captured, "credential"));
                // The account verifier must validate this exact captured evidence before BIND.
                var evidence = captured.path("accountEvidence");
                require(evidence.isObject() && evidence.path("httpAdditionalChargeZeroVerified").isBoolean());
                if (evidence.path("httpAdditionalChargeZeroVerified").asBoolean()) zeroHttp.add(provider);
                else require(provider.equals("gemini") && evidence.path("profile").asText().equals(PaidPilotGeminiBilling.PROFILE)
                        && modelBillingSupported());
                if (provider.equals("apify")) {
                    capVerified = evidence.path("actorHardCapVerified").isBoolean() && evidence.path("actorHardCapVerified").asBoolean();
                    noOverage = evidence.path("actorNoOverageVerified").isBoolean() && evidence.path("actorNoOverageVerified").asBoolean();
                }
            }
        } else require(binding.path("providers").isObject() && binding.path("providers").isEmpty());
    }
    JsonNode targets() { return targets; }
    Map<String, String> providerKeys() { return Map.copyOf(providerKeys); }
    private static boolean modelBillingSupported() {
        return SourceContextProtocolV3.MODEL.equals("gemini-3.5-flash-lite")
                && com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol.MAX_OUTPUT_TOKENS == 8192;
    }
    PaidPilotAcquisitionPolicy.Billing billing() { return new PaidPilotAcquisitionPolicy.Billing(zeroHttp, capVerified, noOverage); }
    BigDecimal cap() { return new BigDecimal(targets.path("providerSettings").path("actorMaxUsd").asText()); }
    String build() { return targets.path("providerSettings").path("actorBuild").asText(); }
    List<UUID> owners() {
        var result = new ArrayList<UUID>(); targets.path("owners").forEach(value -> result.add(UUID.fromString(value.asText())));
        if (new HashSet<>(result).size() != 12) throw new IllegalStateException("pilot owners differ"); return List.copyOf(result);
    }
    Map<String, Object> properties(boolean worker) throws IOException {
        var result = new LinkedHashMap<String, Object>();
        result.put("server.address", "127.0.0.1"); result.put("server.port", port(targets, worker ? "workerPort" : "apiPort"));
        result.put("spring.main.banner-mode", "off"); result.put("logging.level.root", "OFF");
        result.put("pinpop.auth.enabled", true); result.put("pinpop.auth.serving-enabled", !worker);
        result.put("pinpop.auth.operations-enabled", false); result.put("pinpop.auth.kakao.unlink-ingress-enabled", false);
        result.put("PINPOP_KAKAO_LOGIN_ENABLED", false); result.put("PINPOP_KAKAO_SYNC_ENABLED", false); result.put("PINPOP_NATIVE_AUTH_ENABLED", false);
        // Serving auth also constructs account withdrawal. That unrelated provider
        // is blocked by the required API hook, and receives no real Admin credential.
        if (!worker) result.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "pilot-disabled-account-unlink");
        result.put("PINPOP_AUTH_TERMS_VERSION", "pilot-terms-v1"); result.put("PINPOP_AUTH_PRIVACY_VERSION", "pilot-privacy-v1");
        result.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:" + port(targets, "apiPort"));
        var db = targets.path("db");
        result.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:" + port(db, "port") + "/pinpop");
        result.put("pinpop.auth.db.username", "pinpop_auth_runtime"); result.put("pinpop.auth.db.password", text(db, "password"));
        for (String key : SECRET_PROPERTIES) result.put(key, text(targets.path("secrets"), key));
        var rabbit = targets.path("rabbit");
        result.put("PINPOP_RABBITMQ_HOST", "127.0.0.1"); result.put("PINPOP_RABBITMQ_PORT", port(rabbit, "port"));
        result.put("PINPOP_RABBITMQ_VHOST", "/"); result.put("PINPOP_RABBITMQ_USERNAME", text(rabbit, "username"));
        result.put("PINPOP_RABBITMQ_PASSWORD", text(rabbit, "password")); result.put("PINPOP_RABBITMQ_TLS_ENABLED", false);
        result.put("pinpop.extraction-jobs.enabled", true); result.put("pinpop.extraction-jobs.accepting-enabled", !worker);
        result.put("pinpop.extraction-jobs.worker-enabled", worker); result.put("pinpop.extraction-jobs.delivery-enabled", true);
        result.put("pinpop.extraction-jobs.push-enabled", false); result.put("pinpop.extraction-jobs.retention-authorized", true);
        result.put("pinpop.extraction-jobs.retention-profile", "private-extraction-result-24h-v1");
        result.put("pinpop.paid-extraction.enabled", true); result.put("pinpop.provider-concurrency.mode", "provider-scoped");
        result.put("pinpop.placeresolution.enabled", true); result.put("pinpop.placeresolution.quality-enabled", true);
        result.put("pinpop.placeresolution.source-context-cache.enabled", true); result.put("pinpop.placeresolution.manual-search-enabled", false);
        result.put("pinpop.saved-place-card.enabled", false);
        result.put("pinpop.extraction.providers-enabled", worker); result.put("pinpop.extraction.apify.enabled", worker);
        result.put("pinpop.modelinference.enabled", worker); result.put("pinpop.placeresolution.kakao.enabled", worker);
        if (worker) {
            result.put("pinpop.extraction.apify.api-token", providerKeys.get("apify"));
            result.put("pinpop.extraction.apify.actor-build", build()); result.put("pinpop.extraction.apify.max-total-charge-usd", cap());
            result.put("pinpop.modelinference.gemini.api-key", providerKeys.get("gemini"));
            result.put("pinpop.modelinference.gemini.base-uri", "https://generativelanguage.googleapis.com");
            result.put("pinpop.placeresolution.kakao.rest-api-key", providerKeys.get("kakao"));
        }
        return result;
    }
    static String text(JsonNode object, String key) throws IOException {
        var value = object.path(key); require(value.isString() && !value.asText().isBlank()); return value.asText();
    }
    static int port(JsonNode object, String key) throws IOException {
        var value = object.path(key); require(value.isIntegralNumber() && value.asInt() > 1024 && value.asInt() <= 65535); return value.asInt();
    }
    static void exact(JsonNode value, String... fields) throws IOException {
        var names = new HashSet<String>(); value.properties().forEach(entry -> names.add(entry.getKey()));
        require(value.isObject() && names.equals(Set.of(fields)));
    }
    static void require(boolean value) throws IOException { if (!value) throw new IOException("pilot runtime binding differs"); }
    @Override public String toString() { return "PaidPilotRuntimeSettings[redacted]"; }
}
