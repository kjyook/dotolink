package com.pinpop.placeresolution.infrastructure.discovery;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Request;
import com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic;
import com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic.Reason;
import java.text.Normalizer;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/** Retains only bounded provider failure text after removing request data and all configured secrets. */
final class TavilyExtractDiagnostics {
    private TavilyExtractDiagnostics() { }
    static TavilyExtractDiagnostic project(JsonNode root,Request request,NaverDiscoveryAdapter.Credentials credentials) {
        if(root==null||!root.isObject())return new TavilyExtractDiagnostic(null,0,0,Reason.UNKNOWN,"Unrecognized response");
        JsonNode results=root.get("results"),failed=root.get("failed_results");
        int resultCount=results!=null&&results.isArray()?Math.min(20,results.size()):0;
        int failedCount=failed!=null&&failed.isArray()?Math.min(20,failed.size()):0;
        String error=null;
        if(failedCount>0){var first=failed.get(0);error=first!=null&&first.isObject()?string(first.get("error")):null;}
        if(error==null){var detail=root.get("detail");error=string(detail);if(error==null&&detail!=null&&detail.isObject())error=string(detail.get("error"));}
        if(error==null)error=string(root.get("error"));
        String requestId=string(root.get("request_id"));
        if(requestId!=null&&(!requestId.matches("[A-Za-z0-9_-]{1,128}")||containsSensitive(requestId,request,credentials)))requestId=null;
        String message=redact(error,request,credentials);
        Reason reason=reason(message,failedCount,resultCount);
        return new TavilyExtractDiagnostic(requestId,resultCount,failedCount,reason,message);
    }
    private static Reason reason(String raw,int failed,int results) {
        if(raw==null||raw.isBlank())return failed>0?Reason.UNKNOWN:results==0?Reason.EMPTY_RESPONSE:Reason.NONE;
        String s=raw.toLowerCase(Locale.ROOT);
        if(s.contains("timeout")||s.contains("timed out")||s.contains("time out"))return Reason.TIMEOUT;
        if(s.contains("429")||s.contains("rate limit")||s.contains("too many requests"))return Reason.RATE_LIMITED;
        if(s.contains("403")||s.contains("401")||s.contains("forbidden")||s.contains("access denied")||s.contains("captcha")||s.contains("blocked"))return Reason.ACCESS_DENIED;
        if(s.contains("invalid url")||s.contains("unsupported url"))return Reason.INVALID_URL;
        if(s.contains("fetch")||s.contains("retrieve")||s.contains("connection")||s.contains("unavailable"))return Reason.FETCH_FAILED;
        return Reason.UNKNOWN;
    }
    private static String string(JsonNode value){return value!=null&&value.isString()?value.stringValue():null;}
    private static String[] sensitiveValues(Request request,NaverDiscoveryAdapter.Credentials credentials) {
        return new String[]{request.query(),request.addressEvidence(),credentials.localId(),credentials.localKey(),credentials.mapsId(),credentials.mapsKey(),credentials.extractKey()};
    }
    private static boolean containsSensitive(String value,Request request,NaverDiscoveryAdapter.Credentials credentials) {
        for(String sensitive:sensitiveValues(request,credentials)) {
            if(sensitive!=null&&!sensitive.isBlank()&&(value.contains(sensitive)||value.contains(Normalizer.normalize(sensitive,Normalizer.Form.NFC))))return true;
        }
        return false;
    }
    private static String redact(String raw,Request request,NaverDiscoveryAdapter.Credentials credentials) {
        if(raw==null)return "";
        String value=Normalizer.normalize(raw,Normalizer.Form.NFC).replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}\\s]+"," ").strip();
        for(String sensitive:sensitiveValues(request,credentials)) {
            if(sensitive!=null&&!sensitive.isBlank())value=value.replace(sensitive,"[REDACTED]").replace(Normalizer.normalize(sensitive,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip(),"[REDACTED]");
        }
        value=value.replaceAll("(?i)https?://[^\\s]+","[URL]")
                .replaceAll("(?i)(?:Bearer|Basic) +[^\\s]+","[REDACTED]")
                .replaceAll("[A-Za-z0-9_+.-]+@[A-Za-z0-9.-]+","[REDACTED]")
                .replaceAll("[A-Za-z0-9_./+=-]{24,}","[REDACTED]")
                .replaceAll("[가-힣]+","[TEXT]");
        // Free text can still contain an English venue name or a partial address.
        // Retain only known provider phrases; the remote request ID supports deeper tracing.
        var details=new java.util.ArrayList<String>();String lower=value.toLowerCase(Locale.ROOT);
        for(String phrase:java.util.List.of("Failed to retrieve content","Failed to fetch","Connection unavailable","Connection reset","Timed out","Timeout","Access denied","Forbidden","Too many requests","Rate limit exceeded","Invalid URL","Unsupported URL","CAPTCHA","Blocked")) {
            if(lower.contains(phrase.toLowerCase(Locale.ROOT)))details.add(phrase);
        }
        var status=java.util.regex.Pattern.compile("(?i)(?:HTTP(?: status(?: code)?)?\\s*[:=]?\\s*|\\()([45][0-9]{2})\\b").matcher(value);
        if(status.find())details.add("HTTP "+status.group(1));
        return details.isEmpty()?"Provider error text redacted":String.join("; ",details);

    }
}
