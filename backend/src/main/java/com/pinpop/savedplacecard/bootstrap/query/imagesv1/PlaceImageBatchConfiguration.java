package com.pinpop.savedplacecard.bootstrap.query.imagesv1;

import java.util.function.Supplier;
import com.pinpop.placeimage.application.port.in.PlaceImageQueryUseCase;
import com.pinpop.placeimage.application.port.in.PlaceImageReadiness;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryPlaceImagesUseCase;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageReadTransaction;
import com.pinpop.savedplacecard.application.service.query.imagesv1.PlaceImageBatchQueryService;
import com.pinpop.savedplacecard.infrastructure.query.imagesv1.JdbcPlaceImageOwnerReader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
@Import(PlaceImageBatchController.class)
public class PlaceImageBatchConfiguration {
    @Bean com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase queryNeutralPlaceImagesUseCase(
            Environment environment,ObjectProvider<JdbcClient> jdbc,ObjectProvider<JdbcTransactionManager> managers,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase> access,
            ObjectProvider<com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase> enrichment){
        var client=jdbc.getIfAvailable();var manager=managers.getIfAvailable();
        if(client==null||manager==null)return (query,neutral)->com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryNeutralPlaceImagesUseCase.Rejected.UNAVAILABLE;
        return new com.pinpop.savedplacecard.application.service.neutral.QueryNeutralPlaceImagesService(
            new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(manager),
            new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore(client),access.getIfAvailable(),enrichment.getIfAvailable(),environment.getProperty("pinpop.place-images.public-origin",""));
    }
    @Bean QueryPlaceImagesUseCase queryPlaceImagesUseCase(Environment environment,
            ObjectProvider<JdbcClient> jdbc, ObjectProvider<JdbcTransactionManager> managers,
            ObjectProvider<PlaceImageQueryUseCase> images, ObjectProvider<PlaceImageReadiness> readiness) {
        if (!environment.getProperty("pinpop.place-images.query-enabled", Boolean.class, false))
            return query -> PlaceImageBatch.Rejected.UNAVAILABLE;
        String origin;
        try { origin = PlaceImageBatch.origin(environment.getProperty("pinpop.place-images.public-origin", "")); }
        catch (IllegalArgumentException failure) { return query -> PlaceImageBatch.Rejected.UNAVAILABLE; }
        JdbcClient client = jdbc.getIfAvailable();
        JdbcTransactionManager manager = managers.getIfAvailable();
        PlaceImageQueryUseCase reader = images.getIfAvailable();
        PlaceImageReadiness ready = readiness.getIfAvailable();
        if (client == null || manager == null || reader == null || ready == null)
            return query -> PlaceImageBatch.Rejected.UNAVAILABLE;
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setReadOnly(true);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        template.setTimeout(2);
        PlaceImageReadTransaction transaction = new PlaceImageReadTransaction() {
            @Override public <T> T read(Supplier<T> action) { return template.execute(status -> action.get()); }
        };
        return new PlaceImageBatchQueryService(new JdbcPlaceImageOwnerReader(client), reader, transaction, ready::isReady, origin);
    }
}
