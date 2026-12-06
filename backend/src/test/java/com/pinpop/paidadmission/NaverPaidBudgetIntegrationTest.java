package com.pinpop.paidadmission;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.*;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

/** Real V27 and actual minimum-privilege runtime; synthetic reservation, no external provider. */
class NaverPaidBudgetIntegrationTest {
    static MapVisitPostgresFixture database;
    static final PaidProviderBudget.Vector SOURCE=new PaidProviderBudget.Vector(1,1,0,10,10,10);
    @BeforeAll static void start()throws Exception{database=new MapVisitPostgresFixture(27);}
    @AfterAll static void stop(){if(database!=null)database.close();}
    @BeforeEach void clear(){database.admin.sql("truncate pinpop.paid_extraction_budget_windows").update();}
    @Test void sourceRecoveryReservesTwoGeminiCallsInTheActualLedgerBeforeDispatch() {
        var ledger=budget(new PaidAdmissionPolicy(true,10,1,10000,1,2,1,30,0,10));
        var service=new com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService(ledger);
        assertThat(service.reserve(com.pinpop.paidadmission.application.port.in.PaidExtractionOperation.NAVER_SOURCE).accepted()).isTrue();
        assertThat(service.reserve(com.pinpop.paidadmission.application.port.in.PaidExtractionOperation.NAVER_SOURCE).accepted()).isFalse();
        assertThat(database.admin.sql("select apify_used||':'||gemini_used||':'||naver_local_used||':'||tavily_basic_credit_used from pinpop.paid_extraction_budget_windows")
                .query(String.class).single()).isEqualTo("1:2:30:10");
    }
    @Test void twoRuntimeTransactionsReserveTheWholeSixDimensionalVectorExactlyOnce()throws Exception {
        var policy=new PaidAdmissionPolicy(true,10,1,10000,1,1,10,10,10,10);
        var first=budget(policy);var second=budget(policy);var start=new CountDownLatch(1);
        try(var tasks=Executors.newFixedThreadPool(2)) {
            var a=tasks.submit(()->{start.await();return first.reserve(SOURCE);});
            var b=tasks.submit(()->{start.await();return second.reserve(SOURCE);});start.countDown();
            assertThat(java.util.List.of(a.get(10,TimeUnit.SECONDS).accepted(),b.get(10,TimeUnit.SECONDS).accepted())).containsExactlyInAnyOrder(true,false);
        }
        assertThat(database.admin.sql("select apify_used||':'||gemini_used||':'||kakao_used||':'||naver_local_used||':'||naver_geocode_used||':'||tavily_basic_credit_used from pinpop.paid_extraction_budget_windows").query(String.class).single()).isEqualTo("1:1:0:10:10:10");
        assertThatThrownBy(()->budget(new PaidAdmissionPolicy(true,10,1,10000,1,1,10,11,10,10)).reserve(SOURCE)).isInstanceOf(RuntimeException.class);
        assertThat(database.admin.sql("select naver_local_cap from pinpop.paid_extraction_budget_windows").query(Integer.class).single()).isEqualTo(10);
    }
    @Test void defaultZeroCapsDenyNaverWithoutConsumingAnyDimensionAndRuntimeCannotRaiseCaps() {
        assertThat(budget(new PaidAdmissionPolicy(true,10,1,10000,10,10,100)).reserve(SOURCE).accepted()).isFalse();
        assertThat(database.admin.sql("select apify_used+gemini_used+kakao_used+naver_local_used+naver_geocode_used+tavily_basic_credit_used from pinpop.paid_extraction_budget_windows").query(Integer.class).single()).isZero();
        assertThatThrownBy(()->database.jdbc.sql("update pinpop.paid_extraction_budget_windows set naver_local_cap=600").update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(database.jdbc.sql("select has_column_privilege(current_user,'pinpop.paid_extraction_budget_windows','naver_local_used','UPDATE')").query(Boolean.class).single()).isTrue();
    }
    static PaidProviderBudget budget(PaidAdmissionPolicy policy){return new TransactionalPaidProviderBudget(new JdbcPaidProviderBudget(database.jdbc,policy),database.tx);}
}
