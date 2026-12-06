package com.pinpop.recommendation;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.*;

class RecommendationArchitectureTest {
    private static final com.tngtech.archunit.core.domain.JavaClasses CLASSES=new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.recommendation");
    @Test void sourceOwnsPreparationAndRecommendationNeverReadsEnrichmentOrOtherFeatureInternals(){
        noClasses().should().dependOnClassesThat().resideInAnyPackage("com.pinpop.placeenrichment..","com.pinpop.placeidentity..","com.pinpop.savedplacecard..").check(CLASSES);
        classes().that().resideInAPackage("..recommendation.application.port.in..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..","..recommendation.application.port.in..").check(CLASSES);
    }
    @Test void domainAndApplicationStayIndependentOfFrameworksAndAdapters(){
        classes().that().resideInAPackage("..recommendation.domain..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..","..recommendation.domain..").check(CLASSES);
        classes().that().resideInAPackage("..recommendation.application..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..","..recommendation.application..","..recommendation.domain..").check(CLASSES);
        noClasses().that().resideInAPackage("..recommendation.infrastructure..")
                .should().dependOnClassesThat().resideInAnyPackage("..recommendation.application.service..","..recommendation.bootstrap..").check(CLASSES);
    }
}
