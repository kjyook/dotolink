package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.out.persistence.OperatorPhotoRepairStore;

import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Root;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentPolicy;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

public final class JdbcOperatorPhotoRepairStore implements OperatorPhotoRepairStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RECEIPTS = "pinpop.operator_photo_repair_receipts";
    private static final String ACTIVE_CARD = """
        select 1 from pinpop.place_identities i
        join pinpop.user_place_cards c on c.neutral_place_id=i.id
            and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
        where i.data_epoch=:epoch and i.public_place_id=%s and c.storage_state='ACTIVE'
        """;

    private final JdbcClient jdbc;
    private final JdbcSharedEnrichmentStore shared;

    public JdbcOperatorPhotoRepairStore(JdbcClient jdbc, JdbcSharedEnrichmentStore shared) {
        this.jdbc = jdbc;
        this.shared = shared;
    }

    @Override public boolean schemaReady() {
        if (!jdbc.sql("select to_regclass(:relation) is not null")
                .param("relation", RECEIPTS).query(Boolean.class).single()) return false;
        return jdbc.sql("""
            select (select count(*) from public.flyway_schema_history where version='47')=1
                and exists(select 1 from public.flyway_schema_history where version='47' and success and checksum=632595418
                and script='V47__add_operator_photo_repair_receipts.sql')
                and has_table_privilege(current_user,:relation,'SELECT')
                and has_table_privilege(current_user,:relation,'INSERT')
                and has_table_privilege(current_user,:relation,'DELETE')
            """).param("relation", RECEIPTS).query(Boolean.class).single();
    }

    @Override public Instant clock() {
        return jdbc.sql("select clock_timestamp()").query(OffsetDateTime.class).single().toInstant();
    }

    @Override public Optional<UUID> currentEpoch() {
        return jdbc.sql("select epoch from pinpop.place_runtime_state where singleton and contract_profile='NAVER_V1'")
                .query(UUID.class).optional();
    }

    @Override public boolean activeAccount(UUID actor) {
        return jdbc.sql("select exists(select 1 from pinpop.auth_users where id=:actor and status='ACTIVE')")
                .param("actor", actor).query(Boolean.class).single();
    }

    @Override public boolean hasActiveCard(UUID epoch, UUID place) {
        return jdbc.sql("select exists(" + ACTIVE_CARD.formatted(":place") + ")")
                .param("epoch", epoch).param("place", place).query(Boolean.class).single();
    }

    @Override public List<Root> savedRoots(UUID epoch, UUID after, int limit) {
        return jdbc.sql("""
            select r.* from pinpop.shared_place_enrichment_roots r
            join pinpop.shared_place_enrichment_snapshots s on s.id=r.current_snapshot_id
                and s.root_id=r.id and s.incarnation_id=r.incarnation_id
            where r.service_data_epoch=:epoch and r.algorithm_version=:algorithm
                and r.suppressed_at is null and s.fresh_until>transaction_timestamp()
                and (s.display_until is null or s.display_until>transaction_timestamp())
                and s.graph->>'status' in ('READY','PARTIAL')
                and nullif(btrim(s.graph #>> '{description,text}'), '') is not null
                and (cast(:after as uuid) is null or r.public_place_id>cast(:after as uuid))
                and exists (%s)
            order by r.public_place_id limit :limit
            """.formatted(ACTIVE_CARD.formatted("r.public_place_id")))
                .param("epoch", epoch).param("algorithm", SharedEnrichmentPolicy.ALGORITHM)
                .param("after", after, Types.OTHER).param("limit", limit).query(shared::root).list();
    }

    @Override public DescriptionState descriptionState(Root root, List<SharedEnrichmentSourceProfile> profiles,
            Instant now) {
        if (!shared.repairTextCurrent(root, profiles, now, true)) return DescriptionState.UNAVAILABLE;
        return shared.hasDisplayablePhotos(root, profiles, now) ? DescriptionState.HAS_PHOTOS : DescriptionState.PRESENT;
    }

    @Override public Optional<Receipt> receipt(UUID actor, String key) {
        return jdbc.sql("""
            select selection_digest, results::text from pinpop.operator_photo_repair_receipts
            where operator_id=:actor and request_key=:key
            """).param("actor", actor).param("key", key)
                .query((row, index) -> new Receipt(row.getString(1),
                        List.copyOf(Arrays.asList(JSON.readValue(row.getString(2), StoredResult[].class))))).optional();
    }

    @Override public void record(UUID actor, String key, String digest, Instant now, Instant expires,
            List<StoredResult> results) {
        jdbc.sql("""
            insert into pinpop.operator_photo_repair_receipts
                (operator_id, request_key, selection_digest, processed_at, expires_at, results)
            values (:actor,:key,:digest,:now,:expires,cast(:results as jsonb))
            """).param("actor", actor).param("key", key).param("digest", digest)
                .param("now", now.atOffset(ZoneOffset.UTC)).param("expires", expires.atOffset(ZoneOffset.UTC))
                .param("results", JSON.writeValueAsString(results)).update();
    }

    public int deleteExpired() {
        if (!schemaReady()) return 0;
        boolean ownsCleanup = jdbc.sql("""
            select pg_try_advisory_xact_lock(hashtextextended('pinpop.operator-photo-repair-cleanup.v1',0))
            """).query(Boolean.class).single();
        if (!ownsCleanup) return 0;
        return jdbc.sql("""
            with expired as (
                select operator_id,request_key from pinpop.operator_photo_repair_receipts
                where expires_at<=clock_timestamp() order by expires_at,operator_id,request_key limit 100
            )
            delete from pinpop.operator_photo_repair_receipts r using expired e
            where r.operator_id=e.operator_id and r.request_key=e.request_key
            """).update();
    }
}
