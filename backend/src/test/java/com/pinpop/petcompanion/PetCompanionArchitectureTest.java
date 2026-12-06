package com.pinpop.petcompanion;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.Test;

/** ADR0005 layers; cross-feature edges only to approved inbound ports; never a ledger implementation or JDBC. */
class PetCompanionArchitectureTest {
    static final List<String> PORTS = List.of("com.pinpop.modelinference.application.port.in.", "com.pinpop.myhome.application.port.in.pet.",
        "com.pinpop.paidadmission.application.port.in.", "com.pinpop.providerconcurrency.application.port.in.");

    @Test void dependenciesStayWithinTheirApprovedLayer() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.petcompanion");
        assertThat(classes).isNotEmpty();
        for (var source : classes) for (var edge : source.getDirectDependenciesFromSelf()) {
            String from = source.getPackageName().substring("com.pinpop.petcompanion".length());
            String target = edge.getTargetClass().getName();
            if (target.startsWith("[") || target.startsWith("java.")) continue;
            boolean port = PORTS.stream().anyMatch(target::startsWith);
            boolean allowed;
            if (from.startsWith(".domain")) allowed = target.startsWith("com.pinpop.petcompanion.domain.");
            else if (from.startsWith(".application.port.in")) allowed = target.startsWith("com.pinpop.petcompanion.application.port.in.");
            else if (from.startsWith(".application.port.out")) allowed = target.startsWith("com.pinpop.petcompanion.application.port.out.") || target.startsWith("com.pinpop.petcompanion.domain.");
            else if (from.startsWith(".application.service")) allowed = target.startsWith("com.pinpop.petcompanion.application.") || target.startsWith("com.pinpop.petcompanion.domain.") || port;
            else if (from.startsWith(".api")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.petcompanion.api.") || target.startsWith("com.pinpop.petcompanion.application.port.in.");
            else if (from.startsWith(".infrastructure")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.petcompanion.infrastructure.")
                || target.startsWith("com.pinpop.petcompanion.application.port.out.") || target.startsWith("com.pinpop.petcompanion.domain.");
            else allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.petcompanion.") || port
                || target.equals("com.pinpop.auth.application.port.in.session.RequestPrincipal") || target.equals("com.pinpop.runtime.bootstrap.ApiRuntime");
            assertThat(allowed).as(edge.getDescription()).isTrue();
            assertThat(target).doesNotStartWith("org.springframework.jdbc.").doesNotStartWith("org.springframework.transaction.")
                .doesNotStartWith("com.pinpop.auth.bootstrap.database.");
            if (from.startsWith(".application") || from.startsWith(".domain")) assertThat(target).doesNotStartWith("org.springframework.").doesNotStartWith("tools.jackson.");
        }
    }
}
