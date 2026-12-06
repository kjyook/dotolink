package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Builds historical V6 bytes with the old ordered-root framing, never a production fallback. */
public final class NaverSourceProofTestCodec {
    private NaverSourceProofTestCodec() { }
    public static String legacyCompletedSource(String current,PlaceSaveProofKeyring keys)throws Exception{
        var wire=PlaceSaveProofWireCodec.parse(current);
        byte[] plaintext=PlaceSaveProofWireCodec.decryptForPurpose(wire,keys.key(wire.kid()),NaverSourceSelectionClaimsV7.PURPOSE);
        try{
            var v7=RecoveryJson.convert(RecoveryJson.parse(plaintext),NaverSourceSelectionClaimsV7.class);var c=v7.payload();
            if(v7.associations().stream().anyMatch(a->a!=NaverSelectionProofUseCase.SourceAssociation.AUTO_SOURCE))throw new IllegalArgumentException("requires stable AUTO digests");
            var buffer=new ByteArrayOutputStream();var out=new DataOutputStream(buffer);
            field(out,"ordered-selection-root.v1");out.writeInt(c.candidates().size());for(var candidate:c.candidates())field(out,candidate.candidateSelectionDigest());
            String root=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray()));
            var legacy=new NaverSelectionProofService.Claims(6,"PLACE_SAVE_SELECTION_V6",c.mode(),c.owner(),c.dataEpoch(),c.context(),c.sourceUrl(),c.sourceBinding(),c.rights(),c.candidates(),root,c.issuedAt(),c.expiresAt());
            return new PlaceSaveProofWireCodec(new SecureRandom()).encryptForPurpose(keys.activeKid(),keys.activeKey(),RecoveryJson.encode(legacy,98304),"PLACE_SAVE_SELECTION_V6");
        }finally{Arrays.fill(plaintext,(byte)0);}
    }
    private static void field(DataOutputStream out,String value)throws IOException{byte[] bytes=value.getBytes(StandardCharsets.UTF_8);out.writeInt(bytes.length);out.write(bytes);}
}
