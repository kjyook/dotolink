package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** ADR0005 boundaries, auth seams and the approved API/automatic-save Worker composition. */
class MyHomeArchitectureTest {
    @Test void dependenciesStayWithinTheirApprovedLayer() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.myhome");
        for (var source : classes) for (var edge : source.getDirectDependenciesFromSelf()) {
            String from = source.getPackageName().substring("com.pinpop.myhome".length());
            String target = edge.getTargetClass().getName();
            if (target.startsWith("[")) continue;
            if (target.startsWith("java.")) continue;
            boolean allowed;
            if (from.startsWith(".domain")) allowed = target.startsWith("com.pinpop.myhome.domain.");
            else if (from.startsWith(".application.port.in")) allowed = target.startsWith("com.pinpop.myhome.application.port.in.");
            else if (from.startsWith(".application.port.out")) allowed = target.startsWith("com.pinpop.myhome.application.port.out.") || target.startsWith("com.pinpop.myhome.domain.");
            else if (from.startsWith(".application.service")) allowed = target.startsWith("com.pinpop.myhome.application.") || target.startsWith("com.pinpop.myhome.domain.") || target.startsWith("com.pinpop.auth.application.port.in.");
            else if (from.startsWith(".api")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.myhome.api.") || target.startsWith("com.pinpop.myhome.application.port.in.");
            else if (from.startsWith(".infrastructure")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.myhome.infrastructure.") || target.startsWith("com.pinpop.myhome.application.port.out.") || target.startsWith("com.pinpop.myhome.domain.");
            else allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.myhome.") || target.startsWith("com.pinpop.auth.application.port.in.")
                || Set.of("com.pinpop.auth.bootstrap.database.AuthSchemaRequirement", "com.pinpop.auth.bootstrap.security.AuthRuntimeSettings", "com.pinpop.runtime.bootstrap.ApiRuntime")
                    .stream().anyMatch(seam -> target.equals(seam) || target.startsWith(seam + "$"))
                || (Set.of("com.pinpop.myhome.bootstrap.MyHomeAutomaticSaveWorkerConfiguration",
                        "com.pinpop.myhome.bootstrap.MyHomePlaygroundWorkerConfiguration").contains(source.getName())
                    && target.equals("com.pinpop.runtime.bootstrap.WorkerRuntime"));
            assertThat(allowed).as(edge.getDescription()).isTrue();
            if (from.startsWith(".api")) assertThat(target).doesNotStartWith("org.springframework.jdbc.").doesNotStartWith("org.springframework.transaction.");
        }
    }
}
