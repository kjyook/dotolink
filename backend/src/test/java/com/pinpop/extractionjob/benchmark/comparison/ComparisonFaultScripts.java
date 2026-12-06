package com.pinpop.extractionjob.benchmark.comparison;

import java.util.List;

/** Closed loopback-only scripts. Never compiled into the operator runtime. */
public final class ComparisonFaultScripts {
    public enum Case { NORMAL, SETTLED_MIX, CREATE_401, CREATE_403, CREATE_429, CREATE_EOF, GEMINI_EOF, STOP_BACKLOG }
    public static Case parse(String value) { return Case.valueOf(value); }
    public static List<Case> campaigns(){return List.of(Case.SETTLED_MIX,Case.CREATE_401,Case.CREATE_403,Case.CREATE_429,Case.CREATE_EOF,Case.GEMINI_EOF,Case.STOP_BACKLOG);}
    public static String source(Case kind,int index){
        String tag=kind==Case.SETTLED_MIX?switch(index){case 0->"Slow";case 1->"LocalError";case 2->"Timeout";case 4->"Address";case 5->"Empty";default->"Success";}:"Success";
        return "https://www.instagram.com/p/Bench"+tag+String.format(java.util.Locale.ROOT,"%03d",index)+"/";
    }
    public static int createStatus(Case kind){return switch(kind){case CREATE_401->401;case CREATE_403->403;case CREATE_429->429;default->0;};}
    private ComparisonFaultScripts(){}
}
