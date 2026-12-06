package com.pinpop.placeimage.infrastructure.storage;

import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.domain.ImageLimits;
import java.time.Duration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/** Only the dedicated opaque namespace is writable. No source URL or provider metadata is sent. */
public final class S3ImageObjectStore implements ImageObjectStore {
    private final S3Client client;
    private final String bucket;
    public S3ImageObjectStore(S3Client client, String bucket) {
        this.client = java.util.Objects.requireNonNull(client);
        if (bucket == null || !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")) throw new IllegalArgumentException("IMAGE_BUCKET");
        this.bucket = bucket;
    }
    @Override public void put(String key, byte[] webp, Duration remaining) {
        if (key == null || !key.matches("place-images/v1/[0-9a-f-]{36}\\.webp") || webp == null
                || webp.length == 0 || webp.length > ImageLimits.OUTPUT_BYTES) throw new ImageFailure(ImageFailure.Reason.STORAGE);
        if (remaining == null || remaining.isZero() || remaining.isNegative()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("image/webp")
                    .cacheControl("public, max-age=31536000, immutable")
                    .overrideConfiguration(c -> c.apiCallTimeout(remaining).apiCallAttemptTimeout(remaining))
                    .build(), RequestBody.fromBytes(webp));
        } catch (RuntimeException failure) { throw new ImageFailure(ImageFailure.Reason.STORAGE); }
    }
}
