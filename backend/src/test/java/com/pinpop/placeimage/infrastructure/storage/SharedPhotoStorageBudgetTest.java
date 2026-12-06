package com.pinpop.placeimage.infrastructure.storage;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class SharedPhotoStorageBudgetTest {
    @Test void workerPutGetsThirtySecondsButApiAndCleanupKeepFiveSeconds(){
        var credentials=StaticCredentialsProvider.create(AwsBasicCredentials.create("synthetic-key","synthetic-secret"));
        var client=mock(S3Client.class);byte[] bytes="RIFF0000WEBPfixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        when(client.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenReturn(PutObjectResponse.builder().versionId("version").build());
        when(client.listObjectVersions(any(ListObjectVersionsRequest.class))).thenReturn(ListObjectVersionsResponse.builder().isTruncated(false).build());
        when(client.getObject(any(GetObjectRequest.class))).thenAnswer(call->new ResponseInputStream<>(GetObjectResponse.builder().contentLength((long)bytes.length).contentType("image/webp").build(),new ByteArrayInputStream(bytes)));
        try(var worker=new S3SharedImageObjectStore(client,"fixture-bucket",SharedImageWorkloadCredentials.Role.WORKER_WRITE,credentials);
            var api=new S3SharedImageObjectStore(client,"fixture-bucket",SharedImageWorkloadCredentials.Role.API_READ,credentials)){
            UUID id=UUID.randomUUID();
            for(int seconds:new int[]{60,2}){
                worker.put(id,bytes,Duration.ofSeconds(seconds));api.read(id,"version",Duration.ofSeconds(seconds));assertThat(worker.deleteAllVersions(id,Duration.ofSeconds(seconds))).isTrue();
            }
            var puts=org.mockito.ArgumentCaptor.forClass(PutObjectRequest.class);verify(client,times(2)).putObject(puts.capture(),any(RequestBody.class));
            var gets=org.mockito.ArgumentCaptor.forClass(GetObjectRequest.class);verify(client,times(2)).getObject(gets.capture());
            var lists=org.mockito.ArgumentCaptor.forClass(ListObjectVersionsRequest.class);verify(client,times(2)).listObjectVersions(lists.capture());
            assertThat(puts.getAllValues()).extracting(r->r.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow()).containsExactly(Duration.ofSeconds(30),Duration.ofSeconds(2));
            assertThat(puts.getAllValues()).extracting(r->r.overrideConfiguration().orElseThrow().apiCallAttemptTimeout().orElseThrow()).containsExactly(Duration.ofSeconds(30),Duration.ofSeconds(2));
            assertThat(gets.getAllValues()).extracting(r->r.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow()).containsExactly(Duration.ofSeconds(5),Duration.ofSeconds(2));
            assertThat(lists.getAllValues()).extracting(r->r.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow()).containsExactly(Duration.ofSeconds(5),Duration.ofSeconds(2));
        }
    }
}
