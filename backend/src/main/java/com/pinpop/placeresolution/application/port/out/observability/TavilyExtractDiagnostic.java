package com.pinpop.placeresolution.application.port.out.observability;

/** Redacted failure detail for logs only, never a metric label or a public response. */
public record TavilyExtractDiagnostic(String requestId,int resultCount,int failedCount,Reason reason,String message) {
    public enum Reason { NONE,FETCH_FAILED,TIMEOUT,ACCESS_DENIED,RATE_LIMITED,INVALID_URL,EMPTY_RESPONSE,UNKNOWN }
    public TavilyExtractDiagnostic {
        if(requestId!=null&&!requestId.matches("[A-Za-z0-9_-]{1,128}")||resultCount<0||resultCount>20||failedCount<0||failedCount>20||reason==null||message==null||message.length()>512||message.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("invalid extraction diagnostic");
    }
    public boolean retryable(){return reason==Reason.FETCH_FAILED||reason==Reason.TIMEOUT||reason==Reason.RATE_LIMITED;}
    @Override public String toString(){return "TavilyExtractDiagnostic[reason="+reason+",message=redacted]";}
}
