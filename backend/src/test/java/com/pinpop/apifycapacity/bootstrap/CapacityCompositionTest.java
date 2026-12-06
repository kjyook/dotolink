package com.pinpop.apifycapacity.bootstrap;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.domain.CapacityConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;

class CapacityCompositionTest {
    @Test void noDatabaseNeverProvesThatLegacyDispatchIsSafe() {
        assertThat(CapacityComposition.compose(new CapacityConfiguration(false,"",1,1),null,null).mode())
                .isEqualTo(SharedRunCapacity.Mode.CLOSED);
        assertThatThrownBy(()->CapacityComposition.compose(new CapacityConfiguration(true,"account",1,1),null,null))
                .isInstanceOf(IllegalStateException.class);
    }
    @Test void stoppedDispatchPreservesBothRoleHealthButInvalidAuthorityFailsReadiness() {
        var capacity=mock(SharedRunCapacity.class);
        var env=new MockEnvironment().withProperty("pinpop.apify-capacity.enabled","true")
                .withProperty("pinpop.apify-capacity.account-scope","account");
        var factory=new DefaultListableBeanFactory();factory.registerSingleton("jdbc",mock(JdbcClient.class));
        var provider=factory.getBeanProvider(JdbcClient.class);
        for(var mode:SharedRunCapacity.Mode.values()) {
            when(capacity.mode()).thenReturn(mode);
            var expected=mode==SharedRunCapacity.Mode.CLOSED?"DOWN":"UP";
            assertThat(new CapacityApiBootstrapConfiguration().apifyCapacityHealthIndicator(capacity,env,provider).health().getStatus().getCode()).isEqualTo(expected);
            assertThat(new CapacityWorkerBootstrapConfiguration().apifyCapacityHealthIndicator(capacity,env,provider).health().getStatus().getCode()).isEqualTo(expected);
        }
    }
}
