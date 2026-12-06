package com.pinpop.savedplacecard.infrastructure.query.mappreviewv2;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryFailure.Kind;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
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

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** One owner-first SELECT over the exact V3/V5/V6 map-preview graph. */
public final class JdbcSavedPlaceMapPreviewQueryAdapter
		implements SavedPlaceMapPreviewQueryRepository {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private static final String LIST_SQL = """
			with page as (
			  select card.id as card_id, card.user_id, card.provider_place_fk,
			         card.storage_state, card.representative_source_id, card.last_saved_at
			  from pinpop.user_place_cards card
			  where card.user_id = :owner_id and card.storage_state = 'ACTIVE' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))
              and card.provider_place_fk is not null
			    and (not :has_after
			      or (card.last_saved_at, card.id) < (:after_at, :after_id))
			  order by card.last_saved_at desc, card.id desc
			  limit :maximum_rows
			)
			select page.*,
			       place.id is not null and place.provider = 'KAKAO'
			         and snapshot.id is not null
			         and place.current_snapshot_id = snapshot.id
			         and snapshot.provider_place_fk = page.provider_place_fk
			         as current_snapshot_valid,
			       snapshot.place_name, snapshot.longitude, snapshot.latitude,
			       snapshot.category_name, snapshot.category_group_code,
			       snapshot.category_group_name,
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
			left join pinpop.provider_places place
			  on place.id = page.provider_place_fk
			left join pinpop.provider_place_snapshots snapshot
			  on snapshot.id = place.current_snapshot_id
			 and snapshot.provider_place_fk = page.provider_place_fk
			left join lateral (
			  select coalesce(jsonb_agg(jsonb_build_object(
			    'sourceId', link.source_id::text,
			    'linkedAt', link.linked_at,
			    'representative', link.source_id = page.representative_source_id,
			    'keywords', coalesce(keywords.values, '[]'::jsonb))
			    order by link.linked_at desc, link.source_id desc), '[]'::jsonb)::text
			    as contexts_json
			  from pinpop.user_place_card_sources link
			  join pinpop.user_sources source
			    on source.id = link.source_id and source.user_id = page.user_id
			  join pinpop.source_context_snapshots context_snapshot
			    on context_snapshot.id = link.source_context_snapshot_id
			  join pinpop.source_place_contexts context
			    on context.source_context_snapshot_id = context_snapshot.id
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
			""";

	private final JdbcClient jdbc;

    private static final String INCLUSIVE_SQL = """
        with page as (
            select card.*,card.id as card_id from pinpop.user_place_cards card
            where card.user_id=:owner_id and card.storage_state='ACTIVE' and ((card.place_origin='USER_CONFIRMED' and :include_user_confirmed) or (card.place_origin='KAKAO' and (:include_map_saved or exists(select 1 from pinpop.user_place_card_sources eligibility_link join pinpop.user_sources eligibility_source on eligibility_source.id=eligibility_link.source_id and eligibility_source.user_id=eligibility_link.user_id where eligibility_link.card_id=card.id and eligibility_link.user_id=card.user_id and eligibility_source.platform='INSTAGRAM'))))
                and (not :has_after or (card.last_saved_at,card.id)<(:after_at,:after_id))
            order by card.last_saved_at desc,card.id desc limit :maximum_rows
        )
        select page.*, (page.place_origin='USER_CONFIRMED' or place.provider='KAKAO' and snapshot.id is not null) as current_snapshot_valid,
            coalesce(snapshot.place_name,page.user_confirmed_name) as place_name,
            coalesce(snapshot.longitude,cast(page.user_confirmed_longitude as numeric)) as longitude,
            coalesce(snapshot.latitude,cast(page.user_confirmed_latitude as numeric)) as latitude,
            snapshot.category_name,snapshot.category_group_code,snapshot.category_group_name,selected_info.*
        from page left join pinpop.provider_places place on place.id=page.provider_place_fk
        left join pinpop.provider_place_snapshots snapshot on snapshot.id=place.current_snapshot_id and snapshot.provider_place_fk=place.id
        """ + com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.lateral("page")
        + " order by page.last_saved_at desc,page.card_id desc";

	private static final String ADDRESS_SQL = LIST_SQL.replace(
            "snapshot.place_name, snapshot.longitude, snapshot.latitude,",
            "snapshot.place_name, snapshot.longitude, snapshot.latitude, snapshot.road_address_name, snapshot.address_name,");
    private static final String INCLUSIVE_ADDRESS_SQL = INCLUSIVE_SQL.replace(
            "snapshot.category_name,snapshot.category_group_code,snapshot.category_group_name,selected_info.*",
            "snapshot.category_name,snapshot.category_group_code,snapshot.category_group_name,snapshot.road_address_name,snapshot.address_name,selected_info.*");

	public JdbcSavedPlaceMapPreviewQueryAdapter(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public List<ItemRecord> list(ListRequest request) {
		Objects.requireNonNull(request, "request");
		try {
			return this.jdbc.sql(request.includeAddress()
                    ? (request.includeUserConfirmed() ? INCLUSIVE_ADDRESS_SQL : ADDRESS_SQL)
                    : (request.includeUserConfirmed() ? INCLUSIVE_SQL : LIST_SQL))
					.param("include_map_saved", request.includeMapSaved()).param("include_user_confirmed", request.includeUserConfirmed()).param("owner_id", request.ownerId())
					.param("has_after", request.after() != null)
					.param("after_at", timestamp(request.after() == null
							? Instant.parse("9999-12-31T23:59:59.999999Z")
							: request.after().lastSavedAt()))
					.param("after_id", request.after() == null
							? UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
							: request.after().cardId())
					.param("maximum_rows", request.maximumRows())
					.query((row, number) -> item(row, request.includeUserConfirmed(), request.includeAddress())).list();
		}
		catch (DataAccessException failure) {
			Kind kind = failure instanceof DataAccessResourceFailureException
					|| failure instanceof TransientDataAccessException
					|| failure instanceof RecoverableDataAccessException
							? Kind.TEMPORARILY_UNAVAILABLE : Kind.INVARIANT;
			throw new SavedPlaceMapPreviewQueryFailure(kind, failure);
		}
	}

	private ItemRecord item(ResultSet rows, boolean inclusive, boolean includeAddress) throws SQLException {
		UUID providerPlaceId = rows.getObject("provider_place_fk", UUID.class);
		return new ItemRecord(
				rows.getObject("user_id", UUID.class),
				rows.getObject("card_id", UUID.class),
				providerPlaceId,
				rows.getString("storage_state"),
				instant(rows, "last_saved_at"),
				rows.getBoolean("current_snapshot_valid"),
				rows.getString("place_name"),
				decimal(rows, "longitude"),
				decimal(rows, "latitude"),
				rows.getString("category_name"),
				rows.getString("category_group_code"),
				rows.getString("category_group_name"),
				inclusive ? List.of() : v5(rows.getString("contexts_json")),
				inclusive ? EnrichmentGraph.absent() : enrichment(rows, providerPlaceId),
                inclusive ? com.pinpop.savedplacecard.infrastructure.query.SelectedSourceInformationSql.keywords(rows) : null,
                includeAddress ? rows.getString("road_address_name") : null,
                includeAddress ? rows.getString("address_name") : null,
                includeAddress && inclusive ? rows.getString("user_confirmed_address") : null);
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
			throw new IllegalStateException("stored V5 map projection is invalid", failure);
		}
	}

	private static EnrichmentGraph enrichment(ResultSet rows, UUID providerPlaceId)
			throws SQLException {
		UUID jobId = rows.getObject("enrichment_job_id", UUID.class);
		UUID snapshotId = rows.getObject("enrichment_snapshot_id", UUID.class);
		if (jobId == null) {
			return snapshotId == null ? EnrichmentGraph.absent()
					: new EnrichmentGraph(null, List.of(snapshot(rows)));
		}
		EnrichmentJob job = new EnrichmentJob(jobId,
				rows.getObject("enrichment_job_place_id", UUID.class),
				rows.getInt("enrichment_job_version"),
				JobStatus.valueOf(rows.getString("enrichment_job_status")));
		return new EnrichmentGraph(job, snapshotId == null
				? List.of() : List.of(snapshot(rows)));
	}

	private static EnrichmentSnapshot snapshot(ResultSet rows) throws SQLException {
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
			throw new IllegalStateException("stored V6 map projection is invalid", failure);
		}
		return new EnrichmentSnapshot(
				rows.getObject("enrichment_snapshot_id", UUID.class),
				rows.getObject("enrichment_snapshot_job_id", UUID.class),
				rows.getObject("enrichment_snapshot_place_id", UUID.class),
				rows.getInt("enrichment_snapshot_version"),
				SnapshotStatus.valueOf(rows.getString("enrichment_snapshot_status")), keywords);
	}

	private static String decimal(ResultSet rows, String column) throws SQLException {
		BigDecimal value = rows.getBigDecimal(column);
		if (value == null) {
			return null;
		}
		BigDecimal exact = value.setScale(15, RoundingMode.UNNECESSARY);
		if (exact.signum() == 0) {
			exact = BigDecimal.ZERO.setScale(15);
		}
		return exact.toPlainString();
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}
}
