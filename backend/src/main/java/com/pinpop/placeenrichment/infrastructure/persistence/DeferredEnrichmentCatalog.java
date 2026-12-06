package com.pinpop.placeenrichment.infrastructure.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Shared SQL resource for the exact V51 admission and retention catalog check. */
final class DeferredEnrichmentCatalog {
    private static final String QUERY = load();

    private DeferredEnrichmentCatalog() {}

    static boolean matches(JdbcClient jdbc) {
        return Boolean.TRUE.equals(jdbc.sql(QUERY).query(Boolean.class).single());
    }

    private static String load() {
        try (var stream = DeferredEnrichmentCatalog.class.getResourceAsStream("/place-enrichment/shared-v3/catalog.sql")) {
            if (stream == null) throw new IllegalStateException("deferred catalog missing");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("deferred catalog unavailable", failure);
        }
    }
}
