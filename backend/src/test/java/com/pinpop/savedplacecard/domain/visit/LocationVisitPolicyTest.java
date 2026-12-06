package com.pinpop.savedplacecard.domain.visit;
import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.Test;
class LocationVisitPolicyTest {
    static final Instant NOW=Instant.parse("2026-10-05T14:59:59.000Z");
    static LocationVisitPolicy.Rejection reject(double distance,String accuracy,long ageMillis){
        double latitude=Math.toDegrees(distance/6371008.8);
        return LocationVisitPolicy.reject(BigDecimal.valueOf(latitude),BigDecimal.ZERO,new BigDecimal(accuracy),NOW.minusMillis(ageMillis),NOW,0,0);
    }
    @Test void unroundedDistanceAccuracyFreshnessAndFutureLimitsAreInclusive(){
        assertThat(reject(199.999,"50",30000)).isNull();assertThat(reject(200,"50",30000)).isNull();
        assertThat(reject(200.001,"1",0)).isEqualTo(LocationVisitPolicy.Rejection.OUTSIDE_RADIUS);
        assertThat(reject(0,"50.0001",0)).isEqualTo(LocationVisitPolicy.Rejection.LOCATION_INACCURATE);
        assertThat(reject(0,"1",30001)).isEqualTo(LocationVisitPolicy.Rejection.LOCATION_STALE);
        assertThat(reject(0,"1",-5000)).isNull();assertThat(reject(0,"1",-5001)).isEqualTo(LocationVisitPolicy.Rejection.LOCATION_STALE);
    }
    @Test void kstMidnightIsIndependentOfDeviceTimeZone(){assertThat(LocationVisitPolicy.day(NOW)).isEqualTo(LocalDate.parse("2026-10-05"));
        assertThat(LocationVisitPolicy.day(NOW.plusSeconds(1))).isEqualTo(LocalDate.parse("2026-10-06"));assertThat(LocationVisitPolicy.next(LocationVisitPolicy.day(NOW))).isEqualTo(NOW.plusSeconds(1));}
}
