package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.in.NaverPlaceObservation;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Observation;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.SharedObservation;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcBookmarkLocalVerification {
    private static final String READINESS = readinessSql();
    private static final UUID START = new UUID(0, 0);
    private static final String APPROVED = """
            rights.state='ACTIVE' and approval.rights_updated_at=rights.updated_at
            """;
    private static final String APPROVAL = """
            join pinpop.bookmark_local_verification_rights approval on approval.revision=rights.revision
            """;
    private static final String CURRENT_CARD = """
            from pinpop.user_place_cards card
            join pinpop.place_identities identity on identity.id=card.neutral_place_id
                and identity.owner_id=card.user_id and identity.data_epoch=card.data_epoch
            join pinpop.place_runtime_state runtime on runtime.singleton and runtime.epoch=card.data_epoch
            join pinpop.auth_users owner on owner.id=card.user_id and owner.status='ACTIVE'
            """;
    private static final String BOOKMARK = """
            join pinpop.place_observations bookmark on bookmark.id=card.neutral_observation_id
                and bookmark.id=identity.current_observation_id and bookmark.place_id=identity.id and bookmark.owner_id=card.user_id
                and bookmark.data_epoch=card.data_epoch and bookmark.evidence_kind='NAVER_BOOKMARK'
            join pinpop.naver_bookmark_rights rights on rights.revision=bookmark.bookmark_policy_revision
            """;
    private static final String PROJECTION = """
            select card.id as card_id, card.user_id as owner_id, card.data_epoch, identity.id as place_id,
                identity.public_place_id, bookmark.id as bookmark_observation_id, rights.revision as policy_revision,
                approval.authorization_id
            """;
    private static final List<String> LOCAL_FIELDS = NeutralPlaceContracts.PROJECTION_FIELDS.stream()
            .filter(field -> !List.of("externalAlias", "observedPlaceUrl").contains(field)).sorted().toList();

    public record Claim(UUID id, UUID owner, UUID epoch, UUID card, UUID place, UUID publicPlace,
            UUID bookmark, String revision, UUID authorization, UUID local, UUID lease) {
        @Override public String toString() { return "BookmarkVerificationClaim[redacted]"; }
    }
    public record Target(NaverPublicPlaceIdentity.Tuple tuple, String sid) {
        @Override public String toString() { return "BookmarkVerificationTarget[redacted]"; }
    }
    public record VerifiedLocal(Right right, String observationDigest) { }
    private record LocalBinding(UUID rightsId, String digest) { }
    private record Candidate(UUID owner, UUID epoch, UUID card, UUID place, UUID publicPlace,
            UUID bookmark, String revision, UUID authorization) { }

    private final JdbcClient jdbc;
    private final JdbcNeutralPlacePersistenceStore neutral;
    private final NeutralPlaceAccessUseCase access;

    public JdbcBookmarkLocalVerification(JdbcClient jdbc, NeutralPlaceAccessUseCase access) {
        this.jdbc = jdbc;
        this.neutral = new JdbcNeutralPlacePersistenceStore(jdbc);
        this.access = access;
    }

    public boolean enabled() {
        // Resolve new relations separately so Worker startup and V52 writes work on a V52 database.
        if (!jdbc.sql("""
                select to_regclass('pinpop.bookmark_local_verification_requests') is not null
                    and to_regclass('pinpop.bookmark_local_verification_rights') is not null
                    and exists (select 1 from public.flyway_schema_history where version='53' and installed_rank=53
                        and success and type='SQL' and script='V53__add_bookmark_local_verification.sql' and checksum=354164778)
                """).query(Boolean.class).single()) return false;
        boolean approved = jdbc.sql("select exists(select 1 from pinpop.naver_bookmark_rights rights " + APPROVAL + " where " + APPROVED + ")")
                .query(Boolean.class).single();
        return approved && jdbc.sql(READINESS).query(Boolean.class).single();
    }

    public UUID discover(UUID after) {
        if (!jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended('pinpop.bookmark-local-verification.capacity.v1',0))")
                .query(Boolean.class).single()) return after;
        int total = jdbc.sql("""
                select count(*) from pinpop.bookmark_local_verification_requests
                where state in ('WAITING','CLAIMED','DISPATCHED','LOCAL_CONFIRMED')
                """).query(Integer.class).single();
        if (total >= 1000) return after;
        var page = jdbc.sql("select id from pinpop.user_place_cards where id>:after order by id limit 100")
                .param("after", after).query(UUID.class).list();
        if (page.isEmpty()) return START;
        var candidates = jdbc.sql(PROJECTION + CURRENT_CARD + BOOKMARK + APPROVAL + """
                where card.id in (:page) and card.storage_state='ACTIVE' and card.place_origin='NAVER' and card.revision<9007199254740991
                    and identity.public_place_id is not null and
                """ + APPROVED + """
                and not exists (select 1 from pinpop.bookmark_local_verification_requests prior
                    where prior.owner_id=card.user_id and prior.data_epoch=card.data_epoch and prior.card_id=card.id
                        and prior.bookmark_observation_id=bookmark.id and prior.policy_revision=rights.revision)
                order by card.id
                """).param("page", page).query((row, ignored) -> new Candidate(uuid(row, "owner_id"), uuid(row, "data_epoch"),
                        uuid(row, "card_id"), uuid(row, "place_id"), uuid(row, "public_place_id"),
                        uuid(row, "bookmark_observation_id"), row.getString("policy_revision"),
                        uuid(row, "authorization_id"))).list();
        for (var item : candidates) {
            if (total >= 1000) return after;
            total += jdbc.sql("""
                    insert into pinpop.bookmark_local_verification_requests
                        (id,owner_id,data_epoch,card_id,place_id,public_place_id,bookmark_observation_id,
                            policy_revision,authorization_id,state,next_check_at,created_at)
                    select :id,:owner,:epoch,:card,:place,:public,:bookmark,:revision,:authorization,'WAITING',clock_timestamp(),clock_timestamp()
                    where (select count(*) from pinpop.bookmark_local_verification_requests
                        where owner_id=:owner and state in ('WAITING','CLAIMED','DISPATCHED','LOCAL_CONFIRMED'))<100
                    on conflict(owner_id,data_epoch,card_id,bookmark_observation_id,policy_revision) do nothing
                    """).param("id", UUID.randomUUID()).param("owner", item.owner()).param("epoch", item.epoch())
                    .param("card", item.card()).param("place", item.place()).param("public", item.publicPlace())
                    .param("bookmark", item.bookmark()).param("revision", item.revision())
                    .param("authorization", item.authorization()).update();
        }
        return page.getLast();
    }

    public List<String> recoverExpired() {
        return jdbc.sql("""
                with expired as (
                    select id from pinpop.bookmark_local_verification_requests
                    where state in ('CLAIMED','DISPATCHED') and lease_until<=statement_timestamp()
                    order by lease_until,id limit 100 for update skip locked
                )
                update pinpop.bookmark_local_verification_requests request set
                    state=case when request.state='DISPATCHED' then 'UNKNOWN'
                        when request.local_observation_id is not null then 'LOCAL_CONFIRMED' else 'WAITING' end,
                    lease=null,lease_until=null
                from expired where request.id=expired.id returning request.state
                """).query(String.class).list();
    }

    public Optional<Claim> claim(UUID previousOwner) {
        return jdbc.sql("""
                with due as (
                    select id from pinpop.bookmark_local_verification_requests
                    where state in ('WAITING','LOCAL_CONFIRMED') and next_check_at<=statement_timestamp()
                    order by (owner_id<=:previous), owner_id, next_check_at, id
                    limit 1 for update skip locked
                )
                update pinpop.bookmark_local_verification_requests request
                    set state='CLAIMED',lease=:lease,lease_until=clock_timestamp()+interval '30 seconds'
                    from due where request.id=due.id returning request.*
                """).param("previous", previousOwner).param("lease", UUID.randomUUID()).query((row, ignored) ->
                        new Claim(uuid(row, "id"), uuid(row, "owner_id"), uuid(row, "data_epoch"), uuid(row, "card_id"),
                                uuid(row, "place_id"), uuid(row, "public_place_id"), uuid(row, "bookmark_observation_id"),
                                row.getString("policy_revision"), uuid(row, "authorization_id"),
                                uuid(row, "local_observation_id"), uuid(row, "lease"))).optional();
    }

    private boolean lockAndValidate(Claim claim, boolean dispatched) {
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.naver-bookmark-rights.v1:' || :revision,0))")
                .param("revision", claim.revision()).query((row, ignored) -> 1).single();
        try { neutral.lockOwner(claim.owner()); }
        catch (NeutralPlacePersistenceStore.Rejected denied) {
            if (denied.code() == NeutralPlacePersistenceStore.Code.OWNER_MISSING) return false;
            throw denied;
        }
        boolean allowed = jdbc.sql("""
                select exists (select 1 from pinpop.naver_bookmark_rights rights
                """ + APPROVAL + " where rights.revision=:revision and approval.authorization_id=:authorization and "
                + APPROVED + ")").param("revision", claim.revision())
                .param("authorization", claim.authorization()).query(Boolean.class).single();
        if (!allowed) return false;
        return jdbc.sql("""
                select true from pinpop.bookmark_local_verification_requests
                where id=:request and lease=:lease and state=:state and lease_until>clock_timestamp()
                for update
                """).param("request", claim.id()).param("lease", claim.lease())
                .param("state", dispatched ? "DISPATCHED" : "CLAIMED").query(Boolean.class).optional().orElse(false);
    }

    public Optional<Target> target(Claim claim, boolean dispatched) {
        if (!lockAndValidate(claim, dispatched)) return Optional.empty();
        return jdbc.sql("""
                select bookmark.name, bookmark.road_address, bookmark.lot_address, alias.sid
                """ + CURRENT_CARD + BOOKMARK + """
                join pinpop.naver_bookmark_place_aliases alias on alias.public_place_id=identity.public_place_id
                    and alias.policy_revision=rights.revision
                where card.id=:card and card.user_id=:owner and card.data_epoch=:epoch
                    and identity.id=:place and identity.public_place_id=:public and bookmark.id=:bookmark
                    and rights.revision=:revision and card.storage_state='ACTIVE' and card.place_origin='NAVER'
                    and card.revision<9007199254740991
                """).param("card", claim.card()).param("owner", claim.owner()).param("epoch", claim.epoch())
                .param("place", claim.place()).param("public", claim.publicPlace()).param("bookmark", claim.bookmark())
                .param("revision", claim.revision()).query((row, ignored) -> new Target(NaverPublicPlaceIdentity.fromProjection(row.getString(1),
                        row.getString(2), row.getString(3)), row.getString(4)))
                .optional().filter(target -> claim.publicPlace().equals(target.tuple().publicId().value()));
    }

    public void authorizeLocalLookup(Claim claim) {
        var right = access.bind(claim.owner(), claim.epoch(), NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, LOCAL_FIELDS);
        requireLocal(claim, right, true);
    }

    public Optional<SharedObservation> reusable(Claim claim, Target target) {
        neutral.lockPublicPlaces(List.of(target.tuple()));
        return neutral.currentPublicObservation(target.tuple().publicId())
                .filter(snapshot -> cacheAllowed(claim, snapshot))
                .filter(snapshot -> target.tuple().equals(tuple(snapshot.observation())))
                .filter(snapshot -> matchesSid(target.sid(), snapshot.observation().observedPlaceUrl()));
    }

    private boolean cacheAllowed(Claim claim, SharedObservation snapshot) {
        try {
            requireLocal(claim, binding(snapshot.right()), false);
            return true;
        } catch (NeutralPlaceAccessUseCase.Rejected denied) { return false; }
    }

    public SharedObservation publish(Claim claim, Target target, NaverPlaceObservation result) {
        neutral.lockPublicPlaces(List.of(target.tuple()));
        var content = result.content().localCore();
        if (!target.tuple().equals(NaverPublicPlaceIdentity.fromProjection(content.name(), content.roadAddress(), content.lotAddress()))
                || result.content().externalAlias() != null && !target.sid().equals(result.content().externalAlias().externalId())) {
            throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.IDENTITY_CONFLICT);
        }
        var right = access.bind(claim.owner(), claim.epoch(), NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,
                NaverPlaceObservation.fields(content));
        requireLocal(claim, right, true);
        NaverPlaceObservation.requireCoverage(content, List.of(right));
        var coordinate = content.coordinate();
        var incoming = new Observation(content.name(), content.providerCategoryRaw(), content.libraryCategory().name(),
                content.categoryPolicyVersion(), content.roadAddress(), content.lotAddress(),
                coordinate == null ? null : coordinate.lng(), coordinate == null ? null : coordinate.lat(),
                coordinate == null ? null : coordinate.kind().name(), content.websiteUrl(), content.observedPlaceUrl(),
                content.evidenceKind().name(), content.digest(), result.observedAt());
        var current = neutral.currentPublicObservation(target.tuple().publicId()).orElse(null);
        if (current != null && cacheAllowed(claim, current)) {
            var old = current.observation();
            if (!target.tuple().equals(tuple(old)) || !matchesSid(target.sid(), old.observedPlaceUrl())
                    || NaverPublicPlaceIdentity.poiConflict(old.longitude(), old.latitude(), old.coordinateKind(),
                            incoming.longitude(), incoming.latitude(), incoming.coordinateKind())) {
                throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.IDENTITY_CONFLICT);
            }
            if (old.observedAt().isAfter(incoming.observedAt()) || old.observedAt().equals(incoming.observedAt())
                    && old.observationDigest().compareTo(incoming.observationDigest()) >= 0) return current;
        }
        var stored = new Right(right.source().name(), right.rightsProfileId(), right.rightsProfileDigest(),
                right.effectiveFieldAllowlist(), right.validUntil(), right.retentionDeadline());
        return new SharedObservation(neutral.shareObservation(target.tuple(), incoming, stored), incoming, stored);
    }

    public UUID apply(Claim claim, SharedObservation local) {
        var observed = local.observation();
        UUID right = UUID.randomUUID();
        UUID observation = UUID.randomUUID();
        Instant now = neutral.now();
        neutral.rights(right, claim.owner(), claim.epoch(), List.of(local.right()), now);
        jdbc.sql("""
                insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,
                    observed_at,name,road_address,lot_address,provider_category_raw,library_category,category_policy_version,
                    longitude,latitude,coordinate_kind,website_url,observed_place_url,created_at,public_observation_id,
                    identity_scheme,map_action_evidence_kind)
                values(:id,:owner,:epoch,:place,:rights,'NAVER_LOCAL',:digest,:observed,:name,:road,:lot,:category,:library,:policy,
                    :longitude,:latitude,:kind,:website,:url,:now,:publicObservation,:scheme,'NAVER_LOCAL')
                """).param("id", observation).param("owner", claim.owner()).param("epoch", claim.epoch()).param("place", claim.place())
                .param("rights", right).param("digest", HexFormat.of().parseHex(observed.observationDigest()))
                .param("observed", Timestamp.from(observed.observedAt())).param("name", observed.name())
                .param("road", observed.roadAddress()).param("lot", observed.lotAddress()).param("category", observed.providerCategoryRaw())
                .param("library", observed.libraryCategory()).param("policy", observed.categoryPolicyVersion()).param("longitude", observed.longitude())
                .param("latitude", observed.latitude()).param("kind", observed.coordinateKind()).param("website", observed.websiteUrl())
                .param("url", observed.observedPlaceUrl()).param("now", Timestamp.from(now))
                .param("publicObservation", local.observationId()).param("scheme", NaverPublicPlaceIdentity.SCHEME).update();
        int identity = jdbc.sql("""
                update pinpop.place_identities set current_observation_id=:observation,updated_at=greatest(updated_at,:now)
                where id=:place and owner_id=:owner and data_epoch=:epoch and current_observation_id=:bookmark
                """).param("observation", observation).param("now", Timestamp.from(now)).param("place", claim.place())
                .param("owner", claim.owner()).param("epoch", claim.epoch()).param("bookmark", claim.bookmark()).update();
        int card = jdbc.sql("""
                update pinpop.user_place_cards set neutral_observation_id=:observation,neutral_rights_id=:right,
                    revision=revision+1,updated_at=greatest(updated_at,:now)
                where id=:card and user_id=:owner and data_epoch=:epoch and storage_state='ACTIVE'
                    and neutral_observation_id=:bookmark
                """).param("observation", observation).param("right", right).param("now", Timestamp.from(now)).param("card", claim.card())
                .param("owner", claim.owner()).param("epoch", claim.epoch()).param("bookmark", claim.bookmark()).update();
        if (identity != 1 || card != 1) throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.IDENTITY_CONFLICT);
        return observation;
    }

    public Optional<VerifiedLocal> localForEnrichment(Claim claim) {
        if (!lockAndValidate(claim, false)) return Optional.empty();
        return jdbc.sql("""
                select local.rights_id, encode(local.observation_digest,'hex') as digest
                """ + CURRENT_CARD + """
                join pinpop.place_observations local on local.id=card.neutral_observation_id
                    and local.id=identity.current_observation_id and local.place_id=identity.id
                    and local.owner_id=card.user_id and local.data_epoch=card.data_epoch and local.evidence_kind='NAVER_LOCAL'
                where card.id=:card and card.user_id=:owner and card.data_epoch=:epoch and identity.id=:place
                    and identity.public_place_id=:public and local.id=:local and card.storage_state='ACTIVE'
                """).param("card", claim.card()).param("owner", claim.owner()).param("epoch", claim.epoch())
                .param("place", claim.place()).param("public", claim.publicPlace()).param("local", claim.local())
                .query((row, ignored) -> new LocalBinding(uuid(row, "rights_id"), row.getString("digest"))).optional()
                .flatMap(local -> neutral.rights(claim.owner(), claim.epoch(), local.rightsId()).stream()
                        .filter(right -> right.source().equals("NAVER_LOCAL"))
                        .map(right -> new VerifiedLocal(right, local.digest())).findFirst())
                .map(local -> {
                    requireLocal(claim, binding(local.right()), false);
                    return local;
                });
    }

    public boolean dispatch(Claim claim) {
        return jdbc.sql("""
                update pinpop.bookmark_local_verification_requests set state='DISPATCHED',attempts=attempts+1
                where id=:id and lease=:lease and state='CLAIMED' and attempts<3 and lease_until>clock_timestamp()
                """).param("id", claim.id()).param("lease", claim.lease()).update() == 1;
    }

    public Optional<String> finish(Claim claim, String state, UUID local, int delaySeconds) {
        return jdbc.sql("""
                update pinpop.bookmark_local_verification_requests
                    set state=case when :state='RETRY' then case when attempts<3 then 'WAITING' else 'FAILED' end
                        when :state='RETRY_UNSENT' then case when attempts<2 then 'WAITING' else 'FAILED' end
                        when :state='DEFER' then case when state='DISPATCHED' then 'UNKNOWN' else 'WAITING' end
                        else :state end,
                    attempts=case when :state='RETRY_UNSENT' then least(3,attempts+1) else attempts end,
                    local_observation_id=coalesce(cast(:local as uuid),local_observation_id),
                    next_check_at=clock_timestamp()+make_interval(secs=>:delay),lease=null,lease_until=null
                where id=:id and lease=:lease and lease_until>clock_timestamp() returning state
                """).param("state", state).param("local", local).param("delay", delaySeconds)
                .param("id", claim.id()).param("lease", claim.lease()).query(String.class).optional();
    }

    private void requireLocal(Claim claim, NeutralPlaceAccessUseCase.Binding right, boolean producer) {
        if (access.requireShared(claim.owner(), claim.epoch(), right, producer).rightsPurged()) {
            throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        }
    }

    private static NaverPublicPlaceIdentity.Tuple tuple(Observation observation) {
        return NaverPublicPlaceIdentity.fromProjection(observation.name(), observation.roadAddress(), observation.lotAddress());
    }

    private static boolean matchesSid(String sid, String observedPlaceUrl) {
        if (observedPlaceUrl == null) return true;
        try {
            new NaverPlaceCandidate.MapAction("NAVER", NaverPlaceCandidate.MapActionMode.EXACT_PLACE,
                    observedPlaceUrl, NaverPlaceCandidate.MapActionProvenance.NAVER_LOCAL);
            String path = java.net.URI.create(observedPlaceUrl).getPath();
            String[] segments = path.split("/");
            return sid.equals(path.startsWith("/p/entry/place/") ? segments[4] : segments[2]);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static NeutralPlaceAccessUseCase.Binding binding(Right right) {
        return new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,
                right.rightsProfileId(), right.rightsProfileDigest(), right.effectiveFieldAllowlist(),
                right.validUntil(), right.retentionDeadline());
    }

    private static String readinessSql() {
        try (var resource = JdbcBookmarkLocalVerification.class.getResourceAsStream("/saved-place-card/bookmark-local-v53/readiness.sql")) {
            if (resource == null) throw new IllegalStateException("missing Bookmark Local readiness contract");
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            throw new IllegalStateException("cannot load Bookmark Local readiness contract", unavailable);
        }
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException { return row.getObject(name, UUID.class); }
}
