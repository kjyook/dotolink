package com.pinpop.savedplacecard.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardCommittedReplayPort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads only an owner-bound request/result record; it never reads proof or extraction state. */
public final class JdbcSavedPlaceCardCommittedReplayAdapter
		implements SavedPlaceCardCommittedReplayPort {

	private final JdbcClient jdbc;

	public JdbcSavedPlaceCardCommittedReplayAdapter(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public Lookup find(UUID ownerId, byte[] idempotencyDigest, int expectedItemCount) {
		Optional<Request> request = this.jdbc.sql("""
				select id, completed_at is not null as complete,
				       v3_replay_key_id, v3_replay_verifier
				from pinpop.saved_place_card_batch_requests
				where user_id = :owner and idempotency_digest = :digest
				""").param("owner", ownerId).param("digest", idempotencyDigest)
				.query((rows, number) -> new Request(rows.getObject("id", UUID.class),
						rows.getBoolean("complete"), rows.getString("v3_replay_key_id"),
						rows.getBytes("v3_replay_verifier"))).optional();
		if (request.isEmpty()) return new Missing();
		Request row = request.orElseThrow();
		if (row.keyId() == null) return new Legacy();
		List<SavedPlaceCardPersistenceResult.Item> items = this.jdbc.sql("""
				select result.item_ordinal, result.card_id, card.provider_place_fk,
				       result.outcome, result.revision
				from pinpop.saved_place_card_batch_results result
				join pinpop.user_place_cards card on card.id = result.card_id
				where result.request_id = :request and result.user_id = :owner
				order by result.item_ordinal
				""").param("request", row.id()).param("owner", ownerId)
				.query(this::item).list();
		boolean complete = row.complete() && items.size() == expectedItemCount
				&& hasCanonicalOrdinals(items);
		SavedPlaceCardPersistenceResult result = items.isEmpty() ? null
				: new SavedPlaceCardPersistenceResult(
						SavedPlaceCardPersistenceResult.Admission.REPLAY, items);
		return new V3(row.keyId(), row.verifier(), result, complete);
	}

    @Override public MapLookup findMap(UUID owner,byte[] digest) {
        var request=jdbc.sql("SELECT id,request_fingerprint,completed_at IS NOT NULL AS complete FROM pinpop.saved_place_card_batch_requests WHERE user_id=:owner AND idempotency_digest=:digest")
            .param("owner",owner).param("digest",digest).query((rs,n)->new MapRequest(rs.getObject("id",UUID.class),rs.getBytes("request_fingerprint"),rs.getBoolean("complete"))).optional();
        if(request.isEmpty())return null;
        var head=request.orElseThrow();
        var items=jdbc.sql("""
            SELECT result.item_ordinal,result.card_id,card.provider_place_fk,result.outcome,result.revision
            FROM pinpop.saved_place_card_batch_results result JOIN pinpop.user_place_cards card ON card.id=result.card_id AND card.user_id=result.user_id
            WHERE result.request_id=:request AND result.user_id=:owner ORDER BY result.item_ordinal
            """).param("request",head.id()).param("owner",owner).query(this::item).list();
        return new MapLookup(head.fingerprint(),items.isEmpty()?null:new SavedPlaceCardPersistenceResult(SavedPlaceCardPersistenceResult.Admission.REPLAY,items),
            head.complete()&&items.size()==1&&hasCanonicalOrdinals(items));
    }
    private record MapRequest(UUID id,byte[] fingerprint,boolean complete) { }

	private boolean hasCanonicalOrdinals(List<SavedPlaceCardPersistenceResult.Item> items) {
		for (int ordinal = 0; ordinal < items.size(); ordinal++) {
			if (items.get(ordinal).selectionIndex() != ordinal) return false;
		}
		return true;
	}

	private SavedPlaceCardPersistenceResult.Item item(ResultSet rows, int ignored)
			throws SQLException {
		return new SavedPlaceCardPersistenceResult.Item(rows.getInt("item_ordinal"),
				rows.getObject("card_id", UUID.class),
				rows.getObject("provider_place_fk", UUID.class),
				SavedPlaceCardPersistenceResult.Outcome.valueOf(rows.getString("outcome")),
				rows.getLong("revision"));
	}

	private record Request(UUID id, boolean complete, String keyId, byte[] verifier) { }
}
