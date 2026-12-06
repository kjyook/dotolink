package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.StorageState;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Owner/card/provider-place-first PostgreSQL adapter using exactly count then limit+1 reads. */
public final class JdbcSavedPlaceLibraryQueryAdapter
		implements SavedPlaceLibraryQueryRepository {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private static final String CATEGORY_SQL = """
			case
			  when exists (
			    select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) segment
			    where segment collate "C" = '팝업스토어' collate "C") then 'POPUP'
			  when exists (
			    select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) segment
			    where segment collate "C" in (
			      '전시관' collate "C", '미술관' collate "C", '박물관' collate "C",
			      '갤러리' collate "C")) then 'EXHIBITION'
			  when snapshot.category_group_code collate "C" = 'CE7' collate "C"
			    or exists (
			      select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) segment
			      where segment collate "C" in (
			        '카페' collate "C", '디저트카페' collate "C", '테마카페' collate "C"))
			    then 'CAFE'
			  when snapshot.category_group_code collate "C" = 'FD6' collate "C"
			    or exists (
			      select 1 from unnest(string_to_array(snapshot.category_name, ' > ')) segment
			      where segment collate "C" in (
			        '음식점' collate "C", '한식' collate "C", '일식' collate "C",
			        '중식' collate "C", '양식' collate "C", '분식' collate "C",
			        '뷔페' collate "C", '패스트푸드' collate "C", '치킨' collate "C",
			        '피자' collate "C", '술집' collate "C", '주점' collate "C",
			        '호프' collate "C", '요리주점' collate "C", '이자카야' collate "C",
			        '와인바' collate "C", '칵테일바' collate "C", '포장마차' collate "C"))
			    then 'FOOD'
			  else 'OTHER'
			end
			""";

	private static final String SEARCH_SQL = """
			(
			  not :has_query
			  or pinpop.saved_place_library_normalize_v1(snapshot.place_name) collate "C"
			       like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\'
			  or exists (
			    select 1
			    from pinpop.user_place_card_sources search_link
			    join pinpop.source_context_search_terms source_term
			      on source_term.source_context_snapshot_id = search_link.source_context_snapshot_id
			     and ((source_term.scope = 'SOURCE' and source_term.place_context_id is null)
			       or (source_term.scope = 'PLACE'
			         and source_term.place_context_id = search_link.source_place_context_id))
			    where search_link.card_id = card.id
			      and search_link.user_id = card.user_id
			      and source_term.normalized_term collate "C"
			          like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\')
			  or exists (
			    select 1
			    from pinpop.place_enrichment_jobs search_job
			    join pinpop.place_enrichment_snapshots search_enrichment
			      on search_enrichment.job_id = search_job.id
			     and search_enrichment.provider_place_fk = search_job.provider_place_fk
			     and search_enrichment.enrichment_version = search_job.enrichment_version
			     and search_enrichment.status = search_job.status
			    join pinpop.place_enrichment_summary_search_terms enrichment_term
			      on enrichment_term.snapshot_id = search_enrichment.id
			    where search_job.provider_place_fk = card.provider_place_fk
			      and search_job.enrichment_version = (select max(candidate.enrichment_version) from pinpop.place_enrichment_jobs candidate where candidate.provider_place_fk = card.provider_place_fk and candidate.status in ('READY', 'PARTIAL'))
			      and search_job.status in ('READY', 'PARTIAL')
			      and enrichment_term.normalized_term collate "C"
			          like ('%' || cast(:query_like as text) || '%') collate "C" escape '\\')
			)
			""";

	private static final String COUNT_SQL = """
			with anchor as (
			  select case when :continuation
			    then cast(:continuation_week_start as date)
			    else ((transaction_timestamp() at time zone 'Asia/Seoul')::date
			      - (extract(isodow from transaction_timestamp()
			          at time zone 'Asia/Seoul')::integer - 1))
			  end as week_start
			), card_candidates as (
			  select card.id as card_id, card.user_id,
			         %s as library_category
			  from pinpop.user_place_cards card
			  join pinpop.provider_places place on place.id = card.provider_place_fk
			  join pinpop.provider_place_snapshots snapshot
			    on snapshot.provider_place_fk = place.id
			   and snapshot.id = place.current_snapshot_id
			  where card.user_id = :owner_id and card.storage_state = 'ACTIVE' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
			    and %s
			), filtered_cards as (
			  select candidate.*
			  from card_candidates candidate
			  where :category = 'ALL' or candidate.library_category = :category
			), states as (
			  select candidate.card_id,
			    case when scheduled.planned_for_date >= anchor.week_start
			              and scheduled.planned_for_date < anchor.week_start + 7 then 'THIS_WEEK'
			         when coalesce(visits.visit_count, 0) > 0 then 'VISITED'
			         else 'PENDING' end as execution_status
			  from filtered_cards candidate cross join anchor
			  left join lateral (
			    select count(*) as visit_count
			    from pinpop.user_place_visit_records visit
			    where visit.user_id = candidate.user_id and visit.card_id = candidate.card_id
			  ) visits on true
			  left join lateral (
			    select plan.planned_for_date
			    from pinpop.user_place_visit_plans plan
			    where plan.user_id = candidate.user_id and plan.card_id = candidate.card_id
			      and plan.status = 'SCHEDULED'
			  ) scheduled on true
			)
			select anchor.week_start,
			       count(states.card_id) as total,
			       count(states.card_id) filter (where execution_status = 'PENDING') as pending,
			       count(states.card_id) filter (where execution_status = 'THIS_WEEK') as this_week,
			       count(states.card_id) filter (where execution_status = 'VISITED') as visited
			from anchor left join states on true
			group by anchor.week_start
			""".formatted(CATEGORY_SQL, SEARCH_SQL);

	private static final String ITEM_SQL = """
			with card_candidates as (
			  select card.id as card_id, card.user_id, card.provider_place_fk,
			         card.storage_state, card.representative_source_id, card.last_saved_at,
			         snapshot.place_name, snapshot.road_address_name, snapshot.address_name,
			         snapshot.category_name, snapshot.category_group_code,
			         snapshot.category_group_name, representative.preview_url,
			         %s as library_category
			  from pinpop.user_place_cards card
			  join pinpop.provider_places place on place.id = card.provider_place_fk
			  join pinpop.provider_place_snapshots snapshot
			    on snapshot.provider_place_fk = place.id
			   and snapshot.id = place.current_snapshot_id
			  join lateral (select source.* from pinpop.user_place_card_sources link
              join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
              where link.card_id=card.id and link.user_id=card.user_id
                and (:include_map_saved or source.platform='INSTAGRAM')
              order by (source.id=card.representative_source_id) desc,link.linked_at desc,source.id desc limit 1) representative on true
			   and representative.user_id = card.user_id
			  where card.user_id = :owner_id and card.storage_state = 'ACTIVE' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
			    and %s
			), projected as (
			  select candidate.*,
			         coalesce(visits.visit_count, 0) as visit_count,
			         visits.last_visited_at, scheduled.planned_for_date,
			         case when scheduled.planned_for_date >= :week_start
			                   and scheduled.planned_for_date < :week_end then 'THIS_WEEK'
			              when coalesce(visits.visit_count, 0) > 0 then 'VISITED'
			              else 'PENDING' end as execution_status
			  from card_candidates candidate
			  left join lateral (
			    select count(*) as visit_count, max(visit.visited_at) as last_visited_at
			    from pinpop.user_place_visit_records visit
			    where visit.user_id = candidate.user_id and visit.card_id = candidate.card_id
			  ) visits on true
			  left join lateral (
			    select plan.planned_for_date
			    from pinpop.user_place_visit_plans plan
			    where plan.user_id = candidate.user_id and plan.card_id = candidate.card_id
			      and plan.status = 'SCHEDULED'
			  ) scheduled on true
			  where (:category = 'ALL' or candidate.library_category = :category)
			), page as (
			  select * from projected
			  where (:execution = 'ALL' or execution_status = :execution)
			    and (not :has_after
			      or (last_saved_at, card_id) < (:after_at, :after_id))
			  order by last_saved_at desc, card_id desc
			  limit :maximum_rows
			)
			select page.*,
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
			from page
			left join lateral (
			  select coalesce(jsonb_agg(jsonb_build_object(
			    'sourceId', link.source_id::text,
			    'linkedAt', link.linked_at,
			    'representative', link.source_id = page.representative_source_id,
			    'keywords', coalesce(keywords.values, '[]'::jsonb))
			    order by link.linked_at desc, link.source_id desc), '[]'::jsonb)::text
			    as contexts_json
			  from pinpop.user_place_card_sources link
			  join pinpop.source_place_contexts context
			    on context.source_context_snapshot_id = link.source_context_snapshot_id
			   and context.place_context_id = link.source_place_context_id
			  left join lateral (
			    select jsonb_agg(jsonb_build_object(
			      'ordinal', keyword.ordinality, 'value', keyword.value ->> 'text')
			      order by keyword.ordinality) as values
			    from jsonb_array_elements(context.place_context -> 'keywords')
			      with ordinality as keyword(value, ordinality)
			  ) keywords on true
			  where link.card_id = page.card_id and link.user_id = page.user_id
			) v5 on true
			left join lateral (select candidate.* from pinpop.place_enrichment_jobs candidate
			  where candidate.provider_place_fk = page.provider_place_fk
			  order by (candidate.status in ('READY', 'PARTIAL')) desc,
			    candidate.enrichment_version desc limit 1) enrichment_job on true
			left join pinpop.place_enrichment_snapshots enrichment_snapshot
			  on enrichment_snapshot.job_id = enrichment_job.id
			left join lateral (
			  select coalesce(jsonb_agg(jsonb_build_object(
			    'itemOrdinal', summary.item_ordinal,
			    'arrayOrdinal', keyword.ordinality,
			    'value', keyword.value)
			    order by summary.item_ordinal, keyword.ordinality), '[]'::jsonb)::text
			    as keywords_json
			  from pinpop.place_enrichment_summary_items summary
			  cross join lateral unnest(summary.keyword_values)
			    with ordinality as keyword(value, ordinality)
			  where summary.snapshot_id = enrichment_snapshot.id
			) facts on true
			order by page.last_saved_at desc, page.card_id desc
			""".formatted(CATEGORY_SQL, SEARCH_SQL);

	private final JdbcClient jdbc;

	public JdbcSavedPlaceLibraryQueryAdapter(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public CountSnapshot count(CountRequest request) {
		Objects.requireNonNull(request, "request");
        if (request.criteria().includeUserConfirmed()) {
            var original = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc).count(
                inclusiveQuery(request.criteria(), ExecutionFilter.ALL, 20), request.continuationWeekStart() == null ? null :
                new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week(request.continuationWeekStart(),request.continuationWeekStart().plusDays(7)), null);
            var counts = original.counts();
            return new CountSnapshot(WeekWindow.fromStart(original.week().start()),new Counts(counts.total(),counts.pending(),counts.thisWeek(),counts.visited()));
        }
		LocalDate continuation = request.continuationWeekStart();
		JdbcClient.StatementSpec statement = parameters(
				this.jdbc.sql(COUNT_SQL), request.criteria())
				.param("continuation", continuation != null)
				.param("continuation_week_start",
						continuation == null ? LocalDate.of(1970, 1, 5) : continuation);
		return statement.query((rows, rowNumber) -> {
			LocalDate start = rows.getObject("week_start", LocalDate.class);
			return new CountSnapshot(WeekWindow.fromStart(start), new Counts(
					rows.getLong("total"), rows.getLong("pending"),
					rows.getLong("this_week"), rows.getLong("visited")));
		}).single();
	}

	@Override
	public List<ItemRecord> list(ItemRequest request) {
		Objects.requireNonNull(request, "request");
        if (request.criteria().includeUserConfirmed()) {
            var week = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week(request.week().weekStart(),request.week().weekEndExclusive());
            var after = request.after() == null ? null : new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition(request.after().lastSavedAt(),request.after().cardId(),new UUID(0,0));
            return new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc)
                .list(inclusiveQuery(request.criteria(),request.execution(),request.maximumRows()-1),week,after,null,request.maximumRows()).stream().map(item -> {
                    boolean personal = item.address().kind().equals("USER_CONFIRMED");
                    return new ItemRecord(item.ownerId(),item.cardId(),null,StorageState.ACTIVE,item.displayName(),
                        SavedPlaceCardRegion.resolve(item.address().displayLabel(),item.address().lot()),item.address().road(),item.address().lot(),
                        item.category().name(),item.category().groupCode(),item.category().groupName(),item.lastSavedAt(),item.thumbnail()==null ? null : item.thumbnail().url(),
                        List.of(),EnrichmentGraph.absent(),item.visitCount(),item.lastVisitedAt(),item.nextPlannedForDate(),
                        personal ? item.address().displayLabel() : null,item.displayKeywords());
                }).toList();
        }
		JdbcClient.StatementSpec statement = parameters(
				this.jdbc.sql(ITEM_SQL), request.criteria())
				.param("execution", request.execution().name())
				.param("week_start", request.week().weekStart())
				.param("week_end", request.week().weekEndExclusive())
				.param("has_after", request.after() != null)
				.param("after_at", timestamp(request.after() == null
						? Instant.parse("9999-12-31T23:59:59.999999Z")
						: request.after().lastSavedAt()))
				.param("after_id", request.after() == null
						? UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
						: request.after().cardId())
				.param("maximum_rows", request.maximumRows());
		return statement.query(this::item).list();
	}

    private static com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query inclusiveQuery(SearchCriteria criteria, ExecutionFilter execution, int limit) {
        var search = criteria.search().query();
        return new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(criteria.search().ownerId(),
            search==null ? null : search.normalized(),search==null ? null : search.escapedLikeLiteral(),
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category.valueOf(criteria.category().name()),false,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution.valueOf(execution.name()),
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT,limit,null,criteria.includeUserConfirmed(),criteria.includeMapSaved());
    }
	private static JdbcClient.StatementSpec parameters(
			JdbcClient.StatementSpec statement, SearchCriteria criteria) {
		boolean query = criteria.search().query() != null;
		return statement.param("include_map_saved", criteria.includeMapSaved()).param("owner_id", criteria.search().ownerId())
				.param("has_query", query)
				.param("query_like", query
						? criteria.search().query().escapedLikeLiteral() : "")
				.param("category", criteria.category().name());
	}

	private ItemRecord item(ResultSet rows, int rowNumber) throws SQLException {
		UUID providerPlaceId = rows.getObject("provider_place_fk", UUID.class);
		return new ItemRecord(
				rows.getObject("user_id", UUID.class), rows.getObject("card_id", UUID.class),
				providerPlaceId, StorageState.valueOf(rows.getString("storage_state")),
				rows.getString("place_name"), SavedPlaceCardRegion.resolve(
						rows.getString("road_address_name"), rows.getString("address_name")),
				rows.getString("road_address_name"), rows.getString("address_name"),
				rows.getString("category_name"), rows.getString("category_group_code"),
				rows.getString("category_group_name"), instant(rows, "last_saved_at"),
				rows.getString("preview_url"), v5(rows.getString("contexts_json")),
				enrichment(rows, providerPlaceId), rows.getLong("visit_count"),
				instant(rows, "last_visited_at"),
				rows.getObject("planned_for_date", LocalDate.class));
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
				result.add(new V5SourceContext(
						UUID.fromString(context.get("sourceId").asText()),
						OffsetDateTime.parse(context.get("linkedAt").asText()).toInstant(),
						context.get("representative").asBoolean(), keywords));
			}
			return List.copyOf(result);
		}
		catch (RuntimeException failure) {
			throw new IllegalStateException("stored V5 projection is invalid", failure);
		}
	}

	private static EnrichmentGraph enrichment(ResultSet rows, UUID providerPlaceId)
			throws SQLException {
		UUID jobId = rows.getObject("enrichment_job_id", UUID.class);
		UUID snapshotId = rows.getObject("enrichment_snapshot_id", UUID.class);
		if (jobId == null) {
			return snapshotId == null ? EnrichmentGraph.absent()
					: new EnrichmentGraph(null, List.of(snapshot(rows, providerPlaceId)));
		}
		EnrichmentJob job = new EnrichmentJob(jobId,
				rows.getObject("enrichment_job_place_id", UUID.class),
				rows.getInt("enrichment_job_version"),
				JobStatus.valueOf(rows.getString("enrichment_job_status")));
		return new EnrichmentGraph(job, snapshotId == null
				? List.of() : List.of(snapshot(rows, providerPlaceId)));
	}

	private static EnrichmentSnapshot snapshot(ResultSet rows, UUID providerPlaceId)
			throws SQLException {
		List<FactKeyword> keywords = new ArrayList<>();
		try {
			JsonNode root = JSON.readTree(rows.getString("keywords_json") == null
					? "[]" : rows.getString("keywords_json"));
			for (JsonNode keyword : root) {
				keywords.add(new FactKeyword(keyword.get("itemOrdinal").asInt(),
						keyword.get("arrayOrdinal").asInt(), keyword.get("value").asText()));
			}
		}
		catch (RuntimeException failure) {
			throw new IllegalStateException("stored V6 projection is invalid", failure);
		}
		return new EnrichmentSnapshot(
				rows.getObject("enrichment_snapshot_id", UUID.class),
				rows.getObject("enrichment_snapshot_job_id", UUID.class),
				rows.getObject("enrichment_snapshot_place_id", UUID.class),
				rows.getInt("enrichment_snapshot_version"),
				SnapshotStatus.valueOf(rows.getString("enrichment_snapshot_status")), keywords);
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}
}
