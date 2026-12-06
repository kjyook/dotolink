package com.pinpop.savedplacecard.infrastructure.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;
import com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.BusinessHoursRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.CaptionHoursRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.CitationRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.DetailV2Record;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.EnrichmentRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.FactRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.MentionedItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.SharedPlaceClaimRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.SourceContextRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.SummaryItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.SourceRecord;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Four-statement maximum adapter: inherited v1 (two), V5 contexts (one), V6 graph (one). */
public final class JdbcSavedPlaceCardDetailV2QueryAdapter
		implements SavedPlaceCardDetailV2QueryRepository {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private final JdbcClient jdbc;
	private final SavedPlaceCardQueryRepository inherited;

	public JdbcSavedPlaceCardDetailV2QueryAdapter(
			JdbcClient jdbc, SavedPlaceCardQueryRepository inherited) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.inherited = Objects.requireNonNull(inherited, "inherited");
	}

	@Override
	public Optional<DetailV2Record> findDetailV2(UUID ownerId, UUID cardId) { return findDetailV2(ownerId, cardId, false); }
    @Override public Optional<DetailV2Record> findDetailV2(UUID ownerId, UUID cardId, boolean includeMapSaved) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
		try {
			Optional<DetailRecord> base = this.inherited.findDetail(ownerId, cardId, 21, includeMapSaved);
			if (base.isEmpty()) {
				return Optional.empty();
			}
			DetailRecord inheritedDetail = base.orElseThrow();
			List<ContextRow> contextRows = contexts(
					ownerId, cardId, inheritedDetail.representativeSourceId(), includeMapSaved);
			List<SourceContextRecord> contexts = new ArrayList<>();
			List<SharedPlaceClaimRecord> claims = new ArrayList<>();
			for (ContextRow row : contextRows) {
				contexts.add(context(row));
				claims.addAll(claims(row));
			}
			validateContextOrder(inheritedDetail.sources(), contexts);
			EnrichmentHolder enrichment = enrichment(ownerId, cardId).orElseThrow();
			return Optional.of(new DetailV2Record(
					inheritedDetail, contexts, claims, enrichment.value(), enrichment.mapFirst()));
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
		catch (RuntimeException failure) {
			throw new SavedPlaceCardQueryFailure(
					SavedPlaceCardQueryFailure.Kind.INVARIANT, failure);
		}
	}

	private List<ContextRow> contexts(UUID ownerId, UUID cardId, UUID representativeId, boolean includeMapSaved) {
		return this.jdbc.sql("""
				with visible as (
				  select link.source_id, link.source_context_snapshot_id,
				         link.source_place_context_id, link.linked_at
				  from pinpop.user_place_card_sources link
				  join pinpop.user_sources source
				    on source.id = link.source_id and source.user_id = link.user_id
				  where link.card_id = :card_id and link.user_id = :owner_id
                  and (source.platform='INSTAGRAM' or (:include_map_saved and source.platform in ('KAKAO_MAP','PINPOP_MAP')))
				  order by case when link.source_id = :representative_id then 0 else 1 end,
				           link.linked_at desc, link.source_id desc
				  limit 20
				)
				select visible.source_id, visible.source_place_context_id,
				       context.place_context::text as place_context,
				       snapshot.shared_place_claims::text as shared_place_claims
				from visible
				join pinpop.source_place_contexts context
				  on context.source_context_snapshot_id = visible.source_context_snapshot_id
				 and context.place_context_id = visible.source_place_context_id
				join pinpop.source_context_snapshots snapshot
				  on snapshot.id = context.source_context_snapshot_id
				where visible.source_context_snapshot_id is not null
				order by case when visible.source_id = :representative_id then 0 else 1 end,
				         visible.linked_at desc, visible.source_id desc
				""")
				.param("card_id", cardId)
				.param("owner_id", ownerId)
				.param("representative_id", representativeId).param("include_map_saved", includeMapSaved)
				.query((diagnosticRow, diagnosticRowNumber) -> this.contextRow(diagnosticRow, diagnosticRowNumber))
				.list();
	}

	private Optional<EnrichmentHolder> enrichment(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select place.provider_place_id, job.id as job_id, job.status as job_status,
				       job.enrichment_version, coalesce(to_jsonb(snapshot)->'map_first_metadata', '{}'::jsonb)::text as metadata_json,
				       job.terminal_reason as job_terminal_reason,
				       snapshot.id as snapshot_id, snapshot.status as snapshot_status,
				       snapshot.general_facts_status, snapshot.business_hours_status,
				       snapshot.researched_at, snapshot.partial_reason,
				       not exists (
				         select 1 from pinpop.place_enrichment_facts ordinal_fact
				         where ordinal_fact.snapshot_id = snapshot.id
				         group by ordinal_fact.fact_type
				         having min(ordinal_fact.fact_ordinal) <> 0
				            or max(ordinal_fact.fact_ordinal) <> count(*) - 1
				       ) and not exists (
				         select 1 from pinpop.place_enrichment_citations ordinal_citation
				         where ordinal_citation.snapshot_id = snapshot.id
				         having count(*) > 0 and (
				           min(ordinal_citation.citation_ordinal) <> 0
				           or max(ordinal_citation.citation_ordinal) <> count(*) - 1)
				       ) and not exists (
				         select 1 from pinpop.place_enrichment_fact_sources ordinal_source
				         where ordinal_source.snapshot_id = snapshot.id
				         group by ordinal_source.fact_id
				         having min(ordinal_source.citation_ordinal) <> 0
				            or max(ordinal_source.citation_ordinal) <> count(*) - 1
				       ) and not exists (
				         select 1 from pinpop.place_enrichment_summary_items ordinal_summary
				         where ordinal_summary.snapshot_id = snapshot.id
				         having count(*) > 0 and (
				           min(ordinal_summary.item_ordinal) <> 0
				           or max(ordinal_summary.item_ordinal) <> count(*) - 1)
				       ) and not exists (
				         select 1 from pinpop.place_enrichment_summary_item_facts ordinal_link
				         where ordinal_link.snapshot_id = snapshot.id
				         group by ordinal_link.summary_item_id
				         having min(ordinal_link.fact_ordinal) <> 0
				            or max(ordinal_link.fact_ordinal) <> count(*) - 1
				       ) and not exists (
				         select 1 from pinpop.place_enrichment_summary_item_citations ordinal_link
				         where ordinal_link.snapshot_id = snapshot.id
				         group by ordinal_link.summary_item_id
				         having min(ordinal_link.citation_ordinal) <> 0
				            or max(ordinal_link.citation_ordinal) <> count(*) - 1
				       ) as graph_ordinals_valid,
				       coalesce((select jsonb_agg(jsonb_build_object(
				         'id', fact.id, 'type', fact.fact_type, 'value', fact.fact_value,
				         'citationIds', coalesce((select jsonb_agg(source.citation_id
				           order by source.citation_ordinal)
				           from pinpop.place_enrichment_fact_sources source
				           where source.snapshot_id = fact.snapshot_id
				             and source.fact_id = fact.id), '[]'::jsonb))
				         order by case fact.fact_type
				           when 'SIGNATURE_FEATURE' then 0 when 'REPRESENTATIVE_MENU' then 1
				           when 'PARKING' then 2 when 'PRICE_RANGE' then 3 else 4 end,
				           fact.fact_ordinal)
				         from pinpop.place_enrichment_facts fact
				         where fact.snapshot_id = snapshot.id), '[]'::jsonb)::text as facts_json,
				       coalesce((select jsonb_agg(jsonb_build_object(
				         'id', citation.id, 'sourceKind', citation.source_kind,
				         'retrievalMethod', citation.retrieval_method,
				         'sourceUrl', citation.source_url, 'sourceTitle', citation.source_title,
				         'publishedAt', citation.published_at, 'observedAt', citation.observed_at)
				         order by citation.citation_ordinal)
				         from pinpop.place_enrichment_citations citation
				         where citation.snapshot_id = snapshot.id), '[]'::jsonb)::text
				         as citations_json,
				       coalesce((select jsonb_agg(jsonb_build_object(
				         'topic', item.topic, 'text', item.summary_text,
				         'factIds', coalesce((select jsonb_agg(link.fact_id order by link.fact_ordinal)
				           from pinpop.place_enrichment_summary_item_facts link
				           where link.snapshot_id = item.snapshot_id
				             and link.summary_item_id = item.id), '[]'::jsonb),
				         'citationIds', coalesce((select jsonb_agg(link.citation_id
				           order by link.citation_ordinal)
				           from pinpop.place_enrichment_summary_item_citations link
				           where link.snapshot_id = item.snapshot_id
				             and link.summary_item_id = item.id), '[]'::jsonb),
				         'keywordValues', to_jsonb(item.keyword_values)) order by item.item_ordinal)
				         from pinpop.place_enrichment_summary_items item
				         where item.snapshot_id = snapshot.id), '[]'::jsonb)::text
				         as summary_items_json
				from pinpop.user_place_cards card
				join pinpop.provider_places place on place.id = card.provider_place_fk
				left join lateral (select candidate.* from pinpop.place_enrichment_jobs candidate
				  where candidate.provider_place_fk = place.id
				  order by (candidate.status in ('READY', 'PARTIAL')) desc,
				    candidate.enrichment_version desc limit 1) job on true
				left join pinpop.place_enrichment_snapshots snapshot on snapshot.job_id = job.id
				where card.id = :card_id and card.user_id = :owner_id
				  and card.storage_state = 'ACTIVE'
				""")
				.param("card_id", cardId)
				.param("owner_id", ownerId)
				.query((diagnosticRow, diagnosticRowNumber) -> this.enrichmentRecord(diagnosticRow, diagnosticRowNumber))
				.optional();
	}

	private ContextRow contextRow(ResultSet rows, int rowNumber) throws SQLException {
		return new ContextRow(rows.getObject("source_id", UUID.class),
				rows.getString("source_place_context_id"), rows.getString("place_context"),
				rows.getString("shared_place_claims"));
	}

	private EnrichmentHolder enrichmentRecord(ResultSet rows, int rowNumber) throws SQLException {
		UUID jobId = rows.getObject("job_id", UUID.class);
		com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext.job(jobId);
		if (jobId == null) {
			if (rows.getObject("snapshot_id", UUID.class) != null) {
				fail("snapshot exists without a job");
			}
			return new EnrichmentHolder(null);
		}
		String jobStatus = rows.getString("job_status");
		UUID snapshotId = rows.getObject("snapshot_id", UUID.class);
		if (List.of("PENDING", "PROCESSING", "RETRY_WAIT").contains(jobStatus)) {
			if (snapshotId != null) {
				fail("active job has a snapshot");
			}
			return new EnrichmentHolder(emptyEnrichment("PREPARING", "NOT_READY"));
		}
		if ("FAILED".equals(jobStatus)) {
			if (snapshotId != null) {
				fail("failed job has a snapshot");
			}
			return new EnrichmentHolder(emptyEnrichment("FAILED", "FAILED"));
		}
		if (!("READY".equals(jobStatus) || "PARTIAL".equals(jobStatus))
				|| snapshotId == null || !jobStatus.equals(rows.getString("snapshot_status"))) {
			fail("terminal job/snapshot state is inconsistent");
		}
		if (!rows.getBoolean("graph_ordinals_valid")) {
			fail("persisted graph ordinals are not contiguous");
		}
		Instant researchedAt = instant(rows, "researched_at");
		if (rows.getInt("enrichment_version") == 2) {
			MapFirstEnrichmentRecord mapFirst = StoredMapFirstEnrichmentReader.read(jobStatus, researchedAt,
					read(rows.getString("facts_json")), read(rows.getString("citations_json")), read(rows.getString("metadata_json")));
			return new EnrichmentHolder(legacyMapFirst(mapFirst), mapFirst);
		}
		String generalStatus = rows.getString("general_facts_status");
		String hoursStatus = rows.getString("business_hours_status");
		if ("READY".equals(jobStatus)
				&& (List.of("FAILED", "CONFLICTED").contains(generalStatus)
						|| List.of("FAILED", "CONFLICTED").contains(hoursStatus))) {
			fail("ready snapshot has a failed or conflicted stage");
		}
		List<FactRecord> allFacts = facts(rows.getString("facts_json"));
		List<FactRecord> publicFacts = allFacts.stream()
				.filter(fact -> !"BUSINESS_HOURS".equals(fact.type())).toList();
		if ("AVAILABLE".equals(generalStatus) && publicFacts.isEmpty()
				|| List.of("NOT_FOUND", "FAILED").contains(generalStatus)
						&& !publicFacts.isEmpty()) {
			fail("general stage does not match persisted fact count");
		}
		List<CitationRecord> allCitations = citations(rows.getString("citations_json"));
		validatePersistedCitationGraph(researchedAt, allFacts, allCitations);
		List<SummaryItemRecord> summaries = summaries(rows.getString("summary_items_json"));
		LinkedHashSet<String> keywords = new LinkedHashSet<>();
		summaries.forEach(item -> keywords.addAll(item.keywordValues()));
		BusinessHoursRecord hours = hours(hoursStatus,
				rows.getString("provider_place_id"), researchedAt, allFacts, allCitations);
		validateTerminalAggregate(jobStatus, rows.getString("job_terminal_reason"),
				rows.getString("partial_reason"), generalStatus, hoursStatus,
				publicFacts, summaries);
		LinkedHashSet<UUID> publicCitationIds = new LinkedHashSet<>();
		publicFacts.forEach(fact -> publicCitationIds.addAll(fact.citationIds()));
		publicCitationIds.addAll(hours.citationIds());
		List<CitationRecord> publicCitations = allCitations.stream()
				.filter(citation -> publicCitationIds.contains(citation.id())).toList();
		return new EnrichmentHolder(new EnrichmentRecord(jobStatus, researchedAt, publicFacts,
				publicCitations, summaries, List.copyOf(keywords), hours));
	}

	private static EnrichmentRecord legacyMapFirst(MapFirstEnrichmentRecord value) {
		com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext.report(
				com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Boundary.LEGACY_PROJECTION,
				com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Outcome.STARTED,
				com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Reason.LEGACY);
		// Free-text prices/hours/conditional parking and untyped model keywords have no
		// lossless v2 shape. In particular never invent predicates, seven days or availability.
		List<CitationRecord> representable = value.citations().stream()
				.filter(c -> c.sourceKind().equals("GENERAL_WEB_PAGE") && c.retrievalMethod().equals("TAVILY_SEARCH") && c.publishedAt() == null)
				.map(c -> new CitationRecord(c.id(), c.sourceKind(), c.retrievalMethod(), c.sourceUrl(), c.sourceTitle(), null, c.observedAt())).toList();
		Set<UUID> ids = representable.stream().map(diagnosticInput -> diagnosticInput.id()).collect(java.util.stream.Collectors.toSet());
		List<FactRecord> menus = value.facts().stream().filter(f -> f.field().equals("MENU") && ids.containsAll(f.citationIds())
				&& f.value().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 128 && f.value().equals(f.value().strip())
				&& f.value().codePoints().noneMatch(diagnosticInput -> Character.isISOControl(diagnosticInput)))
				.map(f -> new FactRecord(f.id(), "REPRESENTATIVE_MENU", JSON.createObjectNode().put("name", f.value()), f.citationIds())).toList();
		Set<UUID> used = menus.stream().flatMap(f -> f.citationIds().stream()).collect(java.util.stream.Collectors.toSet());
		for (var fact : value.facts()) {
			boolean kept = menus.stream().anyMatch(menu -> menu.id().equals(fact.id()));
			com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext.report(
					com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Boundary.FIELD_PROJECT,
					kept ? com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Outcome.PASSED
							: com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Outcome.SKIPPED,
					kept ? com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Reason.NONE
							: com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.Reason.NO_LOSSLESS_PROJECTION,
					com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext.field(fact.field()),
					1, kept ? 1 : 0, fact.value().getBytes(java.nio.charset.StandardCharsets.UTF_8).length, true);
		}
		List<CitationRecord> cites = representable.stream().filter(c -> used.contains(c.id())).toList();
		List<SummaryItemRecord> summaries = menus.stream().map(f -> new SummaryItemRecord("MENU", f.value().get("name").textValue() + "가 대표 메뉴예요.",
				List.of(f.id()), cites.stream().map(diagnosticInput -> diagnosticInput.id()).filter(diagnosticInput -> f.citationIds().contains(diagnosticInput)).toList(), List.of(f.value().get("name").textValue()))).toList();
		return new EnrichmentRecord(value.status(), value.researchedAt(), menus, cites, summaries,
				summaries.stream().flatMap(s -> s.keywordValues().stream()).distinct().toList(), new BusinessHoursRecord("NOT_FOUND", null, null, List.of()));
	}

	private static EnrichmentRecord emptyEnrichment(String status, String hoursStatus) {
		return new EnrichmentRecord(status, null, List.of(), List.of(), List.of(), List.of(),
				new BusinessHoursRecord(hoursStatus, null, null, List.of()));
	}

	private static SourceContextRecord context(ContextRow row) {
		JsonNode root = read(row.placeContextJson());
		String status = text(root, "status");
		JsonNode summaryNode = root.get("summary");
		String summary = summaryNode == null || summaryNode.isNull()
				? null : text(summaryNode, "text");
		List<String> keywords = new ArrayList<>();
		for (JsonNode item : array(root, "keywords")) {
			keywords.add(text(item, "text"));
		}
		List<MentionedItemRecord> mentioned = new ArrayList<>();
		for (JsonNode item : array(root, "mentionedItems")) {
			mentioned.add(new MentionedItemRecord(text(item, "type"), text(item, "text")));
		}
		List<CaptionHoursRecord> hours = new ArrayList<>();
		for (JsonNode item : array(root, "businessHours")) {
			hours.add(new CaptionHoursRecord(text(item, "text")));
		}
		return new SourceContextRecord(row.sourceId(), row.sourceContextId(), status, summary,
				keywords, mentioned, hours);
	}

	private static List<SharedPlaceClaimRecord> claims(ContextRow row) {
		List<SharedPlaceClaimRecord> result = new ArrayList<>();
		for (JsonNode claim : requireArray(read(row.sharedClaimsJson()), "shared claims")) {
			result.add(new SharedPlaceClaimRecord(row.sourceId(),
					text(claim, "attributeType"), text(claim, "text")));
		}
		return List.copyOf(result);
	}

	private static List<FactRecord> facts(String json) {
		List<FactRecord> result = new ArrayList<>();
		for (JsonNode fact : requireArray(read(json), "facts")) {
			result.add(new FactRecord(uuid(fact, "id"), text(fact, "type"),
					Objects.requireNonNull(fact.get("value"), "fact value"),
					uuids(fact, "citationIds")));
		}
		return List.copyOf(result);
	}

	private static List<CitationRecord> citations(String json) {
		List<CitationRecord> result = new ArrayList<>();
		for (JsonNode citation : requireArray(read(json), "citations")) {
			result.add(new CitationRecord(uuid(citation, "id"), text(citation, "sourceKind"),
					text(citation, "retrievalMethod"), text(citation, "sourceUrl"),
					nullableText(citation.get("sourceTitle")),
					nullableInstant(citation.get("publishedAt")),
					requiredInstant(citation.get("observedAt"))));
		}
		return List.copyOf(result);
	}

	private static List<SummaryItemRecord> summaries(String json) {
		List<SummaryItemRecord> result = new ArrayList<>();
		for (JsonNode item : requireArray(read(json), "summary items")) {
			String topic = switch (text(item, "topic") ){
				case "SIGNATURE_FEATURE" -> "SIGNATURE";
				case "REPRESENTATIVE_MENU" -> "MENU";
				case "PARKING" -> "PARKING";
				case "PRICE_RANGE" -> "PRICE";
			default -> { throw new IllegalArgumentException("invalid persisted summary topic"); }
			};
			List<String> keywords = new ArrayList<>();
			for (JsonNode keyword : array(item, "keywordValues")) {
				if (!keyword.isTextual()) {
					fail("summary keyword must be text");
				}
				keywords.add(keyword.textValue());
			}
			result.add(new SummaryItemRecord(topic, text(item, "text"),
					uuids(item, "factIds"), uuids(item, "citationIds"), keywords));
		}
		return List.copyOf(result);
	}

	private static BusinessHoursRecord hours(String status, String providerPlaceId,
			Instant researchedAt, List<FactRecord> facts, List<CitationRecord> citations) {
		List<FactRecord> hoursFacts = facts.stream()
				.filter(fact -> "BUSINESS_HOURS".equals(fact.type())).toList();
		if (!"AVAILABLE".equals(status)) {
			boolean validConflictSurvivor = "CONFLICTED".equals(status)
					&& hoursFacts.size() <= 1;
			if (!validConflictSurvivor && !hoursFacts.isEmpty()) {
				fail("non-available hours have a persisted fact");
			}
			if (hoursFacts.size() == 1) {
				validateHoursFact(hoursFacts.getFirst(), providerPlaceId, citations);
			}
			return new BusinessHoursRecord(status, null, null, List.of());
		}
		if (hoursFacts.size() != 1) {
			fail("available hours require exactly one fact");
		}
		FactRecord fact = hoursFacts.getFirst();
		validateHoursFact(fact, providerPlaceId, citations);
		return new BusinessHoursRecord(
				"AVAILABLE", fact.value(), researchedAt, fact.citationIds());
	}

	private static void validateHoursFact(
			FactRecord fact, String providerPlaceId, List<CitationRecord> citations) {
		validateStoredHoursHasStatedSchedule(fact.value());
		if (fact.citationIds().size() != 1) {
			fail("hours must come from exactly one source");
		}
		String expected = "https://place.map.kakao.com/" + providerPlaceId;
		CitationRecord origin = citations.stream().filter(value -> fact.citationIds().contains(value.id()))
				.findFirst().orElseThrow(() -> {
					throw new IllegalArgumentException("hours citation is missing");
				});
		for (UUID id : fact.citationIds()) {
			// The cardinality guard above requires exactly one immutable fact citation ID.
			// origin already resolved that same ID in this method; a second identical lookup
			// has no additional policy outcome and could only manufacture unreachable telemetry.
			CitationRecord citation = origin;
			boolean kakao = "KAKAO_MAP_PLACE_PAGE".equals(citation.sourceKind())
					&& "TAVILY_EXTRACT".equals(citation.retrievalMethod()) && expected.equals(citation.sourceUrl());
			boolean web = "GENERAL_WEB_PAGE".equals(citation.sourceKind())
					&& "TAVILY_RESEARCH".equals(citation.retrievalMethod());
			if ((!kakao && !web) || !origin.sourceKind().equals(citation.sourceKind())
					|| !Objects.equals(origin.publishedAt(), citation.publishedAt())) {
				fail("hours citation does not match the source policy");
			}
		}
	}

	private static void validatePersistedCitationGraph(
			Instant researchedAt, List<FactRecord> facts, List<CitationRecord> citations) {
		if (citations.size() > 32) {
			fail("persisted citation count is outside the public bound");
		}
		LinkedHashSet<UUID> citationIds = new LinkedHashSet<>();
		for (CitationRecord citation : citations) {
			if (!citationIds.add(citation.id())) {
				fail("persisted citation IDs are duplicated");
			}
			if (!Objects.equals(researchedAt, citation.observedAt())) {
				fail("persisted citation observedAt differs from researchedAt");
			}
		}
		LinkedHashSet<UUID> referenced = new LinkedHashSet<>();
		for (FactRecord fact : facts) {
			if (fact.citationIds().isEmpty() || fact.citationIds().size() > 3
					|| new LinkedHashSet<>(fact.citationIds()).size() != fact.citationIds().size()
					|| !citationIds.containsAll(fact.citationIds())) {
				fail("persisted fact citation graph is invalid");
			}
			referenced.addAll(fact.citationIds());
		}
		if (!referenced.equals(citationIds)) {
			fail("persisted citation graph contains an orphan");
		}
	}

	private static void validateStoredHoursHasStatedSchedule(JsonNode value) {
		if (value == null || !value.isObject()) {
			fail("persisted business hours must be an object");
		}
		JsonNode days = value.get("days");
		JsonNode exceptions = value.get("exceptions");
		if (days == null || !days.isArray() || days.size() != 7
				|| exceptions == null || !exceptions.isArray()) {
			fail("persisted business hours have invalid cardinality");
		}
		boolean stated = !exceptions.isEmpty();
		Set<String> statuses = Set.of("OPEN", "CLOSED", "OPEN_24_HOURS", "NOT_STATED");
		for (JsonNode day : days) {
			JsonNode status = day == null ? null : day.get("status");
			if (status == null || !status.isTextual()
					|| !statuses.contains(status.textValue())) {
				fail("persisted business hours have an invalid day status");
			}
			stated |= !"NOT_STATED".equals(status.textValue());
		}
		if (!stated) {
			fail("persisted business hours have no stated schedule");
		}
	}

	private static void validateTerminalAggregate(
			String status, String jobReason, String snapshotReason,
			String generalStatus, String hoursStatus,
			List<FactRecord> publicFacts, List<SummaryItemRecord> summaries) {
		if ("READY".equals(status)) {
			if (jobReason != null || snapshotReason != null) {
				fail("ready terminal state has a partial reason");
			}
			{ return; }
		}
		if (!"PARTIAL".equals(status) || jobReason == null
				|| !jobReason.equals(snapshotReason)) {
			fail("partial job and snapshot reasons do not match");
		}
		boolean usable = !publicFacts.isEmpty() || "AVAILABLE".equals(hoursStatus);
		boolean conflicted = "CONFLICTED".equals(generalStatus)
				|| "CONFLICTED".equals(hoursStatus);
		if (!usable && !conflicted) {
			fail("partial snapshot has no usable or conflicted data");
		}
		boolean summaryUnsupported = !publicFacts.isEmpty() && summaries.isEmpty();
		String expectedReason;
		if (summaryUnsupported) {
			expectedReason = "SUMMARY_TEMPLATE_UNSUPPORTED";
		}
		else if ("FAILED".equals(generalStatus) || "FAILED".equals(hoursStatus)) {
			expectedReason = "STAGE_FAILED";
		}
		else if ("CONFLICTED".equals(generalStatus)) {
			expectedReason = "GENERAL_CONFLICT";
		}
		else if ("CONFLICTED".equals(hoursStatus)) {
			expectedReason = "BUSINESS_HOURS_CONFLICT";
		}
		else if (List.of("VALID_SUBSET_ONLY", "CANDIDATE_CAP_DROPPED")
				.contains(jobReason)) {
			expectedReason = jobReason;
		}
		else {
			throw new IllegalArgumentException("partial snapshot has no valid reason");
		}
		if (!expectedReason.equals(jobReason)) {
			fail("partial reason does not match the persisted aggregate");
		}
	}

	private static void validateContextOrder(
			List<SourceRecord> sources, List<SourceContextRecord> contexts) {
		int previous = -1;
		for (SourceContextRecord context : contexts) {
			int index = sources.stream().map(diagnosticInput -> diagnosticInput.sourceId()).toList()
					.indexOf(context.sourceId());
			if (index <= previous) {
				fail("context source is absent or out of source order");
			}
			previous = index;
		}
	}

	private static JsonNode read(String json) {
		try {
			JsonNode root = JSON.readTree(json);
			validateJsonRoot(root);
			return root;
		}
		catch (RuntimeException failure) {
			throw new IllegalArgumentException("stored JSON is invalid");
		}
	}

	/** The original root guard, separate from Jackson acquisition so its defensive null
	 * rejection is tested as a value-validator boundary, not fabricated public parse coverage. */
	private static void validateJsonRoot(JsonNode root) {
		Objects.requireNonNull(root, "JSON root");
	}

	private static JsonNode array(JsonNode object, String name) {
		return requireArray(object.get(name), name);
	}

	private static JsonNode requireArray(JsonNode value, String name) {
		if (value == null || !value.isArray()) {
			fail(name + " must be an array");
		}
		return value;
	}

	private static String text(JsonNode object, String name) {
		JsonNode value = object == null ? null : object.get(name);
		if (value == null || !value.isTextual()) {
			fail(name + " must be text");
		}
		return value.textValue();
	}

	private static String nullableText(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isTextual()) {
			fail("nullable value must be text or null");
		}
		return value.textValue();
	}

	private static UUID uuid(JsonNode object, String name) {
		return UUID.fromString(text(object, name));
	}

	private static List<UUID> uuids(JsonNode object, String name) {
		List<UUID> result = new ArrayList<>();
		for (JsonNode value : array(object, name)) {
			if (!value.isTextual()) {
				fail(name + " must contain UUID strings");
			}
			result.add(UUID.fromString(value.textValue()));
		}
		return List.copyOf(result);
	}

	private static Instant requiredInstant(JsonNode value) {
		Instant result = nullableInstant(value);
		if (result == null) {
			fail("timestamp must not be null");
		}
		return result;
	}

	private static Instant nullableInstant(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isTextual()) {
			fail("timestamp must be text or null");
		}
		return Instant.parse(value.textValue());
	}

	private static Instant instant(ResultSet rows, String name) throws SQLException {
		OffsetDateTime value = rows.getObject(name, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static IllegalArgumentException fail(String message) {
		throw new IllegalArgumentException(message);
	}

	private record ContextRow(
			UUID sourceId, String sourceContextId, String placeContextJson,
			String sharedClaimsJson) {
	}

	private record EnrichmentHolder(EnrichmentRecord value, MapFirstEnrichmentRecord mapFirst) {
		EnrichmentHolder(EnrichmentRecord value) { this(value, null); }
	}
}
