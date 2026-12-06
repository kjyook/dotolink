package com.pinpop.support.bootstrap;

import org.springframework.core.env.Environment;

public record SupportSettings(boolean announcements,boolean enabled,boolean writes,boolean ops,boolean opsWrites,boolean delivery,boolean maintenance) {
    public static SupportSettings from(Environment e) {
        var s=new SupportSettings(flag(e,"pinpop.announcements.enabled"),flag(e,"pinpop.support.enabled"),flag(e,"pinpop.support.writes-enabled"),
            flag(e,"pinpop.support.ops-enabled"),flag(e,"pinpop.support.ops-writes-enabled"),flag(e,"pinpop.support.delivery-enabled"),flag(e,"pinpop.support.maintenance-enabled"));
        if(s.writes&&!s.enabled||s.opsWrites&&!s.ops) throw new IllegalArgumentException("support write flag requires its read flag");
        if(s.any()&&!flag(e,"pinpop.auth.enabled")) throw new IllegalArgumentException("announcement/support requires Auth and its single database binding");
        if(!e.matchesProfiles("worker")&&(s.enabled||s.ops)&&(!flag(e,"pinpop.auth.serving-enabled")||e.getProperty("PINPOP_AUTH_TERMS_VERSION","").isBlank()||e.getProperty("PINPOP_AUTH_PRIVACY_VERSION","").isBlank()))
            throw new IllegalArgumentException("private support requires Auth serving and current policy readiness");
        return s;
    }
    public boolean any() { return announcements||enabled||writes||ops||opsWrites||delivery||maintenance; }
    public static boolean flag(Environment e,String key) {
        String value=e.getProperty(key,"false");if(!value.equals("true")&&!value.equals("false")) throw new IllegalArgumentException("feature flag must be exact true or false");return value.equals("true");
    }
}
