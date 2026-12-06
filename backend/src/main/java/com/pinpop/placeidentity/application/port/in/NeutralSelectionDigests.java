package com.pinpop.placeidentity.application.port.in;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;

/** Length-framed, versioned canonical bytes. Candidate keys do not contain batch order or proof expiry. */
public final class NeutralSelectionDigests {
    private NeutralSelectionDigests() {}
    public static String candidate(Selection selection) {
        return hash(out->{
            field(out,"candidate-selection-digest.v1");field(out,selection.ownerId().toString());field(out,selection.dataEpoch().toString());
            field(out,selection.context().kind().name());field(out,selection.context().id().toString());field(out,Long.toString(selection.context().revision()));
            field(out,selection.candidateId());field(out,selection.sourceEntryId());field(out,selection.observationDigest());field(out,selection.identitySelection().name());field(out,selection.regionMatch().name());field(out,selection.floorMatch().name());field(out,selection.unitMatch().name());field(out,selection.identityOptionsSnapshotDigest());
            if(selection.identityChoice() instanceof Existing e){field(out,"EXISTING");field(out,e.placeId().toString());field(out,e.cardId().toString());field(out,Long.toString(e.expectedRevision()));}
            else field(out,selection.identityChoice() instanceof NewPlace?"NEW":null);
            var rights=selection.rightsBindings().stream().sorted(java.util.Comparator.comparing(b->b.source().name())).toList();
            out.writeInt(rights.size());
            for(var b:rights){field(out,b.source().name());field(out,b.rightsProfileId());field(out,b.rightsProfileDigest());out.writeInt(b.effectiveFieldAllowlist().size());for(var v:b.effectiveFieldAllowlist())field(out,v);field(out,b.validUntil().toString());field(out,b.retentionDeadline().toString());}
        });
    }
    public static String root(Composition composition) {
        return hash(out->{field(out,"ordered-selection-root.v1");out.writeInt(composition.selections().size());for(var s:composition.selections())field(out,candidate(s));});
    }
    static String hash(Writer writer){
        try {var bytes=new ByteArrayOutputStream();try(var out=new DataOutputStream(bytes)){writer.write(out);}return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));}
        catch(java.io.IOException|java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("neutral digest unavailable");}
    }
    static void field(DataOutputStream out,String value)throws java.io.IOException{if(value==null){out.writeInt(-1);return;}var b=value.getBytes(StandardCharsets.UTF_8);out.writeInt(b.length);out.write(b);}
    interface Writer{void write(DataOutputStream out)throws java.io.IOException;}
}
