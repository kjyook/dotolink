package com.pinpop.placeidentity.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;

/** Evidence-bound server metadata. A profile is not evidence that external permission was obtained. */
public record PlaceRightsProfile(Source source,String id,String accountBinding,String appBinding,String evidenceReference,String evidenceDigest,
        Set<Capability> capabilities,List<String> fieldAllowlist,Instant validFrom,Instant validUntil,Instant retentionDeadline,String deletionObligation,
        boolean modelInput,boolean rawPersistence) {
    public PlaceRightsProfile {
        java.util.Objects.requireNonNull(source);text(id,128);text(accountBinding,256);text(appBinding,256);text(evidenceReference,4096);digest(evidenceDigest);text(deletionObligation,4096);
        capabilities=Set.copyOf(capabilities);fieldAllowlist=List.copyOf(fieldAllowlist);
        if(modelInput||rawPersistence||fieldAllowlist.isEmpty()||fieldAllowlist.size()>32||!fieldAllowlist.equals(fieldAllowlist.stream().distinct().sorted().toList())
            ||validFrom==null||validUntil==null||retentionDeadline==null||!validUntil.isAfter(validFrom)||!retentionDeadline.isAfter(validFrom))throw new IllegalArgumentException("invalid rights profile");
        fieldAllowlist.forEach(f->text(f,128));if(!PROJECTION_FIELDS.containsAll(fieldAllowlist))throw new IllegalArgumentException("invalid rights fields");
    }
    public String revisionDigest(){return NeutralSelectionDigests.hash(out->{
        for(var v:List.of("naver-place-rights-revision.v1",source.name(),id,accountBinding,appBinding,evidenceReference,evidenceDigest,validFrom.toString(),validUntil.toString(),retentionDeadline.toString(),deletionObligation))NeutralSelectionDigests.field(out,v);
        var c=capabilities.stream().map(Enum::name).sorted().toList();out.writeInt(c.size());for(var v:c)NeutralSelectionDigests.field(out,v);
        out.writeInt(fieldAllowlist.size());for(var v:fieldAllowlist)NeutralSelectionDigests.field(out,v);out.writeBoolean(false);out.writeBoolean(false);
    });}
    public RightsBinding bind(List<String> fields,Instant now){
        if(now.isBefore(validFrom)||!now.isBefore(validUntil)||!now.isBefore(retentionDeadline)||!fieldAllowlist.containsAll(fields))throw new IllegalArgumentException("place capability unavailable");
        return new RightsBinding(source,id,revisionDigest(),fields,validUntil,retentionDeadline);
    }
    public boolean permits(RightsBinding binding,Set<Capability> required,Instant now,String account,String app){
        return source==binding.source()&&id.equals(binding.rightsProfileId())&&revisionDigest().equals(binding.rightsProfileDigest())
            &&accountBinding.equals(account)&&appBinding.equals(app)&&capabilities.containsAll(required)&&fieldAllowlist.containsAll(binding.effectiveFieldAllowlist())
            &&binding.validUntil().equals(validUntil)&&binding.retentionDeadline().equals(retentionDeadline)&&!now.isBefore(validFrom)&&binding.activeAt(now);
    }
}
