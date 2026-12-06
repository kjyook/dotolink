package com.pinpop.savedplacecard.application.port.in.visit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.UUID;

public final class LocationVisitInput {
    private LocationVisitInput() { }
    public static void validate(UUID owner,UUID card,LocationVisitUseCase.Fix fix) {
        if(owner==null || card==null || fix==null || fix.latitude()==null || fix.longitude()==null || fix.accuracyMeters()==null
            || fix.latitude().abs().compareTo(BigDecimal.valueOf(90))>0 || fix.longitude().abs().compareTo(BigDecimal.valueOf(180))>0
            || fix.accuracyMeters().signum()<0 || !Double.isFinite(fix.accuracyMeters().doubleValue())
            || fix.capturedAt()==null || !fix.capturedAt().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}[.][0-9]{3}Z")) throw invalid();
        try{if(!new DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.parse(fix.capturedAt())).equals(fix.capturedAt())) throw invalid();}
        catch(java.time.DateTimeException malformed){throw invalid();}
        for(var value:new BigDecimal[]{fix.latitude(),fix.longitude(),fix.accuracyMeters()}) {
            if(value.signum()==0) continue;
            if(value.precision()>1024) throw invalid();
            var normalized=value.stripTrailingZeros();long scale=normalized.scale(),precision=normalized.precision();
            long length=scale<=0?precision-scale:Math.max(precision,scale)+(scale>=precision?2:1);
            if(length+(normalized.signum()<0?1:0)>1024) throw invalid();
        }
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid location visit input");}
}
