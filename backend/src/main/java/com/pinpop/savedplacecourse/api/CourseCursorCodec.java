package com.pinpop.savedplacecourse.api;

import com.pinpop.savedplacecourse.application.port.in.CourseCommands.SourceContract;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Anchor;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import tools.jackson.databind.JsonNode;

/** Untrusted, owner-bound pagination anchor; never an authorization credential. */
final class CourseCursorCodec {
    static final DateTimeFormatter AUDIT = new DateTimeFormatterBuilder().appendInstant(6).toFormatter();
    private CourseCursorCodec() { }
    static String encode(QueryKind kind, UUID owner, LocalDate date, int limit, Anchor anchor) {return encode(kind,owner,date,limit,anchor,null);}
    static String encode(QueryKind kind,UUID owner,LocalDate date,int limit,Anchor anchor,UUID epoch){
        return encode(kind,owner,date,limit,anchor,epoch,epoch==null?null:"neutral-v1");
    }
    static String encode(QueryKind kind,UUID owner,LocalDate date,int limit,Anchor anchor,UUID epoch,String contract){
        return encode(kind,owner,date,limit,anchor,epoch,contract,false);
    }
    static String encode(QueryKind kind,UUID owner,LocalDate date,int limit,Anchor anchor,UUID epoch,String contract,boolean tiktok){
        return encode(kind, owner, date, limit, anchor, epoch, contract, SourceContract.tiktok(tiktok));
    }
    static String encode(QueryKind kind, UUID owner, LocalDate date, int limit, Anchor anchor, UUID epoch,
            String contract, SourceContract selector) {
        if (anchor == null) return null;
        var payload = new LinkedHashMap<String, Object>();
        payload.put("v",epoch==null?1:"neutral-v2".equals(contract)?3:2); payload.put("kind", kind.name()); payload.put("ownerBinding", binding(owner,epoch,contract)); payload.put("limit", limit);
        if(epoch!=null){payload.put("dataEpoch",epoch.toString());payload.put("categoryPolicyVersion","saved-place-library-category.v2");if("neutral-v2".equals(contract))payload.put("placeContract",contract);}
        if (selector.wire() != null) payload.put("sourceContract", selector.wire());
        if (kind == QueryKind.COURSES) {
            payload.put("updatedAt", AUDIT.format(anchor.updatedAt())); payload.put("courseId", anchor.id().toString());
        } else {
            payload.put("plannedForDate", date.toString()); payload.put("startTime", CourseHttpResponses.time(anchor.startTime()));
            payload.put("scheduleId", anchor.id().toString());
        }
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(CourseJson.MAPPER.writeValueAsBytes(payload));
        if (value.length() > 1024) throw new IllegalStateException("cursor bounds exceeded");
        return value;
    }
    static Anchor decode(String encoded, QueryKind kind, UUID owner, LocalDate date, int limit) {return decode(encoded,kind,owner,date,limit,null);}
    static Anchor decode(String encoded,QueryKind kind,UUID owner,LocalDate date,int limit,UUID epoch){
        return decode(encoded,kind,owner,date,limit,epoch,epoch==null?null:"neutral-v1");
    }
    static Anchor decode(String encoded,QueryKind kind,UUID owner,LocalDate date,int limit,UUID epoch,String contract){
        return decode(encoded,kind,owner,date,limit,epoch,contract,false);
    }
    static Anchor decode(String encoded,QueryKind kind,UUID owner,LocalDate date,int limit,UUID epoch,String contract,boolean tiktok){
        return decode(encoded, kind, owner, date, limit, epoch, contract, SourceContract.tiktok(tiktok));
    }
    static Anchor decode(String encoded, QueryKind kind, UUID owner, LocalDate date, int limit, UUID epoch,
            String contract, SourceContract selector) {
        try {
            if (!encoded.matches("[A-Za-z0-9_-]+") || encoded.length() > 1024 || encoded.length() % 4 == 1) invalid();
            byte[] bytes = Base64.getUrlDecoder().decode(encoded);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(encoded)) invalid();
            JsonNode value = CourseJson.read(bytes);
            boolean courses = kind == QueryKind.COURSES;
            String[] keys=courses ? new String[]{"v","kind","ownerBinding","limit","updatedAt","courseId"}
                    : new String[]{"v","kind","ownerBinding","limit","plannedForDate","startTime","scheduleId"};
            if(epoch!=null){keys=java.util.Arrays.copyOf(keys,keys.length+2);keys[keys.length-2]="dataEpoch";keys[keys.length-1]="categoryPolicyVersion";}
            if("neutral-v2".equals(contract)){keys=java.util.Arrays.copyOf(keys,keys.length+1);keys[keys.length-1]="placeContract";}
            if (selector.wire() != null) {keys=java.util.Arrays.copyOf(keys,keys.length+1);keys[keys.length-1]="sourceContract";}
            CourseRequestDecoder.exact(value,keys);
            if("neutral-v2".equals(contract)&&!contract.equals(CourseRequestDecoder.string(value.get("placeContract"))))invalid();
            if(epoch!=null&&(!epoch.toString().equals(CourseRequestDecoder.string(value.get("dataEpoch")))||!"saved-place-library-category.v2".equals(CourseRequestDecoder.string(value.get("categoryPolicyVersion")))))invalid();
            if (CourseRequestDecoder.number(value.get("v"), 1) != (epoch==null?1:"neutral-v2".equals(contract)?3:2)
                    || !CourseRequestDecoder.string(value.get("kind")).equals(kind.name())
                    || !CourseRequestDecoder.string(value.get("ownerBinding")).equals(binding(owner,epoch,contract))
                    || CourseRequestDecoder.number(value.get("limit"), 1) != limit) invalid();
            Anchor anchor;
            if (courses) {
                String raw = CourseRequestDecoder.string(value.get("updatedAt"));
                if (!raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{6}Z")) invalid();
                Instant instant = Instant.parse(raw);
                if (raw.startsWith("0000-") || !AUDIT.format(instant).equals(raw)) invalid();
                anchor = new Anchor(CourseRequestDecoder.uuid(CourseRequestDecoder.string(value.get("courseId")), false), instant, null);
            } else {
                if (!CourseRequestDecoder.date(CourseRequestDecoder.string(value.get("plannedForDate"))).equals(date)) invalid();
                anchor = new Anchor(CourseRequestDecoder.uuid(CourseRequestDecoder.string(value.get("scheduleId")), false), null,
                        CourseRequestDecoder.time(value.get("startTime")));
            }
            if (!encode(kind, owner, date, limit, anchor,epoch,contract,selector).equals(encoded)) invalid();
            return anchor;
        } catch (RuntimeException failure) { throw new CourseRequestDecoder.Rejected(CourseProblemCode.COURSE_CURSOR_INVALID); }
    }
    private static String binding(UUID owner,UUID epoch,String contract){if(epoch==null)return binding(owner);try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((("neutral-v2".equals(contract)?"pinpop-course-cursor.neutral.v2\n":"pinpop-course-cursor.neutral.v1\n")+owner+"\n"+epoch+"\nsaved-place-library-category.v2").getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    static String binding(UUID owner) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("pinpop-course-cursor.v1\n" + owner).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void invalid() { throw new IllegalArgumentException("invalid cursor"); }
}
