package com.pinpop.paidadmission.bootstrap;

import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** V12 inventory plus migration-bound V27 dimensions on the same readiness connection. */
public final class PaidAdmissionSchemaRequirement implements AuthSchemaRequirement {
	private static final String RELATION = "pinpop.paid_extraction_budget_windows";

    private static final String V27_CHECK = "paid_extraction_budget_windows_naver_count_check";
    private static final String V27_CHECK_SHA256 = "92ef1909c87f35483da06cbb034a4d3b5865007156333be8845549c745806ba1";
    private static final List<String> V27_COLUMNS = List.of("naver_local_cap", "naver_local_used",
            "naver_geocode_cap", "naver_geocode_used", "tavily_basic_credit_cap", "tavily_basic_credit_used");

    @Override
    public Snapshot snapshot(ReadinessContext context) throws java.sql.SQLException {
        boolean migrated = context.migrationSucceeded("27");
        var observed = context.probe(new CatalogProbeRequest(List.of(),
                V27_COLUMNS.stream().map(name -> new ColumnKey(RELATION, name)).toList(),
                List.of(new CheckKey(RELATION, V27_CHECK))));
        if (!migrated) {
            if (!observed.isEmpty()) throw new SchemaProbeException();
            return Snapshot.of(this);
        }
        var columns = V27_COLUMNS.stream()
                .map(name -> new ColumnRequirement(RELATION, name, "integer", true, "0")).toList();
        var privileges = List.of("naver_local_used", "naver_geocode_used", "tavily_basic_credit_used").stream()
                .map(name -> new MigrationVersionedColumnPrivilege(new ColumnPrivilege(RELATION, name, "UPDATE"), "27"))
                .toList();
        var checks = new ArrayList<>(requiredCheckConstraints());
        checks.add(new CheckConstraintRequirement(V27_CHECK, RELATION, V27_CHECK_SHA256));
        return new Snapshot(requiredRelations(), List.of("12", "27"), columns, List.of(),
                requiredTablePrivileges(), requiredColumnPrivileges(), privileges, requiredIndexes(), checks);
    }

	@Override public List<String> requiredRelations() { return List.of(RELATION); }
	@Override public List<String> requiredMigrationVersions() { return List.of("12"); }

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		return List.of(new TablePrivilege(RELATION, "SELECT"),
				new TablePrivilege(RELATION, "INSERT"), new TablePrivilege(RELATION, "DELETE"));
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		List<ColumnPrivilege> result = new ArrayList<>();
		for (String column : List.of("apify_used", "gemini_used", "kakao_used", "updated_at")) {
			result.add(new ColumnPrivilege(RELATION, column, "UPDATE"));
		}
		return List.copyOf(result);
	}

	@Override
	public List<CheckConstraintRequirement> requiredCheckConstraints() {
		return List.of(
				new CheckConstraintRequirement("paid_extraction_budget_windows_window_check",
						RELATION, "c1d9dedcac5737064daddfa706c06299fb98e24e27da86dd7cdcdf948e2c1590"),
				new CheckConstraintRequirement("paid_extraction_budget_windows_count_check",
						RELATION, "109000d4773ae6947c33e5c74e1b94ab3a9518fa07740356ed2c26bb65ba5693"),
				new CheckConstraintRequirement("paid_extraction_budget_windows_time_check",
						RELATION, "66ad09edbb0bdc24d4aa076b0b23fcbf10b4b1cd6a356a7664203de126e9145b"));
	}
}
