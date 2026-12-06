package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.security.MessageDigest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Own neutral SQL writer. No Kakao row, enrichment job, network request, cap update or runtime DDL. */
public final class JdbcNeutralPlacePersistenceStore implements NeutralPlacePersistenceStore {
    private final JdbcClient jdbc;
    public JdbcNeutralPlacePersistenceStore(JdbcClient jdbc){this.jdbc=Objects.requireNonNull(jdbc);}
    @Override public void lockOwner(UUID owner) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw rejected(Code.UNAVAILABLE);
        jdbc.sql("set local lock_timeout='3s'").update();jdbc.sql("set local statement_timeout='3s'").update();
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((rs,i)->1).single();
        String status=jdbc.sql("select status from pinpop.auth_users where id=:owner for no key update").param("owner",owner).query(String.class).optional().orElse(null);
        if(!"ACTIVE".equals(status))throw rejected(Code.OWNER_MISSING);
    }
    @Override public void lockPublicPlaces(List<com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple> tuples){new JdbcSharedNaverPlaces(jdbc).lock(tuples);}
    @Override public Optional<SharedObservation> currentPublicObservation(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.PublicPlaceId id){return new JdbcSharedNaverPlaces(jdbc).current(id);}
    @Override public UUID shareObservation(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple tuple,Observation observation,Right right){return new JdbcSharedNaverPlaces(jdbc).share(tuple,observation,right);}
    @Override public Instant now(){return jdbc.sql("select clock_timestamp()").query((rs,ignored)->rs.getTimestamp(1).toInstant()).single().truncatedTo(java.time.temporal.ChronoUnit.MICROS);}
    @Override public Optional<Receipt> receipt(UUID owner,byte[] key) {
        return jdbc.sql("""
            select q.id,q.data_epoch,q.request_fingerprint,q.contract_profile,q.response_schema_version,r.bindings::text,r.binding_digest
            from pinpop.saved_place_card_batch_requests q left join pinpop.place_observation_rights r
              on r.id=q.neutral_rights_id and r.owner_id=q.user_id and r.data_epoch=q.data_epoch
            where q.user_id=:owner and q.idempotency_digest=:key and q.completed_at is not null
            """).param("owner",owner).param("key",key).query((rs,ignored)->new Receipt(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getBytes(3),rs.getString(4),rs.getString(5),NeutralStoredRights.parse(rs.getString(6),rs.getBytes(7)),List.of())).optional()
            .map(value->new Receipt(value.requestId(),value.epoch(),value.fingerprint(),value.profile(),value.schema(),value.rights(),jdbc.sql("select item_ordinal,card_id,outcome,revision from pinpop.saved_place_card_batch_results where request_id=:request and user_id=:owner order by item_ordinal")
                .param("request",value.requestId()).param("owner",owner).query((rs,ignored)->new Item(rs.getInt(1),rs.getObject(2,UUID.class),rs.getString(3),rs.getLong(4))).list()));
    }
    @Override public Optional<Selection> selection(UUID owner,UUID epoch,String kind,UUID context,long revision,String candidate) {
        return jdbc.sql("""
            select s.place_id,c.id,c.revision,encode(s.candidate_selection_digest,'hex'),s.rights_id,r.bindings::text,r.binding_digest
            from pinpop.place_selection_bindings s join pinpop.place_observation_rights r
                on r.id=s.rights_id and r.owner_id=s.owner_id and r.data_epoch=s.data_epoch
            join pinpop.user_place_cards c on c.user_id=s.owner_id and c.neutral_place_id=s.place_id and c.data_epoch=s.data_epoch
            where s.owner_id=:owner and s.data_epoch=:epoch and s.selection_context_kind=:kind and s.selection_context_id=:context
                and s.selection_context_revision=:revision and s.candidate_id=:candidate
            """).param("owner",owner).param("epoch",epoch).param("kind",kind).param("context",context).param("revision",revision).param("candidate",candidate)
            .query((rs,ignored)->new Selection(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3),rs.getString(4),rs.getObject(5,UUID.class),NeutralStoredRights.parse(rs.getString(6),rs.getBytes(7)))).optional();
    }
    @Override public Optional<Card> card(UUID owner,UUID place) {return card(owner,place,false);}
    @Override public Optional<Card> cardById(UUID owner,UUID card) {return card(owner,card,true);}
    private Optional<Card> card(UUID owner,UUID identity,boolean byCard) {
        return jdbc.sql("""
            select i.id,c.id,i.status,i.reward_group_id,c.revision,c.storage_state,o.name,o.provider_category_raw,o.library_category,o.category_policy_version,
                o.road_address,o.lot_address,o.longitude,o.latitude,o.coordinate_kind,o.website_url,o.observed_place_url,o.evidence_kind,
                encode(o.observation_digest,'hex'),o.observed_at,r.bindings::text,i.data_epoch,r.binding_digest,o.identity_scheme,o.map_action_evidence_kind,i.public_place_id,o.public_observation_id,po.public_place_id as observation_public_place_id,p.key_version,p.normalized_title,p.address_kind,p.normalized_full_address,%s as rights_covered
            from pinpop.place_identities i join pinpop.user_place_cards c on c.neutral_place_id=i.id and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
            join pinpop.place_observations o on o.id=c.neutral_observation_id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
            join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=o.owner_id and r.data_epoch=o.data_epoch
            left join pinpop.naver_public_place_observations po on po.id=o.public_observation_id
            left join pinpop.naver_public_places p on p.id=po.public_place_id
            where i.owner_id=:owner and
            """.formatted(NeutralStoredRights.coverageSql("o","r.bindings"))+(byCard?"c.id=:place":"i.id=:place")).param("owner",owner).param("place",identity).query((rs,ignored)->{NeutralStoredRights.requireCoverage(rs.getBoolean("rights_covered"));String scheme=NeutralStoredRights.validatedIdentityScheme(rs,rs.getString(7),rs.getString(11),rs.getString(12),rs.getString(18));return new Card(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(22,UUID.class),rs.getString(3),rs.getObject(4,UUID.class),rs.getLong(5),rs.getString(6),observation(rs,7,rs.getString("map_action_evidence_kind")),NeutralStoredRights.parse(rs.getString(21),rs.getBytes(23)),scheme);}).optional();
    }
    @Override public Optional<Locator> locator(UUID owner,UUID card){return jdbc.sql("select data_epoch,storage_state from pinpop.user_place_cards where user_id=:owner and id=:card and place_origin='NAVER'").param("owner",owner).param("card",card).query((rs,i)->new Locator(rs.getObject(1,UUID.class),rs.getString(2))).optional();}
    @Override public boolean containsLegacy(UUID owner,UUID card){
        return jdbc.sql("select exists(select 1 from pinpop.user_place_cards card where user_id=:owner and id=:card and to_jsonb(card)->>'place_origin'='KAKAO')").param("owner",owner).param("card",card).query(Boolean.class).single();
    }
    @Override public boolean contains(UUID owner,UUID card){
        return jdbc.sql("select exists(select 1 from pinpop.user_place_cards card where user_id=:owner and id=:card and to_jsonb(card)->>'place_origin'='NAVER')").param("owner",owner).param("card",card).query(Boolean.class).single();
    }
    @Override public List<List<Right>> linkedRights(UUID owner,UUID card){
        return linkedRights(owner, card, SocialSourceContract.SOCIAL_V2);
    }
    @Override public List<List<Right>> linkedRights(UUID owner, UUID card, SocialSourceContract contract) {
        // Independent of ACTIVE/REMOVED so committed remove replays keep the same authorization boundary.
        return jdbc.sql("""
            select rights.bindings::text,rights.binding_digest,%s as rights_covered from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
            left join pinpop.place_observations o on o.id=link.neutral_observation_id and o.owner_id=link.user_id and o.data_epoch=link.data_epoch
            left join pinpop.place_observation_rights rights on rights.id=link.neutral_rights_id
                and rights.owner_id=link.user_id and rights.data_epoch=link.data_epoch
            where link.user_id=:owner and link.card_id=:card and link.place_origin='NAVER'
                and link.neutral_observation_id is not null
                and (:tiktok or source.platform<>'TIKTOK') and (:youtube or source.platform<>'YOUTUBE')
                and (o.evidence_kind is distinct from 'NAVER_BOOKMARK' or exists (
                    select 1 from pinpop.user_place_cards c where c.id=link.card_id and c.user_id=link.user_id
                      and c.neutral_observation_id=link.neutral_observation_id))
            """.formatted(NeutralStoredRights.coverageSql("o","rights.bindings"))).param("owner",owner).param("card",card)
            .param("tiktok", contract.includesTikTok()).param("youtube", contract.includesYoutube())
            .query((rs,i)->{NeutralStoredRights.requireCoverage(rs.getBoolean("rights_covered"));return NeutralStoredRights.parse(rs.getString(1),rs.getBytes(2));}).list();
    }
    @Override public boolean containsTikTokOnly(UUID owner, UUID card) {
        return jdbc.sql("""
            select coalesce(bool_and(s.platform='TIKTOK'),false)
            from pinpop.user_place_card_sources link
            join pinpop.user_sources s on s.id=link.source_id and s.user_id=link.user_id
            where link.user_id=:owner and link.card_id=:card and link.place_origin='NAVER'
            """).param("owner", owner).param("card", card).query(Boolean.class).single();
    }
    @Override public boolean containsHiddenSourcesOnly(UUID owner, UUID card, SocialSourceContract contract) {
        return jdbc.sql("""
            select coalesce(bool_and((s.platform='TIKTOK' and not :tiktok) or
                (s.platform='YOUTUBE' and not :youtube)),false)
            from pinpop.user_place_card_sources link
            join pinpop.user_sources s on s.id=link.source_id and s.user_id=link.user_id
            where link.user_id=:owner and link.card_id=:card and link.place_origin='NAVER'
            """).param("owner", owner).param("card", card).param("tiktok", contract.includesTikTok())
                .param("youtube", contract.includesYoutube()).query(Boolean.class).single();
    }
    @Override public Optional<DetailMetadata> detailMetadata(UUID owner,UUID card){
        return detailMetadata(owner, card, false);
    }
    @Override public Optional<DetailMetadata> detailMetadata(UUID owner, UUID card, boolean tiktok) {
        return detailMetadata(owner, card, SocialSourceContract.tiktok(tiktok));
    }
    @Override public Optional<DetailMetadata> detailMetadata(UUID owner, UUID card, SocialSourceContract contract) {
        var dates=jdbc.sql("select saved_at,last_saved_at,updated_at from pinpop.user_place_cards where user_id=:owner and id=:card and place_origin='NAVER' and storage_state='ACTIVE'")
            .param("owner",owner).param("card",card).query((rs,i)->List.of(rs.getTimestamp(1).toInstant(),rs.getTimestamp(2).toInstant(),rs.getTimestamp(3).toInstant())).optional();if(dates.isEmpty())return Optional.empty();
        var sources=jdbc.sql("""
            select s.id,s.platform,s.normalized_url,selection.source_entry_id,selection.region_match,selection.floor_match,selection.unit_match,rights.bindings::text,link.neutral_observation_id is not null,rights.binding_digest, s.resolved_content_type, s.preview_url
            from pinpop.user_place_card_sources link join pinpop.user_sources s on s.id=link.source_id and s.user_id=link.user_id
            left join pinpop.place_observation_rights rights on rights.id=link.neutral_rights_id and rights.owner_id=link.user_id and rights.data_epoch=link.data_epoch
            left join lateral(select b.source_entry_id,b.region_match,b.floor_match,b.unit_match from pinpop.place_selection_bindings b where b.owner_id=link.user_id and b.data_epoch=link.data_epoch and b.observation_id=link.neutral_observation_id order by b.created_at desc,b.id desc limit 1) selection on true
            where link.user_id=:owner and link.card_id=:card and link.place_origin='NAVER' and (:tiktok or s.platform<>'TIKTOK') and (:youtube or s.platform<>'YOUTUBE')
            order by link.linked_at desc,s.id desc
            """).param("owner",owner).param("card",card).param("tiktok",contract.includesTikTok()).param("youtube",contract.includesYoutube()).query((rs,i)->new DetailSource(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getBoolean(9),NeutralStoredRights.parse(rs.getString(8),rs.getBytes(10)),rs.getString(11),rs.getString(12))).list();
        var information = new com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository(jdbc)
                .selected(owner, card);
        if (information != null && (
                !contract.includesTikTok() && com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(information.sourceUrl()).isPresent()
                || !contract.includesYoutube() && com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(information.sourceUrl()).isPresent())) {
            information = null;
        }
        var d = dates.orElseThrow();
        return Optional.of(new DetailMetadata(d.get(0), d.get(1), d.get(2), sources.size(), sources, information));
    }
    @Override public List<Reward> rewards(UUID owner,UUID epoch,List<Key> keys) {
        var rewards=new ArrayList<Reward>();for(var key:keys)jdbc.sql("""
            select b.reward_group_id,b.normalized_name,b.address_kind,b.building_address,r.bindings::text,r.binding_digest
            from pinpop.place_reward_bindings b left join pinpop.place_observation_rights r on r.id=b.rights_id and r.owner_id=b.owner_id and r.data_epoch=b.data_epoch
            where b.owner_id=:owner and b.data_epoch=:epoch and b.key_version='reward-key.v1' and b.reward_key=:key
            """).param("owner",owner).param("epoch",epoch).param("key",bytes(key.digest())).query((rs,ignored)->{
                if(!key.name().equals(rs.getString(2))||!key.kind().equals(rs.getString(3))||!key.address().equals(rs.getString(4)))throw rejected(Code.IDENTITY_CONFLICT);
                var rights=NeutralStoredRights.parse(rs.getString(5),rs.getBytes(6));
                if(rights.stream().noneMatch(r->!"NAVER_GEOCODE".equals(r.source())&&r.effectiveFieldAllowlist().contains("rewardKey")))throw new RightsUnavailable();
                return new Reward(rs.getObject(1,UUID.class),key,rights);
            }).optional().ifPresent(rewards::add);return List.copyOf(rewards);
    }
    @Override public List<Right> rights(UUID owner,UUID epoch,UUID id){return jdbc.sql("select bindings::text,binding_digest from pinpop.place_observation_rights where id=:id and owner_id=:owner and data_epoch=:epoch").param("id",id).param("owner",owner).param("epoch",epoch).query((rs,i)->NeutralStoredRights.parse(rs.getString(1),rs.getBytes(2))).optional().orElseThrow(()->new IllegalStateException("retained rights unavailable"));}
    @Override public void rights(UUID id,UUID owner,UUID epoch,List<Right> bindings,Instant now) {
        String json=NeutralStoredRights.JSON.writeValueAsString(bindings);byte[] digest;
        try{digest=MessageDigest.getInstance("SHA-256").digest(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        var identityBindings=bindings.stream().map(Right::identityBinding).toList();
        Instant valid=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.storageDeadline(identityBindings,false),retention=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.storageDeadline(identityBindings,true);
        jdbc.sql("""
            insert into pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at)
            values(:id,:owner,:epoch,:digest,cast(:bindings as jsonb),:valid,:retention,:now)
            """).param("id",id).param("owner",owner).param("epoch",epoch).param("digest",digest).param("bindings",json).param("valid",time(valid)).param("retention",time(retention)).param("now",time(now)).update();
    }
    @Override public Written privateCard(UUID owner,String url,com.pinpop.savedplacecard.domain.UserConfirmedPlace place,Instant now){
        return privateCard(owner,new Source(url,null,null,null,null,null,false,null),place,now);
    }
    @Override public Written privateCard(UUID owner,Source context,com.pinpop.savedplacecard.domain.UserConfirmedPlace place,Instant now){
        UUID source=insertOrFindSource(owner,UUID.randomUUID(),context);
        var item=new com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter(jdbc).savePrivate(owner,source,place,now);
        return new Written(item.cardId(),item.revision(),item.outcome().name(),source);
    }
    private UUID insertOrFindSource(UUID owner,UUID id,Source context){
        if (context.socialEventKey() != null) {
            var preview = context.preview();
            String event = context.socialEventKey();
            jdbc.sql("""
                    insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,
                        source_event_key,preview_url,preview_observed_at,retention_class)
                    values(:id,:owner,:platform,:type,:url,:event,:preview,:observed,:retention)
                    on conflict(user_id,platform,source_event_key) do nothing
                    """).param("id", id).param("owner", owner).param("platform", context.platform()).param("type", context.resolvedContentType())
                    .param("url", context.url()).param("event", event)
                    .param("preview", preview == null ? null : preview.url())
                    .param("observed", preview == null ? null : time(preview.observedAt()))
                    .param("retention", preview == null ? null : preview.retentionClass()).update();
            return jdbc.sql("""
                    select id from pinpop.user_sources
                    where user_id=:owner and platform=:platform and source_event_key=:event
                    """).param("owner",owner).param("platform",context.platform()).param("event",event).query(UUID.class).single();
        }

        var preview=context.preview();
        jdbc.sql("""
            insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,preview_url,preview_observed_at,retention_class)
            values(:id,:owner,'INSTAGRAM',:contentType,:url,:preview,:observed,:retention)
            on conflict(user_id,platform,normalized_url) do nothing
            """).param("id",id).param("owner",owner).param("contentType",context.resolvedContentType()).param("url",context.url())
            .param("preview",preview==null?null:preview.url()).param("observed",preview==null?null:time(preview.observedAt()))
            .param("retention",preview==null?null:preview.retentionClass()).update();
        return jdbc.sql("select id from pinpop.user_sources where user_id=:owner and platform='INSTAGRAM' and normalized_url=:url")
            .param("owner",owner).param("url",context.url()).query(UUID.class).single();
    }
    @Override public Written mutate(Mutation m) {return mutate(m,null);}
    @Override public Written mutate(Mutation m,Source sourceContext) {
        boolean sourceMode="SOURCE_RESULT".equals(m.contextKind())&&m.contextRevision()>0&&m.sourceEntryId()!=null&&sourceContext!=null;
        if(!sourceMode&&(!"MAP_SEARCH".equals(m.contextKind())||m.contextRevision()!=0||m.sourceEntryId()!=null||sourceContext!=null))throw rejected(Code.UNAVAILABLE);
        if(m.newRewardGroup())jdbc.sql("insert into pinpop.place_reward_groups(id,owner_id,data_epoch,created_at) values(:id,:owner,:epoch,:now)")
                .param("id",m.rewardGroupId()).param("owner",m.owner()).param("epoch",m.epoch()).param("now",time(m.now())).update();
        if(m.newIdentity())jdbc.sql("""
            insert into pinpop.place_identities(id,owner_id,data_epoch,status,reward_group_id,created_at,updated_at)
            values(:id,:owner,:epoch,:status,:reward,:now,:now)
            """).param("id",m.ownerBindingId()).param("owner",m.owner()).param("epoch",m.epoch()).param("status",m.identityStatus()).param("reward",m.rewardGroupId()).param("now",time(m.now())).update();
        var o=m.observation();
        if(m.shared()!=null){
            var tuple=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(o.name(),o.roadAddress(),o.lotAddress());
            if(!"NAVER_LOCAL".equals(o.evidenceKind())||!tuple.publicId().equals(m.shared().publicPlaceId()))throw rejected(Code.IDENTITY_CONFLICT);
            boolean matching=jdbc.sql("select exists(select 1 from pinpop.naver_public_place_observations o join pinpop.naver_public_places p on p.id=o.public_place_id where o.id=:observation and p.id=:place and p.key_version=:version and p.normalized_title=:title and p.address_kind=:kind and p.normalized_full_address=:address)")
                .param("observation",m.shared().observationId()).param("place",m.shared().publicPlaceId().value()).param("version",com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.KEY_VERSION).param("title",tuple.title()).param("kind",tuple.addressKind().name()).param("address",tuple.fullAddress()).query(Boolean.class).single();
            if(!matching)throw rejected(Code.IDENTITY_CONFLICT);
            if(jdbc.sql("update pinpop.place_identities set public_place_id=:public where id=:binding and owner_id=:owner and data_epoch=:epoch and (public_place_id is null or public_place_id=:public)")
                .param("public",m.shared().publicPlaceId().value()).param("binding",m.ownerBindingId()).param("owner",m.owner()).param("epoch",m.epoch()).update()!=1)throw rejected(Code.IDENTITY_CONFLICT);
        }
        jdbc.sql("""
            insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,observed_at,
                name,road_address,lot_address,provider_category_raw,library_category,category_policy_version,longitude,latitude,coordinate_kind,website_url,observed_place_url,created_at,public_observation_id,identity_scheme,map_action_evidence_kind)
            values(:id,:owner,:epoch,:place,:rights,:evidence,:digest,:observed,:name,:road,:lot,:category,:library,:policy,:lng,:lat,:kind,:website,:url,:now,:publicObservation,:scheme,:mapEvidence)
            """).param("id",m.observationId()).param("owner",m.owner()).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("rights",m.rightsId()).param("evidence",o.evidenceKind()).param("digest",bytes(o.observationDigest())).param("observed",time(o.observedAt()))
            .param("name",o.name()).param("road",o.roadAddress()).param("lot",o.lotAddress()).param("category",o.providerCategoryRaw()).param("library",o.libraryCategory()).param("policy",o.categoryPolicyVersion()).param("lng",o.longitude()).param("lat",o.latitude()).param("kind",o.coordinateKind()).param("website",o.websiteUrl()).param("url",o.observedPlaceUrl()).param("now",time(m.now())).param("publicObservation",m.shared()==null?null:m.shared().observationId()).param("scheme",m.shared()==null?null:com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.SCHEME).param("mapEvidence",o.mapActionEvidenceKind()).update();
        if(m.shared()==null){for(var key:m.identityKeys())identityKey(m,key);if(m.observedAlias()!=null)alias(m);}
        for(var key:m.rewardKeys())rewardKey(m,key);
        UUID source;
        if(sourceMode){
            source=insertOrFindSource(m.owner(),m.sourceId(),sourceContext);
        }else{
            String event="MAP_SEARCH:"+m.epoch()+":"+m.ownerBindingId();
            jdbc.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,source_event_key,data_epoch,neutral_place_id) values(:id,:owner,'PINPOP_MAP','PLACE',null,:event,:epoch,:place) on conflict(user_id,platform,source_event_key) do nothing")
                .param("id",m.sourceId()).param("owner",m.owner()).param("event",event).param("epoch",m.epoch()).param("place",m.ownerBindingId()).update();
            source=jdbc.sql("select id from pinpop.user_sources where user_id=:owner and platform='PINPOP_MAP' and source_event_key=:event and data_epoch=:epoch and neutral_place_id=:place")
                .param("owner",m.owner()).param("event",event).param("epoch",m.epoch()).param("place",m.ownerBindingId()).query(UUID.class).single();
        }
        long revision=m.newCard()?1:m.expectedRevision()+1;boolean restored=false;
        if(m.newCard()) {
            if(jdbc.sql("""
                insert into pinpop.user_place_cards(id,user_id,place_origin,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,
                    data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                values(:id,:owner,'NAVER',null,'ACTIVE',:source,:now,:now,:now,1,:epoch,:place,:observation,:rights)
                """).param("id",m.cardId()).param("owner",m.owner()).param("source",source).param("now",time(m.now())).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("observation",m.observationId()).param("rights",m.rightsId()).update()!=1)throw rejected(Code.IDENTITY_SELECTION_CHANGED);
        }else {
            if(m.expectedRevision()>=9007199254740991L)throw rejected(Code.IDENTITY_SELECTION_CHANGED);
            restored=jdbc.sql("select storage_state='REMOVED' from pinpop.user_place_cards where id=:id and user_id=:owner").param("id",m.cardId()).param("owner",m.owner()).query(Boolean.class).single();
            if(jdbc.sql("""
                update pinpop.user_place_cards set neutral_observation_id=:observation,neutral_rights_id=:rights,
                    storage_state='ACTIVE',removed_at=null,is_favorite=case when storage_state='REMOVED' then false else is_favorite end,
                    last_saved_at=greatest(last_saved_at,:now),updated_at=greatest(updated_at,:now),revision=revision+1
                where id=:id and user_id=:owner and data_epoch=:epoch and neutral_place_id=:place and revision=:revision
                """).param("observation",m.observationId()).param("rights",m.rightsId()).param("now",time(m.now())).param("id",m.cardId()).param("owner",m.owner()).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("revision",m.expectedRevision()).update()!=1)throw rejected(Code.IDENTITY_SELECTION_CHANGED);
        }
        int attached=sourceMode&&!sourceContext.attachProjection()&&sourceContext.socialEventKey()==null?0:jdbc.sql("""
            insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation,
                data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id,source_context_snapshot_id,source_place_context_id)
            values(:card,:source,:owner,'NAVER',null,null,:now,cast(:annotation as jsonb),:epoch,:place,:observation,:rights,:snapshot,:entry)
            on conflict(card_id,source_id) do nothing
            """).param("card",m.cardId()).param("source",source).param("owner",m.owner()).param("now",time(m.now())).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("observation",m.observationId()).param("rights",m.rightsId())
            .param("annotation",sourceMode&&sourceContext.snapshotId()!=null?null:"{\"schemaVersion\":\"saved-place-card-source-annotation.neutral.v1\",\"origin\":\"USER_SELECTED\"}")
            .param("snapshot",sourceMode?sourceContext.snapshotId():null).param("entry",sourceMode&&sourceContext.snapshotId()!=null?sourceContext.entryId():null).update();
        if(sourceMode&&sourceContext.attachProjection()){
            // Existing same-URL history is immutable; nonselected entries retain their own selection bindings.
            if(sourceContext.selectIncoming()&&!jdbc.sql("select source_context_snapshot_id is not distinct from cast(:snapshot as uuid) and source_place_context_id is not distinct from cast(:entry as text) from pinpop.user_place_card_sources where card_id=:card and source_id=:source and user_id=:owner")
                .param("snapshot",sourceContext.snapshotId()).param("entry",sourceContext.snapshotId()==null?null:sourceContext.entryId()).param("card",m.cardId()).param("source",source).param("owner",m.owner()).query(Boolean.class).single())throw rejected(Code.IDENTITY_SELECTION_CHANGED);
            UUID selected=sourceContext.selectIncoming()?source:sourceContext.keepSourceId();
            jdbc.sql("update pinpop.user_place_cards set selected_source_information_source_id=:selected where id=:card and user_id=:owner")
                .param("selected",selected).param("card",m.cardId()).param("owner",m.owner()).update();
        }
        if(jdbc.sql("update pinpop.place_identities set current_observation_id=:observation,status=:status,reward_group_id=:reward,updated_at=greatest(updated_at,:now) where id=:place and owner_id=:owner and data_epoch=:epoch")
                .param("observation",m.observationId()).param("status",m.identityStatus()).param("reward",m.rewardGroupId()).param("now",time(m.now())).param("place",m.ownerBindingId()).param("owner",m.owner()).param("epoch",m.epoch()).update()!=1)throw rejected(Code.IDENTITY_SELECTION_CHANGED);
        jdbc.sql("""
            insert into pinpop.place_selection_bindings(id,owner_id,data_epoch,selection_context_kind,selection_context_id,selection_context_revision,candidate_id,candidate_selection_digest,
                place_id,observation_id,rights_id,source_entry_id,region_match,floor_match,unit_match,created_at)
            values(:id,:owner,:epoch,:kind,:context,:revision,:candidate,:digest,:place,:observation,:rights,:entry,:region,:floor,:unit,:now)
            """).param("id",UUID.randomUUID()).param("owner",m.owner()).param("epoch",m.epoch()).param("kind",m.contextKind()).param("context",m.contextId()).param("revision",m.contextRevision()).param("candidate",m.candidateId()).param("digest",bytes(m.candidateSelectionDigest()))
            .param("place",m.ownerBindingId()).param("observation",m.observationId()).param("rights",m.rightsId()).param("entry",m.sourceEntryId()).param("region",m.regionMatch()).param("floor",m.floorMatch()).param("unit",m.unitMatch()).param("now",time(m.now())).update();
        return new Written(m.cardId(),revision,m.newCard()||restored?"CREATED":attached==1?"SOURCE_ATTACHED":"ALREADY_SAVED",source);
    }
    @Override public com.pinpop.savedplacecard.domain.SourceInformationComparison compareInformation(UUID owner,UUID place,Source source,int ordinal){
        var card=card(owner,place).orElse(null);
        com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation incoming=null;
        if(source.snapshotId()!=null){
            String context=jdbc.sql("select c.place_context::text from pinpop.source_place_contexts c join pinpop.source_context_snapshots s on s.id=c.source_context_snapshot_id where s.id=:snapshot and c.place_context_id=:entry and s.source_content_sha256=:content and s.extraction_contract_sha256=:contract and s.extraction_output_sha256=:output")
                .param("snapshot",source.snapshotId()).param("entry",source.entryId()).param("content",source.contentDigest()).param("contract",source.contractDigest()).param("output",source.outputDigest()).query(String.class).optional().orElseThrow(()->rejected(Code.IDENTITY_SELECTION_CHANGED));
            incoming=com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository.information(source.url(),context);
        }
        if(card==null)return com.pinpop.savedplacecard.domain.SourceInformationComparison.compare(ordinal,null,null,false,null,null,incoming);
        var linked=jdbc.sql("select l.source_context_snapshot_id,l.source_place_context_id from pinpop.user_place_card_sources l join pinpop.user_sources s on s.id=l.source_id and s.user_id=l.user_id where l.user_id=:owner and l.card_id=:card and ((cast(:event as text) is null and s.platform='INSTAGRAM' and s.normalized_url=:url) or (s.platform=:platform and s.source_event_key=:event))")
            .param("owner",owner).param("card",card.cardId()).param("url",source.url()).param("platform",source.platform()).param("event",source.socialEventKey()).query((rs,i)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2)}).optional();
        var existing=jdbc.sql("""
            select s.id,s.normalized_url,c.place_context::text from pinpop.user_place_card_sources l
            join pinpop.user_place_cards card on card.id=l.card_id and card.user_id=l.user_id
            join pinpop.user_sources s on s.id=l.source_id and s.user_id=l.user_id
            left join pinpop.source_place_contexts c on c.source_context_snapshot_id=l.source_context_snapshot_id and c.place_context_id=l.source_place_context_id
            where card.id=:card and card.user_id=:owner and (card.selected_source_information_source_id=s.id or card.selected_source_information_source_id is null and c.place_context->>'status'='AVAILABLE')
            order by case when s.id=card.representative_source_id then 0 else 1 end,l.linked_at desc,s.id desc limit 1
            """).param("card",card.cardId()).param("owner",owner).query((rs,i)->new ExistingInformation(rs.getObject(1,UUID.class),com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository.information(rs.getString(2),rs.getString(3)))).optional().orElse(null);
        return com.pinpop.savedplacecard.domain.SourceInformationComparison.compare(ordinal,card.cardId(),card.revision(),linked.isPresent(),existing==null?null:existing.id(),existing==null?null:existing.information(),incoming);
    }
    private record ExistingInformation(UUID id,com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation information) { }
    private void identityKey(Mutation m,Key k) {
        jdbc.sql("""
            insert into pinpop.place_identity_bindings(id,owner_id,data_epoch,place_id,observation_id,rights_id,key_version,binding_key,normalized_name,address_kind,address_tuple,created_at)
            values(:id,:owner,:epoch,:place,:observation,:rights,'identity-binding.v1',:key,:name,:kind,:address,:now)
            on conflict(owner_id,key_version,binding_key) do nothing
            """).param("id",UUID.randomUUID()).param("owner",m.owner()).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("observation",m.observationId()).param("rights",m.rightsId()).param("key",bytes(k.digest())).param("name",k.name()).param("kind",k.kind()).param("address",k.address()).param("now",time(m.now())).update();
        boolean same=jdbc.sql("select place_id=:place and normalized_name=:name and address_kind=:kind and address_tuple=:address and data_epoch=:epoch from pinpop.place_identity_bindings where owner_id=:owner and key_version='identity-binding.v1' and binding_key=:key")
                .param("place",m.ownerBindingId()).param("name",k.name()).param("kind",k.kind()).param("address",k.address()).param("epoch",m.epoch()).param("owner",m.owner()).param("key",bytes(k.digest())).query(Boolean.class).single();if(!same)throw rejected(Code.IDENTITY_CONFLICT);
    }
    private void alias(Mutation m) {
        jdbc.sql("""
            insert into pinpop.place_external_aliases(id,owner_id,data_epoch,place_id,observation_id,rights_id,provider,external_id,created_at)
            values(:id,:owner,:epoch,:place,:observation,:rights,'NAVER',:alias,:now) on conflict(owner_id,provider,external_id) do nothing
            """).param("id",UUID.randomUUID()).param("owner",m.owner()).param("epoch",m.epoch()).param("place",m.ownerBindingId()).param("observation",m.observationId()).param("rights",m.rightsId()).param("alias",m.observedAlias()).param("now",time(m.now())).update();
        if(!jdbc.sql("select place_id=:place and data_epoch=:epoch from pinpop.place_external_aliases where owner_id=:owner and provider='NAVER' and external_id=:alias").param("place",m.ownerBindingId()).param("epoch",m.epoch()).param("owner",m.owner()).param("alias",m.observedAlias()).query(Boolean.class).single())throw rejected(Code.IDENTITY_CONFLICT);
    }
    private void rewardKey(Mutation m,Key k) {
        jdbc.sql("""
            insert into pinpop.place_reward_bindings(id,owner_id,data_epoch,reward_group_id,rights_id,key_version,reward_key,normalized_name,address_kind,building_address,created_at)
            values(:id,:owner,:epoch,:group,:rights,'reward-key.v1',:key,:name,:kind,:address,:now) on conflict(owner_id,key_version,reward_key) do nothing
            """).param("id",UUID.randomUUID()).param("owner",m.owner()).param("epoch",m.epoch()).param("group",m.rewardGroupId()).param("rights",m.rightsId()).param("key",bytes(k.digest())).param("name",k.name()).param("kind",k.kind()).param("address",k.address()).param("now",time(m.now())).update();
        if(!jdbc.sql("select reward_group_id=:group and normalized_name=:name and address_kind=:kind and building_address=:address and data_epoch=:epoch from pinpop.place_reward_bindings where owner_id=:owner and key_version='reward-key.v1' and reward_key=:key")
                .param("group",m.rewardGroupId()).param("name",k.name()).param("kind",k.kind()).param("address",k.address()).param("epoch",m.epoch()).param("owner",m.owner()).param("key",bytes(k.digest())).query(Boolean.class).single())throw rejected(Code.IDENTITY_CONFLICT);
    }
    @Override public void receipt(UUID id,UUID owner,UUID epoch,byte[] key,byte[] fingerprint,UUID rights,String schema,List<Item> items,Instant now) {
        jdbc.sql("""
            insert into pinpop.saved_place_card_batch_requests(id,user_id,idempotency_digest,request_fingerprint,created_at,completed_at,response_schema_version,data_epoch,neutral_rights_id,contract_profile)
            values(:id,:owner,:key,:fingerprint,:now,:now,:schema,:epoch,:rights,'NAVER_V1')
            """).param("id",id).param("owner",owner).param("key",key).param("fingerprint",fingerprint).param("now",time(now)).param("schema",schema).param("epoch",epoch).param("rights",rights).update();
        for(var item:items)jdbc.sql("insert into pinpop.saved_place_card_batch_results(request_id,item_ordinal,user_id,card_id,outcome,revision) values(:request,:ordinal,:owner,:card,:outcome,:revision)")
                .param("request",id).param("ordinal",item.selectionIndex()).param("owner",owner).param("card",item.cardId()).param("outcome",item.outcome()).param("revision",item.revision()).update();
    }
    private static Observation observation(ResultSet rs,int at,String mapEvidence)throws SQLException {
        return new Observation(rs.getString(at),rs.getString(at+1),rs.getString(at+2),rs.getString(at+3),rs.getString(at+4),rs.getString(at+5),rs.getBigDecimal(at+6),rs.getBigDecimal(at+7),rs.getString(at+8),rs.getString(at+9),rs.getString(at+10),rs.getString(at+11),rs.getString(at+12),rs.getTimestamp(at+13).toInstant(),mapEvidence==null?rs.getString(at+11):mapEvidence);
    }
    private static byte[] bytes(String digest){return HexFormat.of().parseHex(digest);}
    private static Timestamp time(Instant instant){return Timestamp.from(instant);}
    private static Rejected rejected(Code code){return new Rejected(code);}
}
