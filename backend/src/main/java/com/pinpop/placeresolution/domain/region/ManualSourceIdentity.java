package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.regex.Pattern;

/** Conservative building identity: no aliases, geocoding or partial-name matching. */
public final class ManualSourceIdentity {
    private static final Pattern SPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern UNIT = Pattern.compile("(?: (?:지하)?[0-9]+층)?(?: [0-9]+호)?$");
    private static final Pattern ROAD = Pattern.compile("[가-힣A-Za-z0-9·]+(?:대로|로|길)");
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]*(?:-[1-9][0-9]*)?");
    private ManualSourceIdentity() { }
    public static boolean matches(String name, String branch, String address, String providerName, String lot, String road) {
        String expected = normalize(name), hint = normalize(branch);
        if (expected == null || normalize(providerName) == null) return false;
        if (hint != null && !expected.contains(hint)) expected += " " + hint;
        if (!expected.equals(normalize(providerName))) return false;
        String identity = addressIdentity(address);
        return identity != null && (identity.equals(addressIdentity(road)) || identity.equals(addressIdentity(lot)));
    }
    public static String normalize(String value) {
        if (value == null) return null;
        String normalized = SPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFC)).replaceAll(" ").trim();
        if (normalized.isEmpty()) return null;
        var latin = new StringBuilder();
        normalized.codePoints().forEach(c -> latin.appendCodePoint(Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN ? Character.toLowerCase(c) : c));
        return latin.toString();
    }
    private static String addressIdentity(String value) {
        String text = normalize(value);
        if (text == null) return null;
        text = UNIT.matcher(text).replaceFirst("").replaceAll(" 산(?=[0-9])", " 산 ");
        String[] tokens = text.split(" ");
        if (tokens.length < 3) return null;
        var first = RegionConstraintV1.canonicalizeFirstLevel(tokens[0]);
        if (first.isEmpty()) return null;
        int i = 1;
        // A complete city/county/district hierarchy is mandatory (Sejong has no such lower level).
        if (tokens[i].matches("[가-힣]+[시군]")) i++;
        if (i < tokens.length && tokens[i].matches("[가-힣]+구")) i++;
        if (i == 1 && !first.get().equals("세종특별자치시")) return null;
        int locality = i;
        if (i < tokens.length && tokens[i].matches("[가-힣]+[읍면]")) i++;
        if (i + 2 == tokens.length && ROAD.matcher(tokens[i]).matches() && NUMBER.matcher(tokens[i + 1]).matches())
            return "ROAD:" + first.get() + ":" + String.join(" ", Arrays.copyOfRange(tokens, 1, tokens.length));
        i = locality;
        if (i < tokens.length && tokens[i].matches("[가-힣]+[읍면]")) i++;
        if (i >= tokens.length || !tokens[i].matches("[가-힣0-9]+(?:동|리|가)")) return null;
        i++;
        if (i < tokens.length && tokens[i].equals("산")) i++;
        if (i + 1 != tokens.length || !NUMBER.matcher(tokens[i]).matches()) return null;
        return "LOT:" + first.get() + ":" + String.join(" ", Arrays.copyOfRange(tokens, 1, tokens.length));
    }
}
