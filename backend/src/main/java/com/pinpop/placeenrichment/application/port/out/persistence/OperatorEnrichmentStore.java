package com.pinpop.placeenrichment.application.port.out.persistence;

import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Operator-owned V51 rows and public shared outcomes. No private card or intent reverse lookup. */
public interface OperatorEnrichmentStore {
    enum StoredMode { FULL, PHOTO_REPAIR }
    enum StoredState { WAITING, ADMITTED, SATISFIED, FAILED, BLOCKED, CANCELLED, UNKNOWN, UNAVAILABLE }
    enum StoredTextStatus { PENDING, PROCESSING, RETRY_WAIT, READY, PARTIAL, EMPTY, FAILED, SKIPPED }
    enum StoredImageStatus { PENDING, PROCESSING, READY, EMPTY, FAILED, SKIPPED }
    enum StoredAcceptance { ACCEPTED, ALREADY_QUEUED, SKIPPED }
    enum StoredReason {
        ALREADY_COMPLETE, ALREADY_QUEUED, STALE_SELECTION, SOURCE_NOT_ALLOWED, RIGHTS_REVOKED,
        UNKNOWN_EXECUTION, COOLDOWN, OPERATOR_BACKLOG_FULL, ADMISSION_PAUSED, WORKER_UNAVAILABLE,
        GLOBAL_CAPACITY, GLOBAL_QUOTA, EPOCH_CHANGED, OPERATOR_REVOKED, MISSING
    }

    record StoredAccepted(UUID publicPlaceId, StoredAcceptance status, StoredMode mode, StoredReason reason, String retryAfter) {}

    interface Transactions {
        /** Covers connection checkout, lock/statement budget, and the before-commit fence. */
        <T> T transact(long deadlineNanos, boolean readOnly, Supplier<T> operation);
        void checkBudget();
    }

    final class Unavailable extends RuntimeException {
        public Unavailable() { super("operator enrichment storage unavailable"); }
        public Unavailable(Throwable cause) { super("operator enrichment storage unavailable", cause); }
    }

    record Place(UUID id, UUID observationId, Instant observedAt) {}
    record Link(UUID jobId, UUID incarnation, long generation) {
        public static Link of(SharedEnrichmentStore.Job job) {
            return new Link(job.id(), job.incarnation(), job.generation());
        }
    }
    record Attempt(Link link, StoredMode mode, StoredTextStatus text, StoredImageStatus image, Instant requestedAt, Instant startedAt,
                   boolean running, Instant imagePublishedAt, Instant terminalAt, String reason,
                   boolean unresolved, boolean traceAvailable) {}
    record View(SharedEnrichmentStore.Root root, Instant updatedAt, Attempt active, Attempt lastTerminal,
                boolean freshText, int displayableImages, boolean unresolved) {}
    record Request(UUID id, UUID actor, UUID epoch, UUID place, long generation, StoredMode mode,
                   String selectionVersion, StoredState state, StoredReason reason, Instant acceptedAt,
                   Instant nextCheckAt, Instant retryAfter, int attempts, Link job, Instant terminalAt,
                   Instant confirmedAt, StoredTextStatus text, StoredImageStatus image, boolean unresolved, Instant updatedAt) {
        public Request withState(StoredState next, StoredReason reason, Instant check, Instant retry, Link link,
                Instant terminal, Instant confirmed, StoredTextStatus text, StoredImageStatus image, boolean unresolved, Instant now) {
            return new Request(id, actor, epoch, place, generation, mode, selectionVersion, next, reason,
                    acceptedAt, check, retry, Math.min(Integer.MAX_VALUE - 1, attempts) + 1,
                    link, terminal, confirmed, text, image, unresolved, now);
        }
    }
    record RequestRef(UUID id, long generation) {
        public static RequestRef of(Request request) { return new RequestRef(request.id(), request.generation()); }
    }
    record Receipt(UUID batchId, UUID epoch, byte[] keyDigest, byte[] bodyDigest, List<StoredAccepted> acceptance,
                   List<RequestRef> links, Instant issuedAt, Instant expiresAt) {}

    boolean ready();
    boolean accountActive(UUID actor);
    Instant clock();
    Optional<UUID> epoch();
    Optional<Place> place(UUID id);
    List<Place> scan(UUID after, int limit);
    default List<Place> scan(UUID epoch,UUID after,int limit,String status,Instant from,Instant to){return scan(after,limit);}
    default Map<UUID,View> views(UUID epoch,List<UUID> ids,List<SharedEnrichmentSourceProfile> profiles,Instant now){
        var result=new HashMap<UUID,View>();for(var id:ids)result.put(id,view(epoch,id,false,profiles,now));return result;
    }
    default Map<UUID,Request> activeRequests(UUID epoch,List<UUID> ids){
        var result=new HashMap<UUID,Request>();for(var id:ids)activeRequest(epoch,id).ifPresent(value->result.put(id,value));return result;
    }
    View view(UUID epoch, UUID place, boolean lockRoot, List<SharedEnrichmentSourceProfile> profiles, Instant now);
    Optional<Attempt> outcome(UUID epoch, UUID place, Link link);
    Optional<Request> activeRequest(UUID epoch, UUID place);
    Optional<Request> request(RequestRef ref, boolean lock);
    List<Request> due(Instant now, int limit);
    void insert(Request request);
    void change(Request request);
    Optional<Receipt> receipt(UUID actor, UUID batchId, Instant now);
    void insertReceipt(UUID actor, Receipt receipt, Instant now);
}
