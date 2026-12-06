package com.pinpop.placeimage.infrastructure.storage;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import software.amazon.awssdk.auth.credentials.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
/** Atomically replaced workload file; no environment, instance-profile or default-chain fallback. */
public final class SharedImageWorkloadCredentials implements AwsCredentialsProvider {
    public enum Role { API_READ,WORKER_WRITE }
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final Path path;private final Role role;private final Clock clock;
    public SharedImageWorkloadCredentials(Path path,Role role,Clock clock){
        if(path==null||!path.isAbsolute())throw new IllegalArgumentException("workload binding unavailable");
        this.path=path;this.role=Objects.requireNonNull(role);this.clock=Objects.requireNonNull(clock);
    }
    public AwsCredentials resolveCredentials(){
        try{
            if(Files.isSymbolicLink(path)||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw invalid();
            byte[] bytes;try(var stream=Files.newInputStream(path)){bytes=stream.readNBytes(8193);}
            if(bytes.length>8192)throw invalid();
            var root=JSON.readTree(bytes);
            if(!root.isObject()||!new HashSet<>(root.propertyNames()).equals(Set.of("schemaVersion","role","bindingRevision","accessKeyId","secretAccessKey","sessionToken","expiresAt")) ||
                !"shared-image-workload.v1".equals(text(root,"schemaVersion"))||!role.name().equals(text(root,"role")))throw invalid();
            String revision=text(root,"bindingRevision");if(!revision.matches("[A-Za-z0-9._-]{1,128}"))throw invalid();
            String key=text(root,"accessKeyId"),secret=text(root,"secretAccessKey");
            if(!key.matches("[A-Z0-9]{16,128}")||secret.length()<20||secret.length()>256||secret.chars().anyMatch(Character::isWhitespace))throw invalid();
            boolean temporary=!root.get("sessionToken").isNull();
            if(temporary!=!root.get("expiresAt").isNull())throw invalid();
            if(!temporary)return AwsBasicCredentials.create(key,secret);
            String token=text(root,"sessionToken");if(token.length()<1||token.length()>4096)throw invalid();
            String stamp=text(root,"expiresAt");
            if(!stamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"))throw invalid();
            Instant expires=Instant.parse(stamp);
            if(!clock.instant().plusSeconds(5).isBefore(expires))throw invalid();
            return AwsSessionCredentials.create(key,secret,token);
        }catch(Exception failure){throw invalid();}
    }
    private static String text(JsonNode root,String field){var n=root.get(field);if(n==null||!n.isString())throw invalid();return n.asString();}
    private static IllegalStateException invalid(){return new IllegalStateException("shared image workload binding unavailable");}
    @Override public String toString(){return "SharedImageWorkloadCredentials[redacted]";}
}
