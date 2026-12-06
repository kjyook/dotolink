package com.pinpop.savedplacecourse.bootstrap.database;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Contributes V17 to the existing aggregate Auth readiness only in API flag-on. */
public final class SavedPlaceCourseSchemaRequirement implements AuthSchemaRequirement {
    static final List<String> TABLES=List.of("user_place_courses","user_place_course_stops","user_place_course_schedules",
            "user_place_course_requests","user_place_course_request_results");
    @Override public List<String> requiredRelations() { return TABLES.stream().map(table -> "pinpop."+table).toList(); }
    @Override public List<String> requiredMigrationVersions() { return List.of("17"); }
    static List<String> tablePrivilegeTokens() {
        List<String> result=new ArrayList<>();
        for (String table:TABLES) {
            result.add("pinpop."+table+"|SELECT");result.add("pinpop."+table+"|INSERT");
            if (!table.equals("user_place_course_requests") && !table.equals("user_place_course_request_results")) result.add("pinpop."+table+"|DELETE");
        }
        return List.copyOf(result);
    }
    static List<String> columnUpdateTokens() {
        return List.of("pinpop.user_place_courses|name","pinpop.user_place_courses|revision","pinpop.user_place_courses|updated_at",
            "pinpop.user_place_course_schedules|planned_for_date","pinpop.user_place_course_schedules|start_time",
            "pinpop.user_place_course_schedules|revision","pinpop.user_place_course_schedules|updated_at");
    }
    static List<String> columnUpdateTokens(int version) {
        if(version<54)return columnUpdateTokens();
        var result=new ArrayList<>(columnUpdateTokens());
        result.addAll(List.of("pinpop.user_place_courses|usage_kind","pinpop.user_place_course_schedules|timetable"));
        return List.copyOf(result);
    }
    @Override public List<TablePrivilege> requiredTablePrivileges() {
        return tablePrivilegeTokens().stream().map(token -> token.split("\\|",2)).map(parts -> new TablePrivilege(parts[0],parts[1])).toList();
    }
    @Override public List<ColumnPrivilege> requiredColumnPrivileges() {
        return columnUpdateTokens().stream().map(token -> token.split("\\|",2)).map(parts -> new ColumnPrivilege(parts[0],parts[1],"UPDATE")).toList();
    }
    @Override public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
        return List.of(
            new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.user_place_courses","usage_kind","UPDATE"),"54"),
            new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.user_place_course_schedules","timetable","UPDATE"),"54"));
    }
    @Override public List<IndexRequirement> requiredIndexes() {
        return CourseCatalogSnapshot.INDEXES.stream().map(token -> token.split("\\|",5)).map(parts ->
                new IndexRequirement("pinpop."+parts[1],"pinpop."+parts[0])).toList();
    }
    @Override public List<CheckConstraintRequirement> requiredCheckConstraints() {
        return CourseCatalogSnapshot.CONSTRAINTS.stream().map(token -> token.split("\\|",8))
            .filter(parts -> parts[2].equals("c")).map(parts ->
                check(parts)).toList();
    }
    private static CheckConstraintRequirement check(String[] parts) {
        String utc=sha(parts[7]),seoul=CourseCatalogSnapshot.SEOUL_CHECK_HASHES.get(parts[1]);
        // Frozen renderings of the same V17 expression; never accept a fingerprint from the live DB.
        var alternatives=new ArrayList<String>();if(!utc.equals(seoul))alternatives.add(seoul);
        CourseCatalogSnapshot.DAY_CONSTRAINTS.stream().map(row->row.split("\\|",8)).filter(row->row[1].equals(parts[1]))
            .map(row->row[7].substring("sha256:".length())).forEach(alternatives::add);
        return new CheckConstraintRequirement(parts[1],"pinpop."+parts[0],utc,alternatives);
    }
    private static String sha(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
