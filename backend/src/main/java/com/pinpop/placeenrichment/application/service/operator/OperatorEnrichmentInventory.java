package com.pinpop.placeenrichment.application.service.operator;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;
import static com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentMapping.value;

import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Place;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Request;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.StoredImageStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.StoredState;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.StoredTextStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Transactions;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.View;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Root;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.Input;
import java.time.Instant;
import java.util.Objects;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.util.UUID;

final class OperatorEnrichmentInventory {
    record Snapshot(Row row, View view, Request request, Input input, boolean rootCurrent, Instant updatedAt) {}
    private final OperatorEnrichmentStore store;
    private final Transactions transactions;
    private final SharedEnrichmentConfiguration config;
    private final ReadSharedPlaceInputUseCase inputs;
    private final SharedUsePolicyState policies;
    private record PolicyView(List<SharedEnrichmentSourceProfile> profiles,boolean mismatch,String digest,Instant revokedBefore) {}

    OperatorEnrichmentInventory(OperatorEnrichmentStore store, Transactions transactions,
            SharedEnrichmentConfiguration config, ReadSharedPlaceInputUseCase inputs,SharedUsePolicyState policies) {
        this.store=store;
        this.transactions=transactions;
        this.config=config;
        this.inputs=inputs; this.policies=policies;
    }

    Input currentInput(UUID epoch, UUID place, Instant now) {
        return config.readPolicyMismatch() ? null : inputs.cold(epoch, place)
                .filter(input -> input.publicPlaceId().equals(place) && permitted(input,now))
                .orElse(null);
    }

    boolean rootCurrent(UUID epoch, Root root, Instant now) {
        return root == null || inputCurrent(epoch, root.input(), now);
    }

    private boolean inputCurrent(UUID epoch, Input input, Instant now) {
        return permitted(input,now) && inputs.current(epoch, input);
    }

    private static boolean permitted(Input input,Instant now){return input!=null&&input.permitted()&&now.isBefore(input.deadline(Instant.MAX));}
    Input processingInput(UUID epoch,UUID place,Root root,Instant now){
        if(config.readPolicyMismatch())return null;
        var input=root==null?currentInput(epoch,place,now):root.input();
        return input!=null&&input.publicPlaceId().equals(place)&&inputCurrent(epoch,input,now)?input:null;
    }
    private PolicyView policy(){return new PolicyView(config.profiles(),config.readPolicyMismatch(),config.policy().map(value->value.digest()).orElse(""),config.inputRevokedBefore());}

    List<Snapshot> snapshots(UUID epoch,List<Place> places,Instant now){
        var ids=places.stream().map(Place::id).toList();
        try(var scope=policies==null? (SharedUsePolicyState.InputReadScope)()->{}:policies.inputReadScope(epoch,ids)){
            transactions.checkBudget();var policy=policy();
            var labels=policy.mismatch()?Map.<UUID,Input>of():inputs.coldBatch(epoch,ids);
            var views=store.views(epoch,ids,policy.profiles(),now);
            var requests=store.activeRequests(epoch,ids);
            var pins=new ArrayList<Input>();
            for(var place:places){var root=views.get(place.id()).root();var input=root==null?labels.get(place.id()):root.input();if(input!=null)pins.add(input);}
            var current=inputs.currentBatch(epoch,pins);var result=new ArrayList<Snapshot>();
            for(var place:places){
                var view=views.get(place.id());var root=view.root();var label=labels.get(place.id());
                if(label!=null&&(!label.publicPlaceId().equals(place.id())||!permitted(label,now)))label=null;
                var input=root==null?label:root.input();
                boolean valid=input!=null&&input.publicPlaceId().equals(place.id())&&permitted(input,now)&&Boolean.TRUE.equals(current.get(place.id()));
                result.add(project(epoch,place,now,requests.get(place.id()),false,view,label,policy.mismatch()||!valid?null:input,root==null||valid,policy));
            }
            transactions.checkBudget();return result;
        }
    }
    Snapshot snapshot(UUID epoch, Place place, Instant now, boolean lockRoot, Request current, boolean ignoreOwnWaiting) {
        transactions.checkBudget();var policy=policy();
        Input label=currentInput(epoch,place.id(),now);
        View view=store.view(epoch,place.id(),lockRoot,policy.profiles(),now);
        boolean rootCurrent=rootCurrent(epoch,view.root(),now);
        Input input=policy.mismatch()?null:view.root()!=null?(rootCurrent?view.root().input():null)
                :inputCurrent(epoch,label,now)?label:null;
        return project(epoch,place,now,current,ignoreOwnWaiting,view,label,input,rootCurrent,policy);
    }
    private Snapshot project(UUID epoch,Place place,Instant now,Request current,boolean ignoreOwnWaiting,
            View view,Input label,Input input,boolean rootCurrent,PolicyView policy){
        var profiles=policy.profiles();
        var active = view.active();
        var last = view.lastTerminal();
        var opWait = current != null && current.state() == StoredState.WAITING && !ignoreOwnWaiting;
        var phase = active != null && active.running() ? Phase.RUNNING : active != null || opWait ? Phase.WAITING : Phase.IDLE;
        var attempt = active != null ? active : last;
        var status = phase == Phase.RUNNING ? Filter.RUNNING : phase == Phase.WAITING ? Filter.WAITING : terminalFilter(last);
        var mode = input == null ? null : last != null && last.text() == StoredTextStatus.FAILED || !view.freshText() ? Mode.FULL : Mode.PHOTO_REPAIR;
        var retry = view.root() == null ? null : view.root().retryAfter();
        boolean sourceAllows = mode != null && profiles.stream()
                .anyMatch(profile->profile.permitsPlaceEnrichment(mode==Mode.PHOTO_REPAIR,now));
        BlockReason blocked = blocked(phase, input, rootCurrent, view, status, sourceAllows, now, retry);
        var terminal = summary(last, view.root() != null && last != null
                && last.link().generation() == view.root().generation() ? retry : null);
        Instant queued = opWait ? current.acceptedAt() : attempt == null ? null : attempt.requestedAt();
        Instant started = attempt == null || opWait && active == null ? null : attempt.startedAt();
        String version = version(epoch,place,view,input,mode,policy);
        var row = new Row(place.id(), label == null ? null : label.name(), label == null ? null : label.address(),
                status, attempt == null ? null : value(TextStatus.class,attempt.text()),
                attempt == null ? null : value(ImageStatus.class,attempt.image()),
                rootCurrent && !policy.mismatch() ? view.displayableImages() : 0, phase,
                opWait ? value(BlockReason.class,current.reason()) : phase == Phase.WAITING ? BlockReason.GLOBAL_CAPACITY : null,
                iso(queued), iso(started), iso(attempt == null ? null : attempt.imagePublishedAt()),
                iso(attempt == null || phase != Phase.IDLE ? null : attempt.terminalAt()),
                attempt == null || phase != Phase.IDLE ? null : attempt.reason(), iso(retry),
                blocked == null, blocked, mode, version, terminal);
        Instant updated = latest(place.observedAt(),view.updatedAt(),current==null?null:current.updatedAt());
        return new Snapshot(row,view,current,input,rootCurrent,updated);
    }

    private static BlockReason blocked(Phase phase, Input label, boolean rootCurrent, View view,
            Filter status, boolean sourceAllows, Instant now, Instant retry) {
        if (!rootCurrent) return BlockReason.RIGHTS_REVOKED;
        if (label == null) return BlockReason.SOURCE_NOT_ALLOWED;
        if (phase != Phase.IDLE) return BlockReason.ALREADY_QUEUED;
        if (view.unresolved()) return BlockReason.UNKNOWN_EXECUTION;
        if (status == Filter.COMPLETE && view.freshText() && view.displayableImages() > 0) return BlockReason.ALREADY_COMPLETE;
        if (!sourceAllows) return BlockReason.SOURCE_NOT_ALLOWED;
        if (retry != null && now.isBefore(retry)) return BlockReason.COOLDOWN;
        // Usable old photos may be kept while replacing a confirmed failed image attempt.
        if (view.freshText() && view.displayableImages() > 0
                && (view.lastTerminal() == null || view.lastTerminal().image() != StoredImageStatus.FAILED)
                && (view.lastTerminal() == null || view.lastTerminal().text() != StoredTextStatus.FAILED)) return BlockReason.ALREADY_COMPLETE;
        return null;
    }

    boolean matches(Snapshot snapshot, Filters filters) {
        var row = snapshot.row();
        if (filters.status() != Filter.ALL && filters.status() != row.status()) return false;
        if (filters.retryableOnly() && !row.retryEligible()) return false;
        if (!filters.query().isEmpty()
                && !OperatorEnrichmentSelection.label(row.name()).contains(filters.query())
                && !OperatorEnrichmentSelection.label(row.address()).contains(filters.query())) return false;
        return filters.updatedFrom() == null || snapshot.updatedAt() != null
                && !snapshot.updatedAt().isBefore(filters.updatedFrom()) && snapshot.updatedAt().isBefore(filters.updatedTo());
    }

    static Filter terminalFilter(Attempt last) {
        if (last == null) return Filter.NOT_REQUESTED;
        boolean textFailure = last.text() == StoredTextStatus.FAILED;
        boolean imageFailure = last.image() == StoredImageStatus.FAILED;
        boolean textReady = last.text() == StoredTextStatus.READY || last.text() == StoredTextStatus.PARTIAL;
        if (textFailure && imageFailure) return Filter.BOTH_FAILED;
        if (textFailure) return Filter.TEXT_FAILED;
        if (imageFailure) return textReady ? Filter.IMAGE_ONLY_FAILED : Filter.ALL;
        if (last.text() == StoredTextStatus.EMPTY || last.image() == StoredImageStatus.EMPTY) return Filter.EMPTY;
        if (textReady && last.image() == StoredImageStatus.READY) return Filter.COMPLETE;
        return Filter.ALL;
    }

    private String version(UUID epoch, Place place, View view, Input label, Mode mode,PolicyView policy) {
        var root = view.root();
        var last = view.lastTerminal();
        return OperatorEnrichmentSelection.hex("operator-selection.v1",epoch.toString(),place.id().toString(),
                safe(place.observationId()),safe(place.observedAt()),root == null ? "" : safe(root.incarnation()),
                root == null ? "0" : Long.toString(root.generation()),root == null ? "0" : Long.toString(root.revision()),
                label == null ? "" : label.tupleDigest(),label == null ? "" : label.rights().rightsProfileId(),
                label == null ? "" : label.rights().rightsProfileDigest(),
                label == null ? "" : String.join(",",label.rights().effectiveFieldAllowlist()),
                label == null ? "" : label.queryRights().policyDigest(),
                policy.digest(),safe(policy.revokedBefore()),
                last == null ? "" : safe(last.link().jobId()),last == null ? "" : safe(last.text()),
                last == null ? "" : safe(last.image()),safe(mode));
    }

    static Terminal summary(Attempt attempt, Instant retry) {
        return attempt == null ? null : new Terminal(value(TextStatus.class,attempt.text()),
                value(ImageStatus.class,attempt.image()),iso(attempt.terminalAt()),attempt.reason(),iso(retry));
    }

    static String iso(Instant value) { return value == null ? null : value.toString(); }
    private static String safe(Object value) { return Objects.toString(value,""); }
    private static Instant latest(Instant... times) {
        Instant latest = null;
        for (var time : times) if (time != null && (latest == null || time.isAfter(latest))) latest=time;
        return latest;
    }
}
