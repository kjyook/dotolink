package com.pinpop.savedplacecard.infrastructure.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Read-only JDBC adapter. The bootstrap-owned transaction port supplies the transaction. */
public final class JdbcSavedPlaceCardQueryAdapter implements SavedPlaceCardQueryRepository {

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

	private static final String LIST_SELECT = """
			select c.id as card_id, s.place_name,
			       region.region_code, region.region_reason,
			       s.road_address_name, s.address_name,
			       s.category_name, s.category_group_code, s.category_group_name,
			       c.last_saved_at, representative.preview_url
			from pinpop.user_place_cards c
			join pinpop.provider_places p
			  on p.id = c.provider_place_fk
			join pinpop.provider_place_snapshots s
			  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
			join lateral (select source.* from pinpop.user_place_card_sources link
                    join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                    where link.card_id=c.id and link.user_id=c.user_id and (source.platform='INSTAGRAM' or (:include_map_saved and source.platform in ('KAKAO_MAP','PINPOP_MAP')))
                    order by (source.id=c.representative_source_id) desc, link.linked_at desc, source.id desc limit 1) representative on true
			cross join lateral (
			  select
			    %s as road_code,
			    %s as lot_code
			) mapped
			cross join lateral (
			  select
			    case
			      when mapped.road_code is not null and mapped.lot_code is not null
			           and mapped.road_code <> mapped.lot_code then null
			      else coalesce(mapped.road_code, mapped.lot_code)
			    end as region_code,
			    case
			      when mapped.road_code is not null and mapped.lot_code is not null
			           and mapped.road_code <> mapped.lot_code
			        then 'ADDRESS_REGION_CONFLICT'
			      when coalesce(mapped.road_code, mapped.lot_code) is null
			        then 'ADDRESS_REGION_UNRECOGNIZED'
			      else null
			    end as region_reason
			) region
			where c.user_id = :owner_id
			  and c.storage_state = 'ACTIVE'
			""".formatted(
					REGION_CODE_SQL.formatted("split_part(s.road_address_name, ' ', 1)"),
					REGION_CODE_SQL.formatted("split_part(s.address_name, ' ', 1)"));

	private final JdbcClient jdbc;

	public JdbcSavedPlaceCardQueryAdapter(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public Optional<DetailRecord> findDetail(
			UUID ownerId, UUID cardId, int maximumSources) { return findDetail(ownerId, cardId, maximumSources, false); }
    @Override public Optional<DetailRecord> findDetail(UUID ownerId, UUID cardId, int maximumSources, boolean includeMapSaved) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
		if (maximumSources != 21) {
			throw new IllegalArgumentException("detail source read must be exactly 21");
		}
		try {
			Optional<DetailHead> head = this.jdbc.sql("""
					select c.id as card_id, c.saved_at, c.last_saved_at, c.updated_at,
					       c.revision as card_revision, representative.id as representative_source_id,
					       s.place_name, s.category_name, s.category_group_code,
					       s.category_group_name, s.phone, s.address_name,
					       s.road_address_name, s.longitude, s.latitude, s.place_url,
					       s.provider_observed_at, s.handoff_snapshot_revision
					from pinpop.user_place_cards c
					join pinpop.provider_places p
					  on p.id = c.provider_place_fk
					join pinpop.provider_place_snapshots s
					  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
					join lateral (select source.* from pinpop.user_place_card_sources link
                    join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                    where link.card_id=c.id and link.user_id=c.user_id and (source.platform='INSTAGRAM' or (:include_map_saved and source.platform in ('KAKAO_MAP','PINPOP_MAP')))
                    order by (source.id=c.representative_source_id) desc, link.linked_at desc, source.id desc limit 1) representative on true
					where c.id = :card_id and c.user_id = :owner_id
					  and c.storage_state = 'ACTIVE'
					""")
					.param("card_id", cardId)
					.param("owner_id", ownerId).param("include_map_saved", includeMapSaved)
					.query(this::detailHead)
					.optional();
			if (head.isEmpty()) {
				return Optional.empty();
			}
			DetailHead value = head.orElseThrow();
			List<SourceRecord> sourceRows = this.jdbc.sql("""
					select source.id as source_id, source.platform,
					       source.resolved_content_type, source.normalized_url,
					       source.preview_url, source.preview_observed_at,
					       source.retention_class, link.linked_at,
					       (link.source_id = :representative_source_id) as representative
					from pinpop.user_place_card_sources link
					join pinpop.user_sources source
					  on source.id = link.source_id and source.user_id = link.user_id
					where link.card_id = :card_id and link.user_id = :owner_id
                    and (source.platform='INSTAGRAM' or (:include_map_saved and source.platform in ('KAKAO_MAP','PINPOP_MAP')))
					order by
					  case when link.source_id = :representative_source_id then 0 else 1 end,
					  link.linked_at desc, link.source_id desc
					limit :maximum_sources
					""")
					.param("representative_source_id", value.representativeSourceId())
					.param("card_id", cardId)
					.param("owner_id", ownerId).param("include_map_saved", includeMapSaved)
					.param("maximum_sources", maximumSources)
					.query(this::source)
					.list();
			if (sourceRows.isEmpty()
					|| !sourceRows.getFirst().sourceId().equals(value.representativeSourceId())) {
				throw new SavedPlaceCardQueryFailure(
						SavedPlaceCardQueryFailure.Kind.INVARIANT);
			}
			boolean truncated = sourceRows.size() == maximumSources;
			List<SourceRecord> visible = truncated
					? sourceRows.subList(0, maximumSources - 1) : sourceRows;
			return Optional.of(value.withSources(visible, truncated));
		}
		catch (SavedPlaceCardQueryFailure failure) {
			throw failure;
		}
		catch (TransientDataAccessException | RecoverableDataAccessException
				| DataAccessResourceFailureException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE, failure);
		}
		catch (DataAccessException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.INVARIANT, failure);
		}
	}

	@Override
	public List<ListRecord> list(ListRequest request) {
		Objects.requireNonNull(request, "request");
		StringBuilder sql = new StringBuilder(LIST_SELECT);
		if (request.categoryGroupCode() != null) {
			sql.append(" and s.category_group_code = :category_group_code\n");
		}
		if (request.regionCode() != null) {
			sql.append(" and region.region_code = :region_code\n");
		}
		if (request.after() != null) {
			sql.append(" and (c.last_saved_at, c.id) < (:after_at, :after_id)\n");
		}
		sql.append(" order by c.last_saved_at desc, c.id desc limit :maximum_rows");
		try {
			JdbcClient.StatementSpec statement = this.jdbc.sql(sql.toString())
					.param("owner_id", request.ownerId()).param("include_map_saved", false);
			if (request.categoryGroupCode() != null) {
				statement = statement.param(
						"category_group_code", request.categoryGroupCode());
			}
			if (request.regionCode() != null) {
				statement = statement.param("region_code", request.regionCode().name());
			}
			if (request.after() != null) {
				statement = statement
						.param("after_at", timestamp(request.after().lastSavedAt()))
						.param("after_id", request.after().cardId());
			}
			return statement.param("maximum_rows", request.maximumRows())
					.query(this::listRecord)
					.list();
		}
		catch (TransientDataAccessException | RecoverableDataAccessException
				| DataAccessResourceFailureException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE, failure);
		}
		catch (DataAccessException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.INVARIANT, failure);
		}
	}

	private DetailHead detailHead(ResultSet rows, int rowNumber) throws SQLException {
		return new DetailHead(
				rows.getObject("card_id", UUID.class), instant(rows, "saved_at"),
				instant(rows, "last_saved_at"), instant(rows, "updated_at"),
				rows.getLong("card_revision"), rows.getString("place_name"),
				rows.getString("category_name"), rows.getString("category_group_code"),
				rows.getString("category_group_name"), rows.getString("phone"),
				rows.getString("address_name"), rows.getString("road_address_name"),
				rows.getBigDecimal("longitude"), rows.getBigDecimal("latitude"),
				rows.getString("place_url"), instant(rows, "provider_observed_at"),
				rows.getInt("handoff_snapshot_revision"),
				rows.getObject("representative_source_id", UUID.class));
	}

	private SourceRecord source(ResultSet rows, int rowNumber) throws SQLException {
		return new SourceRecord(
				rows.getObject("source_id", UUID.class), rows.getString("platform"),
				rows.getString("resolved_content_type"), rows.getString("normalized_url"),
				rows.getString("preview_url"), instant(rows, "preview_observed_at"),
				rows.getString("retention_class"), instant(rows, "linked_at"),
				rows.getBoolean("representative"));
	}

	private ListRecord listRecord(ResultSet rows, int rowNumber) throws SQLException {
		return new ListRecord(
				rows.getObject("card_id", UUID.class), rows.getString("place_name"),
				SavedPlaceCardRegion.fromDatabase(
						rows.getString("region_code"), rows.getString("region_reason")),
				rows.getString("road_address_name"), rows.getString("address_name"),
				rows.getString("category_name"), rows.getString("category_group_code"),
				rows.getString("category_group_name"), instant(rows, "last_saved_at"),
				rows.getString("preview_url"));
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}

	private record DetailHead(
			UUID cardId, Instant savedAt, Instant lastSavedAt, Instant updatedAt,
			long cardRevision, String placeName, String categoryName,
			String categoryGroupCode, String categoryGroupName, String phone,
			String lotAddress, String roadAddress,
			java.math.BigDecimal longitude, java.math.BigDecimal latitude,
			String placeUrl, Instant providerObservedAt, int providerSnapshotRevision,
			UUID representativeSourceId) {

		DetailRecord withSources(List<SourceRecord> sources, boolean truncated) {
			return new DetailRecord(
					this.cardId, this.savedAt, this.lastSavedAt, this.updatedAt,
					this.cardRevision, this.placeName, this.categoryName,
					this.categoryGroupCode, this.categoryGroupName, this.phone,
					this.lotAddress, this.roadAddress, this.longitude, this.latitude,
					this.placeUrl, this.providerObservedAt, this.providerSnapshotRevision,
					this.representativeSourceId, sources, truncated);
		}
	}
}
