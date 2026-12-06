package com.pinpop.myhome.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Narrow, approved auth pool/readiness extension; no second pool or SQL owner role. */
public final class MyHomeSchemaRequirement implements AuthSchemaRequirement {
    public static final List<String> TABLES = List.of("myhome_release", "myhome_account", "myhome_wallet", "myhome_inventory",
        "myhome_ledger", "myhome_activity", "myhome_daily_reward", "myhome_quest", "myhome_request");
    @Override public List<String> requiredRelations() { return TABLES.stream().map(t -> "pinpop." + t).toList(); }
    // Shared structural/ACL health preserves the V16 contract. Feature activation
    // and MyHome health additionally require successful V38 via MyHomeCatalogReadiness.
    @Override public List<String> requiredMigrationVersions() { return List.of("16"); }
    @Override public List<TablePrivilege> requiredTablePrivileges() {
        var result = new ArrayList<TablePrivilege>();
        for (String table : requiredRelations()) {
            result.add(new TablePrivilege(table, "SELECT"));
            if (!table.endsWith("myhome_release")) result.add(new TablePrivilege(table, "INSERT"));
        }
        return List.copyOf(result);
    }
    @Override public List<ColumnPrivilege> requiredColumnPrivileges() {
        var result = new ArrayList<ColumnPrivilege>();
        Map.of("myhome_account", List.of("revision", "body_id", "outfit_id", "theme_id", "resting", "lighting", "greenery", "shelf", "floor", "updated_at"),
            "myhome_wallet", List.of("balance", "updated_at"), "myhome_activity", List.of("processed_at"),
            "myhome_daily_reward", List.of("counter"), "myhome_quest", List.of("progress", "claimed_at"))
            .forEach((table, columns) -> columns.forEach(column -> result.add(new ColumnPrivilege("pinpop." + table, column, "UPDATE"))));
        return List.copyOf(result);
    }
}
