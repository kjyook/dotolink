package com.pinpop.placeenrichment.bootstrap.local;
import com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentJsonCodec;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import tools.jackson.core.*;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
/** Provider-free strict local compiler, using the exact runtime policy codec. */
public final class SharedLocalConfigCompiler {
    private static final JsonMapper JSON=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxStringLength(8192).maxNumberLength(64).build()).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<PosixFilePermission> MODE=Set.of(PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE);
    public record Compiled(SharedUsePolicy policy,boolean allowRealProviders,String preset){}
    public static Compiled compile(String raw,Instant now){try{
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>65536)throw invalid();var n=JSON.readTree(raw);keys(n,"schemaVersion","preset","overrides","allowRealProviders");
        if(!"pinpop-shared-enrichment-local.v1".equals(n.get("schemaVersion").asString())||!n.get("preset").isString()||!n.get("allowRealProviders").isBoolean())throw invalid();
        String preset=n.get("preset").asString();if(!Set.of("unconfirmed","team-shared-v1").contains(preset))throw invalid();
        JsonNode policy;try(var in=SharedLocalConfigCompiler.class.getResourceAsStream("/place-enrichment/shared-v1/presets/"+preset+".json")){if(in==null)throw invalid();policy=JSON.readTree(in);}
        var overrides=n.get("overrides");if(!overrides.isObject()||!Set.of("localQueryInput","sources").containsAll(overrides.propertyNames()))throw invalid();
        if(overrides.has("localQueryInput"))((ObjectNode)policy).set("localQueryInput",overrides.get("localQueryInput"));
        if(overrides.has("sources")){var sources=overrides.get("sources");if(!sources.isObject()||!Set.of("NAVER_PUBLIC_HTML","TAVILY_WEB").containsAll(sources.propertyNames()))throw invalid();
            for(String source:sources.propertyNames()){var kinds=sources.get(source);if(!kinds.isObject()||kinds.isEmpty()||!Set.of("information","images").containsAll(kinds.propertyNames()))throw invalid();for(String kind:kinds.propertyNames())((ObjectNode)policy.get("sources").get(source)).set(kind,kinds.get(kind));}}
        var codec=new SharedEnrichmentJsonCodec();var parsed=codec.readPolicy(policy.toString());
        var grants=new ArrayList<SharedEnrichmentSourceProfile.Grant>();grants.add(parsed.localQueryInput());for(var source:parsed.sources()){grants.add(source.information());grants.add(source.images());}
        for(var grant:grants)if(grant.retentionLimit()!=null)grant.retentionLimit().deadline(now);
        if(!codec.readPolicy(codec.writePolicy(parsed)).equals(parsed))throw invalid();
        return new Compiled(parsed,n.get("allowRealProviders").booleanValue(),preset);
    }catch(Exception rejected){throw invalid();}}
    public static Compiled read(Path path,Instant now){try{regular(path);return compile(Files.readString(path),now);}catch(Exception rejected){throw invalid();}}
    public static void regular(Path path)throws java.io.IOException{if(Files.isSymbolicLink(path)||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)>65536||!Files.getPosixFilePermissions(path).equals(MODE)||!path.toAbsolutePath().normalize().toRealPath().equals(path.toAbsolutePath().normalize()))throw invalid();}
    public static void atomic(Path path,String text)throws java.io.IOException {
        Path parent=path.toAbsolutePath().normalize().getParent();if(!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)||!parent.toRealPath().equals(parent))throw invalid();if(Files.exists(path,LinkOption.NOFOLLOW_LINKS))regular(path);
        Path temporary=Files.createTempFile(parent,".shared-compile-",".tmp",java.nio.file.attribute.PosixFilePermissions.asFileAttribute(MODE));
        try{Files.writeString(temporary,text);Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temporary);}
    }
    public static void main(String[] args){try{if(args.length!=2)throw invalid();Path input=Path.of(args[0]),output=Path.of(args[1]);var c=read(input,Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));var codec=new SharedEnrichmentJsonCodec();String policy=codec.writePolicy(c.policy());
        atomic(output.resolve("policy.json"),policy+"\n");atomic(output.resolve("compiled.json"),JSON.writeValueAsString(Map.of("schemaVersion","pinpop-shared-enrichment-compiled.v1","policyDigest",c.policy().digest(),"allowRealProviders",c.allowRealProviders(),"preset",c.preset()))+"\n");
        atomic(output.getParent().getParent().resolve(".env.shared-enrichment.local"),"PINPOP_SHARED_PLACE_ENRICHMENT_POLICY="+policy+"\nPINPOP_SHARED_LOCAL_ALLOW_REAL_PROVIDERS="+c.allowRealProviders()+"\n");
        System.out.println("shared-local: configuration valid (provider calls=0)");
    }catch(Exception failure){System.err.println("shared-local: configuration INVALID_INPUT");System.exit(64);}}
    private static void keys(JsonNode n,String... keys){if(n==null||!n.isObject()||n.size()!=keys.length)throw invalid();for(var key:keys)if(!n.has(key))throw invalid();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("shared local configuration INVALID_INPUT");}
}
