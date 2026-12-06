package com.pinpop.paidadmission;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class NaverPaidReservationTest {
    @Test void closedOperationsReserveTheirMaximumAndLegacyThreeDimensionsStayZeroForDiscovery() {
        var actual=new AtomicReference<PaidProviderBudget.Vector>();
        var service=new PaidProviderBudgetReservationService(vector->{actual.set(vector);return new PaidProviderBudget.Reservation(true,60);});
        for(var operation:PaidExtractionOperation.values()) {
            assertThat(service.reserve(operation).accepted()).isTrue();
            var expected=switch(operation) {
                case RECOMMENDATION->new PaidProviderBudget.Vector(0,3,0);
                case DAY_RECOMMENDATION->new PaidProviderBudget.Vector(0,4,0);
                case DAY_RECOMMENDATION_SEARCH->new PaidProviderBudget.Vector(0,0,0,3,0,0);
                case PREVIEW->new PaidProviderBudget.Vector(1,1,0);
                case RESOLUTION,ASYNC_WORKER->new PaidProviderBudget.Vector(1,1,10);
                case MAP_PLACE_SEARCH->new PaidProviderBudget.Vector(0,0,2);
                case MANUAL_PLACE_SEARCH->new PaidProviderBudget.Vector(0,0,1);
                case NAVER_SOURCE->new PaidProviderBudget.Vector(1,2,0,30,0,10);
                case YOUTUBE_SOURCE->new PaidProviderBudget.Vector(0,1,0,10,0,0);
                case NAVER_MAP->new PaidProviderBudget.Vector(0,0,0,1,1,0);
                case NAVER_MANUAL->new PaidProviderBudget.Vector(0,0,0,1,0,0);
                case NAVER_ADDRESS_FOCUS->new PaidProviderBudget.Vector(0,0,0,0,1,0);
                case PET_INTERPRETATION->new PaidProviderBudget.Vector(0,1,0);
            };
            assertThat(actual.get()).isEqualTo(expected);
        }
        assertThat(new PaidProviderBudget.Vector(1,1,0).discovery()).isFalse();
        assertThat(new PaidAdmissionPolicy(false,10,1,10000,100,100,1000).discoveryConfigured()).isFalse();
        assertThatThrownBy(()->new PaidProviderBudget.Vector(0,0,0,0,0,0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new PaidProviderBudget.Vector(0,0,0,-1,0,0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new PaidProviderBudget.Vector(Integer.MAX_VALUE,Integer.MAX_VALUE,2)).isNotNull();
    }
}
