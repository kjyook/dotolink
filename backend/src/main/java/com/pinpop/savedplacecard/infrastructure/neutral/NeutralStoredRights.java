package com.pinpop.savedplacecard.infrastructure.neutral;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;

import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public final class NeutralStoredRights {
    static final ObjectMapper JSON=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private NeutralStoredRights(){ }
    public static List<Right> parse(String raw) { return parse(raw, 3); }
    public static List<Right> parseScope(String raw) { return parse(raw, 4); }
    private static List<Right> parse(String raw, int maximum) {
        if(raw==null)return List.of();JsonNode values=JSON.readTree(raw);if(!values.isArray()||values.isEmpty()||values.size()>maximum)throw new IllegalStateException("invalid stored rights");
        var rights=new ArrayList<Right>();
        for(var value:values) {
            if(!value.isObject()||value.size()!=6)throw new IllegalStateException("invalid stored rights");var fields=value.path("effectiveFieldAllowlist");
            if(!fields.isArray()||fields.isEmpty()||fields.size()>32)throw new IllegalStateException("invalid stored rights fields");var allowed=new ArrayList<String>();
            for(var field:fields){if(!field.isString())throw new IllegalStateException("invalid stored rights field");allowed.add(field.stringValue());}
            rights.add(new Right(text(value,"source"),text(value,"rightsProfileId"),text(value,"rightsProfileDigest"),allowed,Instant.parse(text(value,"validUntil")),Instant.parse(text(value,"retentionDeadline"))));
        }
        return List.copyOf(rights);
    }
    public static List<Right> parse(String raw,byte[] digest) {
        if(raw==null&&digest==null)return List.of();
        try {
            var rights=parse(raw);var actual=java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(rights));
            if(digest==null||!java.security.MessageDigest.isEqual(digest,actual))throw unavailable();
            return rights;
        }catch(RuntimeException|java.security.NoSuchAlgorithmException invalid){throw unavailable();}
    }
    public static void requireCoverage(boolean valid){if(!valid)throw unavailable();}
    public static String validatedIdentityScheme(java.sql.ResultSet rs,String name,String road,String lot,String evidence)throws java.sql.SQLException {
        String scheme=rs.getString("identity_scheme");
        java.util.UUID bound=rs.getObject("public_place_id",java.util.UUID.class);
        if(scheme==null) {
            if(rs.getObject("public_observation_id")!=null)throw new NeutralPlacePersistenceStore.RightsUnavailable();
            if(bound==null)return null;
            // A Bookmark import can bind a legacy Local card without rewriting its retained observation.
            if(!"NAVER_LOCAL".equals(evidence))throw new NeutralPlacePersistenceStore.RightsUnavailable();
            scheme=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.SCHEME;
        }
        if(!com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.SCHEME.equals(scheme)||!List.of("NAVER_LOCAL", "NAVER_BOOKMARK").contains(evidence))throw new NeutralPlacePersistenceStore.RightsUnavailable();
        try {
            var tuple=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(name,road,lot);
            if((bound!=null||"NAVER_BOOKMARK".equals(evidence))&&!tuple.publicId().value().equals(bound))throw new NeutralPlacePersistenceStore.RightsUnavailable();
            if(rs.getObject("public_observation_id")!=null&&(!tuple.publicId().value().equals(rs.getObject("observation_public_place_id",java.util.UUID.class))
                    ||!com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.KEY_VERSION.equals(rs.getString("key_version"))
                    ||!tuple.title().equals(rs.getString("normalized_title"))||!tuple.addressKind().name().equals(rs.getString("address_kind"))
                    ||!tuple.fullAddress().equals(rs.getString("normalized_full_address"))))throw new NeutralPlacePersistenceStore.RightsUnavailable();
        } catch(IllegalArgumentException invalid){throw new NeutralPlacePersistenceStore.RightsUnavailable();}
        return scheme;
    }
    private static com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable unavailable(){return new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable();}
    /** SQL aliases are fixed repository literals. Evaluate per observation before union or pagination. */
    public static String coverageSql(String o,String bindings){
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
    public static String visibleLinkedCoverageSql(String card) {
        return linkedCoverageSql(card).replace("where coverage_link.user_id=", "where "
                + visibleLinkedSourceSql("coverage_link") + " and coverage_link.user_id=");
    }

    public static String visibleLinkedBindingsSql(String card) {
        return linkedBindingsSql(card).replace("where rights_link.user_id=", "where "
                + visibleLinkedSourceSql("rights_link") + " and rights_link.user_id=");
    }

    public static String visibleScopeCommitmentsSql(String cards) {
        return scopeCommitmentsSql(cards) + " where " + visibleLinkedSourceSql("s");
    }

    private static String visibleLinkedSourceSql(String link) {
        return "exists(select 1 from pinpop.user_sources visible_source where visible_source.id="
                + link + ".source_id and visible_source.user_id=" + link + ".user_id"
                + " and (:tiktok or visible_source.platform<>'TIKTOK')"
                + " and (:youtube or visible_source.platform<>'YOUTUBE'))";
    }

    public static String linkedCoverageSql(String card){return "not exists(select 1 from pinpop.user_place_card_sources coverage_link left join pinpop.place_observations coverage_o on coverage_o.id=coverage_link.neutral_observation_id and coverage_o.owner_id=coverage_link.user_id and coverage_o.data_epoch=coverage_link.data_epoch left join pinpop.place_observation_rights coverage_r on coverage_r.id=coverage_link.neutral_rights_id and coverage_r.owner_id=coverage_link.user_id and coverage_r.data_epoch=coverage_link.data_epoch where coverage_link.user_id="+card+".user_id and coverage_link.card_id="+card+".id and coverage_link.place_origin='NAVER' and coverage_link.neutral_observation_id is not null and not "+coverageSql("coverage_o","coverage_r.bindings")+")";}
    public static String linkedBindingsSql(String card){return "coalesce((select jsonb_agg(linked_binding) from pinpop.user_place_card_sources rights_link join pinpop.place_observation_rights linked_r on linked_r.id=rights_link.neutral_rights_id and linked_r.owner_id=rights_link.user_id and linked_r.data_epoch=rights_link.data_epoch cross join lateral jsonb_array_elements(linked_r.bindings) linked_binding where rights_link.user_id="+card+".user_id and rights_link.card_id="+card+".id and rights_link.place_origin='NAVER' and rights_link.neutral_observation_id is not null and (linked_binding->>'source'<>'NAVER_BOOKMARK' or rights_link.neutral_observation_id="+card+".neutral_observation_id)),'[]'::jsonb)";}
    /** Verify original commitments in the caller's repeatable-read snapshot before any scope union. */
    public static String scopeCommitmentsSql(String cards){return "with scope_cards as ("+cards+") select r.bindings::text,r.binding_digest from scope_cards c join pinpop.place_observations o on o.id=c.neutral_observation_id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=c.user_id and r.data_epoch=c.data_epoch union all select r.bindings::text,r.binding_digest from scope_cards c join pinpop.user_place_card_sources s on s.user_id=c.user_id and s.card_id=c.id and s.place_origin='NAVER' and s.neutral_observation_id is not null join pinpop.place_observation_rights r on r.id=s.neutral_rights_id and r.owner_id=s.user_id and r.data_epoch=s.data_epoch";}
    public static void verifyScope(org.springframework.jdbc.core.simple.JdbcClient.StatementSpec statement){statement.query(rows->{while(rows.next())if(parse(rows.getString(1),rows.getBytes(2)).isEmpty())throw unavailable();return true;});}
    private static String text(JsonNode value,String key){var field=value.get(key);if(field==null||!field.isString())throw new IllegalStateException("invalid stored rights");return field.stringValue();}
}
