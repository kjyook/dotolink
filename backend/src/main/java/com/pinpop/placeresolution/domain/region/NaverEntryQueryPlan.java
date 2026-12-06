package com.pinpop.placeresolution.domain.region;


/** Address discovery uses the observed address; Local categories decide candidate eligibility. */
public record NaverEntryQueryPlan(Kind kind,String query,String addressEvidence) {
    public enum Kind { NAMED, ADDRESS, UNRESOLVED, QUERY_TOO_LONG }
    public static NaverEntryQueryPlan plan(String name,String address,String region,String entryContextHint) {
        try {
            if(name!=null&&!name.isBlank())return new NaverEntryQueryPlan(Kind.NAMED,NaverNamedQueryPlan.entry(name,address,region).query(),address);
            if(address==null||address.isBlank())return new NaverEntryQueryPlan(Kind.UNRESOLVED,null,address);
            String query=address.strip();
            return query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>512?new NaverEntryQueryPlan(Kind.QUERY_TOO_LONG,null,address):new NaverEntryQueryPlan(Kind.ADDRESS,query,address);
        }catch(IllegalArgumentException tooLong){return new NaverEntryQueryPlan(Kind.QUERY_TOO_LONG,null,address);}
    }
    @Override public String toString(){return "NaverEntryQueryPlan[redacted]";}
}
