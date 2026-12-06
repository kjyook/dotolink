package com.pinpop.savedplacecard.infrastructure.libraryux;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.FailureReason;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryDigests;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryDigests.Action;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.AnchorName;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CountSnapshot;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Counts;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.DisplayAddress;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.DisplayCategory;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.ListThumbnail;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Region;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.RegionCode;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.RegionReason;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.RegionStatus;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.StorageState;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.ThumbnailKind;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Owner-first PostgreSQL implementation for library list, keywords and mutations. */
public final class JdbcSavedPlaceLibraryRepository implements SavedPlaceLibraryRepository, com.pinpop.savedplacecard.application.port.out.neutral.NeutralLibraryRepository {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private static final String CATEGORY_SQL = """
			case
			  when exists (select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) s
			    where s collate "C" = '팝업스토어' collate "C") then 'POPUP'
			  when exists (select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) s
			    where s collate "C" in ('전시관' collate "C", '미술관' collate "C",
			      '박물관' collate "C", '갤러리' collate "C")) then 'EXHIBITION'
			  when snapshot.category_group_code collate "C" = 'CE7' collate "C"
			    or exists (select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) s
			      where s collate "C" in ('카페' collate "C", '디저트카페' collate "C",
			        '테마카페' collate "C")) then 'CAFE'
			  when snapshot.category_group_code collate "C" = 'FD6' collate "C"
			    or exists (select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) s
			      where s collate "C" in ('음식점' collate "C", '한식' collate "C",
			        '일식' collate "C", '중식' collate "C", '양식' collate "C",
			        '분식' collate "C", '뷔페' collate "C", '패스트푸드' collate "C",
			        '치킨' collate "C", '피자' collate "C", '술집' collate "C",
			        '주점' collate "C", '호프' collate "C", '요리주점' collate "C",
			        '이자카야' collate "C", '와인바' collate "C", '칵테일바' collate "C",
			        '포장마차' collate "C")) then 'FOOD'
			  else 'OTHER'
			end
			""";

	private static final String SEARCH_SQL = """
			(not :has_query
			 or pinpop.saved_place_library_normalize_v1(snapshot.place_name) collate "C"
			      like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\'
			 or pinpop.saved_place_library_normalize_v1(snapshot.road_address_name) collate "C"
			      like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\'
			 or pinpop.saved_place_library_normalize_v1(snapshot.address_name) collate "C"
			      like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\'
			 or exists (
			   select 1 from pinpop.user_place_card_sources search_link
			   join pinpop.source_context_search_terms source_term
			     on source_term.source_context_snapshot_id = search_link.source_context_snapshot_id
			    and ((source_term.scope = 'SOURCE' and source_term.place_context_id is null)
			      or (source_term.scope = 'PLACE'
			        and source_term.place_context_id = search_link.source_place_context_id))
			   where search_link.card_id = card.id and search_link.user_id = card.user_id
			     and source_term.normalized_term collate "C"
			       like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\')
			 or exists (
			   select 1 from pinpop.place_enrichment_jobs search_job
			   join pinpop.place_enrichment_snapshots search_snapshot
			     on search_snapshot.job_id = search_job.id
			    and search_snapshot.provider_place_fk = search_job.provider_place_fk
			    and search_snapshot.enrichment_version = search_job.enrichment_version
			    and search_snapshot.status = search_job.status
			   join pinpop.place_enrichment_summary_search_terms enrichment_term
			     on enrichment_term.snapshot_id = search_snapshot.id
			   where search_job.provider_place_fk = card.provider_place_fk
			     and search_job.enrichment_version = (select max(candidate.enrichment_version) from pinpop.place_enrichment_jobs candidate where candidate.provider_place_fk = card.provider_place_fk and candidate.status in ('READY', 'PARTIAL'))
			     and search_job.status in ('READY', 'PARTIAL')
			     and enrichment_term.normalized_term collate "C"
			       like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\'))
			""";

	private static final String COUNT_SQL = """
			with anchor as (
			  select case when :continuation then cast(:continuation_week_start as date)
			    else ((transaction_timestamp() at time zone 'Asia/Seoul')::date
			      - (extract(isodow from transaction_timestamp() at time zone 'Asia/Seoul')::integer - 1))
			  end as week_start
			), anchor_name as (
			  select pinpop.saved_place_library_normalize_v1(place_name) as normalized_name,
			         place_name as display_name
			  from pinpop.provider_place_snapshots
			  where :needs_name_anchor and id = :after_snapshot_id
			), active_cards as (
			  select card.id as card_id, card.user_id, card.is_favorite,
			         %s as library_category
			  from pinpop.user_place_cards card
			  join pinpop.provider_places place on place.id = card.provider_place_fk
			  join pinpop.provider_place_snapshots snapshot
			    on snapshot.provider_place_fk = place.id and snapshot.id = place.current_snapshot_id
			  where card.user_id = :owner_id and card.storage_state = 'ACTIVE' and card.provider_place_fk is not null and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
			), filtered_cards as (
			  select card_candidate.card_id, card_candidate.user_id from active_cards card_candidate
			  join pinpop.user_place_cards card on card.id = card_candidate.card_id
			  join pinpop.provider_places place on place.id = card.provider_place_fk
			  join pinpop.provider_place_snapshots snapshot
			    on snapshot.provider_place_fk = place.id and snapshot.id = place.current_snapshot_id
			  where %s and (:category = 'ALL' or card_candidate.library_category = :category)
			    and (not :favorite_only or card_candidate.is_favorite)
			), states as (
			  select candidate.card_id,
			    case when scheduled.planned_for_date >= anchor.week_start
			              and scheduled.planned_for_date < anchor.week_start + 7 then 'THIS_WEEK'
			         when coalesce(visits.visit_count, 0) > 0 then 'VISITED'
			         else 'PENDING' end as execution_status
			  from filtered_cards candidate cross join anchor
			  left join lateral (select count(*) as visit_count
			    from pinpop.user_place_visit_records visit
			    where visit.user_id = candidate.user_id and visit.card_id = candidate.card_id) visits on true
			  left join lateral (select plan.planned_for_date
			    from pinpop.user_place_visit_plans plan
			    where plan.user_id = candidate.user_id and plan.card_id = candidate.card_id
			      and plan.status = 'SCHEDULED') scheduled on true
			)
			select anchor.week_start, (select count(*) from active_cards) as active_total,
			       count(states.card_id) as total,
			       count(states.card_id) filter (where execution_status = 'PENDING') as pending,
			       count(states.card_id) filter (where execution_status = 'THIS_WEEK') as this_week,
			       count(states.card_id) filter (where execution_status = 'VISITED') as visited,
			       (not :needs_name_anchor or exists(select 1 from anchor_name)) as anchor_ready,
			       (select normalized_name from anchor_name) as anchor_normalized_name,
			       (select display_name from anchor_name) as anchor_display_name
			from anchor left join states on true group by anchor.week_start
			""".formatted(CATEGORY_SQL, SEARCH_SQL);

	private static final String ITEM_SQL_TEMPLATE = """
			with card_candidates as (
			  select card.id as card_id, card.user_id, card.provider_place_fk,
			         place.current_snapshot_id as provider_snapshot_id,
			         card.storage_state, card.representative_source_id, card.last_saved_at,
			         card.is_favorite, card.revision,
			         snapshot.place_name, snapshot.road_address_name, snapshot.address_name,
			         snapshot.category_name, snapshot.category_group_code,
			         snapshot.category_group_name, representative.preview_url,
			         %s as library_category
			  from pinpop.user_place_cards card
			  join pinpop.provider_places place on place.id = card.provider_place_fk
			  join pinpop.provider_place_snapshots snapshot
			    on snapshot.provider_place_fk = place.id and snapshot.id = place.current_snapshot_id
			  join lateral (select source.* from pinpop.user_place_card_sources link
              join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
              where link.card_id=card.id and link.user_id=card.user_id
                and (:include_map_saved or source.platform='INSTAGRAM')
              order by (source.id=card.representative_source_id) desc,link.linked_at desc,source.id desc limit 1) representative on true
			   and representative.user_id = card.user_id
			  where card.user_id = :owner_id and card.storage_state = 'ACTIVE' and card.provider_place_fk is not null and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
			    and %s
			), projected as (
			  select candidate.*, coalesce(visits.visit_count, 0) as visit_count,
			         visits.last_visited_at, scheduled.planned_for_date,
			         case when scheduled.planned_for_date >= :week_start
			                   and scheduled.planned_for_date < :week_end then 'THIS_WEEK'
			              when coalesce(visits.visit_count, 0) > 0 then 'VISITED'
			              else 'PENDING' end as execution_status
			  from card_candidates candidate
			  left join lateral (select count(*) as visit_count, max(visited_at) as last_visited_at
			    from pinpop.user_place_visit_records visit
			    where visit.user_id = candidate.user_id and visit.card_id = candidate.card_id) visits on true
			  left join lateral (select plan.planned_for_date
			    from pinpop.user_place_visit_plans plan
			    where plan.user_id = candidate.user_id and plan.card_id = candidate.card_id
			      and plan.status = 'SCHEDULED') scheduled on true
			  where (:category = 'ALL' or candidate.library_category = :category)
			    and (not :favorite_only or candidate.is_favorite)
			), page as (
			  select * from projected
			  where (:execution = 'ALL' or execution_status = :execution)
			    and (%s)
			  order by %s limit :maximum_rows
			)
			select page.*, v5.contexts_json,
			       enrichment_job.id as enrichment_job_id,
			       enrichment_job.provider_place_fk as enrichment_job_place_id,
			       enrichment_job.enrichment_version as enrichment_job_version,
			       enrichment_job.status as enrichment_job_status,
			       enrichment_snapshot.id as enrichment_snapshot_id,
			       enrichment_snapshot.job_id as enrichment_snapshot_job_id,
			       enrichment_snapshot.provider_place_fk as enrichment_snapshot_place_id,
			       enrichment_snapshot.enrichment_version as enrichment_snapshot_version,
			       enrichment_snapshot.status as enrichment_snapshot_status,
			       facts.keywords_json
			from page
			left join lateral (
			  select coalesce(jsonb_agg(jsonb_build_object(
			    'sourceId', link.source_id::text, 'linkedAt', link.linked_at,
			    'representative', link.source_id = page.representative_source_id,
			    'keywords', coalesce(keywords.values, '[]'::jsonb))
			    order by link.linked_at desc, link.source_id desc), '[]'::jsonb)::text as contexts_json
			  from pinpop.user_place_card_sources link
			  join pinpop.source_place_contexts context
			    on context.source_context_snapshot_id = link.source_context_snapshot_id
			   and context.place_context_id = link.source_place_context_id
			  left join lateral (select jsonb_agg(jsonb_build_object(
			    'ordinal', keyword.ordinality, 'value', keyword.value ->> 'text')
			    order by keyword.ordinality) as values
			    from jsonb_array_elements(context.place_context -> 'keywords')
			      with ordinality as keyword(value, ordinality)) keywords on true
			  where link.card_id = page.card_id and link.user_id = page.user_id
			) v5 on true
			left join lateral (select candidate.* from pinpop.place_enrichment_jobs candidate
			  where candidate.provider_place_fk = page.provider_place_fk
			  order by (candidate.status in ('READY', 'PARTIAL')) desc,
			    candidate.enrichment_version desc limit 1) enrichment_job on true
			left join pinpop.place_enrichment_snapshots enrichment_snapshot
			  on enrichment_snapshot.job_id = enrichment_job.id
			left join lateral (select coalesce(jsonb_agg(jsonb_build_object(
			  'itemOrdinal', summary.item_ordinal, 'arrayOrdinal', keyword.ordinality,
			  'value', keyword.value) order by summary.item_ordinal, keyword.ordinality),
			  '[]'::jsonb)::text as keywords_json
			  from pinpop.place_enrichment_summary_items summary
			  cross join lateral unnest(summary.keyword_values)
			    with ordinality as keyword(value, ordinality)
			  where summary.snapshot_id = enrichment_snapshot.id) facts on true
			order by %s
			""";

	private static final String RECENT_PREDICATE =
			"not :has_after or (last_saved_at, card_id) < (:after_at, :after_id)";
	private static final String RECENT_ORDER = "last_saved_at desc, card_id desc";
	private static final String NAME_PREDICATE = "not :has_after or "
			+ "(pinpop.saved_place_library_normalize_v1(place_name) collate \"C\", "
			+ "place_name collate \"C\", card_id) > "
			+ "(cast(:after_normalized_name as text) collate \"C\", "
			+ "cast(:after_display_name as text) collate \"C\", :after_id)";
	private static final String NAME_ORDER =
			"pinpop.saved_place_library_normalize_v1(place_name) collate \"C\" asc, "
			+ "place_name collate \"C\" asc, card_id asc";

	private static final String KEYWORDS_SQL = """
			select card.id as card_id, card.provider_place_fk,
			       v5.contexts_json,
			       enrichment_job.id as enrichment_job_id,
			       enrichment_job.provider_place_fk as enrichment_job_place_id,
			       enrichment_job.enrichment_version as enrichment_job_version,
			       enrichment_job.status as enrichment_job_status,
			       enrichment_snapshot.id as enrichment_snapshot_id,
			       enrichment_snapshot.job_id as enrichment_snapshot_job_id,
			       enrichment_snapshot.provider_place_fk as enrichment_snapshot_place_id,
			       enrichment_snapshot.enrichment_version as enrichment_snapshot_version,
			       enrichment_snapshot.status as enrichment_snapshot_status,
			       facts.keywords_json
			from pinpop.user_place_cards card
			left join lateral (
			  select coalesce(jsonb_agg(jsonb_build_object(
			    'sourceId', link.source_id::text, 'linkedAt', link.linked_at,
			    'representative', link.source_id = card.representative_source_id,
			    'keywords', coalesce(keywords.values, '[]'::jsonb))
			    order by link.linked_at desc, link.source_id desc), '[]'::jsonb)::text as contexts_json
			  from pinpop.user_place_card_sources link
			  join pinpop.source_place_contexts context
			    on context.source_context_snapshot_id = link.source_context_snapshot_id
			   and context.place_context_id = link.source_place_context_id
			  left join lateral (select jsonb_agg(jsonb_build_object(
			    'ordinal', keyword.ordinality, 'value', keyword.value ->> 'text')
			    order by keyword.ordinality) as values
			    from jsonb_array_elements(context.place_context -> 'keywords')
			      with ordinality as keyword(value, ordinality)) keywords on true
			  where link.card_id = card.id and link.user_id = card.user_id
			) v5 on true
			left join lateral (select candidate.* from pinpop.place_enrichment_jobs candidate
			  where candidate.provider_place_fk = card.provider_place_fk
			  order by (candidate.status in ('READY', 'PARTIAL')) desc,
			    candidate.enrichment_version desc limit 1) enrichment_job on true
			left join pinpop.place_enrichment_snapshots enrichment_snapshot
			  on enrichment_snapshot.job_id = enrichment_job.id
			left join lateral (select coalesce(jsonb_agg(jsonb_build_object(
			  'itemOrdinal', summary.item_ordinal, 'arrayOrdinal', keyword.ordinality,
			  'value', keyword.value) order by summary.item_ordinal, keyword.ordinality),
			  '[]'::jsonb)::text as keywords_json
			  from pinpop.place_enrichment_summary_items summary
			  cross join lateral unnest(summary.keyword_values)
			    with ordinality as keyword(value, ordinality)
			  where summary.snapshot_id = enrichment_snapshot.id) facts on true
			where card.user_id = :owner_id and card.id = :card_id
			  and card.storage_state = 'ACTIVE' and card.provider_place_fk is not null and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
			""";

	private static final String FAVORITE_STATE_SQL = """
			select id as card_id, is_favorite, revision
			from pinpop.user_place_cards
			where user_id = :owner_id and id = :card_id and storage_state = 'ACTIVE'
			""";

	private static final String FIND_MUTATION_SQL = """
			select request.id, request.user_id, request.card_id, request.action,
			       request.idempotency_key_digest, request.request_digest,
			       request.expected_revision, request.requested_favorite,
			       request.created_at,
			       result.response_schema_version, result.favorite_response_value,
			       result.removal_response_storage_state, result.resulting_revision,
			       result.recorded_at
			from pinpop.saved_place_library_mutation_requests request
			left join pinpop.saved_place_library_mutation_results result
			  on result.request_id = request.id
			where request.user_id = :owner_id
			  and request.idempotency_key_digest = :key_digest
			""";

	private final JdbcClient jdbc;

    // Additive reader: the owner/card predicate and all filters precede page/count. Private
    // addresses stay separate from provider road/lot fields throughout the projection.
    static final String INCLUSIVE_CARD_SCOPE = """
        from pinpop.user_place_cards card
        left join pinpop.provider_places place on place.id=card.provider_place_fk
        left join pinpop.provider_place_snapshots snapshot on snapshot.id=place.current_snapshot_id and snapshot.provider_place_fk=place.id
        join lateral (select source.* from pinpop.user_place_card_sources link
              join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
              where link.card_id=card.id and link.user_id=card.user_id
                and (card.place_origin='USER_CONFIRMED' or :include_map_saved or source.platform='INSTAGRAM')
              order by (source.id=card.representative_source_id) desc,link.linked_at desc,source.id desc limit 1) representative on true
        where card.user_id=:owner_id and card.storage_state='ACTIVE' and ((card.place_origin='USER_CONFIRMED' and :include_user_confirmed) or (card.place_origin='KAKAO' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))))
            and (card.place_origin='USER_CONFIRMED' or snapshot.id is not null)
        """;
    private static final String INCLUSIVE_CARDS = """
        select card.id as card_id, card.user_id, card.provider_place_fk,
            coalesce(place.current_snapshot_id, card.id) as provider_snapshot_id,
            card.place_origin, card.user_confirmed_address, card.selected_source_information_source_id,
            card.storage_state, card.representative_source_id, card.last_saved_at, card.is_favorite, card.revision,
            coalesce(snapshot.place_name, card.user_confirmed_name) as place_name,
            snapshot.road_address_name, snapshot.address_name, snapshot.category_name,
            snapshot.category_group_code, snapshot.category_group_name,
            case when card.place_origin='KAKAO' then representative.preview_url else null end as preview_url,
            %s as library_category, %s as search_matches
        """.formatted(CATEGORY_SQL, SEARCH_SQL
            .replace("snapshot.place_name", "coalesce(snapshot.place_name, card.user_confirmed_name)")
            .replace("snapshot.address_name", "coalesce(snapshot.address_name, card.user_confirmed_address)"))
        + INCLUSIVE_CARD_SCOPE;
    private static final String INCLUSIVE_STATES = """
        select candidate.*, coalesce(visits.visit_count,0) as visit_count, visits.last_visited_at, scheduled.planned_for_date,
            case when scheduled.planned_for_date >= :week_start and scheduled.planned_for_date < :week_end then 'THIS_WEEK'
                when coalesce(visits.visit_count,0)>0 then 'VISITED' else 'PENDING' end as execution_status
        from active_cards candidate
        left join lateral (select count(*) visit_count,max(visited_at) last_visited_at from pinpop.user_place_visit_records v
            where v.user_id=candidate.user_id and v.card_id=candidate.card_id) visits on true
        left join lateral (select planned_for_date from pinpop.user_place_visit_plans p where p.user_id=candidate.user_id
            and p.card_id=candidate.card_id and p.status='SCHEDULED') scheduled on true
        where search_matches and (:category='ALL' or candidate.library_category=:category) and (not :favorite_only or candidate.is_favorite)
        """;
    private static final String INCLUSIVE_COUNT = """
        with anchor as (select case when :continuation then cast(:continuation_week_start as date)
            else ((transaction_timestamp() at time zone 'Asia/Seoul')::date
                -(extract(isodow from transaction_timestamp() at time zone 'Asia/Seoul')::integer-1)) end as week_start),
        active_cards as (%s), states as (%s), anchor_name as (
            select coalesce(s.place_name,c.user_confirmed_name) as display_name
            from pinpop.user_place_cards c left join pinpop.provider_place_snapshots s on s.id=:after_snapshot_id and s.provider_place_fk=c.provider_place_fk
            where :needs_name_anchor and c.user_id=:owner_id and c.id=:after_card_id
                and (s.id is not null or c.place_origin='USER_CONFIRMED' and c.id=:after_snapshot_id)
        )
        select anchor.week_start,(select count(*) from active_cards) active_total,count(states.card_id) total,
            count(states.card_id) filter(where execution_status='PENDING') pending,
            count(states.card_id) filter(where execution_status='THIS_WEEK') this_week,
            count(states.card_id) filter(where execution_status='VISITED') visited,
            (not :needs_name_anchor or exists(select 1 from anchor_name)) anchor_ready,
            (select pinpop.saved_place_library_normalize_v1(display_name) from anchor_name) anchor_normalized_name,
            (select display_name from anchor_name) anchor_display_name
        from anchor left join states on true group by anchor.week_start
        """.formatted(INCLUSIVE_CARDS, INCLUSIVE_STATES.replace(":week_start", "(select week_start from anchor)").replace(":week_end", "(select week_start+7 from anchor)"));

    private static String inclusiveItems(String predicate, String order) {
        return "with active_cards as (" + INCLUSIVE_CARDS + "), projected as (" + INCLUSIVE_STATES + "), page as ("
            + "select * from projected where (:execution='ALL' or execution_status=:execution) and (" + predicate + ") order by " + order + " limit :maximum_rows) "
            + "select page.*, selected_info.* from page " + com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.lateral("page") + " order by " + order;
    }

    private java.util.function.BiConsumer<UUID,UUID> receiptCleanup=(owner,card)->{};
    public JdbcSavedPlaceLibraryRepository withSharedReceiptCleanup(java.util.function.BiConsumer<UUID,UUID> cleanup){receiptCleanup=cleanup;return this;}
	public JdbcSavedPlaceLibraryRepository(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

    @Override public boolean hasNaver(UUID owner,boolean includeMapSaved){return new JdbcNeutralLibrarySql(jdbc).hasNaver(owner,includeMapSaved);}
    @Override public com.pinpop.savedplacecard.application.port.out.neutral.NeutralLibraryRepository.Scope neutralCount(Query query,Week week,CursorPosition after){return new JdbcNeutralLibrarySql(jdbc).count(query,week,after);}
    @Override public java.util.List<com.pinpop.savedplacecard.application.port.out.neutral.NeutralLibraryRepository.Row> neutralList(Query query,Week week,CursorPosition after,AnchorName anchor,int maximum){return new JdbcNeutralLibrarySql(jdbc).list(query,week,after,anchor,maximum);}

	@Override
	public CountSnapshot count(Query query, Week continuationWeek, CursorPosition after) {
		boolean needsNameAnchor = after != null && query.sort() == Sort.NAME;
		JdbcClient.StatementSpec statement = queryParameters(this.jdbc.sql(query.includeUserConfirmed() ? INCLUSIVE_COUNT : COUNT_SQL), query)
				.param("continuation", continuationWeek != null)
				.param("continuation_week_start", continuationWeek == null
						? LocalDate.of(1970, 1, 5) : continuationWeek.start())
				.param("needs_name_anchor", needsNameAnchor)
				.param("after_snapshot_id", after == null
						? UUID.fromString("00000000-0000-0000-0000-000000000000")
						: after.providerSnapshotId());
        if (query.includeUserConfirmed()) statement.param("after_card_id", after == null ? new UUID(0,0) : after.cardId());
		return statement.query((rows, number) -> {
			if (!rows.getBoolean("anchor_ready")) {
				throw new IllegalStateException("cursor anchor snapshot is unavailable");
			}
			LocalDate start = rows.getObject("week_start", LocalDate.class);
			AnchorName anchor = needsNameAnchor
					? new AnchorName(rows.getString("anchor_normalized_name"),
							rows.getString("anchor_display_name")) : null;
			return new CountSnapshot(new Week(start, start.plusDays(7)),
					rows.getLong("active_total"), new Counts(rows.getLong("total"),
							rows.getLong("pending"), rows.getLong("this_week"),
							rows.getLong("visited")), anchor);
		}).single();
	}

	@Override
	public List<Item> list(
			Query query, Week week, CursorPosition after, AnchorName anchor, int maximumRows) {
		String predicate = query.sort() == Sort.NAME ? NAME_PREDICATE : RECENT_PREDICATE;
		String order = query.sort() == Sort.NAME ? NAME_ORDER : RECENT_ORDER;
		String sql = ITEM_SQL_TEMPLATE.formatted(CATEGORY_SQL, SEARCH_SQL, predicate, order, order);
        if (query.includeUserConfirmed()) sql = inclusiveItems(predicate, order);
		JdbcClient.StatementSpec statement = queryParameters(this.jdbc.sql(sql), query)
				.param("execution", query.execution().name())
				.param("week_start", week.start()).param("week_end", week.endExclusive())
				.param("has_after", after != null)
				.param("after_at", timestamp(after == null
						? Instant.parse("9999-12-31T23:59:59.999999Z") : after.lastSavedAt()))
				.param("after_id", after == null
						? UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff") : after.cardId())
				.param("after_normalized_name", anchor == null ? "" : anchor.normalized())
				.param("after_display_name", anchor == null ? "" : anchor.display())
				.param("maximum_rows", maximumRows);
		return statement.query((rows, number) -> item(rows, query.includeUserConfirmed())).list();
	}

	@Override
	public KeywordSet keywords(UUID ownerId, UUID cardId) {
		return keywordProjection(ownerId, cardId);
	}

    @Override public KeywordSet keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed) {
        return keywords(ownerId, cardId, includeUserConfirmed, false);
    }
    @Override public KeywordSet keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed, boolean includeMapSaved) {
        if (!includeUserConfirmed) return keywordProjection(ownerId, cardId, includeMapSaved);
        String sql = "with card as (select c.*,c.id as card_id from pinpop.user_place_cards c where c.user_id=:owner_id and c.id=:card_id and c.storage_state='ACTIVE' and ((c.place_origin='USER_CONFIRMED' and :include_user_confirmed) or (c.place_origin='KAKAO' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources l join pinpop.user_sources s on s.id=l.source_id and s.user_id=l.user_id where l.card_id=c.id and l.user_id=c.user_id and s.platform='INSTAGRAM'))))) "
            + "select card.card_id,card.selected_source_information_source_id,selected_info.* from card "
            + com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.lateral("card");
        return jdbc.sql(sql).param("include_user_confirmed", includeUserConfirmed).param("include_map_saved", includeMapSaved).param("owner_id",ownerId).param("card_id",cardId).query((row, number) -> new KeywordSet(cardId,
            com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.keywords(row))).optional().orElseThrow(SavedPlaceLibraryRepository.NotFound::new);
    }

	@Override
	public FavoriteState favoriteState(UUID ownerId, UUID cardId) {
		return this.jdbc.sql(FAVORITE_STATE_SQL)
				.param("owner_id", ownerId).param("card_id", cardId)
				.query((rows, rowNumber) -> new FavoriteState(
						rows.getObject("card_id", UUID.class), rows.getBoolean("is_favorite"),
						rows.getLong("revision")))
				.optional().orElseThrow(SavedPlaceLibraryRepository.NotFound::new);
	}

	@Override
	public MutationResult favorite(MutationCommand command) {
		return mutate(command, Action.SET_FAVORITE);
	}

	@Override
	public MutationResult remove(MutationCommand command) {
		return mutate(command, Action.REMOVE_CARD);
	}

	private static JdbcClient.StatementSpec queryParameters(
			JdbcClient.StatementSpec statement, Query query) {
		return statement.param("include_map_saved", query.includeMapSaved()).param("include_user_confirmed", query.includeUserConfirmed()).param("owner_id", query.ownerId())
				.param("has_query", query.normalizedQuery() != null)
				.param("query_like", query.escapedQuery() == null ? "" : query.escapedQuery())
				.param("category", query.category().name())
				.param("favorite_only", query.favoriteOnly());
	}

	private Item item(ResultSet rows, boolean inclusive) throws SQLException {
		UUID providerPlaceId = rows.getObject("provider_place_fk", UUID.class);
		List<String> keywords = inclusive ? com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.keywords(rows)
                : SavedPlaceLibraryKeywordSelector.select(providerPlaceId, enrichment(rows), v5(rows.getString("contexts_json")));
        boolean personal = inclusive && "USER_CONFIRMED".equals(rows.getString("place_origin"));
        String privateAddress = personal ? rows.getString("user_confirmed_address") : null;
		SavedPlaceLibraryCategoryPolicy.LibraryCategory category =
				SavedPlaceLibraryCategoryPolicy.resolve(
						rows.getString("category_name"), rows.getString("category_group_code"));
		// SQL already computed the frozen status; retain its projection without recomputing week.
		Execution status = Execution.valueOf(rows.getString("execution_status"));
		String road = rows.getString("road_address_name");
		String lot = rows.getString("address_name");
		String categoryName = rows.getString("category_name");
		String groupCode = rows.getString("category_group_code");
		String groupName = rows.getString("category_group_name");
		String displayLabel = SavedPlaceLibraryCategoryPolicy.displayLabel(
				categoryName, groupName, category);
		String inheritedLabel = groupName == null ? categoryName : groupName;
		String preview = rows.getString("preview_url");
		return new Item(rows.getObject("user_id", UUID.class),
				rows.getObject("card_id", UUID.class),
				StorageState.valueOf(rows.getString("storage_state")),
				rows.getObject("provider_snapshot_id", UUID.class), rows.getString("place_name"),
				region(SavedPlaceCardRegion.resolve(personal ? privateAddress : road, lot)),
				personal ? new DisplayAddress(privateAddress,null,null,"USER_CONFIRMED") : new DisplayAddress(road == null ? lot : road, road, lot),
				new DisplayCategory(inheritedLabel, categoryName, groupCode, groupName),
				instant(rows, "last_saved_at"), preview == null ? null
						: new ListThumbnail(ThumbnailKind.SOURCE_PREVIEW, preview),
				Category.valueOf(category.name()), displayLabel,
				keywords.stream().limit(3).toList(), status, rows.getLong("visit_count"),
				instant(rows, "last_visited_at"),
				rows.getObject("planned_for_date", LocalDate.class), rows.getBoolean("is_favorite"),
				keywords.size(), keywords.size() > 3, rows.getLong("revision"));
	}

	private KeywordSet keywordProjection(UUID ownerId, UUID cardId) { return keywordProjection(ownerId, cardId, false); }

    private KeywordSet keywordProjection(UUID ownerId, UUID cardId, boolean includeMapSaved) {
		return this.jdbc.sql(KEYWORDS_SQL).param("include_map_saved", includeMapSaved)
				.param("owner_id", ownerId).param("card_id", cardId)
				.query((rows, rowNumber) -> {
					UUID placeId = rows.getObject("provider_place_fk", UUID.class);
					return new KeywordSet(rows.getObject("card_id", UUID.class),
							placeId == null ? List.of() : SavedPlaceLibraryKeywordSelector.select(placeId,
									enrichment(rows), v5(rows.getString("contexts_json"))));
				}).optional().orElseThrow(SavedPlaceLibraryRepository.NotFound::new);
	}

	private MutationResult mutate(MutationCommand command, Action action) {
		Objects.requireNonNull(command, "command");
		if (action == Action.SET_FAVORITE && command.favorite() == null
				|| action == Action.REMOVE_CARD && command.favorite() != null) {
			throw new IllegalArgumentException("library mutation shape is invalid");
		}
		byte[] keyDigest = SavedPlaceLibraryDigests.idempotencyKey(command.idempotencyKey());
		byte[] requestDigest = SavedPlaceLibraryDigests.command(action, command.ownerId(),
				command.cardId(), command.expectedRevision(), command.favorite());

		if (!lockOwner(command.ownerId())) {
			return new MutationResult.Failure(FailureReason.NOT_FOUND);
		}
		MutationResult replay = replay(command.ownerId(), keyDigest, requestDigest);
		if (replay != null) return replay;

		Optional<LockedCard> card = lockCard(command.ownerId(), command.cardId());
		if (card.isEmpty()) return new MutationResult.Failure(FailureReason.NOT_FOUND);
		replay = replay(command.ownerId(), keyDigest, requestDigest);
		if (replay != null) return replay;
		LockedCard current = card.orElseThrow();
		if (!"ACTIVE".equals(current.storageState())) {
			return new MutationResult.Failure(FailureReason.NOT_FOUND);
		}
		if (current.revision() != command.expectedRevision()) {
			return new MutationResult.Failure(FailureReason.REVISION_CONFLICT);
		}

		LockedPlan plan = action == Action.REMOVE_CARD
				? lockScheduledPlan(command.ownerId(), command.cardId()).orElse(null) : null;
		boolean changesFavorite = action == Action.SET_FAVORITE
				&& current.favorite() != command.favorite();
		if (((changesFavorite || action == Action.REMOVE_CARD)
				&& current.revision() == SavedPlaceLibraryModels.JS_SAFE_MAX)
				|| (plan != null && plan.revision() == SavedPlaceLibraryModels.JS_SAFE_MAX)) {
			return new MutationResult.Failure(FailureReason.LIMIT_EXHAUSTED);
		}
		Instant transactionTime = transactionTime();
		Instant effectiveTime = latest(transactionTime, current.updatedAt(),
				plan == null ? null : plan.updatedAt());
		UUID requestId = UUID.randomUUID();
		if (!claim(requestId, command, action, keyDigest, requestDigest, transactionTime)) {
			MutationResult winner = replay(command.ownerId(), keyDigest, requestDigest);
			if (winner == null) throw new IllegalStateException("library mutation winner is absent");
			return winner;
		}

		long revision = current.revision();
		if (changesFavorite) {
			revision++;
			int updated = this.jdbc.sql("""
					update pinpop.user_place_cards
					set is_favorite = :favorite, updated_at = :updated_at,
					    revision = :next_revision
					where id = :card_id and user_id = :owner_id
					  and storage_state = 'ACTIVE' and revision = :expected_revision
					""").param("favorite", command.favorite())
					.param("updated_at", timestamp(effectiveTime)).param("next_revision", revision)
					.param("card_id", command.cardId()).param("owner_id", command.ownerId())
					.param("expected_revision", current.revision()).update();
			if (updated != 1) throw new IllegalStateException("favorite update lost its card lock");
		}
		else if (action == Action.REMOVE_CARD) {
			revision++;
			int updated = this.jdbc.sql("""
					update pinpop.user_place_cards
					set storage_state = 'REMOVED', is_favorite = false,
					    removed_at = :removed_at, updated_at = :updated_at,
					    revision = :next_revision
					where id = :card_id and user_id = :owner_id
					  and storage_state = 'ACTIVE' and revision = :expected_revision
					""").param("removed_at", timestamp(effectiveTime))
					.param("updated_at", timestamp(effectiveTime)).param("next_revision", revision)
					.param("card_id", command.cardId()).param("owner_id", command.ownerId())
					.param("expected_revision", current.revision()).update();
			if (updated != 1) throw new IllegalStateException("remove update lost its card lock");
            receiptCleanup.accept(command.ownerId(),command.cardId());
			if (plan != null) {
				int cancelled = this.jdbc.sql("""
						update pinpop.user_place_visit_plans
						set status = 'CANCELLED', revision = :next_revision,
						    updated_at = :updated_at
						where id = :plan_id and user_id = :owner_id and card_id = :card_id
						  and status = 'SCHEDULED' and revision = :expected_revision
						""").param("next_revision", plan.revision() + 1)
						.param("updated_at", timestamp(effectiveTime)).param("plan_id", plan.id())
						.param("owner_id", command.ownerId()).param("card_id", command.cardId())
						.param("expected_revision", plan.revision()).update();
				if (cancelled != 1) throw new IllegalStateException("plan cancellation lost its lock");
			}
		}

		insertResult(requestId, command, action, revision, transactionTime);
		return action == Action.SET_FAVORITE
				? new MutationResult.Favorite(command.cardId(), command.favorite(), revision)
				: new MutationResult.Removed(command.cardId(), revision);
	}

	private boolean lockOwner(UUID ownerId) {
		return this.jdbc.sql("select id from pinpop.auth_users where id = :owner_id for key share")
				.param("owner_id", ownerId).query(UUID.class).optional().isPresent();
	}

	private Optional<LockedCard> lockCard(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select storage_state, is_favorite, revision, updated_at
				from pinpop.user_place_cards
				where id = :card_id and user_id = :owner_id
				for update
				""").param("card_id", cardId).param("owner_id", ownerId)
				.query((rows, number) -> new LockedCard(rows.getString("storage_state"),
						rows.getBoolean("is_favorite"), rows.getLong("revision"),
						instant(rows, "updated_at"))).optional();
	}

	private Optional<LockedPlan> lockScheduledPlan(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select id, revision, updated_at
				from pinpop.user_place_visit_plans
				where user_id = :owner_id and card_id = :card_id and status = 'SCHEDULED'
				for update
				""").param("owner_id", ownerId).param("card_id", cardId)
				.query((rows, number) -> new LockedPlan(rows.getObject("id", UUID.class),
						rows.getLong("revision"), instant(rows, "updated_at"))).optional();
	}

	private MutationResult replay(UUID ownerId, byte[] keyDigest, byte[] requestDigest) {
		return this.jdbc.sql(FIND_MUTATION_SQL).param("owner_id", ownerId)
				.param("key_digest", keyDigest).query((rows, number) -> {
					if (!Arrays.equals(keyDigest, rows.getBytes("idempotency_key_digest"))) {
						throw new IllegalStateException("stored idempotency digest is inconsistent");
					}
					if (!Arrays.equals(requestDigest, rows.getBytes("request_digest"))) {
						return new MutationResult.Failure(FailureReason.IDEMPOTENCY_CONFLICT);
					}
					if (rows.getString("response_schema_version") == null) {
						throw new IllegalStateException("stored library mutation has no result");
					}
					Action storedAction = Action.valueOf(rows.getString("action"));
					long storedRevision = rows.getLong("resulting_revision");
					if (storedAction == Action.SET_FAVORITE) {
						if (!"pinpop-saved-place-library-favorite.v1".equals(
								rows.getString("response_schema_version"))
								|| rows.getObject("favorite_response_value") == null
								|| rows.getObject("removal_response_storage_state") != null) {
							throw new IllegalStateException("stored favorite result is invalid");
						}
						return new MutationResult.Favorite(rows.getObject("card_id", UUID.class),
								rows.getBoolean("favorite_response_value"), storedRevision);
					}
					if (!"pinpop-saved-place-library-removal.v1".equals(
							rows.getString("response_schema_version"))
							|| rows.getObject("favorite_response_value") != null
							|| !"REMOVED".equals(rows.getString("removal_response_storage_state"))) {
						throw new IllegalStateException("stored removal result is invalid");
					}
					return new MutationResult.Removed(rows.getObject("card_id", UUID.class),
							storedRevision);
				}).optional().orElse(null);
	}

	private boolean claim(UUID requestId, MutationCommand command, Action action,
			byte[] keyDigest, byte[] requestDigest, Instant createdAt) {
		return this.jdbc.sql("""
				insert into pinpop.saved_place_library_mutation_requests (
				  id, user_id, card_id, action, idempotency_key_digest, request_digest,
				  expected_revision, requested_favorite, created_at
				) values (
				  :id, :owner_id, :card_id, :action, :key_digest, :request_digest,
				  :expected_revision, :requested_favorite, :created_at
				)
				on conflict (user_id, idempotency_key_digest) do nothing
				""").param("id", requestId).param("owner_id", command.ownerId())
				.param("card_id", command.cardId()).param("action", action.name())
				.param("key_digest", keyDigest).param("request_digest", requestDigest)
				.param("expected_revision", command.expectedRevision())
				.param("requested_favorite", command.favorite(), Types.BOOLEAN)
				.param("created_at", timestamp(createdAt)).update() == 1;
	}

	private void insertResult(UUID requestId, MutationCommand command, Action action,
			long revision, Instant recordedAt) {
		String schema = action == Action.SET_FAVORITE
				? "pinpop-saved-place-library-favorite.v1"
				: "pinpop-saved-place-library-removal.v1";
		int inserted = this.jdbc.sql("""
				insert into pinpop.saved_place_library_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  favorite_response_value, removal_response_storage_state,
				  resulting_revision, recorded_at
				) values (
				  :request_id, :owner_id, :card_id, :action, :schema_version,
				  :favorite, :storage_state, :revision, :recorded_at
				)
				""").param("request_id", requestId).param("owner_id", command.ownerId())
				.param("card_id", command.cardId()).param("action", action.name())
				.param("schema_version", schema)
				.param("favorite", action == Action.SET_FAVORITE ? command.favorite() : null,
						Types.BOOLEAN)
				.param("storage_state", action == Action.REMOVE_CARD ? "REMOVED" : null,
						Types.VARCHAR)
				.param("revision", revision).param("recorded_at", timestamp(recordedAt)).update();
		if (inserted != 1) throw new IllegalStateException("library result insertion failed");
	}

	private Instant transactionTime() {
		return this.jdbc.sql("select transaction_timestamp()")
				.query((rows, number) -> instant(rows, 1)).single();
	}

	private static Instant latest(Instant first, Instant second, Instant third) {
		Instant result = first.isAfter(second) ? first : second;
		return third != null && third.isAfter(result) ? third : result;
	}

	private static Region region(SavedPlaceCardRegion value) {
		if (value.status() == SavedPlaceCardRegion.Status.AVAILABLE) {
			return new Region(RegionStatus.AVAILABLE, RegionCode.valueOf(value.code().name()),
					value.label(), null);
		}
		return new Region(RegionStatus.NOT_AVAILABLE, null, null,
				RegionReason.valueOf(value.reason().name()));
	}

	private static List<V5SourceContext> v5(String value) {
		try {
			JsonNode root = JSON.readTree(value == null ? "[]" : value);
			List<V5SourceContext> result = new ArrayList<>();
			for (JsonNode context : root) {
				List<V5Keyword> keywords = new ArrayList<>();
				for (JsonNode keyword : context.get("keywords")) {
					keywords.add(new V5Keyword(keyword.get("ordinal").asInt(),
							keyword.get("value").asText()));
				}
				result.add(new V5SourceContext(UUID.fromString(context.get("sourceId").asText()),
						OffsetDateTime.parse(context.get("linkedAt").asText()).toInstant(),
						context.get("representative").asBoolean(), keywords));
			}
			return List.copyOf(result);
		}
		catch (RuntimeException failure) {
			throw new IllegalStateException("stored V5 projection is invalid", failure);
		}
	}

	private static EnrichmentGraph enrichment(ResultSet rows) throws SQLException {
		UUID jobId = rows.getObject("enrichment_job_id", UUID.class);
		UUID snapshotId = rows.getObject("enrichment_snapshot_id", UUID.class);
		if (jobId == null) return snapshotId == null ? EnrichmentGraph.absent()
				: new EnrichmentGraph(null, List.of(snapshot(rows)));
		EnrichmentJob job = new EnrichmentJob(jobId,
				rows.getObject("enrichment_job_place_id", UUID.class),
				rows.getInt("enrichment_job_version"),
				JobStatus.valueOf(rows.getString("enrichment_job_status")));
		return new EnrichmentGraph(job,
				snapshotId == null ? List.of() : List.of(snapshot(rows)));
	}

	private static EnrichmentSnapshot snapshot(ResultSet rows) throws SQLException {
		try {
			List<FactKeyword> keywords = new ArrayList<>();
			JsonNode root = JSON.readTree(rows.getString("keywords_json") == null
					? "[]" : rows.getString("keywords_json"));
			for (JsonNode keyword : root) {
				keywords.add(new FactKeyword(keyword.get("itemOrdinal").asInt(),
						keyword.get("arrayOrdinal").asInt(), keyword.get("value").asText()));
			}
			return new EnrichmentSnapshot(rows.getObject("enrichment_snapshot_id", UUID.class),
					rows.getObject("enrichment_snapshot_job_id", UUID.class),
					rows.getObject("enrichment_snapshot_place_id", UUID.class),
					rows.getInt("enrichment_snapshot_version"),
					SnapshotStatus.valueOf(rows.getString("enrichment_snapshot_status")), keywords);
		}
		catch (RuntimeException failure) {
			throw new IllegalStateException("stored V6 projection is invalid", failure);
		}
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private record LockedCard(
			String storageState, boolean favorite, long revision, Instant updatedAt) { }

	private record LockedPlan(UUID id, long revision, Instant updatedAt) { }

}
