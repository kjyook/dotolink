package com.pinpop.extractionhistory.application.service;

import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory;
import com.pinpop.extractionhistory.application.port.out.HistoryReadTransaction;
import com.pinpop.extractionhistory.application.service.HistoryCursor.Position;
import com.pinpop.extractionjob.application.port.in.ReadRecentPostExtractions;
import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.TikTokSelectionSource;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory.Platform;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory.SourceIdentity;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

public final class ExtractionHistory implements ReadExtractionHistory {
    private static final int PAGE_SIZE = 20;
    private static final int LOOKAHEAD = PAGE_SIZE + 1;

    private final HistoryReadTransaction transaction;
    private final Supplier<NeutralPlaceAccessUseCase> access;
    private final Supplier<ReadTikTokAdmissionUseCase> tiktok;
    private final Supplier<HistoryCursor> cursors;
    private final Supplier<ReadRecentPostExtractions> recent;
    private final Supplier<ReadSavedPostHistory> saved;

    public ExtractionHistory(HistoryReadTransaction transaction, Supplier<NeutralPlaceAccessUseCase> access,
            Supplier<ReadTikTokAdmissionUseCase> tiktok, Supplier<HistoryCursor> cursors,
            Supplier<ReadRecentPostExtractions> recent, Supplier<ReadSavedPostHistory> saved) {
        this.transaction = transaction;
        this.access = access;
        this.tiktok = tiktok;
        this.cursors = cursors;
        this.recent = recent;
        this.saved = saved;
    }

    @Override
    public Page<?> list(UUID owner, Lane lane, String cursor) {
        return read(owner, lane, null, cursor, read -> lane == Lane.RECENT ? recent(read) : saved(read));
    }

    @Override
    public SourceDetail detail(UUID owner, UUID source, String cursor) {
        return read(owner, Lane.SOURCE, source, cursor, read -> {
            var detail = require(saved).detail(read.savedScope(), source, savedPosition(read), LOOKAHEAD)
                    .orElseThrow(Missing::new);
            var post = detail.post();
            var places = visible(detail.places()).stream().map(place -> new PlaceItem(place.cardId(),
                    requireDisplay(place.displayName()), display(place.address(), 1024))).toList();
            return new SourceDetail(post.sourceId(), post.platform().name(),
                    display(post.title(), 256), thumbnail(post.platform(), post.thumbnailUrl()), count(post),
                    places, next(read, detail.places(), p -> new Position(p.linkedAt(), p.cardId())));
        });
    }

    private Page<RecentItem> recent(Read read) {
        var after = read.after() == null ? null
                : new ReadRecentPostExtractions.Position(read.after().time(), read.after().id());
        var scope = read.scope();
        var jobs = require(recent).list(scope.owner(), scope.epoch(), scope.includeTikTok(), after,
                LOOKAHEAD, read.deadline());
        var visible = visible(jobs);
        var identities = visible.stream().filter(job -> job.source() != null)
                .map(ExtractionHistory::identity).distinct().toList();
        Map<SourceIdentity, UUID> matches = identities.isEmpty() ? Map.of()
                : require(saved).match(read.savedScope(), identities);
        var items = visible.stream().map(job -> {
            var source = job.source();
            Platform platform = Platform.valueOf(job.platform());
            return new RecentItem(job.jobId(), source == null ? null : matches.get(identity(job)),
                    platform.name(), source == null ? null : display(source.title(), 256),
                    source == null ? null : thumbnail(platform, source.thumbnailUrl()), job.acceptedAt().toString(),
                    job.state().name(), job.candidateCount());
        }).toList();
        return new Page<>("recent", items,
                next(read, jobs, job -> new Position(job.acceptedAt(), job.jobId())));
    }

    private Page<SavedItem> saved(Read read) {
        var posts = require(saved).list(read.savedScope(), savedPosition(read), LOOKAHEAD);
        var items = visible(posts).stream().map(post -> new SavedItem(post.sourceId(), post.platform().name(),
                display(post.title(), 256), thumbnail(post.platform(), post.thumbnailUrl()),
                post.lastLinkedAt().toString(), count(post))).toList();
        return new Page<>("saved", items,
                next(read, posts, post -> new Position(post.lastLinkedAt(), post.sourceId())));
    }

    private <T> T read(UUID owner, Lane lane, UUID source, String cursor, Function<Read, T> operation) {
        try {
            return transaction.read(deadline -> {
                UUID epoch = require(access).readableState(owner).dataEpoch();
                var capability = tiktok.get();
                boolean includeTikTok = capability != null && capability.enabled();
                var scope = new HistoryCursor.Scope(owner, epoch, lane, source, includeTikTok);
                var codec = require(cursors);
                var after = cursor == null ? null : codec.verify(scope, cursor);
                return operation.apply(new Read(scope, after, codec, deadline));
            });
        } catch (NeutralPlaceAccessUseCase.Rejected failure) {
            if (lane == Lane.SOURCE && failure.code() == NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE) {
                throw new Missing();
            }
            throw new Unavailable();
        } catch (HistoryReadTransaction.Unavailable | IllegalStateException unavailable) {
            throw new Unavailable();
        }
    }

    private static <T> T require(Supplier<T> provider) {
        T value = provider.get();
        if (value == null) throw new Unavailable();
        return value;
    }

    private static <T> List<T> visible(List<T> records) {
        return records.subList(0, Math.min(PAGE_SIZE, records.size()));
    }

    private static <T> String next(Read read, List<T> records, Function<T, Position> position) {
        return records.size() <= PAGE_SIZE ? null
                : read.codec().issue(read.scope(), position.apply(records.get(PAGE_SIZE - 1)));
    }

    private static ReadSavedPostHistory.Position savedPosition(Read read) {
        return read.after() == null ? null : new ReadSavedPostHistory.Position(read.after().time(), read.after().id());
    }

    private static SourceIdentity identity(ReadRecentPostExtractions.Job job) {
        return new SourceIdentity(Platform.valueOf(job.platform()), job.source().identityKey());
    }

    private static long count(ReadSavedPostHistory.Post post) {
        long count = post.savedPlaceCount();
        if (count < 1 || count > 9_007_199_254_740_991L) throw new Unavailable();
        return count;
    }

    private static String requireDisplay(String value) {
        var display = display(value, 1024);
        if (display == null) throw new Unavailable();
        return display;
    }

    private static String display(String value, int bytes) {
        return value == null || value.isEmpty()
                || value.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0xFEFF)
                || value.codePoints().anyMatch(cp -> Character.isISOControl(cp) || cp >= 0xD800 && cp <= 0xDFFF)
                || value.getBytes(StandardCharsets.UTF_8).length > bytes ? null : value;
    }

    private static String thumbnail(Platform platform, String url) {
        if (display(url, 4096) == null) return null;
        if (platform == Platform.TIKTOK) return TikTokSelectionSource.validPreview(url) ? url : null;
        try {
            return PlaceResolutionContract.requireSourcePreviewUrl(url);
        } catch (IllegalArgumentException denied) {
            return null;
        }
    }

    private record Read(HistoryCursor.Scope scope, Position after, HistoryCursor codec, long deadline) {
        ReadSavedPostHistory.Scope savedScope() {
            return new ReadSavedPostHistory.Scope(scope.owner(), scope.epoch(), scope.includeTikTok());
        }
    }

}
