package com.pinpop.recommendation.infrastructure.persistence;

import com.pinpop.recommendation.application.port.out.RecommendationStore;
import com.pinpop.recommendation.domain.RecommendationDocument;
import com.pinpop.recommendation.domain.Vector768;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One runtime pool; source writes join their transaction and embedding completion is an UPDATE only. */
public final class JdbcRecommendationStore implements RecommendationStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcClient jdbc;
    public JdbcRecommendationStore(JdbcClient jdbc) { this.jdbc=Objects.requireNonNull(jdbc); }
    private static final String AUTHORIZED="""
        and ((jsonb_path_exists(p.source_permissions, '$[*] ? (@.shared.kind == "shared-recommendation-v1")')
            and p.enrichment_result_id::text in (select jsonb_array_elements_text(cast(:shared as jsonb))))
        or (not jsonb_path_exists(p.source_permissions, '$[*] ? (@.shared.kind == "shared-recommendation-v1")')
            and not exists (select 1 from jsonb_array_elements(p.source_permissions) pin where not exists (
                select 1 from jsonb_array_elements(cast(:allowed as jsonb)) permission
                where pin->>'source'=permission->>'source' and pin->>'profileId'=permission->>'profileId'
                and pin->>'revision'=permission->>'revision' and (permission->>'validUntil')::timestamptz>:now))))
        """;
    private static final String COLUMNS = """
        place_id,origin,naver_public_place_id,owner_user_id,source_card_id,name,address,category,description,keywords,
        document_text,input_hash,selected_input_observed_at,selected_input_observation_id,input_policy,
        enrichment_status,enrichment_result_id,source_permissions,permitted_until
        """;
    private static final String VALUES = """
        :id,:origin,:publicId,:owner,:card,:name,:address,:category,:description,:keywords,:document,:hash,
        :observedAt,:observationId,'recommendation-input-v1',:status,:resultId,cast(:permissions as jsonb),:permittedUntil
        """;
    private static final String CHANGES = """
        name=excluded.name,address=excluded.address,category=excluded.category,description=excluded.description,
        keywords=excluded.keywords,document_text=excluded.document_text,input_hash=excluded.input_hash,
        selected_input_observed_at=excluded.selected_input_observed_at,selected_input_observation_id=excluded.selected_input_observation_id,
        input_policy=excluded.input_policy,enrichment_status=excluded.enrichment_status,enrichment_result_id=excluded.enrichment_result_id,
        source_permissions=excluded.source_permissions,permitted_until=excluded.permitted_until,updated_at=clock_timestamp(),
        embedding=case when recommendation_places.input_hash=excluded.input_hash then recommendation_places.embedding else null end,
        embedding_input_hash=case when recommendation_places.input_hash=excluded.input_hash then recommendation_places.embedding_input_hash else null end
        """;
    @Override public Optional<Stored> upsert(RecommendationDocument d, RecommendationDocument.Selection expected) {
        transaction();
        if (expected!=null) {
            if(d.origin()!=RecommendationDocument.Origin.NAVER)throw new IllegalArgumentException("Only shared selections can be replaced");
            return bind(jdbc.sql("""
                update pinpop.recommendation_places set name=:name,address=:address,category=:category,description=:description,
                keywords=:keywords,document_text=:document,
                embedding=case when input_hash=:hash then embedding else null end,
                embedding_input_hash=case when input_hash=:hash then embedding_input_hash else null end,
                input_hash=:hash,selected_input_observed_at=:observedAt,selected_input_observation_id=:observationId,
                enrichment_status=:status,enrichment_result_id=:resultId,source_permissions=cast(:permissions as jsonb),
                permitted_until=:permittedUntil,updated_at=clock_timestamp()
                where origin='NAVER' and naver_public_place_id=:publicId
                and selected_input_observed_at=:expectedAt and selected_input_observation_id=:expectedId and input_hash=:expectedHash
                and (:sharedInput or not jsonb_path_exists(source_permissions, '$[*] ? (@.shared.kind == "shared-recommendation-v1")'))
                returning *
                """),d).param("expectedAt",time(expected.observedAt())).param("expectedId",expected.observationId()).param("expectedHash",expected.inputHash()).param("sharedInput",d.provenance().shared())
                    .query(this::stored).optional();
        }
        if(d.provenance().shared())return bind(jdbc.sql("insert into pinpop.recommendation_places ("+COLUMNS+") values ("+VALUES+") on conflict (naver_public_place_id) do nothing returning *"),d).query(this::stored).optional();
        String key=d.origin()==RecommendationDocument.Origin.NAVER?"naver_public_place_id":"source_card_id";
        return bind(jdbc.sql("insert into pinpop.recommendation_places ("+COLUMNS+") values ("+VALUES+") on conflict ("+key+") do update set "+CHANGES+"""
            where not jsonb_path_exists(recommendation_places.source_permissions, '$[*] ? (@.shared.kind == "shared-recommendation-v1")')
                and (recommendation_places.selected_input_observed_at,recommendation_places.selected_input_observation_id)
                <= (excluded.selected_input_observed_at,excluded.selected_input_observation_id)
            returning *
            """),d).query(this::stored).optional();
    }
    @Override public Optional<Stored> publicCurrent(UUID publicId) {
        return jdbc.sql("select * from pinpop.recommendation_places where origin='NAVER' and naver_public_place_id=:id")
                .param("id",publicId).query(this::stored).optional();
    }
    @Override public Optional<Stored> currentObservation(UUID observationId){
        return jdbc.sql("select * from pinpop.recommendation_places where origin='NAVER' and selected_input_observation_id=:id")
            .param("id",observationId).query(this::stored).optional();
    }
    @Override public boolean linkBinding(UUID owner,UUID epoch,UUID binding,UUID placeId){
        transaction();
        return jdbc.sql("""
            insert into pinpop.recommendation_card_links(card_id,user_id,place_id)
            select c.id,c.user_id,p.place_id from pinpop.user_place_cards c
            join pinpop.recommendation_places p on p.place_id=:place and p.origin='NAVER'
            where c.user_id=:owner and c.data_epoch=:epoch and c.neutral_place_id=:binding and c.place_origin='NAVER'
            on conflict(card_id) do update set place_id=excluded.place_id where recommendation_card_links.user_id=excluded.user_id
            """).param("owner",owner).param("epoch",epoch).param("binding",binding).param("place",placeId).update()>0;
    }
    @Override public boolean invalidate(UUID publicId, RecommendationDocument.Selection expected) {
        transaction();
        return jdbc.sql("""
            update pinpop.recommendation_places set embedding=null,embedding_input_hash=null,
                permitted_until=least(permitted_until,clock_timestamp()),updated_at=clock_timestamp()
            where origin='NAVER' and naver_public_place_id=:publicId and selected_input_observed_at=:at
                and selected_input_observation_id=:id and input_hash=:hash
                and not jsonb_path_exists(source_permissions, '$[*] ? (@.shared.kind == "shared-recommendation-v1")')
            """).param("publicId",publicId).param("at",time(expected.observedAt())).param("id",expected.observationId()).param("hash",expected.inputHash()).update()==1;
    }
    @Override public boolean remove(UUID publicId,RecommendationDocument.Selection expected){
        transaction();
        return jdbc.sql("delete from pinpop.recommendation_places where origin='NAVER' and naver_public_place_id=:id and input_hash=:hash and selected_input_observation_id=:snapshot")
            .param("id",publicId).param("hash",expected.inputHash()).param("snapshot",expected.observationId()).update()==1;
    }
    @Override public Set<UUID> retainedSources(){return Set.copyOf(jdbc.sql("""
        select distinct cast(pin->'shared'->>'sourceUse' as uuid) from pinpop.recommendation_places p cross join lateral jsonb_array_elements(p.source_permissions) pin
          where pin->'shared'->>'kind'='shared-recommendation-v1'
        """).query(UUID.class).list());}
    @Override public void linkPublic(UUID epoch,UUID publicId,UUID place){
        transaction();
        jdbc.sql("""
            insert into pinpop.recommendation_card_links(card_id,user_id,place_id)
            select c.id,c.user_id,:place from pinpop.user_place_cards c
            join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
            where c.place_origin='NAVER' and c.storage_state='ACTIVE' and c.data_epoch=:epoch and i.public_place_id=:publicId
            and exists(select 1 from pinpop.place_runtime_state where singleton and epoch=:epoch)
            on conflict(card_id) do update set place_id=excluded.place_id where recommendation_card_links.user_id=excluded.user_id
            """).param("place",place).param("publicId",publicId).param("epoch",epoch).update();
    }
    @Override public boolean link(UUID owner,UUID card,UUID place,UUID draft) {
        transaction();
        return jdbc.sql("""
            insert into pinpop.recommendation_card_links(card_id,user_id,place_id,user_confirmed_draft_id)
            select c.id,c.user_id,p.place_id,:draft from pinpop.user_place_cards c
            join pinpop.recommendation_places p on p.place_id=:place and c.place_origin=p.origin
            where c.id=:card and c.user_id=:owner
                and (p.origin='NAVER' and cast(:draft as uuid) is null
                    or p.origin='USER_CONFIRMED' and p.owner_user_id=c.user_id and p.source_card_id=c.id and c.user_confirmed_draft_id=:draft)
            on conflict(card_id) do update set place_id=excluded.place_id,user_confirmed_draft_id=excluded.user_confirmed_draft_id
            where recommendation_card_links.user_id=excluded.user_id
            """).param("owner",owner).param("card",card).param("place",place).param("draft",draft,Types.OTHER).update()==1;
    }
    @Override public boolean storeVector(UUID id,String hash,Vector768 vector,Instant now) {
        return jdbc.sql("""
            update pinpop.recommendation_places set embedding=cast(:vector as public.vector),embedding_input_hash=:hash,updated_at=clock_timestamp()
            where place_id=:id and input_hash=:hash and (permitted_until is null or permitted_until>:now) and input_policy='recommendation-input-v1'
                and enrichment_status in ('READY','PARTIAL')
                and ((description is not null and length(btrim(description))>0) or cardinality(keywords)>0)
            """).param("id",id).param("hash",hash).param("vector",vector.postgres()).param("now",time(now)).update()==1;
    }
    @Override public List<Stored> publicRepairs(UUID after,int limit,Instant now) {
        if(limit<1||limit>20)throw new IllegalArgumentException("Recommendation batch limit");
        return jdbc.sql("""
            select * from pinpop.recommendation_places where origin='NAVER' and (cast(:after as uuid) is null or place_id>:after)
            order by place_id limit :limit
            """).param("after",after,Types.OTHER).param("now",time(now)).param("limit",limit).query(this::stored).list();
    }
    @Override
    public List<Stored> savedPublicDocuments(UUID owner, UUID after, int limit) {
        if (limit < 1 || limit > 20) throw new IllegalArgumentException("Recommendation batch limit");
        return jdbc.sql("""
                select p.* from pinpop.recommendation_places p
                join (
                    select distinct l.place_id
                    from pinpop.recommendation_card_links l
                    join pinpop.user_place_cards c on c.id = l.card_id and c.user_id = l.user_id
                    where l.user_id = :owner and c.storage_state = 'ACTIVE'
                      and (cast(:after as uuid) is null or l.place_id > :after)
                ) saved on saved.place_id = p.place_id
                where p.origin = 'NAVER' and p.owner_user_id is null and p.source_card_id is null
                order by p.place_id limit :limit
                """).param("owner", owner).param("after", after, Types.OTHER).param("limit", limit)
                .query(this::stored).list();
    }
    @Override public List<Frozen> ready(UUID owner,boolean my,String region,String category,Instant now,
            List<RecommendationDocument.SourcePermission> currentPermissions) {
        return ready(owner,my,region,category,now,currentPermissions,Set.of());
    }
    @Override public List<Frozen> ready(UUID owner,boolean my,String region,String category,Instant now,List<RecommendationDocument.SourcePermission> currentPermissions,Set<UUID> shared){
        currentPermissions=List.copyOf(currentPermissions);
        if(currentPermissions.isEmpty()&&shared.isEmpty())return List.of();
        String allowed=JSON.writeValueAsString(currentPermissions.stream().map(p->Map.of("source",p.source(),"profileId",p.profileId(),"revision",p.revision(),"validUntil",p.validUntil().toString())).toList());
        region=region==null?"":region.strip().replaceAll("[\\p{Z}\\s]+"," ").toLowerCase(Locale.ROOT);
        category=category==null?"ALL":category;
        return jdbc.sql("""
            select p.place_id,card.card_id,p.name,p.address,p.category,p.document_text,p.embedding::text vector,p.permitted_until,p.naver_public_place_id
            from pinpop.recommendation_places p
            left join lateral (
                select c.id card_id from pinpop.recommendation_card_links l
                join pinpop.user_place_cards c on c.id=l.card_id and c.user_id=l.user_id
                where l.place_id=p.place_id and l.user_id=:owner and c.storage_state='ACTIVE'
                    and (p.origin='NAVER' or p.owner_user_id=c.user_id and p.source_card_id=c.id)
                order by c.id limit 1
            ) card on true
            where p.embedding is not null and p.embedding_input_hash=p.input_hash and (p.permitted_until is null or p.permitted_until>:now)
                and p.input_policy='recommendation-input-v1' and p.enrichment_status in ('READY','PARTIAL')
                """+AUTHORIZED+"""
                and ((p.description is not null and length(btrim(p.description))>0) or cardinality(p.keywords)>0)
                and ((:my and card.card_id is not null and (p.origin='NAVER' or p.owner_user_id=:owner))
                    or (not :my and p.origin='NAVER' and p.owner_user_id is null and p.source_card_id is null))
                and (:category='ALL' or p.category=:category)
                and position(:region in regexp_replace(lower(p.address),'[[:space:]]+',' ','g'))>0
            order by p.place_id
            """).param("owner",owner).param("my",my).param("now",time(now)).param("allowed",allowed).param("shared",JSON.writeValueAsString(shared)).param("region",region).param("category",category)
                .query((r,n)->new Frozen(r.getObject("place_id",UUID.class),r.getObject("card_id",UUID.class),r.getString("name"),r.getString("address"),r.getString("category"),r.getString("document_text"),Vector768.postgres(r.getString("vector")),instant(r,"permitted_until"),r.getObject("naver_public_place_id",UUID.class))).list();
    }
    @Override public Map<UUID,UUID> accessible(UUID owner,boolean my,List<UUID> ids,Instant now,List<RecommendationDocument.SourcePermission> permissions) {
        return accessible(owner,my,ids,now,permissions,Set.of());
    }
    @Override public Map<UUID,UUID> accessible(UUID owner,boolean my,List<UUID> ids,Instant now,List<RecommendationDocument.SourcePermission> permissions,Set<UUID> shared){
        if(ids.isEmpty())return Map.of();
        String allowed=JSON.writeValueAsString(permissions.stream().map(p->Map.of("source",p.source(),"profileId",p.profileId(),"revision",p.revision(),"validUntil",p.validUntil().toString())).toList());
        var result=new HashMap<UUID,UUID>();
        jdbc.sql("""
            select p.place_id,card.card_id from pinpop.recommendation_places p
            left join lateral (
                select c.id card_id from pinpop.recommendation_card_links l
                join pinpop.user_place_cards c on c.id=l.card_id and c.user_id=l.user_id
                where l.place_id=p.place_id and l.user_id=:owner and c.storage_state='ACTIVE'
                    and (p.origin='NAVER' or p.owner_user_id=c.user_id and p.source_card_id=c.id)
                order by c.id limit 1
            ) card on true
            where p.place_id in (:ids) and (p.permitted_until is null or p.permitted_until>:now)
                and ((:my and card.card_id is not null and (p.origin='NAVER' or p.owner_user_id=:owner))
                    or (not :my and p.origin='NAVER' and p.owner_user_id is null and p.source_card_id is null))
                """+AUTHORIZED.replace("p.enrichment_result_id::text","p.place_id::text")+"""
            """).param("owner",owner).param("my",my).param("ids",ids).param("now",time(now)).param("allowed",allowed).param("shared",JSON.writeValueAsString(shared))
                .query((r,n)->{result.put(r.getObject("place_id",UUID.class),r.getObject("card_id",UUID.class));return 1;}).list();
        return Collections.unmodifiableMap(result);
    }
    @Override public List<Ranked> rank(List<Frozen> frozen,Vector768 query,Vector768 preference) {
        if(query==null&&preference==null)throw new IllegalArgumentException("Recommendation query or preference required");
        if(frozen.isEmpty())return List.of();
        String rows=JSON.writeValueAsString(frozen.stream().map(f->Map.of("id",f.placeId().toString(),"vector",f.vector().postgres())).toList());
        return jdbc.sql("""
            select id,case
                when :query is not null and :preference is not null then
                    0.8*(1-(vector::public.vector OPERATOR(public.<=>) cast(:query as public.vector)))
                    +0.2*(1-(vector::public.vector OPERATOR(public.<=>) cast(:preference as public.vector)))
                when :query is not null then 1-(vector::public.vector OPERATOR(public.<=>) cast(:query as public.vector))
                else 1-(vector::public.vector OPERATOR(public.<=>) cast(:preference as public.vector)) end score
            from jsonb_to_recordset(cast(:rows as jsonb)) f(id uuid,vector text)
            order by score desc,id limit 20
            """).param("rows",rows).param("query",query==null?null:query.postgres(),Types.VARCHAR)
                .param("preference",preference==null?null:preference.postgres(),Types.VARCHAR)
                .query((r,n)->new Ranked(r.getObject("id",UUID.class),r.getDouble("score"))).list();
    }
    @Override public Preference preference(UUID owner) {
        return jdbc.sql("select preference_text,embedding_input_hash,embedding::text vector from pinpop.recommendation_preferences where user_id=:owner")
                .param("owner",owner).query((r,n)->new Preference(r.getString(1),r.getString(2),r.getString(3)==null?null:Vector768.postgres(r.getString(3))))
                .optional().orElse(new Preference("",null,null));
    }
    @Override public void preference(UUID owner,String text) {
        text=RecommendationDocument.optional(text);text=text==null?"":text;
        if(text.codePointCount(0,text.length())>500)throw new IllegalArgumentException("Recommendation preference too long");
        jdbc.sql("""
            insert into pinpop.recommendation_preferences(user_id,preference_text) values(:owner,:text)
            on conflict(user_id) do update set preference_text=excluded.preference_text,updated_at=clock_timestamp(),
            embedding=case when recommendation_preferences.preference_text=excluded.preference_text then recommendation_preferences.embedding else null end,
            embedding_input_hash=case when recommendation_preferences.preference_text=excluded.preference_text then recommendation_preferences.embedding_input_hash else null end
            """).param("owner",owner).param("text",text).update();
    }
    @Override public boolean preferenceVector(UUID owner,String expectedText,String hash,Vector768 vector) {
        if(!RecommendationDocument.preferenceHash(expectedText).equals(hash))throw new IllegalArgumentException("Recommendation preference hash mismatch");
        return jdbc.sql("""
            update pinpop.recommendation_preferences set embedding=cast(:vector as public.vector),embedding_input_hash=:hash,updated_at=clock_timestamp()
            where user_id=:owner and preference_text=:text and length(preference_text)>0
            """).param("owner",owner).param("text",expectedText).param("hash",hash).param("vector",vector.postgres()).update()==1;
    }
    private JdbcClient.StatementSpec bind(JdbcClient.StatementSpec sql,RecommendationDocument d) {
        var p=d.provenance();
        String permissions=JSON.writeValueAsString(p.sources().stream().map(s->{
            var value=new LinkedHashMap<String,Object>();value.put("source",s.source());value.put("profileId",s.profileId());value.put("revision",s.revision());value.put("validUntil",s.validUntil()==null?null:s.validUntil().toString());
            if(s.fields()!=null)value.put("fields",Map.of("description",s.fields().description(),"keywords",s.fields().keywords()));if(s.shared()!=null)value.put("shared",s.shared());return value;
        }).toList());
        return sql.param("id",d.placeId()).param("origin",d.origin().name()).param("publicId",d.publicPlaceId(),Types.OTHER)
                .param("owner",d.ownerId(),Types.OTHER).param("card",d.sourceCardId(),Types.OTHER).param("name",d.name()).param("address",d.address()).param("category",d.category())
                .param("description",d.description(),Types.VARCHAR).param("keywords",d.keywords().toArray(String[]::new),Types.ARRAY).param("document",d.text()).param("hash",d.inputHash())
                .param("observedAt",time(d.observedAt())).param("observationId",d.observationId()).param("status",p.status()).param("resultId",p.resultId())
                .param("permissions",permissions).param("permittedUntil",time(p.permittedUntil()));
    }
    private Stored stored(ResultSet r,int ignored) throws SQLException {
        var permissions=new ArrayList<RecommendationDocument.SourcePermission>();
        for(JsonNode node:JSON.readTree(r.getString("source_permissions"))){
            RecommendationDocument.FieldUse fields=null;var stored=node.get("fields");
            if(stored!=null&&!stored.isNull()){
                var keywords=new ArrayList<String>();for(JsonNode keyword:stored.path("keywords"))keywords.add(keyword.asString());
                fields=new RecommendationDocument.FieldUse(stored.path("description").asBoolean(),keywords);
            }
            permissions.add(new RecommendationDocument.SourcePermission(node.path("source").asString(),node.path("profileId").asString(),node.path("revision").asString(),node.path("validUntil").isNull()?null:Instant.parse(node.path("validUntil").asString()),fields,shared(node.get("shared"))));
        }
        var provenance=new RecommendationDocument.Provenance(r.getString("enrichment_status"),r.getObject("enrichment_result_id",UUID.class),permissions,instant(r,"permitted_until"));
        var d=new RecommendationDocument(r.getObject("place_id",UUID.class),RecommendationDocument.Origin.valueOf(r.getString("origin")),r.getObject("naver_public_place_id",UUID.class),r.getObject("owner_user_id",UUID.class),r.getObject("source_card_id",UUID.class),
                r.getString("name"),r.getString("address"),r.getString("category"),r.getString("description"),List.of((String[])r.getArray("keywords").getArray()),r.getString("document_text"),r.getString("input_hash"),instant(r,"selected_input_observed_at"),r.getObject("selected_input_observation_id",UUID.class),provenance);
        return new Stored(d,r.getString("embedding_input_hash"));
    }
    private static Map<String,String> shared(JsonNode node){if(node==null||node.isNull())return null;var map=new HashMap<String,String>();node.properties().forEach(e->map.put(e.getKey(),e.getValue().asString()));return map;}
    private static Instant instant(ResultSet r,String column) throws SQLException { var value=r.getObject(column,OffsetDateTime.class);return value==null?null:value.toInstant(); }
    private static OffsetDateTime time(Instant value) { return value==null?null:value.atOffset(ZoneOffset.UTC); }
    private static void transaction() { if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Recommendation projection requires caller transaction"); }
}
