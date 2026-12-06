package com.pinpop.modelinference.application.port.in;

/** Runtime approval shared by recommendation embedding and final generation callers. */
@FunctionalInterface
public interface RecommendationModelPolicy {
    String VERSION = "recommendation-input-v1";
    boolean permitsRecommendationInputs();
}
