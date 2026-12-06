package com.pinpop.savedplacecard.application.port.in.query;
import java.util.List;
/** Transport-independent negotiation. Duplicate/unknown tokens are unsupported, malformed bytes are invalid. */
public enum PlaceContractHeader {
    ABSENT,NEUTRAL,NEUTRAL_V2,UNSUPPORTED,MALFORMED;
    public boolean negotiated(){return this==NEUTRAL||this==NEUTRAL_V2;}
    public String wire(){if(!negotiated())throw new IllegalArgumentException("unsupported place contract");return this==NEUTRAL?"neutral-v1":"neutral-v2";}
    public static final String NAME="X-PinPop-Place-Contract";
    public static PlaceContractHeader parse(List<String> values){
        if(values.isEmpty())return ABSENT;
        for(String value:values)if(value==null||value.isEmpty()||!value.matches("[A-Za-z0-9-]+(?:[ \t]*,[ \t]*[A-Za-z0-9-]+)*"))return MALFORMED;
        return values.size()!=1?UNSUPPORTED:"neutral-v1".equals(values.getFirst())?NEUTRAL:"neutral-v2".equals(values.getFirst())?NEUTRAL_V2:UNSUPPORTED;
    }
}
