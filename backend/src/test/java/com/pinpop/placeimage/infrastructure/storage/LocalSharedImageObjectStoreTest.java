package com.pinpop.placeimage.infrastructure.storage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
class LocalSharedImageObjectStoreTest {
    @TempDir Path root;
    final byte[] bytes="RIFF0000WEBPsynthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    final Duration budget=Duration.ofSeconds(1);
    @Test void immutableVersionsSurviveNewAdapterAndOnlyApiCanRead()throws Exception{
        UUID id=UUID.randomUUID();var writer=new LocalSharedImageObjectStore(root.toRealPath(),SharedImageWorkloadCredentials.Role.WORKER_WRITE);String a=writer.put(id,bytes,budget),b=writer.put(id,bytes,budget);assertThat(a).isNotEqualTo(b);
        var reader=new LocalSharedImageObjectStore(root.toRealPath(),SharedImageWorkloadCredentials.Role.API_READ);assertThat(reader.read(id,a,budget)).isEqualTo(bytes);assertThat(reader.read(id,b,budget)).isEqualTo(bytes);
        assertThatThrownBy(()->reader.put(id,bytes,budget)).isInstanceOf(IllegalStateException.class);assertThatThrownBy(()->reader.deleteAllVersions(id,budget)).isInstanceOf(IllegalStateException.class);assertThatThrownBy(()->writer.read(id,a,budget)).isInstanceOf(IllegalStateException.class);
        assertThat(writer.deleteAllVersions(id,budget)).isTrue();assertThatThrownBy(()->reader.read(id,a,budget)).isInstanceOf(IllegalStateException.class);
    }
    @Test void traversalSymlinkAndMalformedObjectsAreRejected()throws Exception{
        var writer=new LocalSharedImageObjectStore(root.toRealPath(),SharedImageWorkloadCredentials.Role.WORKER_WRITE);UUID id=UUID.randomUUID();var outside=Files.createTempDirectory("pinpop-shared-outside-");try{Files.createSymbolicLink(root.resolve(id.toString()),outside);assertThatThrownBy(()->writer.put(id,bytes,budget)).isInstanceOf(IllegalStateException.class);}finally{Files.delete(root.resolve(id.toString()));Files.delete(outside);}
        var reader=new LocalSharedImageObjectStore(root.toRealPath(),SharedImageWorkloadCredentials.Role.API_READ);assertThatThrownBy(()->reader.read(id,"../../outside",budget)).isInstanceOf(IllegalStateException.class);assertThatThrownBy(()->writer.put(id,new byte[1048577],budget)).isInstanceOf(IllegalStateException.class);assertThatThrownBy(()->writer.put(id,bytes,Duration.ZERO)).isInstanceOf(IllegalStateException.class);
        Files.createDirectory(root.resolve(id.toString()));Files.writeString(root.resolve(id.toString()).resolve("unknown"),"keep");assertThatThrownBy(()->writer.deleteAllVersions(id,budget)).isInstanceOf(IllegalStateException.class);assertThat(Files.readString(root.resolve(id.toString()).resolve("unknown"))).isEqualTo("keep");
    }
}
