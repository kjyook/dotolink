package com.pinpop.recommendation.bootstrap;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Existing V39 grants are schema facts, independent of recommendation activation. */
public final class RecommendationRoutinePrivilegeRequirement implements AuthSchemaRequirement {

    @Override
    public List<String> requiredRelations() {
        return List.of();
    }

    @Override
    public List<RoutinePrivilege> requiredRoutinePrivileges() {
        return List.of(
                new RoutinePrivilege("public", "cosine_distance", "vector, vector", "EXECUTE", "39"),
                new RoutinePrivilege("public", "vector_in", "cstring, oid, integer", "EXECUTE", "39"),
                new RoutinePrivilege("public", "vector_out", "vector", "EXECUTE", "39"),
                new RoutinePrivilege("public", "vector", "vector, integer, boolean", "EXECUTE", "39"));
    }
}
