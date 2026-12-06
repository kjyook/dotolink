package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import java.util.Objects;
import java.util.Optional;

public final class InstagramOcrMediaService implements InstagramOcrMediaUseCase {
    private final InstagramOcrMediaAcquisition acquisition;

    public InstagramOcrMediaService(InstagramOcrMediaAcquisition acquisition) {
        this.acquisition = Objects.requireNonNull(acquisition);
    }

    @Override
    public Source open(Command command) {
        var input = command.target();
        var target = new NormalizedInstagramUrl(input.normalizedUrl(), input.host(),
                InputRouteKind.valueOf(input.inputRouteKind().name()), input.shortcode());
        var source = acquisition.open(new PublicDocumentAcquisition.Command(target, command.budget(),
                command.cancelled()::isCancelled));
        Photos photos = source.photos() == null ? null : new PhotoSession(source.photos());
        return new Source(SourceStatus.valueOf(source.status().name()), CaptionState.valueOf(source.captionState().name()),
                source.caption(), Coverage.valueOf(source.coverage().name()), source.ordinals(), photos);
    }

    record PhotoSession(InstagramOcrMediaAcquisition.Photos delegate) implements Photos {
        @Override
        public Optional<Photo> next() {
            return delegate.next().map(photo -> new Photo(photo.ordinal(),
                    photo.format() == null ? null : Format.valueOf(photo.format().name()), photo.bytes(),
                    photo.omission() == null ? null : Omission.valueOf(photo.omission().name()), photo.attempts()));
        }

        @Override public void close() { delegate.close(); }
    }
}
