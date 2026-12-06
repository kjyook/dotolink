package com.pinpop.placeenrichment.infrastructure.persistence;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class OperatorEnrichmentPersistenceArchitectureTest {
    @Test
    void storageDoesNotOwnHttpResultsOrStartTransactions() {
        var classes = new ClassFileImporter().importClasses(
                OperatorEnrichmentStore.class, OperatorEnrichmentStore.Attempt.class,
                OperatorEnrichmentStore.Request.class, OperatorEnrichmentStore.Receipt.class,
                OperatorEnrichmentStore.StoredAccepted.class, OperatorEnrichmentStore.Transactions.class,
                JdbcOperatorEnrichmentStore.class);
        noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pinpop.placeenrichment.application.port.in..",
                        "com.pinpop.placeenrichment.api..",
                        "com.pinpop.placeenrichment.bootstrap..",
                        "org.springframework.transaction..")
                .check(classes);
        noClasses()
                .should().dependOnClassesThat().haveFullyQualifiedName(JdbcSharedEnrichmentStore.class.getName())
                .check(classes);
    }
}
