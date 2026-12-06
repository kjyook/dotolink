package com.pinpop.placeimage.infrastructure.storage;
import java.nio.file.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
class SharedImageWorkloadCredentialsTest {
 @TempDir Path directory;
 private String binding(String role,String key,String token,String expiry){return "{\"schemaVersion\":\"shared-image-workload.v1\",\"role\":\""+role+"\",\"bindingRevision\":\"synthetic-1\",\"accessKeyId\":\""+key+"\",\"secretAccessKey\":\"synthetic-secret-000000000000000000000000\",\"sessionToken\":"+token+",\"expiresAt\":"+expiry+"}";}
 @Test void strictSchemaRotationAndExpiryNeverFallBackToLastBinding()throws Exception{
  Path file=directory.resolve("binding.json");Clock clock=Clock.fixed(Instant.parse("2026-10-22T00:00:00Z"),ZoneOffset.UTC);
  var provider=new SharedImageWorkloadCredentials(file,SharedImageWorkloadCredentials.Role.API_READ,clock);
  String valid=binding("API_READ","SYNTHETICACCESSKEY1","null","null");Files.writeString(file,valid);assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("SYNTHETICACCESSKEY1");
  String rotated=binding("API_READ","SYNTHETICACCESSKEY2","\"synthetic-session\"","\"2026-10-22T01:00:00Z\"");Path next=directory.resolve("next.json");Files.writeString(next,rotated);Files.move(next,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
  assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("SYNTHETICACCESSKEY2");
  for(String bad:new String[]{valid.replace("API_READ","WORKER_WRITE"),valid.replace("\"role\":","\"role\":\"API_READ\",\"role\":"),valid.replace("\"bindingRevision\":","\"extra\":true,\"bindingRevision\":"),rotated.replace("01:00:00Z","00:00:05Z"),rotated.replace("01:00:00Z","01:00:00.001Z"),rotated.replace("01:00:00Z","01:00:00+00:00"),valid.replace("\"sessionToken\":null","\"sessionToken\":\"session\""),valid+" ".repeat(8192)}){
   Files.writeString(file,bad);assertThatThrownBy(provider::resolveCredentials).hasMessage("shared image workload binding unavailable").hasNoCause();
  }
  Files.delete(file);assertThatThrownBy(provider::resolveCredentials).hasNoCause();Files.writeString(next,valid);Files.createSymbolicLink(file,next);assertThatThrownBy(provider::resolveCredentials).hasNoCause();
 }
}
