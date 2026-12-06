package com.pinpop.support.architecture;
import static org.assertj.core.api.Assertions.*;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
class AnnouncementSupportArchitectureTest {
    @Test void newFeatureLayersAndCrossFeatureImportsFollowTheApprovedBoundary() {
        var classes=new ClassFileImporter().importPackages("com.pinpop.support","com.pinpop.announcements");
        for(var c:classes) {
            String source=c.getPackageName();if(source.contains(".architecture")||source.contains(".schema")||source.contains(".integration")||c.getSimpleName().endsWith("Test")) continue;
            if(!(source.startsWith("com.pinpop.support.")||source.startsWith("com.pinpop.announcements."))) continue;
            String feature=source.startsWith("com.pinpop.support.")?"support":"announcements", own="com.pinpop."+feature+".";
            if(!source.matches("com\\.pinpop\\.(support|announcements)\\.(api|worker|application\\.(port\\.(in|out)|service)|infrastructure|bootstrap)(\\..*)?")) continue;
            for(var dependency:c.getDirectDependenciesFromSelf()) {
                String target=dependency.getTargetClass().getPackageName();
                if(source.contains(".application.")) assertThat(target).as("%s",dependency).doesNotStartWith("org.springframework").doesNotStartWith("tools.jackson").doesNotStartWith("jakarta");
                if(target.startsWith(own)) {
                    if(source.startsWith(own+"api")||source.startsWith(own+"worker")) assertThat(target).as("%s",dependency).satisfiesAnyOf(t->assertThat(t).startsWith(source.startsWith(own+"api")?own+"api":own+"worker"),t->assertThat(t).startsWith(own+"application.port.in"));
                    if(source.startsWith(own+"infrastructure")) assertThat(target).as("%s",dependency).satisfiesAnyOf(t->assertThat(t).startsWith(own+"infrastructure"),t->assertThat(t).startsWith(own+"application.port.out"));
                    if(source.startsWith(own+"application.port.out")) assertThat(target).as("%s",dependency).startsWith(own+"application.port.out");
                } else if(target.startsWith("com.pinpop.")&&!target.startsWith("com.pinpop.runtime.bootstrap")) {
                    boolean serviceOrBootstrap=source.startsWith(own+"application.service")||source.startsWith(own+"bootstrap");
                    boolean publicAuth=target.startsWith("com.pinpop.auth.application.port.in");
                    boolean seam=source.startsWith(own+"bootstrap")&&dependency.getTargetClass().getName().startsWith("com.pinpop.auth.bootstrap.database.AuthSchemaRequirement");
                    assertThat(serviceOrBootstrap&&(publicAuth||seam)).as("forbidden cross-feature dependency %s",dependency).isTrue();
                }
            }
        }
    }
}
