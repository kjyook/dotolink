package com.pinpop.placeenrichment.application.port.out;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;

/** Delivery-local providers, never durable source bodies or credentials. */
public interface NeutralEnrichmentExecutionPort {
    boolean ready();
    boolean available(NeutralEnrichmentCall.Operation operation);
    Session open(Duration budget);
    default Session openShared(long stageDeadlineNanos){throw new Interrupted();}
    enum PermitBoundary { REQUEST, STAGE }
    enum PermitFailure { QUEUE_FULL, WAIT_TIMEOUT }
    final class PermitRejected extends RuntimeException {
        private final PermitBoundary boundary;private final PermitFailure failure;
        public PermitRejected(PermitBoundary boundary,PermitFailure failure){
            super("ENRICHMENT_PERMIT_REJECTED",null,false,false);this.boundary=Objects.requireNonNull(boundary);this.failure=Objects.requireNonNull(failure);
        }
        public PermitBoundary boundary(){return boundary;}public PermitFailure failure(){return failure;}
    }
    enum TextStage { NAVER, WEB, DESCRIPTION }

    interface Progress {
        void textReady(TextStage stage, NeutralEnrichmentResult text, Map<EnrichmentSourceProfile.Source, Set<String>> descriptionFields);
        /** Ownership of the frozen selection passes to the recipient on successful return. */
        void photosReady(NaverDirectImageCandidates.Selection photos);
    }

    interface Session extends AutoCloseable {
        boolean cancelled();
        boolean available(NeutralEnrichmentCall.Operation operation);
        /** Model inference owns its own stage lease through the public model API. */
        Permit stage(NeutralEnrichmentCall.Operation operation);
        Run execute(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access);
        default Run execute(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access, NeutralEnrichmentPins pins) {
            if (!NeutralEnrichmentPins.PARSER.equals(pins.parserVersion())) throw new IllegalArgumentException("unsupported execution parser");
            return execute(target, access);
        }
        default Run executeShared(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access) {throw new IllegalStateException("shared parser unavailable");}
        default Run executeShared(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access, String executionProfile) {
            if (SharedJointExecution.joint(executionProfile)) throw new IllegalArgumentException("joint shared parser unavailable");
            return executeShared(target,access);
        }
        default Run executeSharedProgressive(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access,
                String executionProfile, Progress progress) {
            throw new IllegalStateException("progressive shared enrichment unavailable");
        }
        default Run executePhotoRepair(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access){throw new IllegalStateException("shared photo repair unavailable");}
        default Run executePhotoRepair(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access,
                boolean progressive) {
            if (progressive) throw new IllegalStateException("progressive photo repair unavailable");
            return executePhotoRepair(target, access);
        }
        @Override void close();
    }
    interface Permit extends AutoCloseable {
        void dispatched();
        void complete(String outcome);
        @Override void close();
    }
    record Run(NeutralEnrichmentResult information, NaverDirectImageCandidates.Selection images,
            Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields) implements AutoCloseable {
        public Run(NeutralEnrichmentResult information,NaverDirectImageCandidates.Selection images){this(information,images,Map.of());}
        public Run {
            var copy=new EnumMap<EnrichmentSourceProfile.Source,Set<String>>(EnrichmentSourceProfile.Source.class);
            descriptionFields.forEach((source,fields)->{if(fields.isEmpty()||fields.size()>10)throw new IllegalArgumentException("invalid description field use");copy.put(source,Set.copyOf(fields));});
            descriptionFields=Map.copyOf(copy);
            if(information.description()==null&&!descriptionFields.isEmpty())throw new IllegalArgumentException("description use without description");
        }
        @Override public void close() { images.close(); }
        @Override public String toString() { return "NeutralExecution["+information.status()+"]"; }
    }
    /** A lost execution/fence must be reconciled; it is not an ordinary provider failure. */
    final class Interrupted extends RuntimeException {
        public Interrupted() { super("NEUTRAL_EXECUTION_INTERRUPTED",null,false,false); }
    }
}
