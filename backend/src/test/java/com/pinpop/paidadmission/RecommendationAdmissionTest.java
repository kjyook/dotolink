package com.pinpop.paidadmission;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.application.service.*;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class RecommendationAdmissionTest {
    @Test void dayRecommendationReservesFourGeminiUnitsOnceAndLocalUnitsOnlyWhenNeeded(){
        var vectors=new ArrayList<PaidProviderBudget.Vector>();var budget=new PaidProviderBudgetReservationService(v->{vectors.add(v);return new PaidProviderBudget.Reservation(true,60);});
        var admission=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,10000,100,100,1000,100,100,100),budget);
        var owner=UUID.randomUUID();try(var lease=admission.admit(owner,PaidExtractionOperation.DAY_RECOMMENDATION)){
            assertThat(vectors).containsExactly(new PaidProviderBudget.Vector(0,4,0));
            assertThat(budget.reserve(PaidExtractionOperation.DAY_RECOMMENDATION_SEARCH).accepted()).isTrue();
            assertThat(vectors).containsExactly(new PaidProviderBudget.Vector(0,4,0),new PaidProviderBudget.Vector(0,0,0,3,0,0));
            assertThatThrownBy(()->admission.admit(owner,PaidExtractionOperation.RECOMMENDATION)).isInstanceOf(SyncExtractionAdmissionException.class);
        }
        for(int i=0;i<9;i++)try(var lease=admission.admit(owner,PaidExtractionOperation.RECOMMENDATION)){}
        assertThatThrownBy(()->admission.admit(owner,PaidExtractionOperation.DAY_RECOMMENDATION)).isInstanceOfSatisfying(SyncExtractionAdmissionException.class,e->assertThat(e.code()).isEqualTo(SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED));
    }
    @Test void recommendationSharesExtractionUserBucketAndHasGeminiOnlyBudget(){
        var vectors=new ArrayList<PaidProviderBudget.Vector>();
        var budget=new PaidProviderBudgetReservationService(v->{vectors.add(v);return new PaidProviderBudget.Reservation(true,60);});
        var admission=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,10000,100,100,1000),budget);
        var owner=UUID.randomUUID();try(var lease=admission.admit(owner,PaidExtractionOperation.PREVIEW)){
            assertThatThrownBy(()->admission.admit(owner,PaidExtractionOperation.RECOMMENDATION)).isInstanceOfSatisfying(SyncExtractionAdmissionException.class,e->assertThat(e.code()).isEqualTo(SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CONCURRENCY_LIMITED));
        }
        try(var lease=admission.admit(owner,PaidExtractionOperation.RECOMMENDATION)){}
        assertThat(vectors).containsExactly(new PaidProviderBudget.Vector(1,1,0),new PaidProviderBudget.Vector(0,3,0));
        assertThat(budget.reserveEmbedding(20).accepted()).isTrue();assertThat(vectors.getLast()).isEqualTo(new PaidProviderBudget.Vector(0,20,0));
        assertThatThrownBy(()->budget.reserveEmbedding(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->budget.reserveEmbedding(21)).isInstanceOf(IllegalArgumentException.class);
        for(int i=0;i<8;i++)try(var lease=admission.admit(owner,PaidExtractionOperation.RECOMMENDATION)){}
        assertThatThrownBy(()->admission.admit(owner,PaidExtractionOperation.RESOLUTION)).isInstanceOfSatisfying(SyncExtractionAdmissionException.class,e->assertThat(e.code()).isEqualTo(SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED));
    }
}
