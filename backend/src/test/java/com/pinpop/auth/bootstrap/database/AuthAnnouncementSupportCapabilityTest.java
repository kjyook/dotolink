package com.pinpop.auth.bootstrap.database;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
class AuthAnnouncementSupportCapabilityTest {
    @Test void newRolePredicatesPreserveMasterAndExistingCapabilities() {
        for(var role:AuthRuntimeRole.values()) for(boolean auth:new boolean[]{false,true}) for(boolean api:new boolean[]{false,true}) for(boolean worker:new boolean[]{false,true}) {
            boolean expected=auth&&(role==AuthRuntimeRole.API&&api||role==AuthRuntimeRole.WORKER&&worker);
            assertThat(AuthDatabaseCapability.isEnabled(role,auth,false,false,false,false,api,worker)).isEqualTo(expected);
            assertThat(AuthDatabaseCapability.isEnabled(role,auth,true,false,false,false,false,false)).isEqualTo(auth&&role==AuthRuntimeRole.API);
            assertThat(AuthDatabaseCapability.isEnabled(role,auth,false,false,true,false,false,false)).isEqualTo(auth&&role==AuthRuntimeRole.WORKER);
        }
    }
}
