package com.pinpop.placeresolution.infrastructure.neutral;

import com.pinpop.placeresolution.application.port.out.neutral.NeutralIdentityLookupStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Owner/epoch bounded read through the existing transaction. All digest hits also return their full tuple. */
public final class JdbcNeutralIdentityLookupStore implements NeutralIdentityLookupStore {
    private static final ObjectMapper JSON=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final JdbcOperations jdbc;
    public JdbcNeutralIdentityLookupStore(JdbcOperations jdbc){this.jdbc=java.util.Objects.requireNonNull(jdbc);}
    @Override public List<Identity> find(UUID owner,UUID epoch,
            com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple tuple,long deadline) {
        // Full provider tuple, not the old listing alias or building-only key. Two rows are sufficient to reject ambiguity.
        String sql="""
                select i.id,c.id,c.revision,i.status,c.storage_state,o.name,o.road_address,o.lot_address,
                    o.longitude,o.latitude,o.coordinate_kind,i.public_place_id,r.bindings::text,r.binding_digest,
                    o.id as private_observation_id,
                    case when o.identity_scheme is null and i.public_place_id is not null and o.evidence_kind='NAVER_LOCAL'
                        then 'NAVER_LOCAL_PUBLIC_V1' else o.identity_scheme end as identity_scheme,
                    o.public_observation_id,po.public_place_id as observation_public_place_id,
                    p.key_version,p.normalized_title,p.address_kind,p.normalized_full_address,
                    %s as rights_covered,%s as dependency_rights
                from pinpop.place_identities i
                join pinpop.user_place_cards c on c.neutral_place_id=i.id and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
                join pinpop.place_observations o on o.id=c.neutral_observation_id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
                join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=i.owner_id and r.data_epoch=i.data_epoch
                left join pinpop.naver_public_place_observations po on po.id=o.public_observation_id
                left join pinpop.naver_public_places p on p.id=po.public_place_id
                where i.owner_id=? and i.data_epoch=? and (i.public_place_id=? or (
                    i.public_place_id is null and o.evidence_kind='NAVER_LOCAL'
                    and %s=? and case when nullif(%s,'') is not null then 'ROAD' else 'LOT' end=?
                    and coalesce(nullif(%s,''),%s)=?))
                order by i.id limit 2
                """.formatted(coverageSql("o","r.bindings"),dependencyRightsSql(),normalized("o.name"),
                        normalized("o.road_address"),normalized("o.road_address"),normalized("o.lot_address"));
        return jdbc.query(connection->{
            long remaining=deadline-System.nanoTime();if(remaining<=0)throw new IllegalStateException("identity lookup deadline elapsed");
            var statement=connection.prepareStatement(sql);
            statement.setQueryTimeout((int)Math.max(1,Math.min(3,(remaining+999_999_999L)/1_000_000_000L)));
            statement.setObject(1,owner);statement.setObject(2,epoch);statement.setObject(3,tuple.publicId().value());
            statement.setString(4,tuple.title());statement.setString(5,tuple.addressKind().name());statement.setString(6,tuple.fullAddress());
            return statement;
        },(rs,ignored)->{
            if(!rs.getBoolean("rights_covered"))throw new RightsUnavailable();
            String scheme=rs.getString("identity_scheme");
            if(scheme!=null&&!com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.SCHEME.equals(scheme))throw new RightsUnavailable();
            if(rs.getObject("public_observation_id")!=null) {
                var observed=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(rs.getString(6),rs.getString(7),rs.getString(8));
                if(scheme==null||!observed.publicId().value().equals(rs.getObject("observation_public_place_id",UUID.class))
                        ||!com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.KEY_VERSION.equals(rs.getString("key_version"))
                        ||!observed.title().equals(rs.getString("normalized_title"))||!observed.addressKind().name().equals(rs.getString("address_kind"))
                        ||!observed.fullAddress().equals(rs.getString("normalized_full_address")))throw new RightsUnavailable();
            }
            var bound=combinedRights(rights(rs.getString(13),rs.getBytes(14)),rs.getString("dependency_rights"));
            return new Identity(rs.getObject(1,UUID.class),rs.getObject(12,UUID.class),rs.getObject(2,UUID.class),
                    rs.getLong(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
                    rs.getBigDecimal(9),rs.getBigDecimal(10),rs.getString(11),rs.getObject("private_observation_id",UUID.class),scheme,bound);
        });
    }
    private static String normalized(String column) {
        // Exactly D9's whitespace set; no tabs, city aliases, floor stripping or entity decoding.
        return "btrim(regexp_replace(normalize("+column+",NFC),U&'[\\0020\\00a0\\1680\\2000-\\200a\\2028\\2029\\202f\\205f\\3000]+',' ','g'))";
    }
    private static String dependencyRightsSql(){
        return """
            (select coalesce(jsonb_agg(jsonb_build_object('bindings',rr.bindings,'digest',encode(rr.binding_digest,'hex'),'covered',%s)),'[]'::jsonb)
             from (
                select l.neutral_observation_id observation_id,l.neutral_rights_id rights_id
                from pinpop.user_place_card_sources l where l.user_id=i.owner_id and l.data_epoch=i.data_epoch and l.card_id=c.id
                    and l.place_origin='NAVER' and l.neutral_observation_id is not null
                union select a.observation_id,a.rights_id from pinpop.place_external_aliases a
                    where a.owner_id=i.owner_id and a.data_epoch=i.data_epoch and a.place_id=i.id
                union select b.observation_id,b.rights_id from pinpop.place_identity_bindings b
                    where b.owner_id=i.owner_id and b.data_epoch=i.data_epoch and b.place_id=i.id
             ) dependency
             left join pinpop.place_observations ro on ro.id=dependency.observation_id and ro.owner_id=i.owner_id and ro.data_epoch=i.data_epoch
             left join pinpop.place_observation_rights rr on rr.id=dependency.rights_id and rr.owner_id=i.owner_id and rr.data_epoch=i.data_epoch
             where ro.evidence_kind is distinct from 'NAVER_BOOKMARK' or ro.id=o.id)
            """.formatted(coverageSql("ro","rr.bindings"));
    }
    private record RightsKey(String source,String profile,String digest,Instant valid,Instant retention) { }
    private static List<Binding> combinedRights(List<Binding> current,String raw){
        try{
            var bundles=JSON.readTree(raw);if(!bundles.isArray())throw new RightsUnavailable();
            var all=new ArrayList<Binding>(current);
            for(var bundle:bundles){
                if(!bundle.path("covered").asBoolean())throw new RightsUnavailable();
                all.addAll(rights(JSON.writeValueAsString(bundle.get("bindings")),java.util.HexFormat.of().parseHex(text(bundle,"digest"))));
            }
            var grouped=new java.util.LinkedHashMap<RightsKey,java.util.TreeSet<String>>();
            for(var b:all)grouped.computeIfAbsent(new RightsKey(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),b.validUntil(),b.retentionDeadline()),ignored->new java.util.TreeSet<>()).addAll(b.effectiveFieldAllowlist());
            if(grouped.size()>4||grouped.keySet().stream().map(RightsKey::source).distinct().count()!=grouped.size())throw new RightsUnavailable();
            return grouped.entrySet().stream().map(e->{var k=e.getKey();return new Binding(k.source(),k.profile(),k.digest(),List.copyOf(e.getValue()),k.valid(),k.retention());}).toList();
        }catch(RuntimeException invalid){throw new RightsUnavailable();}
    }
    private static String coverageSql(String o,String bindings){
        String fields="jsonb_build_array('name','libraryCategory','categoryPolicyVersion','observationDigest','identityKey','selectionBinding')"
                +" || case when "+o+".evidence_kind='NAVER_BOOKMARK' then jsonb_build_array('externalAlias') else jsonb_build_array('rewardKey') end";
        for(var pair:List.of(new String[]{"road_address","roadAddress"},new String[]{"lot_address","lotAddress"},new String[]{"provider_category_raw","providerCategoryRaw"},new String[]{"website_url","websiteUrl"}))
            fields+=" || case when "+o+"."+pair[0]+" is null then '[]'::jsonb else jsonb_build_array('"+pair[1]+"') end";
        fields+=" || case when "+o+".observed_place_url is null or coalesce("+o+".map_action_evidence_kind,"+o+".evidence_kind) <> "+o+".evidence_kind then '[]'::jsonb else jsonb_build_array('observedPlaceUrl','externalAlias') end";
        fields+=" || case when "+o+".coordinate_kind='NAVER_POI' then jsonb_build_array('coordinate') else '[]'::jsonb end";
        String primary="case when "+o+".evidence_kind='NAVER_LOCAL' then 'NAVER_LOCAL' when "+o+".evidence_kind='NAVER_BOOKMARK' then 'NAVER_BOOKMARK' else 'NAVER_SERP_DISCOVERY' end";
        String supplemental="("+o+".map_action_evidence_kind is distinct from 'SERP_ADDRESS_BLOCK' or "+o+".evidence_kind='SERP_ADDRESS_BLOCK' or coalesce("+bindings+" @> '[{\"source\":\"NAVER_SERP_DISCOVERY\",\"effectiveFieldAllowlist\":[\"name\",\"roadAddress\",\"lotAddress\",\"observedPlaceUrl\",\"externalAlias\"]}]'::jsonb,false))";
        return "("+supplemental+" and "+o+".id is not null and coalesce("+bindings+" @> jsonb_build_array(jsonb_build_object('source',"+primary+",'effectiveFieldAllowlist',"+fields+")),false) and ("+o+".coordinate_kind is distinct from 'ADDRESS_GEOCODE' or coalesce("+bindings+" @> '[{\"source\":\"NAVER_GEOCODE\",\"effectiveFieldAllowlist\":[\"coordinate\"]}]'::jsonb,false)))";
    }
    private static List<Binding> rights(String raw,byte[] digest) {
        try{return parseRights(raw,digest);}catch(RuntimeException invalid){throw new RightsUnavailable();}
    }
    private static List<Binding> parseRights(String raw,byte[] digest) {
        JsonNode values=JSON.readTree(raw);if(!values.isArray()||values.isEmpty()||values.size()>3)throw new IllegalStateException("invalid identity rights rows");
        var bindings=new ArrayList<Binding>();
        for(var value:values) {
            var fields=value.path("effectiveFieldAllowlist");if(!fields.isArray()||fields.isEmpty()||fields.size()>32)throw new IllegalStateException("invalid identity rights fields");
            var allowed=new ArrayList<String>();for(var field:fields){if(!field.isString())throw new IllegalStateException("invalid identity rights field");allowed.add(field.stringValue());}
            bindings.add(new Binding(text(value,"source"),text(value,"rightsProfileId"),text(value,"rightsProfileDigest"),allowed,Instant.parse(text(value,"validUntil")),Instant.parse(text(value,"retentionDeadline"))));
        }
        try{if(digest==null||!java.security.MessageDigest.isEqual(digest,java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(bindings))))throw new IllegalStateException("identity rights commitment mismatch");}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        return List.copyOf(bindings);
    }
    private static String text(JsonNode node,String key){JsonNode value=node.get(key);if(value==null||!value.isString())throw new IllegalStateException("invalid identity row");return value.stringValue();}
}
