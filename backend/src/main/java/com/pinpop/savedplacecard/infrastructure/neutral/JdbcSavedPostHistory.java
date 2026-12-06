package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.savedplacecard.application.port.out.neutral.SavedPostHistoryRows;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/** Computes membership, counts and keysets from the same owner-local read snapshot. */
public final class JdbcSavedPostHistory implements SavedPostHistoryRows {
    // A policy workload limit, not a result limit. Exceeding it fails closed without serving a partial history.
    private static final int MAX_RIGHTS_BUNDLES = 256;
    private static final String CANDIDATES = """
            with matches as (
              select platform, identity_key
              from jsonb_to_recordset(cast(:identities as jsonb)) as k(platform text, identity_key text)
            ), candidates as not materialized (
              select source.id source_id, source.platform, source.preview_url, source.preview_observed_at,
                     source.retention_class, source.user_id, link.linked_at, link.source_context_snapshot_id,
                     link.source_place_context_id, card.id card_id, card.place_origin, card.data_epoch,
                     card.neutral_place_id, card.neutral_observation_id, card.neutral_rights_id,
                     card.user_confirmed_name, card.user_confirmed_address,
                     case when source.platform='INSTAGRAM' then source.normalized_url
                          else source.source_event_key end as identity_key
              from pinpop.user_place_card_sources link
              join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
              join pinpop.user_place_cards card on card.id=link.card_id and card.user_id=link.user_id
              join pinpop.auth_users u on u.id=link.user_id and u.status='ACTIVE'
              where link.user_id=:owner and card.storage_state='ACTIVE'
                and (source.platform='INSTAGRAM' or (:tiktok and source.platform='TIKTOK'))
                and (source.data_epoch is null or source.data_epoch=:epoch)
                and (link.data_epoch is null or link.data_epoch=:epoch)
                and (card.place_origin='USER_CONFIRMED' and (card.data_epoch is null or card.data_epoch=:epoch)
                  or card.place_origin='NAVER' and card.data_epoch=:epoch
                    and link.data_epoch=:epoch and link.neutral_observation_id is not null)
                and (cast(:source as uuid) is null or source.id=:source)
                and (not :matching or exists (
                  select 1 from matches m where m.platform=source.platform and
                    m.identity_key=case when source.platform='INSTAGRAM' then source.normalized_url
                                      else source.source_event_key end))
            ), naver_cards as (
              select distinct card_id, user_id, neutral_rights_id, neutral_observation_id
              from candidates where place_origin='NAVER'
            ), link_observations as (
              select card.card_id, link.neutral_rights_id rights_id,
                     (o.rights_id=link.neutral_rights_id and %s) covered
              from naver_cards card join pinpop.user_place_card_sources link
                on link.user_id=card.user_id and link.card_id=card.card_id and link.place_origin='NAVER'
                and link.neutral_observation_id is not null
              left join pinpop.place_observations o on o.id=link.neutral_observation_id
                and o.owner_id=link.user_id and o.data_epoch=link.data_epoch and link.data_epoch=:epoch
              left join pinpop.place_observation_rights r on r.id=link.neutral_rights_id
                and r.owner_id=link.user_id and r.data_epoch=link.data_epoch
              where o.evidence_kind is distinct from 'NAVER_BOOKMARK'
                 or card.neutral_observation_id=link.neutral_observation_id
            )
            """.formatted(NeutralStoredRights.coverageSql("o", "r.bindings"));

    private static final String RIGHTS = """
            , needed as (
              select neutral_rights_id rights_id from naver_cards
              union select rights_id from link_observations
            )
            select distinct r.bindings::text bindings, r.binding_digest
            from needed join pinpop.place_observation_rights r on r.id=needed.rights_id
            where r.owner_id=:owner and r.data_epoch=:epoch
            limit :max_bundles
            """;

    private static final String ELIGIBLE = """
            , authorized as (
              select r.id, r.bindings from pinpop.place_observation_rights r
              join jsonb_to_recordset(cast(:authorized as jsonb)) as a(bindings text, digest text)
                on r.bindings::text=a.bindings and encode(r.binding_digest,'hex')=a.digest
              where r.owner_id=:owner and r.data_epoch=:epoch
            ), eligible as not materialized (
              select c.*, coalesce(o.name,c.user_confirmed_name) display_name,
                     coalesce(o.road_address,o.lot_address,c.user_confirmed_address) address
              from candidates c
              left join pinpop.place_identities i on i.id=c.neutral_place_id
                and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
              left join pinpop.place_observations o on o.id=c.neutral_observation_id
                and o.place_id=i.id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
              left join authorized a on a.id=o.rights_id and a.id=c.neutral_rights_id
              where (c.place_origin='USER_CONFIRMED' and c.user_confirmed_name is not null)
                 or (c.place_origin='NAVER' and i.status is not null and a.id is not null and %s
                     and not exists (
                       select 1 from link_observations l
                       where l.card_id=c.card_id and (l.covered is not true or not exists (
                         select 1 from authorized ar where ar.id=l.rights_id))))
            ), posts as (
              select source_id, platform, max(linked_at) last_linked_at, count(*) saved_place_count,
                     max(preview_url) filter (where retention_class='PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'
                       and preview_observed_at is not null) thumbnail_url
              from eligible group by source_id, platform
            )
            """.formatted(NeutralStoredRights.coverageSql("o", "a.bindings"));

    private static final String POST_TITLE = """
            left join lateral (
              select snapshot.source_presentation #>> '{title,value}' as title
              from eligible e
              join pinpop.source_place_contexts context
                on context.source_context_snapshot_id=e.source_context_snapshot_id
                and context.place_context_id=e.source_place_context_id
              join pinpop.source_context_snapshots snapshot on snapshot.id=context.source_context_snapshot_id
              where e.source_id=p.source_id and p.platform='INSTAGRAM'
                and snapshot.source_presentation->>'status'='AVAILABLE'
                and jsonb_typeof(snapshot.source_presentation #> '{title,value}')='string'
              order by e.linked_at desc, e.card_id desc
              limit 1
            ) presentation on true
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcSavedPostHistory(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<Post> list(Scope scope, Position after, int limit, Rights rights) {
        String sql = """
                select p.*, presentation.title
                from (select * from posts
                  where (not :continued or (last_linked_at,source_id)<(:after_at,:after_id))
                  order by last_linked_at desc, source_id desc limit :limit) p
                """ + POST_TITLE + " order by p.last_linked_at desc, p.source_id desc";
        return page(statement(scope, null, List.of(), rights, sql), after, limit).query(JdbcSavedPostHistory::post).list();
    }

    @Override
    public Optional<Detail> detail(Scope scope, UUID sourceId, Position after, int limit, Rights rights) {
        var query = new Read(scope, sourceId, List.of(), rights);
        Optional<Post> post = query.select("select p.*, presentation.title from posts p " + POST_TITLE)
                .query(JdbcSavedPostHistory::post).optional();
        return post.map(value -> new Detail(value, page(query.select("""
                select card_id, display_name, address, linked_at from eligible
                where (not :continued or (linked_at,card_id)<(:after_at,:after_id))
                order by linked_at desc, card_id desc limit :limit
                """), after, limit).query((row, index) -> new Place(row.getObject("card_id", UUID.class),
                        row.getString("display_name"), row.getString("address"),
                        row.getObject("linked_at", OffsetDateTime.class).toInstant())).list()));
    }

    @Override
    public Map<SourceIdentity, UUID> match(Scope scope, List<SourceIdentity> identities, Rights rights) {
        if (identities.isEmpty()) return Map.of();
        var found = new HashMap<SourceIdentity, UUID>();
        statement(scope, null, identities, rights, "select distinct platform, identity_key, source_id from eligible")
                .query((row, index) -> Map.entry(new SourceIdentity(Platform.valueOf(row.getString("platform")),
                        row.getString("identity_key")), row.getObject("source_id", UUID.class)))
                .list().forEach(entry -> {
                    if (found.putIfAbsent(entry.getKey(), entry.getValue()) != null) {
                        throw new IllegalStateException("ambiguous saved source identity");
                    }
                });
        return Map.copyOf(found);
    }

    private JdbcClient.StatementSpec statement(Scope scope, UUID source, List<SourceIdentity> ids, Rights rights, String query) {
        return new Read(scope, source, ids, rights).select(query);
    }

    private final class Read {
        private final Scope scope;
        private final UUID sourceId;
        private final String identities;
        private final boolean matching;
        private final String authorized;

        Read(Scope scope, UUID sourceId, List<SourceIdentity> matches, Rights rights) {
            this.scope = scope;
            this.sourceId = sourceId;
            this.matching = !matches.isEmpty();
            this.identities = json.writeValueAsString(matches.stream()
                    .map(value -> Map.of("platform", value.platform().name(), "identity_key", value.key())).toList());
            var bundles = base(CANDIDATES + RIGHTS).param("max_bundles", MAX_RIGHTS_BUNDLES + 1)
                    .query((row, index) -> new Bundle(row.getString("bindings"), row.getBytes("binding_digest"))).list();
            if (bundles.size() > MAX_RIGHTS_BUNDLES) throw new IllegalStateException("history rights scope exceeds bounds");
            var permitted = new ArrayList<Map<String, String>>();
            for (var bundle : bundles) {
                if (permit(scope, bundle, rights)) {
                    permitted.add(Map.of("bindings", bundle.bindings,
                            "digest", java.util.HexFormat.of().formatHex(bundle.digest)));
                }
            }
            this.authorized = json.writeValueAsString(permitted);
        }

        JdbcClient.StatementSpec select(String tail) {
            return base(CANDIDATES + ELIGIBLE + tail).param("authorized", authorized);
        }

        private JdbcClient.StatementSpec base(String sql) {
            return jdbc.sql(sql).param("owner", scope.owner()).param("epoch", scope.epoch())
                    .param("tiktok", scope.includeTikTok()).param("source", sourceId)
                    .param("identities", identities).param("matching", matching);
        }
    }

    private static boolean permit(Scope scope, Bundle bundle, Rights rights) {
        try {
            var values = NeutralStoredRights.parse(bundle.bindings, bundle.digest);
            return !values.isEmpty() && rights.test(scope, values);
        } catch (com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable invalid) {
            return false;
        }
    }

    private static JdbcClient.StatementSpec page(JdbcClient.StatementSpec statement, Position after, int limit) {
        if (limit < 1 || limit > 21) throw new IllegalArgumentException("invalid history page limit");
        return statement.param("continued", after != null)
                .param("after_at", after == null ? null : OffsetDateTime.ofInstant(after.time(), ZoneOffset.UTC))
                .param("after_id", after == null ? null : after.id()).param("limit", limit);
    }

    private static Post post(ResultSet row, int index) throws SQLException {
        return new Post(row.getObject("source_id", UUID.class), Platform.valueOf(row.getString("platform")),
                row.getString("title"), row.getString("thumbnail_url"),
                row.getObject("last_linked_at", OffsetDateTime.class).toInstant(), row.getLong("saved_place_count"));
    }

    private record Bundle(String bindings, byte[] digest) { }
}
