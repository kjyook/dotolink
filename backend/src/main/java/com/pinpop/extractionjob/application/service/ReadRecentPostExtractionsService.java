package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.in.ReadRecentPostExtractions;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.port.out.RecentPostExtractionRows;
import com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

public final class ReadRecentPostExtractionsService implements ReadRecentPostExtractions {
    private final RecentPostExtractionRows rowsReader;
    private final ExtractionJobResultStore results;
    private final Supplier<NaverDurableSourceUseCase> durableSources;

    public ReadRecentPostExtractionsService(RecentPostExtractionRows rowsReader, ExtractionJobResultStore results,
            Supplier<NaverDurableSourceUseCase> durableSources) {
        this.rowsReader = rowsReader;
        this.results = results;
        this.durableSources = durableSources;
    }

    @Override
    public List<Job> list(UUID owner, UUID epoch, boolean includeTikTok, Position after, int limit, long deadline) {
        if (limit < 1 || limit > 21) throw new IllegalArgumentException("invalid history page limit");
        var visible = new ArrayList<Job>(limit);
        RecentPostExtractionRows.Position key = after == null ? null
                : new RecentPostExtractionRows.Position(after.acceptedAt(), after.jobId());
        while (visible.size() < limit) {
            requireTime(deadline);
            int chunkSize = limit - visible.size();
            var rows = rowsReader.list(owner, epoch, includeTikTok, key, chunkSize);
            for (var row : rows) {
                requireTime(deadline);
                Job projected = project(owner, epoch, includeTikTok, row, visible.size() == limit - 1, deadline);
                if (projected != null) visible.add(projected);
            }
            if (rows.size() < chunkSize) break;
            key = rows.getLast().position();
        }
        return List.copyOf(visible);
    }

    private Job project(UUID owner, UUID epoch, boolean includeTikTok, RecentPostExtractionRows.Row row, boolean lookahead, long deadline) {
        State state = State.valueOf(row.state());
        if (state == State.QUEUED || state == State.PROCESSING) return job(row, state, null, null);
        try {
            if (lookahead) {
                rowsReader.requireResultRights(owner, epoch, includeTikTok, row.position().id());
                return job(row, state, null, null);
            }
            var result = results.loadV3(owner, row.position().id(), epoch, includeTikTok);
            if (result instanceof ExtractionJobResultStore.StoredNaver stored) {
                Integer count = state == State.READY ? stored.naver().candidateCount() : null;
                return job(row, state, count, source(owner, epoch, stored, deadline));
            }
            if (result instanceof ExtractionJobResultStore.Rejected rejected) {
                return switch (rejected.reason()) {
                    case RESULT_FAILED -> state == State.FAILED ? job(row, state, null, null) : null;
                    case RESULT_PROJECTION_INVALID -> job(row, state, null, null);
                    case FEATURE_UNAVAILABLE, PLACE_CAPABILITY_UNAVAILABLE, INTERNAL_RETRYABLE ->
                        throw new IllegalStateException("history result reader unavailable");
                    default -> null;
                };
            }
            throw new IllegalStateException("incompatible history result reader");
        } catch (NaverResultAuthority.Unavailable denied) {
            return null;
        } catch (NeutralPlaceAccessUseCase.Rejected denied) {
            if (denied.code() == NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE) return null;
            throw denied;
        }
    }

    private static Job job(RecentPostExtractionRows.Row row, State state, Integer count, Source source) {
        return new Job(row.position().id(), row.position().time(), state, count, row.platform(), source);
    }

    private Source source(UUID owner, UUID epoch, ExtractionJobResultStore.StoredNaver stored, long deadline) {
        var durable = durableSources.get();
        if (durable == null) throw new IllegalStateException("history source reader unavailable");
        try {
            if (stored.tiktok()) {
                var source = durable.openTikTok(owner, epoch, stored.naver().payload(), deadline).source();
                return new Source("TIKTOK:" + source.postId(), null, source.previewUrl());
            }
            var opened = durable.open(owner, epoch, stored.naver().payload(), deadline);
            var source = opened.source();
            if (!"INSTAGRAM".equals(source.platform())
                    || !source.normalizedUrl().equals(opened.selection().source().normalizedUrl())) return null;
            PlaceResolutionContract.requireNormalizedInstagramUrl(source.normalizedUrl());
            var preview = source.previewObservation();
            return new Source(source.normalizedUrl(), opened.selection().source().title(),
                    preview == null ? null : preview.url());
        } catch (NaverSelectionProofUseCase.Rejected unavailable) {
            throw new IllegalStateException("history source reader unavailable");
        } catch (IllegalArgumentException invalid) {
            // An unsupported optional display projection still has an independently authorized job summary.
            return null;
        }
    }

    private static void requireTime(long deadline) {
        if (System.nanoTime() - deadline >= 0) throw new IllegalStateException("history read deadline exceeded");
    }
}
