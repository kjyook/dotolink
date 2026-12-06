package com.pinpop.placeenrichment.bootstrap.database;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional capability only. Legacy readiness never requires the new migration. */
public final class NeutralEnrichmentCatalogReadiness {
    private static final String SQL=load();
    private final JdbcClient jdbc;
    public NeutralEnrichmentCatalogReadiness(JdbcClient jdbc) {this.jdbc=Objects.requireNonNull(jdbc);}
    public boolean isReady() {try {return queryReady();}catch(RuntimeException unavailable){return false;}}
    /** New V5 jobs require V40; legacy readers/workers still accept their exact V31/V33 catalog. */
    public boolean isCurrentParserReady() {
        try { return queryReady() && Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='40' AND success AND script='V40__support_naver_review_keyword_summaries_and_practical_details.sql' AND checksum=745434452)").query(Boolean.class).single()); }
        catch (RuntimeException unavailable) { return false; }
    }
    /** Optional absence is false; operational database failures must remain visible to readers. */
    public boolean queryReady() {return Boolean.TRUE.equals(jdbc.sql(SQL).query(Boolean.class).single());}
    private static String load() {
        try(var stream=NeutralEnrichmentCatalogReadiness.class.getResourceAsStream("/place-enrichment/neutral-v1/readiness.sql")) {
            if(stream==null)throw new IllegalStateException("neutral readiness resource missing");
            return new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }catch(IOException failure){throw new IllegalStateException("neutral readiness resource unavailable");}
    }
}
