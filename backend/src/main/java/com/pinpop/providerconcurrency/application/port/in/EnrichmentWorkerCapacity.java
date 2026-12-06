package com.pinpop.providerconcurrency.application.port.in;

/** Closed, process-local capacity policy. Runtime roles are checked by bootstrap. */
public enum EnrichmentWorkerCapacity {
    STANDARD(10, 2, 2), BALANCED(4, 4, 4), DEV_BALANCED(4, 8, 8);

    private final int deliveries;
    private final int gemini;
    private final int naver;

    EnrichmentWorkerCapacity(int deliveries, int gemini, int naver) {
        this.deliveries = deliveries;
        this.gemini = gemini;
        this.naver = naver;
    }

    public int deliveries() { return deliveries; }
    public int gemini() { return gemini; }
    public int naver() { return naver; }

    public EnrichmentWorkerCapacity requireRole(boolean worker, boolean api) {
        if (this != STANDARD && (!worker || api))
            throw new IllegalArgumentException("balanced enrichment capacity requires the isolated Worker role");
        return this;
    }

    public static EnrichmentWorkerCapacity parse(String value) {
        return switch (value == null ? "standard" : value) {
            case "standard" -> STANDARD;
            case "balanced" -> BALANCED;
            case "dev-balanced" -> DEV_BALANCED;
            default -> throw new IllegalArgumentException("unknown enrichment Worker capacity profile");
        };
    }
}
