package com.pinpop.recommendation.domain;

import java.util.*;

/** Immutable finite, nonzero vector for the one approved embedding space. */
public final class Vector768 {
    public static final int DIMENSIONS = 768;
    private final float[] values;
    public Vector768(float[] values) {
        if (values == null || values.length != DIMENSIONS) throw invalid();
        this.values = values.clone();
        boolean nonzero = false;
        for (float value : this.values) {
            if (!Float.isFinite(value)) throw invalid();
            nonzero |= value != 0;
        }
        if (!nonzero) throw invalid();
    }
    public static Vector768 from(List<Float> values) {
        if (values == null || values.size() != DIMENSIONS) throw invalid();
        float[] result = new float[DIMENSIONS];
        for (int i = 0; i < result.length; i++) result[i] = Objects.requireNonNull(values.get(i));
        return new Vector768(result);
    }
    public List<Float> values() {
        var result = new ArrayList<Float>(DIMENSIONS);
        for (float value : values) result.add(value);
        return List.copyOf(result);
    }
    public String postgres() {
        var result = new StringJoiner(",", "[", "]");
        for (float value : values) result.add(Float.toString(value));
        return result.toString();
    }
    public static Vector768 postgres(String text) {
        if (text == null || !text.startsWith("[") || !text.endsWith("]")) throw invalid();
        String[] parts = text.substring(1, text.length()-1).split(",", -1);
        if (parts.length != DIMENSIONS) throw invalid();
        float[] result = new float[DIMENSIONS];
        for (int i = 0; i < result.length; i++) result[i] = Float.parseFloat(parts[i]);
        return new Vector768(result);
    }
    @Override public boolean equals(Object other) { return other instanceof Vector768 v && Arrays.equals(values, v.values); }
    @Override public int hashCode() { return Arrays.hashCode(values); }
    @Override public String toString() { return "Vector768[redacted]"; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid recommendation vector"); }
}
