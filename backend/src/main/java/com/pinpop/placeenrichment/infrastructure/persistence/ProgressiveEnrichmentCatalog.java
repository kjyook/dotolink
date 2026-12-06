package com.pinpop.placeenrichment.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

final class ProgressiveEnrichmentCatalog {
    static final String POLICY = "progressive.v1";
    static final String VISIBLE_PHOTOS = """
        join lateral (
          select image_id, image_run_id run_id, display_order
          from pinpop.shared_place_photo_publications where root_id=r.id and not baseline
          union all
          select image_id,run_id,display_order
          from pinpop.shared_place_image_memberships where run_id=r.current_image_run_id
            and not exists(select 1 from pinpop.shared_place_photo_publications where root_id=r.id and not baseline)
        ) m on true
        """;
    static final String LEGACY_PHOTOS =
        "join pinpop.shared_place_image_memberships m on m.run_id=r.current_image_run_id";

    private ProgressiveEnrichmentCatalog() {}

    static boolean available(JdbcClient jdbc) {
        return jdbc.sql("""
            with relations as (
              select oid,relkind,relpersistence from pg_class where relnamespace='pinpop'::regnamespace
                and relname in ('shared_place_publication_jobs','shared_place_text_publications',
                                'shared_place_text_memberships','shared_place_photo_publications')
            )
            select (select count(*) from public.flyway_schema_history where version='62') history,
              exists(select 1 from public.flyway_schema_history where version='62' and success
                and script='V62__add_progressive_place_enrichment.sql' and checksum=-1521156948) installed,
              (select count(*) from relations) present,
              (select count(*) from relations where relkind='r' and relpersistence='p'
                and has_table_privilege(current_user,oid,'SELECT')
                and has_table_privilege(current_user,oid,'INSERT')
                and has_table_privilege(current_user,oid,'DELETE')) usable
            """).query((row,unused)-> {
                int migrations=row.getInt("history");
                int present=row.getInt("present");
                if(migrations==0 && present==0) return false;
                if(migrations!=1 || !row.getBoolean("installed") || present!=4 || row.getInt("usable")!=4) {
                    throw new IllegalStateException("progressive publication catalog unavailable");
                }
                return true;
            }).single();
    }
}
