package com.pinpop.placeidentity.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;

/** W2 verifies AEAD purpose, observation/options/rights and owner state; this port allocates no IDs. */
public interface NeutralProofCompositionUseCase {
    Response compose(Command command);
    /** Owner-local public-envelope validation; AEAD purpose and claims remain W2-owned. */
    private static void proof(String value,int cap) {
        text(value,cap);
        if(value.chars().anyMatch(c->c>0x7f))throw invalidProof();
        var parts=value.split("\\.",-1);
        if(parts.length!=4||!"ppsp1".equals(parts[0])||!parts[1].matches("[A-Za-z0-9_-]{1,32}")||parts[2].length()!=16)throw invalidProof();
        var nonce=decodedLength(parts[2]);var ciphertext=decodedLength(parts[3]);
        if(nonce!=12||ciphertext<17||ciphertext>98320)throw invalidProof();
    }
    private static int decodedLength(String value) {
        if(!value.matches("[A-Za-z0-9_-]+")||value.length()%4==1)throw invalidProof();
        int last="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".indexOf(value.charAt(value.length()-1)),remainder=value.length()%4;
        if((remainder==2&&(last&15)!=0)||(remainder==3&&(last&3)!=0))throw invalidProof();
        return value.length()*6/8;
    }
    private static void sourceUrl(String url) {
        text(url,2048);
        if(!url.matches("https://(?:instagram\\.com|www\\.instagram\\.com|m\\.instagram\\.com)/(?:p|reel|reels)/[A-Za-z0-9_-]{5,64}/"))
            throw new IllegalArgumentException("invalid source proof URL");
    }
    private static IllegalArgumentException invalidProof(){return new IllegalArgumentException("invalid neutral proof envelope");}
    record Command(UUID authenticatedOwner,Request request,long deadlineNanos){public Command{java.util.Objects.requireNonNull(authenticatedOwner);java.util.Objects.requireNonNull(request);}@Override public String toString(){return "NeutralProofCommand[redacted]";}}
    sealed interface Request permits MapRequest,SourceRequest {SelectionContext context();List<Input> selections();}
    record SourceContext(UUID jobId,long resultRevision,String placeContextId){public SourceContext{java.util.Objects.requireNonNull(jobId);if(resultRevision<1||resultRevision>9007199254740991L)throw new IllegalArgumentException("invalid source context");text(placeContextId,1024);if(!placeContextId.matches("pc-(?:[1-9]|10)"))throw new IllegalArgumentException("invalid source context");}}
    record Input(String candidateId,String sourceEntryId,String origin,SourceContext sourceContext,IdentityChoice identityChoice){
        public Input{text(candidateId,1024);if(sourceEntryId!=null){text(sourceEntryId,1024);if(!sourceEntryId.matches("pc-(?:[1-9]|10)"))throw new IllegalArgumentException("invalid source entry");}if(origin!=null&&!List.of("AUTO","MANUAL").contains(origin))throw new IllegalArgumentException("invalid selection origin");if(sourceContext!=null&&!"MANUAL".equals(origin))throw new IllegalArgumentException("invalid source context origin");}
    }
    record MapRequest(SelectionContext context,List<Input> selections,String mapSearchSelectionProof)implements Request {
        public MapRequest{java.util.Objects.requireNonNull(context);selections=List.copyOf(selections);if(context.kind()!=ContextKind.MAP_SEARCH||selections.size()!=1||selections.getFirst().sourceEntryId()!=null||selections.getFirst().origin()!=null||selections.getFirst().sourceContext()!=null)throw new IllegalArgumentException("invalid map proof composition");proof(mapSearchSelectionProof,32768);}
    }
    record SourceRequest(SelectionContext context,List<Input> selections,String url,String baseSaveProof,List<String> manualSearchProofs)implements Request {
        public SourceRequest {
            sourceUrl(url);
            selections = List.copyOf(selections);
            manualSearchProofs = List.copyOf(manualSearchProofs);
            validateSourceSelection(context, selections, baseSaveProof, manualSearchProofs);
        }
    }

    /** Validates the source-independent shape after the caller has validated the actual source URL. */
    static void validateSourceSelection(SelectionContext context, List<Input> selections,
            String baseSaveProof, List<String> manualSearchProofs) {
        java.util.Objects.requireNonNull(context);
        if (context.kind() != ContextKind.SOURCE_RESULT || selections.isEmpty() || selections.size() > 10
                || manualSearchProofs.size() > 10
                || selections.stream().anyMatch(s -> s.sourceEntryId() == null || s.origin() == null)
                || selections.stream().map(Input::candidateId).distinct().count() != selections.size()
                || selections.stream().map(Input::sourceEntryId).distinct().count() != selections.size()) {
            throw new IllegalArgumentException("invalid source proof composition");
        }
        for (var selection : selections) {
            var nested = selection.sourceContext();
            if (nested != null && (!nested.jobId().equals(context.id()) || nested.resultRevision() != context.revision()
                    || !nested.placeContextId().equals(selection.sourceEntryId()))) {
                throw new IllegalArgumentException("source context mismatch");
            }
        }
        long manualCount = selections.stream().filter(s -> "MANUAL".equals(s.origin())).count();
        if (manualSearchProofs.size() > manualCount) throw new IllegalArgumentException("unused manual proof");
        if ((manualCount > 0 && manualSearchProofs.isEmpty())
                || (manualCount < selections.size() && baseSaveProof == null)) {
            throw new IllegalArgumentException("missing selection proof");
        }
        if (baseSaveProof != null) proof(baseSaveProof, 135168);
        manualSearchProofs.forEach(p -> proof(p, 32768));
    }

    record Response(String saveProof,List<String> selectedCandidateIds,Instant expiresAt){public Response{proof(saveProof,135168);selectedCandidateIds=List.copyOf(selectedCandidateIds);if(selectedCandidateIds.isEmpty()||selectedCandidateIds.size()>10||selectedCandidateIds.stream().distinct().count()!=selectedCandidateIds.size())throw new IllegalArgumentException("invalid composition response");java.util.Objects.requireNonNull(expiresAt);}}
}
