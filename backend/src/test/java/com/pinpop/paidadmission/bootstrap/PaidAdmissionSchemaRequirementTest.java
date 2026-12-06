package com.pinpop.paidadmission.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import org.junit.jupiter.api.Test;

class PaidAdmissionSchemaRequirementTest {
    private static final String RELATION = "pinpop.paid_extraction_budget_windows";

    @Test void legacyInventoryStaysUnchangedUntilV27Succeeds() throws Exception {
        var requirement = new PaidAdmissionSchemaRequirement();
        var snapshot = requirement.snapshot(context(Set.of("12", "26"), List.of()));
        assertThat(snapshot.requiredMigrationVersions()).containsExactly("12");
        assertThat(snapshot.requiredColumns()).isEmpty();
        assertThat(snapshot.requiredMigrationVersionedColumnPrivileges()).isEmpty();
        assertThat(snapshot.requiredCheckConstraints()).isEqualTo(requirement.requiredCheckConstraints());
        assertThat(snapshot.requiredColumnPrivileges()).extracting(AuthSchemaRequirement.ColumnPrivilege::column)
                .containsExactly("apify_used", "gemini_used", "kakao_used", "updated_at");
    }

    @Test void successfulV27RequiresSixZeroDefaultColumnsAndOnlyThreeUsedGrants() throws Exception {
        var requirement = new PaidAdmissionSchemaRequirement();
        var snapshot = requirement.snapshot(context(Set.of("12", "27"), List.of()));
        assertThat(snapshot.requiredMigrationVersions()).containsExactly("12", "27");
        assertThat(snapshot.requiredColumns()).hasSize(6).allSatisfy(column -> {
            assertThat(column.relation()).isEqualTo(RELATION);
            assertThat(column.formattedType()).isEqualTo("integer");
            assertThat(column.notNull()).isTrue();
            assertThat(column.defaultExpression()).isEqualTo("0");
        });
        assertThat(snapshot.requiredMigrationVersionedColumnPrivileges())
                .extracting(grant -> grant.columnPrivilege().column())
                .containsExactly("naver_local_used", "naver_geocode_used", "tavily_basic_credit_used");
        assertThat(snapshot.requiredCheckConstraints()).hasSize(4)
                .containsAll(requirement.requiredCheckConstraints());
    }

    @Test void partialCatalogCannotMasqueradeAsLegacy() {
        var column = new AuthSchemaRequirement.ColumnMetadata(
                new AuthSchemaRequirement.ColumnKey(RELATION, "naver_local_used"), "integer", true, "0", false);
        assertThatThrownBy(() -> new PaidAdmissionSchemaRequirement().snapshot(context(Set.of("12"), List.of(column))))
                .isInstanceOf(AuthSchemaRequirement.SchemaProbeException.class).hasMessage(null);
    }

    @Test void newColumnShapesAreClosedWithoutChangingLegacyShapes() {
        assertThat(new AuthSchemaRequirement.ColumnRequirement(RELATION, "naver_local_used", "integer", true, "0"))
                .isNotNull();
        assertThat(new AuthSchemaRequirement.ColumnRequirement("pinpop.extraction_jobs", "failure_diagnostic_retryable", "boolean", false, null))
                .isNotNull();
        assertThat(new AuthSchemaRequirement.ColumnRequirement("pinpop.auth_login_attempts", "provider", "text", true, "'kakao'::text"))
                .isNotNull();
        for (String type : List.of("integer", "boolean", "numeric", "jsonb")) {
            assertThatThrownBy(() -> new AuthSchemaRequirement.ColumnRequirement(RELATION, "naver_local_used", type, true, "1"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new AuthSchemaRequirement.ColumnRequirement(RELATION, "naver_local_used", "integer", true, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuthSchemaRequirement.ColumnRequirement(RELATION, "naver_local_used", "boolean", true, "0"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static AuthSchemaRequirement.ReadinessContext context(Set<String> versions,
            List<AuthSchemaRequirement.ColumnMetadata> columns) {
        return new AuthSchemaRequirement.ReadinessContext() {
            @Override public boolean migrationSucceeded(String version) { return versions.contains(version); }
            @Override public AuthSchemaRequirement.CatalogProbeResult probe(AuthSchemaRequirement.CatalogProbeRequest request) {
                return new AuthSchemaRequirement.CatalogProbeResult(List.of(), columns, List.of());
            }
        };
    }

    @org.junit.jupiter.api.Test void ApiAndWorkerCompositionUsePureSameRequirementWithProducerOff(){
        for(boolean worker:new boolean[]{false,true}){
            var runner=new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withInitializer(c->{if(worker)c.getEnvironment().setActiveProfiles("worker");})
                .withBean(com.pinpop.paidadmission.application.port.out.PaidProviderBudget.class,()->org.mockito.Mockito.mock(com.pinpop.paidadmission.application.port.out.PaidProviderBudget.class))
                .withPropertyValues("pinpop.paid-extraction.enabled=true")
                .withUserConfiguration(worker?PaidAdmissionWorkerBootstrapConfiguration.class:PaidAdmissionApiBootstrapConfiguration.class);
            runner.run(c->{org.assertj.core.api.Assertions.assertThat(c).hasNotFailed();org.assertj.core.api.Assertions.assertThat(c.getBeansOfType(com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.class).values()).singleElement().isInstanceOf(PaidAdmissionSchemaRequirement.class);org.assertj.core.api.Assertions.assertThat(c.getBeansOfType(javax.sql.DataSource.class)).isEmpty();});
        }
    }
}
