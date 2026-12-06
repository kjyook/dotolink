package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.placeidentity.application.port.in.NaverBookmarkRightsProfile;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase.State;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase.Claims;
import com.pinpop.savedplacecard.application.port.out.BookmarkDirectSaveStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

/** Writes only Bookmark evidence and the existing owner card identity. */
public final class JdbcBookmarkDirectSaveStore implements BookmarkDirectSaveStore {
    private static final String SCHEMA = "naver-bookmark-direct-save.v1";
    private final JdbcClient jdbc;
    private final JdbcNeutralPlacePersistenceStore neutral;
    private final NeutralPlaceAccessUseCase access;
    private final NaverBookmarkRightsUseCase rights;

    public JdbcBookmarkDirectSaveStore(JdbcClient jdbc, NeutralPlaceAccessUseCase access, NaverBookmarkRightsUseCase rights) {
        this.jdbc = jdbc;
        this.neutral = new JdbcNeutralPlacePersistenceStore(jdbc);
        this.access = access;
        this.rights = rights;
    }

    @Override public State lockRights(String revision) { return rights.lockForSave(revision); }
    @Override public Instant now() { return neutral.now(); }

    @Override public void lockOwner(UUID owner) {
        try { neutral.lockOwner(owner); }
        catch (com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Rejected failure) {
            throw new Rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);
        }
    }

    @Override public void lockIdentity(Claims claims) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.naver-bookmark-sid.v1:' || :sid, 0))")
                .param("sid", claims.sid()).query((row, index) -> 1).single();
        try { neutral.lockPublicPlaces(List.of(identity(claims))); }
        catch (com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Rejected conflict) {
            throw new Rejected(Code.IDENTITY_CONFLICT);
        }
    }

    @Override public Optional<Receipt> receipt(UUID owner, byte[] keyDigest) {
        return jdbc.sql("""
                select q.data_epoch,q.bookmark_policy_revision,q.request_fingerprint,result.card_id,
                       i.public_place_id,result.revision,result.outcome
                from pinpop.saved_place_card_batch_requests q
                join pinpop.saved_place_card_batch_results result on result.request_id=q.id and result.user_id=q.user_id
                join pinpop.user_place_cards c on c.id=result.card_id and c.user_id=q.user_id and c.data_epoch=q.data_epoch
                join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
                where q.user_id=:owner and q.idempotency_digest=:key and q.completed_at is not null
                  and q.response_schema_version=:schema and result.item_ordinal=0
                """).param("owner", owner).param("key", keyDigest).param("schema", SCHEMA)
                .query((rs, index) -> new Receipt(rs.getObject(1, UUID.class), rs.getString(2), rs.getBytes(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getLong(6), Outcome.valueOf(rs.getString(7))))
                .optional();
    }

    @Override public Saved replay(UUID owner, Receipt receipt) {
        if (receipt.placeId() == null || !neutral.contains(owner, receipt.cardId())) {
            throw new Rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);
        }
        return new Saved(receipt.dataEpoch(), receipt.cardId(), receipt.outcome(), receipt.revision(), receipt.placeId());
    }

    @Override public Saved save(Claims claims, byte[] keyDigest, byte[] fingerprint) {
        if (jdbc.sql("select exists(select 1 from pinpop.saved_place_card_batch_requests where user_id=:owner and idempotency_digest=:key)")
                .param("owner", claims.owner()).param("key", keyDigest).query(Boolean.class).single()) {
            throw new Rejected(Code.IDEMPOTENCY_CONFLICT);
        }
        var binding = selected(claims);
        var current = findCard(claims);
        if (binding.isPresent()) {
            var prior = binding.orElseThrow();
            if (!claims.policyRevision().equals(prior.revision()) || current.isEmpty()
                    || !current.orElseThrow().active() || !current.orElseThrow().place().equals(prior.place())) {
                throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);
            }
            return writeReceipt(claims, keyDigest, fingerprint, prior.rights(), current.orElseThrow(), Outcome.ALREADY_SAVED, now());
        }
        var card = current.orElse(null);
        boolean retain = card != null && retainedProjection(claims, card);
        if (card != null && !card.publicBound()) {
            if (!retain) throw new Rejected(Code.IDENTITY_CONFLICT);
            bindPublicPlace(claims, card.place());
        }
        checkAndBindAlias(claims);
        Instant timestamp = now();
        UUID rightsId = writeRights(claims, timestamp);
        UUID publicObservation = publicObservation(claims);
        boolean alreadySaved = card != null && card.active();
        UUID ownerPlace = card == null ? findOrCreatePlace(claims, timestamp) : card.place();
        UUID observation = writeObservation(claims, ownerPlace, rightsId, publicObservation, timestamp);
        if (!retain) {
            card = card == null ? createCard(claims, ownerPlace, observation, rightsId, timestamp)
                    : updateCard(claims, card, observation, rightsId, timestamp);
            setCurrentObservation(claims, ownerPlace, observation, timestamp);
        } else if (!alreadySaved) {
            card = updateCard(claims, card, card.observation(), card.rightsId(), timestamp);
        }
        var row = jdbc.sql("""
                insert into pinpop.naver_bookmark_save_bindings(owner_id,data_epoch,snapshot_id,item_id,candidate_id,place_id,rights_id,policy_revision)
                values(:owner,:epoch,:snapshot,:item,:candidate,:place,:rights,:revision)
                """);
        selection(row, claims).param("place", card.place()).param("rights", rightsId).param("revision", claims.policyRevision()).update();
        return writeReceipt(claims, keyDigest, fingerprint, rightsId, card, alreadySaved ? Outcome.ALREADY_SAVED : Outcome.CREATED, timestamp);
    }

    private void checkAndBindAlias(Claims claims) {
        boolean contradictsExisting = jdbc.sql("""
                select exists(select 1 from pinpop.place_external_aliases a
                    join pinpop.place_identities i on i.id=a.place_id and i.owner_id=a.owner_id and i.data_epoch=a.data_epoch
                    join pinpop.place_observations o on o.id=a.observation_id and o.owner_id=a.owner_id and o.data_epoch=a.data_epoch
                    where a.owner_id=:owner and a.data_epoch=:epoch and a.provider='NAVER'
                    and ((i.public_place_id=:public and a.external_id<>:sid)
                      or (a.external_id=:sid and (i.public_place_id is distinct from :public
                        and (i.public_place_id is not null or o.name<>:name
                          or coalesce(o.road_address,o.lot_address)<>:address)))))
                """).param("owner", claims.owner()).param("epoch", claims.epoch()).param("public", claims.publicPlaceId())
                .param("sid", claims.sid()).param("name", claims.identity().title()).param("address", claims.identity().fullAddress())
                .query(Boolean.class).single();
        if (contradictsExisting) throw new Rejected(Code.IDENTITY_CONFLICT);
        jdbc.sql("""
                insert into pinpop.naver_bookmark_place_aliases(public_place_id,sid,policy_revision)
                values(:place,:sid,:revision) on conflict do nothing
                """).param("place", claims.publicPlaceId()).param("sid", claims.sid()).param("revision", claims.policyRevision()).update();
        boolean same = jdbc.sql("""
                select exists(select 1 from pinpop.naver_bookmark_place_aliases
                    where public_place_id=:place and sid=:sid and policy_revision=:revision)
                """).param("place", claims.publicPlaceId()).param("sid", claims.sid()).param("revision", claims.policyRevision())
                .query(Boolean.class).single();
        if (!same) throw new Rejected(Code.IDENTITY_CONFLICT);
    }

    private Optional<Selection> selected(Claims claims) {
        var statement = jdbc.sql("""
                select place_id,rights_id,policy_revision from pinpop.naver_bookmark_save_bindings
                where owner_id=:owner and data_epoch=:epoch and snapshot_id=:snapshot and item_id=:item and candidate_id=:candidate
                """);
        return selection(statement, claims).query((rs, index) -> new Selection(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getString(3))).optional();
    }

    private Optional<Card> findCard(Claims claims) {
        String title = normalized("o.name");
        String road = normalized("o.road_address");
        String lot = normalized("o.lot_address");
        var matches = jdbc.sql("""
                select c.id,i.id,c.revision,c.storage_state='ACTIVE',r.bindings::text,r.binding_digest,
                       o.evidence_kind,o.observed_at,i.public_place_id,o.id,r.id,
                       %s as rights_covered,o.name,o.road_address,o.lot_address
                from pinpop.place_identities i join pinpop.user_place_cards c
                    on c.neutral_place_id=i.id and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
                left join pinpop.place_observations o on o.id=c.neutral_observation_id
                    and o.owner_id=c.user_id and o.data_epoch=c.data_epoch and o.place_id=i.id
                left join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=o.owner_id and r.data_epoch=o.data_epoch
                where i.owner_id=:owner and i.data_epoch=:epoch and c.place_origin='NAVER'
                    and (i.public_place_id=:public or (i.public_place_id is null and o.evidence_kind='NAVER_LOCAL'
                        and %s=:title and case when nullif(%s,'') is not null then 'ROAD' else 'LOT' end=:kind
                        and coalesce(nullif(%s,''),%s)=:address))
                order by i.id limit 2 for update of c
                """.formatted(NeutralStoredRights.coverageSql("o", "r.bindings"), title, road, road, lot))
                .param("owner", claims.owner()).param("epoch", claims.epoch()).param("public", claims.publicPlaceId())
                .param("title", claims.identity().title()).param("kind", claims.identity().addressKind())
                .param("address", claims.identity().fullAddress())
                .query((rs, index) -> {
                    Timestamp observedAt = rs.getTimestamp(8);
                    UUID observation = rs.getObject(10, UUID.class);
                    if (observation != null && !sameTuple(claims, rs.getString(13), rs.getString(14), rs.getString(15))) {
                        throw new Rejected(Code.IDENTITY_CONFLICT);
                    }
                    return new Card(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3),
                            rs.getBoolean(4), rs.getObject(9) != null, observation, rs.getObject(11, UUID.class),
                            rs.getBoolean("rights_covered") ? NeutralStoredRights.parse(rs.getString(5), rs.getBytes(6)) : List.of(),
                            "NAVER_BOOKMARK".equals(rs.getString(7)) && observedAt != null ? observedAt.toInstant() : null);
                }).list();
        if (matches.size() > 1) throw new Rejected(Code.IDENTITY_CONFLICT);
        return matches.stream().findFirst();
    }

    private static String normalized(String column) {
        // Match NaverPublicPlaceIdentity's NFC and whitespace normalization in the bounded owner lookup.
        return "btrim(regexp_replace(normalize(" + column + ",NFC),U&'[\\0020\\00a0\\1680\\2000-\\200a\\2028\\2029\\202f\\205f\\3000]+',' ','g'))";
    }

    private static boolean sameTuple(Claims claims, String name, String road, String lot) {
        try { return identity(claims).equals(NaverPublicPlaceIdentity.fromProjection(name, road, lot)); }
        catch (IllegalArgumentException malformed) { return false; }
    }

    private static NaverPublicPlaceIdentity.Tuple identity(Claims claims) {
        var identity = claims.identity();
        return new NaverPublicPlaceIdentity.Tuple(identity.title(),
                NaverPublicPlaceIdentity.AddressKind.valueOf(identity.addressKind()), identity.fullAddress());
    }

    private void bindPublicPlace(Claims claims, UUID place) {
        int updated = jdbc.sql("""
                update pinpop.place_identities set public_place_id=:public
                where id=:place and owner_id=:owner and data_epoch=:epoch and public_place_id is null
                """).param("public", claims.publicPlaceId()).param("place", place)
                .param("owner", claims.owner()).param("epoch", claims.epoch()).update();
        if (updated != 1) throw new Rejected(Code.IDENTITY_CONFLICT);
    }

    private boolean retainedProjection(Claims claims, Card card) {
        if (card.rights().isEmpty()) return false;
        if (card.bookmarkObservedAt() != null
                && claims.observedAt().truncatedTo(ChronoUnit.MICROS).isAfter(card.bookmarkObservedAt())) return false;
        var bindings = card.rights().stream().map(right -> new NeutralPlaceAccessUseCase.Binding(
                NeutralPlaceAccessUseCase.Source.valueOf(right.source()), right.rightsProfileId(), right.rightsProfileDigest(),
                right.effectiveFieldAllowlist(), right.validUntil(), right.retentionDeadline())).toList();
        try { access.require(claims.owner(), claims.epoch(), bindings, false); return true; }
        catch (NeutralPlaceAccessUseCase.Rejected rejected) {
            if (rejected.code() == NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE) return false;
            throw rejected;
        }
    }

    private UUID writeRights(Claims claims, Instant timestamp) {
        var binding = NaverBookmarkRightsProfile.bind(claims.policyRevision(), NaverPublicPlaceIdentity.AddressKind.valueOf(claims.identity().addressKind()));
        var value = new Right(binding.source().name(), binding.rightsProfileId(), binding.rightsProfileDigest(),
                binding.effectiveFieldAllowlist(), binding.validUntil(), binding.retentionDeadline());
        byte[] json = NeutralStoredRights.JSON.writeValueAsBytes(List.of(value));
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,
                    valid_until,retention_deadline,created_at,bookmark_policy_revision)
                values(:id,:owner,:epoch,:digest,cast(:bindings as jsonb),:marker,:marker,:now,:revision)
                """).param("id", id).param("owner", claims.owner()).param("epoch", claims.epoch())
                .param("digest", sha256(json)).param("bindings", new String(json, java.nio.charset.StandardCharsets.UTF_8))
                .param("marker", Timestamp.from(Instant.EPOCH)).param("now", Timestamp.from(timestamp))
                .param("revision", claims.policyRevision()).update();
        return id;
    }

    private UUID publicObservation(Claims claims) {
        byte[] digest = HexFormat.of().parseHex(identity(claims).digest());
        var observed = Timestamp.from(claims.observedAt().truncatedTo(ChronoUnit.MICROS));
        jdbc.sql("""
                insert into pinpop.naver_bookmark_public_observations(id,public_place_id,policy_revision,observed_at,observation_digest)
                values(:id,:place,:revision,:observed,:digest)
                on conflict(public_place_id,policy_revision,observed_at,observation_digest)
                    do nothing
                """).param("id", UUID.randomUUID()).param("place", claims.publicPlaceId()).param("revision", claims.policyRevision())
                .param("observed", observed).param("digest", digest).update();
        return jdbc.sql("""
                select id from pinpop.naver_bookmark_public_observations
                where public_place_id=:place and policy_revision=:revision and observed_at=:observed and observation_digest=:digest
                """).param("place", claims.publicPlaceId()).param("revision", claims.policyRevision())
                .param("observed", observed).param("digest", digest).query(UUID.class).single();
    }

    private UUID findOrCreatePlace(Claims claims, Instant timestamp) {
        var prior = jdbc.sql("select id from pinpop.place_identities where owner_id=:owner and data_epoch=:epoch and public_place_id=:public")
                .param("owner", claims.owner()).param("epoch", claims.epoch()).param("public", claims.publicPlaceId()).query(UUID.class).optional();
        if (prior.isPresent()) return prior.orElseThrow();
        UUID group = UUID.randomUUID();
        jdbc.sql("insert into pinpop.place_reward_groups(id,owner_id,data_epoch,created_at) values(:id,:owner,:epoch,:now)")
                .param("id", group).param("owner", claims.owner()).param("epoch", claims.epoch()).param("now", Timestamp.from(timestamp)).update();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into pinpop.place_identities(id,owner_id,data_epoch,status,reward_group_id,created_at,updated_at,public_place_id)
                values(:id,:owner,:epoch,'CONFIRMED',:reward,:now,:now,:public)
                """).param("id", id).param("owner", claims.owner()).param("epoch", claims.epoch()).param("reward", group)
                .param("now", Timestamp.from(timestamp)).param("public", claims.publicPlaceId()).update();
        return id;
    }

    private UUID writeObservation(Claims claims, UUID place, UUID rightsId, UUID publicObservation, Instant timestamp) {
        UUID id = UUID.randomUUID();
        var tuple = identity(claims);
        boolean road = tuple.addressKind() == NaverPublicPlaceIdentity.AddressKind.ROAD;
        jdbc.sql("""
                insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,
                    observed_at,name,road_address,lot_address,library_category,category_policy_version,created_at,
                    identity_scheme,map_action_evidence_kind,bookmark_policy_revision,bookmark_public_observation_id)
                values(:id,:owner,:epoch,:place,:rights,'NAVER_BOOKMARK',:digest,:observed,:name,:road,:lot,'OTHER',
                    'saved-place-library-category.v2',:now,:scheme,'NAVER_BOOKMARK',:revision,:publicObservation)
                """).param("id", id).param("owner", claims.owner()).param("epoch", claims.epoch()).param("place", place).param("rights", rightsId)
                .param("digest", HexFormat.of().parseHex(tuple.digest())).param("observed", Timestamp.from(claims.observedAt().truncatedTo(ChronoUnit.MICROS)))
                .param("name", tuple.title()).param("road", road ? tuple.fullAddress() : null).param("lot", road ? null : tuple.fullAddress())
                .param("now", Timestamp.from(timestamp)).param("scheme", NaverPublicPlaceIdentity.SCHEME).param("revision", claims.policyRevision())
                .param("publicObservation", publicObservation).update();
        return id;
    }

    private Card createCard(Claims claims, UUID place, UUID observation, UUID rightsId, Instant timestamp) {
        // PINPOP_MAP is the existing URL-free presentation source. Observation and save binding carry the Bookmark provenance.
        String event = "MAP_SEARCH:" + claims.epoch() + ":" + place;
        jdbc.sql("""
                insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,source_event_key,data_epoch,neutral_place_id)
                values(:id,:owner,'PINPOP_MAP','PLACE',null,:event,:epoch,:place) on conflict(user_id,platform,source_event_key) do nothing
                """).param("id", UUID.randomUUID()).param("owner", claims.owner()).param("event", event).param("epoch", claims.epoch()).param("place", place).update();
        UUID source = jdbc.sql("select id from pinpop.user_sources where user_id=:owner and platform='PINPOP_MAP' and source_event_key=:event")
                .param("owner", claims.owner()).param("event", event).query(UUID.class).single();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into pinpop.user_place_cards(id,user_id,place_origin,storage_state,representative_source_id,saved_at,last_saved_at,
                    updated_at,revision,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                values(:id,:owner,'NAVER','ACTIVE',:source,:now,:now,:now,1,:epoch,:place,:observation,:rights)
                """).param("id", id).param("owner", claims.owner()).param("source", source).param("now", Timestamp.from(timestamp))
                .param("epoch", claims.epoch()).param("place", place).param("observation", observation).param("rights", rightsId).update();
        jdbc.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,ai_annotation,
                    data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                values(:card,:source,:owner,'NAVER',:now,'{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}'::jsonb,
                    :epoch,:place,:observation,:rights)
                """).param("card", id).param("source", source).param("owner", claims.owner()).param("now", Timestamp.from(timestamp))
                .param("epoch", claims.epoch()).param("place", place).param("observation", observation).param("rights", rightsId).update();
        return new Card(id, place, 1, true, true, observation, rightsId, List.of(), null);
    }

    private Card updateCard(Claims claims, Card card, UUID observation, UUID rightsId, Instant timestamp) {
        if (card.revision() >= 9007199254740991L) throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);
        long revision = jdbc.sql("""
                update pinpop.user_place_cards set neutral_observation_id=:observation,neutral_rights_id=:rights,
                    storage_state='ACTIVE',removed_at=null,is_favorite=case when storage_state='REMOVED' then false else is_favorite end,
                    last_saved_at=greatest(last_saved_at,:now),updated_at=greatest(updated_at,:now),revision=revision+1
                where id=:card and user_id=:owner and data_epoch=:epoch and revision=:revision returning revision
                """).param("observation", observation).param("rights", rightsId).param("now", Timestamp.from(timestamp)).param("card", card.id())
                .param("owner", claims.owner()).param("epoch", claims.epoch()).param("revision", card.revision()).query(Long.class).optional()
                .orElseThrow(() -> new Rejected(Code.IDENTITY_SELECTION_CHANGED));
        return new Card(card.id(), card.place(), revision, true, true, observation, rightsId, List.of(), null);
    }

    private void setCurrentObservation(Claims claims, UUID place, UUID observation, Instant timestamp) {
        jdbc.sql("""
                update pinpop.place_identities set current_observation_id=:observation,updated_at=greatest(updated_at,:now)
                where id=:place and owner_id=:owner and data_epoch=:epoch
                """).param("observation", observation).param("now", Timestamp.from(timestamp)).param("place", place)
                .param("owner", claims.owner()).param("epoch", claims.epoch()).update();
    }

    private Saved writeReceipt(Claims claims, byte[] keyDigest, byte[] fingerprint, UUID rightsId, Card card, Outcome outcome, Instant timestamp) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into pinpop.saved_place_card_batch_requests(id,user_id,idempotency_digest,request_fingerprint,created_at,
                    completed_at,response_schema_version,data_epoch,neutral_rights_id,contract_profile,bookmark_policy_revision)
                values(:id,:owner,:key,:fingerprint,:now,:now,:schema,:epoch,:rights,'NAVER_V1',:revision)
                """).param("id", id).param("owner", claims.owner()).param("key", keyDigest).param("fingerprint", fingerprint)
                .param("now", Timestamp.from(timestamp)).param("schema", SCHEMA).param("epoch", claims.epoch()).param("rights", rightsId)
                .param("revision", claims.policyRevision()).update();
        jdbc.sql("""
                insert into pinpop.saved_place_card_batch_results(request_id,item_ordinal,user_id,card_id,outcome,revision)
                values(:id,0,:owner,:card,:outcome,:revision)
                """).param("id", id).param("owner", claims.owner()).param("card", card.id()).param("outcome", outcome.name())
                .param("revision", card.revision()).update();
        return new Saved(claims.epoch(), card.id(), outcome, card.revision(), claims.publicPlaceId());
    }

    private static StatementSpec selection(StatementSpec sql, Claims claims) {
        return sql.param("owner", claims.owner()).param("epoch", claims.epoch()).param("snapshot", claims.snapshotId())
                .param("item", claims.itemId()).param("candidate", claims.candidateId());
    }

    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
    }

    private record Selection(UUID place, UUID rights, String revision) { }
    private record Card(UUID id, UUID place, long revision, boolean active, boolean publicBound, UUID observation,
            UUID rightsId, List<Right> rights, Instant bookmarkObservedAt) { }
}
