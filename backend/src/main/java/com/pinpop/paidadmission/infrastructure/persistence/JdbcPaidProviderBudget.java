package com.pinpop.paidadmission.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Atomic UTC-hour reservation. New dimensions consume V27 without updating any cap. */
public final class JdbcPaidProviderBudget implements PaidProviderBudget {
    private final JdbcClient jdbc;
    private final PaidAdmissionPolicy policy;
    public JdbcPaidProviderBudget(JdbcClient jdbc, PaidAdmissionPolicy policy) {
        this.jdbc = Objects.requireNonNull(jdbc); this.policy = Objects.requireNonNull(policy);
    }
    @Override public Reservation reserve(Vector vector) {
        Objects.requireNonNull(vector);
        boolean discovery = vector.discovery() || policy.discoveryConfigured();
        jdbc.sql("set local lock_timeout = '3s'").update();
        jdbc.sql("set local statement_timeout = '3s'").update();
        Instant initial = databaseNow(), window = initial.truncatedTo(ChronoUnit.HOURS);
        String extraColumns = discovery ? ", naver_local_cap, naver_geocode_cap, tavily_basic_credit_cap" : "";
        String extraValues = discovery ? ", :local_cap, :geocode_cap, :credit_cap" : "";
        var insert = jdbc.sql("""
                insert into pinpop.paid_extraction_budget_windows (
                    window_started_at, apify_cap, gemini_cap, kakao_cap,
                    apify_used, gemini_used, kakao_used, created_at, updated_at
                """ + extraColumns + ") values (:window, :apify_cap, :gemini_cap, :kakao_cap, 0, 0, 0, :now, :now"
                + extraValues + ") on conflict (window_started_at) do nothing")
                .param("window", Timestamp.from(window)).param("apify_cap",policy.apifyHourlyLimit())
                .param("gemini_cap",policy.geminiHourlyLimit()).param("kakao_cap",policy.kakaoHourlyLimit()).param("now",Timestamp.from(initial));
        if (discovery) insert = insert.param("local_cap",policy.naverLocalHourlyLimit()).param("geocode_cap",policy.naverGeocodeHourlyLimit())
                .param("credit_cap",policy.tavilyBasicCreditHourlyLimit());
        insert.update();
        String extraRead = discovery ? ", naver_local_cap, naver_geocode_cap, tavily_basic_credit_cap, naver_local_used, naver_geocode_used, tavily_basic_credit_used" : "";
        Budget row = jdbc.sql("select apify_cap, gemini_cap, kakao_cap, apify_used, gemini_used, kakao_used"+extraRead+
                " from pinpop.paid_extraction_budget_windows where window_started_at = :window for update")
                .param("window",Timestamp.from(window)).query((rs, ignored)->new Budget(
                    new int[]{rs.getInt(1),rs.getInt(2),rs.getInt(3),discovery?rs.getInt(7):0,discovery?rs.getInt(8):0,discovery?rs.getInt(9):0},
                    new int[]{rs.getInt(4),rs.getInt(5),rs.getInt(6),discovery?rs.getInt(10):0,discovery?rs.getInt(11):0,discovery?rs.getInt(12):0})).single();
        Instant now = databaseNow();
        if (!now.truncatedTo(ChronoUnit.HOURS).equals(window)) throw new IllegalStateException("paid provider budget window changed while waiting for its lock");
        int[] caps = {policy.apifyHourlyLimit(),policy.geminiHourlyLimit(),policy.kakaoHourlyLimit(),policy.naverLocalHourlyLimit(),policy.naverGeocodeHourlyLimit(),policy.tavilyBasicCreditHourlyLimit()};
        int[] units = {vector.apify(),vector.gemini(),vector.kakao(),vector.naverLocal(),vector.naverGeocode(),vector.tavilyBasicCredits()};
        int retryAfter = roundedUpSeconds(Duration.between(now,window.plus(1,ChronoUnit.HOURS)));
        for (int i=0;i<(discovery?6:3);i++) {
            if (row.caps()[i] != caps[i]) throw new IllegalStateException("paid provider budget cap changed inside an active window");
        }
        for (int i=0;i<(discovery?6:3);i++) {
            if ((long)row.used()[i]+units[i] > row.caps()[i]) return new Reservation(false,retryAfter);
        }
        String extraUpdate = discovery ? ", naver_local_used = naver_local_used + :local, naver_geocode_used = naver_geocode_used + :geocode, tavily_basic_credit_used = tavily_basic_credit_used + :credit" : "";
        var update = jdbc.sql("""
                update pinpop.paid_extraction_budget_windows
                set apify_used = apify_used + :apify, gemini_used = gemini_used + :gemini,
                    kakao_used = kakao_used + :kakao, updated_at = :now
                """+extraUpdate+" where window_started_at = :window")
                .param("apify",vector.apify()).param("gemini",vector.gemini()).param("kakao",vector.kakao())
                .param("now",Timestamp.from(now)).param("window",Timestamp.from(window));
        if (discovery) update = update.param("local",vector.naverLocal()).param("geocode",vector.naverGeocode()).param("credit",vector.tavilyBasicCredits());
        if (update.update()!=1) throw new IllegalStateException("paid provider budget row disappeared");
        jdbc.sql("delete from pinpop.paid_extraction_budget_windows where window_started_at < :cutoff")
                .param("cutoff",Timestamp.from(window.minus(48,ChronoUnit.HOURS))).update();
        return new Reservation(true,retryAfter);
    }
    private Instant databaseNow() { return jdbc.sql("select clock_timestamp()").query((rs, ignored)->rs.getTimestamp(1).toInstant()).single().truncatedTo(ChronoUnit.MICROS); }
    static int roundedUpSeconds(Duration remaining) {
        long seconds = remaining.getSeconds()+(remaining.getNano()==0?0:1); return (int)Math.max(1,Math.min(3600,seconds));
    }
    private record Budget(int[] caps, int[] used) { }
}
