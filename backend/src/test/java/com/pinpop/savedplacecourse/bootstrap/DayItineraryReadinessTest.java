package com.pinpop.savedplacecourse.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;

class DayItineraryReadinessTest {
    @Test void missingDaySchemaClosesNewCreationAndKeepsExistingReadersAvailable() {
        var auth=mock(AuthRuntimeSettings.class);when(auth.enabled()).thenReturn(true);
        var state=new SavedPlaceCourseRuntimeState(new SavedPlaceCourseSettings(true,true),auth);
        state.activate(()->Health.up().build(),false);
        assertThat(state.available()).isTrue();assertThat(state.dayCreationEnabled()).isFalse();
        state.activate(()->Health.up().build(),true);
        assertThat(state.available()).isTrue();assertThat(state.dayCreationEnabled()).isTrue();
    }
}
