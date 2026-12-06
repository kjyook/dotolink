package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import tools.jackson.databind.ObjectMapper;
import static com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;

/** Original compose+verify, no card/visit/reward writes; only a digest leaves the private request. */
final class ComparisonProofHandoff implements NaverSelectionProofUseCase {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final NaverSelectionProofUseCase original;
    private final ComparisonDirectory directory;
    private final ComparisonChannel channel;
    private final Path path;
    private final String campaign,armId,epoch;
    private final long generation;
    ComparisonProofHandoff(NaverSelectionProofUseCase original,ComparisonDirectory directory,ComparisonChannel channel,
            Path path,String campaign,String armId,String epoch,long generation)throws IOException{
        this.original=original;this.directory=directory;this.channel=channel;this.path=privateDirectory(path);
        this.campaign=campaign;this.armId=armId;this.epoch=epoch;this.generation=generation;
    }
    @Override public boolean available(){return original.available();}
    @Override public Issued issue(Inventory inventory,long deadline){return original.issue(inventory,deadline);}
    @Override public Verified verify(UUID owner,String token,List<String> ids,long deadline){return original.verify(owner,token,ids,deadline);}
    @Override public Issued compose(Command command){
        Issued result=original.compose(command);
        if(command.selectionContext().kind()!=ContextKind.SOURCE_RESULT)throw invalid();
        Verified verified=original.verify(command.owner(),result.saveProof(),result.selectedCandidateIds(),command.deadlineNanos());
        var context=command.selectionContext();var row=directory.row(context.id());
        if(!row.owner().equals(command.owner())||!verified.owner().equals(command.owner())||!verified.dataEpoch().toString().equals(epoch)
                ||!verified.context().equals(context)||verified.sourceBinding()==null||!verified.sourceBinding().jobId().equals(context.id())
                ||verified.sourceBinding().resultRevision()!=context.revision()||!Objects.equals(command.sourceUrl(),verified.sourceUrl())
                ||!verified.selections().stream().map(s->s.observation().candidateId()).toList().equals(result.selectedCandidateIds())
                ||verified.selections().size()!=command.selections().size()||!verified.expiresAt().isAfter(java.time.Instant.now()))throw invalid();
        var selections=new ArrayList<Map<String,Object>>();var publicIds=new ArrayList<String>();
        for(int i=0;i<verified.selections().size();i++){
            var selected=verified.selections().get(i);var observed=selected.observation();var sent=command.selections().get(i);
            if(!Objects.equals(observed.sourceEntryId(),sent.sourceEntryId())||!"AUTO".equals(sent.origin())||selected.identityChoice()!=null)throw invalid();
            requireServicePolicy(observed.rightsBindings());
            var content=observed.observation().content();var tuple=NaverPublicPlaceIdentity.fromProjection(content.name(),content.roadAddress(),content.lotAddress());
            if(tuple.publicId().value().version()!=5||observed.exactPlaceId()!=null&&observed.exactPlaceId().version()!=4
                    ||observed.exactCardId()!=null&&observed.exactCardId().version()!=4)throw invalid();
            publicIds.add(tuple.publicId().value().toString());
            var selection=new LinkedHashMap<String,Object>();selection.put("candidateId",observed.candidateId());selection.put("sourceEntryId",observed.sourceEntryId());selection.put("origin","AUTO");selections.add(selection);
        }
        var binding=new LinkedHashMap<String,Object>();binding.put("profile","NAVER_V1");binding.put("placeContract","neutral-v2");
        binding.put("resultSchema","instagram-place-candidate-resolution.v6");binding.put("selectionSchema","extraction-job-selection.v4");
        binding.put("purpose","PLACE_SAVE_SELECTION_V6");binding.put("ownerEpochSha256",sha((command.owner()+":"+epoch).getBytes(StandardCharsets.UTF_8)));
        binding.put("correlation",context.id().toString());binding.put("sourceIndex",row.sourceIndex());binding.put("resultRevision",context.revision());
        binding.put("sourceEntryCount",selections.stream().map(s->s.get("sourceEntryId")).distinct().count());binding.put("signatureVerified",true);
        binding.put("publicUuidScheme","NAVER_LOCAL_PUBLIC_V1");binding.put("internalUuidScheme","UUIDv4");
        try{
            String digest=digest(campaign,armId,Long.toString(generation),Integer.toString(row.sequence()),command.owner().toString(),epoch,
                    context.id().toString(),Long.toString(context.revision()),result.saveProof(),JSON.writeValueAsString(selections),JSON.writeValueAsString(publicIds));
            ComparisonRuntimeObservations.write(path.resolve("proof-"+armId+"-"+row.sequence()+".json"),Map.of("version",3,"campaign",campaign,
                "generation",generation,"jobSeq",row.sequence(),"eligible",true,"proof","valid","digest",digest,"binding",binding,"publicPlaceIds",publicIds),false);
            channel.send("JOB_END",Map.of("jobSeq",row.sequence(),"proof","valid","eligible",true));
        }catch(Exception failure){throw new IllegalStateException("comparison independent proof evidence unavailable");}
        return result;
    }
    static void requireServicePolicy(List<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Binding> bindings){
        if(bindings==null||bindings.isEmpty())throw invalid();
        for(var binding:bindings){
            var value=new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(
                com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(binding.source().name()),
                binding.rightsProfileId(),binding.rightsProfileDigest(),binding.effectiveFieldAllowlist(),binding.validUntil(),binding.retentionDeadline());
            if(!com.pinpop.placeidentity.application.port.in.NaverServicePolicy.permits(value))throw invalid();
        }
    }
    static Path privateDirectory(Path path)throws IOException{
        var st=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        var owner=path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
        if(!path.isAbsolute()||!path.toRealPath().equals(path)||!st.isDirectory()||!st.owner().equals(owner)
                ||!st.permissions().equals(PosixFilePermissions.fromString("rwx------")))throw new IOException("comparison private directory differs");return path;
    }
    private static String digest(String... values)throws Exception{
        var hash=MessageDigest.getInstance("SHA-256");var prefix="pinpop-w5-result-proof-v3";
        for(String value:java.util.stream.Stream.concat(java.util.stream.Stream.of(prefix),Arrays.stream(values)).toList()){
            var bytes=value.getBytes(StandardCharsets.UTF_8);hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());hash.update(bytes);
        }return HexFormat.of().formatHex(hash.digest());
    }
    private static String sha(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw invalid();}}
    private static IllegalStateException invalid(){return new IllegalStateException("comparison independent Naver proof differs");}
}
