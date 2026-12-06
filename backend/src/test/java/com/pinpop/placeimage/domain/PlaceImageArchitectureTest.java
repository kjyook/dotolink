package com.pinpop.placeimage.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** ADR 0005: public use-case projections do not become persistence adapter contracts. */
class PlaceImageArchitectureTest {
    private static final String ROOT = "com.pinpop.placeimage.";
    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.placeimage");

    @Test void applicationAndDomainRemainFreeOfFrameworkAndVendorImplementations() {
        noClasses().that().resideInAnyPackage(ROOT + "domain..", ROOT + "application..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "software.amazon..",
                "org.apache..", "java.sql..", "javax.sql..", ROOT + "infrastructure..", ROOT + "bootstrap..")
            .check(PRODUCTION);
    }

    @Test void inboundContractsExposeOnlyJdkAndTheirOwnPublicBoundary() {
        PRODUCTION.stream().filter(type -> type.getPackageName().startsWith(ROOT + "application.port.in"))
            .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
            .filter(edge -> !edge.getTargetClass().getBaseComponentType().isPrimitive())
            .forEach(edge -> assertThat(edge.getTargetClass().getBaseComponentType().getName())
                .matches("(?:java\\..*|com\\.pinpop\\.placeimage\\.application\\.port\\.in\\..*)"));
    }

    @Test void infrastructureAndOutboundPortsDoNotReachInboundContractsOrServices() {
        noClasses().that().resideInAnyPackage(ROOT + "infrastructure..", ROOT + "application.port.out..")
            .should().dependOnClassesThat().resideInAnyPackage(ROOT + "application.port.in..",
                ROOT + "application.service..", ROOT + "bootstrap..", ROOT + "worker..", ROOT + "api..", "org.springframework.transaction..")
            .check(PRODUCTION);
    }
}
