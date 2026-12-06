package com.pinpop.myhome.bootstrap;

import java.nio.charset.StandardCharsets;
import com.pinpop.myhome.domain.HomeCatalog;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact physical schema, including every column, FK, CHECK and index, plus release readiness.
 * Exactly two complete states are ready: a successful V43 with no V58 history row, the v3 release and catalog-v43,
 * or a successful V58 with the v4 release and catalog-v58. A failed V58 row is neither.
 */
public final class MyHomeCatalogReadiness {
    private final JdbcClient jdbc;
    public MyHomeCatalogReadiness(JdbcClient jdbc) { this.jdbc = jdbc; }
    public boolean isReady() {
        try {
            if (!catalog(HomeCatalog.Contract.V3, 23, 21) || !catalog(HomeCatalog.Contract.V4, 29, 27)) return false;
            boolean v43 = jdbc.sql("SELECT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='43' AND success)").query(Boolean.class).single();
            // Any V58 row (including a failed one) leaves the v3 state; only a successful one enters v4.
            String v58 = jdbc.sql("SELECT CASE WHEN NOT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='58') THEN 'absent'"
                + " WHEN (SELECT bool_and(success) FROM public.flyway_schema_history WHERE version='58') THEN 'applied' ELSE 'failed' END")
                .query(String.class).single();
            if (!v43 || v58.equals("failed")) return false;
            boolean upgraded = v58.equals("applied");
            String actual = String.join("\n", jdbc.sql(resource("catalog-query.sql")).query(String.class).list()) + "\n";
            return actual.equals(resource(upgraded ? "catalog-v58.txt" : "catalog-v43.txt")) && jdbc.sql("""
                SELECT (SELECT count(*) = 1 FROM pinpop.myhome_release WHERE singleton
                  AND catalog_version=:catalog AND economy_version='acorn-v1'
                  AND cutover_at IS NOT NULL AND cutover_at <= clock_timestamp() AND isfinite(cutover_at)
                  AND isfinite(quest_policy_started_at))
                  AND NOT EXISTS (SELECT 1 FROM pinpop.myhome_account WHERE
                    resting IS NOT NULL OR lighting IS NOT NULL OR greenery IS NOT NULL OR shelf IS NOT NULL OR floor IS NOT NULL)
                """).param("catalog", upgraded ? "my-home-v4" : "my-home-v3").query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }
    private static boolean catalog(HomeCatalog.Contract contract, int items, int purchasable) {
        return contract.items().size() == items && contract.ownedLimit() == items
            && contract.items().stream().map(HomeCatalog.Item::id).distinct().count() == items
            && contract.items().stream().map(HomeCatalog.Item::offerVersion).distinct().count() == items
            && contract.items().stream().filter(HomeCatalog.Item::purchasable).count() == purchasable
            && HomeCatalog.STARTER_IDS.equals(Set.of("body.acorn", "theme.cozy"));
    }
    private static String resource(String name) {
        try (var stream = MyHomeCatalogReadiness.class.getResourceAsStream("/myhome/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing home catalog contract");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) { throw new IllegalStateException("Unavailable home catalog contract"); }
    }
}
