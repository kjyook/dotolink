package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/** A separate closed wire type: a V6 completed claim never acquires a V7 association. */
record NaverSourceSelectionClaimsV7(int version,String purpose,String mode,UUID owner,UUID dataEpoch,
        Context context,String sourceUrl,SourceBinding sourceBinding,List<NeutralPlaceAccessUseCase.Binding> rights,
        List<NaverSelectionProofService.CandidateClaim> candidates,List<SourceAssociation> associations,
        String selectionDigest,Instant issuedAt,Instant expiresAt) {
    static final String PURPOSE="PLACE_SAVE_SELECTION_V7";
    NaverSourceSelectionClaimsV7 {
        rights=List.copyOf(rights);candidates=List.copyOf(candidates);associations=List.copyOf(associations);
        if(version!=7||!PURPOSE.equals(purpose)||!"COMPOSED".equals(mode)||context.kind()!=ContextKind.SOURCE_RESULT
                ||associations.size()!=candidates.size())throw new Rejected(Code.PROOF_INVALID);
    }
    static NaverSourceSelectionClaimsV7 from(NaverSelectionProofService.Claims c,List<Selected> selected){
        return new NaverSourceSelectionClaimsV7(7,PURPOSE,c.mode(),c.owner(),c.dataEpoch(),c.context(),c.sourceUrl(),c.sourceBinding(),
                c.rights(),c.candidates(),selected.stream().map(Selected::sourceAssociation).toList(),c.selectionDigest(),c.issuedAt(),c.expiresAt());
    }
    // Reuse structural/rights validation, not the V6 decoder or its digest semantics.
    NaverSelectionProofService.Claims payload(){return new NaverSelectionProofService.Claims(6,"PLACE_SAVE_SELECTION_V6",mode,owner,dataEpoch,context,sourceUrl,sourceBinding,rights,candidates,selectionDigest,issuedAt,expiresAt);}
    static String candidate(String original,SourceAssociation association){
        Objects.requireNonNull(association);
        return association==SourceAssociation.AUTO_SOURCE?original:framed(List.of("pinpop.source-candidate.v7",original,association.name()));
    }
    static String root(UUID owner,UUID epoch,Context context,List<Selected> selections){
        var fields=new ArrayList<>(List.of("pinpop.source-selection-root.v7",owner.toString(),epoch.toString(),context.kind().name(),context.id().toString(),Long.toString(context.revision()),Integer.toString(selections.size())));
        for(var selected:selections)fields.add(selected.candidateSelectionDigest());
        return framed(fields);
    }
    private static String framed(List<String> fields){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            for(String value:fields){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());digest.update(bytes);}
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    @Override public String toString(){return "NaverSourceSelectionClaimsV7[redacted]";}
}
