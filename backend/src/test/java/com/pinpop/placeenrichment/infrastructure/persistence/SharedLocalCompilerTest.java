package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.bootstrap.local.SharedLocalConfigCompiler;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class SharedLocalCompilerTest {
    final Instant now=Instant.parse("2026-10-22T00:00:00Z");
    final String input="{\"schemaVersion\":\"pinpop-shared-enrichment-local.v1\",\"preset\":\"team-shared-v1\",\"overrides\":{},\"allowRealProviders\":false}";
    @Test void registeredTeamPresetRoundTripsThroughTheProductionParser(){var result=SharedLocalConfigCompiler.compile(input,now);assertThat(result.allowRealProviders()).isFalse();assertThat(result.policy().localQueryInput().useUntil()).isNull();assertThat(result.policy().sources()).hasSize(2);var codec=new SharedEnrichmentJsonCodec();assertThat(codec.readPolicy(codec.writePolicy(result.policy()))).isEqualTo(result.policy());}
    @Test void malformedOrEscapingConfigurationNeverBecomesEnabled(){for(String bad:java.util.List.of(input+"{}",input.replace("team-shared-v1","../../outside"),input.replace("false","\"false\""),input.replace("\"overrides\":{}","\"overrides\":{\"evidenceDigest\":\"fake\"}"),input.replace("\"preset\":","\"preset\":\"unconfirmed\",\"preset\":")))assertThatThrownBy(()->SharedLocalConfigCompiler.compile(bad,now)).isInstanceOf(IllegalArgumentException.class);}
    @Test void canonicalUtcAndActualAgeMustFitTheSourceUseTime(){var codec=new SharedEnrichmentJsonCodec();String policy=codec.writePolicy(SharedLocalConfigCompiler.compile(input,now).policy());assertThatThrownBy(()->codec.readPolicy(policy.replace("\"useUntil\":null","\"useUntil\":\"2026-12-31T23:59:60Z\""))).isInstanceOf(IllegalArgumentException.class);
        String finite=input.replace("\"overrides\":{}","\"overrides\":{\"localQueryInput\":{\"use\":\"ENABLED\",\"useUntil\":null,\"retentionLimit\":{\"mode\":\"MAX_AGE\",\"seconds\":253402300799}}}");assertThatThrownBy(()->SharedLocalConfigCompiler.compile(finite,now)).isInstanceOf(IllegalArgumentException.class);}
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    @Test void privateFilesRoundTripAndRejectSymlinksOrOverlyBroadPermissions()throws Exception{
        var root=directory.toRealPath();var output=java.nio.file.Files.createDirectories(root.resolve("secrets/shared-enrichment"));var config=output.resolve("local-config.json");SharedLocalConfigCompiler.atomic(config,input);var value=SharedLocalConfigCompiler.read(config,now);assertThat(value.policy().sources()).hasSize(2);
        SharedLocalConfigCompiler.main(new String[]{config.toString(),output.toString()});for(var file:java.util.List.of(config,output.resolve("policy.json"),output.resolve("compiled.json"),root.resolve(".env.shared-enrichment.local")))SharedLocalConfigCompiler.regular(file);
        assertThat(new SharedEnrichmentJsonCodec().readPolicy(java.nio.file.Files.readString(output.resolve("policy.json")))).isEqualTo(value.policy());
        var link=output.resolve("linked.json");java.nio.file.Files.createSymbolicLink(link,config);assertThatThrownBy(()->SharedLocalConfigCompiler.read(link,now)).isInstanceOf(Exception.class);
        java.nio.file.Files.setPosixFilePermissions(config,java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));assertThatThrownBy(()->SharedLocalConfigCompiler.read(config,now)).isInstanceOf(Exception.class);
    }

}
