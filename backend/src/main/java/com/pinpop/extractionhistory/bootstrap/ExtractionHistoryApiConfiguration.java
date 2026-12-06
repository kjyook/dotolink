package com.pinpop.extractionhistory.bootstrap;

import com.pinpop.extractionhistory.api.ExtractionHistoryController;
import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory;
import com.pinpop.extractionhistory.application.port.out.HistoryReadTransaction;
import com.pinpop.extractionhistory.application.service.ExtractionHistory;
import com.pinpop.extractionhistory.application.service.HistoryCursor;
import com.pinpop.extractionjob.application.port.in.ExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.port.in.ReadRecentPostExtractions;
import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(ExtractionHistoryController.class)
public class ExtractionHistoryApiConfiguration {
    private static final int TIMEOUT_SECONDS = 2;

    @Bean
    ReadExtractionHistory extractionHistory(ObjectProvider<JdbcTransactionManager> managers,
            ObjectProvider<NeutralPlaceAccessUseCase> access, ObjectProvider<ReadTikTokAdmissionUseCase> tiktok,
            ObjectProvider<ExtractionHistoryCursorSigner> signing, ObjectProvider<ReadRecentPostExtractions> recent,
            ObjectProvider<ReadSavedPostHistory> saved) {
        return new ExtractionHistory(transaction(managers), access::getIfAvailable, tiktok::getIfAvailable, () -> {
            var signer = signing.getIfAvailable();
            return signer == null ? null : new HistoryCursor(signer);
        }, recent::getIfAvailable, saved::getIfAvailable);
    }

    private static HistoryReadTransaction transaction(ObjectProvider<JdbcTransactionManager> managers) {
        return new HistoryReadTransaction() {
            @Override
            public <T> T read(LongFunction<T> operation) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
                var manager = managers.getIfAvailable();
                if (manager == null) throw new Unavailable();
                var transaction = new TransactionTemplate(manager);
                transaction.setReadOnly(true);
                transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                transaction.setTimeout(TIMEOUT_SECONDS);
                try {
                    return transaction.execute(ignored -> {
                        T result = operation.apply(deadline);
                        if (System.nanoTime() - deadline >= 0) throw new Unavailable();
                        return result;
                    });
                } catch (DataAccessException | TransactionException failure) {
                    throw new Unavailable();
                }
            }
        };
    }
}
