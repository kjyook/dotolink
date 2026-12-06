package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class CapacityPropertiesTest {
    @Test void defaultsAreOffAndOne() {
        var defaults=CapacityProperties.from(new MockEnvironment());
        assertThat(defaults.enabled()).isFalse(); assertThat(defaults.capacity()).isOne();
    }
    @ParameterizedTest @ValueSource(strings={"0","5","-1","1.0","04",""," 2","2 ","bad"})
    void invalidCapacityIsRejectedBeforeStartup(String value) {
        assertThatThrownBy(()->CapacityProperties.from(new MockEnvironment().withProperty("pinpop.apify-capacity.max-runs",value)))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @ParameterizedTest @ValueSource(strings={"1","2","3","4"})
    void explicitEnabledCapacityRequiresValidScope(String value) {
        var environment=new MockEnvironment().withProperty("pinpop.apify-capacity.enabled","true")
                .withProperty("pinpop.apify-capacity.max-runs",value);
        assertThatThrownBy(()->CapacityProperties.from(environment)).isInstanceOf(IllegalArgumentException.class);
        assertThat(CapacityProperties.from(environment.withProperty("pinpop.apify-capacity.account-scope","test-account")).capacity())
                .isEqualTo(Integer.parseInt(value));
    }
}
