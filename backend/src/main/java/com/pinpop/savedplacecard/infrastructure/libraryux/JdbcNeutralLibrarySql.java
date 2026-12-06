package com.pinpop.savedplacecard.infrastructure.libraryux;

import java.sql.*;
import java.time.*;
import java.util.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralLibraryRepository.*;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.*;
import com.pinpop.savedplacecard.domain.neutral.ArchiveVenueFilter;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights;
import org.springframework.jdbc.core.simple.JdbcClient;
/** Neutral extension of the existing owner-first repository, without provider/enrichment joins. */
final class JdbcNeutralLibrarySql {
    private final JdbcClient jdbc;
    JdbcNeutralLibrarySql(JdbcClient jdbc){this.jdbc=jdbc;}
    private static final String REGION_CODE_SQL = """
			case %s
			  when '서울' then 'SEOUL' when '서울특별시' then 'SEOUL'
			  when '부산' then 'BUSAN' when '부산광역시' then 'BUSAN'
			  when '대구' then 'DAEGU' when '대구광역시' then 'DAEGU'
			  when '인천' then 'INCHEON' when '인천광역시' then 'INCHEON'
			  when '광주' then 'GWANGJU' when '광주광역시' then 'GWANGJU'
			  when '대전' then 'DAEJEON' when '대전광역시' then 'DAEJEON'
			  when '울산' then 'ULSAN' when '울산광역시' then 'ULSAN'
			  when '세종' then 'SEJONG' when '세종특별자치시' then 'SEJONG'
			  when '경기' then 'GYEONGGI' when '경기도' then 'GYEONGGI'
			  when '강원' then 'GANGWON' when '강원도' then 'GANGWON'
			  when '강원특별자치도' then 'GANGWON'
			  when '충북' then 'CHUNGBUK' when '충청북도' then 'CHUNGBUK'
			  when '충남' then 'CHUNGNAM' when '충청남도' then 'CHUNGNAM'
			  when '전북' then 'JEONBUK' when '전라북도' then 'JEONBUK'
			  when '전북특별자치도' then 'JEONBUK'
			  when '전남' then 'JEONNAM' when '전라남도' then 'JEONNAM'
			  when '경북' then 'GYEONGBUK' when '경상북도' then 'GYEONGBUK'
			  when '경남' then 'GYEONGNAM' when '경상남도' then 'GYEONGNAM'
			  when '제주' then 'JEJU' when '제주도' then 'JEJU'
			  when '제주특별자치도' then 'JEJU'
			end
			""";
    static final String INCLUSIVE_ORIGINS =
        "(card.place_origin='NAVER' or :include_user_confirmed and card.place_origin='USER_CONFIRMED')";
    static final String ELIGIBLE = """
        (exists(select 1 from pinpop.user_place_card_sources link
          join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
          where link.card_id=card.id and link.user_id=card.user_id and (source.platform='INSTAGRAM' or :tiktok and source.platform='TIKTOK' or :youtube and source.platform='YOUTUBE'))
        or (:include_map_saved and (
          not exists(select 1 from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
            where link.card_id=card.id and link.user_id=card.user_id and source.platform in ('TIKTOK','YOUTUBE'))
          or exists(select 1 from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
            where link.card_id=card.id and link.user_id=card.user_id and source.platform in ('KAKAO_MAP','PINPOP_MAP')))))
        """;
    boolean hasNaver(UUID owner,boolean maps){return jdbc.sql("select exists(select 1 from pinpop.user_place_cards card where card.user_id=:owner_id and card.storage_state='ACTIVE' and to_jsonb(card)->>'place_origin'='NAVER' and "+ELIGIBLE+")").param("owner_id",owner).param("include_map_saved",maps).param("tiktok",false).param("youtube",false).query(Boolean.class).single();}
    private static final String ACTIVE="""
        select card.id card_id,card.user_id,card.place_origin,card.data_epoch,card.neutral_place_id,
            card.storage_state,card.last_saved_at,card.is_favorite,card.revision,card.representative_source_id,card.selected_source_information_source_id,
            card.user_confirmed_address,coalesce(o.id,card.id) provider_snapshot_id,o.id observation_id,
            coalesce(o.name,card.user_confirmed_name) place_name,o.road_address,o.lot_address,
            o.provider_category_raw,o.category_policy_version,coalesce(o.library_category,'OTHER') library_category,
            coalesce(o.longitude,cast(card.user_confirmed_longitude as numeric)) longitude,coalesce(o.latitude,cast(card.user_confirmed_latitude as numeric)) latitude,o.coordinate_kind,o.website_url,o.observed_place_url,o.evidence_kind,encode(o.observation_digest,'hex') observation_digest,o.observed_at,
            o.identity_scheme,o.map_action_evidence_kind,identity.public_place_id,o.public_observation_id,po.public_place_id observation_public_place_id,public_place.key_version,public_place.normalized_title,public_place.address_kind,public_place.normalized_full_address,
            identity.status identity_status,identity.reward_group_id,rights.bindings,rights.binding_digest,
            (%s and %s) rights_covered,(coalesce(rights.bindings,'[]'::jsonb) || %s) scope_bindings,
            case when mapped.road_code is not null and mapped.lot_code is not null and mapped.road_code<>mapped.lot_code then null else coalesce(mapped.road_code,mapped.lot_code) end region_code,
            case when mapped.road_code is not null and mapped.lot_code is not null and mapped.road_code<>mapped.lot_code then 'ADDRESS_REGION_CONFLICT' when coalesce(mapped.road_code,mapped.lot_code) is null then 'ADDRESS_REGION_UNRECOGNIZED' else null end region_reason
        from pinpop.user_place_cards card
        left join pinpop.place_identities identity on identity.id=card.neutral_place_id and identity.owner_id=card.user_id and identity.data_epoch=card.data_epoch
        left join pinpop.place_observations o on o.id=card.neutral_observation_id and o.owner_id=card.user_id and o.place_id=identity.id and o.data_epoch=card.data_epoch
        left join pinpop.place_observation_rights rights on rights.id=o.rights_id and rights.owner_id=card.user_id and rights.data_epoch=card.data_epoch
        left join pinpop.naver_public_place_observations po on po.id=o.public_observation_id
        left join pinpop.naver_public_places public_place on public_place.id=po.public_place_id
        cross join lateral(select %s road_code,%s lot_code) mapped
        where card.user_id=:owner_id and card.storage_state='ACTIVE'
            and %s and (:map_preview and :include_map_saved or %s)
        """.formatted(NeutralStoredRights.coverageSql("o","rights.bindings"),NeutralStoredRights.visibleLinkedCoverageSql("card"),NeutralStoredRights.visibleLinkedBindingsSql("card"),REGION_CODE_SQL.formatted("split_part(coalesce(o.road_address,card.user_confirmed_address),' ',1)"),REGION_CODE_SQL.formatted("split_part(o.lot_address,' ',1)"),INCLUSIVE_ORIGINS,ELIGIBLE);
    private static final String VENUE_PREDICATE = """
        and card.place_origin='NAVER' and card.data_epoch=:venue_epoch and card.rights_covered
        and :venue_filter = (
          select case when hotel=leisure then null when hotel then 'HOTEL' else 'LEISURE' end
          from (
            select coalesce((array_agg(token order by ordinality desc) filter (where token<>''))[1]
                     = any(string_to_array(:venue_hotels, '>')), false) hotel,
                   coalesce(bool_or(token = any(string_to_array(:venue_leisure, '>'))), false) leisure
            from unnest(string_to_array(normalize(card.provider_category_raw, NFC), '>'))
                 with ordinality as parts(part, ordinality)
            cross join lateral (select btrim(parts.part, :venue_trim) collate "C" token) tokens
          ) membership
        )
        """;
    private static final String FILTERED="""
        select card.* from active_cards card where (:category='ALL' or card.library_category=:category)
          and (not :favorite_only or card.is_favorite)
          and (:region='' or card.region_code=:region)
          and (not :has_query
            or pinpop.saved_place_library_normalize_v1(card.place_name) collate "C" like ('%'||cast(:query_like as text)||'%') collate "C" escape '\\'
            or pinpop.saved_place_library_normalize_v1(coalesce(card.road_address,card.user_confirmed_address)) collate "C" like ('%'||cast(:query_like as text)||'%') collate "C" escape '\\'
            or pinpop.saved_place_library_normalize_v1(card.lot_address) collate "C" like ('%'||cast(:query_like as text)||'%') collate "C" escape '\\'
            or exists(select 1 from pinpop.user_place_card_sources link
              join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
              join pinpop.source_context_search_terms term on term.source_context_snapshot_id=link.source_context_snapshot_id and (term.scope='SOURCE' and term.place_context_id is null or term.scope='PLACE' and term.place_context_id=link.source_place_context_id)
              where link.user_id=card.user_id and link.card_id=card.card_id and (:tiktok or source.platform<>'TIKTOK') and (:youtube or source.platform<>'YOUTUBE') and term.normalized_term collate "C" like ('%'||cast(:query_like as text)||'%') collate "C" escape '\\'))
        """;
    private static final String SHARED_KEYWORDS="""
        select coalesce(jsonb_agg(k.value->>'text' order by k.ordinality),'[]'::jsonb) keywords
        from pinpop.shared_place_enrichment_roots r
        join pinpop.shared_place_enrichment_snapshots s on s.id=r.current_snapshot_id and s.root_id=r.id and s.incarnation_id=r.incarnation_id
        cross join lateral jsonb_array_elements(s.graph->'keywords') with ordinality k(value,ordinality)
        where r.public_place_id=card.public_place_id and r.service_data_epoch=card.data_epoch and r.suppressed_at is null
          and r.algorithm_version='shared-place-enrichment.v1' and s.fresh_until>transaction_timestamp() and (s.display_until is null or s.display_until>transaction_timestamp())
          and cardinality(s.source_use_ids)=(select count(*) from pinpop.shared_place_enrichment_source_uses u where u.id=any(s.source_use_ids)
            and u.purpose='GRAPH' and u.revoked_at is null and (u.display_until is null or u.display_until>transaction_timestamp()) and exists(select 1 from unnest(cast(:shared_revisions as text[])) token where split_part(token,':',1)=u.source))
        """;
    // Match only the selected description's eligible display values, using its existing
    // place-scoped search index. Other posts, source-wide tags and other places cannot match.
    private static final String SOURCE_KEYWORD_SEARCH="""
        exists(select 1 from (select 1) seed
        %s
        join pinpop.user_sources source on source.user_id=card.user_id and source.normalized_url=selected_info.selected_source_url
        join pinpop.user_place_card_sources link on link.user_id=card.user_id and link.card_id=card.card_id and link.source_id=source.id
        left join pinpop.source_context_search_terms term on term.source_context_snapshot_id=link.source_context_snapshot_id
          and term.scope='PLACE' and term.place_context_id=link.source_place_context_id
        cross join lateral jsonb_array_elements(coalesce(cast(selected_info.selected_context as jsonb)->'keywords','[]'::jsonb)
          || case when cast(selected_info.selected_context as jsonb)->'summary'='null'::jsonb
             then coalesce(cast(selected_info.selected_context as jsonb)->'mentionedItems','[]'::jsonb) else '[]'::jsonb end) word
        where (:tiktok or source.platform<>'TIKTOK') and (:youtube or source.platform<>'YOUTUBE') and cast(selected_info.selected_context as jsonb)->>'status'='AVAILABLE'
          and octet_length(word->>'text') between 1 and 64
          and pinpop.saved_place_library_normalize_v1(word->>'text')<>''
          and (term.normalized_term=pinpop.saved_place_library_normalize_v1(word->>'text')
            or cast(selected_info.selected_context as jsonb)->'summary'='null'::jsonb)
          and pinpop.saved_place_library_normalize_v1(word->>'text') collate "C" like ('%%'||cast(:query_like as text)||'%%') collate "C" escape '\\')
        """.formatted(com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.lateral("card").replace("place_origin='KAKAO'","place_origin='NAVER'"));
    private static String filtered(Query q){
        String predicate = q.neutral().venueFilter() == null ? "" : VENUE_PREDICATE;
        if(q.neutral().sharedRevisions()==null)return FILTERED + predicate;
        int start=FILTERED.indexOf("or exists(select 1 from pinpop.user_place_card_sources");
        String shared = FILTERED.substring(0,start)+" or "+SOURCE_KEYWORD_SEARCH+" or exists(select 1 from ("+SHARED_KEYWORDS+") shared cross join lateral jsonb_array_elements_text(shared.keywords) word where octet_length(word) between 1 and 64 and pinpop.saved_place_library_normalize_v1(word)<>'' and pinpop.saved_place_library_normalize_v1(word) collate \"C\" like ('%'||cast(:query_like as text)||'%') collate \"C\" escape '\\'))";
        return shared + predicate;
    }
    private static final String STATES="""
        select card.*,coalesce(visits.visit_count,0) visit_count,visits.last_visited_at,planned.planned_for_date,
          case when planned.planned_for_date>=:week_start and planned.planned_for_date<:week_end then 'THIS_WEEK' when coalesce(visits.visit_count,0)>0 then 'VISITED' else 'PENDING' end execution_status
        from filtered_cards card
        left join lateral(select count(*) visit_count,max(visited_at) last_visited_at from pinpop.user_place_visit_records visit where visit.user_id=card.user_id and visit.card_id=card.card_id) visits on true
        left join lateral(select planned_for_date from pinpop.user_place_visit_plans plan where plan.user_id=card.user_id and plan.card_id=card.card_id and plan.status='SCHEDULED') planned on true
        """;
    // A fifth distinct profile group indicates an incompatible scope.
    // Field allowlists are unioned only within the exact original profile metadata, never replaced by today's fields.
    private static final String RIGHTS="""
        rights_groups as (
          select binding->>'source' source,binding->>'rightsProfileId' profile,binding->>'rightsProfileDigest' digest,
            binding->>'validUntil' valid,binding->>'retentionDeadline' retention,
            jsonb_agg(distinct field order by field) fields
          from active_cards card cross join lateral jsonb_array_elements(card.scope_bindings) binding
            cross join lateral jsonb_array_elements(binding->'effectiveFieldAllowlist') field
          where card.place_origin='NAVER'
          group by 1,2,3,4,5 order by 1,2,3,4,5 limit 5
        )
        """;
    Scope count(Query q,Week continuation,CursorPosition after){
        NeutralStoredRights.verifyScope(jdbc.sql(NeutralStoredRights.visibleScopeCommitmentsSql("select card.id,card.user_id,card.data_epoch,card.neutral_observation_id from pinpop.user_place_cards card where card.user_id=:owner_id and card.storage_state='ACTIVE' and card.place_origin='NAVER' and (:map_preview and :include_map_saved or "+ELIGIBLE+")"))
            .param("owner_id",q.ownerId()).param("include_map_saved",q.includeMapSaved())
            .param("tiktok",q.neutral().tiktok()).param("youtube",q.neutral().youtube()).param("map_preview",q.neutral().reader().name().equals("MAP_PREVIEW")));
        boolean needs=q.sort()==Sort.NAME&&after!=null;
        String states=STATES.replace(":week_start","(select week_start from anchor)").replace(":week_end","(select week_start+7 from anchor)");
        String sql="with anchor as (select case when :continuation then cast(:continuation_week_start as date) else ((transaction_timestamp() at time zone 'Asia/Seoul')::date-(extract(isodow from transaction_timestamp() at time zone 'Asia/Seoul')::integer-1)) end week_start),active_cards as ("+ACTIVE+"),filtered_cards as ("+filtered(q)+"),states as ("+states+"),"+RIGHTS+"""
        ,anchor_name as(select place_name from active_cards where :needs_anchor and card_id=:after_card and provider_snapshot_id=:after_snapshot)
        select anchor.week_start,(select count(*) from active_cards) active_total,count(states.card_id) total,
          count(states.card_id) filter(where execution_status='PENDING') pending,count(states.card_id) filter(where execution_status='THIS_WEEK') this_week,count(states.card_id) filter(where execution_status='VISITED') visited,
          (select bool_or(place_origin='NAVER' and (observation_id is null or bindings is null or identity_status is null or not rights_covered)) from active_cards) missing_projection,
          (select bool_or(place_origin='NAVER' and data_epoch<>:epoch) from active_cards) stale_epoch,
          (select coalesce(jsonb_agg(jsonb_build_object('source',source,'rightsProfileId',profile,'rightsProfileDigest',digest,'validUntil',valid,'retentionDeadline',retention,'effectiveFieldAllowlist',fields)),'[]'::jsonb)::text from rights_groups) scope_rights,
          (not :needs_anchor or exists(select 1 from anchor_name)) anchor_ready,
          (select place_name from anchor_name) anchor_name
        from anchor left join states on true group by anchor.week_start
        """;
        return parameters(jdbc.sql(sql),q).param("continuation",continuation!=null).param("continuation_week_start",continuation==null?LocalDate.of(1970,1,5):continuation.start())
          .param("needs_anchor",needs).param("after_card",after==null?new UUID(0,0):after.cardId()).param("after_snapshot",after==null?new UUID(0,0):after.providerSnapshotId()).param("epoch",q.neutral().dataEpoch())
          .query((rs,i)->{if(!rs.getBoolean("anchor_ready"))throw new NeutralLibraryRepository.InvalidAnchor();var start=rs.getObject("week_start",LocalDate.class);String raw=rs.getString("scope_rights");
            var rights="[]".equals(raw)?List.<NeutralPlacePersistenceStore.Right>of():NeutralStoredRights.parseScope(raw);
            return new Scope(new CountSnapshot(new Week(start,start.plusDays(7)),rs.getLong("active_total"),new Counts(rs.getLong("total"),rs.getLong("pending"),rs.getLong("this_week"),rs.getLong("visited")),needs?new AnchorName(com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.normalize(rs.getString("anchor_name")),rs.getString("anchor_name")):null),rights,rs.getBoolean("missing_projection"),rs.getBoolean("stale_epoch"));}).single();
    }
    List<Row> list(Query q,Week week,CursorPosition after,AnchorName anchor,int max){
        String name="pinpop.saved_place_library_normalize_v1(place_name) collate \"C\"";
        String order=q.sort()==Sort.NAME?name+" asc,place_name collate \"C\" asc,card_id asc":"last_saved_at desc,card_id desc";
        String predicate=q.sort()==Sort.NAME?"("+name+",place_name collate \"C\",card_id)>(cast(:after_name as text) collate \"C\",cast(:after_display as text) collate \"C\",:after_id)":"(last_saved_at,card_id)<(:after_at,:after_id)";
        String filtered=filtered(q)+(q.neutral().reader()==com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.MAP_PREVIEW?" and card.longitude is not null and card.latitude is not null":"");
        String sql="with active_cards as ("+ACTIVE+"),filtered_cards as ("+filtered+"),states as ("+STATES+"),page as (select * from states where (:execution='ALL' or execution_status=:execution) and (not :has_after or "+predicate+") order by "+order+" limit :maximum_rows) select page.*,selected_info.*,representative.preview_url,representative.source_platform,representative.source_url"+(q.neutral().sharedRevisions()==null?"":",shared.keywords::text shared_keywords")+" from page "+com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.lateral("page").replace("place_origin='KAKAO'","place_origin='NAVER'")+(q.neutral().sharedRevisions()==null?"":" left join lateral("+SHARED_KEYWORDS.replace("card.public_place_id","page.public_place_id").replace("card.data_epoch","page.data_epoch")+") shared on true")+" left join lateral(select source.preview_url,case when source.platform in ('INSTAGRAM','PINPOP_MAP','TIKTOK','YOUTUBE') then source.platform end source_platform,case when source.platform in ('INSTAGRAM','TIKTOK','YOUTUBE') then source.normalized_url end source_url from pinpop.user_place_card_sources link join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id where link.card_id=page.card_id and link.user_id=page.user_id and (source.platform='INSTAGRAM' or (:tiktok and source.platform='TIKTOK') or (:youtube and source.platform='YOUTUBE') or (:include_map_saved and source.platform='PINPOP_MAP') or (:include_map_saved and not :tiktok and source.platform='KAKAO_MAP')) order by (source.id=page.representative_source_id) desc,link.linked_at desc,source.id desc limit 1) representative on true order by "+order;
        return parameters(jdbc.sql(sql),q).param("execution",q.execution().name()).param("week_start",week.start()).param("week_end",week.endExclusive())
          .param("has_after",after!=null).param("after_at",OffsetDateTime.ofInstant(after==null?Instant.parse("9999-12-31T23:59:59.999999Z"):after.lastSavedAt(),ZoneOffset.UTC)).param("after_id",after==null?new UUID(0,0):after.cardId())
          .param("after_name",anchor==null?"":anchor.normalized()).param("after_display",anchor==null?"":anchor.display()).param("maximum_rows",max).query((rs,i)->row(rs,q.neutral().sharedRevisions()!=null,q.neutral().sourceContract())).list();
    }
    private static JdbcClient.StatementSpec parameters(JdbcClient.StatementSpec s,Query q){
        if(q.neutral().sharedRevisions()!=null)s=s.param("shared_revisions","{"+String.join(",",q.neutral().sharedRevisions())+"}");
        var venue = q.neutral().venueFilter();
        if (venue != null) {
            s = s.param("venue_epoch", q.neutral().dataEpoch())
                    .param("venue_filter", venue.name())
                    .param("venue_hotels", String.join(">", ArchiveVenueFilter.HOTEL_LABELS))
                    .param("venue_leisure", String.join(">", ArchiveVenueFilter.LEISURE_GROUPS))
                    .param("venue_trim", ArchiveVenueFilter.TRIM_CHARACTERS);
        }
        return s.param("owner_id",q.ownerId()).param("include_map_saved",q.includeMapSaved()).param("tiktok",q.neutral().tiktok()).param("youtube",q.neutral().youtube()).param("map_preview",q.neutral().reader().name().equals("MAP_PREVIEW")).param("include_user_confirmed",q.includeUserConfirmed()).param("category",q.category().name()).param("favorite_only",q.favoriteOnly()).param("has_query",q.normalizedQuery()!=null).param("query_like",q.escapedQuery()==null?"":q.escapedQuery()).param("region",q.neutral().regionCode()==null?"":q.neutral().regionCode());}
    private static Row row(ResultSet rs,boolean shared,com.pinpop.extraction.application.port.in.SocialSourceContract contract)throws SQLException {
        boolean naver="NAVER".equals(rs.getString("place_origin"));String road=rs.getString("road_address"),lot=rs.getString("lot_address"),raw=rs.getString("provider_category_raw"),address=rs.getString("user_confirmed_address");
        var resolved=SavedPlaceCardRegion.resolve(naver?road:address,lot);var region=new Region(RegionStatus.valueOf(resolved.status().name()),resolved.code()==null?null:RegionCode.valueOf(resolved.code().name()),resolved.label(),resolved.reason()==null?null:RegionReason.valueOf(resolved.reason().name()));
        var keywords=com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.keywords(rs,contract);
        if(shared && naver){var values=new ArrayList<String>();for(var value:tools.jackson.databind.json.JsonMapper.builder().build().readTree(rs.getString("shared_keywords")))values.add(value.asString());keywords=com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.sourceFirst(keywords,values);}String preview=rs.getString("preview_url");Category category=Category.valueOf(rs.getString("library_category"));String label=switch(category){case CAFE->"카페";case FOOD->"맛집";case EXHIBITION->"전시";case POPUP->"팝업";default->"기타";};
        var item=new Item(rs.getObject("user_id",UUID.class),rs.getObject("card_id",UUID.class),StorageState.ACTIVE,rs.getObject("provider_snapshot_id",UUID.class),rs.getString("place_name"),region,new DisplayAddress(naver?(road==null?lot:road):address,road,lot,naver?"NAVER":"USER_CONFIRMED"),new DisplayCategory(raw,raw,null,null),instant(rs,"last_saved_at"),preview==null?null:new ListThumbnail(ThumbnailKind.SOURCE_PREVIEW,preview),category,label,keywords.stream().limit(3).toList(),Execution.valueOf(rs.getString("execution_status")),rs.getLong("visit_count"),instant(rs,"last_visited_at"),rs.getObject("planned_for_date",LocalDate.class),rs.getBoolean("is_favorite"),keywords.size(),keywords.size()>3,rs.getLong("revision"));
        NeutralPlacePersistenceStore.Card core=null;if(naver){String scheme=NeutralStoredRights.validatedIdentityScheme(rs,rs.getString("place_name"),road,lot,rs.getString("evidence_kind"));var o=new NeutralPlacePersistenceStore.Observation(rs.getString("place_name"),raw,category.name(),rs.getString("category_policy_version"),road,lot,rs.getBigDecimal("longitude"),rs.getBigDecimal("latitude"),rs.getString("coordinate_kind"),rs.getString("website_url"),rs.getString("observed_place_url"),rs.getString("evidence_kind"),rs.getString("observation_digest"),instant(rs,"observed_at"),rs.getString("map_action_evidence_kind")==null?rs.getString("evidence_kind"):rs.getString("map_action_evidence_kind"));
            core=new NeutralPlacePersistenceStore.Card(rs.getObject("neutral_place_id",UUID.class),item.cardId(),rs.getObject("data_epoch",UUID.class),rs.getString("identity_status"),rs.getObject("reward_group_id",UUID.class),item.revision(),"ACTIVE",o,NeutralStoredRights.parse(rs.getString("bindings"),rs.getBytes("binding_digest")),scheme);}
        return new Row(item,core,rs.getBigDecimal("longitude"),rs.getBigDecimal("latitude"),keywords,rs.getString("source_platform"),rs.getString("source_url"));
    }
    private static Instant instant(ResultSet rs,String field)throws SQLException {var value=rs.getTimestamp(field);return value==null?null:value.toInstant();}
}
