package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Application composition assertions belong to the integration boundary, outside infrastructure. */
public final class NeutralLegacyProjectionAssertions {
    private NeutralLegacyProjectionAssertions() { }
    public static void assertBeforeOriginMigration(ApplicationContext context,UUID owner,UUID foreignOwner,UUID card) {
        var neutral=context.getBean(ReadNeutralSavedPlaceUseCase.class);
        assertThat(neutral.contains(owner,card,System.nanoTime()+2_000_000_000L)).isFalse();
        assertThat(neutral.contains(foreignOwner,card,System.nanoTime()+2_000_000_000L)).isFalse();
    }
}
