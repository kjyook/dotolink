package com.pinpop.community.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** ADR0005 layers; cross-feature edges only to the My Home author and saved-place sharing inbound ports; no auth schema requirement. */
class CommunityArchitectureTest {
    static final String AUTHOR = "com.pinpop.myhome.application.port.in.author.";
    static final String SHARING = "com.pinpop.savedplacecard.application.port.in.sharing.";

    /**
     * R3: 503 COMMUNITY_UNAVAILABLE means only a closed gate, so it is referenced only by the gate decorator and by the
     * controllers' "use case never registered" branch; every other failure uses TEMPORARILY_UNAVAILABLE.
     */
    @Test void communityUnavailableIsReferencedOnlyByTheGateAndAbsentUseCaseBranches() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.community");
        var origins = new java.util.TreeSet<String>();
        for (var source : classes) for (var access : source.getFieldAccessesFromSelf()) {
            if (!access.getTarget().getOwner().getName().equals("com.pinpop.community.application.port.in.CommunityFailure$Code")
                || !access.getTarget().getName().equals("COMMUNITY_UNAVAILABLE") || source.getName().endsWith("CommunityFailure$Code")) continue;
            origins.add(source.getSimpleName() + "#" + access.getOrigin().getName());
        }
        assertThat(origins).containsExactlyInAnyOrder("GatedCommunityUseCase#requireAvailable", "CommunityController#posts",
            "CommunityController#images", "CommunitySocialController#social");
    }

    @Test void dependenciesStayWithinTheirApprovedLayer() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.community");
        assertThat(classes).isNotEmpty();
        for (var source : classes) for (var edge : source.getDirectDependenciesFromSelf()) {
            String from = source.getPackageName().substring("com.pinpop.community".length());
            String target = edge.getTargetClass().getName();
            if (target.startsWith("[") || target.startsWith("java.")) continue;
            boolean allowed;
            if (from.startsWith(".domain")) allowed = target.startsWith("com.pinpop.community.domain.");
            else if (from.startsWith(".application.port.in")) allowed = target.startsWith("com.pinpop.community.application.port.in.");
            else if (from.startsWith(".application.port.out")) allowed = target.startsWith("com.pinpop.community.application.port.out.") || target.startsWith("com.pinpop.community.domain.");
            else if (from.startsWith(".application.service")) allowed = target.startsWith("com.pinpop.community.application.") || target.startsWith("com.pinpop.community.domain.")
                || target.startsWith("com.pinpop.auth.application.port.in.") || target.startsWith(AUTHOR) || target.startsWith(SHARING);
            else if (from.startsWith(".api")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.community.api.") || target.startsWith("com.pinpop.community.application.port.in.");
            else if (from.startsWith(".infrastructure")) allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.community.infrastructure.")
                || target.startsWith("com.pinpop.community.application.port.out.") || target.startsWith("com.pinpop.community.domain.");
            else allowed = !target.startsWith("com.pinpop.") || target.startsWith("com.pinpop.community.") || target.startsWith("com.pinpop.auth.application.port.in.")
                || target.startsWith(AUTHOR) || target.startsWith(SHARING)
                || target.equals("com.pinpop.auth.bootstrap.security.AuthRuntimeSettings") || target.equals("com.pinpop.runtime.bootstrap.ApiRuntime");
            assertThat(allowed).as(edge.getDescription()).isTrue();
            assertThat(target).as("community never registers an auth schema requirement").doesNotStartWith("com.pinpop.auth.bootstrap.database.");
            if (from.startsWith(".application") || from.startsWith(".domain")) assertThat(target).doesNotStartWith("org.springframework.");
            if (from.startsWith(".api")) assertThat(target).doesNotStartWith("org.springframework.jdbc.").doesNotStartWith("org.springframework.transaction.");
        }
    }
}
