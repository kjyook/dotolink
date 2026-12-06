package com.pinpop.placeimage.bootstrap.database;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional capability only. Legacy readiness never requires the new migration. */
public final class NeutralImageDatabaseReadiness {
    private static final String SQL=load();
    private final JdbcClient jdbc;
    public NeutralImageDatabaseReadiness(JdbcClient jdbc) {this.jdbc=Objects.requireNonNull(jdbc);}
    public boolean isReady() {try {return queryReady();}catch(RuntimeException unavailable){return false;}}
    public boolean queryReady(){return Boolean.TRUE.equals(jdbc.sql(SQL).query(Boolean.class).single());}
    private static String load() {
        try(var stream=NeutralImageDatabaseReadiness.class.getResourceAsStream("/placeimage/neutral-v1/readiness.sql")) {
            if(stream==null)throw new IllegalStateException("neutral readiness resource missing");
            return new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }catch(IOException failure){throw new IllegalStateException("neutral readiness resource unavailable");}
    }
}
