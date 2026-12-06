package com.pinpop.apifycapacity.bootstrap;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.context.annotation.Bean;

/** Flag-independent declaration of the already provisioned, migration-gated V23 routine. */
public abstract class CapacityRoutinePrivilegeConfiguration {
    @Bean
    AuthSchemaRequirement apifyCapacityRoutinePrivilegeRequirement() {
        return new AuthSchemaRequirement() {
            @Override
            public List<String> requiredRelations() { return List.of(); }

            @Override
            public List<RoutinePrivilege> requiredRoutinePrivileges() {
                return List.of(new RoutinePrivilege(
                        "pinpop", "prune_released_apify_run_permits", "", "EXECUTE", "23"));
            }
        };
    }

    @ApiRuntime
    public static class Api extends CapacityRoutinePrivilegeConfiguration { }

    @WorkerRuntime
    public static class Worker extends CapacityRoutinePrivilegeConfiguration { }
}
