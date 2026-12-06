package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Evidence-only name/branch comparison; this never authorizes identity reuse. */
public final class NaverSourceCandidateMatch {
    private static final Pattern ENGLISH_LABEL = Pattern.compile(
            "(?:\\([a-z][a-z0-9&'’.,+\\-]{0,127}\\)|（[a-z][a-z0-9&'’.,+\\-]{0,127}）)$");
    private NaverSourceCandidateMatch() { }
    public static boolean exactlyMatches(String name,String observed) {
        String expected=fold(name);return expected!=null&&expected.equals(fold(observed));
    }
    /** AUTO source names deliberately ignore separate branch metadata. Manual callers keep matches(). */
    public static boolean sourceNameMatches(String name,String observed) {
        String expected=fold(name),actual=fold(observed);
        return expected!=null&&actual!=null&&(actual.contains(expected)||expected.contains(actual));
    }
    public static boolean matches(String name,String branch,String observed) {
        if(name==null||name.isBlank())return true;
        String expected=fold(name),actual=fold(observed);
        if(actual==null)return false;
        String explicit=fold(branch);
        // Retrieval eligibility only. Provider names/identity keys remain unchanged;
        // the discovery service independently rejects conflicting address evidence.
        if(explicit==null)return actual.contains(expected);
        for(int at=actual.indexOf(expected);at>=0;at=actual.indexOf(expected,at+1)) {
            String named=actual.substring(at);
            if(matchesName(expected,explicit,named))return true;
            // A Latin label cannot supply a missing or different explicit branch.
            var label=ENGLISH_LABEL.matcher(named);
            if(!label.find())continue;
            String core=named.substring(0,label.start());
            if(core.codePoints().anyMatch(c->c>='가'&&c<='힣')&&matchesName(expected,explicit,core))return true;
        }
        return false;
    }
    private static boolean matchesName(String expected,String explicit,String actual) {
        if(explicit!=null&&!actual.contains(explicit))return false;
        if(expected.equals(actual))return true;
        // A provider may append the observed branch. Preserve its entire suffix; no fuzzy/name rewrite.
        if(!actual.startsWith(expected))return false;
        String suffix=actual.substring(expected.length());
        return explicit!=null&&(suffix.equals(explicit)||suffix.equals("("+explicit+")"))
                ||explicit==null&&(suffix.matches("[가-힣a-z0-9]+점")||suffix.matches("\\([가-힣a-z0-9]+점\\)"));
    }
    private static String fold(String value) {
        if(value==null||value.isBlank())return null;
        return Normalizer.normalize(value,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+","").toLowerCase(Locale.ROOT);
    }
}
