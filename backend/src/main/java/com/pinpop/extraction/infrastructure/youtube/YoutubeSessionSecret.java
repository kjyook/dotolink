package com.pinpop.extraction.infrastructure.youtube;

import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Reads only the current version of one configured Secret. Errors carry no provider or secret data. */
public final class YoutubeSessionSecret implements Supplier<Optional<YoutubeSessionSecret.Version>> {
    public record Version(String generation, String metadataKey, YoutubeAskHttpExchange.Session session) {
        @Override public String toString() { return "YouTube session version"; }
    }

    private final SecretsManagerClient client;
    private final String arn;

    public YoutubeSessionSecret(SecretsManagerClient client, String arn) {
        this.client = client;
        this.arn = arn;
    }

    @Override public Optional<Version> get() {
        try {
            var response = client.getSecretValue(request -> request.secretId(arn).versionStage("AWSCURRENT"));
            if (!arn.equals(response.arn()) || !response.versionStages().contains("AWSCURRENT")) return Optional.empty();
            return decode(response.versionId(), response.secretString());
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    static Optional<Version> decode(String version, String wire) {
        if (version == null || !version.matches("[A-Za-z0-9-]{32,64}") || wire == null || wire.length() > 65_536) return Optional.empty();
        try {
            JsonNode root = YoutubeAskHttpExchange.JSON.readTree(wire);
            if (!(root instanceof ObjectNode secret)
                    || !Set.copyOf(secret.propertyNames()).equals(Set.of("metadataApiKey", "cookie", "context", "headers"))
                    || !(root.path("context") instanceof ObjectNode context)
                    || !(root.path("headers") instanceof ObjectNode headers)
                    || !root.path("cookie").isString() || !root.path("metadataApiKey").isString()) return Optional.empty();
            String key = root.path("metadataApiKey").asText();
            String cookie = root.path("cookie").asText();
            if (!key.matches("[A-Za-z0-9_-]{30,100}") || cookie.length() > 12_288) return Optional.empty();
            var values = new HashMap<String, String>();
            for (var field : headers.properties()) {
                if (!field.getValue().isString() || field.getValue().asText().length() > 2048) return Optional.empty();
                values.put(field.getKey(), field.getValue().asText());
            }
            return Optional.of(new Version(YoutubeRuntimeState.digest("version:" + version), key, new YoutubeAskHttpExchange.Session(cookie, context, values)));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

}
