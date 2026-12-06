package com.pinpop.placeimage.infrastructure.storage;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

class S3ImageObjectStoreTest {
    private static final String KEY = "place-images/v1/123e4567-e89b-42d3-a456-426614174000.webp";

    @Test void writesOnlyOpaqueKeyBytesAndFixedDeliveryMetadataWithinRemainingBudget() throws Exception {
        var client = mock(S3Client.class);
        var store = new S3ImageObjectStore(client, "pinpop-test-place-images");
        byte[] image = "synthetic-webp-bytes".getBytes(StandardCharsets.UTF_8);
        var remaining = Duration.ofMillis(734);
        store.put(KEY, image, remaining);
        var request = ArgumentCaptor.forClass(PutObjectRequest.class);
        var body = ArgumentCaptor.forClass(RequestBody.class);
        verify(client).putObject(request.capture(), body.capture());
        verifyNoMoreInteractions(client);
        assertThat(request.getValue().bucket()).isEqualTo("pinpop-test-place-images");
        assertThat(request.getValue().key()).isEqualTo(KEY);
        assertThat(request.getValue().contentType()).isEqualTo("image/webp");
        assertThat(request.getValue().cacheControl()).isEqualTo("public, max-age=31536000, immutable");
        assertThat(request.getValue().metadata()).isEmpty();
        assertThat(request.getValue().websiteRedirectLocation()).isNull();
        assertThat(request.getValue().overrideConfiguration().orElseThrow().apiCallTimeout()).contains(remaining);
        assertThat(request.getValue().overrideConfiguration().orElseThrow().apiCallAttemptTimeout()).contains(remaining);
        try (var stream = body.getValue().contentStreamProvider().newStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(image);
        }
    }

    @Test void foreignKeysOversizedBytesAndExpiredBudgetDoNotCallStorage() {
        var client = mock(S3Client.class);
        var store = new S3ImageObjectStore(client, "pinpop-test-place-images");
        for (String key : new String[]{"releases/private.webp", "place-images/v1/../../private.webp", "https://fixture.invalid/token/private.webp"}) {
            assertThatThrownBy(() -> store.put(key, new byte[]{1}, Duration.ofSeconds(1)))
                .isInstanceOf(ImageFailure.class).hasMessage("STORAGE").hasNoCause();
        }
        assertThatThrownBy(() -> store.put(KEY, new byte[1024 * 1024 + 1], Duration.ofSeconds(1))).hasMessage("STORAGE");
        assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ZERO)).hasMessage("TIMEOUT");
        verifyNoInteractions(client);
    }

    @Test void sdkFailureCannotRetainOrExposeAnUpstreamPrivateMessage() {
        var client = mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
            .thenThrow(new IllegalStateException("https://fixture.invalid/private-token?signature=synthetic-secret"));
        var store = new S3ImageObjectStore(client, "pinpop-test-place-images");
        assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1)))
            .isInstanceOf(ImageFailure.class).hasMessage("STORAGE").hasNoCause();
    }
}
