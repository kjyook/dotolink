package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right;
import com.pinpop.savedplacecard.application.port.out.neutral.SavedPostHistoryRows;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class ReadSavedPostHistoryService implements ReadSavedPostHistory {
    private final SavedPostHistoryRows rows;
    private final NeutralPlaceAccessUseCase access;

    public ReadSavedPostHistoryService(SavedPostHistoryRows rows, NeutralPlaceAccessUseCase access) {
        this.rows = rows;
        this.access = access;
    }

    @Override
    public List<Post> list(Scope scope, Position after, int limit) {
        return rows.list(scope(scope), position(after), limit, this::permits).stream()
                .map(ReadSavedPostHistoryService::post).toList();
    }

    @Override
    public Optional<Detail> detail(Scope scope, UUID sourceId, Position after, int limit) {
        return rows.detail(scope(scope), sourceId, position(after), limit, this::permits)
                .map(detail -> new Detail(post(detail.post()), detail.places().stream()
                        .map(place -> new Place(place.cardId(), place.displayName(), place.address(), place.linkedAt()))
                        .toList()));
    }

    @Override
    public Map<SourceIdentity, UUID> match(Scope scope, List<SourceIdentity> identities) {
        var keys = identities.stream().map(identity -> new SavedPostHistoryRows.SourceIdentity(
                SavedPostHistoryRows.Platform.valueOf(identity.platform().name()), identity.key())).toList();
        var matches = new HashMap<SourceIdentity, UUID>();
        rows.match(scope(scope), keys, this::permits).forEach((identity, id) ->
                matches.put(new SourceIdentity(Platform.valueOf(identity.platform().name()), identity.key()), id));
        return Map.copyOf(matches);
    }

    private boolean permits(SavedPostHistoryRows.Scope scope, List<Right> values) {
        try {
            var rights = values.stream().map(right -> new NeutralPlaceAccessUseCase.Binding(
                    NeutralPlaceAccessUseCase.Source.valueOf(right.source()), right.rightsProfileId(),
                    right.rightsProfileDigest(), right.effectiveFieldAllowlist(), right.validUntil(),
                    right.retentionDeadline())).toList();
            if (rights.stream().map(NeutralPlaceAccessUseCase.Binding::source).distinct().count() != rights.size()) {
                return false;
            }
            access.require(scope.owner(), scope.epoch(), rights, false);
            return true;
        } catch (NeutralPlaceAccessUseCase.Rejected rejected) {
            if (rejected.code() != NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE) throw rejected;
            return false;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static Post post(SavedPostHistoryRows.Post post) {
        return new Post(post.sourceId(), Platform.valueOf(post.platform().name()), post.title(), post.thumbnailUrl(),
                post.lastLinkedAt(), post.savedPlaceCount());
    }

    private static SavedPostHistoryRows.Scope scope(Scope scope) {
        return new SavedPostHistoryRows.Scope(scope.owner(), scope.epoch(), scope.includeTikTok());
    }

    private static SavedPostHistoryRows.Position position(Position position) {
        return position == null ? null : new SavedPostHistoryRows.Position(position.time(), position.id());
    }
}
