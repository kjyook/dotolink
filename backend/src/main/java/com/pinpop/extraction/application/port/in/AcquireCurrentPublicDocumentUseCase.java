package com.pinpop.extraction.application.port.in;

import java.time.Duration;
import java.util.Objects;

/** Direct-only attempt. The caller owns the one-shot fallback and its original request deadline. */
public interface AcquireCurrentPublicDocumentUseCase {
    Result acquire(Command command);
    record Command(NormalizedInstagramUrl target, Duration budget, CancellationSignal cancelled) {
        public Command{Objects.requireNonNull(target);Objects.requireNonNull(budget);Objects.requireNonNull(cancelled);}
        @Override public String toString(){return "CurrentPublicDocumentCommand[redacted]";}
    }
    enum Outcome{ACCEPTED,UNCERTAIN,BLOCKED,RATE_LIMITED,FAILED,CANCELLED}
    enum Reason{VERIFIED,UNSUPPORTED_METADATA,TARGET_MISMATCH,INCOMPLETE_DOCUMENT,CAPTION_LIMIT,INVALID_ENCODING,LOGIN_SHELL,RESTRICTED, INSTAGRAM_AGE_RESTRICTED,DEADLINE,TRANSPORT,HTTP_STATUS,CONTENT_TYPE,BODY_LIMIT,CAPACITY,RATE_LIMITED,CANCELLED,TERMINATION_UNKNOWN}
    enum Detail { VERIFIED, VERIFIED_ROUTE_ALIAS, VERIFIED_PRIMARY_JSON, DETAIL_NOT_EVALUATED, TARGET_URL_INVALID, TARGET_HOST_INVALID, TARGET_PORT_INVALID, TARGET_ROUTE_MISMATCH, TARGET_SHORTCODE_MISMATCH, TARGET_QUERY_UNSUPPORTED, TARGET_QUERY_MALFORMED, REDIRECT_LOCATION_MISSING, REDIRECT_LOCATION_MULTIPLE, REDIRECT_LOCATION_INVALID, REDIRECT_LIMIT, IDENTITY_TAG_MISSING, IDENTITY_URL_INVALID, IDENTITY_ROUTE_MISMATCH, IDENTITY_SHORTCODE_MISMATCH, IDENTITY_AUTHOR_MISMATCH, CAPTION_CHANNEL_MISSING, CAPTION_CONTENT_MISSING, CAPTION_WRAPPER_UNSUPPORTED, CAPTION_DATE_INVALID, CAPTION_EMPTY, CAPTION_TRUNCATION_MARKER, CAPTION_CHANNEL_CONFLICT, DUPLICATE_ATTRIBUTE_CONFLICT }
    enum Location { TARGET, REDIRECT, IDENTITY, CAPTION, DOCUMENT, TRANSPORT, NOT_EVALUATED }
    record Result(Outcome outcome,Reason reason,CurrentPublicSource source,boolean taskTerminated,int physicalGets,int wireBytes,int decodedBytes,long durationNanos, Detail detail, Location location) {
        public Result(Outcome outcome, Reason reason, CurrentPublicSource source, boolean taskTerminated,
                int physicalGets, int wireBytes, int decodedBytes, long durationNanos) {
            this(outcome, reason, source, taskTerminated, physicalGets, wireBytes, decodedBytes, durationNanos,
                    Detail.DETAIL_NOT_EVALUATED, Location.NOT_EVALUATED);
        }
        public Result {
            Objects.requireNonNull(outcome);Objects.requireNonNull(reason);Objects.requireNonNull(detail);Objects.requireNonNull(location);
            if((detail==Detail.VERIFIED||detail==Detail.VERIFIED_ROUTE_ALIAS||detail==Detail.VERIFIED_PRIMARY_JSON)
                    &&(outcome!=Outcome.ACCEPTED||location!=Location.DOCUMENT))
                throw new IllegalArgumentException("verified detail requires an accepted document");
            if((outcome==Outcome.ACCEPTED)!=(source!=null)||source!=null&&!taskTerminated)
                throw new IllegalArgumentException("direct result invariant");
        }
        public boolean permitsFallback(){return taskTerminated&&(outcome==Outcome.UNCERTAIN||outcome==Outcome.FAILED);}
        @Override public String toString(){return "CurrentPublicDocumentResult["+outcome+","+reason+"]";}
    }
}
