package com.pinpop.savedplacecard.domain.neutral;
import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
class NeutralPlaceReadContextTest {
    @Test void newKeywordPolicyCannotContinueAnOldSharedSearchCursor(){
        var epoch=UUID.randomUUID();
        var shared=new NeutralPlaceReadContext(epoch,NeutralPlaceReadContext.Reader.LIBRARY_UX,null,"neutral-v2",List.of("TAVILY_WEB:revision"));
        assertThat(shared.enrichmentBinding()).isNotEqualTo("shared-place-v1:TAVILY_WEB:revision")
            .isEqualTo("shared-place-v1:source-first-keywords-v1:TAVILY_WEB:revision");
        assertThat(new NeutralPlaceReadContext(epoch,NeutralPlaceReadContext.Reader.LIBRARY_UX).enrichmentBinding()).isEmpty();
    }
}
