package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.service.PlaceImageService;
import com.pinpop.placeimage.bootstrap.database.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.persistence.JdbcImageRepository;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Same transactional resources for the production S3 binding and a test-only filesystem binding. */
final class PlaceImageWorkerFactory {
    private PlaceImageWorkerFactory() { }
    static PlaceImageWorkerRuntime create(JdbcClient database, JdbcTransactionManager manager, ProcessImageCodec codec,
            ImageObjectStore store, AutoCloseable storageResource, ImageCollectionObserver observer) {
        return create(database, manager, codec, store, storageResource, observer, codec::fetchAndEncodeNaverDirect);
    }
    static PlaceImageWorkerRuntime create(JdbcClient database, JdbcTransactionManager manager, ProcessImageCodec codec,
            ImageObjectStore store, AutoCloseable storageResource, ImageCollectionObserver observer, ImageAssetProcessor neutralProcessor) {
        Objects.requireNonNull(database); Objects.requireNonNull(manager); Objects.requireNonNull(codec);
        Objects.requireNonNull(storageResource); Objects.requireNonNull(observer); Objects.requireNonNull(neutralProcessor);
        var uploads = new BoundedImageObjectStore(store);
        try {
            var repository = new TransactionalImageRepository(new JdbcImageRepository(database), manager);
            var service = new PlaceImageService(repository, codec, uploads, observer);
            return new PlaceImageWorkerRuntime(service,
                new BoundedImageReadiness(new ImageDatabaseReadiness(database), manager), codec,
                () -> { uploads.close(); storageResource.close(); }, new NeutralImageCollectionAdapter.Resources(neutralProcessor, uploads));
        } catch (RuntimeException | LinkageError failure) { uploads.close(); throw failure; }
    }
}
