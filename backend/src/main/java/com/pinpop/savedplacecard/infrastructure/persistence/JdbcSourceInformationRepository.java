package com.pinpop.savedplacecard.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.PlaceSourceInformation;
import com.pinpop.savedplacecard.application.port.out.SourceInformationRepository;
import com.pinpop.savedplacecard.domain.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Caller owns the read snapshot or save transaction. No provider calls and no writes. */
public final class JdbcSourceInformationRepository implements SourceInformationRepository {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final JdbcClient jdbc;
    public JdbcSourceInformationRepository(JdbcClient jdbc) { this.jdbc = jdbc; }
    public static boolean schemaAvailable(JdbcClient jdbc) {
        return jdbc.sql("""
            select exists (select 1 from pg_catalog.pg_attribute
              where attrelid = to_regclass('pinpop.user_place_cards')
                and attname = 'selected_source_information_source_id' and not attisdropped)
            """).query(Boolean.class).single();
    }
    @Override public List<SourceInformationComparison> compare(SavedPlaceCardBatch batch, boolean lockCards) {
        var result = new ArrayList<SourceInformationComparison>();
        // Preserve the provider lock order for concurrent batch/favorite/remove operations.
        var ordered = batch.selections().stream().filter(selection -> selection.userConfirmed() == null)
                .sorted(java.util.Comparator.comparing(SavedPlaceCardBatch.Selection::provider)
                    .thenComparing(SavedPlaceCardBatch.Selection::providerPlaceId)).toList();
        for (var selection : ordered) {
            var card = jdbc.sql("""
                select card.id, card.revision, card.representative_source_id, card.selected_source_information_source_id
                from pinpop.user_place_cards card join pinpop.provider_places place on place.id = card.provider_place_fk
                where card.user_id = :owner and place.provider = :provider and place.provider_place_id = :place
                """ + (lockCards ? " for update of card" : ""))
                .param("owner", batch.ownerId()).param("provider", selection.provider()).param("place", selection.providerPlaceId())
                .query(JdbcSourceInformationRepository::card).optional().orElse(null);
            var existing = card == null ? null : resolved(batch.ownerId(), card);
            var linked = card == null ? null : linked(batch.ownerId(), card.id(), batch.source().normalizedUrl());
            var incoming = linked == null ? incoming(batch, selection) : linked.information();
            result.add(SourceInformationComparison.compare(selection.ordinal(), card == null ? null : card.id(),
                card == null ? null : card.revision(), linked != null, existing == null ? null : existing.sourceId(),
                existing == null ? null : existing.information(), incoming));
        }
        result.sort(java.util.Comparator.comparingInt(SourceInformationComparison::ordinal));
        return List.copyOf(result);
    }
    @Override public SavedPlaceSourceInformation selected(UUID owner, UUID cardId) {
        var card = jdbc.sql("""
            select id, revision, representative_source_id, selected_source_information_source_id
            from pinpop.user_place_cards where id = :card and user_id = :owner
            """).param("card", cardId).param("owner", owner).query(JdbcSourceInformationRepository::card).optional().orElse(null);
        var selected = card == null ? null : resolved(owner, card);
        return selected == null ? null : selected.information();
    }
    private Resolved resolved(UUID owner, Card card) {
        // The usable filter comes before LIMIT, independent of the detail history's 20-source window.
        var result = jdbc.sql("""
            select source.id, source.normalized_url, context.place_context::text as place_context
            from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id = link.source_id and source.user_id = link.user_id
            left join pinpop.source_place_contexts context on context.source_context_snapshot_id = link.source_context_snapshot_id
                and context.place_context_id = link.source_place_context_id
            where link.user_id = :owner and link.card_id = :card
                and (cast(:selected as uuid) is not null and source.id = :selected
                  or cast(:selected as uuid) is null and context.place_context->>'status' = 'AVAILABLE')
            order by case when source.id = :representative then 0 else 1 end, link.linked_at desc, source.id desc
            limit 1
            """).param("owner", owner).param("card", card.id()).param("selected", card.selected())
            .param("representative", card.representative()).query(JdbcSourceInformationRepository::resolved).optional().orElse(null);
        if (card.selected() != null && (result == null || result.information() == null)) throw invalid();
        return result;
    }
    private Resolved linked(UUID owner, UUID card, String url) {
        return jdbc.sql("""
            select source.id, source.normalized_url, context.place_context::text as place_context
            from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id = link.source_id and source.user_id = link.user_id
            left join pinpop.source_place_contexts context on context.source_context_snapshot_id = link.source_context_snapshot_id
                and context.place_context_id = link.source_place_context_id
            where link.user_id = :owner and link.card_id = :card and source.normalized_url = :url and source.platform = 'INSTAGRAM'
            """).param("owner", owner).param("card", card).param("url", url)
            .query(JdbcSourceInformationRepository::resolved).optional().orElse(null);
    }
    private SavedPlaceSourceInformation incoming(SavedPlaceCardBatch batch, SavedPlaceCardBatch.Selection selection) {
        var ref = selection.sourceOrigin() == null ? batch.sourceContextReference() : selection.sourceContextReference();
        if (ref == null) return null;
        var description = jdbc.sql("""
            select context.place_context::text from pinpop.source_place_contexts context
            join pinpop.source_context_snapshots snapshot on snapshot.id = context.source_context_snapshot_id
            where snapshot.id = :snapshot and context.place_context_id = :place
                and snapshot.source_content_sha256 = :content and snapshot.extraction_contract_sha256 = :contract
                and snapshot.extraction_output_sha256 = :output
            """).param("snapshot", ref.snapshotId()).param("place", selection.placeContextId())
            .param("content", ref.sourceContentSha256()).param("contract", ref.extractionContractSha256())
            .param("output", ref.extractionOutputSha256()).query(String.class).optional().orElseThrow(JdbcSourceInformationRepository::invalid);
        return information(batch.source().normalizedUrl(), description);
    }
    private static Card card(ResultSet row, int ignored) throws SQLException {
        long revision = row.getLong("revision");
        if (revision < 1 || revision > 9_007_199_254_740_991L) throw invalid();
        return new Card(row.getObject("id", UUID.class), revision, row.getObject("representative_source_id", UUID.class),
                row.getObject("selected_source_information_source_id", UUID.class));
    }
    private static Resolved resolved(ResultSet row, int ignored) throws SQLException {
        return new Resolved(row.getObject("id", UUID.class), information(row.getString("normalized_url"), row.getString("place_context")));
    }
    public static SavedPlaceSourceInformation information(String url, String json) {
        if (json == null) return null;
        var value = JSON.readTree(json);
        String status = text(value.get("status"));
        var summaryNode = value.get("summary");
        if (summaryNode == null || !value.path("keywords").isArray() || !value.path("mentionedItems").isArray()) throw invalid();
        String summary = summaryNode.isNull() ? null : text(summaryNode.get("text"));
        var keywords = new ArrayList<String>();
        for (var item : value.get("keywords")) keywords.add(text(item.get("text")));
        var mentioned = new ArrayList<PlaceSourceInformation.MentionedItem>();
        for (var item : value.get("mentionedItems")) mentioned.add(new PlaceSourceInformation.MentionedItem(
                PlaceSourceInformation.ItemType.valueOf(text(item.get("type"))), text(item.get("text"))));
        if (!"AVAILABLE".equals(status)) {
            if (!List.of("NOT_STATED_FOR_PLACE", "AMBIGUOUS_ATTRIBUTION").contains(status)
                    || summary != null || !keywords.isEmpty() || !mentioned.isEmpty()) throw invalid();
            return null;
        }
        return SavedPlaceSourceInformation.from(url, new PlaceSourceInformation(summary, keywords, mentioned));
    }
    private static String text(JsonNode value) { if (value == null || !value.isString()) throw invalid(); return value.stringValue(); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Stored source information unavailable"); }
    private record Card(UUID id, long revision, UUID representative, UUID selected) { }
    private record Resolved(UUID sourceId, SavedPlaceSourceInformation information) { }
}
