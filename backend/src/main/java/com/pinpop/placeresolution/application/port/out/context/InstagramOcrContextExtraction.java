package com.pinpop.placeresolution.application.port.out.context;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Transient, request-local OCR evidence. It must never enter the caption cache or diagnostics. */
@FunctionalInterface
public interface InstagramOcrContextExtraction {
    int MAX_INPUT_BYTES = 16 * 1024;

    Result extract(Command command, List<Image> images);

    enum Status { COMPLETED, INPUT_LIMIT, FAILED }

    record Result(Status status, List<Proposal> places, CollectionLookupArea collectionLookupArea) {
        public Result(Status status, List<Proposal> places) {
            this(status, places, null);
        }
        public Result { places = List.copyOf(places); }
        @Override public String toString() { return "OcrModelResult[" + status + "]"; }
    }

    record Command(String requestId, String caption, CollectionContextExtraction.Context context,
            Duration remaining, BooleanSupplier cancelled, BooleanSupplier permitted, AdmissionLease admission,
            boolean instagramNamedSearch) {
        @Override public String toString() { return "OcrContextCommand[redacted]"; }
    }

    record CollectionLookupArea(String value, String quote) {
        @Override public String toString() { return "OcrCollectionLookupArea[redacted]"; }
    }

    record Image(int ordinal, String text) {
        @Override public String toString() { return "OcrImage[redacted]"; }
    }

    /** One-based line of the supplied image, with an exact and uniquely located quote. */
    record Quote(int line, String text) {
        @Override public String toString() { return "OcrQuote[redacted]"; }
    }

    record Proposal(int ordinal, Quote placeName, Quote branchHint, Quote regionHint, Quote addressHint) {
        @Override public String toString() { return "OcrProposal[redacted]"; }
    }
}
