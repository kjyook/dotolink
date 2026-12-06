package com.pinpop.savedplacecourse.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import java.util.Map;
import java.util.Set;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Approved exact caller/target deviations, including the runtime-owned annotation. */
class SavedPlaceCourseArchitectureTest {
    private static final String ROOT="com.pinpop.savedplacecourse.";
    private static final JavaClasses PRODUCTION=new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop");
    private static final Set<String> AUTH_HTTP=Set.of("AuthCookieWriter","AuthProblemWriter","AuthRequestSecurity","AuthSecurityCookies");
    private static final Map<String,Set<String>> DEVIATIONS=Map.of(
        ROOT+"bootstrap.SavedPlaceCourseBootstrapConfiguration",AUTH_HTTP,
        ROOT+"bootstrap.SavedPlaceCourseAuthenticationFilter",AUTH_HTTP,
        ROOT+"bootstrap.SavedPlaceCourseAuthHttpBridge",Set.of("AuthCookieWriter","AuthProblemWriter"));
    @Test void coreStaysFrameworkAndDatabaseIndependent() {
        noClasses().that().resideInAnyPackage(ROOT+"domain..",ROOT+"application..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..","jakarta..","java.sql..","javax.sql..",ROOT+"api..",ROOT+"bootstrap..",ROOT+"infrastructure..").check(PRODUCTION);
    }
    @Test void apiUsesOnlyOwnInputPortsAndNeverOwnsJdbcOrTransactions() {
        noClasses().that().resideInAPackage(ROOT+"api..").should().dependOnClassesThat().resideInAnyPackage(
            ROOT+"domain..",ROOT+"application.service..",ROOT+"application.port.out..",ROOT+"infrastructure..",ROOT+"bootstrap..",
            "java.sql..","javax.sql..","org.springframework.jdbc..","org.springframework.transaction..","com.pinpop.auth..").check(PRODUCTION);
    }
    @Test void infrastructureUsesOwnOutputPortsAndCannotReachApiBootstrapOrApplicationService() {
        noClasses().that().resideInAPackage(ROOT+"infrastructure..").should().dependOnClassesThat().resideInAnyPackage(
            ROOT+"api..",ROOT+"bootstrap..",ROOT+"application.port.in..",ROOT+"application.service..","com.pinpop.auth..").check(PRODUCTION);
    }
    @Test void crossFeatureProjectionUsesOnlyTheNarrowSavedPlaceCardInputPort() {
        PRODUCTION.stream().filter(type -> type.getName().startsWith(ROOT))
            .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
            .filter(edge -> edge.getTargetClass().getName().startsWith("com.pinpop.savedplacecard."))
            .forEach(edge -> assertThat(edge.getTargetClass().getName()).startsWith("com.pinpop.savedplacecard.application.port.in.courseprojection."));
        noClasses().that().resideInAPackage("com.pinpop.savedplacecard..courseprojection..")
            .should().dependOnClassesThat().resideInAPackage("com.pinpop.savedplacecourse..").check(PRODUCTION);
    }
    @Test void authExceptionsStayBoundToTheExactApprovedBootstrapCallersAndTargets() {
        PRODUCTION.stream().filter(type -> type.getName().startsWith(ROOT))
            .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
            .filter(edge -> edge.getTargetClass().getName().startsWith("com.pinpop.auth."))
            .forEach(edge -> {
                String caller=edge.getOriginClass().getName().split("\\$",2)[0],target=edge.getTargetClass().getName();
                boolean allowed=target.startsWith("com.pinpop.auth.application.port.in.session.")&&caller.startsWith(ROOT+"bootstrap.");
                if(target.startsWith("com.pinpop.auth.api.security."))allowed=DEVIATIONS.getOrDefault(caller,Set.of()).contains(edge.getTargetClass().getSimpleName());
                if(target.equals("com.pinpop.auth.bootstrap.security.AuthRuntimeSettings"))allowed=Set.of("SavedPlaceCourseBootstrapConfiguration","SavedPlaceCourseAuthenticationFilter","SavedPlaceCourseGraphActivator","SavedPlaceCourseRuntimeState").contains(edge.getOriginClass().getSimpleName());
                if(target.startsWith("com.pinpop.auth.bootstrap.database.AuthSchemaRequirement"))allowed=caller.equals(ROOT+"bootstrap.database.SavedPlaceCourseSchemaRequirement");
                assertThat(allowed).as("approved exact Auth edge %s",edge).isTrue();
            });
        noClasses().that().resideInAPackage("com.pinpop.auth..").should().dependOnClassesThat().resideInAPackage("com.pinpop.savedplacecourse..").check(PRODUCTION);
    }
    @Test void onlyApprovedConfigurationsUseApiRuntimeAndNoFeatureDependsOnWorkerOrProviders() {
        Set<String> allowed=Set.of(ROOT+"bootstrap.SavedPlaceCourseBootstrapConfiguration",ROOT+"bootstrap.database.SavedPlaceCourseDatabaseBootstrapConfiguration",
            "com.pinpop.savedplacecard.bootstrap.courseprojection.CoursePlaceProjectionBootstrapConfiguration");
        PRODUCTION.stream().filter(type -> type.getName().startsWith(ROOT)||type.getPackageName().contains("courseprojection"))
            .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
            .filter(edge -> edge.getTargetClass().getName().equals("com.pinpop.runtime.bootstrap.ApiRuntime"))
            .forEach(edge -> assertThat(allowed).contains(edge.getOriginClass().getName()));
        noClasses().that().resideInAnyPackage("com.pinpop.savedplacecourse..","com.pinpop.savedplacecard..courseprojection..")
            .should().dependOnClassesThat().resideInAnyPackage("com.pinpop.worker..","com.pinpop.extraction..","com.pinpop.modelinference..","com.pinpop.placeresolution..","org.springframework.amqp..","com.rabbitmq..").check(PRODUCTION);
    }
}
